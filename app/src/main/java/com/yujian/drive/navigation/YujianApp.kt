package com.yujian.drive.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Today
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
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
import com.yujian.core.domain.model.TripSource
import com.yujian.drive.data.AppContainer
import com.yujian.drive.session.SessionPhase
import com.yujian.drive.ui.components.BottomHairline
import com.yujian.drive.ui.components.BrandMark
import com.yujian.drive.ui.screens.about.AboutScreen
import com.yujian.drive.ui.screens.demo.DemoScreen
import com.yujian.drive.ui.screens.habits.HabitDetailScreen
import com.yujian.drive.ui.screens.habits.HabitsScreen
import com.yujian.drive.ui.screens.help.HelpScreen
import com.yujian.drive.ui.screens.home.HomeScreen
import com.yujian.drive.ui.screens.onboarding.OnboardingScreen
import com.yujian.drive.ui.screens.privacy.PrivacyScreen
import com.yujian.drive.ui.screens.profile.ProfileScreen
import com.yujian.drive.ui.screens.record.RecordScreen
import com.yujian.drive.ui.screens.report.ReportScreen
import com.yujian.drive.ui.screens.start.StartDriveScreen
import com.yujian.drive.ui.screens.trip.TripDetailScreen
import com.yujian.drive.ui.screens.trips.TripListScreen
import com.yujian.drive.ui.theme.LocalYujianPalette

private data class TabItem(
    val route: String,
    val label: String,
    val icon: ImageVector,
)

private val appTabs = listOf(
    TabItem(Routes.HOME, "概览", Icons.Rounded.Today),
    TabItem(Routes.TRIPS, "行程", Icons.Rounded.Route),
    TabItem(Routes.HABITS, "习惯", Icons.Rounded.Insights),
    TabItem(Routes.REPORT, "周报", Icons.Rounded.CalendarMonth),
    TabItem(Routes.PROFILE, "我的", Icons.Rounded.Person),
)

@Composable
fun YujianApp(
    container: AppContainer,
    initialTripId: String? = null,
    onInitialTripConsumed: () -> Unit = {},
) {
    val settings by container.settingsRepository.settings.collectAsStateWithLifecycle(initialValue = null)
    val loadedSettings = settings
    if (loadedSettings == null) {
        SplashScreen()
        return
    }

    if (!loadedSettings.onboardingDone) {
        // Onboarding keeps its own controller. Once onboardingDone flips true this
        // branch leaves and the main shell starts at HOME.
        key(Routes.ONBOARDING) {
            YujianNavHost(
                container = container,
                startDestination = Routes.ONBOARDING,
                initialTripId = null,
                onInitialTripConsumed = {},
            )
        }
        return
    }

    MainNavigation(
        container = container,
        activeDriverId = loadedSettings.activeDriverId,
        initialTripId = initialTripId,
        onInitialTripConsumed = onInitialTripConsumed,
    )
}

/**
 * The main shell is recreated for every active driver. A new NavController means no
 * old filters, scroll positions, trip details or profile pages can survive a switch.
 * The first controller starts at HOME; every later driver key starts at PROFILE.
 */
@Composable
private fun MainNavigation(
    container: AppContainer,
    activeDriverId: String,
    initialTripId: String?,
    onInitialTripConsumed: () -> Unit,
) {
    var lastDriverId by rememberSaveable { mutableStateOf(activeDriverId) }
    var driverHasChanged by rememberSaveable { mutableStateOf(false) }
    val driverJustChanged = activeDriverId != lastDriverId
    val startDestination = if (driverHasChanged || driverJustChanged) Routes.PROFILE else Routes.HOME

    SideEffect {
        if (driverJustChanged) {
            lastDriverId = activeDriverId
            driverHasChanged = true
        }
    }

    key(activeDriverId) {
        YujianNavHost(
            container = container,
            startDestination = startDestination,
            initialTripId = initialTripId,
            onInitialTripConsumed = onInitialTripConsumed,
            openNewProfileForm = activeDriverId.isBlank(),
        )
    }
}

@Composable
private fun YujianNavHost(
    container: AppContainer,
    startDestination: String,
    initialTripId: String?,
    onInitialTripConsumed: () -> Unit,
    openNewProfileForm: Boolean = false,
) {
    val navController = rememberNavController()
    val palette = LocalYujianPalette.current
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val sessionPhase by container.sessionStore.phase.collectAsStateWithLifecycle()
    val showBottomBar = sessionPhase == SessionPhase.IDLE && appTabs.any { it.route == currentRoute }

    LaunchedEffect(initialTripId) {
        if (initialTripId != null) {
            navController.navigate(Routes.trip(initialTripId)) { launchSingleTop = true }
            onInitialTripConsumed()
        }
    }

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
                    tabs = appTabs,
                    currentRoute = currentRoute,
                    onSelect = ::navigateTab,
                )
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = startDestination,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            composable(Routes.ONBOARDING) {
                OnboardingScreen(container) {
                    // The settings flow observes onboardingDone and switches to the
                    // main shell with a fresh controller.
                }
            }
            composable(Routes.HOME) {
                HomeScreen(
                    container = container,
                    onOpenStartDrive = { navController.navigate(Routes.START_DRIVE) },
                    onOpenReport = { navigateTab(Routes.REPORT) },
                    onOpenProfile = { navigateTab(Routes.PROFILE) },
                    onOpenRecord = {
                        navController.navigate(Routes.RECORD) { launchSingleTop = true }
                    },
                )
            }
            composable(Routes.TRIPS) {
                TripListScreen(
                    container = container,
                    onOpenTrip = { navController.navigate(Routes.trip(it)) },
                    onOpenProfile = { navigateTab(Routes.PROFILE) },
                )
            }
            composable(Routes.START_DRIVE) {
                StartDriveScreen(
                    container = container,
                    onOpenRecord = {
                        navController.navigate(Routes.RECORD) { launchSingleTop = true }
                    },
                    onOpenDemo = { navController.navigate(Routes.DEMO) },
                    onOpenTrip = { navController.navigate(Routes.trip(it)) },
                    onOpenProfile = {
                        navController.navigate(Routes.PROFILE) {
                            popUpTo(Routes.START_DRIVE) { inclusive = true }
                            launchSingleTop = true
                        }
                    },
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
                arguments = listOf(
                    navArgument("tripId") { type = NavType.StringType },
                    navArgument("eventId") {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = null
                    },
                ),
            ) { entry ->
                val tripId = entry.arguments?.getString("tripId")
                if (tripId != null) {
                    TripDetailScreen(
                        container = container,
                        tripId = tripId,
                        initialEventId = entry.arguments?.getString("eventId"),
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
                ReportScreen(
                    container = container,
                    onOpenTripEvent = { tripId, eventId ->
                        navController.navigate(Routes.trip(tripId, eventId))
                    },
                )
            }
            composable(Routes.PROFILE) {
                ProfileScreen(
                    container = container,
                    onOpenPrivacy = { navController.navigate(Routes.PRIVACY) },
                    onOpenAbout = { navController.navigate(Routes.ABOUT) },
                    onOpenHelp = { navController.navigate(Routes.HELP) },
                    openNewProfileForm = openNewProfileForm,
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
                        if (!navController.popBackStack(Routes.PROFILE, inclusive = false)) {
                            navigateTab(Routes.PROFILE)
                        }
                    },
                )
            }
            composable(Routes.ABOUT) {
                AboutScreen(onBack = { navController.popBackStack() })
            }
            composable(Routes.HELP) {
                HelpScreen(
                    onBack = { navController.popBackStack() },
                    onOpenPrivacy = { navController.navigate(Routes.PRIVACY) },
                    onOpenAbout = { navController.navigate(Routes.ABOUT) },
                )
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
                        .weight(1f)
                        .fillMaxHeight()
                        .selectable(
                            selected = selected,
                            onClick = { onSelect(tab.route) },
                            role = Role.Tab,
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 44.dp, height = 26.dp)
                            .clip(CircleShape)
                            .background(if (selected) palette.accentSoft else Color.Transparent),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = tab.icon,
                            contentDescription = null,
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
        }
    }
}
