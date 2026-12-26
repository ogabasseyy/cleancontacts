
@file:Suppress("DEPRECATION")

package com.ogabassey.contactscleaner.ui.whatsapp

import com.ogabassey.contactscleaner.util.extractDigits

import androidx.compose.animation.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ogabassey.contactscleaner.platform.RegionProvider
import com.ogabassey.contactscleaner.ui.theme.*
import com.ogabassey.contactscleaner.ui.components.*
import com.ogabassey.contactscleaner.util.formatWithCommas
import com.ogabassey.contactscleaner.util.isAndroid
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel

/**
 * Full-screen WhatsApp linking flow.
 * Guides the user through entering their phone number and pairing code.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WhatsAppLinkScreen(
    viewModel: WhatsAppLinkViewModel = koinViewModel(),
    onNavigateBack: () -> Unit,
    onConnected: () -> Unit
) {
    val state by viewModel.state.collectAsState()
    val syncState by viewModel.syncState.collectAsState()
    val accuracyState by viewModel.accuracyState.collectAsState()
    val shouldRunCloudAccuracy = WhatsAppAccuracyPolicy.shouldRunCloudAccuracyAfterLink(isAndroid)
    val lifecycleOwner = LocalLifecycleOwner.current

    // Re-check session status immediately whenever user returns from WhatsApp / WhatsApp Business
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.checkConnectionStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(syncState, accuracyState) {
        if (syncState is SyncState.Complete) {
            if (shouldRunCloudAccuracy) {
                if (accuracyState is AccuracyState.Idle) {
                    viewModel.improveAccuracy()
                } else if (accuracyState is AccuracyState.Complete) {
                    onConnected()
                }
            } else {
                onConnected()
            }
        }
    }

    Scaffold(
        containerColor = SpaceBlack,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "Link WhatsApp",
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                },
                navigationIcon = {
                    IconButton(onClick = {
                        if (state !is WhatsAppLinkState.Connected) {
                            viewModel.cancelLinking()
                        }
                        onNavigateBack()
                    }) {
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
        val scrollState = rememberScrollState()
        val isKeyboardOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .consumeWindowInsets(paddingValues)
                .imePadding()
                .verticalScroll(scrollState)
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // 2026 Best Practice: Simple fade transitions, no conflicting slides with navigation
            AnimatedContent(
                targetState = state,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "WhatsAppLinkStateTransition"
            ) { currentState ->
                when (currentState) {
                    is WhatsAppLinkState.Checking -> LoadingContent()
                    is WhatsAppLinkState.NotLinked -> PhoneInputContent(
                        isKeyboardOpen = isKeyboardOpen,
                        onSubmit = { viewModel.requestPairingCode(it) }
                    )
                    is WhatsAppLinkState.RequestingCode -> LoadingContent(
                        message = "Requesting pairing code..."
                    )
                    is WhatsAppLinkState.WaitingForPairing -> PairingCodeContent(
                        code = currentState.code,
                        phoneNumber = currentState.phoneNumber,
                        onCheckNow = { viewModel.checkConnectionStatus() },
                        onCancel = { viewModel.cancelLinking() }
                    )
                    is WhatsAppLinkState.Connected -> SuccessContent(
                        syncState = syncState,
                        accuracyState = accuracyState,
                        showAccuracyProgress = shouldRunCloudAccuracy,
                        onContinue = onConnected,
                        onRetrySync = { viewModel.startWhatsAppSync() },
                        onRetryAccuracy = { viewModel.improveAccuracy() },
                        onDisconnect = { viewModel.disconnect() }
                    )
                    is WhatsAppLinkState.Error -> ErrorContent(
                        message = currentState.message,
                        onRetry = { viewModel.clearError() }
                    )
                }
            }
        }
    }
}

@Composable
private fun LoadingContent(message: String = "Checking connection...") {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(modifier = Modifier.height(80.dp))
        CircularProgressIndicator(color = PrimaryNeon)
        Spacer(modifier = Modifier.height(16.dp))
        Text(message, color = TextMedium)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PhoneInputContent(
    isKeyboardOpen: Boolean = false,
    onSubmit: (String) -> Unit
) {
    var phoneNumber by remember { mutableStateOf("") }
    var isInputFocused by remember { mutableStateOf(false) }
    val bringIntoViewRequester = remember { BringIntoViewRequester() }

    // Auto-detect user's region for default country selection
    val regionProvider = koinInject<RegionProvider>()
    var selectedCountry by remember {
        val regionIso = regionProvider.getRegionIso()
        mutableStateOf(CountryResources.getDefaultCountry(regionIso))
    }

    val keyboardController = LocalSoftwareKeyboardController.current

    // Use country-specific local digit count for validation
    val expectedDigits = selectedCountry.localDigits

    // 2026 Best Practice: Use LaunchedEffect to synchronize related state when a value changes.
    // When selectedCountry changes, truncate phoneNumber to the new country's localDigits.
    // This is a side effect (mutating state in response to another state change), not a derived value,
    // so LaunchedEffect is the correct choice over derivedStateOf.
    // See: https://developer.android.com/develop/ui/compose/side-effects
    LaunchedEffect(selectedCountry) {
        if (phoneNumber.length > expectedDigits) {
            phoneNumber = phoneNumber.take(expectedDigits)
        }
    }

    // Exact validation: phone number must match expected local digit count
    val isValid = remember(selectedCountry, phoneNumber) {
        phoneNumber.length == expectedDigits
    }

    val fullPhoneNumber = remember(selectedCountry, phoneNumber) {
        selectedCountry.code + phoneNumber
    }

    LaunchedEffect(isKeyboardOpen, isInputFocused) {
        if (isKeyboardOpen && isInputFocused) {
            bringIntoViewRequester.bringIntoView()
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Hide decorative hero icon while typing so input + CTA stay comfortably visible above keyboard
        AnimatedVisibility(visible = !isKeyboardOpen) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    modifier = Modifier
                        .size(80.dp)
                        .clip(CircleShape)
                        .background(PrimaryNeon.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.PhonelinkSetup,
                        contentDescription = null,
                        tint = PrimaryNeon,
                        modifier = Modifier.size(36.dp)
                    )
                }

                Spacer(modifier = Modifier.height(24.dp))
            }
        }

        Text(
            "Link Your WhatsApp",
            style = MaterialTheme.typography.headlineSmall,
            color = Color.White,
            fontWeight = FontWeight.Bold
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            "Enter the phone number linked to your WhatsApp account",
            style = MaterialTheme.typography.bodyMedium,
            color = TextMedium,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(if (isKeyboardOpen) 16.dp else 32.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .bringIntoViewRequester(bringIntoViewRequester),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Phone input - limit to country-specific digit count
            OutlinedTextField(
                value = phoneNumber,
                onValueChange = { newValue: String ->
                    val digitsOnly = newValue.extractDigits()
                    if (digitsOnly.length <= expectedDigits) {
                        phoneNumber = digitsOnly
                    }
                },
                label = { Text("Phone Number") },
                placeholder = { Text("812 345 6789") },
                leadingIcon = {
                    CountryCodePicker(
                        selectedCountry = selectedCountry,
                        onCountrySelected = { selectedCountry = it }
                    )
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Phone,
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        if (isValid) {
                            keyboardController?.hide()
                            onSubmit(fullPhoneNumber)
                        }
                    }
                ),
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = PrimaryNeon,
                    unfocusedBorderColor = TextLow,
                    focusedLabelColor = PrimaryNeon,
                    unfocusedLabelColor = TextMedium,
                    cursorColor = PrimaryNeon,
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { isInputFocused = it.isFocused }
                    .semantics { contentDescription = "Enter phone number" }
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                "Enter $expectedDigits digits for ${selectedCountry.name} (${phoneNumber.length}/$expectedDigits)",
                style = MaterialTheme.typography.labelSmall,
                color = if (isValid) PrimaryNeon else TextLow
            )

            Spacer(modifier = Modifier.height(if (isKeyboardOpen) 16.dp else 32.dp))

            Button(
                onClick = {
                    keyboardController?.hide()
                    onSubmit(fullPhoneNumber)
                },
                enabled = isValid,
                colors = ButtonDefaults.buttonColors(
                    containerColor = PrimaryNeon,
                    contentColor = SpaceBlack
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(
                    "Get Pairing Code",
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Spacer(modifier = Modifier.height(if (isKeyboardOpen) 16.dp else 32.dp))

        // Privacy info
        PrivacyInfoCard()
    }
}

@Composable
private fun PairingCodeContent(
    code: String,
    phoneNumber: String,
    onCheckNow: () -> Unit,
    onCancel: () -> Unit,
    viewModel: WhatsAppLinkViewModel = koinViewModel()
) {
    val expirationSeconds by viewModel.pairingCodeExpiration.collectAsState()
    val clipboard = LocalClipboardManager.current
    val haptic = LocalHapticFeedback.current

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            "Enter this code in WhatsApp",
            style = MaterialTheme.typography.titleLarge,
            color = Color.White,
            fontWeight = FontWeight.Bold
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            "A linking request was sent to $phoneNumber",
            style = MaterialTheme.typography.bodyMedium,
            color = TextMedium,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(32.dp))

        // Pairing code display
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = DeepSpace,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Format code as "XXXX-XXXX"
                val formattedCode = if (code.length == 8) {
                    "${code.substring(0, 4)}-${code.substring(4, 8)}"
                } else {
                    code
                }

                Text(
                    formattedCode,
                    style = MaterialTheme.typography.displayMedium,
                    color = PrimaryNeon,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 4.sp
                )

                Spacer(modifier = Modifier.height(8.dp))

                // Copy Button
                OutlinedButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(code))
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    },
                    border = androidx.compose.foundation.BorderStroke(1.dp, PrimaryNeon.copy(alpha = 0.3f)),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp)
                ) {
                    Icon(Icons.Default.ContentCopy, null, tint = PrimaryNeon, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Copy Code", style = MaterialTheme.typography.labelMedium, color = PrimaryNeon)
                }

                Spacer(modifier = Modifier.height(24.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val remainingMinutes = expirationSeconds?.let { it / 60 } ?: 0
                    val remainingSeconds = expirationSeconds?.let { it % 60 } ?: 0
                    val timeString = expirationSeconds?.let { 
                        "${remainingMinutes.toString().padStart(2, '0')}:${remainingSeconds.toString().padStart(2, '0')}"
                    } ?: "--:--"

                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = PrimaryNeon
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        "Code expires in $timeString",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMedium
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        // Guidance banner explaining why WhatsApp push notifications often do not pop up
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = SecondaryNeon.copy(alpha = 0.12f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(14.dp),
                verticalAlignment = Alignment.Top
            ) {
                Icon(
                    Icons.Default.NotificationsOff,
                    contentDescription = null,
                    tint = SecondaryNeon,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text(
                        "Didn't get a WhatsApp notification?",
                        style = MaterialTheme.typography.labelLarge,
                        color = SecondaryNeon,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "WhatsApp often silences pairing notifications (especially in Silent/DND mode or when both WhatsApp and WhatsApp Business are installed). You don't need to wait for the alert — open WhatsApp manually and follow the steps below.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextHigh
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Step-by-step manual instructions (including 'Link with phone number instead')
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = Color.White.copy(alpha = 0.05f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    "How to enter your code manually:",
                    style = MaterialTheme.typography.titleSmall,
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(12.dp))

                InstructionStep(1, "Tap \"Copy Code\" above")
                InstructionStep(2, "Open WhatsApp or WhatsApp Business on your phone")
                InstructionStep(3, "Tap \u22EE (Android) or Settings (iOS) > Linked devices > Link a device")
                InstructionStep(4, "Tap \"Link with phone number instead\" at the bottom of the QR scanner")
                InstructionStep(5, "Paste the 8-character code, then return to Contacts Cleaner")
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        Button(
            onClick = onCheckNow,
            colors = ButtonDefaults.buttonColors(
                containerColor = PrimaryNeon,
                contentColor = SpaceBlack
            ),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text("I've Linked It — Check Connection", fontWeight = FontWeight.Bold)
        }

        Spacer(modifier = Modifier.height(8.dp))

        TextButton(onClick = onCancel) {
            Text("Cancel", color = TextMedium)
        }
    }
}

@Composable
private fun InstructionStep(number: Int, text: String) {
    Row(
        modifier = Modifier.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(24.dp)
                .clip(CircleShape)
                .background(PrimaryNeon.copy(alpha = 0.2f)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                "$number",
                style = MaterialTheme.typography.labelSmall,
                color = PrimaryNeon,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = TextMedium
        )
    }
}

@Composable
private fun SuccessContent(
    syncState: SyncState,
    accuracyState: AccuracyState,
    showAccuracyProgress: Boolean,
    onContinue: () -> Unit,
    onRetrySync: () -> Unit,
    onRetryAccuracy: () -> Unit,
    onDisconnect: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(modifier = Modifier.height(60.dp))

        Box(
            modifier = Modifier
                .size(100.dp)
                .clip(CircleShape)
                .background(PrimaryNeon.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Default.Check,
                contentDescription = "Successfully connected",
                tint = PrimaryNeon,
                modifier = Modifier.size(48.dp)
            )
        }

        Spacer(modifier = Modifier.height(24.dp))

        Text(
            "WhatsApp Linked!",
            style = MaterialTheme.typography.headlineSmall,
            color = Color.White,
            fontWeight = FontWeight.Bold
        )

        Spacer(modifier = Modifier.height(8.dp))

        when (syncState) {
            is SyncState.Syncing -> {
                if (syncState.total <= 0) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 16.dp),
                        color = PrimaryNeon,
                        trackColor = Color.White.copy(alpha = 0.1f)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        "Connecting & fetching WhatsApp contacts...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextMedium,
                        textAlign = TextAlign.Center
                    )
                } else {
                    LinearProgressIndicator(
                        progress = { (syncState.percent / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 16.dp),
                        color = PrimaryNeon,
                        trackColor = Color.White.copy(alpha = 0.1f)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        "Syncing WhatsApp contacts: ${syncState.synced.formatWithCommas()} / ${syncState.total.formatWithCommas()} (${syncState.percent}%)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextMedium,
                        textAlign = TextAlign.Center
                    )
                }
            }
            is SyncState.Complete -> {
                if (showAccuracyProgress) {
                    AccuracyProgressContent(
                        accuracyState = accuracyState,
                        onRetryAccuracy = onRetryAccuracy
                    )
                } else {
                    Text(
                        "Your contact scans now show WhatsApp status",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextMedium,
                        textAlign = TextAlign.Center
                    )
                }
            }
            is SyncState.Error -> {
                Text(
                    syncState.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = ErrorNeon,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(16.dp))
                Button(
                    onClick = onRetrySync,
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryNeon)
                ) {
                    Text("Retry Sync", color = SpaceBlack, fontWeight = FontWeight.Bold)
                }
            }
            SyncState.Idle -> {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 16.dp),
                    color = PrimaryNeon,
                    trackColor = Color.White.copy(alpha = 0.1f)
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    "Preparing WhatsApp contact sync...",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextMedium,
                    textAlign = TextAlign.Center
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        Button(
            onClick = onContinue,
            colors = ButtonDefaults.buttonColors(
                containerColor = PrimaryNeon,
                contentColor = SpaceBlack
            ),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            Text("Continue to Results", fontWeight = FontWeight.Bold)
        }

        Spacer(modifier = Modifier.height(12.dp))

        WhatsAppDisconnectButton(
            onClick = onDisconnect,
            label = "Disconnect WhatsApp",
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun AccuracyProgressContent(
    accuracyState: AccuracyState,
    onRetryAccuracy: () -> Unit
) {
    when (accuracyState) {
        is AccuracyState.Checking -> {
            LinearProgressIndicator(
                progress = { (accuracyState.percent / 100f).coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp),
                color = SecondaryNeon,
                trackColor = Color.White.copy(alpha = 0.1f)
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                "Checking ${accuracyState.checked.formatWithCommas()} of ${accuracyState.total.formatWithCommas()} local numbers",
                style = MaterialTheme.typography.bodyMedium,
                color = TextMedium,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                "${accuracyState.whatsAppCount.formatWithCommas()} WhatsApp numbers found",
                style = MaterialTheme.typography.bodySmall,
                color = SecondaryNeon,
                textAlign = TextAlign.Center
            )
        }
        is AccuracyState.Complete -> {
            Text(
                "${accuracyState.whatsAppCount.formatWithCommas()} WhatsApp numbers found from ${accuracyState.totalChecked.formatWithCommas()} checked",
                style = MaterialTheme.typography.bodyMedium,
                color = TextMedium,
                textAlign = TextAlign.Center
            )
        }
        is AccuracyState.Error -> {
            Text(
                accuracyState.message,
                style = MaterialTheme.typography.bodyMedium,
                color = ErrorNeon,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(16.dp))
            Button(
                onClick = onRetryAccuracy,
                colors = ButtonDefaults.buttonColors(containerColor = SecondaryNeon)
            ) {
                Text("Retry Accuracy Check", color = SpaceBlack, fontWeight = FontWeight.Bold)
            }
        }
        AccuracyState.Idle -> {
            Text(
                "Preparing local number check...",
                style = MaterialTheme.typography.bodyMedium,
                color = TextMedium,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun ErrorContent(
    message: String,
    onRetry: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(modifier = Modifier.height(60.dp))

        Box(
            modifier = Modifier
                .size(80.dp)
                .clip(CircleShape)
                .background(ErrorNeon.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Default.Warning,
                contentDescription = "Error occurred",
                tint = ErrorNeon,
                modifier = Modifier.size(40.dp)
            )
        }

        Spacer(modifier = Modifier.height(24.dp))

        Text(
            "Something went wrong",
            style = MaterialTheme.typography.titleLarge,
            color = Color.White,
            fontWeight = FontWeight.Bold
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = TextMedium,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(32.dp))

        Button(
            onClick = onRetry,
            colors = ButtonDefaults.buttonColors(
                containerColor = PrimaryNeon,
                contentColor = SpaceBlack
            ),
            shape = RoundedCornerShape(12.dp)
        ) {
            Text("Check Connection / Try Again", fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun PrivacyInfoCard() {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = PrimaryNeon.copy(alpha = 0.1f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                Icons.Default.Lock,
                contentDescription = "Privacy protected",
                tint = PrimaryNeon,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column {
                Text(
                    "Privacy First",
                    style = MaterialTheme.typography.titleSmall,
                    color = PrimaryNeon,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    "Linking sends your phone number to our pairing service. " +
                    "Cloud checks send contact numbers to check WhatsApp availability. " +
                    "You can disconnect at any time.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextMedium
                )
            }
        }
    }
}
