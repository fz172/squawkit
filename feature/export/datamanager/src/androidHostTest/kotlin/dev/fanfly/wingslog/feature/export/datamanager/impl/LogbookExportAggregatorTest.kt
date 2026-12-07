package dev.fanfly.wingslog.feature.export.datamanager.impl

import com.google.common.truth.Truth.assertThat
import dev.fanfly.wingslog.core.model.id.value
import dev.fanfly.wingslog.core.template.CurrentReading
import dev.fanfly.wingslog.core.template.MeterKeys
import dev.fanfly.wingslog.datalog.DataLog
import dev.fanfly.wingslog.datalog.DataLogFormat
import dev.fanfly.wingslog.feature.comments.datamanager.CommentManager
import dev.fanfly.wingslog.feature.datalog.datamanager.DataLogManager
import dev.fanfly.wingslog.feature.datalog.model.dataLogId
import dev.fanfly.wingslog.feature.export.datamanager.ExportDateRange
import dev.fanfly.wingslog.feature.export.datamanager.ExportRequest
import dev.fanfly.wingslog.feature.fleet.datamanager.FleetManager
import dev.fanfly.wingslog.feature.logs.datamanager.MaintenanceLogManager
import dev.fanfly.wingslog.feature.sharing.datamanager.SharingManager
import dev.fanfly.wingslog.feature.sharing.model.ShareMember
import dev.fanfly.wingslog.feature.sharing.model.ShareRole
import dev.fanfly.wingslog.feature.sharing.model.ThingShareState
import dev.fanfly.wingslog.feature.squawk.datamanager.SquawkManager
import dev.fanfly.wingslog.feature.tasks.datamanager.TaskDataManager
import dev.fanfly.wingslog.feature.tasks.datamanager.TaskDueManager
import dev.fanfly.wingslog.feature.tasks.model.DueMetadata
import dev.fanfly.wingslog.feature.tasks.model.DueStatus
import dev.fanfly.wingslog.feature.technician.datamanager.TechnicianManager
import dev.fanfly.wingslog.id.DataLogId
import dev.fanfly.wingslog.id.TechnicianId
import dev.fanfly.wingslog.id.ThingId
import dev.fanfly.wingslog.task.MaintenanceTask
import dev.fanfly.wingslog.thing.Comment
import dev.fanfly.wingslog.thing.CommentParentType
import dev.fanfly.wingslog.thing.Component
import dev.fanfly.wingslog.thing.ComponentType
import dev.fanfly.wingslog.thing.MaintenanceLog
import dev.fanfly.wingslog.thing.ManualMeterReading
import dev.fanfly.wingslog.thing.MeterReading
import dev.fanfly.wingslog.thing.Spec
import dev.fanfly.wingslog.thing.Squawk
import dev.fanfly.wingslog.thing.SquawkDismissReason
import dev.fanfly.wingslog.thing.Thing
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import org.junit.Test
import com.squareup.wire.Instant as WireInstant

class LogbookExportAggregatorTest {

  private val thingId = "ac-1"
  private val thing = ThingId(thingId)
  private val jan2020 =
    WireInstant.ofEpochSecond(1_577_836_800L) // 2020-01-01T00:00:00Z
  private val jan2025 =
    WireInstant.ofEpochSecond(1_735_689_600L) // 2025-01-01T00:00:00Z

  private val log2020 = MaintenanceLog(
    id = "log-2020",
    work_description = "2020 annual",
    component_type = ComponentType.COMPONENT_AIRFRAME,
    timestamp = jan2020,
    inspection_ids = listOf("task-old"),
  )
  private val log2025 = MaintenanceLog(
    id = "log-2025",
    work_description = "2025 annual",
    component_type = ComponentType.COMPONENT_AIRFRAME,
    timestamp = jan2025,
    inspection_ids = listOf("task-new"),
  )
  private val taskOld = MaintenanceTask(id = "task-old", title = "Old check")
  private val taskNew = MaintenanceTask(id = "task-new", title = "New check")

  private fun aggregator(
    logs: List<MaintenanceLog> = listOf(log2020, log2025),
    manualReadings: List<ManualMeterReading> = emptyList(),
    components: List<Component> = emptyList(),
    squawks: List<Squawk> = emptyList(),
    comments: List<Comment> = emptyList(),
    dataLogs: List<DataLog> = emptyList(),
    myRole: ShareRole? = ShareRole.OWNER,
    shareStateFlow: Flow<ThingShareState> = flowOf(ThingShareState()),
    shareRosterTimeoutMs: Long = 2_000L,
  ): LogbookExportAggregator {
    val fleetManager = mockk<FleetManager> {
      every { loadThing(ThingId(thingId)) } returns flowOf(
        Thing(
          id = thingId,
          spec = listOf(
            Spec(key = "make", value_ = "Cessna"),
            Spec(key = "model", value_ = "172"),
            Spec(key = "serial", value_ = "1"),
            Spec(key = "tail_number", value_ = "N12345"),
          ),
          components = components,
        ),
      )
    }
    val logsManager = mockk<MaintenanceLogManager> {
      every { observeLogs(ThingId(thingId)) } returns flowOf(logs)
      every { observeManualReadings(ThingId(thingId)) } returns flowOf(
        manualReadings
      )
    }
    val tasksManager = mockk<TaskDataManager> {
      every { observeTasks(ThingId(thingId)) } returns flowOf(
        listOf(
          taskOld,
          taskNew
        )
      )
    }
    val squawkManager = mockk<SquawkManager> {
      every { observeSquawks(thing) } returns flowOf(squawks)
    }
    return LogbookExportAggregator(
      fleetManager = fleetManager,
      logsManager = logsManager,
      tasksManager = tasksManager,
      taskDueManager = mockk<TaskDueManager>(relaxed = true),
      squawkManager = squawkManager,
      technicianManager = mockk<TechnicianManager>(relaxed = true),
      dataLogManager = mockk<DataLogManager> {
        every { observe(thing) } returns flowOf(dataLogs)
      },
      commentManager = mockk<CommentManager> {
        every { observeAllComments(thing) } returns flowOf(comments)
      },
      sharingManager = defaultSharingManager(myRole, shareStateFlow),
      timeZone = TimeZone.UTC,
      shareRosterTimeoutMs = shareRosterTimeoutMs,
    )
  }

  private fun defaultSharingManager(
    myRole: ShareRole? = ShareRole.OWNER,
    shareStateFlow: Flow<ThingShareState> = flowOf(ThingShareState()),
  ): SharingManager = mockk {
    every { observeMyRole(thing) } returns flowOf(myRole)
    every { observeShareState(thing) } returns shareStateFlow
  }

  @Test
  fun collect_customRange_keepsOnlyLogsAndTasksWithinRange() = runTest {
    val bundle = aggregator().collect(
      request = ExportRequest(
        thingIds = listOf(thing),
        dateRange = ExportDateRange.Custom(
          LocalDate(2020, 1, 1),
          LocalDate(2020, 12, 31)
        ),
        includeOpenSquawks = true,
      ),
      thingId = thing,
    )

    assertThat(bundle.logs.map { it.id }).containsExactly("log-2020")
    // A 2020 export must not surface the task whose only compliance is the 2025 log.
    assertThat(bundle.tasks.map { it.id }).containsExactly("task-old")
  }

  @Test
  fun collect_allTime_keepsEveryLogAndTask() = runTest {
    val bundle = aggregator().collect(
      request = ExportRequest(
        thingIds = listOf(thing),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
      ),
      thingId = thing,
    )

    assertThat(bundle.logs.map { it.id }).containsExactly(
      "log-2020",
      "log-2025"
    )
    assertThat(bundle.tasks.map { it.id }).containsExactly(
      "task-old",
      "task-new"
    )
  }

  @Test
  fun collect_computesCanonicalCurrentReadingsWithManualOverrideFullHistoryAndTieBreaking() =
    runTest {
      val earlierSameDay = MaintenanceLog(
        id = "log-same-day-1",
        component_type = ComponentType.COMPONENT_AIRFRAME,
        timestamp = WireInstant.parse("2020-06-10T00:00:00Z"),
        readings_saved_at = WireInstant.parse("2020-06-10T09:00:00Z"),
        readings = listOf(
          MeterReading(meter_key = MeterKeys.AIRFRAME_HOURS, value_ = 1100.0),
          MeterReading(meter_key = MeterKeys.ENGINE_HOURS, value_ = 550.0),
          MeterReading(meter_key = MeterKeys.PROP_HOURS, value_ = 250.0),
        ),
      )
      // Same day, saved later with a corrected lower engine reading; also omits prop_hours.
      val laterSameDay = MaintenanceLog(
        id = "log-same-day-2",
        component_type = ComponentType.COMPONENT_AIRFRAME,
        timestamp = WireInstant.parse("2020-06-10T00:00:00Z"),
        readings_saved_at = WireInstant.parse("2020-06-10T15:00:00Z"),
        readings = listOf(
          MeterReading(meter_key = MeterKeys.AIRFRAME_HOURS, value_ = 1105.0),
          MeterReading(meter_key = MeterKeys.ENGINE_HOURS, value_ = 540.0),
        ),
      )
      // Out of custom export window, should still inform canonical current engine hours.
      val outOfWindow = MaintenanceLog(
        id = "log-out-of-window",
        component_type = ComponentType.COMPONENT_ENGINE,
        timestamp = WireInstant.parse("2025-02-01T00:00:00Z"),
        readings_saved_at = WireInstant.parse("2025-02-01T12:00:00Z"),
        readings = listOf(
          MeterReading(meter_key = MeterKeys.ENGINE_HOURS, value_ = 610.0),
        ),
      )
      val manualAirframe = ManualMeterReading(
        reading = MeterReading(
          meter_key = MeterKeys.AIRFRAME_HOURS,
          value_ = 1225.0
        ),
        set_at = WireInstant.parse("2025-03-01T10:00:00Z"),
      )

      val bundle = aggregator(
        logs = listOf(earlierSameDay, laterSameDay, outOfWindow),
        manualReadings = listOf(manualAirframe),
      ).collect(
        request = ExportRequest(
          thingIds = listOf(thing),
          dateRange = ExportDateRange.Custom(
            LocalDate(2020, 1, 1),
            LocalDate(2020, 12, 31),
          ),
          includeOpenSquawks = true,
        ),
        thingId = thing,
      )

      assertThat(bundle.manualReadings).containsExactly(manualAirframe)
      val byKey = bundle.currentReadings.associateBy { it.meterKey }
      assertThat(byKey[MeterKeys.AIRFRAME_HOURS]?.value).isEqualTo(1225.0)
      assertThat(byKey[MeterKeys.AIRFRAME_HOURS]?.isManual).isTrue()
      assertThat(byKey[MeterKeys.AIRFRAME_HOURS]?.asOf).isEqualTo(
        LocalDate(
          2025,
          3,
          1
        )
      )
      // Out-of-window log still governs full-history current reading.
      assertThat(byKey[MeterKeys.ENGINE_HOURS]?.value).isEqualTo(610.0)
      assertThat(byKey[MeterKeys.ENGINE_HOURS]?.isManual).isFalse()
      // Falls back to earlier same-day log for prop_hours since later log omitted it.
      assertThat(byKey[MeterKeys.PROP_HOURS]?.value).isEqualTo(250.0)

      // When out-of-window is absent, same-day readings_saved_at picks laterSameDay (540.0 < 550.0).
      val tieBundle =
        aggregator(logs = listOf(earlierSameDay, laterSameDay)).collect(
          request = ExportRequest(
            thingIds = listOf(thing),
            dateRange = ExportDateRange.AllTime,
            includeOpenSquawks = true,
          ),
          thingId = thing,
        )
      val tieByKey = tieBundle.currentReadings.associateBy { it.meterKey }
      assertThat(tieByKey[MeterKeys.ENGINE_HOURS]?.value).isEqualTo(540.0)
      assertThat(tieByKey[MeterKeys.AIRFRAME_HOURS]?.value).isEqualTo(1105.0)
    }

  @Test
  fun collect_preservesPerComponentCurrentReadingsAcrossHistoryCustomRangeAndManualOverride() =
    runTest {
      val twinComponents = listOf(
        Component(
          id = "eng-1",
          slot_key = "engine",
          serial = "ENG-L",
          children = listOf(
            Component(id = "prop-1", slot_key = "propeller", serial = "HUB-L")
          ),
        ),
        Component(
          id = "eng-2",
          slot_key = "engine",
          serial = "ENG-R",
          children = listOf(
            Component(id = "prop-2", slot_key = "propeller", serial = "HUB-R")
          ),
        ),
      )
      val inRangeAirframeLog = MaintenanceLog(
        id = "log-in-range",
        component_type = ComponentType.COMPONENT_AIRFRAME,
        timestamp = WireInstant.parse("2020-06-10T00:00:00Z"),
        readings_saved_at = WireInstant.parse("2020-06-10T10:00:00Z"),
        readings = listOf(
          MeterReading(
            meter_key = MeterKeys.ENGINE_HOURS,
            component_id = "eng-1",
            value_ = 500.0
          ),
          MeterReading(
            meter_key = MeterKeys.ENGINE_HOURS,
            component_id = "eng-2",
            value_ = 480.0
          ),
          MeterReading(
            meter_key = MeterKeys.PROP_HOURS,
            component_id = "prop-1",
            value_ = 200.0
          ),
        ),
      )
      // Out of custom export window; blank component_id attributed by component_serial ("ENG-R").
      val outOfRangeSerialLog = MaintenanceLog(
        id = "log-out-of-range",
        component_type = ComponentType.COMPONENT_ENGINE,
        component_serial = "ENG-R",
        timestamp = WireInstant.parse("2025-02-01T00:00:00Z"),
        readings_saved_at = WireInstant.parse("2025-02-01T12:00:00Z"),
        readings = listOf(
          MeterReading(meter_key = MeterKeys.ENGINE_HOURS, value_ = 560.0),
        ),
      )
      val manualEngine1 = ManualMeterReading(
        reading = MeterReading(
          meter_key = MeterKeys.ENGINE_HOURS,
          component_id = "eng-1",
          value_ = 590.5,
        ),
        set_at = WireInstant.parse("2025-03-01T08:00:00Z"),
      )

      val bundle = aggregator(
        logs = listOf(inRangeAirframeLog, outOfRangeSerialLog),
        manualReadings = listOf(manualEngine1),
        components = twinComponents,
      ).collect(
        request = ExportRequest(
          thingIds = listOf(thing),
          dateRange = ExportDateRange.Custom(
            LocalDate(2020, 1, 1),
            LocalDate(2020, 12, 31),
          ),
          includeOpenSquawks = true,
        ),
        thingId = thing,
      )

      assertThat(bundle.currentReadings).containsExactly(
        CurrentReading(
          meterKey = MeterKeys.ENGINE_HOURS,
          value = 590.5,
          asOf = LocalDate(2025, 3, 1),
          isManual = true,
          componentId = "eng-1",
        ),
        CurrentReading(
          meterKey = MeterKeys.ENGINE_HOURS,
          value = 560.0,
          asOf = LocalDate(2025, 2, 1),
          isManual = false,
          componentId = "eng-2",
        ),
        CurrentReading(
          meterKey = MeterKeys.PROP_HOURS,
          value = 200.0,
          asOf = LocalDate(2020, 6, 10),
          isManual = false,
          componentId = "prop-1",
        ),
      )
    }

  @Test
  fun collect_customRange_retainsOverdueAndDueSoonTasksWithFullHistoryLastComplied() = runTest {
    val taskOverdue = MaintenanceTask(id = "task-overdue", title = "Overdue check")
    val taskDueSoon = MaintenanceTask(id = "task-due-soon", title = "Due soon check")
    val taskNormalOut = MaintenanceTask(id = "task-normal-out", title = "Normal out of range")
    val taskInRange = MaintenanceTask(id = "task-in-range", title = "In range check")

    val olderOverdueLog = MaintenanceLog(
      id = "log-overdue-old",
      work_description = "Old compliance",
      timestamp = jan2020,
      inspection_ids = listOf(taskOverdue.id),
    )
    val inRangeLog = MaintenanceLog(
      id = "log-in-range",
      work_description = "Current compliance",
      timestamp = jan2025,
      inspection_ids = listOf(taskInRange.id),
    )
    val fleetManager = mockk<FleetManager> {
      every { loadThing(thing) } returns flowOf(Thing(id = thingId))
    }
    val logsManager = mockk<MaintenanceLogManager> {
      every { observeLogs(thing) } returns flowOf(listOf(olderOverdueLog, inRangeLog))
      every { observeManualReadings(thing) } returns flowOf(emptyList())
    }
    val tasksManager = mockk<TaskDataManager> {
      every { observeTasks(thing) } returns flowOf(
        listOf(taskOverdue, taskDueSoon, taskNormalOut, taskInRange)
      )
    }
    val squawkManager = mockk<SquawkManager> {
      every { observeSquawks(thing) } returns flowOf(emptyList())
    }
    val taskDueManager = mockk<TaskDueManager> {
      every { computeNextDue(taskOverdue, any(), any(), any()) } returns
        DueMetadata(status = DueStatus.OVERDUE)
      every { computeNextDue(taskDueSoon, any(), any(), any()) } returns
        DueMetadata(status = DueStatus.DUE_SOON)
      every { computeNextDue(taskNormalOut, any(), any(), any()) } returns
        DueMetadata(status = DueStatus.NORMAL)
      every { computeNextDue(taskInRange, any(), any(), any()) } returns
        DueMetadata(status = DueStatus.NORMAL)
    }
    val agg = LogbookExportAggregator(
      fleetManager = fleetManager,
      logsManager = logsManager,
      tasksManager = tasksManager,
      taskDueManager = taskDueManager,
      squawkManager = squawkManager,
      technicianManager = mockk(relaxed = true),
      dataLogManager = mockk { every { observe(thing) } returns flowOf(emptyList()) },
      commentManager = mockk<CommentManager> {
        every { observeAllComments(thing) } returns flowOf(emptyList())
      },
      sharingManager = defaultSharingManager(),
      timeZone = TimeZone.UTC,
    )

    val bundle = agg.collect(
      request = ExportRequest(
        thingIds = listOf(thing),
        dateRange = ExportDateRange.Custom(LocalDate(2025, 1, 1), LocalDate(2025, 12, 31)),
        includeOpenSquawks = true,
      ),
      thingId = thing,
    )

    assertThat(bundle.tasks.map { it.id }).containsExactly(
      taskOverdue.id,
      taskDueSoon.id,
      taskInRange.id,
    ).inOrder()
    assertThat(bundle.dueByTaskId.keys).containsExactly(
      taskOverdue.id,
      taskDueSoon.id,
      taskInRange.id,
    )
    // Last Complied comes from full log history (2020) so it stays consistent with Next Due & Status.
    assertThat(bundle.lastCompliedByTaskId[taskOverdue.id]?.id).isEqualTo(olderOverdueLog.id)
    assertThat(bundle.lastCompliedByTaskId[taskInRange.id]?.id).isEqualTo(inRangeLog.id)
  }

  @Test
  fun collect_customRange_includesCrossWindowSquawksAndPopulatesAllLogsById() = runTest {
    val preLog = MaintenanceLog(
      id = "log-2024",
      work_description = "Pre-window fix",
      timestamp = WireInstant.parse("2024-08-10T00:00:00Z"),
    )
    val inLog = MaintenanceLog(
      id = "log-2025",
      work_description = "In-window brake fix",
      timestamp = WireInstant.parse("2025-05-10T00:00:00Z"),
    )
    val postLog = MaintenanceLog(
      id = "log-2026",
      work_description = "Post-window cooler fix",
      timestamp = WireInstant.parse("2026-02-15T00:00:00Z"),
    )

    val sqPreFixedIn = Squawk(
      id = "sq-pre-fixed-in",
      title = "Pre-window fixed in range",
      created_at = WireInstant.parse("2024-11-12T00:00:00Z"),
      addressed_by_log_id = inLog.id,
    )
    val sqPreDismissedIn = Squawk(
      id = "sq-pre-dismissed-in",
      title = "Pre-window dismissed in range",
      created_at = WireInstant.parse("2024-10-05T00:00:00Z"),
      dismiss_reason = SquawkDismissReason.SQUAWK_DISMISS_REASON_NOT_REPRODUCIBLE,
      dismissed_at = WireInstant.parse("2025-06-18T00:00:00Z"),
    )
    val sqInFixedPost = Squawk(
      id = "sq-in-fixed-post",
      title = "In-window fixed after range",
      created_at = WireInstant.parse("2025-09-20T00:00:00Z"),
      addressed_by_log_id = postLog.id,
    )
    val sqInOpen = Squawk(
      id = "sq-in-open",
      title = "In-window open",
      created_at = WireInstant.parse("2025-11-04T00:00:00Z"),
    )
    val sqPreOpen = Squawk(
      id = "sq-pre-open",
      title = "Pre-window open",
      created_at = WireInstant.parse("2024-09-01T00:00:00Z"),
    )
    val sqPreFixedPre = Squawk(
      id = "sq-pre-fixed-pre",
      title = "Pre-window fixed pre-range",
      created_at = WireInstant.parse("2024-07-01T00:00:00Z"),
      addressed_by_log_id = preLog.id,
    )
    val sqPreDismissedPre = Squawk(
      id = "sq-pre-dismissed-pre",
      title = "Pre-window dismissed pre-range",
      created_at = WireInstant.parse("2024-07-15T00:00:00Z"),
      dismiss_reason = SquawkDismissReason.SQUAWK_DISMISS_REASON_OBSOLETE,
      dismissed_at = WireInstant.parse("2024-09-01T00:00:00Z"),
    )

    val allLogs = listOf(preLog, inLog, postLog)
    val allSquawks = listOf(
      sqPreFixedIn,
      sqPreDismissedIn,
      sqInFixedPost,
      sqInOpen,
      sqPreOpen,
      sqPreFixedPre,
      sqPreDismissedPre,
    )
    val range2025 = ExportDateRange.Custom(
      LocalDate(2025, 1, 1),
      LocalDate(2025, 12, 31),
    )

    val withOpenBundle = aggregator(logs = allLogs, squawks = allSquawks).collect(
      request = ExportRequest(
        thingIds = listOf(thing),
        dateRange = range2025,
        includeOpenSquawks = true,
      ),
      thingId = thing,
    )

    assertThat(withOpenBundle.logs.map { it.id }).containsExactly(inLog.id)
    assertThat(withOpenBundle.logsById.keys).containsExactly(preLog.id, inLog.id, postLog.id)
    assertThat(withOpenBundle.squawks.map { it.id }).containsExactly(
      sqPreDismissedIn.id,
      sqPreFixedIn.id,
      sqInFixedPost.id,
      sqInOpen.id,
    ).inOrder()

    val closedOnlyBundle = aggregator(logs = allLogs, squawks = allSquawks).collect(
      request = ExportRequest(
        thingIds = listOf(thing),
        dateRange = range2025,
        includeOpenSquawks = false,
      ),
      thingId = thing,
    )
    assertThat(closedOnlyBundle.squawks.map { it.id }).containsExactly(
      sqPreDismissedIn.id,
      sqPreFixedIn.id,
      sqInFixedPost.id,
    ).inOrder()
  }

  @Test
  fun collect_populatesSelfTechnicianIdAndExporterUid() = runTest {
    val agg = LogbookExportAggregator(
      fleetManager = mockk<FleetManager> {
        every { loadThing(thing) } returns flowOf(Thing(id = thingId))
      },
      logsManager = mockk<MaintenanceLogManager> {
        every { observeLogs(thing) } returns flowOf(emptyList())
        every { observeManualReadings(thing) } returns flowOf(emptyList())
      },
      tasksManager = mockk<TaskDataManager> {
        every { observeTasks(thing) } returns flowOf(emptyList())
      },
      taskDueManager = mockk<TaskDueManager>(relaxed = true),
      squawkManager = mockk<SquawkManager> {
        every { observeSquawks(thing) } returns flowOf(emptyList())
      },
      technicianManager = mockk<TechnicianManager>(relaxed = true) {
        every { observeSelfId() } returns flowOf(TechnicianId("tech-self"))
      },
      dataLogManager = mockk<DataLogManager> {
        every { observe(thing) } returns flowOf(emptyList())
      },
      commentManager = mockk<CommentManager> {
        every { observeAllComments(thing) } returns flowOf(emptyList())
      },
      sharingManager = defaultSharingManager(),
      timeZone = TimeZone.UTC,
      currentUserUid = { "uid-owner" },
    )

    val bundle = agg.collect(
      request = ExportRequest(
        thingIds = listOf(thing),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
      ),
      thingId = thing,
    )

    assertThat(bundle.selfTechnicianId).isEqualTo("tech-self")
    assertThat(bundle.exporterUid).isEqualTo("uid-owner")
  }

  @Test
  fun collect_customRange_includesFullThreadsForExportedParentsAndOmitsDeletedComments() =
    runTest {
      val log2025 = MaintenanceLog(
        id = "log-2025",
        work_description = "2025 check",
        timestamp = WireInstant.parse("2025-04-15T00:00:00Z"),
        inspection_ids = listOf(taskNew.id),
      )
      val sqExportedClosed = Squawk(
        id = "sq-closed",
        title = "Brakes",
        created_at = WireInstant.parse("2025-03-10T00:00:00Z"),
        addressed_by_log_id = log2025.id,
      )
      val sqExportedOpen = Squawk(
        id = "sq-open",
        title = "Door seal",
        created_at = WireInstant.parse("2025-07-01T00:00:00Z"),
      )

      val cTaskPre = Comment(
        id = "c-task-pre",
        parent_id = taskNew.id,
        parent_type = CommentParentType.COMMENT_PARENT_TYPE_MAINTENANCE_TASK,
        text = "Pre-window planning note",
        author_name = "Alice",
        created_at = WireInstant.parse("2024-11-01T00:00:00Z"),
      )
      val cTaskPost = Comment(
        id = "c-task-post",
        parent_id = taskNew.id,
        parent_type = CommentParentType.COMMENT_PARENT_TYPE_MAINTENANCE_TASK,
        text = "Post-window follow-up",
        author_name = "Bob",
        created_at = WireInstant.parse("2026-01-10T00:00:00Z"),
      )
      val cSquawkClosed = Comment(
        id = "c-sq-closed",
        parent_id = sqExportedClosed.id,
        parent_type = CommentParentType.COMMENT_PARENT_TYPE_SQUAWK,
        text = "Replaced linings",
        author_name = "Alice",
        created_at = WireInstant.parse("2025-04-16T00:00:00Z"),
      )
      val cSquawkDeleted = Comment(
        id = "c-sq-deleted",
        parent_id = sqExportedClosed.id,
        parent_type = CommentParentType.COMMENT_PARENT_TYPE_SQUAWK,
        text = "",
        author_name = "Bob",
        created_at = WireInstant.parse("2025-04-17T00:00:00Z"),
        deleted_at = WireInstant.parse("2025-04-18T00:00:00Z"),
      )
      val cSquawkOpen = Comment(
        id = "c-sq-open",
        parent_id = sqExportedOpen.id,
        parent_type = CommentParentType.COMMENT_PARENT_TYPE_SQUAWK,
        text = "Ordered weatherstripping",
        author_name = "Bob",
        created_at = WireInstant.parse("2025-07-05T00:00:00Z"),
      )
      val cExcludedTask = Comment(
        id = "c-task-old",
        parent_id = taskOld.id,
        parent_type = CommentParentType.COMMENT_PARENT_TYPE_MAINTENANCE_TASK,
        text = "Old task comment",
        author_name = "Alice",
        created_at = WireInstant.parse("2020-02-01T00:00:00Z"),
      )

      val agg = aggregator(
        logs = listOf(log2025),
        squawks = listOf(sqExportedClosed, sqExportedOpen),
        comments = listOf(
          cSquawkPostFix(cTaskPost),
          cTaskPre,
          cSquawkClosed,
          cSquawkDeleted,
          cSquawkOpen,
          cExcludedTask,
        ),
      )

      val range2025 = ExportDateRange.Custom(LocalDate(2025, 1, 1), LocalDate(2025, 12, 31))
      val withOpen = agg.collect(
        request = ExportRequest(
          thingIds = listOf(thing),
          dateRange = range2025,
          includeOpenSquawks = true,
        ),
        thingId = thing,
      )
      assertThat(withOpen.comments.map { it.id })
        .containsExactly("c-task-pre", "c-sq-closed", "c-sq-open", "c-task-post")
        .inOrder()

      val closedOnly = agg.collect(
        request = ExportRequest(
          thingIds = listOf(thing),
          dateRange = range2025,
          includeOpenSquawks = false,
        ),
        thingId = thing,
      )
      assertThat(closedOnly.comments.map { it.id })
        .containsExactly("c-task-pre", "c-sq-closed", "c-task-post")
        .inOrder()
    }

  private fun cSquawkPostFix(comment: Comment): Comment = comment

  @Test
  fun collect_customRange_filtersDataLogsByStartAndKeepsFullDurationsMap() = runTest {
    val preDataLog = DataLog(
      id = DataLogId("dl-pre"),
      format = DataLogFormat.DATA_LOG_FORMAT_GARMIN_G3X,
      start = WireInstant.parse("2024-11-10T10:00:00Z"),
      duration_seconds = 1800,
    )
    val inLate = DataLog(
      id = DataLogId("dl-late"),
      format = DataLogFormat.DATA_LOG_FORMAT_GARMIN_G3X,
      start = WireInstant.parse("2025-09-12T14:00:00Z"),
      duration_seconds = 3600,
    )
    val inEarly = DataLog(
      id = DataLogId("dl-early"),
      format = DataLogFormat.DATA_LOG_FORMAT_DYNON_SKYVIEW,
      start = WireInstant.parse("2025-03-04T09:15:00Z"),
      duration_seconds = 2400,
    )
    val agg = aggregator(dataLogs = listOf(inLate, preDataLog, inEarly))

    val bundle = agg.collect(
      request = ExportRequest(
        thingIds = listOf(thing),
        dateRange = ExportDateRange.Custom(LocalDate(2025, 1, 1), LocalDate(2025, 12, 31)),
        includeOpenSquawks = true,
      ),
      thingId = thing,
    )

    assertThat(bundle.dataLogs.map { it.dataLogId.value })
      .containsExactly("dl-early", "dl-late")
      .inOrder()
    assertThat(bundle.dataLogDurationsById).containsExactly(
      "dl-pre", 1800,
      "dl-late", 3600,
      "dl-early", 2400,
    )
  }

  @Test
  fun collect_sharedOwner_collectsHostScopedDataAndSortedCollaborators() = runTest {
    val agg = aggregator(
      myRole = ShareRole.OWNER,
      shareStateFlow = flowOf(
        ThingShareState(
          members = listOf(
            ShareMember(
              uid = "uid-tech-z",
              displayName = "Zack Tech",
              role = ShareRole.TECHNICIAN,
              isHost = false,
            ),
            ShareMember(
              uid = "uid-co-b",
              displayName = "Alex Partner",
              role = ShareRole.OWNER,
              isHost = false,
            ),
            ShareMember(
              uid = "uid-blank",
              displayName = "   ",
              role = ShareRole.TECHNICIAN,
              isHost = false,
            ),
            ShareMember(
              uid = "uid-host",
              displayName = "Jane Pilot",
              role = ShareRole.OWNER,
              isHost = true,
            ),
          )
        )
      ),
    )

    val bundle = agg.collect(
      request = ExportRequest(
        thingIds = listOf(thing),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
      ),
      thingId = thing,
    )

    assertThat(bundle.thing.id).isEqualTo(thingId)
    assertThat(bundle.logs.map { it.id }).containsExactly("log-2020", "log-2025").inOrder()
    assertThat(bundle.collaborators).containsExactly(
      ExportCollaborator(displayName = "Jane Pilot", role = ShareRole.OWNER, isHost = true),
      ExportCollaborator(displayName = "Alex Partner", role = ShareRole.OWNER, isHost = false),
      ExportCollaborator(displayName = "Unnamed", role = ShareRole.TECHNICIAN, isHost = false),
      ExportCollaborator(displayName = "Zack Tech", role = ShareRole.TECHNICIAN, isHost = false),
    ).inOrder()
  }

  @Test
  fun collect_unsharedSoleOwner_omitsCollaborators() = runTest {
    val agg = aggregator(
      myRole = ShareRole.OWNER,
      shareStateFlow = flowOf(
        ThingShareState(
          members = listOf(
            ShareMember(
              uid = "uid-host",
              displayName = "Solo Owner",
              role = ShareRole.OWNER,
              isHost = true,
              isSelf = true,
            )
          )
        )
      ),
    )

    val bundle = agg.collect(
      request = ExportRequest(
        thingIds = listOf(thing),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
      ),
      thingId = thing,
    )

    assertThat(bundle.collaborators).isEmpty()
  }

  @Test
  fun collect_offlineShareStateTimeout_gracefullyOmitsCollaborators() = runTest {
    val agg = aggregator(
      myRole = ShareRole.OWNER,
      shareStateFlow = flow { awaitCancellation() },
      shareRosterTimeoutMs = 50L,
    )

    val bundle = agg.collect(
      request = ExportRequest(
        thingIds = listOf(thing),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
      ),
      thingId = thing,
    )

    assertThat(bundle.thing.id).isEqualTo(thingId)
    assertThat(bundle.collaborators).isEmpty()
  }

  @Test
  fun collect_shareStateErrorOrAccessDenied_gracefullyOmitsCollaborators() = runTest {
    val throwingAgg = aggregator(
      myRole = ShareRole.OWNER,
      shareStateFlow = flow { throw IllegalStateException("offline") },
    )
    val deniedAgg = aggregator(
      myRole = ShareRole.OWNER,
      shareStateFlow = flowOf(ThingShareState(accessDenied = true)),
    )
    val request = ExportRequest(
      thingIds = listOf(thing),
      dateRange = ExportDateRange.AllTime,
      includeOpenSquawks = true,
    )

    assertThat(throwingAgg.collect(request, thing).collaborators).isEmpty()
    assertThat(deniedAgg.collect(request, thing).collaborators).isEmpty()
  }

  @Test
  fun collect_technicianRole_throwsIllegalState() = runTest {
    val agg = aggregator(myRole = ShareRole.TECHNICIAN)
    val error = runCatching {
      agg.collect(
        request = ExportRequest(
          thingIds = listOf(thing),
          dateRange = ExportDateRange.AllTime,
          includeOpenSquawks = true,
        ),
        thingId = thing,
      )
    }.exceptionOrNull()

    assertThat(error).isInstanceOf(IllegalStateException::class.java)
  }
}
