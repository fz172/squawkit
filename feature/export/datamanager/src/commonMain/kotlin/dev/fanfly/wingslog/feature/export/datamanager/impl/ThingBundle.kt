package dev.fanfly.wingslog.feature.export.datamanager.impl

import dev.fanfly.wingslog.core.template.CurrentReading
import dev.fanfly.wingslog.datalog.DataLog
import dev.fanfly.wingslog.feature.tasks.model.DueMetadata
import dev.fanfly.wingslog.task.MaintenanceTask
import dev.fanfly.wingslog.thing.Comment
import dev.fanfly.wingslog.thing.MaintenanceLog
import dev.fanfly.wingslog.thing.ManualMeterReading
import dev.fanfly.wingslog.thing.Squawk
import dev.fanfly.wingslog.thing.Technician
import dev.fanfly.wingslog.thing.Thing

/**
 * Aggregated records needed to write one thing folder in an export archive.
 */
data class ThingBundle(
  val thing: Thing,
  val logs: List<MaintenanceLog>,
  val tasks: List<MaintenanceTask>,
  val dueByTaskId: Map<String, DueMetadata>,
  val lastCompliedByTaskId: Map<String, MaintenanceLog>,
  val squawks: List<Squawk>,
  val tasksById: Map<String, MaintenanceTask>,
  val squawksById: Map<String, Squawk>,
  val techniciansById: Map<String, Technician>,
  /** Duration in seconds of every data log, keyed by id, so a DATA_LOG attachment cell can name it. */
  val dataLogDurationsById: Map<String, Int> = emptyMap(),
  /** Manual dashboard meter readings for this thing (#1468). */
  val manualReadings: List<ManualMeterReading> = emptyList(),
  /** Canonical current meter readings computed from full log history + manual readings (#1468). */
  val currentReadings: List<CurrentReading> = emptyList(),
  /** Full log index across all history so squawk action dates and addressing-log references resolve across date windows (#1476). */
  val logsById: Map<String, MaintenanceLog> = logs.associateBy { it.id },
  /** The exporting account's self-technician id, if known (#1477). */
  val selfTechnicianId: String? = null,
  /** The exporting account's Firebase uid, if signed in (#1477). */
  val exporterUid: String? = null,
  /** Non-deleted comments on exported squawks and tasks (#1478). */
  val comments: List<Comment> = emptyList(),
  /** Date-filtered flight data logs for this thing, oldest first (#1479). */
  val dataLogs: List<DataLog> = emptyList(),
  /** Best-effort collaborator roster when the thing is actively shared (#1480). */
  val collaborators: List<ExportCollaborator> = emptyList(),
)
