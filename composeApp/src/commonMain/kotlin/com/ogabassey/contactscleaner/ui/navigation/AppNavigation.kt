package com.ogabassey.contactscleaner.ui.navigation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.BasicText
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.ogabassey.contactscleaner.domain.model.ContactType
import com.ogabassey.contactscleaner.ui.dashboard.DashboardScreen
import com.ogabassey.contactscleaner.ui.history.RecentActionsScreen
import com.ogabassey.contactscleaner.ui.paywall.PaywallScreen
import com.ogabassey.contactscleaner.ui.results.ResultsScreen
import com.ogabassey.contactscleaner.ui.theme.PrimaryNeon
import com.ogabassey.contactscleaner.ui.theme.ContactsCleanerTheme
import com.ogabassey.contactscleaner.ui.tools.SensitiveReviewScreen
import com.ogabassey.contactscleaner.ui.settings.SafeListScreen
import com.ogabassey.contactscleaner.ui.category.CategoryDetailScreen
import com.ogabassey.contactscleaner.ui.duplicates.DuplicateSubGroupsScreen
import com.ogabassey.contactscleaner.ui.duplicates.CrossAccountDetailScreen
import com.ogabassey.contactscleaner.ui.features.FeaturesDirectoryScreen
import com.ogabassey.contactscleaner.ui.whatsapp.WhatsAppLinkScreen
import com.ogabassey.contactscleaner.ui.whatsapp.WhatsAppLinkState
import com.ogabassey.contactscleaner.ui.whatsapp.WhatsAppLinkViewModel
import com.ogabassey.contactscleaner.ui.whatsapp.WhatsAppContactsScreen
import com.ogabassey.contactscleaner.ui.limitedaccess.LimitedAccessScreen
import androidx.compose.runtime.collectAsState
import kotlinx.serialization.Serializable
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
    navController: NavHostController = rememberNavController()
) {
    val guest = LocalGuest.current
    ContactsCleanerTheme {
        NavHost(
            navController = navController,
            startDestination = DashboardRoute
        ) {
            composable<DashboardRoute> {
                DashboardScreen(
                    onPreview = { navController.navigate(DemoModeRoute) },
                    onBilling = { navController.navigate(PaywallRoute) },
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
                    onNavigateToPaywall = { navController.navigate(PaywallRoute) },
                    onNavigateToHistory = { navController.navigate(HistoryRoute) },
                    onNavigateToWhatsAppLink = { navController.navigate(WhatsAppLinkRoute) },
                    onNavigateToWhatsAppContacts = { navController.navigate(WhatsAppContactsRoute) },
                    onNavigateToFeaturesDirectory = { navController.navigate(FeaturesDirectoryRoute) }
                )
            }

            composable<FeaturesDirectoryRoute> {
                val waVm = if (guest == null) koinViewModel<WhatsAppLinkViewModel>() else null
                val waConnected = if (guest != null) {
                    true
                } else {
                    waVm?.state?.collectAsState()?.value == WhatsAppLinkState.Connected
                }
                FeaturesDirectoryScreen(
                    isWhatsAppConnected = waConnected,
                    onNavigateBack = { navController.popBackStack() },
                    onNavigateToResults = { navController.navigate(ResultsRoute()) },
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
                    onNavigateToPaywall = { navController.navigate(PaywallRoute) }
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
                    onNavigateToPaywall = { navController.navigate(PaywallRoute) },
                    onNavigateToResultsWithRescan = { 
                        navController.navigate(ResultsRoute(autoRescan = true)) {
                            popUpTo(DashboardRoute) // Clear stack back to dashboard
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

            composable<PaywallRoute> {
                PaywallScreen(
                    onDismiss = { navController.popBackStack() }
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
                    onNavigateToPaywall = { navController.navigate(PaywallRoute) }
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
                if (guest == null) GuestSessionScreen { navController.popBackStack() }
            }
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
