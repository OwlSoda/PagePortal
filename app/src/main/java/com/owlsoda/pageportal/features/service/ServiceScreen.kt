package com.owlsoda.pageportal.features.service

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.owlsoda.pageportal.features.library.BookCard
import com.owlsoda.pageportal.features.library.LibraryViewModel
import com.owlsoda.pageportal.features.library.UnifiedBookDisplay
import com.owlsoda.pageportal.navigation.LocalTopBarState
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServiceScreen(
    serviceType: String,
    onBookClick: (String) -> Unit,
    onAuthorClick: (String) -> Unit,
    onSeriesClick: (String) -> Unit,
    viewModel: LibraryViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()
    val scope = rememberCoroutineScope()
    val topBarState = LocalTopBarState.current

    var currentSort by remember { mutableStateOf("RECENT") }
    var showSortDialog by remember { mutableStateOf(false) }

    // Wire title & sort action into the outer Scaffold TopAppBar (avoids duplicate nested TopBars
    // that previously ate vertical height on foldable displays).
    LaunchedEffect(serviceType) {
        topBarState.title = serviceType
        topBarState.actions = {
            IconButton(onClick = { showSortDialog = true }) {
                Icon(Icons.AutoMirrored.Filled.Sort, "Sort")
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            topBarState.actions = {}
        }
    }

    val serviceBooks = remember(uiState.books, serviceType, currentSort, uiState.serverTabs) {
        val tabIds = uiState.serverTabs.filter { tab ->
            tab.serviceType?.name?.equals(serviceType, ignoreCase = true) == true
        }.map { it.id }.toSet()

        val filtered = uiState.books.filter { book ->
            book.serverIds.any { it in tabIds }
        }

        when (currentSort) {
            "TITLE" -> filtered.sortedBy { it.title.lowercase() }
            "AUTHOR" -> filtered.sortedBy { it.authors.lowercase() }
            "SERIES" -> filtered.sortedWith(
                compareBy(
                    { it.series?.lowercase() ?: "\uFFFF" },
                    { it.seriesIndex?.toDoubleOrNull() ?: Double.MAX_VALUE }
                )
            )
            else -> filtered.sortedByDescending { it.addedAt }
        }
    }

    val pagerState = rememberPagerState(pageCount = { 4 })
    val titles = listOf("Recent", "Authors", "Series", "All")
    val icons = listOf(
        Icons.Default.Archive,
        Icons.Default.Person,
        Icons.Default.Folder,
        Icons.AutoMirrored.Filled.List
    )

    val pullRefreshState = rememberPullToRefreshState()

    PullToRefreshBox(
        isRefreshing = uiState.isLoading,
        onRefresh = { viewModel.refresh() },
        state = pullRefreshState,
        modifier = Modifier.fillMaxSize()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            ScrollableTabRow(
                selectedTabIndex = pagerState.currentPage,
                edgePadding = 16.dp,
                containerColor = MaterialTheme.colorScheme.surface,
                divider = {},
                indicator = { tabPositions ->
                    TabRowDefaults.SecondaryIndicator(
                        Modifier.tabIndicatorOffset(tabPositions[pagerState.currentPage]),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            ) {
                titles.forEachIndexed { index, title ->
                    Tab(
                        selected = pagerState.currentPage == index,
                        onClick = { scope.launch { pagerState.animateScrollToPage(index) } },
                        text = {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Visible
                            )
                        },
                        icon = { Icon(icons[index], contentDescription = null, modifier = Modifier.size(20.dp)) }
                    )
                }
            }

            // Use weight(1f) + verticalAlignment = Alignment.Top so pages fill the full foldable height
            HorizontalPager(
                state = pagerState,
                verticalAlignment = Alignment.Top,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) { page ->
                when (page) {
                    0 -> RecentPage(serviceBooks, onBookClick)
                    1 -> AuthorsPage(serviceBooks, onAuthorClick)
                    2 -> SeriesPage(serviceBooks, onSeriesClick)
                    3 -> AllBooksPage(serviceBooks, onBookClick)
                }
            }
        }
    }

    if (showSortDialog) {
        AlertDialog(
            onDismissRequest = { showSortDialog = false },
            title = { Text("Sort By") },
            text = {
                Column {
                    val options = listOf(
                        "RECENT" to "Recently Added",
                        "TITLE" to "Title",
                        "AUTHOR" to "Author",
                        "SERIES" to "Series"
                    )
                    options.forEach { (value, label) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    currentSort = value
                                    showSortDialog = false
                                }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(label)
                            RadioButton(
                                selected = currentSort == value,
                                onClick = {
                                    currentSort = value
                                    showSortDialog = false
                                }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSortDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
fun RecentPage(books: List<UnifiedBookDisplay>, onBookClick: (String) -> Unit) {
    val recent = books.sortedByDescending { it.addedAt }.take(50)

    if (recent.isEmpty()) {
        EmptyStateMessage("No books found")
        return
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(120.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(recent, key = { it.id }) { book ->
            BookCard(book = book, onClick = { onBookClick("u_${book.id}") })
        }
    }
}

@Composable
fun AllBooksPage(books: List<UnifiedBookDisplay>, onBookClick: (String) -> Unit) {
    if (books.isEmpty()) {
        EmptyStateMessage("No books found")
        return
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(120.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(books, key = { it.id }) { book ->
            BookCard(book = book, onClick = { onBookClick("u_${book.id}") })
        }
    }
}

@Composable
fun AuthorsPage(books: List<UnifiedBookDisplay>, onAuthorClick: (String) -> Unit) {
    val authors = remember(books) { books.map { it.authors }.distinct().sorted() }

    if (authors.isEmpty()) {
        EmptyStateMessage("No authors found")
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp)
    ) {
        items(authors.size) { index ->
            val author = authors[index]
            ListItem(
                headlineContent = { Text(author) },
                leadingContent = { Icon(Icons.Default.Person, null) },
                modifier = Modifier.clickable { onAuthorClick(author) }
            )
            HorizontalDivider()
        }
    }
}

@Composable
fun SeriesPage(books: List<UnifiedBookDisplay>, onSeriesClick: (String) -> Unit) {
    val seriesList = remember(books) { books.mapNotNull { it.series }.distinct().sorted() }

    if (seriesList.isEmpty()) {
        EmptyStateMessage("No series found")
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp)
    ) {
        items(seriesList.size) { index ->
            val series = seriesList[index]
            ListItem(
                headlineContent = { Text(series) },
                leadingContent = { Icon(Icons.Default.Folder, null) },
                modifier = Modifier.clickable { onSeriesClick(series) }
            )
            HorizontalDivider()
        }
    }
}

@Composable
fun EmptyStateMessage(msg: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(msg, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
