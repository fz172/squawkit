package dev.fanfly.wingslog.feature.export.datamanager.impl

/**
 * Raw flight data log export result for one thing bundle.
 */
data class DataLogExportManifest(
  val byDataLogId: Map<String, DataLogExportPayload> = emptyMap(),
  val notes: List<String> = emptyList(),
)
