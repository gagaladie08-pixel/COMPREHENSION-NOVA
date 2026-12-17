package com.gagmusic.app

import com.gagmusic.app.data.MusicRepository
import com.gagmusic.app.enrichment.*
import com.gagmusic.app.ui.theme.ThemePreferences
import com.novastats.app.data.importer.GagListenForStats
import com.novastats.app.data.importer.GagListenStatsImporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

class GagApplication : com.novastats.app.NovaStatsApp() {
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val repository by lazy { MusicRepository(this, applicationScope) }
    val themes by lazy { ThemePreferences(this) }
    val credentials by lazy { CredentialVault(this) }
    private val http by lazy { RemoteHttp() }
    val remote by lazy { RemoteSources(http, credentials::get) }
    val lyricPreferences by lazy { LyricPreferences(this) }
    val automaticLyrics by lazy { AutomaticLyrics(applicationScope, remote, persist = repository::saveAutomaticLyrics) }
    val remoteImages by lazy { RemoteImages(this, http) }
    val artistPreferences by lazy { ArtistPreferences(this) }
    val artistPortraits by lazy { PortraitCascade(applicationScope, RemotePortraitCatalog(remote), remoteImages::preparePhoto, remoteImages::previewAvailable) }
    val automaticArtists by lazy { AutomaticArtists(applicationScope, AutomaticArtistLookup(remote),
        prepare = { images -> PhotoDiscovery(remoteImages::preparePhoto).discover(images).photos },
        saveImage = remoteImages::save, discardImage = { uri -> kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { java.io.File(java.net.URI(uri)).delete() }; Unit } },
        persist = repository::saveAutomaticArtist, discoverPortraits = { request, mbid -> artistPortraits.initial(PhotoSubject(request.name, mbid)) }) }
    val translation by lazy { LocalTranslation(this) }

    /** GagMusic owns each listen event; the Stats store consumes a durable, idempotent snapshot. */
    override fun onCreate() {
        super.onCreate()
        applicationScope.launch(Dispatchers.IO) {
            combine(
                repository.data,
                repository.trackById,
                database.externalListenImportDao().highestImportedEventIdFlow(GagListenStatsImporter.SOURCE_APP),
            ) { localData, tracks, _ ->
                localData.events.asSequence().mapNotNull { event ->
                    val track = tracks[event.trackId]
                    val title = event.title.ifBlank { track?.title.orEmpty() }
                    val artist = event.artist.ifBlank { track?.artist.orEmpty() }
                    if (title.isBlank() || artist.isBlank()) return@mapNotNull null
                    GagListenForStats(
                        eventId = event.id,
                        title = title,
                        artist = artist,
                        album = event.album?.takeIf(String::isNotBlank) ?: track?.album?.takeIf(String::isNotBlank),
                        trackDurationMs = event.durationMs.takeIf { it > 0L } ?: track?.durationMs ?: 0L,
                        validatedAt = event.at,
                        albumArtist = event.albumArtist ?: track?.catalogAlbumArtist,
                    )
                }.sortedBy { it.eventId }.toList()
            }.distinctUntilChanged().collect { events ->
                if (events.isEmpty()) return@collect
                val importer = GagListenStatsImporter(database, library)
                val imported = runCatching { importer.import(events) }.getOrDefault(0)
                if (imported > 0) {
                    kotlinx.coroutines.delay(1_500)
                    runCatching { rebuilder.rebuildAll(fullBillboard = true) }
                }
            }
        }
    }
}
