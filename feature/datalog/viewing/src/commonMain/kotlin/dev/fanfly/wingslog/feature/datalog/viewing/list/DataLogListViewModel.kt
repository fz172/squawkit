package dev.fanfly.wingslog.feature.datalog.viewing.list

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import dev.fanfly.wingslog.core.analytics.AnalyticsManager
import dev.fanfly.wingslog.core.analytics.DataLogImportSource
import dev.fanfly.wingslog.core.auth.AuthManager
import dev.fanfly.wingslog.core.datetime.toInstant
import dev.fanfly.wingslog.core.template.CurrentThingTemplate
import dev.fanfly.wingslog.datalog.DataLog
import dev.fanfly.wingslog.datalog.DataLogSeriesKind
import dev.fanfly.wingslog.feature.attachment.model.DownloadState
import dev.fanfly.wingslog.feature.attachment.model.PickedFile
import dev.fanfly.wingslog.feature.datalog.datamanager.DataLogManager
import dev.fanfly.wingslog.feature.datalog.model.DataLogSeriesData
import dev.fanfly.wingslog.feature.datalog.model.ImportFailure
import dev.fanfly.wingslog.feature.datalog.model.ImportProgress
import dev.fanfly.wingslog.feature.datalog.model.PositionColumn
import dev.fanfly.wingslog.feature.datalog.model.chart.bounds
import dev.fanfly.wingslog.feature.datalog.model.chart.defaultLayout
import dev.fanfly.wingslog.feature.datalog.model.chart.isPlottable
import dev.fanfly.wingslog.feature.datalog.model.dataLogId
import dev.fanfly.wingslog.feature.datalog.viewing.analytics.DataLogImportTelemetry
import dev.fanfly.wingslog.id.DataLogId
import dev.fanfly.wingslog.id.ThingId
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration.Companion.milliseconds

/** PRD R40: upload needs a signed-in, non-anonymous account; viewing never does. */
enum class UploadGate { SignedIn, Guest }

/** One data log as the list renders it (PRD R34). */
data class DataLogRow(
  val id: DataLogId,
  /** The recorder's wall clock at the first row, in the recorder's own offset. */
  val startLocal: LocalDateTime,
  val airborne: Boolean,
  val startLocationIdent: String,
  val durationSeconds: Int,
  val product: String,
  val seriesCount: Int,
  val identityMismatch: Boolean,
  val fileName: String,
  val identity: String,
)

/** An upload in flight or one that ended in something the user must see (PRD R35). */
data class ImportRow(
  val key: Long,
  val file: PickedFile,
  val progress: ImportProgress,
)

sealed interface DataLogListEvent {
  data object DeleteFailed : DataLogListEvent
}

/** One recorded series, as the preview pane lists it: its name and the unit it was recorded in. */
data class DataLogSeriesChip(val name: String, val unit: String)

/** The series the preview sketches: its name and up to [SKETCH_POINTS] values in 0..1, NaN for a gap. */
data class SketchSeries(val name: String, val points: List<Float>)

/** Downsampled 2D flight track for the preview sheet's map sketch. */
data class SketchTrack(val name: String, val position: PositionColumn)

/** A loaded sketch; [series] and [track] are null when the log has nothing the chart would open with. */
data class Sketch(val series: SketchSeries?, val track: SketchTrack? = null)

/**
 * What the preview pane says about a data log before the chart is opened: everything the
 * catalogue records, plus a [sketch] once the file's series have loaded (null until then).
 */
data class DataLogPreview(
  val row: DataLogRow,
  val sampleCount: Int,
  val sampleRateHz: Float,
  val series: List<DataLogSeriesChip>,
  val sketch: Sketch? = null,
)

data class DataLogListUiState(
  val isLoading: Boolean = true,
  val rows: List<DataLogRow> = emptyList(),
  /** The open log's preview, for the detail pane; null when none is open. */
  val preview: DataLogPreview? = null,
  val uploadGate: UploadGate = UploadGate.Guest,
  val imports: List<ImportRow> = emptyList(),
  /** The row whose delete is awaiting confirmation. */
  val deleting: DataLogRow? = null,
)

class DataLogListViewModel(
  private val manager: DataLogManager,
  private val auth: AuthManager,
  analytics: AnalyticsManager,
  templates: CurrentThingTemplate,
  private val thingId: ThingId,
) : ViewModel() {

  private val telemetry =
    DataLogImportTelemetry(analytics, templates, DataLogImportSource.LIST)

  private val imports = MutableStateFlow<List<ImportRow>>(emptyList())
  private val loaded = MutableStateFlow(false)
  private val deleting = MutableStateFlow<DataLogRow?>(null)
  private val selectedId = MutableStateFlow<DataLogId?>(null)
  private val sketches =
    MutableStateFlow<Map<DataLogId, Sketch>>(emptyMap())
  private var nextImportKey = 0L

  private val _events =
    MutableSharedFlow<DataLogListEvent>(extraBufferCapacity = 1)
  val events: SharedFlow<DataLogListEvent> = _events

  val uiState: StateFlow<DataLogListUiState> =
    combine(
      manager.observe(thingId),
      imports,
      loaded,
      deleting,
      combine(selectedId, sketches) { id, sketches -> Pair(id, sketches) },
    ) { logs, imports, loaded, deleting, selection ->
      val (selected, sketches) = selection
      DataLogListUiState(
        isLoading = !loaded,
        rows = logs.map { it.toDataLogRow() },
        // A log deleted while open closes its pane: the preview follows the record, not the id.
        preview = logs.firstOrNull { it.dataLogId == selected }
          ?.toPreview(sketches[selected]),
        uploadGate = currentGate(),
        imports = imports,
        deleting = deleting,
      )
    }.stateIn(
      viewModelScope,
      SharingStarted.WhileSubscribed(5_000),
      DataLogListUiState(uploadGate = currentGate())
    )

  init {
    viewModelScope.launch {
      manager.observe(thingId)
        .collect { loaded.value = true }
    }
  }

  /** Opens [id]'s preview and starts its sketch: the file is fetched first when it is not here yet. */
  fun select(id: DataLogId) {
    selectedId.value = id
    if (sketches.value.containsKey(id)) return
    viewModelScope.launch {
      // A beat first, so the pane draws before the file is read: on the web the parse and the
      // frame share one thread, and started at once the parse won the race and the pane appeared
      // seconds late. The series data is cached by the manager, so a log already charted answers
      // at once. Download or parse failing leaves the preview without a sketch, not without a
      // pane — the facts come from the catalogue.
      delay(SKETCH_DELAY)
      if (selectedId.value != id) return@launch
      val fetched = manager.ensureLocal(thingId, id, recheckMissing = true)
        .first { it !is DownloadState.Downloading }
      val sketch =
        if (fetched is DownloadState.Failed) Sketch(null) else manager.load(
          thingId,
          id
        )
          .mapCatching { data ->
            val record = manager.observeOne(thingId, id)
              .first()
            if (record == null) Sketch(null) else sketchOf(record, data)
          }
          .getOrDefault(Sketch(null))
      sketches.update { it + (id to sketch) }
    }
  }

  fun dismissPreview() {
    selectedId.value = null
  }

  /** Starts one import per picked file; each becomes an [ImportRow] until it finishes cleanly. */
  fun upload(files: List<PickedFile>) {
    if (currentGate() != UploadGate.SignedIn) return
    files.forEach { file ->
      start(
        ImportRow(
          nextImportKey++,
          file,
          ImportProgress.Reading
        ), confirmDuplicate = false
      )
    }
  }

  /** The user answered "Keep both" to a probable duplicate. */
  fun confirmImport(key: Long) {
    val row = imports.value.firstOrNull { it.key == key } ?: return
    start(row.copy(progress = ImportProgress.Reading), confirmDuplicate = true)
  }

  /** PRD R12: re-run the import against the Thing whose identifier the file carries. */
  fun fileUnderOtherThing(key: Long) {
    val row = imports.value.firstOrNull { it.key == key } ?: return
    val target =
      (row.progress as? ImportProgress.OtherThing)?.candidate ?: return
    start(
      row.copy(progress = ImportProgress.Reading),
      confirmDuplicate = true,
      thingId = target
    )
  }

  /** PRD R12: the identity is wrong but the Thing is right; keep it here, mismatch flag and all. */
  fun keepHere(key: Long) {
    val row = imports.value.firstOrNull { it.key == key } ?: return
    start(
      row.copy(progress = ImportProgress.Reading),
      confirmDuplicate = true,
      keepIdentity = true
    )
  }

  fun dismissImport(key: Long) {
    imports.update { rows -> rows.filterNot { it.key == key } }
  }

  /** Swipe reveals Delete; the dialog it opens is what commits (the same shape as the other lists). */
  fun onDeleteClick(row: DataLogRow) {
    deleting.value = row
  }

  fun cancelDelete() {
    deleting.value = null
  }

  fun confirmDelete() {
    val row = deleting.value ?: return
    deleting.value = null
    if (selectedId.value == row.id) selectedId.value = null
    viewModelScope.launch {
      manager.delete(thingId, row.id)
        .onFailure { _events.tryEmit(DataLogListEvent.DeleteFailed) }
    }
  }

  private fun start(
    row: ImportRow,
    confirmDuplicate: Boolean,
    keepIdentity: Boolean = false,
    thingId: ThingId = this.thingId,
  ) {
    imports.update { rows -> rows.filterNot { it.key == row.key } + row }
    viewModelScope.launch {
      try {
        manager.import(thingId, row.file, confirmDuplicate, keepIdentity)
          .collect { progress ->
            if (progress is ImportProgress.Done) {
              dismissImport(row.key)
              // The parser's answer for duration and series, so it is read back from the store.
              manager.observeOne(thingId, progress.id)
                .first()
                ?.let { telemetry.imported(it, row.file) }
            } else {
              if (progress is ImportProgress.Failed) telemetry.failed(
                progress.reason,
                row.file
              )
              imports.update { rows ->
                rows.map {
                  if (it.key == row.key) it.copy(
                    progress = progress
                  ) else it
                }
              }
            }
          }
      } catch (e: Exception) {
        logger.w(e) { "Import failed" }
        telemetry.failed(ImportFailure.PARSE_ERROR, row.file)
        imports.update { rows ->
          rows.map {
            if (it.key == row.key) it.copy(
              progress = ImportProgress.Failed(
                ImportFailure.PARSE_ERROR
              )
            ) else it
          }
        }
      }
    }
  }

  private fun currentGate(): UploadGate {
    val user = auth.getCurrentUser() ?: return UploadGate.Guest
    return if (user.isAnonymous) UploadGate.Guest else UploadGate.SignedIn
  }

  private companion object {
    val logger = Logger.withTag("DataLogList")
  }
}

fun DataLog.toDataLogRow(): DataLogRow {
  val zone: TimeZone = UtcOffset(minutes = utc_offset_minutes).asTimeZone()
  val start = start?.toInstant()
    ?.toLocalDateTime(zone) ?: LocalDateTime(1970, 1, 1, 0, 0)
  return DataLogRow(
    id = dataLogId,
    startLocal = start,
    airborne = airborne,
    startLocationIdent = start_location_ident,
    durationSeconds = duration_seconds,
    product = source?.product.orEmpty(),
    seriesCount = series.size,
    identityMismatch = identity_mismatch,
    fileName = file_name,
    identity = source?.identity.orEmpty(),
  )
}

private fun DataLog.toPreview(sketch: Sketch?): DataLogPreview =
  DataLogPreview(
    row = toDataLogRow(),
    sampleCount = sample_count,
    sampleRateHz = sample_rate_hz,
    series = series.map { DataLogSeriesChip(name = it.name, unit = it.unit) },
    sketch = sketch,
  )

/** How many points a sketch keeps per series: a shape, not a chart. */
internal const val SKETCH_POINTS = 120

/** How long the pane gets to draw before the sketch's file read starts. */
private val SKETCH_DELAY = 300.milliseconds

/**
 * The series the chart opens with ([defaultLayout]), downsampled to [SKETCH_POINTS] values and
 * normalised to 0..1 of its range — the recording's shape at a glance, not its numbers, and the
 * same line the user sees first after *Open chart*. Nothing for a flat series or one whose column
 * is not numeric; a cell still empty after forward-filling stays NaN, a gap to draw around.
 */
internal fun sketchOf(
  record: DataLog,
  data: DataLogSeriesData
): Sketch {
  val topKey = defaultLayout(record.series).panes.firstOrNull()
    ?.series
    ?.firstOrNull() ?: return Sketch(null)
  val topSeries = record.series.firstOrNull { it.column == topKey.column }
  if (topSeries?.kind == DataLogSeriesKind.DATA_LOG_SERIES_KIND_POSITION && data.position != null) {
    val track =
      trackSketchOf(topSeries.name.ifBlank { "Position" }, data.position!!)
    if (track != null) return Sketch(series = null, track = track)
  }

  val key =
    defaultLayout(record.series.filter { it.isPlottable }).panes.firstOrNull()
      ?.series
      ?.firstOrNull() ?: return Sketch(null)
  val series =
    record.series.firstOrNull { it.column == key.column } ?: return Sketch(null)
  val values = data.numeric[series.column]?.filled ?: return Sketch(null)
  if (values.isEmpty() || series.max <= series.min) return Sketch(null)
  val range = (series.max - series.min).toFloat()
  val count = minOf(SKETCH_POINTS, values.size)
  val points = (0 until count).map { i ->
    val index = i * (values.size - 1) / maxOf(1, count - 1)
    ((values[index] - series.min.toFloat()) / range).coerceIn(0f, 1f)
  }
  return Sketch(SketchSeries(name = series.name, points = points))
}

private fun trackSketchOf(
  name: String,
  position: PositionColumn
): SketchTrack? {
  val bounds = position.bounds() ?: return null
  if (bounds.spanX <= 0.0 && bounds.spanY <= 0.0) return null
  if (position.latitude.size < 2) return null
  val count = minOf(SKETCH_POINTS, position.latitude.size)
  val lats = DoubleArray(count)
  val lons = DoubleArray(count)
  var validCount = 0
  for (i in 0 until count) {
    val idx = i * (position.latitude.size - 1) / maxOf(1, count - 1)
    val lat = position.latitude[idx]
    val lon = position.longitude[idx]
    lats[i] = lat
    lons[i] = lon
    if (!lat.isNaN() && !lon.isNaN()) validCount++
  }
  return if (validCount >= 2) SketchTrack(
    name,
    PositionColumn(lats, lons)
  ) else null
}
