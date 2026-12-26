@file:Suppress("DEPRECATION")
package com.ogabassey.contactscleaner.ui.category

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import com.ogabassey.contactscleaner.domain.model.Contact
import com.ogabassey.contactscleaner.domain.model.ContactType
import com.ogabassey.contactscleaner.domain.model.DuplicateGroupSummary
import com.ogabassey.contactscleaner.ui.components.VerticalScrollBar
import com.ogabassey.contactscleaner.ui.components.glassy
import com.ogabassey.contactscleaner.ui.theme.*
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import com.ogabassey.contactscleaner.ui.util.rememberContactLauncher
import com.ogabassey.contactscleaner.util.ExportFormat
import com.ogabassey.contactscleaner.util.formatWithCommas
import com.ogabassey.contactscleaner.util.formatIssueDisplay
import com.ogabassey.contactscleaner.util.isIOS
import com.ogabassey.contactscleaner.util.rememberShareLauncher
import org.koin.compose.viewmodel.koinViewModel

/**
 * 2026 Best Practice: Extract platform-specific contact ID resolution to reduce duplication.
 * iOS requires platform_uid for CNContactStore lookup, Android uses numeric ID.
 */
private fun Contact.getTargetId(): String = if (isIOS) platform_uid ?: id.toString() else id.toString()

private fun stripDuplicateGroupTypePrefix(groupKey: String): String = when {
    groupKey.startsWith("NUMBER_MATCH|") -> groupKey.removePrefix("NUMBER_MATCH|")
    groupKey.startsWith("EMAIL_MATCH|") -> groupKey.removePrefix("EMAIL_MATCH|")
    groupKey.startsWith("NAME_MATCH|") -> groupKey.removePrefix("NAME_MATCH|")
    groupKey.startsWith("SIMILAR_NAME_MATCH|") -> groupKey.removePrefix("SIMILAR_NAME_MATCH|")
    else -> groupKey
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoryDetailScreen(
    type: ContactType,
    viewModel: CategoryViewModel = koinViewModel(),
    onNavigateBack: () -> Unit = {},
    onNavigateToPaywall: () -> Unit = {},
    onNavigateToResultsWithRescan: () -> Unit = {}
) {
    val clipboard = LocalClipboardManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val shareLauncher = rememberShareLauncher()
    val uiState by viewModel.uiState.collectAsState()
    val contacts by viewModel.contacts.collectAsState()
    val categoryCount by viewModel.categoryCount.collectAsState()
    val isPagedMode by viewModel.isPagedMode.collectAsState()
    val lazyPagingItems = viewModel.pagedContacts.collectAsLazyPagingItems()
    val duplicateGroups by viewModel.duplicateGroups.collectAsState()
    val groupContacts by viewModel.groupContacts.collectAsState()
    val deletingContactId by viewModel.deletingContactId.collectAsState()
    val exportData by viewModel.exportData.collectAsState()
    val freeActionsRemaining by viewModel.freeActionsRemaining.collectAsState(
        initial = com.ogabassey.contactscleaner.domain.repository.UsageRepository.MAX_FREE_ACTIONS
    )
    val isPremium by viewModel.isPremium.collectAsState()

    // Track export format for proper file extension
    var lastExportFormat by remember { mutableStateOf(ExportFormat.CSV) }

    // 2026 Fix: Track last interacted contact for targeted refresh
    var lastInteractedContact by remember { mutableStateOf<Contact?>(null) }

    // 2026 Best Practice: Rescan and refresh contacts when returning from native Contacts app
    // This ensures edits made in the Contacts app are reflected in the list
    var sample by remember { mutableStateOf<Contact?>(null) }
    val guest = com.ogabassey.contactscleaner.ui.navigation.LocalGuest.current
    val contactLauncher = if (guest != null) null else rememberContactLauncher(
        onReturn = { 
            val contacted = lastInteractedContact
            if (contacted != null) {
                // Targeted refresh for better UX (no full loading spinner)
                viewModel.refreshSpecificContact(contacted, type)
                lastInteractedContact = null
            } else {
                // Fallback to full category reload
                viewModel.refreshAndLoadCategory(type)
            }
        }
    )

    fun openCard(card: Contact) {
        if (contactLauncher == null) sample = card else {
            lastInteractedContact = card
            contactLauncher.openContact(card.getTargetId())
        }
    }
    var selectedGroupKey by remember { mutableStateOf<String?>(null) }
    sample?.let { card ->
        var name by remember(card) { mutableStateOf(card.name.orEmpty()) }
        AlertDialog(onDismissRequest = { sample = null },
            title = { Text("Edit fictional contact") },
            text = {
                Column {
                    OutlinedTextField(value = name, onValueChange = { if (it.length <= 100) name = it },
                        label = { Text("Name") }, singleLine = true)
                    Text((card.numbers + card.emails + "Not saved to your phone").joinToString("\n"))
                }
            },
            dismissButton = { TextButton(onClick = { sample = null }) { Text("Cancel") } },
            confirmButton = { TextButton(onClick = {
                if (guest?.renameSample(card.id, name) == true) {
                    selectedGroupKey = null
                    viewModel.clearGroupContacts()
                    viewModel.loadCategory(type)
                }
                sample = null
            }) { Text("Save") } })
    }
    // Bottom sheet state for group details
    var showConfirmationDialog by remember { mutableStateOf(false) }
    var contactToDelete by remember { mutableStateOf<Contact?>(null) }
    var showExportFormatDialog by remember { mutableStateOf(false) }
    var isGroupExport by remember { mutableStateOf(false) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    // Handle ShowPaywall state - navigate to paywall and reset
    // 2026 Fix: Dismiss ALL open UI overlays to prevent them from
    // showing in the background when the paywall appears
    val showPaywall = uiState is CategoryUiState.ShowPaywall
    LaunchedEffect(showPaywall) {
        if (showPaywall) {
            // Dismiss all open dialogs and overlays first
            contactToDelete = null
            showConfirmationDialog = false
            selectedGroupKey = null  // Close bottom sheet
            showExportFormatDialog = false  // Close export dialog
            viewModel.clearExportData()  // Clear any pending export data
            onNavigateToPaywall()
            viewModel.resetState()
        }
    }

    LaunchedEffect(type) {
        viewModel.loadCategory(type)
    }

    // Load group contacts when a group is selected
    LaunchedEffect(selectedGroupKey) {
        selectedGroupKey?.let { key ->
            viewModel.loadGroupContacts(key, type)
            // Pre-fill custom name with first contact's name
        }
    }

    val isDuplicateType = type.name.startsWith("DUP_") || type == ContactType.DUPLICATE

    val title = when (type) {
        ContactType.JUNK -> "Junk Contacts"
        ContactType.DUPLICATE -> "Duplicate Contacts"
        ContactType.DUP_NUMBER -> "Duplicate Numbers"
        ContactType.DUP_EMAIL -> "Duplicate Emails"
        ContactType.DUP_NAME -> "Exact Names"
        ContactType.DUP_SIMILAR_NAME -> "Similar Names"
        ContactType.FORMAT_ISSUE -> "Format Issues"
        ContactType.WHATSAPP -> "WhatsApp Contacts"
        ContactType.NON_WHATSAPP -> "Non-WhatsApp Contacts"
        ContactType.TELEGRAM -> "Telegram Contacts"
        ContactType.DUP_CROSS_ACCOUNT -> "Cross-Account Duplicates"
        ContactType.SENSITIVE -> "Sensitive Data"
        ContactType.JUNK_NO_NAME -> "Missing Names"
        ContactType.JUNK_NO_NUMBER -> "Missing Numbers"
        ContactType.JUNK_INVALID_CHAR -> "Invalid Characters"
        ContactType.JUNK_LONG_NUMBER -> "Long Numbers"
        ContactType.JUNK_SHORT_NUMBER -> "Short Numbers"
        ContactType.JUNK_REPETITIVE -> "Repetitive Digits"
        ContactType.JUNK_SYMBOL -> "Symbolic Names"
        ContactType.JUNK_NUMERICAL_NAME -> "Numerical Names"
        ContactType.JUNK_EMOJI_NAME -> "Emoji Names"
        ContactType.JUNK_FANCY_FONT -> "Fancy Fonts"
        else -> "Contacts"
    }

    val accentColor = getColorForType(type)

    // 2026 Best Practice: Snackbar for success hints (e.g., pull-to-refresh reminder)
    val snackbarHostState = remember { SnackbarHostState() }

    // Show snackbar when there's a success or background error message
    LaunchedEffect(uiState) {
        when (val state = uiState) {
            is CategoryUiState.Success -> {
                if (state.message != null) {
                    snackbarHostState.showSnackbar(
                        message = state.message,
                        duration = SnackbarDuration.Short
                    )
                }
            }
            is CategoryUiState.Error -> {
                if (contactToDelete == null) {
                    snackbarHostState.showSnackbar(
                        message = state.message,
                        duration = SnackbarDuration.Short
                    )
                    viewModel.resetState()
                }
            }
            else -> Unit
        }
    }

    val refreshState = lazyPagingItems.loadState.refresh
    val appendFinishedEmpty = refreshState is LoadState.NotLoading &&
        lazyPagingItems.loadState.append.endOfPaginationReached &&
        lazyPagingItems.itemCount == 0
    val awaitingInitialPage = categoryCount > 0 &&
        lazyPagingItems.itemCount == 0 &&
        !appendFinishedEmpty &&
        (refreshState is LoadState.Loading || refreshState is LoadState.NotLoading)
    val effectivePagedCount = if (appendFinishedEmpty) 0 else categoryCount

    val displayCount = if (isPagedMode) effectivePagedCount else contacts.size
    val countLabel = if (isDuplicateType) {
        "${duplicateGroups.size} Groups"
    } else {
        "${displayCount.formatWithCommas()} Items"
    }

    Scaffold(
        containerColor = SpaceBlack,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            title,
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp
                        )
                        Text(
                            countLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = TextMedium
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = PrimaryNeon
                        )
                    }
                },
                actions = {
                    // Show free actions remaining pill for non-premium users
                    if (!isPremium && freeActionsRemaining > 0) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = PrimaryNeon.copy(alpha = 0.15f),
                            modifier = Modifier.padding(end = 8.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.Star,
                                    contentDescription = null,
                                    tint = PrimaryNeon,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    "$freeActionsRemaining Free",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = PrimaryNeon,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent
                )
            )
        }
    ) { paddingValues ->
        Box(modifier = Modifier.fillMaxSize().padding(paddingValues)) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp)
            ) {
                // Free Actions Exhausted Banner (only for non-premium users)
                if (!isPremium && freeActionsRemaining <= 0) {
                    FreeActionsExhaustedBanner(
                        onUpgradeClick = onNavigateToPaywall
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }

                // ACTIONS Utility Bar at TOP (not in a separate tab)
                ResultsUtilityBar(
                    contactType = type,
                    hasActionItems = if (isDuplicateType) {
                        duplicateGroups.isNotEmpty()
                    } else if (isPagedMode) {
                        effectivePagedCount > 0
                    } else {
                        contacts.isNotEmpty()
                    },
                    onDeleteAll = { showConfirmationDialog = true },
                    onMergeAll = { showConfirmationDialog = true },
                    onExportAll = {
                        isGroupExport = false
                        showExportFormatDialog = true
                    }
                )

                // List Content
                Box(modifier = Modifier.weight(1f)) {
                    when {
                        uiState is CategoryUiState.Loading -> {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(color = accentColor)
                            }
                        }
                        isDuplicateType -> {
                            // Show duplicate groups (not flat list)
                            val duplicateListState = rememberLazyListState()
                            Box(modifier = Modifier.fillMaxSize()) {
                                DuplicateGroupList(
                                    groups = duplicateGroups,
                                    accentColor = accentColor,
                                    listState = duplicateListState,
                                    onGroupClick = { group ->
                                        selectedGroupKey = group.groupKey
                                    }
                                )
                                
                                VerticalScrollBar(
                                    listState = duplicateListState,
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .padding(end = 4.dp, top = 8.dp, bottom = 8.dp)
                                )
                            }
                        }
                        isPagedMode -> {
                            when {
                                effectivePagedCount == 0 && refreshState !is LoadState.Error -> {
                                    EmptyCategoryState(type = type, accentColor = accentColor)
                                }
                                awaitingInitialPage -> {
                                    Box(
                                        modifier = Modifier.fillMaxSize(),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        CircularProgressIndicator(color = accentColor)
                                    }
                                }
                                refreshState is LoadState.NotLoading &&
                                    lazyPagingItems.itemCount == 0 -> {
                                    EmptyCategoryState(type = type, accentColor = accentColor)
                                }
                                refreshState is LoadState.Error &&
                                    lazyPagingItems.itemCount == 0 -> {
                                    val errorState = refreshState
                                    Box(
                                        modifier = Modifier.fillMaxSize(),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(12.dp)
                                        ) {
                                            Text(
                                                errorState.error.message ?: "Failed to load contacts",
                                                color = ErrorNeon,
                                                textAlign = TextAlign.Center
                                            )
                                            Button(
                                                onClick = { lazyPagingItems.retry() },
                                                colors = ButtonDefaults.buttonColors(
                                                    containerColor = PrimaryNeon,
                                                    contentColor = SpaceBlack
                                                )
                                            ) {
                                                Text("RETRY", fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                                else -> {
                                    val listState = rememberLazyListState()
                                    Box(modifier = Modifier.fillMaxSize()) {
                                        LazyColumn(
                                            state = listState,
                                            verticalArrangement = Arrangement.spacedBy(10.dp),
                                            contentPadding = PaddingValues(bottom = 20.dp),
                                            modifier = Modifier.fillMaxSize()
                                        ) {
                                            items(
                                                count = lazyPagingItems.itemCount,
                                                key = { index ->
                                                    lazyPagingItems.peek(index)?.id ?: "placeholder_$index"
                                                },
                                                contentType = { "contact_row" }
                                            ) { index ->
                                                lazyPagingItems[index]?.let { contact ->
                                                    ContactListItem(
                                                        contact = contact,
                                                        accentColor = accentColor,
                                                        isFormatType = type == ContactType.FORMAT_ISSUE,
                                                        onContactClick = { c ->
                                                            openCard(c)
                                                        },
                                                        onDeleteContact = { contactToDelete = it },
                                                        onEditContact = { c ->
                                                            openCard(c)
                                                        }
                                                    )
                                                }
                                            }
                                            if (lazyPagingItems.loadState.append is LoadState.Loading) {
                                                item(key = "append_loading", contentType = "loading_row") {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .padding(vertical = 16.dp),
                                                        contentAlignment = Alignment.Center
                                                    ) {
                                                        CircularProgressIndicator(
                                                            modifier = Modifier.size(24.dp),
                                                            color = accentColor,
                                                            strokeWidth = 2.dp
                                                        )
                                                    }
                                                }
                                            }
                                            if (lazyPagingItems.loadState.append is LoadState.Error) {
                                                item(key = "append_error", contentType = "error_row") {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .padding(vertical = 12.dp),
                                                        contentAlignment = Alignment.Center
                                                    ) {
                                                        TextButton(onClick = { lazyPagingItems.retry() }) {
                                                            Text("Tap to retry loading more", color = ErrorNeon)
                                                        }
                                                    }
                                                }
                                            }
                                        }

                                        VerticalScrollBar(
                                            listState = listState,
                                            modifier = Modifier
                                                .align(Alignment.CenterEnd)
                                                .padding(end = 4.dp, top = 8.dp, bottom = 8.dp)
                                        )
                                    }
                                }
                            }
                        }
                        contacts.isEmpty() && uiState is CategoryUiState.Success -> {
                            EmptyCategoryState(type = type, accentColor = accentColor)
                        }
                        else -> {
                            // Show flat contact list for non-duplicate types
                            val listState = rememberLazyListState()
                            val sortedContacts = remember(contacts) { contacts.sortedBy { it.name ?: "" } }
                            Box(modifier = Modifier.fillMaxSize()) {
                                LazyColumn(
                                    state = listState,
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                    contentPadding = PaddingValues(bottom = 20.dp),
                                    modifier = Modifier.fillMaxSize()
                                ) {
                                    items(
                                        items = sortedContacts,
                                        key = { it.id },
                                        contentType = { "contact_row" }
                                    ) { contact ->
                                        ContactListItem(
                                            contact = contact,
                                            accentColor = accentColor,
                                            isFormatType = type == ContactType.FORMAT_ISSUE,
                                            onContactClick = { c -> 
                                                openCard(c)
                                            },
                                            onDeleteContact = { contactToDelete = it },
                                            onEditContact = { c -> 
                                                openCard(c)
                                            }
                                        )
                                    }
                                }
                                
                                VerticalScrollBar(
                                    listState = listState,
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .padding(end = 4.dp, top = 8.dp, bottom = 8.dp)
                                )
                            }
                        }
                    }
                }
            }

            // 2026 Fix: Removed old Processing Overlay - now using BackgroundOperationManager
            // which provides a minimizable modal that persists across navigation
        }
    }

    // Bottom Sheet for Group Details (with link preview)
    if (selectedGroupKey != null) {
        ModalBottomSheet(
            onDismissRequest = {
                selectedGroupKey = null
                viewModel.clearGroupContacts()
            },
            sheetState = sheetState,
            containerColor = SurfaceSpaceElevated
        ) {
            Column(
                modifier = Modifier
                    .padding(16.dp)
                    .imePadding()
            ) {
                // Header Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Group Details",
                        style = MaterialTheme.typography.titleLarge,
                        color = TextHigh,
                        fontWeight = FontWeight.Bold
                    )

                    TextButton(
                        onClick = {
                            isGroupExport = true
                            showExportFormatDialog = true
                        },
                        colors = ButtonDefaults.textButtonColors(contentColor = PrimaryNeon)
                    ) {
                        Icon(Icons.Default.Share, null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("EXPORT", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Group key display
                val displaySelectedGroupKey = remember(selectedGroupKey) {
                    selectedGroupKey?.let(::stripDuplicateGroupTypePrefix).orEmpty()
                }
                Text(
                    "Matching: $displaySelectedGroupKey",
                    style = MaterialTheme.typography.bodyMedium,
                    color = accentColor,
                    fontWeight = FontWeight.Medium
                )

                Spacer(modifier = Modifier.height(16.dp))

                if (isDuplicateType) {
                    Text(if (isIOS) "Group this match in Cleaner only. To link cards on iPhone, open Contacts → Edit → Link Contacts."
                        else "Link cards in Android Contacts. Names, photos, labels and other fields stay on their original cards.",
                        color = TextMedium)
                    Text(groupContacts.flatMap { it.numbers + it.emails }.distinct().joinToString(" • "), color = TextHigh, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(16.dp))
                }

                // Contacts in Group
                if (groupContacts.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(100.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = PrimaryNeon)
                    }
                } else {
                    Text(
                        "${groupContacts.size.formatWithCommas()} contacts in this group",
                        style = MaterialTheme.typography.labelMedium,
                        color = TextMedium,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )

                    val sortedGroupContacts = remember(groupContacts) {
                        groupContacts.sortedBy { it.name ?: "" }
                    }
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 300.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(
                            items = sortedGroupContacts,
                            key = { it.id },
                            contentType = { "group_contact_row" }
                        ) { contact ->
                            ContactListItem(
                                contact = contact,
                                accentColor = accentColor,
                                isFormatType = false,
                                onContactClick = { c -> 
                                    openCard(c)
                                },
                                onDeleteContact = { contactToDelete = it },
                                onEditContact = { c -> 
                                    openCard(c)
                                }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))

                // Action Buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    if (isDuplicateType) {
                        Button(
                            onClick = {
                                val ids = groupContacts.map { it.id }
                                viewModel.performSingleMerge(ids, "", type)
                                selectedGroupKey = null
                                viewModel.clearGroupContacts()
                            },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = PrimaryNeon,
                                contentColor = SpaceBlack
                            ),
                            shape = RoundedCornerShape(12.dp),
                            enabled = groupContacts.size >= 2 && (isIOS || groupContacts.size <= 20)
                        ) {
                            Text(if (isIOS) "GROUP" else "LINK", fontWeight = FontWeight.Bold)
                        }
                    }

                    Button(
                        onClick = {
                            selectedGroupKey = null
                            viewModel.clearGroupContacts()
                        },
                        modifier = if (isDuplicateType) Modifier.weight(1f) else Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SurfaceSpace,
                            contentColor = TextMedium
                        ),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("CLOSE", fontWeight = FontWeight.Bold)
                    }
                }

                Spacer(modifier = Modifier.height(32.dp))
            }
        }
    }

    // Confirmation Dialog
    if (showConfirmationDialog) {
        val actionText = when {
            type.name.startsWith("DUP") || type == ContactType.DUPLICATE -> if (isIOS) "group in Cleaner" else "link"
            type == ContactType.FORMAT_ISSUE -> "fix"
            else -> "move to Trash"
        }
        
        AlertDialog(
            onDismissRequest = { showConfirmationDialog = false },
            containerColor = SurfaceSpaceElevated,
            title = { 
                Text(
                    "Confirm Action", 
                    color = Color.White,
                    fontWeight = FontWeight.Bold 
                ) 
            },
            text = { 
                Text(
                    if (isDuplicateType) "Apply to every eligible group? " +
                        (if (isIOS) "Groups appear in Cleaner only." else "Android will link the original cards.") +
                        " No originals are deleted. Undo in History."
                    else if (actionText == "fix") "Apply number formatting to every contact in this category? This cannot be undone."
                    else "Move these contacts to Trash in Cleaner? Device contacts stay unchanged until permanent deletion in History.",
                    color = TextMedium
                ) 
            },
            confirmButton = {
                Button(
                    onClick = {
                        showConfirmationDialog = false
                        viewModel.performAction(type)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (actionText == "move to Trash") ErrorNeon else PrimaryNeon,
                        contentColor = SpaceBlack
                    )
                ) {
                    Text(actionText.uppercase(), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmationDialog = false }) {
                    Text("CANCEL", color = TextMedium)
                }
            }
        )
    }

    // Single Contact Deletion Confirmation
    if (contactToDelete != null) {
        val isDeleting = deletingContactId == contactToDelete?.id
        val hasError = uiState is CategoryUiState.Error
        val errorMessage = (uiState as? CategoryUiState.Error)?.message

        // 2026 Fix: Track when deletion actually started to avoid immediate auto-dismiss
        // due to initial null/Success state combination.
        var deletionStarted by remember { mutableStateOf(false) }

        LaunchedEffect(isDeleting) {
            if (isDeleting) deletionStarted = true
        }

        // 2026 Best Practice: Auto-dismiss dialog when deletion completes successfully
        LaunchedEffect(deletingContactId, uiState) {
            if (deletionStarted && deletingContactId == null && uiState is CategoryUiState.Success) {
                contactToDelete = null
                deletionStarted = false
            }
        }

        AlertDialog(
            onDismissRequest = {
                // Only allow dismiss if not currently deleting
                if (!isDeleting) {
                    contactToDelete = null
                    if (hasError) viewModel.resetState()
                }
            },
            containerColor = SurfaceSpaceElevated,
            title = {
                Text(
                    if (hasError) "Delete Failed" else "Move to Trash?",
                    color = if (hasError) ErrorNeon else Color.White,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                when {
                    hasError -> {
                        Column {
                            Text(
                                errorMessage ?: "Failed to delete contact",
                                color = ErrorNeon.copy(alpha = 0.8f)
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                "Please check permissions and try again.",
                                color = TextMedium,
                                fontSize = 12.sp
                            )
                        }
                    }
                    isDeleting -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                color = PrimaryNeon,
                                strokeWidth = 2.dp
                            )
                            Text("Deleting contact...", color = TextMedium)
                        }
                    }
                    else -> {
                        Text(
                            "Move ${contactToDelete?.name ?: "this contact"} to Cleaner Trash? The original stays on your device until you confirm permanent deletion in History.",
                            color = TextMedium
                        )
                    }
                }
            },
            confirmButton = {
                if (hasError) {
                    Button(
                        onClick = {
                            deletionStarted = true
                            viewModel.resetState()
                            contactToDelete?.let { viewModel.deleteSingleContact(it, type) }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = ErrorNeon, contentColor = SpaceBlack)
                    ) {
                        Text("RETRY", fontWeight = FontWeight.Bold)
                    }
                } else {
                    Button(
                        onClick = {
                            deletionStarted = true
                            contactToDelete?.let { viewModel.deleteSingleContact(it, type) }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = ErrorNeon, contentColor = SpaceBlack),
                        enabled = !isDeleting
                    ) {
                        Text(if (isDeleting) "MOVING..." else "MOVE TO TRASH", fontWeight = FontWeight.Bold)
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        contactToDelete = null
                        if (hasError) viewModel.resetState()
                    },
                    enabled = !isDeleting
                ) {
                    Text(
                        if (hasError) "CLOSE" else "CANCEL",
                        color = if (isDeleting) TextLow else TextMedium
                    )
                }
            }
        )
    }

    // Export Format Selection Dialog
    if (showExportFormatDialog) {
        AlertDialog(
            onDismissRequest = { showExportFormatDialog = false },
            containerColor = SurfaceSpaceElevated,
            title = {
                Text(
                    "Export Format",
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Choose the export format:",
                        color = TextMedium
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    // CSV Option
                    Button(
                        onClick = {
                            showExportFormatDialog = false
                            lastExportFormat = ExportFormat.CSV
                            if (isGroupExport) {
                                viewModel.exportGroupToCsv()
                            } else {
                                viewModel.exportToCsv()
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PrimaryNeon,
                            contentColor = SpaceBlack
                        ),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("CSV (Spreadsheet)", fontWeight = FontWeight.Bold)
                    }

                    // vCard Option
                    Button(
                        onClick = {
                            showExportFormatDialog = false
                            lastExportFormat = ExportFormat.VCARD
                            if (isGroupExport) {
                                viewModel.exportGroupToVCard()
                            } else {
                                viewModel.exportToVCard()
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SecondaryNeon,
                            contentColor = SpaceBlack
                        ),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("vCard (Contact File)", fontWeight = FontWeight.Bold)
                    }

                    // Excel-Compatible Option (CSV with Excel MIME type)
                    Button(
                        onClick = {
                            showExportFormatDialog = false
                            lastExportFormat = ExportFormat.EXCEL_COMPATIBLE
                            if (isGroupExport) {
                                viewModel.exportGroupToCsv()
                            } else {
                                viewModel.exportToCsv()
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SuccessNeon,
                            contentColor = SpaceBlack
                        ),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Excel Compatible", fontWeight = FontWeight.Bold)
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showExportFormatDialog = false }) {
                    Text("CANCEL", color = TextMedium)
                }
            }
        )
    }

    // Export Data Dialog with Share options
    if (exportData != null) {
        val fileName = "contacts_export.${lastExportFormat.extension}"

        AlertDialog(
            onDismissRequest = { viewModel.clearExportData() },
            containerColor = SurfaceSpaceElevated,
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = SuccessNeon,
                        modifier = Modifier.size(24.dp)
                    )
                    Text(
                        "Export Ready",
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            text = {
                Column {
                    Text(
                        "Your contacts have been exported. Choose how to share:",
                        color = TextMedium
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    // Preview box
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 120.dp)
                            .background(SurfaceSpace, RoundedCornerShape(8.dp))
                            .padding(12.dp)
                    ) {
                        Text(
                            exportData?.take(300)?.let {
                                if ((exportData?.length ?: 0) > 300) "$it..." else it
                            } ?: "",
                            color = TextMedium,
                            fontSize = 10.sp,
                            lineHeight = 12.sp
                        )
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // Share buttons grid
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        // Primary Share button
                        Button(
                            onClick = {
                                exportData?.let {
                                    shareLauncher.share(it, fileName, lastExportFormat.mimeType)
                                }
                                viewModel.clearExportData()
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = PrimaryNeon,
                                contentColor = SpaceBlack
                            ),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Default.Share, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("SHARE", fontWeight = FontWeight.Bold)
                        }

                        // Google Sheets & Excel row (only for CSV/Excel formats)
                        if (lastExportFormat != ExportFormat.VCARD) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                // Google Sheets button
                                OutlinedButton(
                                    onClick = {
                                        exportData?.let {
                                            shareLauncher.openInGoogleSheets(it, fileName)
                                        }
                                        viewModel.clearExportData()
                                    },
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        contentColor = SuccessNeon
                                    ),
                                    border = ButtonDefaults.outlinedButtonBorder(true).copy(
                                        brush = androidx.compose.ui.graphics.SolidColor(SuccessNeon)
                                    ),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Text("Sheets", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                }

                                // Excel button
                                OutlinedButton(
                                    onClick = {
                                        exportData?.let {
                                            shareLauncher.openInExcel(it, fileName)
                                        }
                                        viewModel.clearExportData()
                                    },
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        contentColor = SecondaryNeon
                                    ),
                                    border = ButtonDefaults.outlinedButtonBorder(true).copy(
                                        brush = androidx.compose.ui.graphics.SolidColor(SecondaryNeon)
                                    ),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Text("Excel", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                }
                            }
                        }

                        // Copy to clipboard
                        OutlinedButton(
                            onClick = {
                                exportData?.let { data -> 
                                    clipboard.setText(AnnotatedString(data)) 
                                }
                                viewModel.clearExportData()
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = TextMedium
                            ),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Copy to Clipboard", fontWeight = FontWeight.Medium)
                        }
                    }
                }
            },
            confirmButton = {
            },
            dismissButton = {
                TextButton(onClick = { viewModel.clearExportData() }) {
                    Text("CLOSE", color = TextMedium)
                }
            }
        )
    }
}

@Composable
private fun ResultsUtilityBar(
    contactType: ContactType,
    hasActionItems: Boolean,
    onDeleteAll: () -> Unit = {},
    onMergeAll: () -> Unit = {},
    onExportAll: () -> Unit = {}
) {
    val isDuplicateFilter = contactType.name.startsWith("DUP") && contactType != ContactType.DUPLICATE
    val canDelete = contactType.name.startsWith("JUNK") || contactType == ContactType.NON_WHATSAPP
    val isFormat = contactType == ContactType.FORMAT_ISSUE
    val accentColor = getColorForType(contactType)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 16.dp)
            .glassy(radius = 12.dp)
            .padding(8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(accentColor, CircleShape)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "ACTIONS",
                style = MaterialTheme.typography.labelLarge,
                color = TextMedium,
                fontWeight = FontWeight.Bold
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // Export Action
            TextButton(
                onClick = onExportAll,
                enabled = hasActionItems,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = PrimaryNeon,
                    disabledContentColor = TextLow
                ),
                modifier = Modifier.height(32.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
            ) {
                Icon(Icons.Default.Share, null, modifier = Modifier.size(14.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("EXPORT", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }

            // Primary Action (Merge or Delete or Fix)
            when {
                isDuplicateFilter || contactType == ContactType.DUPLICATE -> {
                    Button(
                        onClick = onMergeAll,
                        enabled = hasActionItems,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PrimaryNeon,
                            contentColor = SpaceBlack,
                            disabledContainerColor = GlassBorder,
                            disabledContentColor = TextLow
                        ),
                        modifier = Modifier.height(32.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(if (isIOS) "GROUP ALL" else "LINK ALL", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
                canDelete -> {
                    Button(
                        onClick = onDeleteAll,
                        enabled = hasActionItems,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ErrorNeon,
                            contentColor = SpaceBlack,
                            disabledContainerColor = GlassBorder,
                            disabledContentColor = TextLow
                        ),
                        modifier = Modifier.height(32.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text("TRASH ALL", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
                isFormat -> {
                    Button(
                        onClick = onDeleteAll, // Uses performAction which handles FORMAT_ISSUE
                        enabled = hasActionItems,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SecondaryNeon,
                            contentColor = SpaceBlack,
                            disabledContainerColor = GlassBorder,
                            disabledContentColor = TextLow
                        ),
                        modifier = Modifier.height(32.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text("FIX ALL", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun DuplicateGroupList(
    groups: List<DuplicateGroupSummary>,
    accentColor: Color,
    listState: androidx.compose.foundation.lazy.LazyListState,
    onGroupClick: (DuplicateGroupSummary) -> Unit
) {
    if (groups.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("No duplicate groups found.", color = TextLow)
        }
    } else {
        val sortedGroups = remember(groups) { groups.sortedBy { it.groupKey } }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(bottom = 20.dp)
        ) {
            items(
                items = sortedGroups,
                key = { it.groupKey },
                contentType = { "duplicate_group_row" }
            ) { group ->
                DuplicateGroupItem(group, accentColor, onGroupClick)
            }
        }
    }
}

private data class EmptyStateContent(
    val headline: String,
    val message: String,
    val iconTint: Color,
    val iconAlpha: Float,
    val isSuccess: Boolean
)

private fun ContactType.isCleanupCategory(): Boolean = when (this) {
    ContactType.JUNK,
    ContactType.NON_WHATSAPP,
    ContactType.DUPLICATE,
    ContactType.DUP_EMAIL,
    ContactType.DUP_NUMBER,
    ContactType.DUP_NAME,
    ContactType.DUP_SIMILAR_NAME,
    ContactType.DUP_CROSS_ACCOUNT,
    ContactType.FORMAT_ISSUE,
    ContactType.SENSITIVE,
    ContactType.JUNK_NO_NAME,
    ContactType.JUNK_NO_NUMBER,
    ContactType.JUNK_SUSPICIOUS,
    ContactType.JUNK_INVALID_CHAR,
    ContactType.JUNK_LONG_NUMBER,
    ContactType.JUNK_SHORT_NUMBER,
    ContactType.JUNK_REPETITIVE,
    ContactType.JUNK_SYMBOL,
    ContactType.JUNK_NUMERICAL_NAME,
    ContactType.JUNK_EMOJI_NAME,
    ContactType.JUNK_FANCY_FONT -> true
    else -> false
}

private fun ContactType.emptyStateLabel(): String = when (this) {
    ContactType.WHATSAPP -> "WhatsApp contacts"
    ContactType.TELEGRAM -> "Telegram contacts"
    ContactType.NON_WHATSAPP -> "non-WhatsApp contacts"
    ContactType.ACCOUNT -> "account groups"
    ContactType.JUNK -> "junk contacts"
    ContactType.DUPLICATE -> "duplicate contacts"
    ContactType.DUP_EMAIL -> "duplicate emails"
    ContactType.DUP_NUMBER -> "duplicate numbers"
    ContactType.DUP_NAME -> "duplicate names"
    ContactType.DUP_SIMILAR_NAME -> "similar names"
    ContactType.DUP_CROSS_ACCOUNT -> "cross-account duplicates"
    ContactType.FORMAT_ISSUE -> "format issues"
    ContactType.SENSITIVE -> "sensitive data"
    ContactType.JUNK_NO_NAME -> "contacts without names"
    ContactType.JUNK_NO_NUMBER -> "contacts without numbers"
    ContactType.JUNK_SUSPICIOUS -> "suspicious contacts"
    ContactType.JUNK_INVALID_CHAR -> "invalid characters"
    ContactType.JUNK_LONG_NUMBER -> "long numbers"
    ContactType.JUNK_SHORT_NUMBER -> "short numbers"
    ContactType.JUNK_REPETITIVE -> "repetitive digits"
    ContactType.JUNK_SYMBOL -> "symbolic names"
    ContactType.JUNK_NUMERICAL_NAME -> "numerical names"
    ContactType.JUNK_EMOJI_NAME -> "emoji names"
    ContactType.JUNK_FANCY_FONT -> "fancy fonts"
    else -> "contacts"
}

private fun emptyStateContent(type: ContactType, accentColor: Color): EmptyStateContent {
    val label = type.emptyStateLabel()
    return if (type.isCleanupCategory()) {
        EmptyStateContent(
            headline = "All Clear!",
            message = "No $label found",
            iconTint = accentColor,
            iconAlpha = 0.5f,
            isSuccess = true
        )
    } else {
        EmptyStateContent(
            headline = "Nothing Here Yet",
            message = "No $label found",
            iconTint = TextMedium,
            iconAlpha = 0.7f,
            isSuccess = false
        )
    }
}

@Composable
private fun EmptyCategoryState(type: ContactType, accentColor: Color) {
    val emptyState = remember(type, accentColor) { emptyStateContent(type, accentColor) }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .semantics(mergeDescendants = true) {
                contentDescription = "${emptyState.headline}. ${emptyState.message}"
            },
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .size(80.dp)
                    .clip(CircleShape)
                    .background(
                        if (emptyState.isSuccess) {
                            accentColor.copy(alpha = 0.1f)
                        } else {
                            Color.White.copy(alpha = 0.06f)
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (emptyState.isSuccess) Icons.Default.CheckCircle else Icons.Default.Info,
                    contentDescription = null,
                    modifier = Modifier.size(40.dp),
                    tint = emptyState.iconTint.copy(alpha = emptyState.iconAlpha)
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                emptyState.headline,
                style = MaterialTheme.typography.titleMedium,
                color = TextMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                emptyState.message,
                style = MaterialTheme.typography.bodySmall,
                color = TextLow
            )
        }
    }
}

@Composable
private fun DuplicateGroupItem(
    group: DuplicateGroupSummary,
    accentColor: Color,
    onGroupClick: (DuplicateGroupSummary) -> Unit
) {
    val displayGroupKey = remember(group.groupKey) {
        stripDuplicateGroupTypePrefix(group.groupKey)
    }
    // 2026 Fix: Removed redundant AnimatedVisibility(visible = true)
    // Animation is handled by LazyColumn's item appearance
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .glassy(radius = 16.dp)
            .clickable(role = Role.Button) { onGroupClick(group) }
            .semantics(mergeDescendants = true) {
                contentDescription = "Group $displayGroupKey, ${group.count} contacts. ${group.previewNames}"
            }
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .background(accentColor.copy(alpha = 0.2f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(
                group.count.toString(),
                color = accentColor,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(modifier = Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                displayGroupKey,
                color = TextHigh,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (group.previewNames.isNotEmpty()) {
                Text(
                    group.previewNames,
                    color = TextMedium,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "View", tint = TextMedium)
    }
}

@Composable
private fun ContactListItem(
    contact: Contact,
    accentColor: Color,
    isFormatType: Boolean = false,
    onContactClick: (Contact) -> Unit = {},
    onDeleteContact: (Contact) -> Unit = {},
    onEditContact: (Contact) -> Unit = {}
) {
    // 2026 Fix: Removed redundant AnimatedVisibility(visible = true)
    // Animation is handled by LazyColumn's item appearance
    val formatDisplay = if (isFormatType) {
        formatIssueDisplay(contact.numbers, contact.normalizedNumber)
    } else {
        null
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .glassy(radius = 16.dp)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .clickable(role = Role.Button) { onContactClick(contact) }
                .semantics(mergeDescendants = true) {
                    val phoneDesc = formatDisplay?.let { "${it.sourceNumber} to ${it.normalizedNumber}" }
                        ?: contact.normalizedNumber
                        ?: contact.numbers.firstOrNull()
                        ?: "No Number"
                    contentDescription = "Contact ${contact.name ?: "Unknown"}, phone number $phoneDesc"
                },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(accentColor.copy(alpha = 0.2f)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    contact.name?.firstOrNull()?.uppercaseChar()?.toString() ?: "?",
                    color = accentColor,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    contact.name ?: "Unknown",
                    style = MaterialTheme.typography.bodyLarge,
                    color = Color.White,
                    fontWeight = FontWeight.Medium
                )

                if (formatDisplay != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            formatDisplay.sourceNumber,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextMedium
                        )
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = null,
                            modifier = Modifier
                                .size(16.dp)
                                .padding(horizontal = 4.dp),
                            tint = SecondaryNeon
                        )
                        Text(
                            formatDisplay.normalizedNumber,
                            style = MaterialTheme.typography.bodySmall,
                            color = SecondaryNeon,
                            fontWeight = FontWeight.Bold
                        )
                    }
                } else {
                    Text(
                        contact.normalizedNumber ?: contact.numbers.firstOrNull() ?: "No Number",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMedium
                    )
                }
            }
        }

        // Action Icons (Edit & Delete) - 44dp touch targets per Apple HIG
        Row(
            modifier = Modifier.padding(start = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Edit (Pencil) Icon - 44dp minimum touch target per Apple HIG
            IconButton(
                onClick = { onEditContact(contact) },
                modifier = Modifier.size(44.dp)
            ) {
                Icon(
                    Icons.Default.Edit,
                    contentDescription = "Edit ${contact.name ?: "contact"}",
                    tint = TextMedium.copy(alpha = 0.8f),
                    modifier = Modifier.size(24.dp)
                )
            }

            // Delete (Trash) Icon - 44dp minimum touch target per Apple HIG
            IconButton(
                onClick = { onDeleteContact(contact) },
                modifier = Modifier.size(44.dp)
            ) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = "Delete ${contact.name ?: "contact"}",
                    tint = ErrorNeon.copy(alpha = 0.9f),
                    modifier = Modifier.size(24.dp)
                )
            }
        }
    }
}

/**
 * Banner shown when free trial actions are exhausted.
 * Prompts user to upgrade to premium.
 */
@Composable
private fun FreeActionsExhaustedBanner(
    onUpgradeClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                brush = androidx.compose.ui.graphics.Brush.horizontalGradient(
                    colors = listOf(
                        WarningNeon.copy(alpha = 0.15f),
                        ErrorNeon.copy(alpha = 0.15f)
                    )
                ),
                shape = RoundedCornerShape(12.dp)
            )
            .semantics(mergeDescendants = true) { role = Role.Button }
            .clickable(onClickLabel = "Upgrade to premium") { onUpgradeClick() }
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            Icon(
                Icons.Default.Lock,
                contentDescription = null,
                tint = WarningNeon,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column {
                Text(
                    "Free Trial Used",
                    color = TextHigh,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
                Text(
                    "Upgrade to delete, merge & fix contacts",
                    color = TextMedium,
                    fontSize = 12.sp
                )
            }
        }
        Button(
            onClick = onUpgradeClick,
            colors = ButtonDefaults.buttonColors(
                containerColor = PrimaryNeon,
                contentColor = SpaceBlack
            ),
            shape = RoundedCornerShape(8.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
        ) {
            Text("UPGRADE", fontWeight = FontWeight.Bold, fontSize = 12.sp)
        }
    }
}

private fun getColorForType(type: ContactType): Color {
    return when {
        type.name.startsWith("JUNK") || type == ContactType.JUNK_FANCY_FONT -> ErrorNeon
        type == ContactType.NON_WHATSAPP -> WarningNeon
        type.name.startsWith("DUP") -> WarningNeon
        type == ContactType.WHATSAPP -> SuccessNeon
        type == ContactType.TELEGRAM -> SecondaryNeon
        type == ContactType.SENSITIVE -> WarningNeon
        type == ContactType.FORMAT_ISSUE -> SecondaryNeon
        else -> PrimaryNeon
    }
}
