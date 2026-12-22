package com.atakpilot2.payloadlab

import android.os.Handler
import android.os.Looper
import android.util.Log
import dji.sdk.keyvalue.key.DJIActionKeyInfo
import dji.sdk.keyvalue.key.DJIFlightControllerKey
import dji.sdk.keyvalue.key.DJIKeyInfo
import dji.sdk.keyvalue.key.DJIOnboardKey
import dji.sdk.keyvalue.key.DJIPayloadKey
import dji.sdk.keyvalue.key.DJIProductKey
import dji.sdk.keyvalue.key.KeyTools
import dji.sdk.keyvalue.value.base.DJIValue
import dji.sdk.keyvalue.value.common.ComponentIndexType
import dji.sdk.keyvalue.value.common.EmptyMsg
import dji.sdk.keyvalue.value.mop.PipelineDeviceType
import dji.sdk.keyvalue.value.mop.TransmissionControlType
import dji.sdk.keyvalue.value.payload.WidgetType
import dji.sdk.keyvalue.value.payload.WidgetValue
import dji.v5.common.callback.CommonCallbacks
import dji.v5.common.error.IDJIError
import dji.v5.manager.KeyManager
import dji.v5.manager.aircraft.payload.PayloadCenter
import dji.v5.manager.aircraft.payload.PayloadIndexType
import dji.v5.manager.aircraft.payload.data.PayloadWidgetInfo
import dji.v5.manager.aircraft.payload.listener.PayloadBasicInfoListener
import dji.v5.manager.aircraft.payload.listener.PayloadDataListener
import dji.v5.manager.aircraft.payload.listener.PayloadWidgetInfoListener
import dji.v5.manager.interfaces.IPayloadManager
import dji.v5.manager.mop.PipelineManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Everything the app does with a payload. Reads (listeners, snapshot, probe) never change the
 * payload; [findControls], [exercise], [send] and [sendRaw] do. The screen asks before each kind,
 * and none of them runs with the motors on (see [grounded]).
 * Every step is written to the log, which becomes the report.
 */
object Lab {
    private const val TAG = "PayloadLab"

    @Volatile var registered = false
    @Volatile private var statusText = "Starting…"
    private val lines = ArrayList<String>()
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    /** Screen observer: called on the main thread when the log or status changes. */
    @Volatile var onChange: (() -> Unit)? = null

    @Volatile var busy: String? = null
        private set
    @Volatile private var cancel = false

    fun status(s: String) { statusText = s; changed() }
    fun status(): String = statusText

    fun note(s: String) {
        val line = "${time.format(Date())}  $s"
        Log.i(TAG, s)
        synchronized(lines) { lines += line }
        changed()
    }

    fun changed() { main.post { onChange?.invoke() } }

    fun logText(): String = synchronized(lines) { lines.joinToString("\n") }
    fun clearLog() { synchronized(lines) { lines.clear() }; changed() }

    // ---------------- ports ----------------

    fun managers(): Map<PayloadIndexType, IPayloadManager> =
        runCatching { PayloadCenter.getInstance().payloadManager }.getOrNull().orEmpty()

    private fun comp(p: PayloadIndexType): ComponentIndexType? =
        runCatching { ComponentIndexType.valueOf(p.name) }.getOrNull()

    /** Last product name each port reported, for the port list. */
    private val names = HashMap<PayloadIndexType, String>()
    private val connected = HashSet<PayloadIndexType>()

    fun portLabel(p: PayloadIndexType): String = synchronized(names) {
        p.name + (names[p]?.let { " – $it" } ?: "") + if (p in connected) "" else " (nothing reported)"
    }

    // ---------------- listening (read-only) ----------------

    private val attached = HashSet<PayloadIndexType>()
    /** Last value logged per (port, source), so a value repeated many times is logged once with a count. */
    private val last = HashMap<String, String>()
    private val repeats = HashMap<String, Int>()
    /** Frames and status texts seen since a command was sent (see [send]). */
    @Volatile private var dataSince = 0

    /**
     * Logs [value] for [source] if it differs from the last one; counts repeats otherwise. A [noisy]
     * source (a status text with live readings) counts as changed only when its wording changes.
     */
    private fun seen(source: String, value: String, noisy: Boolean = false) {
        var repeated = 0
        val cmp = if (noisy) Core.shape(value) else value
        val log = synchronized(last) {
            if (last[source] == cmp) { repeats[source] = (repeats[source] ?: 0) + 1; false }
            else { repeated = repeats.remove(source) ?: 0; last[source] = cmp; true }
        }
        if (repeated > 0) note("($source: came $repeated more times" + (if (noisy) " with only its numbers changing)" else " unchanged)"))
        if (log) note("$source: $value")
        if (noisy) synchronized(latest) { latest[source] = value }
    }

    /** The latest value of each noisy source, for the report's end. */
    private val latest = LinkedHashMap<String, String>()

    /** Starts listening on every port (once each). */
    @Synchronized
    fun attachAll() {
        val m = managers()
        if (m.isEmpty()) { note("no payload ports yet (aircraft not connected?)"); return }
        for ((p, mgr) in m) if (attached.add(p)) attach(p, mgr)
        changed()
    }

    private fun attach(p: PayloadIndexType, mgr: IPayloadManager) {
        mgr.addPayloadBasicInfoListener(PayloadBasicInfoListener { info ->
            if (info == null) return@PayloadBasicInfoListener
            synchronized(names) {
                info.payloadProductName?.trim()?.takeIf { it.isNotEmpty() }?.let { names[p] = it }
                if (info.isConnected) connected += p else connected -= p
            }
            seen("$p basic info", info.toString())
        })
        mgr.addPayloadWidgetInfoListener(PayloadWidgetInfoListener { wi -> seen("$p control lists", describe(wi)) })
        mgr.addPayloadDataListener(PayloadDataListener { bytes ->
            dataSince++
            seen("$p data from payload", "${bytes?.size ?: 0} bytes: ${Core.hex(bytes)} | ${Core.ascii(bytes)}")
        })
        val c = comp(p) ?: return
        // Keys the payload may report on its own: logged whenever they change.
        val watch: List<Pair<String, DJIKeyInfo<*>>> = listOf(
            "connection" to DJIPayloadKey.KeyConnection,
            "product name" to DJIPayloadKey.KeyPayloadProductName,
            "product phase" to DJIPayloadKey.KeyPayloadProductPhase,
            "status text" to DJIPayloadKey.KeyDataFloatHintMsgFromPayload,
            "floating window" to DJIPayloadKey.KeyFloatingWindowWidget,
            "main controls" to DJIPayloadKey.KeyMainInterfaceWidget,
            "settings controls" to DJIPayloadKey.KeyConfigInterfaceWidget,
            "control description" to DJIPayloadKey.KeyWidgetConfigJson,
            "control file version" to DJIPayloadKey.KeyWidgetJsonFileVersion,
            "control file progress" to DJIPayloadKey.KeyFetchWidgetFileProgress,
            "control files" to DJIPayloadKey.KeyWidgetInfoSet,
            "speaker" to DJIPayloadKey.KeySpeakerWidget,
            "text input" to DJIPayloadKey.KeyTextInputParam,
            "light state" to DJIPayloadKey.KeyLightState,
            "light gimbal state" to DJIPayloadKey.KeyLightGimbalAdjustState,
            "alarm prompt" to DJIPayloadKey.KeyAlarmEnhancePrompt,
            "data key" to DJIPayloadKey.KeyDataFromPayload,
        )
        val km = KeyManager.getInstance()
        for ((name, info) in watch) {
            runCatching {
                @Suppress("UNCHECKED_CAST")
                km.listen(KeyTools.createKey(info as DJIKeyInfo<Any>, c), this, true) { _, v: Any? ->
                    if (v == null) return@listen
                    if (name == "status text" || name == "data key") dataSince++
                    seen("$p $name", fmt(v), noisy = name == "status text")
                }
            }.onFailure { note("$p $name: can't listen (${it.message})") }
        }
        note("$p: listening")
    }

    private fun describe(wi: PayloadWidgetInfo?): String {
        if (wi == null) return "null"
        fun list(l: List<dji.v5.manager.aircraft.payload.widget.PayloadWidget>?) = l.orEmpty().joinToString(", ") { w ->
            "${w.widgetType}#${w.widgetIndex} '${w.widgetName}'=${w.widgetValue}" +
                (w.subItemsList?.takeIf { it.isNotEmpty() }?.joinToString("/", " [", "]") { it.subItemsName ?: "" } ?: "")
        }
        val sp = wi.speakerWidget
        return "main ${wi.mainInterfaceWidgetList?.size ?: 0} {${list(wi.mainInterfaceWidgetList)}}, " +
            "settings ${wi.configInterfaceWidgetList?.size ?: 0} {${list(wi.configInterfaceWidgetList)}}, " +
            "speaker ${sp?.let { "tts=${it.isTTSEnabled} voice=${it.isVoiceEnabled}" } ?: "none"}"
    }

    fun fmt(v: Any?): String = when (v) {
        null -> "null"
        is ByteArray -> "${v.size} bytes: ${Core.hex(v)} | ${Core.ascii(v)}"
        is DJIValue -> runCatching { v.toJson().toString() }.getOrElse { v.toString() }
        is List<*> -> v.joinToString(", ", "[", "]") { fmt(it) }
        else -> v.toString()
    }

    // ---------------- blocking helpers (worker thread only) ----------------

    private class Outcome<R>(val value: R?, val error: String?)

    private fun <R> await(timeoutMs: Long, start: (CommonCallbacks.CompletionCallbackWithParam<R>) -> Unit): Outcome<R> {
        val latch = CountDownLatch(1)
        var out: Outcome<R> = Outcome(null, "no answer in ${timeoutMs / 1000.0} s")
        runCatching {
            start(object : CommonCallbacks.CompletionCallbackWithParam<R> {
                override fun onSuccess(r: R) { out = Outcome(r, null); latch.countDown() }
                override fun onFailure(e: IDJIError) { out = Outcome(null, errText(e)); latch.countDown() }
            })
        }.onFailure { return Outcome(null, "threw ${it.javaClass.simpleName}: ${it.message}") }
        latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        return out
    }

    private fun awaitDone(timeoutMs: Long, start: (CommonCallbacks.CompletionCallback) -> Unit): String? {
        val o = await<Unit>(timeoutMs) { cb ->
            start(object : CommonCallbacks.CompletionCallback {
                override fun onSuccess() { cb.onSuccess(Unit) }
                override fun onFailure(e: IDJIError) { cb.onFailure(e) }
            })
        }
        return o.error
    }

    private fun errText(e: IDJIError): String =
        listOfNotNull(e.errorCode(), e.innerCode()?.takeIf { it.isNotBlank() && it != "null" }, e.description()?.takeIf { it.isNotBlank() })
            .joinToString(" ").ifEmpty { e.toString() }

    /** Set by a job to run on the main thread once the job is over, when a new one can start. */
    @Volatile private var next: (() -> Unit)? = null

    /** Runs [job] on the worker thread, one at a time, showing [what] as busy. */
    private fun run(what: String, job: () -> Unit) {
        if (busy != null) { note("busy with: $busy (wait or press Stop)"); return }
        busy = what; cancel = false; changed()
        worker.execute {
            try { job() } catch (t: Throwable) { note("$what failed: ${t.javaClass.simpleName}: ${t.message}") }
            finally {
                val then = next
                next = null; busy = null; changed()
                then?.let { main.post(it) }
            }
        }
    }

    fun stop() { if (busy != null) { cancel = true; note("stopping: $busy") } }

    // ---------------- actions ----------------

    /** Reads every payload value the SDK offers for this port (read-only). */
    fun snapshot(p: PayloadIndexType) = run("snapshot $p") { doSnapshot(p) }

    private fun doSnapshot(p: PayloadIndexType) {
        val c = comp(p) ?: return note("$p: no component index")
        note("== snapshot $p ==")
        val keys: List<Pair<String, DJIKeyInfo<*>>> = listOf(
            "connection" to DJIPayloadKey.KeyConnection,
            "product name" to DJIPayloadKey.KeyPayloadProductName,
            "product info" to DJIPayloadKey.KeyPayloadProductInfo,
            "payload type" to DJIPayloadKey.KeyPayloadType,
            "camera type" to DJIPayloadKey.KeyPayloadCameraType,
            "product phase" to DJIPayloadKey.KeyPayloadProductPhase,
            "product ready" to DJIPayloadKey.KeyIsPayloadProductReady,
            "serial" to DJIPayloadKey.KeyPayloadSerialNumber,
            "firmware" to DJIPayloadKey.KeyPayloadFirmwareVersion,
            "PSDK library version" to DJIPayloadKey.KeyPayloadLibVersion,
            "port serial" to DJIPayloadKey.KeySerialNumber,
            "port firmware" to DJIPayloadKey.KeyFirmwareVersion,
            "accessory connected" to DJIPayloadKey.KeyIsAccessoryConnected,
            "feature open" to DJIPayloadKey.KeyIsFeatureOpen,
            "device id" to DJIPayloadKey.KeyDeviceID,
            "bandwidth limit" to DJIPayloadKey.KeyUploadBandwidthLimit,
            "bind state" to DJIPayloadKey.KeyBindState,
            "activation" to DJIPayloadKey.KeyActivateStateInfo,
            "app system info" to DJIPayloadKey.KeyAppSystemInfo,
            "status text" to DJIPayloadKey.KeyDataFloatHintMsgFromPayload,
            "floating window" to DJIPayloadKey.KeyFloatingWindowWidget,
            "main controls" to DJIPayloadKey.KeyMainInterfaceWidget,
            "settings controls" to DJIPayloadKey.KeyConfigInterfaceWidget,
            "control description" to DJIPayloadKey.KeyWidgetConfigJson,
            "control file version" to DJIPayloadKey.KeyWidgetJsonFileVersion,
            "control file progress" to DJIPayloadKey.KeyFetchWidgetFileProgress,
            "control files" to DJIPayloadKey.KeyWidgetInfoSet,
            "speaker" to DJIPayloadKey.KeySpeakerWidget,
            "text input" to DJIPayloadKey.KeyTextInputParam,
            "megaphone volume" to DJIPayloadKey.KeyMegaphoneVolume,
            "megaphone state" to DJIPayloadKey.KeyMegaphonePlayState,
            "light state" to DJIPayloadKey.KeyLightState,
            "light gimbal control" to DJIPayloadKey.KeyLightGimbalControlEnabled,
            "light gimbal state" to DJIPayloadKey.KeyLightGimbalAdjustState,
            "wide field mode" to DJIPayloadKey.KeyWideFieldModeEnabled,
            "alarm prompt" to DJIPayloadKey.KeyAlarmEnhancePrompt,
            "video channel" to DJIPayloadKey.KeyIsMaVideoChannelSupport,
        )
        readKeys(keys, c, 3000)
        note("== end snapshot ==")
    }

    private fun readKeys(keys: List<Pair<String, DJIKeyInfo<*>>>, c: ComponentIndexType, timeoutMs: Long) {
        val km = KeyManager.getInstance()
        for ((name, info) in keys) {
            if (cancel) break
            @Suppress("UNCHECKED_CAST")
            val key = runCatching { KeyTools.createKey(info as DJIKeyInfo<Any>, c) }.getOrNull()
            if (key == null) { note("  $name: can't make key"); continue }
            val cached = runCatching { km.getValue(key) }.getOrNull()
            // The SDK's getValue(key, default) and getValue(key, callback) clash for Any: pick the callback one.
            val read: (dji.sdk.keyvalue.key.DJIKey<Any>, CommonCallbacks.CompletionCallbackWithParam<Any>) -> Unit = km::getValue
            val o = await<Any>(timeoutMs) { cb -> read(key, cb) }
            note("  $name: " + when {
                o.value != null -> fmt(o.value)
                cached != null -> "${fmt(cached)} (cached; fresh read: ${o.error})"
                else -> "— (${o.error ?: "null"})"
            })
        }
    }

    /** Asks the payload to send its control lists (what ATAKPilot2 does). */
    fun pull(p: PayloadIndexType) = run("ask for controls $p") { doPull(p) }

    private fun doPull(p: PayloadIndexType) {
        val mgr = managers()[p] ?: return note("$p: no manager")
        val err = awaitDone(40_000) { cb -> mgr.pullWidgetInfoFromPayload(cb) }
        note("ask for controls $p: ${err ?: "ok"}")
    }

    /** Asks the SDK to download the payload's control file. */
    fun fetchFile(p: PayloadIndexType) = run("fetch control file $p") {
        val c = comp(p) ?: return@run
        val o = await<EmptyMsg>(60_000) { cb ->
            KeyManager.getInstance().performAction(KeyTools.createKey(DJIPayloadKey.KeyFetchWidgetFile, c), EmptyMsg(), cb)
        }
        note("fetch control file $p: ${o.error ?: "ok"}")
    }

    /** The last probe: type#index → value for each control that answered. */
    private val answered = LinkedHashMap<String, Pair<String, Int>>()

    private fun read(c: ComponentIndexType, type: String, index: Int, timeoutMs: Long = 1500): Core.Read {
        val wt = runCatching { WidgetType.valueOf(type) }.getOrNull() ?: return Core.Read(type, index, null, "bad type")
        @Suppress("UNCHECKED_CAST")
        val key = KeyTools.createKey(DJIPayloadKey.KeyGetWidgetValue as DJIActionKeyInfo<WidgetValue, WidgetValue>, c)
        val o = await<WidgetValue>(timeoutMs) { cb -> KeyManager.getInstance().performAction(key, WidgetValue(wt, index, 0), cb) }
        return Core.Read(type, index, o.value?.value ?: if (o.error == null) -1 else null, o.error)
    }

    /**
     * Reads the value of each control number 0..[maxIndex] of each type in [types]. Read-only:
     * the payload is asked for a value, never told to change one.
     */
    fun probe(p: PayloadIndexType, types: List<String>, maxIndex: Int) = run("probe $p") { doProbe(p, types, maxIndex) }

    private fun doProbe(p: PayloadIndexType, types: List<String>, maxIndex: Int) {
        val c = comp(p) ?: return
        note("== probe $p: ${types.joinToString("/")} 0..$maxIndex (read-only) ==")
        val reads = ArrayList<Core.Read>()
        loop@ for (t in types) {
            var silent = 0
            for (i in 0..maxIndex) {
                if (cancel) break@loop
                status("Probing $t #$i…")
                val r = read(c, t, i)
                reads += r
                if (r.value != null) note("  $t #$i answered: ${r.value}")
                // Eight unanswered reads in a row with none answered for this type: on to the next type.
                silent = if (r.value == null && r.error?.startsWith("no answer") == true) silent + 1 else 0
                if (silent >= 8 && reads.none { it.type == t && it.value != null }) {
                    note("  $t: 8 reads in a row with no answer, skipping the rest of this type"); break
                }
            }
        }
        synchronized(answered) {
            answered.clear()
            for (r in reads) if (r.value != null) answered[Core.key(r.type, r.index)] = r.type to r.index
        }
        note(Core.probeTable(reads).trimEnd())
        note("== end probe ==")
        status("Probe done")
    }

    /**
     * The whole read-only check in one go: snapshot, ask for controls, probe 0..15 of every type,
     * then [onDone] (the screen saves the report). Nothing is sent that changes the payload.
     */
    fun check(p: PayloadIndexType, onDone: () -> Unit) = run("read-only check $p") {
        note("==== READ-ONLY CHECK $p ====")
        doSnapshot(p)
        if (!cancel) doPull(p)
        if (!cancel) doProbe(p, Core.TYPES, 15)
        note("==== END READ-ONLY CHECK ====")
        next = onDone
    }

    // ---------------- finding controls by sending to them ----------------

    /** The aircraft model, for the report. */
    fun aircraft(): String =
        runCatching { KeyManager.getInstance().getValue(KeyTools.createKey(DJIProductKey.KeyProductType))?.name }.getOrNull() ?: "unknown"

    /** False, with a note, if the aircraft says its motors are on or it's flying: nothing is sent then. */
    private fun grounded(): Boolean {
        val km = KeyManager.getInstance()
        fun on(k: DJIKeyInfo<Boolean>) = runCatching { km.getValue(KeyTools.createKey(k)) }.getOrNull() == true
        val stop = on(DJIFlightControllerKey.KeyAreMotorsOn) || on(DJIFlightControllerKey.KeyIsFlying)
        if (stop) { note("NOT SENT: the motors are on. Land and stop them first."); status("Motors are on: nothing sent") }
        return !stop
    }

    private fun statusOf(p: PayloadIndexType): String? = synchronized(latest) { latest["$p status text"] }

    /** Sends one value; the answer and how long it took. */
    private fun trySend(mgr: IPayloadManager, type: String, index: Int, value: Int): Core.Try {
        val t0 = android.os.SystemClock.elapsedRealtime()
        val err = awaitDone(3000) { cb -> mgr.setWidgetValue(WidgetValue(WidgetType.valueOf(type), index, value), cb) }
        return Core.Try(type, index, err, android.os.SystemClock.elapsedRealtime() - t0)
    }

    /** Values the scan found controls at (from the status text), when not the scan's own value. */
    private val rests = java.util.concurrent.ConcurrentHashMap<Core.Control, Int>()
    private fun restOf(c: Core.Control): Int = rests[c] ?: Core.scanValue(c.type)

    /** What the last [exercise] of this control sends. */
    fun testValues(c: Core.Control): List<Int> = Core.testValues(c.type, restOf(c))

    /**
     * After the scan's command to [c]: if the wording of the status text changed from [before] and
     * doesn't change back by itself (as when a hook opens and closes), tries the control's other
     * values until it reads as before, and remembers that value.
     */
    private fun undo(p: PayloadIndexType, mgr: IPayloadManager, c: Core.Control, before: String?) {
        if (before == null || Core.undoValues(c.type).isEmpty()) return
        fun same() = statusOf(p)?.let(Core::shape) == Core.shape(before)
        if (same()) return
        for (i in 1..6) { Thread.sleep(500); if (same()) return }
        for (v in Core.undoValues(c.type)) {
            if (cancel || !grounded()) return
            val r = trySend(mgr, c.type, c.index, v)
            Thread.sleep(1200)
            if (r.error == null && same()) { rests[c] = v; note("    put back to $v, where it was"); return }
        }
        trySend(mgr, c.type, c.index, Core.scanValue(c.type))
        note("    couldn't put it back: left at ${Core.scanValue(c.type)}")
    }

    /** What each tested control did, in the tester's words; printed at the top of the report. */
    private val found = LinkedHashMap<Core.Control, String>()
    fun foundTable(): String = synchronized(found) {
        if (found.isEmpty()) "" else "CONTROLS FOUND\n" + found.entries.joinToString("\n") { "  ${it.key}: ${it.value}" }
    }

    /**
     * Finds the payload's controls without its control file. The SDK refuses to READ a control it
     * has no file for, but it passes a COMMAND on, and the payload accepts it only if it has a
     * control of that number and type (how the GL60 Plus was decoded). So every number 0..[maxIndex]
     * gets a mild value as each type. [onDone] gets the controls found, on the main thread.
     */
    fun findControls(p: PayloadIndexType, maxIndex: Int, onDone: (List<Core.Control>) -> Unit) = run("find controls $p") {
        val mgr = managers()[p] ?: return@run note("$p: no manager")
        if (!grounded()) return@run
        note("==== FIND CONTROLS ${portLabel(p)}, aircraft ${aircraft()} ====")
        note("sending ${Core.TEST_ORDER.joinToString(", ") { "$it=${Core.scanValue(it)}" }} to #0..#$maxIndex")
        val tries = ArrayList<Core.Try>()
        rests.clear()
        var silent = 0
        scan@ for (i in 0..maxIndex) {
            if (!grounded()) break
            for (t in Core.TEST_ORDER) {
                if (cancel) break@scan
                status("Finding controls: #$i of $maxIndex, ${tries.count { it.error == null }} found…")
                val before = statusOf(p)
                val r = trySend(mgr, t, i, Core.scanValue(t))
                tries += r
                Thread.sleep(if (r.error == null) 1200 else 150)
                if (r.error == null) {
                    note("  ${Core.key(t, i)} accepted ${Core.scanValue(t)} in ${r.ms} ms")
                    Core.textChanges(before, statusOf(p)).forEach { note("    status text: $it") }
                    undo(p, mgr, Core.Control(t, i), before)
                }
                silent = if (r.error?.startsWith("no answer") == true) silent + 1 else 0
                if (silent >= 12) { note("  12 commands in a row with no answer: stopping"); break@scan }
            }
        }
        note(Core.scanTable(tries).trimEnd())
        note("RESULT: ${Core.verdict(tries)}")
        note("==== END FIND CONTROLS ====")
        status(Core.verdict(tries))
        val controls = Core.controls(tries)
        synchronized(found) { found.clear(); controls.forEach { found[it] = "accepted, not tested" } }
        next = { onDone(controls) }
    }

    /**
     * Works one control (on, or a slider through its range), with the switch [with] on first if given;
     * then [onDone] asks what happened.
     */
    fun exercise(p: PayloadIndexType, c: Core.Control, with: Core.Control?, onDone: (List<String>) -> Unit) = run("test $c") {
        val mgr = managers()[p] ?: return@run note("$p: no manager")
        if (!grounded()) return@run
        status("Testing $c: watch the payload")
        note("== TEST $c" + (if (with != null) " with $with on" else "") + " ==")
        if (with != null) {
            // Sent every time: another control may have switched it off.
            val r = trySend(mgr, with.type, with.index, 1)
            note("  $with = 1: ${r.error ?: "accepted"} (${r.ms} ms)")
            Thread.sleep(1500)
        }
        val before = statusOf(p)
        dataSince = 0
        for (v in testValues(c)) {
            val r = trySend(mgr, c.type, c.index, v)
            note("  $c = $v: ${r.error ?: "accepted"} (${r.ms} ms)")
            Thread.sleep(2000)
        }
        val changes = Core.textChanges(before, statusOf(p))
        changes.forEach { note("  status text: $it") }
        note("  payload messages meanwhile: $dataSince")
        next = { onDone(changes) }
    }

    /** Records what [c] did and puts it back to rest if it has a rest value; then [onDone]. */
    fun settle(p: PayloadIndexType, c: Core.Control, what: String, onDone: () -> Unit) = run("settle $c") {
        note("OBSERVED $c: $what")
        synchronized(found) { found[c] = what }
        if (Core.sendsRest(c.type, what)) rest(p, c)
        next = onDone
    }

    private fun rest(p: PayloadIndexType, c: Core.Control) {
        val mgr = managers()[p] ?: return
        if (!grounded()) return
        if (c.type == "BUTTON") return
        val r = trySend(mgr, c.type, c.index, restOf(c))
        note("  $c back to ${restOf(c)}: ${r.error ?: "accepted"}")
    }

    /** Puts the controls that may still be on (a light or lock) back to rest; then [onDone]. */
    fun restAll(p: PayloadIndexType, left: List<Core.Control>, onDone: () -> Unit) = run("switch off") {
        left.forEach { rest(p, it) }
        status("Control test finished")
        next = onDone
    }

    /**
     * The other ways a payload's program can talk to an app: the onboard-device keys, and DJI's
     * data pipeline (MOP) on the channels DJI's sample programs use. Listens only.
     */
    fun sideChannels(p: PayloadIndexType) = run("side channels $p") {
        val c = comp(p) ?: return@run note("$p: no component index")
        note("== side channels $p ==")
        readKeys(listOf(
            "onboard connection" to DJIOnboardKey.KeyConnection,
            "onboard product name" to DJIOnboardKey.KeyOnboardProductName,
            "onboard product type" to DJIOnboardKey.KeyOnboardProductType,
            "onboard serial" to DJIOnboardKey.KeyPayloadSerialNumber,
            "onboard firmware" to DJIOnboardKey.KeyPayloadFirmwareVersion,
            "onboard status text" to DJIOnboardKey.KeyDataFloatHintMsgFromPayload,
            "onboard main controls" to DJIOnboardKey.KeyMainInterfaceWidget,
            "onboard settings controls" to DJIOnboardKey.KeyConfigInterfaceWidget,
            "onboard control files" to DJIOnboardKey.KeyWidgetInfoSet,
        ), c, 2000)
        pipes@ for (dev in listOf(PipelineDeviceType.PAYLOAD, PipelineDeviceType.ONBOARD))
            for (id in listOf(49152, 49153))
                for (tr in listOf(TransmissionControlType.STABLE, TransmissionControlType.UNRELIABLE)) {
                    if (cancel) break@pipes
                    status("Data pipeline $dev $id $tr…")
                    val out = pipe(c, dev, id, tr)
                    note("  pipeline $dev $id $tr: ${out ?: "no answer in 8 s"}")
                    if (out == null) { note("  the pipeline call is stuck: skipping the rest"); break@pipes }
                }
        note("== end side channels ==")
        status("Side channels done")
    }

    /** Connects one pipeline, reads once, disconnects. DJI's calls block, so they get their own thread; null if stuck. */
    private fun pipe(c: ComponentIndexType, dev: PipelineDeviceType, id: Int, tr: TransmissionControlType): String? {
        val done = CountDownLatch(1)
        var out: String? = null
        Thread({
            out = runCatching {
                val pm = PipelineManager.getInstance()
                val err: IDJIError? = pm.connectPipeline(c, id, dev, tr)
                if (err != null) "not open (${errText(err)})"
                else try {
                    val buf = ByteArray(19004)
                    val r = pm.pipelines[id]?.readData(buf)
                    val n = r?.length ?: 0
                    val head = buf.copyOf(n.coerceIn(0, 256))
                    if (n > 0) "OPEN, sent $n bytes: ${Core.hex(head)} | ${Core.ascii(head)}"
                    else "OPEN, nothing received (${r?.error?.let(::errText) ?: "empty"})"
                } finally { pm.disconnectPipeline(c, id, dev, tr) }
            }.getOrElse { "failed: ${it.javaClass.simpleName}: ${it.message}" }
            done.countDown()
        }, "pipeline-$id").apply { isDaemon = true }.start()
        return if (done.await(8, TimeUnit.SECONDS)) out else null
    }

    /** The latest status texts (with their live readings), for the report. */
    fun latestValues(): String = synchronized(latest) { latest.entries.joinToString("\n") { "${it.key} (latest): ${it.value}" } }

    private fun readAll(c: ComponentIndexType, also: Pair<String, Int>?): Map<String, Int?> {
        val targets = synchronized(answered) { answered.values.toMutableList() }
        if (also != null && targets.none { it == also }) targets += also
        return targets.associate { (t, i) -> Core.key(t, i) to read(c, t, i, 2000).value }
    }

    /**
     * Sends one control command, with the readable values before and after, and what the payload
     * reported meanwhile. Changes the payload: the screen confirms first.
     */
    fun send(p: PayloadIndexType, type: String, index: Int, value: Int) = run("send $type #$index = $value") {
        val c = comp(p) ?: return@run
        val mgr = managers()[p] ?: return@run note("$p: no manager")
        val wt = runCatching { WidgetType.valueOf(type) }.getOrNull() ?: return@run note("bad type $type")
        if (!grounded()) return@run
        note("== SEND $p $type #$index = $value ==")
        val before = readAll(c, type to index)
        note("  before: ${before.entries.joinToString(", ") { "${it.key}=${it.value ?: "-"}" }.ifEmpty { "(nothing readable)" }}")
        dataSince = 0
        val wv = WidgetValue(wt, index, value)
        var err = awaitDone(5000) { cb -> mgr.setWidgetValue(wv, cb) }
        note("  sent (payload manager): ${err ?: "ok"}")
        if (err != null) {
            err = awaitDone(5000) { cb ->
                KeyManager.getInstance().setValue(KeyTools.createKey(DJIPayloadKey.KeySetWidgetValue, c), wv, cb)
            }
            note("  sent (payload key): ${err ?: "ok"}")
        }
        Thread.sleep(1500)
        val after = readAll(c, type to index)
        val d = Core.diff(before, after)
        note("  after: ${after.entries.joinToString(", ") { "${it.key}=${it.value ?: "-"}" }.ifEmpty { "(nothing readable)" }}")
        note("  changed: ${if (d.isEmpty()) "nothing readable" else d.joinToString("; ")}")
        note("  payload messages meanwhile: $dataSince")
        note("  → record what you saw (buttons below)")
    }

    /** Sends raw bytes on the payload's data channel. Changes the payload: the screen confirms first. */
    fun sendRaw(p: PayloadIndexType, bytes: ByteArray) = run("send raw bytes") {
        val mgr = managers()[p] ?: return@run note("$p: no manager")
        if (!grounded()) return@run
        note("== SEND RAW $p: ${Core.hex(bytes)} ==")
        dataSince = 0
        val err = awaitDone(5000) { cb -> mgr.sendDataToPayload(bytes, cb) }
        note("  sent: ${err ?: "ok"}")
        Thread.sleep(1500)
        note("  payload messages meanwhile: $dataSince")
        note("  → record what you saw (buttons below)")
    }
}
