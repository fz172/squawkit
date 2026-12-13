package dev.fanfly.wingslog.feature.datalog.viewing.viewer

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ViewerFactsTest {

  @Test
  fun formatHoursRangeFormatsSingleAndRangeValues() {
    assertThat(formatHoursRange("3.7", "")).isEqualTo("3.7")
    assertThat(formatHoursRange("3.7", null)).isEqualTo("3.7")
    assertThat(formatHoursRange("3.7", "4.4")).isEqualTo("3.7–4.4")
    assertThat(formatHoursRange("18.1", "18.1")).isEqualTo("18.1")
    assertThat(formatHoursRange("", "")).isNull()
    assertThat(formatHoursRange("  ", null)).isNull()
    assertThat(formatHoursRange(null, null)).isNull()
    assertThat(formatHoursRange(" 3.7 ", " 4.4 ")).isEqualTo("3.7–4.4")
    assertThat(formatHoursRange(" 3.7 ", "3.7")).isEqualTo("3.7")
    assertThat(formatHoursRange("", "4.4")).isEqualTo("4.4")
  }
}
