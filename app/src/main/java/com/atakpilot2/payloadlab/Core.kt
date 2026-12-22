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

    // ---------------- finding controls by sending to them ----------------

    /** The order controls are tested in: switches first, so a light can be on for its sliders. */
    val TEST_ORDER = listOf("SWITCH", "BUTTON", "RANGE", "LIST", "INPUT")

    /** What the scan sends each number to see if it's there: off, first item, or a slider's middle. */
    fun scanValue(type: String): Int = if (type == "RANGE") 50 else 0

    /** The values that make a control do something, in order; [rest] is the value it's normally at. */
    fun testValues(type: String, rest: Int = scanValue(type)): List<Int> = when (type) {
        "RANGE" -> listOf(0, 100)
        "LIST" -> (0..2).filter { it != rest }
        "SWITCH" -> listOf(if (rest == 1) 0 else 1)
        else -> listOf(1)
    }

    const val HOOK = "Hook or release"

    /**
     * Whether a tested control is put back to its rest value. A button has none, and some payloads
     * act on any value: the FT30's hooks opened again when their switch or button was sent 0.
     */
    fun sendsRest(type: String, answer: String?): Boolean = type != "BUTTON" && !(type == "SWITCH" && answer.orEmpty().startsWith(HOOK))

    /**
     * Values to try to undo a scan command that changed the payload's status text for good (the
     * scan's 0 switched the FT30 from English to Chinese). None for controls with no such state.
     */
    fun undoValues(type: String): List<Int> = when (type) {
        "SWITCH" -> listOf(1)
        "LIST" -> listOf(1, 2, 3, 4)
        else -> emptyList()
    }

    const val NOTHING = "Nothing visible"
    const val LIGHT = "Light on"

    /** One test: work [control], with the switch [with] turned on first if there is one. */
    data class Step(val control: Control, val with: Control?)

    private fun light(answers: Map<Control, String>): Control? =
        answers.entries.firstOrNull { it.key.type == "SWITCH" && it.value.startsWith(LIGHT) }?.key

    /**
     * The tests left once every switch had its turn. If one of them was the light, brightness and
     * power only show while it's on: so it's on for the [rest], and for a second try of each
     * switch that showed nothing.
     */
    fun afterSwitches(answers: Map<Control, String>, rest: List<Control>): List<Step> {
        val light = light(answers) ?: return rest.map { Step(it, null) }
        val again = answers.filter { it.key.type == "SWITCH" && it.value.startsWith(NOTHING) }.keys
        return (again + rest).map { Step(it, light) }
    }

    /**
     * A last try once everything had its turn, for a payload with no light: a switch that showed
     * nothing may be a lock (as on the FT30 drop kit), so the other controls that showed nothing
     * are worked again with the first such switch on.
     */
    fun afterAll(answers: Map<Control, String>): List<Step> {
        if (light(answers) != null) return emptyList()
        val nothing = answers.filter { it.value.startsWith(NOTHING) }.keys
        val lock = nothing.firstOrNull { it.type == "SWITCH" } ?: return emptyList()
        return (nothing - lock).map { Step(it, lock) }
    }

    /** One command of the scan: accepted ([error] null) or not, and how long the answer took. */
    data class Try(val type: String, val index: Int, val error: String?, val ms: Long)

    /** A control the payload has. */
    data class Control(val type: String, val index: Int) { override fun toString() = key(type, index) }

    /** The payload's own "I have no such control" (seen from the GL60 Plus). */
    fun isRefusal(error: String?): Boolean = error != null && Regex("SetWidgetValue:-7(?!\\d)").containsMatchIn(error)

    /** The controls that accepted a command, in [TEST_ORDER]; one per number. */
    fun controls(tries: List<Try>): List<Control> = tries.filter { it.error == null }
        .groupBy { it.index }.values
        .map { l -> l.minByOrNull { TEST_ORDER.indexOf(it.type) }!! }
        .sortedWith(compareBy({ TEST_ORDER.indexOf(it.type) }, { it.index }))
        .map { Control(it.type, it.index) }

    /** Numbers that accepted more than one type, so their type is a guess. */
    fun ambiguous(tries: List<Try>): Map<Int, List<String>> = tries.filter { it.error == null }
        .groupBy({ it.index }, { it.type }).filter { it.value.size > 1 }.toSortedMap()

    /** What the scan shows, in one sentence. */
    fun verdict(tries: List<Try>): String {
        if (tries.isEmpty()) return "Nothing was sent."
        val ok = tries.count { it.error == null }
        val refused = tries.count { isRefusal(it.error) }
        val median = tries.map { it.ms }.sorted()[tries.size / 2]
        return when {
            ok == tries.size -> "Every command was accepted, so the answers don't show which controls are real: test them by watching the payload."
            ok > 0 -> "The payload accepts commands: ${controls(tries).size} controls found."
            refused == tries.size -> "Every command was refused (-7, median $median ms): " +
                (if (median >= LOCAL_MS) "the round trip suggests the payload answered, but it has none of these controls."
                else "too quick for a round trip, so the SDK probably refused them itself.")
            tries.all { it.error?.startsWith("no answer") == true } -> "No command got an answer: the payload doesn't handle control commands on this port."
            median < LOCAL_MS -> "The SDK refused the commands itself (median $median ms): nothing reached the payload."
            else -> "No command was accepted (median $median ms): see the errors above."
        }
    }

    /** Quicker than this can't be a round trip to the payload (the GL60 Plus takes 37-155 ms). */
    const val LOCAL_MS = 20L

    /** The scan as a table: accepted controls, then the errors counted by kind. */
    fun scanTable(tries: List<Try>): String {
        val sb = StringBuilder("Accepted: ${tries.count { it.error == null }} of ${tries.size}\n")
        for (t in TEST_ORDER) {
            val l = tries.filter { it.type == t && it.error == null }
            if (l.isNotEmpty()) sb.append("  $t: ${l.joinToString(", ") { "#${it.index} (${it.ms} ms)" }}\n")
        }
        for ((n, types) in ambiguous(tries)) sb.append("  #$n accepted several types (${types.joinToString("/")}): its type is a guess\n")
        for ((e, l) in tries.filter { it.error != null }.groupBy { it.error!! }.entries.sortedByDescending { it.value.size }) {
            val ms = l.map { it.ms }.sorted()
            sb.append("  $e: ${l.size} (${ms.first()}-${ms.last()} ms)\n")
        }
        return sb.toString()
    }

    /** The lines of a status text that changed, as "old → new". */
    fun textChanges(before: String?, after: String?): List<String> {
        if (before == after) return emptyList()
        val a = before.orEmpty().lines().map { it.trim() }
        val b = after.orEmpty().lines().map { it.trim() }
        return (0 until maxOf(a.size, b.size)).mapNotNull { i ->
            val x = a.getOrElse(i) { "" }; val y = b.getOrElse(i) { "" }
            if (x == y) null else "${x.ifEmpty { "(nothing)" }} → ${y.ifEmpty { "(nothing)" }}"
        }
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
