package dev.fanfly.wingslog.feature.datalog.viewing.viewer

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.fanfly.wingslog.core.template.LocalThingLexicon
import dev.fanfly.wingslog.core.template.dataLogNoun
import dev.fanfly.wingslog.core.ui.list.EmptyState
import org.jetbrains.compose.resources.stringResource
import wingslog.core.sharedassets.generated.resources.retry
import wingslog.feature.datalog.sharedassets.generated.resources.Res
import wingslog.feature.datalog.sharedassets.generated.resources.data_log_viewer_load_failed
import wingslog.feature.datalog.sharedassets.generated.resources.data_log_viewer_missing
import wingslog.feature.datalog.sharedassets.generated.resources.data_log_viewer_unavailable
import wingslog.feature.datalog.sharedassets.generated.resources.data_log_viewer_unavailable_detail
import wingslog.core.sharedassets.generated.resources.Res as CoreRes

/**
 * Deleted, not uploaded yet, or unreadable. Only a deleted log offers no retry: a retry on a file not
 * yet uploaded looks in Storage again, and finds it once the importing device has caught up.
 */
@Composable
internal fun ViewerFailed(
  state: DataLogViewerUiState.Failed,
  onRetry: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val noun = LocalThingLexicon.current.dataLogNoun.singular
  val retryable = state.reason != LoadFailure.NOT_FOUND
  EmptyState(
    title = when (state.reason) {
      LoadFailure.NOT_FOUND -> stringResource(Res.string.data_log_viewer_missing, noun)
      LoadFailure.FILE_UNAVAILABLE -> stringResource(Res.string.data_log_viewer_unavailable)
      LoadFailure.DOWNLOAD_FAILED, LoadFailure.PARSE_FAILED ->
        stringResource(Res.string.data_log_viewer_load_failed)
    },
    description = if (state.reason == LoadFailure.FILE_UNAVAILABLE) {
      stringResource(Res.string.data_log_viewer_unavailable_detail, noun)
    } else {
      ""
    },
    icon = Icons.AutoMirrored.Filled.ShowChart,
    actionText = if (retryable) stringResource(CoreRes.string.retry) else null,
    onActionClick = if (retryable) onRetry else null,
    modifier = modifier,
  )
}
