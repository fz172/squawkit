package dev.fanfly.wingslog.feature.export.datamanager.impl

import kotlin.math.max

/**
 * Pure-Kotlin PDF renderer for the per-thing export document.
 *
 * The output intentionally uses a small subset of PDF 1.4 primitives so it remains portable
 * across Android/JVM and iOS/native without introducing a platform PDF dependency.
 */
class PdfExportWriter : ThingPdfWriter {
  override fun write(document: ThingPdfDocument): ByteArray {
    val layout = PdfLayoutEngine(document)
    val pages = layout.render()
    return SimplePdfFileWriter.write(pages)
  }
}

private class PdfLayoutEngine(
  private val document: ThingPdfDocument,
) {
  private val pages = mutableListOf<PdfPageCanvas>()
  private var page = PdfPageCanvas()
  private var cursorY = PAGE_MARGIN

  fun render(): List<String> {
    startNewPage()
    drawDocumentHeader()
    document.summarySections.forEach { drawSummarySection(it) }
    document.tableSections.forEach { drawTableSection(it) }
    finishPage()
    return pages.map { it.commands.toString() }
  }

  private fun drawDocumentHeader() {
    val titleLines =
      wrapText(document.title, CONTENT_WIDTH, TITLE_FONT_SIZE, bold = true)
    val subtitleLines =
      wrapText(document.subtitle, CONTENT_WIDTH, BODY_FONT_SIZE, bold = false)
    val requiredHeight = titleLines.height(TITLE_FONT_SIZE) +
      subtitleLines.height(BODY_FONT_SIZE) +
      SECTION_GAP
    ensureSpace(requiredHeight)
    page.drawTextLines(
      x = PAGE_MARGIN,
      top = cursorY,
      lines = titleLines,
      font = PdfFont.BOLD,
      fontSize = TITLE_FONT_SIZE,
    )
    cursorY += titleLines.height(TITLE_FONT_SIZE) + 6f
    page.drawTextLines(
      x = PAGE_MARGIN,
      top = cursorY,
      lines = subtitleLines,
      font = PdfFont.REGULAR,
      fontSize = BODY_FONT_SIZE,
      color = PdfColor.TEXT_MUTED,
    )
    cursorY += subtitleLines.height(BODY_FONT_SIZE) + SECTION_GAP
  }

  private fun drawSummarySection(section: PdfSummarySection) {
    val firstCardHeight = section.cards.firstOrNull()
      ?.let { estimateCardHeight(it) + CARD_GAP }
      ?: 0f
    val titleHeight = sectionTitleHeight(section.title)
    if (titleHeight + firstCardHeight <= PAGE_HEIGHT - PAGE_MARGIN * 2) {
      ensureSpace(titleHeight + firstCardHeight)
    }
    drawSectionTitle(section.title)
    section.cards.forEach { card ->
      val cardHeight = estimateCardHeight(card)
      ensureSpace(cardHeight + CARD_GAP)
      drawSummaryCard(card)
      cursorY += cardHeight + CARD_GAP
    }
    cursorY += SECTION_GAP - CARD_GAP
  }

  private fun drawSummaryCard(card: PdfSummaryCard) {
    val cardHeight = estimateCardHeight(card)
    page.fillRect(
      x = PAGE_MARGIN,
      top = cursorY,
      width = CONTENT_WIDTH,
      height = cardHeight,
      color = PdfColor.CARD_FILL,
    )
    page.strokeRect(
      x = PAGE_MARGIN,
      top = cursorY,
      width = CONTENT_WIDTH,
      height = cardHeight,
      color = PdfColor.BORDER,
      lineWidth = 0.8f,
    )
    var y = cursorY + CARD_PADDING
    card.title?.takeIf { it.isNotBlank() }
      ?.let { title ->
        val lines = wrapText(
          title,
          CONTENT_WIDTH - CARD_PADDING * 2,
          BODY_FONT_SIZE,
          bold = true
        )
        page.drawTextLines(
          x = PAGE_MARGIN + CARD_PADDING,
          top = y,
          lines = lines,
          font = PdfFont.BOLD,
          fontSize = BODY_FONT_SIZE,
        )
        if (card.rows.isNotEmpty()) {
          y += lines.height(BODY_FONT_SIZE) + 8f
          page.drawLine(
            startX = PAGE_MARGIN + CARD_PADDING,
            startY = y - 3f,
            endX = PAGE_MARGIN + CONTENT_WIDTH - CARD_PADDING,
            endY = y - 3f,
            color = PdfColor.BORDER,
            lineWidth = 0.6f,
          )
        }
      }
    card.rows.forEachIndexed { index, row ->
      y += drawSummaryRow(y, row)
      if (index != card.rows.lastIndex) y += 6f
    }
  }

  private fun drawSummaryRow(top: Float, row: PdfSummaryRow): Float {
    val labelWidth = 152f
    val valueWidth = CONTENT_WIDTH - CARD_PADDING * 3 - labelWidth
    val labelLines =
      wrapText(row.label, labelWidth, LABEL_FONT_SIZE, bold = true)
    val valueLines = wrapText(
      row.value.ifBlank { " " },
      valueWidth,
      BODY_FONT_SIZE,
      bold = false
    )
    val rowHeight = max(
      labelLines.height(LABEL_FONT_SIZE),
      valueLines.height(BODY_FONT_SIZE),
    )
    page.drawTextLines(
      x = PAGE_MARGIN + CARD_PADDING,
      top = top,
      lines = labelLines,
      font = PdfFont.BOLD,
      fontSize = LABEL_FONT_SIZE,
      color = PdfColor.TEXT_MUTED,
    )
    page.drawTextLines(
      x = PAGE_MARGIN + CARD_PADDING * 2 + labelWidth,
      top = top,
      lines = valueLines,
      font = PdfFont.REGULAR,
      fontSize = BODY_FONT_SIZE,
    )
    return rowHeight
  }

  private fun drawTableSection(section: PdfTableSection) {
    if (section.rows.isEmpty()) return
    val bodyRows = section.rows.drop(1)
    val profile = buildPdfTableProfile(section.rows.first())
    val header = profile.headerLabels
    val columnWidths = profile.columnWidths
    val headerHeight =
      estimateTableRowHeight(
        header,
        columnWidths,
        profile.headerFontSize,
        header = true
      )
    ensureSpace(sectionTitleHeight(section.title) + headerHeight + ROW_GAP)
    drawSectionTitle(section.title)
    drawTableHeader(header, columnWidths, profile.headerFontSize)
    bodyRows.forEach { row ->
      val rowHeight =
        estimateTableRowHeight(
          row,
          columnWidths,
          profile.bodyFontSize,
          header = false
        )
      if (!hasSpace(rowHeight)) {
        startNewPage()
        drawSectionTitle("${section.title} (cont.)")
        drawTableHeader(header, columnWidths, profile.headerFontSize)
      }
      drawTableRow(
        row = row,
        widths = columnWidths,
        height = rowHeight,
        header = false,
        fontSize = profile.bodyFontSize,
      )
    }
    cursorY += SECTION_GAP
  }

  private fun drawTableHeader(
    header: List<String>,
    widths: List<Float>,
    fontSize: Float
  ) {
    val height = estimateTableRowHeight(header, widths, fontSize, header = true)
    page.fillRect(
      PAGE_MARGIN,
      cursorY,
      CONTENT_WIDTH,
      height,
      PdfColor.HEADER_FILL
    )
    drawTableRow(header, widths, height, header = true, fontSize = fontSize)
  }

  private fun drawTableRow(
    row: List<String>,
    widths: List<Float>,
    height: Float,
    header: Boolean,
    fontSize: Float,
  ) {
    ensureSpace(height)
    var x = PAGE_MARGIN
    widths.forEachIndexed { index, width ->
      page.strokeRect(
        x,
        cursorY,
        width,
        height,
        PdfColor.BORDER,
        lineWidth = 0.55f
      )
      val lines = wrapText(
        text = row.getOrElse(index) { "" }
          .ifBlank { " " },
        maxWidth = width - CELL_PADDING * 2,
        fontSize = fontSize,
        bold = header,
      )
      page.drawTextLines(
        x = x + CELL_PADDING,
        top = cursorY + CELL_PADDING,
        lines = lines,
        font = if (header) PdfFont.BOLD else PdfFont.REGULAR,
        fontSize = fontSize,
        color = if (header) PdfColor.TEXT else PdfColor.TEXT,
      )
      x += width
    }
    cursorY += height + ROW_GAP
  }

  private fun estimateCardHeight(card: PdfSummaryCard): Float {
    val labelWidth = 134f
    val valueWidth = CONTENT_WIDTH - CARD_PADDING * 3 - labelWidth
    var height = CARD_PADDING * 2
    card.title?.takeIf { it.isNotBlank() }
      ?.let { title ->
        height += wrapText(
          title,
          CONTENT_WIDTH - CARD_PADDING * 2,
          BODY_FONT_SIZE,
          bold = true
        )
          .height(BODY_FONT_SIZE) + if (card.rows.isNotEmpty()) 8f else 0f
      }
    card.rows.forEachIndexed { index, row ->
      val labelHeight =
        wrapText(row.label, labelWidth, LABEL_FONT_SIZE, bold = true)
          .height(LABEL_FONT_SIZE)
      val valueHeight = wrapText(
        row.value.ifBlank { " " },
        valueWidth,
        BODY_FONT_SIZE,
        bold = false
      )
        .height(BODY_FONT_SIZE)
      height += max(labelHeight, valueHeight)
      if (index != card.rows.lastIndex) height += 6f
    }
    return height
  }

  private fun estimateTableRowHeight(
    row: List<String>,
    widths: List<Float>,
    fontSize: Float,
    header: Boolean,
  ): Float {
    val tallest = widths.mapIndexed { index, width ->
      wrapText(
        row.getOrElse(index) { "" }
          .ifBlank { " " },
        width - CELL_PADDING * 2,
        fontSize,
        bold = header,
      )
        .height(fontSize)
    }
      .maxOrNull() ?: fontSize
    return tallest + CELL_PADDING * 2
  }

  private fun drawSectionTitle(title: String) {
    val requiredHeight = sectionTitleHeight(title)
    ensureSpace(requiredHeight)
    val lines = wrapText(title, CONTENT_WIDTH, SECTION_FONT_SIZE, bold = true)
    page.drawTextLines(
      x = PAGE_MARGIN,
      top = cursorY,
      lines = lines,
      font = PdfFont.BOLD,
      fontSize = SECTION_FONT_SIZE,
    )
    cursorY += requiredHeight
  }

  private fun sectionTitleHeight(title: String): Float =
    wrapText(title, CONTENT_WIDTH, SECTION_FONT_SIZE, bold = true).height(
      SECTION_FONT_SIZE
    ) + 8f

  private fun startNewPage() {
    if (page.commands.isNotEmpty()) finishPage()
    page = PdfPageCanvas()
    cursorY = PAGE_MARGIN
  }

  private fun finishPage() {
    if (page.commands.isNotEmpty()) pages += page
  }

  private fun ensureSpace(height: Float) {
    if (!hasSpace(height)) startNewPage()
  }

  private fun hasSpace(height: Float): Boolean =
    cursorY + height <= PAGE_HEIGHT - PAGE_MARGIN

  private fun wrapText(
    text: String,
    maxWidth: Float,
    fontSize: Float,
    bold: Boolean,
  ): List<String> {
    val normalized = normalizeForPdf(text)
    if (normalized.isBlank()) return listOf(" ")
    val lines = mutableListOf<String>()
    normalized.split('\n')
      .forEach { paragraph ->
        if (paragraph.isBlank()) {
          lines += " "
          return@forEach
        }
        val words = paragraph.split(Regex("\\s+"))
          .filter { it.isNotBlank() }
        var current = ""
        words.forEach { word ->
          val candidate = if (current.isBlank()) word else "$current $word"
          if (estimateTextWidth(candidate, fontSize, bold) <= maxWidth) {
            current = candidate
          } else if (current.isBlank()) {
            breakWord(word, maxWidth, fontSize, bold).forEach(lines::add)
          } else {
            lines += current
            current = word
            if (estimateTextWidth(current, fontSize, bold) > maxWidth) {
              breakWord(current, maxWidth, fontSize, bold).forEach(lines::add)
              current = ""
            }
          }
        }
        if (current.isNotBlank()) lines += current
      }
    return lines.ifEmpty { listOf(" ") }
  }

  private fun breakWord(
    word: String,
    maxWidth: Float,
    fontSize: Float,
    bold: Boolean,
  ): List<String> {
    val parts = mutableListOf<String>()
    var current = ""
    word.forEach { char ->
      val candidate = current + char
      if (estimateTextWidth(
          candidate,
          fontSize,
          bold
        ) <= maxWidth || current.isBlank()
      ) {
        current = candidate
      } else {
        parts += current
        current = char.toString()
      }
    }
    if (current.isNotBlank()) parts += current
    return parts
  }

  private fun estimateTextWidth(
    text: String,
    fontSize: Float,
    bold: Boolean
  ): Float {
    val boldScale = if (bold) 1.03f else 1f
    return text.sumOf { charWidth(it).toDouble() }
      .toFloat() * fontSize * boldScale
  }

  private fun charWidth(char: Char): Float =
    when {
      char == ' ' -> 0.27f
      char in '0'..'9' -> 0.56f
      char in 'A'..'Z' -> 0.62f
      char in 'a'..'z' -> 0.53f
      char == '-' || char == '_' || char == '/' || char == ':' || char == '.' || char == ',' -> 0.32f
      else -> 0.58f
    }

  private fun List<String>.height(fontSize: Float): Float =
    size * (fontSize * LINE_HEIGHT_MULTIPLIER)
}

private object SimplePdfFileWriter {
  fun write(pageContents: List<String>): ByteArray {
    val objects = mutableListOf<ByteArray>()
    objects += "<< /Type /Catalog /Pages 2 0 R >>".encodeToByteArray()
    val pageObjectIds = pageContents.indices.map { index -> 5 + (index * 2) }
    val kids = pageObjectIds.joinToString(
      separator = " ",
      prefix = "[ ",
      postfix = " ]"
    ) { "$it 0 R" }
    objects += "<< /Type /Pages /Kids $kids /Count ${pageContents.size} >>".encodeToByteArray()
    objects += "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>".encodeToByteArray()
    objects += "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>".encodeToByteArray()

    pageContents.forEachIndexed { index, content ->
      val contentObjectId = 6 + (index * 2)
      objects += buildString {
        append("<< /Type /Page /Parent 2 0 R ")
        append("/MediaBox [0 0 $PAGE_WIDTH $PAGE_HEIGHT] ")
        append("/Resources << /Font << /F1 3 0 R /F2 4 0 R >> >> ")
        append("/Contents $contentObjectId 0 R >>")
      }.encodeToByteArray()
      val streamBytes = content.encodeToByteArray()
      objects += buildStreamObject(streamBytes)
    }

    return serialize(objects)
  }

  private fun buildStreamObject(streamBytes: ByteArray): ByteArray {
    val prefix =
      "<< /Length ${streamBytes.size} >>\nstream\n".encodeToByteArray()
    val suffix = "\nendstream".encodeToByteArray()
    return prefix + streamBytes + suffix
  }

  private fun serialize(objects: List<ByteArray>): ByteArray {
    val output = mutableListOf<Byte>()
    fun append(text: String) {
      output += text.encodeToByteArray()
        .toList()
    }

    fun append(bytes: ByteArray) {
      output += bytes.toList()
    }

    append("%PDF-1.4\n")
    val offsets = mutableListOf<Int>()
    objects.forEachIndexed { index, objectBytes ->
      offsets += output.size
      append("${index + 1} 0 obj\n")
      append(objectBytes)
      append("\nendobj\n")
    }
    val xrefOffset = output.size
    append("xref\n")
    append("0 ${objects.size + 1}\n")
    append("0000000000 65535 f \n")
    offsets.forEach { offset ->
      append(
        offset.toString()
          .padStart(10, '0')
      )
      append(" 00000 n \n")
    }
    append("trailer\n")
    append("<< /Size ${objects.size + 1} /Root 1 0 R >>\n")
    append("startxref\n")
    append("$xrefOffset\n")
    append("%%EOF")
    return output.toByteArray()
  }
}

private class PdfPageCanvas {
  val commands = StringBuilder()

  fun drawTextLines(
    x: Float,
    top: Float,
    lines: List<String>,
    font: PdfFont,
    fontSize: Float,
    color: PdfColor = PdfColor.TEXT,
  ) {
    lines.forEachIndexed { index, line ->
      val baselineY =
        PAGE_HEIGHT - (top + fontSize + (index * fontSize * LINE_HEIGHT_MULTIPLIER))
      commands.append("BT ")
      commands.append(font.colorCommand(color))
      commands.append(
        "/${font.resourceName} $fontSize Tf 1 0 0 1 ${format(x)} ${
          format(
            baselineY
          )
        } Tm "
      )
      commands.append("(${encodeWinAnsiPdfLiteral(line)}) Tj ET\n")
    }
  }

  fun fillRect(
    x: Float,
    top: Float,
    width: Float,
    height: Float,
    color: PdfColor
  ) {
    val y = PAGE_HEIGHT - top - height
    commands.append(
      "q ${color.fillCommand()} ${format(x)} ${format(y)} ${
        format(
          width
        )
      } ${format(height)} re f Q\n"
    )
  }

  fun strokeRect(
    x: Float,
    top: Float,
    width: Float,
    height: Float,
    color: PdfColor,
    lineWidth: Float,
  ) {
    val y = PAGE_HEIGHT - top - height
    commands.append(
      "q ${format(lineWidth)} w ${color.strokeCommand()} ${
        format(
          x
        )
      } ${format(y)} ${format(width)} ${format(height)} re S Q\n"
    )
  }

  fun drawLine(
    startX: Float,
    startY: Float,
    endX: Float,
    endY: Float,
    color: PdfColor,
    lineWidth: Float,
  ) {
    val pdfStartY = PAGE_HEIGHT - startY
    val pdfEndY = PAGE_HEIGHT - endY
    commands.append(
      "q ${format(lineWidth)} w ${color.strokeCommand()} ${format(startX)} ${
        format(
          pdfStartY
        )
      } m " +
        "${format(endX)} ${format(pdfEndY)} l S Q\n"
    )
  }

  private fun format(value: Float): String =
    value.toString()
      .removeSuffix(".0")
}

private val ENGINE_NUMBERED_TIME_REGEX = Regex("^Engine (\\d+) Time$")
private val PROP_NUMBERED_TIME_REGEX = Regex("^Prop(?:eller)? (\\d+) Time$")

/**
 * Derives PDF table header labels, column widths, and density-scaled font sizes purely from
 * column header names so dynamic column subsets never misalign.
 */
internal fun buildPdfTableProfile(header: List<String>): PdfTableProfile {
  val labels = header.map(::abbreviatePdfHeader)
  val weights = header.map(::pdfColumnWeight)
  val totalWeight = weights.sum()
    .takeIf { it > 0f } ?: 1f
  val compact = header.size >= 12
  val dense = header.size >= 14
  return PdfTableProfile(
    headerLabels = labels,
    columnWidths = weights.map { CONTENT_WIDTH * (it / totalWeight) },
    headerFontSize = when {
      dense -> 7.4f
      compact -> 8.1f
      else -> HEADER_FONT_SIZE
    },
    bodyFontSize = when {
      dense -> 7.1f
      compact -> 7.7f
      else -> TABLE_FONT_SIZE
    },
  )
}

internal fun abbreviatePdfHeader(header: String): String =
  when (header) {
    "Airframe Time" -> "AF Time"
    "Engine Time" -> "Eng Time"
    "Prop Time" -> "Prop Time"
    "Component" -> "Comp."
    "Component Serial" -> "Serial"
    "Reference #" -> "Ref #"
    "Reference Numbers" -> "Ref #"
    "Authority" -> "Auth."
    "Squawks Addressed" -> "Squawks"
    "Cert Type" -> "Cert"
    "Cert #" -> "Cert #"
    "Compliance Details" -> "Details"
    "Task Details" -> "Details"
    "Last Complied - Date" -> "Last Date"
    "Last Complied - Meter" -> "Last Meter"
    "Next Due - Date" -> "Next Date"
    "Next Due - Meter" -> "Next Meter"
    "Addressed By - Date" -> "Addr. Date"
    else -> {
      when {
        header.endsWith(" Details") -> "Details"
        else -> {
          ENGINE_NUMBERED_TIME_REGEX.matchEntire(header)
            ?.let { "Eng ${it.groupValues[1]} Time" }
            ?: PROP_NUMBERED_TIME_REGEX.matchEntire(header)
              ?.let { "Prop ${it.groupValues[1]} Time" }
            ?: header
        }
      }
    }
  }

internal fun pdfColumnWeight(header: String): Float =
  when (header) {
    "Work Description" -> 3.9f
    "Description" -> 4.0f
    "Comment" -> 4.2f
    "Series Summary" -> 3.5f
    "Task Details", "Compliance Details" -> 2.4f
    "Attachments" -> 2.45f
    "File" -> 2.2f
    "Addressed By" -> 2.1f
    "Avionics" -> 2.0f
    "Parent Title" -> 1.9f
    "Title", "Schedule", "Notes" -> 1.8f
    "Source" -> 1.7f
    "Inspections" -> 1.55f
    "Status" -> 1.5f
    "Squawks Addressed" -> 1.35f
    "Author", "Start" -> 1.3f
    "Technician", "Mechanic", "Person", "One-Time", "Route" -> 1.25f
    "Sampling" -> 1.2f
    "Reference #", "Reference Numbers" -> 1.15f
    "Component", "Component Serial", "Type", "Parent Type", "Edited",
    "Action Date", "Last Complied - Date", "Next Due - Date", "Created", "Priority" -> 1.1f

    "Last Complied - Meter", "Next Due - Meter", "Authority", "Session" -> 1.0f
    "Duration" -> 0.95f
    "Date", "Cert #" -> 0.9f
    "Airframe Time", "Engine Time", "Prop Time" -> 0.82f
    "Cert Type" -> 0.75f
    else -> when {
      ENGINE_NUMBERED_TIME_REGEX.matches(header) ||
        PROP_NUMBERED_TIME_REGEX.matches(header) -> 0.82f

      header.contains("Description", ignoreCase = true) -> 3.9f
      header.contains("Comment", ignoreCase = true) -> 3.2f
      header.contains("Notes", ignoreCase = true) ||
        header.contains("Details", ignoreCase = true) -> 2.4f

      header.contains("Attachments", ignoreCase = true) -> 2.45f
      header.contains("Completed", ignoreCase = true) -> 1.55f
      header.contains("Addressed", ignoreCase = true) -> 1.35f
      header.contains("Reference", ignoreCase = true) -> 1.15f
      header.contains("Title", ignoreCase = true) -> 1.8f
      header.contains("Date", ignoreCase = true) -> 1.1f
      header.contains("Odometer", ignoreCase = true) ||
        header.contains("Distance", ignoreCase = true) -> 1.1f

      header.contains("Time", ignoreCase = true) ||
        header.contains("Hours", ignoreCase = true) ||
        header.contains("Meter", ignoreCase = true) -> 0.95f

      header.contains("Status", ignoreCase = true) ||
        header.contains("Type", ignoreCase = true) -> 1.1f

      header.contains("Cert", ignoreCase = true) -> 0.9f
      else -> 1.3f
    }
  }

/**
 * Normalizes arbitrary Unicode text to characters representable by Type1 `/WinAnsiEncoding`
 * (preserving `\n` for layout wrapping), transliterating common symbols and falling back to `?`.
 */
internal fun normalizeForPdf(text: String): String {
  val out = StringBuilder(text.length)
  var i = 0
  while (i < text.length) {
    val ch = text[i]
    when {
      ch == '\n' -> out.append('\n')
      ch == '\t' || ch == '\u00A0' -> out.append(' ')
      ch == '\r' || ch == '\u00AD' -> Unit
      ch.code < 0x20 -> Unit
      ch.isHighSurrogate() -> {
        if (i + 1 < text.length && text[i + 1].isLowSurrogate()) {
          i += 1
        }
        out.append('?')
      }

      ch.isLowSurrogate() -> out.append('?')
      else -> {
        val transliterated = transliterateNonWinAnsi(ch)
        if (transliterated != null) {
          out.append(transliterated)
        } else if (winAnsiByte(ch) != null) {
          out.append(ch)
        } else {
          out.append('?')
        }
      }
    }
    i += 1
  }
  return out.toString()
}

/**
 * Encodes a string into a 7-bit-ASCII PDF literal body using `/WinAnsiEncoding` octal escapes
 * (`\NNN`) for bytes `0x80..0xFF` and standard PDF escapes for `\`, `(`, `)`.
 */
internal fun encodeWinAnsiPdfLiteral(value: String): String {
  val normalized = normalizeForPdf(value)
  val out = StringBuilder(normalized.length)
  for (ch in normalized) {
    when (ch) {
      '\\' -> out.append("\\\\")
      '(' -> out.append("\\(")
      ')' -> out.append("\\)")
      '\n' -> out.append(' ')
      else -> {
        val code = winAnsiByte(ch) ?: '?'.code
        if (code in 0x20..0x7E) {
          out.append(code.toChar())
        } else {
          out.append('\\')
          out.append(code.toString(radix = 8).padStart(3, '0'))
        }
      }
    }
  }
  return out.toString()
}

private fun transliterateNonWinAnsi(char: Char): String? =
  when (char) {
    '\u2192' -> "->"
    '\u2190' -> "<-"
    '\u2194' -> "<->"
    '\u2265' -> ">="
    '\u2264' -> "<="
    '\u2260' -> "!="
    '\u2248' -> "~="
    '\u2212', '\u2011' -> "-"
    '\u2713', '\u2714' -> "OK"
    '\u2715', '\u2716', '\u2717' -> "x"
    else -> null
  }

private fun winAnsiByte(char: Char): Int? =
  when (char.code) {
    in 0x20..0x7E -> char.code
    in 0xA0..0xFF -> char.code
    0x20AC -> 0x80 // €
    0x201A -> 0x82 // ‚
    0x0192 -> 0x83 // ƒ
    0x201E -> 0x84 // „
    0x2026 -> 0x85 // …
    0x2020 -> 0x86 // †
    0x2021 -> 0x87 // ‡
    0x02C6 -> 0x88 // ˆ
    0x2030 -> 0x89 // ‰
    0x0160 -> 0x8A // Š
    0x2039 -> 0x8B // ‹
    0x0152 -> 0x8C // Œ
    0x017D -> 0x8E // Ž
    0x2018 -> 0x91 // ‘
    0x2019 -> 0x92 // ’
    0x201C -> 0x93 // “
    0x201D -> 0x94 // ”
    0x2022 -> 0x95 // •
    0x2013 -> 0x96 // –
    0x2014 -> 0x97 // —
    0x02DC -> 0x98 // ˜
    0x2122 -> 0x99 // ™
    0x0161 -> 0x9A // š
    0x203A -> 0x9B // ›
    0x0153 -> 0x9C // œ
    0x017E -> 0x9E // ž
    0x0178 -> 0x9F // Ÿ
    else -> null
  }

private enum class PdfFont(val resourceName: String) {
  REGULAR("F1"),
  BOLD("F2"),
  ;

  fun colorCommand(color: PdfColor): String = color.fillCommand()
}

private data class PdfColor(
  val red: Float,
  val green: Float,
  val blue: Float,
) {
  fun fillCommand(): String =
    "${format(red)} ${format(green)} ${format(blue)} rg"

  fun strokeCommand(): String =
    "${format(red)} ${format(green)} ${format(blue)} RG"

  private fun format(value: Float): String = value.toString()
    .removeSuffix(".0")

  companion object {
    val TEXT = PdfColor(0.12f, 0.16f, 0.22f)
    val TEXT_MUTED = PdfColor(0.36f, 0.42f, 0.5f)
    val BORDER = PdfColor(0.73f, 0.78f, 0.84f)
    val CARD_FILL = PdfColor(0.98f, 0.99f, 1.0f)
    val HEADER_FILL = PdfColor(0.91f, 0.95f, 1.0f)
  }
}

private const val PAGE_WIDTH = 792f
private const val PAGE_HEIGHT = 612f
private const val PAGE_MARGIN = 28f
private const val CONTENT_WIDTH = PAGE_WIDTH - PAGE_MARGIN * 2
private const val TITLE_FONT_SIZE = 18f
private const val SECTION_FONT_SIZE = 13f
private const val BODY_FONT_SIZE = 10.5f
private const val LABEL_FONT_SIZE = 9.5f
private const val HEADER_FONT_SIZE = 8.8f
private const val TABLE_FONT_SIZE = 8.1f
private const val LINE_HEIGHT_MULTIPLIER = 1.22f
private const val CELL_PADDING = 3.5f
private const val CARD_PADDING = 12f
private const val SECTION_GAP = 12f
private const val CARD_GAP = 8f
private const val ROW_GAP = 1f

internal data class PdfTableProfile(
  val headerLabels: List<String>,
  val columnWidths: List<Float>,
  val headerFontSize: Float,
  val bodyFontSize: Float,
)
