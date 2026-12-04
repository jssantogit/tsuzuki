package eu.kanade.presentation.tsuzuki.sync

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.tsuzuki.components.DefaultSkinCardSurface
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSecondaryButton
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import tachiyomi.domain.tsuzuki.sync.model.StoredSyncConflict
import tachiyomi.domain.tsuzuki.sync.model.SyncConflict
import tachiyomi.domain.tsuzuki.sync.model.SyncConflictKind
import tachiyomi.domain.tsuzuki.sync.model.SyncConflictResolutionChoice
import tachiyomi.domain.tsuzuki.sync.model.SyncConflictValue
import tachiyomi.domain.tsuzuki.sync.model.SyncDocumentKind
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun SyncConflictResolutionScreen(
    conflicts: List<StoredSyncConflict>,
    resolvingConflictKey: String?,
    onResolve: (StoredSyncConflict, SyncConflictResolutionChoice) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        conflicts.forEach { stored ->
            val conflict = stored.conflict
            val key = conflict.key()
            DefaultSkinCardSurface(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = conflict.documentKind.localizedTitle(),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = buildString {
                            append(conflict.recordId)
                            if (conflict.propertyPath.isNotEmpty()) {
                                append(" • ")
                                append(conflict.propertyPath.joinToString("."))
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = defaultSkinColors().secondary,
                    )
                    Text(
                        text = when (conflict.kind) {
                            SyncConflictKind.FIELD_DIVERGENCE -> stringResource(MR.strings.tsuzuki_sync_skin_field)
                            SyncConflictKind.DELETE_EDIT -> stringResource(MR.strings.tsuzuki_sync_skin_delete_edit)
                        },
                        style = MaterialTheme.typography.labelMedium,
                    )
                    SyncConflictSide(
                        title = stringResource(MR.strings.tsuzuki_sync_skin_local),
                        value = conflict.local,
                    )
                    SyncConflictSide(
                        title = stringResource(MR.strings.tsuzuki_sync_skin_cloud),
                        value = conflict.remote,
                    )
                    if (resolvingConflictKey == key) {
                        Text(
                            text = stringResource(MR.strings.tsuzuki_sync_skin_resolving),
                            style = MaterialTheme.typography.bodySmall,
                            color = defaultSkinColors().secondary,
                        )
                    }
                    DefaultSkinSecondaryButton(
                        modifier = Modifier.fillMaxWidth(),
                        text = stringResource(MR.strings.tsuzuki_sync_skin_keep_local),
                        enabled = resolvingConflictKey == null,
                        onClick = { onResolve(stored, SyncConflictResolutionChoice.KEEP_LOCAL) },
                    )
                    DefaultSkinSecondaryButton(
                        modifier = Modifier.fillMaxWidth(),
                        text = stringResource(MR.strings.tsuzuki_sync_skin_keep_remote),
                        enabled = resolvingConflictKey == null,
                        onClick = { onResolve(stored, SyncConflictResolutionChoice.KEEP_REMOTE) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SyncConflictSide(title: String, value: SyncConflictValue) {
    DefaultSkinCardSurface(modifier = Modifier.fillMaxWidth(), outlineAlpha = null, selected = true) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(title, style = MaterialTheme.typography.labelMedium, color = defaultSkinColors().secondary)
            Text(value.displayText(), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun SyncConflictValue.displayText(): String = when (this) {
    SyncConflictValue.Missing -> stringResource(MR.strings.tsuzuki_sync_skin_missing)
    SyncConflictValue.Tombstone -> stringResource(MR.strings.tsuzuki_sync_skin_deleted)
    is SyncConflictValue.Present -> value.toString()
}

@Composable
private fun SyncDocumentKind.localizedTitle(): String = stringResource(
    when (this) {
        SyncDocumentKind.MANIFEST -> MR.strings.tsuzuki_sync_skin_doc_manifest
        SyncDocumentKind.TITLES -> MR.strings.tsuzuki_sync_skin_doc_titles
        SyncDocumentKind.LIBRARY -> MR.strings.tsuzuki_sync_skin_doc_library
        SyncDocumentKind.READING_PROGRESS,
        SyncDocumentKind.READING_PROGRESS_V2,
        -> MR.strings.tsuzuki_sync_skin_doc_progress
        SyncDocumentKind.CHAPTER_UPDATE_STATE -> MR.strings.tsuzuki_sync_skin_doc_chapter_update
        SyncDocumentKind.CONTINUE_READING_STATE -> MR.strings.tsuzuki_sync_skin_doc_continue
        SyncDocumentKind.COLLECTIONS -> MR.strings.tsuzuki_sync_skin_doc_collections
        SyncDocumentKind.CHAPTER_OVERRIDES -> MR.strings.tsuzuki_sync_skin_doc_overrides
        SyncDocumentKind.INTEGRATION_SETTINGS -> MR.strings.tsuzuki_sync_skin_doc_integrations
        SyncDocumentKind.CONTENT_PREFERENCES -> MR.strings.tsuzuki_sync_skin_doc_content
        SyncDocumentKind.ADDON_STATE -> MR.strings.tsuzuki_sync_skin_doc_addon
        SyncDocumentKind.SETTINGS -> MR.strings.tsuzuki_sync_skin_doc_settings
        SyncDocumentKind.SOURCE_MAPPINGS -> MR.strings.tsuzuki_sync_skin_doc_mappings
        SyncDocumentKind.FALLBACK_PROGRESS -> MR.strings.tsuzuki_sync_skin_doc_fallback
    },
)

private fun SyncConflict.key(): String {
    return remoteConflictId?.let { "remote:$it" }
        ?: listOf(
            documentKind.name,
            recordId,
            propertyPath.joinToString("/"),
            kind.name,
        ).joinToString("|")
}
