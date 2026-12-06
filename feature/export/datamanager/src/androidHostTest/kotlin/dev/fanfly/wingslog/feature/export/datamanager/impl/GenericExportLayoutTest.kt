package dev.fanfly.wingslog.feature.export.datamanager.impl

import com.google.common.truth.Truth.assertThat
import dev.fanfly.wingslog.core.template.MeterKeys
import dev.fanfly.wingslog.core.template.ThingInflater
import dev.fanfly.wingslog.core.template.canonical.AirplaneTemplate
import dev.fanfly.wingslog.core.template.canonical.CanonicalTemplates
import dev.fanfly.wingslog.core.template.impl.BakedInTemplateRegistry
import dev.fanfly.wingslog.feature.export.datamanager.ExportDateRange
import dev.fanfly.wingslog.feature.export.datamanager.ExportRequest
import dev.fanfly.wingslog.id.ThingId
import dev.fanfly.wingslog.thing.Component
import dev.fanfly.wingslog.thing.MaintenanceLog
import dev.fanfly.wingslog.thing.ManualMeterReading
import dev.fanfly.wingslog.thing.MeterReading
import dev.fanfly.wingslog.thing.Spec
import dev.fanfly.wingslog.thing.Squawk
import dev.fanfly.wingslog.thing.Thing
import dev.fanfly.wingslog.thing.ThingTemplate
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import org.junit.Test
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
  ): Map<String, String> {
    val bundle = ThingBundle(
      thing = ThingInflater.inflate(thing, template),
      logs = logs,
      tasks = emptyList(),
      dueByTaskId = emptyMap(),
      lastCompliedByTaskId = emptyMap(),
      squawks = squawks,
      tasksById = emptyMap(),
      squawksById = squawks.associateBy { it.id },
      techniciansById = emptyMap(),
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
      ),
      bundles = listOf(bundle),
      attachmentManifests = emptyMap(),
      generatedAt = LocalDateTime(2026, 5, 19, 14, 45),
      timeZone = TimeZone.UTC,
    )
      .associate { it.path to it.bytes.decodeToString() }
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
    // A value the user can type and never see again is half a feature (#781). The template
    // declares none of these, so walking spec_fields alone would drop them.
    val thing = Thing(
      id = "custom-1",
      spec = listOf(
        Spec(key = "name", value_ = "Espresso Machine"),
        Spec(key = "custom_1", value_ = "7 Grains", label = "Water Hardness"),
        // No label: nothing to print it under, so it is dropped rather than headed by a blank.
        Spec(key = "custom_2", value_ = "Orphan"),
      ),
    )

    val csv = entries(thing, CanonicalTemplates.CUSTOM)
      .entries.first { it.key.endsWith("_Info.csv") }.value

    assertThat(csv).contains("Water Hardness")
    assertThat(csv).contains("7 Grains")
    assertThat(csv).doesNotContain("Orphan")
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
        "Issues Addressed,Mechanic,Attachments"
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

}
