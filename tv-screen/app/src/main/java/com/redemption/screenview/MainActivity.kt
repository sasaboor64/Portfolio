package com.redemption.screenview

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.window.OnBackInvokedDispatcher
import com.redemption.screenview.adb.AdbConnection
import com.redemption.screenview.adb.AdbKey
import com.redemption.screenview.adb.TvScreen
import java.util.concurrent.Executors

/**
 * TV Screen View: shows what's on the TV's screen, highlights where the remote's focus is,
 * and lets you tap, move and type, over Android's debugging connection (ADB) on Wi-Fi.
 */
class MainActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "screenview-io") }
    private val prefs by lazy { getSharedPreferences("screenview", MODE_PRIVATE) }
    private val key by lazy { AdbKey.loadOrCreate(filesDir) }

    @Volatile private var adb: AdbConnection? = null
    @Volatile private var tv: TvScreen? = null
    @Volatile private var live = true
    @Volatile private var showFocus = true
    @Volatile private var started = false
    @Volatile private var layoutWanted = 0L
    private var session = 0

    private lateinit var root: FrameLayout
    private lateinit var setupPanel: View
    private lateinit var viewerPanel: View
    private lateinit var hostInput: EditText
    private lateinit var setupStatus: TextView
    private lateinit var screen: ScreenView
    private lateinit var title: TextView
    private lateinit var info: TextView
    private lateinit var focusLabel: TextView
    private lateinit var liveChip: TextView
    private lateinit var focusChip: TextView

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = FrameLayout(this).apply { setBackgroundColor(color(R.color.bg)) }
        setupPanel = buildSetup()
        viewerPanel = buildViewer().apply { visibility = View.GONE }
        root.addView(setupPanel, FrameLayout.LayoutParams(-1, -1))
        root.addView(viewerPanel, FrameLayout.LayoutParams(-1, -1))
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            }
            insets
        }
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { handleBack() }
        }
    }

    override fun onStart() {
        super.onStart()
        started = true
        if (prefs.getBoolean(K_WAS_CONNECTED, false)) prefs.getString(K_HOST, null)?.let { connect(it) }
    }

    override fun onStop() {
        super.onStop()
        started = false
        disconnect(remember = true)
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdownNow()
    }

    private fun handleBack() {
        if (viewerPanel.visibility == View.VISIBLE) {
            prefs.edit().putBoolean(K_WAS_CONNECTED, false).apply()
            disconnect(remember = false)
            showSetup(null)
        } else finish()
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    @android.annotation.SuppressLint("GestureBackNavigation")
    override fun onBackPressed() = handleBack()

    // ---------------------------------------------------------------- connection

    private fun connect(host: String) {
        val mySession = ++session
        prefs.edit().putString(K_HOST, host).apply()
        setupStatus.setTextColor(color(R.color.muted))
        setupStatus.text = "Connecting to $host…"
        Thread({
            try {
                // "192.168.1.5" or "192.168.1.5:5555" (some TVs use another port)
                val (h, port) = host.substringBeforeLast(':', host).let { hostPart ->
                    val p = host.substringAfterLast(':', "").toIntOrNull()
                    if (p != null && !hostPart.contains(':')) hostPart to p else host to 5555
                }
                val conn = AdbConnection.connect(h, port, key, onApprovalNeeded = {
                    main.post {
                        setupStatus.setTextColor(color(R.color.warn))
                        setupStatus.text = "Look at your TV: tap Allow (tick \"Always allow from this computer\")."
                    }
                })
                val t = TvScreen(conn)
                val name = runCatching { t.deviceName() }.getOrDefault("Android TV")
                main.post {
                    if (mySession != session || !started) { conn.close(); return@post }
                    adb = conn; tv = t
                    prefs.edit().putBoolean(K_WAS_CONNECTED, true).apply()
                    showViewer(name, host)
                    startLoops(mySession)
                }
            } catch (e: Exception) {
                main.post {
                    if (mySession != session) return@post
                    showSetup(friendlyError(e, host))
                }
            }
        }, "screenview-connect").start()
    }

    private fun friendlyError(e: Exception, host: String): String = when (e) {
        is java.net.ConnectException -> "The TV at $host refused the connection. Is debugging turned on? (steps above)"
        is java.net.SocketTimeoutException, is java.net.NoRouteToHostException ->
            "Can't reach $host. Is the TV on, and on the same Wi-Fi?"
        else -> e.message ?: e.javaClass.simpleName
    }

    private fun disconnect(remember: Boolean) {
        session++
        adb?.close(); adb = null; tv = null
        if (!remember) prefs.edit().putBoolean(K_WAS_CONNECTED, false).apply()
    }

    private fun lost(e: Exception) {
        if (!started) return
        disconnect(remember = true)
        showSetup("Connection lost: ${e.message ?: e.javaClass.simpleName}")
    }

    /** Two loops over the same connection: screenshots as fast as the TV allows, layout less often. */
    private fun startLoops(mySession: Int) {
        Thread({
            var frames = 0
            var since = SystemClock.elapsedRealtime()
            while (mySession == session) {
                val t = tv ?: break
                if (!live) { SystemClock.sleep(200); continue }
                try {
                    val png = t.screenshot()
                    val bmp = BitmapFactory.decodeByteArray(png, 0, png.size) ?: continue
                    frames++
                    val now = SystemClock.elapsedRealtime()
                    val fps = if (now - since >= 3000) (frames * 1000f / (now - since)).also { frames = 0; since = now } else null
                    main.post {
                        if (mySession != session) { bmp.recycle(); return@post }
                        screen.showFrame(bmp)
                        if (fps != null) info.text = "Live · %.1f updates/s · %d×%d".format(fps, bmp.width, bmp.height)
                    }
                } catch (e: Exception) {
                    main.post { if (mySession == session) lost(e) }
                    break
                }
            }
        }, "screenview-frames").start()

        Thread({
            var last = 0L
            while (mySession == session) {
                val t = tv ?: break
                val now = SystemClock.elapsedRealtime()
                // After a key press, refresh soon; otherwise every few seconds.
                val due = if (layoutWanted > last) layoutWanted else last + 4000
                if (!showFocus || now < due) { SystemClock.sleep(150); continue }
                last = now
                val nodes = runCatching { t.layout() }.getOrNull()
                val f = nodes?.let { TvScreen.focused(it) }
                main.post {
                    if (mySession != session || nodes == null) return@post
                    screen.showFocus(if (showFocus) f?.box else null)
                    focusLabel.text = when {
                        f == null -> "Focus: not reported by this screen"
                        f.editable -> "Focus: text box \"${f.label}\". Type below to fill it."
                        f.label.isNotBlank() -> "Focus: ${f.label}"
                        else -> "Focus: ${f.className.substringAfterLast('.')}"
                    }
                }
            }
        }, "screenview-layout").start()
    }

    // ---------------------------------------------------------------- actions

    private fun act(block: (TvScreen) -> Unit) {
        val t = tv ?: return
        io.execute {
            runCatching { block(t) }.onFailure { e -> main.post { info.text = "Couldn't send: ${e.message}" } }
            layoutWanted = SystemClock.elapsedRealtime() + 250
        }
    }

    private fun key(code: Int) = act { it.key(code) }

    // ---------------------------------------------------------------- screens

    private fun showSetup(error: String?) {
        viewerPanel.visibility = View.GONE
        setupPanel.visibility = View.VISIBLE
        screen.clear("Connecting…")
        hostInput.setText(prefs.getString(K_HOST, "") ?: "")
        setupStatus.setTextColor(color(if (error != null) R.color.danger else R.color.muted))
        setupStatus.text = error ?: ""
    }

    private fun showViewer(name: String, host: String) {
        setupPanel.visibility = View.GONE
        viewerPanel.visibility = View.VISIBLE
        title.text = name
        info.text = "Connected to $host · waiting for the first picture…"
        focusLabel.text = ""
        screen.placeholder = "Getting the picture…"
    }

    private fun buildSetup(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(28), dp(20), dp(24)) }
        col.addView(text("TV Screen View", 26f, R.color.text, bold = true))
        col.addView(text("See your TV's screen on your phone, where the focus is, and tap or type on it. " +
            "Works over Wi-Fi using the TV's debugging connection.", 14f, R.color.muted),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })

        val steps = card()
        steps.addView(text("One-time setup on the TV", 15f, R.color.text, bold = true))
        steps.addView(text(
            "1. Settings → Device Preferences → About → tap Build 7 times (\"You are now a developer\").\n" +
            "2. Settings → Device Preferences → Developer options → turn on USB debugging " +
            "(and Network/ADB debugging if your TV lists it).\n" +
            "3. Note the TV's IP address: Settings → Network & Internet → your Wi-Fi.\n" +
            "4. Connect below. The first time, the TV asks \"Allow USB debugging?\". Tick \"Always allow\" and tap Allow.",
            13f, R.color.muted).apply { setLineSpacing(0f, 1.25f) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        steps.addView(text("Note: streaming apps' video (Netflix, Prime…) shows black. Android blocks capturing it. " +
            "Menus, search and settings show normally.", 12f, R.color.muted),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        col.addView(steps, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        hostInput = EditText(this).apply {
            hint = "TV IP address, e.g. 192.168.1.5"
            setText(prefs.getString(K_HOST, "") ?: "")
            setTextColor(color(R.color.text)); setHintTextColor(color(R.color.muted))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            background = rounded(R.color.surface, 16)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setOnEditorActionListener { _, _, _ -> connectFromInput(); true }
        }
        row.addView(hostInput, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(chip("Connect", R.color.accent_container, R.color.accent) { connectFromInput() },
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) })
        col.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })
        setupStatus = text("", 13f, R.color.muted)
        col.addView(setupStatus, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        return ScrollView(this).apply { addView(col, FrameLayout.LayoutParams(-1, -2)) }
    }

    private fun connectFromInput() {
        val host = hostInput.text.toString().trim()
        if (host.isNotEmpty()) connect(host)
    }

    private fun buildViewer(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(16)) }

        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(icon(R.drawable.ic_tv, R.color.accent), LinearLayout.LayoutParams(dp(22), dp(22)))
        title = text("TV", 17f, R.color.text, bold = true).apply { maxLines = 1 }
        header.addView(title, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(10) })
        header.addView(iconButton(R.drawable.ic_close, "Disconnect", 40, null) { handleBack() },
            LinearLayout.LayoutParams(dp(40), dp(40)))
        col.addView(header, LinearLayout.LayoutParams(-1, -2))

        screen = ScreenView(this, color(R.color.accent), color(R.color.surface), color(R.color.muted)) { x, y ->
            act { it.tap(x, y) }
        }
        col.addView(screen, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        info = text("", 12f, R.color.muted)
        col.addView(info, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        focusLabel = text("", 14f, R.color.text).apply { maxLines = 2 }
        col.addView(focusLabel, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })

        val toggles = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        liveChip = chip("● Live", R.color.accent_container, R.color.accent) {
            live = !live; styleToggle(liveChip, live, "● Live", "❚❚ Paused")
        }
        focusChip = chip("Focus box", R.color.accent_container, R.color.accent) {
            showFocus = !showFocus; styleToggle(focusChip, showFocus, "Focus box", "Focus box off")
            if (!showFocus) screen.showFocus(null) else layoutWanted = SystemClock.elapsedRealtime()
        }
        toggles.addView(liveChip)
        toggles.addView(focusChip, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        col.addView(toggles, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        // D-pad: ▲ / ◀ OK ▶ / ▼, with Back and Home beside it
        val pad = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        val dpad = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        dpad.addView(iconButton(R.drawable.ic_up, "Up", 52) { key(19) }, LinearLayout.LayoutParams(dp(52), dp(52)))
        val mid = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        mid.addView(iconButton(R.drawable.ic_left, "Left", 52) { key(21) }, LinearLayout.LayoutParams(dp(52), dp(52)))
        mid.addView(TextView(this).apply {
            text = "OK"; gravity = Gravity.CENTER; textSize = 15f; setTypeface(typeface, Typeface.BOLD)
            setTextColor(color(R.color.accent)); background = circle(R.color.accent_container)
            setOnClickListener { it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); key(23) }
        }, LinearLayout.LayoutParams(dp(60), dp(60)).apply { marginStart = dp(6); marginEnd = dp(6) })
        mid.addView(iconButton(R.drawable.ic_right, "Right", 52) { key(22) }, LinearLayout.LayoutParams(dp(52), dp(52)))
        dpad.addView(mid, LinearLayout.LayoutParams(-2, -2)) // its own width, not the ▲ button's
        dpad.addView(iconButton(R.drawable.ic_down, "Down", 52) { key(20) }, LinearLayout.LayoutParams(dp(52), dp(52)))
        pad.addView(dpad)
        val side = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        side.addView(iconButton(R.drawable.ic_back, "Back", 52) { key(4) }, LinearLayout.LayoutParams(dp(52), dp(52)))
        side.addView(iconButton(R.drawable.ic_home, "Home", 52) { key(3) },
            LinearLayout.LayoutParams(dp(52), dp(52)).apply { topMargin = dp(12) })
        pad.addView(side, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(28) })
        col.addView(pad, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })

        // Typing
        val typeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val input = EditText(this).apply {
            hint = "Type on the TV"
            setTextColor(color(R.color.text)); setHintTextColor(color(R.color.muted))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEND
            background = rounded(R.color.surface, 14)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            maxLines = 1
        }
        fun sendText() {
            val t = input.text.toString()
            if (t.isNotEmpty()) { act { it.type(t) }; input.setText("") }
        }
        input.setOnEditorActionListener { _, _, _ -> sendText(); true }
        typeRow.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        typeRow.addView(chip("Send", R.color.accent_container, R.color.accent) { sendText() },
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        typeRow.addView(chip("⌫", R.color.surface, R.color.text) { key(67) },
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
        typeRow.addView(chip("↵", R.color.surface, R.color.text) { key(66) },
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
        col.addView(typeRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })

        col.addView(text("Tap the picture to select something. The blue box shows where the remote's focus is.",
            12f, R.color.muted), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        return ScrollView(this).apply { addView(col, FrameLayout.LayoutParams(-1, -2)) }
    }

    // ---------------------------------------------------------------- view helpers

    private fun styleToggle(v: TextView, on: Boolean, onText: String, offText: String) {
        v.text = if (on) onText else offText
        v.setTextColor(color(if (on) R.color.accent else R.color.muted))
        v.background = rounded(if (on) R.color.accent_container else R.color.surface, 18)
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(16))
        background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(color(R.color.surface)) }
    }

    private fun chip(label: String, bg: Int, fg: Int, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 14f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(color(fg))
        gravity = Gravity.CENTER
        setPadding(dp(16), dp(11), dp(16), dp(11))
        background = rounded(bg, 18)
        setOnClickListener { it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); onClick() }
    }

    private fun iconButton(res: Int, desc: String, size: Int, bg: Int? = R.color.surface, onClick: () -> Unit) =
        ImageButton(this).apply {
            setImageResource(res)
            imageTintList = ColorStateList.valueOf(color(R.color.text))
            contentDescription = desc
            background = if (bg == null) ripple(null) else circle(bg)
            minimumWidth = dp(size); minimumHeight = dp(size)
            setOnClickListener { it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); onClick() }
        }

    private fun icon(res: Int, tint: Int) = ImageView(this).apply {
        setImageResource(res); imageTintList = ColorStateList.valueOf(color(tint))
    }

    private fun text(s: String, size: Float, colorRes: Int, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color(colorRes))
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun rounded(colorRes: Int, radiusDp: Int) = ripple(GradientDrawable().apply {
        cornerRadius = dp(radiusDp).toFloat(); setColor(color(colorRes))
    })

    private fun circle(colorRes: Int) = ripple(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color(colorRes)) })

    private fun ripple(content: android.graphics.drawable.Drawable?): android.graphics.drawable.Drawable {
        val mask = content ?: GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFFFFFFFF.toInt()) }
        return RippleDrawable(ColorStateList.valueOf(0x30FFFFFF), content, mask)
    }

    private fun color(res: Int) = getColor(res)
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val K_HOST = "host"
        private const val K_WAS_CONNECTED = "was_connected"
    }
}
