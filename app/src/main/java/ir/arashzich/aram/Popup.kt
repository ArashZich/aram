package ir.arashzich.aram

import android.annotation.SuppressLint
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.min

/**
 * Aram's own floating card, drawn over other apps. One at a time; a newer one replaces it.
 * Tap opens the notification, swipe up dismisses, pull down shows the whole text, holding a finger on it keeps it.
 * A card pulled fully open stays until it is swiped up or tapped; a notification that comes meanwhile waits
 * (only the newest one) and shows when the open card goes.
 */
object Popup {
    private val main = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var shown: View? = null
    private var shownKey: String? = null
    private val timeout = Runnable { hide() }
    /** The shown card was pulled fully open: no timeout, and a new card does not replace it. */
    private var pinned = false
    private var pendingKey: String? = null
    private var pending: (() -> Unit)? = null

    private const val TITLE_LINES = 1
    private const val BODY_LINES = 2
    private const val FULL_TITLE_LINES = 3
    private const val FULL_BODY_LINES = 16
    private val EASE = PathInterpolator(0.2f, 0f, 0f, 1f)

    @SuppressLint("ClickableViewAccessibility")
    fun show(ctx: Context, key: String, app: CharSequence, title: String, body: String, icon: Drawable?,
             seconds: Int, color: Int? = null, open: () -> Unit) {
        if (!Gate.canDraw(ctx)) return
        if (pinned && shown != null) {
            // The same notification updated while it is being read: keep the open card as it is.
            if (key != shownKey) { pendingKey = key; pending = { show(ctx, key, app, title, body, icon, seconds, color, open) } }
            return
        }
        pinned = false
        // The application context: the card must not hold on to an activity.
        val c = ctx.applicationContext
        val wm = c.getSystemService(WindowManager::class.java).also { this.wm = it }
        shown?.let { old -> runCatching { wm.removeView(old) } }

        val v = LayoutInflater.from(c).inflate(R.layout.popup, null)
        v.findViewById<TextView>(R.id.app).text = c.getString(R.string.via_aram, app)
        // A dear person's card wears their color: a thick border, a light wash of it and the app line in it.
        if (color != null) {
            val d = c.resources.displayMetrics.density
            v.findViewById<View>(R.id.card).background = GradientDrawable().apply {
                cornerRadius = 22 * d
                setColor(blend(color, c.getColor(R.color.surface), 0.18f))
                setStroke((3 * d).toInt(), color)
            }
            v.findViewById<TextView>(R.id.app).setTextColor(color)
            v.findViewById<ImageView>(R.id.mark).imageTintList = ColorStateList.valueOf(color)
        }
        v.findViewById<TextView>(R.id.title).apply { text = title; visibility = if (title.isEmpty()) View.GONE else View.VISIBLE }
        v.findViewById<TextView>(R.id.body).apply { text = body; visibility = if (body.isEmpty()) View.GONE else View.VISIBLE }
        v.findViewById<ImageView>(R.id.icon).setImageDrawable(icon)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP }

        val conf = ViewConfiguration.get(c)
        val slop = conf.scaledTouchSlop
        val fling = conf.scaledMinimumFlingVelocity * 4f
        val density = c.resources.displayMetrics.density
        var downY = 0f
        var moved = false
        var full = false
        // While the card is being pulled open: its closed and open heights; null when there is nothing more to show.
        var span: Pair<Int, Int>? = null
        var velocity: VelocityTracker? = null
        var anim: ValueAnimator? = null
        val titleView = v.findViewById<TextView>(R.id.title).apply { maxLines = TITLE_LINES }
        val bodyView = v.findViewById<TextView>(R.id.body).apply { maxLines = BODY_LINES }
        fun stay() { if (full) main.removeCallbacks(timeout) else later(seconds) }
        val card = v.findViewById<View>(R.id.card)

        fun lines(open: Boolean) {
            titleView.maxLines = if (open) FULL_TITLE_LINES else TITLE_LINES
            bodyView.maxLines = if (open) FULL_BODY_LINES else BODY_LINES
        }
        fun setHeight(h: Int) { card.layoutParams = card.layoutParams.apply { height = h } }
        // Back to sizing by content: the window shrinks to the card again, so it does not cover more than it shows.
        fun settle() {
            setHeight(ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT
            runCatching { wm.updateViewLayout(v, lp) }
            span = null
        }
        /** Measures the open card and makes the window that tall once, so pulling only resizes the card. */
        fun startOpening(): Pair<Int, Int>? {
            val closed = card.height
            lines(true)
            card.measure(View.MeasureSpec.makeMeasureSpec(card.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val open = card.measuredHeight
            if (open <= closed + density * 4) { lines(false); return null }
            setHeight(closed)
            lp.height = open + v.paddingTop + v.paddingBottom
            runCatching { wm.updateViewLayout(v, lp) }
            return closed to open
        }
        fun animateHeight(to: Int, done: () -> Unit) {
            val from = card.height
            anim = ValueAnimator.ofInt(from, to).apply {
                duration = (180 + abs(to - from) / density * 0.6f).toLong().coerceAtMost(340)
                interpolator = EASE
                addUpdateListener { setHeight(it.animatedValue as Int) }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(a: Animator) { anim = null; done() }
                })
                start()
            }
        }

        card.setOnTouchListener { view, e ->
            velocity?.addMovement(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = e.rawY
                    moved = false
                    main.removeCallbacks(timeout)
                    view.animate().cancel()
                    velocity = VelocityTracker.obtain().also { it.addMovement(e) }
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = e.rawY - downY
                    if (abs(dy) > slop) moved = true
                    if (!moved) return@setOnTouchListener true
                    when {
                        dy < 0 -> { view.translationY = dy; span?.let { setHeight(it.first) } }
                        !full && anim == null -> {
                            view.translationY = 0f
                            if (span == null) span = startOpening()
                            val sp = span
                            if (sp == null) view.translationY = min(dy / 4, 12 * density)
                            else {
                                val extra = sp.second - sp.first
                                val d = dy - slop
                                // Follows the finger to the full height, then gives only a little more.
                                val h = if (d <= extra) d else extra + (d - extra) / 4
                                setHeight(sp.first + h.toInt().coerceIn(0, extra + (12 * density).toInt()))
                            }
                        }
                        else -> view.translationY = min(dy / 4, 12 * density)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val vy = velocity?.let { it.computeCurrentVelocity(1000); it.yVelocity } ?: 0f
                    velocity?.recycle()
                    velocity = null
                    val dy = e.rawY - downY
                    val sp = span
                    when {
                        e.actionMasked == MotionEvent.ACTION_UP && !moved -> { view.performClick(); hide(); open() }
                        dy < 0 && (dy < -view.height / 4f || vy < -fling) -> { if (sp != null) { lines(false); settle() }; hide() }
                        sp != null -> {
                            val shown = (card.height - sp.first).toFloat() / (sp.second - sp.first)
                            val opening = vy > fling || (vy > -fling && shown > 0.3f)
                            view.animate().translationY(0f).setDuration(150).setInterpolator(EASE).start()
                            if (opening) { full = true; pinned = true }
                            animateHeight(if (opening) sp.second else sp.first) {
                                if (!opening) lines(false)
                                settle()
                            }
                            stay()
                        }
                        else -> {
                            view.animate().translationY(0f).setDuration(220).setInterpolator(EASE).start()
                            stay()
                        }
                    }
                }
            }
            true
        }

        runCatching { wm.addView(v, lp) }.onFailure { return }
        shown = v
        shownKey = key
        card.alpha = 0f
        card.translationY = -card.resources.displayMetrics.density * 24
        card.animate().alpha(1f).translationY(0f).setDuration(220).start()
        later(seconds)
    }

    // [part] of [top] over [base], opaque.
    private fun blend(top: Int, base: Int, part: Float): Int {
        fun mix(shift: Int) = ((top shr shift and 0xFF) * part + (base shr shift and 0xFF) * (1 - part)).toInt()
        return Color.rgb(mix(16), mix(8), mix(0))
    }

    private fun later(seconds: Int) {
        main.removeCallbacks(timeout)
        main.postDelayed(timeout, seconds * 1000L)
    }

    /** Hides the card; with [key], only when it shows that notification. */
    fun hide(key: String? = null) {
        if (key != null && key == pendingKey) { pending = null; pendingKey = null }
        if (key != null && key != shownKey) return
        val v = shown ?: return
        val wm = wm ?: return
        shown = null
        shownKey = null
        pinned = false
        main.removeCallbacks(timeout)
        pending?.let { next -> pending = null; pendingKey = null; main.postDelayed(next, 250) }
        val card = v.findViewById<View>(R.id.card)
        card.animate().alpha(0f).translationY(-card.height / 2f).setDuration(180)
            .withEndAction { runCatching { wm.removeView(v) } }.start()
    }
}
