package com.example.captionstudio.data.local

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import com.example.captionstudio.domain.model.AnimationDefaults
import com.example.captionstudio.domain.model.AnimationEasingType
import com.example.captionstudio.domain.model.AspectRatioOption
import com.example.captionstudio.domain.model.CaptionComposition
import com.example.captionstudio.domain.model.CaptionProject
import com.example.captionstudio.domain.model.CompositionElement
import com.example.captionstudio.domain.model.CompositionStyleVariant
import com.example.captionstudio.domain.model.DepthLayer
import com.example.captionstudio.domain.model.DesignerFrameStyle
import com.example.captionstudio.domain.model.EntryAnimationType
import com.example.captionstudio.domain.model.ExitAnimationType
import com.example.captionstudio.domain.model.ExportFrameRate
import com.example.captionstudio.domain.model.ExportPreferences
import com.example.captionstudio.domain.model.ExportQualityMode
import com.example.captionstudio.domain.model.ExportResolution
import com.example.captionstudio.domain.model.FontRole
import com.example.captionstudio.domain.model.FontRoleOverrides
import com.example.captionstudio.domain.model.HierarchyLevel
import com.example.captionstudio.domain.model.KaraokeHighlightMode
import com.example.captionstudio.domain.model.LayerMotionEffect
import com.example.captionstudio.domain.model.LetterAnimationStyle
import com.example.captionstudio.domain.model.SafeRegion
import com.example.captionstudio.domain.model.ShotVisualAnalysis
import com.example.captionstudio.domain.model.SpatialLayoutMode
import com.example.captionstudio.domain.model.StudioPalette
import com.example.captionstudio.domain.model.TextAlignment
import com.example.captionstudio.domain.model.TextSurfaceStyle
import com.example.captionstudio.domain.model.VectorFlourish
import com.example.captionstudio.domain.model.VideoAnalysisReport
import com.example.captionstudio.domain.model.VideoMetadata
import com.example.captionstudio.domain.model.WordTiming
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

class ProjectRepository(
  private val projectDao: ProjectDao,
  private val appContext: Context? = null,
) {

  val allProjects: Flow<List<CaptionProject>> =
    projectDao.observeAllProjects().map { entities -> entities.map { decodeProjectSafely(it) } }

  suspend fun getAllProjectsSnapshot(): List<CaptionProject> =
    projectDao.getAllProjectsSnapshot().map { decodeProjectSafely(it) }

  fun observeProject(projectId: String): Flow<CaptionProject?> =
    projectDao.observeProjectById(projectId).map { entity -> entity?.let { decodeProjectSafely(it) } }

  suspend fun getProject(projectId: String): CaptionProject? =
    projectDao.getProjectById(projectId)?.let { decodeProjectSafely(it) }

  /**
   * Atomically serializes all validated JSON payloads in memory before writing to Room.
   * If encoding fails for any reason (including OOM), the existing Room row is left untouched.
   */
  suspend fun saveProject(project: CaptionProject): Boolean {
    val sanitized = sanitizeProject(project.copy(updatedAtMs = System.currentTimeMillis()))
    val entity =
      try {
        encodeProjectToEntity(sanitized)
      } catch (_: Throwable) {
        return false
      }
    projectDao.upsertProject(entity)
    return true
  }

  suspend fun createProject(
    title: String,
    videoUriString: String,
    metadata: VideoMetadata,
    presetId: String = "editorial",
    initialTranscript: String = "",
    initialWordTimings: List<WordTiming> = emptyList(),
    initialCompositions: List<CaptionComposition> = emptyList(),
    analysisReport: VideoAnalysisReport = VideoAnalysisReport(),
    projectId: String = UUID.randomUUID().toString(),
    isDraft: Boolean = true,
  ): CaptionProject {
    val now = System.currentTimeMillis()
    val project =
      sanitizeProject(
        CaptionProject(
          id = projectId.ifBlank { UUID.randomUUID().toString() },
          title = title.ifBlank { "Untitled Studio Project" },
          videoUriString = videoUriString,
          metadata = metadata,
          presetId = presetId,
          transcriptText = initialTranscript,
          wordTimings = initialWordTimings,
          compositions = initialCompositions,
          analysisReport = analysisReport,
          fontOverrides = FontRoleOverrides(),
          animationDefaults = AnimationDefaults(),
          exportPreferences = ExportPreferences(),
          createdAtMs = now,
          updatedAtMs = now,
          isDraft = isDraft,
        )
      )
    projectDao.upsertProject(encodeProjectToEntity(project))
    return project
  }

  /**
   * Copies an imported video URI into app-private draft storage (`filesDir/drafts/{projectId}/source.mp4`)
   * on [Dispatchers.IO] so temporary Android Photo Picker URI grants never expire across restarts.
   * Falls back safely to `takePersistableUriPermission` if copying is skipped due to low disk space.
   */
  suspend fun persistDraftVideo(projectId: String, sourceUri: Uri): String {
    val ctx = appContext ?: return sourceUri.toString()
    return withContext(Dispatchers.IO) {
      copyUriToDraftStorage(
        context = ctx,
        projectId = projectId,
        sourceUri = sourceUri,
      )
    }
  }

  suspend fun renameProject(projectId: String, newTitle: String) {
    val trimmed = newTitle.trim()
    if (trimmed.isNotEmpty()) {
      projectDao.renameProject(projectId, trimmed, System.currentTimeMillis())
    }
  }

  suspend fun markProjectExported(projectId: String) {
    projectDao.updateDraftStatus(
      projectId = projectId,
      isDraft = false,
      updatedAtMs = System.currentTimeMillis(),
    )
  }

  suspend fun deleteProject(projectId: String) {
    projectDao.deleteProjectById(projectId)
    val ctx = appContext
    if (ctx != null) {
      withContext(Dispatchers.IO) {
        deleteDraftDirectory(ctx, projectId)
      }
    }
  }

  companion object {
    @OptIn(ExperimentalSerializationApi::class)
    internal val json: Json = Json {
      ignoreUnknownKeys = true
      encodeDefaults = true
      coerceInputValues = true
      isLenient = true
      explicitNulls = false
    }

    private val defaultSafeRegions: List<SafeRegion> =
      listOf(
        SafeRegion.UPPER_CENTER,
        SafeRegion.LOWER_CENTER,
        SafeRegion.UPPER_LEFT,
        SafeRegion.UPPER_RIGHT,
      )

    private const val DRAFTS_FOLDER_NAME = "drafts"
    private const val DRAFT_VIDEO_FILENAME = "source.mp4"
    private const val LOW_DISK_SAFETY_MARGIN_BYTES = 32L * 1024L * 1024L
    private const val COPY_BUFFER_BYTES = 64 * 1024

    fun draftDirectory(context: Context, projectId: String): File {
      val safeId = projectId.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "draft" }
      return File(File(context.filesDir, DRAFTS_FOLDER_NAME), safeId)
    }

    fun draftVideoFile(context: Context, projectId: String): File =
      File(draftDirectory(context, projectId), DRAFT_VIDEO_FILENAME)

    fun deleteDraftDirectory(context: Context, projectId: String): Boolean {
      return runCatching {
        val dir = draftDirectory(context, projectId)
        if (dir.exists()) dir.deleteRecursively() else true
      }.getOrDefault(false)
    }

    /**
     * Copies [sourceUri] into `filesDir/drafts/{projectId}/source.mp4` atomically.
     * If available disk space is insufficient (or copying fails), attempts to take a persistable
     * URI read permission as a safety fallback and returns the original URI string.
     */
    internal fun copyUriToDraftStorage(
      context: Context,
      projectId: String,
      sourceUri: Uri,
      availableBytesProvider: (File) -> Long = { dir ->
        runCatching {
          val target = if (dir.exists()) dir else context.filesDir
          val statFsBytes = StatFs(target.absolutePath).availableBytes
          if (statFsBytes > 0L) statFsBytes else target.usableSpace
        }.getOrDefault(Long.MAX_VALUE)
      },
    ): String {
      if (sourceUri == Uri.EMPTY || sourceUri.toString().isBlank()) return ""

      val targetDir = draftDirectory(context, projectId)
      val targetFile = File(targetDir, DRAFT_VIDEO_FILENAME)

      // Already pointing at this project's persistent draft file
      if (sourceUri.scheme == "file" && sourceUri.path != null) {
        val existingSource = File(sourceUri.path!!)
        if (runCatching { existingSource.canonicalPath == targetFile.canonicalPath }.getOrDefault(false) &&
          targetFile.exists() && targetFile.length() > 0L
        ) {
          return Uri.fromFile(targetFile).toString()
        }
      }

      val sourceSizeBytes = queryUriSizeBytes(context, sourceUri)
      val availableBytes = availableBytesProvider(context.filesDir)
      val requiredBytes =
        if (sourceSizeBytes > 0L) sourceSizeBytes + LOW_DISK_SAFETY_MARGIN_BYTES
        else LOW_DISK_SAFETY_MARGIN_BYTES

      if (availableBytes < requiredBytes) {
        tryTakePersistableReadPermission(context, sourceUri)
        return sourceUri.toString()
      }

      var tempFile: File? = null
      try {
        if (!targetDir.exists()) {
          targetDir.mkdirs()
        }
        val tmp = File(targetDir, "$DRAFT_VIDEO_FILENAME.tmp")
        tempFile = tmp
        if (tmp.exists()) tmp.delete()

        val inputStream =
          if (sourceUri.scheme == "file" && !sourceUri.path.isNullOrBlank()) {
            FileInputStream(File(sourceUri.path!!))
          } else {
            context.contentResolver.openInputStream(sourceUri)
          }

        if (inputStream == null) {
          tryTakePersistableReadPermission(context, sourceUri)
          return sourceUri.toString()
        }

        var copiedBytes = 0L
        inputStream.use { input ->
          FileOutputStream(tmp).use { output ->
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            while (true) {
              val read = input.read(buffer)
              if (read <= 0) break
              output.write(buffer, 0, read)
              copiedBytes += read
            }
            output.flush()
          }
        }

        if (copiedBytes <= 0L) {
          tmp.delete()
          tryTakePersistableReadPermission(context, sourceUri)
          return sourceUri.toString()
        }

        if (targetFile.exists()) {
          targetFile.delete()
        }
        val renamed = tmp.renameTo(targetFile)
        if (!renamed) {
          // Fallback move if renameTo fails on some filesystems
          tmp.copyTo(targetFile, overwrite = true)
          tmp.delete()
        }
        return Uri.fromFile(targetFile).toString()
      } catch (_: Throwable) {
        runCatching { tempFile?.delete() }
        tryTakePersistableReadPermission(context, sourceUri)
        return sourceUri.toString()
      }
    }

    private fun queryUriSizeBytes(context: Context, uri: Uri): Long {
      if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
        return runCatching { File(uri.path!!).length() }.getOrDefault(-1L)
      }
      val queried =
        runCatching {
          context.contentResolver
            .query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
              if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else -1L
            }
        }.getOrNull() ?: -1L
      if (queried > 0L) return queried
      return runCatching {
        context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
      }.getOrDefault(-1L)
    }

    internal fun tryTakePersistableReadPermission(context: Context, uri: Uri) {
      if (uri.scheme != "content") return
      try {
        context.contentResolver.takePersistableUriPermission(
          uri,
          Intent.FLAG_GRANT_READ_URI_PERMISSION,
        )
      } catch (_: Throwable) {
        // Ignore if URI provider does not support persistable permissions (e.g. Photo Picker)
      }
    }

    /**
     * Returns `true` when [videoUriString] is non-blank (i.e., not a script-only project)
     * AND the underlying file or content URI cannot be opened for reading.
     */
    fun isVideoSourceMissing(context: Context, videoUriString: String): Boolean {
      if (videoUriString.isBlank()) return false
      val uri = runCatching { Uri.parse(videoUriString) }.getOrNull() ?: return true
      if (uri.scheme == "file") {
        val path = uri.path ?: return true
        val file = File(path)
        return !file.exists() || !file.canRead() || file.length() <= 0L
      }
      return try {
        val afd = context.contentResolver.openAssetFileDescriptor(uri, "r")
        if (afd != null) {
          afd.use { descriptor ->
            descriptor.length == 0L
          }
        } else {
          context.contentResolver.openInputStream(uri)?.use { false } ?: true
        }
      } catch (_: Throwable) {
        true
      }
    }

    internal fun encodeProjectToEntity(project: CaptionProject): ProjectEntity {
      val clean = sanitizeProject(project)
      return ProjectEntity(
        id = clean.id,
        title = clean.title,
        videoUriString = clean.videoUriString,
        metadataJson = json.encodeToString(clean.metadata),
        presetId = clean.presetId,
        transcriptText = clean.transcriptText,
        wordTimingsJson = json.encodeToString(clean.wordTimings),
        compositionsJson = json.encodeToString(clean.compositions),
        analysisReportJson = json.encodeToString(clean.analysisReport),
        fontOverridesJson = json.encodeToString(clean.fontOverrides),
        animationDefaultsJson = json.encodeToString(clean.animationDefaults),
        exportPreferencesJson = json.encodeToString(clean.exportPreferences),
        createdAtMs = clean.createdAtMs,
        updatedAtMs = clean.updatedAtMs,
        isDraft = clean.isDraft,
      )
    }

    /**
     * Null-safe, R8-resilient project loader. Wraps every JSON decode in `try/catch (Throwable)`,
     * strips explicit `null` properties from older/interrupted payloads before decoding, recovers
     * individual compositions if one entry is malformed, and sanitizes all List & enum fields back
     * to non-null safe defaults.
     */
    internal fun decodeProjectSafely(entity: ProjectEntity): CaptionProject {
      val metadata = decodeObjectSafely(entity.metadataJson) { VideoMetadata() }
      val wordTimings = decodeListSafely<WordTiming>(entity.wordTimingsJson)
      val compositions = decodeListSafely<CaptionComposition>(entity.compositionsJson)
      val analysisReport = decodeObjectSafely(entity.analysisReportJson) { VideoAnalysisReport() }
      val fontOverrides = decodeObjectSafely(entity.fontOverridesJson) { FontRoleOverrides() }
      val animationDefaults = decodeObjectSafely(entity.animationDefaultsJson) { AnimationDefaults() }
      val exportPreferences = decodeObjectSafely(entity.exportPreferencesJson) { ExportPreferences() }

      val rawProject =
        CaptionProject(
          id = safeNonNull(entity.id, UUID.randomUUID().toString()).ifBlank { UUID.randomUUID().toString() },
          title = safeNonNull(entity.title, "Untitled Studio Project").ifBlank { "Untitled Studio Project" },
          videoUriString = safeNonNull(entity.videoUriString, ""),
          metadata = metadata,
          presetId = safeNonNull(entity.presetId, "editorial").ifBlank { "editorial" },
          transcriptText = safeNonNull(entity.transcriptText, ""),
          wordTimings = wordTimings,
          compositions = compositions,
          analysisReport = analysisReport,
          fontOverrides = fontOverrides,
          animationDefaults = animationDefaults,
          exportPreferences = exportPreferences,
          createdAtMs = entity.createdAtMs,
          updatedAtMs = entity.updatedAtMs,
          isDraft = entity.isDraft,
        )
      return sanitizeProject(rawProject)
    }

    private inline fun <reified T> decodeObjectSafely(
      rawJson: String?,
      defaultProvider: () -> T,
    ): T {
      if (rawJson.isNullOrBlank()) return defaultProvider()
      return try {
        val parsed = json.parseToJsonElement(rawJson)
        val cleaned = stripJsonNulls(parsed)
        json.decodeFromJsonElement<T>(cleaned)
      } catch (_: Throwable) {
        try {
          json.decodeFromString<T>(rawJson)
        } catch (_: Throwable) {
          defaultProvider()
        }
      }
    }

    private inline fun <reified T> decodeListSafely(rawJson: String?): List<T> {
      if (rawJson.isNullOrBlank()) return emptyList()
      return try {
        val parsed = json.parseToJsonElement(rawJson)
        val cleaned = stripJsonNulls(parsed)
        try {
          json.decodeFromJsonElement<List<T>>(cleaned)
        } catch (_: Throwable) {
          if (cleaned is JsonArray) {
            cleaned.mapNotNull { item ->
              try {
                json.decodeFromJsonElement<T>(item)
              } catch (_: Throwable) {
                null
              }
            }
          } else {
            emptyList()
          }
        }
      } catch (_: Throwable) {
        emptyList()
      }
    }

    /**
     * Strips explicit `null` properties from JSON objects and `null` elements from JSON arrays so
     * Kotlinx Serialization cleanly applies non-null default values for legacy/corrupted projects.
     */
    internal fun stripJsonNulls(element: JsonElement): JsonElement =
      when (element) {
        is JsonObject -> {
          val filtered = LinkedHashMap<String, JsonElement>(element.size)
          for ((key, value) in element) {
            if (value !is JsonNull) {
              filtered[key] = stripJsonNulls(value)
            }
          }
          JsonObject(filtered)
        }
        is JsonArray -> {
          JsonArray(element.filter { it !is JsonNull }.map { stripJsonNulls(it) })
        }
        else -> element
      }

    internal fun sanitizeProject(project: CaptionProject): CaptionProject {
      return project.copy(
        id = safeNonNull(project.id, UUID.randomUUID().toString()).ifBlank { UUID.randomUUID().toString() },
        title = safeNonNull(project.title, "Untitled Studio Project").ifBlank { "Untitled Studio Project" },
        videoUriString = safeNonNull(project.videoUriString, ""),
        metadata = safeNonNull(project.metadata, VideoMetadata()),
        presetId = safeNonNull(project.presetId, "editorial").ifBlank { "editorial" },
        transcriptText = safeNonNull(project.transcriptText, ""),
        wordTimings = safeList(project.wordTimings).map { sanitizeWordTiming(it) },
        compositions = safeList(project.compositions).map { sanitizeComposition(it) },
        analysisReport = sanitizeAnalysisReport(safeNonNull(project.analysisReport, VideoAnalysisReport())),
        fontOverrides = safeNonNull(project.fontOverrides, FontRoleOverrides()),
        animationDefaults = sanitizeAnimationDefaults(safeNonNull(project.animationDefaults, AnimationDefaults())),
        exportPreferences = sanitizeExportPreferences(safeNonNull(project.exportPreferences, ExportPreferences())),
      )
    }

    internal fun sanitizeWordTiming(wt: WordTiming): WordTiming {
      val safeStart = wt.startMs.coerceAtLeast(0L)
      val safeEnd = wt.endMs.coerceAtLeast(safeStart)
      return wt.copy(
        word = safeNonNull(wt.word, ""),
        startMs = safeStart,
        endMs = safeEnd,
        emphasisScore = if (wt.emphasisScore.isFinite()) wt.emphasisScore else 0f,
      )
    }

    internal fun sanitizeComposition(comp: CaptionComposition): CaptionComposition {
      val safeStart = comp.startMs.coerceAtLeast(0L)
      val safeEnd = comp.endMs.coerceAtLeast(safeStart + 100L)
      return comp.copy(
        id = safeNonNull(comp.id, UUID.randomUUID().toString()).ifBlank { UUID.randomUUID().toString() },
        startMs = safeStart,
        endMs = safeEnd,
        originalText = safeNonNull(comp.originalText, ""),
        region = safeNonNull(comp.region, SafeRegion.LOWER_CENTER),
        anchorXFraction = if (comp.anchorXFraction.isFinite()) comp.anchorXFraction.coerceIn(0f, 1f) else 0.50f,
        anchorYFraction = if (comp.anchorYFraction.isFinite()) comp.anchorYFraction.coerceIn(0f, 1f) else 0.74f,
        entryAnimation = safeNonNull(comp.entryAnimation, EntryAnimationType.SCALE_RISE),
        exitAnimation = safeNonNull(comp.exitAnimation, ExitAnimationType.FADE_DROP),
        easing = safeNonNull(comp.easing, AnimationEasingType.DECELERATE),
        elements = safeList(comp.elements).map { sanitizeElement(it) },
        wordMappings = safeList(comp.wordMappings).map { sanitizeWordTiming(it) },
        depthLayer = safeNonNull(comp.depthLayer, DepthLayer.IN_FRONT),
        styleVariant = safeNonNull(comp.styleVariant, CompositionStyleVariant.HERO_STACK),
        spatialMode = safeNonNull(comp.spatialMode, SpatialLayoutMode.STANDARD),
      )
    }

    internal fun sanitizeElement(el: CompositionElement): CompositionElement {
      return el.copy(
        id = safeNonNull(el.id, UUID.randomUUID().toString()).ifBlank { UUID.randomUUID().toString() },
        text = safeNonNull(el.text, ""),
        role = safeNonNull(el.role, FontRole.SUPPORTING),
        hierarchyLevel = safeNonNull(el.hierarchyLevel, HierarchyLevel.SUPPORTING),
        fontFamilyId = safeNonNull(el.fontFamilyId, "inter").ifBlank { "inter" },
        colorHex = safeNonNull(el.colorHex, StudioPalette.WHITE).ifBlank { StudioPalette.WHITE },
        alignment = safeNonNull(el.alignment, TextAlignment.CENTER),
        wordIndices = safeList(el.wordIndices),
        depthLayer = safeNonNull(el.depthLayer, DepthLayer.IN_FRONT),
        strokeColorHex = safeNonNull(el.strokeColorHex, StudioPalette.SHADOW).ifBlank { StudioPalette.SHADOW },
        shadowColorHex = safeNonNull(el.shadowColorHex, StudioPalette.SHADOW).ifBlank { StudioPalette.SHADOW },
        motionEffect = safeNonNull(el.motionEffect, LayerMotionEffect.NONE),
        karaokeMode = safeNonNull(el.karaokeMode, KaraokeHighlightMode.OFF),
        karaokeHighlightColorHex =
          safeNonNull(el.karaokeHighlightColorHex, StudioPalette.YELLOW).ifBlank { StudioPalette.YELLOW },
        letterAnimation = safeNonNull(el.letterAnimation, LetterAnimationStyle.NONE),
        surfaceStyle = safeNonNull(el.surfaceStyle, TextSurfaceStyle.STANDARD),
        designerFrame = safeNonNull(el.designerFrame, DesignerFrameStyle.NONE),
        flourish = safeNonNull(el.flourish, VectorFlourish.NONE),
      )
    }

    internal fun sanitizeAnalysisReport(report: VideoAnalysisReport): VideoAnalysisReport {
      val safeShots =
        safeList(report.shotAnalyses).map { shot ->
          sanitizeShotAnalysis(shot)
        }
      val safeRegions = safeList(report.safeRegionsRanked).ifEmpty { defaultSafeRegions }
      return report.copy(
        sceneChangeTimestampsMs = safeList(report.sceneChangeTimestampsMs),
        faceRegions = safeList(report.faceRegions),
        safeRegionsRanked = safeRegions,
        suggestedAnchorX = if (report.suggestedAnchorX.isFinite()) report.suggestedAnchorX.coerceIn(0f, 1f) else 0.5f,
        suggestedAnchorY = if (report.suggestedAnchorY.isFinite()) report.suggestedAnchorY.coerceIn(0f, 1f) else 0.26f,
        summary = safeNonNull(report.summary, "Local heuristic layout ready"),
        subjectCoverageFraction =
          if (report.subjectCoverageFraction.isFinite()) report.subjectCoverageFraction.coerceIn(0f, 1f) else 0f,
        foregroundCoverage =
          if (report.foregroundCoverage.isFinite()) report.foregroundCoverage.coerceIn(0f, 1f) else 0f,
        backgroundPockets = safeList(report.backgroundPockets),
        shotAnalyses = safeShots,
        faceAnchorSamples = safeList(report.faceAnchorSamples),
        beatTimestampsMs = safeList(report.beatTimestampsMs),
        keepSegments = safeList(report.keepSegments),
        originalCompositionsBackup = safeList(report.originalCompositionsBackup).map { sanitizeComposition(it) },
        originalWordTimingsBackup = safeList(report.originalWordTimingsBackup).map { sanitizeWordTiming(it) },
      )
    }

    private fun sanitizeShotAnalysis(shot: ShotVisualAnalysis): ShotVisualAnalysis {
      val safeMetrics =
        @Suppress("USELESS_ELVIS")
        (shot.zoneMetrics ?: emptyMap())
      return shot.copy(
        foregroundCoverage =
          if (shot.foregroundCoverage.isFinite()) shot.foregroundCoverage.coerceIn(0f, 1f) else 0f,
        backgroundPockets = safeList(shot.backgroundPockets),
        zoneMetrics = safeMetrics,
        preferredZone = safeNonNull(shot.preferredZone, SafeRegion.LOWER_CENTER),
      )
    }

    private fun sanitizeAnimationDefaults(defaults: AnimationDefaults): AnimationDefaults {
      return defaults.copy(
        entryAnimation = safeNonNull(defaults.entryAnimation, EntryAnimationType.SCALE_RISE),
        exitAnimation = safeNonNull(defaults.exitAnimation, ExitAnimationType.FADE_DROP),
        easing = safeNonNull(defaults.easing, AnimationEasingType.DECELERATE),
      )
    }

    private fun sanitizeExportPreferences(prefs: ExportPreferences): ExportPreferences {
      return prefs.copy(
        aspectRatio = safeNonNull(prefs.aspectRatio, AspectRatioOption.PORTRAIT_9_16),
        resolution = safeNonNull(prefs.resolution, ExportResolution.RES_1080P),
        frameRate = safeNonNull(prefs.frameRate, ExportFrameRate.FPS_30),
        qualityMode = safeNonNull(prefs.qualityMode, ExportQualityMode.BALANCED),
      )
    }

    @Suppress("USELESS_ELVIS", "UNCHECKED_CAST")
    private fun <T> safeNonNull(value: T?, fallback: T): T = value ?: fallback

    @Suppress("USELESS_ELVIS")
    private fun <T> safeList(list: List<T>?): List<T> =
      (list ?: emptyList()).filterNotNull()
  }
}
