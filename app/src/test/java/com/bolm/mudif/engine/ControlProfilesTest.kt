package com.bolm.mudif.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlProfilesTest {

    @Test
    fun drivingMappingGtaLike() {
        val m = ControlProfiles.defaults(ControlProfiles.ProfileId.DRIVING)
        assertEquals(ControlProfiles.InputAction.Key("w"), m.action(ControlProfiles.Control.RT))
        assertEquals(ControlProfiles.InputAction.Key("s"), m.action(ControlProfiles.Control.LT))
        assertEquals(
            ControlProfiles.InputAction.Key("space"), m.action(ControlProfiles.Control.BTN_A)
        )
        assertEquals(ControlProfiles.InputAction.Key("f"), m.action(ControlProfiles.Control.BTN_Y))
        assertEquals(listOf("w", "a", "s", "d"), m.leftStickKeys)
        assertTrue(m.rightStickCamera)
    }

    @Test
    fun shooterAndPlatformerMappings() {
        val shooter = ControlProfiles.defaults(ControlProfiles.ProfileId.SHOOTER)
        assertEquals(
            ControlProfiles.InputAction.Mouse(1), shooter.action(ControlProfiles.Control.RT)
        )
        assertEquals(
            ControlProfiles.InputAction.Mouse(3), shooter.action(ControlProfiles.Control.LT)
        )
        val platformer =
            ControlProfiles.defaults(ControlProfiles.ProfileId.PLATFORMER)
        assertEquals(
            listOf("Up", "Left", "Down", "Right"), platformer.leftStickKeys
        )
        assertEquals(
            ControlProfiles.InputAction.Key("z"), platformer.action(ControlProfiles.Control.BTN_X)
        )
    }

    @Test
    fun everyControlPressReleasePair() {
        for (profile in ControlProfiles.ProfileId.values()) {
            val tracker = ControlProfiles.InputTracker(
                ControlProfiles.defaults(profile)
            )
            for (control in ControlProfiles.Control.values()) {
                val down = tracker.press(control)
                assertEquals("$profile $control down", 1, down.size)
                // Duplicate press emits nothing.
                assertTrue(tracker.press(control).isEmpty())
                val up = tracker.release(control)
                assertEquals("$profile $control up", 1, up.size)
                assertTrue(tracker.release(control).isEmpty())
            }
            assertTrue(tracker.heldKeyNames().isEmpty())
            assertTrue(tracker.heldMouseButtons().isEmpty())
        }
    }

    @Test
    fun releaseAllDrainsButtonsStickAndMouse() {
        val tracker = ControlProfiles.InputTracker(
            ControlProfiles.defaults(ControlProfiles.ProfileId.SHOOTER)
        )
        tracker.press(ControlProfiles.Control.RT)
        tracker.press(ControlProfiles.Control.BTN_A)
        tracker.press(ControlProfiles.Control.L3)
        tracker.setStickKeys(setOf("w", "a"))
        val events = tracker.releaseAll()
        assertTrue(events.contains(ControlProfiles.InputTracker.Event.MouseUp(1)))
        assertTrue(events.contains(ControlProfiles.InputTracker.Event.KeyUp("space")))
        assertTrue(events.contains(ControlProfiles.InputTracker.Event.KeyUp("Shift")))
        assertTrue(events.contains(ControlProfiles.InputTracker.Event.KeyUp("w")))
        assertTrue(events.contains(ControlProfiles.InputTracker.Event.KeyUp("a")))
        assertTrue(tracker.heldKeyNames().isEmpty())
        assertTrue(tracker.heldMouseButtons().isEmpty())
        assertTrue(tracker.releaseAll().isEmpty())
    }

    @Test
    fun sharedKeyRefcounted() {
        // Shooter LB and L3 both Shift: releasing one keeps Shift.
        val tracker = ControlProfiles.InputTracker(
            ControlProfiles.defaults(ControlProfiles.ProfileId.SHOOTER)
        )
        assertEquals(listOf(ControlProfiles.InputTracker.Event.KeyDown("Shift")), tracker.press(ControlProfiles.Control.LB))
        assertTrue(tracker.press(ControlProfiles.Control.L3).isEmpty())
        assertTrue(tracker.release(ControlProfiles.Control.LB).isEmpty())
        assertEquals(listOf(ControlProfiles.InputTracker.Event.KeyUp("Shift")), tracker.release(ControlProfiles.Control.L3))
    }

    @Test
    fun stickDiffAndMappingSwitchDrain() {
        val tracker = ControlProfiles.InputTracker(
            ControlProfiles.defaults(ControlProfiles.ProfileId.DRIVING)
        )
        tracker.setStickKeys(setOf("w"))
        val diff = tracker.setStickKeys(setOf("w", "d"))
        assertEquals(listOf(ControlProfiles.InputTracker.Event.KeyDown("d")), diff)
        tracker.press(ControlProfiles.Control.RT)
        val drained = tracker.setMapping(
            ControlProfiles.defaults(ControlProfiles.ProfileId.PLATFORMER)
        )
        assertTrue(drained.contains(ControlProfiles.InputTracker.Event.KeyUp("w")))
        assertTrue(drained.contains(ControlProfiles.InputTracker.Event.KeyUp("d")))
        assertTrue(tracker.heldKeyNames().isEmpty())
    }

    @Test
    fun serializeRoundTripWithOverride() {
        val custom = ControlProfiles.defaults(ControlProfiles.ProfileId.DRIVING)
            .withOverride(ControlProfiles.Control.BTN_A, ControlProfiles.InputAction.Key("e"))
            .withOverride(ControlProfiles.Control.RT, ControlProfiles.InputAction.Mouse(1))
        val restored = ControlProfiles.Mapping.deserialize(
            custom.serialize(), ControlProfiles.ProfileId.GENERIC
        )
        assertEquals(ControlProfiles.ProfileId.DRIVING, restored.profile)
        assertTrue(restored.customized)
        assertEquals(custom.buttons, restored.buttons)
        assertEquals(custom.leftStickKeys, restored.leftStickKeys)
    }
}
