package com.bolm.mudif.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PcStoreAdaptersTest {

    private fun tempDir(): File = Files.createTempDirectory("mudif-adapters").toFile()

    private fun elf(machine: Int): ByteArray {
        val b = ByteArray(64)
        b[0] = 0x7F; b[1] = 'E'.code.toByte()
        b[2] = 'L'.code.toByte(); b[3] = 'F'.code.toByte()
        b[18] = (machine and 0xFF).toByte()
        b[19] = ((machine shr 8) and 0xFF).toByte()
        return b
    }

    @Test
    fun probeAcceptsOnlyArm64ElfOrScript() {
        val root = tempDir()
        File(root, "usr/bin").mkdirs()
        File(root, "usr/bin/gamescope").writeBytes(elf(0xB7))
        File(root, "usr/bin/mangohud").writeBytes(elf(0x3E)) // x86-64: not runnable
        File(root, "usr/bin/legendary")
            .writeText("#!/usr/bin/env python3\n")
        File(root, "usr/share/vulkan/implicit_layer.d").mkdirs()
        File(
            root,
            "usr/share/vulkan/implicit_layer.d/VkLayer_steam_fossilize.json"
        ).writeText("{}")
        val probes = PcStoreAdapters.probe(
            root, ntsyncDevice = File(root, "no-ntsync"),
            procVersion = "Linux version 6.14.0-android"
        )
        assertEquals("/usr/bin/gamescope", probes.gamescope)
        assertNull(probes.mangohud)
        assertEquals("/usr/bin/legendary", probes.legendary)
        assertTrue(probes.fossilizeLayer!!.endsWith("fossilize.json"))
        assertFalse(probes.ntsyncDevice)
        assertEquals(6 to 14, probes.kernel)
        assertNull(probes.steam)
        assertNull(probes.gogdl)
    }

    @Test
    fun wineSyncBackendsReadFromBinaryMarkers() {
        val wine = tempDir()
        File(wine, "bin").mkdirs()
        File(wine, "bin/wineserver")
            .writeBytes("xx/dev/ntsync yy WINEFSYNC zz".toByteArray())
        assertEquals(
            setOf("ntsync", "fsync"),
            PcStoreAdapters.wineSyncBackends(wine)
        )
        assertTrue(PcStoreAdapters.wineSyncBackends(tempDir()).isEmpty())
    }

    @Test
    fun syncDecisionNeverClaimsUnprovenBackend() {
        // Vanilla Wine 11: no markers -> no dead WINEESYNC claim.
        val vanilla = PcStoreAdapters.syncDecision(PcStoreAdapters.Probes())
        assertEquals(PcStoreAdapters.SyncRoute.WINESERVER, vanilla.route)
        assertFalse(vanilla.env.containsKey("WINEESYNC"))
        assertFalse(vanilla.env.containsKey("WINEFSYNC"))

        val ntsync = PcStoreAdapters.syncDecision(
            PcStoreAdapters.Probes(
                ntsyncDevice = true,
                wineSyncBackends = setOf("ntsync", "fsync"),
                kernel = 6 to 14
            )
        )
        assertEquals(PcStoreAdapters.SyncRoute.NTSYNC, ntsync.route)

        // fsync backend but kernel too old for futex_waitv.
        val oldKernel = PcStoreAdapters.syncDecision(
            PcStoreAdapters.Probes(
                wineSyncBackends = setOf("fsync", "esync"),
                kernel = 5 to 10
            )
        )
        assertEquals(PcStoreAdapters.SyncRoute.ESYNC, oldKernel.route)
        assertEquals("1", oldKernel.env["WINEESYNC"])

        val fsync = PcStoreAdapters.syncDecision(
            PcStoreAdapters.Probes(
                wineSyncBackends = setOf("fsync"), kernel = 5 to 16
            )
        )
        assertEquals(PcStoreAdapters.SyncRoute.FSYNC, fsync.route)

        // Forced but unproven falls back, never emits the env.
        val forced = PcStoreAdapters.syncDecision(
            PcStoreAdapters.Probes(), preference = "fsync"
        )
        assertEquals(PcStoreAdapters.SyncRoute.WINESERVER, forced.route)
        assertFalse(forced.env.containsKey("WINEFSYNC"))

        val off = PcStoreAdapters.syncDecision(
            PcStoreAdapters.Probes(
                ntsyncDevice = true, wineSyncBackends = setOf("ntsync")
            ),
            preference = "off"
        )
        assertEquals(PcStoreAdapters.SyncRoute.OFF, off.route)
    }

    @Test
    fun profileParseDropsDangerousKeys() {
        val p = PcStoreAdapters.GameProfile.parse(
            """
            hud=mangohud
            sync=fsync
            gamescope=on
            fossilize=1
            wine_debug=err+all
            env.DXVK_ASYNC=1
            env.LD_PRELOAD=/tmp/evil.so
            env.PATH=/tmp
            env.WINEPREFIX=/tmp/x
            env.RANDOM_KEY=1
            hud=bogus
            """.trimIndent()
        )
        assertEquals("mangohud", p.hud)
        assertEquals("fsync", p.sync)
        assertTrue(p.fossilize)
        assertEquals(mapOf("DXVK_ASYNC" to "1"), p.env)
        val roundTrip = PcStoreAdapters.GameProfile.parse(p.serialize())
        assertEquals(p, roundTrip)
    }

    @Test
    fun steamManifestsOnlyFullyInstalled() {
        val dir = tempDir()
        File(dir, "appmanifest_730.acf").writeText(
            """
            "AppState"
            {
                "appid" "730"
                "name" "Counter-Strike 2"
                "StateFlags" "4"
                "installdir" "Counter-Strike Global Offensive"
                "SizeOnDisk" "35000000000"
            }
            """.trimIndent()
        )
        File(dir, "appmanifest_570.acf").writeText(
            """"AppState" { "appid" "570" "name" "Dota 2" "StateFlags" "1026" }"""
        )
        val installs = PcStoreAdapters.parseSteamManifests(dir)
        assertEquals(1, installs.size)
        assertEquals("730", installs[0].appId)
        assertEquals(35000000000L, installs[0].sizeBytes)
        assertTrue(installs[0].installPath.endsWith("Counter-Strike Global Offensive"))
    }

    @Test
    fun legendaryAndSteamOwnedParsers() {
        val legendary = PcStoreAdapters.parseLegendaryInstalled(
            """{"Fortnite": {"app_name": "Fortnite", "title": "Fortnite",
               "install_path": "/root/Games/Fortnite", "install_size": 123}}"""
        )
        assertEquals(1, legendary.size)
        assertEquals("Epic Games", legendary[0].store)
        assertEquals(123L, legendary[0].sizeBytes)
        assertTrue(PcStoreAdapters.parseLegendaryInstalled("not json").isEmpty())

        val owned = PcStoreAdapters.parseSteamOwnedGames(
            """{"response": {"game_count": 1, "games": [
               {"appid": 730, "name": "Counter-Strike 2"}]}}"""
        )
        assertEquals(1, owned.size)
        assertEquals("", owned[0].installPath) // owned is not installed
        assertTrue(PcStoreAdapters.parseSteamOwnedGames("{}").isEmpty())
    }

    @Test
    fun adaptersAreNeverBundled() {
        assertTrue(PcStoreAdapters.Adapter.entries.none { it.bundled })
        assertTrue(
            PcStoreAdapters.Adapter.EPIC_LEGENDARY.license.contains("GPL")
        )
        assertTrue(
            PcStoreAdapters.STEAM_OWNED_GAMES_URL_TEMPLATE
                .contains("YOUR_OWN_KEY")
        )
    }

    @Test
    fun tailLogIsByteCapped() {
        val f = File(tempDir(), "game.log")
        f.writeText((1..5000).joinToString("\n") { "line $it" })
        val tail = PcStoreAdapters.tailLog(f, maxLines = 10, maxBytes = 4096)
        assertEquals(10, tail.lines().size)
        assertTrue(tail.endsWith("line 5000"))
        assertEquals("", PcStoreAdapters.tailLog(File(tempDir(), "none.log")))
    }

    @Test
    fun launchCommandUsesProbeAndProfileHonestly() {
        val game = PcGameLibrary.Game(
            id = "g1", name = "G", dirName = "g1",
            exeRelativePath = "G.exe", arch = LightEngine.CpuArch.X86_64,
            graphics = LightEngine.GraphicsApi.DIRECT3D11,
            sizeBytes = 1024, exeSha256 = "a".repeat(64), importedAtMs = 0
        )
        val installed = mapOf(
            "wine" to "/opt/mudif-engine/wine/11.0",
            "fex" to "/opt/mudif-engine/fex/2612.1",
            "dxvk" to "/opt/mudif-engine/dxvk/2.7.1"
        )
        // No probe: no gamescope, no MangoHud claim, no esync claim.
        val plain = PcGameLibrary.launchCommand(
            game, installed, LightEngine.GpuFamily.MALI, "A07", 4096,
            profile = PcStoreAdapters.GameProfile(hud = "mangohud")
        )
        assertFalse(plain.contains("gamescope"))
        assertFalse(plain.contains("WINEESYNC"))
        assertTrue(plain.contains("MUDIF_HUD_UNAVAILABLE='mangohud-not-installed'"))
        assertTrue(plain.contains("MUDIF_SYNC_ROUTE='wineserver'"))

        // Real probe + profile: gamescope runner, MangoHud, fsync.
        val full = PcGameLibrary.launchCommand(
            game, installed, LightEngine.GpuFamily.MALI, "A07", 4096,
            probes = PcStoreAdapters.Probes(
                gamescope = "/usr/bin/gamescope",
                mangohud = "/usr/bin/mangohud",
                fossilizeLayer = "/usr/share/vulkan/implicit_layer.d/f.json",
                kernel = 6 to 1,
                wineSyncBackends = setOf("fsync")
            ),
            profile = PcStoreAdapters.GameProfile(
                hud = "mangohud", gamescope = "on", fossilize = true
            )
        )
        assertTrue(full.contains("'/usr/bin/gamescope' --backend sdl"))
        assertTrue(full.contains("MANGOHUD='1'"))
        assertTrue(full.contains("WINEFSYNC='1'"))
        assertTrue(full.contains("FOSSILIZE_DUMP_PATH="))
    }
}
