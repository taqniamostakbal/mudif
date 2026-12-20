package com.bolm.mudif.engine

/**
 * Per-game touch control profiles. Pure mapping + held-input
 * tracking so every button's XTEST effect is unit-testable:
 * press emits exactly one down, release exactly one up, and
 * releaseAll() (hide/stop/edit) can never leave a key stuck.
 *
 * Input truth: keyboard+mouse emulation over XTEST, not a
 * virtual gamepad device (no root /dev/uinput).
 */
object ControlProfiles {

    enum class ProfileId(val labelAr: String) {
        DRIVING("قيادة"),
        SHOOTER("تصويب"),
        PLATFORMER("منصات"),
        GENERIC("عام")
    }

    enum class Control {
        LT, LB, RB, RT, L3, R3,
        DPAD_UP, DPAD_LEFT, DPAD_RIGHT, DPAD_DOWN,
        BTN_Y, BTN_X, BTN_B, BTN_A, START, BACK
    }

    sealed class InputAction {
        data class Key(val name: String) : InputAction()
        data class Mouse(val button: Int) : InputAction()
        object None : InputAction()

        fun encode(): String = when (this) {
            is Key -> "key:$name"
            is Mouse -> "mouse:$button"
            None -> "none"
        }

        companion object {
            fun decode(raw: String): InputAction = when {
                raw.startsWith("key:") -> Key(raw.removePrefix("key:"))
                raw.startsWith("mouse:") ->
                    raw.removePrefix("mouse:").toIntOrNull()?.let { Mouse(it) } ?: None
                else -> None
            }
        }
    }

    data class Mapping(
        val profile: ProfileId,
        val buttons: Map<Control, InputAction>,
        /** Left stick: up/left/down/right key names. */
        val leftStickKeys: List<String>,
        /** Right stick always drives mouse camera motion. */
        val rightStickCamera: Boolean = true,
        val customized: Boolean = false
    ) {
        fun action(control: Control): InputAction = buttons[control] ?: InputAction.None

        fun withOverride(control: Control, action: InputAction): Mapping =
            copy(buttons = buttons + (control to action), customized = true)

        /** One-line TSV-safe persistence: profile|custom|CTRL=action;... */
        fun serialize(): String =
            profile.name + "|" + (if (customized) "1" else "0") + "|" +
                buttons.entries.joinToString(";") { "${it.key.name}=${it.value.encode()}" }

        companion object {
            fun deserialize(raw: String?, fallbackProfile: ProfileId): Mapping {
                if (raw.isNullOrBlank()) return defaults(fallbackProfile)
                val parts = raw.split("|")
                val profile = runCatching { ProfileId.valueOf(parts[0]) }
                    .getOrDefault(fallbackProfile)
                var mapping = defaults(profile)
                if (parts.size >= 3) {
                    for (entry in parts[2].split(";")) {
                        val kv = entry.split("=", limit = 2)
                        if (kv.size != 2) continue
                        val control = runCatching { Control.valueOf(kv[0]) }.getOrNull()
                            ?: continue
                        mapping = mapping.copy(
                            buttons = mapping.buttons +
                                (control to InputAction.decode(kv[1]))
                        )
                    }
                }
                return mapping.copy(customized = parts.getOrNull(1) == "1")
            }
        }
    }

    private fun key(name: String) = InputAction.Key(name)
    private fun mouse(button: Int) = InputAction.Mouse(button)

    fun defaults(profile: ProfileId): Mapping = when (profile) {
        // GTA-like: RT accelerate, LT brake/reverse, L stick move,
        // R stick camera, A jump, Y enter vehicle, X reload,
        // B crouch, LB/RB weapon wheel sides, L3 sprint, R3 camera.
        ProfileId.DRIVING -> Mapping(
            profile,
            mapOf(
                Control.RT to key("w"), Control.LT to key("s"),
                Control.LB to key("q"), Control.RB to key("e"),
                Control.BTN_A to key("space"), Control.BTN_Y to key("f"),
                Control.BTN_X to key("r"), Control.BTN_B to key("Ctrl"),
                Control.L3 to key("Shift"), Control.R3 to key("v"),
                Control.DPAD_UP to key("Up"), Control.DPAD_LEFT to key("Left"),
                Control.DPAD_RIGHT to key("Right"), Control.DPAD_DOWN to key("Down"),
                Control.START to key("Escape"), Control.BACK to key("Tab")
            ),
            leftStickKeys = listOf("w", "a", "s", "d")
        )
        // Shooter: RT fire, LT aim, A jump, B crouch, X reload,
        // Y swap weapon, RB interact, LB sprint hold, R3 melee.
        ProfileId.SHOOTER -> Mapping(
            profile,
            mapOf(
                Control.RT to mouse(1), Control.LT to mouse(3),
                Control.LB to key("Shift"), Control.RB to key("e"),
                Control.BTN_A to key("space"), Control.BTN_Y to key("q"),
                Control.BTN_X to key("r"), Control.BTN_B to key("Ctrl"),
                Control.L3 to key("Shift"), Control.R3 to key("v"),
                Control.DPAD_UP to key("Up"), Control.DPAD_LEFT to key("Left"),
                Control.DPAD_RIGHT to key("Right"), Control.DPAD_DOWN to key("Down"),
                Control.START to key("Escape"), Control.BACK to key("Tab")
            ),
            leftStickKeys = listOf("w", "a", "s", "d")
        )
        // Platformer: A jump, B dash, X attack, Y special,
        // sticks/dpad on arrows, triggers run/grab.
        ProfileId.PLATFORMER -> Mapping(
            profile,
            mapOf(
                Control.RT to key("Shift"), Control.LT to key("Ctrl"),
                Control.LB to key("q"), Control.RB to key("e"),
                Control.BTN_A to key("space"), Control.BTN_Y to key("c"),
                Control.BTN_X to key("z"), Control.BTN_B to key("x"),
                Control.L3 to key("Shift"), Control.R3 to key("v"),
                Control.DPAD_UP to key("Up"), Control.DPAD_LEFT to key("Left"),
                Control.DPAD_RIGHT to key("Right"), Control.DPAD_DOWN to key("Down"),
                Control.START to key("Escape"), Control.BACK to key("Tab")
            ),
            leftStickKeys = listOf("Up", "Left", "Down", "Right")
        )
        ProfileId.GENERIC -> Mapping(
            profile,
            mapOf(
                Control.RT to mouse(1), Control.LT to mouse(3),
                Control.LB to key("q"), Control.RB to key("e"),
                Control.BTN_A to key("space"), Control.BTN_Y to key("f"),
                Control.BTN_X to key("r"), Control.BTN_B to key("Ctrl"),
                Control.L3 to key("Shift"), Control.R3 to key("v"),
                Control.DPAD_UP to key("Up"), Control.DPAD_LEFT to key("Left"),
                Control.DPAD_RIGHT to key("Right"), Control.DPAD_DOWN to key("Down"),
                Control.START to key("Escape"), Control.BACK to key("Tab")
            ),
            leftStickKeys = listOf("w", "a", "s", "d")
        )
    }

    /** Keys a user can remap a button to from the pad settings. */
    val remapCandidates: List<InputAction> = listOf(
        key("space"), key("Shift"), key("Ctrl"), key("e"), key("f"),
        key("r"), key("q"), key("v"), key("z"), key("x"), key("c"),
        key("w"), key("a"), key("s"), key("d"),
        key("Up"), key("Down"), key("Left"), key("Right"),
        key("Tab"), key("Escape"), key("Return"),
        mouse(1), mouse(3), InputAction.None
    )

    fun actionLabel(action: InputAction): String = when (action) {
        is InputAction.Key -> action.name
        is InputAction.Mouse -> if (action.button == 1) "فأرة يسار" else "فأرة يمين"
        InputAction.None -> "بلا"
    }

    /**
     * Held-input truth for one pad session. Every press/release
     * returns the exact XTEST events to send; duplicate presses
     * and releases of unheld controls emit nothing, and
     * releaseAll drains everything. Two controls bound to the
     * same key share one physical key (refcounted).
     */
    class InputTracker(private var mapping: Mapping) {
        sealed class Event {
            data class KeyDown(val name: String) : Event()
            data class KeyUp(val name: String) : Event()
            data class MouseDown(val button: Int) : Event()
            data class MouseUp(val button: Int) : Event()
        }

        private val heldControls = HashSet<Control>()
        private val keyRefs = HashMap<String, Int>()
        private val mouseRefs = HashMap<Int, Int>()
        private var stickKeys: Set<String> = emptySet()

        fun setMapping(next: Mapping): List<Event> {
            val events = releaseAll()
            mapping = next
            return events
        }

        fun press(control: Control): List<Event> {
            if (!heldControls.add(control)) return emptyList()
            return down(mapping.action(control))
        }

        fun release(control: Control): List<Event> {
            if (!heldControls.remove(control)) return emptyList()
            return up(mapping.action(control))
        }

        /** Left stick direction set (subset of mapping.leftStickKeys). */
        fun setStickKeys(keys: Set<String>): List<Event> {
            val events = mutableListOf<Event>()
            for (k in stickKeys - keys) events += upKey(k)
            for (k in keys - stickKeys) events += downKey(k)
            stickKeys = keys
            return events
        }

        fun releaseAll(): List<Event> {
            val events = mutableListOf<Event>()
            for (control in heldControls.toList()) events += release(control)
            events += setStickKeys(emptySet())
            // Safety drain: nothing may survive hide/stop/edit.
            for ((name, _) in keyRefs.toList()) events += Event.KeyUp(name)
            keyRefs.clear()
            for ((button, _) in mouseRefs.toList()) events += Event.MouseUp(button)
            mouseRefs.clear()
            return events
        }

        fun heldKeyNames(): Set<String> = keyRefs.keys.toSet()
        fun heldMouseButtons(): Set<Int> = mouseRefs.keys.toSet()

        private fun down(action: InputAction): List<Event> = when (action) {
            is InputAction.Key -> downKey(action.name)
            is InputAction.Mouse -> {
                val refs = (mouseRefs[action.button] ?: 0) + 1
                mouseRefs[action.button] = refs
                if (refs == 1) listOf(Event.MouseDown(action.button)) else emptyList()
            }
            InputAction.None -> emptyList()
        }

        private fun up(action: InputAction): List<Event> = when (action) {
            is InputAction.Key -> upKey(action.name)
            is InputAction.Mouse -> {
                val refs = (mouseRefs[action.button] ?: 0) - 1
                if (refs <= 0) {
                    mouseRefs.remove(action.button)
                    listOf(Event.MouseUp(action.button))
                } else {
                    mouseRefs[action.button] = refs
                    emptyList()
                }
            }
            InputAction.None -> emptyList()
        }

        private fun downKey(name: String): List<Event> {
            val refs = (keyRefs[name] ?: 0) + 1
            keyRefs[name] = refs
            return if (refs == 1) listOf(Event.KeyDown(name)) else emptyList()
        }

        private fun upKey(name: String): List<Event> {
            val refs = (keyRefs[name] ?: 0) - 1
            if (refs <= 0) {
                keyRefs.remove(name)
                return listOf(Event.KeyUp(name))
            }
            keyRefs[name] = refs
            return emptyList()
        }
    }
}
