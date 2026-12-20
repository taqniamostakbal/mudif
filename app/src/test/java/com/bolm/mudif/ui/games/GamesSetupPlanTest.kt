package com.bolm.mudif.ui.games

import com.bolm.mudif.ui.store.StoreProgram
import org.junit.Assert.assertEquals
import org.junit.Test

class GamesSetupPlanTest {
    private fun program(id: String) = StoreProgram(
        id = id, name = id, nameEn = id, desc = "", category = "games",
        method = "apt", apt = id, binary = id, deb = null,
        debArm64 = null, debPackage = null, script = null, font = null,
        win32 = null, icon = "", flags = null, runAs = null,
        process = null, tested = null
    )

    @Test
    fun neverSelectsWholeCatalogOrHeavyZeroAdFirst() {
        val catalog = listOf("0ad", "supertuxkart", "mgba", "ppsspp", "wesnoth")
            .map(::program)
        assertEquals(listOf("ppsspp", "mgba"), GamesSetupPlan.select(catalog).map { it.id })
    }
}
