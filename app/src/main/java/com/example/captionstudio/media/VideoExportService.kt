package com.example.captionstudio.media

import android.content.ContentValues
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PorterDuff
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.CanvasOverlay
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.example.captionstudio.domain.model.CaptionComposition
import com.example.captionstudio.domain.model.ExportPreferences
import com.example.captionstudio.domain.model.ExportResolution
import com.example.captionstudio.domain.model.FaceAnchorSample
import com.example.captionstudio.domain.model.KeepSegment
import com.example.captionstudio.engine.KineticCompositionRenderer
import com.example.captionstudio.presets.PresetCatalog
import java.io.File
import java.io.FileInputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface ExportUiState {
  data object Idle : ExportUiState
  data class Exporting(val progressPercent: Int, val stageLabel: String) : ExportUiState
  data class Completed(
    val galleryUri: Uri,
    val fileName: String,
    val fileSizeBytes: Long,
    val verifiedDurationMs: Long,
    val hasAudio: Boolean,
  ) : ExportUiState

  data class Failed(val message: String) : ExportUiState
}

class VideoExportService(private val context: Context) {

  companion object {
    /**
     * Safely clamps Media3 presentation timestamps so [C.TIME_UNSET] or negative timestamps
     * emitted near GOP trim boundaries never reach [KineticCompositionRenderer] or
     * [SubjectMaskProcessor].
     */
    internal fun clampPresentationTimeUs(presentationTimeUs: Long): Long {
      return if (presentationTimeUs == C.TIME_UNSET || presentationTimeUs < 0L) 0L else presentationTimeUs
    }

    internal fun computeTargetDimensions(
      aspectWidth: Float,
      aspectHeight: Float,
      shortEdgePx: Int,
    ): Pair<Int, Int> {
      val safeShort = ((shortEdgePx.coerceAtLeast(360) + 1) / 2) * 2
      val rawW: Int
      val rawH: Int
      when {
        aspectWidth > aspectHeight -> {
          rawW = ((safeShort * aspectWidth) / aspectHeight.coerceAtLeast(1f)).toInt()
          rawH = safeShort
        }
        aspectWidth < aspectHeight -> {
          rawW = safeShort
          rawH = ((safeShort * aspectHeight) / aspectWidth.coerceAtLeast(1f)).toInt()
        }
        else -> {
          rawW = safeShort
          rawH = safeShort
        }
      }
      val evenW = (rawW / 2) * 2
      val evenH = (rawH / 2) * 2
      return evenW.coerceAtLeast(360) to evenH.coerceAtLeast(360)
    }
  }

  private val _state = MutableStateFlow<ExportUiState>(ExportUiState.Idle)
  val state: StateFlow<ExportUiState> = _state.asStateFlow()

  private val maskLock = Any()
  private val exportIoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  @Volatile private var activePrepJob: Job? = null
  @Volatile private var activeTransformer: Transformer? = null
  @Volatile private var activeTempFile: File? = null
  @Volatile private var activeMaskProvider: SubjectMaskProcessor.ExportMaskProvider? = null
  @Volatile private var exportSessionToken: Long = 0L
  private val mainHandler = Handler(Looper.getMainLooper())
  private var progressRunnable: Runnable? = null

  private fun releaseActiveMaskProvider() {
    val provider =
      synchronized(maskLock) {
        val current = activeMaskProvider
        activeMaskProvider = null
        current
      }
    runCatching { provider?.release() }
  }

  @OptIn(UnstableApi::class)
  fun startExport(
    videoUri: Uri,
    compositions: List<CaptionComposition>,
    presetId: String,
    exportPrefs: ExportPreferences,
    outputTitle: String,
    faceAnchorSamples: List<FaceAnchorSample> = emptyList(),
    audioEnergyEnvelope10ms: FloatArray? = null,
    keepSegments: List<KeepSegment> = emptyList(),
  ) {
    if (videoUri == Uri.EMPTY) {
      _state.value = ExportUiState.Failed("Import a video before exporting an MP4 file.")
      return
    }

    cancelExport()
    val sessionToken = System.nanoTime()
    exportSessionToken = sessionToken

    val preset = PresetCatalog.findById(presetId)
    val renderer = KineticCompositionRenderer(context)
    val safeName =
      outputTitle.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "CaptionStudio" } +
        "_${System.currentTimeMillis()}.mp4"
    val tempOutFile = File(context.cacheDir, "export_$safeName")
    if (tempOutFile.exists()) tempOutFile.delete()
    activeTempFile = tempOutFile

    val needsSubjectMask = compositions.any { it.hasBehindSubjectElements() }
    val preResolvedEnvelope =
      audioEnergyEnvelope10ms ?: AudioExtractionService.getCachedNormalizedEnvelope(videoUri.toString())

    _state.value = ExportUiState.Exporting(0, "Preparing hardware video pipeline...")

    val launchTransformer: (FloatArray?) -> Unit = { resolvedEnvelope ->
      mainHandler.post {
        if (exportSessionToken != sessionToken) {
          runCatching { tempOutFile.delete() }
          return@post
        }
        val validKeepSegments =
          keepSegments
            .filter { it.sourceStartMs >= 0L && it.sourceEndMs > it.sourceStartMs + 40L }
            .sortedBy { it.sourceStartMs }
        val maskProvider =
          if (needsSubjectMask) {
            SubjectMaskProcessor.ExportMaskProvider(context, videoUri, validKeepSegments)
          } else {
            null
          }
        synchronized(maskLock) {
          activeMaskProvider = maskProvider
        }
        var startedSuccessfully = false
        try {
          val isLowRam = runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
            val low = am?.isLowRamDevice == true
            val mi = android.app.ActivityManager.MemoryInfo()
            am?.getMemoryInfo(mi)
            low || mi.totalMem < 2_500_000_000L
          }.getOrDefault(false)

          val effectiveResolution =
            if (isLowRam && (exportPrefs.resolution == ExportResolution.RES_1080P || exportPrefs.resolution == ExportResolution.RES_SOURCE)) {
              ExportResolution.RES_720P
            } else {
              exportPrefs.resolution
            }

          val canvasOverlay =
            object : CanvasOverlay(/* useInputFrameSize = */ true) {
              private var width = 1080
              private var height = 1920

              override fun configure(videoSize: Size) {
                super.configure(videoSize)
                width = videoSize.width.coerceAtLeast(1)
                height = videoSize.height.coerceAtLeast(1)
              }

              override fun onDraw(canvas: Canvas, presentationTimeUs: Long) {
                try {
                  if (canvas.width <= 0 || canvas.height <= 0) return
                  canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                  val safeTimeUs = clampPresentationTimeUs(presentationTimeUs)
                  val timeMs = safeTimeUs / 1000L
                  val drawW = canvas.width.coerceAtLeast(width.coerceAtLeast(1))
                  val drawH = canvas.height.coerceAtLeast(height.coerceAtLeast(1))
                  val sourcePosMs =
                    AudioExtractionService.mapEditedToSourceTimeMs(timeMs, validKeepSegments)
                  val activeComp = compositions.firstOrNull { timeMs in it.startMs..it.endMs }
                  val subjectMask =
                    if (activeComp?.hasBehindSubjectElements() == true) {
                      maskProvider?.getMaskAtTimeUs(safeTimeUs)?.takeIf { !it.isRecycled }
                    } else {
                      null
                    }
                  renderer.drawWithSubjectMask(
                    canvas = canvas,
                    canvasWidth = drawW,
                    canvasHeight = drawH,
                    compositions = compositions,
                    positionMs = timeMs,
                    subjectMaskBitmap = subjectMask,
                    wrapInOffscreenLayer = false,
                    shadowMultiplier = preset.shadowRadiusFactor,
                    drawSelectionGuide = false,
                    faceAnchorSamples = faceAnchorSamples,
                    audioEnergyEnvelope10ms = resolvedEnvelope,
                    sourceTimeMs = sourcePosMs,
                  )
                  if (exportPrefs.showWatermark) {
                    renderer.drawWatermark(canvas, drawW, drawH)
                  }
                } catch (_: Throwable) {
                  runCatching { canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR) }
                }
              }

              override fun release() {
                try {
                  super.release()
                } finally {
                  if (maskProvider != null) {
                    synchronized(maskLock) {
                      if (activeMaskProvider === maskProvider) {
                        activeMaskProvider = null
                      }
                    }
                    runCatching { maskProvider.release() }
                  }
                }
              }
            }

          // Consistent per-item video normalization applied identically across every cut in the
          // EditedMediaItemSequence (never attach OverlayEffect or FrameRateStrategy to items).
          val itemVideoEffects = mutableListOf<Effect>()
          if (effectiveResolution != ExportResolution.RES_SOURCE) {
            val (targetW, targetH) =
              computeTargetDimensions(
                aspectWidth = exportPrefs.aspectRatio.ratioWidth,
                aspectHeight = exportPrefs.aspectRatio.ratioHeight,
                shortEdgePx = effectiveResolution.shortEdgePx,
              )
            itemVideoEffects.add(
              Presentation.createForWidthAndHeight(
                targetW,
                targetH,
                Presentation.LAYOUT_SCALE_TO_FIT,
              )
            )
          } else {
            val targetAspect =
              exportPrefs.aspectRatio.ratioWidth / exportPrefs.aspectRatio.ratioHeight
            itemVideoEffects.add(
              Presentation.createForAspectRatio(targetAspect, Presentation.LAYOUT_SCALE_TO_FIT)
            )
          }
          itemVideoEffects.add(
            FrameDropEffect.createDefaultFrameDropEffect(exportPrefs.frameRate.fps.toFloat())
          )
          val perItemEffects = Effects(emptyList(), itemVideoEffects)

          val editedMediaItems =
            if (validKeepSegments.isNotEmpty()) {
              validKeepSegments.map { seg ->
                val clippedMedia =
                  MediaItem.Builder()
                    .setUri(videoUri)
                    .setClippingConfiguration(
                      MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(seg.sourceStartMs.coerceAtLeast(0L))
                        .setEndPositionMs(seg.sourceEndMs)
                        .build()
                    )
                    .build()
                EditedMediaItem.Builder(clippedMedia)
                  .setEffects(perItemEffects)
                  .build()
              }
            } else {
              listOf(
                EditedMediaItem.Builder(MediaItem.fromUri(videoUri))
                  .setEffects(perItemEffects)
                  .build()
              )
            }

          // Attach OverlayEffect ONCE at the top-level Composition so Media3 builds a single
          // continuous OpenGL overlay pipeline across all Trim Silences cuts without per-cut
          // texture reallocations or @UNSET frame-processor faults.
          val overlayEffect = OverlayEffect(listOf(canvasOverlay))
          val sequence = EditedMediaItemSequence.Builder(editedMediaItems).build()
          val media3Composition =
            Composition.Builder(listOf(sequence))
              .setEffects(Effects(emptyList(), listOf(overlayEffect)))
              .build()

          val encoderSettings =
            VideoEncoderSettings.Builder()
              .setBitrate(exportPrefs.qualityMode.bitrateMbps * 1_000_000)
              .build()
          val encoderFactory =
            DefaultEncoderFactory.Builder(context)
              .setRequestedVideoEncoderSettings(encoderSettings)
              .setEnableFallback(true)
              .build()

          val transformer =
            Transformer.Builder(context)
              .setEncoderFactory(encoderFactory)
              .experimentalSetTrimOptimizationEnabled(false)
              .addListener(
                object : Transformer.Listener {
                  override fun onCompleted(composition: Composition, result: ExportResult) {
                    try {
                      stopProgressPolling()
                    } finally {
                      releaseActiveMaskProvider()
                    }
                    verifyAndSaveToGallery(tempOutFile, safeName)
                  }

                  override fun onError(
                    composition: Composition,
                    result: ExportResult,
                    exception: ExportException,
                  ) {
                    try {
                      stopProgressPolling()
                    } finally {
                      releaseActiveMaskProvider()
                      runCatching { tempOutFile.delete() }
                    }
                    val causeMsg = exception.cause?.let { "${it.javaClass.simpleName}: ${it.message}" } ?: "Unknown cause"
                    val detailed = "Video frame processing error [${exception.errorCodeName}]: $causeMsg"
                    _state.value = ExportUiState.Failed(detailed)
                  }
                }
              )
              .build()

          activeTransformer = transformer
          transformer.start(media3Composition, tempOutFile.absolutePath)
          startedSuccessfully = true
          startProgressPolling(transformer, needsSubjectMask)
        } catch (e: Exception) {
          runCatching { tempOutFile.delete() }
          _state.value =
            ExportUiState.Failed(e.localizedMessage ?: "Failed to initialize video export.")
        } finally {
          if (!startedSuccessfully) {
            releaseActiveMaskProvider()
          }
        }
      }
    }

    if (preResolvedEnvelope != null) {
      launchTransformer(preResolvedEnvelope)
    } else {
      activePrepJob =
        exportIoScope.launch {
          val extractedEnvelope =
            runCatching {
              AudioExtractionService.extractNormalizedEnvelope10ms(context, videoUri)
            }.getOrNull()
          if (exportSessionToken == sessionToken) {
            launchTransformer(extractedEnvelope)
          }
        }
    }
  }

  private fun startProgressPolling(transformer: Transformer, hasBehindSubjectMask: Boolean) {
    stopProgressPolling()
    val holder = ProgressHolder()
    val runnable =
      object : Runnable {
        override fun run() {
          val stateCode = transformer.getProgress(holder)
          if (stateCode == Transformer.PROGRESS_STATE_AVAILABLE) {
            val pct = holder.progress.coerceIn(0, 99)
            val stage =
              when {
                pct < 20 ->
                  if (hasBehindSubjectMask) "Mapping speaker silhouette & scene cuts…"
                  else "Initializing hardware video encoder…"
                pct < 65 ->
                  if (hasBehindSubjectMask) "Refining hair edges & compositing kinetic type…"
                  else "Rendering kinetic typography layers…"
                pct < 92 -> "Syncing audio tracks & mastering frames…"
                else -> "Finalizing MP4 & verifying playback…"
              }
            _state.value =
              ExportUiState.Exporting(
                progressPercent = pct,
                stageLabel = stage,
              )
          }
          if (stateCode != Transformer.PROGRESS_STATE_NOT_STARTED) {
            mainHandler.postDelayed(this, 250L)
          }
        }
      }
    progressRunnable = runnable
    mainHandler.postDelayed(runnable, 200L)
  }

  private fun stopProgressPolling() {
    progressRunnable?.let { mainHandler.removeCallbacks(it) }
    progressRunnable = null
  }

  private fun verifyAndSaveToGallery(tempFile: File, fileName: String) {
    Thread {
      try {
        if (!tempFile.exists() || tempFile.length() < 1024L) {
          tempFile.delete()
          _state.value = ExportUiState.Failed("Exported MP4 verification failed (empty output).")
          return@Thread
        }

        val retriever = MediaMetadataRetriever()
        var durationMs = 0L
        var hasAudio = false
        try {
          retriever.setDataSource(tempFile.absolutePath)
          durationMs =
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
              ?: 0L
          hasAudio =
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
        } finally {
          runCatching { retriever.release() }
        }

        if (durationMs <= 0L) {
          tempFile.delete()
          _state.value = ExportUiState.Failed("Exported file did not contain a valid video track.")
          return@Thread
        }

        val values =
          ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
              put(
                MediaStore.Video.Media.RELATIVE_PATH,
                "${Environment.DIRECTORY_MOVIES}/CaptionStudio",
              )
              put(MediaStore.Video.Media.IS_PENDING, 1)
            }
          }

        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
          ?: throw IllegalStateException("Could not create MediaStore entry.")

        resolver.openOutputStream(uri)?.use { out ->
          FileInputStream(tempFile).use { input -> input.copyTo(out) }
        } ?: throw IllegalStateException("Could not write to gallery output stream.")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
          values.clear()
          values.put(MediaStore.Video.Media.IS_PENDING, 0)
          resolver.update(uri, values, null, null)
        }

        val sizeBytes = tempFile.length()
        tempFile.delete()
        _state.value =
          ExportUiState.Completed(
            galleryUri = uri,
            fileName = fileName,
            fileSizeBytes = sizeBytes,
            verifiedDurationMs = durationMs,
            hasAudio = hasAudio,
          )
      } catch (e: Exception) {
        tempFile.delete()
        _state.value =
          ExportUiState.Failed(e.localizedMessage ?: "Failed saving verified MP4 to Gallery.")
      }
    }.start()
  }

  fun cancelExport() {
    exportSessionToken = 0L
    activePrepJob?.cancel()
    activePrepJob = null
    try {
      stopProgressPolling()
      mainHandler.post {
        try {
          runCatching { activeTransformer?.cancel() }
          activeTransformer = null
        } finally {
          releaseActiveMaskProvider()
        }
      }
    } finally {
      releaseActiveMaskProvider()
      runCatching { activeTempFile?.delete() }
      activeTempFile = null
      if (_state.value is ExportUiState.Exporting) {
        _state.value = ExportUiState.Idle
      }
    }
  }

  fun resetState() {
    _state.value = ExportUiState.Idle
  }
}
