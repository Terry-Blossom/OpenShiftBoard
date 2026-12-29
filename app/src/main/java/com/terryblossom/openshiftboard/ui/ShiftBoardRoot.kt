package com.terryblossom.openshiftboard.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController

object Routes {
    const val CALENDAR = "calendar"
    const val SALARY = "salary"
    const val SETTINGS = "settings"
    const val WORKPLACES = "workplaces"
    const val SYNC_DESIGN = "sync_design"
}

private data class BottomTab(
    val route: String,
    val label: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
)

@Composable
fun ShiftBoardRoot(viewModel: ShiftBoardViewModel = viewModel()) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: Routes.CALENDAR

    val tabs = listOf(
        BottomTab(Routes.CALENDAR, "カレンダー", Icons.Filled.CalendarMonth),
        BottomTab(Routes.SALARY, "給与", Icons.Filled.Payments),
        BottomTab(Routes.SETTINGS, "設定", Icons.Filled.Settings),
    )
    val showBottomBar = tabs.any { it.route == currentRoute }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (showBottomBar) {
                NavigationBar {
                    tabs.forEach { tab ->
                        NavigationBarItem(
                            selected = currentRoute == tab.route,
                            onClick = {
                                if (currentRoute != tab.route) {
                                    navController.navigate(tab.route) {
                                        popUpTo(Routes.CALENDAR) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                }
                            },
                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label) },
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = Routes.CALENDAR,
            modifier = Modifier.padding(innerPadding),
        ) {
            composable(Routes.CALENDAR) {
                CalendarScreen(
                    viewModel = viewModel,
                    onOpenWorkplaces = { navController.navigate(Routes.WORKPLACES) },
                )
            }
            composable(Routes.SALARY) {
                SalaryScreen(viewModel = viewModel)
            }
            composable(Routes.SETTINGS) {
                SettingsScreen(
                    viewModel = viewModel,
                    onOpenWorkplaces = { navController.navigate(Routes.WORKPLACES) },
                    onOpenSyncDesign = { navController.navigate(Routes.SYNC_DESIGN) },
                )
            }
            composable(Routes.WORKPLACES) {
                WorkplacesScreen(
                    viewModel = viewModel,
                    onBack = { navController.popBackStack() },
                )
            }
            composable(Routes.SYNC_DESIGN) {
                SyncDesignScreen(onBack = { navController.popBackStack() })
            }
        }
    }
}
