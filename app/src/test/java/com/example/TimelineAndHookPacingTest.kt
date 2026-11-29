package com.example

import com.example.captionstudio.domain.model.AnimationEasingType
import com.example.captionstudio.domain.model.CaptionComposition
import com.example.captionstudio.domain.model.CompositionElement
import com.example.captionstudio.domain.model.CompositionStyleVariant
import com.example.captionstudio.domain.model.DepthLayer
import com.example.captionstudio.domain.model.EntryAnimationType
import com.example.captionstudio.domain.model.FontRole
import com.example.captionstudio.domain.model.FontRoleOverrides
import com.example.captionstudio.domain.model.HierarchyLevel
import com.example.captionstudio.domain.model.HookPacingTemplate
import com.example.captionstudio.domain.model.LayerMotionEffect
import com.example.captionstudio.domain.model.SafeRegion
import com.example.captionstudio.domain.model.VideoAnalysisReport
import com.example.captionstudio.engine.LocalCompositionEngine
import com.example.captionstudio.presets.PresetCatalog
import com.example.captionstudio.ui.components.MAX_TIMELINE_ZOOM
import com.example.captionstudio.ui.components.MIN_TIMELINE_ZOOM
import com.example.captionstudio.ui.components.clampTimelineZoom
import com.example.captionstudio.ui.components.stepTimelineZoom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineAndHookPacingTest {

  private fun sampleHookAndBodyCompositions(): List<CaptionComposition> {
    val hook =
      CaptionComposition(
        id = "c_hook",
        startMs = 200L,
        endMs = 2200L,
        originalText = "Stop scrolling now",
        region = SafeRegion.LOWER_CENTER,
        elements =
          listOf(
            CompositionElement(
              id = "el_hook_1",
              text = "STOP",
              role = FontRole.HEAVY,
              hierarchyLevel = HierarchyLevel.DOMINANT,
              fontSizeSp = 36f,
            ),
            CompositionElement(
              id = "el_hook_2",
              text = "scrolling now",
              role = FontRole.SUPPORTING,
              hierarchyLevel = HierarchyLevel.SUPPORTING,
              fontSizeSp = 24f,
            ),
          ),
      )
    val body =
      CaptionComposition(
        id = "c_body",
        startMs = 3400L,
        endMs = 5800L,
        originalText = "Here is how the workflow works",
        region = SafeRegion.LOWER_CENTER,
        elements =
          listOf(
            CompositionElement(
              id = "el_body_1",
              text = "Here is how the workflow works",
              role = FontRole.SUPPORTING,
              hierarchyLevel = HierarchyLevel.DOMINANT,
              fontSizeSp = 28f,
            )
          ),
      )
    return listOf(hook, body)
  }

  @Test
  fun `timeline zoom clamping and stepping stay strictly within 0_5x to 4_0x`() {
    assertEquals(MIN_TIMELINE_ZOOM, clampTimelineZoom(0.1f), 0.0001f)
    assertEquals(MAX_TIMELINE_ZOOM, clampTimelineZoom(9.5f), 0.0001f)
    assertEquals(1.75f, clampTimelineZoom(1.75f), 0.0001f)

    assertEquals(1.5f, stepTimelineZoom(1.0f, zoomIn = true), 0.0001f)
    assertEquals(0.75f, stepTimelineZoom(1.0f, zoomIn = false), 0.0001f)
    assertEquals(MIN_TIMELINE_ZOOM, stepTimelineZoom(0.5f, zoomIn = false), 0.0001f)
    assertEquals(MAX_TIMELINE_ZOOM, stepTimelineZoom(4.0f, zoomIn = true), 0.0001f)
  }

  @Test
  fun `hook pacing templates expose exact required labels`() {
    assertEquals(
      listOf(
        "Viral Hook + Karaoke Body",
        "Behind-Subject Hook + Clean Subtitle",
        "Impact Hook + Pill Body",
        "Cinematic Hook + Minimal",
        "Uniform",
      ),
      HookPacingTemplate.entries.map { it.title },
    )
  }

  @Test
  fun `all 5 hook pacing options apply distinct hook vs body contrast and clear stale behind-subject flags`() {
    val activePreset = PresetCatalog.findById("editorial")
    val analysis = VideoAnalysisReport(subjectCoverageFraction = 0.34f, foregroundCoverage = 0.34f)
    val base = sampleHookAndBodyCompositions()

    // 1. Behind-Subject Hook + Clean Subtitle
    val behindRes =
      LocalCompositionEngine.applyHookPacingTemplate(
        compositions = base,
        template = HookPacingTemplate.BEHIND_HOOK_SUBTITLE_BODY,
        activePreset = activePreset,
        analysisReport = analysis,
        fontOverrides = FontRoleOverrides(),
      )
    assertEquals(1, behindRes.hookCount)
    assertEquals(1, behindRes.bodyCount)
    val behindHook = behindRes.compositions[0]
    val behindBody = behindRes.compositions[1]
    assertTrue(behindHook.hasBehindSubjectElements())
    assertEquals(CompositionStyleVariant.HERO_STACK, behindHook.styleVariant)
    assertFalse(behindBody.hasBehindSubjectElements())
    assertEquals(SafeRegion.LOWER_CENTER, behindBody.region)
    assertEquals(CompositionStyleVariant.STANDARD, behindBody.styleVariant)

    // 2. Switch directly from Behind-Subject to Impact Hook + Pill Body: must clear stale BEHIND_SUBJECT
    val impactRes =
      LocalCompositionEngine.applyHookPacingTemplate(
        compositions = behindRes.compositions,
        template = HookPacingTemplate.IMPACT_HOOK_PILL_BODY,
        activePreset = activePreset,
        analysisReport = analysis,
        fontOverrides = FontRoleOverrides(),
      )
    val impactHook = impactRes.compositions[0]
    val impactBody = impactRes.compositions[1]
    assertFalse(
      "Switching from Behind-Subject to Impact Hook must clear stale BEHIND_SUBJECT depth",
      impactHook.hasBehindSubjectElements(),
    )
    assertEquals(EntryAnimationType.SCALE_RISE, impactHook.entryAnimation)
    assertEquals(LayerMotionEffect.ZOOM_IN, impactHook.elements.first().motionEffect)
    assertNotEquals(impactHook.region, impactBody.region)
    assertEquals(SafeRegion.LOWER_CENTER, impactBody.region)

    // 3. Cinematic Hook + Minimal: distinct serif/tracking + decelerate slide-up vs standard body
    val cinemaRes =
      LocalCompositionEngine.applyHookPacingTemplate(
        compositions = impactRes.compositions,
        template = HookPacingTemplate.CINEMATIC_HOOK_MINIMAL,
        activePreset = activePreset,
        analysisReport = analysis,
        fontOverrides = FontRoleOverrides(),
      )
    val cinemaHook = cinemaRes.compositions[0]
    val cinemaBody = cinemaRes.compositions[1]
    assertFalse(cinemaHook.hasBehindSubjectElements())
    assertEquals(EntryAnimationType.SLIDE_UP, cinemaHook.entryAnimation)
    assertEquals(AnimationEasingType.DECELERATE, cinemaHook.easing)
    assertEquals(0.14f, cinemaHook.elements.first().letterSpacingEm, 0.001f)
    assertEquals(SafeRegion.LOWER_CENTER, cinemaBody.region)

    // 4. Viral Hook + Karaoke Body
    val viralRes =
      LocalCompositionEngine.applyHookPacingTemplate(
        compositions = cinemaRes.compositions,
        template = HookPacingTemplate.VIRAL_HOOK_KARAOKE_BODY,
        activePreset = activePreset,
        analysisReport = analysis,
        fontOverrides = FontRoleOverrides(),
      )
    val viralHook = viralRes.compositions[0]
    val viralBody = viralRes.compositions[1]
    assertEquals(EntryAnimationType.FADE_POP, viralHook.entryAnimation)
    assertEquals(LayerMotionEffect.POP_IN, viralHook.elements.first().motionEffect)
    assertEquals(SafeRegion.LOWER_CENTER, viralBody.region)
    assertFalse(viralBody.hasBehindSubjectElements())

    // 5. Uniform reset normalizes hook & body evenly to activePreset
    val uniformRes =
      LocalCompositionEngine.applyHookPacingTemplate(
        compositions = behindRes.compositions,
        template = HookPacingTemplate.UNIFORM_RESET,
        activePreset = activePreset,
        analysisReport = analysis,
        fontOverrides = FontRoleOverrides(),
      )
    assertEquals(0, uniformRes.hookCount)
    assertEquals(2, uniformRes.bodyCount)
    assertEquals(uniformRes.compositions[0].region, uniformRes.compositions[1].region)
    assertEquals(uniformRes.compositions[0].depthLayer, uniformRes.compositions[1].depthLayer)
    assertEquals(uniformRes.compositions[0].entryAnimation, uniformRes.compositions[1].entryAnimation)
    assertEquals(activePreset.heavyFontId, uniformRes.compositions[0].elements.first().fontFamilyId)
    assertEquals(activePreset.supportingFontId, uniformRes.compositions[1].elements.first().fontFamilyId)
  }
}
