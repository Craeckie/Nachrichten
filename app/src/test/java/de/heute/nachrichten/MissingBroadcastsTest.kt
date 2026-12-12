package de.heute.nachrichten

import de.heute.nachrichten.data.Episode
import de.heute.nachrichten.data.ZdfClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

/**
 * The Mediathek collection page skips days (Dec 2026: newest listed was 8 Dec while 9–11 Dec
 * were online). [ZdfClient.fillMissingBroadcasts] fills those gaps by probing PTMD by date.
 */
class MissingBroadcastsTest {

    private fun pageEpisode(yymmdd: String, date: String) = Episode(
        title = "ZDF heute Sendung vom …",
        canonical = "heute-19-uhr-vom-$yymmdd",
        sharingUrl = "https://www.zdf.de/share/$yymmdd",
        ptmdTemplate = "/tmd/2/{playerId}/vod/ptmd/mediathek/${yymmdd}_1900_sendung_h19/3",
        vodMediaType = "DEFAULT",
        date = date,
    )

    private val dec08 = pageEpisode("261208", "2026-12-08T18:00:00.000000+00:00")
    private val dec03 = pageEpisode("261203", "2026-12-03T18:00:00.000000+00:00")
    private val today = LocalDate.of(2026, 12, 12)

    private fun template(yymmdd: String) =
        "/tmd/2/{playerId}/vod/ptmd/mediathek/${yymmdd}_1900_sendung_h19/1"

    @Test
    fun derivesPatternFromPageTemplate() {
        val p = ZdfClient.broadcastPattern(dec08.ptmdTemplate)!!
        assertEquals(template("261211"), p.templateFor(LocalDate.of(2026, 12, 11)))
        assertEquals(19, p.hour)
        assertEquals(0, p.minute)
    }

    @Test
    fun derivesPatternForOtherEditionsAndDgs() {
        val h17 = ZdfClient.broadcastPattern("/tmd/2/{playerId}/vod/ptmd/mediathek/261211_1700_sendung_h17/2")!!
        assertEquals(
            "/tmd/2/{playerId}/vod/ptmd/mediathek/261210_1700_sendung_h17/1",
            h17.templateFor(LocalDate.of(2026, 12, 10)),
        )
        val dgs = ZdfClient.broadcastPattern("/tmd/2/{playerId}/vod/ptmd/mediathek/261208_1900_sendung_h19_dgs/3")!!
        assertEquals(
            "/tmd/2/{playerId}/vod/ptmd/mediathek/261210_1900_sendung_h19_dgs/1",
            dgs.templateFor(LocalDate.of(2026, 12, 10)),
        )
    }

    @Test
    fun noPatternForNonBroadcastTemplates() {
        assertNull(ZdfClient.broadcastPattern("/tmd/2/{playerId}/vod/ptmd/mediathek/261208_1900_clip_1_h19/1"))
        assertNull(ZdfClient.broadcastPattern("/tmd/2/{playerId}/vod/ptmd/mediathek/ep200/1"))
    }

    @Test
    fun fillsSkippedDaysNewestFirst() {
        val online = setOf("261209", "261210", "261211").map(::template).toSet()
        val probed = mutableListOf<String>()
        val result = ZdfClient.fillMissingBroadcasts(
            listOf(dec08, dec03), today = today, limit = 5,
        ) { t -> probed += t; t in online }

        assertEquals(
            listOf("261211_1900_sendung_h19", "261210_1900_sendung_h19", "261209_1900_sendung_h19",
                "heute-19-uhr-vom-261208", "heute-19-uhr-vom-261203"),
            result.map { it.canonical },
        )
        val top = result.first()
        assertEquals("ZDF heute Sendung vom 11. Dezember 2026", top.title)
        assertEquals(template("261211"), top.ptmdTemplate)
        assertEquals("DEFAULT", top.vodMediaType)
        assertEquals("2026-12-11T19:00:00+01:00", top.date)
        assertNull(top.sharingUrl)
        // the day already on the page is never probed; today and the 6 days before are
        assertEquals(false, template("261208") in probed)
        assertEquals(true, template("261212") in probed)
        assertEquals(true, template("261206") in probed)
        assertEquals(false, template("261205") in probed)
    }

    @Test
    fun honorsLimitAfterMerging() {
        val result = ZdfClient.fillMissingBroadcasts(listOf(dec08, dec03), today = today, limit = 2) { true }
        assertEquals(listOf("261212_1900_sendung_h19", "261211_1900_sendung_h19"), result.map { it.canonical })
    }

    @Test
    fun failingProbeSkipsOnlyThatDay() {
        val result = ZdfClient.fillMissingBroadcasts(listOf(dec08), today = today, limit = 5) { t ->
            if (t == template("261210")) throw RuntimeException("boom")
            t == template("261210") || t == template("261211")
        }
        assertEquals(
            listOf("261211_1900_sendung_h19", "heute-19-uhr-vom-261208"),
            result.map { it.canonical },
        )
    }

    @Test
    fun pageWithoutRecognisablePatternIsReturnedUnchanged() {
        val odd = dec08.copy(ptmdTemplate = "/tmd/2/{playerId}/vod/ptmd/mediathek/ep200/1")
        val result = ZdfClient.fillMissingBroadcasts(listOf(odd), today = today, limit = 5) { true }
        assertEquals(listOf(odd), result)
    }

    @Test
    fun summerDatesUseSummerTimeOffset() {
        val june = pageEpisode("260610", "2026-06-10T17:00:00.000000+00:00")
        val result = ZdfClient.fillMissingBroadcasts(
            listOf(june), today = LocalDate.of(2026, 6, 11), limit = 5,
        ) { it == template("260611") }
        assertEquals("2026-06-11T19:00:00+02:00", result.first().date)
        assertEquals("ZDF heute Sendung vom 11. Juni 2026", result.first().title)
    }
}
