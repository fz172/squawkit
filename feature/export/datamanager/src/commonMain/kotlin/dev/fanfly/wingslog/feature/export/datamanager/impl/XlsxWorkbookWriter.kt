package dev.fanfly.wingslog.feature.export.datamanager.impl

import dev.fanfly.wingslog.core.file.ZipEntryPayload
import dev.fanfly.wingslog.core.file.ZipFileWriter
import kotlinx.datetime.LocalDate

/**
 * Writes a minimal Office Open XML workbook with one worksheet per export table.
 *
 * Numeric meter values, counts, and ISO dates are emitted as typed spreadsheet cells (`t="n"`
 * with appropriate OOXML number/date styles) so Excel and Google Sheets preserve formatted display
 * while supporting native sorting and formulas (#1481). Text identifiers (`Model`, `Serial Number`,
 * `Cert #`, leading-zero strings, etc.) remain inline strings (`t="inlineStr"`).
 */
class XlsxWorkbookWriter(
  private val zipFileWriter: ZipFileWriter = ZipFileWriter(),
) {

  /**
   * Serializes [sheets] into an `.xlsx` workbook.
   */
  suspend fun write(sheets: List<XlsxSheet>): ByteArray {
    require(sheets.isNotEmpty()) { "XLSX workbook must contain at least one sheet." }
    val safeSheets = sheets.withUniqueNames()
    val entries = buildList {
      add(xmlEntry("[Content_Types].xml", contentTypes(safeSheets.size)))
      add(xmlEntry("_rels/.rels", rootRelationships()))
      add(xmlEntry("xl/workbook.xml", workbook(safeSheets)))
      add(
        xmlEntry(
          "xl/_rels/workbook.xml.rels",
          workbookRelationships(safeSheets.size)
        )
      )
      add(xmlEntry("xl/styles.xml", styles()))
      safeSheets.forEachIndexed { index, sheet ->
        add(
          xmlEntry(
            "xl/worksheets/sheet${index + 1}.xml",
            worksheet(sheet.rows)
          )
        )
      }
    }
    return zipFileWriter.write(entries)
  }

  private fun List<XlsxSheet>.withUniqueNames(): List<XlsxSheet> {
    val used = mutableSetOf<String>()
    return map { sheet ->
      val base = sheet.name.safeSheetName()
      var candidate = base
      var suffix = 2
      while (!used.add(candidate)) {
        val tail = " ($suffix)"
        candidate = base.take(MAX_SHEET_NAME_LENGTH - tail.length) + tail
        suffix += 1
      }
      sheet.copy(name = candidate)
    }
  }

  private fun xmlEntry(path: String, xml: String) =
    ZipEntryPayload(path = path, bytes = xml.encodeToByteArray())

  private fun contentTypes(sheetCount: Int) = buildString {
    appendXmlHeader()
    append("""<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""")
    append("""<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""")
    append("""<Default Extension="xml" ContentType="application/xml"/>""")
    append("""<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>""")
    append("""<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>""")
    repeat(sheetCount) { index ->
      append("""<Override PartName="/xl/worksheets/sheet${index + 1}.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>""")
    }
    append("</Types>")
  }

  private fun rootRelationships() = buildString {
    appendXmlHeader()
    append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
    append("""<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>""")
    append("</Relationships>")
  }

  private fun workbook(sheets: List<XlsxSheet>) = buildString {
    appendXmlHeader()
    append("""<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" """)
    append("""xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">""")
    append("<sheets>")
    sheets.forEachIndexed { index, sheet ->
      append("""<sheet name="${sheet.name.escapeXml()}" sheetId="${index + 1}" r:id="rId${index + 1}"/>""")
    }
    append("</sheets></workbook>")
  }

  private fun workbookRelationships(sheetCount: Int) = buildString {
    appendXmlHeader()
    append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
    repeat(sheetCount) { index ->
      append("""<Relationship Id="rId${index + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet${index + 1}.xml"/>""")
    }
    append("""<Relationship Id="rId${sheetCount + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>""")
    append("</Relationships>")
  }

  private fun styles() = buildString {
    appendXmlHeader()
    append("""<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""")
    append("""<numFmts count="3">""")
    append("""<numFmt numFmtId="$NUM_FMT_DATE" formatCode="yyyy-mm-dd"/>""")
    append("""<numFmt numFmtId="$NUM_FMT_DECIMAL_1" formatCode="0.0"/>""")
    append("""<numFmt numFmtId="$NUM_FMT_DATE_TIME" formatCode="yyyy-mm-dd hh:mm"/>""")
    append("""</numFmts>""")
    append("""<fonts count="1"><font><sz val="11"/><name val="Calibri"/></font></fonts>""")
    append("""<fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills>""")
    append("""<borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>""")
    append("""<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>""")
    append("""<cellXfs count="6">""")
    append("""<xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>""")
    append("""<xf numFmtId="$NUM_FMT_DATE" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>""")
    append("""<xf numFmtId="1" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>""")
    append("""<xf numFmtId="$NUM_FMT_DECIMAL_1" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>""")
    append("""<xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>""")
    append("""<xf numFmtId="$NUM_FMT_DATE_TIME" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>""")
    append("""</cellXfs>""")
    append("</styleSheet>")
  }

  private fun worksheet(rows: List<List<String>>) = buildString {
    appendXmlHeader()
    append("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""")
    append("<sheetData>")
    // Track table headers across optional key/value metadata preludes separated by blank rows.
    var activeHeaders: List<String>? = null
    rows.forEachIndexed { rowIndex, row ->
      append("""<row r="${rowIndex + 1}">""")
      val isBlankRow = row.all { it.isBlank() }
      when {
        isBlankRow -> {
          activeHeaders = null
          row.forEachIndexed { columnIndex, value ->
            appendTextCell(rowIndex, columnIndex, value)
          }
        }

        activeHeaders == null -> {
          activeHeaders = row
          row.forEachIndexed { columnIndex, value ->
            appendTextCell(rowIndex, columnIndex, value)
          }
        }

        else -> {
          val headers = activeHeaders
          val isKeyValueTable = headers == KEY_VALUE_HEADERS
          row.forEachIndexed { columnIndex, value ->
            val fieldHeader = when {
              isKeyValueTable && columnIndex == 0 -> KEY_VALUE_HEADERS[0]
              isKeyValueTable && columnIndex == 1 -> row.firstOrNull()
              else -> headers.getOrNull(columnIndex)
            }
            when (val typed = classifyCell(value, fieldHeader)) {
              is XlsxTypedCell.Number -> appendNumberCell(
                rowIndex = rowIndex,
                columnIndex = columnIndex,
                rawNumber = typed.rawNumber,
                styleIndex = typed.styleIndex,
              )

              is XlsxTypedCell.Text -> appendTextCell(
                rowIndex = rowIndex,
                columnIndex = columnIndex,
                text = typed.text,
              )
            }
          }
        }
      }
      append("</row>")
    }
    append("</sheetData></worksheet>")
  }

  private fun StringBuilder.appendNumberCell(
    rowIndex: Int,
    columnIndex: Int,
    rawNumber: String,
    styleIndex: Int,
  ) {
    append("""<c r="${columnName(columnIndex)}${rowIndex + 1}" t="n" s="$styleIndex"><v>""")
    append(rawNumber)
    append("</v></c>")
  }

  private fun StringBuilder.appendTextCell(
    rowIndex: Int,
    columnIndex: Int,
    text: String,
  ) {
    append("""<c r="${columnName(columnIndex)}${rowIndex + 1}" t="inlineStr"><is><t xml:space="preserve">""")
    append(text.escapeXml())
    append("</t></is></c>")
  }

  private fun classifyCell(value: String, fieldHeader: String?): XlsxTypedCell {
    if (value.isBlank() || isTextOnlyHeader(fieldHeader)) {
      return XlsxTypedCell.Text(value)
    }

    if (ISO_DATE_REGEX.matches(value)) {
      val date = runCatching { LocalDate.parse(value) }.getOrNull()
      if (date != null && date >= EXCEL_MIN_DATE) {
        return XlsxTypedCell.Number(
          rawNumber = date.toExcelSerialDate().toString(),
          styleIndex = STYLE_DATE,
        )
      }
    }

    ISO_DATE_TIME_REGEX.matchEntire(value)?.let { match ->
      val date = runCatching { LocalDate.parse(match.groupValues[1]) }.getOrNull()
      val hour = match.groupValues[2].toIntOrNull()
      val minute = match.groupValues[3].toIntOrNull()
      if (date != null && date >= EXCEL_MIN_DATE && hour in 0..23 && minute in 0..59) {
        val serialDays = date.toExcelSerialDate()
        val raw = if (hour == 0 && minute == 0) {
          serialDays.toString()
        } else {
          (serialDays + ((hour!! * 60 + minute!!) / 1440.0)).toString()
        }
        return XlsxTypedCell.Number(
          rawNumber = raw,
          styleIndex = STYLE_DATE_TIME,
        )
      }
    }

    if (NUMERIC_REGEX.matches(value)) {
      val integerPart = value.removePrefix("-").substringBefore('.')
      if (integerPart.length <= MAX_EXCEL_SIGNIFICANT_DIGITS &&
        value.toDoubleOrNull()?.isFinite() == true
      ) {
        val dotIndex = value.indexOf('.')
        val styleIndex = when {
          dotIndex < 0 -> STYLE_INTEGER
          value.length - dotIndex - 1 == 1 -> STYLE_DECIMAL_1
          else -> STYLE_DECIMAL_GENERAL
        }
        return XlsxTypedCell.Number(rawNumber = value, styleIndex = styleIndex)
      }
    }

    return XlsxTypedCell.Text(value)
  }

  private fun isTextOnlyHeader(header: String?): Boolean {
    val key = header?.trim()?.lowercase() ?: return false
    if (key in TEXT_ONLY_HEADERS) return true
    if (key.startsWith("collaborator ")) return true
    if (key.startsWith("blade ") && (
        key.endsWith("serial") || key.endsWith("make") || key.endsWith("model")
      )
    ) {
      return true
    }
    return false
  }

  /**
   * Converts a Gregorian [LocalDate] (>= 1900-01-01) to the 1900-epoch Excel serial date.
   * Excel treats 1900 as a leap year (serial 60 = 1900-02-29), so dates before 1900-03-01 are
   * shifted back by 1 day relative to the naive 1899-12-30 epoch.
   */
  private fun LocalDate.toExcelSerialDate(): Int {
    val raw = (toEpochDays() - EXCEL_EPOCH_BASE.toEpochDays()).toInt()
    return if (this < EXCEL_LEAP_BUG_CUTOFF) raw - 1 else raw
  }

  private fun StringBuilder.appendXmlHeader() {
    append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
  }

  private fun String.safeSheetName(): String =
    replace(Regex("""[\[\]:*?/\\]"""), " ")
      .replace(Regex("\\s+"), " ")
      .trim()
      .ifBlank { "Sheet" }
      .take(MAX_SHEET_NAME_LENGTH)

  private fun String.escapeXml(): String =
    buildString {
      this@escapeXml.forEach { char ->
        when (char) {
          '&' -> append("&amp;")
          '<' -> append("&lt;")
          '>' -> append("&gt;")
          '"' -> append("&quot;")
          '\'' -> append("&apos;")
          else -> append(char)
        }
      }
    }

  private fun columnName(index: Int): String {
    var value = index + 1
    val chars = mutableListOf<Char>()
    while (value > 0) {
      value -= 1
      chars += ('A'.code + value % 26).toChar()
      value /= 26
    }
    return chars.asReversed()
      .joinToString("")
  }

  private sealed interface XlsxTypedCell {
    data class Number(val rawNumber: String, val styleIndex: Int) : XlsxTypedCell
    data class Text(val text: String) : XlsxTypedCell
  }

  private companion object {
    const val MAX_SHEET_NAME_LENGTH = 31
    const val MAX_EXCEL_SIGNIFICANT_DIGITS = 15

    const val NUM_FMT_DATE = 164
    const val NUM_FMT_DECIMAL_1 = 165
    const val NUM_FMT_DATE_TIME = 166

    const val STYLE_DATE = 1
    const val STYLE_INTEGER = 2
    const val STYLE_DECIMAL_1 = 3
    const val STYLE_DECIMAL_GENERAL = 4
    const val STYLE_DATE_TIME = 5

    val KEY_VALUE_HEADERS = listOf("Field", "Value")
    val EXCEL_EPOCH_BASE = LocalDate(1899, 12, 30)
    val EXCEL_MIN_DATE = LocalDate(1900, 1, 1)
    val EXCEL_LEAP_BUG_CUTOFF = LocalDate(1900, 3, 1)

    val ISO_DATE_REGEX = Regex("""^\d{4}-\d{2}-\d{2}$""")
    val ISO_DATE_TIME_REGEX = Regex("""^(\d{4}-\d{2}-\d{2}) (\d{2}):(\d{2})$""")
    val NUMERIC_REGEX = Regex("""^-?(?:0|[1-9]\d*)(?:\.\d+)?$""")

    val TEXT_ONLY_HEADERS = setOf(
      "field",
      "tail number",
      "registration",
      "make",
      "model",
      "serial",
      "serial number",
      "vin",
      "license plate",
      "hull id",
      "hin",
      "name",
      "address",
      "category",
      "template version",
      "export app version",
      "export generated",
      "export period",
      "title",
      "description",
      "work description",
      "inspections",
      "services completed",
      "reference numbers",
      "ref #",
      "authority",
      "auth.",
      "schedule",
      "squawks",
      "squawks addressed",
      "issues addressed",
      "addressed by",
      "technician",
      "mechanic",
      "person",
      "cert",
      "cert type",
      "cert #",
      "cert numbers",
      "numbers",
      "certifications",
      "roles",
      "profile",
      "attachments",
      "notes",
      "details",
      "comment",
      "author",
      "parent type",
      "parent title",
      "slot",
      "position",
      "route",
      "avionics",
      "sampling",
      "series summary",
      "file",
      "status",
      "priority",
      "session",
      "one-time",
      "component",
      "type",
      "duration",
    )
  }
}
