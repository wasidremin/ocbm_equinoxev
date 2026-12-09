package wasidremin.gmccpa.av

import android.os.Handler
import android.os.Looper
import wasidremin.gmccpa.ActiveSet

/**
 * The car's microphone is open for CarPlay (Siri, a call): [MicUplink] has a recorder running. For
 * the top bar's green microphone (owner, 2026-12-09): Android's own privacy indicator for the same
 * recording sits at the far bottom right of the screen, GM's place for it, which the app cannot move;
 * this repeats it at the top, beside the Wi-Fi icon. It reflects this app's recordings only, so GM's
 * own voice features light only GM's indicator.
 *
 * Capture threads report; listeners hear on the main thread.
 */
object CarMic {
    private val main by lazy { Handler(Looper.getMainLooper()) }
    /**
     * Keyed by the capture thread's id, unique for the process: capture numbers restart with each
     * [MicUplink], and a stuck recorder can outlive the one that started it. Main thread only.
     */
    private val captures = ActiveSet<Long>()
    private val listeners = ArrayList<(Boolean) -> Unit>()

    /** On a capture thread: its recorder is recording. */
    fun opened() { val t = Thread.currentThread().id; main.post { if (captures.add(t)) tell() } }

    /** On a capture thread: it has stopped, or never got a recorder. */
    fun closed() { val t = Thread.currentThread().id; main.post { if (captures.remove(t)) tell() } }

    /** Main thread. [l] hears the state now and at every change until [unwatch]. */
    fun watch(l: (Boolean) -> Unit) { listeners += l; l(captures.any) }

    /** Main thread. */
    fun unwatch(l: (Boolean) -> Unit) { listeners -= l }

    private fun tell() { for (l in listeners.toList()) l(captures.any) }
}
