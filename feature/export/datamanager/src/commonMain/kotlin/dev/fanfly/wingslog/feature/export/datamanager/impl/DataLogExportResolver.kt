package dev.fanfly.wingslog.feature.export.datamanager.impl

import co.touchlab.kermit.Logger
import dev.fanfly.wingslog.core.model.id.value
import dev.fanfly.wingslog.datalog.DataLog
import dev.fanfly.wingslog.feature.attachment.model.DownloadState
import dev.fanfly.wingslog.feature.datalog.datamanager.DataLogManager
import dev.fanfly.wingslog.feature.datalog.model.dataLogId
import dev.fanfly.wingslog.id.ThingId
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Resolves un-gzipped raw telemetry files for a [ThingBundle]'s data logs so an archive can bundle
 * them under `data_logs/` without failing the export if a remote blob is unavailable (#1479).
 */
class DataLogExportResolver(
  private val dataLogManager: DataLogManager,
) {

  private val log = Logger.withTag("DataLogExportResolver")

  suspend fun resolve(bundle: ThingBundle): DataLogExportManifest =
    coroutineScope {
      val notes = mutableListOf<String>()
      val targets = bundle.dataLogs
        .filter { dataLog -> dataLog.id?.value?.isNotBlank() == true }
        .distinctBy { dataLog -> dataLog.dataLogId.value }
      if (targets.isEmpty()) {
        return@coroutineScope DataLogExportManifest()
      }

      val thingId = ThingId(bundle.thing.id)
      // Multi-session SkyView logs from one import share a single `raw_file.id` blob; resolve it
      // once so every session points to the same ZIP file path without duplicate reads.
      val groups = targets.groupBy { dataLog -> dataLog.blobGroupKey() }.values.toList()
      val limit = Semaphore(MAX_CONCURRENT_LOGS)
      val pending = groups.map { groupLogs ->
        PendingGroup(
          logs = groupLogs,
          job = async { limit.withPermit { resolveGroup(thingId, groupLogs.first()) } },
        )
      }

      withTimeoutOrNull(RESOLVE_BUDGET_MS) { pending.forEach { entry -> entry.job.await() } }

      val payloads = linkedMapOf<String, DataLogExportPayload>()
      for (entry in pending) {
        val representative = entry.logs.first()
        if (!entry.job.isCompleted || entry.job.isCancelled) {
          entry.job.cancel()
          notes += "Data log ${representative.displayRef()} was not available in time."
          continue
        }
        when (val outcome = entry.job.await()) {
          is Resolved.Payload -> {
            val relativePath = representative.exportRelativePath()
            entry.logs.forEach { dataLog ->
              val id = dataLog.dataLogId.value
              payloads[id] = DataLogExportPayload(
                dataLogId = id,
                relativePath = relativePath,
                bytes = outcome.bytes,
              )
            }
          }

          is Resolved.Missing -> notes += outcome.note
        }
      }

      if (notes.isEmpty()) {
        log.i { "Data logs resolved for ${bundle.thing.id}: ${payloads.size}/${targets.size}" }
      } else {
        log.w {
          "Data logs INCOMPLETE for ${bundle.thing.id}: " +
            "${payloads.size}/${targets.size} embedded, ${notes.size} unavailable"
        }
      }

      DataLogExportManifest(
        byDataLogId = payloads,
        notes = notes,
      )
    }

  private suspend fun resolveGroup(
    thingId: ThingId,
    representative: DataLog,
  ): Resolved {
    val label = representative.displayRef()
    val dataLogId = representative.dataLogId
    val downloadResult = runCatching {
      dataLogManager.ensureLocal(thingId, dataLogId)
        .first { state -> state !is DownloadState.Downloading }
    }
    val state = downloadResult.getOrNull()
    if (state is DownloadState.Failed || downloadResult.isFailure) {
      return Resolved.Missing("Data log $label could not be downloaded.")
    }

    val bytes = dataLogManager.rawFileBytes(thingId, dataLogId).getOrNull()
      ?: return Resolved.Missing("Data log $label raw file could not be read.")

    return Resolved.Payload(bytes)
  }

  private fun DataLog.blobGroupKey(): String =
    raw_file?.id?.takeIf { it.isNotBlank() } ?: dataLogId.value

  private fun DataLog.displayRef(): String =
    file_name.ifBlank { dataLogId.value }

  private fun DataLog.exportRelativePath(): String {
    val blobKey = blobGroupKey()
    val shortId = blobKey.take(4)
      .ifBlank { "dlog" }
    val cleanName = file_name
      .ifBlank { "$shortId.csv" }
      .sanitizeDataLogFileName()
    return "data_logs/${shortId}_$cleanName"
  }

  private fun String.sanitizeDataLogFileName(): String =
    replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_')
      .ifBlank { "datalog.csv" }

  private class PendingGroup(
    val logs: List<DataLog>,
    val job: Deferred<Resolved>,
  )

  private sealed interface Resolved {
    data class Payload(val bytes: ByteArray) : Resolved
    data class Missing(val note: String) : Resolved
  }

  private companion object {
    private const val MAX_CONCURRENT_LOGS = 4
    private const val RESOLVE_BUDGET_MS = 60_000L
  }
}
