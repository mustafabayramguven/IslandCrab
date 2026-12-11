package dev.islandcrab

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
private fun clamp01(v: Float) = v.coerceIn(0f, 1f)

/** Geometry shared by the liquid layer and the content layer, so text rides on its drop. */
object Shapes {
    fun card(g: Geo, kind: Int, out: RectF) {
        val d = g.d
        val w = min(g.w - 60 * d, 360 * d)
        val left = (g.cx - w / 2).coerceIn(16 * d, g.w - 16 * d - w)
        val top = g.cy + 34 * d
        val h = (if (kind == Snap.DROP_CALL) 76 else 64) * d
        out.set(left, top, left + w, top + h)
    }

    /** The drop falls out of the lens: small and high at p=0, full card at p=1 (CSS `dropIn`). */
    fun enterDrop(c: Canvas, g: Geo, p: Float, card: RectF) {
        c.translate(0f, lerp(-44 * g.d, 0f, p))
        c.scale(lerp(0.06f, 1f, p), lerp(0.25f, 1f, p), card.centerX(), card.top)
    }

    fun dialCy(g: Geo) = g.cy + 224 * g.d

    /** The plate under the dial that carries title, artist and hint. Overlaps the dial so the goo melts them together. */
    fun dialPlate(g: Geo, out: RectF) {
        val w = min(g.w - 32 * g.d, 360 * g.d)
        out.set(g.cx - w / 2, g.cy + 330 * g.d, g.cx + w / 2, g.cy + 472 * g.d)
    }

    /** The dial drips from the lens on a neck (CSS `dialIn`). */
    fun enterDial(c: Canvas, g: Geo, q: Float) {
        c.translate(0f, lerp(-90 * g.d, 0f, q))
        val s = lerp(0.05f, 1f, q)
        c.scale(s, s, g.cx, g.cy + 90 * g.d)
    }
}

/**
 * The liquid. Black shapes only, blurred and then cut at an alpha threshold, so a lens,
 * a neck and a card melt into one drop (the SVG "goo" filter of the design).
 * Visible only while a drop or the dial is out; otherwise GONE and costs nothing.
 */
class GooView(ctx: Context, private val g: Geo) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val card = RectF()
    private var dropP = 0f
    private var kind = 0
    private var dialP = 0f

    init {
        visibility = GONE
        if (Build.VERSION.SDK_INT >= 31) {
            val r = 6 * g.d
            val blur = RenderEffect.createBlurEffect(r, r, Shader.TileMode.DECAL)
            val threshold = ColorMatrix(
                floatArrayOf(
                    1f, 0f, 0f, 0f, 0f,
                    0f, 1f, 0f, 0f, 0f,
                    0f, 0f, 1f, 0f, 0f,
                    0f, 0f, 0f, 22f, -10f * 255f,
                )
            )
            setRenderEffect(RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(threshold), blur))
        }
    }

    fun update(s: FloatArray) {
        dropP = s[Snap.DROP_P]
        kind = s[Snap.DROP_KIND].toInt()
        dialP = s[Snap.DIAL_P]
        val show = (kind != 0 && dropP > 0.001f) || dialP > 0.001f
        visibility = if (show) VISIBLE else GONE
        if (show) invalidate()
    }

    override fun onDraw(c: Canvas) {
        val d = g.d
        c.drawCircle(g.cx, g.cy, 13 * d, paint)
        if (kind != 0 && dropP > 0.001f) {
            val neck = clamp01(dropP * 1.8f)
            c.drawRect(g.cx - 10 * d, g.cy, g.cx + 10 * d, g.cy + 40 * d * neck, paint)
            Shapes.card(g, kind, card)
            c.save()
            Shapes.enterDrop(c, g, dropP, card)
            val r = card.height() / 2
            c.drawRoundRect(card, r, r, paint)
            c.restore()
        }
        if (dialP > 0.001f) {
            val neck = clamp01(dialP * 2f)
            c.drawRect(g.cx - 9 * d, g.cy, g.cx + 9 * d, g.cy + 100 * d * neck, paint)
            c.save()
            Shapes.enterDial(c, g, dialP)
            c.drawCircle(g.cx, Shapes.dialCy(g), 134 * d, paint)
            // the text sits on black too, so it reads on any screen behind it
            Shapes.dialPlate(g, card)
            c.drawRoundRect(card, 30 * d, 30 * d, paint)
            c.restore()
        }
    }
}

/** Rings, labels and everything that sits on the drops. Also handles touch. */
class IslandView(ctx: Context, private val g: Geo) : View(ctx) {
    private val d = g.d
    private val s = FloatArray(32)

    private val track = stroke(0xFF2A2D35.toInt(), 3f)
    private val arc = stroke(Island.ACCENT, 3f).apply { strokeCap = Paint.Cap.ROUND }
    private val dialTrack = stroke(0xFF24272E.toInt(), 8f)
    private val dialArc = stroke(Island.ACCENT, 8f).apply { strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val beadEdge = stroke(Color.BLACK, 2f)
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val label = text(14f, medium)
    private val title = text(14f, medium)
    private val body = text(13f, Typeface.DEFAULT)
    private val small = text(12f, Typeface.DEFAULT)
    private val big = text(20f, medium).apply { textAlign = Paint.Align.CENTER }
    private val center13 = text(13f, Typeface.DEFAULT).apply { textAlign = Paint.Align.CENTER }
    private val center12 = text(12f, Typeface.DEFAULT).apply { textAlign = Paint.Align.CENTER }
    private val oval = RectF()
    private val card = RectF()
    private val tri = Path()
    private val artMatrix = Matrix()
    private val artPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var artShaderFor: Any? = null
    private val callIcon = ctx.getDrawable(android.R.drawable.sym_action_call)?.mutate()

    private fun stroke(color: Int, w: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = w * g.d
        this.color = color
    }

    private fun text(size: Float, tf: Typeface) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size * g.d
        typeface = tf
    }

    fun update(snap: FloatArray) {
        System.arraycopy(snap, 0, s, 0, min(snap.size, s.size))
        invalidate()
    }

    // ---------------------------------------------------------------- drawing

    override fun onDraw(c: Canvas) {
        drawRings(c)
        val kind = s[Snap.DROP_KIND].toInt()
        val p = s[Snap.DROP_P]
        if (kind != 0 && p > 0.001f) drawDropContent(c, kind, p)
        val q = s[Snap.DIAL_P]
        if (q > 0.001f) drawDial(c, q)
    }

    private fun drawRings(c: Canvas) {
        val cx = g.cx
        val cy = g.cy
        val mediaVis = clamp01(s[Snap.MEDIA_VIS])
        val timerVis = clamp01(s[Snap.TIMER_VIS])
        val chargeVis = clamp01(s[Snap.CHARGE_VIS])
        val dot = clamp01(s[Snap.CHARGE_DOT])

        if (timerVis > 0.001f) {
            val r = s[Snap.TIMER_R] * d
            ring(c, r, timerVis, 0xFFFFA94D.toInt(), -360f * clamp01(s[Snap.TIMER_FRAC]))
            val a = timerVis * (1f - mediaVis)
            if (a > 0.01f) {
                label.color = withAlpha(0xFFFFA94D.toInt(), a)
                label.textAlign = Paint.Align.RIGHT
                c.drawText(mmss(s[Snap.TIMER_SECS].toInt()), cx - r - 8 * d, cy + 5 * d, label)
            }
        }
        if (mediaVis > 0.001f) {
            val r = s[Snap.MEDIA_R] * d
            val prog = clamp01(s[Snap.MEDIA_PROG])
            val playing = s[Snap.PLAYING] > 0.5f
            // paused: the arc goes grey and two bars appear next to the lens
            ring(c, r, mediaVis, if (playing) Island.ACCENT else PAUSED, 360f * prog)
            // the bead in the cover's colour rides on the tip of the arc
            val a = Math.toRadians((360.0 * prog) - 90.0)
            val bx = cx + r * cos(a).toFloat()
            val by = cy + r * sin(a).toFloat()
            val beadA = mediaVis * (if (playing) 1f else 0.45f)
            fill.color = withAlpha(Island.artColor, beadA)
            c.drawCircle(bx, by, 5 * d, fill)
            beadEdge.alpha = (255 * mediaVis).toInt()
            c.drawCircle(bx, by, 5 * d, beadEdge)
            val barsA = mediaVis * (1f - timerVis) * (1f - clamp01(s[Snap.CHARGE_VIS]) * (1f - dot)) * (if (playing) 0f else 1f)
            if (barsA > 0.01f) {
                fill.color = withAlpha(PAUSED_TEXT, barsA)
                val x0 = cx + r + 8 * d
                c.drawRoundRect(x0, cy - 6 * d, x0 + 3.5f * d, cy + 6 * d, d, d, fill)
                c.drawRoundRect(x0 + 6.5f * d, cy - 6 * d, x0 + 10 * d, cy + 6 * d, d, d, fill)
            }
        }
        if (chargeVis > 0.001f) {
            val green = 0xFF5BE38A.toInt()
            val ringA = chargeVis * (1f - dot)
            if (ringA > 0.001f) {
                val r = s[Snap.CHARGE_R] * d
                ring(c, r, ringA, green, 360f * clamp01(s[Snap.CHARGE_FILL]))
                label.color = withAlpha(green, ringA)
                label.textAlign = Paint.Align.LEFT
                c.drawText("${(s[Snap.CHARGE_LEVEL] * 100).toInt()}", cx + r + 8 * d, cy + 5 * d, label)
            }
            if (dot > 0.001f) {
                fill.color = withAlpha(green, chargeVis * dot)
                c.drawCircle(cx, cy + 30 * d, 3 * d, fill)
            }
        }
        if (s[Snap.DROP_KIND].toInt() == Snap.DROP_CALL) {
            val a = clamp01(s[Snap.DROP_P]) * (0.35f + 0.65f * s[Snap.PULSE])
            arc.color = withAlpha(Island.CALL_GREEN, a)
            c.drawCircle(cx, cy, 15 * d, arc)
        }
    }

    private fun ring(c: Canvas, r: Float, alpha: Float, color: Int, sweep: Float) {
        track.alpha = (255 * alpha).toInt()
        c.drawCircle(g.cx, g.cy, r, track)
        if (abs(sweep) > 0.5f) {
            arc.color = withAlpha(color, alpha)
            oval.set(g.cx - r, g.cy - r, g.cx + r, g.cy + r)
            c.drawArc(oval, -90f, sweep, false, arc)
        }
    }

    private fun drawDropContent(c: Canvas, kind: Int, p: Float) {
        val a = clamp01((p - 0.65f) / 0.35f)
        if (a <= 0.001f) return
        Shapes.card(g, kind, card)
        c.save()
        Shapes.enterDrop(c, g, p, card)
        if (kind == Snap.DROP_NOTIF) drawNotif(c, a) else drawCall(c, a)
        c.restore()
    }

    private fun drawNotif(c: Canvas, a: Float) {
        val n = Island.notif?.takeIf { it.id == s[Snap.DROP_ID].toInt() } ?: return
        val icx = card.left + 34 * d
        val icy = card.top + 32 * d
        fill.color = withAlpha(n.color, a)
        c.drawCircle(icx, icy, 18 * d, fill)
        val icon = n.icon
        if (icon != null) {
            val h = (10 * d).toInt()
            icon.setBounds((icx - h).toInt(), (icy - h).toInt(), (icx + h).toInt(), (icy + h).toInt())
            icon.setTint(Color.WHITE)
            icon.alpha = (255 * a).toInt()
            icon.draw(c)
        } else {
            beadEdge.color = withAlpha(Color.WHITE, a)
            c.drawLine(icx - 8 * d, icy - 4 * d, icx + 8 * d, icy - 4 * d, beadEdge)
            c.drawLine(icx - 8 * d, icy + 3 * d, icx + 2 * d, icy + 3 * d, beadEdge)
            beadEdge.color = Color.BLACK
        }
        val tx = card.left + 64 * d
        val maxW = card.right - 18 * d - tx
        small.color = withAlpha(0xFF8A909B.toInt(), a)
        small.textAlign = Paint.Align.RIGHT
        c.drawText("şimdi", card.right - 20 * d, card.top + 27 * d, small)
        small.textAlign = Paint.Align.LEFT
        title.color = withAlpha(0xFFF2F3F5.toInt(), a)
        val titleW = maxW - small.measureText("şimdi") - 12 * d
        c.drawText(TextUtils.ellipsize(n.title, title, titleW, TextUtils.TruncateAt.END).toString(), tx, card.top + 27 * d, title)
        body.color = withAlpha(0xFFC9CDD4.toInt(), a)
        c.drawText(TextUtils.ellipsize(n.text, body, maxW, TextUtils.TruncateAt.END).toString(), tx, card.top + 46 * d, body)
    }

    private fun drawCall(c: Canvas, a: Float) {
        val name = Island.call?.name ?: ""
        val tx = card.left + 32 * d
        small.color = withAlpha(0xFF8A909B.toInt(), a)
        small.textAlign = Paint.Align.LEFT
        c.drawText("Gelen arama", tx, card.top + 33 * d, small)
        title.color = withAlpha(0xFFF2F3F5.toInt(), a)
        val old = title.textSize
        title.textSize = 17 * d
        val maxW = card.right - 130 * d - tx
        c.drawText(TextUtils.ellipsize(name, title, maxW, TextUtils.TruncateAt.END).toString(), tx, card.top + 53 * d, title)
        title.textSize = old

        val by = card.top + 38 * d
        val decX = card.right - 96 * d
        val accX = card.right - 42 * d
        fill.color = withAlpha(0xFFFF453A.toInt(), a)
        c.drawCircle(decX, by, 22 * d, fill)
        fill.color = withAlpha(Island.CALL_GREEN, a)
        c.drawCircle(accX, by, 22 * d, fill)
        beadEdge.color = withAlpha(Color.WHITE, a)
        beadEdge.strokeWidth = 2.4f * d
        val k = 7 * d
        c.drawLine(decX - k, by - k, decX + k, by + k, beadEdge)
        c.drawLine(decX + k, by - k, decX - k, by + k, beadEdge)
        beadEdge.strokeWidth = 2f * d
        beadEdge.color = Color.BLACK
        callIcon?.let {
            val h = (11 * d).toInt()
            it.setBounds((accX - h).toInt(), (by - h).toInt(), (accX + h).toInt(), (by + h).toInt())
            it.setTint(Color.WHITE)
            it.alpha = (255 * a).toInt()
            it.draw(c)
        }
    }

    private fun drawDial(c: Canvas, q: Float) {
        val a = clamp01((q - 0.6f) / 0.4f)
        if (a <= 0.001f) return
        val cx = g.cx
        val dcy = Shapes.dialCy(g)
        c.save()
        Shapes.enterDial(c, g, q)

        val r = 114 * d
        dialTrack.alpha = (255 * a).toInt()
        c.drawCircle(cx, dcy, r, dialTrack)
        val prog = clamp01(s[Snap.MEDIA_PROG])
        val playing = s[Snap.PLAYING] > 0.5f
        dialArc.color = withAlpha(if (playing) Island.ACCENT else PAUSED, a)
        oval.set(cx - r, dcy - r, cx + r, dcy + r)
        if (prog > 0.002f) c.drawArc(oval, -90f, 360f * prog, false, dialArc)
        val ang = Math.toRadians(360.0 * prog - 90.0)
        fill.color = withAlpha(if (playing) Color.WHITE else PAUSED_TEXT, a)
        c.drawCircle(cx + r * cos(ang).toFloat(), dcy + r * sin(ang).toFloat(), 11 * d, fill)

        drawArt(c, cx, dcy, 64 * d, a)

        if (!playing) {
            // paused: the cover dims and a big play button sits on it
            fill.color = withAlpha(0x99000000.toInt(), a)
            c.drawCircle(cx, dcy, 64 * d, fill)
            fill.color = withAlpha(Color.WHITE, a)
            c.drawCircle(cx, dcy, 28 * d, fill)
            fill.color = withAlpha(Color.BLACK, a)
            tri.reset()
            tri.moveTo(cx - 7 * d, dcy - 12 * d)
            tri.lineTo(cx - 7 * d, dcy + 12 * d)
            tri.lineTo(cx + 13 * d, dcy)
            tri.close()
            c.drawPath(tri, fill)
        }

        val textW = min(g.w - 64 * d, 328 * d)
        big.color = withAlpha(0xFFF2F3F5.toInt(), a)
        c.drawText(TextUtils.ellipsize(Island.mediaTitle, big, textW, TextUtils.TruncateAt.END).toString(), cx, g.cy + 394 * d, big)
        center13.color = withAlpha(0xFF8A909B.toInt(), a)
        val time = "${mmss(s[Snap.MEDIA_POS_S].toInt())} / ${mmss(s[Snap.MEDIA_DUR_S].toInt())}"
        val sub = if (Island.mediaArtist.isNotEmpty()) "${Island.mediaArtist} · $time" else time
        c.drawText(TextUtils.ellipsize(sub, center13, textW, TextUtils.TruncateAt.END).toString(), cx, g.cy + 418 * d, center13)
        center12.color = withAlpha(0xFF6E7480.toInt(), a)
        val hint = if (playing) "çevir: sar · kaydır: şarkı · dokun: duraklat" else "duraklatıldı · ortaya dokun: oynat"
        c.drawText(hint, cx, g.cy + 452 * d, center12)
        c.restore()
    }

    /** The cover in a circle; without a cover, the abstract art from the design. */
    private fun drawArt(c: Canvas, cx: Float, cy: Float, r: Float, a: Float) {
        val bmp = Island.art
        if (bmp != null && !bmp.isRecycled) {
            if (artShaderFor !== bmp) {
                artPaint.shader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                artShaderFor = bmp
            }
            val scale = (2 * r) / min(bmp.width, bmp.height).toFloat()
            artMatrix.setScale(scale, scale)
            artMatrix.postTranslate(cx - bmp.width * scale / 2, cy - bmp.height * scale / 2)
            artPaint.shader.setLocalMatrix(artMatrix)
            artPaint.alpha = (255 * a).toInt()
            c.drawCircle(cx, cy, r, artPaint)
            return
        }
        c.save()
        tri.reset()
        tri.addCircle(cx, cy, r, Path.Direction.CW)
        c.clipPath(tri)
        fill.color = withAlpha(0xFF2B1B4A.toInt(), a)
        c.drawCircle(cx, cy, r, fill)
        val u = r / 64f
        fill.color = withAlpha(Island.artColor, a)
        c.drawCircle(cx - 23 * u, cy + 22 * u, 46 * u, fill)
        fill.color = withAlpha(0xFFFFC24A.toInt(), a)
        c.drawCircle(cx + 31 * u, cy - 32 * u, 26 * u, fill)
        c.restore()
    }

    // ---------------------------------------------------------------- touch

    private var downX = 0f
    private var downY = 0f
    private var scrubbing = false

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_OUTSIDE -> {
                if (Core.dialIsOpen()) {
                    Core.closeDial()
                    Island.kick()
                }
                return true
            }
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                scrubbing = false
                if (s[Snap.DIAL_P] > 0.9f) {
                    val dist = hypot(e.x - g.cx, e.y - Shapes.dialCy(g))
                    if (abs(dist - 114 * d) < 28 * d) {
                        scrubbing = true
                        scrubAt(e.x, e.y)
                    }
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (scrubbing) scrubAt(e.x, e.y)
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (scrubbing) {
                    scrubbing = false
                    val pos = Core.scrubEnd(Island.now())
                    if (pos >= 0) Island.seekTo(pos)
                    Island.kick()
                    return true
                }
                val dx = e.x - downX
                val dy = e.y - downY
                val mediaOut = s[Snap.MEDIA_VIS] > 0.5f && s[Snap.DROP_P] < 0.5f
                if (mediaOut && abs(dx) > 48 * d && abs(dx) > abs(dy) * 1.5f) {
                    // swipe sideways on the dial or the small ring: next / previous track
                    Island.skip(next = dx < 0)
                    Island.kick()
                } else if (dy < -24 * d && s[Snap.DROP_P] > 0.5f) {
                    // flick up: back into the lens
                    Core.dismissDrop()
                    Island.kick()
                } else if (hypot(dx, dy) < 12 * d) {
                    tap(e.x, e.y)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (scrubbing) {
                    scrubbing = false
                    Core.scrubEnd(Island.now())
                    Island.kick()
                }
                return true
            }
        }
        return super.onTouchEvent(e)
    }

    private fun scrubAt(x: Float, y: Float) {
        var a = atan2(x - g.cx, -(y - Shapes.dialCy(g)))
        if (a < 0) a += (2 * Math.PI).toFloat()
        Core.scrub((a / (2 * Math.PI)).toFloat())
        Island.kick()
    }

    private fun tap(x: Float, y: Float) {
        val kind = s[Snap.DROP_KIND].toInt()
        val dropOut = s[Snap.DROP_P] > 0.5f
        if (hypot(x - g.cx, y - g.cy) < 30 * d) {
            Core.tapLens()
        } else if (dropOut && kind == Snap.DROP_NOTIF) {
            Shapes.card(g, kind, card)
            if (card.contains(x, y)) {
                Island.openNotif(context, s[Snap.DROP_ID].toInt())
                Core.dismissDrop()
            }
        } else if (dropOut && kind == Snap.DROP_CALL) {
            Shapes.card(g, kind, card)
            val by = card.top + 38 * d
            if (hypot(x - (card.right - 96 * d), y - by) < 28 * d) {
                Island.declineCall(context)
                Core.dismissDrop()
            } else if (hypot(x - (card.right - 42 * d), y - by) < 28 * d) {
                Island.answerCall(context)
                Core.dismissDrop()
            }
        } else if (s[Snap.DIAL_P] > 0.9f) {
            if (hypot(x - g.cx, y - Shapes.dialCy(g)) < 64 * d) {
                Island.togglePlay()
            } else if (hypot(x - g.cx, y - Shapes.dialCy(g)) > 150 * d) {
                Core.closeDial()
            }
        }
        Island.kick()
    }

    companion object {
        private const val PAUSED = 0xFF5E6472.toInt()
        private const val PAUSED_TEXT = 0xFFB4BAC4.toInt()
    }

    private fun mmss(sec: Int): String {
        val v = sec.coerceAtLeast(0)
        return "${v / 60}:${(v % 60).toString().padStart(2, '0')}"
    }

    private fun withAlpha(color: Int, a: Float): Int {
        val base = Color.alpha(color) / 255f
        return (color and 0x00FFFFFF) or ((255 * base * clamp01(a)).toInt() shl 24)
    }
}
