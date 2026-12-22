package com.atakpilot2.payloadlab

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreTest {

    @Test fun parsesHexInCommonForms() {
        val want = byteArrayOf(0x24, 0x05, 0x00, 0x01, 0x23)
        assertArrayEquals(want, Core.parseHex("24 05 00 01 23"))
        assertArrayEquals(want, Core.parseHex("2405000123"))
        assertArrayEquals(want, Core.parseHex("0x24,0x05,0x00,0x01,0x23"))
        assertArrayEquals(byteArrayOf(0xFF.toByte()), Core.parseHex("ff"))
    }

    @Test fun rejectsBadHex() {
        assertNull(Core.parseHex(""))
        assertNull(Core.parseHex("123"))
        assertNull(Core.parseHex("zz"))
    }

    @Test fun hexAndAscii() {
        val b = byteArrayOf(0x41, 0x00, 0x7E, 0xFF.toByte())
        assertEquals("41 00 7E FF", Core.hex(b))
        assertEquals("A.~.", Core.ascii(b))
        assertEquals("null", Core.hex(null))
    }

    @Test fun probeTableListsAnswersAndGroupsErrors() {
        val reads = listOf(
            Core.Read("SWITCH", 0, 1, null),
            Core.Read("SWITCH", 1, null, "NOT_SUPPORTED"),
            Core.Read("SWITCH", 2, null, "NOT_SUPPORTED"),
            Core.Read("BUTTON", 0, null, "no answer in 2.5 s"),
        )
        val t = Core.probeTable(reads)
        assertTrue(t, t.startsWith("Answered: 1 of 4"))
        assertTrue(t, t.contains("SWITCH#0 = 1"))
        assertTrue(t, t.contains("no answer (NOT_SUPPORTED): 2 [SWITCH#1, SWITCH#2]"))
        assertTrue(t, t.contains("no answer (no answer in 2.5 s): 1"))
    }

    @Test fun diffShowsOnlyChanges() {
        val before = mapOf("SWITCH#0" to 0, "SWITCH#1" to 1, "RANGE#2" to null)
        val after = mapOf("SWITCH#0" to 1, "SWITCH#1" to 1, "RANGE#2" to 50)
        assertEquals(listOf("RANGE#2: - → 50", "SWITCH#0: 0 → 1"), Core.diff(before, after))
        assertEquals(emptyList<String>(), Core.diff(before, before))
    }

    private val minus7 = "SYSTEM_ERROR PAYLOAD.SetWidgetValue:-7"

    /** The GL60 Plus as it answered on 2026-12-06: 7 switches and 5 sliders (button 9 found by hand). */
    private fun gl60(): List<Core.Try> {
        val has = mapOf("SWITCH" to setOf(0, 1, 3, 4, 10, 11, 12), "RANGE" to setOf(2, 5, 6, 7, 8), "BUTTON" to setOf(9))
        return (0..16).flatMap { i -> Core.TEST_ORDER.map { t -> Core.Try(t, i, if (i in has[t].orEmpty()) null else minus7, 60L + i) } }
    }

    @Test fun findsTheGl60sControls() {
        assertEquals(
            listOf(0, 1, 3, 4, 10, 11, 12).map { Core.Control("SWITCH", it) } + Core.Control("BUTTON", 9) +
                listOf(2, 5, 6, 7, 8).map { Core.Control("RANGE", it) },
            Core.controls(gl60()))
        assertTrue(Core.ambiguous(gl60()).isEmpty())
        assertTrue(Core.verdict(gl60()).contains("13 controls found"))
        assertTrue(Core.scanTable(gl60()), Core.scanTable(gl60()).startsWith("Accepted: 13 of 85"))
    }

    @Test fun lightIsOnForWhatShowedNothingAndForTheRest() {
        fun sw(n: Int) = Core.Control("SWITCH", n)
        val rest = listOf(Core.Control("BUTTON", 9), Core.Control("RANGE", 2))
        // The GL60 Plus as tested on 2026-12-22.
        val said = linkedMapOf(sw(0) to "Light on", sw(1) to "Flashing / strobe", sw(3) to "Light on: same light", sw(10) to "Nothing visible", sw(11) to "Nothing visible")
        assertEquals((listOf(sw(10), sw(11)) + rest).map { Core.Step(it, sw(0)) }, Core.afterSwitches(said, rest))
        // No light: nothing is repeated.
        assertEquals(rest.map { Core.Step(it, null) }, Core.afterSwitches(mapOf(sw(10) to "Nothing visible"), rest))
        assertEquals(emptyList<Core.Step>(), Core.afterSwitches(emptyMap(), emptyList()))
    }

    @Test fun aLockIsTriedForWhatShowedNothing() {
        val lock = Core.Control("SWITCH", 0)
        val hooks = listOf(Core.Control("BUTTON", 1), Core.Control("BUTTON", 2))
        // A drop kit whose hooks only turn with its lock switch on.
        val said = linkedMapOf(lock to "Nothing visible", hooks[0] to "Nothing visible", hooks[1] to "Nothing visible: maybe a click")
        assertEquals(hooks.map { Core.Step(it, null) }, Core.afterSwitches(mapOf(lock to "Nothing visible"), hooks))
        assertEquals(hooks.map { Core.Step(it, lock) }, Core.afterAll(said))
        // The hooks already turned, or a light was found: no second try.
        assertEquals(emptyList<Core.Step>(), Core.afterAll(mapOf(lock to "Nothing visible", hooks[0] to "Moved")))
        assertEquals(emptyList<Core.Step>(), Core.afterAll(said + (Core.Control("SWITCH", 3) to "Light on")))
    }

    /** From the FT30 on 2026-12-22: 0 opened its hooks again, and its language list was at 1. */
    @Test fun nothingIsSentBackToWhatActsOnAnyValue() {
        assertTrue(!Core.sendsRest("BUTTON", "Nothing visible"))
        assertTrue(!Core.sendsRest("SWITCH", "Hook or release (with SWITCH#0 on): left"))
        assertTrue(Core.sendsRest("SWITCH", "Light on"))
        assertTrue(Core.sendsRest("SWITCH", null))
        assertTrue(Core.sendsRest("RANGE", "Moved"))
        assertTrue(Core.sendsRest("LIST", "Hook or release"))
    }

    @Test fun testsMoveAwayFromTheRestValue() {
        assertEquals(listOf(1), Core.testValues("SWITCH"))
        assertEquals(listOf(0), Core.testValues("SWITCH", 1))
        assertEquals(listOf(1, 2), Core.testValues("LIST"))
        assertEquals(listOf(0, 2), Core.testValues("LIST", 1))
        assertEquals(listOf(0, 100), Core.testValues("RANGE"))
        assertEquals(emptyList<Int>(), Core.undoValues("BUTTON"))
        assertTrue(1 in Core.undoValues("LIST"))
    }

    @Test fun recognisesARefusal() {
        assertTrue(Core.isRefusal(minus7))
        assertTrue(!Core.isRefusal("SYSTEM_ERROR PAYLOAD.SetWidgetValue:-77"))
        assertTrue(!Core.isRefusal("INVALID_PARAM"))
        assertTrue(!Core.isRefusal(null))
    }

    @Test fun verdictTellsTheCasesApart() {
        fun all(error: String?, ms: Long) = Core.verdict((0..5).map { Core.Try("SWITCH", it, error, ms) })
        assertTrue(all(null, 60).startsWith("Every command was accepted"))
        assertTrue(all(minus7, 60).contains("payload answered"))
        assertTrue(all(minus7, 1).contains("SDK probably refused"))
        assertTrue(all("INVALID_PARAM", 1).contains("nothing reached the payload"))
        assertTrue(all("no answer in 3.0 s", 3000).startsWith("No command got an answer"))
        assertEquals("Nothing was sent.", Core.verdict(emptyList()))
    }

    @Test fun oneControlPerNumberWhenTypesOverlap() {
        val tries = listOf(Core.Try("RANGE", 4, null, 50), Core.Try("SWITCH", 4, null, 50))
        assertEquals(listOf(Core.Control("SWITCH", 4)), Core.controls(tries))
        assertEquals(setOf(4), Core.ambiguous(tries).keys)
    }

    @Test fun textChangesListsChangedLines() {
        val a = "LED Temperature of Left :15\nGimbal Linkage : On"
        assertEquals(listOf("Gimbal Linkage : On → Gimbal Linkage : Off"), Core.textChanges(a, a.replace("On", "Off")))
        assertEquals(emptyList<String>(), Core.textChanges(a, a))
        assertEquals(listOf("(nothing) → x"), Core.textChanges(null, "x"))
    }

    @Test fun shapeIgnoresNumbersOnly() {
        val a = "LED Temperature of Left :34℃\nGimbal Linkage : On\n [1/4] ▶:a.mp3"
        val b = "LED Temperature of Left :33℃\nGimbal Linkage : On\n [1/4] ▶:a.mp3"
        val c = "LED Temperature of Left :33℃\nGimbal Linkage : Off\n [1/4] ▶:a.mp3"
        assertEquals(Core.shape(a), Core.shape(b))
        assertTrue(Core.shape(a) != Core.shape(c))
        assertEquals("v# x=# y=#", Core.shape("v1.5 x=-3 y=10"))
    }
}
