@file:Suppress("DEPRECATION")
package com.ogabassey.contactscleaner.ui.whatsapp

import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import com.ogabassey.contactscleaner.data.api.BusinessDetectionProgress
import com.ogabassey.contactscleaner.data.api.WhatsAppContact
import com.ogabassey.contactscleaner.data.repository.WhatsAppNameSyncPlan
import com.ogabassey.contactscleaner.domain.model.WhatsAppCloudSuitePlan
import com.ogabassey.contactscleaner.ui.theme.*
import com.ogabassey.contactscleaner.util.formatWithCommas
import com.ogabassey.contactscleaner.util.rememberShareLauncher
import org.koin.compose.viewmodel.koinViewModel

/**
 * WhatsApp Contacts screen with Business/Personal tabs and export functionality.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WhatsAppContactsScreen(
    viewModel: WhatsAppContactsViewModel = koinViewModel(),
    onNavigateBack: () -> Unit,
    onNavigateToLink: () -> Unit,
    onNavigateToPaywall: () -> Unit = {}
) {
    val state by viewModel.state.collectAsState()
    val selectedTab by viewModel.selectedTab.collectAsState()
    // 2026 Best Practice: Collect filteredContacts as StateFlow (computed once per state change)
    val filteredContacts by viewModel.filteredContacts.collectAsState()
    var showExportMenu by remember { mutableStateOf(false) }
    var showExportDialog by remember { mutableStateOf(false) }
    var showSaveNamesConfirmDialog by remember { mutableStateOf(false) }
    var showNicknameUpgradeDialog by remember { mutableStateOf(false) }
    var showBusinessEnrichmentDialog by remember { mutableStateOf(false) }
    var showCategoryLabelsDialog by remember { mutableStateOf(false) }
    var showDeadNumbersDialog by remember { mutableStateOf(false) }
    val exportData by viewModel.exportData.collectAsState()
    val exportPayload by viewModel.exportPayload.collectAsState()
    val saveNamesState by viewModel.saveNamesState.collectAsState()
    val cloudSuiteActionState by viewModel.cloudSuiteActionState.collectAsState()
    val showPaywall by viewModel.showPaywall.collectAsState()
    val clipboard = LocalClipboardManager.current
    val shareLauncher = rememberShareLauncher()

    LaunchedEffect(showPaywall) {
        if (showPaywall) {
            showExportMenu = false
            showExportDialog = false
            showSaveNamesConfirmDialog = false
            showNicknameUpgradeDialog = false
            showBusinessEnrichmentDialog = false
            showCategoryLabelsDialog = false
            showDeadNumbersDialog = false
            viewModel.clearExportData()
            viewModel.consumeShowPaywall()
            onNavigateToPaywall()
        }
    }

    // Handle export data when available
    LaunchedEffect(exportPayload) {
        if (exportPayload != null) {
            showExportDialog = true
        }
    }

    Scaffold(
        containerColor = SpaceBlack,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "WhatsApp Contacts",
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
                    if (state is WhatsAppContactsState.Loaded) {
                        Box {
                            IconButton(onClick = { showExportMenu = true }) {
                                Icon(
                                    Icons.Default.Share,
                                    contentDescription = "Export",
                                    tint = Color.White
                                )
                            }
                            DropdownMenu(
                                expanded = showExportMenu,
                                onDismissRequest = { showExportMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Export All as vCard (.vcf)") },
                                    leadingIcon = { Icon(Icons.Default.ContactPage, null) },
                                    onClick = {
                                        showExportMenu = false
                                        viewModel.exportToVCard()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Export All as CSV (.csv)") },
                                    leadingIcon = { Icon(Icons.Default.Description, null) },
                                    onClick = {
                                        showExportMenu = false
                                        viewModel.exportToCsv()
                                    }
                                )
                                val plan = (state as? WhatsAppContactsState.Loaded)?.nameSyncPlan
                                if (plan != null && plan.totalActionableCount > 0) {
                                    HorizontalDivider()
                                    DropdownMenuItem(
                                        text = { Text("Preview Unsaved/Unnamed (.vcf)") },
                                        leadingIcon = { Icon(Icons.Default.Preview, null) },
                                        onClick = {
                                            showExportMenu = false
                                            viewModel.exportNameSyncPreviewToVCard()
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Save WhatsApp Names (${plan.totalActionableCount.formatWithCommas()})") },
                                        leadingIcon = { Icon(Icons.Default.PersonAdd, null) },
                                        onClick = {
                                            showExportMenu = false
                                            showSaveNamesConfirmDialog = true
                                        }
                                    )
                                }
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
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            when (val currentState = state) {
                is WhatsAppContactsState.Loading,
                is WhatsAppContactsState.LoadingMore -> {
                    LoadingContent()
                }
                is WhatsAppContactsState.NotConnected -> {
                    NotConnectedContent(onLinkWhatsApp = onNavigateToLink)
                }
                is WhatsAppContactsState.Error -> {
                    ErrorContent(
                        message = currentState.message,
                        onRetry = { viewModel.loadContacts() }
                    )
                }
                is WhatsAppContactsState.Loaded -> {
                    ContactsContent(
                        // 2026 Best Practice: Use derived StateFlow instead of calling method in composition
                        contacts = filteredContacts,
                        businessCount = currentState.businessCount,
                        personalCount = currentState.personalCount,
                        totalCount = currentState.totalCount,
                        nonWhatsAppCount = currentState.nonWhatsAppCount,
                        selectedTab = selectedTab,
                        onTabSelected = { viewModel.selectTab(it) },
                        businessDetectionProgress = currentState.businessDetectionProgress,
                        headerContent = {
                            WhatsAppNameSyncBanner(
                                plan = currentState.nameSyncPlan,
                                saveNamesState = saveNamesState,
                                onOpenSaveConfirm = { showSaveNamesConfirmDialog = true },
                                onExportVcfPreview = { viewModel.exportNameSyncPreviewToVCard() },
                                onDismissStatus = { viewModel.dismissSaveNamesStatus() }
                            )
                            WhatsAppCloudSuiteToolbox(
                                plan = currentState.cloudSuitePlan,
                                actionState = cloudSuiteActionState,
                                onDismissStatus = { viewModel.dismissCloudSuiteActionStatus() },
                                onOpenNicknameUpgrades = { showNicknameUpgradeDialog = true },
                                onOpenBusinessEnrichment = { showBusinessEnrichmentDialog = true },
                                onOpenCategoryLabels = { showCategoryLabelsDialog = true },
                                onOpenDeadNumbers = { showDeadNumbersDialog = true }
                            )
                        }
                    )
                }
            }
        }
    }

    // Save WhatsApp Names confirmation & preview dialog
    val currentPlan = (state as? WhatsAppContactsState.Loaded)?.nameSyncPlan
    if (showSaveNamesConfirmDialog && currentPlan != null && currentPlan.totalActionableCount > 0) {
        AlertDialog(
            onDismissRequest = { showSaveNamesConfirmDialog = false },
            title = { Text("Save WhatsApp Names", color = Color.White, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Save ${currentPlan.totalActionableCount.formatWithCommas()} ${if (currentPlan.totalActionableCount == 1) "contact" else "contacts"} using their WhatsApp profile or business name:",
                        color = TextMedium
                    )
                    Text(
                        "• ${currentPlan.newCount.formatWithCommas()} unsaved WhatsApp ${if (currentPlan.newCount == 1) "number" else "numbers"} will be added to ${currentPlan.targetAccount.displayLabel}",
                        color = Color.White,
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "• ${currentPlan.renameCount.formatWithCommas()} ${if (currentPlan.renameCount == 1) "contact" else "contacts"} saved only as a phone number will be updated with their WhatsApp name",
                        color = Color.White,
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (currentPlan.alreadyNamedCount > 0) {
                        Text(
                            "• ${currentPlan.alreadyNamedCount.formatWithCommas()} already-named contacts will be kept untouched",
                            color = TextLow,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showSaveNamesConfirmDialog = false
                        viewModel.saveWhatsAppNamesToDeviceContacts()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryNeon)
                ) {
                    Icon(Icons.Default.PersonAdd, null, tint = SpaceBlack, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Save to Contacts", color = SpaceBlack, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = {
                            showSaveNamesConfirmDialog = false
                            viewModel.exportNameSyncPreviewToVCard()
                        }
                    ) {
                        Text("Preview .vcf", color = SecondaryNeon)
                    }
                    TextButton(onClick = { showSaveNamesConfirmDialog = false }) {
                        Text("Cancel", color = TextMedium)
                    }
                }
            },
            containerColor = DeepSpace
        )
    }

    // Cloud Suite interactive review dialogs
    val currentSuitePlan: WhatsAppCloudSuitePlan? = (state as? WhatsAppContactsState.Loaded)?.cloudSuitePlan
    if (showNicknameUpgradeDialog && currentSuitePlan != null && currentSuitePlan.nicknameUpgrades.isNotEmpty()) {
        NicknameUpgradeReviewDialog(
            candidates = currentSuitePlan.nicknameUpgrades,
            onDismiss = { showNicknameUpgradeDialog = false },
            onConfirm = { selectedIds ->
                showNicknameUpgradeDialog = false
                viewModel.applyNicknameUpgrades(selectedIds)
            }
        )
    }

    if (showBusinessEnrichmentDialog &&
        currentSuitePlan != null &&
        currentSuitePlan.businessEnrichments.any { it.visibleFieldSummaryLabels().isNotEmpty() }
    ) {
        BusinessEnrichmentReviewDialog(
            enrichments = currentSuitePlan.businessEnrichments,
            onDismiss = { showBusinessEnrichmentDialog = false },
            onConfirm = { selectedIds ->
                showBusinessEnrichmentDialog = false
                viewModel.applyBusinessProfileEnrichments(selectedIds)
            }
        )
    }

    if (showCategoryLabelsDialog && currentSuitePlan != null && currentSuitePlan.categoryLabels.isNotEmpty()) {
        CategoryLabelsReviewDialog(
            categoryCounts = currentSuitePlan.categoryCounts,
            assignments = currentSuitePlan.categoryLabels,
            onDismiss = { showCategoryLabelsDialog = false },
            onConfirm = { selectedLabels ->
                showCategoryLabelsDialog = false
                viewModel.applyBusinessCategoryLabels(selectedLabels)
            }
        )
    }

    if (showDeadNumbersDialog && currentSuitePlan != null && currentSuitePlan.deadSecondaryNumbers.isNotEmpty()) {
        DeadSecondaryNumbersReviewDialog(
            candidates = currentSuitePlan.deadSecondaryNumbers,
            onDismiss = { showDeadNumbersDialog = false },
            onConfirm = { selectedIds ->
                showDeadNumbersDialog = false
                viewModel.applyDeadSecondaryNumberCleanup(selectedIds)
            }
        )
    }

    // Export dialog with native file Share / Save (.vcf or .csv) + Copy fallback
    val activePayload = exportPayload
    if (showExportDialog && activePayload != null) {
        AlertDialog(
            onDismissRequest = {
                showExportDialog = false
                viewModel.clearExportData()
            },
            title = { Text("Export Ready", color = Color.White) },
            text = {
                Column {
                    Text(
                        "${activePayload.formatLabel} (${activePayload.fileName}) generated with ${activePayload.contactCount.formatWithCommas()} contacts.",
                        color = TextMedium
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        "Save or share the file directly (e.g. Contacts, Files, Drive, Sheets), or copy to clipboard.",
                        color = TextLow
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        shareLauncher.share(
                            content = activePayload.content,
                            fileName = activePayload.fileName,
                            mimeType = activePayload.mimeType
                        )
                        showExportDialog = false
                        viewModel.clearExportData()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryNeon)
                ) {
                    Icon(Icons.Default.Share, null, tint = SpaceBlack, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Share / Save File", color = SpaceBlack, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (activePayload.content.length <= 500_000) {
                        TextButton(
                            onClick = {
                                exportData?.let { clipboard.setText(AnnotatedString(it)) }
                                showExportDialog = false
                                viewModel.clearExportData()
                            }
                        ) {
                            Text("Copy", color = SecondaryNeon)
                        }
                    }
                    TextButton(
                        onClick = {
                            showExportDialog = false
                            viewModel.clearExportData()
                        }
                    ) {
                        Text("Close", color = TextMedium)
                    }
                }
            },
            containerColor = DeepSpace
        )
    }
}

@Composable
private fun LoadingContent() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = PrimaryNeon)
            Spacer(modifier = Modifier.height(16.dp))
            Text("Loading contacts...", color = TextMedium)
        }
    }
}

@Composable
private fun NotConnectedContent(onLinkWhatsApp: () -> Unit) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(32.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(80.dp)
                    .clip(CircleShape)
                    .background(PrimaryNeon.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.LinkOff,
                    contentDescription = null,
                    tint = PrimaryNeon,
                    modifier = Modifier.size(40.dp)
                )
            }
            Spacer(modifier = Modifier.height(24.dp))
            Text(
                "WhatsApp Not Linked",
                style = MaterialTheme.typography.titleLarge,
                color = Color.White,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                "Link your WhatsApp to see your contacts with business detection",
                style = MaterialTheme.typography.bodyMedium,
                color = TextMedium
            )
            Spacer(modifier = Modifier.height(24.dp))
            Button(
                onClick = onLinkWhatsApp,
                colors = ButtonDefaults.buttonColors(containerColor = PrimaryNeon),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Default.Link, null, tint = SpaceBlack)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Link WhatsApp", color = SpaceBlack, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun ErrorContent(message: String, onRetry: () -> Unit) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(32.dp)
        ) {
            Icon(
                Icons.Default.Error,
                contentDescription = null,
                tint = ErrorNeon,
                modifier = Modifier.size(48.dp)
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(message, color = TextMedium)
            Spacer(modifier = Modifier.height(16.dp))
            Button(
                onClick = onRetry,
                colors = ButtonDefaults.buttonColors(containerColor = PrimaryNeon)
            ) {
                Text("Retry", color = SpaceBlack)
            }
        }
    }
}

@Composable
internal fun WhatsAppSample() {
    var show by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { show = true }) { Text("See sample results", color = SecondaryNeon) }
    if (!show) return

    val samples = remember {
        listOf(
            WhatsAppContact("sample-1", "+1 202 555 0146", name = "Ada Okafor"),
            WhatsAppContact("sample-2", "+1 202 555 0147", name = "Lagos Bakery", isBusiness = true),
            WhatsAppContact("sample-3", "+1 202 555 0148", name = "Sam Taylor")
        )
    }
    var tab by remember { mutableStateOf(ContactsTab.ALL) }
    androidx.compose.ui.window.Dialog(
        onDismissRequest = { show = false },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(Modifier.fillMaxSize().background(SpaceBlack).safeDrawingPadding()) {
            TextButton(onClick = { show = false }) { Text("Close sample", color = PrimaryNeon) }
            Text("Fictional contacts • No account linked", Modifier.padding(16.dp), color = TextHigh)
            ContactsContent(
                contacts = when (tab) {
                    ContactsTab.ALL -> samples
                    ContactsTab.BUSINESS -> samples.filter { it.isBusiness }
                    ContactsTab.PERSONAL -> samples.filterNot { it.isBusiness }
                },
                businessCount = samples.count { it.isBusiness },
                personalCount = samples.count { !it.isBusiness },
                totalCount = samples.size,
                nonWhatsAppCount = 0,
                selectedTab = tab,
                onTabSelected = { tab = it }
            )
        }
    }
}

@Composable
private fun ContactsContent(
    contacts: List<WhatsAppContact>,
    businessCount: Int,
    personalCount: Int,
    totalCount: Int,
    nonWhatsAppCount: Int,
    selectedTab: ContactsTab,
    onTabSelected: (ContactsTab) -> Unit,
    businessDetectionProgress: BusinessDetectionProgress? = null,
    headerContent: (@Composable () -> Unit)? = null
) {
    val uniqueContacts = remember(contacts) {
        contacts.distinctBy { "${it.jid}|${it.phoneNumber}" }
    }
    LazyColumn(Modifier.fillMaxSize()) {
        if (headerContent != null) {
            item(key = "cloud_suite_headers") {
                headerContent()
            }
        }
        item {
            AnimatedCategoryCards(
                totalCount = totalCount,
                businessCount = businessCount,
                personalCount = personalCount,
                nonWhatsAppCount = nonWhatsAppCount,
                selectedTab = selectedTab,
                onTabSelected = onTabSelected,
                businessDetectionProgress = businessDetectionProgress
            )

            // Tabs
            PrimaryTabRow(
                selectedTabIndex = selectedTab.ordinal,
                containerColor = Color.Transparent,
                contentColor = PrimaryNeon
            ) {
                Tab(
                    selected = selectedTab == ContactsTab.ALL,
                    onClick = { onTabSelected(ContactsTab.ALL) },
                    text = { Text("All ($totalCount)") },
                    selectedContentColor = PrimaryNeon,
                    unselectedContentColor = TextMedium
                )
                Tab(
                    selected = selectedTab == ContactsTab.BUSINESS,
                    onClick = { onTabSelected(ContactsTab.BUSINESS) },
                    text = { Text("Business ($businessCount)") },
                    selectedContentColor = SecondaryNeon,
                    unselectedContentColor = TextMedium
                )
                Tab(
                    selected = selectedTab == ContactsTab.PERSONAL,
                    onClick = { onTabSelected(ContactsTab.PERSONAL) },
                    text = { Text("Personal ($personalCount)") },
                    selectedContentColor = PrimaryNeon,
                    unselectedContentColor = TextMedium
                )
            }
        }
        if (uniqueContacts.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Default.PersonSearch,
                            contentDescription = null,
                            tint = TextLow,
                            modifier = Modifier.size(48.dp)
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            "No contacts in this category",
                            color = TextMedium
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            "Contacts will appear after WhatsApp syncs",
                            color = TextLow,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        } else {
            items(
                items = uniqueContacts,
                key = { "${it.jid}|${it.phoneNumber}" },
                contentType = { "whatsapp_contact_row" }
            ) { contact ->
                Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    ContactCard(contact = contact)
                }
            }
        }
    }
}

/**
 * 2026 Best Practice: Animated category cards with populating count-up effect.
 * Users see numbers visibly increasing as business detection progresses.
 */
@Composable
private fun AnimatedCategoryCards(
    totalCount: Int,
    businessCount: Int,
    personalCount: Int,
    nonWhatsAppCount: Int,
    selectedTab: ContactsTab,
    onTabSelected: (ContactsTab) -> Unit,
    businessDetectionProgress: BusinessDetectionProgress?
) {
    val isDetecting = businessDetectionProgress?.inProgress == true

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Row with WhatsApp Personal, Business, and Non-WhatsApp cards
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // WhatsApp Personal Card
            AnimatedCountingCard(
                modifier = Modifier.weight(1f),
                count = personalCount,
                label = "WhatsApp",
                subtitle = "Personal",
                icon = Icons.Default.Person,
                color = PrimaryNeon,
                isSelected = selectedTab == ContactsTab.PERSONAL,
                isAnimating = isDetecting,
                onClick = { onTabSelected(ContactsTab.PERSONAL) }
            )

            // WhatsApp Business Card
            AnimatedCountingCard(
                modifier = Modifier.weight(1f),
                count = businessCount,
                label = "WhatsApp",
                subtitle = "Business",
                icon = Icons.Default.Business,
                color = SecondaryNeon,
                isSelected = selectedTab == ContactsTab.BUSINESS,
                isAnimating = isDetecting,
                onClick = { onTabSelected(ContactsTab.BUSINESS) }
            )

            // Non-WhatsApp Card (Phone contacts without WhatsApp)
            AnimatedCountingCard(
                modifier = Modifier.weight(1f),
                count = nonWhatsAppCount,
                label = "Phone",
                subtitle = "No WhatsApp",
                icon = Icons.Default.PhoneDisabled,
                color = TextMedium,
                isSelected = false,
                isAnimating = false,
                onClick = null
            )
        }

        // Detection progress indicator (compact)
        if (businessDetectionProgress != null && businessDetectionProgress.inProgress) {
            val progressPercent = if (businessDetectionProgress.total > 0) {
                (businessDetectionProgress.checked.toFloat() / businessDetectionProgress.total * 100).toInt()
            } else 0

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = DeepSpace
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // Pulsing indicator
                            val infiniteTransition = rememberInfiniteTransition(label = "pulse")
                            val alpha by infiniteTransition.animateFloat(
                                initialValue = 0.3f,
                                targetValue = 1f,
                                animationSpec = infiniteRepeatable(
                                    animation = tween(800),
                                    repeatMode = RepeatMode.Reverse
                                ),
                                label = "pulseAlpha"
                            )
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(SecondaryNeon.copy(alpha = alpha))
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Scanning contacts...",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextMedium
                            )
                        }
                        Text(
                            text = "$progressPercent%",
                            style = MaterialTheme.typography.bodySmall,
                            color = SecondaryNeon,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { if (businessDetectionProgress.total > 0) businessDetectionProgress.checked.toFloat() / businessDetectionProgress.total else 0f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(2.dp)),
                        color = SecondaryNeon,
                        trackColor = SpaceBlack
                    )
                }
            }
        }

        // All contacts card (full width)
        AnimatedCountingCard(
            modifier = Modifier.fillMaxWidth(),
            count = totalCount,
            label = "All WhatsApp",
            subtitle = "Contacts",
            icon = Icons.Default.Contacts,
            color = Color.White,
            isSelected = selectedTab == ContactsTab.ALL,
            isAnimating = false,
            onClick = { onTabSelected(ContactsTab.ALL) },
            compact = true
        )
    }
}

/**
 * 2026 Best Practice: Card with animated count-up effect.
 * Number animates smoothly when value changes.
 */
@Composable
private fun AnimatedCountingCard(
    modifier: Modifier = Modifier,
    count: Int,
    label: String,
    subtitle: String,
    icon: ImageVector,
    color: Color,
    isSelected: Boolean,
    isAnimating: Boolean,
    onClick: (() -> Unit)? = null,
    compact: Boolean = false
) {
    // 2026 Best Practice: Continuous interpolation animation
    // Smoothly counts up digit by digit instead of jumping
    var displayedCount by remember { mutableIntStateOf(0) }

    LaunchedEffect(count) {
        if (displayedCount == 0 && count > 0) {
            // Initial load - animate from 0 to count
            val steps = minOf(count, 60) // Max 60 steps for ~1 second animation
            val increment = maxOf(1, count / steps)
            while (displayedCount < count) {
                displayedCount = minOf(displayedCount + increment, count)
                kotlinx.coroutines.delay(16) // ~60fps
            }
        } else if (count > displayedCount) {
            // Incremental update - smoothly count up
            val difference = count - displayedCount
            val steps = minOf(difference, 30) // Max 30 steps for updates
            val increment = maxOf(1, difference / steps)
            while (displayedCount < count) {
                displayedCount = minOf(displayedCount + increment, count)
                kotlinx.coroutines.delay(16) // ~60fps
            }
        } else {
            displayedCount = count
        }
    }

    // Pulsing glow effect when animating
    val infiniteTransition = rememberInfiniteTransition(label = "cardPulse")
    val glowAlpha by infiniteTransition.animateFloat(
        initialValue = 0.1f,
        targetValue = 0.3f,
        animationSpec = infiniteRepeatable(
            animation = tween(1000),
            repeatMode = RepeatMode.Reverse
        ),
        label = "glowAlpha"
    )

    Surface(
        modifier = modifier
            .semantics(mergeDescendants = true) {
                if (onClick != null) {
                    role = Role.Tab
                    selected = isSelected
                }
                contentDescription = "$label $subtitle, $displayedCount contacts"
            }
            .then(
                if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
            ),
        shape = RoundedCornerShape(16.dp),
        color = if (isSelected) color.copy(alpha = 0.15f) else DeepSpace,
        border = if (isSelected) BorderStroke(2.dp, color) else null
    ) {
        Box {
            // Animated glow overlay when detecting
            if (isAnimating) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(
                            color.copy(alpha = glowAlpha),
                            RoundedCornerShape(16.dp)
                        )
                )
            }

            if (compact) {
                // Compact horizontal layout for "All" card
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(color.copy(alpha = 0.2f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                icon,
                                contentDescription = null,
                                tint = color,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.White,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = TextMedium
                            )
                        }
                    }
                    Text(
                        text = formatCount(displayedCount),
                        style = MaterialTheme.typography.headlineMedium,
                        color = color,
                        fontWeight = FontWeight.Bold
                    )
                }
            } else {
                // Full card layout
                Column(
                    modifier = Modifier.padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // Icon
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(color.copy(alpha = 0.2f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            icon,
                            contentDescription = null,
                            tint = color,
                            modifier = Modifier.size(24.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    // Animated count with large font
                    Text(
                        text = formatCount(displayedCount),
                        style = MaterialTheme.typography.headlineLarge.copy(
                            fontSize = 32.sp
                        ),
                        color = color,
                        fontWeight = FontWeight.Bold
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    // Labels
                    Text(
                        text = label,
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMedium,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = color,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * Format count with K/M suffixes for large numbers.
 * 2026 Best Practice: Use Kotlin multiplatform-compatible formatting (no String.format)
 */
private fun formatCount(count: Int): String {
    return when {
        count >= 1_000_000 -> {
            val value = count / 1_000_000.0
            "${((value * 10).toInt() / 10.0)}M"
        }
        count >= 1_000 -> {
            val value = count / 1_000.0
            "${((value * 10).toInt() / 10.0)}K"
        }
        else -> count.toString()
    }
}

@Composable
private fun StatItem(value: Int, label: String, color: Color = Color.White) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value.toString(),
            style = MaterialTheme.typography.headlineSmall,
            color = color,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = TextMedium
        )
    }
}

/**
 * 2026 Best Practice: Progress banner for background business detection.
 * Shows user the detection progress with percentage and counts.
 */
@Composable
private fun BusinessDetectionProgressBanner(progress: BusinessDetectionProgress) {
    val progressPercent = if (progress.total > 0) {
        (progress.checked.toFloat() / progress.total * 100).toInt()
    } else 0

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        shape = RoundedCornerShape(8.dp),
        color = SecondaryNeon.copy(alpha = 0.15f)
    ) {
        Column(
            modifier = Modifier.padding(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = SecondaryNeon,
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Detecting businesses...",
                        style = MaterialTheme.typography.bodySmall,
                        color = SecondaryNeon,
                        fontWeight = FontWeight.Medium
                    )
                }
                Text(
                    text = "${progress.checked} / ${progress.total} ($progressPercent%)",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextMedium
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { if (progress.total > 0) progress.checked.toFloat() / progress.total else 0f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp)),
                color = SecondaryNeon,
                trackColor = DeepSpace
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "${progress.businessCount} businesses found so far",
                style = MaterialTheme.typography.labelSmall,
                color = TextLow
            )
        }
    }
}

@Composable
private fun WhatsAppNameSyncBanner(
    plan: WhatsAppNameSyncPlan?,
    saveNamesState: SaveWhatsAppNamesState,
    onOpenSaveConfirm: () -> Unit,
    onExportVcfPreview: () -> Unit,
    onDismissStatus: () -> Unit
) {
    when (saveNamesState) {
        is SaveWhatsAppNamesState.Saving -> {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                shape = RoundedCornerShape(12.dp),
                color = PrimaryNeon.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, PrimaryNeon.copy(alpha = 0.4f))
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = PrimaryNeon,
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = saveNamesState.statusMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White
                    )
                }
            }
        }
        is SaveWhatsAppNamesState.Success -> {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                shape = RoundedCornerShape(12.dp),
                color = PrimaryNeon.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, PrimaryNeon.copy(alpha = 0.4f))
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "WhatsApp Names Saved!",
                            style = MaterialTheme.typography.titleSmall,
                            color = PrimaryNeon,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Added ${saveNamesState.savedNewCount.formatWithCommas()} new contacts and updated ${saveNamesState.renamedExistingCount.formatWithCommas()} number-only contacts.",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextMedium
                        )
                    }
                    IconButton(onClick = onDismissStatus) {
                        Icon(Icons.Default.Close, contentDescription = "Dismiss", tint = TextMedium)
                    }
                }
            }
        }
        is SaveWhatsAppNamesState.Error -> {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                shape = RoundedCornerShape(12.dp),
                color = ErrorNeon.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, ErrorNeon.copy(alpha = 0.4f))
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = saveNamesState.message,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        color = ErrorNeon
                    )
                    IconButton(onClick = onDismissStatus) {
                        Icon(Icons.Default.Close, contentDescription = "Dismiss", tint = TextMedium)
                    }
                }
            }
        }
        SaveWhatsAppNamesState.Idle -> {
            if (plan != null && plan.totalActionableCount > 0) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = DeepSpace,
                    border = BorderStroke(1.dp, PrimaryNeon.copy(alpha = 0.35f))
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.PersonAdd,
                                contentDescription = null,
                                tint = PrimaryNeon,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "${plan.totalActionableCount.formatWithCommas()} WhatsApp ${if (plan.totalActionableCount == 1) "Name" else "Names"} Ready to Save",
                                style = MaterialTheme.typography.titleSmall,
                                color = Color.White,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "${plan.newCount.formatWithCommas()} unsaved ${if (plan.newCount == 1) "number" else "numbers"} + ${plan.renameCount.formatWithCommas()} number-only ${if (plan.renameCount == 1) "contact has a WhatsApp profile name" else "contacts have WhatsApp profile names"}.",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextMedium
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = onOpenSaveConfirm,
                                colors = ButtonDefaults.buttonColors(containerColor = PrimaryNeon),
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    "Save WhatsApp Names",
                                    color = SpaceBlack,
                                    fontWeight = FontWeight.Bold,
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                            OutlinedButton(
                                onClick = onExportVcfPreview,
                                border = BorderStroke(1.dp, SecondaryNeon.copy(alpha = 0.5f)),
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    "Preview .vcf",
                                    color = SecondaryNeon,
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ContactCard(contact: WhatsAppContact) {
    val contactName = contact.effectiveDisplayName
    val businessText = if (contact.isBusiness) {
        val category = contact.businessProfile?.category
        if (category != null) "Business contact, $category" else "Business contact"
    } else {
        "Personal contact"
    }

    val announcement = "$contactName, ${contact.phoneNumber}, $businessText"

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = announcement
            },
        shape = RoundedCornerShape(12.dp),
        color = DeepSpace
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Avatar
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(
                        if (contact.isBusiness) SecondaryNeon.copy(alpha = 0.2f)
                        else PrimaryNeon.copy(alpha = 0.2f)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (contact.isBusiness) Icons.Default.Business else Icons.Default.Person,
                    contentDescription = null,
                    tint = if (contact.isBusiness) SecondaryNeon else PrimaryNeon,
                    modifier = Modifier.size(24.dp)
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            // Info
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = contactName,
                    style = MaterialTheme.typography.bodyLarge,
                    color = Color.White,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Text(
                    text = contact.phoneNumber,
                    style = MaterialTheme.typography.bodySmall,
                    color = TextMedium
                )

                val category = contact.businessProfile?.category
                if (contact.isBusiness && category != null) {
                    Text(
                        text = category,
                        style = MaterialTheme.typography.labelSmall,
                        color = SecondaryNeon
                    )
                }
            }

            // Business badge
            if (contact.isBusiness) {
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = SecondaryNeon.copy(alpha = 0.2f)
                ) {
                    Text(
                        "Business",
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = SecondaryNeon
                    )
                }
            }
        }
    }
}
