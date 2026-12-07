package dev.fanfly.wingslog.feature.export.datamanager.impl

import com.google.common.truth.Truth.assertThat
import dev.fanfly.wingslog.core.model.id.value
import dev.fanfly.wingslog.datalog.DataLog
import dev.fanfly.wingslog.datalog.DataLogFormat
import dev.fanfly.wingslog.feature.attachment.model.DownloadState
import dev.fanfly.wingslog.feature.datalog.datamanager.DataLogManager
import dev.fanfly.wingslog.id.DataLogId
import dev.fanfly.wingslog.id.ThingId
import dev.fanfly.wingslog.thing.Attachment
import dev.fanfly.wingslog.thing.AttachmentType
import dev.fanfly.wingslog.thing.Thing
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Test

class DataLogExportResolverTest {

  private val thing = ThingId("ac-1")

  private fun bundle(vararg dataLogs: DataLog) = ThingBundle(
    thing = Thing(id = thing.value),
    logs = emptyList(),
    tasks = emptyList(),
    dueByTaskId = emptyMap(),
    lastCompliedByTaskId = emptyMap(),
    squawks = emptyList(),
    tasksById = emptyMap(),
    squawksById = emptyMap(),
    techniciansById = emptyMap(),
    dataLogs = dataLogs.toList(),
  )

  private fun dataLog(
    id: String,
    fileName: String,
    blobId: String = id,
  ) = DataLog(
    id = DataLogId(id),
    format = DataLogFormat.DATA_LOG_FORMAT_GARMIN_G3X,
    file_name = fileName,
    raw_file = Attachment(
      id = blobId,
      name = fileName,
      type = AttachmentType.ATTACHMENT_TYPE_FILE,
    ),
  )

  @Test
  fun resolve_deduplicatesSharedSkyViewBlobsAndRecordsNotesForFailedDownloads() = runTest {
    val g3x = dataLog(id = "dl-g3x", fileName = "log 250510.csv", blobId = "g3x1-blob")
    val skyviewSession1 = dataLog(
      id = "dl-sv-1",
      fileName = "skyview_all.csv",
      blobId = "sv99-blob",
    )
    val skyviewSession2 = dataLog(
      id = "dl-sv-2",
      fileName = "skyview_all.csv",
      blobId = "sv99-blob",
    )
    val broken = dataLog(id = "dl-broken", fileName = "missing_flight.csv", blobId = "miss-blob")

    val g3xBytes = "time,oat\n0,15\n".encodeToByteArray()
    val skyviewBytes = "session,rpm\n1,2400\n2,2350\n".encodeToByteArray()

    val dataLogManager = mockk<DataLogManager> {
      every { ensureLocal(thing, DataLogId("dl-g3x")) } returns flowOf(DownloadState.Done)
      coEvery { rawFileBytes(thing, DataLogId("dl-g3x")) } returns Result.success(g3xBytes)

      every { ensureLocal(thing, DataLogId("dl-sv-1")) } returns flowOf(DownloadState.Done)
      coEvery { rawFileBytes(thing, DataLogId("dl-sv-1")) } returns Result.success(skyviewBytes)

      every { ensureLocal(thing, DataLogId("dl-broken")) } returns flowOf(
        DownloadState.Failed(IllegalStateException("offline"))
      )
    }

    val manifest = DataLogExportResolver(dataLogManager)
      .resolve(bundle(g3x, skyviewSession1, skyviewSession2, broken))

    assertThat(manifest.byDataLogId.keys)
      .containsExactly("dl-g3x", "dl-sv-1", "dl-sv-2")
    assertThat(manifest.byDataLogId["dl-g3x"]?.relativePath)
      .isEqualTo("data_logs/g3x1_log_250510.csv")
    assertThat(manifest.byDataLogId["dl-g3x"]?.bytes).isEqualTo(g3xBytes)

    // Both SkyView sessions map to the exact same un-gzipped payload and relative path.
    assertThat(manifest.byDataLogId["dl-sv-1"]?.relativePath)
      .isEqualTo("data_logs/sv99_skyview_all.csv")
    assertThat(manifest.byDataLogId["dl-sv-2"]?.relativePath)
      .isEqualTo("data_logs/sv99_skyview_all.csv")
    assertThat(manifest.byDataLogId["dl-sv-2"]?.bytes).isEqualTo(skyviewBytes)

    // Shared blob was only read once.
    coVerify(exactly = 1) { dataLogManager.rawFileBytes(thing, DataLogId("dl-sv-1")) }
    coVerify(exactly = 0) { dataLogManager.rawFileBytes(thing, DataLogId("dl-sv-2")) }

    assertThat(manifest.notes)
      .containsExactly("Data log missing_flight.csv could not be downloaded.")
  }
}
