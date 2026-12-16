package com.ogabassey.contactscleaner.ui.dashboard

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.ogabassey.contactscleaner.ui.components.ContactsAuthorizationStatus
import com.ogabassey.contactscleaner.ui.theme.*
import com.ogabassey.contactscleaner.ui.whatsapp.WhatsAppSample

internal enum class ScanAction { PREVIEW, REQUEST, ALTERNATIVES, SCAN }

internal fun scanAction(status: ContactsAuthorizationStatus, preview: Boolean = false): ScanAction =
    if (preview) ScanAction.PREVIEW else when (status) {
        ContactsAuthorizationStatus.NOT_DETERMINED -> ScanAction.REQUEST
        ContactsAuthorizationStatus.DENIED -> ScanAction.ALTERNATIVES
        ContactsAuthorizationStatus.AUTHORIZED, ContactsAuthorizationStatus.LIMITED -> ScanAction.SCAN
    }

@Composable
internal fun FirstScan(denied: Boolean, rationale: Boolean, onScan: () -> Unit, onPreview: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically)
    ) {
        Text("CONTACTS CLEANER", color = PrimaryNeon, style = MaterialTheme.typography.labelLarge)
        Text("One person, one contact", Modifier.semantics { heading() },
            color = TextHigh, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
        Text("Find duplicates and review what to keep. Scanning alone won’t change your contacts.",
            color = TextHigh)
        ExampleCard(false)
        OutlinedButton(onClick = onPreview, modifier = Modifier.fillMaxWidth()) {
            Text("Continue as guest", color = PrimaryNeon)
        }
        Text(when {
            denied -> "Contact access is off. Choose a single contact or manage access in Settings."
            rationale -> "Access is off. You can keep exploring the sample or allow access to scan."
            else -> "We read contacts to find matches and need edit access to save changes you choose. WhatsApp linking is optional."
        }, color = TextHigh, style = MaterialTheme.typography.bodyMedium)
        Button(onClick = onScan, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp),
            colors = ButtonDefaults.buttonColors(containerColor = PrimaryNeon, contentColor = SpaceBlack)) {
            Text(if (denied) "View access options" else "Scan my contacts", fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
internal fun SampleMerge(onDone: () -> Unit) {
    var book by remember { mutableStateOf(GuestBook()) }
    Column(
        Modifier.fillMaxSize().background(SpaceBlack).safeDrawingPadding()
            .verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("Guest workspace", Modifier.semantics { heading() }, color = TextHigh,
            style = MaterialTheme.typography.headlineMedium)
        Text("Unlimited practice with fictional contacts. No device access, payment or sign-in. Leaving resets this workspace.", color = TextMedium)
        Column(Modifier.fillMaxWidth().background(SurfaceSpace, RoundedCornerShape(20.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("${book.cards.size} sample contacts", Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = SecondaryNeon)
            book.cards.forEach { card ->
                Text((listOf(card.name ?: "Empty record") + card.numbers + card.emails).joinToString("\n"), color = TextHigh)
            }
        }
        Button({ book = book.link() }, Modifier.fillMaxWidth(), enabled = book.link() != book) { Text("Link duplicates") }
        Button({ book = book.format() }, Modifier.fillMaxWidth(), enabled = book.format() != book) { Text("Format Sam’s number") }
        Button({ book = book.remove() }, Modifier.fillMaxWidth(), enabled = book.remove() != book) { Text("Remove empty record") }
        Row {
            TextButton({ book = book.undo() }, enabled = book.canUndo) { Text("Undo") }
            TextButton({ book = GuestBook() }) { Text("Reset workspace") }
        }
        Text("Simulated WhatsApp results", color = TextHigh)
        WhatsAppSample()
        TextButton(onClick = onDone, modifier = Modifier.fillMaxWidth()) {
            Text("Back to dashboard", color = PrimaryNeon)
        }
    }
}

@Composable
private fun ExampleCard(merged: Boolean) {
    Column(Modifier.fillMaxWidth().background(SurfaceSpace, RoundedCornerShape(24.dp)).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(if (merged) "Sample • 1 contact" else "Sample • 2 matching contacts", color = SecondaryNeon,
            style = MaterialTheme.typography.labelLarge)
        repeat(if (merged) 1 else 2) { index ->
            if (index > 0) HorizontalDivider(color = GlassWhiteHigh)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.size(46.dp).background(if (index == 0) PrimaryNeon else SecondaryNeon, CircleShape),
                    contentAlignment = Alignment.Center) {
                    Text(if (index == 0) "AO" else "A", color = SpaceBlack, fontWeight = FontWeight.Bold,
                        modifier = Modifier.clearAndSetSemantics {})
                }
                Column {
                    Text(if (index == 0) "Ada Okafor" else "Ada", color = TextHigh, fontWeight = FontWeight.Bold)
                    Text("+1 202 555 0146", color = TextHigh)
                    if (merged || index > 0) Text("ada@example.com", color = TextHigh)
                }
            }
        }
    }
}
