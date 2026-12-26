package com.ogabassey.contactscleaner.ui.features

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.automirrored.filled.MergeType
import androidx.compose.material.icons.automirrored.filled.PhoneMissed
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.ogabassey.contactscleaner.ui.theme.*

enum class FeatureDirectoryCategory(val label: String) {
    ALL("All Features"),
    WHATSAPP_CLOUD("WhatsApp Cloud Suite"),
    CORE_CLEANUP("Core Cleanup"),
    PRIVACY_SAFETY("Safety & Undo")
}

enum class FeatureQuickDestination {
    RESULTS,
    WHATSAPP_SUITE,
    WHATSAPP_LINK,
    SAFE_LIST,
    HISTORY_TRASH
}

@Immutable
data class AppFeatureDirectoryItem(
    val id: String,
    val title: String,
    val summary: String,
    val badge: String,
    val category: FeatureDirectoryCategory,
    val icon: ImageVector,
    val accentColor: Color,
    val actionLabel: String? = null,
    val destination: FeatureQuickDestination? = null
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeaturesDirectoryScreen(
    isWhatsAppConnected: Boolean = false,
    onNavigateBack: () -> Unit,
    onNavigateToResults: () -> Unit,
    onNavigateToWhatsAppContacts: () -> Unit,
    onNavigateToWhatsAppLink: () -> Unit,
    onNavigateToSafeList: () -> Unit,
    onNavigateToHistory: () -> Unit
) {
    var selectedCategory by remember { mutableStateOf(FeatureDirectoryCategory.ALL) }

    val allFeatures = remember(isWhatsAppConnected) {
        val waDest = if (isWhatsAppConnected) FeatureQuickDestination.WHATSAPP_SUITE else FeatureQuickDestination.WHATSAPP_LINK
        val waAction = if (isWhatsAppConnected) "Open Cloud Suite" else "Connect WhatsApp Cloud"
        listOf(
            // WhatsApp Cloud Suite
            AppFeatureDirectoryItem(
                id = "wa_save_names",
                title = "Save Unsaved Chats & +234... Numbers",
                summary = "Recover real WhatsApp profile and verified business names for unsaved chats and phone-number-only contacts, with .vcf / .csv preview.",
                badge = "Cloud Suite",
                category = FeatureDirectoryCategory.WHATSAPP_CLOUD,
                icon = Icons.Default.PersonAdd,
                accentColor = PrimaryNeon,
                actionLabel = waAction,
                destination = waDest
            ),
            AppFeatureDirectoryItem(
                id = "wa_upgrade_nicknames",
                title = "Replace Nicknames with Official WhatsApp Names",
                summary = "Side-by-side review to replace placeholders like 'Customer 2', 'IG Tailor', or 'Dispatch' with official WhatsApp names (1-tap Undo).",
                badge = "New • Cloud Suite",
                category = FeatureDirectoryCategory.WHATSAPP_CLOUD,
                icon = Icons.Default.AutoFixHigh,
                accentColor = PrimaryNeon,
                actionLabel = waAction,
                destination = waDest
            ),
            AppFeatureDirectoryItem(
                id = "wa_business_enrich",
                title = "WhatsApp Business Profile Enrichment",
                summary = "Populate missing Company, Category, Business Email, Website URLs, Street Address, and Business Description (Bio on Android) on existing contacts without overwriting user data.",
                badge = "New • Cloud Suite",
                category = FeatureDirectoryCategory.WHATSAPP_CLOUD,
                icon = Icons.Default.Storefront,
                accentColor = SecondaryNeon,
                actionLabel = waAction,
                destination = waDest
            ),
            AppFeatureDirectoryItem(
                id = "wa_smart_labels",
                title = "Smart Business Category Labels",
                summary = "Auto-create and assign searchable Google / Device Contact Groups such as 'WhatsApp • Shopping & Retail' or 'WhatsApp • Logistics'.",
                badge = "New • Cloud Suite",
                category = FeatureDirectoryCategory.WHATSAPP_CLOUD,
                icon = Icons.AutoMirrored.Filled.Label,
                accentColor = SecondaryNeon,
                actionLabel = waAction,
                destination = waDest
            ),
            AppFeatureDirectoryItem(
                id = "wa_dead_secondary_numbers",
                title = "Dead Secondary Number Cleanup",
                summary = "Cross-check multi-number contacts against active WhatsApp numbers to prune dead old lines while keeping active WhatsApp numbers intact.",
                badge = "New • Cloud Suite",
                category = FeatureDirectoryCategory.WHATSAPP_CLOUD,
                icon = Icons.AutoMirrored.Filled.PhoneMissed,
                accentColor = WarningNeon,
                actionLabel = waAction,
                destination = waDest
            ),
            AppFeatureDirectoryItem(
                id = "wa_improve_accuracy",
                title = "Improve WhatsApp Accuracy",
                summary = "Verify local and unformatted phone numbers directly against your linked WhatsApp session so active numbers are never misclassified.",
                badge = "Cloud Suite",
                category = FeatureDirectoryCategory.WHATSAPP_CLOUD,
                icon = Icons.Default.GpsFixed,
                accentColor = SecondaryNeon,
                actionLabel = "Open Scan Results",
                destination = FeatureQuickDestination.RESULTS
            ),
            AppFeatureDirectoryItem(
                id = "wa_non_whatsapp_cleanup",
                title = "Non-WhatsApp Contact Cleanup",
                summary = "Identify and bulk-stage inactive non-WhatsApp contacts in Trash while automatically protecting email-only contacts, shortcodes, and Safe List items.",
                badge = "Social Cleanup",
                category = FeatureDirectoryCategory.WHATSAPP_CLOUD,
                icon = Icons.Default.PhoneDisabled,
                accentColor = TextMedium,
                actionLabel = "Open Scan Results",
                destination = FeatureQuickDestination.RESULTS
            ),

            // Core Cleanup & Deduplication
            AppFeatureDirectoryItem(
                id = "core_junk_detection",
                title = "10-Category Junk Contact Detection",
                summary = "Instant on-device detection for missing names, missing numbers, invalid characters, long/short/repetitive numbers, symbol-only, numerical names, emoji-only, and fancy Unicode fonts.",
                badge = "On-Device",
                category = FeatureDirectoryCategory.CORE_CLEANUP,
                icon = Icons.Default.CleaningServices,
                accentColor = ErrorNeon,
                actionLabel = "View Scan Results",
                destination = FeatureQuickDestination.RESULTS
            ),
            AppFeatureDirectoryItem(
                id = "core_duplicates_cross_account",
                title = "Duplicate & Cross-Account Consolidation",
                summary = "Find exact number, email, name, and fuzzy similar-name duplicates across Google, iCloud, and Device storage, then link or consolidate in one tap.",
                badge = "On-Device",
                category = FeatureDirectoryCategory.CORE_CLEANUP,
                icon = Icons.AutoMirrored.Filled.MergeType,
                accentColor = PrimaryNeon,
                actionLabel = "View Scan Results",
                destination = FeatureQuickDestination.RESULTS
            ),
            AppFeatureDirectoryItem(
                id = "core_e164_format",
                title = "E.164 International Format Standardization",
                summary = "Detect local numbers missing '+' country prefixes and standardize them to clean international E.164 format for reliable Caller ID and WhatsApp sync.",
                badge = "On-Device",
                category = FeatureDirectoryCategory.CORE_CLEANUP,
                icon = Icons.Default.Dialpad,
                accentColor = SecondaryNeon,
                actionLabel = "View Scan Results",
                destination = FeatureQuickDestination.RESULTS
            ),

            // Safety & Privacy
            AppFeatureDirectoryItem(
                id = "safety_sensitive_shield",
                title = "Sensitive ID & Banking PII Shield",
                summary = "Automatically detects PINs, BVNs, NINs, SSNs, and account numbers saved inside contacts and shields them from automated bulk cleanup.",
                badge = "Privacy First",
                category = FeatureDirectoryCategory.PRIVACY_SAFETY,
                icon = Icons.Default.Shield,
                accentColor = WarningNeon,
                actionLabel = "Open Safe List",
                destination = FeatureQuickDestination.SAFE_LIST
            ),
            AppFeatureDirectoryItem(
                id = "safety_reversible_trash_undo",
                title = "Reversible Trash & 1-Tap Undo History",
                summary = "Every delete, duplicate link, WhatsApp name upgrade, and secondary number prune creates a local snapshot you can undo in one tap.",
                badge = "Reversible",
                category = FeatureDirectoryCategory.PRIVACY_SAFETY,
                icon = Icons.Default.Restore,
                accentColor = PrimaryNeon,
                actionLabel = "Open History & Trash",
                destination = FeatureQuickDestination.HISTORY_TRASH
            )
        )
    }

    val displayedFeatures = remember(allFeatures, selectedCategory) {
        if (selectedCategory == FeatureDirectoryCategory.ALL) {
            allFeatures
        } else {
            allFeatures.filter { it.category == selectedCategory }
        }
    }

    Scaffold(
        containerColor = SpaceBlack,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "Features Directory",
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
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "intro_header") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "Explore everything Contacts Cleaner can do — from 100% on-device cleanup and PII protection to cloud-unlocked WhatsApp contact intelligence.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextMedium
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FeatureDirectoryCategory.entries.forEach { category ->
                            val selected = selectedCategory == category
                            FilterChip(
                                selected = selected,
                                onClick = { selectedCategory = category },
                                label = {
                                    Text(
                                        category.label,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = PrimaryNeon,
                                    selectedLabelColor = SpaceBlack,
                                    containerColor = DeepSpace,
                                    labelColor = TextMedium
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = selected,
                                    borderColor = Color.White.copy(alpha = 0.12f),
                                    selectedBorderColor = PrimaryNeon
                                )
                            )
                        }
                    }
                }
            }

            items(
                items = displayedFeatures,
                key = { it.id },
                contentType = { "feature_directory_card" }
            ) { item ->
                FeatureDirectoryCard(
                    item = item,
                    onLaunch = { destination ->
                        when (destination) {
                            FeatureQuickDestination.RESULTS -> onNavigateToResults()
                            FeatureQuickDestination.WHATSAPP_SUITE -> onNavigateToWhatsAppContacts()
                            FeatureQuickDestination.WHATSAPP_LINK -> onNavigateToWhatsAppLink()
                            FeatureQuickDestination.SAFE_LIST -> onNavigateToSafeList()
                            FeatureQuickDestination.HISTORY_TRASH -> onNavigateToHistory()
                        }
                    }
                )
            }

            item(key = "bottom_spacer") {
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun FeatureDirectoryCard(
    item: AppFeatureDirectoryItem,
    onLaunch: (FeatureQuickDestination) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = DeepSpace,
        border = BorderStroke(1.dp, item.accentColor.copy(alpha = 0.25f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(item.accentColor.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = item.icon,
                        contentDescription = null,
                        tint = item.accentColor,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = item.accentColor.copy(alpha = 0.16f)
                    ) {
                        Text(
                            text = item.badge,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = item.accentColor,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = item.summary,
                style = MaterialTheme.typography.bodySmall,
                color = TextMedium
            )

            if (item.actionLabel != null && item.destination != null) {
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(
                        onClick = { onLaunch(item.destination) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = item.actionLabel,
                            color = item.accentColor,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = item.accentColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}
