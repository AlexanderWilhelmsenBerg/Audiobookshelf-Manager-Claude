package com.example.shelfplayer.feature.book

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.shelfplayer.R
import com.example.shelfplayer.core.designsystem.layout.hasRoomForTwoPanes
import com.example.shelfplayer.core.designsystem.layout.windowWidth
import com.example.shelfplayer.core.designsystem.theme.LocalBookWaveDesign
import com.example.shelfplayer.core.model.library.Book
import kotlin.time.Duration

/** The overflow button, so a test can find it without depending on the icon's content description. */
internal const val BOOK_OVERFLOW_BUTTON = "book-overflow-button"

/** PRODUCT_SPEC LIB-004 / PLAY-003 / PLAY-004: secondary Book details actions. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BookOverflowMenu(book: Book, actions: BookMenuActions, modifier: Modifier = Modifier) {
    var isOpen by remember { mutableStateOf(false) }
    val dismiss = { isOpen = false }
    val isWide = windowWidth().hasRoomForTwoPanes
    FilledTonalIconButton(
        onClick = { isOpen = true },
        modifier = modifier.testTag(BOOK_OVERFLOW_BUTTON),
    ) {
        Icon(
            imageVector = Icons.Filled.MoreVert,
            contentDescription = stringResource(R.string.book_more_actions),
        )
    }
    if (isWide) {
        DropdownMenu(expanded = isOpen, onDismissRequest = dismiss, modifier = Modifier.widthIn(min = 240.dp)) {
            BookMenuItems(book, actions, onDismiss = dismiss)
        }
    } else if (isOpen) {
        ModalBottomSheet(
            onDismissRequest = dismiss,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            shape = LocalBookWaveDesign.current.surfaceShape(MaterialTheme.shapes.extraLarge),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
            ) {
                BookMenuItems(book, actions, onDismiss = dismiss)
            }
        }
    }
}

@Composable
private fun BookMenuItems(book: Book, actions: BookMenuActions, onDismiss: () -> Unit) {
    val isFinished = book.progress?.isFinished == true
    MenuHeading(R.string.book_menu_listening_heading)
    MenuRow(
        labelRes = R.string.book_menu_history,
        icon = Icons.Filled.History,
        onClick = {
            onDismiss()
            actions.onOpenHistory()
        },
    )
    MenuRow(
        // The label names the state it would put the book *into*, not the state it is in. "Finished" on a
        // finished book reads as a heading rather than as a button.
        labelRes = if (isFinished) R.string.book_menu_unfinished else R.string.book_menu_finished,
        icon = if (isFinished) Icons.Outlined.CheckCircle else Icons.Filled.CheckCircle,
        onClick = {
            onDismiss()
            actions.onFinishedChanged(!isFinished)
        },
    )
    MenuRow(
        labelRes = R.string.book_menu_discard,
        icon = Icons.Filled.RestartAlt,
        // Enabled only when there is something to discard. On a book never started it would be a
        // destructive-sounding control whose effect is nothing at all.
        isEnabled = book.progress?.let { it.position > Duration.ZERO || it.isFinished } == true,
        onClick = {
            onDismiss()
            actions.onDiscardRequested()
        },
    )
    MenuHeading(R.string.book_menu_offline_heading)
    MenuRow(
        labelRes = R.string.book_menu_local_files,
        icon = Icons.Filled.Folder,
        onClick = {
            onDismiss()
            actions.onManageDownloads()
        },
    )
    MenuRow(
        // The same action as the download button's third state, reached the other way the owner asked
        // for it. Enabled only when there is a copy: on a book that was never downloaded this is a
        // destructive-sounding control whose effect is nothing at all.
        labelRes = R.string.book_menu_delete_local,
        icon = Icons.Filled.Delete,
        isEnabled = actions.isDownloaded,
        onClick = {
            onDismiss()
            actions.onRemoveDownload()
        },
    )
    MenuHeading(R.string.book_menu_library_heading)
    MenuRow(
        labelRes = R.string.book_menu_edit_metadata,
        icon = Icons.Filled.Edit,
        onClick = {
            onDismiss()
            actions.onEditMetadata()
        },
    )
    MenuRow(
        labelRes = R.string.book_menu_web_client,
        icon = Icons.AutoMirrored.Filled.OpenInNew,
        isEnabled = actions.webUrl != null,
        onClick = {
            onDismiss()
            actions.webUrl?.let(actions.onOpenWebClient)
        },
    )
    if (actions.canEmbedMetadata) {
        MenuRow(
            labelRes = R.string.book_menu_embed_metadata,
            icon = Icons.Filled.Save,
            onClick = {
                onDismiss()
                actions.onEmbedMetadata()
            },
        )
    }
    if (actions.canRemoveFromServer) {
        MenuRow(
            labelRes = R.string.book_menu_remove_from_server,
            icon = Icons.Filled.DeleteForever,
            onClick = {
                onDismiss()
                actions.onRemoveFromServer()
            },
        )
    }
    MenuHeading(R.string.book_menu_information_heading)
    MenuRow(
        labelRes = R.string.book_menu_more_info,
        icon = Icons.Filled.Info,
        onClick = {
            onDismiss()
            actions.onOpenInfo()
        },
    )
}

@Composable
private fun MenuHeading(labelRes: Int) {
    Text(
        text = stringResource(labelRes),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)
            .semantics { heading() },
    )
}

@Composable
private fun MenuRow(
    labelRes: Int,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    isEnabled: Boolean = true,
) {
    DropdownMenuItem(
        text = { Text(text = stringResource(labelRes)) },
        leadingIcon = { Icon(imageVector = icon, contentDescription = null) },
        enabled = isEnabled,
        onClick = onClick,
    )
}

/**
 * PRODUCT_SPEC 21 — a destructive action that describes its actual effect.
 *
 * Every clause is load-bearing, and the reason is that *"discard progress"* on its own could plausibly mean
 * any of three things: forget where I am, delete the download, or remove the book. It means the first. Saying
 * which of the other two it does **not** do is the difference between a confirmation and a warning label.
 */
@Composable
internal fun DiscardProgressDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.book_discard_title)) },
        text = { Text(text = stringResource(R.string.book_discard_body)) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(text = stringResource(R.string.book_discard_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(text = stringResource(R.string.book_discard_cancel)) }
        },
    )
}

/**
 * PRODUCT_SPEC LIB-004 — the metadata the sync stores and the screen has no room for.
 *
 * The screen above shows what a reader chooses a book by: title, author, narrator, series, length, progress.
 * This is the rest — the identifiers and the file facts — which are exactly what somebody looks for when
 * something is *wrong*: a book matched to the wrong edition, a duplicate, a file that will not play. So it is
 * a sheet rather than a section, and every row that has no value is absent rather than blank.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BookInfoSheet(book: Book, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(text = stringResource(R.string.book_menu_more_info), style = MaterialTheme.typography.titleMedium)
            InfoRow(R.string.book_info_title, book.title)
            InfoRow(R.string.book_info_subtitle, book.subtitle)
            InfoRow(R.string.book_info_publisher, book.publisher)
            InfoRow(R.string.book_info_published, book.publishedYear?.toString())
            InfoRow(R.string.book_info_language, book.language)
            InfoRow(R.string.book_info_isbn, book.isbn)
            InfoRow(R.string.book_info_asin, book.asin)
            InfoRow(
                R.string.book_info_flags,
                listOfNotNull(
                    stringResource(R.string.book_info_explicit).takeIf { book.isExplicit },
                    stringResource(R.string.book_info_abridged).takeIf { book.isAbridged },
                ).joinToString(", ").takeIf(String::isNotBlank),
            )
            InfoRow(R.string.book_info_tracks, book.trackCount.toString())
            InfoRow(R.string.book_info_size, book.sizeBytes.takeIf { it > 0 }?.asFileSize())
            // The server's own id, which is the thing a support question is actually about. Shown because a
            // self-hosted user *is* the administrator: this is their own data, not somebody else's identifier.
            InfoRow(R.string.book_info_item_id, book.id.value)
            Text(
                text = stringResource(R.string.book_info_description_none),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 24.dp),
            )
        }
    }
}

/** One label and value, or nothing at all when there is no value. */
@Composable
private fun InfoRow(labelRes: Int, value: String?) {
    if (value.isNullOrBlank()) return
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(text = value, style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * What the menu can do, as one bundle.
 *
 * The same shape `PlaybackSettingsActions` uses, and for the same reason: seven callbacks passed individually
 * push the screen past detekt's parameter limit, and that limit is protecting against exactly this — a
 * composable whose argument order somebody will get wrong.
 */
@Immutable
internal data class BookMenuActions(
    val onOpenHistory: () -> Unit,
    val onFinishedChanged: (Boolean) -> Unit,
    val onDiscardRequested: () -> Unit,
    val onOpenWebClient: (String) -> Unit,
    val onOpenInfo: () -> Unit,
    /** `null` when the server's address is not known, which disables the row rather than hiding it. */
    val webUrl: String?,
    /** PRODUCT_SPEC DL-003 — whether *Delete local item* has anything to delete. */
    val isDownloaded: Boolean = false,
    val onRemoveDownload: () -> Unit = {},
    /** PRODUCT_SPEC DL-003 — everything downloaded on this device, in one list. */
    val onManageDownloads: () -> Unit = {},
    /**
     * PRODUCT_SPEC MGR-001 — the metadata editor.
     *
     * Always offered, even to an account that may not save. The editor itself explains the refusal, which
     * is more useful than a row that is simply not there: "why can I not edit this" has an answer, and a
     * missing row does not give it.
     */
    val onEditMetadata: () -> Unit = {},
    /**
     * PRODUCT_SPEC MGR-005 — `Remove from Audiobookshelf database`.
     *
     * The label is fixed by the requirement, word for word, and it is the last row for the same reason the
     * destructive capture runs last: an irreversible action should not be next to the one above it in the
     * muscle memory of somebody reaching for *More info*.
     */
    val onRemoveFromServer: () -> Unit = {},
    /** `false` hides the row entirely — MGR-005 requires the delete permission. */
    val canRemoveFromServer: Boolean = false,
    /**
     * PRODUCT_SPEC MGR-007 — `Embed metadata in the audio files`.
     *
     * Above the removal and below the editor, which is where it belongs in both directions: it is the same
     * kind of thing as editing metadata — it writes what the editor saved — and it is not the same kind of
     * thing as deleting an item, so it should not sit in that row's muscle memory either.
     */
    val onEmbedMetadata: () -> Unit = {},
    /** `false` hides the row — MGR-007 is administrators only, and the server decides that by account type. */
    val canEmbedMetadata: Boolean = false,
)

/**
 * PRODUCT_SPEC 21 / DL-003 — removing a download, described by what it actually does.
 *
 * Four clauses, and each one exists because *"remove the download"* could plausibly mean something worse:
 *
 *  - **the files go and the space is freed** — the thing that was asked for;
 *  - **nothing is deleted on your server** — the fear, and the one this app must never earn. PRODUCT_SPEC
 *    forbids even *claiming* that a database delete removes media; a local delete certainly does not;
 *  - **your position is kept** — because `media_progress` is untouched, and a listener who removes a
 *    finished book to reclaim space must not lose where they were in it;
 *  - **another profile's copy stays** — DL-003 criterion 5. On a shared device this is the difference
 *    between freeing your own space and deleting somebody else's book.
 */
@Composable
internal fun RemoveDownloadDialog(onConfirm: () -> Unit, onDismiss: () -> Unit, isShared: Boolean = false) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.book_download_remove_title)) },
        text = {
            // The one copy that is certain (another profile still claims it) says so, instead of the hedge.
            Text(
                text = stringResource(
                    if (isShared) R.string.downloads_remove_shared_body else R.string.book_download_remove_body,
                ),
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(text = stringResource(R.string.book_download_remove_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(text = stringResource(R.string.book_download_remove_cancel)) }
        },
    )
}
