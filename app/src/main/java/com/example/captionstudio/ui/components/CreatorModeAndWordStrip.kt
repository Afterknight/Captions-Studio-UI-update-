package com.example.captionstudio.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.captionstudio.data.preferences.AsrEnginePreference
import com.example.captionstudio.domain.model.CaptionComposition
import com.example.captionstudio.domain.model.HierarchyLevel
import com.example.captionstudio.domain.model.HookPacingTemplate
import com.example.captionstudio.domain.model.KaraokeHighlightMode
import com.example.captionstudio.domain.model.PresetCategory
import com.example.captionstudio.domain.model.PresetDefinition
import com.example.captionstudio.domain.model.SafeRegion
import com.example.captionstudio.domain.model.VideoAnalysisReport
import com.example.captionstudio.engine.KineticCompositionRenderer
import com.example.captionstudio.engine.LocalCompositionEngine
import com.example.captionstudio.presets.PresetCatalog
import com.example.ui.theme.StudioCard
import com.example.ui.theme.StudioCoral
import com.example.ui.theme.StudioCoralContainer
import com.example.ui.theme.StudioCoralLight
import com.example.ui.theme.StudioElevated
import com.example.ui.theme.StudioHairline
import com.example.ui.theme.StudioHairlineStrong
import com.example.ui.theme.StudioObsidian
import com.example.ui.theme.StudioTextPrimary
import com.example.ui.theme.StudioTextSecondary

enum class CreatorSubTool {
  NONE,
  CAPTION_STYLES,
  HOOK_PACING,
}

/**
 * CapCut-Style Root Bottom Mode Bar & Creator Mode Sub-Toolbar:
 * - Root state: Two primary mode buttons (**Creator Mode** and **Pro Inspector**).
 * - Creator Mode active: Replaces the root bar with `<` Back and **ONLY two buttons**:
 *   1. **Caption Styles**
 *   2. **Hook & Pacing**
 */
@Composable
fun EditorBottomModeToolbar(
  showCreatorSubToolbar: Boolean,
  isProInspectorActive: Boolean,
  activeCreatorSubTool: CreatorSubTool,
  onEnterCreatorMode: () -> Unit,
  onSelectProInspector: () -> Unit,
  onBackFromCreatorSubToolbar: () -> Unit,
  onSelectCreatorSubTool: (CreatorSubTool) -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    color = Color(0xFF101118),
    modifier =
      modifier
        .fillMaxWidth()
        .border(0.8.dp, StudioHairline)
        .navigationBarsPadding(),
  ) {
    AnimatedContent(
      targetState = showCreatorSubToolbar,
      transitionSpec = {
        if (targetState) {
          (slideInHorizontally(tween(220, easing = FastOutSlowInEasing)) { it / 4 } + fadeIn(tween(180))) togetherWith
            (slideOutHorizontally(tween(160)) { -it / 6 } + fadeOut(tween(140)))
        } else {
          (slideInHorizontally(tween(220, easing = FastOutSlowInEasing)) { -it / 4 } + fadeIn(tween(180))) togetherWith
            (slideOutHorizontally(tween(160)) { it / 6 } + fadeOut(tween(140)))
        }
      },
      label = "bottom_mode_toolbar_transition",
    ) { inCreatorSubBar ->
      if (!inCreatorSubBar) {
        // Root Two-Button Bottom Mode Bar: Creator Mode | Pro Inspector
        Row(
          modifier =
            Modifier.fillMaxWidth()
              .padding(horizontal = 14.dp, vertical = 8.dp),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          val creatorHighlighted = !isProInspectorActive
          BottomModePillButton(
            icon = Icons.Filled.AutoAwesome,
            label = stringResource(R.string.editor_mode_creator),
            selected = creatorHighlighted,
            onClick = onEnterCreatorMode,
            modifier = Modifier.weight(1f).testTag("editor_mode_creator"),
          )
          BottomModePillButton(
            icon = Icons.Rounded.Tune,
            label = stringResource(R.string.editor_mode_pro),
            selected = isProInspectorActive,
            onClick = onSelectProInspector,
            modifier = Modifier.weight(1f).testTag("editor_mode_pro"),
          )
        }
      } else {
        // CapCut-Style Creator Mode Sub-Toolbar: < Back + ONLY Caption Styles & Hook & Pacing
        Row(
          modifier =
            Modifier.fillMaxWidth()
              .padding(horizontal = 10.dp, vertical = 8.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          val backCd = stringResource(R.string.creator_subtoolbar_back_cd)
          Box(
            modifier =
              Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .minimumInteractiveComponentSize()
                .clip(CircleShape)
                .clickable(onClick = onBackFromCreatorSubToolbar)
                .semantics { contentDescription = backCd }
                .testTag("creator_subtoolbar_back"),
            contentAlignment = Alignment.Center,
          ) {
            Surface(
              color = StudioElevated,
              shape = CircleShape,
              modifier = Modifier.size(40.dp).border(1.dp, StudioHairlineStrong, CircleShape),
            ) {
              Box(contentAlignment = Alignment.Center) {
                Icon(
                  imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                  contentDescription = null,
                  tint = StudioTextPrimary,
                  modifier = Modifier.size(22.dp),
                )
              }
            }
          }

          BottomModePillButton(
            icon = Icons.Filled.AutoAwesome,
            label = stringResource(R.string.creator_subtoolbar_styles),
            selected = activeCreatorSubTool == CreatorSubTool.CAPTION_STYLES,
            onClick = {
              onSelectCreatorSubTool(
                if (activeCreatorSubTool == CreatorSubTool.CAPTION_STYLES) CreatorSubTool.NONE
                else CreatorSubTool.CAPTION_STYLES
              )
            },
            modifier = Modifier.weight(1f).testTag("creator_subtoolbar_styles"),
          )

          BottomModePillButton(
            icon = Icons.Filled.Bolt,
            label = stringResource(R.string.creator_subtoolbar_hook_pacing),
            selected = activeCreatorSubTool == CreatorSubTool.HOOK_PACING,
            onClick = {
              onSelectCreatorSubTool(
                if (activeCreatorSubTool == CreatorSubTool.HOOK_PACING) CreatorSubTool.NONE
                else CreatorSubTool.HOOK_PACING
              )
            },
            modifier = Modifier.weight(1f).testTag("creator_subtoolbar_hook_pacing"),
          )
        }
      }
    }
  }
}

@Composable
private fun BottomModePillButton(
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  label: String,
  selected: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    onClick = onClick,
    color = if (selected) StudioCoral else StudioElevated,
    shape = RoundedCornerShape(14.dp),
    modifier =
      modifier
        .heightIn(min = 48.dp)
        .minimumInteractiveComponentSize()
        .border(
          width = 1.dp,
          color = if (selected) StudioCoralLight else StudioHairline,
          shape = RoundedCornerShape(14.dp),
        ),
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
      horizontalArrangement = Arrangement.Center,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
        imageVector = icon,
        contentDescription = null,
        tint = if (selected) Color.White else StudioCoralLight,
        modifier = Modifier.size(17.dp),
      )
      Spacer(Modifier.width(7.dp))
      Text(
        text = label,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = if (selected) Color.White else StudioTextPrimary,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

/**
 * Contextual Quick-Look Macro Sliders (**Size**, **Height**, **Energy**).
 * Hidden by default and animated into view ONLY when a caption block is tapped/selected in the
 * unified timeline, hiding again when tapping empty timeline space or deselecting.
 */
@Composable
fun ContextualQuickLookMacrosBar(
  selectedComp: CaptionComposition,
  onScaleAllText: (Float) -> Unit,
  onSetAllHeight: (Float) -> Unit,
  onSetAllEnergy: (Float) -> Unit,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val avgSizeNorm =
    remember(selectedComp.id) {
      val dom = selectedComp.elements.firstOrNull { it.hierarchyLevel == HierarchyLevel.DOMINANT }
      ((dom?.fontSizeSp ?: 52f) / 52f).coerceIn(0.72f, 1.35f)
    }
  var sizeSlider by remember(selectedComp.id) { mutableFloatStateOf(avgSizeNorm) }
  var heightSlider by remember(selectedComp.id) {
    mutableFloatStateOf(selectedComp.anchorYFraction.coerceIn(0.14f, 0.86f))
  }
  var energySlider by remember(selectedComp.id) {
    val speedNorm = 1f - (((selectedComp.entryDurationMs) - 90f) / 180f).coerceIn(0f, 1f)
    mutableFloatStateOf(speedNorm)
  }

  Column(
    modifier =
      modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(16.dp))
        .background(Color(0xFF14161F))
        .border(1.dp, StudioCoral.copy(alpha = 0.42f), RoundedCornerShape(16.dp))
        .padding(horizontal = 12.dp, vertical = 6.dp)
        .testTag("contextual_quick_look_macros"),
    verticalArrangement = Arrangement.spacedBy(2.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.weight(1f),
      ) {
        Text(
          text = stringResource(R.string.creator_macros_title),
          style = MaterialTheme.typography.labelLarge,
          fontWeight = FontWeight.SemiBold,
          color = StudioCoralLight,
        )
        Text(
          text = "• ${selectedComp.originalText.take(26)}",
          style = MaterialTheme.typography.labelSmall,
          color = StudioTextSecondary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      val dismissCd = stringResource(R.string.creator_macros_dismiss_cd)
      Box(
        modifier =
          Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .minimumInteractiveComponentSize()
            .clip(CircleShape)
            .clickable(onClick = onDismiss)
            .semantics { contentDescription = dismissCd }
            .testTag("contextual_macros_dismiss_button"),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          imageVector = Icons.Filled.Close,
          contentDescription = null,
          tint = StudioTextSecondary,
          modifier = Modifier.size(16.dp),
        )
      }
    }

    CompactMacroSliderRow(
      label = "Size",
      valueText = "${(sizeSlider * 100).toInt()}%",
      value = sizeSlider,
      range = 0.72f..1.35f,
      onValueChange = {
        sizeSlider = it
        onScaleAllText(it)
      },
      tag = "macro_slider_size",
    )
    CompactMacroSliderRow(
      label = "Height",
      valueText = "${(heightSlider * 100).toInt()}%",
      value = heightSlider,
      range = 0.14f..0.86f,
      onValueChange = {
        heightSlider = it
        onSetAllHeight(it)
      },
      tag = "macro_slider_height",
    )
    CompactMacroSliderRow(
      label = "Energy",
      valueText =
        when {
          energySlider > 0.72f -> "Punchy"
          energySlider > 0.38f -> "Balanced"
          else -> "Cinematic"
        },
      value = energySlider,
      range = 0f..1f,
      onValueChange = {
        energySlider = it
        onSetAllEnergy(it)
      },
      tag = "macro_slider_energy",
    )
  }
}

@Composable
private fun CompactMacroSliderRow(
  label: String,
  valueText: String,
  value: Float,
  range: ClosedFloatingPointRange<Float>,
  onValueChange: (Float) -> Unit,
  tag: String,
) {
  Row(
    modifier = Modifier.fillMaxWidth().heightIn(min = 38.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      fontWeight = FontWeight.Medium,
      color = StudioTextSecondary,
      modifier = Modifier.width(46.dp),
    )
    Slider(
      value = value.coerceIn(range.start, range.endInclusive),
      onValueChange = onValueChange,
      valueRange = range,
      colors =
        SliderDefaults.colors(
          thumbColor = StudioCoralLight,
          activeTrackColor = StudioCoral,
          inactiveTrackColor = StudioObsidian,
        ),
      modifier = Modifier.weight(1f).testTag(tag),
    )
    Text(
      text = valueText,
      style = MaterialTheme.typography.labelSmall,
      color = StudioCoralLight,
      fontWeight = FontWeight.SemiBold,
      maxLines = 1,
      softWrap = false,
      modifier = Modifier.width(56.dp),
    )
  }
}

/**
 * Compact bottom horizontal strip of **small square live-preview cards** for every caption style,
 * featuring a prominent **`^` (Up Arrow) expand button** that animates into [FullScreenStyleGalleryOverlay].
 */
@Composable
fun CreatorCaptionStylesStrip(
  activePresetId: String,
  customPresets: List<PresetDefinition>,
  onApplyPreset: (String) -> Unit,
  onExpandFullScreen: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val renderer = remember(context) { KineticCompositionRenderer(context) }
  var filter by remember { mutableStateOf("all") }

  val visiblePresets =
    remember(customPresets, filter) {
      when (filter) {
        "normal" -> PresetCatalog.normalPresets
        "kinetic" -> customPresets + PresetCatalog.kineticPresets
        else -> customPresets + PresetCatalog.presets
      }
    }

  Column(
    modifier =
      modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
        .background(Color(0xFF13151D))
        .border(1.dp, StudioHairlineStrong, RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
        .padding(top = 6.dp, bottom = 10.dp)
        .testTag("creator_styles_compact_strip"),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    // Strip Header: Category filter pills + prominent `^` Up Arrow expand button
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Row(
        modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        listOf(
          "all" to "All (${customPresets.size + PresetCatalog.presets.size})",
          "normal" to "Normal",
          "kinetic" to "Kinetic",
        ).forEach { (key, title) ->
          val chosen = filter == key
          Surface(
            onClick = { filter = key },
            color = if (chosen) StudioCoralContainer else StudioElevated,
            shape = CircleShape,
            modifier =
              Modifier.heightIn(min = 34.dp)
                .border(1.dp, if (chosen) StudioCoral else StudioHairline, CircleShape)
                .testTag("creator_style_filter_$key"),
          ) {
            Box(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
              Text(
                text = title,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Medium,
                color = if (chosen) StudioCoralLight else StudioTextSecondary,
                maxLines = 1,
                softWrap = false,
              )
            }
          }
        }
      }

      Spacer(Modifier.width(6.dp))

      // Prominent `^` (Up Arrow) expand button opening Full-Screen Style Gallery
      val expandCd = stringResource(R.string.creator_styles_expand_cd)
      Box(
        modifier =
          Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .minimumInteractiveComponentSize()
            .clip(CircleShape)
            .clickable(onClick = onExpandFullScreen)
            .semantics { contentDescription = expandCd }
            .testTag("expand_styles_gallery_button"),
        contentAlignment = Alignment.Center,
      ) {
        Surface(
          color = StudioCoralContainer,
          shape = CircleShape,
          modifier = Modifier.size(36.dp).border(1.2.dp, StudioCoral, CircleShape),
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(
              imageVector = Icons.Rounded.KeyboardArrowUp,
              contentDescription = null,
              tint = StudioCoralLight,
              modifier = Modifier.size(22.dp),
            )
          }
        }
      }
    }

    // Horizontal strip of small square live-preview cards
    LazyRow(
      contentPadding = PaddingValues(horizontal = 12.dp),
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      items(visiblePresets, key = { it.id }) { preset ->
        SquareLiveStylePreviewTile(
          preset = preset,
          isSelected = preset.id == activePresetId,
          renderer = renderer,
          squareSize = 78.dp,
          onClick = { onApplyPreset(preset.id) },
          modifier = Modifier.testTag("style_square_card_${preset.id}"),
        )
      }
    }
  }
}

/**
 * Full-Screen Style Gallery Page expanded from the `^` button on [CreatorCaptionStylesStrip],
 * providing spacious 2-column live-rendered style cards for every caption style.
 */
@Composable
fun FullScreenStyleGalleryOverlay(
  activePresetId: String,
  customPresets: List<PresetDefinition>,
  onApplyPreset: (String) -> Unit,
  onCollapse: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val renderer = remember(context) { KineticCompositionRenderer(context) }
  var filter by remember { mutableStateOf("all") }

  val visiblePresets =
    remember(customPresets, filter) {
      when (filter) {
        "normal" -> PresetCatalog.normalPresets
        "kinetic" -> PresetCatalog.kineticPresets
        "custom" -> customPresets
        else -> customPresets + PresetCatalog.presets
      }
    }

  Column(
    modifier =
      modifier
        .fillMaxSize()
        .background(StudioObsidian)
        .statusBarsPadding()
        .navigationBarsPadding()
        .testTag("fullscreen_style_gallery"),
  ) {
    // Top Gallery Header with prominent Collapse (`v`) button
    Row(
      modifier =
        Modifier.fillMaxWidth()
          .padding(horizontal = 14.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = stringResource(R.string.creator_styles_gallery_title),
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.Bold,
          color = StudioTextPrimary,
        )
        Text(
          text = "${visiblePresets.size} live caption styles • Tap any look to apply",
          style = MaterialTheme.typography.labelSmall,
          color = StudioTextSecondary,
        )
      }

      val collapseCd = stringResource(R.string.creator_styles_collapse_cd)
      Box(
        modifier =
          Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .minimumInteractiveComponentSize()
            .clip(CircleShape)
            .clickable(onClick = onCollapse)
            .semantics { contentDescription = collapseCd }
            .testTag("collapse_styles_gallery_button"),
        contentAlignment = Alignment.Center,
      ) {
        Surface(
          color = StudioElevated,
          shape = CircleShape,
          modifier = Modifier.size(40.dp).border(1.dp, StudioHairlineStrong, CircleShape),
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(
              imageVector = Icons.Rounded.KeyboardArrowDown,
              contentDescription = null,
              tint = StudioTextPrimary,
              modifier = Modifier.size(24.dp),
            )
          }
        }
      }
    }

    // Category filter bar
    Row(
      modifier =
        Modifier.fillMaxWidth()
          .horizontalScroll(rememberScrollState())
          .padding(horizontal = 14.dp, vertical = 4.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      val filters =
        buildList {
          add("all" to "All (${customPresets.size + PresetCatalog.presets.size})")
          add("normal" to "Normal (${PresetCatalog.normalPresets.size})")
          add("kinetic" to "Kinetic (${PresetCatalog.kineticPresets.size})")
          if (customPresets.isNotEmpty()) add("custom" to "Cloned (${customPresets.size})")
        }
      filters.forEach { (key, title) ->
        val chosen = filter == key
        Surface(
          onClick = { filter = key },
          color = if (chosen) StudioCoral else StudioElevated,
          shape = CircleShape,
          modifier =
            Modifier.heightIn(min = 40.dp)
              .border(1.dp, if (chosen) StudioCoralLight else StudioHairline, CircleShape)
              .testTag("gallery_style_filter_$key"),
        ) {
          Box(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
            Text(
              text = title,
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.SemiBold,
              color = if (chosen) Color.White else StudioTextSecondary,
              maxLines = 1,
              softWrap = false,
            )
          }
        }
      }
    }

    Spacer(Modifier.height(6.dp))

    // 2-Column Adaptive Grid of Clear Live-Preview Cards
    LazyVerticalGrid(
      columns = GridCells.Adaptive(minSize = 156.dp),
      contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
      horizontalArrangement = Arrangement.spacedBy(12.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
      modifier = Modifier.fillMaxSize(),
    ) {
      items(visiblePresets, key = { it.id }) { preset ->
        val isSelected = preset.id == activePresetId
        val previewComp = remember(preset.id) { buildPresetLivePreviewCompositions(preset, compact = false) }
        val displayName =
          remember(preset.name) {
            preset.name.lowercase().split(' ').joinToString(" ") { w ->
              w.replaceFirstChar { it.uppercase() }
            }
          }

        Surface(
          onClick = { onApplyPreset(preset.id) },
          color = if (isSelected) Color(0xFF1F181D) else StudioCard,
          shape = RoundedCornerShape(18.dp),
          modifier =
            Modifier.fillMaxWidth()
              .border(
                width = if (isSelected) 1.8.dp else 1.dp,
                color = if (isSelected) StudioCoral else StudioHairline,
                shape = RoundedCornerShape(18.dp),
              )
              .testTag("fullscreen_style_card_${preset.id}"),
        ) {
          Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
              modifier =
                Modifier.fillMaxWidth()
                  .aspectRatio(1.22f)
                  .clip(RoundedCornerShape(12.dp))
                  .background(
                    Brush.verticalGradient(listOf(Color(0xFF20202B), Color(0xFF0D0E14)))
                  )
                  .border(1.dp, StudioHairline, RoundedCornerShape(12.dp)),
            ) {
              Canvas(modifier = Modifier.fillMaxSize()) {
                drawIntoCanvas { canvas ->
                  renderer.drawAtTime(
                    canvas = canvas.nativeCanvas,
                    canvasWidth = size.width.toInt(),
                    canvasHeight = size.height.toInt(),
                    compositions = previewComp,
                    positionMs = 1500L,
                    shadowMultiplier = preset.shadowRadiusFactor,
                  )
                }
              }

              if (isSelected) {
                Surface(
                  color = StudioCoral,
                  shape = CircleShape,
                  modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp),
                ) {
                  Box(contentAlignment = Alignment.Center) {
                    Icon(
                      Icons.Filled.Check,
                      contentDescription = "Active style",
                      tint = Color.White,
                      modifier = Modifier.size(14.dp),
                    )
                  }
                }
              } else if (preset.isCustomCloned) {
                Surface(
                  color = Color.Black.copy(alpha = 0.65f),
                  shape = CircleShape,
                  modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp),
                ) {
                  Box(contentAlignment = Alignment.Center) {
                    Icon(
                      Icons.Filled.Star,
                      contentDescription = "Cloned style",
                      tint = StudioCoralLight,
                      modifier = Modifier.size(13.dp),
                    )
                  }
                }
              }
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
              ) {
                Box(
                  modifier =
                    Modifier.size(7.dp)
                      .clip(CircleShape)
                      .background(
                        if (preset.category == PresetCategory.NORMAL) Color(0xFF8BE9FD)
                        else StudioCoralLight
                      )
                )
                Text(
                  text = displayName,
                  style = MaterialTheme.typography.labelLarge,
                  fontWeight = FontWeight.SemiBold,
                  color = if (isSelected) StudioCoralLight else StudioTextPrimary,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
              Text(
                text =
                  if (preset.defaultKaraokeMode != KaraokeHighlightMode.OFF) {
                    "${preset.category.label} • ${preset.defaultKaraokeMode.label}"
                  } else {
                    preset.tagline
                  },
                style = MaterialTheme.typography.labelSmall,
                color = StudioTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun SquareLiveStylePreviewTile(
  preset: PresetDefinition,
  isSelected: Boolean,
  renderer: KineticCompositionRenderer,
  squareSize: Dp,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val previewComp = remember(preset.id) { buildPresetLivePreviewCompositions(preset, compact = true) }
  val shortName =
    remember(preset.name) {
      preset.name.lowercase().split(' ').joinToString(" ") { w ->
        w.replaceFirstChar { it.uppercase() }
      }
    }

  Column(
    modifier =
      modifier
        .width(squareSize)
        .clip(RoundedCornerShape(14.dp))
        .clickable(onClick = onClick),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Box(
      modifier =
        Modifier.size(squareSize)
          .clip(RoundedCornerShape(14.dp))
          .background(
            Brush.verticalGradient(listOf(Color(0xFF21212D), Color(0xFF0E0F15)))
          )
          .border(
            width = if (isSelected) 2.dp else 1.dp,
            color = if (isSelected) StudioCoral else StudioHairlineStrong,
            shape = RoundedCornerShape(14.dp),
          ),
    ) {
      Canvas(modifier = Modifier.fillMaxSize()) {
        drawIntoCanvas { canvas ->
          renderer.drawAtTime(
            canvas = canvas.nativeCanvas,
            canvasWidth = size.width.toInt(),
            canvasHeight = size.height.toInt(),
            compositions = previewComp,
            positionMs = 1500L,
            shadowMultiplier = preset.shadowRadiusFactor,
          )
        }
      }

      if (isSelected) {
        Surface(
          color = StudioCoral,
          shape = CircleShape,
          modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(18.dp),
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(
              Icons.Filled.Check,
              contentDescription = "Selected",
              tint = Color.White,
              modifier = Modifier.size(11.dp),
            )
          }
        }
      } else if (preset.isCustomCloned) {
        Icon(
          Icons.Filled.Star,
          contentDescription = null,
          tint = StudioCoralLight,
          modifier = Modifier.align(Alignment.TopEnd).padding(5.dp).size(12.dp),
        )
      }
    }

    Text(
      text = shortName,
      style = MaterialTheme.typography.labelSmall,
      fontSize = 10.sp,
      fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
      color = if (isSelected) StudioCoralLight else StudioTextSecondary,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

private fun buildPresetLivePreviewCompositions(
  preset: PresetDefinition,
  compact: Boolean,
): List<CaptionComposition> {
  val sampleText =
    when {
      preset.id in PresetCatalog.signaturePresetIds -> "Big Idea"
      preset.category == PresetCategory.NORMAL -> "Watch This"
      else -> "BIG HOOK"
    }
  val generated =
    LocalCompositionEngine.generateCompositions(
      transcript = sampleText,
      wordTimings = emptyList(),
      totalDurationMs = 3000L,
      preset = preset,
      analysisReport = VideoAnalysisReport(),
    )
  val maxSp = if (compact) 46f else 54f
  val minSp = if (compact) 18f else 22f
  return generated.take(1).map { comp ->
    comp.copy(
      startMs = 0L,
      endMs = 3000L,
      region = SafeRegion.CENTER,
      anchorXFraction = 0.50f,
      anchorYFraction = 0.52f,
      backgroundMaskEnabled = false,
      elements =
        comp.elements.map { el ->
          el.copy(
            fontSizeSp = (el.fontSizeSp * if (compact) 1.15f else 1.25f).coerceIn(minSp, maxSp)
          )
        },
    )
  }
}

/**
 * CapCut-style Hook & B-Roll Pacing options sheet applying distinct 0–3s hook contrast vs body
 * styling immediately on tap across all 5 templates.
 */
@Composable
fun CreatorHookPacingSheet(
  activeTemplate: HookPacingTemplate?,
  onSelectTemplate: (HookPacingTemplate) -> Unit,
  onClose: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier =
      modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
        .background(Color(0xFF13151D))
        .border(1.dp, StudioHairlineStrong, RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
        .padding(top = 8.dp, bottom = 10.dp)
        .testTag("creator_hook_pacing_sheet"),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        modifier = Modifier.weight(1f),
      ) {
        Icon(
          imageVector = Icons.Filled.Bolt,
          contentDescription = null,
          tint = Color(0xFFFFD166),
          modifier = Modifier.size(18.dp),
        )
        Column {
          Text(
            text = stringResource(R.string.creator_hook_sheet_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = StudioTextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Text(
            text = stringResource(R.string.creator_hook_sheet_subtitle),
            style = MaterialTheme.typography.labelSmall,
            color = StudioTextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
      Box(
        modifier =
          Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .minimumInteractiveComponentSize()
            .clip(CircleShape)
            .clickable(onClick = onClose)
            .testTag("hook_sheet_close_button"),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          imageVector = Icons.Filled.Close,
          contentDescription = "Close Hook & Pacing",
          tint = StudioTextSecondary,
          modifier = Modifier.size(18.dp),
        )
      }
    }

    LazyColumn(
      modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp),
      contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      items(HookPacingTemplate.entries, key = { it.id }) { tpl ->
        val isChosen = activeTemplate == tpl
        val hookBadge =
          when (tpl) {
            HookPacingTemplate.VIRAL_HOOK_KARAOKE_BODY -> "0–3s Impact" to "Karaoke Body"
            HookPacingTemplate.BEHIND_HOOK_SUBTITLE_BODY -> "0–3s Behind" to "Clean Sub"
            HookPacingTemplate.IMPACT_HOOK_PILL_BODY -> "0–3s Slam" to "Pill Sweep"
            HookPacingTemplate.CINEMATIC_HOOK_MINIMAL -> "0–3s Serif" to "Minimal"
            HookPacingTemplate.UNIFORM_RESET -> "All Uniform" to "Current Preset"
          }

        Surface(
          onClick = { onSelectTemplate(tpl) },
          color = if (isChosen) StudioCoralContainer.copy(alpha = 0.85f) else StudioElevated,
          shape = RoundedCornerShape(14.dp),
          modifier =
            Modifier.fillMaxWidth()
              .heightIn(min = 54.dp)
              .border(
                width = if (isChosen) 1.5.dp else 1.dp,
                color = if (isChosen) StudioCoral else StudioHairline,
                shape = RoundedCornerShape(14.dp),
              )
              .testTag("creator_hook_template_${tpl.id}"),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
              Text(
                text = tpl.title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = if (isChosen) Color.White else StudioTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
              Text(
                text = tpl.subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = if (isChosen) Color.White.copy(alpha = 0.82f) else StudioTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }

            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(3.dp)) {
              Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Surface(color = Color(0xFF2D2315), shape = CircleShape) {
                  Text(
                    text = hookBadge.first,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFFFFD166),
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                  )
                }
                Surface(color = Color(0xFF192732), shape = CircleShape) {
                  Text(
                    text = hookBadge.second,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color(0xFF8BE9FD),
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                  )
                }
              }
            }

            if (isChosen) {
              Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = "Active pacing",
                tint = StudioCoralLight,
                modifier = Modifier.size(18.dp),
              )
            }
          }
        }
      }
    }
  }
}

/**
 * Compact, M3-compliant (48dp touch target) offline ASR engine selector pill letting any user
 * (even on <4 GB RAM devices) switch cleanly between `Auto (Whisper / Vosk)`, `Whisper Small`,
 * and `Vosk Fast`.
 */
@Composable
fun AsrEngineSelectorPill(
  preference: AsrEnginePreference,
  isUnder4GbRam: Boolean,
  onSelectPreference: (AsrEnginePreference) -> Unit,
  modifier: Modifier = Modifier,
) {
  var expanded by remember { mutableStateOf(false) }
  val pillLabel =
    when (preference) {
      AsrEnginePreference.AUTO ->
        if (isUnder4GbRam) stringResource(R.string.asr_engine_pill_auto_vosk)
        else stringResource(R.string.asr_engine_pill_auto_whisper)
      AsrEnginePreference.WHISPER_SMALL -> stringResource(R.string.asr_engine_pill_whisper)
      AsrEnginePreference.VOSK_FAST -> stringResource(R.string.asr_engine_pill_vosk)
    }
  val selectorCd = stringResource(R.string.asr_engine_selector_cd)
  val isManualOverride = preference != AsrEnginePreference.AUTO

  Box(modifier = modifier) {
    Surface(
      onClick = { expanded = true },
      color = if (isManualOverride) StudioCoralContainer else StudioElevated,
      shape = CircleShape,
      modifier =
        Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
          .minimumInteractiveComponentSize()
          .border(
            1.dp,
            if (isManualOverride) StudioCoral else StudioHairline,
            CircleShape,
          )
          .semantics { contentDescription = "$selectorCd: $pillLabel" },
    ) {
      Row(
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
      ) {
        Icon(
          imageVector = Icons.Filled.Memory,
          contentDescription = null,
          tint = if (isManualOverride) StudioCoralLight else StudioTextSecondary,
          modifier = Modifier.size(16.dp),
        )
        Text(
          text = pillLabel,
          style = MaterialTheme.typography.labelMedium,
          fontWeight = FontWeight.Medium,
          color = if (isManualOverride) StudioCoralLight else StudioTextPrimary,
          maxLines = 1,
          softWrap = false,
          overflow = TextOverflow.Ellipsis,
        )
        Icon(
          imageVector = Icons.Filled.ArrowDropDown,
          contentDescription = null,
          tint = if (isManualOverride) StudioCoralLight else StudioTextSecondary,
          modifier = Modifier.size(18.dp),
        )
      }
    }

    DropdownMenu(
      expanded = expanded,
      onDismissRequest = { expanded = false },
      containerColor = StudioCard,
    ) {
      val options =
        listOf(
          Triple(
            AsrEnginePreference.AUTO,
            stringResource(R.string.asr_engine_option_auto),
            if (isUnder4GbRam) stringResource(R.string.asr_engine_option_auto_sub_vosk)
            else stringResource(R.string.asr_engine_option_auto_sub_whisper),
          ),
          Triple(
            AsrEnginePreference.WHISPER_SMALL,
            stringResource(R.string.asr_engine_option_whisper),
            stringResource(R.string.asr_engine_option_whisper_sub),
          ),
          Triple(
            AsrEnginePreference.VOSK_FAST,
            stringResource(R.string.asr_engine_option_vosk),
            stringResource(R.string.asr_engine_option_vosk_sub),
          ),
        )
      options.forEach { (option, title, subtitle) ->
        val isChosen = preference == option
        DropdownMenuItem(
          text = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
              Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (isChosen) FontWeight.SemiBold else FontWeight.Medium,
                color = if (isChosen) StudioCoralLight else StudioTextPrimary,
              )
              Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = StudioTextSecondary,
              )
            }
          },
          trailingIcon = {
            if (isChosen) {
              Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = null,
                tint = StudioCoralLight,
                modifier = Modifier.size(18.dp),
              )
            }
          },
          onClick = {
            expanded = false
            onSelectPreference(option)
          },
          modifier = Modifier.testTag("asr_engine_option_${option.name.lowercase()}"),
        )
      }
    }
  }
}
