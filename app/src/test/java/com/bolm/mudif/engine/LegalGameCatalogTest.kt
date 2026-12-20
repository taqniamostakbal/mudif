package com.bolm.mudif.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.StringReader

class LegalGameCatalogTest {

    @Test
    fun flathubKeepsFreeArchOnlyAndUnknownSize() {
        val json = """{"hits":[
          {"name":"Quadrapassel","summary":"Fit blocks","app_id":"org.gnome.Quadrapassel",
           "is_free_license":true,"arches":["x86_64","aarch64"],
           "icon":"https://dl.flathub.org/icon.png","project_license":"GPL-3.0+",
           "sub_categories":["BlocksGame"]},
          {"name":"Sober","summary":"Roblox","app_id":"org.vinegarhq.Sober",
           "is_free_license":false,"arches":["x86_64"],
           "icon":"","project_license":"proprietary","sub_categories":[]},
          {"name":"X86Only","summary":"","app_id":"org.example.X",
           "is_free_license":true,"arches":["x86_64"],
           "icon":"","project_license":"MIT","sub_categories":[]}
        ]}"""
        val games = LegalGameCatalog.parseFlathub(json, "aarch64")
        assertEquals(1, games.size)
        assertEquals("Quadrapassel", games[0].name)
        assertNull(games[0].sizeBytes)
        assertTrue(games[0].archVerified)
        assertEquals(
            LegalGameCatalog.Compat.ARCH_OK_UNTESTED,
            LegalGameCatalog.compatOf(games[0], null)
        )
    }

    @Test
    fun flathubCoverPicksWidestScreenshot() {
        val json = """{"screenshots":[{"sizes":[
          {"width":"224","src":"https://dl.flathub.org/small.png"},
          {"width":"451","src":"https://dl.flathub.org/big.png"}]}]}"""
        assertEquals(
            "https://dl.flathub.org/big.png",
            LegalGameCatalog.parseFlathubCover(json)
        )
    }

    @Test
    fun debianGamesCarryRealSize() {
        val text = """
            Package: nudoku
            Section: games
            Installed-Size: 2048
            Size: 500000
            Description: Sudoku puzzle game

            Package: libc6
            Section: libs
            Installed-Size: 10000
            Description: GNU C Library

            Package: supertux-data
            Section: games
            Installed-Size: 900000
            Description: data files
        """.trimIndent()
        val games = LegalGameCatalog.parseDebianGames(
            BufferedReader(StringReader(text))
        )
        assertEquals(1, games.size)
        assertEquals("nudoku", games[0].name)
        assertEquals(2048L * 1024, games[0].sizeBytes)
    }

    @Test
    fun itchRssParsesPlatformsGenreDemoCover() {
        val xml = """<rss><channel>
          <item><title>Mindustry [Free] [Strategy] [Windows] [Linux] [Android]</title>
          <link>https://anuke.itch.io/mindustry</link>
          <description><![CDATA[<img src="https://img.itch.zone/cover.png"/>]]></description></item>
          <item><title>Some Game [DEMO] [Free] [Visual Novel] [Windows]</title>
          <link>https://x.itch.io/some</link>
          <description><![CDATA[<img src="https://img.itch.zone/c2.png"/>]]></description></item>
        </channel></rss>"""
        val games = LegalGameCatalog.parseItchRss(xml)
        assertEquals(2, games.size)
        assertEquals("Mindustry", games[0].name)
        assertEquals(listOf("Windows", "Linux", "Android"), games[0].platforms)
        assertEquals("Strategy", games[0].genre)
        assertEquals("https://img.itch.zone/cover.png", games[0].coverUrl)
        assertTrue(games[1].demo)
        assertEquals(
            LegalGameCatalog.Compat.PAGE_ONLY,
            LegalGameCatalog.compatOf(games[0], null)
        )
    }

    @Test
    fun filtersBySourcePlatformGenreSize() {
        val games = LegalGameCatalog.parseItchRss(
            """<rss><channel><item><title>A [Free] [Strategy] [Linux]</title>
               <link>https://a.itch.io/a</link><description></description></item>
               </channel></rss>"""
        ) + LegalGameCatalog.parseDebianGames(
            BufferedReader(
                StringReader(
                    "Package: nudoku\nSection: games\nInstalled-Size: 2048\n" +
                        "Description: Sudoku\n"
                )
            )
        )
        assertEquals(
            1,
            LegalGameCatalog.applyFilter(
                games,
                LegalGameCatalog.Filter(
                    source = LegalGameCatalog.Source.DEBIAN
                )
            ).size
        )
        assertEquals(
            1,
            LegalGameCatalog.applyFilter(
                games, LegalGameCatalog.Filter(platform = "Linux",
                    genre = "Strategy")
            ).size
        )
        // Unknown-size itch game is excluded by a size filter.
        assertEquals(
            1,
            LegalGameCatalog.applyFilter(
                games,
                LegalGameCatalog.Filter(maxSizeBytes = 50L * 1024 * 1024)
            ).size
        )
    }

    @Test
    fun trialVerdictNeedsRealSamples() {
        val noData = LegalGameCatalog.judgeTrial(
            "g", 30, emptyList(), listOf(70), 1L
        )
        assertEquals(LegalGameCatalog.TrialVerdict.NO_DATA, noData.verdict)
        assertNull(noData.avgFps)
        val pass = LegalGameCatalog.judgeTrial(
            "g", 30, listOf(30.0, 28.0, 32.0), listOf(60, 75), 2L
        )
        assertEquals(LegalGameCatalog.TrialVerdict.PASS, pass.verdict)
        assertEquals(75, pass.peakRamPercent)
        val fail = LegalGameCatalog.judgeTrial(
            "g", 30, listOf(8.0, 12.0), listOf(90), 3L
        )
        assertEquals(LegalGameCatalog.TrialVerdict.FAIL, fail.verdict)
        val parsed = LegalGameCatalog.TrialRecord.parse(pass.serialize())
        assertEquals(pass.gameId, parsed?.gameId)
        assertEquals(pass.verdict, parsed?.verdict)
    }
}
