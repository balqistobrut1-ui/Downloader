package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.data.model.DownloadStatus
import com.example.data.model.ThemeMode
import com.example.ui.MainViewModel
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.ClipFetchTheme

const val ROUTE_HOME = "home"
const val ROUTE_LIBRARY = "library"
const val ROUTE_SETTINGS = "settings"

private data class NavDestinationItem(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleShareIntent(intent)

        setContent {
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            val darkTheme = when (settings.themeMode) {
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
            }

            ClipFetchTheme(darkTheme = darkTheme) {
                ClipFetchApp(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
            if (!sharedText.isNullOrBlank()) {
                viewModel.handleIncomingShare(sharedText)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClipFetchApp(viewModel: MainViewModel) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: ROUTE_HOME

    val homeState by viewModel.homeState.collectAsStateWithLifecycle()
    val downloads by viewModel.downloads.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()

    val activeDownloads = remember(downloads) {
        downloads.filter {
            it.status == DownloadStatus.DOWNLOADING.name ||
                it.status == DownloadStatus.QUEUED.name ||
                it.status == DownloadStatus.EXTRACTING_AUDIO.name ||
                it.status == DownloadStatus.BUILDING_LIVE_PHOTO.name ||
                it.status == DownloadStatus.MUXING_VIDEO.name
        }
    }

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(homeState.snackbarMessage) {
        val msg = homeState.snackbarMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.consumeSnackbar()
        }
    }

    val navItems = remember {
        listOf(
            NavDestinationItem(
                route = ROUTE_HOME,
                labelRes = R.string.nav_home,
                selectedIcon = Icons.Filled.Download,
                unselectedIcon = Icons.Outlined.Download,
                testTag = "nav_home"
            ),
            NavDestinationItem(
                route = ROUTE_LIBRARY,
                labelRes = R.string.nav_library,
                selectedIcon = Icons.Filled.Folder,
                unselectedIcon = Icons.Outlined.Folder,
                testTag = "nav_library"
            ),
            NavDestinationItem(
                route = ROUTE_SETTINGS,
                labelRes = R.string.nav_settings,
                selectedIcon = Icons.Filled.Settings,
                unselectedIcon = Icons.Outlined.Settings,
                testTag = "nav_settings"
            )
        )
    }

    val navigateTo: (String) -> Unit = { route ->
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background
                    ),
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.img_launcher_symbol),
                                contentDescription = stringResource(R.string.app_name),
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(RoundedCornerShape(9.dp))
                            )
                            Text(
                                text = stringResource(R.string.app_name),
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                        }
                    }
                )
            },
            bottomBar = {
                if (!useRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        navItems.forEach { item ->
                            val selected = currentRoute == item.route
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateTo(item.route) },
                                modifier = Modifier.testTag(item.testTag),
                                icon = {
                                    NavTabIcon(
                                        item = item,
                                        selected = selected,
                                        activeCount = activeDownloads.size
                                    )
                                },
                                label = { Text(stringResource(item.labelRes)) }
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        navItems.forEach { item ->
                            val selected = currentRoute == item.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTo(item.route) },
                                modifier = Modifier.testTag(item.testTag),
                                icon = {
                                    NavTabIcon(
                                        item = item,
                                        selected = selected,
                                        activeCount = activeDownloads.size
                                    )
                                },
                                label = { Text(stringResource(item.labelRes)) }
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f)) {
                    NavHost(
                        navController = navController,
                        startDestination = ROUTE_HOME
                    ) {
                        composable(ROUTE_HOME) {
                            HomeScreen(
                                uiState = homeState,
                                activeDownloads = activeDownloads,
                                onLinkChanged = viewModel::onLinkChanged,
                                onClearLink = viewModel::clearLink,
                                onPasteAndAnalyze = viewModel::pasteAndAnalyze,
                                onAnalyzeClick = { viewModel.analyzeLink() },
                                onQuickFastDownload = viewModel::quickFastDownload,
                                onSelectFormat = viewModel::selectFormat,
                                onSelectQuality = viewModel::selectQuality,
                                onStartDownload = viewModel::startSelectedDownload,
                                onDownloadAllImages = viewModel::downloadAllImages,
                                onCancelDownload = viewModel::cancelDownload,
                                onNavigateToLibrary = { navigateTo(ROUTE_LIBRARY) }
                            )
                        }
                        composable(ROUTE_LIBRARY) {
                            LibraryScreen(
                                downloads = downloads,
                                onCancelDownload = viewModel::cancelDownload,
                                onDeleteItem = viewModel::deleteHistoryItem,
                                onClearFinished = viewModel::clearFinishedHistory,
                                onGoToDownload = { navigateTo(ROUTE_HOME) }
                            )
                        }
                        composable(ROUTE_SETTINGS) {
                            SettingsScreen(
                                settings = settings,
                                onUpdateDefaultFormat = viewModel::updateDefaultFormat,
                                onUpdatePreferHd = viewModel::updatePreferHdNoWatermark,
                                onUpdateMultiThread = viewModel::updateMultiThread,
                                onUpdateThreadCount = viewModel::updateThreadCount,
                                onUpdateAutoPaste = viewModel::updateAutoPaste,
                                onUpdateCobaltUrl = viewModel::updateCustomCobaltUrl,
                                onUpdateThemeMode = viewModel::updateThemeMode
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NavTabIcon(
    item: NavDestinationItem,
    selected: Boolean,
    activeCount: Int
) {
    val icon = if (selected) item.selectedIcon else item.unselectedIcon
    if (item.route == ROUTE_LIBRARY && activeCount > 0) {
        BadgedBox(
            badge = {
                Badge {
                    Text(activeCount.toString())
                }
            }
        ) {
            Icon(imageVector = icon, contentDescription = stringResource(item.labelRes))
        }
    } else {
        Icon(imageVector = icon, contentDescription = stringResource(item.labelRes))
    }
}
