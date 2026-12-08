package dev.fanfly.wingslog.feature.export.datamanager.impl

import com.google.common.truth.Truth.assertThat
import dev.fanfly.wingslog.core.template.ThingInflater
import dev.fanfly.wingslog.core.template.canonical.AirplaneTemplate
import dev.fanfly.wingslog.core.template.canonical.CanonicalTemplates
import dev.fanfly.wingslog.core.template.impl.BakedInTemplateRegistry
import dev.fanfly.wingslog.datalog.DataLog
import dev.fanfly.wingslog.datalog.DataLogFormat
import dev.fanfly.wingslog.datalog.DataLogSeries
import dev.fanfly.wingslog.datalog.DataLogSeriesKind
import dev.fanfly.wingslog.datalog.DataLogSource
import dev.fanfly.wingslog.feature.export.datamanager.ExportDateRange
import dev.fanfly.wingslog.feature.export.datamanager.ExportFormat
import dev.fanfly.wingslog.feature.export.datamanager.ExportRequest
import dev.fanfly.wingslog.feature.tasks.model.DueMetadata
import dev.fanfly.wingslog.feature.tasks.model.DueStatus
import dev.fanfly.wingslog.id.DataLogId
import dev.fanfly.wingslog.id.ThingId
import dev.fanfly.wingslog.task.ComplianceType
import dev.fanfly.wingslog.task.InspectionRule
import dev.fanfly.wingslog.task.MaintenanceTask
import dev.fanfly.wingslog.task.TaskOrigin
import dev.fanfly.wingslog.task.TaskOriginKind
import dev.fanfly.wingslog.task.TimeRule
import dev.fanfly.wingslog.thing.Attachment
import dev.fanfly.wingslog.thing.AttachmentType
import dev.fanfly.wingslog.thing.Comment
import dev.fanfly.wingslog.thing.CommentParentType
import dev.fanfly.wingslog.thing.Component
import dev.fanfly.wingslog.thing.ComponentType
import dev.fanfly.wingslog.thing.MaintenanceLog
import dev.fanfly.wingslog.thing.MeterReading
import dev.fanfly.wingslog.thing.Spec
import dev.fanfly.wingslog.thing.Thing
import dev.fanfly.wingslog.thing.ThingTemplate
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import org.junit.Test
import com.squareup.wire.Instant as WireInstant

class PdfExportWriterTest {

  private val writer = PdfExportWriter()

  @Test
  fun buildPdfTableProfile_mapsDynamicColumnSubsetsByHeaderName() {
    val propHeader = listOf(
      "Date",
      "Prop Time",
      "Airframe Time",
      "Work Description",
      "Inspections",
      "Reference Numbers",
      "Technician",
      "Cert Type",
      "Cert #",
      "Attachments",
    )
    val propProfile = buildPdfTableProfile(propHeader)
    assertThat(propProfile.headerLabels).containsExactly(
      "Date",
      "Prop Time",
      "AF Time",
      "Work Description",
      "Inspections",
      "Ref #",
      "Technician",
      "Cert",
      "Cert #",
      "Attachments",
    ).inOrder()
    assertThat(propProfile.columnWidths).hasSize(propHeader.size)

    val multiEngineAirframeHeader = listOf(
      "Date",
      "Airframe Time",
      "Engine 1 Time",
      "Engine 2 Time",
      "Work Description",
      "Inspections",
      "Reference Numbers",
      "Squawks Addressed",
      "Technician",
      "Cert Type",
      "Cert #",
      "Attachments",
    )
    val multiEngineProfile = buildPdfTableProfile(multiEngineAirframeHeader)
    assertThat(multiEngineProfile.headerLabels).containsExactly(
      "Date",
      "AF Time",
      "Eng 1 Time",
      "Eng 2 Time",
      "Work Description",
      "Inspections",
      "Ref #",
      "Squawks",
      "Technician",
      "Cert",
      "Cert #",
      "Attachments",
    ).inOrder()
    assertThat(multiEngineProfile.columnWidths).hasSize(
      multiEngineAirframeHeader.size
    )
  }

  @Test
  fun airplanePdf_rendersExactTableHeadersAcrossAllFiveSections() = runTest {
    val plane = Thing(
      id = "plane-1",
      spec = listOf(
        Spec(key = "tail_number", value_ = "N12345"),
        Spec(key = "make", value_ = "Cessna"),
        Spec(key = "model", value_ = "172"),
      ),
      components = listOf(
        Component(
          slot_key = "airframe",
          make = "Cessna",
          model = "172",
          serial = "AF-1",
          children = listOf(
            Component(
              slot_key = "engine",
              make = "Lycoming",
              model = "O-360",
              serial = "ENG-1",
              children = listOf(
                Component(
                  slot_key = "propeller",
                  children = listOf(
                    Component(
                      slot_key = "hub",
                      make = "McCauley",
                      model = "2A34C",
                      serial = "HUB-1"
                    ),
                    Component(slot_key = "blade", serial = "BLD-1"),
                    Component(slot_key = "blade", serial = "BLD-2"),
                  ),
                )
              ),
            )
          ),
        )
      ),
    )

    val pdfText = buildPdfText(plane, AirplaneTemplate.TEMPLATE)
    val headers = extractAllSectionHeaders(pdfText)

    assertThat(headers["01 Airframe"]).containsExactly(
      "Date",
      "AF Time",
      "Eng Time",
      "Work Description",
      "Inspections",
      "Ref #",
      "Squawks",
      "Technician",
      "Cert",
      "Cert #",
      "Attachments",
    ).inOrder()
    assertThat(headers["02 Engine"]).containsExactly(
      "Date",
      "Eng Time",
      "AF Time",
      "Work Description",
      "Inspections",
      "Ref #",
      "Squawks",
      "Technician",
      "Cert",
      "Cert #",
      "Attachments",
    ).inOrder()
    assertThat(headers["03 Prop"]).containsExactly(
      "Date",
      "Prop Time",
      "AF Time",
      "Work Description",
      "Inspections",
      "Ref #",
      "Squawks",
      "Technician",
      "Cert",
      "Cert #",
      "Attachments",
    ).inOrder()
    assertThat(headers["10 Tasks"]).containsExactly(
      "Title",
      "Status",
      "Comp.",
      "Type",
      "Ref #",
      "Auth.",
      "Schedule",
      "Last Date",
      "Last Meter",
      "Next Date",
      "Next Meter",
      "One-Time",
      "Notes",
      "Details",
      "Attachments",
    ).inOrder()
    // 8 columns: includes Addressed By and Attachments, no stale Comp. or Serial columns.
    assertThat(headers["11 Squawks"]).containsExactly(
      "Created",
      "Title",
      "Description",
      "Priority",
      "Status",
      "Action Date",
      "Addressed By",
      "Attachments",
    ).inOrder()
  }

  @Test
  fun genericTemplates_renderExactAlignedPdfTableHeaders() = runTest {
    val carHeaders = extractAllSectionHeaders(
      buildPdfText(
        Thing(id = "car-1", name = "Civic"),
        CanonicalTemplates.AUTOMOTIVE
      )
    )
    assertThat(carHeaders["01 Service Records"]).containsExactly(
      "Date",
      "Odometer (mi)",
      "Work Description",
      "Services Completed",
      "Ref #",
      "Issues Addressed",
      "Mechanic",
      "Cert",
      "Cert #",
      "Attachments",
    ).inOrder()
    assertThat(carHeaders["10 Services"]).containsExactly(
      "Title",
      "Status",
      "Type",
      "Ref #",
      "Auth.",
      "Schedule",
      "Last Date",
      "Last Meter",
      "Next Date",
      "Next Meter",
      "One-Time",
      "Notes",
      "Details",
      "Attachments",
    ).inOrder()
    assertThat(carHeaders["11 Issues"]).containsExactly(
      "Created",
      "Title",
      "Description",
      "Priority",
      "Status",
      "Action Date",
      "Addressed By",
      "Attachments",
    ).inOrder()

    val boatHeaders = extractAllSectionHeaders(
      buildPdfText(
        Thing(id = "boat-1", name = "Cruiser"),
        CanonicalTemplates.BOAT
      )
    )
    assertThat(boatHeaders["01 Service Records"]).containsExactly(
      "Date",
      "Engine Hours (hrs)",
      "Work Description",
      "Services Completed",
      "Issues Addressed",
      "Mechanic",
      "Cert",
      "Cert #",
      "Attachments",
    ).inOrder()
    assertThat(boatHeaders["10 Services"]).containsExactly(
      "Title",
      "Status",
      "Schedule",
      "Last Date",
      "Last Meter",
      "Next Date",
      "Next Meter",
      "One-Time",
      "Notes",
      "Attachments",
    ).inOrder()
    assertThat(boatHeaders["11 Issues"]).hasSize(8)

    val bikeHeaders = extractAllSectionHeaders(
      buildPdfText(
        Thing(id = "bike-1", name = "Gravel"),
        CanonicalTemplates.BIKE
      )
    )
    assertThat(bikeHeaders["01 Service Records"]).containsExactly(
      "Date",
      "Distance (mi)",
      "Ride Hours (hrs)",
      "Work Description",
      "Services Completed",
      "Issues Addressed",
      "Person",
      "Attachments",
    ).inOrder()
    assertThat(bikeHeaders["10 Services"]).containsExactly(
      "Title",
      "Status",
      "Schedule",
      "Last Date",
      "Last Meter",
      "Next Date",
      "Next Meter",
      "One-Time",
      "Notes",
      "Attachments",
    ).inOrder()
    assertThat(bikeHeaders["11 Issues"]).hasSize(8)

    val homeHeaders = extractAllSectionHeaders(
      buildPdfText(
        Thing(id = "home-1", name = "Lake House"),
        CanonicalTemplates.HOME
      )
    )
    assertThat(homeHeaders["01 Work Logs"]).containsExactly(
      "Date",
      "Work Description",
      "Maintenance Tasks Completed",
      "Attention Items Addressed",
      "Person",
      "Cert",
      "Cert #",
      "Attachments",
    ).inOrder()
    assertThat(homeHeaders["10 Maintenance Tasks"]).containsExactly(
      "Title",
      "Status",
      "Schedule",
      "Last Date",
      "Next Date",
      "One-Time",
      "Notes",
      "Attachments",
    ).inOrder()
    assertThat(homeHeaders["10 Maintenance Tasks"]).doesNotContain("Comp.")
    assertThat(homeHeaders["10 Maintenance Tasks"]).doesNotContain("Last Meter")
    assertThat(homeHeaders["10 Maintenance Tasks"]).doesNotContain("Next Meter")

    val customHeaders = extractAllSectionHeaders(
      buildPdfText(
        Thing(id = "custom-1", name = "Espresso"),
        CanonicalTemplates.CUSTOM
      )
    )
    assertThat(customHeaders["01 Logs"]).containsExactly(
      "Date",
      "Work Description",
      "Tasks Completed",
      "Issues Addressed",
      "Person",
      "Attachments",
    ).inOrder()
    assertThat(customHeaders["10 Tasks"]).containsExactly(
      "Title",
      "Status",
      "Schedule",
      "Last Date",
      "Next Date",
      "One-Time",
      "Notes",
      "Attachments",
    ).inOrder()

    // Verify 16-column Airplane Tasks table (with Status + Source) renders clean headers when populated.
    val planeLog = MaintenanceLog(
      id = "l-src",
      component_type = ComponentType.COMPONENT_AIRFRAME,
      timestamp = WireInstant.parse("2025-05-01T00:00:00Z"),
      readings = listOf(MeterReading(meter_key = "airframe_hours", value_ = 1200.0)),
    )
    val planeWithSourceBundle = ThingBundle(
      thing = ThingInflater.inflate(
        Thing(id = "plane-src", spec = listOf(Spec(key = "tail_number", value_ = "N12345"))),
        AirplaneTemplate.TEMPLATE,
      ),
      logs = listOf(planeLog),
      tasks = listOf(
        MaintenanceTask(
          id = "t-src",
          title = "Annual",
          component = ComponentType.COMPONENT_AIRFRAME,
          type = ComplianceType.COMPLIANCE_TYPE_ROUTINE_INSPECTION,
          reference_number = "FAR 91.409",
          compliance_authority = "FAA",
          notes = "Check ADs",
          compliance_details = "Complete inspection",
          is_one_time = false,
          rules = listOf(InspectionRule(time_rule = TimeRule(interval_months = 12))),
          origin = TaskOrigin(kind = TaskOriginKind.TASK_ORIGIN_KIND_AI_DOCUMENT, citation = "POH"),
          attachments = listOf(
            Attachment(
              id = "att-t-1",
              name = "POH.pdf",
              type = AttachmentType.ATTACHMENT_TYPE_PDF,
            )
          ),
        )
      ),
      dueByTaskId = mapOf(
        "t-src" to DueMetadata(
          status = DueStatus.DUE_SOON,
          nextDueDate = kotlinx.datetime.LocalDate(2026, 5, 1),
          nextDueEngine = 1300f,
          nextDueMeterKey = "airframe_hours",
        )
      ),
      lastCompliedByTaskId = mapOf("t-src" to planeLog),
      squawks = emptyList(),
      tasksById = emptyMap(),
      squawksById = emptyMap(),
      techniciansById = emptyMap(),
    )
    val plane16Pdf = LogbookExportArchiveBuilder(
      templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      appVersion = "SquawkIt 1.0 (1)",
    ).buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(planeWithSourceBundle.thing.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
        formats = setOf(ExportFormat.PDF),
      ),
      bundles = listOf(planeWithSourceBundle),
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 19, 14, 45),
      timeZone = TimeZone.UTC,
    ).first { it.path.endsWith(".pdf") }.bytes.decodeToString()
    assertThat(extractAllSectionHeaders(plane16Pdf)["10 Tasks"]).containsExactly(
      "Title",
      "Status",
      "Comp.",
      "Type",
      "Ref #",
      "Auth.",
      "Schedule",
      "Last Date",
      "Last Meter",
      "Next Date",
      "Next Meter",
      "One-Time",
      "Notes",
      "Details",
      "Source",
      "Attachments",
    ).inOrder()

    val commentBundle = planeWithSourceBundle.copy(
      tasksById = planeWithSourceBundle.tasks.associateBy { it.id },
      comments = listOf(
        Comment(
          id = "c-1",
          parent_id = "t-src",
          parent_type = CommentParentType.COMMENT_PARENT_TYPE_MAINTENANCE_TASK,
          text = "Check AD log",
          author_name = "Jordan",
          created_at = WireInstant.parse("2025-05-01T00:00:00Z"),
          edited_at = WireInstant.parse("2025-05-02T00:00:00Z"),
        )
      ),
    )
    val commentsPdf = LogbookExportArchiveBuilder(
      templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      appVersion = "SquawkIt 1.0 (1)",
    ).buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(commentBundle.thing.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
        formats = setOf(ExportFormat.PDF),
      ),
      bundles = listOf(commentBundle),
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 19, 14, 45),
      timeZone = TimeZone.UTC,
    ).first { it.path.endsWith(".pdf") }.bytes.decodeToString()
    assertThat(extractAllSectionHeaders(commentsPdf)["12 Comments"]).containsExactly(
      "Parent Type",
      "Parent Title",
      "Created",
      "Author",
      "Edited",
      "Comment",
    ).inOrder()

    val dataLogsBundle = planeWithSourceBundle.copy(
      dataLogs = listOf(
        DataLog(
          id = DataLogId("dl-1"),
          format = DataLogFormat.DATA_LOG_FORMAT_GARMIN_G3X,
          source = DataLogSource(product = "GDU 460"),
          start = WireInstant.parse("2025-05-10T15:30:00Z"),
          duration_seconds = 4320,
          start_location_ident = "KSQL",
          end_location_ident = "KPAO",
          sample_count = 4320,
          sample_rate_hz = 1.0f,
          airborne = true,
          file_name = "flight.csv",
          raw_size_bytes = 1024L,
          series = listOf(
            DataLogSeries(
              column = 1,
              name = "Oil Temp",
              short_name = "OilT",
              unit = "F",
              kind = DataLogSeriesKind.DATA_LOG_SERIES_KIND_NUMERIC,
              canonical_id = "engine[1].oil_temp",
              min = 180.0,
              max = 205.0,
              sample_count = 4320,
            )
          ),
        )
      ),
    )
    val dataLogsPdf = LogbookExportArchiveBuilder(
      templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      appVersion = "SquawkIt 1.0 (1)",
    ).buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(dataLogsBundle.thing.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
        formats = setOf(ExportFormat.PDF),
      ),
      bundles = listOf(dataLogsBundle),
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 19, 14, 45),
      timeZone = TimeZone.UTC,
    ).first { it.path.endsWith(".pdf") }.bytes.decodeToString()
    assertThat(extractAllSectionHeaders(dataLogsPdf)["15 Data Logs"]).containsExactly(
      "Start",
      "Duration",
      "Session",
      "Route",
      "Avionics",
      "Sampling",
      "Series Summary",
      "File",
    ).inOrder()
  }

  @Test
  fun pdfWriter_encodesWinAnsiAndTransliteratesUnsupportedUnicodeCleanly() =
    runTest {
      val plane = Thing(
        id = "plane-unicode",
        spec = listOf(
          Spec(key = "tail_number", value_ = "N98765"),
          Spec(key = "make", value_ = "Cessna"),
          Spec(key = "model", value_ = "182"),
        ),
        components = listOf(
          Component(
            slot_key = "airframe",
            children = listOf(
              Component(
                slot_key = "engine",
                children = listOf(
                  Component(
                    slot_key = "propeller",
                    children = listOf(
                      Component(
                        slot_key = "hub",
                        make = "Hartzell",
                        serial = "HUB-9"
                      ),
                      Component(
                        slot_key = "blade",
                        make = "Hartzell",
                        serial = "BLD-9"
                      ),
                    ),
                  )
                ),
              )
            ),
          )
        ),
      )

      val bytes = writer.write(
        ThingPdfDocument(
          title = "Café Muñoz — 72°F – 100€ “OK”",
          subtitle = "Oil → Filter ≥ 50 ✓ 👍 中文",
          summarySections = emptyList(),
          tableSections = emptyList(),
        )
      )

      // Strictly 7-bit ASCII bytes throughout the PDF output.
      assertThat(bytes.all { it.toInt() in 0..0x7F }).isTrue()
      val pdf = bytes.decodeToString()
      assertThat(pdf).startsWith("%PDF-1.4")
      assertThat(pdf).contains("/BaseFont /Helvetica /Encoding /WinAnsiEncoding")
      assertThat(pdf).contains("/BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding")
      assertThat(pdf).contains(
        "(Caf\\351 Mu\\361oz \\227 72\\260F \\226 100\\200 \\223OK\\224)"
      )
      assertThat(pdf).contains("(Oil -> Filter >= 50 OK ? ??)")

      // Also verify the real " · " blade separator in Airplane export PDF uses \267, not raw UTF-8.
      val planePdfBytes = buildPdfBytes(plane, AirplaneTemplate.TEMPLATE)
      assertThat(planePdfBytes.all { it.toInt() in 0..0x7F }).isTrue()
      val planePdf = planePdfBytes.decodeToString()
      assertThat(planePdf).contains("Hartzell \\267 BLD-9")
      assertThat(planePdf).doesNotContain("Hartzell · BLD-9")
    }

  @Test
  fun pdfWriter_omitsDividerLineForTitleOnlySummaryCards() {
    val bytes = writer.write(
      ThingPdfDocument(
        title = "Title Only Card Check",
        subtitle = "Subtitle",
        summarySections = listOf(
          PdfSummarySection(
            title = "People",
            cards = listOf(PdfSummaryCard(title = "Sam", rows = emptyList())),
          )
        ),
        tableSections = emptyList(),
      )
    )
    val pdf = bytes.decodeToString()
    assertThat(pdf).contains("(Sam)")
    assertThat(pdf).doesNotContain("0.60 w")
  }

  private suspend fun buildPdfText(
    thing: Thing,
    template: ThingTemplate,
    logs: List<MaintenanceLog> = emptyList(),
  ): String = buildPdfBytes(thing, template, logs).decodeToString()

  private suspend fun buildPdfBytes(
    thing: Thing,
    template: ThingTemplate,
    logs: List<MaintenanceLog> = emptyList(),
  ): ByteArray {
    val bundle = ThingBundle(
      thing = ThingInflater.inflate(thing, template),
      logs = logs,
      tasks = emptyList(),
      dueByTaskId = emptyMap(),
      lastCompliedByTaskId = emptyMap(),
      squawks = emptyList(),
      tasksById = emptyMap(),
      squawksById = emptyMap(),
      techniciansById = emptyMap(),
    )
    val entries = LogbookExportArchiveBuilder(
      templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      appVersion = "SquawkIt 1.0 (1)",
    ).buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(bundle.thing.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
        formats = setOf(ExportFormat.PDF),
      ),
      bundles = listOf(bundle),
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 19, 14, 45),
      timeZone = TimeZone.UTC,
    )
    return requireNotNull(entries.firstOrNull { it.path.endsWith(".pdf") }?.bytes)
  }

  private fun extractAllSectionHeaders(pdfText: String): Map<String, List<String>> {
    val streams =
      Regex("""stream\n(.*?)\nendstream""", RegexOption.DOT_MATCHES_ALL)
        .findAll(pdfText)
        .map { it.groupValues[1] }
        .toList()

    val result = linkedMapOf<String, List<String>>()
    val sectionTitleRegex =
      Regex("""BT [^/]+/F2 13(?:\.0)? Tf 1 0 0 1 28 ([0-9.]+) Tm \((.*?)\) Tj ET""")
    val headerFillRegex =
      Regex("""q 0\.91 0\.95 1 rg 28 ([0-9.]+) 736 ([0-9.]+) re f Q""")
    val textDrawRegex =
      Regex("""BT [^/]+/F[12] [0-9.]+ Tf 1 0 0 1 ([0-9.]+) ([0-9.]+) Tm \((.*?)\) Tj ET""")

    for (stream in streams) {
      val lines = stream.lines()
      var i = 0
      while (i < lines.size) {
        val titleMatch = sectionTitleRegex.matchEntire(lines[i])
        if (titleMatch != null) {
          val sectionTitle = unescapePdfLiteral(titleMatch.groupValues[2])
          if (!sectionTitle.endsWith("(cont.)") && i + 1 < lines.size) {
            val fillMatch = headerFillRegex.matchEntire(lines[i + 1])
            if (fillMatch != null) {
              val rectY = fillMatch.groupValues[1].toFloat()
              val rectHeight = fillMatch.groupValues[2].toFloat()
              val byColumnX = linkedMapOf<Float, MutableList<String>>()
              var j = i + 2
              while (j < lines.size) {
                val drawMatch = textDrawRegex.matchEntire(lines[j])
                if (drawMatch != null) {
                  val x = drawMatch.groupValues[1].toFloat()
                  val y = drawMatch.groupValues[2].toFloat()
                  if (y < rectY) break
                  if (y <= rectY + rectHeight) {
                    byColumnX.getOrPut(x) { mutableListOf() }
                      .add(unescapePdfLiteral(drawMatch.groupValues[3]))
                  }
                }
                j += 1
              }
              result[sectionTitle] = byColumnX.entries
                .sortedBy { it.key }
                .map { (_, parts) -> joinWrappedHeaderLines(parts) }
            }
          }
        }
        i += 1
      }
    }
    return result
  }

  private fun joinWrappedHeaderLines(parts: List<String>): String =
    parts.fold("") { acc, part ->
      when {
        acc.isEmpty() -> part
        acc.endsWith("-") -> acc + part
        else -> "$acc $part"
      }
    }

  private fun unescapePdfLiteral(literal: String): String =
    literal
      .replace("\\(", "(")
      .replace("\\)", ")")
      .replace("\\\\", "\\")

  @Test
  fun write_keepsSummarySectionTitleWithFirstCardAcrossPageBreak() {
    val doc = ThingPdfDocument(
      title = "Civic",
      subtitle = "Honda Civic - SquawkIt vehicle export PDF",
      summarySections = listOf(
        PdfSummarySection(
          title = "Export",
          cards = listOf(
            PdfSummaryCard(
              rows = (1..6).map { PdfSummaryRow("Field $it", "Value $it") }
            )
          ),
        ),
        PdfSummarySection(
          title = "Vehicle",
          cards = listOf(
            PdfSummaryCard(
              rows = (1..6).map { PdfSummaryRow("Spec $it", "SpecValue $it") }
            )
          ),
        ),
        PdfSummarySection(
          title = "Summary",
          cards = listOf(
            PdfSummaryCard(
              rows = (1..4).map { PdfSummaryRow("Metric $it", "$it") }
            )
          ),
        ),
        PdfSummarySection(
          title = "Collaborators",
          cards = listOf(
            PdfSummaryCard(
              rows = listOf(
                PdfSummaryRow("Owner (Host)", "Jane Pilot"),
                PdfSummaryRow("Co-owner", "Alex Partner"),
                PdfSummaryRow("Mechanic", "Sam Wrench"),
              )
            )
          ),
        ),
      ),
      tableSections = emptyList(),
    )

    val pdfText = writer.write(doc).decodeToString()
    val pageStreams = Regex("""stream\n(.*?)\nendstream""", RegexOption.DOT_MATCHES_ALL)
      .findAll(pdfText)
      .map { it.groupValues[1] }
      .toList()

    assertThat(pageStreams).hasSize(2)
    assertThat(pageStreams[0]).doesNotContain("(Collaborators)")
    assertThat(pageStreams[1]).contains("(Collaborators)")
    assertThat(pageStreams[1]).contains("(Jane Pilot)")
  }

  @Test
  fun pruneEmptyTableColumns_dropsCompletelyBlankColumnsAndKeepsEmptyTableHeaders() {
    val emptySchema = listOf(listOf("Date", "AF Time", "Ref #", "Attachments"))
    assertThat(pruneEmptyTableColumns(emptySchema)).isEqualTo(emptySchema)

    val sparseTable = listOf(
      listOf("Date", "AF Time", "Work Description", "Ref #", "Attachments"),
      listOf("2026-05-10", "1240.5", "Oil change", "", ""),
      listOf("2026-06-12", " ", "Filter swap", "   ", ""),
    )
    assertThat(pruneEmptyTableColumns(sparseTable)).containsExactly(
      listOf("Date", "AF Time", "Work Description"),
      listOf("2026-05-10", "1240.5", "Oil change"),
      listOf("2026-06-12", " ", "Filter swap"),
    ).inOrder()
  }

  @Test
  fun pdfWriter_hidesEmptyColumnsInRenderedTableAndExpandsRemainingColumns() {
    val pdfText = writer.write(
      ThingPdfDocument(
        title = "N12345",
        subtitle = "Cessna 172",
        summarySections = emptyList(),
        tableSections = listOf(
          PdfTableSection(
            title = "01 Airframe",
            rows = listOf(
              listOf("Date", "Work Description", "Ref #", "Attachments"),
              listOf("2026-05-10", "Annual inspection", "", ""),
            ),
          )
        ),
      )
    ).decodeToString()

    val headers = extractAllSectionHeaders(pdfText)
    assertThat(headers["01 Airframe"]).containsExactly("Date", "Work Description").inOrder()
    assertThat(pdfText).doesNotContain("(Ref #)")
    assertThat(pdfText).doesNotContain("(Attachments)")
  }

  @Test
  fun pdfWriter_rendersLogoHighlightsAndPageXOfYFootersOnEveryPage() {
    val manyRows = listOf(listOf("Date", "Work Description")) + (1..40).map { idx ->
      listOf("2026-01-${idx.coerceAtMost(28).toString().padStart(2, '0')}", "Log entry #$idx description line")
    }
    val pdfText = writer.write(
      ThingPdfDocument(
        title = "N12345",
        subtitle = "Cessna 172S · SquawkIt logbook export PDF",
        appName = "SquawkIt",
        headerMeta = "All time · 2026-12-07 14:30 UTC",
        highlights = listOf(
          PdfMetricTile("Airframe Time", "1265.0", PdfMetricAccent.PRIMARY),
          PdfMetricTile("Log Entries", "40"),
          PdfMetricTile("Open Squawks", "1", PdfMetricAccent.WARNING),
        ),
        summarySections = emptyList(),
        tableSections = listOf(PdfTableSection("01 Airframe", manyRows)),
      )
    ).decodeToString()

    val streams = Regex("""stream\n(.*?)\nendstream""", RegexOption.DOT_MATCHES_ALL)
      .findAll(pdfText)
      .map { it.groupValues[1] }
      .toList()
    assertThat(streams.size).isAtLeast(2)
    // Vector logo polygons drawn on page 1 only.
    assertThat(streams.first()).contains(" W n ")
    assertThat(streams.first()).contains("(Airframe Time)")
    assertThat(streams.first()).contains("(1265.0)")
    assertThat(streams.first()).contains("(Open Squawks)")
    assertThat(streams.last()).doesNotContain(" W n ")
    // Every page has a Page X of Y footer and app/document identifier.
    streams.forEachIndexed { idx, stream ->
      assertThat(stream).contains("(Page ${idx + 1} of ${streams.size})")
      assertThat(stream).contains("(SquawkIt \\267 N12345")
    }
  }

  @Test
  fun pdfWriter_rendersSideBySideGridCardsAndIndentsNestedChildren() {
    val pdfText = writer.write(
      ThingPdfDocument(
        title = "Canyon Grail",
        subtitle = "Gravel Bike",
        summarySections = listOf(
          PdfSummarySection(
            title = "Components",
            layout = PdfCardLayout.GRID,
            maxColumns = 3,
            cards = listOf(
              PdfSummaryCard(
                title = "Drivetrain",
                rows = listOf(PdfSummaryRow("Make", "Shimano")),
                nestLevel = 0,
              ),
              PdfSummaryCard(
                title = "Cassette",
                rows = listOf(PdfSummaryRow("Model", "CS-HG800")),
                nestLevel = 1,
                groupKey = "Drivetrain",
              ),
              PdfSummaryCard(
                title = "Chain",
                rows = listOf(PdfSummaryRow("Make", "KMC")),
                nestLevel = 1,
                groupKey = "Drivetrain",
              ),
              PdfSummaryCard(
                title = "Front Wheel",
                rows = listOf(PdfSummaryRow("Make", "DT Swiss")),
                nestLevel = 0,
              ),
              PdfSummaryCard(
                title = "Rear Wheel",
                rows = listOf(PdfSummaryRow("Make", "DT Swiss")),
                nestLevel = 0,
              ),
            ),
          )
        ),
        tableSections = emptyList(),
      )
    ).decodeToString()

    // Extract X positions of the side-by-side Front Wheel / Rear Wheel and indented Cassette / Chain titles.
    fun xOf(label: String): Float =
      Regex("""BT [^/]+/F2 [0-9.]+ Tf 1 0 0 1 ([0-9.]+) [0-9.]+ Tm \($label\) Tj ET""")
        .find(pdfText)!!.groupValues[1].toFloat()

    val drivetrainX = xOf("Drivetrain")
    val cassetteX = xOf("Cassette")
    val chainX = xOf("Chain")
    val frontX = xOf("Front Wheel")
    val rearX = xOf("Rear Wheel")

    // Child cards are indented right relative to root cards and placed side-by-side.
    assertThat(cassetteX).isGreaterThan(drivetrainX)
    assertThat(chainX).isGreaterThan(cassetteX)
    // Sibling root cards sit side-by-side.
    assertThat(rearX).isGreaterThan(frontX)
  }
}
