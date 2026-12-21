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

    @Test fun shapeIgnoresNumbersOnly() {
        val a = "LED Temperature of Left :34℃\nGimbal Linkage : On\n [1/4] ▶:a.mp3"
        val b = "LED Temperature of Left :33℃\nGimbal Linkage : On\n [1/4] ▶:a.mp3"
        val c = "LED Temperature of Left :33℃\nGimbal Linkage : Off\n [1/4] ▶:a.mp3"
        assertEquals(Core.shape(a), Core.shape(b))
        assertTrue(Core.shape(a) != Core.shape(c))
        assertEquals("v# x=# y=#", Core.shape("v1.5 x=-3 y=10"))
    }
}
