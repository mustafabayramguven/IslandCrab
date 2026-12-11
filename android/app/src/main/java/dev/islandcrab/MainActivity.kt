package dev.islandcrab

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Setup and test screen. Plain framework views: no AndroidX, nothing kept in memory after it closes. */
class MainActivity : Activity() {
    private val d by lazy { resources.displayMetrics.density }
    private lateinit var a11yStatus: TextView
    private lateinit var notifStatus: TextView
    private lateinit var demoButton: Button
    private lateinit var nudgeLabel: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = BG
        window.navigationBarColor = BG

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(24), px(64), px(24), px(32))
        }

        col.addView(text("IslandCrab", 34f, Color.WHITE, bold = true))
        col.addView(text("Halka süren şeyler için, damla gelen şeyler için.", 15f, MUTED).also { it.setPadding(0, px(6), 0, px(24)) })

        col.addView(section("1 · İzinler"))
        a11yStatus = text("", 14f, MUTED)
        col.addView(a11yStatus)
        col.addView(button("Erişilebilirlik ayarlarını aç") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        notifStatus = text("", 14f, MUTED)
        col.addView(notifStatus)
        col.addView(button("Bildirim erişimini aç") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        col.addView(
            text(
                "Erişilebilirlik anahtarı gri ve 'Kısıtlanmış ayar' diyorsa: Uygulama bilgisi → sağ üstteki ⋮ → " +
                    "'Kısıtlanmış ayarlara izin ver', sonra tekrar dene.",
                13f, DIM,
            ).also { it.setPadding(0, px(4), 0, px(8)) }
        )
        col.addView(button("Uygulama bilgisi") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        })

        col.addView(section("2 · Dene"))
        demoButton = button("") {
            if (!ready()) return@button
            Island.switchDemoMedia(!Island.demoMedia)
            refresh()
        }
        col.addView(demoButton)
        col.addView(button("Bildirim damlası") { if (ready()) Island.testNotif() })
        col.addView(button("Gelen arama damlası") { if (ready()) Island.testCall() })
        col.addView(button("Aramayı bitir") { Island.endCall(null) })
        col.addView(button("Zamanlayıcı 30 sn") { if (ready()) Island.testTimer(30) })
        col.addView(button("Şarj animasyonu") { if (ready()) Island.testCharge() })

        col.addView(section("3 · Konum ince ayarı"))
        col.addView(
            text(
                "Halka kameranın tam ortasında değilse buradan kaydır. Her basışta lensin etrafında birkaç saniye bir halka görünür.",
                13f, DIM,
            )
        )
        nudgeLabel = text("", 14f, MUTED).also { it.setPadding(0, px(6), 0, 0) }
        col.addView(nudgeLabel)
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(small("↑ Yukarı") { nudge(0f, -0.5f) })
        row1.addView(small("↓ Aşağı") { nudge(0f, 0.5f) })
        col.addView(row1)
        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row2.addView(small("← Sol") { nudge(-0.5f, 0f) })
        row2.addView(small("→ Sağ") { nudge(0.5f, 0f) })
        col.addView(row2)
        col.addView(button("Sıfırla") { if (ready()) { Island.nudge(this, 0f, 0f, reset = true); refresh() } })

        col.addView(section("Nasıl kullanılır"))
        col.addView(
            text(
                "Lense dokun: kadran damlar. Kadranda halkayı çevir: şarkıyı sar. Ortaya dokun: duraklat. " +
                    "Kadranda ya da küçük halkada sağa/sola kaydır: önceki/sonraki şarkı. " +
                    "Lense ya da boş yere dokun: kadran geri emilir.\n\n" +
                    "Bildirime dokun: uygulama açılır. Yukarı fırlat: deliğe geri emilir.",
                14f, MUTED,
            )
        )

        setContentView(ScrollView(this).apply {
            setBackgroundColor(BG)
            addView(col)
        })
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val a11y = a11yEnabled()
        val notif = notifEnabled()
        a11yStatus.text = if (a11y) "● Ada servisi açık" else "○ Ada servisi kapalı (erişilebilirlik)"
        a11yStatus.setTextColor(if (a11y) GREEN else MUTED)
        notifStatus.text = if (notif) "● Bildirim erişimi açık" else "○ Bildirim erişimi kapalı (müzik, bildirim, arama için)"
        notifStatus.setTextColor(if (notif) GREEN else MUTED)
        Island.loadNudge(this)
        nudgeLabel.text = "Kayma: x ${fmt(Island.nudgeX)} dp, y ${fmt(Island.nudgeY)} dp"
        demoButton.text = if (Island.demoMedia) "Medya demosunu kapat" else "Medya demosu (halka + kadran)"
    }

    private fun nudge(dx: Float, dy: Float) {
        if (!ready()) return
        Island.nudge(this, dx, dy)
        refresh()
    }

    private fun fmt(v: Float) = if (v == 0f) "0" else String.format("%+.1f", v)

    private fun small(label: String, onClick: () -> Unit) = button(label, onClick).apply {
        gravity = Gravity.CENTER
        textAlignment = View.TEXT_ALIGNMENT_CENTER
        layoutParams = LinearLayout.LayoutParams(0, px(48), 1f).apply {
            topMargin = px(8)
            marginEnd = px(8)
        }
    }

    private fun ready(): Boolean {
        if (Island.controller == null) {
            Toast.makeText(this, "Önce erişilebilirlikte IslandCrab'ı aç", Toast.LENGTH_SHORT).show()
            return false
        }
        return true
    }

    private fun a11yEnabled(): Boolean {
        val list = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = ComponentName(this, IslandService::class.java)
        return list.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    private fun notifEnabled(): Boolean {
        val list = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        return list.contains(packageName)
    }

    // ---------------------------------------------------------------- tiny view helpers

    private fun px(v: Int) = (v * d).toInt()

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setLineSpacing(0f, 1.25f)
    }

    private fun section(s: String) = text(s, 13f, Island.ACCENT, bold = true).apply {
        letterSpacing = 0.08f
        setPadding(0, px(28), 0, px(10))
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 15f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        setPadding(px(16), 0, px(16), 0)
        stateListAnimator = null
        background = GradientDrawable().apply {
            setColor(CARD)
            setStroke(px(1), LINE)
            cornerRadius = 12 * d
        }
        layoutParams = LinearLayout.LayoutParams(-1, px(48)).apply { topMargin = px(8) }
        setOnClickListener { onClick() }
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
    }

    companion object {
        private val BG = Color.rgb(0x0B, 0x0C, 0x0F)
        private val CARD = Color.rgb(0x14, 0x16, 0x1A)
        private val LINE = Color.rgb(0x23, 0x26, 0x2D)
        private val MUTED = Color.rgb(0xA7, 0xAD, 0xB8)
        private val DIM = Color.rgb(0x7D, 0x84, 0x92)
        private val GREEN = Color.rgb(0x5B, 0xE3, 0x8A)
    }
}
