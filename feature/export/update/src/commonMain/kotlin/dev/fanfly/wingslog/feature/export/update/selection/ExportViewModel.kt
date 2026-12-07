package dev.fanfly.wingslog.feature.export.update.selection

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.fanfly.wingslog.core.analytics.AnalyticsManager
import dev.fanfly.wingslog.core.analytics.ExportCompleted
import dev.fanfly.wingslog.core.analytics.log
import dev.fanfly.wingslog.core.model.id.value
import dev.fanfly.wingslog.core.model.sharing.ShareRole
import dev.fanfly.wingslog.core.template.CurrentThingTemplate
import dev.fanfly.wingslog.core.template.TemplateRegistry
import dev.fanfly.wingslog.core.template.displayLabel
import dev.fanfly.wingslog.core.template.displaySubtitle
import dev.fanfly.wingslog.datalog.DataLog
import dev.fanfly.wingslog.feature.attachment.model.isFile
import dev.fanfly.wingslog.feature.datalog.datamanager.DataLogManager
import dev.fanfly.wingslog.feature.export.datamanager.ExportDateRange
import dev.fanfly.wingslog.feature.export.datamanager.ExportDeliveryEmailSource
import dev.fanfly.wingslog.feature.export.datamanager.ExportDeliveryInfo
import dev.fanfly.wingslog.feature.export.datamanager.ExportDeliveryOutcome
import dev.fanfly.wingslog.feature.export.datamanager.ExportFormat
import dev.fanfly.wingslog.feature.export.datamanager.ExportManager
import dev.fanfly.wingslog.feature.export.datamanager.ExportProgress
import dev.fanfly.wingslog.feature.export.datamanager.ExportRequest
import dev.fanfly.wingslog.feature.fleet.datamanager.FleetManager
import dev.fanfly.wingslog.feature.logs.datamanager.MaintenanceLogManager
import dev.fanfly.wingslog.feature.squawk.datamanager.SquawkManager
import dev.fanfly.wingslog.feature.subscription.datamanager.SubscriptionManager
import dev.fanfly.wingslog.feature.tasks.datamanager.TaskDataManager
import dev.fanfly.wingslog.id.ExportId
import dev.fanfly.wingslog.id.ThingId
import dev.fanfly.wingslog.thing.Attachment
import dev.fanfly.wingslog.thing.Thing
import dev.gitlive.firebase.auth.FirebaseAuth
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock

/**
 * Coordinates export selection state and progress for the export destination.
 */
class ExportViewModel(
  private val exportManager: ExportManager,
  private val fleetManager: FleetManager,
  private val logsManager: MaintenanceLogManager,
  private val taskDataManager: TaskDataManager,
  private val squawkManager: SquawkManager,
  private val dataLogManager: DataLogManager,
  private val subscriptionManager: SubscriptionManager,
  private val auth: FirebaseAuth,
  private val currentThingTemplate: CurrentThingTemplate,
  private val templateRegistry: TemplateRegistry,
  private val analytics: AnalyticsManager,
  clock: Clock = Clock.System,
  timeZone: TimeZone = TimeZone.currentSystemDefault(),
) : ViewModel() {

  private val today = clock.now()
    .toLocalDateTime(timeZone).date
  private val defaultConfiguring = ExportUiState.Configuring(
    customStart = today.minus(DatePeriod(months = 12)),
    customEnd = today,
  )

  private val _state = MutableStateFlow<ExportUiState>(defaultConfiguring)
  val state: StateFlow<ExportUiState> = _state.asStateFlow()

  // One-shot outcome of an explicit "Send to my email" tap, for the UI to surface as a snackbar.
  private val _deliveryEvents = Channel<ExportDeliveryOutcome>()
  val deliveryEvents = _deliveryEvents.receiveAsFlow()

  private var lastConfiguring: ExportUiState.Configuring = defaultConfiguring
  private var exportJob: Job? = null
  private var hasInitializedSelection = false
  private var latestDeliveryInfo: ExportDeliveryInfo? = null

  init {
    observeThing()
    observeDeliveryInfo()
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  private fun observeThing() {
    viewModelScope.launch {
      fleetManager.observeFleetDashboard()
        .flatMapLatest { entries ->
          // Own Things and owner/co-owner shared Things are exportable; technician-role shared
          // Things stay visible as ineligible so technicians know who can export (#1480).
          if (entries.isEmpty()) {
            flowOf(emptyList())
          } else {
            combine(
              entries.map { entry ->
                val thing = entry.thing
                val thingId = ThingId(thing.id)
                val canExport = !entry.shared || entry.role == ShareRole.SHARE_ROLE_OWNER
                combine(
                  logsManager.observeLogs(thingId),
                  taskDataManager.observeTasks(thingId),
                  squawkManager.observeSquawks(thingId),
                  dataLogManager.observe(thingId),
                ) { logs, tasks, squawks, dataLogs ->
                  val attachmentSizeBytes =
                    logs.sumOf { it.attachments.exportedBytes() } +
                      tasks.sumOf { it.attachments.exportedBytes() } +
                      squawks.sumOf { it.attachments.exportedBytes() }
                  val rawDataLogSizeBytes = dataLogs.rawExportBytes()
                  thing.toSelectionRow(
                    logCount = logs.size,
                    attachmentSizeBytes = attachmentSizeBytes,
                    dataLogCount = dataLogs.size,
                    rawDataLogSizeBytes = rawDataLogSizeBytes,
                    isShared = entry.shared,
                    canExport = canExport,
                  )
                }
              }
            ) { rows -> rows.toList() }
          }
        }
        .collect { rows ->
          _state.update { current ->
            val currentConfig =
              current as? ExportUiState.Configuring ?: lastConfiguring
            val exportableIds = rows.filter { it.canExport }
              .map { it.thingId }
              .toSet()
            val selectedIds = if (!hasInitializedSelection) {
              hasInitializedSelection = true
              exportableIds
            } else {
              currentConfig.selectedThingIds.intersect(exportableIds)
            }
            currentConfig.copy(
              things = rows,
              selectedThingIds = selectedIds,
              isLoadingThings = false,
            )
              .recomputeEstimates()
          }
            .also {
              (_state.value as? ExportUiState.Configuring)?.let {
                lastConfiguring = it
              }
            }
        }
    }
  }

  private fun observeDeliveryInfo() {
    viewModelScope.launch {
      combine(
        auth.authStateChanged,
        subscriptionManager.canEmailExports(),
      ) { user, canEmail -> user to canEmail }
        .collect { (user, emailDeliveryEnabled) ->
          val signedIn = user != null && !user.isAnonymous
          val authEmail = user?.email.orEmpty()
            .trim()
          // A signed-in user with an email is who email delivery is for; guests and email-less
          // accounts are local-only regardless of the gate.
          val eligibleForEmail = signedIn && authEmail.isNotBlank()
          val info = if (emailDeliveryEnabled && eligibleForEmail) {
            ExportDeliveryInfo(
              authEmail,
              ExportDeliveryEmailSource.AUTH_FALLBACK
            )
          } else {
            null
          }
          // When the Pro gate is off but the user would otherwise get email delivery, surface the
          // option shown-locked (a promo) instead of hiding it. Local export is unaffected.
          val locked = eligibleForEmail && !emailDeliveryEnabled
          latestDeliveryInfo = info
          val current =
            _state.value as? ExportUiState.Configuring ?: return@collect
          val next = current.copy(
            resolvedDeliveryInfo = info,
            emailDeliveryLocked = locked,
          )
          lastConfiguring = next
          _state.value = next
        }
    }
  }

  fun onToggleThing(id: ThingId) = reduceConfiguring { current ->
    if (current.things.none { it.thingId == id && it.canExport }) {
      return@reduceConfiguring current
    }
    val selected = if (id in current.selectedThingIds) {
      current.selectedThingIds - id
    } else {
      current.selectedThingIds + id
    }
    current.copy(selectedThingIds = selected)
      .recomputeEstimates()
  }

  fun onSelectAll() = reduceConfiguring { current ->
    current.copy(
      selectedThingIds = current.things.filter { it.canExport }
        .map { it.thingId }
        .toSet()
    )
      .recomputeEstimates()
  }

  fun onClearAll() = reduceConfiguring { current ->
    current.copy(selectedThingIds = emptySet())
      .recomputeEstimates()
  }

  /**
   * Toggles a report format, keeping at least one selected so the export always produces a document.
   */
  fun onToggleFormat(format: ExportFormat) = reduceConfiguring { current ->
    val next = if (format in current.formats) {
      if (current.formats.size == 1) return@reduceConfiguring current
      current.formats - format
    } else {
      current.formats + format
    }
    current.copy(formats = next)
      .recomputeEstimates()
  }

  fun onToggleIncludeRawDataLogs(include: Boolean) = reduceConfiguring { current ->
    current.copy(includeRawDataLogs = include)
      .recomputeEstimates()
  }

  fun onDateRangeChange(option: DateRangeOption) =
    reduceConfiguring { current ->
      current.copy(dateRange = option)
        .recomputeEstimates()
    }

  /**
   * Updates the inclusive custom range in one state transition.
   */
  fun onCustomRangeChange(start: LocalDate, end: LocalDate) =
    reduceConfiguring { current ->
      val normalizedStart = if (start <= end) start else end
      val normalizedEnd = if (start <= end) end else start
      current.copy(
        dateRange = DateRangeOption.Custom,
        customStart = normalizedStart,
        customEnd = normalizedEnd,
      )
        .recomputeEstimates()
    }

  /**
   * Starts export generation using the current configuration.
   */
  fun onExport() {
    val configuring = _state.value as? ExportUiState.Configuring ?: return
    val exportableSelectedIds = configuring.exportableSelectedIds()
    if (exportableSelectedIds.isEmpty()) return
    lastConfiguring = configuring
    exportJob?.cancel()
    exportJob = viewModelScope.launch {
      val request = configuring.toRequest(exportableSelectedIds)
      exportManager.exportLogs(request)
        .collect { progress ->
          // On the terminal success only: a cancelled or failed export produced no archive, and
          // §13 counts exports that finished.
          if (progress is ExportProgress.Success) {
            analytics.log(
              ExportCompleted(
                templateId = currentThingTemplate.templateId.value,
                format = request.formats.joinToString("+") { it.name.lowercase() },
                thingCount = request.thingIds.size,
              )
            )
          }
          _state.value = progress.toUiState()
        }
    }
  }

  /**
   * Cancels an in-flight export and restores the last editable configuration.
   */
  fun onCancel() {
    exportJob?.cancel()
    exportJob = null
    _state.value = lastConfiguring
  }

  /**
   * Dismisses terminal export state without discarding the previous configuration.
   */
  fun onDone() {
    exportJob = null
    _state.value = lastConfiguring
  }

  /**
   * Explicitly requests delivery of the just-finished export to the user's email. Delivery is
   * never triggered automatically — this is the only path that sends one.
   */
  fun onSendToEmail() {
    val success = _state.value as? ExportUiState.Success ?: return
    if (success.isSendingEmail) return
    _state.value = success.copy(isSendingEmail = true)
    viewModelScope.launch {
      val outcome = exportManager.resendDelivery(success.exportId)
      val current = _state.value as? ExportUiState.Success
      if (current != null && current.exportId == success.exportId) {
        _state.value = current.copy(
          isSendingEmail = false,
          persistedDeliveryState = when (outcome) {
            is ExportDeliveryOutcome.Sent -> "SENT"
            is ExportDeliveryOutcome.Failed -> "FAILED"
            else -> current.persistedDeliveryState
          },
          deliveryFailureMessage = if (outcome is ExportDeliveryOutcome.Failed) {
            outcome.reason
          } else {
            current.deliveryFailureMessage
          },
        )
      }
      _deliveryEvents.send(outcome)
    }
  }

  /**
   * Returns from an error state to the last editable configuration.
   */
  fun onRetry() {
    _state.value = lastConfiguring
  }

  /**
   * Resolves the archive bytes for [exportId] for platforms whose Download action has no durable
   * local file handle (web) and must fetch the bytes on demand.
   */
  suspend fun fetchArchiveBytes(exportId: ExportId): ByteArray? =
    exportManager.downloadArchiveBytes(exportId)

  private fun reduceConfiguring(
    transform: (ExportUiState.Configuring) -> ExportUiState.Configuring,
  ) {
    val current = _state.value as? ExportUiState.Configuring ?: return
    val next = transform(current)
    lastConfiguring = next
    _state.value = next
  }

  private fun ExportUiState.Configuring.exportableSelectedIds(): List<ThingId> =
    things.filter { it.canExport && it.thingId in selectedThingIds }
      .map { it.thingId }

  private fun ExportUiState.Configuring.toRequest(
    thingIds: List<ThingId> = exportableSelectedIds(),
  ) = ExportRequest(
    thingIds = thingIds,
    dateRange = when (dateRange) {
      DateRangeOption.AllTime -> ExportDateRange.AllTime
      DateRangeOption.Last12Months -> ExportDateRange.LastNMonths(12)
      DateRangeOption.Custom -> ExportDateRange.Custom(customStart, customEnd)
    },
    includeOpenSquawks = true,
    formats = formats,
    destinationEmail = latestDeliveryInfo?.destinationEmail,
    destinationEmailSource = latestDeliveryInfo?.source?.name,
    includeRawDataLogs = includeRawDataLogs && selectedDataLogCount > 0,
  )

  private fun ExportProgress.toUiState(): ExportUiState = when (this) {
    is ExportProgress.Running -> ExportUiState.Running(step, percent)
    is ExportProgress.Success -> ExportUiState.Success(
      exportId = exportId,
      fileName = fileName,
      displayLocation = displayLocation,
      displayLocationKind = displayLocationKind,
      filePath = filePath,
      sizeBytes = sizeBytes,
      formats = lastConfiguring.formats,
      selectedTailNumbers = lastConfiguring.things
        .filter { it.thingId in lastConfiguring.selectedThingIds }
        .map { it.label },
      dateRange = lastConfiguring.dateRange,
      customStart = lastConfiguring.customStart,
      customEnd = lastConfiguring.customEnd,
      deliveryInfo = latestDeliveryInfo,
      emailDeliveryLocked = lastConfiguring.emailDeliveryLocked,
      persistedDeliveryState = persistedDeliveryState,
      deliveryFailureMessage = deliveryFailureMessage,
    )

    is ExportProgress.Error -> ExportUiState.Error(message)
  }

  private fun ExportUiState.Configuring.recomputeEstimates(): ExportUiState.Configuring {
    val selectedRows = things.filter { it.canExport && it.thingId in selectedThingIds }
    val logCount = selectedRows.sumOf { it.logCount }
    val attachmentBytes = selectedRows.sumOf { it.attachmentSizeBytes }
    val selectedDataLogCount = selectedRows.sumOf { it.dataLogCount }
    val selectedRawDataLogBytes = selectedRows.sumOf { it.rawDataLogSizeBytes }
    // Per-format contribution; attachments and README ride along regardless of selection.
    val reportBytes = formats.sumOf { format ->
      when (format) {
        ExportFormat.CSV -> 64_000L + (logCount * 600L) + (selectedRows.size * 8_000L)
        ExportFormat.PDF -> 28_000L + (logCount * 380L) + (selectedRows.size * 12_000L)
        ExportFormat.XLSX -> 40_000L + (logCount * 220L) + (selectedRows.size * 10_000L)
      }
    }
    val rawBytesContribution = if (includeRawDataLogs) selectedRawDataLogBytes else 0L
    return copy(
      estimatedLogCount = logCount,
      selectedDataLogCount = selectedDataLogCount,
      selectedRawDataLogSizeBytes = selectedRawDataLogBytes,
      estimatedSizeBytes = if (selectedRows.isEmpty()) 0L
      else reportBytes + attachmentBytes + rawBytesContribution,
    )
  }

  private fun Thing.toSelectionRow(
    logCount: Int,
    attachmentSizeBytes: Long,
    dataLogCount: Int,
    rawDataLogSizeBytes: Long,
    isShared: Boolean,
    canExport: Boolean,
  ): ThingSelectionRow {
    val template = templateRegistry.forThingWithFallback(this)
    return ThingSelectionRow(
      thingId = ThingId(id),
      label = displayLabel(template),
      subtitle = displaySubtitle(template),
      logCount = logCount,
      attachmentSizeBytes = attachmentSizeBytes,
      iconKey = template.icon,
      dataLogCount = dataLogCount,
      rawDataLogSizeBytes = rawDataLogSizeBytes,
      isShared = isShared,
      canExport = canExport,
    )
  }

  // Multi-session SkyView logs from one import share a single `raw_file.id` blob; count once.
  private fun List<DataLog>.rawExportBytes(): Long =
    distinctBy { dataLog ->
      dataLog.raw_file?.id?.takeIf { it.isNotBlank() } ?: dataLog.id?.value.orEmpty()
    }.sumOf { dataLog -> dataLog.raw_size_bytes.coerceAtLeast(0L) }

  private fun List<Attachment>.exportedBytes(): Long = filter { attachment ->
    attachment.type.isFile
  }.sumOf { attachment ->
    attachment.size_bytes.coerceAtLeast(0L)
  }
}
