package dev.fanfly.wingslog.feature.tasks.model

import kotlinx.datetime.LocalDate

enum class DueStatus {
  NORMAL,
  DUE_SOON,
  OVERDUE,
  COMPLIED
}

data class DueMeterTarget(
  val meterKey: String,
  val value: Float,
)

/**
 * Metadata computed for a task card, describing when it is next due and its current status.
 */
data class DueMetadata(
  val nextDueDate: LocalDate? = null,
  val nextDueEngine: Float? = null,
  /**
   * Which meter [nextDueEngine] is measured in, when a rule named one (#759).
   *
   * Alongside rather than replacing the value, so every existing renderer keeps working while the
   * ones that should say "mi" rather than assume hours are moved over.
   */
  val nextDueMeterKey: String? = null,
  /** All rule-computed meter targets in rule order when a task schedules multiple meters (#1475). */
  val nextDueMeters: List<DueMeterTarget> = emptyList(),
  val isOnCondition: Boolean = false,
  val isImmediate: Boolean = false,
  val status: DueStatus = DueStatus.NORMAL,
  /** When a complied task was last complied; null while it is still due. */
  val compliedDate: LocalDate? = null,
)
