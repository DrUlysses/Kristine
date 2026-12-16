package dr.ulysses.ui.views

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material3.*
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import androidx.window.core.layout.WindowSizeClass
import dr.ulysses.Logger
import dr.ulysses.entities.*
import dr.ulysses.models.MainViewModel
import dr.ulysses.network.NetworkManager
import dr.ulysses.player.Player
import dr.ulysses.ui.components.*
import dr.ulysses.ui.elements.LoadingIndicator
import dr.ulysses.ui.elements.SettingsDropdownEntry
import dr.ulysses.ui.elements.canManageLibrary
import dr.ulysses.ui.permissions.PermissionsAlert
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kristine.shared.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
fun Main() {
    val tabs = listOf(
        stringResource(Res.string.artists),
        stringResource(Res.string.songs),
        stringResource(Res.string.albums),
        stringResource(Res.string.playlists),
    )
    val pagerState = rememberPagerState(
        initialPage = 1
    ) {
        tabs.size
    }
    val searchText = stringResource(Res.string.search)
    val addPlaylistText = stringResource(Res.string.add_playlist)
    val manageUnsortedText = stringResource(Res.string.manage_unsorted)
    val editText = stringResource(Res.string.edit)
    val connectionsText = stringResource(Res.string.connections)
    val refreshSongsText = stringResource(Res.string.refresh_songs)
    val settingsText = stringResource(Res.string.settings)
    val searchTooltip = stringResource(Res.string.search_tooltip)
    val permissionsGranted = rememberSaveable {
        mutableStateOf(false)
    }
    val scope = rememberCoroutineScope()
    // Read in composition; lambdas that run later read MainViewModel.state for the current value
    val state = MainViewModel.state
    val windowSize = currentWindowSizeClass()
    // Tablets, desktop windows and phones in landscape: the tabs move to a rail at the side
    val isWide = windowSize.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_MEDIUM_LOWER_BOUND)
    // Room for a list and what's picked in it side by side
    val hasListPane = windowSize.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_EXPANDED_LOWER_BOUND)

    val artistsListState = rememberLazyListState()
    val albumsListState = rememberLazyListState()
    val playlistsListState = rememberLazyListState()

    val navStack = rememberNavBackStack(config, Songs)
    var pendingRoutes by remember {
        mutableStateOf(emptyList<NavKey>())
    }

    PermissionsAlert(
        permissionsGranted = permissionsGranted.value,
        onPermissionsChange = {
            permissionsGranted.value = it
        }
    )

    // The NavDisplay is only composed while a title is shown, so navigation waits for it
    LaunchedEffect(
        key1 = state.topBarText,
        key2 = pendingRoutes
    ) {
        if (state.topBarText != null && pendingRoutes.isNotEmpty()) {
            navStack.addAll(pendingRoutes)
            pendingRoutes = emptyList()
        }
    }

    LaunchedEffect(pagerState.currentPage) {
        if (state.topBarText == null) {
            MainViewModel.setReturningFromDetail(false)
        }
    }

    // A list's songs show beside the list where there's room
    val detailRoute = pendingRoutes.lastOrNull() ?: navStack.lastOrNull()
    val isBesideList = hasListPane && state.topBarText != null && detailRoute in LIST_DETAILS

    fun closeAll() {
        while (navStack.size > 1) {
            navStack.removeLastOrNull()
        }
        MainViewModel.closeDetail()
    }

    /**
     * Opens [route] under [title]. A pick in the list ([fromList]) replaces the detail shown beside it instead of
     * stacking on it.
     */
    fun open(
        title: String,
        route: NavKey,
        fromList: Boolean = false,
    ) {
        if (fromList && isBesideList) {
            while (navStack.size > 1) {
                navStack.removeLastOrNull()
            }
        }
        MainViewModel.openDetail(
            title = title,
            // An album opened from its artist goes back to the artist's tab
            fromTab = if (MainViewModel.state.topBarText == null || fromList) {
                pagerState.currentPage
            } else {
                MainViewModel.state.previousTabIndex
            }
        )
        pendingRoutes = listOf(route)
    }

    // A screen over the lists closes; songs shown beside the list stay
    fun showTab(index: Int) {
        if (state.topBarText != null && !isBesideList) {
            closeAll()
        }
        scope.launch {
            pagerState.animateScrollToPage(index)
        }
    }

    // Over the screen the task is started from, so back leads there as usual
    fun openTask(screen: TaskScreen) {
        if (screen == TaskScreen.Sync) {
            open(
                title = connectionsText,
                route = Connections
            )
        } else {
            open(
                title = manageUnsortedText,
                route = ManageUnsortedList
            )
        }
        val (title, route) = when (screen) {
            TaskScreen.Sync -> SYNC to SyncLibrary
            TaskScreen.AutoSort -> AUTO_SORT to AutoSortSongs
            TaskScreen.Duplicates -> RESOLVE_DUPLICATES to ManageDuplicates
            TaskScreen.MergeNames -> MERGE_NAMES to MergeNames
            TaskScreen.Unsorted -> return
        }
        MainViewModel.setTopBarText(title)
        pendingRoutes = pendingRoutes + route
    }

    fun close() {
        val leaving = navStack.lastOrNull()
        // The root stays: an empty stack crashes the next NavDisplay (back pressed before a detail's route was added)
        if (navStack.size > 1) {
            navStack.removeLastOrNull()
        }
        // These open from the unsorted list and go back to it
        if (leaving == ManageDuplicates || leaving == AutoSortSongs || leaving == MergeNames) {
            MainViewModel.setTopBarText(manageUnsortedText)
            return
        }
        if (leaving == SyncLibrary) {
            MainViewModel.setTopBarText(connectionsText)
            return
        }
        // An album opened from its artist goes back to the artist
        if (leaving == AlbumSongs && navStack.lastOrNull() == ArtistSongs) {
            MainViewModel.setTopBarText(MainViewModel.state.currentArtist)
            return
        }
        // Edits left unsaved: back to the playlist's page under its stored name
        if (leaving is ManagePlaylist && leaving.originalName != null) {
            MainViewModel.setCurrentPlaylist(MainViewModel.state.currentPlaylist.copy(name = leaving.originalName))
            MainViewModel.setTopBarText(leaving.originalName)
            return
        }
        MainViewModel.closeDetail()
        scope.launch {
            pagerState.scrollToPage(MainViewModel.state.previousTabIndex)
        }
        // Tags edited there show up in the lists, like after "Refresh songs"
        if (leaving == ManageSong || leaving == ManageUnsortedList) {
            MainViewModel.scanLibrary()
        }
    }

    fun openAlbum(
        album: AlbumRef,
        fromList: Boolean = false,
    ) {
        MainViewModel.setCurrentAlbum(album)
        open(
            title = album.title,
            route = AlbumSongs,
            fromList = fromList
        )
    }

    fun addPlaylist() {
        MainViewModel.setCurrentPlaylist(Playlist())
        open(
            title = addPlaylistText,
            route = ManagePlaylist()
        )
    }

    val canManage = canManageLibrary()
    // Below the menu's entries, each opening its screen
    val runningTasks by BackgroundTasks.running.collectAsState()

    NetworkManager.connectionError.collectAsState().value?.let { error ->
        AlertDialog(
            onDismissRequest = NetworkManager::dismissConnectionError,
            title = {
                Text("Disconnected")
            },
            text = {
                Text(error)
            },
            confirmButton = {
                TextButton(
                    onClick = NetworkManager::dismissConnectionError
                ) {
                    Text("OK")
                }
            }
        )
    }

    NavigationSuiteScaffold(
        layoutType = if (isWide) {
            NavigationSuiteType.NavigationRail
        } else {
            NavigationSuiteType.None
        },
        navigationSuiteItems = {
            tabs.forEachIndexed { index, title ->
                item(
                    selected = pagerState.currentPage == index,
                    onClick = {
                        showTab(index)
                    },
                    icon = {
                        Icon(
                            imageVector = TAB_ICONS[index],
                            contentDescription = null
                        )
                    },
                    label = {
                        Text(title)
                    }
                )
            }
        }
    ) {
        Scaffold(
            topBar = {
                TabMenu(
                    pagerState = pagerState,
                    topText = state.topBarText,
                    tabs = tabs,
                    // A rail at the side has them
                    showTabs = !isWide,
                    navigateUp = ::close,
                    actions = {
                        val route = navStack.lastOrNull()
                        if (route is ManagePlaylist) {
                            IconButton(
                                onClick = {
                                    scope.launch {
                                        val playlist = MainViewModel.state.currentPlaylist
                                        // The screen shows why under the name
                                        if (
                                            playlistNameError(
                                                name = playlist.name,
                                                originalName = route.originalName,
                                                playlists = MainViewModel.state.currentPlaylists
                                            ) != null
                                        ) {
                                            return@launch
                                        }
                                        // Fails when the server took the name meanwhile; the user stays on the screen
                                        runCatching {
                                            PlaylistRepository.save(
                                                playlist = playlist,
                                                oldName = route.originalName
                                            )
                                        }.onFailure {
                                            currentCoroutineContext().ensureActive()
                                            Logger.e(it) {
                                                "Saving playlist ${playlist.name} failed"
                                            }
                                        }.onSuccess {
                                            MainViewModel.loadPlaylists()
                                            if (route.originalName == null) {
                                                close()
                                            } else {
                                                // Back to the playlist's page, under its new name
                                                navStack.removeLastOrNull()
                                                MainViewModel.setTopBarText(playlist.name)
                                            }
                                        }
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = "Save playlist"
                                )
                            }
                        }
                    },
                    menuEntries = listOf(
                        SettingsDropdownEntry(
                            text = manageUnsortedText,
                            icon = Icons.Default.EditNote,
                            enabled = canManage,
                            onClick = {
                                open(
                                    title = manageUnsortedText,
                                    route = ManageUnsortedList
                                )
                            }
                        ),
                        SettingsDropdownEntry(
                            text = connectionsText,
                            icon = Icons.Default.Link,
                            onClick = {
                                open(
                                    title = connectionsText,
                                    route = Connections
                                )
                            }
                        ),
                        SettingsDropdownEntry(
                            text = refreshSongsText,
                            icon = Icons.Default.Refresh,
                            enabled = canManage,
                            onClick = MainViewModel::scanLibrary
                        ),
                        SettingsDropdownEntry(
                            text = settingsText,
                            icon = Icons.Default.Settings,
                            onClick = {
                                open(
                                    title = settingsText,
                                    route = Settings
                                )
                            }
                        )
                    ) + runningTasks.map { task ->
                        SettingsDropdownEntry(
                            text = task.text,
                            icon = Icons.Default.Sync,
                            onClick = {
                                openTask(task.screen)
                            }
                        )
                    }
                )
            },
            content = { innerPadding ->
                Row(
                    modifier = Modifier.padding(innerPadding)
                ) {
                    // Narrow, a detail replaces the lists; wide, a list's songs show beside it
                    if (state.topBarText == null || isBesideList) {
                        Box(
                            contentAlignment = Alignment.TopCenter,
                            modifier = if (isBesideList) {
                                Modifier.width(LIST_PANE_WIDTH)
                            } else {
                                Modifier.weight(1f)
                            }
                        ) {
                            HorizontalPager(
                                modifier = Modifier.widthIn(max = MAX_CONTENT_WIDTH).fillMaxSize(),
                                state = pagerState,
                                // Tabs stay composed: a revisit doesn't sort the library or load covers again
                                beyondViewportPageCount = tabs.size - 1
                            ) { page ->
                                when (page) {
                                    0 -> if (state.isLoadingSongs) {
                                        LoadingIndicator()
                                    } else {
                                        ArtistsList(
                                            library = state.allSongs,
                                            listState = artistsListState,
                                            initialLoad = !state.returningFromDetail,
                                            onArtistClicked = { artist ->
                                                MainViewModel.setCurrentArtist(artist)
                                                open(
                                                    title = artist,
                                                    route = ArtistSongs,
                                                    fromList = true
                                                )
                                            }
                                        )
                                    }

                                    1 -> if (state.isLoadingSongs) {
                                        LoadingIndicator()
                                    } else {
                                        val songs = remember(state.allSongs) {
                                            state.allSongs.sortedWith(byTitle)
                                        }
                                        SongsList(
                                            songs = songs,
                                            onClick = { song ->
                                                Player.startQueue(
                                                    songs = songs,
                                                    first = song
                                                )
                                            },
                                            scrollLabel = {
                                                indexLetter(it.title)
                                            }
                                        )
                                    }

                                    2 -> if (state.isLoadingSongs) {
                                        LoadingIndicator()
                                    } else {
                                        AlbumsList(
                                            library = state.allSongs,
                                            listState = albumsListState,
                                            initialLoad = !state.returningFromDetail,
                                            onAlbumClicked = { album ->
                                                openAlbum(
                                                    album = album,
                                                    fromList = true
                                                )
                                            }
                                        )
                                    }

                                    3 -> {
                                        // Loads right away, as an unloaded page's indicator animates off screen and slows the
                                        // other tabs; again on each visit for playlists changed elsewhere
                                        LaunchedEffect(pagerState.currentPage == page) {
                                            MainViewModel.loadPlaylists()
                                        }

                                        if (state.isLoadingPlaylists) {
                                            LoadingIndicator()
                                        } else {
                                            PlaylistsList(
                                                playlists = state.currentPlaylists,
                                                listState = playlistsListState,
                                                initialLoad = !state.returningFromDetail,
                                                onPlaylistsChanged = {
                                                    MainViewModel.loadPlaylists()
                                                },
                                                onQueueClicked = {
                                                    open(
                                                        title = CURRENT_QUEUE,
                                                        route = CurrentQueue,
                                                        fromList = true
                                                    )
                                                }.takeIf {
                                                    Player.state.currentPlaylist.songs.isNotEmpty()
                                                },
                                                onPlaylistClicked = { playlist ->
                                                    MainViewModel.setCurrentPlaylist(playlist)
                                                    open(
                                                        title = playlist.name,
                                                        route = PlaylistSongs,
                                                        fromList = true
                                                    )
                                                },
                                                onDraft = { draft ->
                                                    MainViewModel.setCurrentPlaylist(draft)
                                                    open(
                                                        title = addPlaylistText,
                                                        route = ManagePlaylist()
                                                    )
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (isBesideList) {
                        VerticalDivider()
                    }
                    if (state.topBarText != null) {
                        Box(
                            contentAlignment = Alignment.TopCenter,
                            modifier = Modifier.weight(1f)
                        ) {
                            NavDisplay(
                                modifier = Modifier.widthIn(max = MAX_CONTENT_WIDTH).fillMaxSize(),
                                backStack = navStack,
                                // The system back does what the top bar's back arrow does
                                onBack = ::close,
                                entryProvider = entryProvider {
                                    // The stack's root, shown only until a detail's route is added: the pager has the lists
                                    entry<Songs> {}
                                    entry<ArtistSongs> {
                                        ArtistView(
                                            artist = state.currentArtist,
                                            allSongs = state.allSongs,
                                            onAlbumClick = ::openAlbum,
                                            onRemoved = ::close
                                        )
                                    }
                                    entry<AlbumSongs> {
                                        AlbumView(
                                            album = state.currentAlbum,
                                            allSongs = state.allSongs,
                                            onRemoved = ::close
                                        )
                                    }
                                    entry<PlaylistSongs> {
                                        var songs by remember {
                                            mutableStateOf(emptyList<Song>())
                                        }
                                        LaunchedEffect(state.currentPlaylist.name) {
                                            songs = MainViewModel.playlistSongs(state.currentPlaylist.name)
                                        }
                                        SongsList(
                                            songs = songs,
                                            onClick = { song ->
                                                Player.startQueue(
                                                    songs = songs,
                                                    first = song
                                                )
                                            }
                                        )
                                    }
                                    entry<CurrentQueue> {
                                        SongsList(
                                            songs = Player.state.currentPlaylist.songs,
                                            // A song of the queue: the player jumps to it instead of starting a new queue
                                            onClick = Player::onPlaySongCommand,
                                            // A server's queue is changed on the server
                                            action = if (Player.state.isRemotePlaying) {
                                                null
                                            } else {
                                                { song ->
                                                    IconButton(
                                                        onClick = {
                                                            Player.onRemoveFromQueueCommand(song)
                                                        }
                                                    ) {
                                                        Icon(
                                                            imageVector = Icons.Rounded.RemoveCircleOutline,
                                                            contentDescription = "Remove from queue"
                                                        )
                                                    }
                                                }
                                            }
                                        )
                                    }
                                    entry<Search> {
                                        Search(
                                            onPlaylistClicked = { playlist ->
                                                playlist as Playlist
                                                MainViewModel.setCurrentPlaylist(playlist)
                                                MainViewModel.setTopBarText(playlist.name)
                                                navStack.add(PlaylistSongs)
                                            },
                                            onQueryChanged = { query ->
                                                MainViewModel.setTopBarText(query.ifEmpty {
                                                    searchText
                                                })
                                            }
                                        )
                                    }
                                    entry<ManagePlaylist> { key ->
                                        ManagePlaylist(
                                            playlist = state.currentPlaylist,
                                            onPlaylistChanged = MainViewModel::setCurrentPlaylist,
                                            nameError = playlistNameError(
                                                name = state.currentPlaylist.name,
                                                originalName = key.originalName,
                                                playlists = state.currentPlaylists
                                            ),
                                            onImported = ::close,
                                            onDelete = key.originalName?.let { name ->
                                                {
                                                    scope.launch {
                                                        runCatching {
                                                            PlaylistRepository.delete(name)
                                                        }.onFailure {
                                                            currentCoroutineContext().ensureActive()
                                                            Logger.e(it) {
                                                                "Deleting playlist $name failed"
                                                            }
                                                        }
                                                        MainViewModel.loadPlaylists()
                                                        // Its page goes too: back to the list
                                                        navStack.removeLastOrNull()
                                                        close()
                                                    }
                                                }
                                            }
                                        )
                                    }
                                    entry<ManageUnsortedList> {
                                        var unsortedSongs by remember {
                                            mutableStateOf<List<Song>?>(null)
                                        }
                                        // Also after returning from Duplicates, which may have removed some
                                        LaunchedEffect(Unit) {
                                            unsortedSongs = SongRepository.getByNotState(Song.State.Sorted)
                                        }
                                        val songs = unsortedSongs
                                        if (songs != null) {
                                            ManageUnsortedList(
                                                unsortedSongs = songs,
                                                onDuplicatesClick = {
                                                    MainViewModel.setTopBarText(RESOLVE_DUPLICATES)
                                                    navStack.add(ManageDuplicates)
                                                },
                                                onAutoSortClick = {
                                                    MainViewModel.setTopBarText(AUTO_SORT)
                                                    navStack.add(AutoSortSongs)
                                                },
                                                onMergeNamesClick = {
                                                    MainViewModel.setTopBarText(MERGE_NAMES)
                                                    navStack.add(MergeNames)
                                                },
                                                onClick = { song ->
                                                    MainViewModel.setSelectedSong(song)
                                                    navStack.add(ManageSong)
                                                }
                                            )
                                        } else {
                                            LoadingIndicator()
                                        }
                                    }
                                    entry<ManageDuplicates> {
                                        ManageDuplicates()
                                    }
                                    entry<AutoSortSongs> {
                                        AutoSortView()
                                    }
                                    entry<MergeNames> {
                                        MergeNamesView()
                                    }
                                    entry<ManageSong> {
                                        var unsortedSongs by remember {
                                            mutableStateOf(emptyList<Song>())
                                        }
                                        LaunchedEffect(Unit) {
                                            val opened = MainViewModel.state.selectedSong
                                            // Only songs with their file; the others wait in Missing files
                                            val unsorted = SongRepository.getByNotState(Song.State.Sorted)
                                                .filter {
                                                    it.state != Song.State.NotDownloaded
                                                }
                                            // A song opened from the player may be sorted already: it comes first, then the unsorted ones
                                            unsortedSongs = if (
                                                opened == null ||
                                                unsorted.any {
                                                    it.path == opened.path
                                                }
                                            ) {
                                                unsorted
                                            } else {
                                                listOf(opened) + unsorted
                                            }
                                        }
                                        val currentSong = state.selectedSong
                                        // By path: the selected song is a draft whose title/artist may differ from the list's copy
                                        val currentSongIndex = unsortedSongs.indexOfFirst {
                                            it.path == currentSong?.path
                                        }

                                        // Another song takes the screen, so the one being left leaves the queue if it plays
                                        fun showSong(index: Int) {
                                            if (currentSong != null && Player.state.currentSong?.path == currentSong.path) {
                                                Player.onRemoveFromQueueCommand(currentSong)
                                            }
                                            val next = unsortedSongs.getOrNull(index)
                                            if (next == null) {
                                                // Past the last song there is nothing left to manage
                                                MainViewModel.setSelectedSong(null)
                                                close()
                                                return
                                            }
                                            MainViewModel.setSelectedSong(next)
                                        }
                                        if (currentSong != null && unsortedSongs.isNotEmpty()) {
                                            ManageUnsortedSong(
                                                song = currentSong,
                                                unsortedSongs = unsortedSongs,
                                                onSongEdited = MainViewModel::setSelectedSong,
                                                onSave = { saved ->
                                                    scope.launch {
                                                        // At its new path once filed in its Artist / Album folder
                                                        val filed = MainViewModel.saveSong(saved)
                                                        unsortedSongs = unsortedSongs.map {
                                                            if (it.path == saved.path) {
                                                                filed
                                                            } else {
                                                                it
                                                            }
                                                        }
                                                        if (MainViewModel.state.selectedSong?.path == saved.path) {
                                                            MainViewModel.setSelectedSong(filed)
                                                        }
                                                    }
                                                },
                                                onNextSong = {
                                                    showSong(currentSongIndex + 1)
                                                },
                                                onPreviousSong = {
                                                    showSong(currentSongIndex - 1)
                                                },
                                                // The song is gone: the next one takes its place, as after Save & Next
                                                onRemoved = {
                                                    if (Player.state.currentSong?.path == currentSong.path) {
                                                        Player.onRemoveFromQueueCommand(currentSong)
                                                    }
                                                    unsortedSongs = unsortedSongs.filter {
                                                        it.path != currentSong.path
                                                    }
                                                    val next = unsortedSongs.getOrNull(currentSongIndex)
                                                    MainViewModel.setSelectedSong(next)
                                                    if (next == null) {
                                                        close()
                                                    }
                                                }
                                            )
                                        } else {
                                            LoadingIndicator()
                                        }
                                    }
                                    entry<Connections> {
                                        Connections(
                                            onSync = {
                                                MainViewModel.setTopBarText(SYNC)
                                                navStack.add(SyncLibrary)
                                            }
                                        )
                                    }
                                    entry<SyncLibrary> {
                                        SyncView()
                                    }
                                    entry<Settings> {
                                        Settings(
                                            onPendingSaveJobsChanged = MainViewModel::setPendingSaveJobs
                                        )
                                    }
                                }
                            )
                        }
                    }
                }
            },
            bottomBar = {
                Player(
                    onManageSong = { song ->
                        scope.launch {
                            // The player's copy has no artwork; saving it would erase the stored one
                            val stored = SongRepository.getByPathOrNull(song.path) ?: return@launch
                            MainViewModel.setSelectedSong(stored)
                            open(
                                title = editText,
                                route = ManageSong
                            )
                        }
                    }
                )
            },
            floatingActionButton = {
                val route = navStack.lastOrNull()
                when {
                    route == Search ->
                        FloatingActionButton(
                            onClick = ::close
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = searchTooltip
                            )
                        }

                    route == PlaylistSongs ->
                        FloatingActionButton(
                            onClick = {
                                scope.launch {
                                    val playlist = MainViewModel.state.currentPlaylist
                                    // Read again: unsaved edits of an earlier visit may still be in the current playlist
                                    MainViewModel.setCurrentPlaylist(
                                        playlist.copy(
                                            songs = MainViewModel.playlistSongs(playlist.name),
                                            artwork = PlaylistRepository.getArtwork(playlist.name)
                                        )
                                    )
                                    MainViewModel.setTopBarText(editText)
                                    navStack.add(ManagePlaylist(originalName = playlist.name))
                                }
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Edit,
                                contentDescription = editText
                            )
                        }

                    route == ManageSong ->
                        FloatingActionButton(
                            onClick = {
                                scope.launch {
                                    MainViewModel.state.selectedSong?.let {
                                        MainViewModel.saveSong(it)
                                    }
                                    MainViewModel.setSelectedSong(null)
                                    close()
                                }
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = editText
                            )
                        }

                    // Saves from the top bar: a FAB would cover the list's last songs
                    route is ManagePlaylist -> {}

                    route == ManageUnsortedList -> UnsortedFabMenu()

                    route == CurrentQueue ->
                        FloatingActionButton(
                            onClick = {
                                // The new playlist screen, with the queue's songs already in it
                                MainViewModel.setCurrentPlaylist(
                                    Playlist(
                                        songs = Player.state.currentPlaylist.songs
                                    )
                                )
                                open(
                                    title = addPlaylistText,
                                    route = ManagePlaylist()
                                )
                            }
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                                contentDescription = "Save as playlist"
                            )
                        }

                    route == Settings ->
                        FloatingActionButton(
                            onClick = {
                                scope.launch {
                                    MainViewModel.state.pendingSaveJobs.joinAll()
                                    close()
                                }
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = searchTooltip
                            )
                        }

                    pagerState.currentPage == 3 ->
                        FloatingActionButton(
                            onClick = ::addPlaylist
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Add,
                                contentDescription = addPlaylistText
                            )
                        }

                    else -> Column(
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        val playable = state.allSongs.filter {
                            it.state != Song.State.NotDownloaded
                        }
                        // The songs tab plays the whole library shuffled
                        if (state.topBarText == null && pagerState.currentPage == 1 && playable.isNotEmpty()) {
                            SmallFloatingActionButton(
                                onClick = {
                                    Player.setShuffle(true)
                                    Player.startQueue(
                                        songs = playable,
                                        first = playable.random()
                                    )
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Shuffle,
                                    contentDescription = "Shuffle all songs"
                                )
                            }
                        }
                        FloatingActionButton(
                            onClick = {
                                open(
                                    title = searchText,
                                    route = Search
                                )
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Search,
                                contentDescription = searchTooltip
                            )
                        }
                    }
                }
            }
        )
    }
}

// Beside the lists where there's room: what a pick in the Artists, Albums or Playlists tab shows
private val LIST_DETAILS = setOf<NavKey>(
    ArtistSongs,
    AlbumSongs,
    PlaylistSongs,
    CurrentQueue
)

// The list beside a detail is as wide as a phone's
private val LIST_PANE_WIDTH = 360.dp

// Lines stay readable in wide windows
private val MAX_CONTENT_WIDTH = 840.dp

// In the order of the tabs
private val TAB_ICONS = listOf(
    Icons.Default.Person,
    Icons.Default.MusicNote,
    Icons.Default.Album,
    Icons.AutoMirrored.Filled.QueueMusic
)
