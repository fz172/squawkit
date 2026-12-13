package dev.fanfly.wingslog.feature.export.datamanager.impl

import com.google.common.truth.Truth.assertThat
import dev.fanfly.wingslog.core.model.id.value
import dev.fanfly.wingslog.core.template.MeterKeys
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
import dev.fanfly.wingslog.feature.sharing.model.ShareRole
import dev.fanfly.wingslog.feature.tasks.model.DueMetadata
import dev.fanfly.wingslog.feature.tasks.model.DueStatus
import dev.fanfly.wingslog.id.DataLogId
import dev.fanfly.wingslog.id.ThingId
import dev.fanfly.wingslog.task.ForceCompliedStatus
import dev.fanfly.wingslog.task.InspectionRule
import dev.fanfly.wingslog.task.MaintenanceTask
import dev.fanfly.wingslog.task.MeterRule
import dev.fanfly.wingslog.task.OnConditionRule
import dev.fanfly.wingslog.task.SeasonalRule
import dev.fanfly.wingslog.task.TaskOrigin
import dev.fanfly.wingslog.task.TaskOriginKind
import dev.fanfly.wingslog.task.TaskSourceKind
import dev.fanfly.wingslog.task.TimeRule
import dev.fanfly.wingslog.thing.Attachment
import dev.fanfly.wingslog.thing.AttachmentType
import dev.fanfly.wingslog.thing.CertificateType
import dev.fanfly.wingslog.thing.Certification
import dev.fanfly.wingslog.thing.Comment
import dev.fanfly.wingslog.thing.CommentParentType
import dev.fanfly.wingslog.thing.Component
import dev.fanfly.wingslog.thing.ComponentType
import dev.fanfly.wingslog.thing.MaintenanceLog
import dev.fanfly.wingslog.thing.ManualMeterReading
import dev.fanfly.wingslog.thing.MeterReading
import dev.fanfly.wingslog.thing.Spec
import dev.fanfly.wingslog.thing.Squawk
import dev.fanfly.wingslog.thing.SquawkDismissReason
import dev.fanfly.wingslog.thing.Technician
import dev.fanfly.wingslog.thing.Thing
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import com.squareup.wire.Instant as WireInstant

class LogbookExportArchiveBuilderTest {

  private val thingFolder = "N12345_Cessna_172"

  @Test
  fun buildEntries_embedsAttachmentPayloadsAndLinksCsvRows() = runTest {
    val availableAttachment =
      attachment(id = "abcd1234", name = "inspection photo.jpg")
    val missingAttachment = attachment(id = "efgh5678", name = "missing.pdf")
    val bundle = thingBundle(
      logs = listOf(
        MaintenanceLog(
          id = "log-1",
          work_description = "Annual inspection",
          component_type = ComponentType.COMPONENT_AIRFRAME,
          attachments = listOf(availableAttachment, missingAttachment),
        )
      )
    )

    val entries = LogbookExportArchiveBuilder(
      templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      appVersion = "SquawkIt 1.0.260519.10 (364)",
    ).buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(bundle.thing.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
      ),
      bundles = listOf(bundle),
      attachmentManifests = mapOf(
        bundle.thing.id to AttachmentExportManifest(
          byAttachmentId = mapOf(
            availableAttachment.id to AttachmentExportPayload(
              attachmentId = availableAttachment.id,
              relativePath = "attachments/abcd_inspection_photo.jpg",
              bytes = "photo-bytes".encodeToByteArray(),
            )
          ),
          notes = listOf("Attachment efgh5678 has no local blob record."),
        )
      ),
      generatedAt = LocalDateTime(2026, 5, 19, 14, 45),
      timeZone = TimeZone.UTC,
    )
      .associateBy { entry -> entry.path }

    assertThat(entries["$thingFolder/attachments/abcd_inspection_photo.jpg"]?.bytes?.decodeToString())
      .isEqualTo("photo-bytes")
    assertThat(entries["$thingFolder/N12345_Cessna_172.pdf"]?.bytes?.decodeToString())
      .startsWith("%PDF-1.4")
    assertThat(entries["$thingFolder/csv/01_Airframe.csv"]?.bytes?.decodeToString())
      .contains(
        "inspection photo.jpg -> attachments/abcd_inspection_photo.jpg\n" +
          "missing.pdf -> [attachment unavailable]"
      )
    assertThat(entries["README.txt"]?.bytes?.decodeToString())
      .contains("Attachment efgh5678 has no local blob record.")
    assertThat(entries["$thingFolder/csv/00_Thing_Info.csv"]?.bytes?.decodeToString())
      .contains("Export App Version,SquawkIt 1.0.260519.10 (364)")
    assertThat(entries["README.txt"]?.bytes?.decodeToString())
      .contains("App:       SquawkIt 1.0.260519.10 (364)")
    assertThat(entries["$thingFolder/csv/01_Airframe.csv"]?.bytes?.decodeToString())
      .doesNotContain("Log ID")
    assertThat(entries["$thingFolder/csv/10_Tasks.csv"]?.bytes?.decodeToString())
      .doesNotContain("Task ID")
    assertThat(entries["$thingFolder/csv/10_Tasks.csv"]?.bytes?.decodeToString())
      .contains("Status")
    assertThat(entries["$thingFolder/csv/10_Tasks.csv"]?.bytes?.decodeToString())
      .contains("One-Time")
    assertThat(entries["$thingFolder/csv/10_Tasks.csv"]?.bytes?.decodeToString())
      .contains("Task Details")
    assertThat(entries["$thingFolder/csv/11_Squawks.csv"]?.bytes?.decodeToString())
      .doesNotContain("Squawk ID")
    assertThat(entries["$thingFolder/csv/20_Technicians.csv"]?.bytes?.decodeToString())
      .doesNotContain("Technician ID")
    assertThat(entries["$thingFolder/csv/20_Technicians.csv"]?.bytes?.decodeToString())
      .doesNotContain("Sign-Offs in Export")
    val workbookEntries = readZipEntries(
      requireNotNull(entries["$thingFolder/SquawkIt_Logs_N12345_20260519.xlsx"]?.bytes)
    )
    assertThat(workbookEntries.keys).containsAtLeast(
      "[Content_Types].xml",
      "xl/workbook.xml",
      "xl/worksheets/sheet1.xml",
    )
    assertThat(workbookEntries["xl/workbook.xml"])
      .contains("<sheet name=\"00 Thing Info\"")
    assertThat(workbookEntries["xl/workbook.xml"])
      .contains("<sheet name=\"01 Airframe\"")
    assertThat(workbookEntries["xl/workbook.xml"])
      .contains("<sheet name=\"10 Tasks\"")
    assertThat(workbookEntries["xl/worksheets/sheet2.xml"])
      .contains("inspection photo.jpg -&gt; attachments/abcd_inspection_photo.jpg")
    assertThat(entries["README.txt"]?.bytes?.decodeToString())
      .contains("Inside each aircraft folder:")
    assertThat(entries["README.txt"]?.bytes?.decodeToString())
      .contains("-> Tasks -> Squawks -> Technicians")
  }

  @Test
  fun buildEntries_singleEngineAndPropellerUseUnnumberedTimeLabels() = runTest {
    // Built as a component tree, which is the only shape that exists since #668 part 3 — the
    // transitional fields are gone and nothing derives the tree from them any more.
    val thing = Thing(
      id = "thing-1",
      spec = listOf(
        Spec(key = "make", value_ = "Cessna"),
        Spec(key = "model", value_ = "172"),
        Spec(key = "serial", value_ = "172001"),
        Spec(key = "tail_number", value_ = "N12345"),
      ),
      components = listOf(
        Component(
          slot_key = "airframe",
          make = "Cessna",
          model = "172",
          serial = "172001",
          children = listOf(
            Component(
              slot_key = "engine",
              make = "Lycoming",
              model = "IO-360",
              serial = "ENG-1",
              children = listOf(
                Component(
                  slot_key = "propeller",
                  children = listOf(
                    Component(
                      slot_key = "hub",
                      make = "McCauley",
                      model = "2A34C",
                      serial = "PROP-1",
                    ),
                  ),
                ),
              ),
            ),
          ),
        ),
      ),
    )
    val bundle = thingBundle(
      thing = thing,
      logs = listOf(
        MaintenanceLog(
          id = "log-1",
          component_type = ComponentType.COMPONENT_AIRFRAME,
          work_description = "Oil change",
        )
      )
    )

    val entries = LogbookExportArchiveBuilder(
      templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      appVersion = "SquawkIt 1.0.260520.1 (365)",
    ).buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(bundle.thing.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
      ),
      bundles = listOf(bundle),
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 20, 9, 30),
      timeZone = TimeZone.UTC,
    )
      .associateBy { entry -> entry.path }

    val thingInfoCsv =
      requireNotNull(entries["$thingFolder/csv/00_Thing_Info.csv"]?.bytes?.decodeToString())
    val airframeCsv =
      requireNotNull(entries["$thingFolder/csv/01_Airframe.csv"]?.bytes?.decodeToString())
    val engineCsv =
      requireNotNull(entries["$thingFolder/csv/02_Engine.csv"]?.bytes?.decodeToString())
    val propellerCsv =
      requireNotNull(entries["$thingFolder/csv/03_Propeller.csv"]?.bytes?.decodeToString())
    val workbookEntries = readZipEntries(
      requireNotNull(entries["$thingFolder/SquawkIt_Logs_N12345_20260520.xlsx"]?.bytes)
    )
    assertThat(entries["$thingFolder/N12345_Cessna_172.pdf"]?.bytes?.decodeToString()).startsWith(
      "%PDF-1.4"
    )

    assertThat(entries.keys).contains("$thingFolder/csv/02_Engine.csv")
    assertThat(entries.keys).contains("$thingFolder/csv/03_Propeller.csv")
    assertThat(entries.keys).doesNotContain("$thingFolder/csv/02_Engine_1.csv")
    assertThat(entries.keys).doesNotContain("$thingFolder/csv/03_Propeller_1.csv")
    assertThat(thingInfoCsv).contains("Current Engine Time")
    assertThat(thingInfoCsv).contains("Current Propeller Time")
    assertThat(thingInfoCsv).doesNotContain("Current Engine 1 Time")
    assertThat(thingInfoCsv).doesNotContain("Current Propeller 1 Time")
    assertThat(airframeCsv).contains("Date,Airframe Time,Engine Time,Work Description")
    assertThat(airframeCsv).doesNotContain("Engine 1 Time")
    assertThat(engineCsv).contains("Engine Time,Airframe Time,Work Description")
    assertThat(propellerCsv).contains("Prop Time,Airframe Time,Work Description")
    assertThat(workbookEntries["xl/workbook.xml"]).contains("<sheet name=\"02 Engine\"")
    assertThat(workbookEntries["xl/workbook.xml"]).contains("<sheet name=\"03 Prop\"")
    assertThat(workbookEntries["xl/workbook.xml"]).doesNotContain("<sheet name=\"02 Engine 1\"")
    assertThat(workbookEntries["xl/workbook.xml"]).doesNotContain("<sheet name=\"03 Prop 1\"")
    assertThat(workbookEntries.values.joinToString(separator = "\n")).contains("Current Engine Time")
    assertThat(workbookEntries.values.joinToString(separator = "\n")).contains("Current Propeller Time")
    assertThat(workbookEntries.values.joinToString(separator = "\n")).contains("Engine Time")
    assertThat(workbookEntries.values.joinToString(separator = "\n")).doesNotContain(
      "Engine 1 Time"
    )
  }

  @Test
  fun buildEntries_squawksUseCombinedStatusAndActionDateColumns() = runTest {
    val addressedLog = MaintenanceLog(
      id = "log-addressed",
      component_type = ComponentType.COMPONENT_AIRFRAME,
      timestamp = WireInstant.ofEpochSecond(1_715_728_000L),
      work_description = "Resolved squawk",
    )
    val bundle = thingBundle(
      logs = listOf(addressedLog),
      squawks = listOf(
        Squawk(
          id = "sq-addressed",
          title = "Oil seep",
          component_type = ComponentType.COMPONENT_AIRFRAME,
          addressed_by_log_id = addressedLog.id,
          created_at = WireInstant.ofEpochSecond(1_715_641_600L),
        ),
        Squawk(
          id = "sq-dismissed",
          title = "Legacy note",
          component_type = ComponentType.COMPONENT_ENGINE,
          dismiss_reason = SquawkDismissReason.SQUAWK_DISMISS_REASON_OBSOLETE,
          dismissed_at = WireInstant.ofEpochSecond(1_715_814_400L),
          created_at = WireInstant.ofEpochSecond(1_715_555_200L),
        ),
      ),
    )

    val entries = LogbookExportArchiveBuilder(
      templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      appVersion = "SquawkIt 1.0.260520.2 (366)",
    ).buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(bundle.thing.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
      ),
      bundles = listOf(bundle),
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 20, 10, 0),
      timeZone = TimeZone.UTC,
    )
      .associateBy { entry -> entry.path }

    val squawkCsv =
      requireNotNull(entries["$thingFolder/csv/11_Squawks.csv"]?.bytes?.decodeToString())
    val workbookEntries = readZipEntries(
      requireNotNull(entries["$thingFolder/SquawkIt_Logs_N12345_20260520.xlsx"]?.bytes)
    )
    val workbookText = workbookEntries.values.joinToString(separator = "\n")

    // No Component or Component Serial (#748): a squawk has never carried one — the form defaults
    // to COMPONENT_UNKNOWN and offers no way to change it — so both columns were noise on every
    // export, an aeroplane's included.
    assertThat(squawkCsv).contains(
      "Created,Title,Description,Priority,Status,Action Date,Addressed By,Attachments"
    )
    assertThat(squawkCsv).doesNotContain("Component")
    assertThat(squawkCsv).doesNotContain("Dismiss Reason")
    assertThat(squawkCsv).doesNotContain("Addressed By - Date")
    assertThat(squawkCsv).contains("Oil seep")
    assertThat(squawkCsv).contains(",Addressed,2024-05-14,Resolved squawk,")
    assertThat(squawkCsv).doesNotContain("2024-05-14 - Resolved squawk")
    assertThat(squawkCsv).contains("Legacy note")
    assertThat(squawkCsv).contains("Dismissed - Obsolete")
    assertThat(workbookText).contains("11 Squawks")
    assertThat(workbookText).contains("Action Date")
    assertThat(workbookText).contains("Addressed By")
    assertThat(workbookText).contains("Dismissed - Obsolete")
    assertThat(workbookText).doesNotContain("Dismiss Reason")
  }

  @Test
  fun buildEntries_onlyWritesSelectedReportFormatsButAlwaysKeepsAttachmentsAndReadme() =
    runTest {
      val photo = attachment(id = "abcd1234", name = "inspection photo.jpg")
      val bundle = thingBundle(
        logs = listOf(
          MaintenanceLog(
            id = "log-1",
            work_description = "Annual inspection",
            component_type = ComponentType.COMPONENT_AIRFRAME,
            attachments = listOf(photo),
          )
        )
      )

      val entries = LogbookExportArchiveBuilder(
        templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      ).buildEntries(
        request = ExportRequest(
          thingIds = listOf(ThingId(bundle.thing.id)),
          dateRange = ExportDateRange.AllTime,
          includeOpenSquawks = true,
          formats = setOf(ExportFormat.CSV),
        ),
        bundles = listOf(bundle),
        attachmentManifests = mapOf(
          bundle.thing.id to AttachmentExportManifest(
            byAttachmentId = mapOf(
              photo.id to AttachmentExportPayload(
                attachmentId = photo.id,
                relativePath = "attachments/abcd_inspection_photo.jpg",
                bytes = "photo-bytes".encodeToByteArray(),
              )
            ),
            notes = emptyList(),
          )
        ),
        generatedAt = LocalDateTime(2026, 5, 20, 9, 30),
        timeZone = TimeZone.UTC,
      )
        .associateBy { it.path }

      // CSV selected → CSV present; PDF and XLSX omitted.
      assertThat(entries.keys).contains("$thingFolder/csv/00_Thing_Info.csv")
      assertThat(entries.keys).doesNotContain("$thingFolder/N12345_Cessna_172.pdf")
      assertThat(entries.keys).doesNotContain("$thingFolder/SquawkIt_Logs_N12345_20260520.xlsx")
      // Attachments and README ride along regardless of the format selection.
      assertThat(entries.keys).contains("$thingFolder/attachments/abcd_inspection_photo.jpg")
      assertThat(entries.keys).contains("README.txt")
    }

  @Test
  fun buildEntries_multiThingUsesOneFolderPerThingAndRootReadme() = runTest {
    val secondThing =
      airplane("thing-2", "Beechcraft", "Bonanza", "BE35-1", "N54321")
    val firstBundle = thingBundle(
      logs = listOf(
        MaintenanceLog(
          id = "log-1",
          component_type = ComponentType.COMPONENT_AIRFRAME,
          work_description = "Inspection",
        )
      )
    )
    val secondBundle = thingBundle(
      logs = listOf(
        MaintenanceLog(
          id = "log-2",
          component_type = ComponentType.COMPONENT_AIRFRAME,
          work_description = "Brake service",
        )
      ),
      thing = secondThing,
    )

    val entries = LogbookExportArchiveBuilder(
      templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
    ).buildEntries(
      request = ExportRequest(
        thingIds = listOf(
          ThingId(firstBundle.thing.id),
          ThingId(secondBundle.thing.id)
        ),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
      ),
      bundles = listOf(firstBundle, secondBundle),
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 20, 11, 0),
      timeZone = TimeZone.UTC,
    )
      .associateBy { it.path }

    assertThat(entries.keys).contains("README.txt")
    assertThat(entries.keys).contains("N12345_Cessna_172/csv/00_Thing_Info.csv")
    assertThat(entries.keys).contains("N12345_Cessna_172/SquawkIt_Logs_N12345_20260520.xlsx")
    assertThat(entries.keys).contains("N12345_Cessna_172/N12345_Cessna_172.pdf")
    assertThat(entries.keys).contains("N54321_Beechcraft_Bonanza/csv/00_Thing_Info.csv")
    assertThat(entries.keys).contains("N54321_Beechcraft_Bonanza/SquawkIt_Logs_N54321_20260520.xlsx")
    assertThat(entries.keys).contains("N54321_Beechcraft_Bonanza/N54321_Beechcraft_Bonanza.pdf")
    assertThat(entries.keys).doesNotContain("00_Fleet_Summary.csv")
    assertThat(entries.keys).doesNotContain("SquawkIt_Logs_Fleet_20260520.xlsx")
  }

  private fun readZipEntries(bytes: ByteArray): Map<String, String> =
    buildMap {
      ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        while (true) {
          val entry = zip.nextEntry ?: break
          put(
            entry.name,
            zip.readBytes()
              .decodeToString()
          )
        }
      }
    }

  /** An airplane-shaped Thing: spec identity plus the component tree the builder reads. */
  private fun airplane(
    id: String,
    make: String,
    model: String,
    serial: String,
    tail: String,
  ) = Thing(
    id = id,
    spec = listOf(
      Spec(key = "make", value_ = make),
      Spec(key = "model", value_ = model),
      Spec(key = "serial", value_ = serial),
      Spec(key = "tail_number", value_ = tail),
    ),
    components = listOf(
      Component(
        slot_key = "airframe",
        make = make,
        model = model,
        serial = serial,
      ),
    ),
  )

  @Test
  fun buildEntries_writesAMileageTaskInItsOwnMeter() = runTest {
    // A keyed rule used to fall through scheduleLabel's `else` and export as "Unknown", and both
    // meter columns read the three aeroplane hour doubles a car never writes — so a car's tasks
    // table was a column of blanks under a schedule nobody could act on.
    val car = Thing(
      id = "car-1",
      spec = listOf(
        Spec(key = "make", value_ = "Honda"),
        Spec(key = "model", value_ = "Civic"),
        Spec(key = "serial", value_ = "VIN123"),
      ),
    )
    val task = MaintenanceTask(
      id = "task-1",
      title = "Oil and Filter Change",
      rules = listOf(
        InspectionRule(
          meter_rule = MeterRule(
            meter_key = MeterKeys.ODOMETER,
            interval = 5000f
          )
        )
      ),
    )
    val lastComplied = MaintenanceLog(
      id = "log-1",
      work_description = "Oil change",
      readings = listOf(
        MeterReading(
          meter_key = MeterKeys.ODOMETER,
          value_ = 80000.0
        )
      ),
      inspection_ids = listOf(task.id),
    )
    val bundle = ThingBundle(
      thing = ThingInflater.inflate(car, CanonicalTemplates.AUTOMOTIVE),
      logs = listOf(lastComplied),
      tasks = listOf(task),
      dueByTaskId = mapOf(
        task.id to DueMetadata(
          nextDueEngine = 85000f,
          nextDueMeterKey = MeterKeys.ODOMETER,
        )
      ),
      lastCompliedByTaskId = mapOf(task.id to lastComplied),
      squawks = emptyList(),
      tasksById = mapOf(task.id to task),
      squawksById = emptyMap(),
      techniciansById = emptyMap(),
    )

    val entries = LogbookExportArchiveBuilder(
      templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      appVersion = "SquawkIt 1.0.260519.10 (364)",
    ).buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(bundle.thing.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
      ),
      bundles = listOf(bundle),
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 19, 14, 45),
      timeZone = TimeZone.UTC,
    )
      .associateBy { entry -> entry.path }

    // "10_Services.csv", not "10_Tasks.csv": the generic layout names its tables from the lexicon,
    // and a car's tasks are services (#770).
    val tasksCsv = entries.entries.first { it.key.endsWith("10_Services.csv") }
      .value.bytes.decodeToString()

    assertThat(tasksCsv).contains("Every 5000 mi (Odometer)")
    assertThat(tasksCsv).contains("80000 mi")
    assertThat(tasksCsv).contains("85000 mi")
    // And no Component column at all. It used to read "Airframe" on every row of a car's task
    // table, because the value is `ComponentType` and a car has no part that enum can name (#732).
    assertThat(tasksCsv).doesNotContain("Component")
  }

  @Test
  fun anAeroplanesTaskTableKeepsItsComponentColumn() = runTest {
    // The other half of the rule above, and the one that matters: this column is real data on an
    // aeroplane — the task form sets it — so hiding it everywhere would have been a regression
    // dressed up as a cleanup.
    val task = MaintenanceTask(
      id = "task-1",
      title = "Annual",
      component = ComponentType.COMPONENT_ENGINE,
    )
    val bundle = thingBundle(logs = emptyList())
      .copy(tasks = listOf(task), tasksById = mapOf(task.id to task))

    val entries = LogbookExportArchiveBuilder(
      templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      appVersion = "SquawkIt 1.0.260519.10 (364)",
    ).buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(bundle.thing.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
      ),
      bundles = listOf(bundle),
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 19, 14, 45),
      timeZone = TimeZone.UTC,
    )
      .associateBy { entry -> entry.path }

    val tasksCsv = entries.entries.first { it.key.endsWith("10_Tasks.csv") }
      .value.bytes.decodeToString()

    assertThat(tasksCsv).contains("Title,Status,Component,Type")
    assertThat(tasksCsv).contains("Engine")
  }

  @Test
  fun buildEntries_namesDataLogReferencesWithTheirDuration() = runTest {
    val known =
      attachment(id = "ref-1", name = "Sep 02, 2026 · Ground run").copy(
        type = AttachmentType.ATTACHMENT_TYPE_DATA_LOG,
        mime_type = "",
        size_bytes = 0L,
        sha256 = "",
        data_log_id = DataLogId("dl-1"),
      )
    val gone = known.copy(
      id = "ref-2",
      name = "Deleted log",
      data_log_id = DataLogId("dl-9")
    )
    val bundle = thingBundle(
      logs = listOf(
        MaintenanceLog(
          id = "log-1",
          work_description = "Ground run",
          component_type = ComponentType.COMPONENT_AIRFRAME,
          attachments = listOf(known, gone),
        )
      ),
      dataLogDurationsById = mapOf("dl-1" to 255),
    )

    val entries = LogbookExportArchiveBuilder(
      templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      appVersion = "SquawkIt 1.0 (1)",
    ).buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(bundle.thing.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
      ),
      bundles = listOf(bundle),
      attachmentManifests = mapOf(
        bundle.thing.id to AttachmentExportManifest(
          emptyMap(),
          emptyList()
        )
      ),
      generatedAt = LocalDateTime(2026, 9, 14, 12, 0),
      timeZone = TimeZone.UTC,
    )
      .associateBy { entry -> entry.path }

    val csv =
      entries["$thingFolder/csv/01_Airframe.csv"]?.bytes?.decodeToString()
    assertThat(csv).contains("Sep 02, 2026 · Ground run (data log, 4m 15s)\nDeleted log (data log)")
    assertThat(entries.keys.filter { it.contains("/attachments/") }).isEmpty()
  }

  @Test
  fun buildEntries_matchesBladeSerialLogsAddsPropSquawksAndOmitsUndeclaredBladeFields() =
    runTest {
      val squawk = Squawk(
        id = "sq-prop-1",
        title = "Prop spinner crack",
        addressed_by_log_id = "log-blade",
      )
      val plane = Thing(
        id = "thing-1",
        spec = listOf(
          Spec(key = "make", value_ = "Cessna"),
          Spec(key = "model", value_ = "172"),
          Spec(key = "serial", value_ = "172001"),
          Spec(key = "tail_number", value_ = "N12345"),
        ),
        components = listOf(
          Component(
            slot_key = "engine",
            make = "Lycoming",
            model = "IO-360",
            serial = "ENG-1",
            children = listOf(
              Component(
                slot_key = "propeller",
                make = "McCauley",
                model = "2A34C",
                serial = "HUB-1",
                children = listOf(
                  Component(slot_key = "blade", serial = "BLD-1"),
                  Component(slot_key = "blade", serial = "BLD-2"),
                ),
              ),
            ),
          ),
        ),
      )
      val logs = listOf(
        MaintenanceLog(
          id = "log-blade",
          timestamp = WireInstant.ofEpochSecond(1_750_000_000L),
          component_type = ComponentType.COMPONENT_PROPELLER,
          component_serial = "BLD-1",
          readings = listOf(
            MeterReading(meter_key = MeterKeys.PROP_HOURS, value_ = 410.0),
            MeterReading(meter_key = MeterKeys.AIRFRAME_HOURS, value_ = 1410.0),
            MeterReading(meter_key = MeterKeys.ENGINE_HOURS, value_ = 510.0),
          ),
          work_description = "Repaired blade BLD-1 and replaced spinner",
          squawk_ids = listOf(squawk.id),
        ),
        MaintenanceLog(
          id = "log-prop-blank",
          timestamp = WireInstant.ofEpochSecond(1_751_000_000L),
          component_type = ComponentType.COMPONENT_PROPELLER,
          component_serial = "",
          readings = listOf(
            MeterReading(meter_key = MeterKeys.PROP_HOURS, value_ = 420.0),
          ),
          work_description = "Dynamic prop balance",
        ),
        MaintenanceLog(
          id = "log-eng-blank",
          timestamp = WireInstant.ofEpochSecond(1_752_000_000L),
          component_type = ComponentType.COMPONENT_ENGINE,
          component_serial = "",
          readings = listOf(
            MeterReading(meter_key = MeterKeys.ENGINE_HOURS, value_ = 520.0),
          ),
          work_description = "Single-engine unattributed oil top-up",
        ),
      )
      val bundle = thingBundle(
        logs = logs,
        squawks = listOf(squawk),
        thing = plane,
      )

      val entries = LogbookExportArchiveBuilder(
        templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      ).buildEntries(
        request = ExportRequest(
          thingIds = listOf(ThingId(bundle.thing.id)),
          dateRange = ExportDateRange.AllTime,
          includeOpenSquawks = true,
        ),
        bundles = listOf(bundle),
        attachmentManifests = emptyMap(),
        generatedAt = LocalDateTime(2026, 5, 20, 9, 30),
        timeZone = TimeZone.UTC,
      )
        .associateBy { it.path }

      val engineCsv =
        requireNotNull(entries["$thingFolder/csv/02_Engine.csv"]?.bytes?.decodeToString())
      val propellerCsv =
        requireNotNull(entries["$thingFolder/csv/03_Propeller.csv"]?.bytes?.decodeToString())
      val workbookEntries = readZipEntries(
        requireNotNull(entries["$thingFolder/SquawkIt_Logs_N12345_20260520.xlsx"]?.bytes)
      )

      assertThat(entries.keys).doesNotContain("$thingFolder/csv/04_Other_Logs.csv")
      assertThat(engineCsv).contains("Single-engine unattributed oil top-up")
      assertThat(propellerCsv).contains("Blade 1 Serial,BLD-1")
      assertThat(propellerCsv).contains("Blade 2 Serial,BLD-2")
      assertThat(propellerCsv).doesNotContain("Blade 1 Make")
      assertThat(propellerCsv).doesNotContain("Blade 1 Model")
      assertThat(propellerCsv).contains(
        "Date,Prop Time,Airframe Time,Engine Time,Work Description,Inspections,Reference Numbers,Squawks Addressed,Technician,Cert Type,Cert #,Attachments"
      )
      assertThat(propellerCsv).contains("Repaired blade BLD-1 and replaced spinner")
      assertThat(propellerCsv).contains("Prop spinner crack")
      assertThat(propellerCsv).contains("510.0")
      assertThat(propellerCsv).contains("Dynamic prop balance")
      assertThat(workbookEntries.values.joinToString("\n")).contains("Repaired blade BLD-1 and replaced spinner")
    }

  @Test
  fun buildEntries_routesTwinEngineLogsWithoutDropsOrDuplicates() = runTest {
    val twin = Thing(
      id = "twin-1",
      spec = listOf(
        Spec(key = "make", value_ = "Beechcraft"),
        Spec(key = "model", value_ = "Baron 58"),
        Spec(key = "serial", value_ = "TH-1"),
        Spec(key = "tail_number", value_ = "N58BE"),
      ),
      components = listOf(
        Component(
          slot_key = "engine",
          make = "Continental",
          model = "IO-550",
          serial = "ENG-L",
          children = listOf(
            Component(
              slot_key = "propeller",
              make = "Hartzell",
              serial = "HUB-L",
              children = listOf(
                Component(
                  slot_key = "blade",
                  serial = "BLD-L1"
                )
              ),
            )
          ),
        ),
        Component(
          slot_key = "engine",
          make = "Continental",
          model = "IO-550",
          serial = "ENG-R",
          children = listOf(
            Component(
              slot_key = "propeller",
              make = "Hartzell",
              serial = "HUB-R",
              children = listOf(
                Component(
                  slot_key = "blade",
                  serial = "BLD-R1"
                )
              ),
            )
          ),
        ),
      ),
    )
    val logs = listOf(
      MaintenanceLog(
        id = "af-1",
        component_type = ComponentType.COMPONENT_AIRFRAME,
        work_description = "LOG_AF",
      ),
      MaintenanceLog(
        id = "eng-1",
        component_type = ComponentType.COMPONENT_ENGINE,
        component_serial = "ENG-L",
        work_description = "LOG_ENG_L",
      ),
      MaintenanceLog(
        id = "eng-2",
        component_type = ComponentType.COMPONENT_ENGINE,
        component_serial = "ENG-R",
        work_description = "LOG_ENG_R",
      ),
      MaintenanceLog(
        id = "eng-blank",
        component_type = ComponentType.COMPONENT_ENGINE,
        component_serial = "",
        work_description = "LOG_ENG_BLANK",
      ),
      MaintenanceLog(
        id = "eng-old",
        component_type = ComponentType.COMPONENT_ENGINE,
        component_serial = "ENG-OLD",
        work_description = "LOG_ENG_OLD",
      ),
      MaintenanceLog(
        id = "prop-hub",
        component_type = ComponentType.COMPONENT_PROPELLER,
        component_serial = "HUB-L",
        work_description = "LOG_PROP_HUB_L",
      ),
      MaintenanceLog(
        id = "prop-blade",
        component_type = ComponentType.COMPONENT_PROPELLER,
        component_serial = "BLD-L1",
        work_description = "LOG_PROP_BLADE_L1",
      ),
      MaintenanceLog(
        id = "prop-blank",
        component_type = ComponentType.COMPONENT_PROPELLER,
        component_serial = "",
        work_description = "LOG_PROP_BLANK",
      ),
      MaintenanceLog(
        id = "unknown-1",
        component_type = ComponentType.COMPONENT_UNKNOWN,
        work_description = "LOG_UNKNOWN",
      ),
    )
    val bundle = thingBundle(logs = logs, thing = twin)
    val twinFolder = "N58BE_Beechcraft_Baron_58"

    val entries = LogbookExportArchiveBuilder(
      templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
    ).buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(bundle.thing.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
      ),
      bundles = listOf(bundle),
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 20, 9, 30),
      timeZone = TimeZone.UTC,
    )
      .associateBy { it.path }

    val afCsv =
      requireNotNull(entries["$twinFolder/csv/01_Airframe.csv"]?.bytes?.decodeToString())
    val e1Csv =
      requireNotNull(entries["$twinFolder/csv/02_Engine_1.csv"]?.bytes?.decodeToString())
    val e2Csv =
      requireNotNull(entries["$twinFolder/csv/02_Engine_2.csv"]?.bytes?.decodeToString())
    val p1Csv =
      requireNotNull(entries["$twinFolder/csv/03_Propeller_1.csv"]?.bytes?.decodeToString())
    val p2Csv =
      requireNotNull(entries["$twinFolder/csv/03_Propeller_2.csv"]?.bytes?.decodeToString())
    val otherCsv =
      requireNotNull(entries["$twinFolder/csv/04_Other_Logs.csv"]?.bytes?.decodeToString())

    assertThat(afCsv).contains("LOG_AF")
    assertThat(e1Csv).contains("LOG_ENG_L")
    assertThat(e1Csv).doesNotContain("LOG_ENG_R")
    assertThat(e1Csv).doesNotContain("LOG_ENG_BLANK")
    assertThat(e2Csv).contains("LOG_ENG_R")
    assertThat(e2Csv).doesNotContain("LOG_ENG_L")
    assertThat(e2Csv).doesNotContain("LOG_ENG_BLANK")
    assertThat(p1Csv).contains("LOG_PROP_HUB_L")
    assertThat(p1Csv).contains("LOG_PROP_BLADE_L1")
    assertThat(p1Csv).doesNotContain("LOG_PROP_BLANK")
    assertThat(p2Csv).doesNotContain("LOG_PROP_BLANK")

    assertThat(otherCsv).contains("LOG_ENG_BLANK")
    assertThat(otherCsv).contains("LOG_ENG_OLD")
    assertThat(otherCsv).contains("LOG_PROP_BLANK")
    assertThat(otherCsv).contains("LOG_UNKNOWN")
    assertThat(otherCsv).contains("Component,Component Serial")
    assertThat(otherCsv).contains("ENG-OLD")

    // Verify every single log appears in exactly one CSV log table (no drops, no duplicates).
    val combinedLogTables = listOf(afCsv, e1Csv, e2Csv, p1Csv, p2Csv, otherCsv)
    val markers = listOf(
      "LOG_AF",
      "LOG_ENG_L",
      "LOG_ENG_R",
      "LOG_ENG_BLANK",
      "LOG_ENG_OLD",
      "LOG_PROP_HUB_L",
      "LOG_PROP_BLADE_L1",
      "LOG_PROP_BLANK",
      "LOG_UNKNOWN",
    )
    markers.forEach { marker ->
      val occurrences = combinedLogTables.sumOf { table ->
        table.lines().count { line -> line.contains(marker) }
      }
      assertThat(occurrences).isEqualTo(1)
    }

    val workbookEntries = readZipEntries(
      requireNotNull(entries["$twinFolder/SquawkIt_Logs_N58BE_20260520.xlsx"]?.bytes)
    )
    assertThat(workbookEntries["xl/workbook.xml"]).contains("<sheet name=\"04 Other Logs\"")
    val pdf =
      requireNotNull(entries["$twinFolder/N58BE_Beechcraft_Baron_58.pdf"]?.bytes?.decodeToString())
    assertThat(pdf).contains("(04 Other Logs)")
  }

  @Test
  fun buildEntries_emitsCrossMeterColumnsConditionallyWhenRecorded() = runTest {
    val withCrossMeters = thingBundle(
      logs = listOf(
        MaintenanceLog(
          id = "af-cross",
          component_type = ComponentType.COMPONENT_AIRFRAME,
          readings = listOf(
            MeterReading(meter_key = MeterKeys.AIRFRAME_HOURS, value_ = 1000.0),
            MeterReading(meter_key = MeterKeys.PROP_HOURS, value_ = 250.5),
          ),
          work_description = "Airframe with prop time",
        ),
        MaintenanceLog(
          id = "eng-cross",
          component_type = ComponentType.COMPONENT_ENGINE,
          readings = listOf(
            MeterReading(meter_key = MeterKeys.ENGINE_HOURS, value_ = 500.0),
            MeterReading(meter_key = MeterKeys.PROP_HOURS, value_ = 250.5),
          ),
          work_description = "Engine with prop time",
        ),
      ),
    )

    val entriesWith = LogbookExportArchiveBuilder(
      templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
    ).buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(withCrossMeters.thing.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
        formats = setOf(ExportFormat.CSV),
      ),
      bundles = listOf(withCrossMeters),
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 20, 9, 30),
      timeZone = TimeZone.UTC,
    ).associateBy { it.path }

    val afHeaderWith =
      requireNotNull(entriesWith["$thingFolder/csv/01_Airframe.csv"]?.bytes?.decodeToString())
        .lineSequence().first()
    val engHeaderWith =
      requireNotNull(entriesWith["$thingFolder/csv/02_Engine_Unknown.csv"]?.bytes?.decodeToString())
        .lines().first { it.startsWith("Date,") }
    val propHeaderWithout =
      requireNotNull(entriesWith["$thingFolder/csv/03_Propeller_Unknown.csv"]?.bytes?.decodeToString())
        .lines().first { it.startsWith("Date,") }

    assertThat(afHeaderWith).contains("Date,Airframe Time,Engine Time,Prop Time,Work Description")
    assertThat(engHeaderWith).contains("Date,Engine Time,Airframe Time,Prop Time,Work Description")
    assertThat(propHeaderWithout).doesNotContain("Engine Time")

    val withoutCrossMeters = thingBundle(
      logs = listOf(
        MaintenanceLog(
          id = "af-plain",
          component_type = ComponentType.COMPONENT_AIRFRAME,
          readings = listOf(
            MeterReading(
              meter_key = MeterKeys.AIRFRAME_HOURS,
              value_ = 1000.0
            )
          ),
          work_description = "Plain airframe",
        ),
      ),
    )
    val entriesWithout = LogbookExportArchiveBuilder(
      templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
    ).buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(withoutCrossMeters.thing.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
        formats = setOf(ExportFormat.CSV),
      ),
      bundles = listOf(withoutCrossMeters),
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 20, 9, 30),
      timeZone = TimeZone.UTC,
    ).associateBy { it.path }

    val afHeaderWithout =
      requireNotNull(entriesWithout["$thingFolder/csv/01_Airframe.csv"]?.bytes?.decodeToString())
        .lineSequence().first()
    assertThat(afHeaderWithout).doesNotContain("Prop Time")
  }

  @Test
  fun buildEntries_usesManualReadingsAndFallbackAcrossLogsAndShowsPdfSummary() =
    runTest {
      val logWithPropAndUndeclared = MaintenanceLog(
        id = "log-1",
        component_type = ComponentType.COMPONENT_AIRFRAME,
        timestamp = WireInstant.parse("2026-05-10T00:00:00Z"),
        readings_saved_at = WireInstant.parse("2026-05-10T10:00:00Z"),
        readings = listOf(
          MeterReading(meter_key = MeterKeys.AIRFRAME_HOURS, value_ = 1200.0),
          MeterReading(meter_key = MeterKeys.ENGINE_HOURS, value_ = 600.0),
          MeterReading(meter_key = MeterKeys.PROP_HOURS, value_ = 300.0),
          MeterReading(meter_key = "tach_hours", value_ = 1180.5),
        ),
        work_description = "50-hr inspection",
      )
      // Latest log omits prop_hours and records a lower same-day engine time with later saved timestamp.
      val latestLogOmitsProp = MaintenanceLog(
        id = "log-2",
        component_type = ComponentType.COMPONENT_AIRFRAME,
        timestamp = WireInstant.parse("2026-05-10T00:00:00Z"),
        readings_saved_at = WireInstant.parse("2026-05-10T16:00:00Z"),
        readings = listOf(
          MeterReading(meter_key = MeterKeys.AIRFRAME_HOURS, value_ = 1205.5),
          MeterReading(meter_key = MeterKeys.ENGINE_HOURS, value_ = 598.0),
        ),
        work_description = "Pitot static check",
      )
      val manualAirframe = ManualMeterReading(
        reading = MeterReading(
          meter_key = MeterKeys.AIRFRAME_HOURS,
          value_ = 1218.0
        ),
        set_at = WireInstant.parse("2026-05-18T12:00:00Z"),
      )
      val openSq = Squawk(id = "sq-open", title = "Nav light")
      val closedSq =
        Squawk(id = "sq-closed", title = "Brake", addressed_by_log_id = "log-1")

      val bundle = thingBundle(
        logs = listOf(logWithPropAndUndeclared, latestLogOmitsProp),
        squawks = listOf(openSq, closedSq),
      ).copy(
        manualReadings = listOf(manualAirframe),
      )

      val entries = LogbookExportArchiveBuilder(
        templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      ).buildEntries(
        request = ExportRequest(
          thingIds = listOf(ThingId(bundle.thing.id)),
          dateRange = ExportDateRange.AllTime,
          includeOpenSquawks = true,
        ),
        bundles = listOf(bundle),
        attachmentManifests = emptyMap(),
        generatedAt = LocalDateTime(2026, 5, 20, 9, 30),
        timeZone = TimeZone.UTC,
      ).associateBy { it.path }

      val infoCsv =
        requireNotNull(entries["$thingFolder/csv/00_Thing_Info.csv"]?.bytes?.decodeToString())
      val airframeCsv =
        requireNotNull(entries["$thingFolder/csv/01_Airframe.csv"]?.bytes?.decodeToString())
      val pdfText =
        requireNotNull(entries["$thingFolder/N12345_Cessna_172.pdf"]?.bytes?.decodeToString())

      assertThat(infoCsv).contains("Current Airframe Time,\"1218.0 (manual, 2026-05-18)\"")
      assertThat(infoCsv).contains("Current Engine Time,598.0")
      assertThat(infoCsv).contains("Current Propeller Time,300.0")
      assertThat(infoCsv).contains("Current Tach Hours,1180.5 hrs")

      assertThat(airframeCsv).contains("Tach Hours (hrs)")
      assertThat(airframeCsv).contains("1180.5 hrs")

      assertThat(pdfText).contains("(Summary)")
      assertThat(pdfText).contains("(Current Airframe Time)")
      assertThat(pdfText).contains("(1218.0 \\(manual, 2026-05-18\\))")
      assertThat(pdfText).contains("(Current Engine Time)")
      assertThat(pdfText).contains("(598.0)")
      assertThat(pdfText).contains("(Current Propeller Time)")
      assertThat(pdfText).contains("(300.0)")
      assertThat(pdfText).contains("(Current Tach Hours)")
      assertThat(pdfText).contains("(1180.5 hrs)")
      assertThat(pdfText).contains("(Total Log Entries)")
      assertThat(pdfText).contains("(Total Squawks)")
      assertThat(pdfText).contains("(Open Squawks)")
    }

  @Test
  fun buildEntries_twinEngineExplicitComponentIdsExportsPerComponentInfoPdfSummaryAndTables() =
    runTest {
      val twin = Thing(
        id = "twin-meters-1",
        spec = listOf(
          Spec(key = "make", value_ = "Beechcraft"),
          Spec(key = "model", value_ = "Baron 58"),
          Spec(key = "serial", value_ = "TH-99"),
          Spec(key = "tail_number", value_ = "N58MM"),
        ),
        components = listOf(
          Component(
            id = "eng-1",
            slot_key = "engine",
            make = "Continental",
            model = "IO-550",
            serial = "ENG-L",
            children = listOf(
              Component(
                id = "prop-1",
                slot_key = "propeller",
                make = "Hartzell",
                serial = "HUB-L",
              )
            ),
          ),
          Component(
            id = "eng-2",
            slot_key = "engine",
            make = "Continental",
            model = "IO-550",
            serial = "ENG-R",
            children = listOf(
              Component(
                id = "prop-2",
                slot_key = "propeller",
                make = "Hartzell",
                serial = "HUB-R",
              )
            ),
          ),
        ),
      )
      val logs = listOf(
        MaintenanceLog(
          id = "af-1",
          component_type = ComponentType.COMPONENT_AIRFRAME,
          timestamp = WireInstant.parse("2026-05-01T00:00:00Z"),
          readings_saved_at = WireInstant.parse("2026-05-01T10:00:00Z"),
          readings = listOf(
            MeterReading(meter_key = MeterKeys.AIRFRAME_HOURS, value_ = 1500.0),
            MeterReading(
              meter_key = MeterKeys.ENGINE_HOURS,
              component_id = "eng-1",
              value_ = 700.0
            ),
            MeterReading(
              meter_key = MeterKeys.ENGINE_HOURS,
              component_id = "eng-2",
              value_ = 650.0
            ),
            MeterReading(
              meter_key = MeterKeys.PROP_HOURS,
              component_id = "prop-1",
              value_ = 300.0
            ),
            MeterReading(
              meter_key = MeterKeys.PROP_HOURS,
              component_id = "prop-2",
              value_ = 280.0
            ),
          ),
          work_description = "Annual twin inspection",
        ),
        MaintenanceLog(
          id = "eng1-log",
          component_type = ComponentType.COMPONENT_ENGINE,
          component_serial = "ENG-L",
          timestamp = WireInstant.parse("2026-05-10T00:00:00Z"),
          readings_saved_at = WireInstant.parse("2026-05-10T10:00:00Z"),
          readings = listOf(
            MeterReading(
              meter_key = MeterKeys.ENGINE_HOURS,
              component_id = "eng-1",
              value_ = 710.0
            ),
            MeterReading(
              meter_key = MeterKeys.PROP_HOURS,
              component_id = "prop-1",
              value_ = 310.0
            ),
          ),
          work_description = "Left engine oil change",
        ),
        // Blank component_serial, routed to Engine 2 via MeterReading.component_id.
        MaintenanceLog(
          id = "eng2-log",
          component_type = ComponentType.COMPONENT_ENGINE,
          component_serial = "",
          timestamp = WireInstant.parse("2026-05-12T00:00:00Z"),
          readings_saved_at = WireInstant.parse("2026-05-12T10:00:00Z"),
          readings = listOf(
            MeterReading(
              meter_key = MeterKeys.ENGINE_HOURS,
              component_id = "eng-2",
              value_ = 660.0
            ),
          ),
          work_description = "Right engine borescope",
        ),
      )
      val manualEngine2 = ManualMeterReading(
        reading = MeterReading(
          meter_key = MeterKeys.ENGINE_HOURS,
          component_id = "eng-2",
          value_ = 675.0,
        ),
        set_at = WireInstant.parse("2026-05-19T10:00:00Z"),
      )
      val bundle = thingBundle(logs = logs, thing = twin)
        .copy(manualReadings = listOf(manualEngine2))
      val twinFolder = "N58MM_Beechcraft_Baron_58"

      val entries = LogbookExportArchiveBuilder(
        templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      ).buildEntries(
        request = ExportRequest(
          thingIds = listOf(ThingId(bundle.thing.id)),
          dateRange = ExportDateRange.AllTime,
          includeOpenSquawks = true,
        ),
        bundles = listOf(bundle),
        attachmentManifests = emptyMap(),
        generatedAt = LocalDateTime(2026, 5, 20, 9, 30),
        timeZone = TimeZone.UTC,
      ).associateBy { it.path }

      val infoCsv =
        requireNotNull(entries["$twinFolder/csv/00_Thing_Info.csv"]?.bytes?.decodeToString())
      val airframeCsv =
        requireNotNull(entries["$twinFolder/csv/01_Airframe.csv"]?.bytes?.decodeToString())
      val eng1Csv =
        requireNotNull(entries["$twinFolder/csv/02_Engine_1.csv"]?.bytes?.decodeToString())
      val eng2Csv =
        requireNotNull(entries["$twinFolder/csv/02_Engine_2.csv"]?.bytes?.decodeToString())
      val pdfText =
        requireNotNull(entries["$twinFolder/N58MM_Beechcraft_Baron_58.pdf"]?.bytes?.decodeToString())

      assertThat(infoCsv).contains("Current Airframe Time,1500.0")
      assertThat(infoCsv).contains("Current Engine 1 Time,710.0")
      assertThat(infoCsv).contains("Current Engine 2 Time,\"675.0 (manual, 2026-05-19)\"")
      assertThat(infoCsv).contains("Current Propeller 1 Time,310.0")
      assertThat(infoCsv).contains("Current Propeller 2 Time,280.0")

      assertThat(airframeCsv).contains(
        "Date,Airframe Time,Engine 1 Time,Engine 2 Time,Prop 1 Time,Prop 2 Time,Work Description"
      )
      assertThat(airframeCsv).contains("2026-05-01,1500.0,700.0,650.0,300.0,280.0,Annual twin inspection")

      assertThat(eng1Csv).contains("Left engine oil change")
      assertThat(eng1Csv).contains("710.0")
      assertThat(eng1Csv).contains("310.0")
      assertThat(eng1Csv).doesNotContain("Right engine borescope")

      assertThat(eng2Csv).contains("Right engine borescope")
      assertThat(eng2Csv).contains("660.0")
      assertThat(entries.keys).doesNotContain("$twinFolder/csv/04_Other_Logs.csv")

      assertThat(pdfText).contains("(Current Engine 1 Time)")
      assertThat(pdfText).contains("(710.0)")
      assertThat(pdfText).contains("(Current Engine 2 Time)")
      assertThat(pdfText).contains("(675.0 \\(manual, 2026-05-19\\))")
      assertThat(pdfText).contains("(Current Propeller 1 Time)")
      assertThat(pdfText).contains("(310.0)")
      assertThat(pdfText).contains("(Current Propeller 2 Time)")
      assertThat(pdfText).contains("(280.0)")
      assertThat(pdfText).contains("(Eng 1 Time)")
      assertThat(pdfText).contains("(Eng 2 Time)")
      assertThat(pdfText).contains("(Prop 1 Time)")
      assertThat(pdfText).contains("(Prop 2 Time)")
    }

  @Test
  fun buildEntries_twinEngineSerialAttributedLogsSeparateCurrentMetersWithoutComponentIds() =
    runTest {
      val twin = Thing(
        id = "twin-serial-1",
        spec = listOf(
          Spec(key = "make", value_ = "Piper"),
          Spec(key = "model", value_ = "Seneca"),
          Spec(key = "serial", value_ = "PA34-1"),
          Spec(key = "tail_number", value_ = "N34PA"),
        ),
        components = listOf(
          Component(
            slot_key = "engine",
            serial = "ENG-L",
            children = listOf(
              Component(
                slot_key = "propeller",
                serial = "HUB-L",
                children = listOf(
                  Component(
                    slot_key = "blade",
                    serial = "BLD-L1"
                  )
                ),
              )
            ),
          ),
          Component(
            slot_key = "engine",
            serial = "ENG-R",
            children = listOf(
              Component(
                slot_key = "propeller",
                serial = "HUB-R",
                children = listOf(
                  Component(
                    slot_key = "blade",
                    serial = "BLD-R1"
                  )
                ),
              )
            ),
          ),
        ),
      )
      val logs = listOf(
        MaintenanceLog(
          id = "e-left",
          component_type = ComponentType.COMPONENT_ENGINE,
          component_serial = "ENG-L",
          timestamp = WireInstant.parse("2026-05-05T00:00:00Z"),
          readings = listOf(
            MeterReading(meter_key = MeterKeys.ENGINE_HOURS, value_ = 410.0),
            MeterReading(meter_key = MeterKeys.PROP_HOURS, value_ = 210.0),
          ),
          work_description = "Left engine check",
        ),
        MaintenanceLog(
          id = "e-right",
          component_type = ComponentType.COMPONENT_ENGINE,
          component_serial = "ENG-R",
          timestamp = WireInstant.parse("2026-05-06T00:00:00Z"),
          readings = listOf(
            MeterReading(meter_key = MeterKeys.ENGINE_HOURS, value_ = 425.0),
          ),
          work_description = "Right engine check",
        ),
        MaintenanceLog(
          id = "p-right",
          component_type = ComponentType.COMPONENT_PROPELLER,
          component_serial = "BLD-R1",
          timestamp = WireInstant.parse("2026-05-07T00:00:00Z"),
          readings = listOf(
            MeterReading(meter_key = MeterKeys.PROP_HOURS, value_ = 230.0),
          ),
          work_description = "Right blade dressing",
        ),
      )
      val bundle = thingBundle(logs = logs, thing = twin)
      val twinFolder = "N34PA_Piper_Seneca"

      val entries = LogbookExportArchiveBuilder(
        templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      ).buildEntries(
        request = ExportRequest(
          thingIds = listOf(ThingId(bundle.thing.id)),
          dateRange = ExportDateRange.AllTime,
          includeOpenSquawks = true,
          formats = setOf(ExportFormat.CSV),
        ),
        bundles = listOf(bundle),
        attachmentManifests = emptyMap(),
        generatedAt = LocalDateTime(2026, 5, 20, 9, 30),
        timeZone = TimeZone.UTC,
      ).associateBy { it.path }

      val infoCsv =
        requireNotNull(entries["$twinFolder/csv/00_Thing_Info.csv"]?.bytes?.decodeToString())
      val airframeCsv =
        requireNotNull(entries["$twinFolder/csv/01_Airframe.csv"]?.bytes?.decodeToString())
      val p1Csv =
        requireNotNull(entries["$twinFolder/csv/03_Propeller_1.csv"]?.bytes?.decodeToString())
      val p2Csv =
        requireNotNull(entries["$twinFolder/csv/03_Propeller_2.csv"]?.bytes?.decodeToString())

      assertThat(infoCsv).contains("Current Engine 1 Time,410.0")
      assertThat(infoCsv).contains("Current Engine 2 Time,425.0")
      assertThat(infoCsv).contains("Current Propeller 1 Time,210.0")
      assertThat(infoCsv).contains("Current Propeller 2 Time,230.0")
      assertThat(airframeCsv).contains("Date,Airframe Time,Engine 1 Time,Engine 2 Time,Work Description")
      assertThat(p1Csv).doesNotContain("Right blade dressing")
      assertThat(p2Csv).contains("Right blade dressing")
      assertThat(p2Csv).contains("230.0")
    }

  @Test
  fun buildEntries_twinEngineUnattributedReadingsPreserveCleanSingleColumnOutput() =
    runTest {
      val twin = Thing(
        id = "twin-unattributed",
        spec = listOf(
          Spec(key = "make", value_ = "Cessna"),
          Spec(key = "model", value_ = "310"),
          Spec(key = "serial", value_ = "310-1"),
          Spec(key = "tail_number", value_ = "N310CC"),
        ),
        components = listOf(
          Component(
            id = "eng-1",
            slot_key = "engine",
            serial = "ENG-L",
            children = listOf(
              Component(
                id = "prop-1",
                slot_key = "propeller",
                serial = "HUB-L"
              )
            ),
          ),
          Component(
            id = "eng-2",
            slot_key = "engine",
            serial = "ENG-R",
            children = listOf(
              Component(
                id = "prop-2",
                slot_key = "propeller",
                serial = "HUB-R"
              )
            ),
          ),
        ),
      )
      val logs = listOf(
        MaintenanceLog(
          id = "af-unattr",
          component_type = ComponentType.COMPONENT_AIRFRAME,
          timestamp = WireInstant.parse("2026-05-05T00:00:00Z"),
          readings = listOf(
            MeterReading(meter_key = MeterKeys.AIRFRAME_HOURS, value_ = 1200.0),
            MeterReading(meter_key = MeterKeys.ENGINE_HOURS, value_ = 500.0),
            MeterReading(meter_key = MeterKeys.PROP_HOURS, value_ = 250.0),
          ),
          work_description = "Annual inspection",
        ),
      )
      val bundle = thingBundle(logs = logs, thing = twin)
      val twinFolder = "N310CC_Cessna_310"

      val entries = LogbookExportArchiveBuilder(
        templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      ).buildEntries(
        request = ExportRequest(
          thingIds = listOf(ThingId(bundle.thing.id)),
          dateRange = ExportDateRange.AllTime,
          includeOpenSquawks = true,
          formats = setOf(ExportFormat.CSV),
        ),
        bundles = listOf(bundle),
        attachmentManifests = emptyMap(),
        generatedAt = LocalDateTime(2026, 5, 20, 9, 30),
        timeZone = TimeZone.UTC,
      ).associateBy { it.path }

      val infoCsv =
        requireNotNull(entries["$twinFolder/csv/00_Thing_Info.csv"]?.bytes?.decodeToString())
      val airframeCsv =
        requireNotNull(entries["$twinFolder/csv/01_Airframe.csv"]?.bytes?.decodeToString())

      assertThat(infoCsv).contains("Current Engine Time,500.0")
      assertThat(infoCsv).contains("Current Propeller Time,250.0")
      assertThat(infoCsv).doesNotContain("Current Engine 1 Time")
      assertThat(infoCsv).doesNotContain("Current Propeller 1 Time")
      assertThat(airframeCsv).contains("Date,Airframe Time,Engine Time,Prop Time,Work Description")
      assertThat(airframeCsv).doesNotContain("Engine 1 Time")
      assertThat(airframeCsv).doesNotContain("Prop 1 Time")
    }

  @Test
  fun buildEntries_airplaneExportsTemplateMetadataAndDistinctThingName() = runTest {
    val namedPlane = airplane("plane-named", "Cessna", "172", "172001", "N12345")
      .copy(
        name = "Skyhawk Charlie",
        spec = listOf(
          Spec(key = "make", value_ = "Cessna"),
          Spec(key = "model", value_ = "172"),
          Spec(key = "serial", value_ = "172001"),
          Spec(key = "tail_number", value_ = "N12345"),
          Spec(key = "custom_1", label = " ", value_ = "IFR Certified"),
        ),
      )
    val namedBundle = thingBundle(logs = emptyList(), thing = namedPlane)
    val namedEntries = LogbookExportArchiveBuilder(
      templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      appVersion = "SquawkIt 1.0 (1)",
    ).buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(namedBundle.thing.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
      ),
      bundles = listOf(namedBundle),
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 20, 9, 30),
      timeZone = TimeZone.UTC,
    ).associateBy { it.path }

    val namedFolder = "Skyhawk_Charlie_Cessna_172"
    val namedInfoCsv =
      requireNotNull(namedEntries["$namedFolder/csv/00_Thing_Info.csv"]?.bytes?.decodeToString())
    val namedWorkbook = readZipEntries(
      requireNotNull(namedEntries["$namedFolder/SquawkIt_Logs_Skyhawk_Charlie_20260520.xlsx"]?.bytes)
    ).values.joinToString("\n")
    val namedPdfText =
      requireNotNull(namedEntries["$namedFolder/$namedFolder.pdf"]?.bytes?.decodeToString())

    assertThat(namedInfoCsv).contains("Name,Skyhawk Charlie")
    assertThat(namedInfoCsv).contains("Tail Number,N12345")
    assertThat(namedInfoCsv).contains("Detail 1,IFR Certified")
    assertThat(namedInfoCsv).contains("Category,Airplane")
    assertThat(namedInfoCsv).contains("Template Version,airplane v${AirplaneTemplate.TEMPLATE.version}")
    assertThat(namedWorkbook).contains("Skyhawk Charlie")
    assertThat(namedWorkbook).contains("airplane v${AirplaneTemplate.TEMPLATE.version}")
    assertThat(namedPdfText).contains("(Skyhawk Charlie)")
    assertThat(namedPdfText).contains("(Cessna 172 \\267 SquawkIt logbook export PDF)")
    assertThat(namedPdfText).contains("(Category)")
    assertThat(namedPdfText).contains("(Airplane)")
    assertThat(namedPdfText).contains("(Template Version)")
    assertThat(namedPdfText).contains("(airplane v${AirplaneTemplate.TEMPLATE.version})")
    assertThat(namedPdfText).contains("(Detail 1)")
    assertThat(namedPdfText).contains("(IFR Certified)")

    // When Thing.name is blank or matches tail_number, omit the Name row while keeping metadata.
    val matchingNameLegacyPlane = airplane("plane-legacy", "Cessna", "172", "172002", "N12345")
      .copy(name = " n12345 ")
    val legacyBundle = ThingBundle(
      thing = matchingNameLegacyPlane,
      logs = emptyList(),
      tasks = emptyList(),
      dueByTaskId = emptyMap(),
      lastCompliedByTaskId = emptyMap(),
      squawks = emptyList(),
      tasksById = emptyMap(),
      squawksById = emptyMap(),
      techniciansById = emptyMap(),
    )
    val legacyEntries = LogbookExportArchiveBuilder(
      templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      appVersion = "SquawkIt 1.0 (1)",
    ).buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(legacyBundle.thing.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
      ),
      bundles = listOf(legacyBundle),
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 20, 9, 30),
      timeZone = TimeZone.UTC,
    ).associateBy { it.path }

    val legacyInfoCsv =
      legacyEntries.entries.first { it.key.endsWith("00_Thing_Info.csv") }.value.bytes.decodeToString()
    val legacyPdfText =
      legacyEntries.entries.first { it.key.endsWith(".pdf") }.value.bytes.decodeToString()
    assertThat(legacyInfoCsv).doesNotContain("Name,")
    assertThat(legacyInfoCsv).contains("Category,Airplane")
    assertThat(legacyInfoCsv).contains("Template Version,airplane v${AirplaneTemplate.TEMPLATE.version}")
    assertThat(legacyPdfText).contains("(Airplane)")
    val aircraftCardSection = legacyPdfText.substringAfter("(Aircraft)").substringBefore("(Summary)")
    assertThat(aircraftCardSection).doesNotContain("(Name)")
  }

  @Test
  fun buildEntries_exportsFileLinkDataLogAndOpenPageAttachmentsAcrossLogsTasksAndSquawks() =
    runTest {
      val pohFile = attachment(id = "poh111", name = "POH.pdf").copy(open_page = 12)
      val plainPhoto = attachment(id = "pho222", name = "strut.jpg").copy(open_page = 0)
      val missingManual = attachment(id = "mis333", name = "Manual.pdf").copy(open_page = 40)
      val adLink = Attachment(
        id = "lnk444",
        name = "FAA AD",
        type = AttachmentType.ATTACHMENT_TYPE_LINK,
        url = "https://drs.faa.gov/ad-2024",
        open_page = 5,
      )
      val plainLink = Attachment(
        id = "lnk555",
        name = "Bulletin",
        type = AttachmentType.ATTACHMENT_TYPE_LINK,
        url = "https://example.com/sb",
      )
      val runupDataLog = Attachment(
        id = "dlg666",
        name = "Runup",
        type = AttachmentType.ATTACHMENT_TYPE_DATA_LOG,
        data_log_id = DataLogId("dl-plane-1"),
      )
      val missingDurationDataLog = Attachment(
        id = "dlg777",
        name = "TestFlight",
        type = AttachmentType.ATTACHMENT_TYPE_DATA_LOG,
        data_log_id = DataLogId("dl-missing"),
      )

      val plane = airplane("plane-att", "Cessna", "172", "172001", "N12345")
      val task = MaintenanceTask(
        id = "task-att-1",
        title = "Wing Spar Inspection",
        attachments = listOf(pohFile.copy(open_page = 42), missingManual, adLink),
      )
      val squawk = Squawk(
        id = "sq-att-1",
        title = "Strut seepage",
        attachments = listOf(plainPhoto, plainLink, runupDataLog, missingDurationDataLog),
      )
      val bundle = thingBundle(
        logs = listOf(
          MaintenanceLog(
            id = "log-att-1",
            component_type = ComponentType.COMPONENT_AIRFRAME,
            work_description = "Reviewed POH and telemetry",
            attachments = listOf(pohFile, runupDataLog),
          )
        ),
        squawks = listOf(squawk),
        thing = plane,
        dataLogDurationsById = mapOf("dl-plane-1" to 4320),
      ).copy(
        tasks = listOf(task),
        tasksById = mapOf(task.id to task),
      )
      val manifest = AttachmentExportManifest(
        byAttachmentId = mapOf(
          pohFile.id to AttachmentExportPayload(
            attachmentId = pohFile.id,
            relativePath = "attachments/poh1_POH.pdf",
            bytes = "poh".encodeToByteArray(),
          ),
          plainPhoto.id to AttachmentExportPayload(
            attachmentId = plainPhoto.id,
            relativePath = "attachments/pho2_strut.jpg",
            bytes = "img".encodeToByteArray(),
          ),
        ),
        notes = listOf("Attachment mis333 could not be downloaded."),
      )

      val entries = LogbookExportArchiveBuilder(
        templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
        appVersion = "SquawkIt 1.0 (364)",
      ).buildEntries(
        request = ExportRequest(
          thingIds = listOf(ThingId(bundle.thing.id)),
          dateRange = ExportDateRange.AllTime,
          includeOpenSquawks = true,
        ),
        bundles = listOf(bundle),
        attachmentManifests = mapOf(bundle.thing.id to manifest),
        generatedAt = LocalDateTime(2026, 5, 20, 9, 30),
        timeZone = TimeZone.UTC,
      ).associateBy { it.path }

      val airframeCsv =
        requireNotNull(entries["$thingFolder/csv/01_Airframe.csv"]?.bytes?.decodeToString())
      val tasksCsv =
        requireNotNull(entries["$thingFolder/csv/10_Tasks.csv"]?.bytes?.decodeToString())
      val squawksCsv =
        requireNotNull(entries["$thingFolder/csv/11_Squawks.csv"]?.bytes?.decodeToString())
      val workbookText = readZipEntries(
        requireNotNull(entries["$thingFolder/SquawkIt_Logs_N12345_20260520.xlsx"]?.bytes)
      ).values.joinToString("\n")
      val pdfText =
        requireNotNull(entries["$thingFolder/N12345_Cessna_172.pdf"]?.bytes?.decodeToString())

      assertThat(airframeCsv).contains("POH.pdf (p. 12) -> attachments/poh1_POH.pdf")
      assertThat(airframeCsv).contains("Runup (data log, 1h 12m)")

      assertThat(tasksCsv.lineSequence().first()).endsWith(",Attachments")
      assertThat(tasksCsv).contains("POH.pdf (p. 42) -> attachments/poh1_POH.pdf")
      assertThat(tasksCsv).contains("Manual.pdf (p. 40) -> [attachment unavailable]")
      assertThat(tasksCsv).contains("FAA AD (p. 5) -> https://drs.faa.gov/ad-2024")

      assertThat(squawksCsv.lineSequence().first()).isEqualTo(
        "Created,Title,Description,Priority,Status,Action Date,Addressed By,Attachments"
      )
      assertThat(squawksCsv).contains("strut.jpg -> attachments/pho2_strut.jpg")
      assertThat(squawksCsv).doesNotContain("(p. 0)")
      assertThat(squawksCsv).contains("Bulletin -> https://example.com/sb")
      assertThat(squawksCsv).contains("Runup (data log, 1h 12m)")
      assertThat(squawksCsv).contains("TestFlight (data log)")

      assertThat(workbookText).contains("POH.pdf (p. 42) -&gt; attachments/poh1_POH.pdf")
      assertThat(workbookText).contains("Manual.pdf (p. 40) -&gt; [attachment unavailable]")
      assertThat(workbookText).contains("Bulletin -&gt; https://example.com/sb")

      assertThat(pdfText).contains("POH.pdf \\(p. 42\\)")
      assertThat(pdfText).contains("Manual.pdf \\(p. 40\\)")
      assertThat(pdfText).contains("FAA AD \\(p. 5\\)")
      assertThat(pdfText).contains("https://example.com/sb")
      assertThat(pdfText).doesNotContain("\\(p. 0\\)")
    }

  @Test
  fun buildEntries_exportsTaskStatusForceCompliedOverrideOriginAndScheduleDetails() = runTest {
    val forceDueTask = MaintenanceTask(
      id = "task-overdue",
      title = "Annual Inspection",
      rules = listOf(
        InspectionRule(
          time_rule = TimeRule(
            interval_months = 12,
            creation_date = WireInstant.parse("2024-05-01T00:00:00Z"),
            due_on_anniversary = false,
          )
        )
      ),
      force_due_date = WireInstant.parse("2026-04-01T00:00:00Z"),
      force_due_meter = MeterReading(meter_key = MeterKeys.AIRFRAME_HOURS, value_ = 2500.0),
      force_complied_status = ForceCompliedStatus(
        complied_date = WireInstant.parse("2025-05-15T00:00:00Z"),
        complied_meter = MeterReading(meter_key = MeterKeys.AIRFRAME_HOURS, value_ = 2350.0),
      ),
      origin = TaskOrigin(
        kind = TaskOriginKind.TASK_ORIGIN_KIND_AI_DOCUMENT,
        source_kind = TaskSourceKind.TASK_SOURCE_KIND_DOCUMENT,
        citation = "Cessna 172 MM",
        page_ref = "p. 2-14",
      ),
    )
    val oneTimeCompliedTask = MaintenanceTask(
      id = "task-onetime",
      title = "SB 2024-01 Wing Bolt",
      is_one_time = true,
      origin = TaskOrigin(
        kind = TaskOriginKind.TASK_ORIGIN_KIND_PRE_CURATED,
        source_kind = TaskSourceKind.TASK_SOURCE_KIND_MANUFACTURER_SCHEDULE,
        citation = "SB 2024-01",
      ),
    )
    val logSupersedesForceTask = MaintenanceTask(
      id = "task-log-wins",
      title = "Magneto 500hr",
      force_complied_status = ForceCompliedStatus(
        complied_date = WireInstant.parse("2025-01-01T00:00:00Z"),
        complied_meter = MeterReading(meter_key = MeterKeys.ENGINE_HOURS, value_ = 400.0),
      ),
      rules = listOf(
        InspectionRule(meter_rule = MeterRule(meter_key = MeterKeys.ENGINE_HOURS, interval = 500f))
      ),
      origin = TaskOrigin(
        kind = TaskOriginKind.TASK_ORIGIN_KIND_AI_LOG_BACKFILL,
        source_kind = TaskSourceKind.TASK_SOURCE_KIND_LOGS,
      ),
    )
    val onConditionTask = MaintenanceTask(
      id = "task-oncond",
      title = "Pitot Static Check",
      rules = listOf(InspectionRule(on_condition_rule = OnConditionRule(description = "As needed"))),
      origin = TaskOrigin(
        kind = TaskOriginKind.TASK_ORIGIN_KIND_USER,
        source_kind = TaskSourceKind.TASK_SOURCE_KIND_COMMON_PRACTICE,
      ),
    )
    val seasonalTask = MaintenanceTask(
      id = "task-seasonal",
      title = "Baffle Seal Inspection",
      rules = listOf(
        InspectionRule(seasonal_rule = SeasonalRule(months = listOf(4, 10), day_of_month = 15))
      ),
    )

    val newerLog = MaintenanceLog(
      id = "log-mag",
      timestamp = WireInstant.parse("2026-02-10T00:00:00Z"),
      inspection_ids = listOf(logSupersedesForceTask.id),
      readings = listOf(MeterReading(meter_key = MeterKeys.ENGINE_HOURS, value_ = 900.0)),
    )
    val plane = airplane("plane-t10", "Cessna", "172", "172001", "N12345")
    val tasks = listOf(
      forceDueTask,
      oneTimeCompliedTask,
      logSupersedesForceTask,
      onConditionTask,
      seasonalTask,
    )
    val bundle = thingBundle(
      logs = listOf(newerLog),
      thing = plane,
    ).copy(
      tasks = tasks,
      tasksById = tasks.associateBy { it.id },
      lastCompliedByTaskId = mapOf(logSupersedesForceTask.id to newerLog),
      dueByTaskId = mapOf(
        forceDueTask.id to DueMetadata(
          nextDueDate = LocalDate(2026, 4, 1),
          nextDueEngine = 2500f,
          nextDueMeterKey = MeterKeys.AIRFRAME_HOURS,
          status = DueStatus.OVERDUE,
        ),
        oneTimeCompliedTask.id to DueMetadata(
          status = DueStatus.COMPLIED,
          compliedDate = LocalDate(2026, 3, 10),
        ),
        logSupersedesForceTask.id to DueMetadata(
          nextDueEngine = 1400f,
          nextDueMeterKey = MeterKeys.ENGINE_HOURS,
          status = DueStatus.DUE_SOON,
        ),
        onConditionTask.id to DueMetadata(
          isOnCondition = true,
          status = DueStatus.NORMAL,
        ),
        seasonalTask.id to DueMetadata(
          nextDueDate = LocalDate(2026, 10, 15),
          status = DueStatus.NORMAL,
        ),
      ),
    )

    val entries = LogbookExportArchiveBuilder(
      templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      appVersion = "SquawkIt 1.0 (364)",
    ).buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(bundle.thing.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
      ),
      bundles = listOf(bundle),
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 20, 9, 30),
      timeZone = TimeZone.UTC,
    ).associateBy { it.path }

    val tasksCsv = requireNotNull(entries["$thingFolder/csv/10_Tasks.csv"]?.bytes?.decodeToString())
    val header = tasksCsv.lineSequence().first()
    assertThat(header).isEqualTo(
      "Title,Status,Component,Type,Reference #,Authority,Schedule,Last Complied - Date," +
        "Last Complied - Meter,Next Due - Date,Next Due - Meter,One-Time,Notes,Task Details," +
        "Source,Attachments"
    )
    assertThat(tasksCsv).contains(",Overdue,")
    assertThat(tasksCsv).contains(",Complied (2026-03-10),")
    assertThat(tasksCsv).contains(",Due Soon,")
    assertThat(tasksCsv).contains(",On Condition,")
    assertThat(tasksCsv).contains("2025-05-15 (force complied)")
    assertThat(tasksCsv).contains("2350.0 hrs (force complied)")
    assertThat(tasksCsv).contains("2026-04-01 (override)")
    assertThat(tasksCsv).contains("2500.0 hrs (override)")
    assertThat(tasksCsv).contains("Every 12 months (from 2024-05-01)")
    assertThat(tasksCsv).contains("Every April & October (15th)")
    assertThat(tasksCsv).contains("Cessna 172 MM (p. 2-14)")
    assertThat(tasksCsv).contains("Manufacturer schedule - SB 2024-01")
    assertThat(tasksCsv).contains("Logs")
    assertThat(tasksCsv).contains("Common practice")
    assertThat(tasksCsv).doesNotContain("AI (")
    assertThat(tasksCsv).doesNotContain("Curated")
    // Newer real log supersedes the older 2025-01-01 force-complied entry.
    assertThat(tasksCsv).contains("2026-02-10,900.0 hrs")
    assertThat(tasksCsv).doesNotContain("2025-01-01 (force complied)")
  }

  @Test
  fun buildEntries_squawkResolvesCrossWindowActionDateAndAddressedByLogReference() = runTest {
    val inWindowLog = MaintenanceLog(
      id = "log-in",
      component_type = ComponentType.COMPONENT_AIRFRAME,
      timestamp = WireInstant.parse("2025-05-10T00:00:00Z"),
      work_description = "Replaced brake pads",
    )
    val postWindowLog = MaintenanceLog(
      id = "log-post",
      component_type = ComponentType.COMPONENT_ENGINE,
      timestamp = WireInstant.parse("2026-02-15T00:00:00Z"),
      work_description = "Replaced oil cooler\n  assembly and pressure-tested entire oil system thoroughly",
    )
    val sqPreFixedIn = Squawk(
      id = "sq-pre-fixed",
      title = "Right brake spongy",
      created_at = WireInstant.parse("2024-11-12T00:00:00Z"),
      addressed_by_log_id = inWindowLog.id,
    )
    val sqInFixedPost = Squawk(
      id = "sq-in-fixed-post",
      title = "Oil cooler seepage",
      created_at = WireInstant.parse("2025-09-20T00:00:00Z"),
      addressed_by_log_id = postWindowLog.id,
    )
    val sqDeletedLog = Squawk(
      id = "sq-deleted-log",
      title = "Missing log ref",
      created_at = WireInstant.parse("2025-08-01T00:00:00Z"),
      addressed_by_log_id = "log-missing",
    )
    val sqDismissed = Squawk(
      id = "sq-dismissed",
      title = "Intercom static",
      created_at = WireInstant.parse("2024-10-05T00:00:00Z"),
      dismiss_reason = SquawkDismissReason.SQUAWK_DISMISS_REASON_NOT_REPRODUCIBLE,
      dismissed_at = WireInstant.parse("2025-06-18T00:00:00Z"),
    )
    val sqOpen = Squawk(
      id = "sq-open",
      title = "Cabin door seal",
      created_at = WireInstant.parse("2025-11-04T00:00:00Z"),
    )

    val baseBundle = thingBundle(
      logs = listOf(inWindowLog),
      squawks = listOf(sqPreFixedIn, sqInFixedPost, sqDeletedLog, sqDismissed, sqOpen),
    )
    val bundle = baseBundle.copy(
      logsById = mapOf(
        inWindowLog.id to inWindowLog,
        postWindowLog.id to postWindowLog,
      ),
    )

    val entries = LogbookExportArchiveBuilder(
      templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      appVersion = "SquawkIt 1.0.260520.2 (366)",
    ).buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(bundle.thing.id)),
        dateRange = ExportDateRange.Custom(LocalDate(2025, 1, 1), LocalDate(2025, 12, 31)),
        includeOpenSquawks = true,
      ),
      bundles = listOf(bundle),
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 20, 10, 0),
      timeZone = TimeZone.UTC,
    ).associateBy { it.path }

    val squawksCsv =
      requireNotNull(entries["$thingFolder/csv/11_Squawks.csv"]?.bytes?.decodeToString())
    val workbookText = readZipEntries(
      requireNotNull(entries["$thingFolder/SquawkIt_Logs_N12345_20260520.xlsx"]?.bytes)
    ).values.joinToString("\n")
    val pdfText =
      requireNotNull(entries["$thingFolder/N12345_Cessna_172.pdf"]?.bytes?.decodeToString())

    assertThat(squawksCsv).contains(
      "2024-11-12,Right brake spongy,,Unknown,Addressed,2025-05-10,Replaced brake pads,"
    )
    assertThat(squawksCsv).contains(
      "2025-09-20,Oil cooler seepage,,Unknown,Addressed,2026-02-15,Replaced oil cooler assembly and pressure-tested entire...,"
    )
    assertThat(squawksCsv).contains(
      "2025-08-01,Missing log ref,,Unknown,Addressed,,[deleted],"
    )
    assertThat(squawksCsv).contains(
      "2024-10-05,Intercom static,,Unknown,Dismissed - Not Reproducible,2025-06-18,,"
    )
    assertThat(squawksCsv).contains(
      "2025-11-04,Cabin door seal,,Unknown,Open,,,"
    )
    assertThat(squawksCsv).doesNotContain("2025-05-10 - Replaced")
    assertThat(squawksCsv).doesNotContain("2026-02-15 - Replaced")

    assertThat(workbookText).contains("Replaced oil cooler assembly and pressure-tested entire...")
    assertThat(pdfText).contains("(2026-02-15)")
    assertThat(pdfText).contains("Addressed By")
  }

  @Test
  fun buildEntries_exportsTechnicianDerivedRolesAndAccountProvenanceWithoutLeakingUids() =
    runTest {
      val selfTech = Technician(
        id = "tech-self",
        name = "Jordan Lee",
        source_uid = "uid-owner-secret",
        certifications = listOf(
          Certification(type = "faa_amt", number = "AP-100"),
          Certification(type = "faa_repairman", number = "RP-200"),
          Certification(type = "ase", number = "ASE-300"),
        ),
      )
      val linkedLegacyTech = Technician(
        id = "tech-linked",
        name = "Taylor Brooks",
        source_uid = "uid-member-secret",
        certificate_type = CertificateType.CERTIFICATE_TYPE_AMT,
        cert_number = "AP-888",
      )
      val manualCustomTech = Technician(
        id = "tech-manual",
        name = "Valley Aviation",
        certifications = listOf(Certification(label = "Shop Lead", number = "SL-1")),
      )
      val bundle = thingBundle(logs = emptyList()).copy(
        techniciansById = mapOf(
          selfTech.id to selfTech,
          linkedLegacyTech.id to linkedLegacyTech,
          manualCustomTech.id to manualCustomTech,
        ),
        selfTechnicianId = "tech-self",
        exporterUid = "uid-owner-secret",
      )

      val builder = LogbookExportArchiveBuilder(
        templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
        appVersion = "SquawkIt 1.0.260520.2 (366)",
      )
      val entries = builder.buildEntries(
        request = ExportRequest(
          thingIds = listOf(ThingId(bundle.thing.id)),
          dateRange = ExportDateRange.AllTime,
          includeOpenSquawks = true,
        ),
        bundles = listOf(bundle),
        attachmentManifests = emptyMap(),
        generatedAt = LocalDateTime(2026, 5, 20, 10, 0),
        timeZone = TimeZone.UTC,
      ).associateBy { it.path }

      val techCsv =
        requireNotNull(entries["$thingFolder/csv/20_Technicians.csv"]?.bytes?.decodeToString())
      val workbookText = readZipEntries(
        requireNotNull(entries["$thingFolder/SquawkIt_Logs_N12345_20260520.xlsx"]?.bytes)
      ).values.joinToString("\n")
      val pdfText =
        requireNotNull(entries["$thingFolder/N12345_Cessna_172.pdf"]?.bytes?.decodeToString())

      assertThat(techCsv.lineSequence().first())
        .isEqualTo("Name,Cert Type,Cert #,Cert Expiration,Roles,Profile")
      assertThat(techCsv).contains("\"Airplane, Automotive\",Account (Self)")
      assertThat(techCsv).contains("Taylor Brooks,A&P Mechanic,AP-888,Never expires,Airplane,Linked account")
      assertThat(techCsv).contains("Valley Aviation,Shop Lead,SL-1,,,Manual")
      assertThat(techCsv).doesNotContain("uid-owner-secret")
      assertThat(techCsv).doesNotContain("uid-member-secret")

      assertThat(workbookText).contains("Roles")
      assertThat(workbookText).contains("Profile")
      assertThat(workbookText).contains("Account (Self)")
      assertThat(workbookText).contains("Linked account")
      assertThat(workbookText).doesNotContain("uid-owner-secret")
      assertThat(workbookText).doesNotContain("uid-member-secret")

      val techPdfSection = pdfText.substringAfter("(Technicians) Tj")
      assertThat(techPdfSection).contains("(Roles)")
      assertThat(techPdfSection).contains("(Profile)")
      assertThat(techPdfSection).contains("(Airplane, Automotive)")
      assertThat(techPdfSection).contains("(Account \\(Self\\))")
      assertThat(techPdfSection).contains("(Linked account)")
      assertThat(techPdfSection).contains("(Manual)")
      assertThat(pdfText).doesNotContain("uid-owner-secret")
      assertThat(pdfText).doesNotContain("uid-member-secret")

      // All-manual uncertified roster omits Roles and Profile columns and rows cleanly.
      val plainManual = Technician(id = "tech-plain", name = "Solo Shop")
      val plainBundle = thingBundle(logs = emptyList()).copy(
        techniciansById = mapOf(plainManual.id to plainManual),
      )
      val plainEntries = builder.buildEntries(
        request = ExportRequest(
          thingIds = listOf(ThingId(plainBundle.thing.id)),
          dateRange = ExportDateRange.AllTime,
          includeOpenSquawks = true,
        ),
        bundles = listOf(plainBundle),
        attachmentManifests = emptyMap(),
        generatedAt = LocalDateTime(2026, 5, 20, 10, 0),
        timeZone = TimeZone.UTC,
      ).associateBy { it.path }
      val plainTechCsv =
        requireNotNull(plainEntries["$thingFolder/csv/20_Technicians.csv"]?.bytes?.decodeToString())
      val plainPdf =
        requireNotNull(plainEntries["$thingFolder/N12345_Cessna_172.pdf"]?.bytes?.decodeToString())
      assertThat(plainTechCsv.trimEnd().lines())
        .containsExactly("Name,Cert Type,Cert #,Cert Expiration", "Solo Shop,,,")
        .inOrder()
      assertThat(plainPdf).doesNotContain("(Roles)")
      assertThat(plainPdf).doesNotContain("(Profile)")
    }

  @Test
  fun buildEntries_exportsCommentsTableAcrossCsvXlsxAndPdfAndOmitsWhenEmpty() = runTest {
    val builder = LogbookExportArchiveBuilder(
      templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      appVersion = "SquawkIt 1.0.260520.2 (366)",
    )
    val deletedOnlyComment = Comment(
      id = "c-deleted-only",
      parent_id = "sq-1",
      parent_type = CommentParentType.COMMENT_PARENT_TYPE_SQUAWK,
      text = "",
      author_uid = "uid-secret",
      author_name = "Alice",
      created_at = WireInstant.parse("2025-04-01T00:00:00Z"),
      deleted_at = WireInstant.parse("2025-04-02T00:00:00Z"),
    )
    val emptyCommentsBundle = thingBundle(logs = emptyList()).copy(
      comments = listOf(deletedOnlyComment),
    )
    val emptyEntries = builder.buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(emptyCommentsBundle.thing.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
      ),
      bundles = listOf(emptyCommentsBundle),
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 20, 10, 0),
      timeZone = TimeZone.UTC,
    ).associateBy { it.path }
    assertThat(emptyEntries.keys).doesNotContain("$thingFolder/csv/12_Comments.csv")
    val emptyXlsx = readZipEntries(
      requireNotNull(emptyEntries["$thingFolder/SquawkIt_Logs_N12345_20260520.xlsx"]?.bytes)
    ).values.joinToString("\n")
    val emptyPdf =
      requireNotNull(emptyEntries["$thingFolder/N12345_Cessna_172.pdf"]?.bytes?.decodeToString())
    assertThat(emptyXlsx).doesNotContain("12 Comments")
    assertThat(emptyPdf).doesNotContain("12 Comments")

    val task = MaintenanceTask(id = "task-1", title = "Annual Inspection")
    val squawk = Squawk(id = "sq-1", title = "Right brake spongy")
    val taskCommentUnedited = Comment(
      id = "c-1",
      parent_id = task.id,
      parent_type = CommentParentType.COMMENT_PARENT_TYPE_MAINTENANCE_TASK,
      text = "Ordered seal kit",
      author_uid = "uid-alice-secret",
      author_name = "Jordan Lee",
      created_at = WireInstant.parse("2025-04-10T00:00:00Z"),
    )
    val taskCommentEdited = Comment(
      id = "c-2",
      parent_id = task.id,
      parent_type = CommentParentType.COMMENT_PARENT_TYPE_MAINTENANCE_TASK,
      text = "Torque values verified in SB\nReady for sign-off",
      author_uid = "uid-bob-secret",
      author_name = "Taylor Brooks",
      created_at = WireInstant.parse("2025-04-12T00:00:00Z"),
      edited_at = WireInstant.parse("2025-04-13T00:00:00Z"),
    )
    val squawkComment = Comment(
      id = "c-3",
      parent_id = squawk.id,
      parent_type = CommentParentType.COMMENT_PARENT_TYPE_SQUAWK,
      text = "Fluid level normal, bleeding caliper next",
      author_uid = "uid-alice-secret",
      author_name = "Jordan Lee",
      created_at = WireInstant.parse("2025-04-11T00:00:00Z"),
    )
    val bundle = thingBundle(
      logs = emptyList(),
      squawks = listOf(squawk),
    ).copy(
      tasks = listOf(task),
      tasksById = mapOf(task.id to task),
      comments = listOf(squawkComment, taskCommentEdited, deletedOnlyComment, taskCommentUnedited),
    )

    val entries = builder.buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(bundle.thing.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
      ),
      bundles = listOf(bundle),
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 20, 10, 0),
      timeZone = TimeZone.UTC,
    ).associateBy { it.path }

    val commentsCsv =
      requireNotNull(entries["$thingFolder/csv/12_Comments.csv"]?.bytes?.decodeToString())
    val xlsxText = readZipEntries(
      requireNotNull(entries["$thingFolder/SquawkIt_Logs_N12345_20260520.xlsx"]?.bytes)
    ).values.joinToString("\n")
    val pdfText =
      requireNotNull(entries["$thingFolder/N12345_Cessna_172.pdf"]?.bytes?.decodeToString())
    val readme = requireNotNull(entries["README.txt"]?.bytes?.decodeToString())

    assertThat(commentsCsv.lineSequence().first())
      .isEqualTo("Parent Type,Parent Title,Created,Author,Edited,Comment")
    // Task thread ordered before Squawk thread, oldest-first within thread; deleted omitted.
    assertThat(commentsCsv.indexOf("Ordered seal kit"))
      .isLessThan(commentsCsv.indexOf("Torque values verified in SB"))
    assertThat(commentsCsv.indexOf("Torque values verified in SB"))
      .isLessThan(commentsCsv.indexOf("Fluid level normal, bleeding caliper next"))
    assertThat(commentsCsv)
      .contains("Task,Annual Inspection,2025-04-10,Jordan Lee,,Ordered seal kit")
    assertThat(commentsCsv)
      .contains("Squawk,Right brake spongy,2025-04-11,Jordan Lee,,\"Fluid level normal, bleeding caliper next\"")
    assertThat(commentsCsv).contains("2025-04-13")
    assertThat(commentsCsv).doesNotContain("2025-04-01")
    assertThat(commentsCsv).doesNotContain("uid-alice-secret")
    assertThat(commentsCsv).doesNotContain("uid-bob-secret")

    assertThat(xlsxText).contains("<sheet name=\"12 Comments\"")
    assertThat(xlsxText).contains("Ordered seal kit")
    assertThat(xlsxText).contains("Fluid level normal, bleeding caliper next")
    assertThat(xlsxText).doesNotContain("uid-alice-secret")

    assertThat(pdfText).contains("(12 Comments)")
    assertThat(pdfText).contains("Ordered seal kit")
    assertThat(pdfText).contains("Right brake spongy")
    assertThat(pdfText).doesNotContain("uid-alice-secret")

    assertThat(readme).contains("csv/12_Comments.csv")
    assertThat(readme).contains("-> Comments ->")
  }

  @Test
  fun buildEntries_exportsDataLogsCatalogAndOptionalRawFilesWhenEnabled() = runTest {
    val g3xFlight = DataLog(
      id = DataLogId("dl-g3x"),
      format = DataLogFormat.DATA_LOG_FORMAT_GARMIN_G3X,
      source = DataLogSource(
        product = "GDU 460",
        software_version = "9.20",
        airframe_hours = "1240.5",
        engine_hours = "410.2",
      ),
      start = WireInstant.parse("2025-05-10T15:30:00Z"),
      duration_seconds = 5400,
      sample_count = 5400,
      sample_rate_hz = 1.0f,
      airborne = true,
      start_location_ident = "KSQL",
      end_location_ident = "KPAO",
      file_name = "log_250510_153000.csv",
      raw_size_bytes = 2_621_440L,
      series = listOf(
        DataLogSeries(
          column = 1,
          name = "Oil Temperature",
          short_name = "OilT",
          unit = "F",
          kind = DataLogSeriesKind.DATA_LOG_SERIES_KIND_NUMERIC,
          canonical_id = "engine[1].oil_temp",
          min = 175.0,
          max = 208.5,
          sample_count = 5400,
        ),
        DataLogSeries(
          column = 2,
          name = "Discrete Event",
          kind = DataLogSeriesKind.DATA_LOG_SERIES_KIND_DISCRETE,
          sample_count = 5400,
        ),
      ),
    )
    val skyviewGround = DataLog(
      id = DataLogId("dl-sv-1"),
      format = DataLogFormat.DATA_LOG_FORMAT_DYNON_SKYVIEW,
      source = DataLogSource(product = "HDX"),
      start = WireInstant.parse("2025-05-12T10:00:00Z"),
      start_approximate = true,
      duration_seconds = 600,
      sample_count = 600,
      sample_rate_hz = 1.0f,
      airborne = false,
      file_name = "skyview_session.csv",
      raw_size_bytes = 512_000L,
    )
    val missingG1000 = DataLog(
      id = DataLogId("dl-g1000"),
      format = DataLogFormat.DATA_LOG_FORMAT_GARMIN_G1000,
      start = WireInstant.parse("2025-05-14T12:00:00Z"),
      duration_seconds = 3600,
      airborne = true,
      file_name = "g1000_missing.csv",
      raw_size_bytes = 1_048_576L,
    )

    val builder = LogbookExportArchiveBuilder(
      templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      appVersion = "SquawkIt 1.0.260520.2 (366)",
    )
    val bundle = thingBundle(logs = emptyList()).copy(
      dataLogs = listOf(g3xFlight, skyviewGround, missingG1000),
    )

    // Catalog-only (includeRawDataLogs = false) omits raw ZIP payloads and unavailable markers.
    val catalogOnlyEntries = builder.buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(bundle.thing.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
        includeRawDataLogs = false,
      ),
      bundles = listOf(bundle),
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 20, 10, 0),
      timeZone = TimeZone.UTC,
    ).associateBy { it.path }

    val catalogCsv =
      requireNotNull(catalogOnlyEntries["$thingFolder/csv/15_Data_Logs.csv"]?.bytes?.decodeToString())
    val catalogXlsx = readZipEntries(
      requireNotNull(catalogOnlyEntries["$thingFolder/SquawkIt_Logs_N12345_20260520.xlsx"]?.bytes)
    ).values.joinToString("\n")
    val catalogPdf =
      requireNotNull(catalogOnlyEntries["$thingFolder/N12345_Cessna_172.pdf"]?.bytes?.decodeToString())

    assertThat(catalogCsv.lineSequence().first())
      .isEqualTo("Start,Duration,Session,Route,Avionics,Sampling,Series Summary,File")
    assertThat(catalogCsv).contains("2025-05-10 15:30,1h 30m,Flight,KSQL -> KPAO")
    assertThat(catalogCsv).contains("Garmin G3X - GDU 460 (9.20)\nAF 1240.5 / Eng 410.2")
    assertThat(catalogCsv).contains("5400 @ 1 Hz")
    assertThat(catalogCsv).contains("OilT: 175..208.5 F; +1 more (2 total)")
    assertThat(catalogCsv).contains("log_250510_153000.csv (2.5 MB)")
    assertThat(catalogCsv).contains("2025-05-12 10:00 (approx.),10m 00s,Ground run")
    assertThat(catalogCsv).doesNotContain("[raw file unavailable]")
    assertThat(catalogOnlyEntries.keys.none { it.contains("/data_logs/") }).isTrue()

    assertThat(catalogXlsx).contains("<sheet name=\"15 Data Logs\"")
    assertThat(catalogXlsx).contains("Garmin G3X - GDU 460")
    assertThat(catalogPdf).contains("(15 Data Logs)")
    assertThat(catalogPdf).contains("KSQL -> KPAO")

    // With includeRawDataLogs = true: bundles raw bytes once per file and notes missing blobs.
    val rawPayload = DataLogExportPayload(
      dataLogId = g3xFlight.id!!.value,
      relativePath = "data_logs/g3x1_log_250510_153000.csv",
      bytes = "col1,col2\n1,2\n".encodeToByteArray(),
    )
    val skyviewPayload = DataLogExportPayload(
      dataLogId = skyviewGround.id!!.value,
      relativePath = "data_logs/sv99_skyview_session.csv",
      bytes = "sv,val\n".encodeToByteArray(),
    )
    val manifest = DataLogExportManifest(
      byDataLogId = mapOf(
        rawPayload.dataLogId to rawPayload,
        skyviewPayload.dataLogId to skyviewPayload,
      ),
      notes = listOf("Data log g1000_missing.csv could not be downloaded."),
    )
    val withRawEntries = builder.buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(bundle.thing.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
        includeRawDataLogs = true,
      ),
      bundles = listOf(bundle),
      attachmentManifests = emptyMap(),
      dataLogManifests = mapOf(bundle.thing.id to manifest),
      generatedAt = LocalDateTime(2026, 5, 20, 10, 0),
      timeZone = TimeZone.UTC,
    ).associateBy { it.path }

    val rawCsv =
      requireNotNull(withRawEntries["$thingFolder/csv/15_Data_Logs.csv"]?.bytes?.decodeToString())
    val rawReadme = requireNotNull(withRawEntries["README.txt"]?.bytes?.decodeToString())
    val rawPdf =
      requireNotNull(withRawEntries["$thingFolder/N12345_Cessna_172.pdf"]?.bytes?.decodeToString())

    assertThat(rawCsv)
      .contains("log_250510_153000.csv (2.5 MB) -> data_logs/g3x1_log_250510_153000.csv")
    assertThat(rawCsv)
      .contains("g1000_missing.csv (1 MB) -> [raw file unavailable]")
    assertThat(withRawEntries["$thingFolder/data_logs/g3x1_log_250510_153000.csv"]?.bytes)
      .isEqualTo(rawPayload.bytes)
    assertThat(withRawEntries["$thingFolder/data_logs/sv99_skyview_session.csv"]?.bytes)
      .isEqualTo(skyviewPayload.bytes)
    assertThat(rawReadme).contains("data_logs/")
    assertThat(rawReadme).contains("Data log g1000_missing.csv could not be downloaded.")
    assertThat(rawPdf).contains("Data log g1000_missing.csv could not be downloaded.")

    // Templates without SECTION_DATA_LOGS (Car) omit 15_Data_Logs even if dataLogs is populated.
    val carWithDataLogs = thingBundle(
      logs = emptyList(),
      thing = Thing(id = "car-1", name = "Civic"),
    ).copy(
      thing = ThingInflater.inflate(
        Thing(id = "car-1", name = "Civic"),
        CanonicalTemplates.AUTOMOTIVE,
      ),
      dataLogs = listOf(g3xFlight),
    )
    val carEntries = builder.buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(carWithDataLogs.thing.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
      ),
      bundles = listOf(carWithDataLogs),
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 20, 10, 0),
      timeZone = TimeZone.UTC,
    ).associateBy { it.path }
    assertThat(carEntries.keys.none { it.endsWith("15_Data_Logs.csv") }).isTrue()
  }

  @Test
  fun buildEntries_exportsCollaboratorRosterInInfoCsvXlsxAndPdfForAirplaneAndGeneric() = runTest {
    val collaborators = listOf(
      ExportCollaborator(displayName = "Jane Pilot", role = ShareRole.OWNER, isHost = true),
      ExportCollaborator(displayName = "Alex Partner", role = ShareRole.OWNER, isHost = false),
      ExportCollaborator(displayName = "Sam Wrench", role = ShareRole.TECHNICIAN, isHost = false),
    )
    val builder = LogbookExportArchiveBuilder(
      templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      appVersion = "SquawkIt 1.0.260520.2 (366)",
    )
    val sharedPlane = thingBundle(logs = emptyList()).copy(collaborators = collaborators)
    val planeEntries = builder.buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(sharedPlane.thing.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
      ),
      bundles = listOf(sharedPlane),
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 20, 10, 0),
      timeZone = TimeZone.UTC,
    ).associateBy { it.path }

    val planeInfo =
      requireNotNull(planeEntries["$thingFolder/csv/00_Thing_Info.csv"]?.bytes?.decodeToString())
    val planeXlsx = readZipEntries(
      requireNotNull(planeEntries["$thingFolder/SquawkIt_Logs_N12345_20260520.xlsx"]?.bytes)
    ).values.joinToString("\n")
    val planePdf =
      requireNotNull(planeEntries["$thingFolder/N12345_Cessna_172.pdf"]?.bytes?.decodeToString())

    assertThat(planeInfo).contains("Collaborators,3")
    assertThat(planeInfo).contains("Collaborator 1,Jane Pilot - Owner (Host)")
    assertThat(planeInfo).contains("Collaborator 2,Alex Partner - Co-owner")
    assertThat(planeInfo).contains("Collaborator 3,Sam Wrench - Technician")
    assertThat(planeXlsx).contains("Collaborator 1")
    assertThat(planeXlsx).contains("Jane Pilot - Owner (Host)")
    assertThat(planePdf).contains("(Collaborators)")
    assertThat(planePdf).contains("(Owner \\(Host\\))")
    assertThat(planePdf).contains("(Jane Pilot)")
    assertThat(planePdf).contains("(Co-owner)")
    assertThat(planePdf).contains("(Technician)")
    assertThat(planePdf).contains("(Sam Wrench)")

    // Generic template with specialized technician noun (Automotive -> Mechanic)
    val sharedCar = thingBundle(
      logs = emptyList(),
      thing = Thing(id = "car-1", name = "Civic"),
    ).copy(
      thing = ThingInflater.inflate(
        Thing(id = "car-1", name = "Civic"),
        CanonicalTemplates.AUTOMOTIVE,
      ),
      collaborators = collaborators,
    )
    val carEntries = builder.buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(sharedCar.thing.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
      ),
      bundles = listOf(sharedCar),
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 20, 10, 0),
      timeZone = TimeZone.UTC,
    ).associateBy { it.path }
    val carInfo = requireNotNull(
      carEntries.entries.first { it.key.endsWith("00_Vehicle_Info.csv") }.value.bytes.decodeToString()
    )
    val carPdf = requireNotNull(
      carEntries.entries.first { it.key.endsWith(".pdf") }.value.bytes.decodeToString()
    )
    assertThat(carInfo).contains("Collaborator 3,Sam Wrench - Mechanic")
    assertThat(carPdf).contains("(Mechanic)")

    // Generic template with "person" falls back to "Contributor"
    val sharedHome = thingBundle(
      logs = emptyList(),
      thing = Thing(id = "home-1", name = "Cabin"),
    ).copy(
      thing = ThingInflater.inflate(
        Thing(id = "home-1", name = "Cabin"),
        CanonicalTemplates.HOME,
      ),
      collaborators = collaborators,
    )
    val homeEntries = builder.buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(sharedHome.thing.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
      ),
      bundles = listOf(sharedHome),
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 20, 10, 0),
      timeZone = TimeZone.UTC,
    ).associateBy { it.path }
    val homeInfo = requireNotNull(
      homeEntries.entries.first { it.key.endsWith("00_Home_Info.csv") }.value.bytes.decodeToString()
    )
    assertThat(homeInfo).contains("Collaborator 3,Sam Wrench - Contributor")

    // Unshared Thing omits Collaborators completely
    val unsharedPlane = thingBundle(logs = emptyList())
    val unsharedEntries = builder.buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(unsharedPlane.thing.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
      ),
      bundles = listOf(unsharedPlane),
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 20, 10, 0),
      timeZone = TimeZone.UTC,
    ).associateBy { it.path }
    assertThat(unsharedEntries["$thingFolder/csv/00_Thing_Info.csv"]?.bytes?.decodeToString())
      .doesNotContain("Collaborators")
    assertThat(unsharedEntries["$thingFolder/N12345_Cessna_172.pdf"]?.bytes?.decodeToString())
      .doesNotContain("Collaborators")
  }

  @Test
  fun buildEntries_emitsValidVersionedManifestJsonAndTypedXlsxCells() = runTest {
    val pdfAttachment = Attachment(
      id = "att-pdf-1",
      name = "Annual Log.pdf",
      type = AttachmentType.ATTACHMENT_TYPE_PDF,
      mime_type = "application/pdf",
      size_bytes = 4_096L,
      sha256 = "sha-pdf-1",
      open_page = 12,
    )
    val linkAttachment = Attachment(
      id = "att-link-1",
      name = "SB Reference",
      type = AttachmentType.ATTACHMENT_TYPE_LINK,
      url = "https://example.com/sb",
    )
    val dataLogRefAttachment = Attachment(
      id = "att-dl-ref",
      name = "G3X Flight",
      type = AttachmentType.ATTACHMENT_TYPE_DATA_LOG,
      data_log_id = DataLogId("dl-1"),
    )
    val g3x = DataLog(
      id = DataLogId("dl-1"),
      format = DataLogFormat.DATA_LOG_FORMAT_GARMIN_G3X,
      start = WireInstant.parse("2025-05-10T15:30:00Z"),
      duration_seconds = 3600,
      file_name = "log_250510.csv",
      raw_size_bytes = 2_048L,
      raw_file = Attachment(
        id = "raw-blob-1",
        sha256 = "sha-raw-1",
        type = AttachmentType.ATTACHMENT_TYPE_FILE,
      ),
    )
    val log = MaintenanceLog(
      id = "log-1",
      component_type = ComponentType.COMPONENT_AIRFRAME,
      timestamp = WireInstant.parse("2025-05-10T00:00:00Z"),
      work_description = "Annual inspection with \"quoted\"\nnotes",
      readings = listOf(MeterReading(meter_key = MeterKeys.AIRFRAME_HOURS, value_ = 1240.5)),
      attachments = listOf(pdfAttachment, linkAttachment, dataLogRefAttachment),
    )
    val planeBundle = thingBundle(logs = listOf(log)).copy(dataLogs = listOf(g3x))

    val carBundle = thingBundle(
      logs = emptyList(),
      thing = Thing(id = "car-1", name = "Civic"),
    ).copy(
      thing = ThingInflater.inflate(
        Thing(id = "car-1", name = "Civic"),
        CanonicalTemplates.AUTOMOTIVE,
      )
    )

    val planeAttManifest = AttachmentExportManifest(
      byAttachmentId = mapOf(
        pdfAttachment.id to AttachmentExportPayload(
          attachmentId = pdfAttachment.id,
          relativePath = "attachments/att-_Annual_Log.pdf",
          bytes = "%PDF".encodeToByteArray(),
        )
      ),
      notes = listOf("Missing photo att-missing"),
    )
    val planeDataLogManifest = DataLogExportManifest(
      byDataLogId = mapOf(
        "dl-1" to DataLogExportPayload(
          dataLogId = "dl-1",
          relativePath = "data_logs/raw-_log_250510.csv",
          bytes = "t,v\n".encodeToByteArray(),
        )
      ),
      notes = emptyList(),
    )

    val entries = LogbookExportArchiveBuilder(
      templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      appVersion = "SquawkIt 1.0.260520.2 (366)",
    ).buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(planeBundle.thing.id), ThingId(carBundle.thing.id)),
        dateRange = ExportDateRange.Custom(LocalDate(2025, 1, 1), LocalDate(2025, 12, 31)),
        includeOpenSquawks = true,
        includeRawDataLogs = true,
        formats = setOf(ExportFormat.CSV, ExportFormat.XLSX, ExportFormat.PDF),
      ),
      bundles = listOf(planeBundle, carBundle),
      attachmentManifests = mapOf(planeBundle.thing.id to planeAttManifest),
      dataLogManifests = mapOf(planeBundle.thing.id to planeDataLogManifest),
      generatedAt = LocalDateTime(2026, 5, 20, 10, 15),
      timeZone = TimeZone.UTC,
    ).associateBy { it.path }

    val manifestText = requireNotNull(entries["manifest.json"]?.bytes?.decodeToString())
    val root = parseJsonObject(manifestText)
    assertThat(root["schemaVersion"]).isEqualTo(1L)
    assertThat(root["generatedAt"]).isEqualTo("2026-05-20T10:15:00")
    assertThat(root["timeZone"]).isEqualTo("UTC")
    assertThat(root["appVersion"]).isEqualTo("SquawkIt 1.0.260520.2 (366)")
    assertThat(root["includeRawDataLogs"]).isEqualTo(true)
    assertThat(root["formats"]).isEqualTo(listOf("CSV", "XLSX", "PDF"))

    @Suppress("UNCHECKED_CAST")
    val dateRange = root["dateRange"] as Map<String, Any?>
    assertThat(dateRange["kind"]).isEqualTo("CUSTOM")
    assertThat(dateRange["start"]).isEqualTo("2025-01-01")
    assertThat(dateRange["end"]).isEqualTo("2025-12-31")

    @Suppress("UNCHECKED_CAST")
    val things = root["things"] as List<Map<String, Any?>>
    assertThat(things).hasSize(2)
    val planeJson = things[0]
    assertThat(planeJson["templateId"]).isEqualTo("airplane")
    assertThat(planeJson["templateVersion"]).isEqualTo(15L)
    assertThat(planeJson["workbookPath"])
      .isEqualTo("$thingFolder/SquawkIt_Logs_N12345_20260520.xlsx")
    assertThat(planeJson["pdfPath"]).isEqualTo("$thingFolder/$thingFolder.pdf")
    assertThat(planeJson["notes"]).isEqualTo(listOf("Missing photo att-missing"))

    @Suppress("UNCHECKED_CAST")
    val planeTables = planeJson["tables"] as List<Map<String, Any?>>
    assertThat(planeTables.first()["csvPath"]).isEqualTo("$thingFolder/csv/00_Thing_Info.csv")
    assertThat(planeTables.any { it["sheetName"] == "15 Data Logs" }).isTrue()

    @Suppress("UNCHECKED_CAST")
    val planeAtts = planeJson["attachments"] as List<Map<String, Any?>>
    assertThat(planeAtts).hasSize(3)
    val pdfJson = planeAtts.first { it["id"] == "att-pdf-1" }
    assertThat(pdfJson["type"]).isEqualTo("PDF")
    assertThat(pdfJson["mimeType"]).isEqualTo("application/pdf")
    assertThat(pdfJson["sizeBytes"]).isEqualTo(4096L)
    assertThat(pdfJson["sha256"]).isEqualTo("sha-pdf-1")
    assertThat(pdfJson["relativePath"])
      .isEqualTo("$thingFolder/attachments/att-_Annual_Log.pdf")
    assertThat(pdfJson["openPage"]).isEqualTo(12L)

    @Suppress("UNCHECKED_CAST")
    val planeLogs = planeJson["dataLogs"] as List<Map<String, Any?>>
    assertThat(planeLogs).hasSize(1)
    assertThat(planeLogs.single()["sha256"]).isEqualTo("sha-raw-1")
    assertThat(planeLogs.single()["relativePath"])
      .isEqualTo("$thingFolder/data_logs/raw-_log_250510.csv")

    val carJson = things[1]
    assertThat(carJson["templateId"]).isEqualTo("automotive")

    // Verify XLSX uses typed numeric/date cells for readings/dates while keeping IDs as inlineStr.
    val planeXlsx = readZipEntries(
      requireNotNull(entries["$thingFolder/SquawkIt_Logs_N12345_20260520.xlsx"]?.bytes)
    )
    val airframeSheet = planeXlsx.getValue("xl/worksheets/sheet2.xml")
    assertThat(airframeSheet).contains("""<c r="A2" t="n" s="1"><v>45787</v></c>""")
    assertThat(airframeSheet).contains("""<c r="B2" t="n" s="3"><v>1240.5</v></c>""")
    val infoSheet = planeXlsx.getValue("xl/worksheets/sheet1.xml")
    assertThat(infoSheet).contains("""t="inlineStr"><is><t xml:space="preserve">172</t></is>""")
    assertThat(infoSheet).contains("""t="inlineStr"><is><t xml:space="preserve">172001</t></is>""")
    assertThat(entries["README.txt"]?.bytes?.decodeToString()).contains("manifest.json")
  }

  @Suppress("UNCHECKED_CAST")
  private fun parseJsonObject(json: String): Map<String, Any?> {
    var pos = 0
    fun skipWs() {
      while (pos < json.length && json[pos].isWhitespace()) pos++
    }
    fun parseString(): String {
      check(json[pos++] == '"')
      val sb = StringBuilder()
      while (pos < json.length) {
        val c = json[pos++]
        when (c) {
          '"' -> return sb.toString()
          '\\' -> when (val esc = json[pos++]) {
            '"', '\\', '/' -> sb.append(esc)
            'b' -> sb.append('\b')
            'f' -> sb.append('\u000C')
            'n' -> sb.append('\n')
            'r' -> sb.append('\r')
            't' -> sb.append('\t')
            'u' -> {
              sb.append(json.substring(pos, pos + 4).toInt(16).toChar())
              pos += 4
            }
            else -> error("Invalid escape: \\$esc")
          }
          else -> sb.append(c)
        }
      }
      error("Unterminated JSON string")
    }
    fun parseValue(): Any? {
      skipWs()
      return when (val c = json[pos]) {
        '{' -> {
          pos++
          val map = linkedMapOf<String, Any?>()
          skipWs()
          if (json[pos] == '}') {
            pos++
            return map
          }
          while (true) {
            skipWs()
            val key = parseString()
            skipWs()
            check(json[pos++] == ':')
            map[key] = parseValue()
            skipWs()
            when (json[pos++]) {
              '}' -> return map
              ',' -> Unit
              else -> error("Expected ',' or '}' in JSON object")
            }
          }
        }
        '[' -> {
          pos++
          val list = mutableListOf<Any?>()
          skipWs()
          if (json[pos] == ']') {
            pos++
            return list
          }
          while (true) {
            list += parseValue()
            skipWs()
            when (json[pos++]) {
              ']' -> return list
              ',' -> Unit
              else -> error("Expected ',' or ']' in JSON array")
            }
          }
        }
        '"' -> parseString()
        't' -> {
          check(json.startsWith("true", pos))
          pos += 4
          true
        }
        'f' -> {
          check(json.startsWith("false", pos))
          pos += 5
          false
        }
        'n' -> {
          check(json.startsWith("null", pos))
          pos += 4
          null
        }
        else -> {
          check(c == '-' || c.isDigit()) { "Unexpected JSON token at $pos: $c" }
          val start = pos
          while (pos < json.length && (json[pos].isDigit() || json[pos] in "-+.eE")) pos++
          val token = json.substring(start, pos)
          if ('.' in token || 'e' in token || 'E' in token) token.toDouble() else token.toLong()
        }
      }
    }
    val parsed = parseValue() as Map<String, Any?>
    skipWs()
    check(pos == json.length) { "Trailing JSON content at $pos" }
    return parsed
  }

  private fun thingBundle(
    logs: List<MaintenanceLog>,
    squawks: List<Squawk> = emptyList(),
    thing: Thing = airplane("thing-1", "Cessna", "172", "172001", "N12345"),
    dataLogDurationsById: Map<String, Int> = emptyMap(),
  ) = ThingBundle(
    logs = logs,
    thing = ThingInflater.inflate(thing, AirplaneTemplate.TEMPLATE),
    tasks = emptyList(),
    dueByTaskId = emptyMap(),
    lastCompliedByTaskId = emptyMap(),
    squawks = squawks,
    tasksById = emptyMap(),
    squawksById = squawks.associateBy { it.id },
    techniciansById = emptyMap(),
    dataLogDurationsById = dataLogDurationsById,
  )

  private fun attachment(id: String, name: String) = Attachment(
    id = id,
    name = name,
    type = AttachmentType.ATTACHMENT_TYPE_IMAGE,
    mime_type = "image/jpeg",
    size_bytes = 10L,
    sha256 = "sha",
  )
}
