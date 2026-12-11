package dev.islandcrab

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Choreographer
import android.view.DisplayCutout
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout

/** Owns the overlay. Exists only so the island can sit on top of the status bar. */
class IslandService : AccessibilityService() {
    private var controller: Controller? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        val c = Controller(this)
        controller = c
        Island.controller = c
        c.attach()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        controller?.relayout()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        controller?.detach()
        if (Island.controller === controller) Island.controller = null
        controller = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        controller?.detach()
        controller = null
        super.onDestroy()
    }
}

/** Where things are, in px of the overlay view. */
class Geo(val d: Float) {
    var cx = 0f // lens centre inside the view
    var cy = 0f
    var w = 0f // view width
}

/**
 * Runs the frame loop: draws only while something moves, then sleeps until the
 * engine asks for the next wake-up (a timer second, the end of a drop) or a new event.
 */
class Controller(private val ctx: AccessibilityService) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val d = ctx.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private val choreographer = Choreographer.getInstance()
    private val snap = FloatArray(Core.snapLen())

    val geo = Geo(d)
    private val root = FrameLayout(ctx)
    private val goo = GooView(ctx, geo)
    private val island = IslandView(ctx, geo)
    private val params = WindowManager.LayoutParams()

    private var lensX = 0f // on screen
    private var lensY = 0f
    private var screenW = 0
    private var mode = Int.MIN_VALUE
    private var attached = false
    private var frameQueued = false

    private val frameCb = Choreographer.FrameCallback { onFrame() }
    private val wake = Runnable { kick() }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val now = Island.now()
            when (i.action) {
                Intent.ACTION_SCREEN_ON -> {
                    Core.setScreen(true)
                    kick()
                }
                Intent.ACTION_SCREEN_OFF -> {
                    Core.setScreen(false)
                    handler.removeCallbacks(wake)
                    kick() // one last frame so the island is settled when the screen comes back
                }
                Intent.ACTION_POWER_CONNECTED -> {
                    Core.chargePlugged(batteryLevel(), now)
                    kick()
                }
                Intent.ACTION_POWER_DISCONNECTED -> {
                    Core.chargeUnplugged()
                    kick()
                }
            }
        }
    }

    fun attach() {
        if (attached) return
        root.addView(goo, FrameLayout.LayoutParams(-1, -1))
        root.addView(island, FrameLayout.LayoutParams(-1, -1))
        root.clipChildren = false

        params.type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        params.format = PixelFormat.TRANSLUCENT
        params.gravity = Gravity.TOP or Gravity.START
        params.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        params.layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) {
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else {
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        if (Build.VERSION.SDK_INT >= 30) params.fitInsetsTypes = 0
        params.title = "IslandCrab"

        measureLens()
        applyMode(Snap.WINDOW_HIDDEN, force = true)
        wm.addView(root, params)
        attached = true

        val f = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            ctx.registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED)
        } else {
            ctx.registerReceiver(receiver, f)
        }
        val pm = ctx.getSystemService(PowerManager::class.java)
        Core.setScreen(pm.isInteractive)
        listenerCatchUp()
        kick()
    }

    fun detach() {
        if (!attached) return
        attached = false
        handler.removeCallbacks(wake)
        choreographer.removeFrameCallback(frameCb)
        frameQueued = false
        try {
            ctx.unregisterReceiver(receiver)
        } catch (_: Exception) {
        }
        try {
            wm.removeViewImmediate(root)
        } catch (_: Exception) {
        }
    }

    fun relayout() {
        if (!attached) return
        measureLens()
        applyMode(mode, force = true)
        kick()
    }

    fun kick() {
        if (!attached || frameQueued) return
        frameQueued = true
        choreographer.postFrameCallback(frameCb)
    }

    private fun onFrame() {
        frameQueued = false
        if (!attached) return
        val now = Island.now()
        val animating = Core.frame(now, snap)
        applyMode(snap[Snap.WINDOW].toInt(), force = false)
        goo.update(snap)
        island.update(snap)
        handler.removeCallbacks(wake)
        if (animating) {
            kick()
        } else {
            val w = Core.nextWake(now)
            if (w >= 0) handler.postDelayed(wake, maxOf(w, 16L))
        }
    }

    /** Resize the window so it only covers what is drawn; the rest of the screen keeps its touches. */
    private fun applyMode(m: Int, force: Boolean) {
        if (m == mode && !force) return
        mode = m
        val small = (180 * d).toInt()
        when (m) {
            Snap.WINDOW_DIAL, Snap.WINDOW_DROP -> {
                params.x = 0
                params.width = screenW
                params.height = (lensY + (if (m == Snap.WINDOW_DIAL) 490 else 150) * d).toInt()
            }
            else -> {
                params.x = (lensX - small / 2f).toInt()
                params.width = small
                params.height = (lensY + 48 * d).toInt()
            }
        }
        params.y = 0
        val hidden = m == Snap.WINDOW_HIDDEN
        params.flags = if (hidden) {
            params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        }
        root.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        geo.cx = lensX - params.x
        geo.cy = lensY
        geo.w = params.width.toFloat()
        if (attached) {
            try {
                wm.updateViewLayout(root, params)
            } catch (_: Exception) {
            }
        }
    }

    private fun measureLens() {
        Island.loadNudge(ctx)
        val bounds: Rect
        var cutout: DisplayCutout? = null
        if (Build.VERSION.SDK_INT >= 30) {
            val m = wm.currentWindowMetrics
            bounds = m.bounds
            cutout = m.windowInsets.displayCutout
        } else {
            @Suppress("DEPRECATION")
            val disp = wm.defaultDisplay
            val size = android.graphics.Point()
            @Suppress("DEPRECATION")
            disp.getRealSize(size)
            bounds = Rect(0, 0, size.x, size.y)
            cutout = disp.cutout
        }
        screenW = bounds.width()

        val hole = RectF()
        var found = false
        // Best: the cutout's real outline. Its bounds are the hole itself.
        if (Build.VERSION.SDK_INT >= 31) {
            val path = cutout?.cutoutPath
            if (path != null && !path.isEmpty) {
                path.computeBounds(hole, true)
                found = hole.width() > 0 && hole.width() < screenW / 3f && hole.top < bounds.height() / 4f
            }
        }
        // Else the bounding rect. It often starts at y=0 while the hole sits lower,
        // so its centre is too high: take the hole as a circle resting on the rect's bottom.
        if (!found) {
            val r = cutout?.boundingRects?.firstOrNull { it.top < bounds.height() / 4 }
            if (r != null && !r.isEmpty && r.width() < screenW / 3) {
                val diameter = minOf(r.width(), r.height()).toFloat()
                hole.set(r.exactCenterX() - diameter / 2, r.bottom - diameter, r.exactCenterX() + diameter / 2, r.bottom.toFloat())
                found = true
            }
        }
        if (found) {
            lensX = hole.centerX()
            lensY = hole.centerY()
        } else {
            // no hole (or a wide notch): sit in the middle of the status bar
            lensX = screenW / 2f
            lensY = statusBarHeight() / 2f
        }
        lensX += Island.nudgeX * d
        lensY += Island.nudgeY * d
    }

    private fun statusBarHeight(): Int {
        val id = ctx.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) ctx.resources.getDimensionPixelSize(id) else (24 * d).toInt()
    }

    private fun batteryLevel(): Float {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return 0f
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        return if (level < 0 || scale <= 0) 0f else level / scale.toFloat()
    }

    /** The listener may have connected first; make sure media is current. */
    private fun listenerCatchUp() {
        Island.listener?.refreshMedia()
    }
}
