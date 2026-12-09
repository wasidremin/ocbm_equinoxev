package wasidremin.gmccpa

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.format.DateFormat
import android.view.MotionEvent
import android.view.View
import java.util.Date

/**
 * The custom top bar, drawn in code. Framework-only.
 *
 * Left: ten CarPlay-style app tiles ([BarTarget]) in two families — our app first (CarPlay
 * home / maps / Spotify / Now Playing / phone, then this app's settings and EV insights), then a divider, then
 * the car's own apps (home, charging, settings), each flagged with a small corner car badge.
 * Sized by [DisplayGeometry.topBarTiles] to nearly the full bar height, with an extra gap
 * ([GROUP_GAP_FRAC]) holding the divider between the families. Left-justified.
 *
 * The right cluster is modelled on the car's own bar (measured from a photo):
 *  - Right cluster: profile initial in a dark circle, bell, "5G" over signal bars, a green
 *    microphone while CarPlay has the car's mic open ([wasidremin.gmccpa.av.CarMic]), a Wi-Fi fan
 *    while the car is on Wi-Fi, small pin, clock, outside temperature. Smaller than the tiles, centred vertically, and right-justified
 *    flush to the picture's right edge (the live right inset).
 *
 * Panel shape comes from the driver's eight-point [outline] when one is saved: tiles shrink only
 * where the traced top edge dips into them, and the clock/temperature go as far right as the
 * traced right edge allows at the bar's height. With no outline the bar is laid out flat. The top
 * cutout `Rect(0,0-2629,167)` was once read as a diagonal wedge of missing glass ([slopeM]); the
 * owner, in the car on 2026-10-23, saw the bar fully visible across its width — that "slope" was
 * only shrinking the tiles and pulling the clock/temp back to x~1700. [slopeM] is still received
 * and logged but no longer shapes layout.
 *  - Background: near-black navy, faint top-to-bottom gradient; a thin blue hairline at the bottom.
 *
 * Tiles are tappable and call [onButton]. The right cluster is display only.
 * Everything scales from the view height, so one height value sets the whole bar.
 */
class GmTopBarView(ctx: Context) : View(ctx) {

    var onButton: ((BarTarget) -> Unit)? = null
    var profileInitial: String = "J"
        set(v) { field = v; invalidate() }
    /** Outside temperature already in the user's units, e.g. "68°". Null hides it. */
    var temperature: String? = null
        set(v) { field = v; invalidate() }
    /** 0..4 bars, or -1 to hide the 5G/signal block. */
    var signalBars: Int = -1
        set(v) { field = v; invalidate() }
    var networkLabel: String = "5G"
        set(v) { field = v; invalidate() }
    /** The car is on Wi-Fi, home or the phone's hotspot: the Wi-Fi fan, left of the pin. */
    var onWifi: Boolean = false
        set(v) { if (field != v) { field = v; invalidate() } }
    /**
     * CarPlay has the car's mic open ([wasidremin.gmccpa.av.CarMic]): a green microphone, left of the
     * Wi-Fi fan, so the clock and the icons right of it keep their places as it comes and goes
     * (unless the cluster has to shrink to fit).
     */
    var onMic: Boolean = false
        set(v) { if (field != v) { field = v; invalidate() } }
    /** Which tile to ring, or null. */
    var selected: BarTarget? = null
        set(v) { field = v; invalidate() }

    /** The line being sung ([wasidremin.gmccpa.lyrics.BarLyrics]), drawn in the free middle; null draws nothing. */
    var lyricLine: String? = null
        set(v) { if (field != v) { field = v; invalidate() } }

    /** The current album art for the Now Playing tile ([BarArtwork]); null draws the glyph. */
    var nowPlayingArt: android.graphics.Bitmap? = null
        set(v) { if (field !== v) { field = v; invalidate() } }
    /**
     * Window pixels of display cutout hiding the bar's right end (live
     * `displayCutout.safeInsetRight`; 285 on the Equinox EV). The bar background still spans
     * the full width, but the right cluster starts this far left of the historical end margin
     * so the clock + temperature — the rightmost items — land on glass instead of under the
     * cutout. Zero keeps the historical right-aligned layout.
     */
    var rightInsetPx: Int = 0
        set(v) { field = v.coerceAtLeast(0); invalidate() }
    /**
     * Slope inferred from the top cutout's bounding rect (0.06352 on the Equinox EV). Kept for
     * the geometry log only: the in-car view refuted it as missing glass, so layout ignores it.
     */
    var slopeM: Float = 0f
        set(v) { field = v.coerceAtLeast(0f); invalidate() }
    /** The traced visible glass in WINDOW pixels ([ScribbleActivity]), or null for a flat layout. */
    var outline: GlassOutline? = null
        set(v) { if (field != v) { field = v; invalidate() } }
    private val loc = IntArray(2)

    // Colours sampled from the photo.
    private val bgTop = 0xFF0B1220.toInt()
    private val bgBottom = 0xFF060A14.toInt()
    private val iconCol = 0xFFC3CCDB.toInt()     // pale blue-white outline
    private val textCol = 0xFFE9EDF4.toInt()
    private val hairline = 0xFF2E6BD8.toInt()     // bottom divider
    private val avatarFill = 0xFF2A2F3A.toInt()
    private val micGreen = 0xFF3DDC84.toInt()     // the green of Android's microphone indicator

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.LEFT
    }
    private val bg = Paint()
    private val path = Path()
    private val r = RectF()
    private val hitRects = Array(BarTarget.values().size) { RectF() }
    private val glyphs = BarGlyphs()

    private val tick = object : Runnable {
        override fun run() { invalidate(); postDelayed(this, 15_000) }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow(); post(tick); BarArtwork.attach(this); wasidremin.gmccpa.lyrics.BarLyrics.attach(this)
    }
    override fun onDetachedFromWindow() {
        removeCallbacks(tick); BarArtwork.detach(this); wasidremin.gmccpa.lyrics.BarLyrics.detach(this); super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        bg.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), bgTop, bgBottom, Shader.TileMode.CLAMP)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        c.drawRect(0f, 0f, w, h, bg)

        // Bottom hairline, fading out at both ends like the car's.
        fill.shader = LinearGradient(0f, 0f, w, 0f,
            intArrayOf(Color.TRANSPARENT, hairline, hairline, Color.TRANSPARENT),
            floatArrayOf(0f, 0.04f, 0.96f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, h - h * 0.025f, w, h, fill)
        fill.shader = null

        // ---- right cluster measurements (needed first: they bound the tile row) ----
        val margin = h * 0.05f               // glass to spare above content and below it
        val clock = DateFormat.getTimeFormat(context).format(Date())
        val baseText = h * 0.24f
        val baseSmall = h * 0.24f
        val baseAvatarR = h * 0.14f
        val baseSignalW = h * 0.28f
        val contentH = maxOf(baseSmall, baseAvatarR * 2f, baseText)
        text.textSize = baseText
        var natural = text.measureText(clock) + h * 0.30f +
            baseSmall + h * 0.22f +
            baseSmall + h * 0.28f +
            baseAvatarR * 2f
        temperature?.let { natural += text.measureText(it) + h * 0.30f }
        if (signalBars >= 0) natural += baseSignalW + h * 0.26f
        if (onWifi) natural += baseSmall + h * 0.22f
        if (onMic) natural += baseSmall + h * 0.22f

        // ---- traced glass, in bar coordinates ----
        val glass = outline
        getLocationInWindow(loc)
        val ox = loc[0].toFloat()
        val oy = loc[1].toFloat()
        val topClear: ((Float, Float) -> Float)? = glass?.let { g -> { a, b -> g.topClearance(a + ox, b + ox) - oy } }
        // The cluster is bottom-justified (the owner's call: the glass top dips toward the right,
        // and the bottom rows reach furthest into that corner). With an outline it ends where its
        // contentH-tall block is still fully on glass, failing that at the traced right edge with
        // the fit scale shrinking it; without one, at the live right inset (picture's right edge).
        val clusterMid = h - margin - contentH / 2f
        val clusterInset = if (glass == null) rightInsetPx else {
            val y0 = clusterMid - contentH / 2f + oy
            val y1 = clusterMid + contentH / 2f + oy
            var glassRight = glass.blockRightEdge(y0, y1, natural, ox) - ox
            if (glassRight <= 0f) glassRight = glass.rightLimit(y0, y1) - ox
            (w - glassRight).toInt().coerceAtLeast(0)
        }

        // ---- left tiles ----
        // One level row of CarPlay-style tiles, left-justified at nearly the full bar height
        // (maxFrac) for a large touch target, shrunk only where the traced top edge dips into
        // the row (see the class doc). If the right cluster would be crushed below 80% of its
        // natural width the tiles shrink a little.
        val targets = BarTarget.values()
        val breakAfter = targets.indexOfFirst { it.group == BarGroup.CAR }.let { if (it < 0) 0 else it }
        val tileMargin = h * 0.03f
        val endIndent = h * CLUSTER_END_INDENT_FRAC
        val row = DisplayGeometry.topBarTiles(
            barHeight = h, slopeM = 0f, count = targets.size, x0 = h * 0.36f, margin = tileMargin,
            gapFrac = 0.18f, maxFrac = 0.90f, breakAfter = breakAfter, groupGapFrac = GROUP_GAP_FRAC,
            topClear = topClear,
            rightClusterRoom = { end ->
                DisplayGeometry.topBarLayout(w, h, clusterInset, 0f, contentH, margin, end, natural,
                    endIndent = endIndent).rightScale
            })
        for ((i, t) in targets.withIndex()) {
            val tx = row.tileLeft(i)
            hitRects[i].set(tx - (row.pitch - row.size) / 2f, 0f, tx + row.size + (row.pitch - row.size) / 2f, h)
            glyphs.drawTile(c, t, tx, row.top, row.size, selected = t == selected, badge = t.group == BarGroup.CAR,
                art = if (t == BarTarget.CP_NOW_PLAYING) nowPlayingArt else null)
        }
        // Car-vs-ours divider, in the extra gap between the two tile families.
        if (row.dividerX > 0f) {
            val dh = row.size * 0.62f
            val dw = (row.size * 0.045f).coerceAtLeast(2f)
            val top = row.top + (row.size - dh) / 2f
            fill.color = hairline
            r.set(row.dividerX - dw / 2f, top, row.dividerX + dw / 2f, top + dh)
            c.drawRoundRect(r, dw / 2f, dw / 2f, fill)
        }

        // ---- right cluster: right-justified flush to visible glass, never overlapping left ----
        // Solved per frame — see DisplayGeometry.topBarLayout. The temperature ends just inside
        // the traced right edge (or the picture's right edge, untraced); the middle gap absorbs everything
        // else, with a minimum held sacred so the groups never touch: when the slot is tight the
        // cluster shrinks rather than closing the gap.
        val layout = DisplayGeometry.topBarLayout(
            w, h, clusterInset, 0f, contentH, margin, row.end, natural, endIndent = endIndent)
        val edge = layout.rightEdge
        val fit = layout.rightScale
        var clusterLeft = edge
        if (fit > 0f) {
            val ts = baseText * fit
            val small = baseSmall * fit
            // Shrunk content stays sitting on the same bottom line.
            val mid = h - margin - contentH * fit / 2f
            text.textSize = ts
            text.color = textCol
            var x = edge
            temperature?.let { t ->
                x -= text.measureText(t)
                c.drawText(t, x, mid + ts * 0.36f, text)
                x -= h * 0.30f * fit
            }
            x -= text.measureText(clock)
            c.drawText(clock, x, mid + ts * 0.36f, text)
            x -= h * 0.30f * fit

            stroke.color = iconCol; fill.color = iconCol
            stroke.strokeWidth = h * 0.022f * fit
            drawPin(c, x - small / 2, mid, small, filled = false)
            x -= small + h * 0.22f * fit

            if (onWifi) {
                drawWifi(c, x - small / 2, mid, small)
                x -= small + h * 0.22f * fit
            }

            if (onMic) {
                drawMic(c, x - small / 2, mid, small)
                x -= small + h * 0.22f * fit
                stroke.color = iconCol; fill.color = iconCol
            }

            if (signalBars >= 0) {
                val blockW = baseSignalW * fit
                text.textSize = h * 0.12f * fit
                text.color = iconCol
                c.drawText(networkLabel, x - blockW, mid + text.textSize * 0.3f, text)
                val barW = blockW / 5.5f
                for (k in 0 until 4) {
                    fill.color = if (k < signalBars) iconCol else 0x55C3CCDB
                    val bx = x - blockW + k * barW * 1.35f
                    c.drawRect(bx, mid + h * 0.03f * fit, bx + barW, mid + h * 0.08f * fit, fill)
                }
                x -= blockW + h * 0.26f * fit
            }

            stroke.color = iconCol
            drawBell(c, x - small / 2, mid, small)
            x -= small + h * 0.28f * fit

            val ar = baseAvatarR * fit
            fill.color = avatarFill
            c.drawCircle(x - ar, mid, ar, fill)
            text.textSize = h * 0.18f * fit
            text.color = textCol
            text.textAlign = Paint.Align.CENTER
            c.drawText(profileInitial, x - ar, mid + text.textSize * 0.36f, text)
            text.textAlign = Paint.Align.LEFT
            clusterLeft = x - ar * 2f
        }
        lyricLine?.let { drawLyric(c, it, row.end + h * 0.6f, clusterLeft - h * 0.6f, h) }
    }

    /** One lyric line, centred between the tiles and the right cluster, shrunk then elided to fit. */
    private fun drawLyric(c: Canvas, line: String, left: Float, right: Float, h: Float) {
        val room = right - left
        if (room < h * 2f) return
        text.color = textCol
        text.textSize = h * 0.26f
        val natural = text.measureText(line)
        if (natural > room) text.textSize = (h * 0.26f * room / natural).coerceAtLeast(h * 0.18f)
        val shown = android.text.TextUtils.ellipsize(line, android.text.TextPaint(text), room, android.text.TextUtils.TruncateAt.END).toString()
        val x = left + (room - text.measureText(shown)) / 2f
        c.drawText(shown, x, h / 2f + text.textSize * 0.36f, text)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_UP) {
            for ((i, rect) in hitRects.withIndex()) {
                if (rect.contains(e.x, e.y)) { onButton?.invoke(BarTarget.values()[i]); performClick(); break }
            }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    // ---------------------------------------------------------------- icons

    /** Map pin. Filled with a cut-out dot for the bar button; outline for the small status pin. */
    private fun drawPin(c: Canvas, cx: Float, cy: Float, s: Float, filled: Boolean) {
        val rad = s * 0.34f
        val top = cy - s * 0.12f
        path.reset()
        path.addCircle(cx, top, rad, Path.Direction.CW)
        path.moveTo(cx - rad * 0.86f, top + rad * 0.5f)
        path.lineTo(cx, cy + s * 0.50f)
        path.lineTo(cx + rad * 0.86f, top + rad * 0.5f)
        if (filled) {
            c.drawPath(path, fill)
            val old = fill.color
            fill.color = bgTop
            c.drawCircle(cx, top, rad * 0.40f, fill)
            fill.color = old
        } else {
            c.drawCircle(cx, top, rad, stroke)
            c.drawLine(cx - rad * 0.86f, top + rad * 0.5f, cx, cy + s * 0.50f, stroke)
            c.drawLine(cx + rad * 0.86f, top + rad * 0.5f, cx, cy + s * 0.50f, stroke)
            c.drawCircle(cx, top, rad * 0.30f, stroke)
        }
    }

    /** The usual Wi-Fi fan: a dot and three arcs opening upwards, a quarter turn wide. */
    private fun drawWifi(c: Canvas, cx: Float, cy: Float, s: Float) {
        val old = stroke.strokeWidth
        stroke.strokeWidth = s * 0.10f
        val ay = cy + s * 0.36f
        for (k in 1..3) {
            val rad = s * 0.235f * k
            r.set(cx - rad, ay - rad, cx + rad, ay + rad)
            c.drawArc(r, -135f, 90f, false, stroke)
        }
        c.drawCircle(cx, ay, s * 0.08f, fill)
        stroke.strokeWidth = old
    }

    /**
     * A microphone, dark, on a green disc: the look of Android's own indicator for the same
     * recording, which GM draws at the far bottom right of the screen.
     */
    private fun drawMic(c: Canvas, cx: Float, cy: Float, s: Float) {
        val oldW = stroke.strokeWidth
        fill.color = micGreen
        c.drawCircle(cx, cy, s * 0.50f, fill)
        fill.color = bgTop
        stroke.color = bgTop
        // The capsule, its cradle, the stem and the foot.
        r.set(cx - s * 0.11f, cy - s * 0.30f, cx + s * 0.11f, cy + s * 0.08f)
        c.drawRoundRect(r, s * 0.11f, s * 0.11f, fill)
        stroke.strokeWidth = s * 0.06f
        r.set(cx - s * 0.20f, cy - s * 0.16f, cx + s * 0.20f, cy + s * 0.16f)
        c.drawArc(r, 0f, 180f, false, stroke)
        c.drawLine(cx, cy + s * 0.16f, cx, cy + s * 0.27f, stroke)
        c.drawLine(cx - s * 0.10f, cy + s * 0.27f, cx + s * 0.10f, cy + s * 0.27f, stroke)
        stroke.strokeWidth = oldW
    }

    private fun drawBell(c: Canvas, cx: Float, cy: Float, s: Float) {
        val w = s * 0.42f
        path.reset()
        path.moveTo(cx - w, cy + s * 0.25f)
        path.lineTo(cx - w * 0.75f, cy + s * 0.10f)
        path.lineTo(cx - w * 0.75f, cy - s * 0.10f)
        path.cubicTo(cx - w * 0.75f, cy - s * 0.48f, cx + w * 0.75f, cy - s * 0.48f, cx + w * 0.75f, cy - s * 0.10f)
        path.lineTo(cx + w * 0.75f, cy + s * 0.10f)
        path.lineTo(cx + w, cy + s * 0.25f)
        path.close()
        c.drawPath(path, stroke)
        c.drawLine(cx - s * 0.10f, cy + s * 0.40f, cx + s * 0.10f, cy + s * 0.40f, stroke)
    }

    companion object {
        /** Bar height as a fraction of the panel height, from the photo (~80 px of 960). */
        const val HEIGHT_FRACTION = 0.083f
        /** Extra gap (in tile widths) between the our-app and car-app tile families. Kept modest so
         *  the tiles stay large — the divider needs only a slim lane. */
        const val GROUP_GAP_FRAC = 0.4f
        /** Right cluster's indent from the picture's right edge, in bar heights (was 0.55). */
        const val CLUSTER_END_INDENT_FRAC = 0.1f
    }
}
