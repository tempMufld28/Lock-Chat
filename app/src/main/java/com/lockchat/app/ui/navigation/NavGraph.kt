package com.lockchat.app.ui.navigation

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.lockchat.app.ui.screens.addcontact.AddContactScreen
import com.lockchat.app.ui.screens.chatdetail.ChatDetailScreen
import com.lockchat.app.ui.screens.chats.BottomNavBar
import com.lockchat.app.ui.screens.chats.ChatsScreen
import com.lockchat.app.ui.screens.chats.ChatsViewModel
import com.lockchat.app.ui.screens.diagnostico.DiagnosticoScreen
import com.lockchat.app.ui.screens.onboarding.OnboardingScreen
import com.lockchat.app.ui.screens.onboarding.OnboardingViewModel
import com.lockchat.app.ui.screens.ping.PingScreen
import com.lockchat.app.ui.screens.profile.ProfileScreen
import com.lockchat.app.ui.screens.solicitudes.SolicitudesScreen
import com.lockchat.app.ui.theme.LockChatTheme

object Routes {
    const val ONBOARDING   = "onboarding"
    const val CHATS        = "chats"
    const val CHAT_DETAIL  = "chat/{contactId}"
    const val PING         = "ping"
    const val PROFILE      = "profile"
    const val ADD_CONTACT  = "add_contact"
    const val SOLICITUDES  = "solicitudes"
    const val DIAGNOSTICO  = "diagnostico"

    fun chatDetail(contactId: String) = "chat/$contactId"
}

@Composable
fun LockChatNavGraph(
    navController: NavHostController = rememberNavController(),
    modifier: Modifier = Modifier,
    pendingContactId: String? = null,
    onPendingContactHandled: () -> Unit = {}
) {
    val onboardingVm: OnboardingViewModel = hiltViewModel()
    val startDestination = try {
        if (onboardingVm.hasIdentity()) Routes.CHATS else Routes.ONBOARDING
    } catch (_: Exception) {
        Routes.ONBOARDING
    }

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route
    val showBottomBar = currentRoute in setOf(Routes.CHATS, Routes.PING, Routes.PROFILE)

    val chatsVm: ChatsViewModel = hiltViewModel()
    val chatsState by chatsVm.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(pendingContactId) {
        if (!pendingContactId.isNullOrBlank() && onboardingVm.hasIdentity()) {
            navController.navigate(Routes.chatDetail(pendingContactId)) {
                launchSingleTop = true
            }
            onPendingContactHandled()
        }
    }

    fun navigateTopLevel(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    Scaffold(
        modifier = modifier,
        containerColor = LockChatTheme.colors.background,
        bottomBar = {
            if (showBottomBar) {
                BottomNavBar(
                    currentRoute   = currentRoute ?: Routes.CHATS,
                    unreadCount    = chatsState.totalUnread,
                    onChatsClick   = { navigateTopLevel(Routes.CHATS) },
                    onPingClick    = { navigateTopLevel(Routes.PING) },
                    onProfileClick = { navigateTopLevel(Routes.PROFILE) }
                )
            }
        }
    ) { innerPadding ->
        NavHost(
            navController    = navController,
            startDestination = startDestination,
            modifier         = Modifier.padding(innerPadding)
        ) {
            composable(Routes.ONBOARDING) {
                OnboardingScreen(
                    onIdentityCreated = {
                        navController.navigate(Routes.CHATS) {
                            popUpTo(Routes.ONBOARDING) { inclusive = true }
                        }
                    }
                )
            }

            composable(Routes.CHATS) {
                ChatsScreen(
                    viewModel               = chatsVm,
                    onChatClick             = { contactId -> navController.navigate(Routes.chatDetail(contactId)) },
                    onNavigateToPing        = { navigateTopLevel(Routes.PING) },
                    onNavigateToProfile     = { navigateTopLevel(Routes.PROFILE) },
                    onNavigateToAddContact  = { navController.navigate(Routes.ADD_CONTACT) },
                    onNavigateToSolicitudes = { navController.navigate(Routes.SOLICITUDES) },
                    onNavigateToDiagnostico = { navController.navigate(Routes.DIAGNOSTICO) },
                    showBottomBar           = false
                )
            }

            composable(
                route     = Routes.CHAT_DETAIL,
                arguments = listOf(navArgument("contactId") { type = NavType.StringType })
            ) { backStackEntry ->
                val contactId = backStackEntry.arguments?.getString("contactId") ?: ""
                ChatDetailScreen(
                    contactId      = contactId,
                    onNavigateBack = { navController.popBackStack() }
                )
            }

            composable(Routes.PING) {
                PingScreen(
                    onNavigateBack = { navigateTopLevel(Routes.CHATS) }
                )
            }

            composable(Routes.PROFILE) {
                ProfileScreen(
                    onNavigateToAddContact  = { navController.navigate(Routes.ADD_CONTACT) },
                    onNavigateToDiagnostico = { navController.navigate(Routes.DIAGNOSTICO) },
                    onNavigateBack          = { navigateTopLevel(Routes.CHATS) }
                )
            }

            composable(Routes.ADD_CONTACT) {
                AddContactScreen(
                    onContactAdded = { navController.popBackStack() },
                    onNavigateBack = { navController.popBackStack() }
                )
            }

            composable(Routes.SOLICITUDES) {
                SolicitudesScreen(
                    onNavigateBack = { navController.popBackStack() }
                )
            }

            composable(Routes.DIAGNOSTICO) {
                DiagnosticoScreen(
                    onNavigateBack = { navController.popBackStack() }
                )
            }
        }
    }
}
