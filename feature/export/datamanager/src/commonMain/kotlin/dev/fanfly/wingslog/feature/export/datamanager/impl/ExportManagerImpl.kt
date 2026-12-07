package dev.fanfly.wingslog.feature.export.datamanager.impl

import co.touchlab.kermit.Logger
import dev.fanfly.wingslog.core.file.ZipFileWriter
import dev.fanfly.wingslog.core.model.id.generateRandomId
import dev.fanfly.wingslog.core.model.id.value
import dev.fanfly.wingslog.core.template.TemplateRegistry
import dev.fanfly.wingslog.core.template.displayLabel
import dev.fanfly.wingslog.core.template.displaySubtitle
import dev.fanfly.wingslog.export.ExportRecord
import dev.fanfly.wingslog.export.ExportRecordAircraft
import dev.fanfly.wingslog.export.ExportRecordDateRange
import dev.fanfly.wingslog.feature.export.datamanager.ExportDateRange
import dev.fanfly.wingslog.feature.export.datamanager.ExportDeliveryOutcome
import dev.fanfly.wingslog.feature.export.datamanager.ExportFormat
import dev.fanfly.wingslog.feature.export.datamanager.ExportManager
import dev.fanfly.wingslog.feature.export.datamanager.ExportProgress
import dev.fanfly.wingslog.feature.export.datamanager.ExportProgressStep
import dev.fanfly.wingslog.feature.export.datamanager.ExportRequest
import dev.fanfly.wingslog.id.ExportId
import dev.fanfly.wingslog.id.ThingId
import dev.gitlive.firebase.auth.FirebaseAuth
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock

/**
 * On-device export manager that writes selected thing snapshots to a ZIP archive.
 */
class ExportManagerImpl(
  private val aggregator: LogbookExportAggregator,
  private val attachmentExportResolver: AttachmentExportResolver,
  private val dataLogExportResolver: DataLogExportResolver,
  private val archiveBuilder: LogbookExportArchiveBuilder,
  private val templateRegistry: TemplateRegistry,
  private val zipFileWriter: ZipFileWriter,
  private val exportFileStore: ExportFileStore,
  private val remoteRepository: ExportHistoryRemoteRepository,
  private val deliveryBackend: ExportDeliveryBackend,
  private val auth: FirebaseAuth,
  private val clock: Clock = Clock.System,
  private val timeZone: TimeZone = TimeZone.currentSystemDefault(),
) : ExportManager {

  private val log = Logger.withTag("ExportManagerImpl")

  override fun exportLogs(request: ExportRequest): Flow<ExportProgress> = flow {
    if (request.thingIds.isEmpty()) {
      emit(ExportProgress.Error(""))
      return@flow
    }

    emit(
      ExportProgress.Running(
        step = ExportProgressStep.COLLECTING_DATA,
        percent = 8
      )
    )
    val bundles = request.thingIds.mapIndexed { index, thingId ->
      emit(
        ExportProgress.Running(
          step = ExportProgressStep.COLLECTING_DATA,
          percent = 8 + ((index + 1) * 24 / request.thingIds.size),
        )
      )
      aggregator.collect(request, thingId)
    }
    val attachmentManifests = bundles.associate { bundle ->
      bundle.thing.id to attachmentExportResolver.resolve(bundle)
    }
    val dataLogManifests = if (request.includeRawDataLogs) {
      bundles.associate { bundle ->
        bundle.thing.id to dataLogExportResolver.resolve(bundle)
      }
    } else {
      emptyMap()
    }
    // The one line that says whether this export is whole. Nothing else did: the ZIP carries the
    // notes, but a pilot reporting "it looks fine" and a log showing nothing were indistinguishable.
    val embedded = attachmentManifests.values.sumOf { it.byAttachmentId.size }
    val unavailable = attachmentManifests.values.sumOf { it.notes.size }
    if (unavailable > 0) {
      log.w { "Export is PARTIAL: $embedded attachments embedded, $unavailable unavailable" }
    } else {
      log.i { "Export attachments complete: $embedded embedded" }
    }

    emit(
      ExportProgress.Running(
        step = ExportProgressStep.BUILDING_ARCHIVE,
        percent = 42
      )
    )
    val generatedAt = clock.now()
      .toLocalDateTime(timeZone)
    val entries = archiveBuilder.buildEntries(
      request = request,
      bundles = bundles,
      attachmentManifests = attachmentManifests,
      dataLogManifests = dataLogManifests,
      generatedAt = generatedAt,
      timeZone = timeZone,
    )

    emit(
      ExportProgress.Running(
        step = ExportProgressStep.COMPRESSING_ARCHIVE,
        percent = 60
      )
    )
    val zipBytes = zipFileWriter.write(entries)
    val fileName = archiveBuilder.fileName(bundles, generatedAt.date)

    emit(
      ExportProgress.Running(
        step = ExportProgressStep.SAVING_FILE,
        percent = 74
      )
    )
    val saved = exportFileStore.writeZip(fileName, zipBytes)
    val ownerUid = currentOwnerUid()
    // Persist the full scope so export history can rediscover it without parsing the file name.
    val localRecord = buildRecord(
      request = request,
      bundles = bundles,
      saved = saved,
      createdAtEpochMillis = clock.now()
        .toEpochMilliseconds(),
    )
    if (ownerUid != null) {
      exportFileStore.saveRecord(ownerUid, localRecord)
    }
    emit(
      ExportProgress.Running(
        step = ExportProgressStep.UPLOADING_ARCHIVE,
        percent = 86
      )
    )
    // Uploads to cloud storage when the user is email-eligible, so a later explicit "Send to my
    // email" tap (see ExportManager.resendDelivery) has an archive to attach without re-uploading.
    // Delivery itself is never triggered here — only an explicit user action requests it.
    val remoteRecord = remoteRepository.uploadAndSync(localRecord, zipBytes)
    // Keep the on-device file after upload so every export stays available both locally and in
    // the cloud. The persisted local record carries the remote ref once synced.
    if (ownerUid != null && remoteRecord != localRecord) {
      exportFileStore.saveRecord(ownerUid, remoteRecord)
    }
    emit(
      ExportProgress.Success(
        exportId = ExportId(remoteRecord.export_id),
        filePath = saved.filePath,
        fileName = saved.fileName,
        // Left blank so the UI renders the localized label from displayLocationKind.
        displayLocation = "",
        sizeBytes = saved.sizeBytes,
        displayLocationKind = saved.displayLocationKind,
        persistedDeliveryState = remoteRecord.persisted_delivery_state,
        deliveryFailureMessage = remoteRecord.delivery_failure_message,
      )
    )
  }

  override suspend fun listExports(): List<ExportRecord> {
    val ownerUid = currentOwnerUid()
    return if (ownerUid == null) {
      remoteRepository.listRemoteRecords()
    } else {
      ExportRecordMerge.merge(
        local = exportFileStore.listExports(ownerUid),
        remote = remoteRepository.listRemoteRecords(),
      )
    }
  }

  override suspend fun deleteExport(exportId: ExportId): Boolean {
    val ownerUid = currentOwnerUid()
    val localRecord = ownerUid
      ?.let { exportFileStore.listExports(it) }
      ?.firstOrNull { it.export_id == exportId.value }
    val remoteRecord = remoteRepository.listRemoteRecords()
      .firstOrNull { it.export_id == exportId.value }

    if (remoteRecord != null && !remoteRepository.deleteExport(
        exportId,
        remoteRecord.remote_archive_ref
      )
    ) {
      return false
    }

    return when {
      localRecord != null -> exportFileStore.deleteExport(ownerUid, exportId)
      remoteRecord != null -> true
      else -> false
    }
  }

  override suspend fun retryDelivery(exportId: ExportId): ExportDeliveryOutcome {
    val record = listExports().firstOrNull { it.export_id == exportId.value }
      ?: return ExportDeliveryOutcome.Failed()
    if (record.persisted_delivery_state != ExportDeliveryStates.FAILED) return ExportDeliveryOutcome.Failed()
    if (record.remote_archive_ref.isBlank() || record.destination_email.isBlank()) {
      return ExportDeliveryOutcome.Failed()
    }
    return runCatching {
      deliveryBackend.requestExportDelivery(exportId)
        .toOutcome()
    }.getOrElse { error ->
      log.w(error) { "export delivery retry failed for ${exportId.value}" }
      ExportDeliveryOutcome.Failed(error.message.orEmpty())
    }
  }

  override suspend fun resendDelivery(exportId: ExportId): ExportDeliveryOutcome {
    val record =
      listExports().firstOrNull { it.export_id == exportId.value }
        ?: return ExportDeliveryOutcome.Failed()
    // Reuse the archive already in remote storage; never regenerate or re-upload a local file.
    if (record.remote_archive_ref.isBlank() || record.destination_email.isBlank()) {
      return ExportDeliveryOutcome.Failed()
    }
    return runCatching {
      // forceResend re-sends an already-delivered export, subject to the server-side cooldown.
      deliveryBackend.requestExportDelivery(exportId, forceResend = true)
        .toOutcome()
    }.getOrElse { error ->
      log.w(error) { "export delivery resend failed for ${exportId.value}" }
      ExportDeliveryOutcome.Failed(error.message.orEmpty())
    }
  }

  /**
   * Maps the backend disposition to a user-facing outcome. We key off [requestOutcome], not [persistedDeliveryState]:
   * a throttled resend still reports persistedDeliveryState=SENT (from the earlier send), so relying on the
   * state alone would falsely claim a fresh email went out.
   */
  private fun ExportDeliveryResult.toOutcome(): ExportDeliveryOutcome =
    when (requestOutcome) {
      ExportRequestOutcomes.SENT -> ExportDeliveryOutcome.Sent
      ExportRequestOutcomes.RESEND_THROTTLED,
      ExportRequestOutcomes.ALREADY_SENT -> ExportDeliveryOutcome.Throttled

      ExportRequestOutcomes.IN_PROGRESS -> ExportDeliveryOutcome.InProgress
      ExportRequestOutcomes.FAILED -> ExportDeliveryOutcome.Failed(
        deliveryFailureMessage
      )
      // Unknown/older responses: fall back to the delivery state.
      else ->
        if (persistedDeliveryState == ExportDeliveryStates.FAILED) {
          ExportDeliveryOutcome.Failed(deliveryFailureMessage)
        } else {
          ExportDeliveryOutcome.Sent
        }
    }

  override suspend fun saveToDevice(exportId: ExportId): Boolean {
    val ownerUid = currentOwnerUid() ?: return false
    // Already on device (local record carries a file path)? Nothing to download.
    val local = exportFileStore.listExports(ownerUid)
      .firstOrNull { it.export_id == exportId.value }
    if (local != null && local.file_path.isNotBlank()) return true

    val remote =
      remoteRepository.listRemoteRecords()
        .firstOrNull { it.export_id == exportId.value } ?: return false
    if (remote.remote_archive_ref.isBlank()) return false

    val bytes = remoteRepository.downloadArchive(remote.remote_archive_ref)
      ?: return false
    val saved = exportFileStore.writeZip(remote.file_name, bytes)
    // Persist a local record so history shows it as on-device and the share sheet has a real file.
    // Merge keeps the remote delivery/archive fields, so the cloud copy stays referenced.
    exportFileStore.saveRecord(
      ownerUid,
      remote.copy(
        file_path = saved.filePath,
        size_bytes = saved.sizeBytes,
        display_location = saved.displayLocationKind.name,
      )
    )
    return true
  }

  override suspend fun downloadArchiveBytes(exportId: ExportId): ByteArray? {
    val ownerUid = currentOwnerUid()
    val local = ownerUid?.let { exportFileStore.listExports(it) }
      ?.firstOrNull { it.export_id == exportId.value }
    local?.file_path
      ?.takeIf { it.isNotBlank() }
      ?.let { path ->
        exportFileStore.readBytes(path)
          ?.let { return it }
      }

    val remoteRef = local?.remote_archive_ref?.takeIf { it.isNotBlank() }
      ?: remoteRepository.listRemoteRecords()
        .firstOrNull { it.export_id == exportId.value }
        ?.remote_archive_ref
        ?.takeIf { it.isNotBlank() }
    return remoteRef?.let { remoteRepository.downloadArchive(it) }
  }

  private fun currentOwnerUid(): String? = auth.currentUser?.uid

  private fun buildRecord(
    request: ExportRequest,
    bundles: List<ThingBundle>,
    saved: ExportedFile,
    createdAtEpochMillis: Long,
  ): ExportRecord = ExportRecord(
    export_id = generateRandomId(),
    file_path = saved.filePath,
    file_name = saved.fileName,
    size_bytes = saved.sizeBytes,
    created_at_epoch_millis = createdAtEpochMillis,
    display_location = saved.displayLocationKind.name,
    formats = ExportFormat.entries.filter { it in request.formats }
      .map { it.name },
    date_range = request.dateRange.toRecordDateRange(),
    // The two field NAMES are frozen wire (#638); what goes in them is not. They were filled from
    // the aviation spec keys, so a car or a house wrote two blanks and the history row rendered
    // "— +2" for three of them. These are display strings, so they take the same label the
    // switcher and the export picker use.
    aircraft = bundles.map { bundle ->
      val template = templateRegistry.forThingWithFallback(bundle.thing)
      ExportRecordAircraft(
        tail_number = bundle.thing.displayLabel(template),
        make_model = bundle.thing.displaySubtitle(template),
      )
    },
    destination_email = request.destinationEmail.orEmpty(),
    destination_email_source = request.destinationEmailSource.orEmpty(),
    persisted_delivery_state = ExportDeliveryStates.NOT_REQUESTED,
  )

  private fun ExportDateRange.toRecordDateRange(): ExportRecordDateRange =
    when (this) {
      ExportDateRange.AllTime -> ExportRecordDateRange(kind = "ALL_TIME")
      is ExportDateRange.LastNMonths -> ExportRecordDateRange(
        kind = "LAST_N_MONTHS",
        months = months
      )

      is ExportDateRange.Custom -> ExportRecordDateRange(
        kind = "CUSTOM",
        custom_start = start.toString(),
        custom_end = endInclusive.toString(),
      )
    }
}
