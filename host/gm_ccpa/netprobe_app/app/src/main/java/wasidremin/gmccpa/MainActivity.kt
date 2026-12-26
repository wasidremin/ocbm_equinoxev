package wasidremin.gmccpa

import wasidremin.gmccpa.ocbm.Ocbm
import wasidremin.gmccpa.ocbm.UsbAnnounce
import android.app.Activity
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Bundle
import wasidremin.gmccpa.logging.AndroidUser
import wasidremin.gmccpa.logging.CapturePrefs
import wasidremin.gmccpa.logging.LogCapture
import wasidremin.gmccpa.logging.LogExport
import wasidremin.gmccpa.logging.SessionSummary
import wasidremin.gmccpa.logging.SessionTrace

/**
 * GM CCPA — the instrument shell for the wireless CarPlay receiver.
 *
 * Started life as a non-privileged capability prober named NetProbe (`com.carlink.netprobe`), renamed
 * 2026-08-14; the logcat tag stays `NETPROBE` because `native/carplay-jni/src/lib.rs` writes it from
 * Rust and `tools/tri_capture.sh` greps for it. The feasibility probes it was built around have
 * served their purpose and were retired 2026-08-12 (then docs/11 task T6.2, "Trim MainActivity feasibility probes"; the row was dropped from the ledger in the 2026-08-31 rewrite). What remains is the launcher UI, the `--es run`
 * command dispatcher, and the permanent diagnostic verbs: `mdns_self`, `ocbm_state`.
 *
 * Export goes through the Storage Access Framework (ACTION_CREATE_DOCUMENT) -> built-in file manager
 * -> USB, because the app's external files dir is NOT reachable by adb (`run-as` is blocked on this
 * user build, and so is `adb pull` of the app's private dir) or by other apps on this unit.
 */

/** The picture rail's reset control. [MainActivity.dispatchIntent] runs Restart Session and returns. */
internal const val EXTRA_RESTART_SESSION = "gmccpa.restart_session"

class MainActivity : Activity() {

    /** The launcher screen. Owns the state readout (see [Ui.kt]). */
    private lateinit var ui: LauncherUi

    /**
     * Vehicle-state levers (drive-restricted UI, day/night). Created eagerly so the Car API is bound
     * before the first session rather than on the first gear change — `SENSOR_RATE_ONCHANGE` would
     * otherwise leave us with no gear opinion until the driver happens to move the lever.
     */
    private val vehicle by lazy { wasidremin.gmccpa.av.VehicleStateWatcher(this) }

    /**
     * CarPlay-identity receiver probe (Car bit set + the _carplay-ctrl connect-out).
     *
     * Backed by [SessionHolder], NOT by an instance field — see that object for why. The accessor
     * keeps every existing call site unchanged while the object itself now outlives this Activity.
     */
    /** Set once the phone has a live session, so [onResume] can restore the CarPlay screen. */
    @Volatile private var sessionUp = false
    private var lastLauncherGeometry: String? = null

    private fun noteLauncherGeometry() {
        if (!::ui.isInitialized || !ui.root.isLaidOut) return
        val root = ui.root
        val mode = DisplayPrefs.mode(this)
        val insets = root.rootWindowInsets
        val location = IntArray(2).also { root.getLocationOnScreen(it) }
        VideoFrame.noteLauncherWindow(this, mode, root.width, root.height,
            location[0], location[1], insets)
        val max = if (android.os.Build.VERSION.SDK_INT >= 30)
            windowManager.maximumWindowMetrics.bounds.let { "${it.width()}x${it.height()}" } else "n/a"
        val cutout = if (android.os.Build.VERSION.SDK_INT >= 28) insets?.displayCutout else null
        val stable = if (android.os.Build.VERSION.SDK_INT >= 30 && insets != null)
            insets.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.statusBars()).top else 0
        val nav = VideoFrame.visibleBottom(insets)
        val sig = "mode=${mode.name} root=${root.width}x${root.height}@${location[0]},${location[1]} max=$max " +
            "cutoutPolicy=${window.attributes.layoutInDisplayCutoutMode} cutout=${cutout?.boundingRects}/" +
            "${cutout?.safeInsetLeft},${cutout?.safeInsetTop},${cutout?.safeInsetRight},${cutout?.safeInsetBottom} " +
            "stableStatus=$stable visibleNav=$nav strip=${VideoFrame.topPx} bottom=${VideoFrame.bottomPx} " +
            "advertised=${VideoFrame.width}x${VideoFrame.height} video=${VideoFrame.viewWidth}x${VideoFrame.viewHeight} " +
            "rail=${VideoFrame.railPx} captureSource=${VideoFrame.captureSource}"
        if (sig != lastLauncherGeometry) {
            lastLauncherGeometry = sig
            ProbeLog.sub("display").i(sig)
        }
    }

    /**
     * Period of the `## STATUS` anchor while the receiver is up. Slower than SessionTrace's 30 s
     * default on purpose: the board has ~8 entries plus the phase, so a block is ~12 lines, and the
     * receiver waits for a phone for the whole drive — at 30 s that is ~1400 lines an hour on top of
     * the 641 the reference session produced in four minutes. One block a minute still bounds how
     * far a reader must scroll from any offset to learn what was up.
     */
    private val BOARD_TICK_MS = 60_000L

    /**
     * Owns the session phase and the recovery ladder. Everything that used to be inferred from which
     * objects were non-null is decided here instead; see [SessionSupervisor] for why that mattered.
     */
    private val supervisor: SessionSupervisor by lazy {
        SessionSupervisor(object : SessionSupervisor.Actions {
            // Cheap and non-blocking: `subscribed` is the app's own view of the link, and the
            // heartbeat's write-failure path clears it, so a dead adapter reads false here.
            override fun boxLinkAlive(): Boolean = ocbmProbe?.client?.subscribed == true
            // Both box verbs are DISPATCHED, never awaited. OcbmProbe serialises every box command
            // on one thread that `awaitClaimable` can hold for up to ten minutes; awaiting one from
            // the supervisor's scheduler would block the thread that owns every timer in the state
            // machine, so a slow box would silently freeze grace windows and the whole ladder. The
            // ladder only needs to know the request was issued — whether the box acted on it is
            // observable from the BT_PHASE events that follow.
            override fun setBoxRadios(on: Boolean): Boolean {
                val p = ocbmProbe ?: return false
                runAsync { runCatching { p.setRadios(on) }.onFailure { emit("CT_RADIO failed: ${it.message}") } }
                return true
            }
            override fun restartBoxWireless(): Boolean {
                val p = ocbmProbe ?: return false
                runAsync { runCatching { p.disconnectPhone() }.onFailure { emit("restart-wireless failed: ${it.message}") } }
                return true
            }
            override fun report(phase: RxPhase, detail: String) {
                // The phase word is the supervisor's; LinkState stays the colour/label vocabulary the
                // launcher screen already speaks, so the two are mapped rather than merged.
                ui.setState(linkStateFor(phase), detail)
            }
            override fun sessionKeyed(): Boolean =
                wasidremin.gmccpa.ocbm.AdapterSession.sessionUp
            override fun ensureLanes(): Boolean =
                ocbmProbe?.client?.ensureLanes() == true
            override fun lanesArmed(): Boolean =
                ocbmProbe?.client?.lanesAreArmed() == true
            override fun restartSession() { requestRestart() }
            // Its own thread, not runAsync: the command executor can sit in awaitClaimable for ten
            // minutes, and mgmtGetInfo must never run on the read thread that fills its reply queue.
            override fun checkBoxSession(why: String) {
                val c = ocbmProbe?.client
                if (c == null) { supervisor.onBoxSessionChecked(null, why); return }
                Thread({
                    val live = runCatching { c.boxProjectionLive() }.getOrNull()
                    supervisor.onBoxSessionChecked(live, why)
                }, "box-session-check").apply { isDaemon = true }.start()
            }
            override fun endUnannouncedSession(why: String) {
                val c = ocbmProbe?.client ?: return
                Thread({ c.projectionEndedUnannounced(why) }, "box-session-end").apply { isDaemon = true }.start()
            }
        })
    }

    /** [RxPhase] is the truth; [LinkState] is how the launcher screen renders it. */
    private fun linkStateFor(p: RxPhase): LinkState = when (p) {
        // Restart Session tells the supervisor onStopped() first (deliberate teardown), and its
        // to(IDLE) report lands on the UI thread AFTER the RESTARTING status the command set — so
        // without this the word flipped to STOPPED for the whole settle while the detail line counted
        // down a re-claim. The flag is the truth about whether a restart is in flight; the phase is
        // honestly idle underneath it.
        RxPhase.IDLE -> if (restartInProgress.get()) LinkState.RESTARTING else LinkState.STOPPED
        RxPhase.BOX_UNHEALTHY -> LinkState.FAILED
        RxPhase.BOX_LINKED -> LinkState.CLAIMING
        RxPhase.ARMED, RxPhase.GRACE, RxPhase.AWAY -> LinkState.WAITING
        RxPhase.BT_PAIRING -> LinkState.PAIRING
        RxPhase.BT_PAIRED, RxPhase.HANDOFF_SENT -> LinkState.PHONE_DETECTED
        RxPhase.SESSION_UP, RxPhase.BOX_LOST_SESSION_UP -> LinkState.LIVE
        RxPhase.STALLED -> LinkState.FAILED
    }

    /**
     * Status ticker and vehicle state. Idempotent: the ticker ignores a
     * second start, and [wasidremin.gmccpa.av.VehicleStateWatcher.start] returns when a Car is
     * already bound. Stopped by [stopEverything] (ticker) and [onDestroy] (watcher).
     */
    private fun startSessionServices() {
        SessionTrace.Board.startTicker(BOARD_TICK_MS)
        vehicle.start()
    }

    /**
     * Ask for USB permission the moment an attach is seen, before the command executor runs
     * anything else. The claim loop is what notices the grant; this only raises the dialog early
     * and starts the startup clock at the attach.
     */
    private fun primeUsbPermission(dev: UsbDevice?, beginClock: Boolean = true) {
        if (beginClock) wasidremin.gmccpa.ocbm.StartupClock.beginAttempt()
        wasidremin.gmccpa.ocbm.UsbBulkTransport.armPermissionWatch(applicationContext)
        val usb = getSystemService(USB_SERVICE) as UsbManager
        val d = dev ?: usb.deviceList.values.firstOrNull {
            it.vendorId == wasidremin.gmccpa.ocbm.UsbBulkTransport.VID_CARLINKIT &&
                it.productId == wasidremin.gmccpa.ocbm.UsbBulkTransport.PID_OCBM
        } ?: return
        wasidremin.gmccpa.ocbm.UsbBulkTransport.logAttachHandlerDiagnostics(applicationContext, d)
        if (!usb.hasPermission(d)) {
            wasidremin.gmccpa.ocbm.UsbBulkTransport.deferToSystemDispatch(applicationContext, d)
        }
    }

    /** OCBM link to the CCPA adapter; null until first use. Survives across Run-all invocations. */
    private var ocbmProbe: wasidremin.gmccpa.ocbm.OcbmProbe?
        get() = SessionHolder.ocbmProbe
        set(v) { SessionHolder.ocbmProbe = v }

    /**
     * Get the process-scoped probe, (RE)BINDING its observers to THIS Activity generation every time.
     *
     * The rebind is not optional. The probe outlives the Activity, so a probe built by a previous
     * generation still holds that generation's `supervisor` and `ui` in its observer lambdas; left
     * alone it would narrate the box's session into a dead UI while this one showed nothing.
     */
    private fun ocbm(): wasidremin.gmccpa.ocbm.OcbmProbe =
        (ocbmProbe ?: wasidremin.gmccpa.ocbm.OcbmProbe(applicationContext)).also {
            // The box narrates the phone's side of the session over CH_CTRL. All six observers live
            // on the probe, not the client, because the client is rebuilt on every re-claim — and
            // because the BT phases arrive DURING runAll(), before any caller could re-wire them.
            it.onSessionEvent = { sev -> onBoxSessionEvent(sev) }
            it.onPairingCode = { code -> onBoxPairingCode(code) }
            it.onBtPhase = { p -> onBoxBtPhase(p) }
            // The box's own readiness, pushed on change. This is the half of "both sides green" that
            // did not exist before: MGMT_INFO is a snapshot you have to ask for, and nothing asked
            // after bring-up.
            it.onBoxHealth = { f -> supervisor.onBoxHealth(f) }
            it.onSubscribeEdge = { supervisor.noteSubscribeEdge() }
            it.onPhoneIdent = { j -> onBoxPhoneIdent(j) }
            it.onProjMode = { m -> onBoxProjMode(m) }
            it.onPhoneOutOfRange = { away -> supervisor.notePhoneRange(away) }
            it.onPaging = { supervisor.notePaging() }
            it.onDrivingReconnect = { supervisor.noteDrivingReconnect() }
            it.onReconnectExited = { supervisor.noteReconnectExited() }
            it.onBoxSessionEstablished = { supervisor.noteBoxSessionEstablished() }
            it.onDisplayReset = { ui.noteDisplayReset() }
            it.onSubscribeFault = { msg -> setStatus(LinkState.FAILED, msg) }
            ocbmProbe = it
        }

    /**
     * `CT_SESSION_EVENT` from the adapter — the only source of truth for where the *phone* is on the
     * box's own USB bus. (Corrected 2026-08-26: this used to say the app "cannot see the
     * Bluetooth/iAP2 side at all" — false. CT_BT_PHASE, CT_PHONE_IDENT and CT_PROJ_MODE now mirror
     * that side too; see [onBoxBtPhase], [onBoxPhoneIdent], [onBoxProjMode] below.)
     */
    private fun onBoxSessionEvent(sev: Byte) {
        SessionSummary.current()?.onSessionEvent(sev)
        when (sev) {
            // These two refer to the BOX's OWN USB bus, not to Bluetooth — the label
            // "iPhone connected over Bluetooth" was simply wrong, and worse, it overwrote the state
            // word the BT_PHASE ladder had just set. Detail line only; BT progress is the
            // supervisor's to report.
            Ocbm.SEV_PHONE_PRESENT -> ui.setDetail("adapter reports a device on its USB bus")
            Ocbm.SEV_PHONE_ABSENT -> {
                ui.setPairingCode("")
                ui.setDetail("adapter reports its USB bus is idle")
            }
            Ocbm.SEV_HOST_PRESENT -> supervisor.onBoxSubscribed()
            // The box clears its own subscribed flag here and ignores further heartbeats until a
            // fresh SUBSCRIBE, so this is a real dead-end, not a blip (OcbmClient.kt:20).
            // A real dead-end, so it is a real session end. Snapshot the box's bonded list on the
            // way out FIRST: the start-vs-end diff is the bond-asymmetry signature behind the
            // "iOS lists the box but won't connect until you forget it" fault, and it is worthless
            // with only one end of the comparison. Best-effort and short — the link is already sick.
            Ocbm.SEV_HOST_GONE -> {
                // MUST be off this thread. A box-originated CT_SESSION_EVENT is dispatched inline on
                // the single `ocbm-read` thread (UsbBulkTransport.kt:161 -> OcbmClient.dispatch), and
                // mgmtGetInfo() blocks polling a queue that only that same thread ever fills — so
                // calling it here would starve itself, time out every time, and take the reader
                // offline for the timeout while it did. The end snapshot would then be silently
                // absent from exactly the sessions it exists to explain.
                SessionSummary.current()?.let { sess ->
                    runAsync {
                        runCatching { ocbmProbe?.client?.mgmtGetInfo(1500) }.getOrNull()
                            ?.let { sess.onMgmtInfoEnd(it) }
                        SessionSummary.end(sess, "host_gone")
                    }
                }
                // NOT a CarPlay session end. If A/V is streaming the supervisor deliberately holds
                // the session: the media path is Wi-Fi and does not depend on the box once it is up.
                supervisor.onBoxLost()
            }
            else -> Unit
        }
    }

    /** `CT_PAIRING_CODE` — the code the driver has to match against the prompt on the iPhone. */
    private fun onBoxPairingCode(code: String) {
        ui.setPairingCode(code)
        if (code.isNotEmpty()) setStatus(LinkState.PAIRING, "match this code on the iPhone")
    }

    /**
     * `CT_BT_PHASE` — Bluetooth/iAP2 handshake progress. Advisory/monotonic-ish (docs/lib.rs): an
     * unknown value still means "progress", so this only logs and updates the detail line — it must
     * never gate the [LinkState] machine on a particular phase arriving or arriving in order.
     */
    private fun onBoxBtPhase(phase: Byte) {
        SessionSummary.current()?.onBtPhase(phase)
        ui.setDetail(
            if (phase == Ocbm.BTP_BOND_LOST) "Bluetooth: an iPhone forgot this adapter. Forget it on the iPhone (Settings > Bluetooth) and pair again"
            else "Bluetooth: ${Ocbm.btpName(phase)}",
        )
        // BTP_WIFI_HANDOFF in particular is the only trustworthy "a CarPlay connect is coming" signal
        // we get; before the supervisor existed this method logged it and nothing acted on it. The
        // replay flag rides on the client rather than on the callback (see OcbmClient.lastBtPhaseReplay)
        // and says whether the box is reporting progress or just re-reading its latched mirror to a
        // fresh subscriber — the supervisor must not start a deadline on the latter.
        val replay = ocbmProbe?.client?.lastBtPhaseReplay ?: false
        if (phase == Ocbm.BTP_WIFI_HANDOFF && !replay) {
            wasidremin.gmccpa.ocbm.StartupClock.note("wifi-handoff", box = true)
        }
        supervisor.onBtPhase(phase, replay)
    }

    /** `CT_PHONE_IDENT` — who the connected phone is, once the box has an identity for it. */
    private fun onBoxPhoneIdent(json: String) {
        SessionSummary.current()?.onPhoneIdent(json)
        if (json.isNotEmpty()) emit("phone identity: $json")
        val name = jsonStringField(json, "name")
        if (name.isNotEmpty()) ui.setPhoneName(name)
        PhoneBook.remember(applicationContext, json)
        connectedPhoneMac = jsonStringField(json, "deviceID").ifEmpty { null }
        connectedPhoneMac?.let { runCatching { PhoneProfiles.atIdentity(applicationContext, it) } }
        // Off this thread: CT_* dispatch runs on ocbm-read, and MGMT_GET_INFO waits on that thread.
        runAsync { refreshPhones() }
    }

    /** `deviceID` of the phone in the live session, from `CT_PHONE_IDENT`; null when cleared. */
    @Volatile private var connectedPhoneMac: String? = null

    /** Settings ▸ Phones: the adapter's bonds, named from [PhoneBook]. Blocking; never on ocbm-read. */
    /**
     * The USB bridge row. Its own thread, not [runAsync]: the command executor can sit in the claim
     * wait for minutes, and asking the bridge may bind it.
     */
    private fun refreshBridge() {
        Thread({
            val b = wasidremin.gmccpa.ocbm.UsbBridge
            val text = if (b.installedPackage(this) == null) {
                val blocked = b.sideloadBlocked(this)
                val how = "Parked: copy gmccpa-usb-bridge.apk to a USB drive, tap Open Files, open the drive and tap the file."
                emit("usb bridge: ${b.describe(this)}")
                when {
                    blocked != null ->
                        "Not installed. This car blocks installing apps from files for your profile ($blocked), so Files cannot install it."
                    b.unknownSourcesStubbed(this) ->
                        "Not installed. This car's Settings has no switch to let Files install apps, so the install will probably " +
                            "stop at \"not allowed\". You can still try. $how"
                    else -> "Not installed. With it, the adapter needs no Allow tap. $how"
                }
            } else {
                val status = b.status(this)
                val version = b.versionName(this)
                when {
                    status == null -> "Installed ($version) but not answering: ${b.lastFailure}."
                    b.lastClaim == "bridge" -> "Installed ($version). The adapter connected through it, with no Allow tap."
                    b.lastClaim == "app" -> "Installed ($version). The adapter connected without it: the bridge had no permission " +
                        "for it, so GM CCPA asked for its own."
                    else -> "Installed ($version). The adapter has not connected since."
                }.also { emit("usb bridge: $status") }
            }
            ui.setBridge(text)
        }, "bridge-status").start()
    }

    private fun refreshPhones() {
        val probe = ocbmProbe
        if (probe == null || probe.client?.helloAcked != true) {
            if (uiAlive()) ui.setPhones(null, "Adapter not connected. Paired iPhones show here once it is.")
            return
        }
        val bonds = probe.bondsOrNull()
        if (!uiAlive()) return
        if (bonds == null) ui.setPhones(null, "The adapter did not answer. Open Settings again to retry.")
        else ui.setPhones(
            // The driver's list (T35): with a schedule the adapter holds the order of the last connect.
            PhoneBook.list(applicationContext, PhoneSchedule.baseOrder(applicationContext, bonds.devices), connectedPhoneMac),
            canChoose = bonds.canChoose,
            canSchedule = bonds.canSchedule,
        )
    }

    /**
     * Move CarPlay to [p] (`MGMT_CONNECT_DEVICE`, docs/ops/08_FUTURE_TASKS.md T12). The box ends any
     * live session with a wireless restart, so the supervisor is told first, as for Restart Wi-Fi.
     */
    private fun connectOnePhone(p: PhoneBook.Phone) {
        if (supervisor.blocksWirelessRestart()) {
            ui.setDetail("Bluetooth was just restarted — try connecting ${p.label} again in a minute")
            return
        }
        ui.setDetail("connecting ${p.label}…")
        supervisor.onManualWirelessRestart()
        val ok = ocbmProbe?.connectPhone(p.mac) == true
        emit("connect one: ${p.mac} ${if (ok) "requested" else "NOT requested"}")
        // The live phone drops with the restart; CT_PHONE_IDENT names whichever phone comes back.
        if (ok) connectedPhoneMac = null
        ui.setDetail(
            if (ok) "${p.label}: the adapter is restarting Bluetooth and calling it first"
            else "could not connect ${p.label} — see the log"
        )
        refreshPhones()
    }

    /**
     * Settings ▸ Phones' arrows: the driver's list, kept here (T35), and the order for now, which the box
     * keeps and tries the phones in from now on. With no schedule the two are the same.
     */
    private fun setPhoneOrder(order: List<String>) {
        PhoneSchedule.setBaseOrder(applicationContext, order)
        val ok = ocbmProbe?.setPhoneOrder(PhoneSchedule.forNow(applicationContext, order)) == true
        emit("phone order: ${order.size} phone(s) ${if (ok) "set" else "NOT set"}")
        if (!ok) ui.setDetail("the adapter did not take the new order — try again in a moment")
        refreshPhones()
    }

    /**
     * Settings ▸ Phones ▸ Schedule (T35): [p]'s window, or none. Saved here, and the order for now sent
     * at once; every connect sends it again before Bluetooth starts.
     */
    private fun setPhoneSchedule(p: PhoneBook.Phone, w: PhoneSchedule.Window?) {
        val bonded = ocbmProbe?.bondedDevicesOrNull()
        if (bonded == null) {
            ui.setDetail("Adapter not connected — the schedule was not saved")
            return
        }
        PhoneSchedule.setWindow(applicationContext, p.mac, w, bonded)
        val order = PhoneSchedule.forNow(applicationContext, bonded)
        val ok = order == bonded || ocbmProbe?.setPhoneOrder(order) == true
        emit("phone schedule: list phone ${PhoneSchedule.baseOrder(applicationContext, bonded).indexOf(p.mac) + 1} ${if (w == null) "cleared" else "set"}; order now ${if (ok) "set" else "NOT set"}")
        refreshPhones()
    }

    /**
     * One phone's Bluetooth bond (`MGMT_FORGET_DEVICE`). The box then restarts its wireless, which
     * drops any live session, so the supervisor is told first, as for Restart Wi-Fi.
     *
     * This app's CarPlay peer store is left alone. It is keyed by the phone's pairing id, which
     * this side cannot match to a Bluetooth address, and the other phones' records are in it. A
     * stale record is harmless: once the iPhone forgets the car, its next pair-setup saves a fresh
     * one. "Forget all iPhones" still clears both stores together.
     */
    private fun forgetOnePhone(p: PhoneBook.Phone) {
        if (supervisor.blocksWirelessRestart()) {
            ui.setDetail("Bluetooth was just restarted — try forgetting ${p.label} again in a minute")
            return
        }
        ui.setDetail("forgetting ${p.label} on the adapter…")
        supervisor.onManualWirelessRestart()
        val ok = ocbmProbe?.forgetPhone(p.mac) == true
        emit("forget one: ${p.mac} ${if (ok) "cleared" else "NOT cleared"}")
        if (ok) {
            PhoneBook.forget(applicationContext, p.mac)
            PhoneSchedule.forget(applicationContext, p.mac)
            PhoneProfiles.forget(applicationContext, p.mac)
            if (p.connected) connectedPhoneMac = null
        }
        ui.setDetail(
            if (ok) "${p.label} forgotten — also forget this car on that iPhone (Settings ▸ General ▸ CarPlay)"
            else "could not forget ${p.label} — see the log"
        )
        refreshPhones()
    }

    /** One string field from the box's phone-identity JSON. Honours `\"`, same as [OcbmClient]. */
    private fun jsonStringField(json: String, key: String): String {
        val marker = "\"$key\":\""
        val i = json.indexOf(marker)
        if (i < 0) return ""
        val sb = StringBuilder()
        var j = i + marker.length
        while (j < json.length) {
            val c = json[j]
            if (c == '\\' && j + 1 < json.length) { sb.append(json[j + 1]); j += 2; continue }
            if (c == '"') break
            sb.append(c)
            j++
        }
        return sb.toString()
    }

    /** One numeric field from the box's JSON (`uptime_s` is a number, not a string). */
    private fun jsonNumberField(json: String, key: String): String {
        val m = Regex("\"$key\"\\s*:\\s*(-?\\d+)").find(json) ?: return ""
        return m.groupValues[1]
    }

    /**
     * `CT_PROJ_MODE` — which projection transport currently owns the box. Advisory: an unknown
     * value means "some transport owns the box" — never gate on ordering.
     */
    private fun onBoxProjMode(mode: Byte) {
        SessionSummary.current()?.onProjMode(mode)
        supervisor.noteProjection(mode)
        ui.setDetail("projection: ${Ocbm.pmName(mode)}")
    }

    /**
     * `CH_MGMT` verbs. Only `MGMT_GET_INFO` is device-verified (docs/06 — identity snapshot returned
     * `CarLink-626a`); the rest are implemented in `OcbmClient.mgmtAction` and offered here, but a
     * first run on hardware is an experiment, which is why the destructive two confirm first.
     */
    @Volatile private var announceBusy = false

    private fun announceMissing(status: Int): Boolean =
        status == (Ocbm.FILE_ERR_OPEN.toInt() and 0xFF) || status == (Ocbm.FILE_ERR_NOFILE.toInt() and 0xFF)

    /** Pull `/script/ocbm.conf` and show Off / Image / No medium. A missing file is Image. */
    private fun refreshUsbAnnounce() {
        if (announceBusy) return
        val c = ocbmProbe?.client
        if (c == null || !c.helloAcked) {
            if (uiAlive()) {
                ui.setUsbAnnounce(false, ui.usbAnnounceIndex(), "Adapter not connected")
                ui.setUsbAnnounceRetries(false, ui.usbAnnounceRetriesIndex(), "Adapter not connected")
            }
            return
        }
        val read = c.fileRead(UsbAnnounce.PATH)
        val missing = read.bytes == null && announceMissing(read.status)
        if (read.bytes == null && !missing) {
            ProbeLog.sub("usb").w("usb-announce: read failed")
            if (uiAlive()) {
                ui.setUsbAnnounce(true, ui.usbAnnounceIndex(), "Could not read adapter settings")
                ui.setUsbAnnounceRetries(true, ui.usbAnnounceRetriesIndex(), "Could not read adapter settings")
            }
            return
        }
        val text = if (missing) null else read.bytes?.toString(Charsets.UTF_8)
        val mode = UsbAnnounce.parse(text)
        val source = if (text == null) "default" else "file"
        val retries = UsbAnnounce.parseRetries(text)
        ProbeLog.sub("usb").i("usb-announce: read mode=${mode.name.lowercase()} retries=$retries source=$source")
        if (uiAlive()) {
            ui.setUsbAnnounce(true, UsbAnnounce.index(mode), "")
            ui.setUsbAnnounceRetries(true, retries, "")
        }
    }

    /**
     * Rewrite the two announce keys, pull the file back, and only then offer the reboot.
     * Cancel keeps the file and says it applies at the next adapter start.
     *
     * [scriptedReboot] is the headless `--ez reboot` extra. Null is the on-screen confirm.
     */
    private fun applyUsbAnnounce(index: Int, scriptedReboot: Boolean? = null) {
        val c = ocbmProbe?.client
        val previous = ui.usbAnnounceIndex()
        if (c == null || !c.helloAcked) {
            if (uiAlive()) ui.setUsbAnnounce(false, previous, "Adapter not connected")
            return
        }
        if (announceBusy) return
        announceBusy = true
        try {
            val mode = UsbAnnounce.modeAt(index)
            val read = c.fileRead(UsbAnnounce.PATH)
            val missing = read.bytes == null && announceMissing(read.status)
            if (read.bytes == null && !missing) {
                ProbeLog.sub("usb").i("usb-announce: wrote ${mode.name.lowercase()} verified=false")
                if (uiAlive()) ui.setUsbAnnounce(true, previous, "Could not read adapter settings")
                return
            }
            val existing = if (missing) null else read.bytes?.toString(Charsets.UTF_8)
            val body = UsbAnnounce.rewrite(existing, mode).toByteArray(Charsets.UTF_8)
            val pushed = c.filePush(UsbAnnounce.PATH, body, 420)
            val back = if (pushed) c.fileRead(UsbAnnounce.PATH).bytes else null
            val verified = back != null && back.contentEquals(body)
            ProbeLog.sub("usb").i("usb-announce: wrote ${mode.name.lowercase()} verified=$verified")
            if (!verified) {
                if (uiAlive()) ui.setUsbAnnounce(true, previous, "Could not update adapter settings")
                return
            }
            if (uiAlive()) ui.setUsbAnnounce(true, index, "")
            when (scriptedReboot) {
                true -> {
                    ProbeLog.sub("usb").i("usb-announce: reboot requested")
                    runAsync { boxAction(BoxAction.REBOOT) }
                }
                false -> {
                    if (uiAlive()) ui.setUsbAnnounce(true, index, "Applies at next adapter start")
                }
                null -> {
                    if (!uiAlive()) return
                    ui.confirmAnnounceReboot(
                        onConfirm = {
                            ProbeLog.sub("usb").i("usb-announce: reboot requested")
                            runAsync { boxAction(BoxAction.REBOOT) }
                        },
                        onCancel = {
                            if (uiAlive()) ui.setUsbAnnounce(true, index, "Applies at next adapter start")
                        },
                    )
                }
            }
        } finally {
            announceBusy = false
        }
    }

    private fun applyUsbAnnounceRetries(index: Int) {
        val c = ocbmProbe?.client
        val previous = ui.usbAnnounceRetriesIndex()
        if (c == null || !c.helloAcked) {
            if (uiAlive()) ui.setUsbAnnounceRetries(false, previous, "Adapter not connected")
            return
        }
        if (announceBusy) return
        announceBusy = true
        try {
            val read = c.fileRead(UsbAnnounce.PATH)
            val missing = read.bytes == null && announceMissing(read.status)
            if (read.bytes == null && !missing) {
                ProbeLog.sub("usb").i("usb-announce: wrote retries=$index verified=false")
                if (uiAlive()) ui.setUsbAnnounceRetries(true, previous, "Could not read adapter settings")
                return
            }
            val existing = if (missing) null else read.bytes?.toString(Charsets.UTF_8)
            val body = UsbAnnounce.rewriteRetries(existing, index).toByteArray(Charsets.UTF_8)
            val pushed = c.filePush(UsbAnnounce.PATH, body, 420)
            val back = if (pushed) c.fileRead(UsbAnnounce.PATH).bytes else null
            val verified = back != null && back.contentEquals(body)
            ProbeLog.sub("usb").i("usb-announce: wrote retries=$index verified=$verified")
            if (!verified) {
                if (uiAlive()) ui.setUsbAnnounceRetries(true, previous, "Could not update adapter settings")
                return
            }
            if (uiAlive()) ui.setUsbAnnounceRetries(true, index, "Applies at next adapter start")
        } finally {
            announceBusy = false
        }
    }

    private fun boxAction(a: BoxAction) {
        val c = ocbmProbe?.client
        if (c == null) {
            setStatus(LinkState.FAILED, "no adapter link — press Start first")
            return
        }
        when (a) {
            BoxAction.INFO -> {
                val json = c.mgmtGetInfo()
                emit(json ?: "MGMT_GET_INFO: no reply")
                if (json == null) {
                    ui.setAdapterInfo("adapter did not answer")
                    ui.setDetail("adapter did not answer MGMT_GET_INFO")
                } else {
                    val line = listOf(
                        jsonStringField(json, "name"),
                        jsonStringField(json, "serial"),
                        jsonNumberField(json, "uptime_s").takeIf { it.isNotEmpty() }?.let { "up ${it}s" } ?: "",
                    ).filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { "adapter info written to logcat" }
                    ui.setAdapterInfo(line)
                    ui.setDetail(line)
                }
            }
            // This is the ONLY lever that re-applies the access point's credentials without a full
            // host_present cycle: ocbmd just writes /tmp/wireless_restart and ACKs immediately, then
            // session_supervisor.sh picks the flag up on its next tick (~1 s), does wireless_down,
            // waits 4 s, and calls wireless_up — and wireless_up is what runs apply_host_wifi_creds.
            // The BT controller then re-attaches over HCI ~8 s later, so BH_HCI_PRESENT comes back
            // ~12 s after the press. The ACK below means "request accepted", NOT "wireless is back";
            // the radios are genuinely down for several seconds and any live session dies with them.
            BoxAction.RESTART_WIFI -> {
                if (supervisor.blocksWirelessRestart()) {
                    emit("MGMT_RESTART_WIRELESS held — within 45s of CT_RADIO")
                    ui.setDetail("wireless restart held — Bluetooth paging was just restarted")
                    return
                }
                ui.setDetail("asking the adapter to bounce its wireless stack…")
                // BEFORE the verb goes out, as rung 1 does: the health regression this causes is ours,
                // and the ladder used to climb on it — an app restart on top of the box's restart.
                supervisor.onManualWirelessRestart()
                val st = c.mgmtAction(Ocbm.MGMT_RESTART_WIRELESS)
                if (st == 0) ui.setDetail("wireless restarting — radios down ~5 s, Bluetooth back in ~12 s; the access point re-applied on the way up")
                else reportMgmt("restart wireless", st)
            }
            BoxAction.REBOOT -> {
                ui.setDetail("rebooting the adapter — the session will drop")
                reportMgmt("reboot", c.mgmtAction(Ocbm.MGMT_REBOOT))
            }
            // BOTH halves, together. The box's BR/EDR bond and this app's Ed25519 CarPlay peer store
            // are separate records of the same relationship, and clearing one alone leaves the other
            // asserting a pairing the phone no longer has. That split brain surfaces as pair-verify
            // failing — which reads as broken crypto and sends you debugging code that is fine.
            BoxAction.FORGET_PHONE -> {
                ui.setPairingCode("")
                ui.setDetail("clearing the pairing on both sides — also forget the car on the iPhone")
                val boxOk = ocbmProbe?.forgetPhone(null) == true
                emit(if (boxOk) "forget: adapter bond cleared" else "forget: adapter bond NOT cleared")
                // The app's own pairing store belonged to its receiver for the phone over the vehicle
                // hotspot (removed 2026-11-26, T33); on the adapter the pairing is the adapter's, and
                // the box bond above is the whole of it. A store left by an older build goes too.
                supervisor.onStopped()
                sessionUp = false
                val peers = java.io.File(filesDir, "carplay_peers.bin")
                val appOk = !peers.exists() || peers.delete()
                ui.setDetail(
                    if (boxOk && appOk) "pairing cleared on both sides — now forget this car on the iPhone"
                    else "pairing only PARTLY cleared — see the log; do not re-pair until it is clean"
                )
            }
        }
    }

    /** Driver-triggered recovery: the same bring-up as Start, which refuses over a live session. */
    private fun userRecover() {
        emit("")
        emit("==================== DRIVER-REQUESTED RECOVERY ====================")
        autoStart(manual = true)
    }

    /** MGMT_ACK status: 0 ok, non-zero error, null no reply at all. */
    private fun reportMgmt(what: String, status: Int?) = when (status) {
        0 -> ui.setDetail("$what: adapter acknowledged")
        null -> ui.setDetail("$what: no reply from the adapter")
        else -> ui.setDetail("$what: adapter returned error $status")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AndroidUser.noteProcess(applicationContext)
        wasidremin.gmccpa.upload.DataMeter.attach(applicationContext)
        wasidremin.gmccpa.sound.SpeedLoudness.load(applicationContext)
        wasidremin.gmccpa.sound.Equalizer.load(applicationContext)
        wasidremin.gmccpa.sound.SpeedLoudness.SpeedFeed.start(applicationContext)
        wasidremin.gmccpa.upload.LogsOnWifi.attach(applicationContext)
        // Early, so its front-screen tracker sees this Activity resume (cluster turn-by-turn).
        wasidremin.gmccpa.nav.ClusterNav.load(applicationContext)
        wasidremin.gmccpa.ev.CarPlayEv.load(applicationContext)
        wasidremin.gmccpa.gps.CarGps.load(applicationContext)
        wasidremin.gmccpa.video.RouteA.load(applicationContext)
        wasidremin.gmccpa.telemetry.AfterDrive.load(applicationContext)
        wasidremin.gmccpa.ocbm.RetiredWifiLink.forgetSettings(applicationContext)
        wasidremin.gmccpa.ocbm.AdapterWifi.forgetRetired(applicationContext)
        wasidremin.gmccpa.nav.ClusterContent.load(applicationContext)
        // One line: can the wheel's voice button be made to start Siri on this car (voice/SiriAssistant.kt).
        runCatching { wasidremin.gmccpa.voice.AssistantRole.probe(applicationContext) }
        // A launcher screen, not an instrument panel. The instrument is logcat (`-s NETPROBE`), which
        // is the only channel that survives the CarPlay screen taking over the display anyway — this
        // Activity is backgrounded for the entire session it is meant to report on. What is left is
        // the connection state, a manual override, and the credentials the 0x5703 handoff needs.
        //
        // The credentials sit behind a dialog rather than on the screen: they are set once per
        // vehicle and then never touched, whereas the state is the thing being read at a glance while
        // the truck moves. The passphrase cannot be read programmatically on this head unit
        // (SecurityException on getSoftApConfiguration, EACCES on hostapd.conf), so LauncherUi
        // prefills the known value and keeps it editable. --es ssid/--es pass still override.
        ui = LauncherUi(this).apply {
            sessionIsLive = {
                wasidremin.gmccpa.ocbm.AdapterSession.sessionUp
            }
            onStart = { runAsync { autoStart(manual = true) } }
            // abortClaimWait first, on THIS thread: a Start with no adapter sits in awaitClaimable
            // for up to ten minutes ON the command executor, so the stop queued behind it could not
            // run until the wait ended — Stop was dead for exactly as long as it was needed. The
            // flag is the only thing that ends the wait early (OcbmProbe.claimAbort).
            onStop = {
                // Raised BEFORE queueing: a Start already queued ahead could otherwise begin on the
                // executor between the two statements and miss it. Withdrawn if the queue is closed,
                // or a process-wide flag would refuse every Start of the next Activity generation.
                SessionHolder.stopRequested = true
                ocbmProbe?.abortClaimWait()
                if (!runAsync { stopEverything() }) SessionHolder.stopRequested = false
            }
            onRecover = { runAsync { userRecover() } }
            onRestart = { requestRestart() }
            onRestartApp = { restartApp() }
            // Credentials confirmed in the dialog reach the probe immediately, so a Start that
            // follows cannot use the previous values.
            // The settings screen confirms the destructive verbs before it calls this.
            onBoxAction = { a -> runAsync { boxAction(a) } }
            onPhonesWanted = { runAsync { refreshPhones() } }
            onForgetOnePhone = { p -> runAsync { forgetOnePhone(p) } }
            onConnectPhone = { p -> runAsync { connectOnePhone(p) } }
            onPhoneOrder = { order -> runAsync { setPhoneOrder(order) } }
            onPhoneSchedule = { p, w -> runAsync { setPhoneSchedule(p, w) } }
            onUsbAnnounce = { index -> runAsync { applyUsbAnnounce(index) } }
            onUsbAnnounceRetries = { index -> runAsync { applyUsbAnnounceRetries(index) } }
            onAdvancedOpened = {
                runAsync { refreshUsbAnnounce() }
                refreshBridge()
            }
            onOpenFiles = {
                if (wasidremin.gmccpa.FilesApp.open(this@MainActivity) == null) {
                    ui.setBridge("This head unit has no Files app GM CCPA can open.")
                }
            }
            onReturnToCarPlay = {
                DisplayPrefs.holdLauncher = false
                ui.setReturnToCarPlay(false)
                if (sessionUp) launchCarPlayUi()
            }
            onScreenChanged = {
                DisplayPrefs.applyWindow(this@MainActivity)
                ui.root.post { noteLauncherGeometry() }
                wasidremin.gmccpa.av.CarPlayActivity.refreshChrome()
            }
            onSidebarChanged = { onSidebarToggled() }
            onBarTarget = { handleBarTarget(it) }
            onClose = {
                SessionHolder.stopRequested = true
                ocbmProbe?.abortClaimWait()
                if (!runAsync { stopEverything() }) SessionHolder.stopRequested = false
                finishAffinity()
            }
            onCaptureScope = { setCaptureScope(it) }
            onUploadWindow = { w ->
                wasidremin.gmccpa.upload.UploadCenter.setLogWindow(this@MainActivity, w)
                emit("log upload range = ${w.label} (${w.name}) — applies to the next Upload Logs tap")
                ui.setDetail("uploads will send ${w.phrase}")
            }
            onLogAction = { a ->
                when (a) {
                    LogAction.EXPORT -> exportLogs(redact = true)
                    LogAction.UPLOAD -> uploadLogs()
                    LogAction.USB_PROBE -> runAsync { wasidremin.gmccpa.ocbm.UsbDiagnostics.runProbe(applicationContext) }
                    LogAction.VEHICLE_PROBE -> startActivity(Intent(this@MainActivity,
                        wasidremin.gmccpa.telemetry.ProbeActivity::class.java))
                    // The settings row confirms before this runs.
                    LogAction.CLEAR -> runAsync {
                        val n = LogCapture.clearAll(applicationContext)
                        emit("logs cleared: $n file(s) deleted; capture restarted")
                        val line = "logs cleared ($n files); capturing fresh"
                        if (uiAlive()) {
                            ui.setDetail(line)
                            ui.setLogStatus(line)
                        }
                    }
                    LogAction.SCOPE -> setCaptureScope(
                        if (CapturePrefs.scope(this@MainActivity) == LogCapture.Scope.WHOLE_OS)
                            LogCapture.Scope.OWN_PROCESS else LogCapture.Scope.WHOLE_OS
                    )
                    LogAction.STATUS -> {
                        val st = LogCapture.status()
                        emit(st.toString())
                        val line = "capture ${st.effectiveScope}: ${st.fileCount} files, " +
                            "${st.bytesOnDisk / 1024 / 1024} MB, ${st.linesDropped} dropped"
                        ui.setDetail(line)
                        ui.setLogStatus(line)
                    }
                }
            }
        }
        if (ui.sessionIsLive()) ui.concealIntro()
        DisplayPrefs.applyWindow(this)
        setContentView(ui.root)
        val baseLeft = ui.root.paddingLeft
        val baseTop = ui.root.paddingTop
        val baseRight = ui.root.paddingRight
        val baseBottom = ui.root.paddingBottom
        ui.root.setOnApplyWindowInsetsListener { v, insets ->
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val types = android.view.WindowInsets.Type.statusBars() or android.view.WindowInsets.Type.navigationBars()
                val visible = insets.getInsets(types)
                val showStatus = insets.isVisible(android.view.WindowInsets.Type.statusBars())
                val showNav = insets.isVisible(android.view.WindowInsets.Type.navigationBars())
                v.setPadding(baseLeft + if (showStatus) visible.left else 0,
                    baseTop + if (showStatus) visible.top else 0,
                    baseRight + if (showStatus) visible.right else 0,
                    baseBottom + if (showNav) visible.bottom else 0)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(baseLeft + insets.systemWindowInsetLeft,
                    baseTop + insets.systemWindowInsetTop, baseRight + insets.systemWindowInsetRight,
                    baseBottom + insets.systemWindowInsetBottom)
            }
            noteLauncherGeometry()
            insets
        }
        ui.root.viewTreeObserver.addOnGlobalLayoutListener { noteLauncherGeometry() }
        ui.root.requestApplyInsets()
        // BEFORE anything decides whether to start a session: the receiver and the OCBM probe are
        // process-scoped and may already be running from a previous Activity generation (see
        // SessionHolder). Re-attach them to THIS generation, or their callbacks keep driving a dead
        // supervisor and a dead Ui while this screen shows an idle launcher.
        rebindSessionCallbacks()

        // The PID anchor. Replaces a banner that carried uid and package but not the PID, which is
        // the only key that attributes this process's ~250 framework lines per session (CCodec,
        // MediaCodec, BufferQueueProducer, …) in a whole-OS capture. See ProbeLog.identity.
        ProbeLog.identity(this)
        // Capture was only ever started from BootReceiver, the USB trampoline and the scope menu —
        // never from here, so a launcher start recorded nothing at all and the drive-ready process
        // had no logcap-pump thread. start() is idempotent and self-reaping, so calling it on every
        // onCreate is free when capture is already running.
        runCatching { LogCapture.start(applicationContext, CapturePrefs.config(this)) }
        runCatching { wasidremin.gmccpa.telemetry.ProbeService.ensureAutoStarted(applicationContext) }
        runCatching { wasidremin.gmccpa.upload.UploadCenter.drainPendingCaptures(applicationContext) }
        // USB diagnostics watcher: process-scoped and idempotent, so every Activity generation
        // re-arms it for free. Attach/detach events are logged whether or not a link is running —
        // the car failure to explain is exactly "dongle plugged in, app says waiting, nothing else".
        wasidremin.gmccpa.ocbm.UsbDiagnostics.onOcbmAttached = { reclaimDeadLink() }
        runCatching { wasidremin.gmccpa.ocbm.UsbDiagnostics.start(applicationContext) }
            .onFailure { ProbeLog.sub("usbdiag").e("watcher start failed: ${it.message}") }
        bindAdapterSession()
        dispatchIntent(intent)
    }

    /** The intent decides the path: a USB attach or an --es run verb is explicit; anything else
     *  (launcher icon, task switch) means "just bring the session up". Shared by [onCreate] and
     *  [onNewIntent] so the two paths cannot drift. */
    private fun dispatchIntent(i: Intent?) {
        val tab = i?.getIntExtra(EXTRA_OPEN_TAB, -1) ?: -1
        if (tab >= 0) {
            i?.removeExtra(EXTRA_OPEN_TAB)
            if (::ui.isInitialized) ui.root.post { ui.openTabFromScript(tab) }
        }
        if (i?.getBooleanExtra(EXTRA_RESTART_SESSION, false) == true) {
            i.removeExtra(EXTRA_RESTART_SESSION)
            requestRestart()
            return
        }
        if (handleAttachIntent(i)) return
        val command = i?.getStringExtra("run")
        if (command != null && takesBenchCommands(applicationInfo.flags)) { handleRunExtra(i); return }
        // The command's name is the sender's text: not repeated in a log that is uploaded.
        if (command != null) emit("a bench command was sent to this build — ignored, starting as usual")
        runAsync { autoStart(manual = false) }
    }

    /** State + one-line detail for the launcher screen. The per-packet detail lives in logcat. */
    private fun setStatus(state: LinkState, detail: String) = ui.setState(state, detail)

    /**
     * The whole product flow: adapter present -> claim + init the box -> the box does BT/iAP2 and the
     * handoff -> the phone dials in -> `onSessionUp` stands the A/V consumers up -> CarPlay.
     *
     * Idempotent. [manual] only changes the message when there is nothing to do, so the Start button
     * says something useful instead of appearing dead.
     *
     * Returns what the bring-up achieved, or null when a guard found nothing to do — Restart Session
     * needs the distinction to name its failure (no adapter / no HELLO / subscribed) rather than
     * reading it back off the status line.
     */
    private fun autoStart(manual: Boolean): wasidremin.gmccpa.ocbm.OcbmProbe.LinkResult? {
        // Never tear down a live CarPlay session to "start" one.
        //
        // The `subscribed` guard below is not sufficient on its own. After a mid-session USB re-attach
        // the link is deliberately re-established WITHOUT subscribing (see handleAttachIntent), so
        // `subscribed` reads false while CarPlay is streaming — and runAll() begins with stopLocked(),
        // which would kill the fresh client and the relay underneath the session. Check the thing that
        // actually matters first.
        if (wasidremin.gmccpa.ocbm.AdapterSession.sessionUp) {
            setStatus(LinkState.LIVE, "CarPlay session is live")
            if (manual) emit("a CarPlay session is live — Start would tear it down; refusing")
            return null
        }
        if (ocbmProbe?.client?.subscribed == true) {
            setStatus(LinkState.WAITING, "link already up — waiting for the phone")
            if (manual) emit("already subscribed; nothing to do")
            return null
        }
        // A Stop pressed while this Start was still queued: its press-time abortClaimWait found no
        // wait to abort (or a probe this run would replace), and awaitClaimable resets the abort flag
        // on entry — so without this the queued Start ran the full ten-minute wait with the Stop
        // parked behind it. The flag is consumed by stopEverything, which runs next.
        if (SessionHolder.stopRequested) {
            emit("Stop was pressed before this Start ran — not starting; the stop runs next")
            return null
        }
        setStatus(LinkState.SEARCHING, "looking for the adapter…")
        ocbm()
        // A launch with no USB attach. beginAttempt drops a clock left open by an attempt that
        // never framed; [runAll]'s begin() is then a no-op for the rest of this attempt.
        wasidremin.gmccpa.ocbm.StartupClock.beginAttempt()
        startSessionServices()
        setStatus(LinkState.CLAIMING, "claiming the adapter…")
        try {
            // GATE ON THE RESULT. runAll() reports failure by RETURNING, not by throwing (every
            // "ABORT:" path inside it is a bare return), so this catch never fired for "no adapter",
            // "claim failed" or "no CT_HELLO_ACK" -- and the app announced "box claimed, MFi proven"
            // with no box on the bus at all. Device-observed 2026-08-28.
            val r = ocbm().runAll()
            if (!r.helloOk) {
                setStatus(LinkState.FAILED, r.failureDetail())
                emit("link NOT established: ${r.failureDetail()}")
                return r
            }
            // The supervisor writes the state word from here on. A synchronous setStatus() next to an
            // async supervisor event raced it, and losing that race visibly reverted the status line.
            supervisor.onBoxLinked(r.mfiProven)
            refreshUsbAnnounce()
            return r
        } catch (t: Throwable) {
            setStatus(LinkState.FAILED, t.message ?: t.javaClass.simpleName)
            throw t
        }
    }

    private fun stopEverything() = try { stopEverythingLocked() } finally { SessionHolder.stopRequested = false }

    private fun stopEverythingLocked() {
        if (uiAlive()) ui.setUsbAnnounce(false, ui.usbAnnounceIndex(), "Adapter not connected")
        val adapterLive = wasidremin.gmccpa.ocbm.AdapterSession.sessionUp
        sessionUp = false   // else onResume would relaunch the CarPlay screen after an explicit Stop
        if (adapterLive) tearDownSessionConsumers("operator stop")
        // FIRST, before anything is torn down. Every armed expectation is about a step this stop
        // makes impossible; one firing `EXPECTED-MISSING` on a step the operator just cancelled
        // would teach a reader to ignore the mechanism.
        SessionTrace.cancelAll("operator stop (stopEverything)")
        wasidremin.gmccpa.ocbm.StartupClock.close()
        // Stamped AFTER stop() for Restart Session's settle (see restartSession for why after): Stop
        // followed by Restart inside five seconds is the same detached-teardown race as a restart
        // alone, and only the stamp lets it be caught.
        ocbmProbe?.let { it.stop(); emit(it.stats()); SessionHolder.lastProbeStopAt = android.os.SystemClock.elapsedRealtime() }
        ocbmProbe = null
        supervisor.onStopped()
        // Stops the ticker and forgets every entry; the supervisor's (posted, so later) `to(IDLE)`
        // re-registers `phase: idle` as the only thing on a clean board.
        SessionTrace.Board.reset("operator stop (stopEverything)")
        setStatus(LinkState.STOPPED, "idle — press Start or plug the adapter in")
    }

    // ---- Restart Session ----------------------------------------------------------------------------

    /**
     * Minimum gap between the box losing us (CT_STOP, or the heartbeat timeout if that write was lost)
     * and our next CT_SUBSCRIBE.
     *
     * Grounded in the box supervisor, not chosen. `wireless_down` is a DETACHED teardown and
     * `wireless_up` early-returns while it is still running, so a presence edge that lands inside the
     * teardown is swallowed: the bring-up simply does not happen and nothing says so. The supervisor's
     * own settle for that hazard is 4 s, used twice (the Restart-wireless deferral and the CT_RADIO
     * on-edge, tools/session_supervisor.sh `wireless_rebring_at`), with the comment that a quick
     * off->on "must not race the off-edge's detached teardown". 5 s clears it with margin, and one
     * restart is one presence edge against FLAP_N=5 / FLAP_WINDOW=20 s. Do not shorten.
     */
    private val RESTART_SETTLE_MS = 5_000L

    /**
     * True from the moment Restart Session is pressed until [restartSession] has finished.
     *
     * Taken on the UI thread AT THE PRESS, not inside the command: the command executor is
     * single-threaded, so a press during a bring-up queues behind it, and a second press during that
     * wait would queue a SECOND full restart that tears down the session the first had just rebuilt.
     * Taking the flag at the press rejects the repeat at once and lets the button read "Restarting…"
     * while the command is still waiting its turn. Also what [linkStateFor] reads to render the
     * supervisor's IDLE as RESTARTING.
     */
    private val restartInProgress = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * The sidebar width is part of the vehicle config sent at subscribe. A live session is already
     * drawing the old rectangle, so — same as the earlier Carlink app — turning the rail on or off
     * restarts the session. With nothing connected the preference just waits for the next start.
     */
    private fun onSidebarToggled() {
        val live = sessionUp ||
            wasidremin.gmccpa.ocbm.AdapterSession.sessionUp ||
            ocbmProbe?.client?.subscribed == true
        if (!live) {
            wasidremin.gmccpa.av.CarPlayActivity.refreshChrome()
            return
        }
        emit("sidebar changed — restarting so the picture matches the rail")
        requestRestart()
    }

    /** The Restart Session button. UI thread. Safe in any state, any number of times. */
    /**
     * Restart the whole app process so screen changes (mode, custom top bar, scale) apply
     * from a clean slate. `finishAffinity` alone would leave VideoFrame's latched size and
     * the session singletons behind.
     */
    private fun restartApp() {
        val intent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        if (intent != null) startActivity(intent)
        finishAffinity()
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    private fun requestRestart() {
        if (!restartInProgress.compareAndSet(false, true)) {
            emit("restart already in progress — ignoring the repeat press")
            ui.setDetail("restart already in progress…")
            return
        }
        ui.setRestartBusy(true)
        // Same reason as the Stop button above: a Start parked in awaitClaimable holds the command
        // executor, and only this flag ends the wait early. A restart pressed during that wait
        // restarts the wait, which is the right reading of the press.
        ocbmProbe?.abortClaimWait()
        if (!runAsync { restartSession() }) { restartInProgress.set(false); ui.setRestartBusy(false) }
    }

    /**
     * The one button that fixed things in the old carlink_native app: drop the phone, release the box,
     * wait, re-claim. For the driver who cannot force-stop the app or reach the adapter.
     *
     * What it deliberately does NOT do:
     *  - Send a second disconnect after the re-claim. `MGMT_RESTART_WIRELESS` into a fresh bring-up is
     *    the 2026-09-08 collapse (BT phases collapse, PROJ_MODE NONE, `EAAccessoryLeft`, and the phone
     *    then 200-OKs every nudge and never dials back). The clean slate already comes from CT_STOP ->
     *    `go_idle` plus `wireless_up`'s carplayd reap and its fresh `apply_host_wifi_creds`.
     *  - Touch the pairing. No `forgetPhone`, no `MGMT_FORGET_*`, and the peer store is not deleted:
     *    `go_idle` and `wireless_down` never touch the box's key store, and `carplay_peers.bin` is
     *    deleted only by Forget Pairing. A restart must never cost the driver a re-pair.
     *  - Retry on its own. Each failure is named so the driver knows whether pressing again can help.
     *
     * Ordering that is load-bearing: the supervisor is told first (the teardown is deliberate, not a
     * fault); the probe is dropped and rebuilt so its HELLO carries a NEW nonce (OcbmProbe.hostInstance
     * — a lost CT_STOP is otherwise read by the box as "presence never dropped" and no wireless_up
     * runs).
     */
    private fun restartSession() {
        try {
            emit(""); emit("==================== DRIVER-REQUESTED SESSION RESTART ====================")
            setStatus(LinkState.RESTARTING, "closing the session…")
            // The supervisor FIRST, then the expectations — same order and reason as Forget Pairing:
            // told afterwards, it would read the session-down as a fault, open a grace window and climb
            // the ladder on a receiver we are about to replace.
            supervisor.onStopped()
            SessionTrace.cancelAll("operator restart (restartSession)")
            sessionUp = false
            val old = ocbmProbe
            var usbStuck = false
            if (old != null) {
                old.stop(quick = true)
                // Stamped AFTER stop(), because the settle is measured from the box's GONE edge and
                // that edge is `go_idle` on CT_STOP — which is the LAST thing OcbmClient.stop() writes,
                // behind the bounded log pull (up to 4 x 1 s), CT_LOG_CTL off and the <=3 s heartbeat
                // join. Stamped before, a box that is alive but slow on CH_FILE ate the whole settle
                // inside stop(): `left` was already <= 0, the loop was skipped, and CT_SUBSCRIBE landed
                // 2-3 s after go_idle — inside the detached wireless_down the 5 s exists to clear.
                // Silent failure: ARMED, radios never up, and the deadline blames the phone. (If the
                // CT_STOP write is lost the edge is the heartbeat timeout instead; the fresh nonce is
                // what makes that case recoverable — see OcbmProbe.hostInstance.)
                SessionHolder.lastProbeStopAt = android.os.SystemClock.elapsedRealtime()
                emit(old.stats())
                usbStuck = old.usbReleaseDeferred
                ocbmProbe = null
            }
            SessionTrace.Board.reset("operator restart (restartSession)")
            // Settle from the LAST probe stop, whoever made it: Stop followed by Restart inside five
            // seconds is the same edge race as a restart alone, and this is where it can be caught.
            // A restart with nothing running and no recent stop skips straight to the bring-up.
            val since = SessionHolder.lastProbeStopAt
            if (since != 0L) {
                var left = RESTART_SETTLE_MS - (android.os.SystemClock.elapsedRealtime() - since)
                while (left > 0) {
                    ui.setDetail("adapter released — re-claiming in ${(left + 999) / 1000} s")
                    Thread.sleep(minOf(left, 1_000L))
                    left = RESTART_SETTLE_MS - (android.os.SystemClock.elapsedRealtime() - since)
                }
            }
            if (usbStuck) emit("restart: the old link's USB read thread is still parked in bulkTransfer — this process still holds the interface, so the re-claim below is expected to be refused")
            // awaitClaimable waits up to ten minutes and says nothing to the screen meanwhile. Tell the
            // driver at 30 s what it is waiting on and leave the wait running — an adapter appearing
            // late is the common case, not a fault. A UI-thread timer because the command thread is
            // inside autoStart for the duration; `client == null` is what "still waiting to claim"
            // looks like from outside, and the flag drops the message if the restart has moved on.
            ui.root.postDelayed({
                val p = ocbmProbe
                if (restartInProgress.get() && p != null && p.client == null) ui.setDetail(
                    if (p.claimWaitState == "present-no-permission")
                        "adapter is on the bus but USB permission is not held — accept the dialog (still waiting)"
                    else "no adapter on the USB bus after 30 s — still waiting (up to 10 min); check the cable"
                )
            }, 30_000L)
            // A Stop pressed during the settle has nothing to abort (the probe is already gone) and is
            // queued BEHIND the bring-up below — whose awaitClaimable can hold the executor for ten
            // minutes with no adapter attached. The later press wins: leave the bring-up to Stop.
            if (SessionHolder.stopRequested) {
                emit("restart: Stop was pressed during the settle — not re-claiming; the stop runs next")
                return
            }
            val r = autoStart(manual = true)   // narrates "looking for…" / "claiming the adapter…" itself
            when {
                // Both guards passed everything-null moments ago; something else brought a session up
                // during the settle. It is up — leave it alone.
                r == null -> emit("restart: a session came up on its own during the settle — leaving it")
                // autoStart already set FAILED with the generic "no adapter claimed". Say more only when
                // we KNOW the reason is this process.
                !r.claimed && usbStuck -> setStatus(LinkState.FAILED,
                    "adapter re-claim refused: this app still holds the USB interface (the old link's read is stuck in the kernel) — no adapter command can fix that; unplug and replug the adapter, or restart the app")
                !r.claimed -> Unit
                !r.helloOk -> setStatus(LinkState.FAILED,
                    "adapter claimed but ocbmd did not answer HELLO in 20 s — the box's own supervisor restarts a wedged ocbmd within ~2 min; press Restart Session again after that")
                !r.subscribed -> Unit   // a credential refusal throws before this; runAll narrates anything else
                else -> {
                    // ARMED has no clock of its own; give this one a deadline, and a named verdict.
                    supervisor.onRestartSubscribed()
                    ui.setDetail("adapter up — waiting for the iPhone to reconnect Bluetooth")
                }
            }
        } finally {
            restartInProgress.set(false)
            ui.setRestartBusy(false)
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        dispatchIntent(intent)
    }

    /**
     * Entered on adapter attach — but NOT directly from the platform anymore. The platform launches
     * [UsbAttachActivity]; that NoDisplay trampoline filters to the OCBM adapter and forwards a
     * matching ACTION_USB_DEVICE_ATTACHED intent here. Permission comes from the ordinary attach
     * resolver: the framework shows the standard USB dialog once per device, "always open" caches
     * it, and the grant to our UID lands before the trampoline is launched — so by the time this
     * runs `hasPermission(dev)` is normally true. Normally, not always: on a cold start the grant
     * can commit after we sample it (see UsbAttachActivity's "process age" note), which is why
     * UsbBulkTransport polls hasPermission() instead of trusting this. (Until 2026-09-08 the
     * app installed as `android.car.usb.handler`, the GM USB fixed-handler squat — see the manifest
     * header + `ccpa_custom/docs/host/01_ANDROID_AND_AAOS.md` §"GM AAOS USB permission handler". That
     * squat was SUPPOSED to make the framework grant our UID USB permission silently on every attach;
     * corrected 2026-09-10, it did not — the app still needed the user to grant adapter permission,
     * which is why it was reverted. The squat was reverted; the install package is `wasidremin.gmccpa` again.)
     * In a wireless-only design this attach is also the only physical trigger there is. Device-proven
     * 2026-08-17.
     */
    private val lastDeadLinkReclaimAt = java.util.concurrent.atomic.AtomicLong(0)

    /**
     * The adapter enumerated again while this process was already up. The USB trampoline does not
     * redeliver that to [handleAttachIntent], so a stalled session used to sit on "no link" until
     * the driver pressed Restart (2026-09-25 pid 30987, twice). A live session and a link that is
     * still subscribed are left alone. A second attach inside 20s is the same enumeration.
     */
    private fun reclaimDeadLink() {
        if (wasidremin.gmccpa.ocbm.AdapterSession.sessionUp) return
        if (ocbmProbe?.client?.subscribed == true) return
        if (restartInProgress.get()) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastDeadLinkReclaimAt.get() < 20_000L) return
        lastDeadLinkReclaimAt.set(now)
        emit("adapter is back and the link is down — reclaiming")
        // Before the command executor. The permission dialog and the startup clock start at
        // the attach, not after whatever else is queued on netprobe-cmd. When no grant is held,
        // wait for the system's attach dispatch first — our own dialog pre-empts the resolver
        // and its "always use" choice (car-observed 2026-09-30).
        primeUsbPermission(null)
        runAsync {
            ocbm()
            startSessionServices()
            val r = ocbm().runAll()
            if (r.helloOk) {
                supervisor.onBoxLinked(r.mfiProven)
                refreshUsbAnnounce()
            } else emit("adapter reclaim: link NOT established — ${r.failureDetail()}")
        }
    }

    private fun handleAttachIntent(i: Intent?): Boolean {
        if (i?.action != UsbManager.ACTION_USB_DEVICE_ATTACHED) return false
        @Suppress("DEPRECATION")
        val dev = i.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE) ?: return false
        ProbeLog.banner("USB ATTACH 0x%04x:0x%04x forwarded from the trampoline — permission is polled by the claim loop, not assumed"
            .format(dev.vendorId, dev.productId))
        if (dev.vendorId != wasidremin.gmccpa.ocbm.UsbBulkTransport.VID_CARLINKIT) return false
        if (dev.productId != wasidremin.gmccpa.ocbm.UsbBulkTransport.PID_OCBM) {
            // Only 0x2d00 is the adapter. An unknown PID (the storage announce phase) must not
            // print "wrong mode", reclaim, or stamp the 20 s reclaim debounce.
            val knownOther = dev.productId == wasidremin.gmccpa.ocbm.UsbBulkTransport.PID_NCM ||
                dev.productId == wasidremin.gmccpa.ocbm.UsbBulkTransport.PID_STOCK
            if (knownOther) emit("attached 0x%04x is not the OCBM PID — box needs ocbm_boot.sh".format(dev.productId))
            return false
        }
        if (i.getBooleanExtra(wasidremin.gmccpa.ocbm.UsbIdentity.EXTRA_ALWAYS_HINT, false)) {
            ui.noteAlwaysHint()
        }
        // Permission before the command executor sees this attach. A session that is already
        // streaming keeps its startup clock — this relink is not a new attempt.
        val streaming = wasidremin.gmccpa.ocbm.AdapterSession.sessionUp
        primeUsbPermission(dev, beginClock = !streaming)
        runAsync {
            ocbm()
            startSessionServices()
            // A re-attach while CarPlay is streaming must not re-take the radio-wake edge. runAll()
            // sends CT_STOP then a fresh CT_SUBSCRIBE, flipping host_present 0->1, which makes the
            // box bring its BT stack up underneath a live session. CarPlay does not depend on BT once
            // streaming, so leave both alone.
            //
            // The link itself IS re-established, only the subscribe is withheld. Skipping the whole
            // bring-up would leave the CH_MFI relay dead, and /auth-setup runs per CONTROL CONNECTION
            // rather than per pairing — so the next reconnect or hijack would fail to authenticate,
            // not merely lose Bluetooth. runAll(subscribe = false) restores claim + HELLO + SETTIME +
            // MFi and stops short of the radio-wake edge.
            if (streaming || wasidremin.gmccpa.ocbm.AdapterSession.sessionUp) {
                emit("USB re-attach with a live CarPlay session — restoring the link WITHOUT " +
                     "CT_SUBSCRIBE (a fresh subscribe would re-wake the box radios mid-session)")
                ocbm().runAll(subscribe = false)
                refreshUsbAnnounce()
                // Tells the supervisor this is a mid-session return, so it holds the box's radios
                // down (CT_RADIO) instead of letting BT come up underneath a streaming session.
                supervisor.onBoxRelinked()
            } else {
                val r = ocbm().runAll()
                if (r.helloOk) {
                    supervisor.onBoxLinked(r.mfiProven)
                    refreshUsbAnnounce()
                } else emit("USB attach: link NOT established — ${r.failureDetail()}")
            }
        }
        return true
    }

    /**
     * Scriptable entry point, so bring-up can be driven from a shell instead of by tapping:
     *   adb shell am start -n wasidremin.gmccpa/wasidremin.gmccpa.MainActivity --es run ocbm_selftest
     *   (the am component is <install-pkg>/<class>. Install package and class package are the same
     *    again since the android.car.usb.handler USB fixed-handler squat was reverted 2026-09-08;
     *    this example said android.car.usb.handler/… until 2026-09-09. Never re-hard-code it in a
     *    printed string — see LogCapture.grantCmd, which derives it from ctx.packageName.
     *    See the manifest header.)
     * Accepts: ocbm_selftest | ocbm_link | ocbm_state | ocbm_disconnect | ocbm_forget | ocbm_stop
     *          | carplay_ui | full
     *          | export_log | upload_log | export_log_raw | capture_status | capture_whole_os | capture_own
     *          | usb_probe | clear_log
     *          | usb_announce  (--es value off|image|none, optional --ez reboot true|false)
     */
    private fun handleRunExtra(intent: Intent?) {
        val i = intent ?: return
        val what = i.getStringExtra("run") ?: return
        emit("")
        emit(">>> scripted run: $what")
        when (what) {
            "export_log" -> exportLogs(redact = true)
            // `--ez yes true` answers the size confirmation, for a bench with no touch input.
            "upload_log" -> uploadLogs(
                confirmed = i.getBooleanExtra("yes", false),
                onWifiOnly = i.getBooleanExtra("wifi", false),
            )
            // Deep USB dump + 60 s replug window. The car-side discriminator for the "USB not
            // supported / looking for adapter" failure: press, replug the dongle, wait, Upload Logs.
            "usb_probe" -> runAsync {
                wasidremin.gmccpa.ocbm.UsbDiagnostics.runProbe(applicationContext)
                // Handler diagnostics ride the probe too: on a bench with no adapter this is
                // the only way to exercise the same lines the attach paths log in the car.
                wasidremin.gmccpa.ocbm.UsbBulkTransport.logAttachHandlerDiagnostics(applicationContext)
            }
            // The scripted form skips the confirmation the button shows: a shell that asked for it
            // meant it, and a drive-reproduction script needs the wipe to happen unattended.
            "clear_log" -> runAsync {
                val n = LogCapture.clearAll(applicationContext)
                emit("logs cleared: $n file(s) deleted; capture restarted")
            }
            // Deliberately a separate verb, never a flag on the redacted one: an unredacted export
            // carries the adapter's Wi-Fi passphrase and the phone's BR/EDR MAC off the vehicle on a
            // removable stick, so it has to be asked for in full by someone who meant it.
            "export_log_raw" -> exportLogs(redact = false)
            "capture_status" -> emit(LogCapture.status().toString())
            "capture_whole_os" -> setCaptureScope(LogCapture.Scope.WHOLE_OS)
            "capture_own" -> setCaptureScope(LogCapture.Scope.OWN_PROCESS)
            "ocbm_selftest" -> runAsync { ocbm().selfTest() }
            // T34 bench: a small page over the phone's network, as route A's player fetches (Apple's own
            // captive-portal check page, which every iPhone fetches anyway).
            "video_net_test" -> Thread({
                val r = wasidremin.gmccpa.video.RouteA.netTest("https://captive.apple.com/hotspot-detect.html")
                wasidremin.gmccpa.ProbeLog.sub("video").i("net test: $r")
            }, "video-net-test").start()
            // Bench: capture the driver display as Settings ▸ Cluster does; the result goes to the log.
            // Bench: the lyrics package, as Settings ▸ Lyrics ▸ Download now. `--es car <id>` (and
            // `--es base <url>`) name the receiver first, which the car learns from an upload.
            // `--es find "Title|Artist|seconds"` asks the package for one song and says only whether it has it.
            "lyrics_pack" -> {
                val pack = wasidremin.gmccpa.lyrics.LyricsPack
                wasidremin.gmccpa.lyrics.BarLyrics.load(this)
                i.getStringExtra("car")?.let { car ->
                    pack.remember(this, i.getStringExtra("base") ?: wasidremin.gmccpa.upload.UploadCenter.baseUrl(this), car)
                }
                val find = i.getStringExtra("find")?.split('|')
                if (find != null && find.size == 3) Thread {
                    val k = wasidremin.gmccpa.lyrics.LyricsKey(find[0], find[1], "", find[2].toLongOrNull() ?: 0L)
                    val lrc = pack.get(this).find(k)
                    emit("lyrics_pack: find -> ${lrc?.let { "${it.lines().size} lines" } ?: "not in the package"}")
                }.start()
                else pack.refresh(this) { line -> emit("lyrics_pack: $line ${pack.get(this).meta()?.let { "${it.songs} songs, ${it.bytes / 1024} KB, id ${it.id}" } ?: "no package"}") }
            }
            // Bench (T15): arm one adapter start with the USB network and restart it.
            "usb_net_trial" -> runAsync {
                val c = wasidremin.gmccpa.ocbm.AdapterSession.client
                emit("usb_net_trial: " + (c?.let { wasidremin.gmccpa.ocbm.UsbNet.startTrial(it) } ?: "no adapter link"))
            }
            "capture_cluster" -> wasidremin.gmccpa.av.CarPlayFrameGrabber.saveDriverDisplayAsync(this) { r ->
                emit(r.fold({ (saved, map) -> "capture_cluster: saved ${saved.id} ${saved.metadata.windowWidth}x${saved.metadata.windowHeight} mapFrame=$map" },
                    { "capture_cluster: FAILED ${it.message}" }))
            }
            // Bench (T20): the Settings ▸ Advanced ▸ Adapter firmware path without the UI. fw_update
            // skips the Park check; the bench has no gear.
            "fw_check", "fw_update", "fw_rollback" -> Thread({
                val fw = wasidremin.gmccpa.ocbm.AdapterFirmware
                val c = wasidremin.gmccpa.ocbm.AdapterSession.client
                val m = fw.bundled(this)
                emit(when {
                    c == null -> "$what: no adapter link"
                    m == null -> "$what: this build carries no adapter firmware"
                    what == "fw_rollback" -> "$what: started=${fw.rollback(c)}"
                    what == "fw_check" -> "$what: " + (fw.check(c, m)?.fold(
                        { "bundle ${m.version}, adapter ${it.version}, differs=${it.differs}, free=${it.freeKb} KB, pending=${it.pending}, prev=${it.prev}" },
                        { "refused: ${it.message}" }) ?: "no answer")
                    else -> "$what: " + fw.update(this, c, m) { step -> emit("$what: $step") }
                        .fold({ "OK $it — the adapter reboots now" }, { "FAILED ${it.message}" })
                })
            }, "fw-bench").start()
            "open_tab" -> {
                val tab = i.getIntExtra("tab", 3)
                val sub = i.getIntExtra("subtab", 0)
                ui.openTabFromScript(tab, sub, i.getIntExtra("scroll", 0))
            }
            // Settings ▸ Phones with two made-up phones, for layout checks with no adapter attached.
            // Display only: Forget on these goes to the real adapter path and finds no link.
            "phones_preview" -> {
                ui.openTabFromScript(0)
                // Queued behind the tab's own refreshes (same serial executor, and again when the
                // pages rebuild ~2 s in), which report "adapter not connected" here.
                ui.root.postDelayed({
                    runAsync {
                        ui.setPhones(listOf(
                            PhoneBook.Phone("AA:BB:CC:DD:EE:01", "Preview iPhone", "iPhone17,1", connected = true),
                            PhoneBook.Phone("AA:BB:CC:DD:EE:02", null, null, connected = false),
                        ), canChoose = i.getBooleanExtra("choose", true), canSchedule = i.getBooleanExtra("choose", true))
                    }
                }, 4_000L)
            }
            // The screen-outline calibration (not exported, so scripts reach it through here).
            "outline" -> startActivity(Intent(this, ScribbleActivity::class.java))
            // Hardware-free preview: real insets + real vehicle reads, no OCBM
            // claim or SUBSCRIBE. Never report this as a live CarPlay negotiation.
            "topbar_preview" -> {
                if (wasidremin.gmccpa.ocbm.AdapterSession.sessionUp) {
                    emit("topbar: preview refused during a live session")
                } else {
                    wasidremin.gmccpa.av.CarPlayActivity.closePreview()
                    DisplayPrefs.setCustomTopBar(this, i.getBooleanExtra("enabled", true))
                    DisplayPrefs.setMode(this, ScreenMode.from(i.getIntExtra("mode", ScreenMode.FULLSCREEN.value)))
                    DisplayPrefs.applyWindow(this)
                    if (i.hasExtra("sidebar")) DisplayPrefs.setSidebar(this, i.getBooleanExtra("sidebar", false))
                    if (i.hasExtra("scale")) DisplayPrefs.setUiScale(this, i.getIntExtra("scale", 125))
                    if (i.hasExtra("safe_right")) DisplayPrefs.setSafeRightPx(this, i.getIntExtra("safe_right", 48))
                    // Media pane choice by its Settings label, e.g. "Over CarPlay" or "Right, 30%".
                    i.getStringExtra("pane")?.let { label ->
                        wasidremin.gmccpa.pane.SplitPane.CHOICES.firstOrNull { it.label == label }
                            ?.let { wasidremin.gmccpa.pane.SplitPane.setChoice(this, it) }
                    }
                    // The existing hardware-free preview exercises the same persisted controls and layout.
                    if (i.hasExtra("inset_top") || i.hasExtra("ui_size") || i.hasExtra("fit") || i.hasExtra("stats")) {
                        val c = DisplayPrefs.controls(this)
                        check(DisplayPrefs.saveControls(this, c.copy(
                            top = i.getIntExtra("inset_top", c.top), bottom = i.getIntExtra("inset_bottom", c.bottom),
                            left = i.getIntExtra("inset_left", c.left), right = i.getIntExtra("inset_right", c.right),
                            uiPercent = i.getIntExtra("ui_size", c.uiPercent), fit = i.getBooleanExtra("fit", c.fit),
                            stats = i.getBooleanExtra("stats", c.stats))))
                    }
                    val preview = Intent(this, wasidremin.gmccpa.av.CarPlayActivity::class.java)
                        .putExtra("topbar_preview", true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    // Preview-only wedge-slope override (rise/run) for slope-layout checks
                    // without the car; absent means the live cutout decides, as in production.
                    i.getStringExtra("call_preview")?.let { preview.putExtra("call_preview", it) }
                    // The top bar's green microphone, which only a CarPlay recording lights on the car.
                    if (i.getBooleanExtra("mic", false)) preview.putExtra("mic_preview", true)
                    i.getStringExtra("call_name")?.let { preview.putExtra("call_name", it) }
                    if (i.getBooleanExtra("pane_preview", false)) preview.putExtra("pane_preview", true)
                    i.getStringExtra("pane_art")?.let { preview.putExtra("pane_art", it) }
                    if (i.getBooleanExtra("pane_hidden", false)) preview.putExtra("pane_hidden", true)
                    if (i.getBooleanExtra("summary_preview", false)) preview.putExtra("summary_preview", true)
                    if (i.hasExtra("slope_m")) preview.putExtra("slope_test_m",
                        i.getFloatExtra("slope_m", 0f))
                    startActivity(preview)
                }
            }
            "ocbm_link" -> runAsync {
                wasidremin.gmccpa.ocbm.StartupClock.beginAttempt()
                ocbm().runAll()
            }
            // The whole bring-up, as the attach runs it.
            "full" -> runAsync {
                wasidremin.gmccpa.ocbm.StartupClock.beginAttempt()
                ocbm()
                startSessionServices()
                ocbm().runAll()
            }
            // The real UI: fullscreen HEVC + AAC + touch.
            "carplay_ui" -> runAsync { launchCarPlayUi() }
            "ocbm_state" -> runAsync { ocbmProbe?.sessionState() ?: emit("no OCBM link") }
            // Session teardown. disconnect = drop BT, keep the bond (test hygiene between runs).
            // forget = clear the bond entirely; also forget the car on the iPhone.
            "ocbm_disconnect" -> runAsync {
                if (supervisor.blocksWirelessRestart()) emit("MGMT_RESTART_WIRELESS held — within 45s of CT_RADIO")
                else ocbmProbe?.disconnectPhone() ?: emit("no OCBM link")
            }
            // Bench: the app's link dropped (no CT_STOP) and claimed again with the same nonce under a live
            // session, which the adapter answers by re-keying the A/V seams (OcbmProbe.blipForBench).
            "ocbm_blip" -> runAsync {
                ocbmProbe?.blipForBench()?.let { emit("blip: link back, subscribed=${it.subscribed}") } ?: emit("no OCBM link")
            }
            "ocbm_forget" -> runAsync { ocbmProbe?.forgetPhone(i.getStringExtra("mac")) ?: emit("no OCBM link") }
            // Bench, no session: log the displays and open the driver display's (empty) map window
            // as a connect would. `--ez enabled true|false` sets the setting first; `--ez reopen true`
            // is the strip's long-press instead.
            "driver_display" -> {
                val dd = wasidremin.gmccpa.nav.DriverDisplay
                if (i.hasExtra("enabled")) dd.setEnabled(this, i.getBooleanExtra("enabled", false))
                // `--es margins l,t,r,b` (percent): the directions area, outlined for 30 s.
                i.getStringExtra("margins")?.split(',')?.mapNotNull { it.trim().toIntOrNull() }?.takeIf { it.size == 4 }?.let {
                    dd.setMargins(this, wasidremin.gmccpa.nav.DriverDisplay.Margins(it[0], it[1], it[2], it[3]))
                    emit("driver_display: directions area ${dd.margins(this)}")
                }
                // `--es turn x,y,scale` / `--es media x,y,scale` (percent) or `reset`: a card's place.
                val cl = wasidremin.gmccpa.nav.ClusterLayout
                // `--es turn_card off|ours|apple`: which turn card, before the panel, which is remembered for each.
                i.getStringExtra("turn_card")?.let { k ->
                    wasidremin.gmccpa.nav.ClusterContent.Turn.values().firstOrNull { it.key == k }
                        ?.let { wasidremin.gmccpa.nav.ClusterContent.setTurn(this, it) }
                }
                // `--es dock turn|media|drive|auto|none` (or `--ez dock true|false` for the turn card) first:
                // a docked card's place below is the panel's, not its free one.
                if (i.hasExtra("dock")) {
                    val raw = i.getStringExtra("dock")
                    if (raw == "auto") cl.setDockedAuto(this) else cl.setDocked(this, when (raw) {
                        null -> wasidremin.gmccpa.nav.ClusterLayout.Slot.TURN.takeIf { i.getBooleanExtra("dock", false) }
                        else -> wasidremin.gmccpa.nav.ClusterLayout.Slot.values().firstOrNull { it.name.lowercase() == raw }
                    })
                }
                for (slot in wasidremin.gmccpa.nav.ClusterLayout.Slot.values()) i.getStringExtra(slot.name.lowercase())?.let { raw ->
                    val n = raw.split(',').mapNotNull { it.trim().toIntOrNull() }
                    cl.setPlace(this, slot, if (n.size == 3) wasidremin.gmccpa.nav.ClusterLayout.Place(n[0], n[1], n[2]) else null)
                    emit("driver_display: ${slot.label} card at ${cl.place(this, slot)}")
                }
                if (i.hasExtra("folded")) { wasidremin.gmccpa.nav.MediaCard.benchFolded = i.getBooleanExtra("folded", false); dd.preview() }
                if (i.hasExtra("turn_alert")) cl.setTurnAlert(this, i.getBooleanExtra("turn_alert", true))
                if (i.hasExtra("lanes")) cl.setLanes(this, i.getBooleanExtra("lanes", false))
                if (i.hasExtra("road")) { wasidremin.gmccpa.nav.TurnCard.benchRoad = i.getStringExtra("road"); dd.preview() }
                if (i.hasExtra("then")) { wasidremin.gmccpa.nav.TurnCard.benchThen = i.getStringExtra("then"); dd.preview() }
                // `--es drive_face good|worse|first|low|short|noroute`: the drive card's sample; low/short set the turn card's arrival sample and a nearly empty battery line; noroute, the card with no arrival.
                if (i.hasExtra("drive_face")) { wasidremin.gmccpa.nav.DriveCard.benchFace = i.getStringExtra("drive_face"); dd.preview() }
                // `--es bench_route none|far|near` and `--es bench_call none|ring|active`: a route's or a call's
                // records as the phone sends them, for the automatic panel and the folds without a phone.
                i.getStringExtra("bench_route")?.let { v ->
                    val nav = wasidremin.gmccpa.nav.ClusterNav
                    if (v == "none") nav.onRecord("routeGuidance", org.json.JSONObject().put("routeGuidanceState", 0))
                    else {
                        val m = if (v == "near") 300 else 5000
                        nav.onRecord("maneuver", org.json.JSONObject().put("index", 0).put("maneuverType", 2).put("afterManeuverRoadName", "Bench Road"))
                        nav.onRecord("routeGuidance", org.json.JSONObject().put("routeGuidanceState", 1).put("currentManeuverIndex", 0)
                            .put("maneuverTotalCount", 1).put("distanceToManeuverM", m).put("distanceRemainingM", m + 4000).put("timeRemainingSec", 600))
                    }
                }
                i.getStringExtra("bench_call")?.let { v ->
                    wasidremin.gmccpa.av.CarPlayActivity.nowPlaying.onCallState(org.json.JSONObject().put("callUuid", "bench")
                        .put("status", when (v) { "ring" -> 2; "active" -> 4; else -> 0 }).put("displayName", "Sam Rivera"))
                }
                // `--ez night true|false`: the cards' day or night look, until the car next reports its own.
                if (i.hasExtra("night")) wasidremin.gmccpa.av.CarNight.night = i.getBooleanExtra("night", false)
                if (i.getBooleanExtra("reopen", false)) dd.reopen(this, "bench long-press")
                else {
                    dd.onSubscribe(dd.declare(this))
                    dd.show(this, "bench")
                }
            }
            "ocbm_stop" -> runAsync {
                ocbmProbe?.let { it.stop(); emit(it.stats()); SessionHolder.lastProbeStopAt = android.os.SystemClock.elapsedRealtime() }
                ocbmProbe = null
            }
            // Same read → rewrite → push → pull-back path as the Advanced row. HELLO_ACK is
            // enough; CT_SUBSCRIBE would wake the radios.
            "usb_announce" -> runAsync {
                val raw = i.getStringExtra("value")?.trim()?.lowercase()
                val mode = when (raw) {
                    "off" -> UsbAnnounce.Mode.OFF
                    "image" -> UsbAnnounce.Mode.IMAGE
                    "none" -> UsbAnnounce.Mode.NONE
                    else -> {
                        emit("usb_announce: value must be off, image, or none")
                        return@runAsync
                    }
                }
                val scriptedReboot = if (i.hasExtra("reboot")) i.getBooleanExtra("reboot", false) else null
                val linked = ocbmProbe?.client
                if (linked == null || !linked.helloAcked) {
                    val r = ocbm().connectForFiles()
                    if (!r.helloOk) {
                        emit("usb_announce: link NOT established — ${r.failureDetail()}")
                        return@runAsync
                    }
                }
                refreshUsbAnnounce()
                applyUsbAnnounce(UsbAnnounce.index(mode), scriptedReboot)
            }
            else -> emit("unknown run extra '$what'")
        }
    }

    // Single-thread executor: a fresh Thread per command let two Starts delivered close together race
    // each other's bring-up. Serializing commands makes the check-and-start atomic w.r.t. other commands.
    private val cmdExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "netprobe-cmd").apply { isDaemon = true }
    }
    /**
     * Bring the CarPlay screen up. Idempotent: `CarPlayActivity` is `singleTop` on its own task
     * affinity, so a repeat brings the existing instance forward instead of creating a second one
     * that would fight for :9001/:9002/:9003.
     *
     * FLAG_ACTIVITY_NEW_TASK is what makes that affinity take effect — affinity alone does nothing
     * without it, and both activities would stay in one task where MainActivity's launch clears
     * everything above it and kills the CarPlay screen.
     */
    private fun launchCarPlayUi() {
        sessionUp = true
        // Tell the AAOS media card a session exists. Deliberately NOT a flip to PLAYING: playback
        // state is whatever iOS reports in the first nowPlaying record, never inferred from a session
        // existing or from bytes on the audio seam — the phone may well hand us a paused player.
        wasidremin.gmccpa.av.CarPlayMediaBrowserService.onSessionUp()
        wasidremin.gmccpa.av.CarPlayActivity.nowPlaying.beginSession()
        // The supervisor sets the state word (via report -> Ui.setState). Setting it here too made
        // two writers race for one line, so the label flickered between whichever landed last.
        supervisor.onSessionUp()
        ui.setPairingCode("")
        startActivity(
            android.content.Intent(this, wasidremin.gmccpa.av.CarPlayActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /**
     * A top-bar tile tapped on the settings screen. The car's own apps launch straight from here;
     * the CarPlay tiles bring the CarPlay screen forward and ask it to run the action once the
     * picture is up (a settings screen cannot drive the phone's UI); the two app tiles just switch
     * tab. CarPlay tiles with no live session say so instead of silently doing nothing.
     */
    private fun handleBarTarget(t: BarTarget) {
        when (t) {
            BarTarget.AAOS_HOME -> wasidremin.gmccpa.av.VehicleLaunch.home(this)
            BarTarget.CHARGING -> wasidremin.gmccpa.av.VehicleLaunch.charging(this)
            BarTarget.AAOS_SETTINGS -> wasidremin.gmccpa.av.VehicleLaunch.settings(this)
            BarTarget.APP_SETTINGS -> ui.openTabFromScript(0)
            BarTarget.INSIGHTS -> ui.openTabFromScript(3)
            BarTarget.CP_HOME, BarTarget.CP_MAPS, BarTarget.CP_SPOTIFY, BarTarget.CP_NOW_PLAYING,
            BarTarget.CP_PHONE -> {
                val live = sessionUp && wasidremin.gmccpa.ocbm.AdapterSession.sessionUp
                if (!live) {
                    emit("topbar: ${t.name} needs a live CarPlay session — nothing sent")
                    android.widget.Toast.makeText(this, "Connect your iPhone to use ${t.description}",
                        android.widget.Toast.LENGTH_SHORT).show()
                    return
                }
                DisplayPrefs.holdLauncher = false
                ui.setReturnToCarPlay(false)
                startActivity(
                    Intent(this, wasidremin.gmccpa.av.CarPlayActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra(EXTRA_BAR_TARGET, t.name)
                )
            }
        }
    }

    /**
     * The phone's control connection went away — clean teardown or abrupt link loss, indistinguishable
     * from here.
     *
     * Without this the launcher screen kept claiming LIVE and [sessionUp] stayed true forever, so
     * [onResume] re-launched CarPlayActivity over a dead session: black screen, audio consumers bound
     * to a producer that had gone, and touches logged `sent=false`. Device-observed 2026-08-27.
     */
    private fun onCarPlaySessionDown() {
        sessionUp = false
        DisplayPrefs.holdLauncher = false
        ui.setReturnToCarPlay(false)
        ui.resetIntro()
        // Deliberately NOT SessionTrace.cancelAll here. The receiver's own per-generation
        // expectations (pair-verify, auth-setup) are dropped by the pump whose finally fired this;
        // the box-side expectations are about the OCBM link, which the phone leaving does not end,
        // and a blanket cancel would silence a genuine box fault in flight. A/V expectations that
        // are session-scoped belong to CarPlayActivity.onSessionEnded below, which owns that seam.
        // TAKE THE SCREEN DOWN WITH THE SESSION. This used to stop at the three lines below, none of
        // which the CarPlay screen can see — so a phone that went out of Wi-Fi range left its last
        // decoded frame frozen on the display over a dead session, swallowing touches, and the
        // returning phone could not rebuild it because startSession() guards on "already started".
        // Device-reported 2026-08-28. See CarPlayActivity.onSessionEnded.
        tearDownSessionConsumers("control connection went away")
        supervisor.onSessionDown()   // owns the state word and the grace window
    }

    /**
     * Everything that must go down WITH a CarPlay session, minus the supervisor. Shared by the
     * session-down above and by [stopEverything], so an operator stop does not leave the CarPlay
     * screen frozen on its last frame over a dead session.
     */
    private fun tearDownSessionConsumers(why: String) {
        wasidremin.gmccpa.av.CarPlayActivity.onSessionEnded(why)
        // The card must go idle with the session. This IS an inference we are entitled to make: the
        // phone never sends a final "stopped" record, it simply stops sending.
        wasidremin.gmccpa.av.CarPlayMediaBrowserService.onSessionDown()
        // Both vehicle levers are session-scoped — the receiver refuses them with no event channel —
        // so drop the sent-state here and let onSessionUp push them fresh.
        vehicle.onSessionDown()
        ui.setPairingCode("")
    }

    /**
     * Bring CarPlay back when the user returns to the app mid-session.
     *
     * Leaving the app (to check a permission, take a call, glance at settings) DESTROYS
     * CarPlayActivity — `dumpsys activity` shows the task back at `sz=1` with only MainActivity in
     * history. Audio keeps playing because the seams and AacPlayer deliberately outlive the Surface,
     * so the session looks alive while the screen stays black. Nothing recovers on its own:
     * `onSessionUp` fires only when a NEW native core is installed, and the existing session is still
     * perfectly healthy, so it never fires again. The video seam just sits there logging
     * "connected with no Surface — holding open, discarding until one returns" forever.
     *
     * Re-launching is safe and cheap: CarPlayActivity guards its own start ("session already
     * started"), and `attachRenderer` drops any open :9001 socket so the producer re-dials and sends
     * a fresh IDR — which is exactly what a resumed screen needs.
     */
    /** One prompt per process. A denial must not re-open the dialog on every return to the launcher. */
    private var micAsked = false

    /**
     * T27: while a connect is under way and this screen is in front, look every 3 s for an overdue step and say
     * so on the startup screen. The log line names the step and the wait, once per step.
     */
    private var stallLogged: String? = null
    private val stallTick = object : Runnable {
        override fun run() {
            val s = wasidremin.gmccpa.ocbm.StartupClock.stall()
            if (s != null && s.after != stallLogged) {
                stallLogged = s.after
                ProbeLog.sub("startup").w("startup: stalled after ${s.after} for ${s.waitedS} s; told the driver")
            }
            if (s == null) stallLogged = null
            if (::ui.isInitialized) ui.noteStall(s?.text)
            window.decorView.postDelayed(this, 3_000)
        }
    }

    /** T44: the car's own figures on the startup screen, while it is the one in front. */
    private val factsTick = object : Runnable {
        override fun run() {
            if (::ui.isInitialized) ui.refreshFacts()
            window.decorView.postDelayed(this, 1_000)
        }
    }

    override fun onPause() {
        super.onPause()
        window.decorView.removeCallbacks(stallTick)
        window.decorView.removeCallbacks(factsTick)
    }

    override fun onResume() {
        super.onResume()
        window.decorView.removeCallbacks(stallTick)
        window.decorView.postDelayed(stallTick, 3_000)
        window.decorView.removeCallbacks(factsTick)
        window.decorView.post(factsTick)
        if (::ui.isInitialized) {
            ui.onActivityResume()
            // Back from Files after installing the bridge.
            refreshBridge()
        }
        // Play does not grant RECORD_AUDIO. The session service stays up without it; the mic does not.
        // Ask while this screen is in front, before CarPlayActivity covers it.
        if (!micAsked &&
            checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            micAsked = true
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 1)
        }
        // CarPlay rides the adapter: `AdapterSession.sessionUp` is its liveness, the same check
        // autoStart uses. Without it, opening settings from the picture took onResume down the stale
        // branch and tore the live session down. The choice itself is [resumeCarPlay].
        val pictureLive = wasidremin.gmccpa.ocbm.AdapterSession.sessionUp
        when (resumeCarPlay(sessionUp, pictureLive, DisplayPrefs.holdLauncher)) {
            ResumeCarPlay.STAY_ON_SETTINGS -> {
                emit("session still live — staying on settings")
                ui.concealIntro()
                ui.setReturnToCarPlay(true)
            }
            ResumeCarPlay.RESTORE -> {
                ui.concealIntro()
                emit("session still live — restoring the CarPlay screen")
                launchCarPlayUi()
            }
            ResumeCarPlay.CLEAR_STALE -> {
                emit("stale sessionUp with no live control connection — clearing instead of restoring")
                onCarPlaySessionDown()
            }
            ResumeCarPlay.NONE -> Unit
        }
        maybeRelinkOnResume()
    }

    /**
     * Warm-start relink (2026-10-15 pid 4683): remote warm-up powers the USB bus while the
     * display is off — the permission dialog is deferred, the claim loop aborts after 10 min,
     * and opening the app only resumes this Activity, so dispatchIntent/autoStart never re-run
     * and the app sat FAILED with the adapter on the bus until Restart Session was pressed.
     *
     * Relinks only when stuck: the board still reads USB_CLAIM FAILED from the aborted attempt
     * (an explicit Stop resets the board, so it is never mistaken for a fault), no bring-up is
     * running, and the adapter is actually on the bus (otherwise this would queue a ten-minute
     * absent-wait behind nothing). The reclaim's own guards + 20 s debounce make repeats safe.
     */
    private fun maybeRelinkOnResume() {
        if (ocbmProbe?.linkAttemptInFlight == true) return
        if (!SessionTrace.Board.isFailed(wasidremin.gmccpa.ocbm.OcbmBoard.USB_CLAIM)) return
        val usb = getSystemService(USB_SERVICE) as UsbManager
        val present = usb.deviceList.values.any {
            it.vendorId == wasidremin.gmccpa.ocbm.UsbBulkTransport.VID_CARLINKIT &&
                it.productId == wasidremin.gmccpa.ocbm.UsbBulkTransport.PID_OCBM
        }
        if (!present) return
        emit("resume with a failed claim and the adapter on the bus — reclaiming")
        reclaimDeadLink()
    }

    /** Returns false when the command was dropped, so a caller holding state for it can release it. */
    private fun runAsync(block: () -> Unit): Boolean {
        try {
            cmdExecutor.execute {
                try { block() } catch (t: Throwable) { emit("!! run aborted: ${t.javaClass.simpleName}: ${t.message}") }
            }
            return true
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // onDestroy shut the executor down. Anything submitted after that comes from a callback
            // still holding this dead Activity, and dropping it is the point — but it must not throw
            // back into whichever box or receiver thread made the call.
            emit("command dropped — the Activity that owned it is gone")
            return false
        }
    }

    /** All probe output goes through ProbeLog, which owns the single NETPROBE logcat tag. */
    private fun emit(line: String) = ProbeLog.raw(line)

    /** The adapter session's callbacks, pointed at this Activity generation. */
    private fun bindAdapterSession() {
        wasidremin.gmccpa.ocbm.AdapterSession.onKeyed = { launchCarPlayUi(); vehicle.onSessionUp() }
        wasidremin.gmccpa.ocbm.AdapterSession.onRetired = { onCarPlaySessionDown() }
        wasidremin.gmccpa.av.HevcRenderer.onFirstFrameMissing = {
            supervisor.verifySession("no picture ${wasidremin.gmccpa.av.HevcRenderer.FIRST_FRAME_MS / 1000}s after the video connected")
        }
    }

    /**
     * Re-point the process-scoped session objects at THIS Activity generation.
     *
     * AAOS destroys this Activity while the process lives — the note in [onDestroy] records three
     * generations observed in one process — and the session objects deliberately survive that. Their
     * callbacks capture `supervisor` and `ui`, so without this a resurrected Activity would show an
     * idle launcher while the previous generation's dead supervisor was still being driven.
     */
    private fun rebindSessionCallbacks() {
        // This generation's watcher is still a fresh lazy instance
        // (the previous onDestroy disconnected its Car), and the ticker has to be up either way.
        startSessionServices()
        if (SessionHolder.ocbmProbe != null) ocbm()   // ocbm() rebinds the probe's six observers
        bindAdapterSession()
        // A session that came up under an earlier settings screen is this one's too ([adoptsSession]).
        val adopted = adoptsSession(sessionUp, wasidremin.gmccpa.ocbm.AdapterSession.sessionUp)
        if (adopted != sessionUp) emit("settings screen made while a CarPlay session runs — taking it as running")
        sessionUp = adopted
    }

    /**
     * `uiMode` is in this activity's `configChanges`, so a day/night toggle arrives here rather than
     * recreating the activity — the same precondition `carlink_native` relies on for its Compose
     * `isSystemInDarkTheme()` path. Do not remove `uiMode` from the manifest entry.
     */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        vehicle.onConfigurationChanged(newConfig)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) DisplayPrefs.applyWindow(this)
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (wasidremin.gmccpa.av.WheelCall.onKey(event, "the settings screen")) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        emit("settings screen destroyed — ${destroyReason(isFinishing, isChangingConfigurations, changingConfigurations)}")
        runCatching { vehicle.stop() }
        // The supervisor owns a scheduler thread and the pending timers on it; both must go with the
        // Activity or a destroyed instance keeps driving phase transitions into a dead Ui.
        supervisor.stop()
        // Same argument, one executor down: this is created per Activity and was never shut down, so
        // each generation left a live `netprobe-cmd` thread pinning its dead Activity through the
        // `emit` closures still queued on it. Three were observed alive in one process.
        cmdExecutor.shutdown()
        super.onDestroy()
    }
    // ---- capture control -------------------------------------------------------------------------

    /**
     * Export the rotated capture files as one artifact. Redacted by default — an export lands on a
     * removable stick and leaves the vehicle, and a whole-OS capture from this unit contains the
     * adapter's Wi-Fi passphrase, the phone's BR/EDR MAC and the VIN. [LogExport] walks its own fallback
     * ladder (SAF, then a mounted USB volume, then MediaStore, then a no-op that reports the path),
     * so this does not care whether AAOS ships a document picker.
     */
    private fun exportLogs(redact: Boolean) {
        emit(if (redact) ">>> exporting logs (redacted)" else ">>> exporting logs (RAW - unredacted)")
        LogExport.export(this, this, LogExport.Options(redact = redact)) { r ->
            // emit() is ProbeLog only, so the result always reaches the log. The UI update is
            // best-effort: LogExport keys its pending callback by request code alone, so if AAOS
            // recreated this Activity while the picker was in front, the closure that runs belongs
            // to the destroyed instance. Writing to its views would be a silent no-op at best.
            r.onSuccess {
                emit("export OK via ${it.rung}: ${it.destination} (${it.bytesWritten} B, ${it.filesIncluded} files)")
                if (it.redactionCounts.isNotEmpty()) emit("redactions: ${it.redactionCounts}")
                if (uiAlive()) ui.setDetail("logs exported to ${it.destination}")
            }.onFailure {
                emit("export FAILED: ${it.message}")
                if (uiAlive()) ui.setDetail("log export failed: ${it.message}")
            }
        }
    }

    /**
     * Upload a redacted snapshot to the shared Cloud Bridge log receiver.
     *
     * The range comes from the Logs page's selector ([wasidremin.gmccpa.upload.UploadCenter.logWindow])
     * and defaults to the last hour — whole-OS capture is ~227 MB/h, so the default must be the
     * shortest useful range rather than everything on disk. The chosen range is logged with the
     * result so an upload artifact can be told apart from a later one.
     */
    private fun deferLogs(window: wasidremin.gmccpa.logging.UploadWindow, why: String = "The logs go by themselves the next time the car is on Wi-Fi.") {
        wasidremin.gmccpa.upload.LogsOnWifi.defer(this, window)
        ui.setUploadLogsState(wasidremin.gmccpa.upload.UploadState.Idle)
        ui.setDetail(why)
        ui.refreshUploadQueueRow()
    }

    private fun uploadLogs(confirmed: Boolean = false, onWifiOnly: Boolean = false) {
        val window = wasidremin.gmccpa.upload.UploadCenter.logWindow(this)
        if (onWifiOnly) { deferLogs(window); return }
        val meter = wasidremin.gmccpa.upload.DataMeter
        meter.waitReason(meter.link(this), meter.wifiOnly(this))?.let { deferLogs(window, it); return }
        if (confirmed) { sendLogs(window); return }
        // Measure first. The car's data is a monthly allowance and a whole-OS capture is large, so
        // a big upload says what it will cost and waits for a yes; a small one just goes.
        ui.setDetail("measuring ${window.phrase} of logs…")
        ui.setUploadLogsState(wasidremin.gmccpa.upload.UploadState.Preparing)
        LogExport.estimate(this, window) { est ->
            if (!uiAlive()) return@estimate
            val meter = wasidremin.gmccpa.upload.DataMeter
            val size = "about ${meter.formatMb(est.wireBytes)} (${meter.formatMb(est.rawBytes)} of logs, compressed)"
            emit("log upload estimate: range=${window.label} raw=${est.rawBytes}B wire~${est.wireBytes}B confirm=${est.needsConfirm}")
            if (!est.needsConfirm) { sendLogs(window); return@estimate }
            val cancelled = {
                ui.setUploadLogsState(wasidremin.gmccpa.upload.UploadState.Idle)
                ui.setDetail("log upload cancelled")
            }
            if (meter.onWifi(this)) {
                EqDialog.confirm(
                    this, "Upload ${window.phrase}?",
                    "This sends $size over Wi-Fi, which does not count against the car's data.",
                    "Upload", false, onCancel = cancelled,
                ) { sendLogs(window) }
            } else {
                // Off Wi-Fi the default is to wait: this much is a real share of a month's car data.
                EqDialog.confirm(
                    this, "Upload ${window.phrase}?",
                    "This is $size. It can wait and go out by itself the next time the car is on " +
                        "Wi-Fi, or go now over the car's data connection.",
                    "Send on Wi-Fi", false, onCancel = cancelled,
                    alternateLabel = "Send now", onAlternate = { sendLogs(window) },
                ) { deferLogs(window) }
            }
        }
    }

    private fun sendLogs(window: wasidremin.gmccpa.logging.UploadWindow) {
        val waiting = wasidremin.gmccpa.upload.LogsOnWifi
        if (!waiting.beginManual()) {
            ui.setDetail("The logs that were waiting for Wi-Fi are being sent now.")
            ui.setUploadLogsState(wasidremin.gmccpa.upload.UploadState.Idle)
            return
        }
        val sentRequest = wasidremin.gmccpa.upload.LogsOnWifi.Request(window, System.currentTimeMillis())
        val base = wasidremin.gmccpa.upload.UploadCenter.baseUrl(this)
        emit(">>> uploading logs (always redacted, range=${window.label}) to $base/logs")
        ui.setDetail("uploading ${window.phrase} of redacted logs…")
        ui.setUploadLogsState(wasidremin.gmccpa.upload.UploadState.Preparing)
        LogExport.upload(
            this,
            window = window,
            onState = { st -> if (uiAlive()) ui.setUploadLogsState(st) },
        ) { result ->
            waiting.endManual(this, sentRequest, result.isSuccess)
            result.onSuccess {
                val older = if (it.skippedLines > 0) ", ${it.skippedLines} older lines not sent" else ""
                val sent = wasidremin.gmccpa.upload.DataMeter.formatMb(it.wireBytes)
                emit("upload OK: ${it.lines} lines in ${it.batches} batches, $sent sent (${it.window.label}$older) -> ${it.endpoint}")
                if (uiAlive()) {
                    ui.setDetail("uploaded ${it.lines} redacted log lines (${it.window.label}, $sent)")
                    ui.refreshUploadQueueRow()
                }
            }.onFailure {
                emit("upload FAILED: ${it.message}")
                if (uiAlive()) {
                    ui.setDetail("Log upload failed (${it.javaClass.simpleName}). It goes again by itself the next time the car is on Wi-Fi.")
                    ui.refreshUploadQueueRow()
                }
            }
        }
    }

    /** False once this Activity instance is gone, so a late async callback cannot write to its views. */
    private fun uiAlive(): Boolean = !isFinishing && !isDestroyed

    /** Persist the scope and restart capture so it takes effect now rather than at the next boot. */
    private fun setCaptureScope(scope: LogCapture.Scope) {
        CapturePrefs.setScope(this, scope)
        LogCapture.stop()
        val ok = LogCapture.start(this, CapturePrefs.config(this))
        // Print ONLY what is known synchronously. `effectiveScope` and `readLogsGranted` are both
        // resolved later on the pump thread, so sampling status() here read the pre-resolution
        // defaults and printed them as fact - on hardware, `effective=WHOLE_OS read_logs=false` when
        // the truth was OWN_PROCESS/true, both inverted, which then misled an audit. The authoritative
        // line and the degraded-path hints come from the pump itself.
        emit("capture scope=$scope start=$ok (effective scope + read_logs resolve on the pump thread; see [logcap])")
        ui.setDetail("capture: $scope")
        ui.setLogStatus("capture: $scope")
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (LogExport.onActivityResult(requestCode, resultCode, data)) return
        super.onActivityResult(requestCode, resultCode, data)
    }

}

/**
 * PROCESS-scoped owner of what must outlive any single Activity: the OCBM probe and its settle state.
 *
 * They used to be MainActivity instance fields. AAOS destroys the backgrounded launcher while the
 * process lives (CarPlayActivity runs on its own `taskAffinity`, so the launcher spends the whole
 * session in the background), and `onDestroy` stopped only the supervisor and the command executor
 * — so the OCBM probe was left running and UNREACHABLE, and the next `onCreate` built a duplicate
 * that fought the orphan for the USB interface claim.
 *
 * Holding them here makes "is a session already up?" a question about the PROCESS, which is what it
 * always was. The Activity re-attaches its callbacks on create (see `rebindSessionCallbacks`)
 * instead of constructing rivals. Nothing here holds an Activity context: `OcbmProbe` keeps only
 * `applicationContext`.
 */
object SessionHolder {
    @Volatile var ocbmProbe: wasidremin.gmccpa.ocbm.OcbmProbe? = null
    /**
     * `elapsedRealtime` of the last `OcbmProbe.stop()` this process made, or 0. Process-scoped like the
     * probe it describes, because the settle it feeds (`MainActivity.restartSession`) is about the
     * BOX's teardown clock, which does not restart when the Activity does.
     */
    @Volatile var lastProbeStopAt = 0L
    /**
     * The Stop button was pressed and its `stopEverything` has not yet run. Read by `autoStart` and by
     * the restart's settle so a bring-up queued AHEAD of the stop yields to it instead of parking the
     * command executor in a ten-minute `awaitClaimable` the stop cannot reach (`claimAbort` is reset
     * on entry to that wait, and during the restart settle there is no probe to abort at all).
     * Consumed — cleared — by `stopEverything`, whatever the outcome of the teardown.
     */
    @Volatile var stopRequested = false
}
