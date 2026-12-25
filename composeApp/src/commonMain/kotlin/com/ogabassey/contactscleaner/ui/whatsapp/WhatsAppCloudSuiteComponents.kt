package com.ogabassey.contactscleaner.ui.whatsapp

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Label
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ogabassey.contactscleaner.domain.model.BusinessCategoryLabelAssignment
import com.ogabassey.contactscleaner.domain.model.ContactBusinessEnrichment
import com.ogabassey.contactscleaner.domain.model.DeadSecondaryNumberCandidate
import com.ogabassey.contactscleaner.domain.model.NicknameUpgradeCandidate
import com.ogabassey.contactscleaner.domain.model.WhatsAppCloudSuitePlan
import com.ogabassey.contactscleaner.ui.theme.*
import com.ogabassey.contactscleaner.util.formatWithCommas

/**
 * Status banner + interactive action cards for the 4 WhatsApp Cloud Suite superpowers:
 * 1. Upgrade Placeholder / Nickname Names
 * 2. Enrich Contacts with WhatsApp Business Profiles
 * 3. Create Smart Business Category Labels
 * 4. Clean Dead Secondary Phone Numbers
 */
@Composable
fun WhatsAppCloudSuiteToolbox(
    plan: WhatsAppCloudSuitePlan?,
    actionState: CloudSuiteActionState,
    onDismissStatus: () -> Unit,
    onOpenNicknameUpgrades: () -> Unit,
    onOpenBusinessEnrichment: () -> Unit,
    onOpenCategoryLabels: () -> Unit,
    onOpenDeadNumbers: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        when (actionState) {
            is CloudSuiteActionState.Running -> {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = SecondaryNeon.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, SecondaryNeon.copy(alpha = 0.4f))
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            color = SecondaryNeon,
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = actionState.statusMessage,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White
                        )
                    }
                }
            }
            is CloudSuiteActionState.Success -> {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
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
                                text = actionState.title,
                                style = MaterialTheme.typography.titleSmall,
                                color = PrimaryNeon,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = actionState.summary,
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
            is CloudSuiteActionState.Error -> {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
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
                            text = actionState.message,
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
            CloudSuiteActionState.Idle -> Unit
        }

        if (plan == null || plan.totalOpportunities == 0) return@Column

        Text(
            text = "WHATSAPP CLOUD SUITE TOOLS",
            style = MaterialTheme.typography.labelMedium,
            color = SecondaryNeon,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 4.dp)
        )

        if (plan.nicknameUpgrades.isNotEmpty()) {
            val placeholderHint = if (plan.genericPlaceholderCount > 0) {
                "${plan.genericPlaceholderCount.formatWithCommas()} placeholder nicknames (e.g. \"${plan.nicknameUpgrades.first().currentName}\" → \"${plan.nicknameUpgrades.first().whatsAppName}\")"
            } else {
                "${plan.nicknameUpgrades.size.formatWithCommas()} contacts have fuller official WhatsApp names"
            }
            CloudSuiteToolRow(
                icon = Icons.Default.AutoFixHigh,
                accentColor = PrimaryNeon,
                title = "Replace Nicknames with WhatsApp Names",
                subtitle = placeholderHint,
                badgeCount = plan.nicknameUpgrades.size,
                onClick = onOpenNicknameUpgrades
            )
        }

        if (plan.businessEnrichments.isNotEmpty()) {
            CloudSuiteToolRow(
                icon = Icons.Default.Storefront,
                accentColor = SecondaryNeon,
                title = "Enrich Contacts with Business Profiles",
                subtitle = "Auto-fill missing company, category, email, website & address",
                badgeCount = plan.businessEnrichments.size,
                onClick = onOpenBusinessEnrichment
            )
        }

        if (plan.categoryLabels.isNotEmpty()) {
            val topCategories = plan.categoryCounts.keys.take(2)
                .joinToString(", ") { it.removePrefix("WhatsApp • ") }
            CloudSuiteToolRow(
                icon = Icons.AutoMirrored.Filled.Label,
                accentColor = SecondaryNeon,
                title = "Smart Business Category Labels",
                subtitle = "${plan.categoryCounts.size} searchable groups ($topCategories)",
                badgeCount = plan.categoryLabels.size,
                onClick = onOpenCategoryLabels
            )
        }

        if (plan.deadSecondaryNumbers.isNotEmpty()) {
            val subtitle = if (plan.verifiedDeadSecondaryCount > 0) {
                "${plan.verifiedDeadSecondaryCount.formatWithCommas()} confirmed dead secondary numbers ready to prune"
            } else {
                "Review secondary numbers not seen in WhatsApp chats (keeps active number)"
            }
            CloudSuiteToolRow(
                icon = Icons.AutoMirrored.Filled.PhoneMissed,
                accentColor = WarningNeon,
                title = "Clean Dead Secondary Numbers",
                subtitle = subtitle,
                badgeCount = plan.deadSecondaryNumbers.size,
                onClick = onOpenDeadNumbers
            )
        }
    }
}

@Composable
private fun CloudSuiteToolRow(
    icon: ImageVector,
    accentColor: Color,
    title: String,
    subtitle: String,
    badgeCount: Int,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = DeepSpace,
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.28f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(accentColor.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = TextMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Surface(
                shape = CircleShape,
                color = accentColor.copy(alpha = 0.18f)
            ) {
                Text(
                    text = badgeCount.formatWithCommas(),
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = accentColor,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = TextMedium,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
fun NicknameUpgradeReviewDialog(
    candidates: List<NicknameUpgradeCandidate>,
    onDismiss: () -> Unit,
    onConfirm: (Set<Long>) -> Unit
) {
    val defaultSelection = remember(candidates) {
        val placeholders = candidates.filter { it.isGenericPlaceholder }.map { it.contactId }.toSet()
        if (placeholders.isNotEmpty()) placeholders else candidates.map { it.contactId }.toSet()
    }
    var selectedIds by remember(candidates) { mutableStateOf(defaultSelection) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                "Upgrade Contact Names (${selectedIds.size.formatWithCommas()})",
                color = Color.White,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Replace generic nicknames or shorthand names with official WhatsApp names. Undo anytime in History.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextMedium
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = {
                            selectedIds = candidates.filter { it.isGenericPlaceholder }.map { it.contactId }.toSet()
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text("Placeholders Only", color = PrimaryNeon, style = MaterialTheme.typography.labelMedium)
                    }
                    TextButton(
                        onClick = {
                            selectedIds = if (selectedIds.size == candidates.size) emptySet()
                            else candidates.map { it.contactId }.toSet()
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(
                            if (selectedIds.size == candidates.size) "Clear All" else "Select All",
                            color = SecondaryNeon,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
                LazyColumn(
                    modifier = Modifier.heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(candidates, key = { it.contactId }) { item ->
                        val checked = item.contactId in selectedIds
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = SpaceBlack.copy(alpha = 0.65f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedIds = if (checked) selectedIds - item.contactId else selectedIds + item.contactId
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { isChecked ->
                                        selectedIds = if (isChecked) selectedIds + item.contactId else selectedIds - item.contactId
                                    },
                                    colors = CheckboxDefaults.colors(checkedColor = PrimaryNeon, checkmarkColor = SpaceBlack)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${item.currentName} → ${item.whatsAppName}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Color.White,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        text = buildString {
                                            append(item.phoneNumber)
                                            if (item.isGenericPlaceholder) append(" • Placeholder")
                                            if (item.isVerifiedBusiness) append(" • Verified Biz")
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (item.isVerifiedBusiness) SecondaryNeon else TextLow
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(selectedIds) },
                enabled = selectedIds.isNotEmpty(),
                colors = ButtonDefaults.buttonColors(containerColor = PrimaryNeon)
            ) {
                Text("Upgrade (${selectedIds.size})", color = SpaceBlack, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = TextMedium)
            }
        },
        containerColor = DeepSpace
    )
}

@Composable
fun BusinessEnrichmentReviewDialog(
    enrichments: List<ContactBusinessEnrichment>,
    onDismiss: () -> Unit,
    onConfirm: (Set<Long>) -> Unit
) {
    var selectedIds by remember(enrichments) {
        mutableStateOf(enrichments.map { it.contactId }.toSet())
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                "Enrich Business Profiles (${selectedIds.size.formatWithCommas()})",
                color = Color.White,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Adds missing company, category, email, website, address, and bio from WhatsApp Business without overwriting existing fields.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextMedium
                )
                Row {
                    TextButton(
                        onClick = {
                            selectedIds = if (selectedIds.size == enrichments.size) emptySet()
                            else enrichments.map { it.contactId }.toSet()
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(
                            if (selectedIds.size == enrichments.size) "Clear All" else "Select All",
                            color = SecondaryNeon,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
                LazyColumn(
                    modifier = Modifier.heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(enrichments, key = { it.contactId }) { item ->
                        val checked = item.contactId in selectedIds
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = SpaceBlack.copy(alpha = 0.65f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedIds = if (checked) selectedIds - item.contactId else selectedIds + item.contactId
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { isChecked ->
                                        selectedIds = if (isChecked) selectedIds + item.contactId else selectedIds - item.contactId
                                    },
                                    colors = CheckboxDefaults.colors(checkedColor = SecondaryNeon, checkmarkColor = SpaceBlack)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.displayName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Color.White,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        text = "+ " + item.fieldSummaryLabels.joinToString(", "),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = SecondaryNeon
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(selectedIds) },
                enabled = selectedIds.isNotEmpty(),
                colors = ButtonDefaults.buttonColors(containerColor = SecondaryNeon)
            ) {
                Text("Enrich (${selectedIds.size})", color = SpaceBlack, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = TextMedium)
            }
        },
        containerColor = DeepSpace
    )
}

@Composable
fun CategoryLabelsReviewDialog(
    categoryCounts: Map<String, Int>,
    assignments: List<BusinessCategoryLabelAssignment>,
    onDismiss: () -> Unit,
    onConfirm: (Set<String>) -> Unit
) {
    val entries = remember(categoryCounts) { categoryCounts.entries.toList() }
    var selectedLabels by remember(categoryCounts) {
        mutableStateOf(categoryCounts.keys)
    }
    val selectedContactsCount = remember(assignments, selectedLabels) {
        assignments.count { it.categoryLabel in selectedLabels }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                "Smart Business Labels",
                color = Color.White,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Organize ${selectedContactsCount.formatWithCommas()} business contacts into native Google / Device Contact Groups so you can search by industry anytime.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextMedium
                )
                LazyColumn(
                    modifier = Modifier.heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(entries, key = { it.key }) { (label, count) ->
                        val checked = label in selectedLabels
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = SpaceBlack.copy(alpha = 0.65f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedLabels = if (checked) selectedLabels - label else selectedLabels + label
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Checkbox(
                                        checked = checked,
                                        onCheckedChange = { isChecked ->
                                            selectedLabels = if (isChecked) selectedLabels + label else selectedLabels - label
                                        },
                                        colors = CheckboxDefaults.colors(checkedColor = SecondaryNeon, checkmarkColor = SpaceBlack)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Color.White,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                                Text(
                                    text = "${count.formatWithCommas()} contacts",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = SecondaryNeon
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(selectedLabels) },
                enabled = selectedLabels.isNotEmpty(),
                colors = ButtonDefaults.buttonColors(containerColor = SecondaryNeon)
            ) {
                Text("Create ${selectedLabels.size} Labels", color = SpaceBlack, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = TextMedium)
            }
        },
        containerColor = DeepSpace
    )
}

@Composable
fun DeadSecondaryNumbersReviewDialog(
    candidates: List<DeadSecondaryNumberCandidate>,
    onDismiss: () -> Unit,
    onConfirm: (Set<Long>) -> Unit
) {
    // Safety-first: only pre-select secondary numbers explicitly verified inactive by Improve Accuracy
    var selectedIds by remember(candidates) {
        mutableStateOf(
            candidates.filter { it.verifiedInactiveByCloudCheck }.map { it.contactId }.toSet()
        )
    }
    val hasUnverified = remember(candidates) { candidates.any { !it.verifiedInactiveByCloudCheck } }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                "Clean Secondary Numbers (${selectedIds.size.formatWithCommas()})",
                color = Color.White,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Keeps every active WhatsApp number untouched and removes dead secondary numbers. Undo anytime in History.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextMedium
                )
                if (hasUnverified) {
                    Text(
                        "Tip: Only numbers confirmed inactive by Improve Accuracy are pre-selected.",
                        style = MaterialTheme.typography.labelSmall,
                        color = WarningNeon
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (candidates.any { it.verifiedInactiveByCloudCheck }) {
                        TextButton(
                            onClick = {
                                selectedIds = candidates.filter { it.verifiedInactiveByCloudCheck }.map { it.contactId }.toSet()
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text("Verified Dead Only", color = PrimaryNeon, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    TextButton(
                        onClick = {
                            selectedIds = if (selectedIds.size == candidates.size) emptySet()
                            else candidates.map { it.contactId }.toSet()
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(
                            if (selectedIds.size == candidates.size) "Clear All" else "Select All",
                            color = SecondaryNeon,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
                LazyColumn(
                    modifier = Modifier.heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(candidates, key = { it.contactId }) { item ->
                        val checked = item.contactId in selectedIds
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = SpaceBlack.copy(alpha = 0.65f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedIds = if (checked) selectedIds - item.contactId else selectedIds + item.contactId
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { isChecked ->
                                        selectedIds = if (isChecked) selectedIds + item.contactId else selectedIds - item.contactId
                                    },
                                    colors = CheckboxDefaults.colors(checkedColor = WarningNeon, checkmarkColor = SpaceBlack)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.displayName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Color.White,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        text = "Keep WhatsApp: ${item.activeWhatsAppNumbers.joinToString(", ")}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = PrimaryNeon
                                    )
                                    Text(
                                        text = "Remove: ${item.inactiveNumbersToRemove.joinToString(", ")}" +
                                            if (item.verifiedInactiveByCloudCheck) " • Confirmed non-WhatsApp" else " • Unverified",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (item.verifiedInactiveByCloudCheck) WarningNeon else TextLow
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(selectedIds) },
                enabled = selectedIds.isNotEmpty(),
                colors = ButtonDefaults.buttonColors(containerColor = WarningNeon)
            ) {
                Text("Remove (${selectedIds.size})", color = SpaceBlack, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = TextMedium)
            }
        },
        containerColor = DeepSpace
    )
}
