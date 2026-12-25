package com.ogabassey.contactscleaner.ui.tools

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.ogabassey.contactscleaner.domain.model.Contact
import com.ogabassey.contactscleaner.domain.model.ContactType
import com.ogabassey.contactscleaner.ui.theme.*
import org.koin.compose.viewmodel.koinViewModel

private const val AllClearTitle = "All Clear!"
private const val AllClearSubtitle = "No sensitive data found"

/**
 * Screen for reviewing detected Sensitive Data (PII).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SensitiveReviewScreen(
    viewModel: ReviewViewModel = koinViewModel(),
    onNavigateBack: () -> Unit = {},
    onNavigateToSafeList: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsState()
    val contacts by viewModel.contacts.collectAsState()
    val addedContactName by viewModel.addedToSafeListContact.collectAsState()
    val processingContactId by viewModel.processingContactId.collectAsState()

    LaunchedEffect(Unit) {
        viewModel.loadContacts(ContactType.SENSITIVE)
    }

    Scaffold(
        containerColor = SpaceBlack,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "Review Sensitive Data",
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
                    IconButton(onClick = onNavigateToSafeList) {
                        Icon(
                            Icons.Default.Lock,
                            contentDescription = "Safe List",
                            tint = PrimaryNeon
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent
                )
            )
        }
    ) { paddingValues ->
        // Confirmation Dialog
        addedContactName?.let { contactName ->
            AlertDialog(
                onDismissRequest = { viewModel.dismissConfirmation() },
                containerColor = SurfaceSpaceElevated,
                title = {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(CircleShape)
                            .background(PrimaryNeon.copy(alpha = 0.1f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.Check,
                            contentDescription = null,
                            tint = PrimaryNeon,
                            modifier = Modifier.size(32.dp)
                        )
                    }
                },
                text = {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth()
                            .semantics(mergeDescendants = true) {}
                    ) {
                        Text(
                            text = contactName,
                            style = MaterialTheme.typography.headlineSmall,
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "has been added to the safe list.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextMedium,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            viewModel.dismissConfirmation()
                            onNavigateToSafeList()
                        }
                    ) {
                        Text("View Safe List", color = PrimaryNeon)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { viewModel.dismissConfirmation() }) {
                        Text("Continue", color = TextMedium)
                    }
                }
            )
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            // Warning Banner
            Surface(
                color = WarningNeon.copy(alpha = 0.1f),
                modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Warning, contentDescription = null, tint = WarningNeon)
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        "We found contacts that look like ID numbers (NIN, BVN, etc). Check them before deleting.",
                        style = MaterialTheme.typography.bodySmall,
                        color = WarningNeon
                    )
                }
            }

            when {
                uiState is ReviewUiState.Loading -> {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = WarningNeon)
                    }
                }
                uiState is ReviewUiState.Error && contacts.isEmpty() -> {
                    val message = (uiState as ReviewUiState.Error).message
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(message, color = ErrorNeon, fontWeight = FontWeight.Medium)
                            Spacer(modifier = Modifier.height(12.dp))
                            Button(
                                onClick = { viewModel.loadContacts(ContactType.SENSITIVE) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = PrimaryNeon,
                                    contentColor = SpaceBlack
                                )
                            ) {
                                Text("Retry", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
                contacts.isEmpty() -> {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .semantics(mergeDescendants = true) {
                                contentDescription = "$AllClearTitle $AllClearSubtitle"
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                modifier = Modifier
                                    .size(80.dp)
                                    .clip(CircleShape)
                                    .background(SuccessNeon.copy(alpha = 0.1f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    modifier = Modifier.size(40.dp),
                                    tint = SuccessNeon.copy(alpha = 0.5f)
                                )
                            }
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                AllClearTitle,
                                style = MaterialTheme.typography.titleMedium,
                                color = TextMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                AllClearSubtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = TextLow
                            )
                        }
                    }
                }
                else -> {
                    LazyColumn(
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(contacts, key = { it.id }) { contact ->
                            SensitiveContactCard(
                                contact = contact,
                                isProcessing = processingContactId == contact.id,
                                onIgnore = { viewModel.ignoreContact(contact) },
                                onDismiss = { viewModel.removeFromList(contact) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SensitiveContactCard(
    contact: Contact,
    isProcessing: Boolean = false,
    onIgnore: () -> Unit,
    onDismiss: () -> Unit
) {
    val contactName = contact.name ?: "Unknown"
    val description = contact.sensitiveDescription ?: "Potential Sensitive Data"
    val number = contact.numbers.firstOrNull() ?: contact.normalizedNumber ?: ""
    val announcement = "$contactName, $description, $number"

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = SurfaceSpaceElevated
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.semantics(mergeDescendants = true) {
                    contentDescription = announcement
                },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .clearAndSetSemantics { }
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(WarningNeon.copy(alpha = 0.2f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        contact.name?.firstOrNull()?.uppercaseChar()?.toString() ?: "?",
                        style = MaterialTheme.typography.titleMedium,
                        color = WarningNeon,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(modifier = Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        contactName,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    Text(
                        description,
                        style = MaterialTheme.typography.bodySmall,
                        color = WarningNeon
                    )
                    Text(
                        number,
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextMedium
                    )
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Button(
                    onClick = onDismiss,
                    enabled = !isProcessing,
                    modifier = Modifier.weight(1f).semantics {
                        contentDescription = "Skip ${contactName}"
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White.copy(alpha = 0.05f),
                        contentColor = TextMedium
                    )
                ) {
                    Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Skip")
                }
                Button(
                    onClick = onIgnore,
                    enabled = !isProcessing,
                    modifier = Modifier.weight(1f).semantics {
                        contentDescription = "Keep ${contactName} Safe"
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PrimaryNeon,
                        contentColor = SpaceBlack
                    )
                ) {
                    if (isProcessing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = SpaceBlack
                        )
                    } else {
                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Keep Safe")
                    }
                }
            }
        }
    }
}
