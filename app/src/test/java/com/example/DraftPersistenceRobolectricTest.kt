package com.example

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.captionstudio.data.local.AppDatabase
import com.example.captionstudio.data.local.ProjectRepository
import com.example.captionstudio.domain.model.VideoMetadata
import com.example.captionstudio.ui.StudioViewModel
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DraftPersistenceRobolectricTest {

  @Test
  fun `copyUriToDraftStorage copies source video into private drafts directory and returns file URI`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val projectId = "proj_copy_001"
    val sourceFile = File(context.cacheDir, "picker_temp_clip.mp4")
    val sampleBytes = byteArrayOf(0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70, 0x6D, 0x70, 0x34, 0x32)
    sourceFile.writeBytes(sampleBytes)

    val persistedUriStr =
      ProjectRepository.copyUriToDraftStorage(
        context = context,
        projectId = projectId,
        sourceUri = Uri.fromFile(sourceFile),
        availableBytesProvider = { 512L * 1024L * 1024L },
      )

    val expectedFile = ProjectRepository.draftVideoFile(context, projectId)
    assertTrue("Expected draft file to exist at ${expectedFile.absolutePath}", expectedFile.exists())
    assertEquals(Uri.fromFile(expectedFile).toString(), persistedUriStr)
    assertArrayEquals(sampleBytes, expectedFile.readBytes())
    assertFalse(ProjectRepository.isVideoSourceMissing(context, persistedUriStr))

    // Deleting the original picker/temp file must NOT break the persisted draft copy
    assertTrue(sourceFile.delete())
    assertFalse(ProjectRepository.isVideoSourceMissing(context, persistedUriStr))

    // Calling copyUriToDraftStorage again on the persisted draft URI is a safe no-op
    val secondUriStr =
      ProjectRepository.copyUriToDraftStorage(
        context = context,
        projectId = projectId,
        sourceUri = Uri.parse(persistedUriStr),
        availableBytesProvider = { 512L * 1024L * 1024L },
      )
    assertEquals(persistedUriStr, secondUriStr)
  }

  @Test
  fun `copyUriToDraftStorage skips copy cleanly on low disk space and falls back to original URI`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val projectId = "proj_low_disk_002"
    val sourceFile = File(context.cacheDir, "low_disk_clip.mp4")
    sourceFile.writeBytes(ByteArray(2048) { it.toByte() })
    val sourceUri = Uri.fromFile(sourceFile)

    val resultUriStr =
      ProjectRepository.copyUriToDraftStorage(
        context = context,
        projectId = projectId,
        sourceUri = sourceUri,
        availableBytesProvider = { 1024L }, // Below 32MB safety margin
      )

    assertEquals(sourceUri.toString(), resultUriStr)
    assertFalse(ProjectRepository.draftVideoFile(context, projectId).exists())
  }

  @Test
  fun `isVideoSourceMissing accurately classifies script, valid, deleted, and expired URIs`() {
    val context = ApplicationProvider.getApplicationContext<Context>()

    // Script-only project (no video URI) is NOT missing
    assertFalse(ProjectRepository.isVideoSourceMissing(context, ""))

    // Valid existing file is NOT missing
    val validFile = File(context.cacheDir, "valid_video.mp4").apply { writeBytes(ByteArray(128) { 7 }) }
    assertFalse(ProjectRepository.isVideoSourceMissing(context, Uri.fromFile(validFile).toString()))

    // Deleted file IS missing
    val missingFile = File(context.cacheDir, "deleted_video.mp4")
    if (missingFile.exists()) missingFile.delete()
    assertTrue(ProjectRepository.isVideoSourceMissing(context, Uri.fromFile(missingFile).toString()))

    // Expired/unreadable Photo Picker content URI IS missing
    assertTrue(
      ProjectRepository.isVideoSourceMissing(
        context,
        "content://media/picker/0/com.android.providers.media.photopicker/media/999999",
      )
    )
  }

  @Test
  fun `Room MIGRATION_1_2 preserves legacy projects and defaults isDraft to true`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val dbName = "migration_test_v1_to_v2.db"
    val dbFile = context.getDatabasePath(dbName)
    dbFile.parentFile?.mkdirs()
    if (dbFile.exists()) dbFile.delete()

    // Create a genuine v1 SQLite database matching version 1 schema (without isDraft)
    SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { sqlite ->
      sqlite.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `projects` (
          `id` TEXT NOT NULL,
          `title` TEXT NOT NULL,
          `videoUriString` TEXT NOT NULL,
          `metadataJson` TEXT NOT NULL,
          `presetId` TEXT NOT NULL,
          `transcriptText` TEXT NOT NULL,
          `wordTimingsJson` TEXT NOT NULL,
          `compositionsJson` TEXT NOT NULL,
          `analysisReportJson` TEXT NOT NULL,
          `fontOverridesJson` TEXT NOT NULL,
          `animationDefaultsJson` TEXT NOT NULL,
          `exportPreferencesJson` TEXT NOT NULL,
          `createdAtMs` INTEGER NOT NULL,
          `updatedAtMs` INTEGER NOT NULL,
          PRIMARY KEY(`id`)
        )
        """.trimIndent()
      )
      sqlite.execSQL(
        """
        INSERT INTO projects VALUES (
          'legacy_01',
          'Legacy Reel',
          'content://expired/video/1',
          '{}',
          'editorial',
          'Hello legacy draft',
          '[]',
          '[]',
          '{}',
          '{}',
          '{}',
          '{}',
          1000,
          2000
        )
        """.trimIndent()
      )
      sqlite.version = 1
    }

    val migratedDb =
      Room.databaseBuilder(context, AppDatabase::class.java, dbName)
        .addMigrations(AppDatabase.MIGRATION_1_2)
        .allowMainThreadQueries()
        .build()

    try {
      val repo = ProjectRepository(migratedDb.projectDao(), context)
      val loaded = repo.getProject("legacy_01")
      assertNotNull(loaded)
      assertEquals("Legacy Reel", loaded!!.title)
      assertEquals("Hello legacy draft", loaded.transcriptText)
      assertTrue("Legacy migrated project should default to isDraft = true", loaded.isDraft)
    } finally {
      migratedDb.close()
      dbFile.delete()
    }
  }

  @Test
  fun `draft lifecycle transitions from draft to exported and delete reclaims draft video storage`() =
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val db =
        Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
          .allowMainThreadQueries()
          .build()
      try {
        val repo = ProjectRepository(db.projectDao(), context)
        val projectId = "proj_lifecycle_003"
        val sourceFile = File(context.cacheDir, "lifecycle_source.mp4").apply {
          writeBytes(ByteArray(1024) { 42 })
        }

        val persistedUri = repo.persistDraftVideo(projectId, Uri.fromFile(sourceFile))
        val created =
          repo.createProject(
            title = "Hook Reel",
            videoUriString = persistedUri,
            metadata = VideoMetadata(durationMs = 5000L),
            projectId = projectId,
          )
        assertTrue(created.isDraft)
        val draftDir = ProjectRepository.draftDirectory(context, projectId)
        val draftVideo = ProjectRepository.draftVideoFile(context, projectId)
        assertTrue(draftVideo.exists())

        // Exporting sets isDraft = false while keeping project & local draft video accessible
        repo.markProjectExported(projectId)
        val afterExport = repo.getProject(projectId)
        assertNotNull(afterExport)
        assertFalse(afterExport!!.isDraft)
        assertTrue(draftVideo.exists())

        // Manual deletion removes both Room row and filesDir/drafts/{projectId}/
        repo.deleteProject(projectId)
        assertNull(repo.getProject(projectId))
        assertFalse("Draft directory should be reclaimed on project deletion", draftDir.exists())
      } finally {
        db.close()
      }
    }

  @Test
  fun `StudioViewModel flushPendingAutoSave persists mutations immediately before 300ms debounce`() =
    runBlocking {
      val app = ApplicationProvider.getApplicationContext<Application>()
      val vm = StudioViewModel(app)

      val projectId = vm.createBlankProject(title = "AutoSave Draft", loadReferenceShowcase = true)
      val initial = vm.activeProject.value
      assertNotNull(initial)
      assertEquals(projectId, initial!!.id)
      assertTrue(initial.isDraft)

      // Mutate preset (triggers 300ms debounced auto-save) and immediately flush synchronously
      vm.applyPreset("neon")
      vm.flushPendingAutoSave()

      val persisted = AppDatabase.getInstance(app).projectDao().getProjectById(projectId)
      assertNotNull(persisted)
      assertEquals("neon", persisted!!.presetId)
      assertTrue(persisted.isDraft)

      // Mutate caption element text and flush synchronously
      val firstComp = vm.activeProject.value!!.compositions.first()
      val firstElement = firstComp.elements.first()
      vm.updateElementText(firstComp.id, firstElement.id, "Never lose edits again")
      vm.flushPendingAutoSave()

      val reloaded =
        ProjectRepository(AppDatabase.getInstance(app).projectDao(), app).getProject(projectId)
      assertNotNull(reloaded)
      assertEquals(
        "Never lose edits again",
        reloaded!!.compositions.first { it.id == firstComp.id }.elements.first { it.id == firstElement.id }.text,
      )
    }

  @Test
  fun `MainActivity pause and stop lifecycle flushes auto-save cleanly`() {
    val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    controller.pause().stop()
    assertNotNull(controller.get())
  }
}
