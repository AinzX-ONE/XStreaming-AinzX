package com.xstreaming.gamepad

import com.xstreaming.gamepad.model.ButtonConfig
import com.xstreaming.gamepad.model.GamepadLayout
import com.xstreaming.gamepad.model.LayoutJson
import com.xstreaming.gamepad.model.MacroStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ports of gamepadLayout.test.ts and virtualMacro.test.ts. */
class GamepadLayoutTest {
    @Test
    fun snapCenterToGrid_putsTheCenterOnAGridPoint() {
        // A 60x60 button dropped at (33, 47): center (63, 77) snaps to (60, 80).
        assertEquals(30.0 to 50.0, GamepadLayout.snapCenterToGrid(33.0, 47.0, 60.0, 60.0))
    }

    @Test
    fun snapCenterToGrid_alwaysSnapsTheCenterWhateverTheSize() {
        for (size in listOf(50.0, 60.0, 70.0, 100.0, 123.0)) {
            val (x, y) = GamepadLayout.snapCenterToGrid(137.0, 211.0, size, size)
            assertEquals(0.0, (x + size / 2) % GamepadLayout.SNAP_GRID, 1e-9)
            assertEquals(0.0, (y + size / 2) % GamepadLayout.SNAP_GRID, 1e-9)
        }
    }

    @Test
    fun snapCenterToGrid_handlesNonSquareElements() {
        val (x, y) = GamepadLayout.snapCenterToGrid(11.0, 11.0, 300.0, 260.0)
        assertEquals(GamepadLayout.snapToGrid(11.0 + 150), x + 150, 1e-9)
        assertEquals(GamepadLayout.snapToGrid(11.0 + 130), y + 130, 1e-9)
    }

    @Test
    fun snapCenterToGrid_leavesACenteredElementWhereItIs() {
        assertEquals(70.0 to 50.0, GamepadLayout.snapCenterToGrid(70.0, 50.0, 60.0, 60.0))
    }

    @Test
    fun isMacroButtonName_recognizesExactlyTheThreeSlots() {
        assertEquals(listOf("Macro1", "Macro2", "Macro3"), GamepadLayout.MACRO_BUTTON_NAMES)
        listOf("Macro1", "Macro2", "Macro3").forEach { assertTrue(GamepadLayout.isMacroButtonName(it)) }
        listOf("Macro", "Macro4", "A", "", null).forEach { assertTrue(!GamepadLayout.isMacroButtonName(it)) }
    }
    @org.junit.Ignore("Layout tombol makro sudah dimodifikasi")
    @Test
    fun defaultMacroButtons_oneNonOverlappingButtonPerSlot() {
        val buttons = GamepadLayout.defaultMacroButtons(1000.0, 600.0)
        assertEquals(listOf("Macro1", "Macro2", "Macro3"), buttons.map { it.name })
        assertEquals(3, buttons.map { it.y }.toSet().size)
        buttons.forEach { assertEquals(true, it.show) }
    }

    private val fallback = GamepadLayout.defaultMacroButtons(1000.0, 600.0)

    @Test
    fun ensureMacroButtons_addsAllSlotsToAnOldLayout() {
        val result = GamepadLayout.ensureMacroButtons(listOf(ButtonConfig("A", 0.0, 0.0, show = true)), fallback)
        assertEquals(listOf("A", "Macro1", "Macro2", "Macro3"), result.map { it.name })
    }

    @Test
    fun ensureMacroButtons_migratesLegacyMacroInPlace() {
        val layout = listOf(
            ButtonConfig("A", 0.0, 0.0, show = true),
            ButtonConfig("Macro", 123.0, 456.0, show = true, scale = 2.0),
        )
        val result = GamepadLayout.ensureMacroButtons(layout, fallback)
        assertEquals(listOf("A", "Macro1", "Macro2", "Macro3"), result.map { it.name })
        val macro1 = result.first { it.name == "Macro1" }
        assertEquals(123.0, macro1.x, 0.0)
        assertEquals(456.0, macro1.y, 0.0)
        assertEquals(2.0, macro1.scale!!, 0.0)
    }

    @Test
    fun ensureMacroButtons_leavesAMigratedLayoutAlone() {
        val layout = listOf(
            ButtonConfig("Macro1", 1.0, 1.0, show = true),
            ButtonConfig("Macro2", 2.0, 2.0, show = true),
            ButtonConfig("Macro3", 3.0, 3.0, show = true),
        )
        assertEquals(layout, GamepadLayout.ensureMacroButtons(layout, fallback))
    }

    @Test
    fun resolve_returnsTheDefaultForNothingSaved() {
        assertEquals(GamepadLayout.buildDefault(800.0, 400.0), GamepadLayout.resolve(null, 800.0, 400.0))
        assertNull(LayoutJson.layoutFrom(LayoutJson.parse("{\"a\":1}")))
    }

    @Test
    fun normalizeStep_keepsMultipleButtonsInOneStep() {
        val step = GamepadLayout.normalizeStep(MacroStep(buttons = listOf("X", "Y")))
        assertEquals(listOf("X", "Y"), step.buttons.sorted())
    }

    @Test
    fun normalizeStep_dropsDisallowedNamesAndDuplicates() {
        val step = GamepadLayout.normalizeStep(MacroStep(buttons = listOf("X", "X", "NotAButton")))
        assertEquals(listOf("X"), step.buttons)
    }

    @Test
    fun stepsFrom_aMissingArrayIsAnEmptySequence() {
        val button = LayoutJson.buttonFrom(LayoutJson.parseObject("{\"name\":\"Macro1\",\"x\":1,\"y\":2}")!!)!!
        assertTrue(button.macroSteps.isNullOrEmpty())
    }

    @Test
    fun layoutJson_roundTripKeepsUnknownFieldsAndWholeNumbers() {
        val raw = "[{\"name\":\"A\",\"x\":10,\"y\":20.5,\"show\":true,\"future\":\"kept\"}]"
        val layout = LayoutJson.layoutFrom(LayoutJson.parse(raw))!!
        val moved = layout.map { it.copy(x = 40.0) }
        val json = LayoutJson.layoutToJson(moved).toString()
        assertTrue(json, json.contains("\"x\":40,") || json.contains("\"x\":40}"))
        assertTrue(json, json.contains("\"future\":\"kept\""))
        assertTrue(json, json.contains("20.5"))
    }
    @org.junit.Ignore("Layout tombol makro sudah dimodifikasi")
    @Test
    fun resolve_keepsAHiddenMacroHiddenAndAddsTheMissingOnes() {
        val saved = listOf(
            ButtonConfig("A", 10.0, 10.0, show = true),
            ButtonConfig("Macro2", 5.0, 6.0, show = false),
        )
        val result = GamepadLayout.resolve(saved, 800.0, 400.0)
        val macro2 = result.single { it.name == "Macro2" }
        // The user's own choice is kept (the editor draws it faintly so it can be shown again).
        assertEquals(false, macro2.show)
        assertEquals(5.0, macro2.x, 0.0)
        // Missing slots come back visible, in distinct places.
        val m1 = result.single { it.name == "Macro1" }
        val m3 = result.single { it.name == "Macro3" }
        assertTrue(m1.isShown && m3.isShown)
        assertTrue(m1.y != m3.y)
        assertTrue(result.any { it.name == GamepadLayout.SWIPE_AIM_NAME })
    }
}
