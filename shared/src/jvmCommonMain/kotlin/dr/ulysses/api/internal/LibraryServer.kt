package dr.ulysses.api.internal

import dr.ulysses.Logger
import dr.ulysses.api.external.LanguageModel
import dr.ulysses.api.external.audioFingerprint
import dr.ulysses.entities.*
import dr.ulysses.models.MainViewModel
import dr.ulysses.network.DeviceAccess
import dr.ulysses.network.SOCKET_PROTOCOL
import dr.ulysses.network.closeOnRemoval
import io.ktor.http.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.websocket.*
import io.ktor.websocket.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlin.time.Duration.Companion.milliseconds

/**
 * Serves [LibraryRoutes]: each route runs the function this device's own screens use. Clients may only touch songs
 * of this library, and organizing or sorting only does what this device planned itself.
 */
internal fun Route.libraryApi() {
    serve(LibraryRoutes.SONGS) { _: Unit ->
        SongRepository.getAllSongs()
    }
    serve(LibraryRoutes.SONGS_BY_NOT_STATE) { state: Song.State ->
        SongRepository.getByNotState(state)
    }
    serve(LibraryRoutes.SONG_BY_PATH) { path: String ->
        SongRepository.getByPathOrNull(path)
    }
    serve(LibraryRoutes.SONGS_SEARCH) { query: String ->
        SongRepository.search(query)
    }
    serve(LibraryRoutes.SONG_REMOVE) { request: RemoveRequest ->
        // Only a song of this library, which the request names by its path here
        val stored = ownSong(request.song.path)
        SongRepository.remove(
            song = stored,
            deleteFile = request.deleteFile
        )
    }
    serve(LibraryRoutes.SONG_SAVE) { request: SaveRequest ->
        ownSong(request.song.path)
        checkNotNull(
            MainViewModel.saveSong(
                song = request.song,
                sort = request.sort
            )
        ) {
            "The file can't be changed"
        }
    }
    serve(LibraryRoutes.FINGERPRINT) { path: String ->
        ownSong(path)
        audioFingerprint(path)
    }
    serve(LibraryRoutes.RAW_FINGERPRINT) { path: String ->
        ownSong(path)
        SongFingerprints.of(path)
    }
    serve(LibraryRoutes.RHYTHM) { path: String ->
        ownSong(path)
        SongRhythms.of(path)
    }
    serve(LibraryRoutes.BETTER_RHYTHM) { path: String ->
        ownSong(path)
        SongRhythms.better(path)
    }
    serve(LibraryRoutes.SAME_SOUND) { prints: List<IntArray> ->
        val sorted = SongRepository.getAllSongs().filter {
            it.state == Song.State.Sorted
        }
        val stored = SongRepository.fingerprints()
        prints.map {
            SongFingerprints.sameSound(
                print = it,
                songs = sorted,
                stored = stored
            )
        }
    }
    serve(LibraryRoutes.SCAN) { _: Unit ->
        LibraryScan.run()
        Unit
    }

    serve(LibraryRoutes.PLAYLISTS) { _: Unit ->
        PlaylistRepository.getAllPlaylists()
    }
    serve(LibraryRoutes.PLAYLIST_SONGS) { name: String ->
        PlaylistRepository.getPlaylistSongs(name)
    }
    serve(LibraryRoutes.PLAYLIST_ARTWORK) { name: String ->
        PlaylistRepository.getArtwork(name)
    }
    serve(LibraryRoutes.PLAYLISTS_SEARCH) { query: String ->
        PlaylistRepository.search(query)
    }
    serve(LibraryRoutes.PLAYLIST_SAVE) { request: PlaylistSaveRequest ->
        PlaylistRepository.save(
            playlist = request.playlist,
            oldName = request.oldName
        )
    }
    serve(LibraryRoutes.PLAYLIST_DELETE) { name: String ->
        PlaylistRepository.delete(name)
    }

    serve(LibraryRoutes.ORGANIZE_PLAN) { _: Unit ->
        planOrganize()
    }
    serve(LibraryRoutes.ORGANIZE) { paths: List<String> ->
        organize(planOrganize()?.moves.orEmpty().filter {
            it.song.path in paths
        })
    }
    serve(LibraryRoutes.DUPLICATES_RESOLVE) { request: ResolveRequest ->
        val library = SongRepository.getAllSongs().mapTo(HashSet()) {
            it.path
        }
        require(request.group.songs.all {
            it.path in library
        }) {
            "Not in the library"
        }
        resolveDuplicates(
            group = request.group,
            keep = request.keep.map {
                request.group.recordings[it]
            }
        )
    }

    serve(LibraryRoutes.SETTINGS) { _: Unit ->
        SettingsRepository.getAll().filter {
            it.key !in DEVICE_SECRETS
        }
    }
    serve(LibraryRoutes.SETTING_SAVE) { setting: Setting ->
        require(setting.key !in DEVICE_SECRETS) {
            "Not a setting for clients"
        }
        SettingsRepository.upsert(setting)
        Unit
    }
    serve(LibraryRoutes.DEVICE_REMOVE) { id: String ->
        DeviceAccess.remove(id)
    }
    serve(LibraryRoutes.TAGS_OF) { path: String ->
        TagRepository.ownOf(path)
    }
    serve(LibraryRoutes.TAGS_ALL) { _: Unit ->
        TagRepository.ownAll()
    }
    serve(LibraryRoutes.TAG_EDIT) { edit: TagEdit ->
        TagRepository.ownEdit(edit)
        Unit
    }
    serve(LibraryRoutes.AI_ASK) { request: AskRequest ->
        LanguageModel.ask(
            system = request.system,
            prompt = request.prompt,
            asJson = request.asJson
        )
    }

    webSocket(
        path = LibraryRoutes.TASKS_ROUTE,
        protocol = SOCKET_PROTOCOL
    ) {
        closeOnRemoval()
        // Every client sees the state of the long tasks, whoever started them
        launch {
            AutoSort.state.collect { state ->
                send(AutoSortUpdate(state))
                // A state flow drops the states missed while waiting: hundreds of lookups a minute become a few states a second
                delay(UPDATE_INTERVAL)
            }
        }
        launch {
            NameMerger.progress.collect {
                send(MergeUpdate(it))
            }
        }
        launch {
            Tagger.state.collect {
                send(TagsUpdate(it))
            }
        }
        launch {
            SongDownloader.status.collect {
                send(DownloadsUpdate(it))
            }
        }
        for (frame in incoming) {
            if (frame !is Frame.Text) {
                continue
            }
            // A malformed or unknown command must not drop the client
            runCatching {
                Json.decodeFromString<TaskCommand>(frame.readText())
            }.onSuccess {
                handle(it)
            }.onFailure {
                Logger.e(it) {
                    "Ignoring malformed task command"
                }
            }
        }
    }
}

/**
 * The song of this library at [path]; fails for any other path, so clients can't reach other files.
 */
private suspend fun ownSong(path: String) = requireNotNull(SongRepository.getByPathOrNull(path)) {
    "Not in the library"
}

private suspend fun WebSocketServerSession.handle(command: TaskCommand) {
    when (command) {
        is StartAutoSortCommand -> AutoSort.start(command.clientLibrary)
        is LookFurtherCommand -> if (command.isOn) {
            AutoSort.lookFurther()
        } else {
            AutoSort.stopLookingFurther()
        }

        is SortProposalsCommand -> AutoSort.sort(AutoSort.state.value.matches.filter {
            it.song.path in command.paths
        })

        FindDuplicatesCommand -> launch {
            val groups = findDuplicates { step, done, total ->
                outgoing.trySend(
                    frame(
                        DuplicatesProgress(
                            step = step,
                            done = done,
                            total = total
                        )
                    )
                )
            }
            send(DuplicatesFound(groups))
        }

        is TagSongsCommand -> Tagger.start()

        is MergeNamesCommand -> NameMerger.merge(
            ids = command.ids,
            names = command.names
        )

        is MergeIntoCommand -> NameMerger.mergeInto(
            songs = command.songs.mapNotNull {
                SongRepository.getByPathOrNull(it.path)
            },
            album = command.album,
            artist = command.artist
        )

        // This library's entry, so a client can't make it replace a file that's there
        is DownloadCommand -> SongRepository.getByPathOrNull(command.song.path)?.let(SongDownloader::download)

        is DownloadFromLinkCommand -> SongDownloader.downloadFromLink(
            link = command.link,
            artist = command.artist,
            album = command.album,
            title = command.title
        )

        is DownloadLinkCommand -> SongDownloader.downloadLink(
            link = command.link,
            playlist = command.playlist
        )

        RepairCoversCommand -> launch {
            repairCovers().collect {
                send(MaintenanceUpdate(it))
            }
        }

        RemoveMissingSongsCommand -> launch {
            SongRepository.removeNonExistingSongs().collect {
                send(MaintenanceUpdate(it))
            }
        }

        UpdateDurationsCommand -> launch {
            SongRepository.updateSongDurations().collect {
                send(MaintenanceUpdate(it))
            }
        }
    }
}

private suspend fun WebSocketServerSession.send(update: TaskUpdate) = send(frame(update))

private fun frame(update: TaskUpdate) = Frame.Text(Json.encodeToString(update))

/**
 * A POST route that runs [handle] on the JSON body and answers with its result as JSON.
 */
private inline fun <reified B, reified T> Route.serve(
    path: String,
    crossinline handle: suspend (B) -> T,
) = post(path) {
    // A scan takes minutes: the client hears so at once and asks again, instead of timing out
    if (LibraryScan.isRunning) {
        return@post call.respond(HttpStatusCode.ServiceUnavailable)
    }
    val result = handle(Json.decodeFromString<B>(call.receiveText()))
    call.respondText(
        text = Json.encodeToString(result),
        contentType = ContentType.Application.Json
    )
}

private val UPDATE_INTERVAL = 500.milliseconds
