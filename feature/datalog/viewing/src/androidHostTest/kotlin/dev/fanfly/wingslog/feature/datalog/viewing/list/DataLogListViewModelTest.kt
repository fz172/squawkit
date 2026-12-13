package dev.fanfly.wingslog.feature.datalog.viewing.list

import com.google.common.truth.Truth.assertThat
import dev.fanfly.wingslog.core.analytics.RecordedEvent
import dev.fanfly.wingslog.core.analytics.RecordingAnalyticsManager
import dev.fanfly.wingslog.core.auth.AuthManager
import dev.fanfly.wingslog.core.datetime.toWireInstant
import dev.fanfly.wingslog.core.template.CurrentThingTemplate
import dev.fanfly.wingslog.datalog.DataLog
import dev.fanfly.wingslog.datalog.DataLogSeries
import dev.fanfly.wingslog.datalog.DataLogSeriesKind
import dev.fanfly.wingslog.datalog.DataLogSource
import dev.fanfly.wingslog.feature.attachment.model.DownloadState
import dev.fanfly.wingslog.feature.attachment.model.PickedFile
import dev.fanfly.wingslog.feature.datalog.datamanager.DataLogManager
import dev.fanfly.wingslog.feature.datalog.model.DataLogSeriesData
import dev.fanfly.wingslog.feature.datalog.model.ImportFailure
import dev.fanfly.wingslog.feature.datalog.model.ImportProgress
import dev.fanfly.wingslog.feature.datalog.model.NumericColumn
import dev.fanfly.wingslog.id.DataLogId
import dev.fanfly.wingslog.id.TemplateId
import dev.fanfly.wingslog.id.ThingId
import dev.gitlive.firebase.auth.FirebaseUser
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class DataLogListViewModelTest {

  private val thingId = ThingId("thing-1")
  private val logs = MutableStateFlow<List<DataLog>>(emptyList())
  private lateinit var manager: DataLogManager
  private lateinit var auth: AuthManager
  private lateinit var analytics: RecordingAnalyticsManager
  private lateinit var templates: CurrentThingTemplate

  @Before
  fun setUp() {
    Dispatchers.setMain(UnconfinedTestDispatcher())
    manager = mockk()
    every { manager.observe(thingId) } returns logs
    // The import telemetry reads the stored record back; most tests never store one.
    every { manager.observeOne(any(), any()) } returns flowOf(null)
    auth = mockk()
    analytics = RecordingAnalyticsManager()
    templates = mockk()
    every { templates.templateId } returns TemplateId("airplane")
    signIn(anonymous = false)
  }

  @After
  fun tearDown() = Dispatchers.resetMain()

  private fun signIn(anonymous: Boolean) {
    val user = mockk<FirebaseUser>()
    every { user.isAnonymous } returns anonymous
    every { auth.getCurrentUser() } returns user
  }

  private fun viewModel() =
    DataLogListViewModel(manager, auth, analytics, templates, thingId)

  private fun log(
    id: String,
    start: String,
    airborne: Boolean = false,
    ident: String = "XX1",
    offset: Int = -420
  ) = DataLog(
    id = DataLogId(id),
    start = Instant.parse(start)
      .toWireInstant(),
    utc_offset_minutes = offset,
    duration_seconds = 255,
    airborne = airborne,
    start_location_ident = ident,
    file_name = "log_$id.csv",
    source = DataLogSource(product = "GDU 460", identity = "N1234X"),
    series = listOf(DataLogSeries(column = 1), DataLogSeries(column = 2)),
  )

  @Test
  fun rowsRenderInTheRecordersOwnClock() = runTest {
    logs.value = listOf(log("a", "2026-09-02T21:47:56Z"))
    val state = viewModel().uiState.first { !it.isLoading }
    val row = state.rows.single()
    assertThat(row.startLocal.toString()).isEqualTo("2026-09-02T14:47:56")
    assertThat(row.durationSeconds).isEqualTo(255)
    assertThat(row.seriesCount).isEqualTo(2)
    assertThat(row.product).isEqualTo("GDU 460")
    assertThat(state.uploadGate).isEqualTo(UploadGate.SignedIn)
  }

  @Test
  fun aGuestSeesTheListButCannotUpload() = runTest {
    signIn(anonymous = true)
    logs.value = listOf(log("a", "2026-09-02T21:47:56Z"))
    val vm = viewModel()
    val state = vm.uiState.first { !it.isLoading }
    assertThat(state.rows).hasSize(1)
    assertThat(state.uploadGate).isEqualTo(UploadGate.Guest)

    vm.upload(listOf(PickedFile("content://x", "x.csv", "text/csv", 1)))
    verify(exactly = 0) { manager.import(any(), any(), any(), any()) }
  }

  @Test
  fun noUserAtAllIsAGuest() = runTest {
    every { auth.getCurrentUser() } returns null
    assertThat(viewModel().uiState.value.uploadGate).isEqualTo(UploadGate.Guest)
  }

  @Test
  fun anImportShowsInlineUntilDoneAndAFailureStaysUntilDismissed() = runTest {
    val progress = MutableSharedFlow<ImportProgress>()
    every { manager.import(thingId, any(), false, false) } returns progress
    val vm = viewModel()
    vm.uiState.first { !it.isLoading }
    val file = PickedFile("content://x", "x.csv", "text/csv", 1)

    vm.upload(listOf(file))
    assertThat(vm.uiState.value.imports.single().progress).isEqualTo(
      ImportProgress.Reading
    )
    progress.emit(ImportProgress.Parsing(0))
    assertThat(vm.uiState.value.imports.single().progress).isEqualTo(
      ImportProgress.Parsing(0)
    )
    progress.emit(ImportProgress.Done(DataLogId("new")))
    assertThat(vm.uiState.value.imports).isEmpty()

    vm.upload(listOf(file))
    progress.emit(ImportProgress.Failed(ImportFailure.UNRECOGNIZED))
    val failed = vm.uiState.value.imports.single()
    assertThat(failed.progress).isEqualTo(ImportProgress.Failed(ImportFailure.UNRECOGNIZED))
    vm.dismissImport(failed.key)
    assertThat(vm.uiState.value.imports).isEmpty()
  }

  @Test
  fun keepBothRerunsTheImportWithConfirmation() = runTest {
    every { manager.import(thingId, any(), false, false) } returns flow {
      emit(
        ImportProgress.NeedsConfirmation(DataLogId("older"))
      )
    }
    every { manager.import(thingId, any(), true, false) } returns flow {
      emit(
        ImportProgress.Storing
      ); emit(ImportProgress.Done(DataLogId("new")))
    }
    val vm = viewModel()
    vm.uiState.first { !it.isLoading }

    vm.upload(listOf(PickedFile("content://x", "x.csv", "text/csv", 1)))
    val row = vm.uiState.value.imports.single()
    assertThat(row.progress).isEqualTo(
      ImportProgress.NeedsConfirmation(
        DataLogId("older")
      )
    )

    vm.confirmImport(row.key)
    verify { manager.import(thingId, any(), true, false) }
    assertThat(vm.uiState.value.imports).isEmpty()
  }

  @Test
  fun aLogNamingAnotherThingCanBeFiledThereOrKeptHere() = runTest {
    val other = ThingId("thing-2")
    val file = PickedFile("content://x", "x.csv", "text/csv", 1)
    every { manager.import(thingId, any(), false, false) } returns
      flowOf(ImportProgress.OtherThing(other, "N5678Y Cub"))
    every { manager.import(other, any(), true, false) } returns flowOf(
      ImportProgress.Done(DataLogId("moved"))
    )
    every { manager.import(thingId, any(), true, true) } returns flowOf(
      ImportProgress.Done(DataLogId("kept"))
    )
    val vm = viewModel()
    vm.uiState.first { !it.isLoading }

    vm.upload(listOf(file))
    val offered = vm.uiState.value.imports.single()
    assertThat(offered.progress).isEqualTo(
      ImportProgress.OtherThing(
        other,
        "N5678Y Cub"
      )
    )

    // Filing it there imports against the other Thing, so nothing lands on this one.
    vm.fileUnderOtherThing(offered.key)
    verify { manager.import(other, any(), true, false) }
    assertThat(vm.uiState.value.imports).isEmpty()

    vm.upload(listOf(file))
    val again = vm.uiState.value.imports.single()
    vm.keepHere(again.key)
    verify { manager.import(thingId, any(), true, true) }
    assertThat(vm.uiState.value.imports).isEmpty()
  }

  @Test
  fun swipeDeleteAsksFirstThenDeletesThroughTheManager() = runTest {
    logs.value = listOf(log("a", "2026-09-02T21:47:56Z"))
    coEvery { manager.delete(thingId, DataLogId("a")) } returns Result.success(
      Unit
    )
    val vm = viewModel()
    val row = vm.uiState.first { !it.isLoading }.rows.single()

    vm.onDeleteClick(row)
    assertThat(vm.uiState.value.deleting).isEqualTo(row)
    vm.cancelDelete()
    assertThat(vm.uiState.value.deleting).isNull()
    coVerify(exactly = 0) { manager.delete(any(), any()) }

    vm.onDeleteClick(row)
    vm.confirmDelete()
    assertThat(vm.uiState.value.deleting).isNull()
    coVerify { manager.delete(thingId, DataLogId("a")) }
  }

  @Test
  fun aFailedDeleteRaisesAnEvent() = runTest {
    logs.value = listOf(log("a", "2026-09-02T21:47:56Z"))
    coEvery { manager.delete(thingId, DataLogId("a")) } returns Result.failure(
      IllegalStateException("offline")
    )
    val vm = viewModel()
    val row = vm.uiState.first { !it.isLoading }.rows.single()
    val events = mutableListOf<DataLogListEvent>()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.events.collect { events += it } }

    vm.onDeleteClick(row)
    vm.confirmDelete()

    assertThat(events).containsExactly(DataLogListEvent.DeleteFailed)
  }

  @Test
  fun aFinishedImportLogsItWithTheStoredRecordsShape() = runTest {
    val stored = log("new", "2026-09-02T21:47:56Z")
    every { manager.observeOne(thingId, DataLogId("new")) } returns flowOf(
      stored
    )
    every {
      manager.import(
        thingId, any(),
        confirmDuplicate = false,
        keepIdentity = false
      )
    } returns
      flowOf(ImportProgress.Done(DataLogId("new")))
    val vm = viewModel()
    vm.uiState.first { !it.isLoading }

    vm.upload(listOf(PickedFile("content://x", "x.csv", "text/csv", 2_000_000)))

    assertThat(analytics.events).containsExactly(
      RecordedEvent(
        "data_log_imported",
        mapOf(
          "template_id" to "airplane",
          "source" to "list",
          "format" to "GDU 460",
          "duration_bucket" to "0-15m",
          "size_bucket" to "1-5mb",
          "series_count" to "2",
        ),
      ),
    )
  }

  @Test
  fun aFailedImportLogsItsReasonAndSize() = runTest {
    every {
      manager.import(
        thingId, any(),
        confirmDuplicate = false,
        keepIdentity = false
      )
    } returns
      flowOf(ImportProgress.Failed(ImportFailure.UNRECOGNIZED))
    val vm = viewModel()
    vm.uiState.first { !it.isLoading }

    vm.upload(listOf(PickedFile("content://x", "x.csv", "text/csv", 500)))

    assertThat(analytics.events).containsExactly(
      RecordedEvent(
        "data_log_import_failed",
        mapOf(
          "template_id" to "airplane",
          "source" to "list",
          "reason" to "unrecognized",
          "size_bucket" to "0-1mb",
        ),
      ),
    )
  }

  @Test
  fun aPromptIsNotAFailure() = runTest {
    // NeedsConfirmation and OtherThing are questions, not outcomes; logging them would double-count
    // every import the user answers.
    every { manager.import(thingId, any(), false, false) } returns
      flowOf(ImportProgress.NeedsConfirmation(DataLogId("older")))
    val vm = viewModel()
    vm.uiState.first { !it.isLoading }

    vm.upload(listOf(PickedFile("content://x", "x.csv", "text/csv", 500)))

    assertThat(analytics.events).isEmpty()
  }

  // --- The preview's sketch ---

  private fun numericLog(id: String) = log(id, "2026-09-02T21:47:56Z").copy(
    series = listOf(
      DataLogSeries(
        column = 0,
        name = "RPM",
        kind = DataLogSeriesKind.DATA_LOG_SERIES_KIND_NUMERIC,
        sample_count = 3,
        min = 0.0,
        max = 2.0,
      ),
    ),
  )

  private fun seriesData() = DataLogSeriesData(
    timeSeconds = intArrayOf(0, 1, 2),
    numeric = mapOf(
      0 to NumericColumn(
        raw = floatArrayOf(0f, 1f, 2f),
        filled = floatArrayOf(0f, 1f, 2f)
      )
    ),
    text = emptyMap(),
    position = null,
  )

  @Test
  fun aPreviewFetchesTheFileBeforeSketchingIt() = runTest {
    val record = numericLog("a")
    val id = DataLogId("a")
    logs.value = listOf(record)
    every { manager.observeOne(thingId, id) } returns flowOf(record)
    every { manager.ensureLocal(thingId, id, any()) } returns
      flowOf(DownloadState.Downloading(0.5f), DownloadState.Done)
    coEvery { manager.load(thingId, id) } returns Result.success(seriesData())
    val vm = viewModel()
    vm.uiState.first { !it.isLoading }

    vm.select(id)
    advanceUntilIdle()

    assertThat(vm.uiState.value.preview?.sketch?.series?.name).isEqualTo("RPM")
    coVerify(exactly = 1) { manager.load(thingId, id) }
  }

  @Test
  fun aFailedDownloadLeavesThePreviewWithoutASketchRatherThanLoadingForever() =
    runTest {
      val record = numericLog("a")
      val id = DataLogId("a")
      logs.value = listOf(record)
      every { manager.observeOne(thingId, id) } returns flowOf(record)
      every { manager.ensureLocal(thingId, id, any()) } returns
        flowOf(DownloadState.Failed(IllegalStateException("offline")))
      val vm = viewModel()
      vm.uiState.first { !it.isLoading }

      vm.select(id)
      advanceUntilIdle()

      val preview = vm.uiState.value.preview!!
      assertThat(preview.sketch).isEqualTo(Sketch(null))
      coVerify(exactly = 0) { manager.load(any(), any()) }
    }

  @Test
  fun previewFormatsAirframeHoursAsRangeWhenEndDiffers() = runTest {
    val startOnly = log("a", "2026-09-02T21:47:56Z").let {
      it.copy(source = it.source!!.copy(airframe_hours = "3.7"))
    }
    val withRange = log("b", "2026-09-02T22:47:56Z").let {
      it.copy(source = it.source!!.copy(airframe_hours = "3.7", airframe_hours_end = "4.2"))
    }
    val withoutHours = log("c", "2026-09-02T23:47:56Z")
    logs.value = listOf(startOnly, withRange, withoutHours)
    every { manager.observeOne(any(), any()) } returns flowOf(null)
    every { manager.ensureLocal(any(), any(), any()) } returns
      flowOf(DownloadState.Failed(IllegalStateException("offline")))
    val vm = viewModel()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
    vm.uiState.first { !it.isLoading }

    vm.select(DataLogId("a"))
    advanceUntilIdle()
    assertThat(vm.uiState.value.preview?.airframeHours).isEqualTo("3.7")

    vm.select(DataLogId("b"))
    advanceUntilIdle()
    assertThat(vm.uiState.value.preview?.airframeHours).isEqualTo("3.7–4.2")

    vm.select(DataLogId("c"))
    advanceUntilIdle()
    assertThat(vm.uiState.value.preview?.airframeHours).isNull()
  }
}
