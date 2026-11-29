package com.example.captionstudio.ui.components

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CallSplit
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.captionstudio.domain.model.CaptionComposition
import com.example.captionstudio.domain.model.HierarchyLevel
import com.example.captionstudio.domain.model.KaraokeHighlightMode
import com.example.captionstudio.domain.model.WordTiming
import com.example.ui.theme.StudioBorder
import com.example.ui.theme.StudioCard
import com.example.ui.theme.StudioCoral
import com.example.ui.theme.StudioCoralContainer
import com.example.ui.theme.StudioCoralLight
import com.example.ui.theme.StudioElevated
import com.example.ui.theme.StudioError
import com.example.ui.theme.StudioHairline
import com.example.ui.theme.StudioHairlineStrong
import com.example.ui.theme.StudioObsidian
import com.example.ui.theme.StudioTextPrimary
import com.example.ui.theme.StudioTextSecondary
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext

const val MIN_TIMELINE_ZOOM = 0.5f
const val MAX_TIMELINE_ZOOM = 4.0f
private val TIMELINE_ZOOM_STEPS = listOf(0.5f, 0.75f, 1.0f, 1.5f, 2.0f, 3.0f, 4.0f)

fun clampTimelineZoom(zoom: Float): Float = zoom.coerceIn(MIN_TIMELINE_ZOOM, MAX_TIMELINE_ZOOM)

fun stepTimelineZoom(currentZoom: Float, zoomIn: Boolean): Float {
  val clamped = clampTimelineZoom(currentZoom)
  return if (zoomIn) {
    TIMELINE_ZOOM_STEPS.firstOrNull { it > clamped + 0.04f } ?: MAX_TIMELINE_ZOOM
  } else {
    TIMELINE_ZOOM_STEPS.lastOrNull { it < clamped - 0.04f } ?: MIN_TIMELINE_ZOOM
  }
}

/**
 * Clamps a caption block's trimmed [proposedStartMs]..[proposedEndMs] cleanly within video bounds,
 * enforcing a minimum duration and preventing overlap with neighboring captions on the timeline.
 */
fun clampTrimRange(
  proposedStartMs: Long,
  proposedEndMs: Long,
  totalDurationMs: Long,
  prevCompEndMs: Long? = null,
  nextCompStartMs: Long? = null,
  minDurationMs: Long = 300L,
): Pair<Long, Long> {
  val safeTotal = max(totalDurationMs, minDurationMs)
  val minAllowedStart = (prevCompEndMs ?: 0L).coerceIn(0L, max(0L, safeTotal - minDurationMs))
  val maxAllowedEnd = (nextCompStartMs ?: safeTotal).coerceIn(minAllowedStart + minDurationMs, safeTotal)

  var start = proposedStartMs.coerceIn(minAllowedStart, max(minAllowedStart, maxAllowedEnd - minDurationMs))
  val minEnd = min(start + minDurationMs, maxAllowedEnd)
  var end = proposedEndMs.coerceIn(minEnd, maxAllowedEnd)
  if (end - start < minDurationMs) {
    end = min(maxAllowedEnd, start + minDurationMs)
    start = max(minAllowedStart, end - minDurationMs)
  }
  return start to end
}

/**
 * Returns the nearest audio transient timestamp within ±[toleranceMs] of [timestampMs],
 * or null if no beat transient is within the magnetic snap window.
 */
fun snapTimestampToNearestBeat(
  timestampMs: Long,
  beatTimestampsMs: List<Long>,
  toleranceMs: Long = 80L,
): Long? {
  if (beatTimestampsMs.isEmpty() || toleranceMs <= 0L) return null
  var bestBeat: Long? = null
  var bestDiff = Long.MAX_VALUE
  for (beat in beatTimestampsMs) {
    val diff = abs(beat - timestampMs)
    if (diff <= toleranceMs && diff < bestDiff) {
      bestDiff = diff
      bestBeat = beat
    }
  }
  return bestBeat
}

private data class TimelineInlineWordItem(
  val globalIndex: Int,
  val timing: WordTiming,
)

/**
 * Resolves the selected caption block's words along with their global word index so inline
 * word edits, emphasis toggles, and deletions map 1:1 to `StudioViewModel`.
 */
private fun resolveInlineWordsForComposition(
  comp: CaptionComposition,
  allCompositions: List<CaptionComposition>,
  projectWordTimings: List<WordTiming>,
): List<TimelineInlineWordItem> {
  if (projectWordTimings.isNotEmpty()) {
    val matched =
      projectWordTimings.mapIndexedNotNull { idx, wt ->
        val mid = (wt.startMs + wt.endMs) / 2L
        if (mid in (comp.startMs - 80L)..(comp.endMs + 80L)) {
          TimelineInlineWordItem(idx, wt)
        } else {
          null
        }
      }
    if (matched.isNotEmpty()) return matched
  }

  // Fallback matching StudioViewModel.resolveEffectiveWordTimings ordering
  var runningIdx = 0
  for (c in allCompositions) {
    val cWords =
      if (c.wordMappings.isNotEmpty()) {
        c.wordMappings
      } else {
        val tokens =
          c.originalText.ifBlank { c.elements.joinToString(" ") { it.text } }
            .trim()
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
        val dur = max(200L, c.endMs - c.startMs)
        val slice = if (tokens.isEmpty()) dur else dur / tokens.size
        tokens.mapIndexed { idx, token ->
          val ws = c.startMs + slice * idx
          val we = if (idx == tokens.lastIndex) c.endMs else max(ws + 80L, ws + slice)
          WordTiming(word = token, startMs = ws, endMs = we, isEstimated = true)
        }
      }
    if (c.id == comp.id) {
      return cWords.mapIndexed { localIdx, wt ->
        TimelineInlineWordItem(runningIdx + localIdx, wt)
      }
    }
    runningIdx += cWords.size
  }
  return emptyList()
}

/**
 * CapCut-Style Unified Multi-Track NLE Timeline:
 * - Fixed center playhead needle across all three synchronized tracks
 * - Horizontal pinch-to-zoom + quick `- / +` zoom buttons (`0.5x` to `4.0x`)
 * - Track 1: Video Filmstrip (extracted frame thumbnails + time ruler + scene-cut markers)
 * - Track 2: Integrated Audio Waveform (RMS amplitude bars + gold beat-transient ticks aligned 1:1)
 * - Track 3: Caption Blocks with 48dp-padded trim handles + attached Inline Word Editor
 * - Tapping empty timeline space deselects the active caption block cleanly
 */
@Composable
fun VisualCaptionTimeline(
  compositions: List<CaptionComposition>,
  waveformBins: List<Float>,
  totalDurationMs: Long,
  playheadMs: Long,
  selectedCompositionId: String?,
  onSeekPlayhead: (Long) -> Unit,
  onSelectComposition: (String) -> Unit,
  onTrimComposition: (compId: String, newStartMs: Long, newEndMs: Long) -> Unit,
  modifier: Modifier = Modifier,
  beatTimestampsMs: List<Long> = emptyList(),
  videoUriString: String = "",
  sceneChangeTimestampsMs: List<Long> = emptyList(),
  wordTimings: List<WordTiming> = emptyList(),
  isSilenceTrimmed: Boolean = false,
  savedSilenceMs: Long = 0L,
  onDeselectComposition: () -> Unit = {},
  onQuickEditWord: (wordIndex: Int, newText: String, emphasis: HierarchyLevel, behindSubject: Boolean) -> Unit = { _, _, _, _ -> },
  onDeleteWord: (wordIndex: Int) -> Unit = {},
  onSplitComposition: (compId: String) -> Unit = {},
  onDeleteComposition: (compId: String) -> Unit = {},
  onTrimSilences: (() -> Unit)? = null,
  onRestoreOriginalCut: (() -> Unit)? = null,
  onBeatSync: (() -> Unit)? = null,
  onAutoTranscribe: (() -> Unit)? = null,
  isBusy: Boolean = false,
) {
  val context = LocalContext.current
  val density = LocalDensity.current
  val haptic = LocalHapticFeedback.current

  val effectiveDurationMs =
    remember(totalDurationMs, compositions) {
      max(totalDurationMs, max(compositions.maxOfOrNull { it.endMs } ?: 4000L, 4000L))
    }
  var zoomFactor by remember { mutableFloatStateOf(1.0f) }
  var activeTrimReadout by remember { mutableStateOf<String?>(null) }
  var activeSnappedBeatMs by remember { mutableStateOf<Long?>(null) }
  var selectedInlineWordIdx by remember(selectedCompositionId) { mutableStateOf<Int?>(null) }
  var editingWordItem by remember { mutableStateOf<TimelineInlineWordItem?>(null) }
  val latestBeats by rememberUpdatedState(beatTimestampsMs)
  val latestOnSeek by rememberUpdatedState(onSeekPlayhead)
  val latestPlayheadMs by rememberUpdatedState(playheadMs)

  // Extract lightweight video filmstrip frame thumbnails off the main thread
  var filmstripBitmaps by remember(videoUriString) { mutableStateOf<List<Bitmap>>(emptyList()) }
  val filmstripImages: List<ImageBitmap> =
    remember(filmstripBitmaps) { filmstripBitmaps.map { it.asImageBitmap() } }

  LaunchedEffect(videoUriString, effectiveDurationMs) {
    if (videoUriString.isBlank()) {
      filmstripBitmaps = emptyList()
      return@LaunchedEffect
    }
    val extracted =
      withContext(Dispatchers.IO) {
        extractFilmstripThumbnails(
          context = context,
          videoUriString = videoUriString,
          durationMs = effectiveDurationMs,
          frameCount = 10,
        )
      }
    filmstripBitmaps = extracted
  }
  DisposableEffect(videoUriString) {
    onDispose {
      filmstripBitmaps.forEach { bmp ->
        if (!bmp.isRecycled) runCatching { bmp.recycle() }
      }
    }
  }

  val sortedComps = remember(compositions) { compositions.sortedBy { it.startMs } }
  val selectedComp =
    remember(sortedComps, selectedCompositionId) {
      sortedComps.firstOrNull { it.id == selectedCompositionId }
    }
  val inlineWords =
    remember(selectedComp, compositions, wordTimings) {
      if (selectedComp != null) {
        resolveInlineWordsForComposition(selectedComp, compositions, wordTimings)
      } else {
        emptyList()
      }
    }

  val zoomLabel = remember(zoomFactor) { String.format(Locale.US, "%.1fx", zoomFactor) }

  Column(
    modifier =
      modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(18.dp))
        .background(Color(0xFF0E0F14))
        .border(1.dp, StudioHairline, RoundedCornerShape(18.dp))
        .testTag("visual_waveform_timeline"),
  ) {
    // Compact NLE Timeline Header: Timecode / Trim Readout | Trim Silences & Beat Sync | - 1.0x + Zoom
    Row(
      modifier =
        Modifier.fillMaxWidth()
          .background(Color(0xFF13151C))
          .padding(horizontal = 8.dp, vertical = 2.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier.weight(1f),
      ) {
        if (onTrimSilences != null || onRestoreOriginalCut != null) {
          val silenceCd =
            if (isSilenceTrimmed) stringResource(R.string.timeline_restore_cut_cd)
            else stringResource(R.string.timeline_trim_silences_cd)
          TimelineHeaderIconAction(
            icon = if (isSilenceTrimmed) Icons.Filled.Restore else Icons.Filled.ContentCut,
            contentDescription = silenceCd,
            active = isSilenceTrimmed,
            onClick = {
              if (isSilenceTrimmed) onRestoreOriginalCut?.invoke() else onTrimSilences?.invoke()
            },
            modifier = Modifier.testTag("timeline_trim_silences_button"),
          )
        }
        if (onBeatSync != null) {
          TimelineHeaderIconAction(
            icon = Icons.Filled.Bolt,
            contentDescription = stringResource(R.string.timeline_beat_sync_cd),
            active = beatTimestampsMs.isNotEmpty(),
            onClick = onBeatSync,
            modifier = Modifier.testTag("timeline_beat_sync_button"),
          )
        }
        Column(modifier = Modifier.padding(start = 4.dp)) {
          Text(
            text = activeTrimReadout ?: "${formatTimelineSec(playheadMs)} / ${formatTimelineSec(effectiveDurationMs)}",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (activeTrimReadout != null) StudioCoralLight else StudioTextPrimary,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
          )
          if (isSilenceTrimmed && savedSilenceMs >= 100L && activeTrimReadout == null) {
            Text(
              text = "Trimmed -${String.format(Locale.US, "%.1fs", savedSilenceMs / 1000f)}",
              style = MaterialTheme.typography.labelSmall,
              fontSize = 10.sp,
              color = StudioCoralLight,
              maxLines = 1,
              softWrap = false,
            )
          }
        }
      }

      // Quick - / + zoom buttons (0.5x to 4.0x)
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(0.dp),
      ) {
        TimelineHeaderIconAction(
          icon = Icons.Filled.Remove,
          contentDescription = stringResource(R.string.timeline_zoom_out_cd),
          active = false,
          enabled = zoomFactor > MIN_TIMELINE_ZOOM + 0.01f,
          onClick = { zoomFactor = stepTimelineZoom(zoomFactor, zoomIn = false) },
          modifier = Modifier.testTag("timeline_zoom_out"),
        )
        Surface(
          color = StudioElevated,
          shape = CircleShape,
          modifier = Modifier.border(1.dp, StudioHairline, CircleShape),
        ) {
          Text(
            text = zoomLabel,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = StudioTextPrimary,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp).testTag("timeline_zoom_label"),
          )
        }
        TimelineHeaderIconAction(
          icon = Icons.Filled.Add,
          contentDescription = stringResource(R.string.timeline_zoom_in_cd),
          active = false,
          enabled = zoomFactor < MAX_TIMELINE_ZOOM - 0.01f,
          onClick = { zoomFactor = stepTimelineZoom(zoomFactor, zoomIn = true) },
          modifier = Modifier.testTag("timeline_zoom_in"),
        )
      }
    }

    // Unified Multi-Track Viewport with Fixed Center Playhead Needle & Two-Finger Pinch-to-Zoom
    BoxWithConstraints(
      modifier =
        Modifier.fillMaxWidth()
          .height(152.dp)
          .background(StudioObsidian)
          .pointerInput(Unit) {
            // Multi-touch-only horizontal pinch-to-zoom (never blocks single-finger scroll or trim drags)
            awaitEachGesture {
              awaitFirstDown(requireUnconsumed = false)
              var previousSpan = 0f
              while (true) {
                val event = awaitPointerEvent()
                val pressed = event.changes.filter { it.pressed }
                if (pressed.isEmpty()) break
                if (pressed.size >= 2) {
                  val p0 = pressed[0].position
                  val p1 = pressed[1].position
                  val currentSpan = hypot(p1.x - p0.x, p1.y - p0.y).coerceAtLeast(1f)
                  if (previousSpan > 1f) {
                    val ratio = currentSpan / previousSpan
                    if (abs(ratio - 1f) > 0.008f) {
                      zoomFactor = clampTimelineZoom(zoomFactor * ratio)
                    }
                  }
                  previousSpan = currentSpan
                  pressed.forEach { it.consume() }
                } else {
                  previousSpan = 0f
                }
              }
            }
          },
    ) {
      val viewportWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(240f)
      val halfViewportDp = with(density) { (viewportWidthPx / 2f).toDp() }
      // At 1.0x zoom, the track spans 1.25x viewport width so 0.5x shows overview & 4.0x gives frame-level precision
      val trackWidthPx = (viewportWidthPx * 1.25f * zoomFactor).coerceAtLeast(viewportWidthPx * 0.5f)
      val trackWidthDp = with(density) { trackWidthPx.toDp() }
      val scrollState = rememberScrollState()
      var suppressNextAutoScroll by remember { mutableStateOf(false) }

      // Bi-directional sync: User scrolling timeline scrubs the fixed center playhead
      LaunchedEffect(scrollState, trackWidthPx, effectiveDurationMs) {
        snapshotFlow { scrollState.value to scrollState.isScrollInProgress }
          .distinctUntilChanged()
          .collect { (scrollX, isScrolling) ->
            if (isScrolling) {
              suppressNextAutoScroll = true
              val frac = (scrollX.toFloat() / trackWidthPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
              val targetMs = (frac * effectiveDurationMs).toLong()
              if (abs(targetMs - latestPlayheadMs) >= 15L) {
                latestOnSeek(targetMs)
              }
            } else {
              suppressNextAutoScroll = false
            }
          }
      }

      // Bi-directional sync: Video playback / slider seek glides tracks beneath center playhead
      LaunchedEffect(playheadMs, trackWidthPx, effectiveDurationMs) {
        if (!scrollState.isScrollInProgress && !suppressNextAutoScroll) {
          val targetScroll =
            ((playheadMs.toFloat() / effectiveDurationMs.toFloat()).coerceIn(0f, 1f) * trackWidthPx)
              .roundToInt()
              .coerceIn(0, scrollState.maxValue.coerceAtLeast(0))
          if (abs(scrollState.value - targetScroll) > 2) {
            scrollState.scrollTo(targetScroll)
          }
        }
      }

      // Single scrollable multi-track container with half-viewport padding so 0ms..end aligns under center needle
      Row(
        modifier =
          Modifier.fillMaxSize()
            .horizontalScroll(scrollState),
      ) {
        // Leading spacer (tapping empty area deselects)
        Spacer(
          modifier =
            Modifier.width(halfViewportDp)
              .fillMaxHeight()
              .pointerInput(Unit) { detectTapGestures { onDeselectComposition() } }
        )

        Column(
          modifier = Modifier.width(trackWidthDp).fillMaxHeight(),
          verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
          // Track 1: Time Ruler + Video Filmstrip with Scene-Cut Markers
          Box(
            modifier =
              Modifier.fillMaxWidth()
                .height(50.dp)
                .pointerInput(Unit) { detectTapGestures { onDeselectComposition() } }
                .testTag("timeline_video_filmstrip_track"),
          ) {
            Column(modifier = Modifier.fillMaxSize()) {
              // Time Ruler
              Box(modifier = Modifier.fillMaxWidth().height(16.dp)) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                  drawLine(
                    color = Color.White.copy(alpha = 0.08f),
                    start = Offset(0f, size.height - 1f),
                    end = Offset(size.width, size.height - 1f),
                    strokeWidth = 1f,
                  )
                  val stepSec =
                    when {
                      zoomFactor >= 2.5f -> 1
                      zoomFactor >= 1.25f -> 2
                      else -> 3
                    }
                  val totalSecs = (effectiveDurationMs / 1000L).toInt().coerceAtLeast(1)
                  for (sec in 0..totalSecs) {
                    val x = (sec * 1000f / effectiveDurationMs.toFloat()) * size.width
                    val isMajor = sec % stepSec == 0
                    drawLine(
                      color = Color.White.copy(alpha = if (isMajor) 0.36f else 0.14f),
                      start = Offset(x, if (isMajor) 4.dp.toPx() else 9.dp.toPx()),
                      end = Offset(x, size.height),
                      strokeWidth = if (isMajor) 1.3f else 1f,
                    )
                  }
                }
                val labelStepSec =
                  when {
                    zoomFactor >= 2.5f -> 1
                    zoomFactor >= 1.25f -> 2
                    else -> 4
                  }
                val totalSecs = (effectiveDurationMs / 1000L).toInt().coerceAtLeast(1)
                for (sec in 0..totalSecs step labelStepSec) {
                  val xPx = ((sec * 1000f / effectiveDurationMs.toFloat()) * trackWidthPx).roundToInt()
                  Text(
                    text = "${sec}s",
                    fontSize = 9.sp,
                    color = StudioTextSecondary,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.offset { IntOffset((xPx + 3).coerceAtMost((trackWidthPx - 24f).toInt().coerceAtLeast(0)), 0) },
                  )
                }
              }

              // Video Filmstrip Thumbnail Strip + Scene-Cut Markers
              Box(
                modifier =
                  Modifier.fillMaxWidth()
                    .height(34.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(
                      Brush.horizontalGradient(
                        listOf(Color(0xFF1B1E28), Color(0xFF232634), Color(0xFF1A1D27))
                      )
                    )
                    .border(1.dp, Color(0xFF2A2E3D), RoundedCornerShape(8.dp)),
              ) {
                if (filmstripImages.isNotEmpty()) {
                  Row(modifier = Modifier.fillMaxSize()) {
                    filmstripImages.forEach { img ->
                      Image(
                        bitmap = img,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                      )
                    }
                  }
                } else {
                  // Sleek cinema filmstrip pattern when no video or while frames decode
                  Canvas(modifier = Modifier.fillMaxSize()) {
                    val slotW = 36.dp.toPx()
                    var x = 0f
                    while (x < size.width) {
                      drawLine(
                        color = Color.White.copy(alpha = 0.06f),
                        start = Offset(x, 0f),
                        end = Offset(x, size.height),
                        strokeWidth = 1f,
                      )
                      x += slotW
                    }
                  }
                }

                // Scene-cut markers overlaid cleanly on the Video Filmstrip
                if (sceneChangeTimestampsMs.isNotEmpty()) {
                  Canvas(modifier = Modifier.fillMaxSize()) {
                    val cutColor = Color(0xFFFFB81C)
                    sceneChangeTimestampsMs.forEach { cutMs ->
                      if (cutMs in 1L until effectiveDurationMs) {
                        val cx = (cutMs.toFloat() / effectiveDurationMs.toFloat()) * size.width
                        drawLine(
                          color = cutColor,
                          start = Offset(cx, 0f),
                          end = Offset(cx, size.height),
                          strokeWidth = 2.2f,
                        )
                        val diamond =
                          Path().apply {
                            val r = 3.5.dp.toPx()
                            moveTo(cx, 1.dp.toPx())
                            lineTo(cx + r, 1.dp.toPx() + r)
                            lineTo(cx, 1.dp.toPx() + r * 2f)
                            lineTo(cx - r, 1.dp.toPx() + r)
                            close()
                          }
                        drawPath(diamond, color = cutColor)
                      }
                    }
                  }
                }
              }
            }
          }

          // Track 2: Integrated Audio Waveform Track (1:1 aligned with Video + Gold Beat Ticks)
          IntegratedAudioWaveformTrack(
            waveformBins = waveformBins,
            beatTimestampsMs = beatTimestampsMs,
            playheadMs = playheadMs,
            totalDurationMs = effectiveDurationMs,
            activeSnappedBeatMs = activeSnappedBeatMs,
            onTapEmpty = onDeselectComposition,
            modifier = Modifier.fillMaxWidth(),
          )

          // Track 3: Caption Blocks Lane with 48dp-padded trim handles + empty-space deselect
          Box(
            modifier =
              Modifier.fillMaxWidth()
                .height(54.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF111218))
                .border(1.dp, Color(0xFF1E202B), RoundedCornerShape(8.dp))
                .pointerInput(Unit) { detectTapGestures { onDeselectComposition() } }
                .testTag("timeline_caption_blocks_track"),
          ) {
            if (sortedComps.isEmpty()) {
              Row(
                modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                Text(
                  text = "No captions yet",
                  style = MaterialTheme.typography.labelSmall,
                  color = StudioTextSecondary,
                )
                if (onAutoTranscribe != null) {
                  Surface(
                    onClick = onAutoTranscribe,
                    enabled = !isBusy,
                    color = StudioCoralContainer,
                    shape = CircleShape,
                    modifier =
                      Modifier.heightIn(min = 32.dp)
                        .border(1.dp, StudioCoral, CircleShape)
                        .testTag("timeline_empty_transcribe_button"),
                  ) {
                    Row(
                      modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                      verticalAlignment = Alignment.CenterVertically,
                      horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                      Icon(
                        Icons.Filled.GraphicEq,
                        contentDescription = null,
                        tint = StudioCoralLight,
                        modifier = Modifier.size(13.dp),
                      )
                      Text(
                        text = if (isBusy) "Working…" else "Transcribe",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = StudioCoralLight,
                      )
                    }
                  }
                }
              }
            } else {
              sortedComps.forEachIndexed { idx, comp ->
                val prevEnd = sortedComps.getOrNull(idx - 1)?.endMs
                val nextStart = sortedComps.getOrNull(idx + 1)?.startMs
                val isSelected = comp.id == selectedCompositionId
                val isHook = comp.startMs < 3000L
                val hasKaraoke = comp.elements.any { it.karaokeMode != KaraokeHighlightMode.OFF }

                var draftStartMs by remember(comp.id, comp.startMs) { mutableLongStateOf(comp.startMs) }
                var draftEndMs by remember(comp.id, comp.endMs) { mutableLongStateOf(comp.endMs) }
                val latestDraftStart by rememberUpdatedState(draftStartMs)
                val latestDraftEnd by rememberUpdatedState(draftEndMs)
                val latestOnTrim by rememberUpdatedState(onTrimComposition)

                val minBlockWidthPx = min(with(density) { 48.dp.toPx() }, trackWidthPx)
                val maxStartPx = (trackWidthPx - minBlockWidthPx).coerceAtLeast(0f)
                val startPx =
                  ((draftStartMs.toFloat() / effectiveDurationMs.toFloat()) * trackWidthPx)
                    .coerceIn(0f, maxStartPx)
                val minEndPx = min(startPx + minBlockWidthPx, trackWidthPx)
                val endPx =
                  ((draftEndMs.toFloat() / effectiveDurationMs.toFloat()) * trackWidthPx)
                    .coerceIn(minEndPx, trackWidthPx)
                val blockWidthDp = with(density) { (endPx - startPx).coerceAtLeast(minBlockWidthPx).toDp() }
                val blockTopPx = with(density) { 3.dp.toPx() }.roundToInt()

                val blockBg =
                  when {
                    isSelected -> StudioCoralContainer.copy(alpha = 0.96f)
                    isHook -> Color(0xFF2E2318)
                    else -> Color(0xFF1D202C)
                  }
                val blockBorder =
                  when {
                    isSelected -> StudioCoralLight
                    isHook -> Color(0xFFFFB81C).copy(alpha = 0.72f)
                    else -> StudioHairlineStrong
                  }

                Box(
                  modifier =
                    Modifier.offset { IntOffset(startPx.roundToInt(), blockTopPx) }
                      .width(blockWidthDp)
                      .height(48.dp)
                      .clip(RoundedCornerShape(9.dp))
                      .background(blockBg)
                      .border(if (isSelected) 1.6.dp else 1.dp, blockBorder, RoundedCornerShape(9.dp))
                      .clickable {
                        onSelectComposition(comp.id)
                        onSeekPlayhead(comp.startMs + 40L)
                      }
                      .testTag("timeline_caption_block_$idx"),
                ) {
                  Column(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 5.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                  ) {
                    Row(
                      verticalAlignment = Alignment.CenterVertically,
                      horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                      if (isHook) {
                        Box(
                          modifier =
                            Modifier.size(5.dp).clip(CircleShape).background(Color(0xFFFFB81C))
                        )
                      }
                      if (hasKaraoke) {
                        Box(
                          modifier =
                            Modifier.size(5.dp).clip(CircleShape).background(Color(0xFF4CC9F0))
                        )
                      }
                      Text(
                        text = comp.originalText.ifBlank { "Caption ${idx + 1}" },
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        color = if (isSelected) Color.White else StudioTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                      )
                    }
                    Text(
                      text = "${formatTimelineSec(draftStartMs)}–${formatTimelineSec(draftEndMs)}",
                      fontSize = 9.sp,
                      color = if (isSelected) StudioCoralLight else StudioTextSecondary,
                      maxLines = 1,
                      softWrap = false,
                    )
                  }
                }

                // 48dp-padded LEFT trim handle wrapping sleek visual grip
                val handleTouchWidthPx = with(density) { 48.dp.toPx() }
                val visualHandleWidthPx = with(density) { 14.dp.toPx() }
                val padEachSidePx = (handleTouchWidthPx - visualHandleWidthPx) / 2f
                val leftOutsetPx = min(startPx, padEachSidePx)
                val leftTouchX = (startPx - leftOutsetPx).roundToInt()

                Box(
                  modifier =
                    Modifier.offset { IntOffset(leftTouchX, blockTopPx) }
                      .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                      .width(48.dp)
                      .height(48.dp)
                      .pointerInput(comp.id, effectiveDurationMs, trackWidthPx, prevEnd, nextStart) {
                        var accumStartMs = draftStartMs.toFloat()
                        var lastSnappedBeat: Long? = null
                        detectHorizontalDragGestures(
                          onDragStart = {
                            accumStartMs = latestDraftStart.toFloat()
                            lastSnappedBeat = null
                            onSelectComposition(comp.id)
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                          },
                          onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            val deltaMs = (dragAmount / trackWidthPx) * effectiveDurationMs.toFloat()
                            accumStartMs += deltaMs
                            val rawProposed = accumStartMs.toLong()
                            val snappedBeat =
                              snapTimestampToNearestBeat(
                                timestampMs = rawProposed,
                                beatTimestampsMs = latestBeats,
                                toleranceMs = 80L,
                              )
                            val effectiveProposed = snappedBeat ?: rawProposed
                            val (clampedStart, clampedEnd) =
                              clampTrimRange(
                                proposedStartMs = effectiveProposed,
                                proposedEndMs = latestDraftEnd,
                                totalDurationMs = effectiveDurationMs,
                                prevCompEndMs = prevEnd,
                                nextCompStartMs = nextStart,
                              )
                            val activeSnap = snappedBeat?.takeIf { clampedStart == it }
                            if (activeSnap != null && activeSnap != lastSnappedBeat) {
                              haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            lastSnappedBeat = activeSnap
                            activeSnappedBeatMs = activeSnap
                            draftStartMs = clampedStart
                            draftEndMs = clampedEnd
                            activeTrimReadout =
                              if (activeSnap != null) "In: ${formatTimelineSec(clampedStart)} • Beat"
                              else "In: ${formatTimelineSec(clampedStart)}"
                          },
                          onDragEnd = {
                            activeTrimReadout = null
                            activeSnappedBeatMs = null
                            latestOnTrim(comp.id, latestDraftStart, latestDraftEnd)
                          },
                          onDragCancel = {
                            activeTrimReadout = null
                            activeSnappedBeatMs = null
                            draftStartMs = comp.startMs
                            draftEndMs = comp.endMs
                          },
                        )
                      }
                      .testTag("timeline_trim_left_$idx"),
                ) {
                  Box(
                    modifier =
                      Modifier.offset { IntOffset(leftOutsetPx.roundToInt(), 0) }
                        .width(14.dp)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.Center,
                  ) {
                    Box(
                      modifier =
                        Modifier.width(3.5.dp)
                          .height(24.dp)
                          .clip(CircleShape)
                          .background(if (isSelected) Color.White else StudioCoralLight.copy(alpha = 0.78f)),
                    )
                  }
                }

                // 48dp-padded RIGHT trim handle wrapping sleek visual grip
                val rightOutsetPx = min((trackWidthPx - endPx).coerceAtLeast(0f), padEachSidePx)
                val rightTouchX = (endPx + rightOutsetPx - handleTouchWidthPx).coerceAtLeast(0f).roundToInt()
                val maxRightVisualOffsetPx = (handleTouchWidthPx - visualHandleWidthPx).coerceAtLeast(0f)
                val rightVisualOffsetPx =
                  (endPx - visualHandleWidthPx - rightTouchX).coerceIn(0f, maxRightVisualOffsetPx)

                Box(
                  modifier =
                    Modifier.offset { IntOffset(rightTouchX, blockTopPx) }
                      .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                      .width(48.dp)
                      .height(48.dp)
                      .pointerInput(comp.id, effectiveDurationMs, trackWidthPx, prevEnd, nextStart) {
                        var accumEndMs = draftEndMs.toFloat()
                        var lastSnappedBeat: Long? = null
                        detectHorizontalDragGestures(
                          onDragStart = {
                            accumEndMs = latestDraftEnd.toFloat()
                            lastSnappedBeat = null
                            onSelectComposition(comp.id)
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                          },
                          onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            val deltaMs = (dragAmount / trackWidthPx) * effectiveDurationMs.toFloat()
                            accumEndMs += deltaMs
                            val rawProposed = accumEndMs.toLong()
                            val snappedBeat =
                              snapTimestampToNearestBeat(
                                timestampMs = rawProposed,
                                beatTimestampsMs = latestBeats,
                                toleranceMs = 80L,
                              )
                            val effectiveProposed = snappedBeat ?: rawProposed
                            val (clampedStart, clampedEnd) =
                              clampTrimRange(
                                proposedStartMs = latestDraftStart,
                                proposedEndMs = effectiveProposed,
                                totalDurationMs = effectiveDurationMs,
                                prevCompEndMs = prevEnd,
                                nextCompStartMs = nextStart,
                              )
                            val activeSnap = snappedBeat?.takeIf { clampedEnd == it }
                            if (activeSnap != null && activeSnap != lastSnappedBeat) {
                              haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            lastSnappedBeat = activeSnap
                            activeSnappedBeatMs = activeSnap
                            draftStartMs = clampedStart
                            draftEndMs = clampedEnd
                            activeTrimReadout =
                              if (activeSnap != null) "Out: ${formatTimelineSec(clampedEnd)} • Beat"
                              else "Out: ${formatTimelineSec(clampedEnd)}"
                          },
                          onDragEnd = {
                            activeTrimReadout = null
                            activeSnappedBeatMs = null
                            latestOnTrim(comp.id, latestDraftStart, latestDraftEnd)
                          },
                          onDragCancel = {
                            activeTrimReadout = null
                            activeSnappedBeatMs = null
                            draftStartMs = comp.startMs
                            draftEndMs = comp.endMs
                          },
                        )
                      }
                      .testTag("timeline_trim_right_$idx"),
                ) {
                  Box(
                    modifier =
                      Modifier.offset { IntOffset(rightVisualOffsetPx.roundToInt(), 0) }
                        .width(14.dp)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.Center,
                  ) {
                    Box(
                      modifier =
                        Modifier.width(3.5.dp)
                          .height(24.dp)
                          .clip(CircleShape)
                          .background(if (isSelected) Color.White else StudioCoralLight.copy(alpha = 0.78f)),
                    )
                  }
                }
              }
            }
          }
        }

        // Trailing spacer (tapping empty area deselects)
        Spacer(
          modifier =
            Modifier.width(halfViewportDp)
              .fillMaxHeight()
              .pointerInput(Unit) { detectTapGestures { onDeselectComposition() } }
        )
      }

      // Fixed Center Playhead Needle Overlay spanning all 3 tracks
      Canvas(modifier = Modifier.fillMaxSize().testTag("timeline_center_playhead")) {
        val centerX = size.width / 2f
        drawLine(
          color = Color.White,
          start = Offset(centerX, 0f),
          end = Offset(centerX, size.height),
          strokeWidth = 2.4f,
        )
        val capPath =
          Path().apply {
            val w = 6.dp.toPx()
            val h = 8.dp.toPx()
            moveTo(centerX - w, 0f)
            lineTo(centerX + w, 0f)
            lineTo(centerX, h)
            close()
          }
        drawPath(capPath, color = StudioCoralLight)
      }
    }

    // Inline Word Editor attached directly to the selected caption block on the timeline
    AnimatedVisibility(
      visible = selectedComp != null,
      enter = expandVertically() + fadeIn(),
      exit = shrinkVertically() + fadeOut(),
    ) {
      selectedComp?.let { comp ->
        val activeWordItem =
          inlineWords.firstOrNull { it.globalIndex == selectedInlineWordIdx }
            ?: inlineWords.firstOrNull()
        val isWordHero = (activeWordItem?.timing?.emphasisScore ?: 0f) >= 0.75f

        Column(
          modifier =
            Modifier.fillMaxWidth()
              .background(Color(0xFF14161F))
              .border(0.5.dp, StudioHairline)
              .padding(horizontal = 10.dp, vertical = 6.dp)
              .testTag("timeline_inline_word_editor"),
          verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          // Horizontally scrollable tappable word pills directly for the selected block
          Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            inlineWords.forEachIndexed { localIdx, item ->
              val isFocused = activeWordItem?.globalIndex == item.globalIndex
              val isSpeakingNow = playheadMs in item.timing.startMs..item.timing.endMs
              val isEmp = item.timing.emphasisScore >= 0.75f
              val bgColor =
                when {
                  isFocused -> StudioCoral
                  isSpeakingNow -> StudioCoralContainer
                  isEmp -> Color(0xFF2B2218)
                  else -> StudioElevated
                }
              val borderColor =
                when {
                  isFocused -> Color.White.copy(alpha = 0.85f)
                  isEmp -> Color(0xFFFFB81C).copy(alpha = 0.75f)
                  else -> StudioHairline
                }
              Box(
                modifier =
                  Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable {
                      if (isFocused) {
                        editingWordItem = item
                      } else {
                        selectedInlineWordIdx = item.globalIndex
                        onSeekPlayhead(item.timing.startMs)
                      }
                    }
                    .testTag("timeline_inline_word_pill_$localIdx"),
                contentAlignment = Alignment.Center,
              ) {
                Surface(
                  color = bgColor,
                  shape = RoundedCornerShape(9.dp),
                  modifier = Modifier.border(1.dp, borderColor, RoundedCornerShape(9.dp)),
                ) {
                  Text(
                    text = item.timing.word,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (isFocused || isEmp) FontWeight.Bold else FontWeight.Medium,
                    color = if (isFocused) Color.White else StudioTextPrimary,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                  )
                }
              }
            }
          }

          // 1-Tap Inline Word Actions: Edit Text | Emphasis Toggle | Split Block | Delete Word/Block
          Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            InlineWordActionPill(
              icon = Icons.Filled.Edit,
              label = stringResource(R.string.timeline_inline_word_edit),
              active = false,
              onClick = { activeWordItem?.let { editingWordItem = it } },
              modifier = Modifier.testTag("timeline_inline_word_edit"),
            )
            InlineWordActionPill(
              icon = Icons.Filled.AutoAwesome,
              label = if (isWordHero) "Hero: ON" else "Emphasis",
              active = isWordHero,
              onClick = {
                activeWordItem?.let { item ->
                  val nextLevel =
                    if (item.timing.emphasisScore >= 0.75f) HierarchyLevel.SUPPORTING
                    else HierarchyLevel.DOMINANT
                  onQuickEditWord(
                    item.globalIndex,
                    item.timing.word,
                    nextLevel,
                    comp.hasBehindSubjectElements(),
                  )
                }
              },
              modifier = Modifier.testTag("timeline_inline_word_emphasis"),
            )
            InlineWordActionPill(
              icon = Icons.Filled.CallSplit,
              label = stringResource(R.string.timeline_inline_word_split),
              active = false,
              onClick = { onSplitComposition(comp.id) },
              modifier = Modifier.testTag("timeline_inline_word_split"),
            )
            InlineWordActionPill(
              icon = Icons.Filled.DeleteOutline,
              label = stringResource(R.string.timeline_inline_word_delete),
              active = false,
              destructive = true,
              onClick = {
                if (activeWordItem != null && inlineWords.size > 1) {
                  onDeleteWord(activeWordItem.globalIndex)
                  selectedInlineWordIdx = null
                } else {
                  onDeleteComposition(comp.id)
                  onDeselectComposition()
                }
              },
              modifier = Modifier.testTag("timeline_inline_word_delete"),
            )
          }
        }
      }
    }
  }

  // Fast 1-Tap Word Edit Dialog directly from the timeline inline word strip
  editingWordItem?.let { item ->
    var textInput by remember(item.globalIndex) { mutableStateOf(item.timing.word) }
    var selectedLevel by remember(item.globalIndex) {
      mutableStateOf(
        if (item.timing.emphasisScore >= 0.75f) HierarchyLevel.DOMINANT else HierarchyLevel.SUPPORTING
      )
    }
    var behindSubject by remember(item.globalIndex) {
      mutableStateOf(selectedComp?.hasBehindSubjectElements() == true && item.timing.emphasisScore >= 0.75f)
    }

    AlertDialog(
      onDismissRequest = { editingWordItem = null },
      containerColor = StudioCard,
      shape = RoundedCornerShape(24.dp),
      title = {
        Text(
          text = "Edit Word",
          style = MaterialTheme.typography.titleLarge,
          color = StudioTextPrimary,
        )
      },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
          OutlinedTextField(
            value = textInput,
            onValueChange = { textInput = it },
            label = { Text("Word spelling") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            colors =
              OutlinedTextFieldDefaults.colors(
                focusedBorderColor = StudioCoral,
                unfocusedBorderColor = StudioBorder,
                focusedLabelColor = StudioCoral,
                cursorColor = StudioCoral,
              ),
            modifier = Modifier.fillMaxWidth().testTag("timeline_word_edit_input"),
          )
          Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            listOf(
              HierarchyLevel.SUPPORTING to "Normal",
              HierarchyLevel.DOMINANT to "Hero",
              HierarchyLevel.EXPRESSIVE to "Accent",
            ).forEach { (level, title) ->
              val chosen = selectedLevel == level
              Surface(
                onClick = { selectedLevel = level },
                color = if (chosen) StudioCoralContainer else StudioElevated,
                shape = CircleShape,
                modifier =
                  Modifier.heightIn(min = 48.dp)
                    .border(1.dp, if (chosen) StudioCoral else StudioHairline, CircleShape),
              ) {
                Box(modifier = Modifier.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                  Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (chosen) StudioCoralLight else StudioTextPrimary,
                    maxLines = 1,
                    softWrap = false,
                  )
                }
              }
            }
          }
          Surface(
            onClick = { behindSubject = !behindSubject },
            color = if (behindSubject) StudioCoralContainer else StudioElevated,
            shape = CircleShape,
            modifier =
              Modifier.heightIn(min = 48.dp)
                .border(1.dp, if (behindSubject) StudioCoral else StudioHairline, CircleShape),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 14.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Icon(
                Icons.Filled.Layers,
                contentDescription = null,
                tint = if (behindSubject) StudioCoralLight else StudioTextSecondary,
                modifier = Modifier.size(16.dp),
              )
              Text(
                text = if (behindSubject) "Depth: Behind Subject" else "Depth: In Front",
                style = MaterialTheme.typography.labelMedium,
                color = if (behindSubject) StudioCoralLight else StudioTextPrimary,
              )
            }
          }
        }
      },
      confirmButton = {
        Button(
          onClick = {
            val clean = textInput.trim()
            if (clean.isNotEmpty()) {
              onQuickEditWord(item.globalIndex, clean, selectedLevel, behindSubject)
            }
            editingWordItem = null
          },
          shape = CircleShape,
          colors = ButtonDefaults.buttonColors(containerColor = StudioCoral, contentColor = Color.White),
          modifier = Modifier.heightIn(min = 48.dp).testTag("timeline_word_edit_save"),
        ) {
          Text("Apply", fontWeight = FontWeight.SemiBold)
        }
      },
      dismissButton = {
        TextButton(
          onClick = { editingWordItem = null },
          modifier = Modifier.heightIn(min = 48.dp),
        ) {
          Text("Cancel", color = StudioTextSecondary)
        }
      },
    )
  }
}

@Composable
private fun TimelineHeaderIconAction(
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  contentDescription: String,
  active: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
) {
  Box(
    modifier =
      modifier
        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
        .minimumInteractiveComponentSize()
        .clip(CircleShape)
        .clickable(enabled = enabled, onClick = onClick)
        .semantics { this.contentDescription = contentDescription },
    contentAlignment = Alignment.Center,
  ) {
    Surface(
      color = if (active) StudioCoralContainer else StudioElevated,
      shape = CircleShape,
      modifier =
        Modifier.size(32.dp)
          .border(1.dp, if (active) StudioCoral else StudioHairline, CircleShape),
    ) {
      Box(contentAlignment = Alignment.Center) {
        Icon(
          imageVector = icon,
          contentDescription = null,
          tint =
            when {
              !enabled -> StudioTextSecondary.copy(alpha = 0.35f)
              active -> StudioCoralLight
              else -> StudioTextPrimary
            },
          modifier = Modifier.size(16.dp),
        )
      }
    }
  }
}

@Composable
private fun InlineWordActionPill(
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  label: String,
  active: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  destructive: Boolean = false,
) {
  val bg =
    when {
      destructive -> Color(0xFF2A1419)
      active -> StudioCoralContainer
      else -> StudioElevated
    }
  val border =
    when {
      destructive -> StudioError.copy(alpha = 0.45f)
      active -> StudioCoral
      else -> StudioHairline
    }
  val fg =
    when {
      destructive -> StudioError
      active -> StudioCoralLight
      else -> StudioTextPrimary
    }

  Box(
    modifier =
      modifier
        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
        .minimumInteractiveComponentSize()
        .clip(CircleShape)
        .clickable(onClick = onClick),
    contentAlignment = Alignment.Center,
  ) {
    Surface(
      color = bg,
      shape = CircleShape,
      modifier = Modifier.border(1.dp, border, CircleShape),
    ) {
      Row(
        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Icon(
          imageVector = icon,
          contentDescription = null,
          tint = fg,
          modifier = Modifier.size(14.dp),
        )
        Text(
          text = label,
          style = MaterialTheme.typography.labelSmall,
          fontWeight = FontWeight.SemiBold,
          color = fg,
          maxLines = 1,
          softWrap = false,
        )
      }
    }
  }
}

private fun extractFilmstripThumbnails(
  context: android.content.Context,
  videoUriString: String,
  durationMs: Long,
  frameCount: Int,
): List<Bitmap> {
  if (videoUriString.isBlank() || durationMs <= 0L || frameCount <= 0) return emptyList()
  val retriever = MediaMetadataRetriever()
  return try {
    val uri = Uri.parse(videoUriString)
    if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
      val f = File(uri.path!!)
      if (!f.exists() || !f.canRead()) return emptyList()
      retriever.setDataSource(f.absolutePath)
    } else {
      retriever.setDataSource(context, uri)
    }
    val frames = ArrayList<Bitmap>(frameCount)
    val stepUs = (durationMs * 1000L) / frameCount.coerceAtLeast(1)
    for (i in 0 until frameCount) {
      val timeUs = (i * stepUs + stepUs / 2L).coerceAtLeast(0L)
      val bmp =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
          retriever.getScaledFrameAtTime(
            timeUs,
            MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
            96,
            64,
          )
        } else {
          retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { raw ->
            val scaled = Bitmap.createScaledBitmap(raw, 96, 64, true)
            if (scaled !== raw) runCatching { raw.recycle() }
            scaled
          }
        }
      if (bmp != null) frames.add(bmp)
    }
    frames
  } catch (_: Throwable) {
    emptyList()
  } finally {
    runCatching { retriever.release() }
  }
}

private fun formatTimelineSec(ms: Long): String {
  val clamped = ms.coerceAtLeast(0L)
  val secs = clamped / 1000L
  val tenths = (clamped % 1000L) / 100L
  return "${secs}.${tenths}s"
}
