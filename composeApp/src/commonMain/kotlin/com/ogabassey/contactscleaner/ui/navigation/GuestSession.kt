package com.ogabassey.contactscleaner.ui.navigation

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ogabassey.contactscleaner.data.repository.GuestRepository
import com.ogabassey.contactscleaner.di.screenModule
import com.ogabassey.contactscleaner.domain.model.*
import com.ogabassey.contactscleaner.domain.repository.*
import com.ogabassey.contactscleaner.domain.usecase.*
import com.ogabassey.contactscleaner.ui.theme.PrimaryNeon
import com.ogabassey.contactscleaner.ui.theme.TextMedium
import com.ogabassey.contactscleaner.util.CleanupOperations
import com.ogabassey.contactscleaner.util.isIOS
import kotlinx.coroutines.flow.*
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module

internal val LocalGuest = staticCompositionLocalOf<GuestRepository?> { null }

// Owned by the outer demo back-stack entry. No live modules or global overrides.
internal class GuestSession : ViewModel() {
    val repository = GuestRepository(groupOnly = isIOS)
    private val operations = CleanupOperations()
    val container = koinApplication {
        modules(screenModule(repository, operations), module {
            single<ContactRepository> { repository }
            single<BackupRepository> { repository }
            single { repository.results }
            single { ScanContactsUseCase(get()) }
            single { CleanupContactsUseCase(get()) }
            single { UndoUseCase(get(), get()) }
            single<BillingRepository> { GuestAccess }
            single<UsageRepository> { GuestAccess }
        })
    }

    override fun onCleared() {
        operations.close()
        container.close()
    }
}

private object GuestAccess : UsageRepository, BillingRepository {
    override val isPremium = MutableStateFlow(true).asStateFlow()
    override val packages = MutableStateFlow<Resource<List<PaywallPackage>>>(Resource.Success(listOf(
        PaywallPackage("demo-monthly", "Monthly", "Demo", identifier = "monthly"),
        PaywallPackage("demo-lifetime", "Lifetime", "Demo", identifier = "lifetime")
    ))).asStateFlow()
    override suspend fun purchasePremium(packageId: String) = runCatching {
        require(packageId == "demo-monthly" || packageId == "demo-lifetime")
    }
    override suspend fun restorePurchases() = Result.success(Unit)
    override fun refresh() = Unit
    override val freeActionsUsed = flowOf(0)
    override val freeActionsRemaining = flowOf(0)
    override val rawScannedCount = flowOf(0)
    override suspend fun incrementFreeActions() = Unit
    override suspend fun canPerformFreeAction() = true
    override suspend fun updateRawScannedCount(count: Int) = Unit
}

@Composable
internal fun GuestSessionScreen(
    exit: () -> Unit,
    onOpenFeedback: () -> Unit = {}
) {
    val session = viewModel { GuestSession() }
    KoinIsolatedContext(context = session.container) {
        CompositionLocalProvider(LocalGuest provides session.repository) {
            Column(Modifier.fillMaxSize().statusBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Demo • Fictional contacts", Modifier.weight(1f), color = TextMedium,
                        style = MaterialTheme.typography.labelLarge)
                    TextButton(onClick = exit) { Text("Exit demo", color = PrimaryNeon) }
                }
                Box(Modifier.weight(1f)) {
                    AppNavigation(onOpenFeedback = onOpenFeedback)
                }
            }
        }
    }
}
