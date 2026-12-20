package com.bolm.mudif.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class UnifiedStoreTest {

    private fun item(
        id: String,
        verdict: UnifiedStore.Verdict,
        seal: String? = null,
        installed: Boolean = false,
        source: String = "Debian",
        size: Long? = null
    ) = UnifiedStore.Item(
        id = id, name = id, summary = "", kind = UnifiedStore.Kind.PROGRAM,
        source = source, category = "games", platforms = listOf("Linux"),
        genre = "games", sizeBytes = size, cover = "", testedSeal = seal,
        installed = installed, verdict = verdict, pageUrl = ""
    )

    @Test
    fun popularAndEditorsUseRealSignalsOnly() {
        val items = listOf(
            item("unknown", UnifiedStore.Verdict.ARCH_OK_UNTESTED),
            item("sealed", UnifiedStore.Verdict.TESTED_SEAL, seal = "x86_64"),
            item(
                "proven", UnifiedStore.Verdict.PROVEN,
                installed = true
            )
        )
        assertEquals(
            listOf("proven", "sealed"),
            UnifiedStore.mostPopular(items).map { it.id }
        )
        assertEquals(
            listOf("sealed"),
            UnifiedStore.editorsChoice(items).map { it.id }
        )
    }

    @Test
    fun filtersExcludeUnknownSize() {
        val items = listOf(
            item("small", UnifiedStore.Verdict.UNKNOWN, size = 10),
            item("unknown-size", UnifiedStore.Verdict.UNKNOWN, size = null),
            item(
                "flat", UnifiedStore.Verdict.UNKNOWN,
                source = "Flathub", size = 10
            )
        )
        val filtered = UnifiedStore.applyFilter(
            items,
            UnifiedStore.Filter(source = "Debian", maxSizeBytes = 20)
        )
        assertEquals(listOf("small"), filtered.map { it.id })
    }

    @Test
    fun storefrontsAreOfficialOnly() {
        val steam = UnifiedStore.Storefront.STEAM
        assertFalse(steam.feedIntegrated)
        assertTrue(steam.officialUrl.startsWith("https://"))
        assertTrue(UnifiedStore.Storefront.ITCH.feedIntegrated)
        assertTrue(
            UnifiedStore.Storefront.entries.all {
                it.officialUrl.startsWith("https://")
            }
        )
    }

    @Test
    fun engineRouteNeedsEveryLayer() {
        val partial = UnifiedStore.engineRoutes(
            mapOf("wine" to "INSTALLED", "fex" to "INSTALLED")
        )
        assertFalse(UnifiedStore.engineReady(partial))
        val full = UnifiedStore.engineRoutes(
            mapOf(
                "wine" to "INSTALLED", "fex" to "INSTALLED",
                "dxvk" to "INSTALLED", "turnip" to "INSTALLED",
                "proton" to "SOURCE_REQUIRED"
            )
        )
        assertTrue(UnifiedStore.engineReady(full))
        assertFalse(full.first { it.component == "Proton" }.usable)
    }

    @Test
    fun pcVerdictBlocksProtection() {
        assertEquals(
            UnifiedStore.Verdict.BLOCKED_PROTECTION,
            UnifiedStore.pcGameVerdict("Vanguard", "", null)
        )
        assertEquals(
            UnifiedStore.Verdict.PAGE_ONLY,
            UnifiedStore.pcGameVerdict("", "Steam", null)
        )
    }

    @Test
    fun sessionSaveRoundTrips() {
        val save = UnifiedStore.SessionSave(
            "game", "games", 30, 34.0, 62, 123L
        )
        assertEquals(save, UnifiedStore.SessionSave.parse(save.serialize()))
    }

    @Test
    fun consoleScanUsesUserFilesAndCoverOnly() {
        val dir = Files.createTempDirectory("console").toFile()
        try {
            File(dir, "My Game.iso").writeBytes(byteArrayOf(1, 2, 3))
            File(dir, "My Game.jpg").writeBytes(byteArrayOf(4))
            File(dir, "notes.txt").writeText("x")
            val games = ConsoleLibrary.scanFolder(
                dir, ConsoleLibrary.Platform.PS2
            )
            assertEquals(1, games.size)
            assertTrue(games[0].coverPath.endsWith("My Game.jpg"))
            assertEquals(
                ConsoleLibrary.ConsoleVerdict.NEEDS_USER_BIOS,
                ConsoleLibrary.verdictOf(games[0], null)
            )
            File(dir, "bios.bin").writeBytes(byteArrayOf(1))
            val withBios = ConsoleLibrary.scanFolder(
                dir, ConsoleLibrary.Platform.PS2
            )
            assertTrue(withBios[0].biosOrKeysPresent)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun audioLimiterNeverClips() {
        val (out, clipped) = AudioEngine.applyVolumeAndLimit(
            doubleArrayOf(2.0, -2.0, 0.5), 1.0
        )
        assertEquals(2L, clipped)
        assertTrue(out.all { kotlin.math.abs(it) < 1.0 })
        assertEquals(0.5, out[2], 0.001)
    }

    @Test
    fun audioResampleAndLatency() {
        val input = DoubleArray(882) { 0.25 }
        val out = AudioEngine.resample(input, 2, 44100, 48000)
        assertEquals(960, out.size)
        assertEquals(85.3, AudioEngine.latencyMs(4096, 48000), 0.1)
        assertTrue(AudioEngine.isUnderrun(200, 85.0))
        assertFalse(AudioEngine.isUnderrun(50, 85.0))
    }

    @Test
    fun audioSettingsRoundTrip() {
        val settings = AudioEngine.Settings(
            "game", 0.7, AudioEngine.Output.BLUETOOTH, 40, true
        )
        assertEquals(
            settings, AudioEngine.Settings.parse(settings.serialize())
        )
    }

    @Test
    fun heavyConsoleIsNotPromised() {
        val game = ConsoleLibrary.ConsoleGame(
            name = "x", platform = ConsoleLibrary.Platform.PS4,
            filePath = "/x.pkg", sizeBytes = 1, coverPath = "",
            biosOrKeysPresent = true
        )
        assertEquals(
            ConsoleLibrary.ConsoleVerdict.HEAVY_UNPROMISED,
            ConsoleLibrary.verdictOf(game, null)
        )
        assertTrue(
            ConsoleLibrary.Platform.SWITCH.heavy &&
                ConsoleLibrary.Platform.PS4.heavy
        )
    }
}
