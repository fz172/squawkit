package dev.fanfly.wingslog.feature.export.datamanager.impl

import dev.fanfly.wingslog.core.datetime.toLocalDate
import dev.fanfly.wingslog.core.model.id.value
import dev.fanfly.wingslog.core.template.currentReadingStates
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
import dev.fanfly.wingslog.feature.squawk.datamanager.SquawkManager
import dev.fanfly.wingslog.feature.tasks.datamanager.TaskDataManager
import dev.fanfly.wingslog.feature.tasks.datamanager.TaskDueManager
import dev.fanfly.wingslog.feature.tasks.model.DueStatus
import dev.fanfly.wingslog.feature.technician.datamanager.TechnicianManager
import dev.fanfly.wingslog.id.TechnicianId
import dev.fanfly.wingslog.id.ThingId
import dev.fanfly.wingslog.thing.CommentParentType
import dev.fanfly.wingslog.thing.MaintenanceLog
import dev.fanfly.wingslog.thing.Squawk
import dev.fanfly.wingslog.thing.SquawkDismissReason
import dev.fanfly.wingslog.thing.Technician
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import com.squareup.wire.Instant as WireInstant

/**
 * Builds a consistent, in-memory export snapshot for one thing.
 */
class LogbookExportAggregator(
  private val fleetManager: FleetManager,
  private val logsManager: MaintenanceLogManager,
  private val tasksManager: TaskDataManager,
  private val taskDueManager: TaskDueManager,
  private val squawkManager: SquawkManager,
  private val technicianManager: TechnicianManager,
  private val dataLogManager: DataLogManager,
  private val commentManager: CommentManager,
  private val sharingManager: SharingManager,
  private val clock: Clock = Clock.System,
  private val timeZone: TimeZone = TimeZone.currentSystemDefault(),
  private val currentUserUid: () -> String? = { null },
  private val shareRosterTimeoutMs: Long = SHARE_ROSTER_TIMEOUT_MS,
) {
  /**
   * Collects thing, logs, tasks, squawks, and technician data for [thingId].
   *
   * The returned bundle is date-filtered for timestamped records and sorted oldest first for
   * paper-logbook order.
   */
  suspend fun collect(
    request: ExportRequest,
    thingId: ThingId
  ): ThingBundle = coroutineScope {
    val myRole = sharingManager.observeMyRole(thingId)
      .firstOrNull()
    check(myRole != ShareRole.TECHNICIAN) {
      "Only owners can export thing ${thingId.value}"
    }

    val thingDeferred = async {
      fleetManager.loadThing(thingId)
        .first()
    }
    val logsDeferred = async {
      logsManager.observeLogs(thingId)
        .first()
    }
    val tasksDeferred = async {
      tasksManager.observeTasks(thingId)
        .first()
    }
    val squawksDeferred = async {
      squawkManager.observeSquawks(thingId)
        .first()
    }
    // The exported next-due is measured against the readings the dashboard shows (#1368).
    val manualReadingsDeferred = async {
      logsManager.observeManualReadings(thingId)
        .first()
    }
    val dataLogsDeferred = async {
      dataLogManager.observe(thingId)
        .first()
    }
    val selfTechnicianIdDeferred = async {
      technicianManager.observeSelfId()
        .firstOrNull()
        ?.value
    }
    val commentsDeferred = async {
      commentManager.observeAllComments(thingId)
        .first()
    }
    val collaboratorsDeferred = async { collectCollaborators(thingId) }

    val thing = requireNotNull(thingDeferred.await())
    val allLogs = logsDeferred.await()
    val manualReadings = manualReadingsDeferred.await()
    val allTasks = tasksDeferred.await()
    val allSquawks = squawksDeferred.await()
    val allLogsById = allLogs.associateBy { it.id }

    val logsInRange = allLogs
      .filter { log -> request.dateRange.includes(log.timestamp) }
      .sortedBy { it.timestamp?.getEpochSecond() ?: Long.MIN_VALUE }
    val squawksInRange = allSquawks
      .filter { squawk ->
        request.dateRange.includes(squawk.created_at) ||
          when {
            squawk.addressed_by_log_id.isNotBlank() ->
              request.dateRange.includes(allLogsById[squawk.addressed_by_log_id]?.timestamp)

            squawk.dismiss_reason != SquawkDismissReason.SQUAWK_DISMISS_REASON_UNKNOWN ->
              request.dateRange.includes(squawk.dismissed_at)

            else -> false
          }
      }
      .let { squawks ->
        if (request.includeOpenSquawks) squawks else squawks.filter { it.isClosed() }
      }
      .sortedBy { it.created_at?.getEpochSecond() ?: Long.MIN_VALUE }
    // Next-due and status are forward-looking facts, so they are computed across full history;
    // non-AllTime exports keep tasks worked in range plus currently Overdue / Due Soon tasks so
    // urgent active work is never silently dropped (#1475).
    val allDueByTaskId = allTasks.associate { task ->
      task.id to taskDueManager.computeNextDue(
        task,
        allLogs,
        allTasks,
        manualReadings
      )
    }
    val tasksInRange = if (request.dateRange is ExportDateRange.AllTime) {
      allTasks
    } else {
      val workedOnTaskIds = logsInRange.flatMap { it.inspection_ids }
        .toSet()
      allTasks.filter { task ->
        task.id in workedOnTaskIds ||
          allDueByTaskId[task.id]?.status == DueStatus.OVERDUE ||
          allDueByTaskId[task.id]?.status == DueStatus.DUE_SOON
      }
    }
    val techniciansById = resolveTechnicians(logsInRange)
    val dueByTaskId = tasksInRange.associate { task ->
      task.id to allDueByTaskId.getValue(task.id)
    }
    val lastCompliedByTaskId = tasksInRange.associate { task ->
      task.id to allLogs
        .filter { log -> task.id in log.inspection_ids }
        .maxByOrNull { log ->
          log.timestamp?.getEpochSecond() ?: Long.MIN_VALUE
        }
    }
      .filterValues { it != null }
      .mapValues { (_, log) -> log!! }

    val attributedAllLogs = attributeLogsToComponents(thing, allLogs)
    val currentReadings =
      currentReadingStates(attributedAllLogs, manualReadings, timeZone)
    val exportedTaskIds = tasksInRange.map { it.id }
      .toSet()
    val exportedSquawkIds = squawksInRange.map { it.id }
      .toSet()
    val commentsForExportedParents = commentsDeferred.await()
      .filter { comment ->
        comment.deleted_at == null && when (comment.parent_type) {
          CommentParentType.COMMENT_PARENT_TYPE_MAINTENANCE_TASK ->
            comment.parent_id in exportedTaskIds

          CommentParentType.COMMENT_PARENT_TYPE_SQUAWK ->
            comment.parent_id in exportedSquawkIds

          CommentParentType.COMMENT_PARENT_TYPE_UNKNOWN -> false
        }
      }
      .sortedBy { it.created_at?.getEpochSecond() ?: Long.MIN_VALUE }

    val allDataLogs = dataLogsDeferred.await()
    val dataLogsInRange = allDataLogs
      .filter { dataLog -> request.dateRange.includes(dataLog.start) }
      .sortedBy { it.start?.getEpochSecond() ?: Long.MIN_VALUE }

    ThingBundle(
      thing = thing,
      logs = logsInRange,
      tasks = tasksInRange,
      dueByTaskId = dueByTaskId,
      lastCompliedByTaskId = lastCompliedByTaskId,
      squawks = squawksInRange,
      // Full map so log rows can still resolve inspection titles, references, and linked schedules
      // for tasks that fall outside the displayed list.
      tasksById = allTasks.associateBy { it.id },
      squawksById = allSquawks.associateBy { it.id },
      techniciansById = techniciansById,
      dataLogDurationsById = allDataLogs
        .associate { it.dataLogId.value to it.duration_seconds },
      manualReadings = manualReadings,
      currentReadings = currentReadings,
      logsById = allLogsById,
      selfTechnicianId = selfTechnicianIdDeferred.await(),
      exporterUid = currentUserUid()?.takeIf { it.isNotBlank() },
      comments = commentsForExportedParents,
      dataLogs = dataLogsInRange,
      collaborators = collaboratorsDeferred.await(),
    )
  }

  private suspend fun collectCollaborators(thingId: ThingId): List<ExportCollaborator> {
    val state = try {
      withTimeoutOrNull(shareRosterTimeoutMs) {
        sharingManager.observeShareState(thingId)
          .first()
      }
    } catch (e: CancellationException) {
      throw e
    } catch (_: Throwable) {
      null
    }
    if (state == null || state.accessDenied || state.members.size <= 1) {
      return emptyList()
    }
    return state.members
      .sortedWith(
        compareByDescending<ShareMember> { it.isHost }
          .thenBy { if (it.role == ShareRole.OWNER) 0 else 1 }
          .thenBy { it.displayName.lowercase() }
      )
      .map { member ->
        ExportCollaborator(
          displayName = member.displayName.trim()
            .ifBlank { "Unnamed" },
          role = member.role,
          isHost = member.isHost,
        )
      }
  }

  private fun ExportDateRange.includes(timestamp: WireInstant?): Boolean {
    if (this is ExportDateRange.AllTime) return true
    val date = timestamp?.toLocalDate(timeZone) ?: return false
    return date in bounds()
  }

  private fun ExportDateRange.bounds(): ClosedRange<LocalDate> {
    val today = clock.now()
      .toLocalDateTime(timeZone).date
    return when (this) {
      ExportDateRange.AllTime -> LocalDate(1, 1, 1)..LocalDate(9999, 12, 31)
      is ExportDateRange.LastNMonths -> today.minus(DatePeriod(months = months))..today
      is ExportDateRange.Custom -> start..endInclusive
    }
  }

  private suspend fun resolveTechnicians(logs: List<MaintenanceLog>): Map<String, Technician> {
    val embedded = logs.mapNotNull { log ->
      log.technician
        ?.takeIf { technician -> technician.id.isNotBlank() && technician.name.isNotBlank() }
        ?.let { technician -> technician.id to technician }
    }
      .toMap()
    val missingIds: Set<TechnicianId> = logs.mapNotNull { log ->
      log.technician_id.takeIf { id -> id.isNotBlank() && id !in embedded }
        ?.let(::TechnicianId)
    }
      .toSet()
    val resolved = missingIds.mapNotNull { id ->
      technicianManager.loadTechnician(id)
        .first()
        ?.let { technician -> id.value to technician }
    }
      .toMap()
    return embedded + resolved
  }

  private fun Squawk.isClosed(): Boolean =
    addressed_by_log_id.isNotBlank() ||
      dismiss_reason != SquawkDismissReason.SQUAWK_DISMISS_REASON_UNKNOWN

  private companion object {
    private const val SHARE_ROSTER_TIMEOUT_MS = 2_000L
  }
}
