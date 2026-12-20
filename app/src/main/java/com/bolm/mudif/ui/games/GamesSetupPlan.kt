package com.bolm.mudif.ui.games

import com.bolm.mudif.ui.store.StoreProgram

/**
 * A station setup is a small starter pack, never the whole live
 * catalog. The old button passed every live game (1,406 on the
 * owner's phone) and alphabetical order put heavy 0 A.D. first.
 * Only light emulator/tool entries are selected, in this order;
 * games themselves stay an explicit per-game choice.
 */
object GamesSetupPlan {
    val starterIds = listOf("ppsspp", "melonds", "mgba", "scummvm", "dosbox-x")

    fun select(games: List<StoreProgram>): List<StoreProgram> {
        val byId = games.associateBy { it.id.lowercase() }
        return starterIds.mapNotNull { byId[it] }
    }
}
