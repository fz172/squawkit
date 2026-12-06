package dev.fanfly.wingslog.feature.export.datamanager.impl

import dev.fanfly.wingslog.core.template.CurrentReading
import dev.fanfly.wingslog.core.template.MeterKeys
import dev.fanfly.wingslog.core.template.SlotKeys
import dev.fanfly.wingslog.core.template.allComponentsInSlot
import dev.fanfly.wingslog.core.template.childInSlot
import dev.fanfly.wingslog.core.template.childrenInSlot
import dev.fanfly.wingslog.core.template.meter
import dev.fanfly.wingslog.core.template.meterUnit
import dev.fanfly.wingslog.core.template.readingFor
import dev.fanfly.wingslog.core.template.slot
import dev.fanfly.wingslog.core.template.specValue
import dev.fanfly.wingslog.core.template.usesComponentTypes
import dev.fanfly.wingslog.thing.Component
import dev.fanfly.wingslog.thing.ComponentSlot
import dev.fanfly.wingslog.thing.ComponentType
import dev.fanfly.wingslog.thing.MaintenanceLog
import dev.fanfly.wingslog.thing.MeterDef
import dev.fanfly.wingslog.thing.Thing
import dev.fanfly.wingslog.thing.ThingTemplate
import kotlinx.datetime.LocalDate

internal data class ResolvedSlotComponent(
  val index: Int,
  val component: Component,
  val resolvedId: String,
)

internal data class ExportMeterSeries(
  val meterKey: String,
  val componentId: String?,
  val infoLabel: String,
  val columnHeader: String,
)

internal fun resolvedSlotComponents(
  thing: Thing,
  slotKey: String,
): List<ResolvedSlotComponent> =
  thing.allComponentsInSlot(slotKey)
    .mapIndexed { index, component ->
      ResolvedSlotComponent(
        index = index,
        component = component,
        resolvedId = component.id.trim()
          .takeIf { it.isNotEmpty() }
          ?: syntheticComponentId(slotKey, index),
      )
    }

internal fun syntheticComponentId(slotKey: String, index: Int): String =
  "#slot:$slotKey:$index"

internal fun Component?.propellerSerials(): Set<String> {
  if (this == null) return emptySet()
  return buildSet {
    serial.trim()
      .takeIf { it.isNotBlank() }
      ?.let(::add)
    childrenInSlot(SlotKeys.BLADE).forEach { blade ->
      blade.serial.trim()
        .takeIf { it.isNotBlank() }
        ?.let(::add)
    }
  }
}

/**
 * Attributes unattributed (`component_id` blank) meter readings on [logs] when the log's
 * `component_serial` uniquely identifies a component in the meter's `component_slot_key`.
 */
internal fun attributeLogsToComponents(
  thing: Thing,
  logs: List<MaintenanceLog>,
): List<MaintenanceLog> {
  val template = thing.template
  val usesAviationTypes = template.usesComponentTypes
  val engines = resolvedSlotComponents(thing, SlotKeys.ENGINE)
  val propellers = resolvedSlotComponents(thing, SlotKeys.PROPELLER)
  val slotComponentsCache = mutableListOf<CachedSlotComponents>()

  fun slotComponentsFor(slotKey: String): List<ResolvedSlotComponent> =
    slotComponentsCache.firstOrNull { it.slotKey == slotKey }
      ?.components
      ?: resolvedSlotComponents(thing, slotKey).also {
        slotComponentsCache += CachedSlotComponents(slotKey, it)
      }

  return logs.map { log ->
    if (log.readings.isEmpty()) return@map log
    val logSerial = log.component_serial.trim()
    var changed = false
    val updatedReadings = log.readings.map { reading ->
      val explicitId = reading.component_id.trim()
      if (explicitId.isNotEmpty()) {
        if (explicitId != reading.component_id) {
          changed = true
          reading.copy(component_id = explicitId)
        } else {
          reading
        }
      } else {
        val slotKey = template?.meter(reading.meter_key)
          ?.component_slot_key
          .orEmpty()
          .ifBlank {
            if (usesAviationTypes) fallbackAviationSlotKey(reading.meter_key) else ""
          }
        val slotComponents =
          if (slotKey.isBlank()) emptyList() else slotComponentsFor(slotKey)
        val matchedId = if (slotComponents.size <= 1 || logSerial.isBlank()) {
          ""
        } else {
          resolveAttributedComponentId(
            log = log,
            logSerial = logSerial,
            slotKey = slotKey,
            slotComponents = slotComponents,
            usesAviationTypes = usesAviationTypes,
            engines = engines,
            propellers = propellers,
          )
        }
        if (matchedId.isNotEmpty()) {
          changed = true
          reading.copy(component_id = matchedId)
        } else {
          reading
        }
      }
    }
    if (changed) log.copy(readings = updatedReadings) else log
  }
}

private fun fallbackAviationSlotKey(meterKey: String): String =
  when (meterKey) {
    MeterKeys.ENGINE_HOURS -> SlotKeys.ENGINE
    MeterKeys.PROP_HOURS -> SlotKeys.PROPELLER
    else -> ""
  }

private fun resolveAttributedComponentId(
  log: MaintenanceLog,
  logSerial: String,
  slotKey: String,
  slotComponents: List<ResolvedSlotComponent>,
  usesAviationTypes: Boolean,
  engines: List<ResolvedSlotComponent>,
  propellers: List<ResolvedSlotComponent>,
): String {
  val directMatches = slotComponents.filter { entry ->
    if (slotKey == SlotKeys.PROPELLER) {
      logSerial in entry.component.propellerSerials()
    } else {
      entry.component.serial.trim() == logSerial
    }
  }
  if (directMatches.size == 1) {
    return directMatches.single().resolvedId
  }
  if (!usesAviationTypes || directMatches.isNotEmpty()) {
    return ""
  }
  return when {
    slotKey == SlotKeys.PROPELLER && log.component_type == ComponentType.COMPONENT_ENGINE -> {
      val matchedEngines =
        engines.filter { it.component.serial.trim() == logSerial }
      val pairedProp = matchedEngines.singleOrNull()
        ?.component
        ?.childInSlot(SlotKeys.PROPELLER)
        ?: return ""
      propellers.firstOrNull { it.component === pairedProp }?.resolvedId.orEmpty()
    }

    slotKey == SlotKeys.ENGINE && log.component_type == ComponentType.COMPONENT_PROPELLER -> {
      val matchedEngines = engines.filter { engineEntry ->
        logSerial in engineEntry.component.childInSlot(SlotKeys.PROPELLER)
          .propellerSerials()
      }
      matchedEngines.singleOrNull()?.resolvedId.orEmpty()
    }

    else -> ""
  }
}

internal fun shouldExpandComponentMeter(
  meterKey: String,
  slotComponents: List<ResolvedSlotComponent>,
  attributedLogs: List<MaintenanceLog>,
  currentReadings: List<CurrentReading>,
): Boolean {
  val attributedIds = collectAttributedComponentIds(
    meterKey = meterKey,
    logs = attributedLogs,
    currentReadings = currentReadings,
  )
  return attributedIds.size >= 2 || (slotComponents.size >= 2 && attributedIds.isNotEmpty())
}

internal fun resolveAirplaneMeterSeries(
  meterKey: String,
  infoNoun: String,
  columnNoun: String,
  slotComponents: List<ResolvedSlotComponent>,
  attributedLogs: List<MaintenanceLog>,
  currentReadings: List<CurrentReading>,
  includeUnassigned: Boolean,
): List<ExportMeterSeries> {
  val expanded = shouldExpandComponentMeter(
    meterKey = meterKey,
    slotComponents = slotComponents,
    attributedLogs = attributedLogs,
    currentReadings = currentReadings,
  )
  if (!expanded) {
    return listOf(
      ExportMeterSeries(
        meterKey = meterKey,
        componentId = null,
        infoLabel = "Current $infoNoun Time",
        columnHeader = "$columnNoun Time",
      )
    )
  }
  val attributedIds = collectAttributedComponentIds(
    meterKey = meterKey,
    logs = attributedLogs,
    currentReadings = currentReadings,
  )
  val knownIds = slotComponents.map { it.resolvedId }.toSet()
  val orphanIds = attributedIds.filter { it !in knownIds }.sorted()
  return buildList {
    slotComponents.forEach { entry ->
      val number = entry.index + 1
      add(
        ExportMeterSeries(
          meterKey = meterKey,
          componentId = entry.resolvedId,
          infoLabel = "Current $infoNoun $number Time",
          columnHeader = "$columnNoun $number Time",
        )
      )
    }
    orphanIds.forEach { id ->
      val label = id.humanizeMeterKey()
      add(
        ExportMeterSeries(
          meterKey = meterKey,
          componentId = id,
          infoLabel = "Current $infoNoun ($label) Time",
          columnHeader = "$columnNoun ($label) Time",
        )
      )
    }
    if (includeUnassigned) {
      add(
        ExportMeterSeries(
          meterKey = meterKey,
          componentId = "",
          infoLabel = "Current $infoNoun Time (Unassigned)",
          columnHeader = "$columnNoun Time (Unassigned)",
        )
      )
    }
  }
}

internal fun resolveGenericMeterSeries(
  thing: Thing,
  meter: MeterDef,
  attributedLogs: List<MaintenanceLog>,
  currentReadings: List<CurrentReading>,
  includeUnassigned: Boolean,
): List<ExportMeterSeries> {
  val meterLabel = meter.label.ifBlank { meter.key }
  val unitLabel = meter.unit_label
  val slotKey = meter.component_slot_key
  val slotComponents =
    if (slotKey.isBlank()) emptyList() else resolvedSlotComponents(
      thing,
      slotKey
    )
  val expanded = shouldExpandComponentMeter(
    meterKey = meter.key,
    slotComponents = slotComponents,
    attributedLogs = attributedLogs,
    currentReadings = currentReadings,
  )
  if (!expanded) {
    return listOf(
      ExportMeterSeries(
        meterKey = meter.key,
        componentId = null,
        infoLabel = "Current $meterLabel",
        columnHeader = if (unitLabel.isBlank()) meterLabel else "$meterLabel ($unitLabel)",
      )
    )
  }
  val slot = thing.template.slot(slotKey)
  val namedComponents =
    disambiguateComponentDisplayNames(slotComponents, slot, slotKey)
  val attributedIds = collectAttributedComponentIds(
    meterKey = meter.key,
    logs = attributedLogs,
    currentReadings = currentReadings,
  )
  val knownIds = slotComponents.map { it.resolvedId }.toSet()
  val orphanIds = attributedIds.filter { it !in knownIds }.sorted()
  return buildList {
    namedComponents.forEach { (entry, displayName) ->
      val base = "$meterLabel - $displayName"
      add(
        ExportMeterSeries(
          meterKey = meter.key,
          componentId = entry.resolvedId,
          infoLabel = "Current $base",
          columnHeader = if (unitLabel.isBlank()) base else "$base ($unitLabel)",
        )
      )
    }
    orphanIds.forEach { id ->
      val base = "$meterLabel - ${id.humanizeMeterKey()}"
      add(
        ExportMeterSeries(
          meterKey = meter.key,
          componentId = id,
          infoLabel = "Current $base",
          columnHeader = if (unitLabel.isBlank()) base else "$base ($unitLabel)",
        )
      )
    }
    if (includeUnassigned) {
      val base = "$meterLabel - Unassigned"
      add(
        ExportMeterSeries(
          meterKey = meter.key,
          componentId = "",
          infoLabel = "Current $base",
          columnHeader = if (unitLabel.isBlank()) base else "$base ($unitLabel)",
        )
      )
    }
  }
}

internal fun resolveExtraMeterSeriesForSummary(
  template: ThingTemplate?,
  excludedKeys: Set<String>,
  currentReadings: List<CurrentReading>,
): List<ExportMeterSeries> {
  val extraKeys = currentReadings
    .filter { it.value > 0.0 && it.meterKey.isNotBlank() && it.meterKey !in excludedKeys }
    .map { it.meterKey }
    .distinct()
    .sorted()
  return extraKeys.flatMap { key ->
    val forKey = currentReadings.filter { it.meterKey == key && it.value > 0.0 }
    val attributedIds = forKey.map { it.componentId.trim() }
      .filter { it.isNotEmpty() }
      .distinct()
      .sorted()
    val hasUnassigned = forKey.any { it.componentId.isBlank() }
    resolveExtraSeriesForKey(
      template = template,
      meterKey = key,
      attributedIds = attributedIds,
      hasUnassigned = hasUnassigned,
    )
  }
}

internal fun resolveExtraMeterSeriesForTable(
  template: ThingTemplate?,
  excludedKeys: Set<String>,
  logs: List<MaintenanceLog>,
): List<ExportMeterSeries> {
  val extraKeys = logs.flatMap { it.readings }
    .filter { it.value_ > 0.0 && it.meter_key.isNotBlank() && it.meter_key !in excludedKeys }
    .map { it.meter_key }
    .distinct()
    .sorted()
  return extraKeys.flatMap { key ->
    val forKey = logs.flatMap { it.readings }
      .filter { it.meter_key == key && it.value_ > 0.0 }
    val attributedIds = forKey.map { it.component_id.trim() }
      .filter { it.isNotEmpty() }
      .distinct()
      .sorted()
    val hasUnassigned = forKey.any { it.component_id.isBlank() }
    resolveExtraSeriesForKey(
      template = template,
      meterKey = key,
      attributedIds = attributedIds,
      hasUnassigned = hasUnassigned,
    )
  }
}

private fun resolveExtraSeriesForKey(
  template: ThingTemplate?,
  meterKey: String,
  attributedIds: List<String>,
  hasUnassigned: Boolean,
): List<ExportMeterSeries> {
  val label = meterKey.humanizeMeterKey()
  val unitLower = template.meterUnit(meterKey).lowercase()
  if (attributedIds.size < 2) {
    return listOf(
      ExportMeterSeries(
        meterKey = meterKey,
        componentId = null,
        infoLabel = "Current $label",
        columnHeader = "$label ($unitLower)",
      )
    )
  }
  return buildList {
    attributedIds.forEach { id ->
      val base = "$label - ${id.humanizeMeterKey()}"
      add(
        ExportMeterSeries(
          meterKey = meterKey,
          componentId = id,
          infoLabel = "Current $base",
          columnHeader = "$base ($unitLower)",
        )
      )
    }
    if (hasUnassigned) {
      val base = "$label - Unassigned"
      add(
        ExportMeterSeries(
          meterKey = meterKey,
          componentId = "",
          infoLabel = "Current $base",
          columnHeader = "$base ($unitLower)",
        )
      )
    }
  }
}

internal fun List<MaintenanceLog>.hasUnattributedReading(meterKey: String): Boolean =
  any { it.readingFor(meterKey, "") != null }

internal fun List<MaintenanceLog>.hasAttributedReading(meterKey: String): Boolean =
  any { log ->
    log.readings.any {
      it.meter_key == meterKey && it.component_id.isNotBlank() && it.value_ > 0.0
    }
  }

internal fun List<CurrentReading>.hasUnattributedCurrentReading(meterKey: String): Boolean =
  any { it.meterKey == meterKey && it.componentId.isBlank() && it.value > 0.0 }

internal fun MaintenanceLog.readingForSeries(series: ExportMeterSeries): Double? =
  if (series.componentId == null) {
    readingFor(series.meterKey)
  } else {
    readingFor(series.meterKey, series.componentId)
  }

internal fun MaintenanceLog.readingForComponentOrUnassigned(
  meterKey: String,
  componentId: String?,
): Double? =
  if (componentId != null) {
    readingFor(meterKey, componentId) ?: readingFor(meterKey, "")
  } else {
    readingFor(meterKey)
  }

internal fun currentReadingForSeries(
  series: ExportMeterSeries,
  currentReadings: List<CurrentReading>,
): CurrentReading? {
  if (series.componentId != null) {
    return currentReadings.firstOrNull {
      it.meterKey == series.meterKey && it.componentId == series.componentId
    }
  }
  return currentReadings
    .filter { it.meterKey == series.meterKey }
    .maxWithOrNull(
      compareBy<CurrentReading, LocalDate?>(nullsFirst()) { it.asOf }
        .thenBy { it.value }
    )
}

internal fun String.humanizeMeterKey(): String =
  split('_', '-')
    .filter { it.isNotBlank() }
    .joinToString(" ") { token ->
      token.replaceFirstChar { ch -> ch.uppercase() }
    }
    .ifBlank { this }

private fun collectAttributedComponentIds(
  meterKey: String,
  logs: List<MaintenanceLog>,
  currentReadings: List<CurrentReading>,
): List<String> =
  buildList {
    logs.forEach { log ->
      log.readings.forEach { reading ->
        if (reading.meter_key == meterKey && reading.value_ > 0.0) {
          reading.component_id.trim()
            .takeIf { it.isNotEmpty() }
            ?.let(::add)
        }
      }
    }
    currentReadings.forEach { reading ->
      if (reading.meterKey == meterKey && reading.value > 0.0) {
        reading.componentId.trim()
          .takeIf { it.isNotEmpty() }
          ?.let(::add)
      }
    }
  }.distinct()

private fun disambiguateComponentDisplayNames(
  slotComponents: List<ResolvedSlotComponent>,
  slot: ComponentSlot?,
  slotKey: String,
): List<NamedSlotComponent> {
  val titleKey = slot?.spec_fields?.firstOrNull { it.title_candidate }?.key
  val slotFallback =
    slot?.label?.ifBlank { slot.slot_key } ?: slotKey.humanizeMeterKey()
  val rawNames = slotComponents.map { entry ->
    val component = entry.component
    component.label.trim()
      .takeIf { it.isNotEmpty() }
      ?: titleKey?.let { key ->
        component.specValue(key)
          .trim()
          .takeIf { it.isNotEmpty() }
      }
      ?: "$slotFallback ${entry.index + 1}"
  }
  return slotComponents.mapIndexed { i, entry ->
    val name = rawNames[i]
    val duplicateCount = rawNames.count { it == name }
    val finalName = if (duplicateCount > 1) "$name ${entry.index + 1}" else name
    NamedSlotComponent(entry, finalName)
  }
}

private data class CachedSlotComponents(
  val slotKey: String,
  val components: List<ResolvedSlotComponent>,
)

private data class NamedSlotComponent(
  val entry: ResolvedSlotComponent,
  val displayName: String,
)
