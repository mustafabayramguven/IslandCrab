package dev.islandcrab

/** The Rust engine (core/src/lib.rs). All calls on the main thread. Times are elapsedRealtime ms. */
object Core {
    init {
        System.loadLibrary("islandcrab_core")
    }

    @JvmStatic external fun setMedia(present: Boolean, pos: Long, dur: Long, playing: Boolean, at: Long, speed: Float)
    @JvmStatic external fun setPlaying(playing: Boolean, now: Long)
    @JvmStatic external fun setTimer(end: Long, now: Long)
    @JvmStatic external fun chargePlugged(level: Float, now: Long)
    @JvmStatic external fun chargeUnplugged()
    @JvmStatic external fun showNotif(id: Int, now: Long)
    @JvmStatic external fun showCall(id: Int)
    @JvmStatic external fun endCall(id: Int)
    @JvmStatic external fun dismissDrop()
    /** 0 nothing, 1 dial opened, 2 dial closed, 3 drop absorbed */
    @JvmStatic external fun tapLens(): Int
    @JvmStatic external fun closeDial()
    @JvmStatic external fun dialIsOpen(): Boolean
    @JvmStatic external fun scrub(frac: Float): Long
    @JvmStatic external fun scrubEnd(now: Long): Long
    @JvmStatic external fun setScreen(on: Boolean)
    /** Fills [out] (see [Snap]); returns true while something is moving. */
    @JvmStatic external fun frame(now: Long, out: FloatArray): Boolean
    /** ms until the next redraw without new events, or -1 to sleep. */
    @JvmStatic external fun nextWake(now: Long): Long
    @JvmStatic external fun snapLen(): Int
}

/** Indices into the snapshot. Keep in sync with core/src/engine.rs `snap`. */
object Snap {
    const val MEDIA_VIS = 0
    const val MEDIA_R = 1
    const val MEDIA_PROG = 2
    const val TIMER_VIS = 3
    const val TIMER_R = 4
    const val TIMER_FRAC = 5
    const val TIMER_SECS = 6
    const val CHARGE_VIS = 7
    const val CHARGE_R = 8
    const val CHARGE_FILL = 9
    const val CHARGE_DOT = 10
    const val CHARGE_LEVEL = 11
    const val DROP_P = 12
    const val DROP_KIND = 13
    const val DROP_ID = 14
    const val DIAL_P = 15
    const val PLAYING = 16
    const val PULSE = 17
    const val WINDOW = 18
    const val MEDIA_POS_S = 19
    const val MEDIA_DUR_S = 20

    const val DROP_NOTIF = 1
    const val DROP_CALL = 2

    const val WINDOW_HIDDEN = -1
    const val WINDOW_SMALL = 0
    const val WINDOW_DROP = 1
    const val WINDOW_DIAL = 2
}
