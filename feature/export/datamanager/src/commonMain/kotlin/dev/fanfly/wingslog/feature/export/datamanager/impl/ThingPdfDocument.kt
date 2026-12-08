package dev.fanfly.wingslog.feature.export.datamanager.impl

/**
 * Render-ready document model for a single thing export PDF.
 */
data class ThingPdfDocument(
  val title: String,
  val subtitle: String,
  val summarySections: List<PdfSummarySection>,
  val tableSections: List<PdfTableSection>,
  val appName: String = "SquawkIt",
  val headerMeta: String = "",
  val highlights: List<PdfMetricTile> = emptyList(),
  val showLogo: Boolean = true,
)

enum class PdfMetricAccent {
  NEUTRAL,
  PRIMARY,
  WARNING,
}

data class PdfMetricTile(
  val label: String,
  val value: String,
  val accent: PdfMetricAccent = PdfMetricAccent.NEUTRAL,
)

enum class PdfCardLayout {
  STACKED,
  GRID,
}

data class PdfSummarySection(
  val title: String,
  val cards: List<PdfSummaryCard>,
  val layout: PdfCardLayout = PdfCardLayout.STACKED,
  val maxColumns: Int = 3,
)

data class PdfSummaryCard(
  val title: String? = null,
  val rows: List<PdfSummaryRow>,
  val nestLevel: Int = 0,
  val groupKey: String = "",
  val fullWidth: Boolean = false,
)

data class PdfSummaryRow(
  val label: String,
  val value: String,
)

data class PdfTableSection(
  val title: String,
  val rows: List<List<String>>,
)
