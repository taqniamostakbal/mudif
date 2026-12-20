package com.bolm.mudif.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class GameDetectorTest {

    private fun detect(
        paths: List<String>, name: String, exe: String,
        graphics: LightEngine.GraphicsApi? = LightEngine.GraphicsApi.DIRECT3D11
    ) = GameDetector.detectFromPaths(paths, name, exe, graphics)

    @Test
    fun rageGtaLikeDrivingWithLauncherWarning() {
        val d = detect(
            listOf(
                "GTA5.exe", "PlayGTAV.exe", "x64a.rpf", "update/update.rpf",
                "steam_api64.dll", "d3d11.dll"
            ),
            "Grand Theft Auto V", "GTA5.exe"
        )
        assertTrue(d.isGame)
        assertEquals(GameDetector.Engine.RAGE, d.engine)
        assertEquals(ControlProfiles.ProfileId.DRIVING, d.suggestedProfile)
        assertTrue(d.launchers.contains("Steam"))
        assertTrue(d.launchers.contains("Rockstar Games Launcher"))
        assertTrue(d.warningAr()!!.contains("Steam"))
    }

    @Test
    fun unityAndUnrealAndRedengineSignatures() {
        val unity = detect(
            listOf("Game.exe", "UnityPlayer.dll", "Game_Data/globalgamemanagers"),
            "My Game", "Game.exe"
        )
        assertEquals(GameDetector.Engine.UNITY, unity.engine)
        assertTrue(unity.isGame)

        val unreal = detect(
            listOf(
                "Binaries/Win64/Game-Win64-Shipping.exe",
                "Content/Paks/pakchunk0-Windows.pak", "d3d12.dll"
            ),
            "Shooter Game", "Binaries/Win64/Game-Win64-Shipping.exe",
            LightEngine.GraphicsApi.DIRECT3D12
        )
        assertEquals(GameDetector.Engine.UNREAL, unreal.engine)
        assertTrue(unreal.graphics.contains(LightEngine.GraphicsApi.DIRECT3D12))

        val red = detect(
            listOf("Cyberpunk2077.exe", "REDprelauncher.exe", "archive/pc/content/basegame_1.archive"),
            "Cyberpunk 2077", "Cyberpunk2077.exe"
        )
        assertEquals(GameDetector.Engine.REDENGINE, red.engine)
    }

    @Test
    fun antiCheatDetectedAndKernelFlagged() {
        val d = detect(
            listOf(
                "Game.exe", "EasyAntiCheat/EasyAntiCheat_x64.dll",
                "BattlEye/BEClient_x64.dll", "UnityPlayer.dll"
            ),
            "Online Game", "Game.exe"
        )
        assertTrue(d.antiCheat.contains("Easy Anti-Cheat"))
        assertTrue(d.antiCheat.contains("BattlEye"))
        assertTrue(d.kernelAntiCheat)
        assertTrue(d.warningAr()!!.contains("حماية نواة"))
    }

    @Test
    fun ordinaryProgramIsNotGame() {
        val d = detect(
            listOf("notepad.exe", "license.txt", "readme.txt"),
            "Notepad", "notepad.exe", LightEngine.GraphicsApi.NONE
        )
        assertFalse(d.isGame)
        assertEquals(GameDetector.Engine.UNKNOWN, d.engine)
        assertEquals(ControlProfiles.ProfileId.GENERIC, d.suggestedProfile)
    }

    @Test
    fun shooterAndPlatformerSuggestions() {
        val shooter = detect(
            listOf("cs2.exe", "game/csgo/pak01_dir.vpk", "d3d11.dll"),
            "Counter-Strike 2", "cs2.exe"
        )
        assertEquals(ControlProfiles.ProfileId.SHOOTER, shooter.suggestedProfile)

        val platformer = detect(
            listOf("Celeste.exe", "Content/Graphics/Atlases/Gameplay.png"),
            "Celeste", "Celeste.exe"
        )
        assertEquals(
            ControlProfiles.ProfileId.PLATFORMER, platformer.suggestedProfile
        )
        assertTrue(platformer.isGame)
    }

    @Test
    fun detectFromRealFolder() {
        val dir = Files.createTempDirectory("mudif-detect").toFile()
        try {
            File(dir, "Game_Data/Managed").mkdirs()
            File(dir, "UnityPlayer.dll").writeBytes(byteArrayOf(1))
            File(dir, "Game.exe").writeBytes(byteArrayOf(1))
            val d = GameDetector.detect(
                dir, "Folder Game", "Game.exe",
                LightEngine.GraphicsApi.DIRECT3D11
            )
            assertEquals(GameDetector.Engine.UNITY, d.engine)
            assertTrue(d.isGame)
        } finally {
            dir.deleteRecursively()
        }
    }
}
