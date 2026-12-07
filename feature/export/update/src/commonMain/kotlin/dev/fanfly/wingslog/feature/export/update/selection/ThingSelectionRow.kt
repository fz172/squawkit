package dev.fanfly.wingslog.feature.export.update.selection

import dev.fanfly.wingslog.id.ThingId

/**
 * Display-ready thing row used by the export picker.
 */
data class ThingSelectionRow(
  val thingId: ThingId,
  /**
   * What to call this Thing, and what to say underneath.
   *
   * Resolved here rather than in the composable: the export list spans the whole account, so a
   * mixed fleet has no single lexicon to render from — every row read "Untitled aircraft" because
   * the screen asked `LocalThingLexicon`, which describes the *selected* Thing.
   */
  val label: String,
  val subtitle: String,
  val logCount: Int,
  val attachmentSizeBytes: Long,
  /** The template's icon key, drawn by `thingIcon`; blank falls back to the generic mark. */
  val iconKey: String = "",
  val dataLogCount: Int = 0,
  val rawDataLogSizeBytes: Long = 0L,
  /** True when shared into the user's fleet from another account (#1480). */
  val isShared: Boolean = false,
  /** Owners (host or co-owner) can export; technicians see the row as ineligible (#1480). */
  val canExport: Boolean = true,
)
