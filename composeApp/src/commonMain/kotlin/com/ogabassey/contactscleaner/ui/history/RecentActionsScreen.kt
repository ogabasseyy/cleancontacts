package com.ogabassey.contactscleaner.ui.history

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.automirrored.filled.MergeType
import androidx.compose.material.icons.automirrored.filled.PhoneMissed
import androidx.compose.material.icons.filled.Business
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Dialpad
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.ogabassey.contactscleaner.domain.repository.Snapshot
import com.ogabassey.contactscleaner.ui.components.VerticalScrollBar
import com.ogabassey.contactscleaner.ui.theme.*
import org.koin.compose.viewmodel.koinViewModel

/**
 * Recent Actions (Undo History) Screen for Compose Multiplatform.
 *
 * Shows a list of recent destructive actions that can be undone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecentActionsScreen(
    viewModel: RecentActionsViewModel = koinViewModel(),
    onNavigateBack: () -> Unit = {}
) {
    val actions by viewModel.actions.collectAsState()
    val undoState by viewModel.undoState.collectAsState()
    val loadingSnapshotId by viewModel.loadingSnapshotId.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val trashSnapshots = remember(actions) { actions.filter { it.actionType == "TRASH" } }
    val totalTrashContacts = remember(trashSnapshots) { trashSnapshots.sumOf { it.contacts.size } }

    var showEmptyTrashDialog by remember { mutableStateOf(false) }
    if (showEmptyTrashDialog && trashSnapshots.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { showEmptyTrashDialog = false },
            title = { Text("Empty Trash ($totalTrashContacts contacts)?") },
            text = {
                Text(
                    "This permanently deletes $totalTrashContacts contacts across ${trashSnapshots.size} Trash " +
                        "${if (trashSnapshots.size == 1) "batch" else "batches"} from your device and synced accounts. " +
                        "Cleaner cannot undo this."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showEmptyTrashDialog = false
                        viewModel.emptyAllTrash()
                    }
                ) {
                    Text("Empty All Trash", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showEmptyTrashDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    var pending by remember { mutableStateOf<Snapshot?>(null) }
    pending?.let { batch ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Permanently delete ${batch.contacts.size} contacts?") },
            text = {
                Column {
                    Text("This removes the original cards and all their fields from your device and may sync to other devices. Cleaner cannot undo this.")
                    LazyColumn(Modifier.heightIn(max = 240.dp)) {
                        items(batch.contacts) { card ->
                            Text((listOfNotNull(card.name, card.accountName) + card.numbers + card.emails)
                                .joinToString(" • ").ifBlank { "Unnamed card" }, Modifier.padding(vertical = 8.dp))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { pending = null; viewModel.undoAction(batch, permanent = true) }) {
                    Text("Delete permanently", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } }
        )
    }

    // Handle undo state changes
    LaunchedEffect(undoState) {
        when (val state = undoState) {
            is UndoState.Success -> {
                snackbarHostState.showSnackbar(state.message)
                viewModel.resetState()
            }
            is UndoState.Error -> {
                snackbarHostState.showSnackbar(state.message)
                viewModel.resetState()
            }
            else -> {}
        }
    }

    Scaffold(
        containerColor = SpaceBlack,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "History & Trash",
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = Color.White
                        )
                    }
                },
                actions = {
                    if (trashSnapshots.isNotEmpty()) {
                        TextButton(
                            onClick = { showEmptyTrashDialog = true },
                            enabled = undoState !is UndoState.Loading
                        ) {
                            Text(
                                "Empty Trash ($totalTrashContacts)",
                                color = ErrorNeon,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent
                )
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { paddingValues ->
        if (actions.isEmpty()) {
            // Empty State
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier
                            .size(80.dp)
                            .clip(CircleShape)
                            .background(TextLow.copy(alpha = 0.1f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(40.dp),
                            tint = TextLow.copy(alpha = 0.5f)
                        )
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        "No recent actions",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "Actions like delete and merge will appear here",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextLow
                    )
                }
            }
        } else {
            val listState = rememberLazyListState()
            Box(modifier = Modifier.fillMaxSize()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(paddingValues),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(actions, key = { it.id }) { snapshot ->
                        ActionCard(
                            snapshot = snapshot,
                            onUndo = { viewModel.undoAction(snapshot) },
                            isBusy = undoState is UndoState.Loading,
                            isCurrentItemLoading = loadingSnapshotId == snapshot.id
                        )
                        if (snapshot.actionType == "TRASH") {
                            TextButton(onClick = { pending = snapshot }, enabled = undoState !is UndoState.Loading) {
                                Text("Review permanent deletion", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }

                VerticalScrollBar(
                    listState = listState,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(paddingValues)
                        .padding(end = 4.dp, top = 16.dp, bottom = 16.dp)
                )
            }
        }
    }
}

@Composable
private fun ActionCard(
    snapshot: Snapshot,
    onUndo: () -> Unit,
    isBusy: Boolean,
    isCurrentItemLoading: Boolean
) {
    val icon = when (snapshot.actionType) {
        "DELETE", "TRASH", "CONSOLIDATE" -> Icons.Default.Delete
        "MERGE", "LINK", "GROUP" -> Icons.AutoMirrored.Filled.MergeType
        "WHATSAPP_NAME_SYNC" -> Icons.Default.Edit
        "PRUNE_NUMBERS" -> Icons.AutoMirrored.Filled.PhoneMissed
        "BUSINESS_ENRICH" -> Icons.Default.Business
        "BUSINESS_LABELS" -> Icons.AutoMirrored.Filled.Label
        "FORMAT" -> Icons.Default.Dialpad
        else -> Icons.Default.Refresh
    }

    val actionColor = when (snapshot.actionType) {
        "DELETE", "TRASH", "CONSOLIDATE" -> ErrorNeon
        "MERGE", "LINK", "GROUP", "WHATSAPP_NAME_SYNC" -> PrimaryNeon
        "PRUNE_NUMBERS" -> WarningNeon
        else -> SecondaryNeon
    }

    val isUndoable = snapshot.actionType in com.ogabassey.contactscleaner.domain.usecase.UndoUseCase.UNDOABLE_ACTION_TYPES

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = SurfaceSpaceElevated
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Icon
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(actionColor.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = actionColor,
                    modifier = Modifier.size(24.dp)
                )
            }

            Spacer(modifier = Modifier.width(16.dp))

            // Details
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clearAndSetSemantics {
                        contentDescription = "${snapshot.description}. ${snapshot.contacts.size} contacts affected. ${formatRelativeTime(snapshot.timestamp)}"
                    }
            ) {
                Text(
                    snapshot.description,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    if (snapshot.actionType in setOf("LINK", "GROUP")) {
                        val names = snapshot.contacts.mapNotNull { it.name }.joinToString(" • ").ifBlank { "Unnamed cards" }
                        "$names • ${formatRelativeTime(snapshot.timestamp)}"
                    } else {
                        "${snapshot.contacts.size} contacts • ${formatRelativeTime(snapshot.timestamp)}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = TextMedium
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            if (isUndoable) {
                Button(
                    onClick = onUndo,
                    enabled = !isBusy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PrimaryNeon,
                        disabledContainerColor = PrimaryNeon.copy(alpha = 0.3f)
                    ),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    modifier = Modifier.semantics {
                        contentDescription = "Undo ${snapshot.description}"
                    }
                ) {
                    if (isCurrentItemLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = SpaceBlack
                        )
                    } else {
                        Text(
                            if (snapshot.actionType in setOf("DELETE", "CONSOLIDATE")) "RESTORE COPY" else "UNDO",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = SpaceBlack
                        )
                    }
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = SecondaryNeon.copy(alpha = 0.14f)
                ) {
                    Text(
                        "APPLIED",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = SecondaryNeon,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        }
    }
}

/**
 * Format timestamp to relative time string.
 */
private fun formatRelativeTime(timestamp: Long): String {
    val now = currentTimeMillis()
    val diffMs = now - timestamp
    val diffMinutes = diffMs / (1000 * 60)
    val diffHours = diffMinutes / 60
    val diffDays = diffHours / 24

    return when {
        diffMinutes < 1 -> "just now"
        diffMinutes < 60 -> "$diffMinutes min ago"
        diffHours < 24 -> "$diffHours hours ago"
        diffDays == 1L -> "yesterday"
        diffDays < 7 -> "$diffDays days ago"
        else -> "${diffDays / 7} weeks ago"
    }
}

/**
 * Platform-agnostic way to get current time.
 * kotlinx-datetime would be better but this works for now.
 */
private fun currentTimeMillis(): Long {
    return kotlin.time.Clock.System.now().toEpochMilliseconds()
}
