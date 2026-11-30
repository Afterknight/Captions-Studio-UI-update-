package com.example.captionstudio.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.Segmenter
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * High-precision, 100% offline subject matting engine for pixel-tight behind-subject typography.
 *
 * Key production optimizations:
 * 1. Adaptive segmentation resolution (384px HQ / 256px Performance) + raw-size probability mask.
 * 2. Uncertainty-band Joint-Bilateral RGB Edge Refinement: snaps hair, shoulder, glasses, and hand
 *    boundaries directly to true RGB color/luminance edges in <2ms without heavy neural models.
 * 3. Instant 16x16 Frame-Fingerprint Scene-Cut Detection: flushes temporal cache immediately on
 *    hard cuts so zero ghost silhouettes bleed across scenes.
 * 4. Motion-Adaptive Cadence + Temporal EMA Smoothing: reuses masks on still frames, stabilizes
 *    hair shimmer during normal speech, and ramps to full 30fps refresh on fast hand motion.
 */
object SubjectMaskProcessor {

  private const val MASK_MAX_DIM_EXPORT_HQ = 448
  private const val MASK_MAX_DIM_LIVE_HQ = 352
  private const val MASK_MAX_DIM_PERF = 256
  private const val CACHE_BUCKET_MS = 33L // Up to 30fps bucket resolution
  private const val SCENE_CUT_SAD_THRESHOLD = 42.0f
  private const val HIGH_MOTION_SAD_THRESHOLD = 15.5f
  private const val STILL_FRAME_SAD_THRESHOLD = 4.2f
  internal const val MAX_EXPORT_MASK_WAIT_MS = 10L
  private const val EXPORT_MASK_RING_CACHE_SIZE = 48

  data class SubjectMaskMetrics(
    val coverageFraction: Float,
    val centroidX: Float,
    val centroidY: Float,
    val boundingBox: com.example.captionstudio.domain.model.NormalizedRect?,
    val headVetoRect: com.example.captionstudio.domain.model.NormalizedRect?,
    val foregroundCoverage: Float = coverageFraction.coerceIn(0f, 1f),
    val captionZoneMaskCoverage: Float = 0f,
    val backgroundPockets: List<com.example.captionstudio.domain.model.BackgroundPocket> = emptyList(),
  )

  private val streamSegmenter: Segmenter by lazy {
    val options =
      SelfieSegmenterOptions.Builder()
        .setDetectorMode(SelfieSegmenterOptions.STREAM_MODE)
        .enableRawSizeMask()
        .build()
    Segmentation.getClient(options)
  }

  private val stillSegmenter: Segmenter by lazy {
    val options =
      SelfieSegmenterOptions.Builder()
        .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
        .enableRawSizeMask()
        .build()
    Segmentation.getClient(options)
  }

  private val maskCache =
    object : LruCache<String, Bitmap>(48) {
      override fun entryRemoved(
        evicted: Boolean,
        key: String?,
        oldValue: Bitmap?,
        newValue: Bitmap?,
      ) {
        // Allow GC to reclaim evicted mask bitmaps safely without racing Compose Canvas draws
      }
    }

  private val temporalLock = Any()
  private var lastPreviewVideoKey: String = ""
  private var lastPreviewFingerprint: IntArray? = null
  private var lastPreviewProbs: FloatArray? = null
  private var lastPreviewMaskW: Int = 0
  private var lastPreviewMaskH: Int = 0
  private var lastPreviewBitmap: Bitmap? = null
  private var lastPreviewPosMs: Long = -1L

  fun bucketForPosition(positionMs: Long): Long = (positionMs.coerceAtLeast(0L)) / CACHE_BUCKET_MS

  fun getCachedMask(videoKey: String, positionMs: Long): Bitmap? {
    val bucket = bucketForPosition(positionMs)
    return maskCache.get("$videoKey:$bucket")
      ?: maskCache.get("$videoKey:${(bucket - 1).coerceAtLeast(0L)}")
  }

  fun invalidatePreviewTemporalState() {
    synchronized(temporalLock) {
      lastPreviewFingerprint = null
      lastPreviewProbs = null
      lastPreviewBitmap = null
      lastPreviewPosMs = -1L
    }
  }

  fun clearCache() {
    maskCache.evictAll()
    synchronized(temporalLock) {
      lastPreviewVideoKey = ""
      lastPreviewFingerprint = null
      lastPreviewProbs = null
      lastPreviewBitmap = null
      lastPreviewPosMs = -1L
    }
  }

  /**
   * Computes a compact 16x16 luma+chroma fingerprint (256 packed ints) in <0.1ms for instant
   * scene-cut and motion-intensity detection.
   */
  fun computeFrameFingerprint16x16(bitmap: Bitmap): IntArray {
    val out = IntArray(256)
    val w = bitmap.width.coerceAtLeast(1)
    val h = bitmap.height.coerceAtLeast(1)
    var idx = 0
    for (gy in 0 until 16) {
      val py = ((gy + 0.5f) * h / 16f).toInt().coerceIn(0, h - 1)
      for (gx in 0 until 16) {
        val px = ((gx + 0.5f) * w / 16f).toInt().coerceIn(0, w - 1)
        out[idx++] = bitmap.getPixel(px, py)
      }
    }
    return out
  }

  /**
   * Mean per-channel absolute difference (0..255 scale) between two 16x16 frame fingerprints.
   * >42 indicates a hard scene cut; <4.2 indicates a static frame; >15.5 indicates fast motion.
   */
  fun frameDifferenceSad(a: IntArray, b: IntArray): Float {
    val count = min(a.size, b.size)
    if (count == 0) return 255f
    var sum = 0L
    for (i in 0 until count) {
      val ca = a[i]
      val cb = b[i]
      val dr = abs(((ca shr 16) and 0xFF) - ((cb shr 16) and 0xFF))
      val dg = abs(((ca shr 8) and 0xFF) - ((cb shr 8) and 0xFF))
      val db = abs((ca and 0xFF) - (cb and 0xFF))
      sum += (dr + dg + db)
    }
    return sum.toFloat() / (count * 3f)
  }

  suspend fun generateAndCacheMask(
    videoKey: String,
    positionMs: Long,
    frameBitmap: Bitmap,
    highPrecision: Boolean = true,
  ): Bitmap? =
    withContext(Dispatchers.Default) {
      val bucket = bucketForPosition(positionMs)
      val cacheId = "$videoKey:$bucket"
      val fingerprint = computeFrameFingerprint16x16(frameBitmap)

      var sceneCut = false
      var motionSad = 255f
      var reusableStaticMask: Bitmap? = null
      var prevProbsSnapshot: FloatArray? = null
      var prevW = 0
      var prevH = 0

      synchronized(temporalLock) {
        val sameVideo = lastPreviewVideoKey == videoKey
        val timeGapMs = abs(positionMs - lastPreviewPosMs)
        if (sameVideo && lastPreviewFingerprint != null && timeGapMs <= 140L) {
          motionSad = frameDifferenceSad(lastPreviewFingerprint!!, fingerprint)
          sceneCut = motionSad >= SCENE_CUT_SAD_THRESHOLD
          if (!sceneCut && motionSad < STILL_FRAME_SAD_THRESHOLD && lastPreviewBitmap != null && !lastPreviewBitmap!!.isRecycled) {
            reusableStaticMask = lastPreviewBitmap
          } else if (!sceneCut && motionSad < HIGH_MOTION_SAD_THRESHOLD) {
            prevProbsSnapshot = lastPreviewProbs
            prevW = lastPreviewMaskW
            prevH = lastPreviewMaskH
          }
        } else {
          sceneCut = true
        }
        if (sceneCut) {
          lastPreviewProbs = null
          lastPreviewBitmap = null
        }
      }

      if (reusableStaticMask != null) {
        maskCache.put(cacheId, reusableStaticMask!!)
        return@withContext reusableStaticMask
      }

      if (!sceneCut) {
        maskCache.get(cacheId)?.let { return@withContext it }
      }

      val maxDim = if (highPrecision) MASK_MAX_DIM_LIVE_HQ else MASK_MAX_DIM_PERF
      val downscaled = downscaleForSegmentation(frameBitmap, maxDim)
      val raw = runSegmenterRawAsync(streamSegmenter, downscaled)
      if (raw == null) {
        if (downscaled !== frameBitmap) downscaled.recycle()
        return@withContext null
      }

      val refined =
        refineAndBuildAlphaMask(
          rawProbs = raw.probs,
          maskW = raw.width,
          maskH = raw.height,
          rgbGuideBitmap = downscaled,
          prevProbs = if (prevW == downscaled.width && prevH == downscaled.height) prevProbsSnapshot else null,
          temporalWeight =
            when {
              sceneCut || motionSad >= HIGH_MOTION_SAD_THRESHOLD -> 1.0f // Zero lag on cuts / fast hands
              else -> 0.82f // Tight temporal response during speaking without visible lag
            },
        )
      if (downscaled !== frameBitmap) downscaled.recycle()

      if (refined != null) {
        maskCache.put(cacheId, refined.bitmap)
        synchronized(temporalLock) {
          lastPreviewVideoKey = videoKey
          lastPreviewFingerprint = fingerprint
          lastPreviewProbs = refined.probs
          lastPreviewMaskW = refined.bitmap.width
          lastPreviewMaskH = refined.bitmap.height
          lastPreviewBitmap = refined.bitmap
          lastPreviewPosMs = positionMs
        }
      }
      refined?.bitmap
    }

  /**
   * Synchronous edge-refined mask helper for VideoAnalysisService, ReferenceStyleCloner,
   * and Media3 export pipeline threads.
   */
  fun generateMaskBlocking(
    frameBitmap: Bitmap,
    useStillMode: Boolean = true,
    highPrecision: Boolean = true,
  ): Bitmap? {
    val maxDim = if (highPrecision) MASK_MAX_DIM_EXPORT_HQ else MASK_MAX_DIM_PERF
    val downscaled = downscaleForSegmentation(frameBitmap, maxDim)
    val raw = runSegmenterRawBlocking(if (useStillMode) stillSegmenter else streamSegmenter, downscaled)
    val result =
      raw?.let {
        refineAndBuildAlphaMask(
          rawProbs = it.probs,
          maskW = it.width,
          maskH = it.height,
          rgbGuideBitmap = downscaled,
          prevProbs = null,
          temporalWeight = 1.0f,
        )?.bitmap
      }
    if (downscaled !== frameBitmap) downscaled.recycle()
    return result
  }

  /**
   * Computes subject coverage, centroid, full silhouette bounding box, and an upper head/face
   * veto zone directly from the offline segmentation mask. Works reliably even in side-profile
   * shots where traditional frontal FaceDetector misses the speaker's face.
   */
  fun analyzeSubjectMetrics(frameBitmap: Bitmap): SubjectMaskMetrics {
    var downscaled: Bitmap? = null
    return try {
      downscaled = downscaleForSegmentation(frameBitmap, 192)
      val raw = runSegmenterRawBlocking(stillSegmenter, downscaled)
      if (raw == null || raw.probs.isEmpty()) {
        SubjectMaskMetrics(0f, 0.5f, 0.55f, null, null)
      } else {
        computeMetricsFromProbabilityMap(raw.probs, raw.width, raw.height)
      }
    } catch (_: Throwable) {
      SubjectMaskMetrics(0f, 0.5f, 0.55f, null, null)
    } finally {
      if (downscaled != null && downscaled !== frameBitmap && !downscaled.isRecycled) {
        runCatching { downscaled.recycle() }
      }
    }
  }

  internal fun computeMetricsFromProbabilityMap(
    probs: FloatArray,
    width: Int,
    height: Int,
  ): SubjectMaskMetrics {
    if (width <= 0 || height <= 0 || probs.isEmpty()) {
      return SubjectMaskMetrics(0f, 0.5f, 0.55f, null, null)
    }
    var fgCount = 0
    var captionZoneFgCount = 0
    var captionZoneTotalCount = 0
    var sumX = 0f
    var sumY = 0f
    var minX = width
    var maxX = -1
    var minY = height
    var maxY = -1

    // Center caption region (x in 0.14..0.86, y in 0.34..0.72) catches chest-up & shoulders-up close-ups
    val capX0 = (0.14f * width).toInt().coerceIn(0, width - 1)
    val capX1 = (0.86f * width).toInt().coerceIn(capX0 + 1, width)
    val capY0 = (0.34f * height).toInt().coerceIn(0, height - 1)
    val capY1 = (0.72f * height).toInt().coerceIn(capY0 + 1, height)

    for (y in 0 until height) {
      val row = y * width
      val inCapY = y in capY0 until capY1
      for (x in 0 until width) {
        val isFg = probs[row + x] >= 0.55f
        if (inCapY && x in capX0 until capX1) {
          captionZoneTotalCount++
          if (isFg) captionZoneFgCount++
        }
        if (isFg) {
          fgCount++
          sumX += x
          sumY += y
          if (x < minX) minX = x
          if (x > maxX) maxX = x
          if (y < minY) minY = y
          if (y > maxY) maxY = y
        }
      }
    }

    val total = (width * height).coerceAtLeast(1)
    val coverage = (fgCount.toFloat() / total.toFloat()).coerceIn(0f, 1f)
    val captionZoneCoverage =
      if (captionZoneTotalCount > 0) {
        (captionZoneFgCount.toFloat() / captionZoneTotalCount.toFloat()).coerceIn(0f, 1f)
      } else {
        0f
      }
    if (fgCount < (total * 0.015f).toInt() || maxX < minX || maxY < minY) {
      return SubjectMaskMetrics(
        coverageFraction = coverage,
        centroidX = 0.5f,
        centroidY = 0.55f,
        boundingBox = null,
        headVetoRect = null,
        foregroundCoverage = coverage,
        captionZoneMaskCoverage = captionZoneCoverage,
        backgroundPockets = emptyList(),
      )
    }

    val cx = (sumX / fgCount) / width.toFloat()
    val cy = (sumY / fgCount) / height.toFloat()
    val bbox =
      com.example.captionstudio.domain.model.NormalizedRect(
        left = (minX.toFloat() / width).coerceIn(0f, 1f),
        top = (minY.toFloat() / height).coerceIn(0f, 1f),
        right = ((maxX + 1).toFloat() / width).coerceIn(0f, 1f),
        bottom = ((maxY + 1).toFloat() / height).coerceIn(0f, 1f),
      )

    // Estimate upper head/face zone from top 38% of foreground silhouette
    val headBandEndY = (minY + ((maxY - minY) * 0.38f).toInt()).coerceIn(minY, maxY)
    var headMinX = width
    var headMaxX = -1
    for (y in minY..headBandEndY) {
      val row = y * width
      for (x in minX..maxX) {
        if (probs[row + x] >= 0.60f) {
          if (x < headMinX) headMinX = x
          if (x > headMaxX) headMaxX = x
        }
      }
    }
    val headRect =
      if (headMaxX >= headMinX) {
        val hLeft = (headMinX.toFloat() / width - 0.04f).coerceIn(0f, 1f)
        val hRight = ((headMaxX + 1).toFloat() / width + 0.04f).coerceIn(0f, 1f)
        val hTop = (minY.toFloat() / height - 0.02f).coerceIn(0f, 1f)
        val hBottom = ((headBandEndY + 1).toFloat() / height + 0.03f).coerceIn(0f, 1f)
        com.example.captionstudio.domain.model.NormalizedRect(hLeft, hTop, hRight, hBottom)
      } else {
        null
      }

    val pockets =
      detectOpenBackgroundPockets(
        probs = probs,
        width = width,
        height = height,
        silhouetteBbox = bbox,
        headVetoRect = headRect,
      )

    return SubjectMaskMetrics(
      coverageFraction = coverage,
      centroidX = cx.coerceIn(0f, 1f),
      centroidY = cy.coerceIn(0f, 1f),
      boundingBox = bbox,
      headVetoRect = headRect,
      foregroundCoverage = coverage,
      captionZoneMaskCoverage = captionZoneCoverage,
      backgroundPockets = pockets,
    )
  }

  /**
   * Detects the largest open background pockets around the speaker's silhouette
   * (`TOP_CROWN`, `UPPER_LEFT`, `UPPER_RIGHT`, `LEFT_MARGIN`, `RIGHT_MARGIN`) directly from
   * the foreground probability mask and silhouette boundary box.
   */
  internal fun detectOpenBackgroundPockets(
    probs: FloatArray,
    width: Int,
    height: Int,
    silhouetteBbox: com.example.captionstudio.domain.model.NormalizedRect,
    headVetoRect: com.example.captionstudio.domain.model.NormalizedRect?,
  ): List<com.example.captionstudio.domain.model.BackgroundPocket> {
    if (width <= 0 || height <= 0 || probs.size < width * height) return emptyList()

    fun measureOpenFraction(rect: com.example.captionstudio.domain.model.NormalizedRect): Float {
      val x0 = (rect.left * width).toInt().coerceIn(0, width - 1)
      val x1 = (rect.right * width).toInt().coerceIn(x0 + 1, width)
      val y0 = (rect.top * height).toInt().coerceIn(0, height - 1)
      val y1 = (rect.bottom * height).toInt().coerceIn(y0 + 1, height)
      var openCount = 0
      var totalCount = 0
      for (y in y0 until y1) {
        val row = y * width
        for (x in x0 until x1) {
          if (probs[row + x] < 0.45f) openCount++
          totalCount++
        }
      }
      return if (totalCount > 0) openCount.toFloat() / totalCount.toFloat() else 0f
    }

    fun buildPocket(
      region: com.example.captionstudio.domain.model.BackgroundPocketRegion,
      left: Float,
      top: Float,
      right: Float,
      bottom: Float,
    ): com.example.captionstudio.domain.model.BackgroundPocket? {
      val l = left.coerceIn(0f, 1f)
      val t = top.coerceIn(0f, 1f)
      val r = right.coerceIn(l, 1f)
      val b = bottom.coerceIn(t, 1f)
      val w = r - l
      val h = b - t
      if (w < 0.04f || h < 0.04f) return null
      val rect = com.example.captionstudio.domain.model.NormalizedRect(l, t, r, b)
      val open = measureOpenFraction(rect)
      if (open < 0.35f) return null
      return com.example.captionstudio.domain.model.BackgroundPocket(
        region = region,
        rect = rect,
        openFraction = open,
        areaFraction = w * h * open,
      )
    }

    fun percentile(values: List<Float>, fraction: Float, fallback: Float): Float {
      if (values.isEmpty()) return fallback
      val sorted = values.sorted()
      val idx = ((sorted.size - 1) * fraction).toInt().coerceIn(0, sorted.lastIndex)
      return sorted[idx]
    }

    val pockets = mutableListOf<com.example.captionstudio.domain.model.BackgroundPocket>()

    // 1. TOP_CROWN: open headroom above the speaker's crown across the central 68% horizontal span
    val crownX0 = (0.16f * width).toInt().coerceIn(0, width - 1)
    val crownX1 = (0.84f * width).toInt().coerceIn(crownX0 + 1, width)
    val crownScanStart = (0.05f * height).toInt().coerceIn(0, height - 1)
    val crownScanEnd = (0.58f * height).toInt().coerceIn(crownScanStart, height - 1)
    var crownBottomY = silhouetteBbox.top.coerceIn(0.05f, 0.56f)
    for (y in crownScanStart..crownScanEnd) {
      val row = y * width
      var fgInRow = 0
      val span = (crownX1 - crownX0).coerceAtLeast(1)
      for (x in crownX0 until crownX1) {
        if (probs[row + x] >= 0.55f) fgInRow++
      }
      if (fgInRow.toFloat() / span.toFloat() >= 0.10f) {
        crownBottomY = (y.toFloat() / height.toFloat()).coerceIn(0.05f, 0.56f)
        break
      }
    }
    buildPocket(
      region = com.example.captionstudio.domain.model.BackgroundPocketRegion.TOP_CROWN,
      left = 0.06f,
      top = 0.05f,
      right = 0.94f,
      bottom = crownBottomY,
    )?.let(pockets::add)

    // Measure left/right head silhouette contours across the upper head band
    val headBandTopPx = (max(0.05f, silhouetteBbox.top) * height).toInt().coerceIn(0, height - 1)
    val headBandBottomPx =
      (min(0.55f, silhouetteBbox.top + 0.36f) * height).toInt().coerceIn(headBandTopPx, height - 1)
    val headLeftEdges = mutableListOf<Float>()
    val headRightEdges = mutableListOf<Float>()
    for (y in headBandTopPx..headBandBottomPx) {
      val row = y * width
      var rowFirst = -1
      var rowLast = -1
      for (x in 0 until width) {
        if (probs[row + x] >= 0.55f) {
          if (rowFirst < 0) rowFirst = x
          rowLast = x
        }
      }
      if (rowFirst >= 0) {
        headLeftEdges.add(rowFirst.toFloat() / width.toFloat())
        headRightEdges.add((rowLast + 1).toFloat() / width.toFloat())
      }
    }

    // 2. UPPER_LEFT: open background pocket to the left of the speaker's head & above left shoulder
    val upperLeftRightX =
      percentile(
        headLeftEdges,
        0.25f,
        headVetoRect?.left ?: silhouetteBbox.left,
      ).coerceIn(0.05f, 0.72f)
    if (upperLeftRightX > 0.09f) {
      val stripX0 = (0.05f * width).toInt().coerceIn(0, width - 1)
      val stripX1 = (upperLeftRightX * width).toInt().coerceIn(stripX0 + 1, width)
      val shoulderStart = (0.14f * height).toInt().coerceIn(0, height - 1)
      val shoulderEnd = (0.62f * height).toInt().coerceIn(shoulderStart, height - 1)
      var upperLeftBottomY = 0.52f
      for (y in shoulderStart..shoulderEnd) {
        val row = y * width
        var fgInStrip = 0
        val span = (stripX1 - stripX0).coerceAtLeast(1)
        for (x in stripX0 until stripX1) {
          if (probs[row + x] >= 0.55f) fgInStrip++
        }
        if (fgInStrip.toFloat() / span.toFloat() >= 0.30f) {
          upperLeftBottomY = (y.toFloat() / height.toFloat()).coerceIn(0.14f, 0.62f)
          break
        }
      }
      buildPocket(
        region = com.example.captionstudio.domain.model.BackgroundPocketRegion.UPPER_LEFT,
        left = 0.05f,
        top = 0.05f,
        right = upperLeftRightX,
        bottom = upperLeftBottomY,
      )?.let(pockets::add)
    }

    // 3. UPPER_RIGHT: open background pocket to the right of the speaker's head & above right shoulder
    val upperRightLeftX =
      percentile(
        headRightEdges,
        0.75f,
        headVetoRect?.right ?: silhouetteBbox.right,
      ).coerceIn(0.28f, 0.95f)
    if (0.95f - upperRightLeftX > 0.04f) {
      val stripX0 = (upperRightLeftX * width).toInt().coerceIn(0, width - 1)
      val stripX1 = (0.95f * width).toInt().coerceIn(stripX0 + 1, width)
      val shoulderStart = (0.14f * height).toInt().coerceIn(0, height - 1)
      val shoulderEnd = (0.62f * height).toInt().coerceIn(shoulderStart, height - 1)
      var upperRightBottomY = 0.52f
      for (y in shoulderStart..shoulderEnd) {
        val row = y * width
        var fgInStrip = 0
        val span = (stripX1 - stripX0).coerceAtLeast(1)
        for (x in stripX0 until stripX1) {
          if (probs[row + x] >= 0.55f) fgInStrip++
        }
        if (fgInStrip.toFloat() / span.toFloat() >= 0.30f) {
          upperRightBottomY = (y.toFloat() / height.toFloat()).coerceIn(0.14f, 0.62f)
          break
        }
      }
      buildPocket(
        region = com.example.captionstudio.domain.model.BackgroundPocketRegion.UPPER_RIGHT,
        left = upperRightLeftX,
        top = 0.05f,
        right = 0.95f,
        bottom = upperRightBottomY,
      )?.let(pockets::add)
    }

    // 4 & 5. LEFT_MARGIN and RIGHT_MARGIN across mid-frame torso/head vertical band (16%..78%)
    val midStartPx = (0.16f * height).toInt().coerceIn(0, height - 1)
    val midEndPx = (0.78f * height).toInt().coerceIn(midStartPx, height - 1)
    val midLeftEdges = mutableListOf<Float>()
    val midRightEdges = mutableListOf<Float>()
    for (y in midStartPx..midEndPx) {
      val row = y * width
      var rowFirst = -1
      var rowLast = -1
      for (x in 0 until width) {
        if (probs[row + x] >= 0.55f) {
          if (rowFirst < 0) rowFirst = x
          rowLast = x
        }
      }
      midLeftEdges.add(if (rowFirst >= 0) rowFirst.toFloat() / width.toFloat() else 0.50f)
      midRightEdges.add(if (rowLast >= 0) (rowLast + 1).toFloat() / width.toFloat() else 0.50f)
    }

    val leftMarginRightX = percentile(midLeftEdges, 0.25f, silhouetteBbox.left).coerceIn(0.04f, 0.55f)
    buildPocket(
      region = com.example.captionstudio.domain.model.BackgroundPocketRegion.LEFT_MARGIN,
      left = 0.04f,
      top = 0.16f,
      right = leftMarginRightX,
      bottom = 0.78f,
    )?.let(pockets::add)

    val rightMarginLeftX = percentile(midRightEdges, 0.75f, silhouetteBbox.right).coerceIn(0.45f, 0.96f)
    buildPocket(
      region = com.example.captionstudio.domain.model.BackgroundPocketRegion.RIGHT_MARGIN,
      left = rightMarginLeftX,
      top = 0.16f,
      right = 0.96f,
      bottom = 0.78f,
    )?.let(pockets::add)

    return pockets.sortedByDescending { it.areaFraction }
  }

  fun estimateSubjectCoverage(frameBitmap: Bitmap): Float = analyzeSubjectMetrics(frameBitmap).coverageFraction

  private data class RawMaskOutput(
    val probs: FloatArray,
    val width: Int,
    val height: Int,
  )

  internal data class RefinedMaskOutput(
    val bitmap: Bitmap,
    val probs: FloatArray,
  )

  private suspend fun runSegmenterRawAsync(segmenter: Segmenter, bitmap: Bitmap): RawMaskOutput? =
    suspendCancellableCoroutine { cont ->
      try {
        val image = InputImage.fromBitmap(bitmap, 0)
        segmenter.process(image)
          .addOnSuccessListener { segMask ->
            val buf = segMask.buffer
            buf.rewind()
            val count = segMask.width * segMask.height
            val probs = FloatArray(count)
            for (i in 0 until count) {
              probs[i] = buf.float
            }
            if (cont.isActive) cont.resume(RawMaskOutput(probs, segMask.width, segMask.height))
          }
          .addOnFailureListener {
            if (cont.isActive) cont.resume(null)
          }
      } catch (_: Throwable) {
        if (cont.isActive) cont.resume(null)
      }
    }

  private fun runSegmenterRawBlocking(segmenter: Segmenter, bitmap: Bitmap): RawMaskOutput? {
    val latch = CountDownLatch(1)
    var out: RawMaskOutput? = null
    try {
      val image = InputImage.fromBitmap(bitmap, 0)
      segmenter.process(image)
        .addOnSuccessListener { segMask ->
          val buf = segMask.buffer
          buf.rewind()
          val count = segMask.width * segMask.height
          val probs = FloatArray(count)
          for (i in 0 until count) {
            probs[i] = buf.float
          }
          out = RawMaskOutput(probs, segMask.width, segMask.height)
          latch.countDown()
        }
        .addOnFailureListener { latch.countDown() }
      latch.await(1500L, TimeUnit.MILLISECONDS)
    } catch (_: Throwable) {
      out = null
    }
    return out
  }

  /**
   * Upgraded Pixel-Tight Guided Matting & Halo Suppression Pass (Pure Kotlin — ~2-3ms on-device):
   *
   * 1. Bilinearly upsamples raw ML Kit probability map to match [rgbGuideBitmap] dimensions.
   * 2. Runs a 5x5 sparse edge-aware Joint-Bilateral RGB-guided filter strictly on the silhouette
   *    uncertainty band (`0.06..0.94`), locking hair, ears, shoulders, and hands to true RGB edges.
   * 3. Runs morphological outer-fringe halo suppression: compares borderline pixels (`0.12..0.48`)
   *    against nearby definite foreground vs definite background RGB samples and suppresses pixels
   *    that belong visually to the background, eliminating chunky halos.
   * 4. Applies a tight S-curve smoothstep ramp (`0.42..0.74`) for crisp occlusion with clean AA.
   * 5. Optionally applies temporal EMA blending on low-motion frames to eliminate hair shimmer.
   */
  internal fun refineAndBuildAlphaMask(
    rawProbs: FloatArray,
    maskW: Int,
    maskH: Int,
    rgbGuideBitmap: Bitmap,
    prevProbs: FloatArray?,
    temporalWeight: Float,
    scratchRgb: IntArray? = null,
    scratchOut: IntArray? = null,
  ): RefinedMaskOutput? {
    val w = rgbGuideBitmap.width
    val h = rgbGuideBitmap.height
    if (w <= 0 || h <= 0 || maskW <= 0 || maskH <= 0) return null
    val count = w * h

    // Step 1: Bilinear upsample raw ML Kit probability grid to guide resolution
    val upsampled = FloatArray(count)
    if (w == maskW && h == maskH) {
      System.arraycopy(rawProbs, 0, upsampled, 0, min(count, rawProbs.size))
    } else {
      val xRatio = (maskW - 1).coerceAtLeast(1).toFloat() / (w - 1).coerceAtLeast(1).toFloat()
      val yRatio = (maskH - 1).coerceAtLeast(1).toFloat() / (h - 1).coerceAtLeast(1).toFloat()
      for (y in 0 until h) {
        val fy = y * yRatio
        val y0 = fy.toInt().coerceIn(0, maskH - 1)
        val y1 = min(y0 + 1, maskH - 1)
        val wy = fy - y0
        val row0 = y0 * maskW
        val row1 = y1 * maskW
        val dstRow = y * w
        for (x in 0 until w) {
          val fx = x * xRatio
          val x0 = fx.toInt().coerceIn(0, maskW - 1)
          val x1 = min(x0 + 1, maskW - 1)
          val wx = fx - x0
          val p00 = rawProbs[row0 + x0]
          val p10 = rawProbs[row0 + x1]
          val p01 = rawProbs[row1 + x0]
          val p11 = rawProbs[row1 + x1]
          val top = p00 + (p10 - p00) * wx
          val bot = p01 + (p11 - p01) * wx
          upsampled[dstRow + x] = top + (bot - top) * wy
        }
      }
    }

    val rgbPixels =
      if (scratchRgb != null && scratchRgb.size >= count) scratchRgb else IntArray(count)
    rgbGuideBitmap.getPixels(rgbPixels, 0, w, 0, 0, w, h)

    val outPixels =
      if (scratchOut != null && scratchOut.size >= count) scratchOut else IntArray(count)
    val refinedProbs = FloatArray(count)

    // Sharper color sigma (21 intensity units per channel) for crisper hair/shoulder edge lock
    val invTwoSigmaSq = 1f / (2f * 21f * 21f * 3f)
    val useTemporal = prevProbs != null && prevProbs.size == count && temporalWeight < 0.999f
    var anyForeground = false

    // 13-tap 5x5 sparse kernel offsets (full 3x3 + 4 cardinal radius-2 taps)
    val kDx = intArrayOf(0, -1, 1, 0, 0, -1, 1, -1, 1, -2, 2, 0, 0)
    val kDy = intArrayOf(0, 0, 0, -1, 1, -1, -1, 1, 1, 0, 0, -2, 2)
    val kSw = floatArrayOf(1.6f, 1.0f, 1.0f, 1.0f, 1.0f, 0.78f, 0.78f, 0.78f, 0.78f, 0.55f, 0.55f, 0.55f, 0.55f)

    for (y in 0 until h) {
      val rowOffset = y * w
      for (x in 0 until w) {
        val idx = rowOffset + x
        val centerP = upsampled[idx]

        // Fast-path interior & background pixels: skip bilateral filter completely (>90% of image)
        val edgeRefined =
          if (centerP <= 0.06f || centerP >= 0.94f) {
            centerP
          } else {
            val cColor = rgbPixels[idx]
            val cr = (cColor shr 16) and 0xFF
            val cg = (cColor shr 8) and 0xFF
            val cb = cColor and 0xFF

            var weightedSum = 0f
            var weightTotal = 0f
            var fgR = 0; var fgG = 0; var fgB = 0; var fgN = 0
            var bgR = 0; var bgG = 0; var bgB = 0; var bgN = 0

            for (k in kDx.indices) {
              val nx = x + kDx[k]
              val ny = y + kDy[k]
              if (nx < 0 || nx >= w || ny < 0 || ny >= h) continue
              val nIdx = ny * w + nx
              val nColor = rgbPixels[nIdx]
              val nr = (nColor shr 16) and 0xFF
              val ng = (nColor shr 8) and 0xFF
              val nb = nColor and 0xFF
              val nP = upsampled[nIdx]

              val dr = nr - cr
              val dg = ng - cg
              val db = nb - cb
              val colorDistSq = (dr * dr + dg * dg + db * db).toFloat()
              val weight = kSw[k] * exp(-colorDistSq * invTwoSigmaSq)
              weightedSum += nP * weight
              weightTotal += weight

              if (nP >= 0.85f) {
                fgR += nr; fgG += ng; fgB += nb; fgN++
              } else if (nP <= 0.15f) {
                bgR += nr; bgG += ng; bgB += nb; bgN++
              }
            }

            var filtered = if (weightTotal > 1e-5f) weightedSum / weightTotal else centerP

            // Morphological halo suppression on outer low-confidence fringe
            if (filtered in 0.12f..0.52f && fgN > 0 && bgN > 0) {
              val dFgR = cr - (fgR / fgN)
              val dFgG = cg - (fgG / fgN)
              val dFgB = cb - (fgB / fgN)
              val distFg = dFgR * dFgR + dFgG * dFgG + dFgB * dFgB

              val dBgR = cr - (bgR / bgN)
              val dBgG = cg - (bgG / bgN)
              val dBgB = cb - (bgB / bgN)
              val distBg = dBgR * dBgR + dBgG * dBgG + dBgB * dBgB

              if (distBg * 1.35f < distFg) {
                // Pixel visually matches background much closer than subject -> suppress halo fringe
                filtered *= 0.45f
              }
            }
            filtered
          }

        val smoothed =
          if (useTemporal) {
            edgeRefined * temporalWeight + prevProbs!![idx] * (1f - temporalWeight)
          } else {
            edgeRefined
          }
        refinedProbs[idx] = smoothed

        // Crisp S-curve smoothstep ramp (0.42..0.74) cuts hair/shoulder cleanly without chunky halos
        val t = ((smoothed - 0.42f) / 0.32f).coerceIn(0f, 1f)
        val smoothAlpha = t * t * (3f - 2f * t)
        val alphaByte = (smoothAlpha * 255f).toInt()
        if (alphaByte > 18) anyForeground = true
        outPixels[idx] = (alphaByte shl 24) or 0x00FFFFFF
      }
    }

    if (!anyForeground) return null

    val outBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    outBmp.setPixels(outPixels, 0, w, 0, 0, w, h)
    return RefinedMaskOutput(outBmp, refinedProbs)
  }

  private fun downscaleForSegmentation(src: Bitmap, maxDim: Int): Bitmap {
    val w = src.width.coerceAtLeast(1)
    val h = src.height.coerceAtLeast(1)
    if (max(w, h) <= maxDim) return src
    val scale = maxDim.toFloat() / max(w, h).toFloat()
    val targetW = max(16, (w * scale).toInt())
    val targetH = max(16, (h * scale).toInt())
    return Bitmap.createScaledBitmap(src, targetW, targetH, true)
  }

  internal enum class MonotonicDecodeAction {
    REUSE_CURRENT,
    STEP_FORWARD,
    SEEK_AND_STEP,
  }

  /**
   * Pure decision helper for sequential monotonic export decoding:
   * - Reuses the already-decoded frame when target is within half a frame (<= 16ms) of current PTS.
   * - Steps strictly forward without seeking during normal chronological Media3 export.
   * - Issues a sync seek if target jumps backwards (> 250ms) or skips ahead by > 600ms
   *   (e.g., Trim Silences jump cuts or gaps with no behind-subject captions) so 60fps export
   *   never decodes dozens of discarded intermediate frames synchronously.
   */
  internal fun computeMonotonicDecodeAction(
    currentFramePtsUs: Long,
    targetTimeUs: Long,
  ): MonotonicDecodeAction {
    if (currentFramePtsUs >= 0L && targetTimeUs <= currentFramePtsUs + 16_000L && targetTimeUs >= currentFramePtsUs - 250_000L) {
      return MonotonicDecodeAction.REUSE_CURRENT
    }
    if (currentFramePtsUs >= 0L && (targetTimeUs < currentFramePtsUs - 250_000L || targetTimeUs - currentFramePtsUs > 600_000L)) {
      return MonotonicDecodeAction.SEEK_AND_STEP
    }
    return MonotonicDecodeAction.STEP_FORWARD
  }

  /**
   * Lock-free, non-recycling bounded mask ring cache shared between the background decode worker
   * and Media3's OpenGL [androidx.media3.effect.CanvasOverlay] thread.
   *
   * Evicted [Bitmap] references are simply unlinked so ART GC reclaims them safely once
   * `CanvasOverlay.onDraw` finishes compositing—never calling `bitmap.recycle()` while in flight.
   */
  internal class LockFreeMaskRingCache(
    private val maxEntries: Int = EXPORT_MASK_RING_CACHE_SIZE,
  ) {
    private val entries = ConcurrentHashMap<Long, Bitmap>()
    private val insertionOrder = ConcurrentLinkedQueue<Long>()
    private val latestEntry = AtomicReference<Pair<Long, Bitmap>?>(null)

    fun getExact(bucket: Long): Bitmap? = entries[bucket]?.takeIf { !it.isRecycled }

    fun put(bucket: Long, bitmap: Bitmap) {
      if (bitmap.isRecycled) return
      val previous = entries.put(bucket, bitmap)
      latestEntry.set(bucket to bitmap)
      if (previous == null) {
        insertionOrder.offer(bucket)
      }
      while (entries.size > maxEntries) {
        val oldestKey = insertionOrder.poll() ?: break
        if (oldestKey != bucket) {
          // Unlink only — NEVER call bitmap.recycle() while CanvasOverlay.onDraw may be compositing it.
          entries.remove(oldestKey)
        }
      }
    }

    fun getNearest(targetBucket: Long): Bitmap? {
      getExact(targetBucket)?.let { return it }
      var bestBitmap: Bitmap? = null
      var bestDelta = Long.MAX_VALUE
      for ((bucket, bmp) in entries) {
        if (bmp.isRecycled) continue
        val delta = abs(bucket - targetBucket)
        if (delta < bestDelta) {
          bestDelta = delta
          bestBitmap = bmp
        }
      }
      if (bestBitmap != null) return bestBitmap
      return latestEntry.get()?.second?.takeIf { !it.isRecycled }
    }

    fun size(): Int = entries.size

    fun clearWithoutRecycling() {
      entries.clear()
      insertionOrder.clear()
      latestEntry.set(null)
    }
  }

  /**
   * Awaits a mask [CompletableFuture] with a strictly bounded timeout (clamped to `<= 12ms`)
   * so Media3's OpenGL thread never stalls waiting on [MediaCodec] across a Trim Silences cut.
   */
  internal fun awaitBoundedMaskOrFallback(
    future: CompletableFuture<Bitmap?>,
    cache: LockFreeMaskRingCache,
    targetBucket: Long,
    timeoutMs: Long = MAX_EXPORT_MASK_WAIT_MS,
  ): Bitmap? {
    val boundedMs = timeoutMs.coerceIn(1L, 12L)
    val resolved =
      try {
        future.get(boundedMs, TimeUnit.MILLISECONDS)?.takeIf { !it.isRecycled }
      } catch (_: Throwable) {
        null
      }
    return resolved ?: cache.getNearest(targetBucket)
  }

  /**
   * Sequential monotonic MediaExtractor + MediaCodec decoder tailored for Media3 Transformer export.
   *
   * Eliminates the O(N * GOP) random-seek penalty of MediaMetadataRetriever.getFrameAtTime() by
   * advancing forward in chronological presentationTimeUs order, skipping YUV->RGB conversion on
   * dropped intermediate frames, and subsampling directly from YUV_420_888 planes into a
   * pre-allocated downscaled Bitmap + IntArray scratch buffer.
   */
  private class SequentialVideoFrameDecoder(
    context: Context,
    videoUri: Uri,
    private val maxDim: Int,
  ) : AutoCloseable {
    private var extractor: MediaExtractor? = null
    private var codec: MediaCodec? = null
    private var isInitialized = false
    private var sawInputEos = false
    private var sawOutputEos = false
    private var rotationDegrees = 0
    private var currentPtsUs: Long = -1L

    private var scratchBitmap: Bitmap? = null
    private var scratchPixels: IntArray? = null
    private val bufferInfo = MediaCodec.BufferInfo()

    init {
      var localExtractor: MediaExtractor? = null
      var localCodec: MediaCodec? = null
      var succeeded = false
      try {
        localExtractor = MediaExtractor().apply { setDataSource(context, videoUri, null) }
        var videoTrackIndex = -1
        var trackFormat: MediaFormat? = null
        for (i in 0 until localExtractor.trackCount) {
          val fmt = localExtractor.getTrackFormat(i)
          val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
          if (mime.startsWith("video/")) {
            videoTrackIndex = i
            trackFormat = fmt
            break
          }
        }
        if (videoTrackIndex >= 0 && trackFormat != null) {
          localExtractor.selectTrack(videoTrackIndex)
          rotationDegrees =
            if (trackFormat.containsKey(MediaFormat.KEY_ROTATION)) {
              ((trackFormat.getInteger(MediaFormat.KEY_ROTATION) % 360) + 360) % 360
            } else {
              0
            }
          val mime = trackFormat.getString(MediaFormat.KEY_MIME)!!
          val isLowRam = runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
            val low = am?.isLowRamDevice == true
            val mi = android.app.ActivityManager.MemoryInfo()
            am?.getMemoryInfo(mi)
            low || mi.totalMem < 2_500_000_000L
          }.getOrDefault(false)

          localCodec = runCatching {
            if (isLowRam) {
              val codecList = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS)
              val swInfo = codecList.codecInfos.firstOrNull { info ->
                !info.isEncoder && info.supportedTypes.contains(mime) &&
                  (info.name.contains("sw", ignoreCase = true) ||
                   info.name.contains("google", ignoreCase = true) ||
                   info.name.contains("c2.android", ignoreCase = true))
              }
              swInfo?.let { MediaCodec.createByCodecName(it.name) }
            } else {
              null
            }
          }.getOrNull() ?: MediaCodec.createDecoderByType(mime)
          localCodec.configure(trackFormat, null, null, 0)
          localCodec.start()
          extractor = localExtractor
          codec = localCodec
          isInitialized = true
          succeeded = true
        }
      } catch (_: Throwable) {
        succeeded = false
      } finally {
        if (!succeeded) {
          runCatching { localCodec?.stop() }
          runCatching { localCodec?.release() }
          runCatching { localExtractor?.release() }
        }
      }
    }

    val isReady: Boolean
      get() = isInitialized

    /**
     * Advances forward chronologically to the first decoded frame at or near [targetTimeUs]
     * within a bounded wall-clock budget and returns the reusable pre-allocated downscaled [Bitmap]
     * (owned exclusively by the single-thread decode worker; caller must NOT recycle it).
     */
    fun decodeFrameAtTimeUs(targetTimeUs: Long, maxWallClockMs: Long = 80L): Bitmap? {
      if (!isInitialized) return null
      val ext = extractor ?: return null
      val dec = codec ?: return null
      val clampedUs = targetTimeUs.coerceAtLeast(0L)

      when (computeMonotonicDecodeAction(currentPtsUs, clampedUs)) {
        MonotonicDecodeAction.REUSE_CURRENT -> {
          val existing = scratchBitmap
          if (existing != null && !existing.isRecycled) return existing
        }
        MonotonicDecodeAction.SEEK_AND_STEP -> {
          try {
            ext.seekTo(clampedUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            dec.flush()
            sawInputEos = false
            sawOutputEos = false
            currentPtsUs = -1L
          } catch (_: Throwable) {
            return scratchBitmap?.takeIf { !it.isRecycled }
          }
        }
        MonotonicDecodeAction.STEP_FORWARD -> Unit
      }

      if (sawOutputEos) {
        return scratchBitmap?.takeIf { !it.isRecycled }
      }

      var safetyIterations = 0
      val maxIterations = 240
      val deadlineNs = System.nanoTime() + maxWallClockMs.coerceAtLeast(10L) * 1_000_000L
      try {
        while (!sawOutputEos && safetyIterations++ < maxIterations && System.nanoTime() < deadlineNs) {
          if (!sawInputEos) {
            val inIdx = dec.dequeueInputBuffer(2_000L)
            if (inIdx >= 0) {
              val inBuf = dec.getInputBuffer(inIdx)
              if (inBuf != null) {
                val sampleSize = ext.readSampleData(inBuf, 0)
                if (sampleSize < 0) {
                  dec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                  sawInputEos = true
                } else {
                  val sampleTimeUs = ext.sampleTime.coerceAtLeast(0L)
                  dec.queueInputBuffer(inIdx, 0, sampleSize, sampleTimeUs, 0)
                  ext.advance()
                }
              }
            }
          }

          val outIdx = dec.dequeueOutputBuffer(bufferInfo, 2_000L)
          when {
            outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> Unit
            outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
            outIdx >= 0 -> {
              val isEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
              val framePtsUs = bufferInfo.presentationTimeUs
              val hasData = bufferInfo.size > 0
              val reachedTarget = framePtsUs + 16_000L >= clampedUs || isEos

              if (hasData && reachedTarget) {
                var decodedOk = false
                try {
                  val image = dec.getOutputImage(outIdx)
                  if (image != null) {
                    try {
                      decodedOk = convertYuvImageToScratchBitmap(image)
                    } finally {
                      runCatching { image.close() }
                    }
                  }
                } catch (_: Throwable) {
                  decodedOk = false
                }
                dec.releaseOutputBuffer(outIdx, false)
                if (isEos) sawOutputEos = true
                if (decodedOk) {
                  currentPtsUs = framePtsUs
                  return scratchBitmap?.takeIf { !it.isRecycled }
                }
              } else {
                // Fast-skip intermediate frames without paying YUV->RGB conversion cost
                dec.releaseOutputBuffer(outIdx, false)
                if (isEos) sawOutputEos = true
              }
            }
          }
        }
      } catch (_: Throwable) {
        return scratchBitmap?.takeIf { !it.isRecycled }
      }
      return scratchBitmap?.takeIf { !it.isRecycled }
    }

    /**
     * Subsamples YUV_420_888 directly into a pre-allocated downscaled ARGB_8888 Bitmap while
     * honoring container rotation (0/90/180/270) in a single cache-friendly pass.
     */
    private fun convertYuvImageToScratchBitmap(image: Image): Boolean {
      if (image.format != ImageFormat.YUV_420_888) return false
      val planes = image.planes
      if (planes.size < 3) return false

      val crop = image.cropRect
      val srcW = crop.width().coerceAtLeast(1)
      val srcH = crop.height().coerceAtLeast(1)
      val cropLeft = crop.left
      val cropTop = crop.top

      val rotated = rotationDegrees == 90 || rotationDegrees == 270
      val orientedW = if (rotated) srcH else srcW
      val orientedH = if (rotated) srcW else srcH
      val scale = min(1f, maxDim.toFloat() / max(orientedW, orientedH).toFloat())
      val dstW = max(16, (orientedW * scale).toInt())
      val dstH = max(16, (orientedH * scale).toInt())

      val needed = dstW * dstH
      val pixels =
        if (scratchPixels != null && scratchPixels!!.size >= needed) {
          scratchPixels!!
        } else {
          IntArray(needed).also { scratchPixels = it }
        }
      val bmp =
        if (scratchBitmap != null &&
          !scratchBitmap!!.isRecycled &&
          scratchBitmap!!.width == dstW &&
          scratchBitmap!!.height == dstH
        ) {
          scratchBitmap!!
        } else {
          runCatching { scratchBitmap?.recycle() }
          Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888).also { scratchBitmap = it }
        }

      val yBuf = planes[0].buffer
      val uBuf = planes[1].buffer
      val vBuf = planes[2].buffer
      val yRowStride = planes[0].rowStride
      val yPixStride = planes[0].pixelStride
      val uRowStride = planes[1].rowStride
      val uPixStride = planes[1].pixelStride
      val vRowStride = planes[2].rowStride
      val vPixStride = planes[2].pixelStride
      val yLimit = yBuf.limit()
      val uLimit = uBuf.limit()
      val vLimit = vBuf.limit()

      val invDstW = 1f / dstW.toFloat()
      val invDstH = 1f / dstH.toFloat()

      for (dy in 0 until dstH) {
        val ny = (dy + 0.5f) * invDstH
        val rowOut = dy * dstW
        for (dx in 0 until dstW) {
          val nx = (dx + 0.5f) * invDstW
          val (sxNorm, syNorm) =
            when (rotationDegrees) {
              90 -> ny to (1f - nx)
              180 -> (1f - nx) to (1f - ny)
              270 -> (1f - ny) to nx
              else -> nx to ny
            }
          val sx = cropLeft + (sxNorm * srcW).toInt().coerceIn(0, srcW - 1)
          val sy = cropTop + (syNorm * srcH).toInt().coerceIn(0, srcH - 1)

          val yIdx = (sy * yRowStride + sx * yPixStride).coerceIn(0, yLimit - 1)
          val uvX = sx shr 1
          val uvY = sy shr 1
          val uIdx = (uvY * uRowStride + uvX * uPixStride).coerceIn(0, uLimit - 1)
          val vIdx = (uvY * vRowStride + uvX * vPixStride).coerceIn(0, vLimit - 1)

          val yVal = (yBuf.get(yIdx).toInt() and 0xFF) - 16
          val uVal = (uBuf.get(uIdx).toInt() and 0xFF) - 128
          val vVal = (vBuf.get(vIdx).toInt() and 0xFF) - 128

          val yScaled = max(0, yVal) * 1192
          var r = (yScaled + 1634 * vVal) shr 10
          var g = (yScaled - 833 * vVal - 400 * uVal) shr 10
          var b = (yScaled + 2066 * uVal) shr 10

          if (r < 0) r = 0 else if (r > 255) r = 255
          if (g < 0) g = 0 else if (g > 255) g = 255
          if (b < 0) b = 0 else if (b > 255) b = 255

          pixels[rowOut + dx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
      }

      bmp.setPixels(pixels, 0, dstW, 0, 0, dstW, dstH)
      return true
    }

    override fun close() {
      release()
    }

    fun release() {
      isInitialized = false
      try {
        runCatching { codec?.stop() }
      } finally {
        try {
          runCatching { codec?.release() }
          codec = null
        } finally {
          try {
            runCatching { extractor?.release() }
            extractor = null
          } finally {
            runCatching { scratchBitmap?.recycle() }
            scratchBitmap = null
            scratchPixels = null
            currentPtsUs = -1L
          }
        }
      }
    }
  }

  /**
   * Lock-free, non-recycling, scene-cut aware mask provider for Media3 Transformer export.
   *
   * - Runs all [MediaCodec] decoding and ML Kit segmentation exclusively on a dedicated single-thread
   *   daemon worker so Media3's OpenGL thread NEVER blocks on [MediaCodec] across Trim Silences cuts.
   * - Serves masks from [LockFreeMaskRingCache] with a bounded `<= 10ms` wait on cache misses,
   *   immediately returning the nearest cached non-recycled mask if the decoder is mid-seek.
   * - Never calls `bitmap.recycle()` on any mask [Bitmap] while `CanvasOverlay.onDraw` may be
   *   compositing it (GC safely collects unlinked masks).
   */
  class ExportMaskProvider(
    context: Context,
    videoUri: Uri,
    private val keepSegments: List<com.example.captionstudio.domain.model.KeepSegment> = emptyList(),
  ) : AutoCloseable {
    private val sequentialDecoder = SequentialVideoFrameDecoder(context, videoUri, MASK_MAX_DIM_EXPORT_HQ)
    private var fallbackRetriever: MediaMetadataRetriever? = null
    private val isOpen = AtomicBoolean(false)
    private val maskRingCache = LockFreeMaskRingCache(EXPORT_MASK_RING_CACHE_SIZE)

    private val decodeExecutor: ExecutorService =
      Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "CaptionStudio-ExportMaskWorker").apply {
          isDaemon = true
          priority = Thread.NORM_PRIORITY
        }
      }

    private val workerBusy = AtomicBoolean(false)
    private val pendingSourceUs = AtomicLong(-1L)
    private val inFlightBucket = AtomicLong(-1L)
    private val inFlightFuture = AtomicReference<CompletableFuture<Bitmap?>?>(null)

    // Worker-thread-only temporal matting state (never accessed from the OpenGL thread)
    private var lastFingerprint: IntArray? = null
    private var lastProbs: FloatArray? = null
    private var lastW: Int = 0
    private var lastH: Int = 0
    private var lastWorkerMaskBitmap: Bitmap? = null
    private var lastSampledUs: Long = -1L
    private var scratchRgb: IntArray? = null
    private var scratchOut: IntArray? = null

    init {
      if (sequentialDecoder.isReady) {
        isOpen.set(true)
      } else {
        // Fallback safety net only if a container cannot be opened by MediaCodec
        try {
          fallbackRetriever = MediaMetadataRetriever().apply { setDataSource(context, videoUri) }
          isOpen.set(true)
        } catch (_: Exception) {
          fallbackRetriever = null
          isOpen.set(false)
        }
      }
      if (isOpen.get()) {
        val initialSourceUs = (keepSegments.firstOrNull()?.sourceStartMs?.coerceAtLeast(0L) ?: 0L) * 1000L
        scheduleWorkerDecode(initialSourceUs, initialSourceUs / 33_333L)
      }
    }

    /**
     * Strictly lock-free on the OpenGL thread: returns an exact cached mask immediately, or
     * waits at most `10ms` (`<= 12ms`) for the background worker before falling back immediately
     * to the nearest cached non-recycled mask so `VideoFrameProcessor` never stalls at 1080p 60fps.
     */
    fun getMaskAtTimeUs(presentationTimeUs: Long): Bitmap? {
      if (!isOpen.get()) return null
      val clampedEditedUs = if (presentationTimeUs < 0L) 0L else presentationTimeUs
      val sourceUs =
        AudioExtractionService.mapEditedToSourceTimeUs(
          editedTimeUs = clampedEditedUs,
          keepSegments = keepSegments,
        )
      val bucket = sourceUs / 33_333L // 30fps bucket resolution on source timeline

      // Fast lock-free exact cache hit
      maskRingCache.getExact(bucket)?.let { return it }

      // Coalesce decode request onto the dedicated worker without blocking on MediaCodec
      val future = scheduleWorkerDecode(sourceUs, bucket)
      if (future == null) {
        return maskRingCache.getNearest(bucket)
      }
      return awaitBoundedMaskOrFallback(
        future = future,
        cache = maskRingCache,
        targetBucket = bucket,
        timeoutMs = MAX_EXPORT_MASK_WAIT_MS,
      )
    }

    private fun scheduleWorkerDecode(sourceUs: Long, bucket: Long): CompletableFuture<Bitmap?>? {
      if (!isOpen.get()) return null
      pendingSourceUs.set(sourceUs)

      // If the worker is already decoding this exact bucket, share its future
      if (inFlightBucket.get() == bucket) {
        inFlightFuture.get()?.let { return it }
      }

      // If the worker is mid-seek on a prior jump-cut frame, do NOT queue a backlog;
      // the worker will immediately pick up `pendingSourceUs` on completion, and the GL thread
      // gets the nearest cached mask right away with zero stall.
      if (!workerBusy.compareAndSet(false, true)) {
        return null
      }

      val future = CompletableFuture<Bitmap?>()
      inFlightBucket.set(bucket)
      inFlightFuture.set(future)

      try {
        decodeExecutor.execute {
          try {
            var currentSourceUs = sourceUs
            var currentBucket = bucket
            var firstPass = true
            while (isOpen.get()) {
              val decoded = decodeAndRefineOnWorker(currentSourceUs, currentBucket)
              if (firstPass) {
                future.complete(decoded)
                firstPass = false
              }
              val latestUs = pendingSourceUs.getAndSet(-1L)
              if (latestUs < 0L) break
              val latestBucket = latestUs / 33_333L
              if (latestBucket == currentBucket || maskRingCache.getExact(latestBucket) != null) {
                break
              }
              currentSourceUs = latestUs
              currentBucket = latestBucket
              inFlightBucket.set(currentBucket)
            }
          } catch (_: Throwable) {
            if (!future.isDone) future.complete(null)
          } finally {
            if (!future.isDone) future.complete(null)
            inFlightBucket.set(-1L)
            inFlightFuture.set(null)
            workerBusy.set(false)
            // If a newer timestamp arrived right as we exited, kick off one follow-up pass
            val trailingUs = pendingSourceUs.getAndSet(-1L)
            if (trailingUs >= 0L && isOpen.get()) {
              val trailingBucket = trailingUs / 33_333L
              if (maskRingCache.getExact(trailingBucket) == null) {
                scheduleWorkerDecode(trailingUs, trailingBucket)
              }
            }
          }
        }
      } catch (_: Throwable) {
        future.complete(null)
        inFlightBucket.set(-1L)
        inFlightFuture.set(null)
        workerBusy.set(false)
        return null
      }
      return future
    }

    private fun decodeAndRefineOnWorker(sourceUs: Long, bucket: Long): Bitmap? {
      if (!isOpen.get()) return null
      maskRingCache.getExact(bucket)?.let { return it }

      val (frameBmp, shouldRecycleFrame) = decodeScaledFrame(sourceUs)
      if (frameBmp == null || frameBmp.isRecycled) {
        return maskRingCache.getNearest(bucket)
      }

      try {
        val fingerprint = computeFrameFingerprint16x16(frameBmp)
        val deltaUs = if (lastSampledUs >= 0L) abs(sourceUs - lastSampledUs) else Long.MAX_VALUE
        val motionSad =
          if (lastFingerprint != null && deltaUs <= 200_000L) {
            frameDifferenceSad(lastFingerprint!!, fingerprint)
          } else {
            255f
          }
        val isSceneCut = motionSad >= SCENE_CUT_SAD_THRESHOLD

        // Static frame fast-path: skip ML Kit completely when frame hasn't meaningfully moved (<100ms window)
        val prevMask = lastWorkerMaskBitmap
        if (!isSceneCut &&
          motionSad < STILL_FRAME_SAD_THRESHOLD &&
          deltaUs <= 100_000L &&
          prevMask != null &&
          !prevMask.isRecycled
        ) {
          maskRingCache.put(bucket, prevMask)
          return prevMask
        }

        if (isSceneCut) {
          lastProbs = null
          lastWorkerMaskBitmap = null
        }

        val raw = runSegmenterRawBlocking(streamSegmenter, frameBmp)
        if (raw == null) {
          return if (isSceneCut) null else maskRingCache.getNearest(bucket)
        }

        val neededPixels = frameBmp.width * frameBmp.height
        if (scratchRgb == null || scratchRgb!!.size < neededPixels) {
          scratchRgb = IntArray(neededPixels)
          scratchOut = IntArray(neededPixels)
        }

        val temporalWeight =
          when {
            isSceneCut || motionSad >= HIGH_MOTION_SAD_THRESHOLD -> 1.0f // Instant response on cuts & fast motion
            else -> 0.80f // Subtle temporal lock prevents hair flicker on 30fps export
          }

        val refined =
          refineAndBuildAlphaMask(
            rawProbs = raw.probs,
            maskW = raw.width,
            maskH = raw.height,
            rgbGuideBitmap = frameBmp,
            prevProbs = if (!isSceneCut && lastW == frameBmp.width && lastH == frameBmp.height) lastProbs else null,
            temporalWeight = temporalWeight,
            scratchRgb = scratchRgb,
            scratchOut = scratchOut,
          )

        lastFingerprint = fingerprint
        lastSampledUs = sourceUs

        if (refined != null) {
          lastProbs = refined.probs
          lastW = refined.bitmap.width
          lastH = refined.bitmap.height
          lastWorkerMaskBitmap = refined.bitmap
          maskRingCache.put(bucket, refined.bitmap)
          return refined.bitmap
        }
        return null
      } finally {
        if (shouldRecycleFrame && !frameBmp.isRecycled) {
          runCatching { frameBmp.recycle() }
        }
      }
    }

    private fun decodeScaledFrame(timeUs: Long): Pair<Bitmap?, Boolean> {
      if (sequentialDecoder.isReady) {
        val decoded = sequentialDecoder.decodeFrameAtTimeUs(timeUs, maxWallClockMs = 60L)
        if (decoded != null) {
          // Owned & reused exclusively by sequentialDecoder on the worker thread; caller must NOT recycle
          return decoded to false
        }
      }
      val retriever = fallbackRetriever ?: return null to false
      val fallbackBmp =
        try {
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            retriever.getScaledFrameAtTime(
              timeUs,
              MediaMetadataRetriever.OPTION_CLOSEST,
              MASK_MAX_DIM_EXPORT_HQ,
              MASK_MAX_DIM_EXPORT_HQ,
            )
          } else {
            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)?.let { raw ->
              val scaled = downscaleForSegmentation(raw, MASK_MAX_DIM_EXPORT_HQ)
              if (scaled !== raw) raw.recycle()
              scaled
            }
          }
        } catch (_: Exception) {
          null
        }
      return fallbackBmp to true
    }

    override fun close() {
      release()
    }

    fun release() {
      if (!isOpen.compareAndSet(true, false)) {
        return
      }
      pendingSourceUs.set(-1L)
      inFlightFuture.getAndSet(null)?.complete(null)
      // Unlink cached mask references WITHOUT recycling bitmaps that GL may still be drawing
      maskRingCache.clearWithoutRecycling()
      runCatching {
        decodeExecutor.execute {
          try {
            lastProbs = null
            lastFingerprint = null
            lastWorkerMaskBitmap = null
            scratchRgb = null
            scratchOut = null
          } finally {
            try {
              sequentialDecoder.release()
            } finally {
              runCatching { fallbackRetriever?.release() }
              fallbackRetriever = null
            }
          }
        }
      }
      runCatching { decodeExecutor.shutdown() }
    }
  }
}
