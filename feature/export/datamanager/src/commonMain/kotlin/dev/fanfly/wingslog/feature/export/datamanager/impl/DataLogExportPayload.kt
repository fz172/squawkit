package dev.fanfly.wingslog.feature.export.datamanager.impl

/**
 * Resolved un-gzipped flight data log binary ready to be placed in a thing export folder.
 */
data class DataLogExportPayload(
  val dataLogId: String,
  val relativePath: String,
  val bytes: ByteArray,
) {
  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is DataLogExportPayload) return false
    return dataLogId == other.dataLogId &&
      relativePath == other.relativePath &&
      bytes.contentEquals(other.bytes)
  }

  override fun hashCode(): Int {
    var result = dataLogId.hashCode()
    result = 31 * result + relativePath.hashCode()
    result = 31 * result + bytes.contentHashCode()
    return result
  }
}
