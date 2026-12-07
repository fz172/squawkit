package dev.fanfly.wingslog.feature.export.datamanager.impl

import dev.fanfly.wingslog.feature.sharing.model.ShareRole

/**
 * Redacted collaborator entry safe to include in exported archives and PDFs (#1480).
 *
 * Intentionally excludes account identifiers, photos, and invite secrets.
 */
data class ExportCollaborator(
  val displayName: String,
  val role: ShareRole,
  val isHost: Boolean = false,
)
