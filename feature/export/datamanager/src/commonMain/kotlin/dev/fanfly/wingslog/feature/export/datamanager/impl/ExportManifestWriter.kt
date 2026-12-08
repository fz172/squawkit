package dev.fanfly.wingslog.feature.export.datamanager.impl

/**
 * Versioned machine-readable manifest emitted at the root of every export ZIP (`manifest.json`).
 */
data class ExportArchiveManifest(
  val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
  val generatedAt: String,
  val timeZone: String,
  val appVersion: String,
  val dateRange: ManifestDateRange,
  val formats: List<String>,
  val includeRawDataLogs: Boolean,
  val things: List<ManifestThing>,
) {
  companion object {
    const val CURRENT_SCHEMA_VERSION = 1
  }
}

data class ManifestDateRange(
  val kind: String,
  val label: String,
  val months: Int? = null,
  val start: String? = null,
  val end: String? = null,
)

data class ManifestThing(
  val id: String,
  val folder: String,
  val label: String,
  val templateId: String,
  val templateVersion: Int,
  val category: String,
  val workbookPath: String? = null,
  val pdfPath: String? = null,
  val tables: List<ManifestTable>,
  val attachments: List<ManifestAttachment>,
  val dataLogs: List<ManifestDataLog> = emptyList(),
  val notes: List<String> = emptyList(),
)

data class ManifestTable(
  val sheetName: String,
  val csvPath: String? = null,
  val includeInPdf: Boolean,
  val rowCount: Int,
)

data class ManifestAttachment(
  val id: String,
  val name: String,
  val type: String,
  val mimeType: String? = null,
  val sizeBytes: Long,
  val sha256: String? = null,
  val relativePath: String? = null,
  val url: String? = null,
  val dataLogId: String? = null,
  val openPage: Int = 0,
)

data class ManifestDataLog(
  val id: String,
  val fileName: String,
  val sizeBytes: Long,
  val sha256: String? = null,
  val relativePath: String? = null,
)

/**
 * Pure-Kotlin RFC-8259 JSON serializer for [ExportArchiveManifest] with deterministic key order.
 */
class ExportManifestWriter {

  fun write(manifest: ExportArchiveManifest): String =
    buildString {
      append("{\n")
      appendIntField(1, "schemaVersion", manifest.schemaVersion, trailingComma = true)
      appendStringField(1, "generatedAt", manifest.generatedAt, trailingComma = true)
      appendStringField(1, "timeZone", manifest.timeZone, trailingComma = true)
      appendStringField(1, "appVersion", manifest.appVersion, trailingComma = true)
      appendDateRange(1, manifest.dateRange)
      appendStringListField(1, "formats", manifest.formats, trailingComma = true)
      appendBooleanField(
        indentLevel = 1,
        name = "includeRawDataLogs",
        value = manifest.includeRawDataLogs,
        trailingComma = true,
      )
      appendThings(1, manifest.things)
      append("}\n")
    }

  private fun StringBuilder.appendDateRange(indentLevel: Int, range: ManifestDateRange) {
    indent(indentLevel)
    append("\"dateRange\": {\n")
    appendStringField(indentLevel + 1, "kind", range.kind, trailingComma = true)
    appendStringField(indentLevel + 1, "label", range.label, trailingComma = true)
    appendNullableIntField(indentLevel + 1, "months", range.months, trailingComma = true)
    appendNullableStringField(indentLevel + 1, "start", range.start, trailingComma = true)
    appendNullableStringField(indentLevel + 1, "end", range.end, trailingComma = false)
    indent(indentLevel)
    append("},\n")
  }

  private fun StringBuilder.appendThings(indentLevel: Int, things: List<ManifestThing>) {
    indent(indentLevel)
    if (things.isEmpty()) {
      append("\"things\": []\n")
      return
    }
    append("\"things\": [\n")
    things.forEachIndexed { index, thing ->
      indent(indentLevel + 1)
      append("{\n")
      appendStringField(indentLevel + 2, "id", thing.id, trailingComma = true)
      appendStringField(indentLevel + 2, "folder", thing.folder, trailingComma = true)
      appendStringField(indentLevel + 2, "label", thing.label, trailingComma = true)
      appendStringField(indentLevel + 2, "templateId", thing.templateId, trailingComma = true)
      appendIntField(indentLevel + 2, "templateVersion", thing.templateVersion, trailingComma = true)
      appendStringField(indentLevel + 2, "category", thing.category, trailingComma = true)
      appendNullableStringField(indentLevel + 2, "workbookPath", thing.workbookPath, trailingComma = true)
      appendNullableStringField(indentLevel + 2, "pdfPath", thing.pdfPath, trailingComma = true)
      appendTables(indentLevel + 2, thing.tables)
      appendAttachments(indentLevel + 2, thing.attachments)
      appendDataLogs(indentLevel + 2, thing.dataLogs)
      appendStringListField(indentLevel + 2, "notes", thing.notes, trailingComma = false)
      indent(indentLevel + 1)
      append(if (index < things.lastIndex) "},\n" else "}\n")
    }
    indent(indentLevel)
    append("]\n")
  }

  private fun StringBuilder.appendTables(indentLevel: Int, tables: List<ManifestTable>) {
    indent(indentLevel)
    if (tables.isEmpty()) {
      append("\"tables\": [],\n")
      return
    }
    append("\"tables\": [\n")
    tables.forEachIndexed { index, table ->
      indent(indentLevel + 1)
      append("{\n")
      appendStringField(indentLevel + 2, "sheetName", table.sheetName, trailingComma = true)
      appendNullableStringField(indentLevel + 2, "csvPath", table.csvPath, trailingComma = true)
      appendBooleanField(indentLevel + 2, "includeInPdf", table.includeInPdf, trailingComma = true)
      appendIntField(indentLevel + 2, "rowCount", table.rowCount, trailingComma = false)
      indent(indentLevel + 1)
      append(if (index < tables.lastIndex) "},\n" else "}\n")
    }
    indent(indentLevel)
    append("],\n")
  }

  private fun StringBuilder.appendAttachments(
    indentLevel: Int,
    attachments: List<ManifestAttachment>,
  ) {
    indent(indentLevel)
    if (attachments.isEmpty()) {
      append("\"attachments\": [],\n")
      return
    }
    append("\"attachments\": [\n")
    attachments.forEachIndexed { index, att ->
      indent(indentLevel + 1)
      append("{\n")
      appendStringField(indentLevel + 2, "id", att.id, trailingComma = true)
      appendStringField(indentLevel + 2, "name", att.name, trailingComma = true)
      appendStringField(indentLevel + 2, "type", att.type, trailingComma = true)
      appendNullableStringField(indentLevel + 2, "mimeType", att.mimeType, trailingComma = true)
      appendLongField(indentLevel + 2, "sizeBytes", att.sizeBytes, trailingComma = true)
      appendNullableStringField(indentLevel + 2, "sha256", att.sha256, trailingComma = true)
      appendNullableStringField(indentLevel + 2, "relativePath", att.relativePath, trailingComma = true)
      appendNullableStringField(indentLevel + 2, "url", att.url, trailingComma = true)
      appendNullableStringField(indentLevel + 2, "dataLogId", att.dataLogId, trailingComma = true)
      appendIntField(indentLevel + 2, "openPage", att.openPage, trailingComma = false)
      indent(indentLevel + 1)
      append(if (index < attachments.lastIndex) "},\n" else "}\n")
    }
    indent(indentLevel)
    append("],\n")
  }

  private fun StringBuilder.appendDataLogs(indentLevel: Int, dataLogs: List<ManifestDataLog>) {
    indent(indentLevel)
    if (dataLogs.isEmpty()) {
      append("\"dataLogs\": [],\n")
      return
    }
    append("\"dataLogs\": [\n")
    dataLogs.forEachIndexed { index, dataLog ->
      indent(indentLevel + 1)
      append("{\n")
      appendStringField(indentLevel + 2, "id", dataLog.id, trailingComma = true)
      appendStringField(indentLevel + 2, "fileName", dataLog.fileName, trailingComma = true)
      appendLongField(indentLevel + 2, "sizeBytes", dataLog.sizeBytes, trailingComma = true)
      appendNullableStringField(indentLevel + 2, "sha256", dataLog.sha256, trailingComma = true)
      appendNullableStringField(
        indentLevel = 2 + indentLevel,
        name = "relativePath",
        value = dataLog.relativePath,
        trailingComma = false,
      )
      indent(indentLevel + 1)
      append(if (index < dataLogs.lastIndex) "},\n" else "}\n")
    }
    indent(indentLevel)
    append("],\n")
  }

  private fun StringBuilder.appendStringListField(
    indentLevel: Int,
    name: String,
    values: List<String>,
    trailingComma: Boolean,
  ) {
    indent(indentLevel)
    append("\"$name\": ")
    if (values.isEmpty()) {
      append("[]")
    } else {
      append("[")
      values.forEachIndexed { index, item ->
        if (index > 0) append(", ")
        appendJsonString(item)
      }
      append("]")
    }
    append(if (trailingComma) ",\n" else "\n")
  }

  private fun StringBuilder.appendStringField(
    indentLevel: Int,
    name: String,
    value: String,
    trailingComma: Boolean,
  ) {
    indent(indentLevel)
    append("\"$name\": ")
    appendJsonString(value)
    append(if (trailingComma) ",\n" else "\n")
  }

  private fun StringBuilder.appendNullableStringField(
    indentLevel: Int,
    name: String,
    value: String?,
    trailingComma: Boolean,
  ) {
    indent(indentLevel)
    append("\"$name\": ")
    if (value == null) append("null") else appendJsonString(value)
    append(if (trailingComma) ",\n" else "\n")
  }

  private fun StringBuilder.appendIntField(
    indentLevel: Int,
    name: String,
    value: Int,
    trailingComma: Boolean,
  ) {
    indent(indentLevel)
    append("\"$name\": $value")
    append(if (trailingComma) ",\n" else "\n")
  }

  private fun StringBuilder.appendNullableIntField(
    indentLevel: Int,
    name: String,
    value: Int?,
    trailingComma: Boolean,
  ) {
    indent(indentLevel)
    append("\"$name\": ${value?.toString() ?: "null"}")
    append(if (trailingComma) ",\n" else "\n")
  }

  private fun StringBuilder.appendLongField(
    indentLevel: Int,
    name: String,
    value: Long,
    trailingComma: Boolean,
  ) {
    indent(indentLevel)
    append("\"$name\": $value")
    append(if (trailingComma) ",\n" else "\n")
  }

  private fun StringBuilder.appendBooleanField(
    indentLevel: Int,
    name: String,
    value: Boolean,
    trailingComma: Boolean,
  ) {
    indent(indentLevel)
    append("\"$name\": $value")
    append(if (trailingComma) ",\n" else "\n")
  }

  private fun StringBuilder.indent(level: Int) {
    repeat(level) { append("  ") }
  }

  private fun StringBuilder.appendJsonString(raw: String) {
    append('"')
    raw.forEach { ch ->
      when (ch) {
        '"' -> append("\\\"")
        '\\' -> append("\\\\")
        '\b' -> append("\\b")
        '\u000C' -> append("\\f")
        '\n' -> append("\\n")
        '\r' -> append("\\r")
        '\t' -> append("\\t")
        else -> if (ch.code < 0x20) {
          append("\\u")
          append(ch.code.toString(16).padStart(4, '0'))
        } else {
          append(ch)
        }
      }
    }
    append('"')
  }
}
