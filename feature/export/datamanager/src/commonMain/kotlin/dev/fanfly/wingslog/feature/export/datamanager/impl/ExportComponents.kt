package dev.fanfly.wingslog.feature.export.datamanager.impl

import dev.fanfly.wingslog.core.template.ComponentField
import dev.fanfly.wingslog.core.template.specValue
import dev.fanfly.wingslog.thing.Component
import dev.fanfly.wingslog.thing.ComponentSlot
import dev.fanfly.wingslog.thing.SpecField
import dev.fanfly.wingslog.thing.Thing
import dev.fanfly.wingslog.thing.ThingTemplate

internal data class ExportComponentSpec(
  val key: String,
  val label: String,
  val value: String,
  val isTitleCandidate: Boolean,
)

internal data class ExportComponentEntry(
  val component: Component,
  val slot: ComponentSlot?,
  val slotLabel: String,
  val displayName: String,
  val cardTitle: String,
  val parentPathLabel: String,
  val declaredFields: List<ComponentField>,
  val make: String,
  val model: String,
  val serial: String,
  val specFields: List<ExportComponentSpec>,
)

internal data class ComponentSpecColumn(
  val key: String,
  val label: String,
)

/** Empty `spec_keys` means all three, so a preset that has not thought about it is unchanged. */
internal fun ComponentSlot.declaredFields(): List<ComponentField> =
  if (spec_keys.isEmpty()) ComponentField.entries
  else ComponentField.entries.filter { it.key in spec_keys }

internal fun ComponentField.exportLabel(): String = when (this) {
  ComponentField.MAKE -> "Make"
  ComponentField.MODEL -> "Model"
  ComponentField.SERIAL -> "Serial"
}

/**
 * Walks [thing.components] against [template.component_slots] recursively, sorting chip-ordered
 * siblings by `chipOrder` and collecting all declared and custom [Component.spec] fields.
 */
internal fun collectExportComponents(
  thing: Thing,
  template: ThingTemplate?,
): List<ExportComponentEntry> {
  if (template?.capabilities?.components != true || thing.components.isEmpty()) {
    return emptyList()
  }
  val entries = mutableListOf<ExportComponentEntry>()
  val visited = mutableListOf<Component>()

  fun walkSlots(
    slots: List<ComponentSlot>,
    siblings: List<Component>,
    parentPathLabel: String,
  ) {
    slots.forEach { slot ->
      val matching = siblings.filter { it.slot_key == slot.slot_key }
      if (matching.isEmpty()) return@forEach
      val titleField = slot.spec_fields.firstOrNull { it.title_candidate }
      val sortedSiblings = if (titleField != null) {
        matching.sortedBy { component ->
          val value = component.specValue(titleField.key).trim()
          titleField.options.indexOf(value).takeIf { it >= 0 } ?: Int.MAX_VALUE
        }
      } else {
        matching
      }
      val slotLabel = slot.label.ifBlank { slot.slot_key.humanizeMeterKey() }
      val declaredFields = slot.declaredFields()
      val declaredSpecKeys = slot.spec_fields.map { it.key }.toSet()
      sortedSiblings.forEachIndexed { index, component ->
        visited += component
        val explicitLabel = component.label.trim().takeIf { it.isNotEmpty() }
        val titleSpecValue = titleField
          ?.let { component.specValue(it.key).trim() }
          ?.takeIf { it.isNotEmpty() }
        val ordinalName =
          if (sortedSiblings.size <= 1) slotLabel else "$slotLabel ${index + 1}"
        val displayName = explicitLabel ?: titleSpecValue ?: ordinalName
        val cardTitle = resolveCardTitle(
          explicitLabel = explicitLabel,
          titleSpecValue = titleSpecValue,
          slotLabel = slotLabel,
          ordinalName = ordinalName,
        )
        entries += ExportComponentEntry(
          component = component,
          slot = slot,
          slotLabel = slotLabel,
          displayName = displayName,
          cardTitle = cardTitle,
          parentPathLabel = parentPathLabel,
          declaredFields = declaredFields,
          make = if (ComponentField.MAKE in declaredFields) component.make else "",
          model = if (ComponentField.MODEL in declaredFields) component.model else "",
          serial = if (ComponentField.SERIAL in declaredFields) component.serial else "",
          specFields = buildComponentSpecs(
            component = component,
            declaredSpecFields = slot.spec_fields,
            declaredSpecKeys = declaredSpecKeys,
          ),
        )
        if (slot.children.isNotEmpty() || component.children.isNotEmpty()) {
          val nextParent =
            if (parentPathLabel.isBlank()) displayName else "$parentPathLabel > $displayName"
          walkSlots(slot.children, component.children, nextParent)
        }
      }
    }
  }

  fun walkRemaining(
    siblings: List<Component>,
    parentPathLabel: String,
  ) {
    siblings.forEach { component ->
      val existing = entries.firstOrNull { it.component === component }
      val displayName = if (existing != null) {
        existing.displayName
      } else {
        visited += component
        val slotLabel = component.slot_key.ifBlank { "Component" }.humanizeMeterKey()
        val explicitLabel = component.label.trim().takeIf { it.isNotEmpty() }
        val name = explicitLabel ?: slotLabel
        val cardTitle = if (explicitLabel != null) {
          if (explicitLabel.contains(slotLabel, ignoreCase = true)) explicitLabel
          else "$explicitLabel ($slotLabel)"
        } else {
          slotLabel
        }
        entries += ExportComponentEntry(
          component = component,
          slot = null,
          slotLabel = slotLabel,
          displayName = name,
          cardTitle = cardTitle,
          parentPathLabel = parentPathLabel,
          declaredFields = ComponentField.entries,
          make = component.make,
          model = component.model,
          serial = component.serial,
          specFields = buildComponentSpecs(
            component = component,
            declaredSpecFields = emptyList(),
            declaredSpecKeys = emptySet(),
          ),
        )
        name
      }
      if (component.children.isNotEmpty()) {
        val nextParent =
          if (parentPathLabel.isBlank()) displayName else "$parentPathLabel > $displayName"
        walkRemaining(component.children, nextParent)
      }
    }
  }

  walkSlots(template.component_slots, thing.components, parentPathLabel = "")
  if (visited.size < countTreeNodes(thing.components)) {
    walkRemaining(thing.components, parentPathLabel = "")
  }
  return entries
}

internal fun componentSpecColumns(entries: List<ExportComponentEntry>): List<ComponentSpecColumn> {
  val columns = mutableListOf<ComponentSpecColumn>()
  val seenKeys = mutableSetOf<String>()
  entries.forEach { entry ->
    entry.slot?.spec_fields.orEmpty().forEach { field ->
      if (seenKeys.add(field.key)) {
        columns += ComponentSpecColumn(
          key = field.key,
          label = field.label.ifBlank { field.key },
        )
      }
    }
  }
  entries.flatMap { it.specFields }
    .filter { it.key !in seenKeys }
    .sortedBy { it.key }
    .forEach { spec ->
      if (seenKeys.add(spec.key)) {
        columns += ComponentSpecColumn(
          key = spec.key,
          label = spec.label,
        )
      }
    }
  return columns
}

internal fun genericComponentTableRows(entries: List<ExportComponentEntry>): List<List<String>> {
  val showParent = entries.any { it.parentPathLabel.isNotBlank() }
  val showMake = entries.any { ComponentField.MAKE in it.declaredFields || it.make.isNotBlank() }
  val showModel = entries.any { ComponentField.MODEL in it.declaredFields || it.model.isNotBlank() }
  val showSerial = entries.any { ComponentField.SERIAL in it.declaredFields || it.serial.isNotBlank() }
  val specColumns = componentSpecColumns(entries)
  return buildList {
    add(
      buildList {
        add("Slot")
        add("Name")
        if (showParent) add("Parent")
        if (showMake) add("Make")
        if (showModel) add("Model")
        if (showSerial) add("Serial")
        specColumns.forEach { add(it.label) }
      }
    )
    entries.forEach { entry ->
      add(
        buildList {
          add(entry.slotLabel)
          add(entry.displayName)
          if (showParent) add(entry.parentPathLabel)
          if (showMake) add(entry.make)
          if (showModel) add(entry.model)
          if (showSerial) add(entry.serial)
          specColumns.forEach { col ->
            add(entry.specFields.firstOrNull { it.key == col.key }?.value.orEmpty())
          }
        }
      )
    }
  }
}

private fun resolveCardTitle(
  explicitLabel: String?,
  titleSpecValue: String?,
  slotLabel: String,
  ordinalName: String,
): String =
  when {
    explicitLabel != null -> when {
      titleSpecValue != null && !explicitLabel.contains(titleSpecValue, ignoreCase = true) ->
        "$explicitLabel — ${formatTitledSlot(titleSpecValue, slotLabel)}"

      explicitLabel.contains(slotLabel, ignoreCase = true) -> explicitLabel
      else -> "$explicitLabel ($slotLabel)"
    }

    titleSpecValue != null -> formatTitledSlot(titleSpecValue, slotLabel)
    else -> ordinalName
  }

private fun formatTitledSlot(titleSpecValue: String, slotLabel: String): String =
  if (titleSpecValue.contains(slotLabel, ignoreCase = true)) titleSpecValue
  else "$titleSpecValue $slotLabel"

private fun buildComponentSpecs(
  component: Component,
  declaredSpecFields: List<SpecField>,
  declaredSpecKeys: Set<String>,
): List<ExportComponentSpec> =
  buildList {
    declaredSpecFields.forEach { field ->
      val value = component.specValue(field.key).trim()
      if (value.isNotEmpty()) {
        add(
          ExportComponentSpec(
            key = field.key,
            label = field.label.ifBlank { field.key },
            value = value,
            isTitleCandidate = field.title_candidate,
          )
        )
      }
    }
    component.spec
      .filter { it.key !in declaredSpecKeys && it.value_.trim().isNotEmpty() }
      .sortedBy { it.key }
      .distinctBy { it.key }
      .forEach { spec ->
        add(
          ExportComponentSpec(
            key = spec.key,
            label = spec.label.trim().ifEmpty { spec.key.humanizeMeterKey() },
            value = spec.value_.trim(),
            isTitleCandidate = false,
          )
        )
      }
  }

private fun countTreeNodes(components: List<Component>): Int =
  components.sumOf { 1 + countTreeNodes(it.children) }
