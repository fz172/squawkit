package dev.fanfly.wingslog.feature.export.datamanager.impl

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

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
    drawHighlights()
    document.summarySections.forEach { drawSummarySection(it) }
    document.tableSections.forEach { drawTableSection(it) }
    finishPage()
    stampFooters()
    return pages.map { it.commands.toString() }
  }

  private fun drawDocumentHeader() {
    val logoSize = if (document.showLogo) LOGO_SIZE else 0f
    val textLeft = if (document.showLogo) PAGE_MARGIN + logoSize + 12f else PAGE_MARGIN
    val metaLines = buildList {
      val appTag = document.appName.trim().uppercase()
      if (appTag.isNotEmpty() && (document.showLogo || document.headerMeta.isNotBlank())) {
        add(appTag)
      }
      if (document.headerMeta.isNotBlank()) {
        add(document.headerMeta)
      }
    }
    val metaWidth = if (metaLines.isNotEmpty()) 210f else 0f
    val titleMaxWidth = (CONTENT_WIDTH - (textLeft - PAGE_MARGIN) - metaWidth - 10f)
      .coerceAtLeast(180f)
    val titleLines =
      wrapText(document.title, titleMaxWidth, TITLE_FONT_SIZE, bold = true)
    val subtitleLines =
      wrapText(document.subtitle, titleMaxWidth, SUBTITLE_FONT_SIZE, bold = false)
    val textHeight = titleLines.height(TITLE_FONT_SIZE) + 4f + subtitleLines.height(SUBTITLE_FONT_SIZE)
    val blockHeight = max(logoSize, textHeight)

    ensureSpace(blockHeight + HEADER_RULE_GAP + SECTION_GAP)

    if (document.showLogo) {
      drawSquawkItVectorLogo(x = PAGE_MARGIN, top = cursorY, size = logoSize)
    }

    page.drawTextLines(
      x = textLeft,
      top = cursorY,
      lines = titleLines,
      font = PdfFont.BOLD,
      fontSize = TITLE_FONT_SIZE,
      color = PdfColor.BRAND_NAVY,
    )
    page.drawTextLines(
      x = textLeft,
      top = cursorY + titleLines.height(TITLE_FONT_SIZE) + 4f,
      lines = subtitleLines,
      font = PdfFont.REGULAR,
      fontSize = SUBTITLE_FONT_SIZE,
      color = PdfColor.TEXT_MUTED,
    )

    if (metaLines.isNotEmpty()) {
      var metaTop = cursorY + 2f
      metaLines.forEachIndexed { idx, line ->
        val isTag = idx == 0 && document.appName.isNotBlank()
        val font = if (isTag) PdfFont.BOLD else PdfFont.REGULAR
        val fontSize = if (isTag) 8.5f else 8f
        val color = if (isTag) PdfColor.ACCENT_BLUE else PdfColor.TEXT_MUTED
        val lineWidth = estimateTextWidth(line, fontSize, bold = isTag)
        val x = (PAGE_MARGIN + CONTENT_WIDTH - lineWidth).coerceAtLeast(textLeft + titleMaxWidth)
        page.drawTextLines(
          x = x,
          top = metaTop,
          lines = listOf(line),
          font = font,
          fontSize = fontSize,
          color = color,
        )
        metaTop += fontSize * LINE_HEIGHT_MULTIPLIER + 2f
      }
    }

    cursorY += blockHeight + HEADER_RULE_GAP
    // Two-tone cover divider: warm gold accent bar fading into hairline rule.
    val goldWidth = min(96f, CONTENT_WIDTH * 0.2f)
    page.drawLine(
      startX = PAGE_MARGIN,
      startY = cursorY,
      endX = PAGE_MARGIN + goldWidth,
      endY = cursorY,
      color = PdfColor.ACCENT_GOLD,
      lineWidth = 1.8f,
    )
    page.drawLine(
      startX = PAGE_MARGIN + goldWidth,
      startY = cursorY,
      endX = PAGE_MARGIN + CONTENT_WIDTH,
      endY = cursorY,
      color = PdfColor.BORDER,
      lineWidth = 0.7f,
    )
    cursorY += SECTION_GAP
  }

  /**
   * Renders the 3-layer isometric record stack from the SquawkIt launcher vector icon inside a
   * soft vellum badge. All coordinates stay pure vector PDF primitives (WinAnsi/ASCII).
   */
  private fun drawSquawkItVectorLogo(x: Float, top: Float, size: Float) {
    // Soft badge background and subtle border.
    page.fillRoundedRect(
      x = x,
      top = top,
      width = size,
      height = size,
      radius = 6f,
      color = PdfColor.LOGO_BG,
    )
    page.strokeRoundedRect(
      x = x,
      top = top,
      width = size,
      height = size,
      radius = 6f,
      color = PdfColor.BORDER,
      lineWidth = 0.7f,
    )

    val scale = (size / 1024f) * 0.78f
    val centerX = x + size / 2f
    val centerTop = top + size / 2f
    fun mapPt(svgX: Float, svgY: Float): Pair<Float, Float> {
      val px = centerX + (svgX - 512f) * scale
      val pTop = centerTop + (svgY - 512f) * scale
      return px to pTop
    }

    fun diamond(cy: Float): List<Pair<Float, Float>> = listOf(
      mapPt(512f, cy - 130f),
      mapPt(762f, cy),
      mapPt(512f, cy + 130f),
      mapPt(262f, cy),
    )

    val strokeW = (40f * scale).coerceAtLeast(1.1f)
    // Bottom slate shadow + bright royal blue face.
    page.drawPolygon(diamond(664f), fill = PdfColor.LOGO_BOTTOM_DARK, stroke = PdfColor.LOGO_BOTTOM_DARK, lineWidth = strokeW)
    page.drawPolygon(diamond(626f), fill = PdfColor.LOGO_BOTTOM_FACE, stroke = PdfColor.LOGO_BOTTOM_FACE, lineWidth = strokeW)
    // Clipped subtle shadow cast by middle layer onto bottom layer.
    page.drawClippedPolygonShadow(
      clipPts = diamond(626f),
      shadowPts = diamond(568f),
      shadowColor = PdfColor.LOGO_BOTTOM_SHADOW,
      lineWidth = strokeW,
    )
    // Middle sky-blue base + face.
    page.drawPolygon(diamond(550f), fill = PdfColor.LOGO_MID_DARK, stroke = PdfColor.LOGO_MID_DARK, lineWidth = strokeW)
    page.drawPolygon(diamond(512f), fill = PdfColor.LOGO_MID_FACE, stroke = PdfColor.LOGO_MID_FACE, lineWidth = strokeW)
    // Clipped subtle shadow cast by top gold layer onto middle layer.
    page.drawClippedPolygonShadow(
      clipPts = diamond(512f),
      shadowPts = diamond(454f),
      shadowColor = PdfColor.LOGO_MID_SHADOW,
      lineWidth = strokeW,
    )
    // Top amber/gold edge + vellum-gold face.
    page.drawPolygon(diamond(436f), fill = PdfColor.LOGO_TOP_DARK, stroke = PdfColor.LOGO_TOP_DARK, lineWidth = strokeW)
    page.drawPolygon(diamond(398f), fill = PdfColor.ACCENT_GOLD, stroke = PdfColor.ACCENT_GOLD, lineWidth = strokeW)
  }

  private fun drawHighlights() {
    val tiles = document.highlights
    if (tiles.isEmpty()) return
    val gap = 8f
    val tileWidth = (CONTENT_WIDTH - gap * (tiles.size - 1)) / tiles.size
    val tileHeight = KPI_TILE_HEIGHT
    ensureSpace(tileHeight + SECTION_GAP)

    tiles.forEachIndexed { index, tile ->
      val tx = PAGE_MARGIN + index * (tileWidth + gap)
      val fillColor = when (tile.accent) {
        PdfMetricAccent.PRIMARY -> PdfColor.KPI_PRIMARY_FILL
        PdfMetricAccent.WARNING -> PdfColor.KPI_WARNING_FILL
        PdfMetricAccent.NEUTRAL -> PdfColor.CARD_FILL
      }
      val valueColor = when (tile.accent) {
        PdfMetricAccent.PRIMARY -> PdfColor.ACCENT_BLUE
        PdfMetricAccent.WARNING -> PdfColor.KPI_WARNING_TEXT
        PdfMetricAccent.NEUTRAL -> PdfColor.BRAND_NAVY
      }
      val accentBarColor = when (tile.accent) {
        PdfMetricAccent.PRIMARY -> PdfColor.ACCENT_BLUE
        PdfMetricAccent.WARNING -> PdfColor.KPI_WARNING_ACCENT
        PdfMetricAccent.NEUTRAL -> null
      }
      page.fillRect(tx, cursorY, tileWidth, tileHeight, fillColor)
      page.strokeRect(tx, cursorY, tileWidth, tileHeight, PdfColor.BORDER, lineWidth = 0.7f)
      if (accentBarColor != null) {
        page.fillRect(tx, cursorY, tileWidth, 2.2f, accentBarColor)
      }

      val innerWidth = (tileWidth - 16f).coerceAtLeast(32f)
      val labelLines = wrapText(tile.label, innerWidth, 7.6f, bold = true).take(1)
      page.drawTextLines(
        x = tx + 8f,
        top = cursorY + 7f,
        lines = labelLines,
        font = PdfFont.BOLD,
        fontSize = 7.6f,
        color = PdfColor.TEXT_MUTED,
      )

      val valueText = tile.value.ifBlank { "-" }
      val valueFontSize = fitFontSize(
        text = valueText,
        maxWidth = innerWidth,
        preferred = 13f,
        minSize = 9.2f,
        bold = true,
      )
      page.drawTextLines(
        x = tx + 8f,
        top = cursorY + 18.5f,
        lines = listOf(normalizeForPdf(valueText)),
        font = PdfFont.BOLD,
        fontSize = valueFontSize,
        color = valueColor,
      )
    }
    cursorY += tileHeight + SECTION_GAP
  }

  private fun fitFontSize(
    text: String,
    maxWidth: Float,
    preferred: Float,
    minSize: Float,
    bold: Boolean,
  ): Float {
    var size = preferred
    while (size > minSize && estimateTextWidth(text, size, bold) > maxWidth) {
      size -= 0.7f
    }
    return size.coerceAtLeast(minSize)
  }

  private fun drawSummarySection(section: PdfSummarySection) {
    if (section.layout == PdfCardLayout.GRID && section.cards.isNotEmpty()) {
      drawGridSummarySection(section)
      return
    }
    val firstCardHeight = section.cards.firstOrNull()
      ?.let { estimateCardHeight(it, CONTENT_WIDTH, compact = false) + CARD_GAP }
      ?: 0f
    val titleHeight = sectionTitleHeight(section.title)
    if (titleHeight + firstCardHeight <= usablePageHeight()) {
      ensureSpace(titleHeight + firstCardHeight)
    }
    drawSectionTitle(section.title)
    section.cards.forEach { card ->
      val cardHeight = estimateCardHeight(card, CONTENT_WIDTH, compact = false)
      ensureSpace(cardHeight + CARD_GAP)
      drawSummaryCard(
        card = card,
        x = PAGE_MARGIN,
        width = CONTENT_WIDTH,
        cardHeight = cardHeight,
        compact = false,
      )
      cursorY += cardHeight + CARD_GAP
    }
    cursorY += SECTION_GAP - CARD_GAP
  }

  private fun drawGridSummarySection(section: PdfSummarySection) {
    val rows = buildGridRows(section)
    if (rows.isEmpty()) return

    val titleHeight = sectionTitleHeight(section.title)
    val firstRowHeight = rows.first().let { row ->
      row.cards.maxOf { card -> estimateCardHeight(card, row.slotWidth, compact = true) }
    }
    if (titleHeight + firstRowHeight + CARD_GAP <= usablePageHeight()) {
      ensureSpace(titleHeight + firstRowHeight + CARD_GAP)
    }
    drawSectionTitle(section.title)

    rows.forEach { row ->
      val rowHeight = row.cards.maxOf { card ->
        estimateCardHeight(card, row.slotWidth, compact = true)
      }
      if (!hasSpace(rowHeight)) {
        startNewPage()
        drawSectionTitle("${section.title} (cont.)")
      }
      if (row.nestLevel > 0) {
        val barX = PAGE_MARGIN + row.indent - NEST_BAR_OFFSET
        page.fillRect(
          x = barX,
          top = cursorY,
          width = 2.2f,
          height = rowHeight,
          color = PdfColor.ACCENT_BLUE_SOFT,
        )
      }
      row.cards.forEachIndexed { colIndex, card ->
        val cardX = PAGE_MARGIN + row.indent + colIndex * (row.slotWidth + CARD_GAP)
        drawSummaryCard(
          card = card,
          x = cardX,
          width = row.slotWidth,
          cardHeight = rowHeight,
          compact = true,
        )
      }
      cursorY += rowHeight + CARD_GAP
    }
    cursorY += SECTION_GAP - CARD_GAP
  }

  private data class GridCardRow(
    val cards: List<PdfSummaryCard>,
    val nestLevel: Int,
    val indent: Float,
    val slotWidth: Float,
  )

  private fun buildGridRows(section: PdfSummarySection): List<GridCardRow> {
    val runs = mutableListOf<List<PdfSummaryCard>>()
    section.cards.forEach { card ->
      val prevRun = runs.lastOrNull()
      val prev = prevRun?.firstOrNull()
      if (prev != null &&
        !prev.fullWidth &&
        !card.fullWidth &&
        prev.nestLevel == card.nestLevel &&
        prev.groupKey == card.groupKey
      ) {
        runs[runs.lastIndex] = prevRun + card
      } else {
        runs += listOf(card)
      }
    }

    return runs.flatMap { run ->
      val nestLevel = run.first().nestLevel.coerceIn(0, 3)
      val indent = nestLevel * NEST_INDENT
      val availWidth = CONTENT_WIDTH - indent
      val isExplicitFullWidth = run.size == 1 && run.first().fullWidth
      var cols = if (isExplicitFullWidth) 1 else min(section.maxColumns.coerceAtLeast(1), run.size)
      while (cols > 1 && availWidth < cols * MIN_GRID_CARD_WIDTH + (cols - 1) * CARD_GAP) {
        cols -= 1
      }
      if (cols >= 3) {
        val hasLongValue = run.any { card ->
          card.rows.any { row ->
            row.value.length > 34 || (row.label.length + row.value.length) > 46
          }
        }
        if (hasLongValue) cols = 2
      }

      val slotWidth = when {
        isExplicitFullWidth -> availWidth
        run.size == 1 && section.maxColumns >= 2 -> {
          val single = run.single()
          val hasLongContent = (single.title?.length ?: 0) > 40 ||
            single.rows.any { row -> row.label.length + row.value.length > 44 }
          if (hasLongContent) availWidth else min(availWidth, (availWidth - CARD_GAP) / 2f)
        }
        else -> (availWidth - (cols - 1) * CARD_GAP) / cols
      }

      run.chunked(cols).map { chunk ->
        GridCardRow(
          cards = chunk,
          nestLevel = nestLevel,
          indent = indent,
          slotWidth = slotWidth,
        )
      }
    }
  }

  private fun drawSummaryCard(
    card: PdfSummaryCard,
    x: Float,
    width: Float,
    cardHeight: Float,
    compact: Boolean,
  ) {
    val padding = if (compact) COMPACT_CARD_PADDING else CARD_PADDING
    val titleFontSize = if (compact) 9.6f else BODY_FONT_SIZE
    val titleGap = if (compact) 6f else 8f
    val rowGap = if (compact) 4.2f else 6f

    page.fillRect(
      x = x,
      top = cursorY,
      width = width,
      height = cardHeight,
      color = PdfColor.CARD_FILL,
    )
    page.strokeRect(
      x = x,
      top = cursorY,
      width = width,
      height = cardHeight,
      color = PdfColor.BORDER,
      lineWidth = 0.75f,
    )
    var y = cursorY + padding
    card.title?.takeIf { it.isNotBlank() }
      ?.let { title ->
        val lines = wrapText(
          title,
          width - padding * 2,
          titleFontSize,
          bold = true,
        )
        page.drawTextLines(
          x = x + padding,
          top = y,
          lines = lines,
          font = PdfFont.BOLD,
          fontSize = titleFontSize,
          color = PdfColor.BRAND_NAVY,
        )
        if (card.rows.isNotEmpty()) {
          y += lines.height(titleFontSize) + titleGap
          page.drawLine(
            startX = x + padding,
            startY = y - 2.5f,
            endX = x + width - padding,
            endY = y - 2.5f,
            color = PdfColor.BORDER,
            lineWidth = 0.6f,
          )
        }
      }
    card.rows.forEachIndexed { index, row ->
      y += drawSummaryRow(
        cardX = x,
        cardWidth = width,
        top = y,
        row = row,
        compact = compact,
      )
      if (index != card.rows.lastIndex) y += rowGap
    }
  }

  private fun drawSummaryRow(
    cardX: Float,
    cardWidth: Float,
    top: Float,
    row: PdfSummaryRow,
    compact: Boolean,
  ): Float {
    val padding = if (compact) COMPACT_CARD_PADDING else CARD_PADDING
    val labelFontSize = if (compact) 8.2f else LABEL_FONT_SIZE
    val valueFontSize = if (compact) 8.8f else BODY_FONT_SIZE
    val colGap = if (compact) 8f else padding
    val innerWidth = (cardWidth - padding * 2 - colGap).coerceAtLeast(60f)
    val labelWidth = summaryLabelWidth(innerWidth, cardWidth, compact)
    val valueWidth = (innerWidth - labelWidth).coerceAtLeast(40f)
    val labelLines =
      wrapText(row.label, labelWidth, labelFontSize, bold = true)
    val valueLines = wrapText(
      row.value.ifBlank { " " },
      valueWidth,
      valueFontSize,
      bold = false,
    )
    val rowHeight = max(
      labelLines.height(labelFontSize),
      valueLines.height(valueFontSize),
    )
    page.drawTextLines(
      x = cardX + padding,
      top = top,
      lines = labelLines,
      font = PdfFont.BOLD,
      fontSize = labelFontSize,
      color = PdfColor.TEXT_MUTED,
    )
    page.drawTextLines(
      x = cardX + padding + labelWidth + colGap,
      top = top,
      lines = valueLines,
      font = PdfFont.REGULAR,
      fontSize = valueFontSize,
      color = PdfColor.TEXT,
    )
    return rowHeight
  }

  private fun estimateCardHeight(
    card: PdfSummaryCard,
    cardWidth: Float,
    compact: Boolean,
  ): Float {
    val padding = if (compact) COMPACT_CARD_PADDING else CARD_PADDING
    val titleFontSize = if (compact) 9.6f else BODY_FONT_SIZE
    val titleGap = if (compact) 6f else 8f
    val rowGap = if (compact) 4.2f else 6f
    val labelFontSize = if (compact) 8.2f else LABEL_FONT_SIZE
    val valueFontSize = if (compact) 8.8f else BODY_FONT_SIZE
    val colGap = if (compact) 8f else padding
    val innerWidth = (cardWidth - padding * 2 - colGap).coerceAtLeast(60f)
    val labelWidth = summaryLabelWidth(innerWidth, cardWidth, compact)
    val valueWidth = (innerWidth - labelWidth).coerceAtLeast(40f)

    var height = padding * 2
    card.title?.takeIf { it.isNotBlank() }
      ?.let { title ->
        height += wrapText(
          title,
          cardWidth - padding * 2,
          titleFontSize,
          bold = true,
        )
          .height(titleFontSize) + if (card.rows.isNotEmpty()) titleGap else 0f
      }
    card.rows.forEachIndexed { index, row ->
      val labelHeight =
        wrapText(row.label, labelWidth, labelFontSize, bold = true)
          .height(labelFontSize)
      val valueHeight = wrapText(
        row.value.ifBlank { " " },
        valueWidth,
        valueFontSize,
        bold = false,
      )
        .height(valueFontSize)
      height += max(labelHeight, valueHeight)
      if (index != card.rows.lastIndex) height += rowGap
    }
    return height
  }

  private fun summaryLabelWidth(
    innerWidth: Float,
    cardWidth: Float,
    compact: Boolean,
  ): Float =
    if (compact) {
      val cap = if (cardWidth >= 320f) 148f else 94f
      min(cap, innerWidth * 0.45f)
    } else {
      min(152f, innerWidth * 0.42f)
    }

  private fun drawTableSection(section: PdfTableSection) {
    val effectiveRows = pruneEmptyTableColumns(section.rows)
    if (effectiveRows.isEmpty()) return
    val bodyRows = effectiveRows.drop(1)
    val profile = buildPdfTableProfile(effectiveRows.first())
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
    bodyRows.forEachIndexed { rowIndex, row ->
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
      if (rowIndex % 2 == 1) {
        page.fillRect(
          x = PAGE_MARGIN,
          top = cursorY,
          width = CONTENT_WIDTH,
          height = rowHeight,
          color = PdfColor.ROW_ALT_FILL,
        )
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
        color = PdfColor.TEXT,
      )
      x += width
    }
    cursorY += height + ROW_GAP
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
      color = PdfColor.BRAND_NAVY,
    )
    cursorY += requiredHeight
  }

  private fun sectionTitleHeight(title: String): Float =
    wrapText(title, CONTENT_WIDTH, SECTION_FONT_SIZE, bold = true).height(
      SECTION_FONT_SIZE
    ) + 8f

  private fun stampFooters() {
    val totalPages = pages.size
    if (totalPages == 0) return
    val ruleTop = PAGE_HEIGHT - PAGE_MARGIN - FOOTER_HEIGHT + 4f
    val textTop = ruleTop + 6f
    val leftLabel = listOf(document.appName, document.title, document.headerMeta)
      .map { it.trim() }
      .filter { it.isNotEmpty() }
      .joinToString(" · ")
    val maxLeftWidth = CONTENT_WIDTH - 96f

    pages.forEachIndexed { index, canvas ->
      canvas.drawLine(
        startX = PAGE_MARGIN,
        startY = ruleTop,
        endX = PAGE_MARGIN + CONTENT_WIDTH,
        endY = ruleTop,
        color = PdfColor.BORDER,
        lineWidth = 0.5f,
      )
      if (leftLabel.isNotEmpty()) {
        val leftText = ellipsizeText(leftLabel, maxLeftWidth, FOOTER_FONT_SIZE, bold = false)
        canvas.drawTextLines(
          x = PAGE_MARGIN,
          top = textTop,
          lines = listOf(leftText),
          font = PdfFont.REGULAR,
          fontSize = FOOTER_FONT_SIZE,
          color = PdfColor.TEXT_MUTED,
        )
      }
      val pageLabel = "Page ${index + 1} of $totalPages"
      val pageLabelWidth = estimateTextWidth(pageLabel, FOOTER_FONT_SIZE, bold = true)
      canvas.drawTextLines(
        x = PAGE_MARGIN + CONTENT_WIDTH - pageLabelWidth,
        top = textTop,
        lines = listOf(pageLabel),
        font = PdfFont.BOLD,
        fontSize = FOOTER_FONT_SIZE,
        color = PdfColor.TEXT_MUTED,
      )
    }
  }

  private fun ellipsizeText(
    text: String,
    maxWidth: Float,
    fontSize: Float,
    bold: Boolean,
  ): String {
    if (estimateTextWidth(text, fontSize, bold) <= maxWidth) return text
    val ellipsis = "..."
    var end = text.length
    while (end > 0 && estimateTextWidth(text.substring(0, end) + ellipsis, fontSize, bold) > maxWidth) {
      end -= 1
    }
    return if (end <= 0) "" else text.substring(0, end).trimEnd() + ellipsis
  }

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
    cursorY + height <= PAGE_HEIGHT - PAGE_MARGIN - FOOTER_HEIGHT

  private fun usablePageHeight(): Float =
    PAGE_HEIGHT - PAGE_MARGIN * 2 - FOOTER_HEIGHT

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

/**
 * Removes columns whose body cells are completely blank across all rows of a populated table.
 * Empty schema-only tables (header row with zero body rows) keep all columns intact.
 */
internal fun pruneEmptyTableColumns(rows: List<List<String>>): List<List<String>> {
  if (rows.size <= 1) return rows
  val columnCount = rows.maxOfOrNull { it.size } ?: return rows
  if (columnCount == 0) return rows
  val bodyRows = rows.drop(1)
  val keptIndices = (0 until columnCount).filter { col ->
    bodyRows.any { row -> row.getOrElse(col) { "" }.isNotBlank() }
  }
  if (keptIndices.isEmpty() || keptIndices.size == columnCount) return rows
  return rows.map { row -> keptIndices.map { col -> row.getOrElse(col) { "" } } }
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

  fun fillRoundedRect(
    x: Float,
    top: Float,
    width: Float,
    height: Float,
    radius: Float,
    color: PdfColor,
  ) {
    commands.append("q ${color.fillCommand()} ")
    appendRoundedRectPath(x, top, width, height, radius)
    commands.append(" f Q\n")
  }

  fun strokeRoundedRect(
    x: Float,
    top: Float,
    width: Float,
    height: Float,
    radius: Float,
    color: PdfColor,
    lineWidth: Float,
  ) {
    commands.append("q ${format(lineWidth)} w ${color.strokeCommand()} ")
    appendRoundedRectPath(x, top, width, height, radius)
    commands.append(" S Q\n")
  }

  private fun appendRoundedRectPath(
    x: Float,
    top: Float,
    width: Float,
    height: Float,
    radius: Float,
  ) {
    val r = min(radius, min(width, height) / 2f)
    val k = r * 0.55228475f
    val x0 = x
    val x1 = x + width
    val yBottom = PAGE_HEIGHT - top - height
    val yTop = PAGE_HEIGHT - top
    commands.append("${format(x0 + r)} ${format(yBottom)} m ")
    commands.append("${format(x1 - r)} ${format(yBottom)} l ")
    commands.append("${format(x1 - r + k)} ${format(yBottom)} ${format(x1)} ${format(yBottom + r - k)} ${format(x1)} ${format(yBottom + r)} c ")
    commands.append("${format(x1)} ${format(yTop - r)} l ")
    commands.append("${format(x1)} ${format(yTop - r + k)} ${format(x1 - r + k)} ${format(yTop)} ${format(x1 - r)} ${format(yTop)} c ")
    commands.append("${format(x0 + r)} ${format(yTop)} l ")
    commands.append("${format(x0 + r - k)} ${format(yTop)} ${format(x0)} ${format(yTop - r + k)} ${format(x0)} ${format(yTop - r)} c ")
    commands.append("${format(x0)} ${format(yBottom + r)} l ")
    commands.append("${format(x0)} ${format(yBottom + r - k)} ${format(x0 + r - k)} ${format(yBottom)} ${format(x0 + r)} ${format(yBottom)} c h")
  }

  fun drawPolygon(
    points: List<Pair<Float, Float>>,
    fill: PdfColor,
    stroke: PdfColor,
    lineWidth: Float,
  ) {
    if (points.size < 3) return
    commands.append("q 1 j ${format(lineWidth)} w ${fill.fillCommand()} ${stroke.strokeCommand()} ")
    appendPolygonPath(points)
    commands.append(" B Q\n")
  }

  fun drawClippedPolygonShadow(
    clipPts: List<Pair<Float, Float>>,
    shadowPts: List<Pair<Float, Float>>,
    shadowColor: PdfColor,
    lineWidth: Float,
  ) {
    if (clipPts.size < 3 || shadowPts.size < 3) return
    commands.append("q 1 j ")
    appendPolygonPath(clipPts)
    commands.append(" W n ${format(lineWidth)} w ${shadowColor.fillCommand()} ${shadowColor.strokeCommand()} ")
    appendPolygonPath(shadowPts)
    commands.append(" B Q\n")
  }

  private fun appendPolygonPath(points: List<Pair<Float, Float>>) {
    points.forEachIndexed { idx, (px, pTop) ->
      val op = if (idx == 0) "m" else "l"
      commands.append("${format(px)} ${format(PAGE_HEIGHT - pTop)} $op ")
    }
    commands.append("h")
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

  private fun format(value: Float): String {
    val rounded = (value * 1000f).roundToInt() / 1000f
    return rounded.toString().removeSuffix(".0")
  }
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

  private fun format(value: Float): String {
    val rounded = (value * 1000f).roundToInt() / 1000f
    return rounded.toString().removeSuffix(".0")
  }

  companion object {
    val TEXT = PdfColor(0.12f, 0.16f, 0.22f)
    val TEXT_MUTED = PdfColor(0.36f, 0.42f, 0.5f)
    val BORDER = PdfColor(0.73f, 0.78f, 0.84f)
    val CARD_FILL = PdfColor(0.98f, 0.99f, 1.0f)
    val HEADER_FILL = PdfColor(0.91f, 0.95f, 1.0f)

    val BRAND_NAVY = PdfColor(0.08f, 0.16f, 0.28f)
    val ACCENT_BLUE = PdfColor(0.12f, 0.41f, 0.74f)
    val ACCENT_BLUE_SOFT = PdfColor(0.58f, 0.71f, 0.86f)
    val ACCENT_GOLD = PdfColor(0.89f, 0.66f, 0.29f)
    val KPI_PRIMARY_FILL = PdfColor(0.94f, 0.97f, 1.0f)
    val KPI_WARNING_FILL = PdfColor(1.0f, 0.97f, 0.91f)
    val KPI_WARNING_ACCENT = PdfColor(0.85f, 0.47f, 0.02f)
    val KPI_WARNING_TEXT = PdfColor(0.71f, 0.33f, 0.04f)
    val ROW_ALT_FILL = PdfColor(0.985f, 0.99f, 0.997f)

    val LOGO_BG = PdfColor(0.96f, 0.97f, 0.99f)
    val LOGO_BOTTOM_DARK = PdfColor(0.04f, 0.22f, 0.44f)
    val LOGO_BOTTOM_FACE = PdfColor(0.11f, 0.37f, 0.68f)
    val LOGO_BOTTOM_SHADOW = PdfColor(0.08f, 0.29f, 0.53f)
    val LOGO_MID_DARK = PdfColor(0.12f, 0.41f, 0.74f)
    val LOGO_MID_FACE = PdfColor(0.33f, 0.61f, 0.91f)
    val LOGO_MID_SHADOW = PdfColor(0.26f, 0.48f, 0.73f)
    val LOGO_TOP_DARK = PdfColor(0.70f, 0.48f, 0.14f)
  }
}

private const val PAGE_WIDTH = 792f
private const val PAGE_HEIGHT = 612f
private const val PAGE_MARGIN = 28f
private const val FOOTER_HEIGHT = 20f
private const val FOOTER_FONT_SIZE = 8f
private const val CONTENT_WIDTH = PAGE_WIDTH - PAGE_MARGIN * 2
private const val LOGO_SIZE = 38f
private const val TITLE_FONT_SIZE = 19f
private const val SUBTITLE_FONT_SIZE = 9.5f
private const val HEADER_RULE_GAP = 8f
private const val KPI_TILE_HEIGHT = 38f
private const val SECTION_FONT_SIZE = 13f
private const val BODY_FONT_SIZE = 10.5f
private const val LABEL_FONT_SIZE = 9.5f
private const val HEADER_FONT_SIZE = 8.8f
private const val TABLE_FONT_SIZE = 8.1f
private const val LINE_HEIGHT_MULTIPLIER = 1.22f
private const val CELL_PADDING = 3.5f
private const val CARD_PADDING = 12f
private const val COMPACT_CARD_PADDING = 9f
private const val SECTION_GAP = 12f
private const val CARD_GAP = 8f
private const val ROW_GAP = 1f
private const val MIN_GRID_CARD_WIDTH = 195f
private const val NEST_INDENT = 16f
private const val NEST_BAR_OFFSET = 8f

internal data class PdfTableProfile(
  val headerLabels: List<String>,
  val columnWidths: List<Float>,
  val headerFontSize: Float,
  val bodyFontSize: Float,
)
