package dev.fanfly.wingslog.feature.export.update.selection.setup

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import dev.fanfly.wingslog.core.ui.adaptive.thingIcon
import dev.fanfly.wingslog.core.ui.grouped.GroupedCheckboxRow
import dev.fanfly.wingslog.core.ui.grouped.GroupedLeadingIconChip
import dev.fanfly.wingslog.core.ui.theme.WingslogTypography
import dev.fanfly.wingslog.feature.export.update.selection.ThingSelectionRow
import org.jetbrains.compose.resources.stringResource
import wingslog.core.sharedassets.generated.resources.thing_shared_badge
import wingslog.feature.export.sharedassets.generated.resources.Res
import wingslog.feature.export.sharedassets.generated.resources.export_shared_technician_ineligible
import wingslog.feature.export.sharedassets.generated.resources.export_thing_log_count
import wingslog.feature.export.sharedassets.generated.resources.export_thing_log_count_one
import wingslog.core.sharedassets.generated.resources.Res as CoreRes

@Composable
internal fun ThingOptionRow(
  thing: ThingSelectionRow,
  selected: Boolean,
  onClick: () -> Unit,
) {
  val logCount =
    if (thing.logCount == 1) stringResource(Res.string.export_thing_log_count_one)
    else stringResource(Res.string.export_thing_log_count, thing.logCount)
  val sharedBadge =
    if (thing.isShared) stringResource(CoreRes.string.thing_shared_badge) else null
  GroupedCheckboxRow(
    // Already resolved per row by the ViewModel, which is the only place that knows each Thing's
    // own template. The label chain guarantees a line, so there is no "Untitled" case left.
    title = thing.label,
    subtitle = listOfNotNull(
      thing.subtitle.takeIf { it.isNotBlank() },
      sharedBadge,
      logCount,
    ).joinToString(" · "),
    titleStyle = WingslogTypography.dataLarge,
    checked = thing.canExport && selected,
    enabled = thing.canExport,
    onCheckedChange = { if (thing.canExport) onClick() },
    leading = {
      GroupedLeadingIconChip(
        icon = thingIcon(thing.iconKey),
        contentDescription = null,
      )
    },
    supporting = if (!thing.canExport) {
      {
        Text(
          text = stringResource(Res.string.export_shared_technician_ineligible),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    } else {
      null
    },
  )
}
