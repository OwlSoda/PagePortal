package com.owlsoda.pageportal.features.settings
 
import android.content.Intent
import android.net.Uri

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.compose.ui.platform.LocalContext
import android.widget.Toast
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.font.FontFamily
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.os.Environment
import androidx.core.content.FileProvider
import com.owlsoda.pageportal.BuildConfig
import com.owlsoda.pageportal.network.GitHubUpdateService
import com.owlsoda.pageportal.ui.theme.PagePortalPurple
import com.owlsoda.pageportal.ui.theme.PagePortalTextSecondary
import com.owlsoda.pageportal.ui.components.ListDetailLayout
import com.owlsoda.pageportal.ui.components.WindowSizeClass
import com.owlsoda.pageportal.ui.components.rememberWindowSizeClass

/**
 * Settings category for navigation
 */
data class SettingsCategory(
    val id: String,
    val title: String,
    val icon: ImageVector,
    val description: String
)

val settingsCategories = listOf(
    SettingsCategory("general", "General", Icons.Default.Settings, "App-wide preferences"),
    SettingsCategory("reading", "Reading", Icons.Default.MenuBook, "Reader customization"),
    SettingsCategory("audio", "Audio", Icons.Default.Headphones, "Playback settings"),
    SettingsCategory("library", "Library", Icons.Default.Dns, "Server management"),
    SettingsCategory("storage", "Storage", Icons.Default.SdStorage, "Cache and downloads"),
    SettingsCategory("accessibility", "Accessibility", Icons.Default.Accessibility, "Accessibility options"),
    SettingsCategory("diagnostics", "Diagnostics", Icons.Default.BugReport, "App logs and debugging"),
    SettingsCategory("about", "About", Icons.Default.Info, "Version and info")
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onServersClick: () -> Unit = {},
    onStorageClick: () -> Unit = {},
    onSystemLogsClick: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsState()
    val windowSizeClass = rememberWindowSizeClass()
    
    // Selected category state
    var selectedCategory by remember { 
        mutableStateOf(
            if (windowSizeClass == WindowSizeClass.COMPACT) null else "general"
        )
    }

    val context = LocalContext.current
    LaunchedEffect(state.toastMessage) {
        state.toastMessage?.let { message ->
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            viewModel.clearToastMessage()
        }
    }

    val topBarState = com.owlsoda.pageportal.navigation.LocalTopBarState.current
    
    LaunchedEffect(windowSizeClass, selectedCategory) {
        topBarState.title = if (windowSizeClass == WindowSizeClass.COMPACT && selectedCategory != null) {
            settingsCategories.find { it.id == selectedCategory }?.title ?: "Settings"
        } else {
            "Settings"
        }
        
        topBarState.navigationIcon = {
            IconButton(onClick = {
                if (windowSizeClass == WindowSizeClass.COMPACT && selectedCategory != null) {
                    selectedCategory = null
                } else {
                    onBack()
                }
            }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
        }
        
        topBarState.actions = {}
    }
    
    // Reset navigation icon when leaving screen
    DisposableEffect(Unit) {
        onDispose {
            topBarState.navigationIcon = null
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        ListDetailLayout(
            windowSizeClass = windowSizeClass,
            showDetail = selectedCategory != null,
            modifier = Modifier.fillMaxSize(),
            listContent = {
                SettingsCategoriesList(
                    categories = settingsCategories,
                    selectedCategory = selectedCategory,
                    viewModel = viewModel,
                    onCategoryClick = { selectedCategory = it.id }
                )
            },
            detailContent = {
                selectedCategory?.let { categoryId ->
                    SettingsCategoryDetail(
                        category = categoryId,
                        state = state,
                        viewModel = viewModel,
                        onServersClick = onServersClick,
                        onStorageClick = onStorageClick,
                        onSystemLogsClick = onSystemLogsClick
                    )
                }
            }
        )
    }
}

@Composable
fun SettingsCategoriesList(
    categories: List<SettingsCategory>,
    selectedCategory: String?,
    viewModel: SettingsViewModel,
    onCategoryClick: (SettingsCategory) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize()
    ) {
        items(categories) { category ->
            ListItem(
                headlineContent = { 
                    Text(
                        category.title,
                        style = MaterialTheme.typography.titleMedium
                    ) 
                },
                supportingContent = { 
                    Text(
                        category.description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = PagePortalTextSecondary
                    ) 
                },
                leadingContent = {
                    Icon(
                        imageVector = category.icon,
                        contentDescription = null,
                        tint = PagePortalPurple
                    )
                },
                trailingContent = {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowForward, 
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = PagePortalTextSecondary.copy(alpha = 0.5f)
                    )
                },
                modifier = Modifier
                    .clickable { onCategoryClick(category) }
                    .padding(vertical = 4.dp),
                colors = if (selectedCategory == category.id) {
                    ListItemDefaults.colors(
                        containerColor = PagePortalPurple.copy(alpha = 0.08f)
                    )
                } else {
                    ListItemDefaults.colors()
                }
            )
        }

        item {
            Spacer(modifier = Modifier.height(16.dp))
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            )
            val state by viewModel.state.collectAsState()
            SettingsVersionItem(state, viewModel)
        }
    }
}

@Composable
fun SettingsCategoryDetail(
    category: String,
    state: SettingsState,
    viewModel: SettingsViewModel,
    onServersClick: () -> Unit,
    onStorageClick: () -> Unit,
    onSystemLogsClick: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp)
    ) {
        when (category) {
            "general" -> item { GeneralSettings(state, viewModel) }
            "reading" -> item { ReadingSettings(state, viewModel) }
            "audio" -> item { AudioSettings(state, viewModel) }
            "library" -> item { LibrarySettings(state, onServersClick) }
            "storage" -> item { StorageSettings(state, viewModel, onStorageClick) }
            "accessibility" -> item { AccessibilitySettings(state, viewModel) }
            "diagnostics" -> item { DiagnosticsSettings(state, viewModel, onSystemLogsClick) }
            "about" -> item { AboutSettings(state, viewModel) }
        }
    }
}

// GENERAL SETTINGS
@Composable
fun GeneralSettings(state: SettingsState, viewModel: SettingsViewModel) {
    Column {
        var showThemeDialog by remember { mutableStateOf(false) }
        
        SettingsSectionHeader("Appearance")
        SettingsItem(
            icon = Icons.Default.DarkMode,
            title = "Theme",
            subtitle = when (state.themeMode) {
                "LIGHT" -> "Light"
                "DARK" -> "Dark"
                "AMOLED" -> "AMOLED Black"
                else -> "System Default"
            },
            onClick = { showThemeDialog = true }
        )
        
        if (showThemeDialog) {
            ThemeSelectionDialog(
                currentTheme = state.themeMode,
                onThemeSelected = { viewModel.updateTheme(it) },
                onDismiss = { showThemeDialog = false }
            )
        }
        
        Spacer(Modifier.height(16.dp))
        SettingsSectionHeader("Library Display")
        
        var showGridDialog by remember { mutableStateOf(false) }
        SettingsItem(
            icon = Icons.Default.GridView,
            title = "Grid Item Size",
            subtitle = when {
                state.gridMinWidth < 110 -> "Small"
                state.gridMinWidth < 140 -> "Normal"
                state.gridMinWidth < 180 -> "Large"
                else -> "Extra Large"
            },
            onClick = { showGridDialog = true }
        )
        
        if (showGridDialog) {
            GridSizeDialog(
                currentWidth = state.gridMinWidth,
                onWidthChanged = { viewModel.setGridMinWidth(it) },
                onDismiss = { showGridDialog = false }
            )
        }
        
        SwitchSettingsItem(
            icon = Icons.Default.WifiOff,
            title = "Offline Mode",
            subtitle = "Disable network access",
            checked = state.isOfflineMode,
            onCheckedChange = { viewModel.toggleOfflineMode(it) }
        )
        
        Spacer(Modifier.height(16.dp))
        SettingsSectionHeader("Backup & Restore")
        
        val exportLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("application/json"),
            onResult = { uri -> uri?.let { viewModel.exportSettings(it) } }
        )

        val importLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.GetContent(),
            onResult = { uri -> uri?.let { viewModel.importSettings(it) } }
        )
        
        SettingsItem(
            icon = Icons.Default.Upload,
            title = "Export Settings",
            subtitle = "Save preferences to a file",
            showChevron = false,
            onClick = { exportLauncher.launch("pageportal_settings_backup.json") }
        )
        
        SettingsItem(
            icon = Icons.Default.Download,
            title = "Import Settings",
            subtitle = "Restore preferences from a file",
            showChevron = false,
            onClick = { importLauncher.launch("application/json") }
        )
    }
}

// READING SETTINGS
@Composable
fun ReadingSettings(state: SettingsState, viewModel: SettingsViewModel) {
    Column {
        SettingsSectionHeader("Display")
        
        // Theme Selection
        Text(
            text = "Reading Theme",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val themes = listOf("Light", "Sepia", "Dark", "Black")
            themes.forEach { theme ->
                FilterChip(
                    selected = state.readerTheme.equals(theme, ignoreCase = true),
                    onClick = { viewModel.setReaderTheme(theme) },
                    label = { Text(theme) }
                )
            }
        }
        
        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
        
        // Brightness
        Column(modifier = Modifier.padding(horizontal = 16.dp)) {
            Text("Brightness", style = MaterialTheme.typography.titleMedium)
            
            val isAuto = state.readerBrightness < 0
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (isAuto) "System Default" else "${(state.readerBrightness * 100).toInt()}%")
                Spacer(Modifier.weight(1f))
                Switch(
                    checked = isAuto,
                    onCheckedChange = { 
                        if (it) viewModel.setReaderBrightness(-1.0f)
                        else viewModel.setReaderBrightness(0.5f)
                    }
                )
            }
            
            if (!isAuto) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { viewModel.setReaderBrightness((Math.round((state.readerBrightness - 0.1f) * 10f) / 10f).coerceAtLeast(0.0f)) },
                        enabled = state.readerBrightness > 0.0f
                    ) {
                        Icon(Icons.Default.Remove, "Decrease brightness")
                    }
                    Slider(
                        value = state.readerBrightness,
                        onValueChange = { viewModel.setReaderBrightness(it) },
                        valueRange = 0.0f..1.0f,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { viewModel.setReaderBrightness((Math.round((state.readerBrightness + 0.1f) * 10f) / 10f).coerceAtMost(1.0f)) },
                        enabled = state.readerBrightness < 1.0f
                    ) {
                        Icon(Icons.Default.Add, "Increase brightness")
                    }
                }
            }
        }
        
        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
        
        SettingsSectionHeader("Typography")
        
        // Font Family
        Text(
            text = "Font Family",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val fonts = listOf("Serif", "Sans", "Mono")
            fonts.forEach { font ->
                FilterChip(
                    selected = state.readerFontFamily.startsWith(font, ignoreCase = true),
                    onClick = { viewModel.setReaderFontFamily(if (font == "Sans") "Sans-Serif" else if (font == "Mono") "Monospace" else "Serif") },
                    label = { Text(font) }
                )
            }
        }
        
        Spacer(Modifier.height(16.dp))
        
        // Font Size
        Column(modifier = Modifier.padding(horizontal = 16.dp)) {
            Text("Font Size: ${(state.readerFontSize * 100).toInt()}%")
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = { viewModel.setReaderFontSize((Math.round((state.readerFontSize - 0.1f) * 10f) / 10f).coerceAtLeast(0.5f)) },
                    enabled = state.readerFontSize > 0.5f
                ) {
                    Icon(Icons.Default.Remove, "Decrease font size")
                }
                Slider(
                    value = state.readerFontSize,
                    onValueChange = { viewModel.setReaderFontSize(it) },
                    valueRange = 0.5f..2.0f,
                    steps = 14,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = { viewModel.setReaderFontSize((Math.round((state.readerFontSize + 0.1f) * 10f) / 10f).coerceAtMost(2.0f)) },
                    enabled = state.readerFontSize < 2.0f
                ) {
                    Icon(Icons.Default.Add, "Increase font size")
                }
            }
        }
        
        Spacer(Modifier.height(16.dp))
        
        // Line Height
        Column(modifier = Modifier.padding(horizontal = 16.dp)) {
             Text("Line Spacing: ${String.format("%.1f", state.readerLineHeight)}")
             Row(verticalAlignment = Alignment.CenterVertically) {
                 IconButton(
                     onClick = { viewModel.setReaderLineHeight((Math.round((state.readerLineHeight - 0.1f) * 10f) / 10f).coerceAtLeast(1.0f)) },
                     enabled = state.readerLineHeight > 1.0f
                 ) {
                     Icon(Icons.Default.Remove, "Decrease line spacing")
                 }
                 Slider(
                     value = state.readerLineHeight,
                     onValueChange = { viewModel.setReaderLineHeight(it) },
                     valueRange = 1.0f..2.5f,
                     steps = 14,
                     modifier = Modifier.weight(1f)
                 )
                 IconButton(
                     onClick = { viewModel.setReaderLineHeight((Math.round((state.readerLineHeight + 0.1f) * 10f) / 10f).coerceAtMost(2.5f)) },
                     enabled = state.readerLineHeight < 2.5f
                 ) {
                     Icon(Icons.Default.Add, "Increase line spacing")
                 }
             }
        }
        
        Spacer(Modifier.height(16.dp))
        
        // Text Alignment
        Text(
            text = "Alignment",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val alignments = listOf("LEFT", "JUSTIFY", "CENTER")
            alignments.forEach { align ->
                FilterChip(
                    selected = state.readerTextAlignment == align,
                    onClick = { viewModel.setReaderTextAlignment(align) },
                    label = { Text(align.lowercase().replaceFirstChar { it.uppercase() }) }
                )
            }
        }
        
        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
        
        SettingsSectionHeader("Layout")
        
        // Margins
        Column(modifier = Modifier.padding(horizontal = 16.dp)) {
            Text("Margins: ${state.readerMargin}")
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = { viewModel.setReaderMargin((state.readerMargin - 1).coerceAtLeast(0)) },
                    enabled = state.readerMargin > 0
                ) {
                    Icon(Icons.Default.Remove, "Decrease margins")
                }
                Slider(
                    value = state.readerMargin.toFloat(),
                    onValueChange = { viewModel.setReaderMargin(it.toInt()) },
                    valueRange = 0f..10f,
                    steps = 9,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = { viewModel.setReaderMargin((state.readerMargin + 1).coerceAtMost(10)) },
                    enabled = state.readerMargin < 10
                ) {
                    Icon(Icons.Default.Add, "Increase margins")
                }
            }
        }
        
        // Paragraph Spacing
        Column(modifier = Modifier.padding(horizontal = 16.dp)) {
            Text("Paragraph Spacing: ${String.format("%.1f", state.readerParagraphSpacing)}x")
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = { viewModel.setReaderParagraphSpacing((Math.round((state.readerParagraphSpacing - 0.1f) * 10f) / 10f).coerceAtLeast(0.0f)) },
                    enabled = state.readerParagraphSpacing > 0.0f
                ) {
                    Icon(Icons.Default.Remove, "Decrease paragraph spacing")
                }
                Slider(
                    value = state.readerParagraphSpacing,
                    onValueChange = { viewModel.setReaderParagraphSpacing(it) },
                    valueRange = 0.0f..2.0f,
                    steps = 19,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = { viewModel.setReaderParagraphSpacing((Math.round((state.readerParagraphSpacing + 0.1f) * 10f) / 10f).coerceAtMost(2.0f)) },
                    enabled = state.readerParagraphSpacing < 2.0f
                ) {
                    Icon(Icons.Default.Add, "Increase paragraph spacing")
                }
            }
        }
        
        // Scroll Mode
        Row(
             modifier = Modifier
                 .fillMaxWidth()
                 .padding(horizontal = 16.dp, vertical = 8.dp),
             horizontalArrangement = Arrangement.SpaceBetween,
             verticalAlignment = Alignment.CenterVertically
         ) {
             Text("Vertical Scroll", style = MaterialTheme.typography.titleMedium)
             Switch(
                 checked = state.readerVerticalScroll,
                 onCheckedChange = { viewModel.setReaderVerticalScroll(it) }
             )
         }

        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
        
        SettingsSectionHeader("Gestures")
        
        val gestureLabels = mapOf(
            "PREV" to "Previous Page",
            "NEXT" to "Next Page",
            "MENU" to "Toggle Menu",
            "NONE" to "None"
        )
        
        // Left Tap
        var showLeftTapDialog by remember { mutableStateOf(false) }
        SettingsItem(
            icon = Icons.Default.TouchApp,
            title = "Left Tap Action",
            subtitle = gestureLabels[state.gestureTapLeft] ?: state.gestureTapLeft,
            onClick = { showLeftTapDialog = true }
        )
        if (showLeftTapDialog) {
            GestureActionDialog(
                currentAction = state.gestureTapLeft,
                onActionSelected = { viewModel.setGestureTapLeft(it) },
                onDismiss = { showLeftTapDialog = false }
            )
        }
        
        // Center Tap
        var showCenterTapDialog by remember { mutableStateOf(false) }
        SettingsItem(
            icon = Icons.Default.TouchApp,
            title = "Center Tap Action",
            subtitle = gestureLabels[state.gestureTapCenter] ?: state.gestureTapCenter,
            onClick = { showCenterTapDialog = true }
        )
        if (showCenterTapDialog) {
            GestureActionDialog(
                currentAction = state.gestureTapCenter,
                onActionSelected = { viewModel.setGestureTapCenter(it) },
                onDismiss = { showCenterTapDialog = false }
            )
        }
        
        // Right Tap
        var showRightTapDialog by remember { mutableStateOf(false) }
        SettingsItem(
            icon = Icons.Default.TouchApp,
            title = "Right Tap Action",
            subtitle = gestureLabels[state.gestureTapRight] ?: state.gestureTapRight,
            onClick = { showRightTapDialog = true }
        )
        if (showRightTapDialog) {
            GestureActionDialog(
                currentAction = state.gestureTapRight,
                onActionSelected = { viewModel.setGestureTapRight(it) },
                onDismiss = { showRightTapDialog = false }
            )
        }
    }
}


// AUDIO SETTINGS
@Composable
fun AudioSettings(state: SettingsState, viewModel: SettingsViewModel) {
    Column {
        SettingsSectionHeader("Playback")
        
        var showSpeedDialog by remember { mutableStateOf(false) }
        SettingsItem(
            icon = Icons.Default.Speed,
            title = "Default Playback Speed",
            subtitle = String.format("%.2fx", state.playbackSpeed),
            onClick = { showSpeedDialog = true }
        )
        
        if (showSpeedDialog) {
            PlaybackSpeedDialog(
                currentSpeed = state.playbackSpeed,
                onSpeedChanged = { viewModel.setPlaybackSpeed(it) },
                onDismiss = { showSpeedDialog = false }
            )
        }
        
        var showTimerDialog by remember { mutableStateOf(false) }
        SettingsItem(
            icon = Icons.Default.Timer,
            title = "Default Sleep Timer",
            subtitle = if (state.sleepTimerMinutes == 0) "Disabled" else "${state.sleepTimerMinutes} minutes",
            onClick = { showTimerDialog = true }
        )
        
        if (showTimerDialog) {
            SleepTimerDialog(
                currentMinutes = state.sleepTimerMinutes,
                onMinutesSelected = { viewModel.setSleepTimerMinutes(it) },
                onDismiss = { showTimerDialog = false }
            )
        }
        
    }
}

// LIBRARY SETTINGS
@Composable
fun LibrarySettings(
    state: SettingsState,
    onServersClick: () -> Unit
) {
    Column {
        SettingsSectionHeader("Management")
        SettingsItem(
            icon = Icons.Default.Dns,
            title = "Manage Servers",
            subtitle = "Connect Storyteller servers",
            onClick = onServersClick
        )
    }
}

// STORAGE SETTINGS
@Composable
fun StorageSettings(
    state: SettingsState,
    viewModel: SettingsViewModel,
    onStorageClick: () -> Unit
) {
    Column {
        SettingsSectionHeader("Smart Download Policies")
        SwitchSettingsItem(
            icon = Icons.Default.Wifi,
            title = "Wi-Fi Only Downloads",
            subtitle = "Only download books over unmetered Wi-Fi networks",
            checked = state.wifiOnlyDownloads,
            onCheckedChange = { viewModel.setWifiOnlyDownloads(it) }
        )
        SwitchSettingsItem(
            icon = Icons.Default.AutoAwesomeMotion,
            title = "Auto-Download Next in Series",
            subtitle = "Queue the next volume automatically when you finish a book",
            checked = state.autoDownloadNextInSeries,
            onCheckedChange = { viewModel.setAutoDownloadNextInSeries(it) }
        )
        SwitchSettingsItem(
            icon = Icons.Default.CleaningServices,
            title = "Auto-Evict Finished Books",
            subtitle = "Reclaim storage from older completed books (keeps latest 3)",
            checked = state.autoEvictFinishedBooks,
            onCheckedChange = { viewModel.setAutoEvictFinishedBooks(it) }
        )
        SettingsItem(
            icon = Icons.Default.DeleteOutline,
            title = "Clean Up Finished Books Now",
            subtitle = "Remove local downloads for older completed books",
            showChevron = false,
            onClick = { viewModel.evictFinishedBooksNow() }
        )

        SettingsSectionHeader("Cache & Storage")
        SettingsItem(
            icon = Icons.Default.DeleteSweep,
            title = "Clear Cache",
            subtitle = "${state.cacheSize} used",
            showChevron = false,
            onClick = { viewModel.clearCache() }
        )
        SettingsItem(
            icon = Icons.Default.SdStorage,
            title = "Storage Management",
            subtitle = "Manage downloads",
            onClick = onStorageClick
        )
    }
}

// ACCESSIBILITY SETTINGS
@Composable
fun AccessibilitySettings(state: SettingsState, viewModel: SettingsViewModel) {
    Column {
        SettingsSectionHeader("Display")
        
        SwitchSettingsItem(
            icon = Icons.Default.TextFields,
            title = "Bold Text",
            subtitle = "Use heavier font weights throughout the app",
            checked = state.boldTextEnabled,
            onCheckedChange = { viewModel.setBoldTextEnabled(it) }
        )
        
        SwitchSettingsItem(
            icon = Icons.Default.ScreenLockPortrait,
            title = "Keep Screen On",
            subtitle = "Prevent screen from dimming while reading or listening",
            checked = state.keepScreenOn,
            onCheckedChange = { viewModel.setKeepScreenOn(it) }
        )
        
        SwitchSettingsItem(
            icon = Icons.Default.Animation,
            title = "Reduce Animations",
            subtitle = "Minimize motion effects for comfort",
            checked = state.reduceAnimations,
            onCheckedChange = { viewModel.setReduceAnimations(it) }
        )
    }
}

// DIAGNOSTICS SETTINGS
@Composable
fun DiagnosticsSettings(
    state: SettingsState, 
    viewModel: SettingsViewModel,
    onSystemLogsClick: () -> Unit
) {
    val context = LocalContext.current

    Column {
        SettingsSectionHeader("Logs")
        SettingsItem(
            icon = Icons.Default.List,
            title = "View App Logs",
            subtitle = "Read internal debug logs",
            onClick = onSystemLogsClick
        )
        
        SettingsItem(
            icon = Icons.Default.Share,
            title = "Export Logs",
            subtitle = "Share log file for debugging",
            onClick = {
                val logFile = com.owlsoda.pageportal.util.LogManager.getLogFile()
                if (logFile.exists() && logFile.length() > 0) {
                    val uri = FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        logFile
                    )
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(intent, "Share PagePortal Logs"))
                } else {
                    Toast.makeText(context, "No logs to export", Toast.LENGTH_SHORT).show()
                }
            }
        )

        SettingsItem(
            icon = Icons.Default.DeleteForever,
            title = "Clear Logs",
            subtitle = "Delete all log contents",
            showChevron = false,
            onClick = { viewModel.clearLogs() }
        )
        
        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
        SettingsSectionHeader("Sync")
        
        var showSyncDiag by remember { mutableStateOf(false) }
        SettingsItem(
            icon = Icons.Default.Sync,
            title = "Sync Diagnostics",
            subtitle = "View conflict log, unsynced books, force sync",
            onClick = { showSyncDiag = true }
        )
        
        if (showSyncDiag) {
            // Full-screen dialog wrapping the diagnostics screen
            androidx.compose.ui.window.Dialog(
                onDismissRequest = { showSyncDiag = false },
                properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
            ) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(0.dp),
                    color = MaterialTheme.colorScheme.background
                ) {
                    SyncDiagnosticsScreen(
                        onNavigateBack = { showSyncDiag = false }
                    )
                }
            }
        }
    }
}

@Composable
fun LogsViewDialog(
    logs: String,
    onDismiss: () -> Unit,
    onRefresh: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("App Logs")
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                }
            }
        },
        text = {
            val scrollState = rememberScrollState()
            Box(
                modifier = Modifier
                    .fillMaxHeight(0.8f)
                    .verticalScroll(scrollState)
            ) {
                Text(
                    text = logs,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace
                    )
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}

// ABOUT SETTINGS
@Composable
fun AboutSettings(state: SettingsState, viewModel: SettingsViewModel) {
    val context = LocalContext.current
    val updateState by viewModel.updateState.collectAsState()
    
    val versionName = remember {
        try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "Unknown"
        } catch (e: Exception) {
            "Unknown"
        }
    }
    
    Column {
        SettingsSectionHeader("App Information")
        SettingsItem(
            icon = Icons.Default.Info,
            title = "Version",
            subtitle = state.versionName,
            showChevron = true,
            onClick = { viewModel.openGitHub() }
        )

        SettingsItem(
            icon = Icons.Default.Code,
            title = "Source Code",
            subtitle = "View on GitHub",
            onClick = { viewModel.openGitHub() }
        )
        
        SettingsItem(
            icon = Icons.Default.Description,
            title = "Licenses",
            subtitle = "Open source libraries used",
            onClick = { /* TODO */ }
        )
    }
}

@Composable
fun SettingsVersionItem(state: SettingsState, viewModel: SettingsViewModel) {
    val updateState by viewModel.updateState.collectAsState()
    
    val title = "Version ${state.versionName}"
    val (subtitle, tint) = when (val s = updateState) {
        is UpdateState.UpdateAvailable -> "Update to ${s.release.tagName} available!" to PagePortalPurple
        is UpdateState.Downloading -> "Downloading update..." to PagePortalPurple
        is UpdateState.Checking -> "Checking for updates..." to PagePortalTextSecondary
        is UpdateState.Error -> "Update error" to MaterialTheme.colorScheme.error
        is UpdateState.NoUpdate -> "App is up to date" to PagePortalTextSecondary
        else -> "Tap to check for updates" to PagePortalTextSecondary
    }

    ListItem(
        headlineContent = { Text(title, style = MaterialTheme.typography.labelLarge) },
        supportingContent = { Text(subtitle, style = MaterialTheme.typography.labelSmall, color = tint) },
        leadingContent = {
            if (updateState is UpdateState.Checking || updateState is UpdateState.Downloading) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            } else {
                Icon(
                    imageVector = if (updateState is UpdateState.UpdateAvailable) Icons.Default.SystemUpdate else Icons.Default.Info,
                    contentDescription = null,
                    tint = if (updateState is UpdateState.UpdateAvailable) PagePortalPurple else PagePortalTextSecondary.copy(alpha = 0.5f),
                    modifier = Modifier.size(20.dp)
                )
            }
        },
        modifier = Modifier
            .fillMaxWidth()
            .clickable { viewModel.onVersionClick() },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
}

// DIALOGS
@Composable
fun ThemeSelectionDialog(
    currentTheme: String,
    onThemeSelected: (String) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose Theme") },
        text = {
            Column {
                ThemeOption("System Default", currentTheme == "SYSTEM") {
                    onThemeSelected("SYSTEM")
                    onDismiss()
                }
                ThemeOption("Light", currentTheme == "LIGHT") {
                    onThemeSelected("LIGHT")
                    onDismiss()
                }
                ThemeOption("Dark", currentTheme == "DARK") {
                    onThemeSelected("DARK")
                    onDismiss()
                }
                ThemeOption("AMOLED Black", currentTheme == "AMOLED") {
                    onThemeSelected("AMOLED")
                    onDismiss()
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
fun PlaybackSpeedDialog(
    currentSpeed: Float,
    onSpeedChanged: (Float) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Playback Speed") },
        text = {
            Column {
                Text(
                    text = String.format("%.2fx", currentSpeed),
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { onSpeedChanged((Math.round((currentSpeed - 0.05f) * 100f) / 100f).coerceAtLeast(0.5f)) },
                        enabled = currentSpeed > 0.5f
                    ) {
                        Icon(Icons.Default.Remove, "Decrease playback speed")
                    }
                    Slider(
                        value = currentSpeed,
                        onValueChange = onSpeedChanged,
                        valueRange = 0.5f..3.0f,
                        steps = 49,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { onSpeedChanged((Math.round((currentSpeed + 0.05f) * 100f) / 100f).coerceAtMost(3.0f)) },
                        enabled = currentSpeed < 3.0f
                    ) {
                        Icon(Icons.Default.Add, "Increase playback speed")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done")
            }
        }
    )
}

@Composable
fun GridSizeDialog(
    currentWidth: Int,
    onWidthChanged: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Grid Item Size") },
        text = {
            Column {
                Text(
                    text = "${currentWidth}dp",
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                )
                Text(
                    text = "Larger items = fewer columns",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 16.dp)
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { onWidthChanged((currentWidth - 10).coerceAtLeast(100)) },
                        enabled = currentWidth > 100
                    ) {
                        Icon(Icons.Default.Remove, "Decrease grid item size")
                    }
                    Slider(
                        value = currentWidth.toFloat(),
                        onValueChange = { onWidthChanged(it.toInt()) },
                        valueRange = 100f..300f,
                        steps = 19,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { onWidthChanged((currentWidth + 10).coerceAtMost(300)) },
                        enabled = currentWidth < 300
                    ) {
                        Icon(Icons.Default.Add, "Increase grid item size")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done")
            }
        }
    )
}

@Composable
fun SleepTimerDialog(
    currentMinutes: Int,
    onMinutesSelected: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    val timerOptions = listOf(0, 15, 30, 45, 60, 90, 120)
    
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Default Sleep Timer") },
        text = {
            Column {
                timerOptions.forEach { minutes ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onMinutesSelected(minutes)
                                onDismiss()
                            }
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(if (minutes == 0) "Disabled" else "$minutes minutes")
                        RadioButton(
                            selected = currentMinutes == minutes,
                            onClick = {
                                onMinutesSelected(minutes)
                                onDismiss()
                            }
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}



@Composable
fun GestureActionDialog(
    currentAction: String,
    onActionSelected: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val options = listOf(
        "PREV" to "Previous Page",
        "NEXT" to "Next Page",
        "MENU" to "Toggle Menu",
        "NONE" to "None"
    )
    
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Select Action") },
        text = {
            Column {
                options.forEach { (action, label) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onActionSelected(action)
                                onDismiss()
                            }
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(label)
                        RadioButton(
                            selected = currentAction == action,
                            onClick = {
                                onActionSelected(action)
                                onDismiss()
                            }
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

// REUSABLE COMPONENTS
@Composable
fun SettingsSectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = PagePortalPurple,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
    )
}

@Composable
fun SettingsItem(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    showChevron: Boolean = true,
    tint: Color = PagePortalPurple.copy(alpha = 0.7f),
    onClick: () -> Unit
) {
    ListItem(
        headlineContent = { 
            Text(
                title, 
                style = MaterialTheme.typography.bodyLarge
            ) 
        },
        supportingContent = subtitle?.let { { 
            Text(
                it, 
                style = MaterialTheme.typography.bodyMedium,
                color = PagePortalTextSecondary
            ) 
        } },
        leadingContent = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(24.dp)
            )
        },
        trailingContent = if (showChevron) {
            { 
                Icon(
                    Icons.AutoMirrored.Filled.ArrowForward, 
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = PagePortalTextSecondary.copy(alpha = 0.3f)
                ) 
            }
        } else null,
        modifier = Modifier.clickable(onClick = onClick)
    )
}

@Composable
fun SwitchSettingsItem(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    ListItem(
        headlineContent = { 
            Text(
                title, 
                style = MaterialTheme.typography.bodyLarge
            ) 
        },
        supportingContent = subtitle?.let { { 
            Text(
                it, 
                style = MaterialTheme.typography.bodyMedium,
                color = PagePortalTextSecondary
            ) 
        } },
        leadingContent = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = PagePortalPurple.copy(alpha = 0.7f),
                modifier = Modifier.size(24.dp)
            )
        },
        trailingContent = {
            Switch(
                checked = checked, 
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = PagePortalPurple
                )
            )
        },
        modifier = Modifier.clickable(onClick = { onCheckedChange(!checked) })
    )
}

@Composable
fun ThemeOption(
    title: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = title)
        RadioButton(
            selected = selected,
            onClick = onClick
        )
    }
}
