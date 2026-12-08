package dev.fanfly.wingslog.feature.export.datamanager.impl

import dev.fanfly.wingslog.core.datetime.formatDuration
import dev.fanfly.wingslog.core.datetime.toLocalDate
import dev.fanfly.wingslog.core.file.ZipEntryPayload
import dev.fanfly.wingslog.core.model.id.value
import dev.fanfly.wingslog.core.model.technician.resolvedCertifications
import dev.fanfly.wingslog.core.template.ComponentField
import dev.fanfly.wingslog.core.template.CurrentReading
import dev.fanfly.wingslog.core.template.FieldValue
import dev.fanfly.wingslog.core.template.GenericLexicon
import dev.fanfly.wingslog.core.template.LexiconFormatter
import dev.fanfly.wingslog.core.template.MeterKeys
import dev.fanfly.wingslog.core.template.SlotKeys
import dev.fanfly.wingslog.core.template.SpecKeys
import dev.fanfly.wingslog.core.template.TemplateRegistry
import dev.fanfly.wingslog.core.template.allComponentsInSlot
import dev.fanfly.wingslog.core.template.childInSlot
import dev.fanfly.wingslog.core.template.childrenInSlot
import dev.fanfly.wingslog.core.template.currentReadingStates
import dev.fanfly.wingslog.core.template.customSpecs
import dev.fanfly.wingslog.core.template.derivedRoles
import dev.fanfly.wingslog.core.template.displayLabel
import dev.fanfly.wingslog.core.template.displaySubtitle
import dev.fanfly.wingslog.core.template.forKey
import dev.fanfly.wingslog.core.template.formatMeterNumber
import dev.fanfly.wingslog.core.template.knownCertifications
import dev.fanfly.wingslog.core.template.meter
import dev.fanfly.wingslog.core.template.meterUnit
import dev.fanfly.wingslog.core.template.readingFor
import dev.fanfly.wingslog.core.template.specValue
import dev.fanfly.wingslog.core.template.usesComponentTypes
import dev.fanfly.wingslog.core.template.valueOf
import dev.fanfly.wingslog.datalog.DataLog
import dev.fanfly.wingslog.datalog.DataLogFormat
import dev.fanfly.wingslog.datalog.DataLogSeries
import dev.fanfly.wingslog.datalog.DataLogSeriesKind
import dev.fanfly.wingslog.feature.datalog.model.dataLogId
import dev.fanfly.wingslog.feature.export.datamanager.ExportDateRange
import dev.fanfly.wingslog.feature.export.datamanager.ExportFormat
import dev.fanfly.wingslog.feature.export.datamanager.ExportRequest
import dev.fanfly.wingslog.feature.sharing.model.ShareRole
import dev.fanfly.wingslog.feature.tasks.datamanager.forcedDueMeter
import dev.fanfly.wingslog.feature.tasks.datamanager.meterKeyFor
import dev.fanfly.wingslog.feature.tasks.model.DueMetadata
import dev.fanfly.wingslog.feature.tasks.model.DueStatus
import dev.fanfly.wingslog.task.ComplianceType
import dev.fanfly.wingslog.task.InspectionRule
import dev.fanfly.wingslog.task.MaintenanceTask
import dev.fanfly.wingslog.task.TaskOrigin
import dev.fanfly.wingslog.task.TaskSourceKind
import dev.fanfly.wingslog.thing.Attachment
import dev.fanfly.wingslog.thing.AttachmentType
import dev.fanfly.wingslog.thing.CertExpireLimit
import dev.fanfly.wingslog.thing.Certification
import dev.fanfly.wingslog.thing.Comment
import dev.fanfly.wingslog.thing.CommentParentType
import dev.fanfly.wingslog.thing.Component
import dev.fanfly.wingslog.thing.ComponentSlot
import dev.fanfly.wingslog.thing.ComponentType
import dev.fanfly.wingslog.thing.ExportLayout
import dev.fanfly.wingslog.thing.Lexicon
import dev.fanfly.wingslog.thing.MaintenanceLog
import dev.fanfly.wingslog.thing.Section
import dev.fanfly.wingslog.thing.Squawk
import dev.fanfly.wingslog.thing.SquawkDismissReason
import dev.fanfly.wingslog.thing.SquawkPriority
import dev.fanfly.wingslog.thing.Technician
import dev.fanfly.wingslog.thing.Thing
import dev.fanfly.wingslog.thing.ThingTemplate
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.Month
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import com.squareup.wire.Instant as WireInstant

/**
 * Builds the CSV entries that make up a SquawkIt logbook export archive.
 */
/**
 * The paper-logbook layout, which is aviation-only by design (`EXPORT_LAYOUT_LOGBOOK`) — it keeps
 * the airframe / engine / propeller hour concepts because that is what the columns are.
 *
 * It reaches them by meter key rather than by field, so a log that recorded only `readings` exports
 * the same numbers as one written before those existed (#761).
 */
class LogbookExportArchiveBuilder(
  /**
   * Resolves each Thing's words.
   *
   * Not read from the Thing's own DNA: [ThingInflater] strips the lexicon before storing, so
   * `thing.template.lexicon` is always null on anything loaded back — every generic table would be
   * named from the fallback vocabulary.
   */
  private val templateRegistry: TemplateRegistry,
  private val appVersion: String = GENERATED_EXPORT_APP_VERSION,
  private val readmeTemplate: String = GENERATED_EXPORT_README_TEMPLATE,
  private val xlsxWorkbookWriter: XlsxWorkbookWriter = XlsxWorkbookWriter(),
  private val thingPdfWriter: ThingPdfWriter = PdfExportWriter(),
  private val manifestWriter: ExportManifestWriter = ExportManifestWriter(),
) {

  /**
   * Creates all ZIP entry payloads for [bundles] using a root README and one directory per thing.
   */
  suspend fun buildEntries(
    request: ExportRequest,
    bundles: List<ThingBundle>,
    attachmentManifests: Map<String, AttachmentExportManifest> = emptyMap(),
    dataLogManifests: Map<String, DataLogExportManifest> = emptyMap(),
    generatedAt: LocalDateTime,
    timeZone: TimeZone,
  ): List<ZipEntryPayload> {
    val entries = mutableListOf<ZipEntryPayload>()
    val thingExports = bundles.map { bundle ->
      thingExport(
        request = request,
        rawBundle = bundle,
        attachments = attachmentManifests[bundle.thing.id]
          ?: AttachmentExportManifest(
            byAttachmentId = emptyMap(),
            notes = emptyList(),
          ),
        dataLogs = dataLogManifests[bundle.thing.id]
          ?: DataLogExportManifest(),
        generatedAt = generatedAt,
        timeZone = timeZone,
      )
    }
    // Falls back to all formats so callers that omit the field keep the original behaviour.
    val formats = request.formats.ifEmpty { ExportFormat.ALL }
    entries += textEntry(
      "README.txt",
      readme(
        thingExports = thingExports,
        formats = formats,
        request = request,
        generatedAt = generatedAt,
        timeZone = timeZone,
      ),
    )
    entries += textEntry(
      "manifest.json",
      manifestWriter.write(
        buildManifest(
          thingExports = thingExports,
          formats = formats,
          request = request,
          generatedAt = generatedAt,
          timeZone = timeZone,
        )
      ),
    )
    thingExports.forEach { export ->
      val thingFolder = export.bundle.thing.folderName()
      if (ExportFormat.CSV in formats) {
        export.tables.forEach { table ->
          entries += csvEntry(
            "$thingFolder/csv/${table.csvPath}",
            table.rows
          )
        }
      }
      if (ExportFormat.XLSX in formats) {
        entries += ZipEntryPayload(
          path = "$thingFolder/${
            workbookFileName(
              export.bundle,
              generatedAt.date
            )
          }",
          bytes = xlsxWorkbookWriter.write(export.tables.map {
            XlsxSheet(
              name = it.sheetName,
              rows = it.rows
            )
          }),
        )
      }
      if (ExportFormat.PDF in formats) {
        entries += ZipEntryPayload(
          path = "$thingFolder/${export.bundle.thing.folderName()}.pdf",
          bytes = thingPdfWriter.write(
            buildPdfDocument(
              export = export,
              request = request,
              generatedAt = generatedAt,
              timeZone = timeZone,
            )
          ),
        )
      }
      export.attachments.byAttachmentId.values.forEach { payload ->
        entries += ZipEntryPayload(
          path = "$thingFolder/${payload.relativePath}",
          bytes = payload.bytes,
        )
      }
      export.dataLogs.byDataLogId.values
        .distinctBy { it.relativePath }
        .forEach { payload ->
          entries += ZipEntryPayload(
            path = "$thingFolder/${payload.relativePath}",
            bytes = payload.bytes,
          )
        }
    }

    return entries
  }

  private fun thingExport(
    request: ExportRequest,
    rawBundle: ThingBundle,
    attachments: AttachmentExportManifest,
    dataLogs: DataLogExportManifest = DataLogExportManifest(),
    generatedAt: LocalDateTime,
    timeZone: TimeZone,
  ): ThingExport {
    val attributedLogs =
      attributeLogsToComponents(rawBundle.thing, rawBundle.logs)
    val bundle = rawBundle.copy(logs = attributedLogs)
    val currentReadings = bundle.resolvedCurrentReadingList(timeZone)
    if (!bundle.usesLogbookLayout()) {
      return ThingExport(
        bundle = bundle,
        attachments = attachments,
        dataLogs = dataLogs,
        sheetPrefix = "",
        tables = genericTables(
          bundle = bundle,
          request = request,
          attachments = attachments,
          dataLogs = dataLogs,
          currentReadings = currentReadings,
          generatedAt = generatedAt,
          timeZone = timeZone,
        ),
      )
    }
    val engines = resolvedSlotComponents(bundle.thing, SlotKeys.ENGINE)
    val propellers = resolvedSlotComponents(bundle.thing, SlotKeys.PROPELLER)
    val partitioned = partitionAirplaneLogs(bundle.logs, engines, propellers)
    return ThingExport(
      bundle = bundle,
      attachments = attachments,
      dataLogs = dataLogs,
      sheetPrefix = "",
      tables = buildList {
        add(
          LogbookExportTable(
            csvPath = "00_Thing_Info.csv",
            sheetName = "00 Thing Info",
            rows = thingInfoRows(
              bundle,
              request,
              currentReadings,
              generatedAt,
              timeZone
            ),
            includeInPdf = false,
          )
        )
        add(
          LogbookExportTable(
            csvPath = "01_Airframe.csv",
            sheetName = "01 Airframe",
            rows = airframeRows(
              bundle = bundle,
              attachments = attachments,
              logs = partitioned.airframeLogs,
              currentReadings = currentReadings,
              timeZone = timeZone,
            ),
          )
        )
        engines.forEachIndexed { index, engineEntry ->
          val engine = engineEntry.component
          val propeller = engine.childInSlot(SlotKeys.PROPELLER)
          val propEntry = propeller?.let { prop ->
            propellers.firstOrNull { it.component === prop }
          }
          add(
            LogbookExportTable(
              csvPath = engineCsvName(bundle.thing, index),
              sheetName = engineSheetName(bundle.thing, index),
              rows = engineRows(
                bundle = bundle,
                attachments = attachments,
                engine = engine,
                engineResolvedId = engineEntry.resolvedId,
                pairedPropResolvedId = propEntry?.resolvedId,
                index = index,
                logs = partitioned.engineLogsByIndex[index],
                timeZone = timeZone,
              ),
            )
          )
          add(
            LogbookExportTable(
              csvPath = propellerCsvName(bundle.thing, index),
              sheetName = propellerSheetName(bundle.thing, index),
              rows = propellerRows(
                bundle = bundle,
                attachments = attachments,
                propeller = propeller,
                propResolvedId = propEntry?.resolvedId,
                pairedEngineResolvedId = engineEntry.resolvedId,
                index = index,
                logs = partitioned.propellerLogsByIndex[index],
                timeZone = timeZone,
              ),
            )
          )
        }
        if (engines.isEmpty()) {
          add(
            LogbookExportTable(
              csvPath = "02_Engine_Unknown.csv",
              sheetName = "02 Engine Unknown",
              rows = engineRows(
                bundle = bundle,
                attachments = attachments,
                engine = null,
                engineResolvedId = null,
                pairedPropResolvedId = null,
                index = 0,
                logs = partitioned.engineLogsByIndex[0],
                timeZone = timeZone,
              ),
            )
          )
          add(
            LogbookExportTable(
              csvPath = "03_Propeller_Unknown.csv",
              sheetName = "03 Prop Unknown",
              rows = propellerRows(
                bundle = bundle,
                attachments = attachments,
                propeller = null,
                propResolvedId = null,
                pairedEngineResolvedId = null,
                index = 0,
                logs = partitioned.propellerLogsByIndex[0],
                timeZone = timeZone,
              ),
            )
          )
        }
        if (partitioned.otherLogs.isNotEmpty()) {
          add(
            LogbookExportTable(
              csvPath = "04_Other_Logs.csv",
              sheetName = "04 Other Logs",
              rows = otherAirplaneLogRows(
                bundle = bundle,
                attachments = attachments,
                logs = partitioned.otherLogs,
                currentReadings = currentReadings,
                timeZone = timeZone,
              ),
            )
          )
        }
        add(
          LogbookExportTable(
            csvPath = "10_Tasks.csv",
            sheetName = "10 Tasks",
            rows = complianceRows(bundle, attachments, timeZone),
          )
        )
        add(
          LogbookExportTable(
            csvPath = "11_Squawks.csv",
            sheetName = "11 Squawks",
            rows = squawkRows(bundle, attachments, timeZone),
          )
        )
        val exportComments = bundle.exportableComments()
        if (exportComments.isNotEmpty()) {
          add(
            LogbookExportTable(
              csvPath = "12_Comments.csv",
              sheetName = "12 Comments",
              rows = commentRows(bundle, exportComments, timeZone),
            )
          )
        }
        if (bundle.hasDataLogsSection() && bundle.dataLogs.isNotEmpty()) {
          add(
            LogbookExportTable(
              csvPath = "15_Data_Logs.csv",
              sheetName = "15 Data Logs",
              rows = dataLogRows(bundle, request, dataLogs, timeZone),
            )
          )
        }
        add(
          LogbookExportTable(
            csvPath = "20_Technicians.csv",
            sheetName = "20 Technicians",
            rows = technicianRows(bundle, timeZone),
            includeInPdf = false,
          )
        )
      },
    )
  }

  /**
   * Returns the PRD filename for a single-thing or fleet export.
   */
  fun fileName(bundles: List<ThingBundle>, date: LocalDate): String {
    val stamp = date.compact()
    val subject =
      if (bundles.size == 1) bundles.first().thing.safeArchiveName() else "Fleet"
    return "SquawkIt_Logs_${subject}_$stamp.zip"
  }

  private fun workbookFileName(
    bundle: ThingBundle,
    date: LocalDate
  ): String =
    fileName(listOf(bundle), date).removeSuffix(".zip") + ".xlsx"

  private fun thingInfoRows(
    bundle: ThingBundle,
    request: ExportRequest,
    currentReadings: List<CurrentReading>,
    generatedAt: LocalDateTime,
    timeZone: TimeZone,
  ): List<List<String>> {
    val thing = bundle.thing
    val openSquawks = bundle.squawks.count { it.statusLabel() == "Open" }
    return buildList {
      add(listOf("Field", "Value"))
      thing.airplaneIdentityFields()
        .forEach { (label, value) -> add(listOf(label, value)) }
      add(
        listOf(
          "Engines",
          thing.allComponentsInSlot(SlotKeys.ENGINE).size.toString()
        )
      )
      add(
        listOf(
          "Propellers",
          thing.allComponentsInSlot(SlotKeys.PROPELLER).size
            .toString()
        )
      )
      airplaneCurrentMeterRows(
        bundle,
        currentReadings
      ).forEach { (label, value) ->
        add(listOf(label, value))
      }
      add(listOf("Total Log Entries", bundle.logs.size.toString()))
      add(listOf("Total Squawks", bundle.squawks.size.toString()))
      add(listOf("Open Squawks", openSquawks.toString()))
      add(listOf("Export Generated", generatedAt.exportTimestamp(timeZone)))
      add(listOf("Export Period", request.dateRange.label()))
      add(listOf("Export App Version", appVersion))
      thing.exportTemplateMetadataRows()
        .forEach { (label, value) -> add(listOf(label, value)) }
      bundle.collaboratorInfoRows()
        .forEach { add(it) }
    }
  }

  private fun airframeRows(
    bundle: ThingBundle,
    attachments: AttachmentExportManifest,
    logs: List<MaintenanceLog>,
    currentReadings: List<CurrentReading>,
    timeZone: TimeZone,
  ): List<List<String>> =
    buildList {
      val engines = resolvedSlotComponents(bundle.thing, SlotKeys.ENGINE)
      val propellers = resolvedSlotComponents(bundle.thing, SlotKeys.PROPELLER)
      val engineSeries = resolveAirplaneMeterSeries(
        meterKey = MeterKeys.ENGINE_HOURS,
        infoNoun = "Engine",
        columnNoun = "Engine",
        slotComponents = engines,
        attributedLogs = bundle.logs,
        currentReadings = currentReadings,
        includeUnassigned = logs.hasUnattributedReading(MeterKeys.ENGINE_HOURS),
      )
      val showPropTime =
        logs.any { it.readingFor(MeterKeys.PROP_HOURS) != null }
      val propSeries = if (showPropTime) {
        resolveAirplaneMeterSeries(
          meterKey = MeterKeys.PROP_HOURS,
          infoNoun = "Propeller",
          columnNoun = "Prop",
          slotComponents = propellers,
          attributedLogs = bundle.logs,
          currentReadings = currentReadings,
          includeUnassigned = logs.hasUnattributedReading(MeterKeys.PROP_HOURS),
        )
      } else {
        emptyList()
      }
      val extraSeries = resolveExtraMeterSeriesForTable(
        template = bundle.thing.template,
        excludedKeys = AIRPLANE_METER_KEYS,
        logs = logs,
      )
      add(
        buildList {
          add("Date")
          add("Airframe Time")
          engineSeries.forEach { add(it.columnHeader) }
          propSeries.forEach { add(it.columnHeader) }
          extraSeries.forEach { add(it.columnHeader) }
          addAll(
            listOf(
              "Work Description",
              "Inspections",
              "Reference Numbers",
              "Squawks Addressed",
              "Technician",
              "Cert Type",
              "Cert #",
              "Attachments",
            )
          )
        }
      )
      logs.forEach { log ->
        add(
          logbookRow(
            bundle = bundle,
            attachments = attachments,
            log = log,
            meterValues = buildList {
              add(log.readingFor(MeterKeys.AIRFRAME_HOURS))
              engineSeries.forEach { add(log.readingForSeries(it)) }
              propSeries.forEach { add(log.readingForSeries(it)) }
            },
            extraMeterCells = extraSeries.map { series ->
              log.readingForSeries(series).meterCell(bundle, series.meterKey)
            },
            timeZone = timeZone,
          )
        )
      }
    }

  private fun engineRows(
    bundle: ThingBundle,
    attachments: AttachmentExportManifest,
    engine: Component?,
    engineResolvedId: String?,
    pairedPropResolvedId: String?,
    index: Int,
    logs: List<MaintenanceLog>,
    timeZone: TimeZone,
  ): List<List<String>> =
    buildList {
      add(listOf("Engine Position", (index + 1).toString()))
      add(listOf("Make", engine?.make.orEmpty()))
      add(listOf("Model", engine?.model.orEmpty()))
      add(listOf("Serial", engine?.serial.orEmpty()))
      add(emptyList())
      val showPropTime = logs.any {
        it.readingForComponentOrUnassigned(
          MeterKeys.PROP_HOURS,
          pairedPropResolvedId
        ) != null
      }
      val extraSeries = resolveExtraMeterSeriesForTable(
        template = bundle.thing.template,
        excludedKeys = AIRPLANE_METER_KEYS,
        logs = logs,
      )
      add(
        buildList {
          add("Date")
          add("Engine Time")
          add("Airframe Time")
          if (showPropTime) add("Prop Time")
          extraSeries.forEach { add(it.columnHeader) }
          addAll(
            listOf(
              "Work Description",
              "Inspections",
              "Reference Numbers",
              "Squawks Addressed",
              "Technician",
              "Cert Type",
              "Cert #",
              "Attachments",
            )
          )
        }
      )
      logs.forEach { log ->
        add(
          logbookRow(
            bundle = bundle,
            attachments = attachments,
            log = log,
            meterValues = buildList {
              add(
                log.readingForComponentOrUnassigned(
                  MeterKeys.ENGINE_HOURS,
                  engineResolvedId
                )
              )
              add(log.readingFor(MeterKeys.AIRFRAME_HOURS))
              if (showPropTime) {
                add(
                  log.readingForComponentOrUnassigned(
                    MeterKeys.PROP_HOURS,
                    pairedPropResolvedId
                  )
                )
              }
            },
            extraMeterCells = extraSeries.map { series ->
              log.readingForSeries(series).meterCell(bundle, series.meterKey)
            },
            timeZone = timeZone,
          )
        )
      }
    }

  private fun propellerRows(
    bundle: ThingBundle,
    attachments: AttachmentExportManifest,
    propeller: Component?,
    propResolvedId: String?,
    pairedEngineResolvedId: String?,
    index: Int,
    logs: List<MaintenanceLog>,
    timeZone: TimeZone,
  ): List<List<String>> =
    buildList {
      val hub = propeller
      add(listOf("Propeller Position", "${index + 1} (Engine ${index + 1})"))
      add(listOf("Hub Make", hub?.make.orEmpty()))
      add(listOf("Hub Model", hub?.model.orEmpty()))
      add(listOf("Hub Serial", hub?.serial.orEmpty()))
      val bladeFields = (bundle.thing.template ?: bundle.thing.templateOf())
        .findComponentSlot(SlotKeys.BLADE)
        ?.declaredFields()
        ?: ComponentField.entries
      propeller?.childrenInSlot(SlotKeys.BLADE)
        .orEmpty()
        .forEachIndexed { bladeIndex, blade ->
          bladeFields.forEach { field ->
            add(
              listOf(
                "Blade ${bladeIndex + 1} ${field.exportLabel()}",
                blade.valueOf(field),
              )
            )
          }
        }
      add(emptyList())
      val showEngineTime = logs.any {
        it.readingForComponentOrUnassigned(
          MeterKeys.ENGINE_HOURS,
          pairedEngineResolvedId
        ) != null
      }
      val extraSeries = resolveExtraMeterSeriesForTable(
        template = bundle.thing.template,
        excludedKeys = AIRPLANE_METER_KEYS,
        logs = logs,
      )
      add(
        buildList {
          add("Date")
          add("Prop Time")
          add("Airframe Time")
          if (showEngineTime) add("Engine Time")
          extraSeries.forEach { add(it.columnHeader) }
          addAll(
            listOf(
              "Work Description",
              "Inspections",
              "Reference Numbers",
              "Squawks Addressed",
              "Technician",
              "Cert Type",
              "Cert #",
              "Attachments",
            )
          )
        }
      )
      logs.forEach { log ->
        add(
          logbookRow(
            bundle = bundle,
            attachments = attachments,
            log = log,
            meterValues = buildList {
              add(
                log.readingForComponentOrUnassigned(
                  MeterKeys.PROP_HOURS,
                  propResolvedId
                )
              )
              add(log.readingFor(MeterKeys.AIRFRAME_HOURS))
              if (showEngineTime) {
                add(
                  log.readingForComponentOrUnassigned(
                    MeterKeys.ENGINE_HOURS,
                    pairedEngineResolvedId,
                  )
                )
              }
            },
            extraMeterCells = extraSeries.map { series ->
              log.readingForSeries(series).meterCell(bundle, series.meterKey)
            },
            timeZone = timeZone,
          )
        )
      }
    }

  private fun otherAirplaneLogRows(
    bundle: ThingBundle,
    attachments: AttachmentExportManifest,
    logs: List<MaintenanceLog>,
    currentReadings: List<CurrentReading>,
    timeZone: TimeZone,
  ): List<List<String>> =
    buildList {
      val engines = resolvedSlotComponents(bundle.thing, SlotKeys.ENGINE)
      val propellers = resolvedSlotComponents(bundle.thing, SlotKeys.PROPELLER)
      val showSerial = logs.any { it.component_serial.isNotBlank() }
      val showAirframe =
        logs.any { it.readingFor(MeterKeys.AIRFRAME_HOURS) != null }
      val showEngine =
        logs.any { it.readingFor(MeterKeys.ENGINE_HOURS) != null }
      val showProp = logs.any { it.readingFor(MeterKeys.PROP_HOURS) != null }
      val engineSeries = if (!showEngine) {
        emptyList()
      } else if (
        shouldExpandComponentMeter(
          meterKey = MeterKeys.ENGINE_HOURS,
          slotComponents = engines,
          attributedLogs = bundle.logs,
          currentReadings = currentReadings,
        ) && logs.hasAttributedReading(MeterKeys.ENGINE_HOURS)
      ) {
        resolveAirplaneMeterSeries(
          meterKey = MeterKeys.ENGINE_HOURS,
          infoNoun = "Engine",
          columnNoun = "Engine",
          slotComponents = engines,
          attributedLogs = bundle.logs,
          currentReadings = currentReadings,
          includeUnassigned = logs.hasUnattributedReading(MeterKeys.ENGINE_HOURS),
        )
      } else {
        listOf(
          ExportMeterSeries(
            meterKey = MeterKeys.ENGINE_HOURS,
            componentId = null,
            infoLabel = "Current Engine Time",
            columnHeader = "Engine Time",
          )
        )
      }
      val propSeries = if (!showProp) {
        emptyList()
      } else if (
        shouldExpandComponentMeter(
          meterKey = MeterKeys.PROP_HOURS,
          slotComponents = propellers,
          attributedLogs = bundle.logs,
          currentReadings = currentReadings,
        ) && logs.hasAttributedReading(MeterKeys.PROP_HOURS)
      ) {
        resolveAirplaneMeterSeries(
          meterKey = MeterKeys.PROP_HOURS,
          infoNoun = "Propeller",
          columnNoun = "Prop",
          slotComponents = propellers,
          attributedLogs = bundle.logs,
          currentReadings = currentReadings,
          includeUnassigned = logs.hasUnattributedReading(MeterKeys.PROP_HOURS),
        )
      } else {
        listOf(
          ExportMeterSeries(
            meterKey = MeterKeys.PROP_HOURS,
            componentId = null,
            infoLabel = "Current Propeller Time",
            columnHeader = "Prop Time",
          )
        )
      }
      val extraSeries = resolveExtraMeterSeriesForTable(
        template = bundle.thing.template,
        excludedKeys = AIRPLANE_METER_KEYS,
        logs = logs,
      )
      add(
        buildList {
          add("Date")
          add("Component")
          if (showSerial) add("Component Serial")
          if (showAirframe) add("Airframe Time")
          engineSeries.forEach { add(it.columnHeader) }
          propSeries.forEach { add(it.columnHeader) }
          extraSeries.forEach { add(it.columnHeader) }
          addAll(
            listOf(
              "Work Description",
              "Inspections",
              "Reference Numbers",
              "Squawks Addressed",
              "Technician",
              "Cert Type",
              "Cert #",
              "Attachments",
            )
          )
        }
      )
      logs.forEach { log ->
        add(
          logbookRow(
            bundle = bundle,
            attachments = attachments,
            log = log,
            componentLabel = log.component_type.label(),
            componentSerial = if (showSerial) log.component_serial else null,
            meterValues = buildList {
              if (showAirframe) add(log.readingFor(MeterKeys.AIRFRAME_HOURS))
              engineSeries.forEach { add(log.readingForSeries(it)) }
              propSeries.forEach { add(log.readingForSeries(it)) }
            },
            extraMeterCells = extraSeries.map { series ->
              log.readingForSeries(series).meterCell(bundle, series.meterKey)
            },
            timeZone = timeZone,
          )
        )
      }
    }

  /**
   * Partitions Airplane logs into Airframe, per-Engine, per-Propeller, and Other fallback buckets so
   * every log appears in exactly one table (zero silent drops, zero multi-engine duplication).
   */
  private fun partitionAirplaneLogs(
    logs: List<MaintenanceLog>,
    engines: List<ResolvedSlotComponent>,
    propellers: List<ResolvedSlotComponent>,
  ): PartitionedAirplaneLogs {
    val airframeLogs = mutableListOf<MaintenanceLog>()
    val engineSlotCount = maxOf(engines.size, 1)
    val engineLogsByIndex =
      List(engineSlotCount) { mutableListOf<MaintenanceLog>() }
    val propellerLogsByIndex =
      List(engineSlotCount) { mutableListOf<MaintenanceLog>() }
    val otherLogs = mutableListOf<MaintenanceLog>()

    val propellersByEngineIndex: List<ResolvedSlotComponent?> =
      if (engines.isEmpty()) {
        listOf(null)
      } else {
        engines.map { engineEntry ->
          val pairedProp = engineEntry.component.childInSlot(SlotKeys.PROPELLER)
          pairedProp?.let { prop -> propellers.firstOrNull { it.component === prop } }
        }
      }
    val propellerSerialSets =
      propellersByEngineIndex.map { it?.component.propellerSerials() }

    logs.forEach { log ->
      when (log.component_type) {
        ComponentType.COMPONENT_AIRFRAME -> airframeLogs += log

        ComponentType.COMPONENT_ENGINE -> {
          val logSerial = log.component_serial.trim()
          if (logSerial.isBlank()) {
            if (engines.size <= 1) {
              engineLogsByIndex[0] += log
            } else {
              val matchIndex = uniqueComponentIndexFromReadings(
                log = log,
                meterKey = MeterKeys.ENGINE_HOURS,
                slotEntries = engines,
              )
              if (matchIndex >= 0) engineLogsByIndex[matchIndex] += log else otherLogs += log
            }
          } else {
            val matchIndex = engines.indexOfFirst { engineEntry ->
              val engineSerial = engineEntry.component.serial.trim()
              engineSerial.isNotBlank() && engineSerial == logSerial
            }
            if (matchIndex >= 0) engineLogsByIndex[matchIndex] += log else otherLogs += log
          }
        }

        ComponentType.COMPONENT_PROPELLER -> {
          val logSerial = log.component_serial.trim()
          if (logSerial.isBlank()) {
            if (propellersByEngineIndex.size <= 1) {
              propellerLogsByIndex[0] += log
            } else {
              val matchIndex = uniqueNullableComponentIndexFromReadings(
                log = log,
                meterKey = MeterKeys.PROP_HOURS,
                slotEntries = propellersByEngineIndex,
              )
              if (matchIndex >= 0) propellerLogsByIndex[matchIndex] += log else otherLogs += log
            }
          } else {
            val matchIndex =
              propellerSerialSets.indexOfFirst { serials -> logSerial in serials }
            if (matchIndex >= 0) propellerLogsByIndex[matchIndex] += log else otherLogs += log
          }
        }

        ComponentType.COMPONENT_UNKNOWN -> otherLogs += log
      }
    }

    return PartitionedAirplaneLogs(
      airframeLogs = airframeLogs,
      engineLogsByIndex = engineLogsByIndex,
      propellerLogsByIndex = propellerLogsByIndex,
      otherLogs = otherLogs,
    )
  }

  private fun uniqueComponentIndexFromReadings(
    log: MaintenanceLog,
    meterKey: String,
    slotEntries: List<ResolvedSlotComponent>,
  ): Int {
    val ids = log.readings
      .filter { it.meter_key == meterKey && it.value_ > 0.0 && it.component_id.isNotBlank() }
      .map { it.component_id.trim() }
      .distinct()
    val id = ids.singleOrNull() ?: return -1
    return slotEntries.indexOfFirst { it.resolvedId == id }
  }

  private fun uniqueNullableComponentIndexFromReadings(
    log: MaintenanceLog,
    meterKey: String,
    slotEntries: List<ResolvedSlotComponent?>,
  ): Int {
    val ids = log.readings
      .filter { it.meter_key == meterKey && it.value_ > 0.0 && it.component_id.isNotBlank() }
      .map { it.component_id.trim() }
      .distinct()
    val id = ids.singleOrNull() ?: return -1
    return slotEntries.indexOfFirst { it?.resolvedId == id }
  }

  private data class PartitionedAirplaneLogs(
    val airframeLogs: List<MaintenanceLog>,
    val engineLogsByIndex: List<List<MaintenanceLog>>,
    val propellerLogsByIndex: List<List<MaintenanceLog>>,
    val otherLogs: List<MaintenanceLog>,
  )

  private fun complianceRows(
    bundle: ThingBundle,
    attachments: AttachmentExportManifest,
    timeZone: TimeZone
  ): List<List<String>> =
    buildList {
      val template = bundle.thing.template
      val lexicon = bundle.lexicon()
      val usesLogbook = bundle.usesLogbookLayout()
      // Airframe / engine / propeller is `ComponentType`, and no preset outside aviation has parts
      // that enum can name — so on a car or a house the column could only ever read "Airframe" for
      // every row, which is a column of noise rather than data (#732).
      val showComponent = template.usesComponentTypes
      val complianceEnabled = template == null || template.capabilities?.compliance == true
      val metersEnabled = template == null || template.capabilities?.meters == true
      val showType = complianceEnabled || bundle.tasks.any {
        it.type != ComplianceType.COMPLIANCE_TYPE_ROUTINE_INSPECTION
      }
      val showReference = complianceEnabled || bundle.tasks.any { it.reference_number.isNotBlank() }
      val showAuthority = complianceEnabled || bundle.tasks.any { it.compliance_authority.isNotBlank() }
      val showLastMeter = metersEnabled || bundle.tasks.any { task ->
        val taskKeys = taskMeterKeys(task, template)
        val lastLog = bundle.lastCompliedByTaskId[task.id]
        val hasLogMeter = lastLog != null && taskKeys.any { key -> lastLog.readingFor(key) != null }
        val hasForceMeter = task.force_complied_status?.complied_meter?.value_?.let { it > 0.0 } == true
        hasLogMeter || hasForceMeter
      }
      val showNextMeter = metersEnabled || bundle.tasks.any { task ->
        val due = bundle.dueByTaskId[task.id]
        due?.nextDueEngine?.let { it > 0f } == true ||
          due?.nextDueMeters?.any { it.value > 0f } == true ||
          task.forcedDueMeter() != null
      }
      val showDetails = complianceEnabled || bundle.tasks.any { it.compliance_details.isNotBlank() }
      val showSource = bundle.tasks.any { it.origin.exportSourceLabel().isNotEmpty() }
      val detailsHeader = if (usesLogbook) {
        "Task Details"
      } else {
        "${LexiconFormatter.titleCase(lexicon.task ?: GenericLexicon.LEXICON.task!!)} Details"
      }
      add(
        buildList {
          add("Title")
          add("Status")
          if (showComponent) add("Component")
          if (showType) add("Type")
          if (showReference) add("Reference #")
          if (showAuthority) add("Authority")
          add("Schedule")
          add("Last Complied - Date")
          if (showLastMeter) add("Last Complied - Meter")
          add("Next Due - Date")
          if (showNextMeter) add("Next Due - Meter")
          add("One-Time")
          add("Notes")
          if (showDetails) add(detailsHeader)
          if (showSource) add("Source")
          add("Attachments")
        }
      )
      bundle.tasks.forEach { task ->
        val due = bundle.dueByTaskId[task.id]
        val lastLog = bundle.lastCompliedByTaskId[task.id]
        val taskKeys = taskMeterKeys(task, template)
        val primaryTaskMeterKey = taskKeys.first()
        val forceComplied = task.force_complied_status
        val forceCompliedEpoch = forceComplied?.complied_date?.getEpochSecond() ?: 0L
        val lastLogEpoch = lastLog?.timestamp?.getEpochSecond() ?: Long.MIN_VALUE
        val useForceComplied = forceComplied != null &&
          (lastLog == null || forceCompliedEpoch > lastLogEpoch)
        val lastCompliedDate = if (useForceComplied) {
          forceComplied.complied_date
            ?.takeIf { it.getEpochSecond() > 0L }
            ?.let { "${it.date(timeZone)} (force complied)" }
            ?: "Force complied"
        } else {
          (lastLog?.timestamp).date(timeZone)
        }
        val lastCompliedMeter = if (useForceComplied) {
          forceComplied.complied_meter
            ?.takeIf { it.value_ > 0.0 }
            ?.let { reading ->
              val key = reading.meter_key.ifBlank { primaryTaskMeterKey }
              val formatted = reading.value_.meterCell(bundle, key)
              if (formatted.isEmpty()) "" else "$formatted (force complied)"
            }
            .orEmpty()
        } else {
          lastLog?.let { log ->
            taskKeys.mapNotNull { key ->
              log.readingFor(key).meterCell(bundle, key).takeIf(String::isNotEmpty)
            }.joinToString("\n")
          }.orEmpty()
        }
        val baseDueDate = due?.nextDueDate?.toString().orEmpty()
        val nextDueDateCell = if (
          baseDueDate.isNotEmpty() &&
          task.force_due_date != null &&
          task.force_due_date!!.getEpochSecond() > 0L
        ) {
          "$baseDueDate (override)"
        } else {
          baseDueDate
        }
        val nextDueMeterCell = formatNextDueMeterCell(
          task = task,
          due = due,
          lastLog = lastLog,
          bundle = bundle,
          primaryTaskMeterKey = primaryTaskMeterKey,
        )
        add(
          buildList {
            add(task.title)
            add(due.exportStatusLabel())
            if (showComponent) add(task.component.label())
            if (showType) add(task.type.label(lexicon, usesLogbook))
            if (showReference) add(task.reference_number)
            if (showAuthority) add(task.compliance_authority)
            add(task.rules.scheduleLabel(bundle, timeZone))
            add(lastCompliedDate)
            if (showLastMeter) add(lastCompliedMeter)
            add(nextDueDateCell)
            if (showNextMeter) add(nextDueMeterCell)
            add(if (task.is_one_time) "Yes" else "No")
            add(task.notes)
            if (showDetails) add(task.compliance_details)
            if (showSource) add(task.origin.exportSourceLabel())
            add(task.attachments.attachmentCell(attachments, bundle))
          }
        )
      }
    }

  private fun taskMeterKeys(task: MaintenanceTask, template: ThingTemplate?): List<String> {
    val ruleKeys = task.rules.mapNotNull { rule ->
      rule.meter_rule?.meter_key?.takeIf { it.isNotEmpty() }
    }.distinct()
    if (ruleKeys.isNotEmpty()) return ruleKeys
    val primaryTemplateMeter = if (template?.capabilities?.export_layout == ExportLayout.EXPORT_LAYOUT_GENERIC) {
      template.meters.firstOrNull()?.key
    } else {
      null
    }
    return listOf(meterKeyFor(task.component, task.rules, fallbackMeterKey = primaryTemplateMeter))
  }

  private fun formatNextDueMeterCell(
    task: MaintenanceTask,
    due: DueMetadata?,
    lastLog: MaintenanceLog?,
    bundle: ThingBundle,
    primaryTaskMeterKey: String,
  ): String {
    if (due?.status == DueStatus.COMPLIED) return ""
    val forced = task.forcedDueMeter()
    if (forced != null) {
      val key = task.force_due_meter?.meter_key?.takeIf { it.isNotBlank() }
        ?: due?.nextDueMeterKey
        ?: primaryTaskMeterKey
      val value = due?.nextDueEngine?.toDouble() ?: forced.value.toDouble()
      val formatted = value.meterCell(bundle, key)
      return if (formatted.isEmpty()) "" else "$formatted (override)"
    }
    val multiTargets = due?.nextDueMeters.orEmpty()
    if (multiTargets.isNotEmpty()) {
      return multiTargets.mapNotNull { target ->
        target.value.toDouble().meterCell(bundle, target.meterKey).takeIf(String::isNotEmpty)
      }.joinToString("\n")
    }
    val ruleMeterRules = task.rules.mapNotNull { it.meter_rule }
      .filter { it.meter_key.isNotEmpty() && it.interval > 0f }
    if (ruleMeterRules.size > 1) {
      return ruleMeterRules.mapNotNull { rule ->
        val value = if (due?.nextDueMeterKey == rule.meter_key && due.nextDueEngine != null) {
          due.nextDueEngine!!.toDouble()
        } else {
          (lastLog?.readingFor(rule.meter_key) ?: 0.0) + rule.interval.toDouble()
        }
        value.meterCell(bundle, rule.meter_key).takeIf(String::isNotEmpty)
      }.joinToString("\n")
    }
    return due?.nextDueEngine?.toDouble().meterCell(bundle, due?.nextDueMeterKey ?: primaryTaskMeterKey)
  }

  private fun DueMetadata?.exportStatusLabel(): String =
    when (this?.status) {
      DueStatus.OVERDUE -> "Overdue"
      DueStatus.DUE_SOON -> "Due Soon"
      DueStatus.COMPLIED -> compliedDate?.let { "Complied ($it)" } ?: "Complied"
      DueStatus.NORMAL -> {
        if (isOnCondition && nextDueDate == null && nextDueEngine == null && nextDueMeters.isEmpty()) {
          "On Condition"
        } else {
          "Normal"
        }
      }

      null -> ""
    }

  private fun TaskOrigin?.exportSourceLabel(): String {
    val origin = this ?: return ""
    val citationText = origin.citation.trim()
    val pageText = origin.page_ref.trim()
    val sourceLabel = when (origin.source_kind) {
      TaskSourceKind.TASK_SOURCE_KIND_DOCUMENT ->
        if (citationText.isNotEmpty()) "" else "Document"

      TaskSourceKind.TASK_SOURCE_KIND_MANUFACTURER_SCHEDULE -> "Manufacturer schedule"
      TaskSourceKind.TASK_SOURCE_KIND_COMMON_PRACTICE -> "Common practice"
      TaskSourceKind.TASK_SOURCE_KIND_LOGS -> "Logs"
      TaskSourceKind.TASK_SOURCE_KIND_UNSPECIFIED -> ""
    }
    val citationPart = when {
      citationText.isNotEmpty() && pageText.isNotEmpty() -> "$citationText ($pageText)"
      citationText.isNotEmpty() -> citationText
      pageText.isNotEmpty() -> pageText
      else -> ""
    }
    return listOf(sourceLabel, citationPart)
      .filter { it.isNotEmpty() }
      .joinToString(" - ")
  }

  private fun squawkRows(
    bundle: ThingBundle,
    attachments: AttachmentExportManifest,
    timeZone: TimeZone
  ): List<List<String>> =
    buildList {
      val lexicon = bundle.lexicon()
      // No Component or Component Serial columns, on any preset (#748).
      //
      // Unconditional rather than gated the way the compliance table's is, because a squawk has
      // never carried a component to print: the form's own state defaults to COMPONENT_UNKNOWN and
      // no screen has ever offered to change it. The two columns therefore read "Unknown" and
      // blank on every row of every export ever produced — noise for an aeroplane exactly as much
      // as for a car.
      add(
        listOf(
          "Created",
          "Title",
          "Description",
          "Priority",
          "Status",
          "Action Date",
          "Addressed By",
          "Attachments",
        )
      )
      bundle.squawks.forEach { squawk ->
        add(
          listOf(
            squawk.created_at.date(timeZone),
            squawk.title,
            squawk.description,
            squawk.priority.label(lexicon),
            squawk.statusLabel(),
            squawk.actionDate(bundle, timeZone),
            squawk.addressedByCell(bundle),
            squawk.attachments.attachmentCell(attachments, bundle),
          )
        )
      }
    }

  private fun technicianRows(
    bundle: ThingBundle,
    timeZone: TimeZone
  ): List<List<String>> =
    buildList {
      val technicians = bundle.techniciansById.values.sortedBy { it.name }
      val showCertifications = bundle.shouldShowCertifications()
      val showRoles = technicians.any { it.derivedRolesLabel().isNotEmpty() }
      val showProfile = technicians.any { it.hasAccountProvenance(bundle) }
      add(
        buildList {
          add("Name")
          if (showCertifications) {
            add("Cert Type")
            add("Cert #")
            add("Cert Expiration")
          }
          if (showRoles) add("Roles")
          if (showProfile) add("Profile")
        }
      )
      technicians.forEach { technician ->
        add(
          buildList {
            add(technician.name)
            if (showCertifications) {
              add(technician.certTypeLabel())
              add(technician.certNumbers())
              add(technician.certExpirations(timeZone))
            }
            if (showRoles) add(technician.derivedRolesLabel())
            if (showProfile) add(technician.provenanceLabel(bundle))
          }
        )
      }
    }

  private fun ThingBundle.exportableComments(): List<Comment> =
    comments
      .filter { it.deleted_at == null }
      .sortedWith(
        compareBy<Comment>(
          { comment ->
            when (comment.parent_type) {
              CommentParentType.COMMENT_PARENT_TYPE_MAINTENANCE_TASK -> 0
              CommentParentType.COMMENT_PARENT_TYPE_SQUAWK -> 1
              CommentParentType.COMMENT_PARENT_TYPE_UNKNOWN -> 2
            }
          },
          { comment ->
            when (comment.parent_type) {
              CommentParentType.COMMENT_PARENT_TYPE_MAINTENANCE_TASK ->
                tasks.indexOfFirst { it.id == comment.parent_id }
                  .let { if (it >= 0) it else Int.MAX_VALUE }

              CommentParentType.COMMENT_PARENT_TYPE_SQUAWK ->
                squawks.indexOfFirst { it.id == comment.parent_id }
                  .let { if (it >= 0) it else Int.MAX_VALUE }

              CommentParentType.COMMENT_PARENT_TYPE_UNKNOWN -> Int.MAX_VALUE
            }
          },
          { comment -> comment.parent_id },
          { comment -> comment.created_at?.getEpochSecond() ?: Long.MIN_VALUE },
        )
      )

  private fun commentRows(
    bundle: ThingBundle,
    comments: List<Comment>,
    timeZone: TimeZone,
  ): List<List<String>> =
    buildList {
      val lexicon = bundle.lexicon()
      val taskLabel = LexiconFormatter.titleCase(lexicon.task ?: GenericLexicon.LEXICON.task!!)
      val squawkLabel = LexiconFormatter.titleCase(lexicon.squawk ?: GenericLexicon.LEXICON.squawk!!)
      add(
        listOf(
          "Parent Type",
          "Parent Title",
          "Created",
          "Author",
          "Edited",
          "Comment",
        )
      )
      comments.forEach { comment ->
        val parentType = when (comment.parent_type) {
          CommentParentType.COMMENT_PARENT_TYPE_MAINTENANCE_TASK -> taskLabel
          CommentParentType.COMMENT_PARENT_TYPE_SQUAWK -> squawkLabel
          CommentParentType.COMMENT_PARENT_TYPE_UNKNOWN -> ""
        }
        val parentTitle = when (comment.parent_type) {
          CommentParentType.COMMENT_PARENT_TYPE_MAINTENANCE_TASK ->
            bundle.tasksById[comment.parent_id]?.title ?: "[deleted]"

          CommentParentType.COMMENT_PARENT_TYPE_SQUAWK ->
            bundle.squawksById[comment.parent_id]?.title ?: "[deleted]"

          CommentParentType.COMMENT_PARENT_TYPE_UNKNOWN -> ""
        }
        add(
          listOf(
            parentType,
            parentTitle,
            comment.created_at.date(timeZone),
            comment.author_name.trim(),
            comment.edited_at.date(timeZone),
            comment.text.trim(),
          )
        )
      }
    }

  private fun ThingBundle.hasDataLogsSection(): Boolean =
    templateRegistry.capabilitiesFor(thing.template)
      .sections
      .contains(Section.SECTION_DATA_LOGS)

  private fun dataLogRows(
    bundle: ThingBundle,
    request: ExportRequest,
    dataLogManifest: DataLogExportManifest,
    timeZone: TimeZone,
  ): List<List<String>> =
    buildList {
      add(
        listOf(
          "Start",
          "Duration",
          "Session",
          "Route",
          "Avionics",
          "Sampling",
          "Series Summary",
          "File",
        )
      )
      bundle.dataLogs.forEach { dataLog ->
        add(
          listOf(
            dataLog.formatDataLogStart(timeZone),
            if (dataLog.duration_seconds > 0) formatDuration(dataLog.duration_seconds) else "",
            if (dataLog.airborne) "Flight" else "Ground run",
            dataLog.formatRoute(),
            dataLog.formatAvionics(),
            dataLog.formatSampling(),
            dataLog.formatSeriesSummary(),
            dataLog.formatDataLogFileCell(request, dataLogManifest),
          )
        )
      }
    }

  private fun DataLog.formatDataLogStart(timeZone: TimeZone): String {
    val instant = start?.let {
      kotlin.time.Instant.fromEpochSeconds(it.getEpochSecond(), it.getNano())
    } ?: return ""
    val local = instant.toLocalDateTime(timeZone)
    val base = "${local.year.toString().padStart(4, '0')}-" +
      "${local.month.number.toString().padStart(2, '0')}-" +
      "${local.day.toString().padStart(2, '0')} " +
      "${local.hour.toString().padStart(2, '0')}:${local.minute.toString().padStart(2, '0')}"
    return if (start_approximate) "$base (approx.)" else base
  }

  private fun DataLog.formatRoute(): String {
    val startCode = start_location_ident.trim()
    val endCode = end_location_ident.trim()
    return when {
      startCode.isNotEmpty() && endCode.isNotEmpty() -> "$startCode -> $endCode"
      startCode.isNotEmpty() -> startCode
      endCode.isNotEmpty() -> "-> $endCode"
      else -> ""
    }
  }

  private fun DataLog.formatAvionics(): String {
    val formatLabel = format.label()
    val src = source
    val product = src?.product?.trim().orEmpty()
    val version = src?.software_version?.trim().orEmpty()
    val headerPart = buildString {
      append(formatLabel)
      if (product.isNotEmpty()) {
        if (isNotEmpty()) append(" - ")
        append(product)
      }
      if (version.isNotEmpty()) {
        if (isNotEmpty()) append(' ')
        append("($version)")
      }
    }
    val hoursParts = listOfNotNull(
      src?.airframe_hours?.trim()?.takeIf { it.isNotEmpty() }?.let { "AF $it" },
      src?.engine_hours?.trim()?.takeIf { it.isNotEmpty() }?.let { "Eng $it" },
    )
    return if (hoursParts.isEmpty()) {
      headerPart
    } else {
      listOfNotNull(
        headerPart.takeIf { it.isNotEmpty() },
        hoursParts.joinToString(" / "),
      ).joinToString("\n")
    }
  }

  private fun DataLogFormat.label(): String =
    when (this) {
      DataLogFormat.DATA_LOG_FORMAT_GARMIN_G3X -> "Garmin G3X"
      DataLogFormat.DATA_LOG_FORMAT_GARMIN_G1000 -> "Garmin G1000"
      DataLogFormat.DATA_LOG_FORMAT_DYNON_SKYVIEW -> "Dynon SkyView"
      DataLogFormat.DATA_LOG_FORMAT_AVIDYNE -> "Avidyne"
      DataLogFormat.DATA_LOG_FORMAT_UNKNOWN -> ""
    }

  private fun DataLog.formatSampling(): String {
    val hasSamples = sample_count > 0
    val hasRate = sample_rate_hz > 0f
    return when {
      hasSamples && hasRate -> "$sample_count @ ${formatSeriesNumber(sample_rate_hz.toDouble())} Hz"
      hasSamples -> "$sample_count samples"
      hasRate -> "${formatSeriesNumber(sample_rate_hz.toDouble())} Hz"
      else -> ""
    }
  }

  private fun DataLog.formatSeriesSummary(): String {
    if (series.isEmpty()) return ""
    val numeric = series.filter {
      it.kind == DataLogSeriesKind.DATA_LOG_SERIES_KIND_NUMERIC && it.sample_count > 0
    }
    if (numeric.isEmpty()) {
      return "${series.size} series"
    }
    val canonicalFirst = numeric.filter { it.canonical_id.isNotBlank() } +
      numeric.filter { it.canonical_id.isBlank() }
    val shown = canonicalFirst.take(MAX_SERIES_SUMMARY_ITEMS)
    val parts = shown.map { s -> s.formatRangeSummary() }
    val remaining = series.size - shown.size
    return if (remaining > 0) {
      "${parts.joinToString("; ")}; +$remaining more (${series.size} total)"
    } else {
      parts.joinToString("; ")
    }
  }

  private fun DataLogSeries.formatRangeSummary(): String {
    val label = short_name.trim().ifBlank { name.trim() }.ifBlank { "Series $column" }
    val cleanUnit = unit.trim()
    val unitSuffix = if (cleanUnit.isNotEmpty()) " $cleanUnit" else ""
    return "$label: ${formatSeriesNumber(min)}..${formatSeriesNumber(max)}$unitSuffix"
  }

  private fun formatSeriesNumber(value: Double): String {
    if (value.isNaN() || value.isInfinite()) return ""
    val nearestInt = kotlin.math.round(value)
    if (kotlin.math.abs(value - nearestInt) < 1e-4) {
      return nearestInt.toLong().toString()
    }
    return (kotlin.math.round(value * 10.0) / 10.0).toString()
  }

  private fun DataLog.formatDataLogFileCell(
    request: ExportRequest,
    dataLogManifest: DataLogExportManifest,
  ): String {
    val namePart = file_name.trim().ifBlank { dataLogId.value }
    val sizePart = if (raw_size_bytes > 0L) " (${formatExportFileSize(raw_size_bytes)})" else ""
    val base = "$namePart$sizePart"
    if (!request.includeRawDataLogs) return base
    val payload = dataLogManifest.byDataLogId[dataLogId.value]
    return if (payload != null) {
      "$base -> ${payload.relativePath}"
    } else {
      "$base -> [raw file unavailable]"
    }
  }

  private fun formatExportFileSize(bytes: Long): String =
    when {
      bytes < 1024L -> "$bytes B"
      bytes < 1024L * 1024L -> "${formatSeriesNumber(bytes / 1024.0)} KB"
      bytes < 1024L * 1024L * 1024L -> "${formatSeriesNumber(bytes / (1024.0 * 1024.0))} MB"
      else -> "${formatSeriesNumber(bytes / (1024.0 * 1024.0 * 1024.0))} GB"
    }

  private fun readme(
    thingExports: List<ThingExport>,
    formats: Set<ExportFormat>,
    request: ExportRequest,
    generatedAt: LocalDateTime,
    timeZone: TimeZone,
  ): String {
    val vocab = resolveReadmeVocabulary(thingExports)
    val allLogbook = thingExports.isNotEmpty() && thingExports.all { it.bundle.usesLogbookLayout() }
    val title = if (allLogbook) "SquawkIt Logbook Export" else "SquawkIt Maintenance Export"
    val scope = readmeScope(thingExports, vocab)
    val orderedFormats = listOf(ExportFormat.CSV, ExportFormat.XLSX, ExportFormat.PDF)
      .filter { it in formats }
    val formatsLabel = orderedFormats.joinToString(", ") { it.name }
    val archiveLayout = buildList {
      add("- This ZIP contains one folder per ${vocab.singular}:")
      thingExports.forEach { export ->
        val thing = export.bundle.thing
        val resolved = thing.templateOf()
        val category = resolved.display_name.ifBlank { resolved.id }
        val suffix = if (category.isNotBlank()) " ($category)" else ""
        add("  - ${thing.folderName()}/$suffix")
      }
      add("- Inside each ${vocab.singular} folder:")
      if (ExportFormat.CSV in formats) {
        add("  - `csv/` contains the per-table CSV files.")
      }
      if (ExportFormat.PDF in formats) {
        add("  - `*.pdf` is the ${vocab.singular} PDF reference export.")
      }
      add("  - `attachments/` contains bundled binary attachments when available.")
      if (ExportFormat.XLSX in formats) {
        add("  - `SquawkIt_Logs_*.xlsx` contains that ${vocab.singular}'s workbook export.")
      }
      add("- `manifest.json` contains machine-readable export metadata, table index, and attachment checksums.")
    }.joinToString("\n")

    val formatSections = buildList {
      if (ExportFormat.XLSX in formats) {
        add(
          listOf(
            "How to import into Google Sheets",
            "1. Extract this ZIP and open the ${vocab.singular} folder you want to import.",
            "2. Open https://sheets.google.com and create a new blank spreadsheet.",
            "3. File -> Import -> Upload -> choose that folder's SquawkIt_Logs_*.xlsx workbook.",
            "4. Select \"Replace spreadsheet\" and click \"Import data\".",
            "   The workbook already contains one tab for each exported table for that ${vocab.singular}.",
          ).joinToString("\n")
        )
      }
      if (ExportFormat.PDF in formats) {
        val pdfSummaryLead = if (ExportFormat.CSV in formats || ExportFormat.XLSX in formats) {
          val sources = listOfNotNull(
            "CSV".takeIf { ExportFormat.CSV in formats },
            "XLSX".takeIf { ExportFormat.XLSX in formats },
          ).joinToString("/")
          "PDFs mirror the same export data as the $sources tables, but format ${vocab.singular} metadata,\n" +
            "  component metadata, and ${vocab.peopleSingular} details as summary cards for easier review."
        } else {
          "PDFs present ${vocab.singular} metadata, component metadata, and ${vocab.peopleSingular} details\n" +
            "  as summary cards along with full record tables for easier review."
        }
        add(
          listOf(
            "PDF reference",
            "- A per-${vocab.singular} PDF summary is included directly inside each ${vocab.singular} folder.",
            "- $pdfSummaryLead",
          ).joinToString("\n")
        )
      }
      if (ExportFormat.CSV in formats) {
        val csvHeading = if (ExportFormat.XLSX in formats) {
          "CSV fallback"
        } else {
          "How to import CSV files into Google Sheets"
        }
        val firstCsvNames = thingExports
          .mapNotNull { it.tables.firstOrNull()?.csvPath }
          .distinct()
        val step2 = if (firstCsvNames.size == 1) {
          "2. Open the ${vocab.singular} folder you want to import, then choose `csv/${firstCsvNames.first()}`."
        } else {
          "2. Open the ${vocab.singular} folder you want to import, then choose its `csv/00_*_Info.csv` file (listed under Exported tables below)."
        }
        add(
          listOf(
            csvHeading,
            "1. Open https://sheets.google.com and create a new blank spreadsheet.",
            step2,
            "3. Select \"Insert new sheet(s)\" and click \"Import data\".",
            "   This adds the CSV as a new tab instead of replacing the current sheet.",
            "4. Repeat for each CSV in that ${vocab.singular} folder's `csv/` directory in the order they are numbered",
            "   (00, 01, 02, ...).",
            "   The numeric prefixes keep the tabs in order.",
            "5. After the last CSV, delete the default \"Sheet1\" tab.",
          ).joinToString("\n")
        )
      }
    }.joinToString("\n\n")

    val hasTables = ExportFormat.CSV in formats || ExportFormat.XLSX in formats
    val inventoryHeading = if (hasTables) "Exported tables" else "Exported files"
    val tableInventory = buildList {
      add(inventoryHeading)
      thingExports.forEach { export ->
        val folder = export.bundle.thing.folderName()
        add("- $folder/")
        if (hasTables) {
          val tabs = export.tables.joinToString(" -> ") { it.sheetName.displayTabName() }
          add("  Tabs: $tabs")
        }
        if (ExportFormat.CSV in formats) {
          val csvFiles = export.tables.joinToString(", ") { "csv/${it.csvPath}" }
          add("  CSV:  $csvFiles")
        }
        if (ExportFormat.XLSX in formats) {
          add("  XLSX: ${workbookFileName(export.bundle, generatedAt.date)}")
        }
        if (ExportFormat.PDF in formats) {
          add("  PDF:  $folder.pdf")
        }
      }
    }.joinToString("\n")

    val hasRawDataLogs = request.includeRawDataLogs ||
      thingExports.any { it.dataLogs.byDataLogId.isNotEmpty() }
    val includedFolderItems = buildList {
      addAll(orderedFormats.map { it.name })
      add("attachments")
      if (hasRawDataLogs) add("data_logs")
    }
    val notes = buildList {
      add("- Dates are YYYY-MM-DD in the export device's local time zone.")
      readmeMeterNote(thingExports)?.let(::add)
      if (hasTables) {
        add("- Multi-value cells hold one entry per line within a single quoted cell.")
      }
      add(
        "- Each ${vocab.singular} folder is self-contained. " +
          "${includedFolderItems.joinAsNaturalList()} stay together."
      )
      add(
        "- Attachment binaries are bundled under each ${vocab.singular} folder's " +
          "`attachments/` directory when available."
      )
      if (ExportFormat.XLSX in formats) {
        add("  They are not embedded in the XLSX workbook.")
      }
      add("  LINK-type attachments show the original URL.")
      if (hasRawDataLogs) {
        add(
          "- Raw flight data telemetry files are bundled under each ${vocab.singular} folder's " +
            "`data_logs/` directory when available."
        )
      }
      add("- This export is a snapshot. It does not update when logs change in SquawkIt.")
    }.joinToString("\n")

    val attachmentNotes = thingExports.mapNotNull { export ->
      val itemNotes = (export.attachments.notes + export.dataLogs.notes)
        .takeIf { it.isNotEmpty() }
        ?.joinToString(separator = "\n") { "- $it" }
      itemNotes?.let { "${export.bundle.thing.folderName()}\n$it" }
    }
      .takeIf { it.isNotEmpty() }
      ?.joinToString(separator = "\n\n")
      ?.let { "\nAttachment notes\n$it" }
      .orEmpty()

    return ReadmeTemplateRenderer(readmeTemplate).render(
      mapOf(
        "title" to title,
        "generated_at" to generatedAt.exportTimestamp(timeZone),
        "scope" to scope,
        "period" to request.dateRange.label(),
        "formats" to formatsLabel,
        "app_version" to appVersion,
        "archive_layout" to archiveLayout,
        "format_sections" to formatSections,
        "table_inventory" to tableInventory,
        "notes" to notes,
        "attachment_notes" to attachmentNotes,
      )
    )
  }

  private fun buildManifest(
    thingExports: List<ThingExport>,
    formats: Set<ExportFormat>,
    request: ExportRequest,
    generatedAt: LocalDateTime,
    timeZone: TimeZone,
  ): ExportArchiveManifest {
    val orderedFormats = listOf(ExportFormat.CSV, ExportFormat.XLSX, ExportFormat.PDF)
      .filter { it in formats }
      .map { it.name }
    val dateRange = when (val range = request.dateRange) {
      ExportDateRange.AllTime -> ManifestDateRange(
        kind = "ALL_TIME",
        label = range.label(),
      )

      is ExportDateRange.LastNMonths -> ManifestDateRange(
        kind = "LAST_N_MONTHS",
        label = range.label(),
        months = range.months,
      )

      is ExportDateRange.Custom -> ManifestDateRange(
        kind = "CUSTOM",
        label = range.label(),
        start = range.start.toString(),
        end = range.endInclusive.toString(),
      )
    }
    return ExportArchiveManifest(
      generatedAt = generatedAt.isoTimestamp(),
      timeZone = timeZone.id,
      appVersion = appVersion,
      dateRange = dateRange,
      formats = orderedFormats,
      includeRawDataLogs = request.includeRawDataLogs,
      things = thingExports.map { export ->
        val thing = export.bundle.thing
        val folder = thing.folderName()
        val template = thing.templateOf()
        val attachments = (
          export.bundle.logs.flatMap { it.attachments } +
            export.bundle.tasks.flatMap { it.attachments } +
            export.bundle.squawks.flatMap { it.attachments }
          )
          .distinctBy { Triple(it.id, it.url, it.open_page) }
          .map { att ->
            ManifestAttachment(
              id = att.id,
              name = att.name,
              type = att.manifestType(),
              mimeType = att.mime_type.takeIf { it.isNotBlank() },
              sizeBytes = att.size_bytes,
              sha256 = att.sha256.takeIf { it.isNotBlank() },
              relativePath = export.attachments.byAttachmentId[att.id]?.let { payload ->
                "$folder/${payload.relativePath}"
              },
              url = att.url.takeIf { it.isNotBlank() },
              dataLogId = att.data_log_id?.value?.takeIf { it.isNotBlank() },
              openPage = att.open_page,
            )
          }
        val dataLogs = if (export.bundle.hasDataLogsSection()) {
          export.bundle.dataLogs.map { dataLog ->
            val id = dataLog.dataLogId.value
            ManifestDataLog(
              id = id,
              fileName = dataLog.file_name.ifBlank { id },
              sizeBytes = dataLog.raw_size_bytes,
              sha256 = dataLog.raw_file?.sha256?.takeIf { it.isNotBlank() },
              relativePath = export.dataLogs.byDataLogId[id]?.let { payload ->
                "$folder/${payload.relativePath}"
              },
            )
          }
        } else {
          emptyList()
        }
        ManifestThing(
          id = thing.id,
          folder = folder,
          label = thing.displayLabel(template),
          templateId = template.id,
          templateVersion = template.version,
          category = template.display_name.ifBlank { template.id },
          workbookPath = if (ExportFormat.XLSX in formats) {
            "$folder/${workbookFileName(export.bundle, generatedAt.date)}"
          } else {
            null
          },
          pdfPath = if (ExportFormat.PDF in formats) "$folder/$folder.pdf" else null,
          tables = export.tables.map { table ->
            ManifestTable(
              sheetName = table.sheetName,
              csvPath = if (ExportFormat.CSV in formats) "$folder/csv/${table.csvPath}" else null,
              includeInPdf = table.includeInPdf,
              rowCount = table.rows.size,
            )
          },
          attachments = attachments,
          dataLogs = dataLogs,
          notes = export.attachments.notes + export.dataLogs.notes,
        )
      },
    )
  }

  private fun LocalDateTime.isoTimestamp(): String =
    "$date" +
      "T${hour.toString().padStart(2, '0')}:${minute.toString().padStart(2, '0')}:${
        second.toString().padStart(2, '0')
      }"

  private fun Attachment.manifestType(): String = when (type) {
    AttachmentType.ATTACHMENT_TYPE_IMAGE -> "IMAGE"
    AttachmentType.ATTACHMENT_TYPE_PDF -> "PDF"
    AttachmentType.ATTACHMENT_TYPE_LINK -> "LINK"
    AttachmentType.ATTACHMENT_TYPE_FILE -> "FILE"
    AttachmentType.ATTACHMENT_TYPE_DATA_LOG -> "DATA_LOG"
    AttachmentType.ATTACHMENT_TYPE_UNKNOWN -> "UNKNOWN"
  }

  private fun resolveReadmeVocabulary(thingExports: List<ThingExport>): ReadmeVocabulary {
    if (thingExports.isEmpty()) {
      return ReadmeVocabulary(singular = "item", plural = "items", peopleSingular = "person")
    }
    val lexicons = thingExports.map { it.bundle.lexicon() }
    val thingWords = lexicons.map { lexicon ->
      val singular = (lexicon.thing?.singular?.takeIf { it.isNotBlank() }
        ?: GenericLexicon.LEXICON.thing!!.singular).lowercase()
      val plural = (lexicon.thing?.plural?.takeIf { it.isNotBlank() } ?: "${singular}s").lowercase()
      ReadmeThingNoun(singular = singular, plural = plural)
    }
    val distinctThingSingulars = thingWords.map { it.singular }.distinct()
    val singular = if (distinctThingSingulars.size == 1) distinctThingSingulars.first() else "item"
    val plural = if (distinctThingSingulars.size == 1) thingWords.first().plural else "items"

    val distinctPeople = lexicons.map { lexicon ->
      (lexicon.technician?.singular?.takeIf { it.isNotBlank() }
        ?: GenericLexicon.LEXICON.technician!!.singular).lowercase()
    }.distinct()
    val peopleSingular = if (distinctPeople.size == 1) distinctPeople.first() else "person"

    return ReadmeVocabulary(
      singular = singular,
      plural = plural,
      peopleSingular = peopleSingular,
    )
  }

  private fun readmeScope(
    thingExports: List<ThingExport>,
    vocab: ReadmeVocabulary,
  ): String {
    if (thingExports.isEmpty()) return "0 items"
    if (thingExports.size > 1) return "${thingExports.size} ${vocab.plural}"
    val thing = thingExports.first().bundle.thing
    val template = thing.templateOf()
    val label = thing.displayLabel(template)
    val subtitle = thing.displaySubtitle(template)
    return when {
      label.isNotBlank() && subtitle.isNotBlank() -> "$label ($subtitle)"
      label.isNotBlank() -> label
      else -> thing.id.ifBlank { "1 ${vocab.singular}" }
    }
  }

  private fun readmeMeterNote(thingExports: List<ThingExport>): String? {
    val hasLogbookHours = thingExports.any { it.bundle.usesLogbookLayout() }
    val genericMeters = thingExports
      .filterNot { it.bundle.usesLogbookLayout() }
      .flatMap { export ->
        export.bundle.thing.template?.meters.orEmpty().map { meter ->
          val label = meter.label.ifBlank { meter.key }
          val unit = meter.unit_label.ifBlank { "units" }.lowercase()
          "$label in $unit"
        }
      }
      .distinct()
    return when {
      hasLogbookHours && genericMeters.isEmpty() ->
        "- Hour meters are decimal hours (1247.3, not 1247:18)."

      !hasLogbookHours && genericMeters.isNotEmpty() ->
        "- Meter readings include their template units (${genericMeters.joinToString(", ")})."

      hasLogbookHours && genericMeters.isNotEmpty() ->
        "- Meter readings follow each template's units " +
          "(decimal hours for aircraft logbooks; ${genericMeters.joinToString(", ")})."

      else -> null
    }
  }

  private fun String.displayTabName(): String =
    replace(Regex("^[0-9]+[a-z]?\\s+"), "")

  private fun List<String>.joinAsNaturalList(): String =
    when (size) {
      0 -> ""
      1 -> first()
      2 -> "${this[0]} and ${this[1]}"
      else -> "${dropLast(1).joinToString(", ")}, and ${last()}"
    }

  private fun buildPdfDocument(
    export: ThingExport,
    request: ExportRequest,
    generatedAt: LocalDateTime,
    timeZone: TimeZone,
  ): ThingPdfDocument {
    val thing = export.bundle.thing
    if (!export.bundle.usesLogbookLayout()) {
      return genericPdfDocument(export, request, generatedAt, timeZone)
    }
    val openSquawks =
      export.bundle.squawks.count { it.statusLabel() == "Open" }
    val currentReadings = export.bundle.resolvedCurrentReadingList(timeZone)
    val currentMeterRows = airplaneCurrentMeterRows(export.bundle, currentReadings)
    return ThingPdfDocument(
      title = thing.exportPdfTitle("Aircraft Export"),
      subtitle = thing.exportPdfSubtitle("SquawkIt logbook export PDF"),
      headerMeta = "${request.dateRange.label()} · ${generatedAt.exportTimestamp(timeZone)}",
      highlights = buildList {
        currentMeterRows.firstOrNull { (_, value) -> value.isNotBlank() }?.let { (label, value) ->
          add(
            PdfMetricTile(
              label = label.removePrefix("Current "),
              value = value,
              accent = PdfMetricAccent.PRIMARY,
            )
          )
        }
        add(PdfMetricTile("Log Entries", export.bundle.logs.size.toString()))
        add(PdfMetricTile("Tasks", export.bundle.tasks.size.toString()))
        add(PdfMetricTile("Squawks", export.bundle.squawks.size.toString()))
        add(
          PdfMetricTile(
            label = "Open Squawks",
            value = openSquawks.toString(),
            accent = if (openSquawks > 0) PdfMetricAccent.WARNING else PdfMetricAccent.NEUTRAL,
          )
        )
        if (export.bundle.hasDataLogsSection() && export.bundle.dataLogs.isNotEmpty()) {
          add(PdfMetricTile("Data Logs", export.bundle.dataLogs.size.toString()))
        }
      },
      summarySections = buildList {
        val identityFields = thing.airplaneIdentityFields(tailFallback = thing.id)
          .let { fields -> fields.filter { (_, v) -> v.isNotBlank() }.ifEmpty { fields } }
        val aircraftCard = PdfSummaryCard(
          title = "Aircraft",
          rows = identityFields.map { (label, value) -> PdfSummaryRow(label, value) },
        )
        val summaryCard = PdfSummaryCard(
          title = "Summary",
          rows = buildList {
            add(
              PdfSummaryRow(
                "Engines",
                thing.allComponentsInSlot(SlotKeys.ENGINE).size.toString(),
              )
            )
            add(
              PdfSummaryRow(
                "Propellers",
                thing.allComponentsInSlot(SlotKeys.PROPELLER).size.toString(),
              )
            )
            currentMeterRows
              .filter { (_, value) -> value.isNotBlank() }
              .forEach { (label, value) ->
                add(PdfSummaryRow(label, value))
              }
            add(
              PdfSummaryRow(
                "Total Log Entries",
                export.bundle.logs.size.toString(),
              )
            )
            add(
              PdfSummaryRow(
                "Total Squawks",
                export.bundle.squawks.size.toString(),
              )
            )
            add(PdfSummaryRow("Open Squawks", openSquawks.toString()))
          },
        )
        val exportCard = buildExportSummaryCard(
          thing = thing,
          notes = export.attachments.notes + export.dataLogs.notes,
          request = request,
          generatedAt = generatedAt,
          timeZone = timeZone,
        )
        add(
          PdfSummarySection(
            title = "Overview",
            cards = listOf(aircraftCard, summaryCard, exportCard),
            layout = PdfCardLayout.GRID,
            maxColumns = 2,
          )
        )
        export.bundle.collaboratorPdfSection()?.let(::add)
        val componentCards = thing.allComponentsInSlot(SlotKeys.ENGINE)
          .flatMapIndexed { index, engine ->
            buildList {
              val engineRows = listOf(
                PdfSummaryRow("Make", engine.make),
                PdfSummaryRow("Model", engine.model),
                PdfSummaryRow("Serial", engine.serial),
              ).nonBlankOrAll()
              add(
                PdfSummaryCard(
                  title = engineCardTitle(thing, index),
                  rows = engineRows,
                  nestLevel = 0,
                )
              )
              engine.childInSlot(SlotKeys.PROPELLER)
                ?.let { propeller ->
                  val propRows = buildList {
                    add(PdfSummaryRow("Hub Make", propeller.make.orEmpty()))
                    add(PdfSummaryRow("Hub Model", propeller.model.orEmpty()))
                    add(PdfSummaryRow("Hub Serial", propeller.serial.orEmpty()))
                    propeller.childrenInSlot(SlotKeys.BLADE)
                      .forEachIndexed { bladeIndex, blade ->
                        add(
                          PdfSummaryRow(
                            "Blade ${bladeIndex + 1}",
                            listOf(
                              blade.make,
                              blade.model,
                              blade.serial,
                            ).filter { it.isNotBlank() }
                              .joinToString(" · ")
                          )
                        )
                      }
                  }.nonBlankOrAll()
                  add(
                    PdfSummaryCard(
                      title = propellerCardTitle(thing, index),
                      rows = propRows,
                      nestLevel = 1,
                      groupKey = "engine-$index",
                    )
                  )
                }
            }
          }
        if (componentCards.isNotEmpty()) {
          add(
            PdfSummarySection(
              title = "Components",
              cards = componentCards,
              layout = PdfCardLayout.GRID,
              maxColumns = 3,
            )
          )
        }
        val technicians = export.bundle.techniciansById.values.sortedBy { it.name }
        val showProfile = technicians.any { it.hasAccountProvenance(export.bundle) }
        val technicianCards = technicians.map { technician ->
          val roles = technician.derivedRolesLabel()
          val rows = buildList {
            add(PdfSummaryRow("Cert Type", technician.certTypeLabel()))
            add(PdfSummaryRow("Cert #", technician.certNumbers()))
            add(
              PdfSummaryRow(
                "Cert Expiration",
                technician.certExpirations(timeZone),
              )
            )
            if (roles.isNotBlank()) add(PdfSummaryRow("Roles", roles))
            if (showProfile) {
              add(PdfSummaryRow("Profile", technician.provenanceLabel(export.bundle)))
            }
          }.nonBlankOrAll()
          PdfSummaryCard(
            title = technician.name.ifBlank { "Technician" },
            rows = rows,
          )
        }
        if (technicianCards.isNotEmpty()) {
          add(
            PdfSummarySection(
              title = "Technicians",
              cards = technicianCards,
              layout = PdfCardLayout.GRID,
              maxColumns = 3,
            )
          )
        }
      },
      tableSections = export.tables
        .filter { it.includeInPdf }
        .map { table ->
          PdfTableSection(
            title = table.sheetName.removePrefix(export.sheetPrefix),
            rows = table.rows.dropMetadataPrelude(),
          )
        },
    )
  }

  /**
   * The generic PDF: identity from the template's spec fields, and component cards from whatever
   * slots it declares rather than engines and propellers.
   */
  private fun genericPdfDocument(
    export: ThingExport,
    request: ExportRequest,
    generatedAt: LocalDateTime,
    timeZone: TimeZone,
  ): ThingPdfDocument {
    val bundle = export.bundle
    val thing = bundle.thing
    val template = thing.template
    val lexicon = bundle.lexicon()
    val thingWord = LexiconFormatter.titleCase(
      lexicon.thing ?: GenericLexicon.LEXICON.thing!!
    )
    val currentReadings = bundle.resolvedCurrentReadingList(timeZone)
    val meterRows = genericCurrentMeterRows(bundle, currentReadings)
    val logWord = LexiconFormatter.titleCasePlural(
      lexicon.log ?: GenericLexicon.LEXICON.log!!
    )
    val taskWord = LexiconFormatter.titleCasePlural(
      lexicon.task ?: GenericLexicon.LEXICON.task!!
    )
    val squawkWord = LexiconFormatter.titleCasePlural(
      lexicon.squawk ?: GenericLexicon.LEXICON.squawk!!
    )
    val openSquawks = bundle.squawks.count { it.statusLabel() == "Open" }
    return ThingPdfDocument(
      title = thing.exportPdfTitle("$thingWord Export"),
      subtitle = thing.exportPdfSubtitle(
        "SquawkIt ${LexiconFormatter.lowerFirst(thingWord)} export PDF"
      ),
      headerMeta = "${request.dateRange.label()} · ${generatedAt.exportTimestamp(timeZone)}",
      highlights = buildList {
        meterRows.firstOrNull { (_, value) -> value.isNotBlank() }?.let { (label, value) ->
          add(
            PdfMetricTile(
              label = label.removePrefix("Current "),
              value = value,
              accent = PdfMetricAccent.PRIMARY,
            )
          )
        }
        add(PdfMetricTile(logWord, bundle.logs.size.toString()))
        add(PdfMetricTile(taskWord, bundle.tasks.size.toString()))
        add(PdfMetricTile(squawkWord, bundle.squawks.size.toString()))
        add(
          PdfMetricTile(
            label = "Open $squawkWord",
            value = openSquawks.toString(),
            accent = if (openSquawks > 0) PdfMetricAccent.WARNING else PdfMetricAccent.NEUTRAL,
          )
        )
      },
      summarySections = buildList {
        val identityFields = thing.exportIdentityFields(nameFallback = thing.id)
          .let { fields -> fields.filter { (_, v) -> v.isNotBlank() }.ifEmpty { fields } }
        val thingCard = PdfSummaryCard(
          title = thingWord,
          rows = identityFields.map { (label, value) -> PdfSummaryRow(label, value) },
        )
        val summaryCard = PdfSummaryCard(
          title = "Summary",
          rows = buildList {
            if (template?.capabilities?.components == true && thing.components.isNotEmpty()) {
              val componentWord = LexiconFormatter.titleCasePlural(
                lexicon.component ?: GenericLexicon.LEXICON.component!!
              )
              add(
                PdfSummaryRow(
                  componentWord,
                  countComponents(thing.components).toString(),
                )
              )
            }
            meterRows
              .filter { (_, value) -> value.isNotBlank() }
              .forEach { (label, value) ->
                add(PdfSummaryRow(label, value))
              }
            add(PdfSummaryRow("Total $logWord", bundle.logs.size.toString()))
            add(PdfSummaryRow("Total $squawkWord", bundle.squawks.size.toString()))
            add(PdfSummaryRow("Open $squawkWord", openSquawks.toString()))
          },
        )
        val exportCard = buildExportSummaryCard(
          thing = thing,
          notes = export.attachments.notes + export.dataLogs.notes,
          request = request,
          generatedAt = generatedAt,
          timeZone = timeZone,
        )
        add(
          PdfSummarySection(
            title = "Overview",
            cards = listOf(thingCard, summaryCard, exportCard),
            layout = PdfCardLayout.GRID,
            maxColumns = 2,
          )
        )
        bundle.collaboratorPdfSection()?.let(::add)
        // Whatever the template declares, walked recursively with slot metadata and spec fields.
        val componentCards = collectExportComponents(thing, template)
          .map { entry ->
            val nestLevel = if (entry.parentPathLabel.isBlank()) {
              0
            } else {
              (entry.parentPathLabel.count { it == '>' } + 1).coerceAtMost(3)
            }
            val detailRows = buildList {
              entry.declaredFields.forEach { field ->
                add(
                  PdfSummaryRow(
                    field.exportLabel(),
                    entry.component.valueOf(field),
                  )
                )
              }
              entry.specFields.forEach { spec ->
                add(PdfSummaryRow(spec.label, spec.value))
              }
            }.let { rows ->
              val nonBlank = rows.filter { it.value.isNotBlank() }
              when {
                nonBlank.isNotEmpty() -> nonBlank
                entry.parentPathLabel.isBlank() -> rows
                else -> emptyList()
              }
            }
            PdfSummaryCard(
              title = entry.cardTitle,
              rows = buildList {
                if (entry.parentPathLabel.isNotBlank()) {
                  add(PdfSummaryRow("Parent", entry.parentPathLabel))
                }
                addAll(detailRows)
              },
              nestLevel = nestLevel,
              groupKey = entry.parentPathLabel,
            )
          }
        if (componentCards.isNotEmpty()) {
          add(
            PdfSummarySection(
              title = "Components",
              cards = componentCards,
              layout = PdfCardLayout.GRID,
              maxColumns = 3,
            )
          )
        }
        // The credentials are the person's, not the Thing's, so they belong in every layout — a
        // household electrician has a license number for the same reason an A&P does (#684). Rows
        // for credentials nobody recorded are dropped rather than exported blank.
        val technicians = bundle.techniciansById.values.sortedBy { it.name }
        val showProfile = technicians.any { it.hasAccountProvenance(bundle) }
        val technicianCards = technicians.map { technician ->
          val roles = technician.derivedRolesLabel()
          PdfSummaryCard(
            title = technician.name.ifBlank { "Unnamed" },
            rows = listOfNotNull(
              technician.certTypeLabel()
                .takeIf { it.isNotBlank() }
                ?.let { PdfSummaryRow("Certifications", it) },
              technician.certNumbers()
                .takeIf { it.isNotBlank() }
                ?.let { PdfSummaryRow("Numbers", it) },
              technician.certExpirations(timeZone)
                .takeIf { it.isNotBlank() }
                ?.let { PdfSummaryRow("Expiration", it) },
              roles.takeIf { it.isNotBlank() }
                ?.let { PdfSummaryRow("Roles", it) },
              if (showProfile) {
                PdfSummaryRow("Profile", technician.provenanceLabel(bundle))
              } else {
                null
              },
            ),
          )
        }
        if (technicianCards.isNotEmpty()) {
          add(
            PdfSummarySection(
              title = LexiconFormatter.titleCasePlural(
                lexicon.technician ?: GenericLexicon.LEXICON.technician!!
              ),
              cards = technicianCards,
              layout = PdfCardLayout.GRID,
              maxColumns = 3,
            )
          )
        }
      },
      tableSections = export.tables
        .filter { it.includeInPdf }
        .map { table ->
          PdfTableSection(
            title = table.sheetName.removePrefix(export.sheetPrefix),
            rows = table.rows.dropMetadataPrelude(),
          )
        },
    )
  }

  private fun ThingTemplate?.findComponentSlot(slotKey: String): ComponentSlot? {
    fun search(slots: List<ComponentSlot>): ComponentSlot? {
      slots.forEach { slot ->
        if (slot.slot_key == slotKey) return slot
        search(slot.children)?.let { return it }
      }
      return null
    }
    return this?.let { search(it.component_slots) }
  }

  /* -- EXPORT_LAYOUT_GENERIC ------------------------------------------------------------------ */

  /**
   * Whether this Thing exports as the aviation paper logbook.
   *
   * Null DNA counts as the logbook: a Thing that predates templates can only be an aeroplane, the
   * same reading [usesComponentTypes] takes. `EXPORT_LAYOUT_UNKNOWN` counts as it too — a template
   * that forgot to declare one is likelier to be an authoring slip than a request for a layout the
   * user has never seen.
   */
  private fun ThingBundle.usesLogbookLayout(): Boolean =
    thing.template?.capabilities?.export_layout != ExportLayout.EXPORT_LAYOUT_GENERIC

  /**
   * The generic layout: identity from the template's spec fields, one work-history table, and the
   * shared task / defect / people tables.
   *
   * The airframe / engine / propeller split is what a paper logbook *is*; a thing that is not an
   * aeroplane has one work history, and three tabs naming parts it does not have were three tabs
   * of noise (#770).
   */
  private fun genericTables(
    bundle: ThingBundle,
    request: ExportRequest,
    attachments: AttachmentExportManifest,
    dataLogs: DataLogExportManifest = DataLogExportManifest(),
    currentReadings: List<CurrentReading>,
    generatedAt: LocalDateTime,
    timeZone: TimeZone,
  ): List<LogbookExportTable> {
    val lexicon = bundle.lexicon()
    val thingWord = LexiconFormatter.titleCase(
      lexicon.thing ?: GenericLexicon.LEXICON.thing!!
    )
    val logWord = LexiconFormatter.titleCasePlural(
      lexicon.log ?: GenericLexicon.LEXICON.log!!
    )
    val taskWord = LexiconFormatter.titleCasePlural(
      lexicon.task ?: GenericLexicon.LEXICON.task!!
    )
    val squawkWord =
      LexiconFormatter.titleCasePlural(
        lexicon.squawk ?: GenericLexicon.LEXICON.squawk!!
      )
    val personWord =
      LexiconFormatter.titleCasePlural(
        lexicon.technician ?: GenericLexicon.LEXICON.technician!!
      )
    val exportComponents = collectExportComponents(bundle.thing, bundle.thing.template)
    return buildList {
      add(
        LogbookExportTable(
          csvPath = "00_${thingWord.fileToken()}_Info.csv",
          sheetName = "00 $thingWord Info",
          rows = genericInfoRows(
            bundle,
            request,
            currentReadings,
            generatedAt,
            timeZone
          ),
          includeInPdf = false,
        )
      )
      if (exportComponents.isNotEmpty()) {
        add(
          LogbookExportTable(
            csvPath = "00b_Components.csv",
            sheetName = "00b Components",
            rows = genericComponentTableRows(exportComponents),
            includeInPdf = false,
          )
        )
      }
      add(
        LogbookExportTable(
          csvPath = "01_${logWord.fileToken()}.csv",
          sheetName = "01 $logWord",
          rows = genericLogRows(bundle, attachments, currentReadings, timeZone),
        )
      )
      add(
        LogbookExportTable(
          csvPath = "10_${taskWord.fileToken()}.csv",
          sheetName = "10 $taskWord",
          rows = complianceRows(bundle, attachments, timeZone),
        )
      )
      add(
        LogbookExportTable(
          csvPath = "11_${squawkWord.fileToken()}.csv",
          sheetName = "11 $squawkWord",
          rows = squawkRows(bundle, attachments, timeZone),
        )
      )
      val exportComments = bundle.exportableComments()
      if (exportComments.isNotEmpty()) {
        add(
          LogbookExportTable(
            csvPath = "12_Comments.csv",
            sheetName = "12 Comments",
            rows = commentRows(bundle, exportComments, timeZone),
          )
        )
      }
      if (bundle.hasDataLogsSection() && bundle.dataLogs.isNotEmpty()) {
        add(
          LogbookExportTable(
            csvPath = "15_Data_Logs.csv",
            sheetName = "15 Data Logs",
            rows = dataLogRows(bundle, request, dataLogs, timeZone),
          )
        )
      }
      add(
        LogbookExportTable(
          csvPath = "20_${personWord.fileToken()}.csv",
          sheetName = "20 $personWord",
          rows = technicianRows(bundle, timeZone),
          includeInPdf = false,
        )
      )
    }
  }

  /**
   * Identity from what the template declares, not from Tail Number / Make / Model / Serial.
   *
   * A home has an address and a year built and none of the four; asking for them produced four
   * blank rows and no address.
   */
  /**
   * Every identity row the export prints: the Thing's name, what the template declares, then the
   * fields the user named themselves under the words they chose (#781).
   *
   * **The name row is skipped when a declared field already prints it.** `custom` names itself
   * through a `title_candidate` spec field labelled "Name", so printing `Thing.name` above it put
   * the same string in the table twice. Every other preset derives its name from fields with
   * different labels, and keeps the row.
   *
   * Declared fields keep their blank cells — a column that exists and is empty is information —
   * while an unnamed custom field with a non-blank value exports under `"Detail N"` (#1472) and a
   * row that is blank in both label and value is dropped.
   */
  private fun Thing.exportIdentityFields(nameFallback: String = ""): List<FieldValue> {
    val declared = template?.spec_fields.orEmpty()
    val titleValue = declared.firstOrNull { it.title_candidate }
      ?.let { specValue(it.key) }
      .orEmpty()
    return buildList {
      if (name.isBlank() || name != titleValue) {
        add(FieldValue("Name", name.ifBlank { nameFallback }))
      }
      declared.forEach { field ->
        add(FieldValue(field.label.ifBlank { field.key }, specValue(field.key)))
      }
      addAll(customExportFields())
    }
  }

  private fun Thing.airplaneIdentityFields(tailFallback: String = ""): List<FieldValue> {
    val tailNumber = specValue(SpecKeys.TAIL_NUMBER)
    val trimmedName = name.trim()
    return buildList {
      if (trimmedName.isNotBlank() && !trimmedName.equals(tailNumber.trim(), ignoreCase = true)) {
        add(FieldValue("Name", trimmedName))
      }
      add(FieldValue("Tail Number", tailNumber.ifBlank { tailFallback }))
      add(FieldValue("Make", specValue(SpecKeys.MAKE)))
      add(FieldValue("Model", specValue(SpecKeys.MODEL)))
      add(FieldValue("Serial Number", specValue(SpecKeys.SERIAL)))
      addAll(customExportFields())
    }
  }

  private fun Thing.customExportFields(): List<FieldValue> =
    customSpecs().mapIndexedNotNull { index, spec ->
      val label = spec.label.trim()
      if (label.isEmpty() && spec.value_.isBlank()) return@mapIndexedNotNull null
      val resolvedLabel = label.ifEmpty {
        val number = spec.key.removePrefix(SpecKeys.CUSTOM_PREFIX).toIntOrNull()
        "Detail ${number ?: (index + 1)}"
      }
      FieldValue(resolvedLabel, spec.value_)
    }

  private fun Thing.exportTemplateMetadataRows(): List<FieldValue> {
    val resolved = templateOf()
    val category = resolved.display_name.ifBlank { resolved.id }
    val versionLabel = buildString {
      if (resolved.id.isNotBlank()) append(resolved.id)
      if (resolved.version > 0) {
        if (isNotEmpty()) append(' ')
        append('v')
        append(resolved.version)
      }
    }
    return buildList {
      if (category.isNotBlank()) add(FieldValue("Category", category))
      if (versionLabel.isNotBlank()) add(FieldValue("Template Version", versionLabel))
    }
  }

  private fun Thing.exportPdfTitle(fallback: String): String =
    displayLabel(templateOf())
      .ifBlank { id }
      .ifBlank { fallback }

  private fun Thing.exportPdfSubtitle(baseSubtitle: String): String =
    listOf(displaySubtitle(templateOf()), baseSubtitle)
      .filter { it.isNotBlank() }
      .joinToString(" · ")

  private fun genericInfoRows(
    bundle: ThingBundle,
    request: ExportRequest,
    currentReadings: List<CurrentReading>,
    generatedAt: LocalDateTime,
    timeZone: TimeZone,
  ): List<List<String>> {
    val thing = bundle.thing
    val lexicon = bundle.lexicon()
    return buildList {
      add(listOf("Field", "Value"))
      thing.exportIdentityFields()
        .forEach { (label, value) -> add(listOf(label, value)) }
      genericCurrentMeterRows(
        bundle,
        currentReadings
      ).forEach { (label, value) ->
        add(listOf(label, value))
      }
      add(
        listOf(
          "Total ${LexiconFormatter.titleCasePlural(lexicon.log ?: GenericLexicon.LEXICON.log!!)}",
          bundle.logs.size.toString(),
        )
      )
      val squawkWord =
        LexiconFormatter.titleCasePlural(
          lexicon.squawk ?: GenericLexicon.LEXICON.squawk!!
        )
      add(listOf("Total $squawkWord", bundle.squawks.size.toString()))
      add(
        listOf(
          "Open $squawkWord",
          bundle.squawks.count { it.statusLabel() == "Open" }
            .toString(),
        )
      )
      add(listOf("Export Generated", generatedAt.exportTimestamp(timeZone)))
      add(listOf("Export Period", request.dateRange.label()))
      add(listOf("Export App Version", appVersion))
      thing.exportTemplateMetadataRows()
        .forEach { (label, value) -> add(listOf(label, value)) }
      bundle.collaboratorInfoRows()
        .forEach { add(it) }
    }
  }

  private fun ThingBundle.collaboratorInfoRows(): List<List<String>> {
    if (collaborators.isEmpty()) return emptyList()
    val lexicon = lexicon()
    return buildList {
      add(listOf("Collaborators", collaborators.size.toString()))
      collaborators.forEachIndexed { index, collaborator ->
        add(
          listOf(
            "Collaborator ${index + 1}",
            "${collaborator.displayName} - ${collaborator.roleLabel(lexicon)}",
          )
        )
      }
    }
  }

  private fun buildExportSummaryCard(
    thing: Thing,
    notes: List<String>,
    request: ExportRequest,
    generatedAt: LocalDateTime,
    timeZone: TimeZone,
  ): PdfSummaryCard = PdfSummaryCard(
    title = "Export",
    fullWidth = true,
    rows = buildList {
      add(PdfSummaryRow("Generated", generatedAt.exportTimestamp(timeZone)))
      add(PdfSummaryRow("Period", request.dateRange.label()))
      add(PdfSummaryRow("App Version", appVersion))
      thing.exportTemplateMetadataRows()
        .forEach { (label, value) -> add(PdfSummaryRow(label, value)) }
      add(
        PdfSummaryRow(
          "Attachment Notes",
          notes.joinToString(separator = "\n")
            .ifBlank { "None" },
        )
      )
    },
  )

  private fun List<PdfSummaryRow>.nonBlankOrAll(): List<PdfSummaryRow> {
    val nonBlank = filter { it.value.isNotBlank() }
    return nonBlank.ifEmpty { this }
  }

  private fun ThingBundle.collaboratorPdfSection(): PdfSummarySection? {
    if (collaborators.isEmpty()) return null
    val lexicon = lexicon()
    return PdfSummarySection(
      title = "Collaborators",
      cards = listOf(
        PdfSummaryCard(
          rows = collaborators.map { collaborator ->
            PdfSummaryRow(
              label = collaborator.roleLabel(lexicon),
              value = collaborator.displayName,
            )
          }
        )
      ),
      layout = PdfCardLayout.GRID,
      maxColumns = 2,
    )
  }

  private fun ExportCollaborator.roleLabel(lexicon: Lexicon): String = when (role) {
    ShareRole.OWNER -> if (isHost) "Owner (Host)" else "Co-owner"
    ShareRole.TECHNICIAN -> {
      val noun = lexicon.technician
      val singular = noun?.singular?.trim().orEmpty()
      if (noun == null || singular.isBlank() || singular.equals("person", ignoreCase = true)) {
        "Contributor"
      } else {
        LexiconFormatter.titleCase(noun)
      }
    }
  }

  /**
   * One work-history table. Its meter columns are whatever the template declares — an Odometer for
   * a car, nothing at all for a home.
   *
   * Every log appears. The logbook layout files rows by [ComponentType], which outside aviation is
   * always `COMPONENT_UNKNOWN`, so filtering by it here would drop every row (#770).
   */
  private fun genericLogRows(
    bundle: ThingBundle,
    attachments: AttachmentExportManifest,
    currentReadings: List<CurrentReading>,
    timeZone: TimeZone,
  ): List<List<String>> =
    buildList {
      val template = bundle.thing.template
      val lexicon = bundle.lexicon()
      val meters = template?.meters.orEmpty()
      val declaredSeries = meters.flatMap { meter ->
        resolveGenericMeterSeries(
          thing = bundle.thing,
          meter = meter,
          attributedLogs = bundle.logs,
          currentReadings = currentReadings,
          includeUnassigned = bundle.logs.hasUnattributedReading(meter.key),
        )
      }
      val extraSeries = resolveExtraMeterSeriesForTable(
        template = template,
        excludedKeys = meters.map { it.key }.toSet(),
        logs = bundle.logs,
      )
      val allMeterSeries = declaredSeries + extraSeries
      // Only when a log actually names one: the column is the component's serial, since
      // ComponentType cannot name a part outside aviation.
      val showComponent = bundle.logs.any { it.component_serial.isNotBlank() }
      // A reference number is an AD or a service bulletin. A preset with compliance off has no
      // field that fills one, so the column could only ever be empty unless legacy data exists.
      val showReferences =
        template?.capabilities?.compliance == true ||
          bundle.logs.any { it.referenceNumbers(bundle).isNotBlank() }
      val showCertifications = bundle.shouldShowCertifications()
      val taskWord = LexiconFormatter.titleCasePlural(
        lexicon.task ?: GenericLexicon.LEXICON.task!!
      )
      val squawkWord =
        LexiconFormatter.titleCasePlural(
          lexicon.squawk ?: GenericLexicon.LEXICON.squawk!!
        )
      val personWord =
        LexiconFormatter.titleCase(
          lexicon.technician ?: GenericLexicon.LEXICON.technician!!
        )
      add(
        buildList {
          add("Date")
          allMeterSeries.forEach { add(it.columnHeader) }
          add("Work Description")
          if (showComponent) add("Component Serial")
          add("$taskWord Completed")
          if (showReferences) add("Reference Numbers")
          add("$squawkWord Addressed")
          add(personWord)
          if (showCertifications) {
            add("Cert Type")
            add("Cert #")
          }
          add("Attachments")
        }
      )
      bundle.logs.forEach { log ->
        val technician = log.resolveTechnician(bundle)
        add(
          buildList {
            add(log.timestamp.date(timeZone))
            allMeterSeries.forEach { series ->
              add(
                log.readingForSeries(series)
                  .meterCell(bundle, series.meterKey)
              )
            }
            add(log.work_description)
            if (showComponent) add(log.component_serial)
            add(log.inspectionTitles(bundle))
            if (showReferences) add(log.referenceNumbers(bundle))
            add(log.squawkTitles(bundle))
            add(technician?.name.orEmpty())
            if (showCertifications) {
              add(technician.certTypeLabel())
              add(technician.certNumbers())
            }
            add(log.attachments.attachmentCell(attachments, bundle))
          }
        )
      }
    }

  private fun ThingBundle.lexicon(): Lexicon =
    templateRegistry.lexiconFor(thing.templateOf())

  private fun ThingBundle.shouldShowCertifications(): Boolean =
    usesLogbookLayout() ||
      thing.template?.certifications.orEmpty().isNotEmpty() ||
      techniciansById.values.any { it.resolvedCertifications().isNotEmpty() } ||
      logs.any { it.resolveTechnician(this)?.resolvedCertifications().orEmpty().isNotEmpty() }

  /** A lexicon word as a path segment — "Service Records" -> "Service_Records". */
  private fun String.fileToken(): String =
    trim().replace(Regex("[^A-Za-z0-9]+"), "_")
      .trim('_')
      .ifBlank { "Records" }

  private fun logbookRow(
    bundle: ThingBundle,
    attachments: AttachmentExportManifest,
    log: MaintenanceLog,
    meterValues: List<Double?>,
    timeZone: TimeZone,
    componentLabel: String? = null,
    componentSerial: String? = null,
    extraMeterCells: List<String> = emptyList(),
  ): List<String> {
    val technician = log.resolveTechnician(bundle)
    return buildList {
      add(log.timestamp.date(timeZone))
      componentLabel?.let(::add)
      componentSerial?.let(::add)
      meterValues.forEach { value -> add(value.formatHours()) }
      addAll(extraMeterCells)
      add(log.work_description)
      add(log.inspectionTitles(bundle))
      add(log.referenceNumbers(bundle))
      add(log.squawkTitles(bundle))
      add(technician?.name.orEmpty())
      add(technician.certTypeLabel())
      add(technician.certNumbers())
      add(log.attachments.attachmentCell(attachments, bundle))
    }
  }

  private fun csvEntry(
    path: String,
    rows: List<List<String>>
  ): ZipEntryPayload =
    textEntry(path, CsvWriter.write(rows))

  private fun textEntry(path: String, text: String): ZipEntryPayload =
    ZipEntryPayload(path = path, bytes = text.encodeToByteArray())

  private fun MaintenanceLog.resolveTechnician(bundle: ThingBundle): Technician? =
    technician?.takeIf { it.name.isNotBlank() }
      ?: bundle.techniciansById[technician_id]

  private fun engineCsvName(thing: Thing, index: Int): String =
    if (thing.allComponentsInSlot(SlotKeys.ENGINE).size <= 1) "02_Engine.csv"
    else "02_Engine_${index + 1}.csv"

  private fun propellerCsvName(thing: Thing, index: Int): String =
    if (thing.allComponentsInSlot(SlotKeys.PROPELLER).size <= 1) "03_Propeller.csv"
    else "03_Propeller_${index + 1}.csv"

  private fun engineSheetName(thing: Thing, index: Int): String =
    if (thing.allComponentsInSlot(SlotKeys.ENGINE).size <= 1) "02 Engine"
    else "02 Engine ${index + 1}"

  private fun propellerSheetName(thing: Thing, index: Int): String =
    if (thing.allComponentsInSlot(SlotKeys.PROPELLER).size <= 1) "03 Prop"
    else "03 Prop ${index + 1}"

  private fun engineCardTitle(thing: Thing, index: Int): String =
    if (thing.allComponentsInSlot(SlotKeys.ENGINE).size <= 1) "Engine"
    else "Engine ${index + 1}"

  private fun propellerCardTitle(thing: Thing, index: Int): String =
    if (thing.allComponentsInSlot(SlotKeys.PROPELLER).size <= 1) "Propeller"
    else "Propeller ${index + 1}"

  private fun MaintenanceLog.inspectionTitles(bundle: ThingBundle): String =
    inspection_ids.joinToString("\n") { id ->
      bundle.tasksById[id]?.title ?: "[deleted]"
    }

  private fun MaintenanceLog.referenceNumbers(bundle: ThingBundle): String =
    inspection_ids.mapNotNull { id ->
      bundle.tasksById[id]?.reference_number?.takeIf(
        String::isNotBlank
      )
    }
      .joinToString("\n")

  private fun MaintenanceLog.squawkTitles(bundle: ThingBundle): String =
    squawk_ids.joinToString("\n") { id ->
      bundle.squawksById[id]?.title ?: "[deleted]"
    }

  private fun List<Attachment>.attachmentCell(
    manifest: AttachmentExportManifest,
    bundle: ThingBundle,
  ): String =
    joinToString("\n") { attachment ->
      val name =
        attachment.name.ifBlank { attachment.id.ifBlank { "Attachment" } }
      val pageSuffix = attachment.open_page.takeIf { it > 0 }?.let { " (p. $it)" }.orEmpty()
      if (attachment.type == AttachmentType.ATTACHMENT_TYPE_LINK) {
        "$name$pageSuffix -> ${attachment.url.ifBlank { attachment.download_url }}"
      } else if (attachment.type == AttachmentType.ATTACHMENT_TYPE_DATA_LOG) {
        // The bytes stay with the record in V1 (data log design §9.1); name it so the row is legible.
        val duration =
          attachment.data_log_id?.value?.let { bundle.dataLogDurationsById[it] }
        if (duration != null) "$name (data log, ${formatDuration(duration)})" else "$name (data log)"
      } else {
        val payload = manifest.byAttachmentId[attachment.id]
        if (payload != null) "$name$pageSuffix -> ${payload.relativePath}" else "$name$pageSuffix -> [attachment unavailable]"
      }
    }

  private fun List<InspectionRule>.scheduleLabel(
    bundle: ThingBundle,
    timeZone: TimeZone,
  ): String =
    joinToString("\n") { rule ->
      when {
        rule.time_rule != null -> rule.time_rule!!.run {
          val base = when {
            interval_days > 0 -> "Every $interval_days days"
            interval_years > 0 -> "Every $interval_years years"
            interval_months > 0 -> "Every $interval_months months"
            else -> "Every 12 months"
          }
          val created = creation_date?.takeIf { it.getEpochSecond() > 0L }?.date(timeZone)
          val qualifiers = listOfNotNull(
            "anniversary".takeIf { due_on_anniversary && interval_days <= 0 },
            created?.let { "from $it" },
          )
          if (qualifiers.isEmpty()) base else "$base (${qualifiers.joinToString(", ")})"
        }

        rule.meter_rule != null -> rule.meter_rule!!.run {
          val template = bundle.thing.template
          val amount =
            template.formatMeterNumber(meter_key, interval.toDouble())
          val unit = template.meterUnit(meter_key)
            .lowercase()
          // The unit alone is ambiguous where several meters share it — an aeroplane has three
          // in hours — so the meter's own name follows it.
          template.meter(meter_key)
            ?.let { "Every $amount $unit (${it.label})" }
            ?: "Every $amount $unit"
        }

        rule.seasonal_rule != null -> rule.seasonal_rule!!.let { seasonal ->
          val base = seasonal.months
            .filter { it in 1..12 }
            .distinct()
            .sorted()
            .map {
              Month(it).name.lowercase()
                .replaceFirstChar { c -> c.titlecase() }
            }
            .let { names ->
              if (names.size <= 1) "Every ${names.joinToString()}"
              else "Every ${
                names.dropLast(1)
                  .joinToString(", ")
              } & ${names.last()}"
            }
          val day = seasonal.day_of_month
          if (day > 0) "$base (${day.ordinalDay()})" else base
        }

        rule.on_condition_rule != null -> rule.on_condition_rule!!.description.ifBlank { "On condition" }
        rule.linked_rule != null -> "Linked to ${
          bundle.tasksById[rule.linked_rule!!.parent_inspection_id]?.title ?: "[deleted]"
        }"

        rule.immediate_rule != null -> "Immediate"
        else -> "Unknown"
      }
    }

  private fun Int.ordinalDay(): String {
    val suffix = if (this % 100 in 11..13) {
      "th"
    } else {
      when (this % 10) {
        1 -> "st"
        2 -> "nd"
        3 -> "rd"
        else -> "th"
      }
    }
    return "$this$suffix"
  }

  private fun ExportDateRange.label(): String =
    when (this) {
      ExportDateRange.AllTime -> "All time"
      is ExportDateRange.LastNMonths -> "Last $months months"
      is ExportDateRange.Custom -> "$start -> $endInclusive"
    }

  /**
   * "N12345_Cessna_172", "Kuat_X675_1LGBH41JXMN491470" — the Thing's own two lines.
   *
   * It was tail number, make and model read straight off the aviation spec keys, so anything else
   * fell through to `id` and exported as `y8WPyMmKR7Pz6HyVm5L3_Kuat_X675`. Joining only the
   * non-blank parts also drops the double underscore an aeroplane with no make used to get.
   *
   * The aeroplane result is unchanged: its label is the tail number and its subtitle the make and
   * model, which is what the two segments already were.
   */
  private fun Thing.folderName(): String =
    listOf(displayLabel(templateOf()), displaySubtitle(templateOf()))
      .filter { it.isNotBlank() }
      .joinToString("_")
      .sanitizePathSegment()
      .ifBlank { id.sanitizePathSegment() }

  /** The archive's subject — one Thing's name, or "Fleet" for several. */
  private fun Thing.safeArchiveName(): String =
    displayLabel(templateOf())
      .sanitizePathSegment()
      .ifBlank { id.sanitizePathSegment() }

  private fun Thing.templateOf(): ThingTemplate =
    templateRegistry.forThingWithFallback(this)

  private fun ComponentType.label(): String =
    when (this) {
      ComponentType.COMPONENT_AIRFRAME -> "Airframe"
      ComponentType.COMPONENT_ENGINE -> "Engine"
      ComponentType.COMPONENT_PROPELLER -> "Propeller"
      ComponentType.COMPONENT_UNKNOWN -> "Unknown"
    }

  private fun ComplianceType.label(
    lexicon: Lexicon,
    usesLogbookLayout: Boolean,
  ): String =
    when (this) {
      ComplianceType.COMPLIANCE_TYPE_ROUTINE_INSPECTION ->
        if (usesLogbookLayout) "Routine Inspection"
        else LexiconFormatter.titleCase(lexicon.task ?: GenericLexicon.LEXICON.task!!)

      ComplianceType.COMPLIANCE_TYPE_SERVICE_BULLETIN ->
        lexicon.compliance_advisory?.singular?.takeIf { it.isNotBlank() } ?: "Advisory"

      ComplianceType.COMPLIANCE_TYPE_AIRWORTHINESS_DIRECTIVE ->
        lexicon.compliance_mandatory?.singular?.takeIf { it.isNotBlank() } ?: "Mandatory"
    }

  private fun SquawkPriority.label(lexicon: Lexicon): String =
    when (this) {
      SquawkPriority.SQUAWK_PRIORITY_LOW -> "Low"
      SquawkPriority.SQUAWK_PRIORITY_MEDIUM -> "Medium"
      SquawkPriority.SQUAWK_PRIORITY_HIGH -> "High"
      SquawkPriority.SQUAWK_PRIORITY_AOG ->
        LexiconFormatter.titleCase(lexicon.down_status.ifBlank { GenericLexicon.LEXICON.down_status })

      SquawkPriority.SQUAWK_PRIORITY_UNKNOWN -> "Unknown"
    }

  private fun SquawkDismissReason.label(): String =
    when (this) {
      SquawkDismissReason.SQUAWK_DISMISS_REASON_OBSOLETE -> "Obsolete"
      SquawkDismissReason.SQUAWK_DISMISS_REASON_NOT_REPRODUCIBLE -> "Not Reproducible"
      SquawkDismissReason.SQUAWK_DISMISS_REASON_DUPLICATE -> "Duplicate"
      SquawkDismissReason.SQUAWK_DISMISS_REASON_INTENDED_BEHAVIOR -> "Intended Behavior"
      SquawkDismissReason.SQUAWK_DISMISS_REASON_UNKNOWN -> ""
    }

  private fun Squawk.statusLabel(): String =
    when {
      addressed_by_log_id.isNotBlank() -> "Addressed"
      dismiss_reason != SquawkDismissReason.SQUAWK_DISMISS_REASON_UNKNOWN -> "Dismissed - ${dismiss_reason.label()}"
      else -> "Open"
    }

  private fun ThingBundle.resolveLog(logId: String): MaintenanceLog? =
    logsById[logId] ?: logs.firstOrNull { it.id == logId }

  private fun Squawk.actionDate(
    bundle: ThingBundle,
    timeZone: TimeZone
  ): String =
    when {
      addressed_by_log_id.isNotBlank() ->
        bundle.resolveLog(addressed_by_log_id)?.timestamp.date(timeZone)

      dismiss_reason != SquawkDismissReason.SQUAWK_DISMISS_REASON_UNKNOWN -> dismissed_at.date(
        timeZone
      )

      else -> ""
    }

  private fun Squawk.addressedByCell(
    bundle: ThingBundle,
  ): String {
    if (addressed_by_log_id.isBlank()) return ""
    val log = bundle.resolveLog(addressed_by_log_id) ?: return "[deleted]"
    val collapsed = log.work_description.trim().replace(Regex("\\s+"), " ")
    if (collapsed.length <= MAX_ADDRESSED_BY_SUMMARY_CHARS) return collapsed
    val prefix = collapsed.take(MAX_ADDRESSED_BY_SUMMARY_CHARS - 3)
    val trimmed = prefix.lastIndexOf(' ')
      .takeIf { it >= MAX_ADDRESSED_BY_SUMMARY_CHARS / 2 }
      ?.let { prefix.substring(0, it) }
      ?: prefix
    return trimmed.trimEnd() + "..."
  }

  /**
   * Every certification this build knows, so an exported row names a credential rather than the key
   * it is stored under. Fixed for the life of the process — the baked-in pool cannot change without
   * a release.
   */
  private val knownCertifications = templateRegistry.knownCertifications()

  /**
   * The credentials a person holds, as one cell (#684).
   *
   * A person can hold several — the A&P who also services the car — and a column that showed only
   * the first would be a quietly wrong export rather than an incomplete one. `certTypeLabel`,
   * `certNumbers` and `certExpirations` iterate the same list in the same order, so the three cells
   * of a row line up.
   */
  private fun Technician?.certTypeLabel(): String =
    this?.certificationCells { certification ->
      // The user's own word first: a custom credential is named by whoever added it, and no
      // template declares its key.
      certification.label.takeIf { it.isNotBlank() }
        ?: knownCertifications.forKey(certification.type)?.label
        ?: certification.type
    }
      .orEmpty()

  private fun Technician?.certNumbers(): String =
    this?.certificationCells { it.number }
      .orEmpty()

  private fun Technician?.certExpirations(timeZone: TimeZone): String =
    this?.certificationCells { certification ->
      if (certification.expire_limit == CertExpireLimit.CERT_EXPIRE_LIMIT_NEVER_EXPIRES) {
        "Never expires"
      } else {
        certification.expiration.date(timeZone)
      }
    }
      .orEmpty()

  private fun Technician.derivedRolesLabel(): String =
    derivedRoles(knownCertifications).joinToString(", ")

  private fun Technician.isSelfAccount(bundle: ThingBundle): Boolean =
    (bundle.selfTechnicianId != null && id == bundle.selfTechnicianId) ||
      (source_uid.isNotBlank() && bundle.exporterUid != null && source_uid == bundle.exporterUid)

  private fun Technician.hasAccountProvenance(bundle: ThingBundle): Boolean =
    source_uid.isNotBlank() || isSelfAccount(bundle)

  private fun Technician.provenanceLabel(bundle: ThingBundle): String =
    when {
      isSelfAccount(bundle) -> "Account (Self)"
      source_uid.isNotBlank() -> "Linked account"
      else -> "Manual"
    }

  private fun Technician.certificationCells(cell: (Certification) -> String): String =
    resolvedCertifications().joinToString(CERT_SEPARATOR, transform = cell)

  private fun WireInstant?.date(timeZone: TimeZone): String =
    this?.toLocalDate(timeZone)
      ?.toString()
      .orEmpty()

  private fun LocalDate.compact(): String =
    "${
      year.toString()
        .padStart(4, '0')
    }${
      month.number.toString()
        .padStart(2, '0')
    }${
      day.toString()
        .padStart(2, '0')
    }"

  private fun LocalDateTime.exportTimestamp(timeZone: TimeZone): String =
    "$date ${
      hour.toString()
        .padStart(2, '0')
    }:${
      minute.toString()
        .padStart(2, '0')
    } ${timeZone.id}"

  /**
   * A meter value with its unit — "1041.8 hrs", "85000 mi". The unit is spelled out because these
   * columns can now hold either, and a bare number under an hours-shaped header was how a car's
   * 5,000-mile service read as 5,000 hours.
   */
  private fun Double?.meterCell(
    bundle: ThingBundle,
    meterKey: String?
  ): String {
    val value = this?.takeIf { it > 0.0 } ?: return ""
    // The Thing's own DNA: this is the template it was created against, which is what its stored
    // readings were recorded under.
    val template = bundle.thing.template
    return "${template.formatMeterNumber(meterKey, value)} ${
      template.meterUnit(
        meterKey
      )
        .lowercase()
    }"
  }

  private fun ThingBundle.resolvedCurrentReadingList(timeZone: TimeZone): List<CurrentReading> =
    currentReadings
      .ifEmpty {
        currentReadingStates(
          logs = logs,
          manual = manualReadings,
          timeZone = timeZone
        )
      }

  private fun airplaneCurrentMeterRows(
    bundle: ThingBundle,
    currentReadings: List<CurrentReading>,
  ): List<FieldValue> {
    val thing = bundle.thing
    val engines = resolvedSlotComponents(thing, SlotKeys.ENGINE)
    val propellers = resolvedSlotComponents(thing, SlotKeys.PROPELLER)
    val airframeSeries = ExportMeterSeries(
      meterKey = MeterKeys.AIRFRAME_HOURS,
      componentId = null,
      infoLabel = "Current Airframe Time",
      columnHeader = "Airframe Time",
    )
    val engineSeries = resolveAirplaneMeterSeries(
      meterKey = MeterKeys.ENGINE_HOURS,
      infoNoun = "Engine",
      columnNoun = "Engine",
      slotComponents = engines,
      attributedLogs = bundle.logs,
      currentReadings = currentReadings,
      includeUnassigned = currentReadings.hasUnattributedCurrentReading(
        MeterKeys.ENGINE_HOURS
      ),
    )
    val propSeries = resolveAirplaneMeterSeries(
      meterKey = MeterKeys.PROP_HOURS,
      infoNoun = "Propeller",
      columnNoun = "Prop",
      slotComponents = propellers,
      attributedLogs = bundle.logs,
      currentReadings = currentReadings,
      includeUnassigned = currentReadings.hasUnattributedCurrentReading(
        MeterKeys.PROP_HOURS
      ),
    )
    val extraSeries = resolveExtraMeterSeriesForSummary(
      template = thing.template,
      excludedKeys = AIRPLANE_METER_KEYS,
      currentReadings = currentReadings,
    )
    return buildList {
      add(
        FieldValue(
          airframeSeries.infoLabel,
          currentReadingForSeries(
            airframeSeries,
            currentReadings
          ).formatHoursWithProvenance(),
        )
      )
      (engineSeries + propSeries).forEach { series ->
        add(
          FieldValue(
            series.infoLabel,
            currentReadingForSeries(
              series,
              currentReadings
            ).formatHoursWithProvenance(),
          )
        )
      }
      extraSeries.forEach { series ->
        add(
          FieldValue(
            series.infoLabel,
            currentReadingForSeries(series, currentReadings)
              .formatMeterWithProvenance(bundle, series.meterKey),
          )
        )
      }
    }
  }

  private fun genericCurrentMeterRows(
    bundle: ThingBundle,
    currentReadings: List<CurrentReading>,
  ): List<FieldValue> {
    val thing = bundle.thing
    val declaredMeters = thing.template?.meters.orEmpty()
    val declaredKeys = declaredMeters.map { it.key }.toSet()
    val declaredSeries = declaredMeters.flatMap { meter ->
      resolveGenericMeterSeries(
        thing = thing,
        meter = meter,
        attributedLogs = bundle.logs,
        currentReadings = currentReadings,
        includeUnassigned = currentReadings.hasUnattributedCurrentReading(meter.key),
      )
    }
    val extraSeries = resolveExtraMeterSeriesForSummary(
      template = thing.template,
      excludedKeys = declaredKeys,
      currentReadings = currentReadings,
    )
    return (declaredSeries + extraSeries).map { series ->
      FieldValue(
        label = series.infoLabel,
        value = currentReadingForSeries(series, currentReadings)
          .formatMeterWithProvenance(bundle, series.meterKey),
      )
    }
  }

  private fun CurrentReading?.formatHoursWithProvenance(): String {
    val reading = this ?: return ""
    val formatted = reading.value.formatHours()
    if (formatted.isEmpty() || !reading.isManual) return formatted
    val provenance = reading.asOf?.let { "manual, $it" } ?: "manual"
    return "$formatted ($provenance)"
  }

  private fun CurrentReading?.formatMeterWithProvenance(
    bundle: ThingBundle,
    meterKey: String,
  ): String {
    val reading = this ?: return ""
    val formatted = reading.value.meterCell(bundle, meterKey)
    if (formatted.isEmpty() || !reading.isManual) return formatted
    val provenance = reading.asOf?.let { "manual, $it" } ?: "manual"
    return "$formatted ($provenance)"
  }

  private fun countComponents(components: List<Component>): Int =
    components.sumOf { 1 + countComponents(it.children) }

  private fun Double?.formatHours(): String =
    this?.takeIf { it > 0.0 }
      ?.let { (kotlin.math.round(it * 10.0) / 10.0).toString() }
      .orEmpty()

  private fun Float?.formatHours(): String =
    this?.takeIf { it > 0f }
      ?.let { (kotlin.math.round(it * 10f) / 10f).toString() }
      .orEmpty()

  private fun String.sanitizePathSegment(): String =
    replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_')
      .ifBlank { "Aircraft" }

  private fun List<List<String>>.dropMetadataPrelude(): List<List<String>> {
    val headerIndex =
      indexOfFirst { row ->
        val first = row.firstOrNull()
        first == "Date" || first == "Title" || first == "Name" || first == "Parent Type" || first == "Start"
      }
    return if (headerIndex > 0) drop(headerIndex) else this
  }

  private data class ReadmeThingNoun(
    val singular: String,
    val plural: String,
  )

  private data class ReadmeVocabulary(
    val singular: String,
    val plural: String,
    val peopleSingular: String,
  )

  private data class ThingExport(
    val bundle: ThingBundle,
    val attachments: AttachmentExportManifest,
    val dataLogs: DataLogExportManifest = DataLogExportManifest(),
    val sheetPrefix: String,
    val tables: List<LogbookExportTable>,
  )

  private companion object {
    /** Separates a person's several credentials inside one cell. */
    const val CERT_SEPARATOR = "; "
    const val MAX_ADDRESSED_BY_SUMMARY_CHARS = 60
    const val MAX_SERIES_SUMMARY_ITEMS = 8
    val AIRPLANE_METER_KEYS = setOf(
      MeterKeys.AIRFRAME_HOURS,
      MeterKeys.ENGINE_HOURS,
      MeterKeys.PROP_HOURS,
    )
  }
}
