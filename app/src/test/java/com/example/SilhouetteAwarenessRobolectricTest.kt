package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.captionstudio.domain.model.BackgroundPocket
import com.example.captionstudio.domain.model.BackgroundPocketRegion
import com.example.captionstudio.domain.model.CaptionComposition
import com.example.captionstudio.domain.model.CompositionElement
import com.example.captionstudio.domain.model.DepthLayer
import com.example.captionstudio.domain.model.FontRole
import com.example.captionstudio.domain.model.HierarchyLevel
import com.example.captionstudio.domain.model.NormalizedRect
import com.example.captionstudio.domain.model.SafeRegion
import com.example.captionstudio.domain.model.ShotVisualAnalysis
import com.example.captionstudio.domain.model.TextAlignment
import com.example.captionstudio.domain.model.VideoAnalysisReport
import com.example.captionstudio.domain.model.WordTiming
import android.graphics.Bitmap
import androidx.media3.common.C
import com.example.captionstudio.engine.CompositionValidator
import com.example.captionstudio.engine.LocalCompositionEngine
import com.example.captionstudio.media.SubjectMaskProcessor
import com.example.captionstudio.media.VideoAnalysisService
import com.example.captionstudio.media.VideoExportService
import com.example.captionstudio.presets.PresetCatalog
import java.util.concurrent.CompletableFuture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SilhouetteAwarenessRobolectricTest {

  private fun buildSyntheticMask(
    width: Int = 100,
    height: Int = 100,
    isForeground: (x: Float, y: Float) -> Boolean,
  ): FloatArray {
    val probs = FloatArray(width * height)
    for (y in 0 until height) {
      val ny = (y + 0.5f) / height.toFloat()
      for (x in 0 until width) {
        val nx = (x + 0.5f) / width.toFloat()
        probs[y * width + x] = if (isForeground(nx, ny)) 0.96f else 0.02f
      }
    }
    return probs
  }

  @Test
  fun `mask processor computes foregroundCoverage, silhouette bounds, and TOP_CROWN pocket on centered zoomed-in speaker`() {
    // Zoomed-in speaker: head crown starts at y=0.25, head spans x=0.26..0.74 (y=0.25..0.52),
    // wide shoulders span x=0.05..0.95 (y=0.52..1.00) -> ~60% foreground coverage.
    val probs =
      buildSyntheticMask { nx, ny ->
        val inHead = ny in 0.25f..0.52f && nx in 0.26f..0.74f
        val inShoulders = ny >= 0.52f && nx in 0.05f..0.95f
        inHead || inShoulders
      }

    val metrics = SubjectMaskProcessor.computeMetricsFromProbabilityMap(probs, 100, 100)

    assertTrue(
      "Expected zoomed-in foregroundCoverage > 0.54, got ${metrics.foregroundCoverage}",
      metrics.foregroundCoverage in 0.54f..0.70f,
    )
    assertEquals(metrics.coverageFraction, metrics.foregroundCoverage, 0.0001f)
    assertNotNull("Expected silhouette bounding box", metrics.boundingBox)
    val box = metrics.boundingBox!!
    assertTrue("Expected head crown near 0.25, got ${box.top}", box.top in 0.22f..0.28f)
    assertTrue("Expected wide shoulder silhouette width", (box.right - box.left) >= 0.85f)

    val regions = metrics.backgroundPockets.map { it.region }
    assertTrue("Expected TOP_CROWN pocket to be detected", BackgroundPocketRegion.TOP_CROWN in regions)
    assertTrue("Expected UPPER_LEFT pocket to be detected", BackgroundPocketRegion.UPPER_LEFT in regions)
    assertTrue("Expected UPPER_RIGHT pocket to be detected", BackgroundPocketRegion.UPPER_RIGHT in regions)
    assertEquals(
      "Expected TOP_CROWN to be the largest open background pocket",
      BackgroundPocketRegion.TOP_CROWN,
      metrics.backgroundPockets.first().region,
    )
  }

  @Test
  fun `mask processor detects UPPER_LEFT and LEFT_MARGIN pockets when zoomed speaker is shifted right`() {
    // Speaker fills right side (x >= 0.36) up near the very top (y >= 0.04) -> ~61% foreground coverage.
    val probs =
      buildSyntheticMask { nx, ny ->
        ny >= 0.04f && nx >= 0.36f
      }

    val metrics = SubjectMaskProcessor.computeMetricsFromProbabilityMap(probs, 100, 100)

    assertTrue(
      "Expected foregroundCoverage > 0.58, got ${metrics.foregroundCoverage}",
      metrics.foregroundCoverage > 0.58f,
    )
    val upperLeft = metrics.backgroundPockets.firstOrNull { it.region == BackgroundPocketRegion.UPPER_LEFT }
    val leftMargin = metrics.backgroundPockets.firstOrNull { it.region == BackgroundPocketRegion.LEFT_MARGIN }
    assertNotNull("Expected UPPER_LEFT pocket on right-shifted speaker", upperLeft)
    assertNotNull("Expected LEFT_MARGIN pocket on right-shifted speaker", leftMargin)
    assertTrue("Expected open left pocket width >= 0.25", upperLeft!!.widthFraction >= 0.25f)
    assertTrue("Expected open left pocket openFraction >= 0.85", upperLeft.openFraction >= 0.85f)
  }

  @Test
  fun `mask processor reports foregroundCoverage above 0_84 on extreme closeup`() {
    val probs =
      buildSyntheticMask { nx, ny ->
        ny >= 0.05f && nx in 0.04f..0.96f
      }

    val metrics = SubjectMaskProcessor.computeMetricsFromProbabilityMap(probs, 100, 100)
    assertTrue(
      "Expected extreme close-up foregroundCoverage > 0.84, got ${metrics.foregroundCoverage}",
      metrics.foregroundCoverage > 0.84f,
    )
  }

  @Test
  fun `video analysis aggregates consistent pockets across frames and drops one-off noise`() {
    val crown1 =
      BackgroundPocket(
        region = BackgroundPocketRegion.TOP_CROWN,
        rect = NormalizedRect(0.06f, 0.04f, 0.94f, 0.26f),
        openFraction = 0.94f,
        areaFraction = 0.182f,
      )
    val crown2 =
      BackgroundPocket(
        region = BackgroundPocketRegion.TOP_CROWN,
        rect = NormalizedRect(0.06f, 0.04f, 0.94f, 0.24f),
        openFraction = 0.92f,
        areaFraction = 0.162f,
      )
    val upperLeft =
      BackgroundPocket(
        region = BackgroundPocketRegion.UPPER_LEFT,
        rect = NormalizedRect(0.04f, 0.08f, 0.34f, 0.48f),
        openFraction = 0.90f,
        areaFraction = 0.108f,
      )
    val noisyRight =
      BackgroundPocket(
        region = BackgroundPocketRegion.RIGHT_MARGIN,
        rect = NormalizedRect(0.84f, 0.20f, 0.96f, 0.70f),
        openFraction = 0.80f,
        areaFraction = 0.048f,
      )

    val aggregated =
      VideoAnalysisService.aggregateBackgroundPockets(
        listOf(
          listOf(crown1, upperLeft, noisyRight),
          listOf(crown2, upperLeft),
          listOf(crown1),
          listOf(crown2),
        )
      )

    assertEquals(BackgroundPocketRegion.TOP_CROWN, aggregated.first().region)
    assertTrue(
      "Expected consistent UPPER_LEFT pocket retained (2/4 >= 40%)",
      aggregated.any { it.region == BackgroundPocketRegion.UPPER_LEFT },
    )
    assertFalse(
      "Expected single-frame noise pocket (1/4 < 40%) filtered out",
      aggregated.any { it.region == BackgroundPocketRegion.RIGHT_MARGIN },
    )
  }

  @Test
  fun `zoomed-in centered speaker routes behind-subject hero into TOP_CROWN with 22 to 38 percent silhouette overlap`() {
    val silhouette = NormalizedRect(left = 0.08f, top = 0.27f, right = 0.92f, bottom = 0.99f)
    val topCrown =
      BackgroundPocket(
        region = BackgroundPocketRegion.TOP_CROWN,
        rect = NormalizedRect(left = 0.06f, top = 0.04f, right = 0.94f, bottom = 0.27f),
        openFraction = 0.96f,
        areaFraction = 0.194f,
      )
    val report =
      VideoAnalysisReport(
        subjectCoverageFraction = 0.68f,
        foregroundCoverage = 0.68f,
        silhouetteBoundingBox = silhouette,
        backgroundPockets = listOf(topCrown),
        shotAnalyses =
          listOf(
            ShotVisualAnalysis(
              startMs = 0L,
              endMs = 4000L,
              subjectCoverage = 0.68f,
              foregroundCoverage = 0.68f,
              silhouetteBoundingBox = silhouette,
              backgroundPockets = listOf(topCrown),
            )
          ),
      )

    val plan =
      LocalCompositionEngine.resolveBehindSubjectPlacement(
        wantsBehindSubject = true,
        defaultRegion = SafeRegion.CENTER,
        defaultAlignment = TextAlignment.CENTER,
        shot = report.shotAnalyses.first(),
        analysisReport = report,
        textBoxWidthFraction = 0.66f,
        textBoxHeightFraction = 0.14f,
      )

    assertTrue("Expected behind-subject enabled for 0.68 coverage", plan.allowBehindSubject)
    assertFalse("Should not trigger extreme close-up fallback at 0.68", plan.switchedToForegroundFallback)
    assertEquals(SafeRegion.UPPER_CENTER, plan.region)
    assertEquals(BackgroundPocketRegion.TOP_CROWN, plan.selectedPocket?.region)
    assertTrue(
      "Expected silhouette overlap in 22%..38%, got ${plan.estimatedOverlapFraction}",
      plan.estimatedOverlapFraction in 0.22f..0.38f,
    )

    // Verify anchor physically places text straddling silhouette.top by 22%-38%
    val boxTop = plan.anchorYFraction - 0.14f * 0.5f
    val boxBottom = plan.anchorYFraction + 0.14f * 0.5f
    val actualOverlap = ((boxBottom - silhouette.top) / (boxBottom - boxTop)).coerceIn(0f, 1f)
    assertTrue(
      "Expected geometric top-crown overlap in 0.22..0.38, got $actualOverlap",
      actualOverlap in 0.22f..0.38f,
    )
  }

  @Test
  fun `zoomed-in off-center speaker routes behind-subject hero into UPPER_LEFT or UPPER_RIGHT with 22 to 38 percent overlap`() {
    val silhouetteRight = NormalizedRect(left = 0.36f, top = 0.08f, right = 0.96f, bottom = 0.99f)
    val upperLeftPocket =
      BackgroundPocket(
        region = BackgroundPocketRegion.UPPER_LEFT,
        rect = NormalizedRect(left = 0.04f, top = 0.06f, right = 0.36f, bottom = 0.50f),
        openFraction = 0.94f,
        areaFraction = 0.132f,
      )
    val reportLeftOpen =
      VideoAnalysisReport(
        foregroundCoverage = 0.71f,
        subjectCoverageFraction = 0.71f,
        silhouetteBoundingBox = silhouetteRight,
        backgroundPockets = listOf(upperLeftPocket),
      )

    val leftPlan =
      LocalCompositionEngine.resolveBehindSubjectPlacement(
        wantsBehindSubject = true,
        defaultRegion = SafeRegion.CENTER,
        defaultAlignment = TextAlignment.CENTER,
        shot = null,
        analysisReport = reportLeftOpen,
        textBoxWidthFraction = 0.28f,
        textBoxHeightFraction = 0.11f,
      )

    assertTrue(leftPlan.allowBehindSubject)
    assertEquals(SafeRegion.UPPER_LEFT, leftPlan.region)
    assertEquals(TextAlignment.LEFT, leftPlan.alignment)
    assertEquals(BackgroundPocketRegion.UPPER_LEFT, leftPlan.selectedPocket?.region)
    assertTrue(
      "Expected UPPER_LEFT edge overlap in 0.22..0.38, got ${leftPlan.estimatedOverlapFraction}",
      leftPlan.estimatedOverlapFraction in 0.22f..0.38f,
    )

    val silhouetteLeft = NormalizedRect(left = 0.04f, top = 0.08f, right = 0.64f, bottom = 0.99f)
    val upperRightPocket =
      BackgroundPocket(
        region = BackgroundPocketRegion.UPPER_RIGHT,
        rect = NormalizedRect(left = 0.64f, top = 0.06f, right = 0.96f, bottom = 0.50f),
        openFraction = 0.94f,
        areaFraction = 0.132f,
      )
    val reportRightOpen =
      VideoAnalysisReport(
        foregroundCoverage = 0.70f,
        subjectCoverageFraction = 0.70f,
        silhouetteBoundingBox = silhouetteLeft,
        backgroundPockets = listOf(upperRightPocket),
      )

    val rightPlan =
      LocalCompositionEngine.resolveBehindSubjectPlacement(
        wantsBehindSubject = true,
        defaultRegion = SafeRegion.CENTER,
        defaultAlignment = TextAlignment.CENTER,
        shot = null,
        analysisReport = reportRightOpen,
        textBoxWidthFraction = 0.28f,
        textBoxHeightFraction = 0.11f,
      )

    assertTrue(rightPlan.allowBehindSubject)
    assertEquals(SafeRegion.UPPER_RIGHT, rightPlan.region)
    assertEquals(TextAlignment.RIGHT, rightPlan.alignment)
    assertEquals(BackgroundPocketRegion.UPPER_RIGHT, rightPlan.selectedPocket?.region)
    assertTrue(
      "Expected UPPER_RIGHT edge overlap in 0.22..0.38, got ${rightPlan.estimatedOverlapFraction}",
      rightPlan.estimatedOverlapFraction in 0.22f..0.38f,
    )
  }

  @Test
  fun `extreme closeup above 0_84 automatically switches behind-subject block to foreground with subtle contrast backing`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val behindPreset =
      PresetCatalog.presets.firstOrNull { it.preferBehindSubject } ?: PresetCatalog.presets.first()
    val extremeReport =
      VideoAnalysisReport(
        subjectCoverageFraction = 0.89f,
        foregroundCoverage = 0.89f,
        silhouetteBoundingBox = NormalizedRect(0.02f, 0.02f, 0.98f, 0.99f),
        backgroundPockets = emptyList(),
        shotAnalyses =
          listOf(
            ShotVisualAnalysis(
              startMs = 0L,
              endMs = 3000L,
              subjectCoverage = 0.89f,
              foregroundCoverage = 0.89f,
              silhouetteBoundingBox = NormalizedRect(0.02f, 0.02f, 0.98f, 0.99f),
            )
          ),
      )

    val timings =
      listOf(
        WordTiming("STOP", 0L, 450L),
        WordTiming("SCROLLING", 450L, 1200L),
        WordTiming("RIGHT", 1200L, 1800L),
        WordTiming("NOW", 1800L, 2600L),
      )

    val generated =
      LocalCompositionEngine.generateCompositions(
        transcript = "STOP SCROLLING RIGHT NOW",
        wordTimings = timings,
        totalDurationMs = 3000L,
        preset = behindPreset,
        analysisReport = extremeReport,
      )
    assertTrue("Expected at least one generated composition", generated.isNotEmpty())
    generated.forEach { comp ->
      assertEquals(DepthLayer.IN_FRONT, comp.depthLayer)
      assertFalse("Expected backgroundMaskEnabled=false on extreme close-up", comp.backgroundMaskEnabled)
      assertFalse("No element should stay BEHIND_SUBJECT on >0.84 coverage", comp.hasBehindSubjectElements())
      comp.elements.forEach { el ->
        assertTrue("Expected subtle contrast backing shadow", el.shadowEnabled)
        assertNotNull("Expected subtle contrast backing pill", el.backgroundColorHex)
        assertTrue("Expected crisp stroke for contrast", el.strokeWidthFactor >= 1.4f)
      }
    }

    // Also verify CompositionValidator enforces extreme close-up fallback on an explicitly BEHIND_SUBJECT composition
    val manualBehindComp =
      CaptionComposition(
        id = "manual_behind_1",
        startMs = 0L,
        endMs = 2000L,
        originalText = "BIG NEWS",
        region = SafeRegion.CENTER,
        anchorXFraction = 0.50f,
        anchorYFraction = 0.30f,
        depthLayer = DepthLayer.BEHIND_SUBJECT,
        backgroundMaskEnabled = true,
        elements =
          listOf(
            CompositionElement(
              id = "el_1",
              text = "BIG NEWS",
              role = FontRole.HEAVY,
              hierarchyLevel = HierarchyLevel.DOMINANT,
              fontFamilyId = "anton",
              fontSizeSp = 56f,
              depthLayer = DepthLayer.BEHIND_SUBJECT,
              backgroundColorHex = null,
              strokeWidthFactor = 0f,
              shadowEnabled = false,
            )
          ),
      )
    val repaired =
      CompositionValidator.validateAndRepair(
        context = context,
        compositions = listOf(manualBehindComp),
        videoWidthPx = 1080,
        videoHeightPx = 1920,
        analysisReport = extremeReport,
      ).first()

    assertEquals(DepthLayer.IN_FRONT, repaired.depthLayer)
    assertFalse(repaired.backgroundMaskEnabled)
    assertEquals(DepthLayer.IN_FRONT, repaired.elements.first().depthLayer)
    assertNotNull(repaired.elements.first().backgroundColorHex)
    assertTrue(repaired.elements.first().shadowEnabled)
  }

  @Test
  fun `visibility-driven font sizing scales dynamically to pocket width and height within 26sp to 54sp`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val heroEl =
      CompositionElement(
        id = "hero_1",
        text = "CREATORS",
        role = FontRole.HEAVY,
        hierarchyLevel = HierarchyLevel.DOMINANT,
        fontFamilyId = "anton",
        fontSizeSp = 64f,
        uppercase = true,
        depthLayer = DepthLayer.BEHIND_SUBJECT,
      )

    val wideCrownPocket =
      BackgroundPocket(
        region = BackgroundPocketRegion.TOP_CROWN,
        rect = NormalizedRect(0.06f, 0.04f, 0.94f, 0.28f),
        openFraction = 0.95f,
        areaFraction = 0.20f,
      )
    val narrowSidePocket =
      BackgroundPocket(
        region = BackgroundPocketRegion.UPPER_LEFT,
        rect = NormalizedRect(0.05f, 0.08f, 0.34f, 0.34f),
        openFraction = 0.90f,
        areaFraction = 0.068f,
      )
    val tinyPocket =
      BackgroundPocket(
        region = BackgroundPocketRegion.UPPER_LEFT,
        rect = NormalizedRect(0.05f, 0.08f, 0.19f, 0.18f),
        openFraction = 0.85f,
        areaFraction = 0.012f,
      )

    val wideSp =
      CompositionValidator.calculateVisibilityDrivenBehindSubjectFontSp(
        context = context,
        element = heroEl,
        pocket = wideCrownPocket,
        videoWidthPx = 1080,
        videoHeightPx = 1920,
        anchorXFraction = 0.50f,
        anchorYFraction = 0.22f,
      )
    val narrowSp =
      CompositionValidator.calculateVisibilityDrivenBehindSubjectFontSp(
        context = context,
        element = heroEl,
        pocket = narrowSidePocket,
        videoWidthPx = 1080,
        videoHeightPx = 1920,
        anchorXFraction = 0.24f,
        anchorYFraction = 0.21f,
      )
    val tinySp =
      CompositionValidator.calculateVisibilityDrivenBehindSubjectFontSp(
        context = context,
        element = heroEl,
        pocket = tinyPocket,
        videoWidthPx = 1080,
        videoHeightPx = 1920,
        anchorXFraction = 0.16f,
        anchorYFraction = 0.14f,
      )

    assertTrue(
      "Expected wide crown pocket font ($wideSp) > narrow side pocket font ($narrowSp)",
      wideSp > narrowSp,
    )
    assertTrue(
      "Expected wide crown pocket font ($wideSp) to stay within 26sp..54sp",
      wideSp in CompositionValidator.BEHIND_SUBJECT_MIN_FONT_SP..CompositionValidator.BEHIND_SUBJECT_MAX_FONT_SP,
    )
    assertTrue(
      "Expected narrow side pocket font ($narrowSp) to respect 26sp floor",
      narrowSp >= CompositionValidator.BEHIND_SUBJECT_MIN_FONT_SP,
    )
    assertEquals(
      "Expected ultra-tight pocket font to clamp at 26sp readable floor",
      CompositionValidator.BEHIND_SUBJECT_MIN_FONT_SP,
      tinySp,
      0.01f,
    )

    // Verify CompositionValidator.validateAndRepair applies pocket sizing cleanly on zoomed-in shot
    val zoomedReport =
      VideoAnalysisReport(
        foregroundCoverage = 0.72f,
        subjectCoverageFraction = 0.72f,
        silhouetteBoundingBox = NormalizedRect(0.34f, 0.08f, 0.96f, 0.99f),
        backgroundPockets = listOf(narrowSidePocket),
      )
    val oversizedBehindComp =
      CaptionComposition(
        id = "zoomed_pocket_1",
        startMs = 0L,
        endMs = 2400L,
        originalText = "CREATORS",
        region = SafeRegion.UPPER_LEFT,
        anchorXFraction = 0.24f,
        anchorYFraction = 0.21f,
        depthLayer = DepthLayer.BEHIND_SUBJECT,
        backgroundMaskEnabled = true,
        elements = listOf(heroEl.copy(fontSizeSp = 68f)),
      )
    val validated =
      CompositionValidator.validateAndRepair(
        context = context,
        compositions = listOf(oversizedBehindComp),
        videoWidthPx = 1080,
        videoHeightPx = 1920,
        analysisReport = zoomedReport,
      ).first()

    val finalFontSp = validated.elements.first().fontSizeSp
    assertTrue(
      "Expected validator to scale oversized 68sp hero down within 26sp..54sp for narrow side pocket, got $finalFontSp",
      finalFontSp in CompositionValidator.BEHIND_SUBJECT_MIN_FONT_SP..CompositionValidator.BEHIND_SUBJECT_MAX_FONT_SP,
    )
    assertEquals(DepthLayer.BEHIND_SUBJECT, validated.elements.first().depthLayer)
  }

  @Test
  fun `chest-up closeup triggers smart pocket routing via captionZoneMaskCoverage above 0_36 even when whole-frame coverage is under 0_42`() {
    // Chest-up speaker centered in frame: whole-frame coverage ~0.36 (< 0.42),
    // but center caption zone (x 0.14..0.86, y 0.34..0.72) is heavily occluded (> 0.55).
    val probs =
      buildSyntheticMask { nx, ny ->
        val inHead = ny in 0.26f..0.48f && nx in 0.32f..0.68f
        val inChest = ny in 0.48f..0.95f && nx in 0.22f..0.78f
        inHead || inChest
      }

    val metrics = SubjectMaskProcessor.computeMetricsFromProbabilityMap(probs, 100, 100)
    assertTrue(
      "Expected whole-frame coverage <= 0.42 for chest-up test, got ${metrics.foregroundCoverage}",
      metrics.foregroundCoverage <= 0.42f,
    )
    assertTrue(
      "Expected captionZoneMaskCoverage > 0.36, got ${metrics.captionZoneMaskCoverage}",
      metrics.captionZoneMaskCoverage > 0.36f,
    )

    val report =
      VideoAnalysisReport(
        subjectCoverageFraction = metrics.coverageFraction,
        foregroundCoverage = metrics.foregroundCoverage,
        captionZoneMaskCoverage = metrics.captionZoneMaskCoverage,
        silhouetteBoundingBox = metrics.boundingBox,
        backgroundPockets = metrics.backgroundPockets,
      )
    val plan =
      LocalCompositionEngine.resolveBehindSubjectPlacement(
        wantsBehindSubject = true,
        defaultRegion = SafeRegion.CENTER,
        defaultAlignment = TextAlignment.CENTER,
        shot = null,
        analysisReport = report,
        textBoxWidthFraction = 0.54f,
        textBoxHeightFraction = 0.12f,
      )

    assertTrue("Expected behind-subject routing to stay enabled", plan.allowBehindSubject)
    assertEquals(SafeRegion.UPPER_CENTER, plan.region)
    assertEquals(BackgroundPocketRegion.TOP_CROWN, plan.selectedPocket?.region)
    assertTrue(
      "Expected silhouette overlap in 22%..38%, got ${plan.estimatedOverlapFraction}",
      plan.estimatedOverlapFraction in 0.22f..0.38f,
    )
  }

  @Test
  fun `applySmartBehindSubjectLayout and preset switching re-apply pocket placement and 26sp to 54sp auto sizing`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val silhouette = NormalizedRect(left = 0.10f, top = 0.28f, right = 0.90f, bottom = 0.99f)
    val topCrown =
      BackgroundPocket(
        region = BackgroundPocketRegion.TOP_CROWN,
        rect = NormalizedRect(0.06f, 0.05f, 0.94f, 0.28f),
        openFraction = 0.96f,
        areaFraction = 0.194f,
      )
    val closeupReport =
      VideoAnalysisReport(
        subjectCoverageFraction = 0.48f,
        foregroundCoverage = 0.48f,
        captionZoneMaskCoverage = 0.62f,
        silhouetteBoundingBox = silhouette,
        backgroundPockets = listOf(topCrown),
      )

    val centeredStaleComp =
      CaptionComposition(
        id = "comp_toggle_1",
        startMs = 0L,
        endMs = 2000L,
        originalText = "BIG MOMENT",
        region = SafeRegion.CENTER,
        anchorXFraction = 0.50f,
        anchorYFraction = 0.52f,
        depthLayer = DepthLayer.BEHIND_SUBJECT,
        backgroundMaskEnabled = true,
        elements =
          listOf(
            CompositionElement(
              id = "el_dom",
              text = "BIG MOMENT",
              role = FontRole.HEAVY,
              hierarchyLevel = HierarchyLevel.DOMINANT,
              fontFamilyId = "bebas_neue",
              fontSizeSp = 68f,
              uppercase = true,
              depthLayer = DepthLayer.BEHIND_SUBJECT,
            )
          ),
      )

    val smartToggled =
      LocalCompositionEngine.applySmartBehindSubjectLayout(
        comp = centeredStaleComp,
        analysisReport = closeupReport,
        context = context,
        videoWidthPx = 1080,
        videoHeightPx = 1920,
      )
    assertEquals(SafeRegion.UPPER_CENTER, smartToggled.region)
    assertTrue(
      "Expected anchorY moved above speaker crown (< 0.34), got ${smartToggled.anchorYFraction}",
      smartToggled.anchorYFraction < 0.34f,
    )
    assertTrue(
      "Expected auto font size clamped in 26sp..54sp, got ${smartToggled.elements.first().fontSizeSp}",
      smartToggled.elements.first().fontSizeSp in 26f..54f,
    )

    // Verify switching presets in Creator Mode also re-applies smart pocket placement + 26sp..54sp sizing
    val impactPreset = PresetCatalog.findById("impact")
    val switched =
      PresetCatalog.applyPresetToCompositions(
        preset = impactPreset,
        compositions = listOf(centeredStaleComp),
        analysisReport = closeupReport,
      ).first()
    assertEquals(SafeRegion.UPPER_CENTER, switched.region)
    assertTrue(
      "Expected preset switch to auto-size behind-subject element within 26sp..54sp, got ${switched.elements.first().fontSizeSp}",
      switched.elements.first().fontSizeSp in 26f..54f,
    )
  }

  @Test
  fun `export helpers clamp C_TIME_UNSET and compute even target dimensions`() {
    assertEquals(0L, VideoExportService.clampPresentationTimeUs(C.TIME_UNSET))
    assertEquals(0L, VideoExportService.clampPresentationTimeUs(-5000L))
    assertEquals(0L, VideoExportService.clampPresentationTimeUs(0L))
    assertEquals(1_250_000L, VideoExportService.clampPresentationTimeUs(1_250_000L))

    assertEquals(1080 to 1920, VideoExportService.computeTargetDimensions(9f, 16f, 1080))
    assertEquals(1920 to 1080, VideoExportService.computeTargetDimensions(16f, 9f, 1080))
    assertEquals(1080 to 1080, VideoExportService.computeTargetDimensions(1f, 1f, 1080))
  }

  @Test
  fun `lock-free mask ring cache never recycles evicted bitmaps and falls back within bounded timeout on mid-seek`() {
    val cache = SubjectMaskProcessor.LockFreeMaskRingCache(maxEntries = 3)
    val b0 = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
    val b1 = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
    val b2 = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
    val b3 = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)

    cache.put(10L, b0)
    cache.put(20L, b1)
    cache.put(30L, b2)
    cache.put(40L, b3)

    // b0 was evicted from cache map, but MUST NOT be recycled while GL may still draw it
    assertEquals(3, cache.size())
    assertFalse("Evicted mask bitmap must never be recycled", b0.isRecycled)
    assertSame("Nearest cached mask for bucket 35 should be bucket 30 or 40", b3, cache.getNearest(39L))

    // Simulate a stalled decoder mid-seek across a Trim Silences jump cut
    val stalledFuture = CompletableFuture<Bitmap?>()
    val startNs = System.nanoTime()
    val fallback =
      SubjectMaskProcessor.awaitBoundedMaskOrFallback(
        future = stalledFuture,
        cache = cache,
        targetBucket = 120L,
        timeoutMs = 10L,
      )
    val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

    assertSame("Expected immediate fallback to nearest cached mask (bucket 40)", b3, fallback)
    assertTrue("Expected bounded wait near <= 12ms (got ${elapsedMs}ms)", elapsedMs < 150L)

    // Clearing cache must also not recycle any bitmaps
    cache.clearWithoutRecycling()
    assertFalse(b1.isRecycled)
    assertFalse(b2.isRecycled)
    assertFalse(b3.isRecycled)
  }
}
