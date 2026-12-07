package dev.fanfly.wingslog.feature.export.update.selection

import com.google.common.truth.Truth.assertThat
import dev.fanfly.wingslog.core.analytics.NoOpAnalyticsManager
import dev.fanfly.wingslog.core.model.sharing.ShareRole
import dev.fanfly.wingslog.core.template.CurrentThingTemplate
import dev.fanfly.wingslog.core.template.ThingInflater
import dev.fanfly.wingslog.core.template.canonical.CanonicalTemplates
import dev.fanfly.wingslog.core.template.impl.BakedInTemplateRegistry
import dev.fanfly.wingslog.datalog.DataLog
import dev.fanfly.wingslog.feature.datalog.datamanager.DataLogManager
import dev.fanfly.wingslog.feature.export.datamanager.ExportManager
import dev.fanfly.wingslog.feature.export.datamanager.ExportRequest
import dev.fanfly.wingslog.feature.fleet.datamanager.FleetEntry
import dev.fanfly.wingslog.feature.fleet.datamanager.FleetManager
import dev.fanfly.wingslog.feature.logs.datamanager.MaintenanceLogManager
import dev.fanfly.wingslog.feature.squawk.datamanager.SquawkManager
import dev.fanfly.wingslog.feature.subscription.datamanager.SubscriptionManager
import dev.fanfly.wingslog.feature.tasks.datamanager.TaskDataManager
import dev.fanfly.wingslog.id.DataLogId
import dev.fanfly.wingslog.id.ThingId
import dev.fanfly.wingslog.thing.Attachment
import dev.fanfly.wingslog.thing.AttachmentType
import dev.fanfly.wingslog.thing.MaintenanceLog
import dev.fanfly.wingslog.thing.Spec
import dev.fanfly.wingslog.thing.Thing
import dev.gitlive.firebase.auth.FirebaseAuth
import dev.gitlive.firebase.auth.FirebaseUser
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * That the export list names each Thing in its own terms.
 *
 * Every row used to read "Untitled aircraft" / "Aircraft details incomplete" for anything that is
 * not an aeroplane: the row model carried `tailNumber` and `makeModel`, which a house has neither
 * of, and the screen filled the placeholders from `LocalThingLexicon` — the *selected* Thing's
 * words, which cannot describe a mixed list.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ExportSelectionRowTest {

  private val dispatcher = StandardTestDispatcher()
  private val fleet = MutableStateFlow<List<FleetEntry>>(emptyList())

  @Before
  fun setUp() = Dispatchers.setMain(dispatcher)

  @After
  fun tearDown() = Dispatchers.resetMain()

  private fun viewModel(
    exportManager: ExportManager = mockk(relaxed = true),
    dataLogsByThingId: Map<ThingId, List<DataLog>> = emptyMap(),
    logsByThingId: Map<ThingId, List<MaintenanceLog>> = emptyMap(),
  ): ExportViewModel =
    ExportViewModel(
      exportManager = exportManager,
      fleetManager = mockk<FleetManager> { every { observeFleetDashboard() } returns fleet },
      logsManager = mockk<MaintenanceLogManager> {
        every { observeLogs(any<ThingId>()) } answers {
          flowOf(logsByThingId[firstArg()] ?: emptyList())
        }
      },
      taskDataManager = mockk<TaskDataManager> {
        every { observeTasks(any<ThingId>()) } returns flowOf(emptyList())
      },
      squawkManager = mockk<SquawkManager> {
        every { observeSquawks(any()) } returns flowOf(emptyList())
      },
      dataLogManager = mockk<DataLogManager> {
        every { observe(any<ThingId>()) } answers {
          flowOf(dataLogsByThingId[firstArg()] ?: emptyList())
        }
      },
      subscriptionManager = mockk<SubscriptionManager> {
        every { canEmailExports() } returns flowOf(false)
      },
      auth = mockk<FirebaseAuth> {
        every { authStateChanged } returns MutableStateFlow<FirebaseUser?>(null)
      },
      currentThingTemplate = mockk<CurrentThingTemplate>(relaxed = true),
      templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      analytics = NoOpAnalyticsManager,
    )

  private fun rows(vm: ExportViewModel): List<ThingSelectionRow> =
    (vm.state.value as ExportUiState.Configuring).things

  private fun entry(
    thing: Thing,
    template: dev.fanfly.wingslog.thing.ThingTemplate,
    shared: Boolean = false,
    role: ShareRole = ShareRole.SHARE_ROLE_OWNER,
  ) =
    FleetEntry(
      thing = ThingInflater.inflate(thing, template),
      shared = shared,
      role = role,
    )

  @Test
  fun `a home is named by its address, not "Untitled aircraft"`() =
    runTest(dispatcher) {
      fleet.value = listOf(
        entry(
          Thing(
            id = "h1",
            spec = listOf(Spec(key = "address", value_ = "655 Disko Drive"))
          ),
          CanonicalTemplates.HOME,
        )
      )
      val vm = viewModel()
      advanceUntilIdle()

      val row = rows(vm).single()
      assertThat(row.label).isEqualTo("655 Disko Drive")
      assertThat(row.label).doesNotContain("aircraft")
      assertThat(row.subtitle).doesNotContain("Aircraft")
    }

  @Test
  fun `a mixed fleet names each row from its own template`() =
    runTest(dispatcher) {
      // The reason one ambient lexicon cannot serve this screen: these two rows need different words
      // at the same moment.
      fleet.value = listOf(
        entry(
          Thing(
            id = "c1",
            spec = listOf(
              Spec(key = "make", value_ = "Honda"),
              Spec(key = "model", value_ = "Civic"),
            ),
          ),
          CanonicalTemplates.AUTOMOTIVE,
        ),
        entry(
          Thing(id = "h1", name = "Lake house"),
          CanonicalTemplates.HOME,
        ),
      )
      val vm = viewModel()
      advanceUntilIdle()

      assertThat(rows(vm).map { it.label }).containsExactly(
        "Honda Civic",
        "Lake house"
      )
    }

  @Test
  fun `a Thing with nothing filled in falls back to its type`() =
    runTest(dispatcher) {
      fleet.value = listOf(entry(Thing(id = "h1"), CanonicalTemplates.HOME))
      val vm = viewModel()
      advanceUntilIdle()

      assertThat(rows(vm).single().label).isEqualTo("Home")
    }

  @Test
  fun `a mixed export names each row rather than a row of dashes`() =
    runTest(dispatcher) {
      // The history row renders these as "{first} +{n}". Filled from the aviation spec keys, three
      // mixed Things wrote three blanks and the title read "— +2".
      fleet.value = listOf(
        entry(Thing(id = "h1", name = "Lake house"), CanonicalTemplates.HOME),
        entry(
          Thing(id = "c1", spec = listOf(Spec(key = "make", value_ = "Honda"))),
          CanonicalTemplates.AUTOMOTIVE,
        ),
        entry(Thing(id = "b1", name = "Commuter"), CanonicalTemplates.BIKE),
      )
      val vm = viewModel()
      advanceUntilIdle()

      assertThat(rows(vm).map { it.label }).containsNoneOf("", "—")
    }

  @Test
  fun `raw data logs toggle defaults off, dedupes shared SkyView blobs, updates estimate, and flows into request`() =
    runTest(dispatcher) {
      fleet.value = listOf(entry(Thing(id = "h1", name = "Plain"), CanonicalTemplates.HOME))
      val plainVm = viewModel()
      advanceUntilIdle()
      val plainState = plainVm.state.value as ExportUiState.Configuring
      assertThat(plainState.includeRawDataLogs).isFalse()
      assertThat(plainState.selectedDataLogCount).isEqualTo(0)

      val planeId = ThingId("p1")
      fleet.value = listOf(entry(Thing(id = "p1", name = "Skyhawk"), CanonicalTemplates.HOME))
      val requestSlot = slot<ExportRequest>()
      val exportManager = mockk<ExportManager>(relaxed = true) {
        every { exportLogs(capture(requestSlot)) } returns flowOf()
      }
      val vm = viewModel(
        exportManager = exportManager,
        dataLogsByThingId = mapOf(
          planeId to listOf(
            DataLog(
              id = DataLogId("dl-1"),
              raw_size_bytes = 500_000L,
              raw_file = Attachment(
                id = "shared-sv",
                type = AttachmentType.ATTACHMENT_TYPE_FILE,
              ),
            ),
            DataLog(
              id = DataLogId("dl-2"),
              raw_size_bytes = 500_000L,
              raw_file = Attachment(
                id = "shared-sv",
                type = AttachmentType.ATTACHMENT_TYPE_FILE,
              ),
            ),
            DataLog(
              id = DataLogId("dl-3"),
              raw_size_bytes = 250_000L,
              raw_file = Attachment(
                id = "g3x-1",
                type = AttachmentType.ATTACHMENT_TYPE_FILE,
              ),
            ),
          )
        ),
      )
      advanceUntilIdle()

      val initial = vm.state.value as ExportUiState.Configuring
      assertThat(initial.includeRawDataLogs).isFalse()
      assertThat(initial.selectedDataLogCount).isEqualTo(3)
      assertThat(initial.selectedRawDataLogSizeBytes).isEqualTo(750_000L)
      val baseEstimate = initial.estimatedSizeBytes

      vm.onToggleIncludeRawDataLogs(true)
      val toggledOn = vm.state.value as ExportUiState.Configuring
      assertThat(toggledOn.includeRawDataLogs).isTrue()
      assertThat(toggledOn.estimatedSizeBytes).isEqualTo(baseEstimate + 750_000L)

      vm.onExport()
      advanceUntilIdle()
      assertThat(requestSlot.captured.includeRawDataLogs).isTrue()

      vm.onDone()
      vm.onToggleThing(planeId)
      val deselected = vm.state.value as ExportUiState.Configuring
      assertThat(deselected.selectedDataLogCount).isEqualTo(0)
      assertThat(deselected.selectedRawDataLogSizeBytes).isEqualTo(0L)
    }

  @Test
  fun `shared owner is exportable and selected while shared technician is visible but ineligible`() =
    runTest(dispatcher) {
      val ownId = ThingId("own-1")
      val coOwnerId = ThingId("co-1")
      val techId = ThingId("tech-1")
      val ownEntry = entry(Thing(id = "own-1", name = "My Hangar"), CanonicalTemplates.HOME)
      val coOwnerEntry = entry(
        Thing(id = "co-1", name = "Partner Skyhawk"),
        CanonicalTemplates.HOME,
        shared = true,
        role = ShareRole.SHARE_ROLE_OWNER,
      )
      val techEntry = entry(
        Thing(id = "tech-1", name = "Client Baron"),
        CanonicalTemplates.HOME,
        shared = true,
        role = ShareRole.SHARE_ROLE_TECHNICIAN,
      )
      fleet.value = listOf(ownEntry, coOwnerEntry, techEntry)

      val requestSlot = slot<ExportRequest>()
      val exportManager = mockk<ExportManager>(relaxed = true) {
        every { exportLogs(capture(requestSlot)) } returns flowOf()
      }
      val vm = viewModel(
        exportManager = exportManager,
        logsByThingId = mapOf(
          ownId to listOf(MaintenanceLog(id = "l-own")),
          coOwnerId to listOf(MaintenanceLog(id = "l-co-1"), MaintenanceLog(id = "l-co-2")),
          techId to listOf(
            MaintenanceLog(id = "l-t-1"),
            MaintenanceLog(id = "l-t-2"),
            MaintenanceLog(id = "l-t-3"),
          ),
        ),
      )
      advanceUntilIdle()

      val initial = vm.state.value as ExportUiState.Configuring
      assertThat(initial.things.map { Triple(it.thingId, it.isShared, it.canExport) })
        .containsExactly(
          Triple(ownId, false, true),
          Triple(coOwnerId, true, true),
          Triple(techId, true, false),
        )
        .inOrder()
      assertThat(initial.selectedThingIds).containsExactly(ownId, coOwnerId)
      // Tech logs (3) must NOT be counted in estimatedLogCount.
      assertThat(initial.estimatedLogCount).isEqualTo(3)

      // Toggling or calling Select All cannot select the technician Thing.
      vm.onToggleThing(techId)
      assertThat((vm.state.value as ExportUiState.Configuring).selectedThingIds)
        .containsExactly(ownId, coOwnerId)
      vm.onClearAll()
      vm.onSelectAll()
      assertThat((vm.state.value as ExportUiState.Configuring).selectedThingIds)
        .containsExactly(ownId, coOwnerId)

      vm.onExport()
      advanceUntilIdle()
      assertThat(requestSlot.captured.thingIds).containsExactly(ownId, coOwnerId)

      // Demoting co-owner to technician drops it from selectedThingIds and estimates.
      vm.onDone()
      fleet.value = listOf(
        ownEntry,
        coOwnerEntry.copy(role = ShareRole.SHARE_ROLE_TECHNICIAN),
        techEntry,
      )
      advanceUntilIdle()
      val demoted = vm.state.value as ExportUiState.Configuring
      assertThat(demoted.selectedThingIds).containsExactly(ownId)
      assertThat(demoted.estimatedLogCount).isEqualTo(1)
    }

}
