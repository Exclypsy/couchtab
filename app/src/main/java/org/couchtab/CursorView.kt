package org.couchtab

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/**
 * A mouse-like pointer driven by the remote's arrow keys.
 *
 * Holding an arrow accelerates the pointer; pushing against a screen edge asks the host to
 * scroll the page instead. The view never takes focus or touch input itself.
 *
 * The view is only as big as the pointer and moves by translation inside its parent, whose
 * coordinates [cursorX]/[cursorY] use. A full-screen overlay would make Android blend the whole
 * app window over the web page on every frame, which costs a weak TV chip a lot of CPU.
 */
class CursorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    interface Callback {
        /** The pointer moved to ([x], [y]) in the parent's coordinates. */
        fun onCursorMoved(x: Float, y: Float)

        /** The pointer is pushed past an edge: scroll the content by ([dx], [dy]) pixels. */
        fun onCursorEdge(dx: Float, dy: Float)

        /** The pointer stopped moving at ([x], [y]). */
        fun onCursorRest(x: Float, y: Float)
    }

    var callback: Callback? = null

    /** User preference: 0.5 (slow) .. 2 (fast). */
    var speedFactor = 1f

    var cursorX = -1f
        private set
    var cursorY = -1f
        private set

    /** Drawn "pressed" while OK is held down. */
    var clickPressed = false
        set(value) {
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val radius = 11f * density

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        color = context.getColor(R.color.brand_paper)
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f * density
        color = 0x99000000.toInt()
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x55FFFFFF
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = context.getColor(R.color.brand_green)
    }

    /**
     * State of one arrow axis (horizontal or vertical).
     *
     * Remotes report a held arrow in two ways: a normal key-down with auto-repeat until key-up, or
     * (many infrared remotes, e.g. TCL) a short key-down/key-up pair every ~110 ms. Both are
     * turned into one smooth glide; a quick tap moves one small, precise step.
     */
    private class Axis {
        var dir = 0 // -1/1 while a press is active, 0 when idle
        var down = false // key-down seen, key-up not yet
        var pressStart = 0L // start of the hold, drives acceleration
        var lastDown = 0L // last key-down of this hold (an IR pulse or the first press)
        var pulsed = false // the remote sends key-down/key-up pairs while the key is held
        var period = DEFAULT_PULSE_MS // measured interval between IR pulses
        var gliding = false // continuous movement has started

        fun reset() {
            dir = 0
            down = false
            pulsed = false
            gliding = false
            period = DEFAULT_PULSE_MS
        }
    }

    private val axisX = Axis()
    private val axisY = Axis()
    private var lastFrame = 0L
    private var running = false

    private val frame = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            expire(axisX, now)
            expire(axisY, now)
            if (axisX.dir == 0 && axisY.dir == 0) {
                running = false
                scheduleFade()
                callback?.onCursorRest(cursorX, cursorY)
                return
            }
            step(now)
            postOnAnimation(this)
        }
    }

    private val fade = Runnable { animate().alpha(0f).setDuration(400).start() }

    init {
        isFocusable = false
        isClickable = false
    }

    /** Size of the area the pointer moves in (the parent view). */
    private val areaWidth: Int get() = (parent as? View)?.width ?: 0
    private val areaHeight: Int get() = (parent as? View)?.height ?: 0

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (areaWidth <= 0) return
        if (cursorX < 0 || cursorY < 0) {
            cursorX = areaWidth / 2f
            cursorY = areaHeight / 2f
        } else {
            cursorX = cursorX.coerceIn(0f, (areaWidth - 1).toFloat())
            cursorY = cursorY.coerceIn(0f, (areaHeight - 1).toFloat())
        }
        updatePosition()
    }

    /** Screen position of the area's top-left corner; add [cursorX]/[cursorY] for the pointer. */
    fun areaLocationOnScreen(out: IntArray) {
        (parent as? View)?.getLocationOnScreen(out) ?: getLocationOnScreen(out)
    }

    private fun updatePosition() {
        translationX = cursorX - width / 2f
        translationY = cursorY - height / 2f
    }

    val atTop: Boolean get() = cursorY <= 1f

    fun moveTo(x: Float, y: Float) {
        cursorX = x.coerceIn(0f, (areaWidth - 1).coerceAtLeast(0).toFloat())
        cursorY = y.coerceIn(0f, (areaHeight - 1).coerceAtLeast(0).toFloat())
        updatePosition()
        reveal()
    }

    /**
     * An arrow key went down (dx/dy in -1..1); send every key-down, repeats included.
     * Returns true for a new press, false for a held key (auto-repeat or IR pulse).
     */
    fun press(dx: Int, dy: Int): Boolean {
        val now = SystemClock.uptimeMillis()
        val fresh = if (dx != 0) pressAxis(axisX, dx, now, horizontal = true) else pressAxis(axisY, dy, now, horizontal = false)
        reveal()
        if (!running) {
            running = true
            lastFrame = now
            postOnAnimation(frame)
        }
        return fresh
    }

    private fun pressAxis(a: Axis, dir: Int, now: Long, horizontal: Boolean): Boolean {
        if (a.dir == dir && a.down) return false // auto-repeat of a held key
        if (a.dir == dir && now - a.lastDown <= PULSE_MAX_INTERVAL_MS) {
            // Next pulse of an IR remote whose key is still held.
            val interval = (now - a.lastDown).toFloat()
            a.period = if (a.pulsed) a.period * 0.6f + interval * 0.4f else interval
            a.pulsed = true
            a.gliding = true
            a.down = true
            a.lastDown = now
            return false
        }
        a.reset()
        a.dir = dir
        a.down = true
        a.pressStart = now
        a.lastDown = now
        tapStep(horizontal, dir)
        return true
    }

    fun release(dx: Int, dy: Int) {
        val a = if (dx != 0) axisX else axisY
        val dir = if (dx != 0) dx else dy
        if (a.dir == dir) a.down = false
    }

    fun stop() {
        axisX.reset()
        axisY.reset()
    }

    /** Make the pointer visible again (it fades out after a few idle seconds). */
    fun reveal() {
        removeCallbacks(fade)
        animate().cancel()
        alpha = 1f
        if (!running) scheduleFade()
    }

    private fun scheduleFade() {
        removeCallbacks(fade)
        postDelayed(fade, FADE_DELAY_MS)
    }

    /** A released key whose next IR pulse would have come long ago is really released. */
    private fun expire(a: Axis, now: Long) {
        if (a.dir == 0 || a.down) return
        val wait = if (a.pulsed) maxOf(PULSE_MAX_INTERVAL_MS.toFloat(), a.period * 1.6f) else PULSE_MAX_INTERVAL_MS.toFloat()
        if (now - a.lastDown > wait) a.reset()
    }

    private fun isGliding(a: Axis, now: Long): Boolean {
        if (a.dir == 0) return false
        if (a.down) {
            if (!a.gliding && now - a.pressStart >= HOLD_DELAY_MS) a.gliding = true
            return a.gliding
        }
        // Between IR pulses keep gliding until the next pulse is overdue, then stop and wait.
        return a.pulsed && a.gliding && now <= a.lastDown + a.period * 1.3f
    }

    /** One small, exact move for a quick tap; at a screen edge it scrolls a little instead. */
    private fun tapStep(horizontal: Boolean, dir: Int) {
        val step = TAP_STEP_DP * density * speedFactor
        if (horizontal) {
            val nx = (cursorX + dir * step).coerceIn(0f, (areaWidth - 1).coerceAtLeast(0).toFloat())
            if (nx == cursorX) callback?.onCursorEdge(dir * TAP_SCROLL_DP * density, 0f) else cursorX = nx
        } else {
            val ny = (cursorY + dir * step).coerceIn(0f, (areaHeight - 1).coerceAtLeast(0).toFloat())
            if (ny == cursorY) callback?.onCursorEdge(0f, dir * TAP_SCROLL_DP * density) else cursorY = ny
        }
        updatePosition()
        callback?.onCursorMoved(cursorX, cursorY)
    }

    private fun speedFor(a: Axis, now: Long, minDp: Float, maxDp: Float): Float {
        val held = (now - a.pressStart) / 1000f
        // Slow at first for precise aiming, then ramps up while the key is held.
        val ramp = ((held - RAMP_DELAY_S) / RAMP_TIME_S).coerceIn(0f, 1f)
        val eased = ramp * ramp * (3 - 2 * ramp)
        return (minDp + (maxDp - minDp) * eased) * speedFactor * density
    }

    private fun step(now: Long) {
        // Late frames still move the full distance so the speed stays even on a busy TV.
        val dt = (now - lastFrame).coerceIn(1, 100) / 1000f
        lastFrame = now
        val glideX = isGliding(axisX, now)
        val glideY = isGliding(axisY, now)
        if (!glideX && !glideY) return

        val maxX = (areaWidth - 1).coerceAtLeast(0).toFloat()
        val maxY = (areaHeight - 1).coerceAtLeast(0).toFloat()
        var nx = cursorX
        var ny = cursorY
        var scrollX = 0f
        var scrollY = 0f
        if (glideX) {
            nx += axisX.dir * speedFor(axisX, now, MIN_SPEED_DP, MAX_SPEED_DP) * dt
            if (nx < 0f || nx > maxX) {
                nx = nx.coerceIn(0f, maxX)
                scrollX = axisX.dir * speedFor(axisX, now, MIN_SCROLL_DP, MAX_SCROLL_DP) * dt
            }
        }
        if (glideY) {
            ny += axisY.dir * speedFor(axisY, now, MIN_SPEED_DP, MAX_SPEED_DP) * dt
            if (ny < 0f || ny > maxY) {
                ny = ny.coerceIn(0f, maxY)
                scrollY = axisY.dir * speedFor(axisY, now, MIN_SCROLL_DP, MAX_SCROLL_DP) * dt
            }
        }
        if (nx != cursorX || ny != cursorY) {
            cursorX = nx
            cursorY = ny
            updatePosition() // a translation change: no redraw needed
            callback?.onCursorMoved(cursorX, cursorY)
        }
        // Pushing against an edge scrolls: slow at first for reading, faster while held.
        if (scrollX != 0f || scrollY != 0f) callback?.onCursorEdge(scrollX, scrollY)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = if (clickPressed) radius * 0.8f else radius
        canvas.drawCircle(cx, cy, r, shadowPaint)
        if (clickPressed) canvas.drawCircle(cx, cy, r, fillPaint)
        canvas.drawCircle(cx, cy, r, ringPaint)
        canvas.drawCircle(cx, cy, min(3.5f * density, r / 2.5f), dotPaint)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(frame)
        removeCallbacks(fade)
        running = false
        super.onDetachedFromWindow()
    }

    private companion object {
        /** One tap moves this far; a page edge scrolls [TAP_SCROLL_DP] instead. */
        const val TAP_STEP_DP = 14f
        const val TAP_SCROLL_DP = 90f

        /** A key held this long starts gliding (remotes with real key repeat). */
        const val HOLD_DELAY_MS = 220L

        /** IR remotes repeat a held key as key-down/key-up pairs this far apart. */
        const val DEFAULT_PULSE_MS = 110f
        const val PULSE_MAX_INTERVAL_MS = 170L

        const val MIN_SPEED_DP = 320f
        const val MAX_SPEED_DP = 1400f
        const val RAMP_DELAY_S = 0.45f
        const val RAMP_TIME_S = 1.0f
        const val MIN_SCROLL_DP = 400f
        const val MAX_SCROLL_DP = 1800f
        const val FADE_DELAY_MS = 5000L
    }
}
