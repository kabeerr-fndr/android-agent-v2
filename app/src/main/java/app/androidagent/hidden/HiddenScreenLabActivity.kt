package app.androidagent.hidden

import android.app.Activity
import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.text.InputType
import android.view.Display
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.view.accessibility.AccessibilityNodeInfo
import app.androidagent.a11y.AgentAccessibilityService
import app.androidagent.tools.normalizePhoneNumber
import rikka.shizuku.Shizuku

/**
 * Spike: can the agent drive apps on a hidden screen while the real screen stays put, including with the
 * phone locked? Runs a fixed list of checks and produces a report to copy and share.
 */
class HiddenScreenLabActivity : Activity() {

    private lateinit var hidden: HiddenScreen
    private lateinit var log: TextView
    private lateinit var status: TextView
    private lateinit var grant: Button
    private var permissionListener: Shizuku.OnRequestPermissionResultListener? = null
    private lateinit var waitForLock: CheckBox
    private val prefs by lazy { getSharedPreferences("hidden_screen", MODE_PRIVATE) }
    private val onPrefChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "wait_for_lock") waitForLock.isChecked = prefs.getBoolean("wait_for_lock", false)
    }
    private lateinit var preview: ImageView
    private lateinit var number: EditText
    private lateinit var reallySend: CheckBox
    private val testMessage = "Android Agent hidden screen test"
    private val report = StringBuilder()
    @Volatile private var running = false
    @Volatile private var destroyed = false

    private val frames = HandlerThread("hidden-frames").apply { start() }
    @Volatile private var lastFrameAt = 0L
    @Volatile private var lastFrame: Bitmap? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hidden = HiddenScreen(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(32), dp(16), dp(16))
            setBackgroundColor(Color.WHITE)
        }
        col.addView(TextView(this).apply {
            text = "Hidden screen test"
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#1F1F1F"))
        })
        col.addView(TextView(this).apply {
            text = "Checks whether the agent can use apps on a hidden screen while yours stays put. Needs Shizuku running " +
                "and screen control on. Optional: your own number to send yourself a WhatsApp test message."
            textSize = 13f
            setTextColor(Color.GRAY)
        })
        status = TextView(this).apply { textSize = 13f; setTextColor(Color.parseColor("#0B57D0")); setPadding(0, dp(6), 0, dp(6)) }
        col.addView(status)
        fun button(label: String, onClick: () -> Unit) = Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { onClick() }
        }
        grant = button("Grant Shizuku") { requestGrant() }
        col.addView(grant)
        waitForLock = CheckBox(this).apply {
            text = "Wait for lock on next WhatsApp send"
            setOnClickListener { prefs.edit().putBoolean("wait_for_lock", isChecked).apply() }
        }
        col.addView(waitForLock)
        col.addView(TextView(this).apply {
            text = "For the next send through the agent, lock the phone within 15 seconds of approval."
            textSize = 13f
            setTextColor(Color.GRAY)
        })
        number = EditText(this).apply {
            hint = "Your WhatsApp number with country code (optional)"
            inputType = InputType.TYPE_CLASS_PHONE
        }
        col.addView(number)
        reallySend = CheckBox(this).apply { text = "Only send “$testMessage” to the number above instead of running diagnostics" }
        number.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { reallySend.isChecked = false }
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })
        col.addView(reallySend)
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(button("Run test") { start(lockDelaySec = 0) })
        row1.addView(button("Run with phone locked") { start(lockDelaySec = 15) })
        col.addView(row1)
        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row2.addView(button("Copy report") {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Hidden screen test", report.toString()))
            status.text = "Report copied. Paste it to Aditya."
        })
        row2.addView(button("Get Shizuku") {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/")))
        })
        col.addView(row2)
        preview = ImageView(this).apply { adjustViewBounds = true; setBackgroundColor(Color.parseColor("#EEEEEE")) }
        col.addView(preview, LinearLayout.LayoutParams(dp(180), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        log = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#1F1F1F"))
            setTextIsSelectable(true)
        }
        col.addView(log)
        setContentView(ScrollView(this).apply { addView(col) })
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        prefs.registerOnSharedPreferenceChangeListener(onPrefChanged)
        waitForLock.isChecked = prefs.getBoolean("wait_for_lock", false)
        refreshStatus()
    }

    override fun onPause() {
        prefs.unregisterOnSharedPreferenceChangeListener(onPrefChanged)
        super.onPause()
    }

    override fun onDestroy() {
        destroyed = true
        permissionListener?.let { Shizuku.removeRequestPermissionResultListener(it) }
        frames.quitSafely()
        super.onDestroy()
    }

    private fun refreshStatus() {
        grant.isEnabled = hidden.running && !hidden.permitted && permissionListener == null
        status.text = when {
            !hidden.running && !hidden.installed -> "Shizuku isn't installed. Tap Get Shizuku."
            !hidden.running -> "Shizuku is installed but not running. Open Shizuku and start it with Wireless debugging."
            !hidden.permitted -> "Tap Grant Shizuku to give permission without running any tests."
            AgentAccessibilityService.instance == null -> "Shizuku granted. Turn on screen control (Accessibility) for the full test."
            else -> "Ready. Shizuku version ${hidden.version()}."
        }
    }

    private fun requestGrant() {
        if (permissionListener != null || !hidden.running || hidden.permitted) { refreshStatus(); return }
        val listener = object : Shizuku.OnRequestPermissionResultListener {
            override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                if (requestCode != HiddenScreen.REQUEST_CODE) return
                Shizuku.removeRequestPermissionResultListener(this)
                permissionListener = null
                refreshStatus()
                if (grantResult != PackageManager.PERMISSION_GRANTED) status.text = "Shizuku permission denied."
            }
        }
        permissionListener = listener
        grant.isEnabled = false
        try {
            hidden.requestPermission(listener)
        } catch (_: Exception) {
            Shizuku.removeRequestPermissionResultListener(listener)
            permissionListener = null
            refreshStatus()
            status.text = "Couldn't request Shizuku permission. Check that Shizuku is running."
        }
    }

    private fun line(text: String) {
        report.append(text).append('\n')
        runOnUiThread { log.text = report.toString() }
    }

    private fun start(lockDelaySec: Int) {
        if (running) return
        if (!hidden.permitted) { refreshStatus(); return }
        val send = reallySend.isChecked
        val num = normalizePhoneNumber(number.text.toString())?.removePrefix("+")
        if (send && (num == null || num.startsWith("0"))) {
            number.error = "Enter your full number with country code."
            return
        }
        reallySend.isChecked = false
        running = true
        report.clear()
        log.text = ""
        Thread({
            try {
                if (lockDelaySec > 0) {
                    for (i in lockDelaySec downTo 1) {
                        runOnUiThread { status.text = "Lock the phone now. Starting in $i s…" }
                        Thread.sleep(1000)
                    }
                    runOnUiThread { status.text = "Running with the phone locked…" }
                }
                if (destroyed) return@Thread
                if (send) {
                    val pkg = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull {
                        packageManager.getLaunchIntentForPackage(it) != null
                    }
                    if (pkg == null) line("WhatsApp isn't installed.")
                    else {
                        val result = HiddenWhatsApp(applicationContext).send(pkg, num!!, null, testMessage, lockDelaySec > 0) { destroyed }
                        line("${result.status}  ${result.output}")
                    }
                } else if (HiddenScreen.inUse.compareAndSet(false, true)) {
                    try {
                        runSuite(locked = lockDelaySec > 0)
                    } finally {
                        hidden.unbind()
                        HiddenScreen.inUse.set(false)
                    }
                } else line("The hidden screen is busy.")
            } catch (e: Throwable) {
                line("CRASH ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                running = false
                runOnUiThread { status.text = "Done. Tap Copy report." }
            }
        }, "hidden-lab").start()
    }

    private inner class Fail(msg: String) : Exception(msg)

    /** Runs one check: records PASS/FAIL, the time it took and a note. Returns false when it failed. */
    private fun check(name: String, block: () -> String): Boolean {
        val t0 = System.currentTimeMillis()
        return try {
            val note = block()
            line("PASS  $name (${System.currentTimeMillis() - t0} ms) $note")
            true
        } catch (e: Fail) {
            line("FAIL  $name (${System.currentTimeMillis() - t0} ms) ${e.message}")
            false
        } catch (e: Throwable) {
            line("FAIL  $name (${System.currentTimeMillis() - t0} ms) ${e.javaClass.simpleName}: ${e.message}")
            false
        }
    }

    private fun deviceState(): String {
        val pm = getSystemService(PowerManager::class.java)
        val km = getSystemService(KeyguardManager::class.java)
        return "screen=${if (pm.isInteractive) "on" else "off"} locked=${km.isKeyguardLocked}"
    }

    private fun mainScreenPackage(): String =
        AgentAccessibilityService.instance?.windowsOnAllDisplays?.get(Display.DEFAULT_DISPLAY)
            ?.firstOrNull { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
            ?.root?.packageName?.toString() ?: "unknown"

    private fun waitFor(timeoutMs: Long, check: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (check()) return true
            Thread.sleep(250)
        }
        return check()
    }

    private fun countNodes(n: AccessibilityNodeInfo?, depth: Int = 0): Int {
        if (n == null || depth > 40) return 0
        var c = 1
        for (i in 0 until n.childCount) c += countNodes(n.getChild(i), depth + 1)
        return c
    }

    private fun runSuite(locked: Boolean) {
        val a11y = AgentAccessibilityService.instance
        val bounds = getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        val w = bounds.width(); val h = bounds.height(); val dpi = resources.displayMetrics.densityDpi
        line("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL} · ${w}x$h@$dpi")
        line("Mode: ${if (locked) "phone locked" else "phone unlocked"} · Shizuku ${hidden.version()} · screen control ${if (a11y != null) "on" else "OFF"}")
        line("Start: ${deviceState()} · main screen shows ${mainScreenPackage()}")
        line("")

        if (!check("1 shell service (adb shell permissions)") {
                hidden.bind() ?: throw Fail("couldn't start the Shizuku user service")
                val (code, out) = hidden.exec("id")
                if (code != 0 || !out.contains("uid=2000")) throw Fail("not running as shell: $out")
                out.substringBefore(' ')
            }) return

        val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        reader.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = System.currentTimeMillis()
                if (now - lastFrameAt > 700) {
                    val plane = img.planes[0]
                    val rowPx = plane.rowStride / plane.pixelStride
                    val bmp = Bitmap.createBitmap(rowPx, h, Bitmap.Config.ARGB_8888)
                    bmp.copyPixelsFromBuffer(plane.buffer)
                    val small = Bitmap.createScaledBitmap(Bitmap.createBitmap(bmp, 0, 0, w, h), w / 4, h / 4, true)
                    lastFrame = small
                    runOnUiThread { preview.setImageBitmap(small) }
                }
                lastFrameAt = now
            } finally {
                img.close()
            }
        }, Handler(frames.looper))

        // Two ways to make the hidden screen. Shell-created public displays are what tools like scrcpy use;
        // app-owned private displays need no extra permission but may be invisible to accessibility.
        var displayId = -1
        var appDisplay: VirtualDisplay? = null
        val attempts = listOf(
            "public+trusted" to HiddenScreen.isolatedFlags,
            "public" to HiddenScreen.BASE_FLAGS,
        )
        if (!check("2 create hidden screen") {
                val tried = mutableListOf<String>()
                for ((label, flags) in attempts) {
                    val id = hidden.shell!!.createDisplay("agent-hidden", w, h, dpi, reader.surface, flags)
                    if (id > Display.DEFAULT_DISPLAY) { displayId = id; return@check "as shell, $label, display $id (tried: ${tried.joinToString().ifEmpty { "none" }})" }
                    tried += "$label: ${hidden.shell!!.lastError()}"
                }
                appDisplay = hidden.createPrivateDisplay(w, h, dpi, reader.surface,
                    HiddenScreen.FLAG_OWN_CONTENT_ONLY or HiddenScreen.FLAG_DESTROY_CONTENT_ON_REMOVAL)
                    ?: throw Fail("all failed: ${tried.joinToString(" | ")}")
                displayId = appDisplay!!.display.displayId
                "app-owned private display $displayId (shell failed: ${tried.joinToString(" | ")})"
            }) {
            reader.close()
            return
        }

        try {
            val mainBefore = mainScreenPackage()
            val wa = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { packageManager.getLaunchIntentForPackage(it) != null }

            check("3 open WhatsApp on hidden screen") {
                val pkg = wa ?: throw Fail("WhatsApp not installed")
                val comp = packageManager.getLaunchIntentForPackage(pkg)!!.component!!.flattenToShortString()
                val (code, out) = hidden.start(displayId, "-n $comp")
                if (code != 0 || out.contains("Error")) throw Fail(out.take(200))
                "${deviceState()} · ${out.lines().firstOrNull { it.startsWith("Status") }.orEmpty()}"
            }
            check("4 hidden screen renders") {
                val since = System.currentTimeMillis()
                if (!waitFor(4000) { lastFrameAt >= since - 2000 }) throw Fail("no frames drawn")
                "frames arriving"
            }
            check("5 accessibility sees hidden screen") {
                val s = a11y ?: throw Fail("screen control is off")
                if (!waitFor(5000) { s.rootOnDisplay(displayId) != null }) throw Fail("not visible; displays seen: ${s.visibleDisplays()}")
                val root = s.rootOnDisplay(displayId)!!
                "app ${root.packageName}, ${countNodes(root)} elements"
            }
            check("6 your screen didn't change") {
                val now = mainScreenPackage()
                if (now != mainBefore) throw Fail("main screen went from $mainBefore to $now")
                "still $now"
            }
            check("7 swipe gesture on hidden screen") {
                val s = a11y ?: throw Fail("screen control is off")
                if (!s.swipeOnDisplay(displayId, w / 2f, h * 0.7f, w / 2f, h * 0.4f)) throw Fail("gesture not completed")
                "completed"
            }
            check("8 shell input on hidden screen") {
                val (code, out) = hidden.exec("input -d $displayId keyevent KEYCODE_BACK")
                if (code != 0) throw Fail(out.take(200))
                "back key delivered"
            }

            for ((label, pkg) in listOf("Instagram" to "com.instagram.android", "Spotify" to "com.spotify.music", "YouTube" to "com.google.android.youtube")) {
                val launch = packageManager.getLaunchIntentForPackage(pkg) ?: run { line("SKIP  $label not installed"); continue }
                check("9 $label on hidden screen") {
                    val s = a11y ?: throw Fail("screen control is off")
                    val (code, out) = hidden.start(displayId, "-n ${launch.component!!.flattenToShortString()}")
                    if (code != 0 || out.contains("Error")) throw Fail(out.take(200))
                    if (!waitFor(8000) { s.rootOnDisplay(displayId)?.packageName == pkg }) {
                        throw Fail("not readable; top app is ${s.rootOnDisplay(displayId)?.packageName}")
                    }
                    "${countNodes(s.rootOnDisplay(displayId))} elements · main screen ${mainScreenPackage()}"
                }
            }
        } finally {
            check("10 close hidden screen") {
                if (appDisplay != null) appDisplay!!.release() else hidden.shell?.releaseDisplay(displayId)
                Thread.sleep(1500)
                "main screen now shows ${mainScreenPackage()} (should not be WhatsApp or the test apps)"
            }
            reader.close()
            line("")
            line("End: ${deviceState()}")
        }
    }
}
