package com.ogabassey.contactscleaner.ui.results

import androidx.compose.foundation.background
import androidx.compose.animation.core.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.List

import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import contactscleaner.composeapp.generated.resources.Res
import contactscleaner.composeapp.generated.resources.account_dialog_item_announcement
import contactscleaner.composeapp.generated.resources.results_card_announcement
import contactscleaner.composeapp.generated.resources.results_card_count_title
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import com.ogabassey.contactscleaner.domain.model.ContactType
import com.ogabassey.contactscleaner.domain.model.ScanResult
import com.ogabassey.contactscleaner.ui.components.VerticalScrollBar
import com.ogabassey.contactscleaner.ui.components.glassy
import com.ogabassey.contactscleaner.ui.theme.*
import com.ogabassey.contactscleaner.ui.whatsapp.AccuracyState
import com.ogabassey.contactscleaner.ui.whatsapp.WhatsAppAccuracyCard
import com.ogabassey.contactscleaner.ui.whatsapp.WhatsAppCloudSuiteLockedCard
import com.ogabassey.contactscleaner.ui.whatsapp.WhatsAppContactsCard
import com.ogabassey.contactscleaner.ui.whatsapp.WhatsAppDisconnectButton
import com.ogabassey.contactscleaner.ui.whatsapp.WhatsAppLinkCard
import com.ogabassey.contactscleaner.ui.whatsapp.WhatsAppLinkState
import com.ogabassey.contactscleaner.ui.whatsapp.WhatsAppLinkViewModel
import com.ogabassey.contactscleaner.ui.whatsapp.SyncState
import com.ogabassey.contactscleaner.util.formatWithCommas
import com.ogabassey.contactscleaner.util.isAndroid
import com.ogabassey.contactscleaner.platform.WhatsAppDetectorConfig
import com.ogabassey.contactscleaner.util.isIOS
import org.koin.compose.viewmodel.koinViewModel

/**
 * Results Screen for Compose Multiplatform.
 *
 * Shows scan results and allows cleanup actions.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ResultsScreen(
    viewModel: ResultsViewModel = koinViewModel(),
    autoRescan: Boolean = false,
    onNavigateBack: () -> Unit = {},
    onNavigateToDetail: (ContactType) -> Unit = {},
    onNavigateToPaywall: () -> Unit = {},
    onNavigateToHistory: () -> Unit = {},
    onNavigateToWhatsAppLink: () -> Unit = {},
    onNavigateToWhatsAppContacts: () -> Unit = {},
    onNavigateToFeaturesDirectory: () -> Unit = {}
) {
    // 2026 Fix: Track if autoRescan has been consumed to prevent re-triggering on recomposition
    var autoRescanConsumed by remember { mutableStateOf(false) }

    // 2026 Fix: Automatically trigger rescan if requested via navigation (only once)
    LaunchedEffect(autoRescan) {
        if (autoRescan && !autoRescanConsumed) {
            autoRescanConsumed = true
            viewModel.rescan()
        }
    }
    val uiState by viewModel.uiState.collectAsState()
    val scanResult by viewModel.scanResult.collectAsState()
    val allIssuesCount by viewModel.allIssuesCount.collectAsState(initial = 0)
    val freeActions by viewModel.freeActionsRemaining.collectAsState(
        initial = com.ogabassey.contactscleaner.domain.repository.UsageRepository.MAX_FREE_ACTIONS
    )
    val isPremium by viewModel.isPremium.collectAsState()

    // 2026 Best Practice: Pull-to-refresh state for rescan with progress
    val isRefreshing by viewModel.isRefreshing.collectAsState()
    val refreshProgress by viewModel.refreshProgress.collectAsState()

    val guest = com.ogabassey.contactscleaner.ui.navigation.LocalGuest.current
    val whatsAppViewModel = if (guest == null) koinViewModel<WhatsAppLinkViewModel>() else null
    val whatsAppState = whatsAppViewModel?.state?.collectAsState()?.value ?: WhatsAppLinkState.Connected
    val syncState = whatsAppViewModel?.syncState?.collectAsState()?.value ?: run {
        val count = scanResult?.whatsAppCount ?: 0
        val business = guest?.businessCount() ?: 0
        SyncState.Complete(count, business, count - business)
    }
    val accuracyState = whatsAppViewModel?.accuracyState?.collectAsState()?.value ?: AccuracyState.Idle

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, whatsAppViewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                whatsAppViewModel?.checkConnectionStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // 2026 Best Practice: Track retry state for immediate UI feedback
    var isRetryingSync by remember { mutableStateOf(false) }

    // Clear retry state when sync state changes; WhatsAppLinkViewModel already recalculates counts on sync completion
    LaunchedEffect(syncState) {
        isRetryingSync = false
        if (guest != null && syncState is SyncState.Complete) {
            viewModel.recalculateWhatsAppCounts()
        }
    }

    var showAccountDialog by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = SpaceBlack,
        topBar = {
            TopAppBar(
                title = {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            "Scan Results",
                            modifier = Modifier.align(Alignment.CenterStart),
                            color = Color.White,
                            fontWeight = FontWeight.Bold
                        )
                        IconButton(
                            onClick = onNavigateToHistory,
                            modifier = Modifier.align(Alignment.CenterEnd).size(32.dp)
                        ) {
                            Icon(
                                Icons.Filled.Restore, 
                                contentDescription = "History",
                                tint = PrimaryNeon,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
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
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent
                )
            )
        }
    ) { paddingValues ->
        val currentResult = scanResult
        if (currentResult == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues),
                contentAlignment = Alignment.Center
            ) {
                Text("No scan results available", color = TextMedium)
            }
        } else {
            val scanResult = currentResult // Local shadow for smart cast
            val listState = rememberLazyListState()

            val pullToRefreshState = rememberPullToRefreshState()
            val accountsCount by viewModel.accountsCount.collectAsState(initial = 0)
            val accountGroups by viewModel.accountGroups.collectAsState()

            if (showAccountDialog) {
                AccountSelectionDialog(
                    groups = accountGroups,
                    onDismiss = { showAccountDialog = false },
                    onAccountClick = { group ->
                        showAccountDialog = false
                        // Handle account filtering or detail view
                    }
                )
            }

            // 2026 Best Practice: PullToRefreshBox for pull-down rescan
            PullToRefreshBox(
                isRefreshing = isRefreshing,
                onRefresh = { viewModel.rescan() },
                state = pullToRefreshState,
                modifier = Modifier.fillMaxSize().padding(paddingValues),
                indicator = {
                    // 2026 Fix: Hide the default indicator when refreshing, as our custom overlay takes over.
                    // Keep it visible while pulling to provide visual feedback for the gesture.
                    if (!isRefreshing) {
                        PullToRefreshDefaults.Indicator(
                            state = pullToRefreshState,
                            isRefreshing = isRefreshing,
                            modifier = Modifier.align(Alignment.TopCenter),
                            color = PrimaryNeon,
                            containerColor = SpaceBlack.copy(alpha = 0.8f)
                        )
                    }
                }
            ) {
                // 2026 Optimization: remember prevents recreating list on every recomposition
                val sortedIssues = remember(scanResult) {
                    val effectiveDuplicateCount = maxOf(scanResult.duplicateCount, scanResult.crossAccountDuplicateCount)
                    listOfNotNull(
                        if (scanResult.junkCount > 0) ResultItem(
                            "Junk Contacts", scanResult.junkCount, Icons.Default.Error, ErrorNeon, "Contacts with missing or invalid data", ContactType.JUNK
                        ) else null,
                        if (scanResult.noNameCount > 0) ResultItem(
                            "Missing Names", scanResult.noNameCount, Icons.Default.Person, ErrorNeon, "Contacts without a display name", ContactType.JUNK_NO_NAME
                        ) else null,
                        if (scanResult.noNumberCount > 0) ResultItem(
                            "Missing Numbers", scanResult.noNumberCount, Icons.Default.Phone, ErrorNeon, "Contacts without any phone numbers", ContactType.JUNK_NO_NUMBER
                        ) else null,
                        if (effectiveDuplicateCount > 0) ResultItem(
                            "Duplicates", effectiveDuplicateCount, Icons.Default.Person, WarningNeon, "Contacts that appear multiple times", ContactType.DUPLICATE
                        ) else null,
                        if (scanResult.invalidCharCount > 0) ResultItem(
                            "Invalid Characters", scanResult.invalidCharCount, Icons.Default.Warning, ErrorNeon, "Contacts with unusual characters", ContactType.JUNK_INVALID_CHAR
                        ) else null,
                        if (scanResult.repetitiveNumberCount > 0) ResultItem(
                            "Repetitive Numbers", scanResult.repetitiveNumberCount, Icons.Default.Refresh, ErrorNeon, "Numbers with repeating sequences", ContactType.JUNK_REPETITIVE
                        ) else null,
                        if (scanResult.symbolNameCount > 0) ResultItem(
                            "Symbol-only Names", scanResult.symbolNameCount, Icons.Default.Edit, ErrorNeon, "Names consisting only of symbols", ContactType.JUNK_SYMBOL
                        ) else null,
                        if (scanResult.numericalNameCount > 0) ResultItem(
                            "Numerical Names", scanResult.numericalNameCount, Icons.AutoMirrored.Filled.List, ErrorNeon, "Names consisting only of digits", ContactType.JUNK_NUMERICAL_NAME
                        ) else null,
                        if (scanResult.emojiNameCount > 0) ResultItem(
                            "Emoji-only Names", scanResult.emojiNameCount, Icons.Default.Face, ErrorNeon, "Names consisting only of emojis", ContactType.JUNK_EMOJI_NAME
                        ) else null,
                        if (scanResult.fancyFontCount > 0) ResultItem(
                            "Fancy Fonts", scanResult.fancyFontCount, Icons.Default.FontDownload, ErrorNeon, "Stylized or mathematical scripts", ContactType.JUNK_FANCY_FONT
                        ) else null,
                        if (scanResult.longNumberCount > 0) ResultItem(
                            "Long Numbers", scanResult.longNumberCount, Icons.Default.Info, WarningNeon, "Numbers that are unusually long", ContactType.JUNK_LONG_NUMBER
                        ) else null,
                        if (scanResult.shortNumberCount > 0) ResultItem(
                            "Short Numbers", scanResult.shortNumberCount, Icons.Default.Info, WarningNeon, "Numbers that are unusually short", ContactType.JUNK_SHORT_NUMBER
                        ) else null
                    ).sortedBy { it.title }
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                    item {
                        Spacer(modifier = Modifier.height(8.dp))
                        SummaryCard(
                            result = scanResult,
                            accountsCount = accountsCount,
                            totalScanned = scanResult.rawCount,
                            totalIssues = allIssuesCount,
                            onAccountsClick = { 
                                viewModel.loadAccountGroups()
                                showAccountDialog = true 
                            }
                        )
                            
                            // Trial Actions Pill (hidden for Pro users)
                            if (guest == null && !isPremium && freeActions > 0) {
                                Box(modifier = Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
                                    Surface(
                                        shape = CircleShape,
                                        color = PrimaryNeon.copy(alpha = 0.2f),
                                        border = androidx.compose.foundation.BorderStroke(1.dp, PrimaryNeon.copy(alpha = 0.5f))
                                    ) {
                                        Text(
                                            "$freeActions Free Actions Remaining",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = PrimaryNeon,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }

                        // High Priority Section
                        if (scanResult.formatIssueCount > 0 || scanResult.sensitiveCount > 0) {
                            item {
                                Text(
                                    "HIGH PRIORITY",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = SecondaryNeon,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(top = 16.dp, bottom = 8.dp)
                                )
                            }
                            
                            if (scanResult.formatIssueCount > 0) {
                                item {
                                    IssueCard(
                                        title = "Format Issues",
                                        count = scanResult.formatIssueCount,
                                        icon = Icons.Default.Dialpad,
                                        color = SecondaryNeon,
                                        description = "Fixing Format issues helps identify WhatsApp numbers and reduces error matches",
                                        onClick = { onNavigateToDetail(ContactType.FORMAT_ISSUE) }
                                    )
                                }
                            }

                            if (scanResult.sensitiveCount > 0) {
                                 item {
                                    IssueCard(
                                        title = "Sensitive Data",
                                        count = scanResult.sensitiveCount,
                                        icon = Icons.Default.Lock,
                                        color = WarningNeon,
                                        description = "Safety Check: Potential sensitive IDs detected",
                                        onClick = { onNavigateToDetail(ContactType.SENSITIVE) }
                                    )
                                }
                            }
                        }



                        item {
                            Text(
                                "ISSUES FOUND",
                                style = MaterialTheme.typography.labelLarge,
                                color = TextMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(top = 16.dp, bottom = 8.dp)
                            )
                        }


                        // 2026 Optimization: stable keys enable efficient item tracking
                        items(
                            items = sortedIssues,
                            key = { it.type }
                        ) { issue ->
                            IssueCard(
                                title = issue.title,
                                count = issue.count,
                                icon = issue.icon,
                                color = issue.color,
                                description = issue.description,
                                onClick = { onNavigateToDetail(issue.type) }
                            )
                        }

                        val showSocialConnectionsSection = guest != null ||
                            isAndroid ||
                            WhatsAppDetectorConfig.isConfigured ||
                            scanResult.whatsAppCount > 0 ||
                            scanResult.telegramCount > 0

                        if (showSocialConnectionsSection) {
                            item {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 16.dp, bottom = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Text(
                                        if (guest == null) "SOCIAL CONNECTIONS" else "SOCIAL CONNECTIONS • SIMULATED",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = TextMedium,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.weight(1f)
                                    )

                                    if (!isAndroid && guest == null && whatsAppState == WhatsAppLinkState.Connected) {
                                        WhatsAppDisconnectButton(
                                            onClick = { whatsAppViewModel?.disconnect() }
                                        )
                                    }
                                }
                            }

                            // Platform-specific WhatsApp display
                            if (isAndroid) {
                                // 1. Instant local Social Connection stats on Android
                                if (scanResult.whatsAppCount > 0) {
                                    item {
                                        StatCard(
                                            title = "WhatsApp",
                                            count = scanResult.whatsAppCount,
                                            icon = Icons.Default.Email,
                                            color = PrimaryNeon,
                                            onClick = { onNavigateToDetail(ContactType.WHATSAPP) }
                                        )
                                    }
                                }

                                if (scanResult.nonWhatsAppCount > 0) {
                                    item {
                                        StatCard(
                                            title = "Non-WhatsApp Contacts",
                                            count = scanResult.nonWhatsAppCount,
                                            icon = Icons.Default.PhoneDisabled,
                                            color = TextMedium,
                                            onClick = { onNavigateToDetail(ContactType.NON_WHATSAPP) }
                                        )
                                    }
                                }

                                if (scanResult.telegramCount > 0) {
                                    item {
                                        StatCard(
                                            title = "Telegram",
                                            count = scanResult.telegramCount,
                                            icon = Icons.AutoMirrored.Filled.Send,
                                            color = SecondaryNeon,
                                            onClick = { onNavigateToDetail(ContactType.TELEGRAM) }
                                        )
                                    }
                                }

                                // 2. Dedicated Cloud-Unlocked WhatsApp Suite Section
                                if (guest != null) {
                                    item {
                                        Text(
                                            "WHATSAPP CLOUD SUITE • SIMULATED",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = SecondaryNeon,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(top = 16.dp, bottom = 4.dp)
                                        )
                                    }
                                    item {
                                        var checkedResult by remember(guest) { mutableStateOf<ScanResult?>(null) }
                                        var check by remember(guest) { mutableStateOf<AccuracyState>(AccuracyState.Idle) }
                                        WhatsAppAccuracyCard(
                                            state = if (checkedResult == scanResult) check else AccuracyState.Idle,
                                            onImproveClick = {
                                                val result = guest.checkSampleNumbers()
                                                checkedResult = guest.results.scanResult
                                                check = AccuracyState.Complete(result.checked, result.matches, result.updatedCount)
                                            },
                                            enabled = true,
                                            idleMessage = "Check fictional numbers only. No account or network needed.",
                                            actionLabel = "Simulate check"
                                        )
                                    }
                                    item {
                                        WhatsAppContactsCard(
                                            onViewContacts = onNavigateToWhatsAppContacts
                                        )
                                    }
                                } else if (WhatsAppDetectorConfig.isConfigured) {
                                    val cloudConnected = whatsAppState == WhatsAppLinkState.Connected

                                    item {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(top = 18.dp, bottom = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Text(
                                                "WHATSAPP CLOUD SUITE",
                                                style = MaterialTheme.typography.labelLarge,
                                                color = SecondaryNeon,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = SecondaryNeon.copy(alpha = 0.16f),
                                                border = androidx.compose.foundation.BorderStroke(1.dp, SecondaryNeon.copy(alpha = 0.45f))
                                            ) {
                                                Text(
                                                    "BETA",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = SecondaryNeon,
                                                    fontWeight = FontWeight.ExtraBold,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                            }
                                            Spacer(modifier = Modifier.weight(1f))

                                            if (cloudConnected) {
                                                WhatsAppDisconnectButton(
                                                    onClick = { whatsAppViewModel?.disconnect() }
                                                )
                                            }
                                        }
                                    }

                                    if (!cloudConnected) {
                                        item {
                                            WhatsAppCloudSuiteLockedCard(
                                                onLinkClick = onNavigateToWhatsAppLink
                                            )
                                        }
                                    } else {
                                        // Visible Sync Progress / Error card while syncing WhatsApp Cloud cache
                                        when (val currentSyncState = syncState) {
                                            is SyncState.Syncing -> {
                                                item {
                                                    WhatsAppSyncProgressCard(
                                                        synced = currentSyncState.synced,
                                                        total = currentSyncState.total,
                                                        percent = currentSyncState.percent
                                                    )
                                                }
                                            }
                                            is SyncState.Error -> {
                                                item {
                                                    WhatsAppSyncErrorCard(
                                                        message = currentSyncState.message,
                                                        isRetrying = isRetryingSync,
                                                        onRetry = {
                                                            isRetryingSync = true
                                                            whatsAppViewModel?.startWhatsAppSync()
                                                        }
                                                    )
                                                }
                                            }
                                            else -> Unit
                                        }

                                        val isCloudSyncing = syncState is SyncState.Syncing
                                        item {
                                            WhatsAppAccuracyCard(
                                                state = accuracyState,
                                                onImproveClick = {
                                                    whatsAppViewModel?.improveAccuracy(
                                                        com.ogabassey.contactscleaner.ui.whatsapp.AccuracyCheckMode.FAST_DELTA
                                                    )
                                                },
                                                onFullAuditClick = {
                                                    whatsAppViewModel?.improveAccuracy(
                                                        com.ogabassey.contactscleaner.ui.whatsapp.AccuracyCheckMode.FULL_AUDIT
                                                    )
                                                },
                                                enabled = !isCloudSyncing,
                                                idleMessage = if (isCloudSyncing) {
                                                    "Finishing WhatsApp cloud sync before accuracy check"
                                                } else {
                                                    "Fast-checks Non-WhatsApp, unformatted & multi-number contacts (~5× faster)"
                                                },
                                                actionLabel = null
                                            )
                                        }

                                        item {
                                            WhatsAppContactsCard(
                                                onViewContacts = onNavigateToWhatsAppContacts
                                            )
                                        }
                                    }
                                }
                            } else {
                                // iOS: Show native Telegram count whenever detected (both live and Demo mode)
                                if (scanResult.telegramCount > 0) {
                                    item {
                                        StatCard(
                                            title = "Telegram",
                                            count = scanResult.telegramCount,
                                            icon = Icons.AutoMirrored.Filled.Send,
                                            color = SecondaryNeon,
                                            onClick = { onNavigateToDetail(ContactType.TELEGRAM) }
                                        )
                                    }
                                }

                                // Show link CTA or counts based on WhatsApp connection status / Demo mode
                                if (guest != null || WhatsAppDetectorConfig.isConfigured) {
                                    when (whatsAppState) {
                                        is WhatsAppLinkState.Connected -> {
                                            item {
                                                WhatsAppContactsCard(
                                                    onViewContacts = onNavigateToWhatsAppContacts
                                                )
                                            }

                                            if (guest != null) {
                                                item {
                                                    var checkedResult by remember(guest) { mutableStateOf<ScanResult?>(null) }
                                                    var check by remember(guest) { mutableStateOf<AccuracyState>(AccuracyState.Idle) }
                                                    WhatsAppAccuracyCard(
                                                        state = if (checkedResult == scanResult) check else AccuracyState.Idle,
                                                        onImproveClick = {
                                                            val result = guest.checkSampleNumbers()
                                                            checkedResult = guest.results.scanResult
                                                            check = AccuracyState.Complete(result.checked, result.matches, result.updatedCount)
                                                        },
                                                        enabled = true,
                                                        idleMessage = "Check fictional numbers only. No account or network needed.",
                                                        actionLabel = "Simulate check"
                                                    )
                                                }
                                            } else {
                                                val isIosCloudSyncing = syncState is SyncState.Syncing
                                                item {
                                                    WhatsAppAccuracyCard(
                                                        state = accuracyState,
                                                        onImproveClick = {
                                                            whatsAppViewModel?.improveAccuracy(
                                                                com.ogabassey.contactscleaner.ui.whatsapp.AccuracyCheckMode.FAST_DELTA
                                                            )
                                                        },
                                                        onFullAuditClick = {
                                                            whatsAppViewModel?.improveAccuracy(
                                                                com.ogabassey.contactscleaner.ui.whatsapp.AccuracyCheckMode.FULL_AUDIT
                                                            )
                                                        },
                                                        enabled = !isIosCloudSyncing,
                                                        idleMessage = if (isIosCloudSyncing) {
                                                            "Finishing WhatsApp cloud sync before accuracy check"
                                                        } else {
                                                            "Verify remaining non-WhatsApp & unformatted contacts against WhatsApp Cloud"
                                                        },
                                                        actionLabel = null
                                                    )
                                                }
                                            }

                                            // Show sync progress or WhatsApp breakdown based on sync state
                                            when (val currentSyncState = syncState) {
                                                is SyncState.Syncing -> {
                                                    item {
                                                        WhatsAppSyncProgressCard(
                                                            synced = currentSyncState.synced,
                                                            total = currentSyncState.total,
                                                            percent = currentSyncState.percent
                                                        )
                                                    }
                                                }
                                                is SyncState.Complete -> {
                                                    item {
                                                        StatCard(
                                                            title = "Personal WhatsApp",
                                                            count = currentSyncState.personalCount,
                                                            icon = Icons.Default.Person,
                                                            color = PrimaryNeon,
                                                            onClick = { onNavigateToDetail(ContactType.WHATSAPP) }
                                                        )
                                                    }
                                                    item {
                                                        StatCard(
                                                            title = "Business WhatsApp",
                                                            count = currentSyncState.businessCount,
                                                            icon = Icons.Default.Business,
                                                            color = SecondaryNeon,
                                                            onClick = { onNavigateToWhatsAppContacts() }
                                                        )
                                                    }
                                                    if (scanResult.nonWhatsAppCount > 0) {
                                                        item {
                                                            StatCard(
                                                                title = "Non-WhatsApp Contacts",
                                                                count = scanResult.nonWhatsAppCount,
                                                                icon = Icons.Default.PhoneDisabled,
                                                                color = TextMedium,
                                                                onClick = { onNavigateToDetail(ContactType.NON_WHATSAPP) }
                                                            )
                                                        }
                                                    }
                                                }
                                                is SyncState.Error -> {
                                                    item {
                                                        WhatsAppSyncErrorCard(
                                                            message = currentSyncState.message,
                                                            isRetrying = isRetryingSync,
                                                            onRetry = {
                                                                isRetryingSync = true
                                                                whatsAppViewModel?.startWhatsAppSync()
                                                            }
                                                        )
                                                    }
                                                }
                                                is SyncState.Idle -> {
                                                    if (scanResult.whatsAppCount > 0) {
                                                        item {
                                                            StatCard(
                                                                title = "WhatsApp",
                                                                count = scanResult.whatsAppCount,
                                                                icon = Icons.Default.Email,
                                                                color = PrimaryNeon,
                                                                onClick = { onNavigateToDetail(ContactType.WHATSAPP) }
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        else -> {
                                            item {
                                                WhatsAppLinkCard(
                                                    onLinkClick = onNavigateToWhatsAppLink
                                                )
                                            }
                                        }
                                    }
                                } else if (scanResult.whatsAppCount > 0) {
                                    item {
                                        StatCard(
                                            title = "WhatsApp",
                                            count = scanResult.whatsAppCount,
                                            icon = Icons.Default.Email,
                                            color = PrimaryNeon,
                                            onClick = { onNavigateToDetail(ContactType.WHATSAPP) }
                                        )
                                    }
                                }
                            }
                        }

                        item {
                            OutlinedButton(
                                onClick = onNavigateToFeaturesDirectory,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                                border = androidx.compose.foundation.BorderStroke(1.dp, SecondaryNeon.copy(alpha = 0.35f))
                            ) {
                                Icon(
                                    Icons.Default.AutoAwesome,
                                    contentDescription = null,
                                    tint = SecondaryNeon,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    "Explore Full Features Directory",
                                    color = SecondaryNeon,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }

                        item {
                            Spacer(modifier = Modifier.height(32.dp))
                        }
                    }

                    // Simple Visual Scroll Indicator
                    VerticalScrollBar(
                        listState = listState,
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 4.dp, top = 24.dp, bottom = 24.dp)
                    )

                    // 2026 Best Practice: Show scan progress during pull-to-refresh
                    if (isRefreshing) {
                        RefreshProgressOverlay(
                            progress = refreshProgress.progress,
                            message = refreshProgress.message,
                            modifier = Modifier.align(Alignment.TopCenter)
                        )
                    }
                }
            } // End PullToRefreshBox

        }

        // Show processing overlay
        when (val state = uiState) {
            is ResultsUiState.Processing -> {
                ProcessingOverlay(progress = state.progress, message = state.message)
            }
            is ResultsUiState.Success -> {
                LaunchedEffect(state) {
                    kotlinx.coroutines.delay(2000)
                    viewModel.resetState()
                }
            }
            is ResultsUiState.ShowPaywall -> {
                LaunchedEffect(Unit) {
                    onNavigateToPaywall()
                    viewModel.resetState()
                }
            }
            else -> {}
        }
    }
}

@Composable
private fun SummaryCard(
    result: ScanResult,
    accountsCount: Int,
    totalScanned: Int,
    totalIssues: Int,
    onAccountsClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .glassy(radius = 20.dp)
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.Start
        ) {
            // Upper Section: Large Main Metric
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .padding(start = 8.dp) // Subtle lead-in padding
                    .padding(bottom = 16.dp)
                    .semantics(mergeDescendants = true) {
                        contentDescription = "${totalScanned.formatWithCommas()} contacts found"
                    }
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(SecondaryNeon.copy(alpha = 0.2f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Contacts,
                        contentDescription = null,
                        tint = SecondaryNeon,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Spacer(modifier = Modifier.width(16.dp))
                Column {
                    Text(
                        text = totalScanned.formatWithCommas(),
                        style = MaterialTheme.typography.displaySmall,
                        color = Color.White,
                        fontWeight = FontWeight.Black
                    )
                    Text(
                        "contacts found",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White.copy(alpha = 0.6f)
                    )
                }
            }

            // Divider
            HorizontalDivider(
                modifier = Modifier.padding(vertical = 8.dp),
                color = Color.White.copy(alpha = 0.1f)
            )

            // Lower Section: Secondary Metrics
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                // Accounts
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .semantics(mergeDescendants = true) {
                            contentDescription = "${accountsCount.formatWithCommas()} Accounts"
                        }
                        .clickable(
                            role = Role.Button,
                            onClickLabel = "manage accounts"
                        ) { onAccountsClick() }
                        .padding(vertical = 4.dp)
                ) {
                    Text(
                        text = accountsCount.formatWithCommas(),
                        style = MaterialTheme.typography.titleLarge,
                        color = PrimaryNeon,
                        fontWeight = FontWeight.Bold
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            "Accounts",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White.copy(alpha = 0.6f)
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.4f),
                            modifier = Modifier.size(12.dp)
                        )
                    }
                }

                // Vertical Divider
                Box(
                    modifier = Modifier
                        .height(32.dp)
                        .width(1.dp)
                        .background(Color.White.copy(alpha = 0.1f))
                        .align(Alignment.CenterVertically)
                )

                // Total Issues
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = 4.dp)
                        .semantics(mergeDescendants = true) {
                            contentDescription = "${totalIssues.formatWithCommas()} Total Issues"
                        }
                ) {
                    Text(
                        text = totalIssues.formatWithCommas(),
                        style = MaterialTheme.typography.titleLarge,
                        color = ErrorNeon,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "Total Issues",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.6f)
                    )
                }
            }
        }
    }
}

@Composable
private fun IssueCard(
    title: String,
    count: Int,
    icon: ImageVector,
    color: Color,
    description: String,
    onClick: () -> Unit
) {
    val countTitle = pluralStringResource(
        Res.plurals.results_card_count_title,
        count,
        count.formatWithCommas(),
        title
    )
    val announcement = stringResource(Res.string.results_card_announcement, countTitle, description)

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = color.copy(alpha = 0.1f),
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = announcement
            }
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(color.copy(alpha = 0.2f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(20.dp))
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White, fontWeight = FontWeight.Bold)
                Text(description, style = MaterialTheme.typography.bodySmall, color = TextMedium)
            }
            Text(
                count.formatWithCommas(),
                style = MaterialTheme.typography.headlineSmall,
                color = color,
                fontWeight = FontWeight.Black
            )
            Spacer(modifier = Modifier.width(8.dp))
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = color.copy(alpha = 0.5f))
        }
    }
}

@Composable
private fun StatCard(
    title: String,
    count: Int,
    icon: ImageVector,
    color: Color,
    onClick: () -> Unit
) {
    val announcement = pluralStringResource(
        Res.plurals.results_card_count_title,
        count,
        count.formatWithCommas(),
        title
    )

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = Color.White.copy(alpha = 0.05f),
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = announcement
            }
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(24.dp))
            Spacer(modifier = Modifier.width(12.dp))
            Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White, modifier = Modifier.weight(1f))
            Text(count.formatWithCommas(), style = MaterialTheme.typography.titleLarge, color = color, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.width(8.dp))
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = TextLow)
        }
    }
}

@Composable
fun AccountSelectionDialog(
    groups: List<com.ogabassey.contactscleaner.domain.model.AccountGroupSummary>,
    onDismiss: () -> Unit,
    onAccountClick: (com.ogabassey.contactscleaner.domain.model.AccountGroupSummary) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("CLOSE", color = PrimaryNeon)
            }
        },
        containerColor = DeepSpace,
        title = {
            Text("Contact Accounts", color = Color.White, fontWeight = FontWeight.Bold)
        },
        text = {
            Box(modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                val dialogListState = rememberLazyListState()
                LazyColumn(
                    state = dialogListState,
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (groups.isEmpty()) {
                        item {
                            Box(modifier = Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(color = PrimaryNeon)
                            }
                        }
                    } else {
                        items(groups) { group ->
                            AccountDialogItem(group = group, onClick = { onAccountClick(group) })
                        }
                    }
                }
                
                // Add visible scrollbar to dialog too
                if (groups.size > 5) {
                    VerticalScrollBar(
                        listState = dialogListState,
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(vertical = 8.dp)
                    )
                }
            }
        }
    )
}

@Composable
fun AccountDialogItem(
    group: com.ogabassey.contactscleaner.domain.model.AccountGroupSummary,
    onClick: () -> Unit
) {
    val accountNameText = group.accountName ?: "Unknown account"
    val accountTypeText = group.accountType ?: "Local Account"
    val announcement = pluralStringResource(
        Res.plurals.account_dialog_item_announcement,
        group.count,
        accountNameText,
        accountTypeText,
        group.count.formatWithCommas()
    )

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = Color.White.copy(alpha = 0.05f),
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = announcement
            }
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 2026 UX: Enhanced icon logic with brand-specific colors and shapes
            val (icon, iconColor) = when {
                group.accountName?.contains("google", ignoreCase = true) == true ->
                    Icons.Default.Cloud to SecondaryNeon // Google -> Cloud (Blue/Cyan)
                group.accountName?.contains("icloud", ignoreCase = true) == true ->
                    Icons.Default.Cloud to Color.White // iCloud -> Cloud (White)
                group.accountName?.contains("whatsapp", ignoreCase = true) == true ->
                    Icons.Default.Email to PrimaryNeon // WhatsApp -> Chat (Green) - using Email as fallback if Chat missing
                group.accountName?.contains("telegram", ignoreCase = true) == true ->
                    Icons.AutoMirrored.Filled.Send to SecondaryNeon // Telegram -> Send (Blue)
                else -> Icons.Default.Person to TextMedium // Default -> Person (Gray)
            }

            // Visual Polish: Icon container similar to IssueCard for consistency
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(iconColor.copy(alpha = 0.2f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, null, tint = iconColor, modifier = Modifier.size(20.dp))
            }
            
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    group.accountName ?: "Unknown",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.bodyLarge
                )
                Text(
                    group.accountType ?: "Local Account",
                    color = TextMedium,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Text(
                group.count.formatWithCommas(),
                color = PrimaryNeon,
                fontWeight = FontWeight.Black,
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = TextLow
            )
        }
    }
}

@Composable
private fun ProcessingOverlay(progress: Float, message: String?) {
    val animatedProgress by animateFloatAsState(
        targetValue = progress,
        label = "progressAnimation",
        animationSpec = tween(durationMillis = 300, easing = LinearEasing)
    )
    // Continuous rotation for flowing effect
    val infiniteTransition = rememberInfiniteTransition(label = "processFlow")
    val rotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(1500, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "flowRotation"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(SpaceBlack.copy(alpha = 0.9f)),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(
                progress = { animatedProgress },
                color = PrimaryNeon,
                modifier = Modifier
                    .size(64.dp)
                    .graphicsLayer { rotationZ = rotation },
                strokeWidth = 6.dp
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                "${(animatedProgress * 100).toInt()}%",
                style = MaterialTheme.typography.headlineMedium,
                color = PrimaryNeon,
                fontWeight = FontWeight.Bold
            )
            message?.let {
                Spacer(modifier = Modifier.height(8.dp))
                Text(it, style = MaterialTheme.typography.bodyMedium, color = TextMedium)
            }
        }
    }
}

/**
 * Compact progress overlay for pull-to-refresh rescan.
 * Shows progress percentage and status message at top of screen.
 */
@Composable
private fun RefreshProgressOverlay(
    progress: Float,
    message: String?,
    modifier: Modifier = Modifier
) {
    val animatedProgress by animateFloatAsState(
        targetValue = progress,
        label = "refreshProgress",
        animationSpec = tween(durationMillis = 200)
    )

    Surface(
        modifier = modifier
            .padding(top = 60.dp, start = 16.dp, end = 16.dp)
            .fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = SpaceBlack.copy(alpha = 0.95f),
        shadowElevation = 8.dp
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CircularProgressIndicator(
                    progress = { animatedProgress },
                    color = PrimaryNeon,
                    modifier = Modifier.size(32.dp),
                    strokeWidth = 3.dp
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Scanning contacts...",
                        style = MaterialTheme.typography.titleSmall,
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold
                    )
                    message?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextMedium
                        )
                    }
                }
                Text(
                    "${(animatedProgress * 100).toInt()}%",
                    style = MaterialTheme.typography.titleMedium,
                    color = PrimaryNeon,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { animatedProgress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp)),
                color = PrimaryNeon,
                trackColor = Color.White.copy(alpha = 0.1f)
            )
        }
    }
}

// Local VerticalScrollBar removed, now using shared component from ui.components

private data class ResultItem(
    val title: String,
    val count: Int,
    val icon: ImageVector,
    val color: Color,
    val description: String,
    val type: ContactType
)

/**
 * Card showing WhatsApp sync progress.
 */
@Composable
private fun WhatsAppSyncProgressCard(
    synced: Int,
    total: Int,
    percent: Int
) {
    val isIndeterminate = total <= 0
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = PrimaryNeon.copy(alpha = 0.1f),
        border = androidx.compose.foundation.BorderStroke(1.dp, PrimaryNeon.copy(alpha = 0.25f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (isIndeterminate) {
                    CircularProgressIndicator(
                        color = PrimaryNeon,
                        modifier = Modifier.size(36.dp),
                        strokeWidth = 3.5.dp
                    )
                } else {
                    CircularProgressIndicator(
                        progress = { (percent / 100f).coerceIn(0f, 1f) },
                        color = PrimaryNeon,
                        modifier = Modifier.size(40.dp),
                        strokeWidth = 4.dp
                    )
                }
                Spacer(modifier = Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Syncing WhatsApp Cloud...",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        if (isIndeterminate) {
                            "Connecting & preparing contact sync..."
                        } else {
                            "${synced.formatWithCommas()} / ${total.formatWithCommas()} contacts cached"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMedium
                    )
                }
                if (!isIndeterminate) {
                    Text(
                        "$percent%",
                        style = MaterialTheme.typography.titleLarge,
                        color = PrimaryNeon,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            if (isIndeterminate) {
                LinearProgressIndicator(
                    color = PrimaryNeon,
                    trackColor = PrimaryNeon.copy(alpha = 0.2f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                )
            } else {
                LinearProgressIndicator(
                    progress = { (percent / 100f).coerceIn(0f, 1f) },
                    color = PrimaryNeon,
                    trackColor = PrimaryNeon.copy(alpha = 0.2f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                )
            }
        }
    }
}

/**
 * Card showing WhatsApp sync error with retry option.
 * 2026 Best Practice: Shows loading state during retry for immediate feedback.
 */
@Composable
private fun WhatsAppSyncErrorCard(
    message: String,
    isRetrying: Boolean = false,
    onRetry: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = ErrorNeon.copy(alpha = 0.1f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.Warning,
                contentDescription = null,
                tint = ErrorNeon,
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "Sync Failed",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    message,
                    style = MaterialTheme.typography.bodySmall,
                    color = TextMedium
                )
            }
            // 2026 Best Practice: Show spinner during retry for immediate feedback
            if (isRetrying) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    color = PrimaryNeon,
                    strokeWidth = 2.dp
                )
            } else {
                TextButton(onClick = onRetry, enabled = !isRetrying) {
                    Text("RETRY", color = PrimaryNeon, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
