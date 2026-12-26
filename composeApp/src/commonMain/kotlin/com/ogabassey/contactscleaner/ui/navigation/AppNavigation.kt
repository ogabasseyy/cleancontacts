package com.ogabassey.contactscleaner.ui.navigation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.ogabassey.contactscleaner.data.util.ScanResultProvider
import com.ogabassey.contactscleaner.domain.model.ContactType
import com.ogabassey.contactscleaner.ui.category.CategoryDetailScreen
import com.ogabassey.contactscleaner.ui.category.CategoryViewModel
import com.ogabassey.contactscleaner.ui.components.BackgroundOperationOverlay
import com.ogabassey.contactscleaner.ui.dashboard.DashboardScreen
import com.ogabassey.contactscleaner.ui.duplicates.CrossAccountDetailScreen
import com.ogabassey.contactscleaner.ui.duplicates.DuplicateSubGroupsScreen
import com.ogabassey.contactscleaner.ui.features.FeaturesDirectoryScreen
import com.ogabassey.contactscleaner.ui.history.RecentActionsScreen
import com.ogabassey.contactscleaner.ui.limitedaccess.LimitedAccessScreen
import com.ogabassey.contactscleaner.ui.paywall.PaywallScreen
import com.ogabassey.contactscleaner.ui.results.ResultsScreen
import com.ogabassey.contactscleaner.ui.settings.SafeListScreen
import com.ogabassey.contactscleaner.ui.theme.ContactsCleanerTheme
import com.ogabassey.contactscleaner.ui.theme.PrimaryNeon
import com.ogabassey.contactscleaner.ui.tools.SensitiveReviewScreen
import com.ogabassey.contactscleaner.ui.whatsapp.WhatsAppContactsScreen
import com.ogabassey.contactscleaner.ui.whatsapp.WhatsAppLinkScreen
import com.ogabassey.contactscleaner.ui.whatsapp.WhatsAppLinkState
import com.ogabassey.contactscleaner.ui.whatsapp.WhatsAppLinkViewModel
import com.ogabassey.contactscleaner.util.BackgroundOperationManager
import kotlinx.serialization.Serializable
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel

/**
 * Type-safe navigation routes using @Serializable (2026 KMP Best Practice).
 */
@Serializable object DashboardRoute
@Serializable data class ResultsRoute(val autoRescan: Boolean = false)
@Serializable object RecentActionsRoute
@Serializable object SafeListRoute
@Serializable object ReviewSensitiveRoute
@Serializable object PaywallRoute
@Serializable object DuplicateGroupsRoute
@Serializable object CrossAccountRoute
@Serializable object HistoryRoute
@Serializable object WhatsAppLinkRoute
@Serializable object WhatsAppContactsRoute
@Serializable object FeaturesDirectoryRoute
@Serializable object LimitedAccessRoute
@Serializable object DemoModeRoute
@Serializable data class CategoryDetailRoute(val typeName: String)

/**
 * Main navigation host for the app.
 * Uses type-safe navigation with @Serializable routes (2026 KMP Best Practice).
 */
@Composable
fun AppNavigation(
    navController: NavHostController = rememberNavController(),
    onOpenFeedback: () -> Unit = {}
) {
    val guest = LocalGuest.current
    val rootOperations = if (guest != null) {
        koinViewModel<CategoryViewModel>(key = "guest_root_operations").operations
    } else {
        BackgroundOperationManager
    }
    val navigateToPaywall: () -> Unit = {
        navController.navigate(PaywallRoute) {
            launchSingleTop = true
        }
    }

    ContactsCleanerTheme {
        Box(modifier = Modifier.fillMaxSize()) {
            NavHost(
                navController = navController,
                startDestination = DashboardRoute
            ) {
                composable<DashboardRoute> {
                    DashboardScreen(
                        onPreview = { navController.navigate(DemoModeRoute) },
                        onBilling = navigateToPaywall,
                        onOpenFeedback = onOpenFeedback,
                        onNavigateToResults = { navController.navigate(ResultsRoute()) },
                        onNavigateToRecentActions = { navController.navigate(RecentActionsRoute) },
                        onNavigateToSafeList = { navController.navigate(SafeListRoute) },
                        onNavigateToReviewSensitive = { navController.navigate(ReviewSensitiveRoute) },
                        onNavigateToLimitedAccess = { navController.navigate(LimitedAccessRoute) },
                        onNavigateToFeaturesDirectory = { navController.navigate(FeaturesDirectoryRoute) }
                    )
                }

                composable<ResultsRoute> { backStackEntry ->
                    val route: ResultsRoute = backStackEntry.toRoute()
                    ResultsScreen(
                        autoRescan = route.autoRescan,
                        onNavigateBack = { navController.popBackStack() },
                        onNavigateToDetail = { contactType ->
                            when (contactType) {
                                ContactType.SENSITIVE -> navController.navigate(ReviewSensitiveRoute)
                                ContactType.DUPLICATE -> navController.navigate(DuplicateGroupsRoute)
                                else -> navController.navigate(CategoryDetailRoute(contactType.name))
                            }
                        },
                        onNavigateToPaywall = navigateToPaywall,
                        onNavigateToHistory = { navController.navigate(HistoryRoute) },
                        onNavigateToWhatsAppLink = { navController.navigate(WhatsAppLinkRoute) },
                        onNavigateToWhatsAppContacts = { navController.navigate(WhatsAppContactsRoute) },
                        onNavigateToFeaturesDirectory = { navController.navigate(FeaturesDirectoryRoute) }
                    )
                }

                composable<FeaturesDirectoryRoute> {
                    val scanResultProvider: ScanResultProvider = koinInject()
                    val waVm = if (guest == null) koinViewModel<WhatsAppLinkViewModel>() else null
                    val lifecycleOwner = LocalLifecycleOwner.current
                    DisposableEffect(lifecycleOwner, waVm) {
                        val observer = LifecycleEventObserver { _, event ->
                            if (event == Lifecycle.Event.ON_RESUME) {
                                waVm?.checkConnectionStatus()
                            }
                        }
                        lifecycleOwner.lifecycle.addObserver(observer)
                        onDispose {
                            lifecycleOwner.lifecycle.removeObserver(observer)
                        }
                    }
                    val waConnected = if (guest != null) {
                        true
                    } else {
                        waVm?.state?.collectAsState()?.value == WhatsAppLinkState.Connected
                    }
                    FeaturesDirectoryScreen(
                        isWhatsAppConnected = waConnected,
                        onNavigateBack = { navController.popBackStack() },
                        onNavigateToResults = {
                            if (!navController.popBackStack<ResultsRoute>(inclusive = false)) {
                                if (guest == null && scanResultProvider.scanResult == null) {
                                    if (!navController.popBackStack<DashboardRoute>(inclusive = false)) {
                                        navController.navigate(DashboardRoute) {
                                            launchSingleTop = true
                                        }
                                    }
                                } else {
                                    navController.navigate(
                                        ResultsRoute(autoRescan = scanResultProvider.scanResult == null)
                                    ) {
                                        launchSingleTop = true
                                    }
                                }
                            }
                        },
                        onNavigateToWhatsAppContacts = { navController.navigate(WhatsAppContactsRoute) },
                        onNavigateToWhatsAppLink = {
                            if (guest == null) navController.navigate(WhatsAppLinkRoute)
                            else navController.navigate(WhatsAppContactsRoute)
                        },
                        onNavigateToSafeList = { navController.navigate(SafeListRoute) },
                        onNavigateToHistory = { navController.navigate(HistoryRoute) }
                    )
                }

                composable<WhatsAppLinkRoute> {
                    if (guest == null) WhatsAppLinkScreen(
                        onNavigateBack = { navController.popBackStack() },
                        onConnected = { navController.popBackStack() }
                    )
                }

                composable<WhatsAppContactsRoute> {
                    WhatsAppContactsScreen(
                        onNavigateBack = { navController.popBackStack() },
                        onNavigateToLink = { navController.navigate(WhatsAppLinkRoute) },
                        onNavigateToPaywall = navigateToPaywall
                    )
                }

                composable<HistoryRoute> {
                    RecentActionsScreen(
                        onNavigateBack = { navController.popBackStack() }
                    )
                }

                composable<CategoryDetailRoute> { backStackEntry ->
                    val route: CategoryDetailRoute = backStackEntry.toRoute()
                    val contactType = try {
                        ContactType.valueOf(route.typeName)
                    } catch (e: Exception) {
                        return@composable
                    }
                    CategoryDetailScreen(
                        type = contactType,
                        onNavigateBack = { navController.popBackStack() },
                        onNavigateToPaywall = navigateToPaywall,
                        onNavigateToResultsWithRescan = {
                            navController.navigate(ResultsRoute(autoRescan = true)) {
                                popUpTo(DashboardRoute) // Clear stack back to dashboard
                                launchSingleTop = true
                            }
                        }
                    )
                }

                composable<RecentActionsRoute> {
                    RecentActionsScreen(
                        onNavigateBack = { navController.popBackStack() }
                    )
                }

                composable<SafeListRoute> {
                    SafeListScreen(
                        onNavigateBack = { navController.popBackStack() }
                    )
                }

                composable<ReviewSensitiveRoute> {
                    SensitiveReviewScreen(
                        onNavigateBack = { navController.popBackStack() },
                        onNavigateToSafeList = { navController.navigate(SafeListRoute) }
                    )
                }

                composable<PaywallRoute> { backStackEntry ->
                    val dismissPaywall = {
                        if (backStackEntry.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                            navController.currentBackStackEntry?.id == backStackEntry.id
                        ) {
                            navController.popBackStack()
                        }
                    }
                    PaywallScreen(
                        onDismiss = dismissPaywall
                    )
                }

                composable<DuplicateGroupsRoute> {
                    DuplicateSubGroupsScreen(
                        onNavigateBack = { navController.popBackStack() },
                        onNavigateToDetail = { contactType ->
                            if (contactType == ContactType.DUP_CROSS_ACCOUNT) {
                                navController.navigate(CrossAccountRoute)
                            } else {
                                navController.navigate(CategoryDetailRoute(contactType.name))
                            }
                        }
                    )
                }

                composable<CrossAccountRoute> {
                    CrossAccountDetailScreen(
                        onNavigateBack = { navController.popBackStack() },
                        onNavigateToPaywall = navigateToPaywall
                    )
                }

                composable<LimitedAccessRoute> {
                    // 2026 Fix: Removed unused onPickContacts parameter
                    LimitedAccessScreen(
                        onDemoMode = {
                            navController.navigate(DemoModeRoute) {
                                popUpTo(LimitedAccessRoute) { inclusive = true }
                            }
                        },
                        onOpenSettings = {
                            // 2026 Best Practice: Do NOT pop the back stack when opening settings.
                            // The screen must remain visible so that:
                            // 1. User returns to the same context after changing settings
                            // 2. Permission state is automatically re-evaluated on resume
                            // 3. App can react to permission changes (e.g., navigate to Dashboard if granted)
                            // The actual settings opening is handled by permissionState.openSettings()
                        }
                    )
                }

                composable<DemoModeRoute> {
                    if (guest == null) {
                        GuestSessionScreen(
                            exit = { navController.popBackStack() },
                            onOpenFeedback = onOpenFeedback
                        )
                    }
                }
            }

            BackgroundOperationOverlay(
                operations = rootOperations,
                onRescan = {
                    navController.navigate(ResultsRoute(autoRescan = true)) {
                        popUpTo(DashboardRoute)
                        launchSingleTop = true
                    }
                }
            )
        }
    }
}

@Composable
private fun PlaceholderScreen(title: String, onBack: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            color = PrimaryNeon
        )
        Spacer(modifier = Modifier.height(16.dp))
        Button(onClick = onBack) {
            Text("Go Back")
        }
    }
}
