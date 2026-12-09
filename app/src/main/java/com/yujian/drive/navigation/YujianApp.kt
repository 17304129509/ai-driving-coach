package com.yujian.drive.navigation

import com.yujian.core.domain.model.TripSource

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Today
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.yujian.core.domain.model.HabitType
import com.yujian.drive.data.AppContainer
import com.yujian.drive.ui.components.BottomHairline
import com.yujian.drive.ui.components.BrandMark
import com.yujian.drive.ui.screens.about.AboutScreen
import com.yujian.drive.ui.screens.demo.DemoScreen
import com.yujian.drive.ui.screens.habits.HabitDetailScreen
import com.yujian.drive.ui.screens.habits.HabitsScreen
import com.yujian.drive.ui.screens.home.HomeScreen
import com.yujian.drive.ui.screens.onboarding.OnboardingScreen
import com.yujian.drive.ui.screens.privacy.PrivacyScreen
import com.yujian.drive.ui.screens.record.RecordScreen
import com.yujian.drive.ui.screens.report.ReportScreen
import com.yujian.drive.ui.screens.settings.SettingsScreen
import com.yujian.drive.ui.screens.trip.TripDetailScreen
import com.yujian.drive.ui.theme.LocalYujianPalette

private data class TabItem(
    val route: String,
    val label: String,
    val icon: ImageVector,
)

@Composable
fun YujianApp(
    container: AppContainer,
    initialTripId: String? = null,
    onInitialTripConsumed: () -> Unit = {},
) {
    val navController = rememberNavController()
    val palette = LocalYujianPalette.current
    val settings by container.settingsRepository.settings.collectAsStateWithLifecycle(initialValue = null)
    var startDestination by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(settings) {
        if (startDestination == null && settings != null) {
            startDestination = if (settings!!.onboardingDone) Routes.HOME else Routes.ONBOARDING
        }
    }

    LaunchedEffect(startDestination, initialTripId, settings?.onboardingDone) {
        val start = startDestination ?: return@LaunchedEffect
        if (initialTripId != null && settings?.onboardingDone == true) {
            navController.navigate(Routes.trip(initialTripId)) { launchSingleTop = true }
            onInitialTripConsumed()
        } else if (initialTripId != null && start == Routes.HOME) {
            navController.navigate(Routes.trip(initialTripId)) { launchSingleTop = true }
            onInitialTripConsumed()
        }
    }

    if (startDestination == null) {
        SplashScreen()
        return
    }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val tabs = listOf(
        TabItem(Routes.HOME, "今日", Icons.Rounded.Today),
        TabItem(Routes.HABITS, "习惯", Icons.Rounded.Insights),
        TabItem(Routes.REPORT, "周报", Icons.Rounded.CalendarMonth),
        TabItem(Routes.SETTINGS, "我的", Icons.Rounded.Person),
    )
    val showBottomBar = currentRoute in tabs.map { it.route }

    fun navigateTab(route: String) {
        if (route == currentRoute) return
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    Scaffold(
        containerColor = palette.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (showBottomBar) {
                YujianBottomBar(
                    tabs = tabs,
                    currentRoute = currentRoute,
                    onSelect = ::navigateTab,
                )
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = startDestination!!,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            composable(Routes.ONBOARDING) {
                OnboardingScreen(container) {
                    navController.navigate(Routes.HOME) {
                        popUpTo(Routes.ONBOARDING) { inclusive = true }
                    }
                }
            }
            composable(Routes.HOME) {
                HomeScreen(
                    container = container,
                    onOpenSettings = { navigateTab(Routes.SETTINGS) },
                    onOpenRecord = { navController.navigate(Routes.RECORD) },
                    onOpenTrip = { navController.navigate(Routes.trip(it)) },
                    onOpenDemo = { navController.navigate(Routes.DEMO) },
                    onOpenReport = { navigateTab(Routes.REPORT) },
                )
            }
            composable(Routes.RECORD) {
                RecordScreen(
                    container = container,
                    onFinished = { tripId ->
                        navController.navigate(Routes.trip(tripId)) {
                            popUpTo(Routes.HOME)
                        }
                    },
                    onBack = { navController.popBackStack() },
                )
            }
            composable(
                route = Routes.TRIP,
                arguments = listOf(navArgument("tripId") { type = NavType.StringType }),
            ) { entry ->
                val tripId = entry.arguments?.getString("tripId")
                if (tripId != null) {
                    TripDetailScreen(
                        container = container,
                        tripId = tripId,
                        onBack = { navController.popBackStack() },
                    )
                }
            }
            composable(Routes.HABITS) {
                HabitsScreen(
                    container = container,
                    onOpenHabit = { type, source -> navController.navigate(Routes.habit(type, source)) },
                )
            }
            composable(
                route = Routes.HABIT,
                arguments = listOf(
                    navArgument("habitType") { type = NavType.StringType },
                    navArgument("source") { type = NavType.StringType },
                ),
            ) { entry ->
                val type = entry.arguments?.getString("habitType")
                    ?.let { runCatching { HabitType.valueOf(it) }.getOrNull() }
                if (type != null) {
                    HabitDetailScreen(
                        container = container,
                        type = type,
                        source = entry.arguments?.getString("source")?.let(TripSource::valueOf) ?: TripSource.REAL,
                        onBack = { navController.popBackStack() },
                    )
                }
            }
            composable(Routes.REPORT) {
                ReportScreen(container)
            }
            composable(Routes.SETTINGS) {
                SettingsScreen(
                    container = container,
                    onBack = null,
                    onOpenPrivacy = { navController.navigate(Routes.PRIVACY) },
                    onOpenAbout = { navController.navigate(Routes.ABOUT) },
                )
            }
            composable(Routes.DEMO) {
                DemoScreen(
                    container = container,
                    onBack = { navController.popBackStack() },
                    onStarted = {
                        navController.navigate(Routes.RECORD) {
                            launchSingleTop = true
                        }
                    },
                )
            }
            composable(Routes.PRIVACY) {
                PrivacyScreen(
                    onBack = { navController.popBackStack() },
                    onOpenSettings = {
                        navController.navigate(Routes.SETTINGS) {
                            popUpTo(Routes.SETTINGS) { inclusive = true }
                            launchSingleTop = true
                        }
                    },
                )
            }
            composable(Routes.ABOUT) {
                AboutScreen(onBack = { navController.popBackStack() })
            }
        }
    }
}

@Composable
private fun YujianBottomBar(
    tabs: List<TabItem>,
    currentRoute: String?,
    onSelect: (String) -> Unit,
) {
    val palette = LocalYujianPalette.current
    Column(
        Modifier
            .fillMaxWidth()
            .background(palette.surface)
            .navigationBarsPadding(),
    ) {
        BottomHairline()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEach { tab ->
                val selected = currentRoute == tab.route
                Column(
                    modifier = Modifier
                        .width(68.dp)
                        .clip(CircleShape)
                        .clickable { onSelect(tab.route) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 44.dp, height = 26.dp)
                            .clip(CircleShape)
                            .background(if (selected) palette.accentSoft else androidx.compose.ui.graphics.Color.Transparent),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = tab.icon,
                            contentDescription = tab.label,
                            tint = if (selected) palette.accent else palette.textTertiary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = tab.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (selected) palette.accent else palette.textTertiary,
                    )
                }
            }
        }
    }
}

@Composable
private fun SplashScreen() {
    val palette = LocalYujianPalette.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .statusBarsPadding(),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            BrandMark(Modifier.size(52.dp))
            Spacer(Modifier.height(16.dp))
            Text(
                text = "驭见",
                style = MaterialTheme.typography.headlineMedium,
                color = palette.textPrimary,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "少说一句，改掉一个习惯。",
                style = MaterialTheme.typography.labelSmall,
                color = palette.textTertiary,
            )
        }
    }
}
