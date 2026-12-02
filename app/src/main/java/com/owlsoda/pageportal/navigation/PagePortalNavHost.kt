package com.owlsoda.pageportal.navigation

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.animation.*
import androidx.compose.runtime.*
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.owlsoda.pageportal.features.auth.LoginScreen
import com.owlsoda.pageportal.features.book.BookDetailScreen
import com.owlsoda.pageportal.features.library.LibraryScreen
import com.owlsoda.pageportal.features.player.AudiobookPlayerScreen
import com.owlsoda.pageportal.features.reader.ReaderScreen
import com.owlsoda.pageportal.ui.theme.LocalSharedTransitionScope
import com.owlsoda.pageportal.ui.theme.LocalNavAnimatedVisibilityScope
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.ui.graphics.Color
import java.net.URLDecoder
import java.net.URLEncoder
import androidx.compose.ui.res.painterResource
import com.owlsoda.pageportal.R
import com.owlsoda.pageportal.ui.theme.PagePortalPurple

sealed class Screen(val route: String) {
    object Login : Screen("login?addAccount={addAccount}") {
        fun createRoute(addAccount: Boolean = false) = "login?addAccount=$addAccount"
    }
    object Library : Screen("library")
    object BookDetail : Screen("book/{bookId}") {
        fun createRoute(bookId: String) = "book/$bookId"
    }
    object AudiobookPlayer : Screen("player/{bookId}") {
        fun createRoute(bookId: String) = "player/$bookId"
    }
    object Reader : Screen("reader/{bookId}?isReadAloud={isReadAloud}") {
        fun createRoute(bookId: String, isReadAloud: Boolean = false) = 
            "reader/$bookId?isReadAloud=$isReadAloud"
    }
    object WebReader : Screen("web_reader?url={url}") {
        fun createRoute(url: String): String {
            val encodedUrl = URLEncoder.encode(url, "UTF-8")
            return "web_reader?url=$encodedUrl"
        }
    }
    object Browse : Screen("browse")
    object FilteredBooks : Screen("filtered_books?type={type}&value={value}&serviceType={serviceType}") {
        fun createRoute(type: String, value: String, serviceType: String? = null): String {
             val encodedValue = URLEncoder.encode(value, "UTF-8")
             val route = "filtered_books?type=$type&value=$encodedValue"
             return if (serviceType != null) {
                 "$route&serviceType=$serviceType"
             } else {
                 route
             }
        }
    }
    object Settings : Screen("settings")
    object ServerManagement : Screen("servers")
    object StorageManagement : Screen("storage")
    object ServiceTest : Screen("test_service/{serverId}") {
        fun createRoute(serverId: Long) = "test_service/$serverId"
    }
    object EditBook : Screen("edit_book/{id}") {
        fun createRoute(id: Long) = "edit_book/$id"
    }
    object GlobalSearch : Screen("global_search")
    object QueueDashboard : Screen("queue_dashboard")
    object AlignmentReport : Screen("alignment_report/{bookId}") {
        fun createRoute(bookId: Long) = "alignment_report/$bookId"
    }
    object SystemLogs : Screen("system_logs")
}

@Stable
class TopBarState {
    var title by mutableStateOf("PagePortal")
    var actions by mutableStateOf<@Composable RowScope.() -> Unit>({})
    var navigationIcon by mutableStateOf<(@Composable () -> Unit)?>(null)
}

val LocalTopBarState = staticCompositionLocalOf { TopBarState() }

@OptIn(ExperimentalSharedTransitionApi::class, ExperimentalMaterial3Api::class)
@Composable
fun PagePortalNavHost(
    audiobookPlayerViewModel: com.owlsoda.pageportal.features.player.AudiobookPlayerViewModel = androidx.hilt.navigation.compose.hiltViewModel(),
    mainViewModel: com.owlsoda.pageportal.MainViewModel = androidx.hilt.navigation.compose.hiltViewModel()
) {
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route
    val currentService = navBackStackEntry?.arguments?.getString("serviceName")
    
    // Main State
    val mainState by mainViewModel.uiState.collectAsState()
    
    // MiniPlayer State
    val playerState by audiobookPlayerViewModel.state.collectAsState()
    
    // Determine screen type for showing bars
    val foldableState = com.owlsoda.pageportal.ui.adaptive.LocalFoldableState.current

    // Check if the current route matches generic service pattern or is a specific main tab
    val isMainTab = currentRoute in listOf(Screen.Library.route) || 
                    currentRoute == "service/{serviceName}"

    val showNavigationChrome = isMainTab
    val showBottomBar = showNavigationChrome && !foldableState.useNavigationRail
    val showNavRail = showNavigationChrome && foldableState.useNavigationRail
    val showMiniPlayer = playerState.isPlaying || playerState.currentPosition > 0 || playerState.title.isNotEmpty()
    val isReader = currentRoute?.startsWith("reader/") == true || 
                   currentRoute?.startsWith("web_reader") == true

    val bottomPadding by animateDpAsState(
        targetValue = if (showMiniPlayer && !isReader) 88.dp else 0.dp,
        label = "MiniPlayerPadding"
    )

    val topBarState = remember { TopBarState() }

    CompositionLocalProvider(
        LocalTopBarState provides topBarState,
        LocalNavAnimatedVisibilityScope provides null
    ) {
        Row(modifier = Modifier.fillMaxSize()) {
            if (showNavRail) {
                NavigationRail(
                    containerColor = MaterialTheme.colorScheme.surface
                ) {
                    Spacer(modifier = Modifier.height(12.dp))
                    NavigationRailItem(
                        icon = { Icon(Icons.Default.Home, contentDescription = "Home") },
                        label = { Text("Home", style = MaterialTheme.typography.labelSmall) },
                        selected = currentRoute == Screen.Library.route,
                        onClick = {
                            navController.navigate(Screen.Library.route) {
                                popUpTo(Screen.Library.route) { inclusive = true }
                                launchSingleTop = true
                            }
                        },
                        colors = NavigationRailItemDefaults.colors(
                            selectedIconColor = PagePortalPurple,
                            selectedTextColor = PagePortalPurple,
                            indicatorColor = PagePortalPurple.copy(alpha = 0.1f)
                        )
                    )
                    if (mainState.connectedServiceTypes.contains(com.owlsoda.pageportal.services.ServiceType.STORYTELLER)) {
                        NavigationRailItem(
                            icon = { Icon(painterResource(id = R.drawable.ic_storyteller), contentDescription = "Storyteller") },
                            label = { Text("Storyteller", style = MaterialTheme.typography.labelSmall) },
                            selected = currentService == "Storyteller",
                            onClick = {
                                navController.navigate("service/Storyteller") {
                                    popUpTo(Screen.Library.route)
                                    launchSingleTop = true
                                }
                            },
                            colors = NavigationRailItemDefaults.colors(
                                selectedIconColor = PagePortalPurple,
                                selectedTextColor = PagePortalPurple,
                                indicatorColor = PagePortalPurple.copy(alpha = 0.1f)
                            )
                        )
                    }
                    NavigationRailItem(
                        icon = { Icon(Icons.Default.Settings, contentDescription = "Settings") },
                        label = { Text("Settings", style = MaterialTheme.typography.labelSmall) },
                        selected = currentRoute == Screen.Settings.route,
                        onClick = { navController.navigate(Screen.Settings.route) { launchSingleTop = true } },
                        colors = NavigationRailItemDefaults.colors(
                            selectedIconColor = PagePortalPurple,
                            selectedTextColor = PagePortalPurple,
                            indicatorColor = PagePortalPurple.copy(alpha = 0.1f)
                        )
                    )
                }
            }

            Scaffold(
                topBar = {
                    // Only show TopBar if not in reader mode
                    if (!isReader) {
                        TopAppBar(
                            title = { Text(topBarState.title) },
                            navigationIcon = topBarState.navigationIcon ?: {
                                if (!isMainTab && currentRoute != Screen.Login.route) {
                                    IconButton(onClick = { navController.popBackStack() }) {
                                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                                    }
                                }
                            },
                            actions = topBarState.actions,
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = if (currentRoute?.startsWith("book/") == true) Color.Transparent else MaterialTheme.colorScheme.surface,
                                titleContentColor = MaterialTheme.colorScheme.onSurface,
                            )
                        )
                    }
                },
                bottomBar = {
                    if (showBottomBar) {
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surface,
                            tonalElevation = 0.dp
                        ) {
                            NavigationBarItem(
                                icon = { Icon(Icons.Default.Home, null) },
                                label = { Text("Home", style = MaterialTheme.typography.labelSmall) },
                                selected = currentRoute == Screen.Library.route,
                                onClick = {
                                    navController.navigate(Screen.Library.route) {
                                        popUpTo(Screen.Library.route) { inclusive = true }
                                        launchSingleTop = true
                                    }
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = PagePortalPurple,
                                    selectedTextColor = PagePortalPurple,
                                    indicatorColor = PagePortalPurple.copy(alpha = 0.1f)
                                )
                            )

                            if (mainState.connectedServiceTypes.contains(com.owlsoda.pageportal.services.ServiceType.STORYTELLER)) {
                                NavigationBarItem(
                                    icon = { Icon(painterResource(id = R.drawable.ic_storyteller), contentDescription = null) },
                                    label = { Text("Storyteller", style = MaterialTheme.typography.labelSmall) },
                                    selected = currentService == "Storyteller",
                                    onClick = {
                                        navController.navigate("service/Storyteller") {
                                            popUpTo(Screen.Library.route)
                                            launchSingleTop = true
                                        }
                                    },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = PagePortalPurple,
                                        selectedTextColor = PagePortalPurple,
                                        indicatorColor = PagePortalPurple.copy(alpha = 0.1f)
                                    )
                                )
                            }

                            NavigationBarItem(
                                icon = { Icon(Icons.Default.Settings, null) },
                                label = { Text("Settings", style = MaterialTheme.typography.labelSmall) },
                                selected = currentRoute == Screen.Settings.route,
                                onClick = { navController.navigate(Screen.Settings.route) { launchSingleTop = true } },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = PagePortalPurple,
                                    selectedTextColor = PagePortalPurple,
                                    indicatorColor = PagePortalPurple.copy(alpha = 0.1f)
                                )
                            )
                        }
                    }
                },
                modifier = Modifier.weight(1f).fillMaxHeight()
            ) { innerPadding ->
                Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                    SharedTransitionLayout {
                        CompositionLocalProvider(LocalSharedTransitionScope provides this@SharedTransitionLayout) {
                            NavHost(
                                navController = navController,
                                startDestination = Screen.Library.route,
                                modifier = Modifier.fillMaxSize().padding(bottom = bottomPadding),
                                enterTransition = { slideInHorizontally { it } + fadeIn() },
                                exitTransition = { slideOutHorizontally { -it } + fadeOut() },
                                popEnterTransition = { slideInHorizontally { -it } + fadeIn() },
                                popExitTransition = { slideOutHorizontally { it } + fadeOut() }
                            ) {
                            // Unified Home
                            composable(Screen.Library.route) {
                                CompositionLocalProvider(LocalNavAnimatedVisibilityScope provides this@composable) {
                                    com.owlsoda.pageportal.features.home.UnifiedHomeScreen(
                                        onBookClick = { bookId ->
                                             navController.navigate(Screen.BookDetail.createRoute(bookId))
                                        },
                                        onNavigateToService = { service ->
                                             navController.navigate("service/$service")
                                        },
                                        onGlobalSearchClick = {
                                            navController.navigate(Screen.GlobalSearch.route)
                                        },
                                        onQueueClick = {
                                            navController.navigate(Screen.QueueDashboard.route)
                                        },
                                        shelves = mainState.shelves,
                                        homeStats = mainState.homeStats,
                                        isLiveConnected = mainState.isLiveConnected
                                    )
                                }
                            }
                    
                            // Generic Service Route (Foldable dual-pane Library + BookDetail when unfolded!)
                            composable(
                                route = "service/{serviceName}",
                                arguments = listOf(navArgument("serviceName") { type = NavType.StringType })
                            ) { backStackEntry ->
                                CompositionLocalProvider(LocalNavAnimatedVisibilityScope provides this@composable) {
                                    val serviceName = backStackEntry.arguments?.getString("serviceName") ?: ""
                                    var selectedBookId by remember(serviceName) { mutableStateOf<String?>(null) }

                                    com.owlsoda.pageportal.ui.adaptive.FoldableTwoPaneContainer(
                                        listPane = {
                                            com.owlsoda.pageportal.features.service.ServiceScreen(
                                                serviceType = serviceName,
                                                onBookClick = { bookId ->
                                                    if (foldableState.useTwoPaneLayout) {
                                                        selectedBookId = bookId
                                                    } else {
                                                        navController.navigate(Screen.BookDetail.createRoute(bookId))
                                                    }
                                                },
                                                onAuthorClick = { author ->
                                                    navController.navigate(Screen.FilteredBooks.createRoute("AUTHOR", author, serviceName))
                                                },
                                                onSeriesClick = { series ->
                                                    navController.navigate(Screen.FilteredBooks.createRoute("SERIES", series, serviceName))
                                                }
                                            )
                                        },
                                        detailPane = {
                                            val activeId = selectedBookId
                                            if (activeId != null) {
                                                key(activeId) {
                                                    BookDetailScreen(
                                                        bookId = activeId,
                                                        onBack = { selectedBookId = null },
                                                        onPlayAudiobook = { id ->
                                                            audiobookPlayerViewModel.loadBook(id)
                                                            navController.navigate(Screen.AudiobookPlayer.createRoute(id))
                                                        },
                                                        onReadEbook = { id ->
                                                            navController.navigate(Screen.Reader.createRoute(id))
                                                        },
                                                        onPlayReadAloud = { id ->
                                                            navController.navigate(Screen.Reader.createRoute(id, true))
                                                        },
                                                        onAuthorClick = { author ->
                                                            navController.navigate(Screen.FilteredBooks.createRoute("AUTHOR", author))
                                                        },
                                                        onSeriesClick = { series ->
                                                            navController.navigate(Screen.FilteredBooks.createRoute("SERIES", series))
                                                        },
                                                        onTagClick = { tag ->
                                                            navController.navigate(Screen.FilteredBooks.createRoute("TAG", tag))
                                                        },
                                                        onOpenWebReader = { url ->
                                                            navController.navigate(Screen.WebReader.createRoute(url))
                                                        },
                                                        onEditClick = { id ->
                                                            navController.navigate(Screen.EditBook.createRoute(id))
                                                        },
                                                        onViewAlignmentReport = { id ->
                                                            navController.navigate(Screen.AlignmentReport.createRoute(id))
                                                        }
                                                    )
                                                }
                                            } else {
                                                Box(
                                                    modifier = Modifier.fillMaxSize(),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Text(
                                                        text = "Select a book to inspect details",
                                                        style = MaterialTheme.typography.bodyLarge,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                        }
                                    )
                                }
                            }

                            composable(
                                route = Screen.Login.route,
                                arguments = listOf(navArgument("addAccount") { defaultValue = false })
                            ) {
                                com.owlsoda.pageportal.features.auth.LoginScreen(
                                    onLoginSuccess = {
                                        val wasAddingAccount = navController.previousBackStackEntry?.destination?.route == Screen.ServerManagement.route
                                        if (wasAddingAccount) {
                                             navController.popBackStack()
                                        } else {
                                            navController.navigate(Screen.Library.route) {
                                                popUpTo(Screen.Login.route) { inclusive = true }
                                            }
                                        }
                                    },
                                    onManageServers = {
                                        navController.navigate(Screen.ServerManagement.route) {
                                            launchSingleTop = true
                                        }
                                    }
                                )
                            }
                            
                            composable(Screen.Browse.route) {
                                com.owlsoda.pageportal.features.browse.BrowseScreen(
                                    onBack = { navController.popBackStack() },
                                    onEntityClick = { type, id ->
                                        navController.navigate(Screen.FilteredBooks.createRoute(type, id))
                                    }
                                )
                            }
                            
                            composable(
                                route = Screen.FilteredBooks.route,
                                arguments = listOf(
                                    navArgument("type") { type = NavType.StringType },
                                    navArgument("value") { type = NavType.StringType },
                                    navArgument("serviceType") { type = NavType.StringType; nullable = true }
                                )
                            ) {
                                 CompositionLocalProvider(LocalNavAnimatedVisibilityScope provides this@composable) {
                                     com.owlsoda.pageportal.features.book.BookListScreen(
                                        onBack = { navController.popBackStack() },
                                        onBookClick = { bookId ->
                                             navController.navigate(Screen.BookDetail.createRoute(bookId))
                                        }
                                     )
                                 }
                            }
                            
                            composable(Screen.Settings.route) {
                                com.owlsoda.pageportal.features.settings.SettingsScreen(
                                    onBack = { navController.popBackStack() },
                                    onServersClick = { navController.navigate(Screen.ServerManagement.route) },
                                    onStorageClick = { navController.navigate(Screen.StorageManagement.route) },
                                    onSystemLogsClick = { navController.navigate(Screen.SystemLogs.route) }
                                )
                            }
                    
                            composable(Screen.ServerManagement.route) {
                                com.owlsoda.pageportal.features.settings.ServerManagementScreen(
                                    onBack = { navController.popBackStack() },
                                    onAddServer = {
                                        navController.navigate(Screen.Login.createRoute(addAccount = true))
                                    },
                                    onTestServer = { serverId ->
                                        navController.navigate(Screen.ServiceTest.createRoute(serverId))
                                    }
                                )
                            }
                            
                            composable(Screen.StorageManagement.route) {
                                com.owlsoda.pageportal.features.settings.storage.StorageManagementScreen(
                                    onNavigateBack = { navController.popBackStack() }
                                )
                            }
                            
                            composable(
                                route = Screen.ServiceTest.route,
                                arguments = listOf(navArgument("serverId") { type = NavType.LongType })
                            ) { backStackEntry ->
                                val serverId = backStackEntry.arguments?.getLong("serverId") ?: return@composable
                                com.owlsoda.pageportal.features.testing.ServiceTestScreen(
                                    serverId = serverId,
                                    onBack = { navController.popBackStack() }
                                )
                            }
                            
                            composable(
                                route = Screen.BookDetail.route,
                                arguments = listOf(navArgument("bookId") { type = NavType.StringType })
                            ) { backStackEntry ->
                                CompositionLocalProvider(LocalNavAnimatedVisibilityScope provides this@composable) {
                                    val bookId = backStackEntry.arguments?.getString("bookId") ?: return@CompositionLocalProvider
                                    BookDetailScreen(
                                        bookId = bookId,
                                        onBack = { navController.popBackStack() },
                                        onPlayAudiobook = { id ->
                                            audiobookPlayerViewModel.loadBook(id) // Preload
                                            navController.navigate(Screen.AudiobookPlayer.createRoute(id))
                                        },
                                        onReadEbook = { id ->
                                            navController.navigate(Screen.Reader.createRoute(id))
                                        },
                                        onPlayReadAloud = { id ->
                                            navController.navigate(Screen.Reader.createRoute(id, true))
                                        },
                                        onAuthorClick = { author ->
                                            navController.navigate(Screen.FilteredBooks.createRoute("AUTHOR", author))
                                        },
                                        onSeriesClick = { series ->
                                            navController.navigate(Screen.FilteredBooks.createRoute("SERIES", series))
                                        },
                                        onTagClick = { tag ->
                                            navController.navigate(Screen.FilteredBooks.createRoute("TAG", tag))
                                        },
                                        onOpenWebReader = { url ->
                                            navController.navigate(Screen.WebReader.createRoute(url))
                                        },
                                        onEditClick = { id ->
                                            navController.navigate(Screen.EditBook.createRoute(id))
                                        },
                                        onViewAlignmentReport = { id ->
                                            navController.navigate(Screen.AlignmentReport.createRoute(id))
                                        }
                                    )
                                }
                            }

                            composable(
                                route = Screen.EditBook.route,
                                arguments = listOf(navArgument("id") { type = NavType.LongType })
                            ) { backStackEntry ->
                                val id = backStackEntry.arguments?.getLong("id") ?: return@composable
                                com.owlsoda.pageportal.features.book.EditBookScreen(
                                    bookId = id,
                                    onBack = { navController.popBackStack() }
                                )
                            }
                            
                            composable(
                                route = Screen.WebReader.route,
                                arguments = listOf(navArgument("url") { type = NavType.StringType })
                            ) { backStackEntry ->
                                val url = backStackEntry.arguments?.getString("url")?.let {
                                    URLDecoder.decode(it, "UTF-8")
                                } ?: return@composable
                                com.owlsoda.pageportal.features.reader.WebReaderScreen(
                                    url = url,
                                    onBack = { navController.popBackStack() }
                                )
                            }
                            
                            composable(
                                route = Screen.AudiobookPlayer.route,
                                arguments = listOf(navArgument("bookId") { type = NavType.StringType })
                            ) { backStackEntry ->
                                val bookId = backStackEntry.arguments?.getString("bookId") ?: return@composable
                                AudiobookPlayerScreen(
                                    bookId = bookId,
                                    onBack = { navController.popBackStack() },
                                    viewModel = audiobookPlayerViewModel
                                )
                            }
                            
                            composable(
                                route = Screen.Reader.route,
                                arguments = listOf(
                                    navArgument("bookId") { type = NavType.StringType },
                                    navArgument("isReadAloud") { 
                                        type = NavType.BoolType
                                        defaultValue = false
                                    }
                                )
                            ) { backStackEntry ->
                                val bookId = backStackEntry.arguments?.getString("bookId") ?: return@composable
                                val isReadAloud = backStackEntry.arguments?.getBoolean("isReadAloud") ?: false
                                
                                com.owlsoda.pageportal.features.reader.foliate.FoliateReaderScreen(
                                    bookId = bookId,
                                    isReadAloud = isReadAloud,
                                    onBack = { navController.popBackStack() }
                                )
                            }
                            
                            composable(Screen.GlobalSearch.route) {
                                com.owlsoda.pageportal.features.library.GlobalSearchScreen(
                                    onBack = { navController.popBackStack() },
                                    onBookClick = { bookId -> 
                                        navController.navigate(Screen.BookDetail.createRoute(bookId.toString()))
                                    }
                                )
                            }

                            composable(Screen.QueueDashboard.route) {
                                com.owlsoda.pageportal.features.queue.QueueDashboardScreen(
                                    onBack = { navController.popBackStack() },
                                    onOpenAlignmentReport = { id ->
                                        navController.navigate(Screen.AlignmentReport.createRoute(id))
                                    }
                                )
                            }

                            composable(
                                route = Screen.AlignmentReport.route,
                                arguments = listOf(navArgument("bookId") { type = NavType.LongType })
                            ) { backStackEntry ->
                                val id = backStackEntry.arguments?.getLong("bookId") ?: return@composable
                                com.owlsoda.pageportal.features.alignment.AlignmentReportScreen(
                                    bookId = id,
                                    onBack = { navController.popBackStack() }
                                )
                            }

                            composable(Screen.SystemLogs.route) {
                                com.owlsoda.pageportal.features.settings.SystemLogsScreen(
                                    onBack = { navController.popBackStack() }
                                )
                            }
                        } // NavHost End
                    } // CompositionLocalProvider End
                } // SharedTransitionLayout End
            } // Box End
        } // Scaffold End
        } // Adaptive Row End
    } // CompositionLocalProvider End
}
