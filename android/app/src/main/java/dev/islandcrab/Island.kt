package dev.islandcrab

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Build
import android.os.SystemClock

class NotifInfo(
    val id: Int,
    val title: String,
    val text: String,
    val icon: Drawable?,
    val color: Int,
    val intent: PendingIntent?,
    val key: String?,
    val autoCancel: Boolean,
)

class CallInfo(
    val id: Int,
    val name: String,
    val answer: PendingIntent?,
    val decline: PendingIntent?,
    val key: String?,
)

/**
 * Shared state between the notification listener (events in) and the overlay (drawing).
 * Both services live in the same process and run on the main thread.
 */
object Island {
    const val DEFAULT_ART_COLOR = 0xFFFF6B4A.toInt()
    const val ACCENT = 0xFF7CF2C8.toInt()

    var controller: Controller? = null
    var listener: NotifListener? = null

    // media shown on the dial
    var mediaTitle: String = ""
    var mediaArtist: String = ""
    var art: Bitmap? = null
    var artColor: Int = DEFAULT_ART_COLOR
    var mediaController: MediaController? = null

    // the test media from the settings screen
    var demoMedia = false
    private var demoPos = 47_000L
    private var demoAt = 0L
    private var demoPlaying = true
    private const val DEMO_DUR = 201_000L

    // fine position tweak in dp, saved; the cutout data of some phones is a few px off
    var nudgeX = 0f
    var nudgeY = 0f

    fun loadNudge(ctx: Context) {
        val p = ctx.getSharedPreferences("island", Context.MODE_PRIVATE)
        nudgeX = p.getFloat("nudgeX", 0f)
        nudgeY = p.getFloat("nudgeY", 0f)
    }

    fun nudge(ctx: Context, dx: Float, dy: Float, reset: Boolean = false) {
        nudgeX = if (reset) 0f else nudgeX + dx
        nudgeY = if (reset) 0f else nudgeY + dy
        ctx.getSharedPreferences("island", Context.MODE_PRIVATE).edit()
            .putFloat("nudgeX", nudgeX).putFloat("nudgeY", nudgeY).apply()
        controller?.relayout()
        // a ring around the lens for a few seconds, to line it up against the camera
        if (controller != null) testCharge()
    }

    var notif: NotifInfo? = null
    var call: CallInfo? = null
    private var nextId = 1

    fun newId(): Int = nextId++
    fun now(): Long = SystemClock.elapsedRealtime()
    fun kick() {
        controller?.kick()
    }

    // ------------------------------------------------------------------ media

    fun togglePlay() {
        if (demoMedia) {
            val now = now()
            demoPos = demoPosAt(now)
            demoAt = now
            demoPlaying = !demoPlaying
            pushDemo()
            return
        }
        val c = mediaController ?: return
        val playing = c.playbackState?.state == PlaybackState.STATE_PLAYING
        if (playing) c.transportControls.pause() else c.transportControls.play()
        // show it now; the player's own state update follows and corrects us if needed
        Core.setPlaying(!playing, now())
        kick()
    }

    fun skip(next: Boolean) {
        if (demoMedia) {
            // the demo has one song: start it over
            demoPos = 0L
            demoAt = now()
            pushDemo()
            return
        }
        val tc = mediaController?.transportControls ?: return
        if (next) tc.skipToNext() else tc.skipToPrevious()
    }

    fun seekTo(pos: Long) {
        if (demoMedia) {
            demoPos = pos
            demoAt = now()
            pushDemo()
            return
        }
        mediaController?.transportControls?.seekTo(pos)
    }

    fun switchDemoMedia(on: Boolean) {
        demoMedia = on
        if (on) {
            mediaTitle = "Gece Yarısı Sinyali"
            mediaArtist = "Kabuk"
            art = null
            artColor = DEFAULT_ART_COLOR
            demoPos = 47_000L
            demoAt = now()
            demoPlaying = true
            pushDemo()
        } else {
            mediaTitle = ""
            mediaArtist = ""
            Core.setMedia(false, 0, 0, false, 0, 1f)
            listener?.refreshMedia()
            kick()
        }
    }

    private fun demoPosAt(now: Long): Long =
        if (demoPlaying) ((demoPos + now - demoAt) % DEMO_DUR) else demoPos

    private fun pushDemo() {
        Core.setMedia(true, demoPos, DEMO_DUR, demoPlaying, demoAt, 1f)
        kick()
    }

    // ------------------------------------------------------------------ drops

    fun postNotif(info: NotifInfo) {
        notif = info
        Core.showNotif(info.id, now())
        kick()
    }

    fun openNotif(ctx: Context, id: Int) {
        val n = notif?.takeIf { it.id == id } ?: return
        sendPending(ctx, n.intent)
        if (n.autoCancel && n.key != null) {
            try {
                listener?.cancelNotification(n.key)
            } catch (_: Exception) {
            }
        }
    }

    fun postCall(info: CallInfo) {
        call = info
        Core.showCall(info.id)
        kick()
    }

    fun endCall(key: String?) {
        val c = call ?: return
        if (key == null || c.key == key) {
            Core.endCall(c.id)
            call = null
            kick()
        }
    }

    fun answerCall(ctx: Context) {
        sendPending(ctx, call?.answer)
    }

    fun declineCall(ctx: Context) {
        sendPending(ctx, call?.decline)
    }

    private fun sendPending(ctx: Context, pi: PendingIntent?) {
        pi ?: return
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                val opts = ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                pi.send(ctx, 0, null, null, null, null, opts.toBundle())
            } else {
                pi.send()
            }
        } catch (_: Exception) {
        }
    }

    // ------------------------------------------------------------------ tests from the settings screen

    fun testNotif() {
        postNotif(
            NotifInfo(
                id = newId(),
                title = "Ayşe",
                text = "Akşam 8'de kütüphanede misin?",
                icon = null,
                color = 0xFF1F6FEB.toInt(),
                intent = null,
                key = null,
                autoCancel = false,
            )
        )
    }

    fun testCall() {
        postCall(CallInfo(newId(), "Ayşe", null, null, "test-call"))
    }

    fun testTimer(seconds: Int) {
        val now = now()
        Core.setTimer(now + seconds * 1000L, now)
        kick()
    }

    fun testCharge() {
        Core.chargePlugged(0.72f, now())
        kick()
    }

    val CALL_GREEN = Color.rgb(0x30, 0xD1, 0x58)
}
