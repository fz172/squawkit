package dev.fanfly.wingslog.feature.datalog.datamanager

import dev.fanfly.wingslog.datalog.DataLog
import dev.fanfly.wingslog.feature.attachment.model.BlobSyncState
import dev.fanfly.wingslog.feature.attachment.model.DataLogRowInfo
import dev.fanfly.wingslog.feature.attachment.model.DownloadState
import dev.fanfly.wingslog.feature.attachment.model.PickedFile
import dev.fanfly.wingslog.feature.datalog.model.DataLogSeriesData
import dev.fanfly.wingslog.feature.datalog.model.ImportProgress
import dev.fanfly.wingslog.id.DataLogId
import dev.fanfly.wingslog.id.ThingId
import kotlinx.coroutines.flow.Flow

/** The data logs of a Thing (design §7). Every id is typed; scope always comes from the resolver. */
interface DataLogManager {
  /** Newest first. Rows without an id are corrupt and dropped. */
  fun observe(thingId: ThingId): Flow<List<DataLog>>
  fun observeOne(thingId: ThingId, id: DataLogId): Flow<DataLog?>
  fun import(
    thingId: ThingId,
    file: PickedFile,
    confirmDuplicate: Boolean = false,
    keepIdentity: Boolean = false,
  ): Flow<ImportProgress>

  /**
   * Schedules the download of a remote-only raw file and reports until the bytes are local. Ends in
   * [DownloadState.Failed] carrying [DataLogFileUnavailableException] when Storage has no copy.
   *
   * A file once found missing is not looked for again unless [recheckMissing] is set. Pass it when
   * the user asks for the file (opening or previewing it): the record may simply have synced ahead
   * of an upload that has since finished. Background callers like export leave it off, so a file
   * that is really gone costs nothing on every run.
   */
  fun ensureLocal(
    thingId: ThingId,
    id: DataLogId,
    recheckMissing: Boolean = false,
  ): Flow<DownloadState>

  /** Cache → local blob → decode → parse. Fails when the bytes are not local yet. */
  suspend fun load(thingId: ThingId, id: DataLogId): Result<DataLogSeriesData>

  /** Reads and decodes (un-gzips) the raw file bytes for this data log. */
  suspend fun rawFileBytes(thingId: ThingId, id: DataLogId): Result<ByteArray>

  /** Tombstones the record; the blob follows through the tombstone GC and the server. */
  suspend fun delete(thingId: ThingId, id: DataLogId): Result<Unit>
  fun observeBlobState(thingId: ThingId, id: DataLogId): Flow<BlobSyncState?>

  /** Every data log with its raw file's blob state, keyed by id, for DATA_LOG attachment rows. */
  fun observeRowInfos(thingId: ThingId): Flow<Map<DataLogId, DataLogRowInfo>>
}

/**
 * The record synced but Storage has no copy of its raw file. Usually the device that imported it
 * has not uploaded it yet — Android waits for Wi-Fi by default — so the bytes exist only there.
 * Callers tell the user that rather than showing a generic failure.
 */
class DataLogFileUnavailableException :
  Exception("This data log's file is not in cloud storage.")
