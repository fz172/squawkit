package dev.fanfly.wingslog.feature.export.datamanager.impl

import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import kotlinx.coroutines.test.runTest
import org.junit.Test

class XlsxWorkbookWriterTest {

  private val writer = XlsxWorkbookWriter()

  @Test
  fun write_emitsStylesWithNumericAndDateFormats() = runTest {
    val entries = unzip(
      writer.write(
        listOf(XlsxSheet(name = "01 Airframe", rows = listOf(listOf("Date", "AF Time"))))
      )
    )
    val styles = entries.getValue("xl/styles.xml")
    assertThat(styles).contains("""<numFmts count="3">""")
    assertThat(styles).contains("""<numFmt numFmtId="164" formatCode="yyyy-mm-dd"/>""")
    assertThat(styles).contains("""<numFmt numFmtId="165" formatCode="0.0"/>""")
    assertThat(styles).contains("""<numFmt numFmtId="166" formatCode="yyyy-mm-dd hh:mm"/>""")
    assertThat(styles).contains("""<cellXfs count="6">""")
  }

  @Test
  fun write_serializesNumbersIsoDatesAndDateTimesAsTypedCells() = runTest {
    val entries = unzip(
      writer.write(
        listOf(
          XlsxSheet(
            name = "01 Airframe",
            rows = listOf(
              listOf("Date", "AF Time", "Count", "Ratio", "Delta", "Start", "Notes"),
              listOf("2025-05-10", "1240.0", "42", "12.45", "-3.5", "2025-05-10 15:30", "2025-05-12 10:00 (approx.)"),
            ),
          )
        )
      )
    )
    val sheet = entries.getValue("xl/worksheets/sheet1.xml")
    // Headers remain inlineStr.
    assertThat(sheet).contains("""<c r="A1" t="inlineStr"><is><t xml:space="preserve">Date</t></is></c>""")
    // ISO date 2025-05-10 -> Excel serial 45787 with style 1.
    assertThat(sheet).contains("""<c r="A2" t="n" s="1"><v>45787</v></c>""")
    // 1-decimal number -> style 3.
    assertThat(sheet).contains("""<c r="B2" t="n" s="3"><v>1240.0</v></c>""")
    // Integer -> style 2.
    assertThat(sheet).contains("""<c r="C2" t="n" s="2"><v>42</v></c>""")
    // Multi-decimal number -> style 4.
    assertThat(sheet).contains("""<c r="D2" t="n" s="4"><v>12.45</v></c>""")
    // Negative 1-decimal number -> style 3.
    assertThat(sheet).contains("""<c r="E2" t="n" s="3"><v>-3.5</v></c>""")
    // ISO date-time -> style 5 with fractional day.
    assertThat(sheet).contains("""<c r="F2" t="n" s="5"><v>45787.6458""")
    // Approximate timestamp stays text.
    assertThat(sheet).contains("""<c r="G2" t="inlineStr"><is><t xml:space="preserve">2025-05-12 10:00 (approx.)</t></is></c>""")
  }

  @Test
  fun write_respectsExcel1900LeapBugAndBefore1900DatesAsText() = runTest {
    val entries = unzip(
      writer.write(
        listOf(
          XlsxSheet(
            name = "Dates",
            rows = listOf(
              listOf("Date"),
              listOf("1900-01-01"),
              listOf("1900-02-28"),
              listOf("1900-03-01"),
              listOf("1899-12-31"),
            ),
          )
        )
      )
    )
    val sheet = entries.getValue("xl/worksheets/sheet1.xml")
    assertThat(sheet).contains("""<c r="A2" t="n" s="1"><v>1</v></c>""")
    assertThat(sheet).contains("""<c r="A3" t="n" s="1"><v>59</v></c>""")
    assertThat(sheet).contains("""<c r="A4" t="n" s="1"><v>61</v></c>""")
    assertThat(sheet).contains("""<c r="A5" t="inlineStr"><is><t xml:space="preserve">1899-12-31</t></is></c>""")
  }

  @Test
  fun write_keepsTextOnlyColumnsAndLeadingZeroStringsAsInlineStrAcrossPreludes() = runTest {
    val entries = unzip(
      writer.write(
        listOf(
          XlsxSheet(
            name = "02 Engine",
            rows = listOf(
              listOf("Field", "Value"),
              listOf("Serial", "172001"),
              listOf("Count", "2"),
              emptyList(),
              listOf("Date", "Engine Time", "Model", "Ref #", "Cert #", "Pin", "Huge"),
              listOf("2025-05-10", "410.5", "172", "91.413", "0012345", "0042", "1234567890123456"),
            ),
          )
        )
      )
    )
    val sheet = entries.getValue("xl/worksheets/sheet1.xml")
    // Key-value prelude protects Serial while typing Count.
    assertThat(sheet).contains("""<c r="B2" t="inlineStr"><is><t xml:space="preserve">172001</t></is></c>""")
    assertThat(sheet).contains("""<c r="B3" t="n" s="2"><v>2</v></c>""")
    // Main table header row resets after blank row.
    assertThat(sheet).contains("""<c r="A6" t="n" s="1"><v>45787</v></c>""")
    assertThat(sheet).contains("""<c r="B6" t="n" s="3"><v>410.5</v></c>""")
    assertThat(sheet).contains("""<c r="C6" t="inlineStr"><is><t xml:space="preserve">172</t></is></c>""")
    assertThat(sheet).contains("""<c r="D6" t="inlineStr"><is><t xml:space="preserve">91.413</t></is></c>""")
    assertThat(sheet).contains("""<c r="E6" t="inlineStr"><is><t xml:space="preserve">0012345</t></is></c>""")
    assertThat(sheet).contains("""<c r="F6" t="inlineStr"><is><t xml:space="preserve">0042</t></is></c>""")
    assertThat(sheet).contains("""<c r="G6" t="inlineStr"><is><t xml:space="preserve">1234567890123456</t></is></c>""")
  }

  private fun unzip(bytes: ByteArray): Map<String, String> {
    val result = linkedMapOf<String, String>()
    ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
      while (true) {
        val entry = zis.nextEntry ?: break
        result[entry.name] = zis.readBytes().decodeToString()
        zis.closeEntry()
      }
    }
    return result
  }
}
