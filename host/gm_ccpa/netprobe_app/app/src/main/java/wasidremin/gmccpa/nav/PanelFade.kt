package wasidremin.gmccpa.nav

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.os.SystemClock
import android.view.View

/** One of the driver display's cards, as [PanelFade] moves it. */
interface PanelCard {
    /** Something of it is on the display now. */
    val showing: Boolean
    /** Read what it shows again and draw it at its place now. */
    fun refreshNow()
}

/**
 * Passes the driver display's bottom-right panel from one card to another when it is left to the app
 * ([ClusterLayout.look]): the cards that move fade out where they are, change places unseen, and fade
 * in. The panel itself stays black throughout, so it does not blink to the map between two cards.
 * Main thread only.
 */
class PanelFade(private val ctx: Context, private val cards: Map<ClusterLayout.Slot, View>) {
    /** The panel's black alone, under the cards; added to the window below them. */
    val base = object : View(ctx) {
        override fun onDraw(canvas: Canvas) {
            if (width == 0 || height == 0) return
            CardParts.dockPanel(canvas, ClusterLayout.panelBox(context, width, height), width.toFloat(), height.toFloat())
        }
    }.apply { visibility = View.GONE }

    private var running: ValueAnimator? = null
    private var to: ClusterLayout.Slot? = null
    private var leaving: Set<View> = emptySet()

    /**
     * Asked by each card before it reads its own state: starts a change that is due. True while [card]
     * is fading out, when it must keep what it was showing: a call must not flash in the place it leaves.
     */
    fun look(card: View): Boolean {
        val want = ClusterLayout.look(SystemClock.elapsedRealtime())
        when {
            want == null -> running?.end()
            !ClusterLayout.panelKnown -> { running?.end(); ClusterLayout.settle(want.slot) }
            want.slot != (if (running != null) to else ClusterLayout.docked) -> start(want.slot)
        }
        return card in leaving
    }

    private fun start(target: ClusterLayout.Slot?) {
        running?.end()
        val from = ClusterLayout.docked
        if (from == target) return
        val views = ClusterLayout.moved(from, target).mapNotNull { cards[it] }.toSet()
        // A card with nothing on the display yet has nothing to fade out: it only comes in.
        for (v in views) if ((v as PanelCard).showing.not()) v.alpha = 0f
        val had = views.associateWith { it.alpha }
        to = target
        leaving = views
        val panelWasUp = (cards[from] as? PanelCard)?.showing == true
        base.alpha = 1f
        base.visibility = if (panelWasUp) View.VISIBLE else View.GONE
        base.invalidate()
        fun swap() {
            if (leaving.isEmpty()) return
            leaving = emptySet()
            ClusterLayout.settle(target)
            views.forEach { (it as PanelCard).refreshNow() }
        }
        running = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = FADE_MS
            addUpdateListener { a ->
                val t = a.animatedValue as Float
                if (t < SWAP_AT) had.forEach { (v, a0) -> v.alpha = a0 * (1f - t / SWAP_AT) }
                else {
                    swap()
                    val back = (t - SWAP_AT) / (1f - SWAP_AT)
                    views.forEach { it.alpha = back }
                    // Nothing came to the panel: its black goes with the fade.
                    if ((cards[target] as? PanelCard)?.showing != true) base.alpha = 1f - back
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    swap()
                    views.forEach { it.alpha = 1f }
                    base.visibility = View.GONE
                    running = null
                }
            })
            start()
        }
    }

    /** The window is going: whatever is under way is over. */
    fun stop() { running?.end() }

    private companion object {
        const val FADE_MS = 420L
        /** The share of the fade spent going out. */
        const val SWAP_AT = 0.4f
    }
}
