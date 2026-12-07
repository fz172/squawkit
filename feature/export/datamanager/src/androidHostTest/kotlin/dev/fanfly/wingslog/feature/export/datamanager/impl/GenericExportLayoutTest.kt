package dev.fanfly.wingslog.feature.export.datamanager.impl

import com.google.common.truth.Truth.assertThat
import dev.fanfly.wingslog.core.template.MeterKeys
import dev.fanfly.wingslog.core.template.ThingInflater
import dev.fanfly.wingslog.core.template.canonical.AirplaneTemplate
import dev.fanfly.wingslog.core.template.canonical.CanonicalTemplates
import dev.fanfly.wingslog.core.template.impl.BakedInTemplateRegistry
import dev.fanfly.wingslog.feature.export.datamanager.ExportDateRange
import dev.fanfly.wingslog.feature.export.datamanager.ExportFormat
import dev.fanfly.wingslog.feature.export.datamanager.ExportRequest
import dev.fanfly.wingslog.feature.tasks.model.DueMetadata
import dev.fanfly.wingslog.feature.tasks.model.DueMeterTarget
import dev.fanfly.wingslog.feature.tasks.model.DueStatus
import dev.fanfly.wingslog.id.DataLogId
import dev.fanfly.wingslog.id.ThingId
import dev.fanfly.wingslog.task.ComplianceType
import dev.fanfly.wingslog.task.InspectionRule
import dev.fanfly.wingslog.task.MaintenanceTask
import dev.fanfly.wingslog.task.MeterRule
import dev.fanfly.wingslog.task.SeasonalRule
import dev.fanfly.wingslog.task.TaskOrigin
import dev.fanfly.wingslog.task.TaskOriginKind
import dev.fanfly.wingslog.task.TaskSourceKind
import dev.fanfly.wingslog.task.TimeRule
import dev.fanfly.wingslog.thing.Attachment
import dev.fanfly.wingslog.thing.AttachmentType
import dev.fanfly.wingslog.thing.Capabilities
import dev.fanfly.wingslog.thing.Certification
import dev.fanfly.wingslog.thing.Comment
import dev.fanfly.wingslog.thing.CommentParentType
import dev.fanfly.wingslog.thing.Component
import dev.fanfly.wingslog.thing.ComponentSlot
import dev.fanfly.wingslog.thing.ExportLayout
import dev.fanfly.wingslog.thing.MaintenanceLog
import dev.fanfly.wingslog.thing.ManualMeterReading
import dev.fanfly.wingslog.thing.MeterReading
import dev.fanfly.wingslog.thing.Spec
import dev.fanfly.wingslog.thing.Squawk
import dev.fanfly.wingslog.thing.SquawkPriority
import dev.fanfly.wingslog.thing.Technician
import dev.fanfly.wingslog.thing.Thing
import dev.fanfly.wingslog.thing.ThingTemplate
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import com.squareup.wire.Instant as WireInstant

/**
 * `EXPORT_LAYOUT_GENERIC` — the layout for everything that is not an aeroplane (#770).
 *
 * A car used to export the paper logbook: an Airframe tab, an "Engine Unknown" tab and a
 * "Propeller Unknown" tab, three of seven describing parts it does not have, with its work logs
 * filed by `ComponentType` — always `COMPONENT_UNKNOWN` outside aviation, so they landed nowhere.
 */
class GenericExportLayoutTest {

  private suspend fun paths(
    thing: Thing,
    template: ThingTemplate,
    logs: List<MaintenanceLog>
  ): List<String> =
    entries(thing, template, logs).keys.toList()

  /** The archive's per-thing directory — the root README sits beside it, not inside it. */
  private suspend fun folder(thing: Thing, template: ThingTemplate): String =
    paths(thing, template, emptyList())
      .first { it.contains('/') }
      .substringBefore('/')

  private suspend fun entries(
    thing: Thing,
    template: ThingTemplate,
    logs: List<MaintenanceLog> = emptyList(),
    manualReadings: List<ManualMeterReading> = emptyList(),
    squawks: List<Squawk> = emptyList(),
    tasks: List<MaintenanceTask> = emptyList(),
    dueByTaskId: Map<String, DueMetadata> = emptyMap(),
    lastCompliedByTaskId: Map<String, MaintenanceLog> = emptyMap(),
    techniciansById: Map<String, Technician> = emptyMap(),
    formats: Set<ExportFormat> = ExportFormat.ALL,
  ): Map<String, String> =
    rawEntries(
      thing = thing,
      template = template,
      logs = logs,
      manualReadings = manualReadings,
      squawks = squawks,
      tasks = tasks,
      dueByTaskId = dueByTaskId,
      lastCompliedByTaskId = lastCompliedByTaskId,
      techniciansById = techniciansById,
      formats = formats,
    )
      .mapValues { (_, bytes) -> bytes.decodeToString() }

  private suspend fun rawEntries(
    thing: Thing,
    template: ThingTemplate,
    logs: List<MaintenanceLog> = emptyList(),
    manualReadings: List<ManualMeterReading> = emptyList(),
    squawks: List<Squawk> = emptyList(),
    tasks: List<MaintenanceTask> = emptyList(),
    dueByTaskId: Map<String, DueMetadata> = emptyMap(),
    lastCompliedByTaskId: Map<String, MaintenanceLog> = emptyMap(),
    techniciansById: Map<String, Technician> = emptyMap(),
    formats: Set<ExportFormat> = ExportFormat.ALL,
  ): Map<String, ByteArray> {
    val bundle = ThingBundle(
      thing = ThingInflater.inflate(thing, template),
      logs = logs,
      tasks = tasks,
      dueByTaskId = dueByTaskId,
      lastCompliedByTaskId = lastCompliedByTaskId,
      squawks = squawks,
      tasksById = tasks.associateBy { it.id },
      squawksById = squawks.associateBy { it.id },
      techniciansById = techniciansById,
      manualReadings = manualReadings,
    )
    return LogbookExportArchiveBuilder(
      templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      appVersion = "SquawkIt 1.0.260519.10 (364)",
    ).buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(bundle.thing.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
        formats = formats,
      ),
      bundles = listOf(bundle),
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 19, 14, 45),
      timeZone = TimeZone.UTC,
    )
      .associate { it.path to it.bytes }
  }

  private fun readZipEntries(bytes: ByteArray): Map<String, String> =
    buildMap {
      ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        while (true) {
          val entry = zip.nextEntry ?: break
          put(entry.name, zip.readBytes().decodeToString())
        }
      }
    }

  private fun car() = Thing(
    id = "car-1",
    spec = listOf(
      Spec(key = "make", value_ = "Honda"),
      Spec(key = "model", value_ = "Civic"),
      Spec(key = "vin", value_ = "1LGBH41JXMN491470"),
    ),
  )

  /** The home lexicon calls its log a "work log" (home.v13), so its work table is not the car's. */
  private val HOME_WORK_TABLE = "01_Work_Logs.csv"

  private fun home() = Thing(
    id = "home-1",
    name = "Lake house",
    spec = listOf(Spec(key = "address", value_ = "655 Disko Drive")),
  )

  @Test
  fun aCarGetsNoAirframeEngineOrPropellerTabs() = runTest {
    val csv = paths(car(), CanonicalTemplates.AUTOMOTIVE, emptyList())
      .filter { it.endsWith(".csv") }

    assertThat(csv.none { it.contains("Airframe") }).isTrue()
    assertThat(csv.none { it.contains("Engine") }).isTrue()
    assertThat(csv.none { it.contains("Propeller") }).isTrue()
  }

  @Test
  fun theTablesAreNamedFromTheLexicon() = runTest {
    // A car's tasks are services and its defects are issues; a home's people are people. The words
    // are the template's, so the archive a user opens is not full of aviation nouns.
    val car = paths(car(), CanonicalTemplates.AUTOMOTIVE, emptyList())
      .map { it.substringAfterLast('/') }
    val home = paths(home(), CanonicalTemplates.HOME, emptyList())
      .map { it.substringAfterLast('/') }

    assertThat(car).containsAtLeast(
      "00_Vehicle_Info.csv",
      "01_Service_Records.csv",
      "10_Services.csv",
      "11_Issues.csv",
      "20_Mechanics.csv",
    )
    assertThat(home).containsAtLeast("11_Attention_Items.csv", "20_People.csv")
  }

  @Test
  fun theWorkTableCarriesTheTemplatesMetersAndNoOthers() = runTest {
    val log = MaintenanceLog(
      id = "log-1",
      work_description = "Oil change",
      readings = listOf(
        MeterReading(
          meter_key = MeterKeys.ODOMETER,
          value_ = 80000.0
        )
      ),
    )
    val csv = entries(car(), CanonicalTemplates.AUTOMOTIVE, listOf(log))
      .entries.first { it.key.endsWith("01_Service_Records.csv") }.value

    assertThat(csv).contains("Odometer")
    assertThat(csv).contains("80000")
    // The three aeroplane hour columns are what the logbook layout is; a car writes none of them.
    assertThat(csv).doesNotContain("Airframe Time")
    assertThat(csv).doesNotContain("Engine Time")
  }

  @Test
  fun aHomeGetsNoMeterColumnAtAll() = runTest {
    // Home declares no meters (§4.4). A "0.0 hrs" column would be exactly the failure that warns
    // about — a number that looks like data and is not.
    val log = MaintenanceLog(id = "log-1", work_description = "Gutters cleaned")
    val csv = entries(home(), CanonicalTemplates.HOME, listOf(log))
      .entries.first { it.key.endsWith(HOME_WORK_TABLE) }.value
    val header = csv.lineSequence()
      .first()

    assertThat(header).doesNotContain("hrs")
    assertThat(header).doesNotContain("Odometer")
    assertThat(csv).contains("Gutters cleaned")
  }

  @Test
  fun everyLogAppearsRatherThanBeingFiledByComponentType() = runTest {
    // The logbook layout files rows by ComponentType, which is COMPONENT_UNKNOWN on everything
    // outside aviation — so filtering by it here would silently drop every row.
    val logs = (1..3).map {
      MaintenanceLog(id = "log-$it", work_description = "Work $it")
    }
    val csv = entries(home(), CanonicalTemplates.HOME, logs)
      .entries.first { it.key.endsWith(HOME_WORK_TABLE) }.value

    assertThat(csv).contains("Work 1")
    assertThat(csv).contains("Work 2")
    assertThat(csv).contains("Work 3")
  }

  @Test
  fun identityComesFromTheTemplatesSpecFields() = runTest {
    val csv = entries(home(), CanonicalTemplates.HOME)
      .entries.first { it.key.endsWith("00_Home_Info.csv") }.value

    assertThat(csv).contains("Address")
    assertThat(csv).contains("655 Disko Drive")
    // Not the four aviation identity rows, which on a house were four blanks and no address.
    assertThat(csv).doesNotContain("Tail Number")
    assertThat(csv).doesNotContain("Serial Number")
  }

  @Test
  fun theUsersOwnFieldsAreExportedUnderTheirOwnLabels() = runTest {
    // A value the user can type and never see again is half a feature (#781). Unnamed custom specs
    // with a non-blank value export under a fallback label (#1472), while completely blank rows are
    // dropped.
    val thing = Thing(
      id = "custom-1",
      spec = listOf(
        Spec(key = "name", value_ = "Espresso Machine"),
        Spec(key = "custom_1", value_ = "7 Grains", label = "Water Hardness"),
        Spec(key = "custom_2", value_ = "Orphan", label = " "),
        Spec(key = "custom_3", value_ = " ", label = " "),
      ),
    )

    val allEntries = entries(thing, CanonicalTemplates.CUSTOM)
    val csv = allEntries.entries.first { it.key.endsWith("_Info.csv") }.value
    val pdfText = allEntries.entries.first { it.key.endsWith(".pdf") }.value

    assertThat(csv).contains("Water Hardness,7 Grains")
    assertThat(csv).contains("Detail 2,Orphan")
    assertThat(csv).doesNotContain("Detail 3")
    assertThat(pdfText).contains("(Water Hardness)")
    assertThat(pdfText).contains("(7 Grains)")
    assertThat(pdfText).contains("(Detail 2)")
    assertThat(pdfText).contains("(Orphan)")
    assertThat(pdfText).doesNotContain("(Detail 3)")
    // One Name row, not two: custom names itself through a declared field, so the Thing's own
    // name row would print the same string again.
    assertThat(
      csv.lines()
        .count { it.startsWith("Name,") }).isEqualTo(1)
  }

  @Test
  fun anAeroplaneStillGetsThePaperLogbook() = runTest {
    // The guarantee that makes the rest of this safe: the logbook renderer is untouched.
    val plane = Thing(
      id = "plane-1",
      spec = listOf(
        Spec(key = "tail_number", value_ = "N12345"),
        Spec(key = "make", value_ = "Cessna"),
        Spec(key = "model", value_ = "172"),
      ),
    )
    val csv = paths(plane, AirplaneTemplate.TEMPLATE, emptyList())
      .map { it.substringAfterLast('/') }
      .filter { it.endsWith(".csv") }

    assertThat(csv).containsExactly(
      "00_Thing_Info.csv",
      "01_Airframe.csv",
      "02_Engine_Unknown.csv",
      "03_Propeller_Unknown.csv",
      "10_Tasks.csv",
      "11_Squawks.csv",
      "20_Technicians.csv",
    )
  }

  @Test
  fun theWorkTableColumnsAreTheTemplatesWords() = runTest {
    val car = entries(
      car(),
      CanonicalTemplates.AUTOMOTIVE,
      listOf(MaintenanceLog(id = "l"))
    )
      .entries.first { it.key.endsWith("01_Service_Records.csv") }.value
      .lineSequence()
      .first()

    assertThat(car).isEqualTo(
      "Date,Odometer (mi),Work Description,Services Completed,Reference Numbers," +
        "Issues Addressed,Mechanic,Cert Type,Cert #,Attachments"
    )
  }

  @Test
  fun aReferenceNumberColumnOnlyAppearsWhereComplianceDoes() = runTest {
    // An AD or a service bulletin. A preset with compliance off has no field that fills one, so
    // the column could only ever be empty — the same rule as the Component column.
    suspend fun header(thing: Thing, template: ThingTemplate, table: String) =
      entries(thing, template, listOf(MaintenanceLog(id = "l")))
        .entries.first { it.key.endsWith(table) }.value.lineSequence()
        .first()

    assertThat(
      header(
        car(),
        CanonicalTemplates.AUTOMOTIVE,
        "01_Service_Records.csv"
      )
    )
      .contains("Reference Numbers")
    assertThat(header(home(), CanonicalTemplates.HOME, HOME_WORK_TABLE))
      .doesNotContain("Reference Numbers")
  }

  @Test
  fun meterHeadersKeepTheAuthoredUnitCasing() = runTest {
    // meterUnit upper-cases for value cells ("5000 MI"); a column header reads as shouting.
    val bike = entries(
      Thing(id = "b-1", name = "Commuter"),
      CanonicalTemplates.BIKE,
      listOf(MaintenanceLog(id = "l")),
    ).entries.first { it.key.endsWith("01_Service_Records.csv") }.value.lineSequence()
      .first()

    assertThat(bike).contains("Distance (mi)")
    assertThat(bike).contains("Ride Hours (hrs)")
    assertThat(bike).doesNotContain("(MI)")
  }

  @Test
  fun theFolderIsNamedAfterTheThingNotItsGeneratedId() = runTest {
    // A car exported as "y8WPyMmKR7Pz6HyVm5L3_Kuat_X675": the folder was tail number, make and
    // model read off the aviation spec keys, so anything else fell through to the random id.
    val folder = folder(
      Thing(id = "y8WPyMmKR7Pz6HyVm5L3", name = "Kuat X675"),
      CanonicalTemplates.AUTOMOTIVE,
    )

    assertThat(folder).startsWith("Kuat_X675")
    assertThat(folder).doesNotContain("y8WPyMmKR7Pz6HyVm5L3")
  }

  @Test
  fun anAeroplaneFolderIsUnchangedAndLosesItsDoubleUnderscore() = runTest {
    val cessna = Thing(
      id = "p1",
      spec = listOf(
        Spec(key = "tail_number", value_ = "N12345"),
        Spec(key = "make", value_ = "Cessna"),
        Spec(key = "model", value_ = "172"),
      ),
    )
    assertThat(
      folder(
        cessna,
        AirplaneTemplate.TEMPLATE
      )
    ).isEqualTo("N12345_Cessna_172")

    // A blank make used to leave "N1234X__Volar_T2i" — an empty segment between two separators.
    val noMake = Thing(
      id = "p2",
      spec = listOf(
        Spec(key = "tail_number", value_ = "N1234X"),
        Spec(key = "model", value_ = "Volar T2i"),
      ),
    )
    assertThat(folder(noMake, AirplaneTemplate.TEMPLATE)).doesNotContain("__")
  }

  @Test
  fun genericInfoAndPdfSummaryPreserveMultiMeterFallbackManualReadingsAndExtraKeys() =
    runTest {
      val bike = Thing(
        id = "bike-1",
        name = "Trek Checkpoint",
        components = listOf(
          Component(slot_key = "drivetrain", make = "SRAM"),
          Component(slot_key = "wheel", make = "Bontrager"),
        ),
      )
      val log1 = MaintenanceLog(
        id = "b-1",
        timestamp = WireInstant.parse("2026-05-01T00:00:00Z"),
        readings_saved_at = WireInstant.parse("2026-05-01T10:00:00Z"),
        readings = listOf(
          MeterReading(meter_key = MeterKeys.ODOMETER, value_ = 1200.0),
          MeterReading(meter_key = MeterKeys.RIDE_HOURS, value_ = 85.5),
          MeterReading(meter_key = "cadence_hours", value_ = 40.0),
        ),
        work_description = "Chain wax",
      )
      // Latest log omits ride_hours.
      val log2 = MaintenanceLog(
        id = "b-2",
        timestamp = WireInstant.parse("2026-05-15T00:00:00Z"),
        readings_saved_at = WireInstant.parse("2026-05-15T14:00:00Z"),
        readings = listOf(
          MeterReading(meter_key = MeterKeys.ODOMETER, value_ = 1350.0),
        ),
        work_description = "Tubeless refresh",
      )
      val manual = ManualMeterReading(
        reading = MeterReading(meter_key = MeterKeys.RIDE_HOURS, value_ = 94.0),
        set_at = WireInstant.parse("2026-05-19T09:00:00Z"),
      )
      val openIssue = Squawk(id = "bsq-1", title = "Rotor rub")

      val allEntries = entries(
        thing = bike,
        template = CanonicalTemplates.BIKE,
        logs = listOf(log1, log2),
        manualReadings = listOf(manual),
        squawks = listOf(openIssue),
      )
      val infoCsv =
        allEntries.entries.first { it.key.endsWith("00_Bike_Info.csv") }.value
      val logsCsv =
        allEntries.entries.first { it.key.endsWith("01_Service_Records.csv") }.value
      val pdfText = allEntries.entries.first { it.key.endsWith(".pdf") }.value

      assertThat(infoCsv).contains("Current Distance,1350 mi")
      assertThat(infoCsv).contains("Current Ride Hours,\"94.0 hrs (manual, 2026-05-19)\"")
      assertThat(infoCsv).contains("Current Cadence Hours,40.0 hrs")

      assertThat(logsCsv).contains("Cadence Hours (hrs)")
      assertThat(logsCsv).contains("40.0 hrs")

      assertThat(pdfText).contains("(Summary)")
      assertThat(pdfText).contains("(Parts)")
      assertThat(pdfText).contains("(2)")
      assertThat(pdfText).contains("(Current Distance)")
      assertThat(pdfText).contains("(1350 mi)")
      assertThat(pdfText).contains("(Current Ride Hours)")
      assertThat(pdfText).contains("(94.0 hrs \\(manual, 2026-05-19\\))")
      assertThat(pdfText).contains("(Current Cadence Hours)")
      assertThat(pdfText).contains("(40.0 hrs)")
      assertThat(pdfText).contains("(Total Service Records)")
      assertThat(pdfText).contains("(Total Issues)")
      assertThat(pdfText).contains("(Open Issues)")
    }

  @Test
  fun homePdfSummaryShowsTotalsWithoutMetersOrComponents() = runTest {
    val homePdf = entries(
      thing = home(),
      template = CanonicalTemplates.HOME,
      logs = listOf(MaintenanceLog(id = "h-1", work_description = "Gutters")),
      squawks = listOf(Squawk(id = "hs-1", title = "Deck bolt")),
    ).entries.first { it.key.endsWith(".pdf") }.value

    assertThat(homePdf).contains("(Summary)")
    assertThat(homePdf).contains("(Total Work Logs)")
    assertThat(homePdf).contains("(Total Attention Items)")
    assertThat(homePdf).contains("(Open Attention Items)")
    assertThat(homePdf).doesNotContain("(Parts)")
    assertThat(homePdf).doesNotContain("(Current ")
  }

  @Test
  fun twinPropulsionBoatWithLabeledUnitsExportsPerComponentSummaryAndColumns() =
    runTest {
      val boat = Thing(
        id = "boat-twin-1",
        name = "Sea Ray 350",
        components = listOf(
          Component(
            id = "prop-port",
            slot_key = "propulsion",
            label = "Port",
            make = "MerCruiser",
            model = "6.2L",
            serial = "MC-PORT",
          ),
          Component(
            id = "prop-stbd",
            slot_key = "propulsion",
            label = "Starboard",
            make = "MerCruiser",
            model = "6.2L",
            serial = "MC-STBD",
          ),
        ),
      )
      val log1 = MaintenanceLog(
        id = "b-log-1",
        timestamp = WireInstant.parse("2026-05-01T00:00:00Z"),
        readings_saved_at = WireInstant.parse("2026-05-01T10:00:00Z"),
        readings = listOf(
          MeterReading(
            meter_key = MeterKeys.ENGINE_HOURS,
            component_id = "prop-port",
            value_ = 412.5
          ),
          MeterReading(
            meter_key = MeterKeys.ENGINE_HOURS,
            component_id = "prop-stbd",
            value_ = 415.0
          ),
        ),
        work_description = "Twin 100-hr service",
      )
      val manualStbd = ManualMeterReading(
        reading = MeterReading(
          meter_key = MeterKeys.ENGINE_HOURS,
          component_id = "prop-stbd",
          value_ = 420.5,
        ),
        set_at = WireInstant.parse("2026-05-19T08:00:00Z"),
      )

      val allEntries = entries(
        thing = boat,
        template = CanonicalTemplates.BOAT,
        logs = listOf(log1),
        manualReadings = listOf(manualStbd),
      )
      val infoCsv =
        allEntries.entries.first { it.key.endsWith("00_Boat_Info.csv") }.value
      val logsCsv =
        allEntries.entries.first { it.key.endsWith("01_Service_Records.csv") }.value
      val pdfText = allEntries.entries.first { it.key.endsWith(".pdf") }.value

      assertThat(infoCsv).contains("Current Engine Hours - Port,412.5 hrs")
      assertThat(infoCsv).contains("Current Engine Hours - Starboard,\"420.5 hrs (manual, 2026-05-19)\"")

      assertThat(logsCsv.lineSequence().first()).startsWith(
        "Date,Engine Hours - Port (hrs),Engine Hours - Starboard (hrs),Work Description"
      )
      assertThat(logsCsv).contains("2026-05-01,412.5 hrs,415.0 hrs,Twin 100-hr service")

      assertThat(pdfText).contains("(Current Engine Hours - Port)")
      assertThat(pdfText).contains("(412.5 hrs)")
      assertThat(pdfText).contains("(Current Engine Hours -)")
      assertThat(pdfText).contains("(Starboard)")
      assertThat(pdfText).contains("(420.5 hrs \\(manual, 2026-05-19\\))")
      assertThat(pdfText).contains("(Port)")
      assertThat(pdfText).contains("(Hours -)")
    }

  @Test
  fun twinPropulsionBoatWithUnlabeledUnitsFallsBackToSerialAttributionAndOrdinalLabels() =
    runTest {
      val boat = Thing(
        id = "boat-twin-serial",
        name = "Grady-White",
        components = listOf(
          Component(slot_key = "propulsion", make = "Yamaha", serial = "OB-1"),
          Component(slot_key = "propulsion", make = "Yamaha", serial = "OB-2"),
        ),
      )
      val logPort = MaintenanceLog(
        id = "ob-1",
        component_serial = "OB-1",
        timestamp = WireInstant.parse("2026-05-02T00:00:00Z"),
        readings = listOf(
          MeterReading(
            meter_key = MeterKeys.ENGINE_HOURS,
            value_ = 110.0
          )
        ),
        work_description = "Lower unit gear oil",
      )
      val logStbd = MaintenanceLog(
        id = "ob-2",
        component_serial = "OB-2",
        timestamp = WireInstant.parse("2026-05-03T00:00:00Z"),
        readings = listOf(
          MeterReading(
            meter_key = MeterKeys.ENGINE_HOURS,
            value_ = 125.0
          )
        ),
        work_description = "Impeller replacement",
      )

      val allEntries = entries(
        thing = boat,
        template = CanonicalTemplates.BOAT,
        logs = listOf(logPort, logStbd),
      )
      val infoCsv =
        allEntries.entries.first { it.key.endsWith("00_Boat_Info.csv") }.value
      val logsCsv =
        allEntries.entries.first { it.key.endsWith("01_Service_Records.csv") }.value

      assertThat(infoCsv).contains("Current Engine Hours - Propulsion 1,110.0 hrs")
      assertThat(infoCsv).contains("Current Engine Hours - Propulsion 2,125.0 hrs")
      assertThat(logsCsv.lineSequence().first()).startsWith(
        "Date,Engine Hours - Propulsion 1 (hrs),Engine Hours - Propulsion 2 (hrs),Work Description"
      )
    }

  @Test
  fun singleAndUnattributedBoatPreserveCleanSingleEngineHoursOutput() =
    runTest {
      val singleBoat = Thing(
        id = "boat-single",
        name = "Boston Whaler",
        components = listOf(
          Component(
            id = "prop-1",
            slot_key = "propulsion",
            serial = "OB-SINGLE"
          )
        ),
      )
      val singleLog = MaintenanceLog(
        id = "s-1",
        timestamp = WireInstant.parse("2026-05-04T00:00:00Z"),
        readings = listOf(
          MeterReading(
            meter_key = MeterKeys.ENGINE_HOURS,
            component_id = "prop-1",
            value_ = 88.0
          ),
        ),
        work_description = "Oil change",
      )
      val singleEntries = entries(
        thing = singleBoat,
        template = CanonicalTemplates.BOAT,
        logs = listOf(singleLog),
      )
      val singleInfo =
        singleEntries.entries.first { it.key.endsWith("00_Boat_Info.csv") }.value
      val singleLogs =
        singleEntries.entries.first { it.key.endsWith("01_Service_Records.csv") }.value
      assertThat(singleInfo).contains("Current Engine Hours,88.0 hrs")
      assertThat(singleInfo).doesNotContain("Propulsion 1")
      assertThat(
        singleLogs.lineSequence().first()
      ).startsWith("Date,Engine Hours (hrs),Work Description")

      val unattributedTwin = Thing(
        id = "boat-twin-unattr",
        name = "Catalina",
        components = listOf(
          Component(id = "prop-1", slot_key = "propulsion", serial = "OB-A"),
          Component(id = "prop-2", slot_key = "propulsion", serial = "OB-B"),
        ),
      )
      val unattributedLog = MaintenanceLog(
        id = "u-1",
        timestamp = WireInstant.parse("2026-05-04T00:00:00Z"),
        readings = listOf(
          MeterReading(
            meter_key = MeterKeys.ENGINE_HOURS,
            value_ = 95.0
          )
        ),
        work_description = "General check",
      )
      val twinUnattrEntries = entries(
        thing = unattributedTwin,
        template = CanonicalTemplates.BOAT,
        logs = listOf(unattributedLog),
      )
      val twinUnattrInfo =
        twinUnattrEntries.entries.first { it.key.endsWith("00_Boat_Info.csv") }.value
      val twinUnattrLogs =
        twinUnattrEntries.entries.first { it.key.endsWith("01_Service_Records.csv") }.value
      assertThat(twinUnattrInfo).contains("Current Engine Hours,95.0 hrs")
      assertThat(twinUnattrInfo).doesNotContain("Propulsion 1")
      assertThat(twinUnattrLogs.lineSequence().first()).startsWith(
        "Date,Engine Hours (hrs),Work Description"
      )
    }

  @Test
  fun carExportsComponentsAndSpecsAcrossCsvXlsxAndPdf() = runTest {
    val vehicle = car().copy(
      components = listOf(
        // Entered out of order; export should sort tires by template chipOrder.
        Component(
          slot_key = "tire",
          make = "Michelin",
          model = "Compact Spare",
          spec = listOf(
            Spec(key = "position", value_ = "Spare"),
            Spec(key = "psi", value_ = "60"),
          ),
        ),
        Component(
          slot_key = "tire",
          make = "Michelin",
          model = "Pilot Sport 4",
          spec = listOf(
            Spec(key = "position", value_ = "Rear Right"),
            Spec(key = "psi", value_ = "33"),
          ),
        ),
        Component(
          slot_key = "tire",
          make = "Michelin",
          model = "Pilot Sport 4",
          spec = listOf(
            Spec(key = "position", value_ = "Front Left"),
            Spec(key = "psi", value_ = "35"),
          ),
        ),
        Component(
          slot_key = "tire",
          make = "Michelin",
          model = "Pilot Sport 4",
          spec = listOf(
            Spec(key = "position", value_ = "Rear Left"),
            Spec(key = "psi", value_ = "33"),
          ),
        ),
        Component(
          slot_key = "tire",
          make = "Michelin",
          model = "Pilot Sport 4",
          spec = listOf(
            Spec(key = "position", value_ = "Front Right"),
            Spec(key = "psi", value_ = "35"),
          ),
        ),
        Component(
          slot_key = "engine",
          make = "Honda",
          model = "K20C2",
          serial = "ENG-CIVIC-1",
          spec = listOf(
            Spec(key = "displacement", value_ = "2.0L", label = "Displacement"),
          ),
        ),
      ),
    )

    val allRaw = rawEntries(vehicle, CanonicalTemplates.AUTOMOTIVE)
    val componentsCsv =
      allRaw.entries.first { it.key.endsWith("00b_Components.csv") }.value.decodeToString()
    val workbookEntries = readZipEntries(
      allRaw.entries.first { it.key.endsWith(".xlsx") }.value
    )
    val pdfText = allRaw.entries.first { it.key.endsWith(".pdf") }.value.decodeToString()

    val lines = componentsCsv.trimEnd().lines()
    assertThat(lines[0]).isEqualTo("Slot,Name,Make,Model,Serial,Position,Normal PSI,Displacement")
    assertThat(lines[1]).isEqualTo("Engine,Engine,Honda,K20C2,ENG-CIVIC-1,,,2.0L")
    assertThat(lines[2]).isEqualTo("Tire,Front Left,Michelin,Pilot Sport 4,,Front Left,35,")
    assertThat(lines[3]).isEqualTo("Tire,Front Right,Michelin,Pilot Sport 4,,Front Right,35,")
    assertThat(lines[4]).isEqualTo("Tire,Rear Left,Michelin,Pilot Sport 4,,Rear Left,33,")
    assertThat(lines[5]).isEqualTo("Tire,Rear Right,Michelin,Pilot Sport 4,,Rear Right,33,")
    assertThat(lines[6]).isEqualTo("Tire,Spare,Michelin,Compact Spare,,Spare,60,")

    assertThat(workbookEntries["xl/workbook.xml"]).contains("<sheet name=\"00b Components\"")
    val workbookText = workbookEntries.values.joinToString("\n")
    assertThat(workbookText).contains("Front Left")
    assertThat(workbookText).contains("ENG-CIVIC-1")
    assertThat(workbookText).contains("60")

    assertThat(pdfText).contains("(Engine)")
    assertThat(pdfText).contains("(Displacement)")
    assertThat(pdfText).contains("(2.0L)")
    assertThat(pdfText).contains("(Front Left Tire)")
    assertThat(pdfText).contains("(Front Right Tire)")
    assertThat(pdfText).contains("(Rear Left Tire)")
    assertThat(pdfText).contains("(Rear Right Tire)")
    assertThat(pdfText).contains("(Spare Tire)")
    assertThat(pdfText).contains("(Normal PSI)")
    assertThat(pdfText).contains("(35)")
    assertThat(pdfText).contains("(60)")
    val frontLeftIndex = pdfText.indexOf("(Front Left Tire)")
    val rearRightIndex = pdfText.indexOf("(Rear Right Tire)")
    val spareIndex = pdfText.indexOf("(Spare Tire)")
    assertThat(frontLeftIndex).isLessThan(rearRightIndex)
    assertThat(rearRightIndex).isLessThan(spareIndex)
    val spareSection = pdfText.substring(spareIndex)
    assertThat(spareSection.substringBefore("Compact Spare")).doesNotContain("(Serial)")
  }

  @Test
  fun boatExportsAllFourComponentSlotsAcrossCsvXlsxAndPdf() = runTest {
    val boat = Thing(
      id = "boat-all-slots",
      name = "Sea Ray 350",
      components = listOf(
        Component(
          slot_key = "propulsion",
          label = "Port",
          make = "MerCruiser",
          model = "6.2L",
          serial = "MC-PORT",
        ),
        Component(
          slot_key = "propulsion",
          label = "Starboard",
          make = "MerCruiser",
          model = "6.2L",
          serial = "MC-STBD",
        ),
        Component(
          slot_key = "electrical_safety",
          label = "VHF Radio",
          make = "Garmin",
          model = "VHF 215",
          serial = "GAR-215",
        ),
        Component(
          slot_key = "electrical_safety",
          label = "EPIRB",
          make = "ACR",
          model = "GlobalFix",
          serial = "ACR-99",
        ),
        Component(
          slot_key = "steering",
          make = "SeaStar",
          model = "Hydraulic",
          serial = "SS-1",
        ),
        Component(
          slot_key = "rigging",
          make = "Selden",
          model = "Mast",
          serial = "SEL-7",
        ),
      ),
    )

    val allRaw = rawEntries(boat, CanonicalTemplates.BOAT)
    val componentsCsv =
      allRaw.entries.first { it.key.endsWith("00b_Components.csv") }.value.decodeToString()
    val workbookEntries = readZipEntries(
      allRaw.entries.first { it.key.endsWith(".xlsx") }.value
    )
    val pdfText = allRaw.entries.first { it.key.endsWith(".pdf") }.value.decodeToString()

    assertThat(componentsCsv).contains("Slot,Name,Make,Model,Serial")
    assertThat(componentsCsv).contains("Propulsion,Port,MerCruiser,6.2L,MC-PORT")
    assertThat(componentsCsv).contains("Propulsion,Starboard,MerCruiser,6.2L,MC-STBD")
    assertThat(componentsCsv).contains("Electrical & Safety,VHF Radio,Garmin,VHF 215,GAR-215")
    assertThat(componentsCsv).contains("Electrical & Safety,EPIRB,ACR,GlobalFix,ACR-99")
    assertThat(componentsCsv).contains("Steering,Steering,SeaStar,Hydraulic,SS-1")
    assertThat(componentsCsv).contains("Rigging,Rigging,Selden,Mast,SEL-7")

    assertThat(workbookEntries["xl/workbook.xml"]).contains("<sheet name=\"00b Components\"")
    val workbookText = workbookEntries.values.joinToString("\n")
    assertThat(workbookText).contains("VHF Radio")
    assertThat(workbookText).contains("Selden")

    assertThat(pdfText).contains("(Port \\(Propulsion\\))")
    assertThat(pdfText).contains("(Starboard \\(Propulsion\\))")
    assertThat(pdfText).contains("(VHF Radio \\(Electrical & Safety\\))")
    assertThat(pdfText).contains("(EPIRB \\(Electrical & Safety\\))")
    assertThat(pdfText).contains("(Steering)")
    assertThat(pdfText).contains("(Rigging)")
  }

  @Test
  fun bikeExportsDrivetrainAndChipOrderedWheelsWithPsiAcrossCsvXlsxAndPdf() = runTest {
    val bike = Thing(
      id = "bike-all-parts",
      name = "Trek Checkpoint",
      components = listOf(
        Component(
          slot_key = "wheel",
          make = "Bontrager",
          model = "Paradigm",
          spec = listOf(
            Spec(key = "position", value_ = "Rear"),
            Spec(key = "psi", value_ = "42"),
          ),
        ),
        Component(
          slot_key = "wheel",
          make = "Bontrager",
          model = "Paradigm",
          spec = listOf(
            Spec(key = "position", value_ = "Front"),
            Spec(key = "psi", value_ = "40"),
          ),
        ),
        Component(
          slot_key = "drivetrain",
          make = "Shimano",
          model = "GRX 810",
          serial = "GRX-123",
        ),
      ),
    )

    val allRaw = rawEntries(bike, CanonicalTemplates.BIKE)
    val componentsCsv =
      allRaw.entries.first { it.key.endsWith("00b_Components.csv") }.value.decodeToString()
    val workbookEntries = readZipEntries(
      allRaw.entries.first { it.key.endsWith(".xlsx") }.value
    )
    val pdfText = allRaw.entries.first { it.key.endsWith(".pdf") }.value.decodeToString()

    val lines = componentsCsv.trimEnd().lines()
    assertThat(lines[0]).isEqualTo("Slot,Name,Make,Model,Serial,Position,Normal PSI")
    assertThat(lines[1]).isEqualTo("Drivetrain,Drivetrain,Shimano,GRX 810,GRX-123,,")
    assertThat(lines[2]).isEqualTo("Wheel,Front,Bontrager,Paradigm,,Front,40")
    assertThat(lines[3]).isEqualTo("Wheel,Rear,Bontrager,Paradigm,,Rear,42")

    assertThat(workbookEntries["xl/workbook.xml"]).contains("<sheet name=\"00b Components\"")
    assertThat(pdfText).contains("(Drivetrain)")
    assertThat(pdfText).contains("(Front Wheel)")
    assertThat(pdfText).contains("(Rear Wheel)")
    assertThat(pdfText.indexOf("(Front Wheel)")).isLessThan(pdfText.indexOf("(Rear Wheel)"))
    assertThat(pdfText).contains("(40)")
    assertThat(pdfText).contains("(42)")
  }

  @Test
  fun genericComponentsWalkNestedChildrenAndSkipWhenDisabledOrEmpty() = runTest {
    val nestedTemplate = ThingTemplate(
      id = "custom_machine",
      display_name = "Machine",
      capabilities = Capabilities(
        components = true,
        export_layout = ExportLayout.EXPORT_LAYOUT_GENERIC,
      ),
      component_slots = listOf(
        ComponentSlot(
          slot_key = "assembly",
          label = "Assembly",
          children = listOf(
            ComponentSlot(
              slot_key = "bearing",
              label = "Bearing",
              repeatable = true,
              spec_fields = emptyList(),
            )
          ),
        )
      ),
    )
    val machine = Thing(
      id = "machine-1",
      name = "CNC Mill",
      components = listOf(
        Component(
          slot_key = "assembly",
          label = "Spindle",
          make = "Haas",
          model = "HS-1",
          serial = "SP-01",
          children = listOf(
            Component(
              slot_key = "bearing",
              label = "Upper Ceramic",
              make = "SKF",
              model = "7014C",
              serial = "SKF-9",
            )
          ),
        )
      ),
    )

    val nestedEntries = entries(machine, nestedTemplate)
    val nestedComponentsCsv =
      nestedEntries.entries.first { it.key.endsWith("00b_Components.csv") }.value
    val nestedPdf = nestedEntries.entries.first { it.key.endsWith(".pdf") }.value

    assertThat(nestedComponentsCsv).contains("Slot,Name,Parent,Make,Model,Serial")
    assertThat(nestedComponentsCsv).contains("Assembly,Spindle,,Haas,HS-1,SP-01")
    assertThat(nestedComponentsCsv).contains("Bearing,Upper Ceramic,Spindle,SKF,7014C,SKF-9")
    assertThat(nestedPdf).contains("(Spindle \\(Assembly\\))")
    assertThat(nestedPdf).contains("(Upper Ceramic \\(Bearing\\))")
    assertThat(nestedPdf).contains("(Parent)")
    assertThat(nestedPdf).contains("(Spindle)")

    // Skip when components capability is false (Home) or no components exist (empty Car).
    val homeRaw = rawEntries(
      home().copy(components = listOf(Component(slot_key = "extra", make = "Ignored"))),
      CanonicalTemplates.HOME,
    )
    assertThat(homeRaw.keys.none { it.endsWith("00b_Components.csv") }).isTrue()
    val homeWorkbook = readZipEntries(homeRaw.entries.first { it.key.endsWith(".xlsx") }.value)
    assertThat(homeWorkbook["xl/workbook.xml"]).doesNotContain("00b Components")

    val emptyCarRaw = rawEntries(car(), CanonicalTemplates.AUTOMOTIVE)
    assertThat(emptyCarRaw.keys.none { it.endsWith("00b_Components.csv") }).isTrue()
    val emptyCarWorkbook =
      readZipEntries(emptyCarRaw.entries.first { it.key.endsWith(".xlsx") }.value)
    assertThat(emptyCarWorkbook["xl/workbook.xml"]).doesNotContain("00b Components")
  }

  @Test
  fun capabilityGatingAndLexiconLabelsApplyAcrossAllSixTemplatesWithoutAviationLeakage() =
    runTest {
      val aogSquawk = Squawk(
        id = "sq-aog",
        title = "Critical item",
        priority = SquawkPriority.SQUAWK_PRIORITY_AOG,
      )
      val carTasks = listOf(
        MaintenanceTask(
          id = "car-recall",
          title = "Takata Airbag",
          type = ComplianceType.COMPLIANCE_TYPE_AIRWORTHINESS_DIRECTIVE,
          reference_number = "NHTSA-24V-1",
          compliance_authority = "NHTSA",
        ),
        MaintenanceTask(
          id = "car-tsb",
          title = "ECU Update",
          type = ComplianceType.COMPLIANCE_TYPE_SERVICE_BULLETIN,
        ),
        MaintenanceTask(
          id = "car-oil",
          title = "Oil Change",
          type = ComplianceType.COMPLIANCE_TYPE_ROUTINE_INSPECTION,
        ),
      )
      val aseTech = Technician(
        id = "tech-ase",
        name = "Alex",
        certifications = listOf(Certification(type = "ase", number = "ASE-77")),
      )
      val carEntries = entries(
        thing = car(),
        template = CanonicalTemplates.AUTOMOTIVE,
        logs = listOf(MaintenanceLog(id = "cl-1", technician_id = aseTech.id)),
        squawks = listOf(aogSquawk),
        tasks = carTasks,
        techniciansById = mapOf(aseTech.id to aseTech),
      )
      val carServicesCsv =
        carEntries.entries.first { it.key.endsWith("10_Services.csv") }.value
      val carRecordsCsv =
        carEntries.entries.first { it.key.endsWith("01_Service_Records.csv") }.value
      val carIssuesCsv =
        carEntries.entries.first { it.key.endsWith("11_Issues.csv") }.value
      val carMechanicsCsv =
        carEntries.entries.first { it.key.endsWith("20_Mechanics.csv") }.value

      assertThat(carServicesCsv.lineSequence().first()).isEqualTo(
        "Title,Status,Type,Reference #,Authority,Schedule,Last Complied - Date," +
          "Last Complied - Meter,Next Due - Date,Next Due - Meter,One-Time,Notes,Service Details," +
          "Attachments"
      )
      assertThat(carServicesCsv).contains("Safety recall")
      assertThat(carServicesCsv).contains("Technical Service Bulletin")
      assertThat(carServicesCsv).contains(",Service,")
      assertThat(carServicesCsv).doesNotContain("Airworthiness Directive")
      assertThat(carServicesCsv).doesNotContain("Routine Inspection")
      assertThat(carServicesCsv).doesNotContain("Task Details")
      assertThat(carRecordsCsv).contains("Cert Type,Cert #,Attachments")
      assertThat(carRecordsCsv).contains("ASE Certified,ASE-77")
      assertThat(carMechanicsCsv).contains("Name,Cert Type,Cert #,Cert Expiration")
      assertThat(carIssuesCsv).contains(",Down,")
      assertThat(carIssuesCsv).doesNotContain(",AOG,")

      // Boat: compliance=false, meters=true, certifications=ABYC, down_status="DIW".
      val boatEntries = entries(
        thing = Thing(id = "boat-1", name = "Cruiser"),
        template = CanonicalTemplates.BOAT,
        logs = listOf(MaintenanceLog(id = "bl-1")),
        squawks = listOf(aogSquawk),
        tasks = listOf(MaintenanceTask(id = "bt-1", title = "Impeller")),
      )
      val boatServicesCsv =
        boatEntries.entries.first { it.key.endsWith("10_Services.csv") }.value
      val boatIssuesCsv =
        boatEntries.entries.first { it.key.endsWith("11_Issues.csv") }.value
      val boatRecordsCsv =
        boatEntries.entries.first { it.key.endsWith("01_Service_Records.csv") }.value
      assertThat(boatServicesCsv.lineSequence().first()).isEqualTo(
        "Title,Status,Schedule,Last Complied - Date,Last Complied - Meter,Next Due - Date," +
          "Next Due - Meter,One-Time,Notes,Attachments"
      )
      assertThat(boatIssuesCsv).contains(",DIW,")
      assertThat(boatIssuesCsv).doesNotContain(",AOG,")
      assertThat(boatRecordsCsv).contains("Mechanic,Cert Type,Cert #,Attachments")

      // Bike: compliance=false, meters=true, certifications=empty, down_status="Down".
      val bikeEntries = entries(
        thing = Thing(id = "bike-1", name = "Gravel"),
        template = CanonicalTemplates.BIKE,
        logs = listOf(MaintenanceLog(id = "bkl-1")),
        squawks = listOf(aogSquawk),
        tasks = listOf(MaintenanceTask(id = "bkt-1", title = "Chain wax")),
        techniciansById = mapOf("t-plain" to Technician(id = "t-plain", name = "Sam")),
      )
      val bikeServicesCsv =
        bikeEntries.entries.first { it.key.endsWith("10_Services.csv") }.value
      val bikeRecordsCsv =
        bikeEntries.entries.first { it.key.endsWith("01_Service_Records.csv") }.value
      val bikePeopleCsv =
        bikeEntries.entries.first { it.key.endsWith("20_People.csv") }.value
      val bikeIssuesCsv =
        bikeEntries.entries.first { it.key.endsWith("11_Issues.csv") }.value
      assertThat(bikeServicesCsv.lineSequence().first()).isEqualTo(
        "Title,Status,Schedule,Last Complied - Date,Last Complied - Meter,Next Due - Date," +
          "Next Due - Meter,One-Time,Notes,Attachments"
      )
      assertThat(bikeRecordsCsv).doesNotContain("Cert Type")
      assertThat(bikePeopleCsv.trimEnd().lines()).containsExactly("Name", "Sam").inOrder()
      assertThat(bikeIssuesCsv).contains(",Down,")

      // Home: compliance=false, meters=false, certifications=4 home trades, down_status="Urgent".
      val homeEntries = entries(
        thing = home(),
        template = CanonicalTemplates.HOME,
        logs = listOf(MaintenanceLog(id = "hl-1")),
        squawks = listOf(aogSquawk),
        tasks = listOf(MaintenanceTask(id = "ht-1", title = "Flush water heater")),
      )
      val homeTasksCsv =
        homeEntries.entries.first { it.key.endsWith("10_Maintenance_Tasks.csv") }.value
      val homeIssuesCsv =
        homeEntries.entries.first { it.key.endsWith("11_Attention_Items.csv") }.value
      val homeLogsCsv =
        homeEntries.entries.first { it.key.endsWith("01_Work_Logs.csv") }.value
      assertThat(homeTasksCsv.lineSequence().first()).isEqualTo(
        "Title,Status,Schedule,Last Complied - Date,Next Due - Date,One-Time,Notes,Attachments"
      )
      assertThat(homeIssuesCsv).contains(",Urgent,")
      assertThat(homeIssuesCsv).doesNotContain(",AOG,")
      assertThat(homeLogsCsv).contains("Person,Cert Type,Cert #,Attachments")

      // Custom: compliance=false, meters=false, certifications=empty, down_status="Down".
      val customEntries = entries(
        thing = Thing(id = "custom-1", spec = listOf(Spec(key = "name", value_ = "Espresso"))),
        template = CanonicalTemplates.CUSTOM,
        logs = listOf(MaintenanceLog(id = "cul-1")),
        squawks = listOf(aogSquawk),
        tasks = listOf(MaintenanceTask(id = "cut-1", title = "Descale")),
        techniciansById = mapOf("t-plain" to Technician(id = "t-plain", name = "Pat")),
      )
      val customTasksCsv =
        customEntries.entries.first { it.key.endsWith("10_Tasks.csv") }.value
      val customLogsCsv =
        customEntries.entries.first { it.key.endsWith("01_Logs.csv") }.value
      val customPeopleCsv =
        customEntries.entries.first { it.key.endsWith("20_People.csv") }.value
      val customIssuesCsv =
        customEntries.entries.first { it.key.endsWith("11_Issues.csv") }.value
      assertThat(customTasksCsv.lineSequence().first()).isEqualTo(
        "Title,Status,Schedule,Last Complied - Date,Next Due - Date,One-Time,Notes,Attachments"
      )
      assertThat(customLogsCsv).doesNotContain("Cert Type")
      assertThat(customPeopleCsv.trimEnd().lines()).containsExactly("Name", "Pat").inOrder()
      assertThat(customIssuesCsv).contains(",Down,")

      // Airplane (template-less legacy): retains aviation compliance, meters, certs, and AOG.
      val airplane = Thing(
        id = "plane-legacy",
        spec = listOf(
          Spec(key = "tail_number", value_ = "N12345"),
          Spec(key = "make", value_ = "Cessna"),
          Spec(key = "model", value_ = "172"),
        ),
      )
      val planeBundle = ThingBundle(
        thing = airplane,
        logs = emptyList(),
        tasks = listOf(
          MaintenanceTask(
            id = "ad-1",
            title = "Seat Track AD",
            type = ComplianceType.COMPLIANCE_TYPE_AIRWORTHINESS_DIRECTIVE,
          )
        ),
        dueByTaskId = emptyMap(),
        lastCompliedByTaskId = emptyMap(),
        squawks = listOf(aogSquawk),
        tasksById = emptyMap(),
        squawksById = mapOf(aogSquawk.id to aogSquawk),
        techniciansById = emptyMap(),
      )
      val planeEntries = LogbookExportArchiveBuilder(
        templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      ).buildEntries(
        request = ExportRequest(
          thingIds = listOf(ThingId(airplane.id)),
          dateRange = ExportDateRange.AllTime,
          includeOpenSquawks = true,
        ),
        bundles = listOf(planeBundle),
        attachmentManifests = emptyMap(),
        generatedAt = LocalDateTime(2026, 5, 19, 14, 45),
        timeZone = TimeZone.UTC,
      ).associate { it.path to it.bytes.decodeToString() }
      val planeTasksCsv =
        planeEntries.entries.first { it.key.endsWith("10_Tasks.csv") }.value
      val planeSquawksCsv =
        planeEntries.entries.first { it.key.endsWith("11_Squawks.csv") }.value
      assertThat(planeTasksCsv).contains("Airworthiness Directive")
      assertThat(planeTasksCsv).contains("Task Details")
      assertThat(planeSquawksCsv).contains(",AOG,")
    }

  @Test
  fun legacyNonBlankComplianceMeterAndCertDataStillSurfacesWhenTemplateCapabilitiesAreOff() =
    runTest {
      val legacyTask = MaintenanceTask(
        id = "legacy-home-task",
        title = "Boiler Recall",
        type = ComplianceType.COMPLIANCE_TYPE_AIRWORTHINESS_DIRECTIVE,
        reference_number = "REC-42",
        compliance_authority = "CPSC",
        compliance_details = "Replace valve",
        rules = listOf(
          InspectionRule(
            meter_rule = MeterRule(
              meter_key = MeterKeys.ODOMETER,
              interval = 100f,
            )
          )
        ),
      )
      val legacyLog = MaintenanceLog(
        id = "legacy-log",
        inspection_ids = listOf(legacyTask.id),
        readings = listOf(MeterReading(meter_key = MeterKeys.ODOMETER, value_ = 123.0)),
      )
      val legacyHome = entries(
        thing = home(),
        template = CanonicalTemplates.HOME,
        logs = listOf(legacyLog),
        tasks = listOf(legacyTask),
        dueByTaskId = mapOf(
          legacyTask.id to DueMetadata(
            nextDueEngine = 200f,
            nextDueMeterKey = MeterKeys.ODOMETER,
          )
        ),
        lastCompliedByTaskId = mapOf(legacyTask.id to legacyLog),
      )
      val homeTasksCsv =
        legacyHome.entries.first { it.key.endsWith("10_Maintenance_Tasks.csv") }.value
      val homeLogsCsv =
        legacyHome.entries.first { it.key.endsWith("01_Work_Logs.csv") }.value

      assertThat(homeTasksCsv.lineSequence().first()).isEqualTo(
        "Title,Status,Type,Reference #,Authority,Schedule,Last Complied - Date," +
          "Last Complied - Meter,Next Due - Date,Next Due - Meter,One-Time,Notes," +
          "Maintenance Task Details,Attachments"
      )
      assertThat(homeTasksCsv).contains("Mandatory")
      assertThat(homeTasksCsv).contains("REC-42")
      assertThat(homeTasksCsv).contains("CPSC")
      assertThat(homeTasksCsv).contains("Replace valve")
      assertThat(homeLogsCsv).contains("Reference Numbers")

      // Bike technician with a recorded certification still surfaces cert columns.
      val certifiedPerson = Technician(
        id = "bike-cert-tech",
        name = "Morgan",
        certifications = listOf(Certification(label = "Shimano Tech", number = "ST-9")),
      )
      val bikeWithCert = entries(
        thing = Thing(id = "bike-cert", name = "Road"),
        template = CanonicalTemplates.BIKE,
        logs = listOf(MaintenanceLog(id = "bcl-1", technician_id = certifiedPerson.id)),
        techniciansById = mapOf(certifiedPerson.id to certifiedPerson),
      )
      assertThat(
        bikeWithCert.entries.first { it.key.endsWith("01_Service_Records.csv") }.value
      ).contains("Shimano Tech,ST-9")
      assertThat(
        bikeWithCert.entries.first { it.key.endsWith("20_People.csv") }.value
      ).contains("Name,Cert Type,Cert #,Cert Expiration")
    }

  @Test
  fun genericExportsIncludeTemplateMetadataAlignedPdfTitleAndDeduplicatedPersonCards() =
    runTest {
      val aseMechanic = Technician(
        id = "tech-ase",
        name = "Alex Rivera",
        certifications = listOf(Certification(type = "ase", number = "ASE-77")),
      )
      val plainShop = Technician(id = "tech-shop", name = "Corner Garage")
      val carRaw = rawEntries(
        thing = car(),
        template = CanonicalTemplates.AUTOMOTIVE,
        logs = listOf(MaintenanceLog(id = "cl-1", technician_id = aseMechanic.id)),
        techniciansById = mapOf(
          aseMechanic.id to aseMechanic,
          plainShop.id to plainShop,
        ),
      )
      val carInfoCsv =
        carRaw.entries.first { it.key.endsWith("00_Vehicle_Info.csv") }.value.decodeToString()
      val carPdfText = carRaw.entries.first { it.key.endsWith(".pdf") }.value.decodeToString()

      assertThat(carInfoCsv).contains("Category,Automotive")
      assertThat(carInfoCsv).contains(
        "Template Version,automotive v${CanonicalTemplates.AUTOMOTIVE.version}"
      )
      assertThat(carPdfText).contains("(Honda Civic)")
      assertThat(carPdfText).contains("(1LGBH41JXMN491470 \\267 SquawkIt vehicle export PDF)")
      assertThat(carPdfText).contains("(Category)")
      assertThat(carPdfText).contains("(Automotive)")
      assertThat(carPdfText).contains("(Template Version)")
      assertThat(carPdfText).contains("(automotive v${CanonicalTemplates.AUTOMOTIVE.version})")

      // Technician cards use the person's name as the card title without duplicating a Name row.
      val mechanicsSection = carPdfText.substringAfter("(Mechanics) Tj")
      assertThat(mechanicsSection).contains("(Alex Rivera)")
      assertThat(mechanicsSection).contains("(Corner Garage)")
      assertThat(mechanicsSection).contains("(ASE Certified)")
      assertThat(mechanicsSection).doesNotContain("(Name)")

      // Custom preset carries Category / Template Version across CSV, XLSX, and PDF.
      val customRaw = rawEntries(
        thing = Thing(id = "custom-meta", spec = listOf(Spec(key = "name", value_ = "Roaster"))),
        template = CanonicalTemplates.CUSTOM,
      )
      val customInfoCsv =
        customRaw.entries.first { it.key.endsWith("00_Thing_Info.csv") }.value.decodeToString()
      val customWorkbook = readZipEntries(
        customRaw.entries.first { it.key.endsWith(".xlsx") }.value
      )
      val customPdfText = customRaw.entries.first { it.key.endsWith(".pdf") }.value.decodeToString()
      assertThat(customInfoCsv).contains("Category,Custom")
      assertThat(customInfoCsv).contains(
        "Template Version,custom v${CanonicalTemplates.CUSTOM.version}"
      )
      val workbookText = customWorkbook.values.joinToString("\n")
      assertThat(workbookText).contains("Category")
      assertThat(workbookText).contains("custom v${CanonicalTemplates.CUSTOM.version}")
      assertThat(customPdfText).contains("(Custom)")
      assertThat(customPdfText).contains("(custom v${CanonicalTemplates.CUSTOM.version})")
    }

  @Test
  fun readmeAdaptsScopeFolderNamesTabsMetersAndSelectedFormatsAcrossAllCategories() = runTest {
    val homeReadme = entries(home(), CanonicalTemplates.HOME).getValue("README.txt")
    assertThat(homeReadme).startsWith("SquawkIt Maintenance Export")
    assertThat(homeReadme).contains("Scope:     Lake house")
    assertThat(homeReadme).contains("Inside each home folder:")
    assertThat(homeReadme).contains("csv/00_Home_Info.csv")
    assertThat(homeReadme).contains("Tabs: Home Info -> Work Logs -> Maintenance Tasks -> Attention Items -> People")
    assertThat(homeReadme.lowercase()).doesNotContain("aircraft")
    assertThat(homeReadme).doesNotContain("00_Aircraft_Info.csv")
    assertThat(homeReadme).doesNotContain("decimal hours")

    val customThing = Thing(
      id = "custom-readme",
      spec = listOf(Spec(key = "name", value_ = "Espresso Machine")),
    )
    val customReadme = entries(customThing, CanonicalTemplates.CUSTOM).getValue("README.txt")
    assertThat(customReadme).contains("Scope:     Espresso Machine")
    assertThat(customReadme).contains("Inside each thing folder:")
    assertThat(customReadme).contains("csv/00_Thing_Info.csv")
    assertThat(customReadme).contains("Tabs: Thing Info -> Logs -> Tasks -> Issues -> People")
    assertThat(customReadme.lowercase()).doesNotContain("aircraft")
    assertThat(customReadme).doesNotContain("decimal hours")

    val carWithEngine = car().copy(
      components = listOf(Component(slot_key = "engine", make = "Honda", model = "K20C2")),
    )
    val carReadme = entries(carWithEngine, CanonicalTemplates.AUTOMOTIVE).getValue("README.txt")
    assertThat(carReadme).contains("Scope:     Honda Civic (1LGBH41JXMN491470)")
    assertThat(carReadme).contains("Inside each vehicle folder:")
    assertThat(carReadme).contains("csv/00_Vehicle_Info.csv")
    assertThat(carReadme).contains(
      "Tabs: Vehicle Info -> Components -> Service Records -> Services -> Issues -> Mechanics"
    )
    assertThat(carReadme).contains("Meter readings include their template units (Odometer in mi).")
    assertThat(carReadme.lowercase()).doesNotContain("aircraft")
    assertThat(carReadme).doesNotContain("00_Aircraft_Info.csv")
    assertThat(carReadme).doesNotContain("decimal hours")

    val plane = Thing(
      id = "plane-readme",
      spec = listOf(
        Spec(key = "tail_number", value_ = "N12345"),
        Spec(key = "make", value_ = "Cessna"),
        Spec(key = "model", value_ = "172"),
      ),
    )
    val planeReadme = entries(plane, AirplaneTemplate.TEMPLATE).getValue("README.txt")
    assertThat(planeReadme).startsWith("SquawkIt Logbook Export")
    assertThat(planeReadme).contains("Scope:     N12345 (Cessna 172)")
    assertThat(planeReadme).contains("Inside each aircraft folder:")
    assertThat(planeReadme).contains("csv/00_Thing_Info.csv")
    assertThat(planeReadme).contains(
      "Tabs: Thing Info -> Airframe -> Engine Unknown -> Prop Unknown -> Tasks -> Squawks -> Technicians"
    )
    assertThat(planeReadme).contains("decimal hours (1247.3, not 1247:18)")
    assertThat(planeReadme).doesNotContain("00_Aircraft_Info.csv")

    // Mixed multi-category archive (Airplane + Car + Home)
    val mixedBundles = listOf(
      ThingBundle(
        thing = ThingInflater.inflate(plane, AirplaneTemplate.TEMPLATE),
        logs = emptyList(),
        tasks = emptyList(),
        dueByTaskId = emptyMap(),
        lastCompliedByTaskId = emptyMap(),
        squawks = emptyList(),
        tasksById = emptyMap(),
        squawksById = emptyMap(),
        techniciansById = emptyMap(),
      ),
      ThingBundle(
        thing = ThingInflater.inflate(car(), CanonicalTemplates.AUTOMOTIVE),
        logs = emptyList(),
        tasks = emptyList(),
        dueByTaskId = emptyMap(),
        lastCompliedByTaskId = emptyMap(),
        squawks = emptyList(),
        tasksById = emptyMap(),
        squawksById = emptyMap(),
        techniciansById = emptyMap(),
      ),
      ThingBundle(
        thing = ThingInflater.inflate(home(), CanonicalTemplates.HOME),
        logs = emptyList(),
        tasks = emptyList(),
        dueByTaskId = emptyMap(),
        lastCompliedByTaskId = emptyMap(),
        squawks = emptyList(),
        tasksById = emptyMap(),
        squawksById = emptyMap(),
        techniciansById = emptyMap(),
      ),
    )
    val mixedReadme = LogbookExportArchiveBuilder(
      templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      appVersion = "SquawkIt 1.0 (364)",
    ).buildEntries(
      request = ExportRequest(
        thingIds = mixedBundles.map { ThingId(it.thing.id) },
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
      ),
      bundles = mixedBundles,
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 19, 14, 45),
      timeZone = TimeZone.UTC,
    ).first { it.path == "README.txt" }.bytes.decodeToString()

    assertThat(mixedReadme).contains("Scope:     3 items")
    assertThat(mixedReadme).contains("Inside each item folder:")
    assertThat(mixedReadme).contains("- N12345_Cessna_172/ (Airplane)")
    assertThat(mixedReadme).contains("- Honda_Civic_1LGBH41JXMN491470/ (Automotive)")
    assertThat(mixedReadme).contains("- Lake_house/ (Home)")
    assertThat(mixedReadme).contains("`csv/00_*_Info.csv`")
    assertThat(mixedReadme).contains("decimal hours for aircraft logbooks; Odometer in mi")

    // Format subset filtering: CSV-only vs PDF-only
    val csvOnlyReadme = entries(
      car(),
      CanonicalTemplates.AUTOMOTIVE,
      formats = setOf(ExportFormat.CSV),
    ).getValue("README.txt")
    assertThat(csvOnlyReadme).contains("Formats:   CSV")
    assertThat(csvOnlyReadme).contains("How to import CSV files into Google Sheets")
    assertThat(csvOnlyReadme).contains("CSV and attachments stay together.")
    assertThat(csvOnlyReadme).doesNotContain("PDF")
    assertThat(csvOnlyReadme).doesNotContain("XLSX")
    assertThat(csvOnlyReadme).doesNotContain(".xlsx")

    val pdfOnlyReadme = entries(
      home(),
      CanonicalTemplates.HOME,
      formats = setOf(ExportFormat.PDF),
    ).getValue("README.txt")
    assertThat(pdfOnlyReadme).contains("Formats:   PDF")
    assertThat(pdfOnlyReadme).contains("PDF reference")
    assertThat(pdfOnlyReadme).contains("Exported files")
    assertThat(pdfOnlyReadme).contains("PDF and attachments stay together.")
    assertThat(pdfOnlyReadme).doesNotContain("CSV")
    assertThat(pdfOnlyReadme).doesNotContain("XLSX")
    assertThat(pdfOnlyReadme).doesNotContain(".xlsx")
    assertThat(pdfOnlyReadme).doesNotContain("sheets.google.com")
  }

  @Test
  fun genericServicesAndIssuesExportAttachmentsAndOpenPageAcrossCsvXlsxAndPdf() = runTest {
    val fileReceipt = Attachment(
      id = "rec111",
      name = "Receipt.jpg",
      type = AttachmentType.ATTACHMENT_TYPE_IMAGE,
      open_page = 0,
    )
    val manualPdf = Attachment(
      id = "man222",
      name = "Owner_Manual.pdf",
      type = AttachmentType.ATTACHMENT_TYPE_PDF,
      open_page = 118,
    )
    val recallLink = Attachment(
      id = "lnk333",
      name = "NHTSA Recall",
      type = AttachmentType.ATTACHMENT_TYPE_LINK,
      url = "https://nhtsa.gov/recall/123",
    )
    val dataLog = Attachment(
      id = "dlg444",
      name = "OBD Trace",
      type = AttachmentType.ATTACHMENT_TYPE_DATA_LOG,
      data_log_id = DataLogId("dl-car-1"),
    )

    val vehicle = car()
    val bundle = ThingBundle(
      thing = ThingInflater.inflate(vehicle, CanonicalTemplates.AUTOMOTIVE),
      logs = listOf(
        MaintenanceLog(
          id = "car-log-att",
          work_description = "Brake flush",
          attachments = listOf(fileReceipt, dataLog),
        )
      ),
      tasks = listOf(
        MaintenanceTask(
          id = "car-task-att",
          title = "Brake Pad Inspection",
          attachments = listOf(manualPdf, recallLink),
        )
      ),
      dueByTaskId = emptyMap(),
      lastCompliedByTaskId = emptyMap(),
      squawks = listOf(
        Squawk(
          id = "car-sq-att",
          title = "Front rotor vibration",
          attachments = listOf(fileReceipt, recallLink),
        )
      ),
      tasksById = emptyMap(),
      squawksById = emptyMap(),
      techniciansById = emptyMap(),
      dataLogDurationsById = mapOf("dl-car-1" to 420),
    )
    val manifest = AttachmentExportManifest(
      byAttachmentId = mapOf(
        fileReceipt.id to AttachmentExportPayload(
          attachmentId = fileReceipt.id,
          relativePath = "attachments/rec1_Receipt.jpg",
          bytes = "jpg".encodeToByteArray(),
        ),
        manualPdf.id to AttachmentExportPayload(
          attachmentId = manualPdf.id,
          relativePath = "attachments/man2_Owner_Manual.pdf",
          bytes = "pdf".encodeToByteArray(),
        ),
      ),
      notes = emptyList(),
    )

    val built = LogbookExportArchiveBuilder(
      templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      appVersion = "SquawkIt 1.0 (364)",
    ).buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(vehicle.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
      ),
      bundles = listOf(bundle),
      attachmentManifests = mapOf(vehicle.id to manifest),
      generatedAt = LocalDateTime(2026, 5, 19, 14, 45),
      timeZone = TimeZone.UTC,
    ).associateBy { it.path }

    val logsCsv = built.entries.first { it.key.endsWith("01_Service_Records.csv") }.value.bytes.decodeToString()
    val servicesCsv = built.entries.first { it.key.endsWith("10_Services.csv") }.value.bytes.decodeToString()
    val issuesCsv = built.entries.first { it.key.endsWith("11_Issues.csv") }.value.bytes.decodeToString()
    val workbookText = readZipEntries(
      built.entries.first { it.key.endsWith(".xlsx") }.value.bytes
    ).values.joinToString("\n")
    val pdfText = built.entries.first { it.key.endsWith(".pdf") }.value.bytes.decodeToString()

    assertThat(logsCsv).contains("Receipt.jpg -> attachments/rec1_Receipt.jpg")
    assertThat(logsCsv).contains("OBD Trace (data log, 7m 00s)")
    assertThat(logsCsv).doesNotContain("(p. 0)")

    assertThat(servicesCsv.lineSequence().first()).endsWith(",Attachments")
    assertThat(servicesCsv).contains("Owner_Manual.pdf (p. 118) -> attachments/man2_Owner_Manual.pdf")
    assertThat(servicesCsv).contains("NHTSA Recall -> https://nhtsa.gov/recall/123")

    assertThat(issuesCsv.lineSequence().first()).endsWith(",Attachments")
    assertThat(issuesCsv).contains("Receipt.jpg -> attachments/rec1_Receipt.jpg")
    assertThat(issuesCsv).contains("NHTSA Recall -> https://nhtsa.gov/recall/123")

    assertThat(workbookText).contains("Owner_Manual.pdf (p. 118) -&gt; attachments/man2_Owner_Manual.pdf")
    assertThat(workbookText).contains("NHTSA Recall -&gt; https://nhtsa.gov/recall/123")

    assertThat(pdfText).contains("Owner_Manual.pdf \\(p.")
    assertThat(pdfText).contains("118\\) ->")
    assertThat(pdfText).contains("https://nhtsa.gov/recall/123")
  }

  @Test
  fun bikeAndHomeExportMultiMeterTargetsPrimaryFallbackAndScheduleQualifiersAcrossFormats() =
    runTest {
      val multiMeterBikeTask = MaintenanceTask(
        id = "bike-drivetrain",
        title = "Drivetrain Service",
        rules = listOf(
          InspectionRule(meter_rule = MeterRule(meter_key = MeterKeys.ODOMETER, interval = 500f)),
          InspectionRule(meter_rule = MeterRule(meter_key = MeterKeys.RIDE_HOURS, interval = 50f)),
        ),
        origin = TaskOrigin(
          kind = TaskOriginKind.TASK_ORIGIN_KIND_PRE_CURATED,
          source_kind = TaskSourceKind.TASK_SOURCE_KIND_COMMON_PRACTICE,
        ),
      )
      val calendarOnlyBikeTask = MaintenanceTask(
        id = "bike-anniv",
        title = "Frame Inspection",
        rules = listOf(
          InspectionRule(
            time_rule = TimeRule(interval_months = 12, due_on_anniversary = true)
          )
        ),
      )
      val bikeLog = MaintenanceLog(
        id = "bike-log-1",
        timestamp = WireInstant.parse("2026-04-01T00:00:00Z"),
        inspection_ids = listOf(multiMeterBikeTask.id, calendarOnlyBikeTask.id),
        readings = listOf(
          MeterReading(meter_key = MeterKeys.ODOMETER, value_ = 1200.0),
          MeterReading(meter_key = MeterKeys.RIDE_HOURS, value_ = 85.0),
        ),
      )
      val bikeRaw = rawEntries(
        thing = Thing(id = "bike-multi", name = "Gravel"),
        template = CanonicalTemplates.BIKE,
        logs = listOf(bikeLog),
        tasks = listOf(multiMeterBikeTask, calendarOnlyBikeTask),
        lastCompliedByTaskId = mapOf(
          multiMeterBikeTask.id to bikeLog,
          calendarOnlyBikeTask.id to bikeLog,
        ),
        dueByTaskId = mapOf(
          multiMeterBikeTask.id to DueMetadata(
            nextDueEngine = 135f,
            nextDueMeterKey = MeterKeys.RIDE_HOURS,
            nextDueMeters = listOf(
              DueMeterTarget(MeterKeys.ODOMETER, 1700f),
              DueMeterTarget(MeterKeys.RIDE_HOURS, 135f),
            ),
            status = DueStatus.NORMAL,
          ),
          calendarOnlyBikeTask.id to DueMetadata(
            nextDueDate = LocalDate(2027, 4, 1),
            status = DueStatus.NORMAL,
          ),
        ),
      )
      val bikeServicesCsv =
        bikeRaw.entries.first { it.key.endsWith("10_Services.csv") }.value.decodeToString()
      val bikeWorkbook =
        readZipEntries(bikeRaw.entries.first { it.key.endsWith(".xlsx") }.value).values.joinToString("\n")
      val bikePdf = bikeRaw.entries.first { it.key.endsWith(".pdf") }.value.decodeToString()

      // Multi-meter rules emit both odometer and ride_hours targets across lines.
      assertThat(bikeServicesCsv).contains("1200 mi\n85.0 hrs")
      assertThat(bikeServicesCsv).contains("1700 mi\n135.0 hrs")
      // Calendar-only task falls back to Bike's primary meter (odometer), not engine_hours.
      assertThat(bikeServicesCsv).contains(",2026-04-01,1200 mi,2027-04-01,")
      assertThat(bikeServicesCsv).contains("Every 12 months (anniversary)")
      assertThat(bikeServicesCsv).contains("Common practice")
      assertThat(bikeServicesCsv).doesNotContain("Curated")
      assertThat(bikeWorkbook).contains("1700 mi\n135.0 hrs")
      assertThat(bikePdf).contains("(1700 mi)")
      assertThat(bikePdf).contains("(135.0 hrs)")
      assertThat(bikePdf).contains("(Source)")

      // Home seasonal rule with day_of_month renders ordinal day in 10_Maintenance_Tasks.csv and PDF.
      val homeSeasonalTask = MaintenanceTask(
        id = "home-gutters",
        title = "Clean Gutters",
        rules = listOf(
          InspectionRule(seasonal_rule = SeasonalRule(months = listOf(4, 10), day_of_month = 15))
        ),
      )
      val homeEntries = entries(
        thing = home(),
        template = CanonicalTemplates.HOME,
        tasks = listOf(homeSeasonalTask),
        dueByTaskId = mapOf(
          homeSeasonalTask.id to DueMetadata(
            nextDueDate = LocalDate(2026, 10, 15),
            status = DueStatus.NORMAL,
          )
        ),
      )
      val homeTasksCsv =
        homeEntries.entries.first { it.key.endsWith("10_Maintenance_Tasks.csv") }.value
      assertThat(homeTasksCsv).contains("Every April & October (15th)")
    }

  @Test
  fun genericTechniciansExportMultiCertRolesAndLinkedProfileAcrossCsvXlsxAndPdf() = runTest {
    val linkedMechanic = Technician(
      id = "car-linked",
      name = "Alex Rivera",
      source_uid = "uid-collab-secret",
      certifications = listOf(
        Certification(type = "ase", number = "ASE-77"),
        Certification(type = "electrician", number = "EL-504"),
      ),
    )
    val manualGarage = Technician(id = "car-manual", name = "Corner Garage")
    val carRaw = rawEntries(
      thing = car(),
      template = CanonicalTemplates.AUTOMOTIVE,
      logs = listOf(MaintenanceLog(id = "cl-1", technician_id = linkedMechanic.id)),
      techniciansById = mapOf(
        linkedMechanic.id to linkedMechanic,
        manualGarage.id to manualGarage,
      ),
    )
    val carMechanicsCsv =
      carRaw.entries.first { it.key.endsWith("20_Mechanics.csv") }.value.decodeToString()
    val carWorkbook =
      readZipEntries(carRaw.entries.first { it.key.endsWith(".xlsx") }.value).values.joinToString("\n")
    val carPdfText = carRaw.entries.first { it.key.endsWith(".pdf") }.value.decodeToString()

    assertThat(carMechanicsCsv.lineSequence().first())
      .isEqualTo("Name,Cert Type,Cert #,Cert Expiration,Roles,Profile")
    assertThat(carMechanicsCsv).contains("\"Automotive, Home\",Linked account")
    assertThat(carMechanicsCsv).contains("Corner Garage,,,,,Manual")
    assertThat(carMechanicsCsv).doesNotContain("uid-collab-secret")

    assertThat(carWorkbook).contains("Roles")
    assertThat(carWorkbook).contains("Profile")
    assertThat(carWorkbook).contains("Automotive, Home")
    assertThat(carWorkbook).doesNotContain("uid-collab-secret")

    val mechanicsSection = carPdfText.substringAfter("(Mechanics) Tj")
    assertThat(mechanicsSection).contains("(Roles)")
    assertThat(mechanicsSection).contains("(Profile)")
    assertThat(mechanicsSection).contains("(Automotive, Home)")
    assertThat(mechanicsSection).contains("(Linked account)")
    assertThat(mechanicsSection).contains("(Manual)")
    assertThat(carPdfText).doesNotContain("uid-collab-secret")

    // Uncertified linked Bike collaborator gets Profile column without empty Cert columns or Roles.
    val linkedBuddy = Technician(
      id = "bike-linked",
      name = "Sam Buddy",
      source_uid = "uid-bike-buddy",
    )
    val bikeEntries = entries(
      thing = Thing(id = "bike-1", name = "Gravel"),
      template = CanonicalTemplates.BIKE,
      logs = listOf(MaintenanceLog(id = "bkl-1", technician_id = linkedBuddy.id)),
      techniciansById = mapOf(linkedBuddy.id to linkedBuddy),
    )
    val bikePeopleCsv =
      bikeEntries.entries.first { it.key.endsWith("20_People.csv") }.value
    assertThat(bikePeopleCsv.trimEnd().lines())
      .containsExactly("Name,Profile", "Sam Buddy,Linked account")
      .inOrder()
  }

  @Test
  fun genericExportCommentsUsesTemplateLexiconParentTypesAndOmitsWhenEmpty() = runTest {
    val carService = MaintenanceTask(id = "car-svc", title = "Brake Fluid Flush")
    val carIssue = Squawk(id = "car-iss", title = "Front clunk")
    val carBundle = ThingBundle(
      thing = ThingInflater.inflate(car(), CanonicalTemplates.AUTOMOTIVE),
      logs = emptyList(),
      tasks = listOf(carService),
      dueByTaskId = emptyMap(),
      lastCompliedByTaskId = emptyMap(),
      squawks = listOf(carIssue),
      tasksById = mapOf(carService.id to carService),
      squawksById = mapOf(carIssue.id to carIssue),
      techniciansById = emptyMap(),
      comments = listOf(
        Comment(
          id = "cc-1",
          parent_id = carService.id,
          parent_type = CommentParentType.COMMENT_PARENT_TYPE_MAINTENANCE_TASK,
          text = "Using DOT 4 fluid",
          author_name = "Alex Rivera",
          created_at = WireInstant.parse("2025-06-01T00:00:00Z"),
        ),
        Comment(
          id = "cc-2",
          parent_id = carIssue.id,
          parent_type = CommentParentType.COMMENT_PARENT_TYPE_SQUAWK,
          text = "Sway bar bushing worn",
          author_name = "Corner Garage",
          created_at = WireInstant.parse("2025-06-03T00:00:00Z"),
        ),
      ),
    )
    val builder = LogbookExportArchiveBuilder(
      templateRegistry = BakedInTemplateRegistry(appVersionCode = Int.MAX_VALUE),
      appVersion = "SquawkIt 1.0 (1)",
    )
    val carRaw = builder.buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(carBundle.thing.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
      ),
      bundles = listOf(carBundle),
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 20, 10, 0),
      timeZone = TimeZone.UTC,
    ).associateBy { it.path }

    val carCommentsCsv =
      requireNotNull(carRaw.entries.first { it.key.endsWith("12_Comments.csv") }.value.bytes.decodeToString())
    val carWorkbook =
      readZipEntries(carRaw.entries.first { it.key.endsWith(".xlsx") }.value.bytes).values.joinToString("\n")
    val carPdf = carRaw.entries.first { it.key.endsWith(".pdf") }.value.bytes.decodeToString()
    val carReadme = requireNotNull(carRaw["README.txt"]?.bytes?.decodeToString())

    assertThat(carCommentsCsv).contains("Service,Brake Fluid Flush,2025-06-01,Alex Rivera,,Using DOT 4 fluid")
    assertThat(carCommentsCsv).contains("Issue,Front clunk,2025-06-03,Corner Garage,,Sway bar bushing worn")
    assertThat(carWorkbook).contains("12 Comments")
    assertThat(carPdf).contains("(12 Comments)")
    assertThat(carPdf).contains("Using DOT 4 fluid")
    assertThat(carReadme).contains("Comments")

    val homeTask = MaintenanceTask(id = "home-t", title = "Clean Gutters")
    val homeIssue = Squawk(id = "home-s", title = "Roof drip")
    val homeBundle = ThingBundle(
      thing = ThingInflater.inflate(home(), CanonicalTemplates.HOME),
      logs = emptyList(),
      tasks = listOf(homeTask),
      dueByTaskId = emptyMap(),
      lastCompliedByTaskId = emptyMap(),
      squawks = listOf(homeIssue),
      tasksById = mapOf(homeTask.id to homeTask),
      squawksById = mapOf(homeIssue.id to homeIssue),
      techniciansById = emptyMap(),
      comments = listOf(
        Comment(
          id = "hc-1",
          parent_id = homeTask.id,
          parent_type = CommentParentType.COMMENT_PARENT_TYPE_MAINTENANCE_TASK,
          text = "Cleared downspout",
          author_name = "Pat",
          created_at = WireInstant.parse("2025-10-15T00:00:00Z"),
        ),
        Comment(
          id = "hc-2",
          parent_id = homeIssue.id,
          parent_type = CommentParentType.COMMENT_PARENT_TYPE_SQUAWK,
          text = "Flashing inspected",
          author_name = "Pat",
          created_at = WireInstant.parse("2025-10-16T00:00:00Z"),
        ),
      ),
    )
    val homeRaw = builder.buildEntries(
      request = ExportRequest(
        thingIds = listOf(ThingId(homeBundle.thing.id)),
        dateRange = ExportDateRange.AllTime,
        includeOpenSquawks = true,
      ),
      bundles = listOf(homeBundle),
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 20, 10, 0),
      timeZone = TimeZone.UTC,
    ).associateBy { it.path }
    val homeCommentsCsv =
      requireNotNull(homeRaw.entries.first { it.key.endsWith("12_Comments.csv") }.value.bytes.decodeToString())
    assertThat(homeCommentsCsv).contains("Maintenance Task,Clean Gutters")
    assertThat(homeCommentsCsv).contains("Attention Item,Roof drip")

    val carNoComments = entries(car(), CanonicalTemplates.AUTOMOTIVE)
    assertThat(carNoComments.keys.none { it.endsWith("12_Comments.csv") }).isTrue()
  }

}
