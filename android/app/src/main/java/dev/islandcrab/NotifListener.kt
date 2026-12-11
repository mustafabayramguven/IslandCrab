package dev.islandcrab

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Turns the system's notifications and media sessions into island events.
 * Nothing here polls: every method is a callback from the system.
 */
class NotifListener : NotificationListenerService() {
    private val main = Handler(Looper.getMainLooper())
    private var msm: MediaSessionManager? = null
    private var current: MediaController? = null
    private var timerKey: String? = null
    private val alerted = LinkedHashSet<String>()
    /** True while reading what was already there at connect: only calls and timers, no drops. */
    private var catchingUp = false

    private val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        pick(list ?: emptyList())
    }

    private val mediaCb = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = pushState()
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            pushMeta(metadata)
            pushState()
        }
        override fun onSessionDestroyed() = refreshMedia()
    }

    override fun onListenerConnected() {
        Island.listener = this
        val m = getSystemService(MediaSessionManager::class.java)
        msm = m
        try {
            m.addOnActiveSessionsChangedListener(sessionsChanged, cn(), main)
        } catch (_: SecurityException) {
        }
        refreshMedia()
        // a call or a timer may already be running
        catchingUp = true
        try {
            activeNotifications?.forEach {
                alerted.add(it.key)
                onNotificationPosted(it, currentRanking)
            }
        } catch (_: Exception) {
        } finally {
            catchingUp = false
        }
    }

    override fun onListenerDisconnected() {
        try {
            msm?.removeOnActiveSessionsChangedListener(sessionsChanged)
        } catch (_: Exception) {
        }
        current?.unregisterCallback(mediaCb)
        current = null
        if (Island.listener === this) Island.listener = null
    }

    private fun cn() = ComponentName(this, NotifListener::class.java)

    // ------------------------------------------------------------------ media

    fun refreshMedia() {
        // start clean so title and cover are read again
        current?.unregisterCallback(mediaCb)
        current = null
        val list = try {
            msm?.getActiveSessions(cn())
        } catch (_: SecurityException) {
            null
        }
        pick(list ?: emptyList())
    }

    private fun pick(list: List<MediaController>) {
        val next = list.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: list.firstOrNull()
        if (next?.sessionToken != current?.sessionToken) {
            current?.unregisterCallback(mediaCb)
            current = next
            next?.registerCallback(mediaCb, main)
            Island.mediaController = next
            if (next != null) {
                if (Island.demoMedia) Island.demoMedia = false
                pushMeta(next.metadata)
            }
        }
        pushState()
    }

    private fun pushState() {
        if (Island.demoMedia) return
        val c = current
        val st = c?.playbackState
        val dead = st == null || st.state == PlaybackState.STATE_NONE ||
            st.state == PlaybackState.STATE_STOPPED || st.state == PlaybackState.STATE_ERROR
        if (c == null || dead) {
            Core.setMedia(false, 0, 0, false, 0, 1f)
        } else {
            val dur = c.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
            Core.setMedia(
                true,
                st!!.position,
                dur,
                st.state == PlaybackState.STATE_PLAYING,
                st.lastPositionUpdateTime,
                st.playbackSpeed,
            )
        }
        Island.kick()
    }

    private fun pushMeta(m: MediaMetadata?) {
        if (Island.demoMedia) return
        Island.mediaTitle = m?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: m?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: ""
        Island.mediaArtist = m?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: m?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: ""
        val raw = m?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: m?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: m?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        // hardware bitmaps can't be read pixel by pixel; work on a software copy
        val bmp = if (raw != null && raw.config == Bitmap.Config.HARDWARE) {
            raw.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            raw
        }
        if (bmp != null && !bmp.isRecycled) {
            // a small copy: the dial shows it at 128 dp, and we never keep the player's bitmap
            val small = try {
                Bitmap.createScaledBitmap(bmp, 192, 192, true).let {
                    if (it === bmp) bmp.copy(Bitmap.Config.ARGB_8888, false) else it
                }
            } catch (_: Exception) {
                null
            }
            Island.art = small
            Island.artColor = small?.let { ArtColor.pick(it) } ?: Island.DEFAULT_ART_COLOR
        } else {
            Island.art = null
            Island.artColor = Island.DEFAULT_ART_COLOR
        }
        Island.kick()
    }

    // ------------------------------------------------------------------ notifications

    override fun onNotificationPosted(sbn: StatusBarNotification, rankingMap: RankingMap?) {
        if (sbn.packageName == packageName) return
        val n = sbn.notification ?: return
        val ex = n.extras
        val now = Island.now()

        // timer: a counting-down chronometer, as the Clock app posts it
        if (ex.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) &&
            ex.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN)
        ) {
            timerKey = sbn.key
            val end = now + (n.`when` - System.currentTimeMillis())
            Core.setTimer(end, now)
            Island.kick()
            return
        } else if (sbn.key == timerKey) {
            // paused or finished: the chronometer is gone
            timerKey = null
            Core.setTimer(0, now)
            Island.kick()
        }

        if (n.category == Notification.CATEGORY_CALL) {
            if (isIncomingCall(n)) {
                if (Island.call?.key != sbn.key) postCall(sbn, n)
            } else {
                Island.endCall(sbn.key) // answered: now an ongoing call
            }
            return
        }

        if (catchingUp) return
        val flags = n.flags
        if (flags and Notification.FLAG_ONGOING_EVENT != 0) return
        if (flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (n.extras.getString(Notification.EXTRA_TEMPLATE)?.contains("MediaStyle") == true) return
        if (flags and Notification.FLAG_ONLY_ALERT_ONCE != 0 && sbn.key in alerted) return

        val r = Ranking()
        if (rankingMap != null && rankingMap.getRanking(sbn.key, r)) {
            if (r.importance < NotificationManager.IMPORTANCE_DEFAULT) return
            if (!r.matchesInterruptionFilter()) return
        }

        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString()?.replace('\n', ' ')?.trim().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return

        alerted.add(sbn.key)
        if (alerted.size > 64) alerted.remove(alerted.first())

        val icon = try {
            n.smallIcon?.loadDrawable(this)?.mutate()
        } catch (_: Exception) {
            null
        }
        Island.postNotif(
            NotifInfo(
                id = Island.newId(),
                title = title.ifEmpty { appName(sbn.packageName) },
                text = text,
                icon = icon,
                color = if (n.color != Notification.COLOR_DEFAULT && Color.alpha(n.color) > 0) n.color else 0xFF1F6FEB.toInt(),
                intent = n.contentIntent,
                key = sbn.key,
                autoCancel = flags and Notification.FLAG_AUTO_CANCEL != 0,
            )
        )
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification, rankingMap: RankingMap?) {
        if (sbn.key == timerKey) {
            timerKey = null
            Core.setTimer(0, Island.now())
            Island.kick()
        }
        Island.endCall(sbn.key)
        alerted.remove(sbn.key)
    }

    private fun isIncomingCall(n: Notification): Boolean {
        val type = n.extras.getInt("android.callType", 0) // Notification.CallStyle.CALL_TYPE_INCOMING = 1
        if (type != 0) return type == 1
        return n.fullScreenIntent != null
    }

    private fun postCall(sbn: StatusBarNotification, n: Notification) {
        val ex = n.extras
        val name = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.takeIf { it.isNotBlank() } ?: "Bilinmeyen"
        var answer = pending(ex, "android.answerIntent")
        var decline = pending(ex, "android.declineIntent") ?: pending(ex, "android.hangUpIntent")
        val actions = n.actions
        if ((answer == null || decline == null) && actions != null && actions.size >= 2) {
            // CallStyle and most dialers: decline first, answer last
            decline = decline ?: actions.first().actionIntent
            answer = answer ?: actions.last().actionIntent
        }
        Island.postCall(CallInfo(Island.newId(), name, answer, decline, sbn.key))
    }

    @Suppress("DEPRECATION")
    private fun pending(ex: android.os.Bundle, key: String): PendingIntent? =
        try {
            ex.getParcelable(key) as? PendingIntent
        } catch (_: Exception) {
            null
        }

    private fun appName(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) {
        pkg
    }
}

/** Picks the most colourful bright pixel of a cover, for the bead. No AndroidX Palette. */
object ArtColor {
    fun pick(bmp: Bitmap): Int {
        val s = try {
            Bitmap.createScaledBitmap(bmp, 24, 24, true)
        } catch (_: Exception) {
            return Island.DEFAULT_ART_COLOR
        }
        val px = IntArray(24 * 24)
        s.getPixels(px, 0, 24, 0, 0, 24, 24)
        if (s !== bmp) s.recycle()
        val hsv = FloatArray(3)
        var best = Island.DEFAULT_ART_COLOR
        var bestScore = 0.12f
        for (c in px) {
            Color.colorToHSV(c, hsv)
            if (hsv[2] < 0.35f) continue
            val score = hsv[1] * hsv[2]
            if (score > bestScore) {
                bestScore = score
                best = c or 0xFF000000.toInt()
            }
        }
        return best
    }
}
