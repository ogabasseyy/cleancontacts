package com.ogabassey.contactscleaner.ui.whatsapp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Business
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.ogabassey.contactscleaner.ui.theme.*
import com.ogabassey.contactscleaner.util.formatWithCommas

/**
 * Card displayed on Results screen for iOS users to link WhatsApp.
 * Shows a CTA to unlock WhatsApp detection feature.
 */
@Composable
fun WhatsAppLinkCard(
    onLinkClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onLinkClick,
        shape = RoundedCornerShape(16.dp),
        color = Color.White.copy(alpha = 0.05f),
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = "Optional WhatsApp detection. Link WhatsApp for cloud checks."
            }
    ) {
        Column(
            modifier = Modifier.padding(20.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically
            ) {
                // WhatsApp-style icon background
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(PrimaryNeon.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "\uD83D\uDCAC", // Speech bubble emoji as WhatsApp placeholder
                        style = MaterialTheme.typography.headlineSmall
                    )
                }

                Spacer(modifier = Modifier.width(16.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "WhatsApp detection (optional)",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "Link your WhatsApp to see which contacts use it",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMedium
                    )
                }

                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = PrimaryNeon,
                    modifier = Modifier.size(24.dp)
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Privacy badge
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(PrimaryNeon.copy(alpha = 0.1f))
                    .semantics(mergeDescendants = true) {}
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Icon(
                    Icons.Default.Lock,
                    contentDescription = null,
                    tint = PrimaryNeon,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    "Privacy First - No data stored",
                    style = MaterialTheme.typography.labelSmall,
                    color = PrimaryNeon
                )
            }
        }
    }
}

/**
 * Compact version of the card for use in settings or other contexts.
 */
@Composable
fun WhatsAppLinkCardCompact(
    isConnected: Boolean,
    onLinkClick: () -> Unit,
    onDisconnectClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = if (isConnected) onDisconnectClick else onLinkClick,
        shape = RoundedCornerShape(12.dp),
        color = Color.White.copy(alpha = 0.05f),
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                val status = if (isConnected) "Connected. Disconnect" else "Not linked. Link"
                contentDescription = "WhatsApp Detection. $status."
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
                    .background(
                        if (isConnected) PrimaryNeon.copy(alpha = 0.15f)
                        else TextMedium.copy(alpha = 0.1f)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "\uD83D\uDCAC",
                    style = MaterialTheme.typography.titleMedium
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "WhatsApp Detection",
                    style = MaterialTheme.typography.titleSmall,
                    color = Color.White,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    if (isConnected) "Connected" else "Not linked",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isConnected) PrimaryNeon else TextMedium
                )
            }

            Text(
                if (isConnected) "Disconnect" else "Link",
                style = MaterialTheme.typography.labelMedium,
                color = if (isConnected) ErrorNeon else PrimaryNeon,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
fun WhatsAppDisconnectButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    label: String = "Disconnect"
) {
    OutlinedButton(
        onClick = onClick,
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = ErrorNeon
        ),
        border = androidx.compose.foundation.BorderStroke(1.dp, ErrorNeon.copy(alpha = 0.45f)),
        shape = RoundedCornerShape(8.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        modifier = modifier.heightIn(min = 36.dp)
    ) {
        Icon(
            Icons.Default.Close,
            contentDescription = null,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}

/**
 * Card to view WhatsApp contacts, save unsaved chats, replace number-only names with WhatsApp names,
 * classify Business vs Personal accounts, and export .vcf / .csv backups.
 */
@Composable
fun WhatsAppContactsCard(
    onViewContacts: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onViewContacts,
        shape = RoundedCornerShape(16.dp),
        color = PrimaryNeon.copy(alpha = 0.1f),
        border = androidx.compose.foundation.BorderStroke(1.dp, PrimaryNeon.copy(alpha = 0.25f)),
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = "Save WhatsApp Names & Unsaved Chats. Replace number-only contacts with WhatsApp names, view Business vs Personal contacts, and export VCF or CSV."
            }
    ) {
        Column(
            modifier = Modifier.padding(20.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(PrimaryNeon.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.AutoFixHigh,
                        contentDescription = null,
                        tint = PrimaryNeon,
                        modifier = Modifier.size(24.dp)
                    )
                }

                Spacer(modifier = Modifier.width(16.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "WhatsApp Cloud Suite & Names",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "Save unsaved chats, upgrade placeholder names, enrich business profiles & prune dead numbers",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMedium
                    )
                }

                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = PrimaryNeon,
                    modifier = Modifier.size(24.dp)
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Feature badges (wrap cleanly on narrower iPhone widths without vertical character crushing)
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FeatureBadge(
                    icon = Icons.Default.Contacts,
                    text = "Save & Upgrade",
                    color = PrimaryNeon
                )
                FeatureBadge(
                    icon = Icons.Default.Business,
                    text = "Biz Enrich & Labels",
                    color = SecondaryNeon
                )
                FeatureBadge(
                    icon = Icons.Default.CloudDownload,
                    text = "VCF / CSV",
                    color = PrimaryNeon
                )
            }
        }
    }
}

/**
 * Dedicated Cloud-Unlocked showcase card displayed before the user links WhatsApp Cloud.
 */
@Composable
fun WhatsAppCloudSuiteLockedCard(
    onLinkClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color.White.copy(alpha = 0.05f),
        border = androidx.compose.foundation.BorderStroke(1.dp, SecondaryNeon.copy(alpha = 0.25f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(SecondaryNeon.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.CloudSync,
                        contentDescription = null,
                        tint = SecondaryNeon,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Spacer(modifier = Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Unlock WhatsApp Cloud Suite",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "Link WhatsApp once to unlock cloud accuracy & contact name recovery",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMedium
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            CloudFeaturePreviewRow(
                icon = Icons.Default.GpsFixed,
                title = "Improve Accuracy & Prune Old Numbers",
                subtitle = "Verify local numbers against WhatsApp & clean dead secondary numbers"
            )
            Spacer(modifier = Modifier.height(10.dp))
            CloudFeaturePreviewRow(
                icon = Icons.Default.AutoFixHigh,
                title = "Save Unsaved Chats & Upgrade Nicknames",
                subtitle = "Replace +234... or placeholders like 'Customer 2' with real WhatsApp names"
            )
            Spacer(modifier = Modifier.height(10.dp))
            CloudFeaturePreviewRow(
                icon = Icons.Default.Business,
                title = "Business Profile Enrichment & Smart Labels",
                subtitle = "Auto-fill company, email, website & organize into Google/Device Contact Groups"
            )

            Spacer(modifier = Modifier.height(18.dp))

            Button(
                onClick = onLinkClick,
                colors = ButtonDefaults.buttonColors(
                    containerColor = SecondaryNeon,
                    contentColor = SpaceBlack
                ),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    Icons.Default.LockOpen,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    "Connect WhatsApp Cloud to Unlock",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun CloudFeaturePreviewRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String
) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = PrimaryNeon,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(18.dp)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column {
            Text(
                title,
                style = MaterialTheme.typography.labelLarge,
                color = Color.White,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = TextMedium
            )
        }
    }
}

@Composable
fun WhatsAppAccuracyCard(
    state: AccuracyState,
    onImproveClick: () -> Unit,
    modifier: Modifier = Modifier,
    onFullAuditClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    idleMessage: String = "Fast-checks Non-WhatsApp, unformatted & multi-number contacts (~5× faster)",
    actionLabel: String? = null
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color.White.copy(alpha = 0.05f),
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = "Improve WhatsApp accuracy"
            }
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(SecondaryNeon.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = when (state) {
                            is AccuracyState.Complete -> Icons.Default.Verified
                            else -> Icons.Default.Bolt
                        },
                        contentDescription = null,
                        tint = SecondaryNeon,
                        modifier = Modifier.size(24.dp)
                    )
                }

                Spacer(modifier = Modifier.width(16.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Improve Accuracy",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        accuracyMessage(state, idleMessage),
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMedium
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            when (state) {
                is AccuracyState.Checking -> {
                    val modeBadge = if (state.mode == AccuracyCheckMode.FAST_DELTA) "Fast Delta Check" else "Full Audit"
                    LinearProgressIndicator(
                        progress = { state.percent / 100f },
                        color = SecondaryNeon,
                        trackColor = Color.White.copy(alpha = 0.08f),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        "$modeBadge • ${state.checked.formatWithCommas()} of ${state.total.formatWithCommas()} (${state.percent}%)",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextMedium
                    )
                }
                else -> {
                    val isSyncWaiting = !enabled && state !is AccuracyState.Checking
                    val resolvedLabel = when {
                        isSyncWaiting -> "Syncing Cloud Contacts..."
                        actionLabel != null -> actionLabel
                        state is AccuracyState.Complete -> "Fast Verify"
                        else -> "Fast Verify"
                    }
                    val buttonIcon = when {
                        actionLabel != null && actionLabel.contains("Link", ignoreCase = true) -> Icons.Default.CloudSync
                        state is AccuracyState.Complete -> Icons.Default.Bolt
                        else -> Icons.Default.Bolt
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = onImproveClick,
                            enabled = enabled && state !is AccuracyState.Checking,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = SecondaryNeon,
                                contentColor = SpaceBlack
                            ),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            if (isSyncWaiting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = TextMedium
                                )
                            } else {
                                Icon(
                                    imageVector = buttonIcon,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                resolvedLabel,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        if (!isSyncWaiting && onFullAuditClick != null) {
                            OutlinedButton(
                                onClick = onFullAuditClick,
                                enabled = enabled && state !is AccuracyState.Checking,
                                border = androidx.compose.foundation.BorderStroke(1.dp, SecondaryNeon.copy(alpha = 0.45f)),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.GpsFixed,
                                    contentDescription = null,
                                    tint = SecondaryNeon,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    "Full Audit",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = SecondaryNeon,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun accuracyMessage(state: AccuracyState, idleMessage: String): String {
    return when (state) {
        is AccuracyState.Idle -> idleMessage
        is AccuracyState.Checking ->
            "${state.whatsAppCount.formatWithCommas()} active WhatsApp numbers verified so far"
        is AccuracyState.Complete -> {
            if (state.totalChecked == 0) {
                "All Non-WhatsApp & unformatted contacts are already verified!"
            } else if (state.mode == AccuracyCheckMode.FAST_DELTA) {
                "Fast check verified ${state.totalChecked.formatWithCommas()} numbers • ${state.whatsAppCount.formatWithCommas()} active on WhatsApp (${state.updatedCount.formatWithCommas()} updated)"
            } else {
                "Full audit checked ${state.totalChecked.formatWithCommas()} numbers • ${state.whatsAppCount.formatWithCommas()} active on WhatsApp (${state.updatedCount.formatWithCommas()} updated)"
            }
        }
        is AccuracyState.Error -> state.message
    }
}

@Composable
private fun FeatureBadge(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
    color: Color
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(color.copy(alpha = 0.1f))
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(14.dp)
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            maxLines = 1,
            softWrap = false
        )
    }
}
