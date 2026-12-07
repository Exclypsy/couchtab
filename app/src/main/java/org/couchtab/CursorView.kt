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

    private var dirX = 0
    private var dirY = 0
    private var holdStart = 0L
    private var lastRelease = 0L
    private var lastFrame = 0L
    private var running = false

    private val frame = object : Runnable {
        override fun run() {
            if (dirX == 0 && dirY == 0) {
                running = false
                scheduleFade()
                callback?.onCursorRest(cursorX, cursorY)
                return
            }
            step()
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

    /** An arrow key went down (dx/dy in -1..1). Repeated key-down events are ignored. */
    fun press(dx: Int, dy: Int) {
        val now = SystemClock.uptimeMillis()
        val wasIdle = dirX == 0 && dirY == 0
        if (dx != 0) dirX = dx
        if (dy != 0) dirY = dy
        // IR remotes sometimes send a down/up pair per repeat; treat quick re-presses as a hold.
        if (wasIdle && now - lastRelease > 150) holdStart = now
        reveal()
        if (!running) {
            running = true
            lastFrame = now - 16
            step()
            postOnAnimation(frame)
        }
    }

    fun release(dx: Int, dy: Int) {
        if (dx != 0 && dirX == dx) dirX = 0
        if (dy != 0 && dirY == dy) dirY = 0
        if (dirX == 0 && dirY == 0) lastRelease = SystemClock.uptimeMillis()
    }

    fun stop() {
        dirX = 0
        dirY = 0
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

    private fun step() {
        val now = SystemClock.uptimeMillis()
        val dt = (now - lastFrame).coerceIn(1, 50) / 1000f
        lastFrame = now
        val held = (now - holdStart) / 1000f
        // Slow at first for precise aiming, then ramps up while the key is held.
        val ramp = ((held - RAMP_DELAY_S) / RAMP_TIME_S).coerceIn(0f, 1f)
        val eased = ramp * ramp * (3 - 2 * ramp)
        val speed = (MIN_SPEED_DP + (MAX_SPEED_DP - MIN_SPEED_DP) * eased) * speedFactor * density
        val dist = speed * dt
        val scrollSpeed = (MIN_SCROLL_DP + (MAX_SCROLL_DP - MIN_SCROLL_DP) * eased) * speedFactor * density

        val maxX = (areaWidth - 1).coerceAtLeast(0).toFloat()
        val maxY = (areaHeight - 1).coerceAtLeast(0).toFloat()
        var nx = cursorX + dirX * dist
        var ny = cursorY + dirY * dist
        var overX = 0f
        var overY = 0f
        if (nx < 0f) { overX = nx; nx = 0f } else if (nx > maxX) { overX = nx - maxX; nx = maxX }
        if (ny < 0f) { overY = ny; ny = 0f } else if (ny > maxY) { overY = ny - maxY; ny = maxY }

        val moved = nx != cursorX || ny != cursorY
        cursorX = nx
        cursorY = ny
        if (moved) {
            updatePosition() // a translation change: no redraw needed
            callback?.onCursorMoved(cursorX, cursorY)
        }
        if (overX != 0f || overY != 0f) {
            // Pushing against an edge scrolls: slow at first for reading, faster while held.
            val sx = if (overX != 0f) dirX * scrollSpeed * dt else 0f
            val sy = if (overY != 0f) dirY * scrollSpeed * dt else 0f
            callback?.onCursorEdge(sx, sy)
        }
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
        const val MIN_SPEED_DP = 260f
        const val MAX_SPEED_DP = 1500f
        const val RAMP_DELAY_S = 0.25f
        const val RAMP_TIME_S = 1.1f
        const val MIN_SCROLL_DP = 350f
        const val MAX_SCROLL_DP = 1800f
        const val FADE_DELAY_MS = 5000L
    }
}
