package com.atakpilot2.payloadlab

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import dji.v5.manager.aircraft.payload.PayloadIndexType
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * One screen: what the app knows (left) and the log that becomes the report (right).
 * Reads are free; anything sent to the payload is confirmed first (once for a whole scan).
 */
class MainActivity : Activity() {

    private val d by lazy { resources.displayMetrics.density }
    private lateinit var statusView: TextView
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var portSpinner: Spinner
    private var ports: List<PayloadIndexType> = emptyList()
    private var shownLines = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(build())
        Lab.onChange = { refresh() }
        if (Lab.registered) Lab.attachAll()
        refresh()
    }

    override fun onDestroy() {
        Lab.onChange = null
        super.onDestroy()
    }

    // ---------------- layout ----------------

    private fun px(v: Int) = (v * d).toInt()

    private fun text(s: String, size: Float = 14f, bold: Boolean = false, color: Int = Color.parseColor("#ECEFF1")) =
        TextView(this).apply {
            text = s; textSize = size; setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, px(4), 0, px(2))
        }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; textSize = 13f
        setOnClickListener { onClick() }
    }

    private fun row(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        for (v in views) addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun number(hint: String, initial: String) = EditText(this).apply {
        this.hint = hint; setText(initial); inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
        textSize = 14f; setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
    }

    private fun spinner(items: List<String>) = Spinner(this).apply {
        adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, items)
    }

    private lateinit var probeType: Spinner
    private lateinit var probeMax: EditText
    private lateinit var findMax: EditText
    private lateinit var sendType: Spinner
    private lateinit var sendIndex: EditText
    private lateinit var sendValue: EditText
    private lateinit var rawHex: EditText
    private lateinit var noteText: EditText

    private fun build(): View {
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(12), px(8), px(12), px(8)) }
        left.addView(text("Payload Lab ${BuildConfig.VERSION_NAME} (${BuildConfig.GIT_COMMIT})", 18f, true))
        left.addView(text("For decoding a payload's controls. Close DJI Pilot 2 and ATAKPilot2 first (only one app can use the aircraft).", 13f))
        left.addView(text("On the ground with the motors off (the propellers can stay on). Finding and testing controls makes the " +
            "payload act: people clear, nothing hanging on a hook, don't look into a light.", 13f, color = Color.parseColor("#FFB74D")))
        statusView = text("", 13f, color = Color.parseColor("#80CBC4"))
        left.addView(statusView)

        left.addView(text("1. Port", 15f, true))
        portSpinner = Spinner(this)
        left.addView(row(portSpinner, button("Refresh") { Lab.attachAll(); refreshPorts() }))

        left.addView(text("2. Find controls (makes the payload act)", 15f, true))
        findMax = number("highest number", "29")
        left.addView(row(button("Find controls (about 1 min)") { confirmFind() }, findMax))
        left.addView(row(
            button("Test found controls") { startTest() },
            button("Side channels") { port()?.let(Lab::sideChannels) },
            button("Stop") { Lab.stop() },
        ))
        left.addView(text("Tries every control number and lists the ones the payload accepts. Then each one is worked in turn and you " +
            "pick what it did. The report saves to Downloads.", 12f, color = Color.GRAY))

        left.addView(text("3. Collect (read-only)", 15f, true))
        left.addView(row(button("Run read-only check (about 3 min)") {
            val p = port() ?: return@button
            Lab.check(p) { saveToDownloads() }
        }))
        left.addView(text("Snapshot, ask for controls and probe 0–15 of every type, then the report saves to Downloads. Or run the steps one at a time:", 12f, color = Color.GRAY))
        left.addView(row(
            button("Snapshot") { port()?.let(Lab::snapshot) },
            button("Ask for controls") { port()?.let(Lab::pull) },
            button("Fetch control file") { port()?.let(Lab::fetchFile) },
        ))
        probeType = spinner(listOf("All types") + Core.TYPES)
        probeMax = number("highest number", "15")
        left.addView(row(probeType, probeMax))
        left.addView(row(
            button("Probe (read-only)") {
                val p = port() ?: return@button
                val types = if (probeType.selectedItemPosition == 0) Core.TYPES else listOf(probeType.selectedItem as String)
                val max = probeMax.text.toString().toIntOrNull()?.coerceIn(0, 63) ?: 15
                Lab.probe(p, types, max)
            },
            button("Stop") { Lab.stop() },
        ))

        left.addView(text("4. Test one control (makes the payload act)", 15f, true))
        sendType = spinner(Core.TYPES)
        sendIndex = number("number", "0")
        sendValue = number("value", "1")
        left.addView(row(sendType, sendIndex, sendValue))
        left.addView(text("Button: value 1 = press. Switch: 1 on, 0 off. Slider: its value. List: the item's position from 0.", 12f, color = Color.GRAY))
        left.addView(row(button("Send…") { confirmSend() }))
        left.addView(text("What happened?", 13f, true))
        left.addView(row(
            button("Nothing") { Lab.note("OBSERVED: nothing happened") },
            button("Something…") { observe() },
        ))

        left.addView(text("5. Raw data (advanced, makes the payload act)", 15f, true))
        rawHex = EditText(this).apply { hint = "hex bytes, e.g. 24 05 00 01 01 00 23"; textSize = 14f; setTextColor(Color.WHITE); setHintTextColor(Color.GRAY) }
        left.addView(rawHex)
        left.addView(row(button("Send raw…") { confirmRaw() }))

        left.addView(text("6. Notes and report", 15f, true))
        noteText = EditText(this).apply { hint = "a note for the report"; textSize = 14f; setTextColor(Color.WHITE); setHintTextColor(Color.GRAY) }
        left.addView(noteText)
        left.addView(row(
            button("Add note") {
                val t = noteText.text.toString().trim()
                if (t.isNotEmpty()) { Lab.note("NOTE: $t"); noteText.setText("") }
            },
        ))
        left.addView(row(
            button("Share report") { share() },
            button("Save to Downloads") { saveToDownloads() },
            button("Clear log") { confirm("Clear the log?", "The report starts again from empty.") { Lab.clearLog() } },
        ))

        val leftScroll = ScrollView(this).apply { addView(left) }
        logView = TextView(this).apply {
            typeface = Typeface.MONOSPACE; textSize = 11f; setTextColor(Color.parseColor("#CFD8DC"))
            setPadding(px(8), px(8), px(8), px(8)); setTextIsSelectable(true)
        }
        logScroll = ScrollView(this).apply { addView(logView); setBackgroundColor(Color.parseColor("#101418")) }

        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#1B2126"))
            addView(leftScroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            addView(logScroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.3f))
        }
    }

    // ---------------- state ----------------

    private fun refresh() {
        val busy = Lab.busy
        statusView.text = buildString {
            append(if (Lab.registered) "SDK registered" else "SDK not registered yet")
            append(" · ${Lab.managers().size} payload ports")
            if (busy != null) append(" · working: $busy")
            append("\n").append(Lab.status())
        }
        val all = Lab.logText()
        val n = all.length
        if (n != shownLines) {
            shownLines = n
            logView.text = all
            logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
        }
        if (ports.size != Lab.managers().size) refreshPorts()
    }

    private fun refreshPorts() {
        val keep = port()
        ports = Lab.managers().keys.toList()
        portSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, ports.map { Lab.portLabel(it) })
        keep?.let { k -> ports.indexOf(k).takeIf { it >= 0 }?.let { portSpinner.setSelection(it) } }
        portSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {}
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun port(): PayloadIndexType? {
        val p = ports.getOrNull(portSpinner.selectedItemPosition)
        if (p == null) Toast.makeText(this, "No payload port yet: connect the aircraft and press Refresh.", Toast.LENGTH_LONG).show()
        return p
    }

    // ---------------- dialogs ----------------

    private fun confirm(title: String, message: String, ok: () -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setMessage(message)
            .setPositiveButton("Yes") { _, _ -> ok() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun confirmSend() {
        val p = port() ?: return
        val type = sendType.selectedItem as String
        val index = sendIndex.text.toString().toIntOrNull() ?: return toast("Enter the control number")
        val value = sendValue.text.toString().toIntOrNull() ?: return toast("Enter a value")
        confirm("Send to the payload?",
            "${Lab.portLabel(p)}\n$type #$index = $value\n\nThis can make the payload act (a light, a hook release). " +
                "Only on the ground, motors off, nothing on the hooks, people clear.") {
            Lab.send(p, type, index, value)
        }
    }

    private fun confirmRaw() {
        val p = port() ?: return
        val bytes = Core.parseHex(rawHex.text.toString()) ?: return toast("Not valid hex bytes")
        confirm("Send raw bytes to the payload?",
            "${Lab.portLabel(p)}\n${Core.hex(bytes)}\n\nUnknown bytes can make a payload act. Only on the ground, motors off, nothing on the hooks.") {
            Lab.sendRaw(p, bytes)
        }
    }

    // ---------------- find and test ----------------

    /** The last scan: its port and controls. */
    private var scanned: Pair<PayloadIndexType, List<Core.Control>>? = null

    private fun confirmFind() {
        val p = port() ?: return
        val max = findMax.text.toString().toIntOrNull()?.coerceIn(0, 63) ?: 29
        confirm("Find the controls of ${Lab.portLabel(p)}?",
            "This sends a command to every control number 0–$max. The payload can move, light up, make a sound or open a hook, " +
                "and sliders end at their middle.\n\nOnly on the ground, motors off, nothing on the hooks, people clear.") {
            Lab.findControls(p, max) { controls -> showFound(p, controls) }
        }
    }

    private fun showFound(p: PayloadIndexType, controls: List<Core.Control>) {
        scanned = p to controls
        saveToDownloads()
        if (isFinishing || isDestroyed) return
        val b = AlertDialog.Builder(this)
        if (controls.isEmpty()) b.setTitle("No controls found").setMessage(Lab.status() + "\n\nThe report is in Downloads.")
            .setPositiveButton("OK", null)
        else b.setTitle("${controls.size} controls found")
            .setMessage("Next, the app works each one for a few seconds and asks what it did. Watch the payload.")
            .setPositiveButton("Test them") { _, _ -> startTest() }
            .setNegativeButton("Later", null)
        b.show()
    }

    /** What the tester said about each control in this test. */
    private val answers = LinkedHashMap<Core.Control, String>()

    private fun startTest() {
        val (p, controls) = scanned ?: return toast("Run Find controls first")
        if (controls.isEmpty()) return toast("The last scan found no controls")
        if (Lab.busy != null) return toast("Busy: ${Lab.busy}")
        answers.clear()
        val (switches, rest) = controls.partition { it.type == "SWITCH" }
        val rounds = ArrayDeque<() -> List<Core.Step>>()
        rounds += { Core.afterSwitches(answers, rest) }
        rounds += { Core.afterAll(answers) }
        testNext(p, switches.map { Core.Step(it, null) }, rounds, null)
    }

    /**
     * Runs the first of [steps]; once they're done, those of the next round. [on] is the switch the
     * last step kept on; it goes off at the end.
     */
    private fun testNext(p: PayloadIndexType, steps: List<Core.Step>, rounds: ArrayDeque<() -> List<Core.Step>>, on: Core.Control?) {
        val s = steps.firstOrNull()
        if (s == null) {
            val more = rounds.removeFirstOrNull() ?: return endTest(p, on)
            return testNext(p, more(), rounds, on)
        }
        toast("Testing ${s.control}: watch the payload")
        Lab.exercise(p, s.control, s.with) { changes -> if (!isFinishing && !isDestroyed) askWhat(p, steps, rounds, changes) }
    }

    private fun askWhat(p: PayloadIndexType, steps: List<Core.Step>, rounds: ArrayDeque<() -> List<Core.Step>>, changes: List<String>) {
        val c = steps[0].control
        val with = steps[0].with
        val other = "Something else (describe below)"
        val choices = listOf(Core.NOTHING, Core.LIGHT, "Flashing / strobe", "Brighter or dimmer", "Red / blue lights",
            "Moved", "Sound", "Hook or release", other)
        val pick = spinner(choices)
        val words = EditText(this).apply { hint = "details (optional)" }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(px(20), px(8), px(20), 0)
            if (changes.isNotEmpty()) addView(TextView(context).apply { text = "The payload reported:\n" + changes.joinToString("\n") })
            addView(pick); addView(words)
        }
        AlertDialog.Builder(this).setTitle("$c: what happened?")
            .setMessage("The app sent ${Core.testValues(c.type).joinToString(", then ")}" +
                (if (with != null) ", with $with on. Did anything change?" else "."))
            .setView(ScrollView(this).apply { addView(box) }).setCancelable(false)
            .setPositiveButton("Next") { _, _ ->
                val detail = words.text.toString().trim()
                val chosen = choices[pick.selectedItemPosition]
                val what = (if (chosen == other) "Something else" else chosen) + (if (with != null) " (with $with on)" else "") +
                    if (detail.isEmpty()) "" else ": $detail"
                answers[c] = what
                Lab.settle(p, c, what) { testNext(p, steps.drop(1), rounds, with) }
            }
            .setNeutralButton("Again") { _, _ -> testNext(p, steps, rounds, with) }
            .setNegativeButton("Finish") { _, _ -> endTest(p, with, c) }
            .show()
    }

    private fun endTest(p: PayloadIndexType, vararg on: Core.Control?) {
        Lab.restAll(p, on.filterNotNull()) { saveToDownloads() }
    }

    private fun observe() {
        val input = EditText(this).apply { hint = "e.g. light on, hook 1 opened, beeped" }
        AlertDialog.Builder(this).setTitle("What happened?").setView(input)
            .setPositiveButton("Add") { _, _ -> Lab.note("OBSERVED: ${input.text.toString().trim().ifEmpty { "something (no description)" }}") }
            .setNegativeButton("Cancel", null).show()
    }

    private fun toast(s: String) { Toast.makeText(this, s, Toast.LENGTH_LONG).show() }

    // ---------------- report ----------------

    private fun report(): Pair<String, String> {
        val utc = SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val name = "payloadlab-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".txt"
        val sdk = runCatching { dji.v5.manager.SDKManager.getInstance().sdkVersion }.getOrNull() ?: "?"
        val ports = Lab.managers().keys.joinToString(", ") { Lab.portLabel(it) }
        val head = """
            |Payload Lab report
            |App: ${BuildConfig.VERSION_NAME} (${BuildConfig.GIT_COMMIT}) · DJI SDK $sdk
            |Device: ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}
            |Aircraft: ${Lab.aircraft()}
            |Time: ${utc.format(Date())}
            |Ports: $ports
            |
            """.trimMargin()
        val latest = Lab.latestValues()
        val found = Lab.foundTable()
        return name to head + "\n" + (if (found.isNotEmpty()) "$found\n\n" else "") + Lab.logText() + "\n" + (if (latest.isNotEmpty()) "\n$latest\n" else "")
    }

    private fun share() {
        val (name, body) = report()
        val dir = File(cacheDir, "reports").apply { mkdirs() }
        val f = File(dir, name).apply { writeText(body) }
        val uri = FileProvider.getUriForFile(this, "$packageName.files", f)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(Intent.createChooser(send, "Share report")) }
            .onFailure { toast("No app to share with: use Save to Downloads") }
    }

    private fun saveToDownloads() {
        val (name, body) = report()
        if (Build.VERSION.SDK_INT < 29) return toast("Needs Android 10 or later: use Share report")
        runCatching {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("no file")
            contentResolver.openOutputStream(uri)!!.use { it.write(body.toByteArray()) }
        }.onSuccess { toast("Saved to Downloads: $name") }
            .onFailure { toast("Couldn't save: ${it.message}") }
    }
}
