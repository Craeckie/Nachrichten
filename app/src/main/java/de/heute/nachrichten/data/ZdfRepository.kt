package de.heute.nachrichten.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

/**
 * Orchestrates the two-phase resolve, lazily:
 *  - [loadEpisodes] does ONE page fetch (cheap) and caches the short-lived player token. The
 *    page skips days, so it then probes PTMD (small GETs, concurrently) for the missing ones
 *    of the last week — see [ZdfClient.fillMissingBroadcasts].
 *  - [resolveStreamUrl] only hits the PTMD API when an episode is actually tapped.
 *
 * All work runs on [Dispatchers.IO]. The token (~2 days TTL) is never persisted; it lives only
 * for the session and is refreshed on demand if missing.
 *
 * `open` only so tests can stand in a fake for the network.
 */
open class ZdfRepository {

    @Volatile
    private var apiToken: String? = null

    open suspend fun loadEpisodes(
        pageUrl: String = ZdfClient.DEFAULT_PAGE,
        limit: Int = 5,
    ): List<Episode> = withContext(Dispatchers.IO) {
        val html = ZdfClient.fetchPage(pageUrl)
        val token = ZdfClient.extractApiToken(html).also { apiToken = it }
        // Fetch beyond limit: page entries older than the filled-in days must not crowd them out.
        val pageEpisodes = ZdfClient.findEpisodes(html, limit + LOOKBACK_DAYS)
        val today = LocalDate.now(ZoneId.of("Europe/Berlin"))
        val found = ZdfClient.missingBroadcastTemplates(pageEpisodes, today, LOOKBACK_DAYS)
            .map { t -> async { t.takeIf { ZdfClient.ptmdExists(t, token) } } }
            .awaitAll().filterNotNull().toSet()
        ZdfClient.fillMissingBroadcasts(pageEpisodes, today, limit, LOOKBACK_DAYS) { it in found }
    }

    private companion object {
        const val LOOKBACK_DAYS = 7
    }

    suspend fun resolveStreamUrl(
        episode: Episode,
        playerId: String = ZdfClient.DEFAULT_PLAYER_ID,
        preferredQuality: String? = null,
    ): String = withContext(Dispatchers.IO) {
        val token = apiToken ?: ZdfClient.extractApiToken(ZdfClient.fetchPage(ZdfClient.DEFAULT_PAGE))
            .also { apiToken = it }
        val streams = ZdfClient.collectStreams(ZdfClient.fetchPtmd(episode.ptmdTemplate, token, playerId))
        if (streams.isEmpty()) throw ZdfException("PTMD contained no stream URLs.")
        val best = ZdfClient.pickBestProgressive(streams, preferredQuality)
            ?: ZdfClient.pickBestHls(streams)
            ?: throw ZdfException("No usable stream found.")
        best.uri ?: throw ZdfException("Selected stream has no URL.")
    }
}
