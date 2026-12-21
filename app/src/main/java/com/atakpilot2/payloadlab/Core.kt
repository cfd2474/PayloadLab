package com.atakpilot2.payloadlab

/**
 * Plain logic with no DJI types, so it can be unit-tested: hex handling, the probe table and
 * the before/after comparison of a command.
 */
object Core {

    /** Control types, as named by DJI's WidgetType. */
    val TYPES = listOf("BUTTON", "SWITCH", "RANGE", "LIST", "INPUT")

    /** "24 05 00 01 23", "2405000123" or "0x24,0x05" → bytes; null if not valid hex. */
    fun parseHex(text: String): ByteArray? {
        val clean = text.replace("0x", "", ignoreCase = true).filter { !it.isWhitespace() && it != ',' && it != ':' }
        if (clean.isEmpty() || clean.length % 2 != 0) return null
        if (clean.any { Character.digit(it, 16) < 0 }) return null
        return ByteArray(clean.length / 2) { i -> clean.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }

    fun hex(bytes: ByteArray?): String =
        bytes?.joinToString(" ") { String.format("%02X", it.toInt() and 0xFF) } ?: "null"

    /** Printable ASCII next to the hex, '.' for the rest. */
    fun ascii(bytes: ByteArray?): String =
        bytes?.map { b -> val c = b.toInt() and 0xFF; if (c in 32..126) c.toChar() else '.' }?.joinToString("") ?: ""

    /**
     * [s] with every number replaced by "#", so a status text whose readings change (temperatures)
     * but whose wording doesn't is logged once, not every second.
     */
    fun shape(s: String): String = s.replace(Regex("-?\\d+(\\.\\d+)?"), "#")

    /** One probe read: the payload answered (value) or not (error code). */
    data class Read(val type: String, val index: Int, val value: Int?, val error: String?)

    /** Key for a (type, index) pair, e.g. "SWITCH#3". */
    fun key(type: String, index: Int) = "$type#$index"

    /**
     * The probe results as a table: the controls that answered, then a count of the errors by kind
     * (so 160 identical "not supported" lines don't bury the few that answered).
     */
    fun probeTable(reads: List<Read>): String {
        val sb = StringBuilder()
        val ok = reads.filter { it.value != null }
        sb.append("Answered: ${ok.size} of ${reads.size}\n")
        for (r in ok) sb.append("  ${key(r.type, r.index)} = ${r.value}\n")
        val errs = reads.filter { it.value == null }.groupBy { it.error ?: "?" }
        for ((e, l) in errs.entries.sortedByDescending { it.value.size }) {
            sb.append("  no answer ($e): ${l.size}")
            if (l.size <= 12) sb.append(" [${l.joinToString(", ") { key(it.type, it.index) }}]")
            sb.append('\n')
        }
        return sb.toString()
    }

    /** What changed between two sets of readings (type#index → value). */
    fun diff(before: Map<String, Int?>, after: Map<String, Int?>): List<String> {
        val keys = (before.keys + after.keys).toSortedSet()
        return keys.mapNotNull { k ->
            val b = before[k]; val a = after[k]
            if (b == a) null else "$k: ${b ?: "-"} → ${a ?: "-"}"
        }
    }
}
