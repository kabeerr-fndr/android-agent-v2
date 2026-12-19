package app.androidagent.hidden

import android.Manifest
import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import app.androidagent.a11y.AgentAccessibilityService
import app.androidagent.store.ActionStatus
import app.androidagent.tools.ToolResult
import rikka.shizuku.Shizuku

/** One already approved send, on the agent thread. The caller owns approval and any wait for lock. */
class HiddenWhatsApp(private val context: Context) {
    fun send(
        pkg: String, digits: String, name: String?, text: String,
        requireLocked: Boolean = false, cancelled: () -> Boolean,
    ): ToolResult {
        if (pkg != "com.whatsapp" && pkg != "com.whatsapp.w4b") return failed("Unsupported WhatsApp package.")
        if (!digits.matches(Regex("[1-9][0-9]{7,14}")) || text.isBlank()) {
            return failed("An international number and a nonempty message are required.")
        }
        if (Looper.myLooper() == Looper.getMainLooper()) return failed("A background thread is required.")
        if (!HiddenScreen.inUse.compareAndSet(false, true)) return failed("The hidden screen is busy.")
        return try {
            Attempt(pkg, digits, name, text, requireLocked, cancelled).run()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            stopped()
        } catch (_: Exception) {
            // Framework errors can include an intent, contact details or window contents.
            failed("Couldn't complete the isolated WhatsApp operation.")
        } finally {
            HiddenScreen.inUse.set(false)
        }
    }

    private fun failed(reason: String) = ToolResult(ActionStatus.FAILED, reason)
    private fun stopped() = ToolResult(ActionStatus.DECLINED, "Stopped before tapping Send.")

    private inner class Attempt(
        val pkg: String, val digits: String, val name: String?, val text: String,
        val requireLocked: Boolean, val cancelled: () -> Boolean,
    ) {
        private val hidden = HiddenScreen(context)
        private val keyguard = context.getSystemService(KeyguardManager::class.java)
        private val power = context.getSystemService(PowerManager::class.java)
        private val service = AgentAccessibilityService.instance
        private val locked = keyguard.isKeyguardLocked
        private val deadline = SystemClock.elapsedRealtime() + 15_000
        private var displayId = Display.INVALID_DISPLAY

        /** A locked attempt must stay locked. An unlocked one must stop if the phone locks. */
        private fun blocked(): ToolResult? {
            if (cancelled() || Thread.currentThread().isInterrupted) return stopped()
            if (SystemClock.elapsedRealtime() >= deadline) return failed("The WhatsApp attempt timed out.")
            if (requireLocked && !locked) return failed("The phone wasn't locked for the test.")
            if (keyguard.isKeyguardLocked != locked || keyguard.isDeviceLocked != locked ||
                (!locked && !power.isInteractive)) return failed("The phone's lock state changed or is uncertain.")
            if (service == null || AgentAccessibilityService.instance !== service) {
                return failed("Enable Android Agent's actions in Accessibility for hidden-screen control.")
            }
            if (!hidden.permitted || Shizuku.getUid() != 2000) {
                return failed("Start Shizuku with wireless debugging and grant access in Settings → Hidden screen test.")
            }
            // Check only the package, never search or perform actions on a main-screen node.
            if (service.windowsOnAllDisplays[Display.DEFAULT_DISPLAY].orEmpty().any {
                it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root?.packageName?.toString() == pkg
            }) return failed("WhatsApp is on the main screen. Stopped before sending.")
            if (displayId != Display.INVALID_DISPLAY) {
                val display = context.getSystemService(DisplayManager::class.java).getDisplay(displayId)
                if (displayId <= Display.DEFAULT_DISPLAY || display == null || !display.isValid ||
                    display.state != Display.STATE_ON || hidden.shell?.asBinder()?.isBinderAlive != true) {
                    return failed("The isolated display is unavailable.")
                }
            }
            return null
        }

        fun run(): ToolResult {
            blocked()?.let { return it }
            val pm = context.packageManager
            if (!pm.hasSystemFeature(PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS)) {
                return failed("Android doesn't support secondary app displays.")
            }
            // Use a package-bound Android intent. Neither the number nor the message goes to a shell.
            val uri = Uri.parse("https://api.whatsapp.com/send").buildUpon().appendQueryParameter("phone", digits).build()
            val intent = Intent(Intent.ACTION_VIEW, uri).setPackage(pkg)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            val target = pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo
            if (target == null || target.packageName != pkg || !target.exported || !target.enabled) {
                return failed("Couldn't verify the WhatsApp chat handler.")
            }
            intent.setClassName(pkg, target.name)

            var reader: ImageReader? = null
            try {
                val shell = hidden.bind(4_000) ?: return failed("Couldn't connect to Shizuku.")
                blocked()?.let { return it }
                // A phone-sized surface, drained without copying, inspecting or retaining any frames.
                reader = ImageReader.newInstance(720, 1280, PixelFormat.RGBA_8888, 2)
                reader.setOnImageAvailableListener({ r -> runCatching { r.acquireLatestImage()?.close() } }, Handler(Looper.getMainLooper()))
                val id = shell.createDisplay("agent-whatsapp", 720, 1280, 320, reader.surface, HiddenScreen.isolatedFlags)
                if (id <= Display.DEFAULT_DISPLAY) return failed("Couldn't create an isolated display. Check Settings → Hidden screen test.")
                // Android publishes the display asynchronously, especially when the phone is asleep.
                displayId = id
                val manager = context.getSystemService(DisplayManager::class.java)
                val readyBy = minOf(deadline, SystemClock.elapsedRealtime() + 2_000)
                while (manager.getDisplay(id)?.state != Display.STATE_ON && SystemClock.elapsedRealtime() < readyBy) {
                    if (cancelled()) return stopped()
                    Thread.sleep(80)
                }
                blocked()?.let { return it }
                val activityManager = context.getSystemService(ActivityManager::class.java)
                if (!activityManager.isActivityStartAllowedOnDisplay(context, displayId, intent)) {
                    return failed("Android blocked WhatsApp on the isolated display.")
                }
                val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle()
                blocked()?.let { return it }
                try {
                    context.startActivity(intent, options)
                } catch (_: RuntimeException) {
                    return failed("Android wouldn't open WhatsApp on the isolated display.")
                }
                return composeAndSend()
            } finally {
                if (displayId > Display.DEFAULT_DISPLAY) runCatching { hidden.shell?.releaseDisplay(displayId) }
                runCatching { reader?.close() }
                hidden.unbind()
            }
        }

        // The lab's rootOnDisplay can look behind system windows. Here even a second window is ambiguous.
        private fun window(): AccessibilityWindowInfo? {
            if (displayId <= Display.DEFAULT_DISPLAY) return null
            val win = service?.windowsOnAllDisplays?.get(displayId)?.singleOrNull() ?: return null
            return win.takeIf { it.displayId == displayId && it.id >= 0 &&
                it.type == AccessibilityWindowInfo.TYPE_APPLICATION && !it.isInPictureInPictureMode }
        }

        private fun composeAndSend(): ToolResult {
            var windowId: Int? = null
            var recipient: String? = null
            var reason = "No isolated WhatsApp window appeared. Android may have blocked the launch."
            val end = minOf(deadline, SystemClock.elapsedRealtime() + 8_000)
            while (SystemClock.elapsedRealtime() < end) {
                Thread.sleep(180)
                blocked()?.let { return it }
                val win = window()
                if (windowId != null && win?.id != windowId) return failed("The WhatsApp window changed or was covered.")
                val root = win?.root ?: continue
                reason = "Couldn't identify the WhatsApp chat and message field on the isolated display."
                val nodes = mutableListOf(root)
                try {
                    fun valid(node: AccessibilityNodeInfo) = node.refresh() && node.windowId == win.id &&
                        node.packageName?.toString() == pkg && node.isVisibleToUser && node.isEnabled
                    if (!valid(root)) continue
                    fun find(vararg ids: String): AccessibilityNodeInfo? {
                        val matches = ids.flatMap { root.findAccessibilityNodeInfosByViewId("$pkg:id/$it") }
                        nodes.addAll(matches)
                        return matches.singleOrNull()?.takeIf { n ->
                            valid(n) && ids.any { n.viewIdResourceName == "$pkg:id/$it" }
                        }
                    }
                    val header = find("conversation_contact_name") ?: continue
                    val entry = find("entry") ?: continue
                    val title = header.text?.toString() ?: continue
                    if (!entry.isEditable || entry.isPassword || header.isEditable) continue
                    if (windowId == null) {
                        if (!matchesRecipient(title)) return failed("Couldn't verify the chat header against the approved number.")
                        if (!emptyComposer(entry)) {
                            return failed("The composer already contains a draft or couldn't be read.")
                        }
                        val args = Bundle().apply {
                            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                        }
                        if (!valid(header) || header.text?.toString() != title || !valid(entry) ||
                            !emptyComposer(entry) || window()?.id != win.id) {
                            return failed("The chat changed before composing.")
                        }
                        blocked()?.let { return it }
                        if (!entry.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return failed("Couldn't fill the composer.")
                        windowId = win.id
                        recipient = title
                        continue
                    }
                    if (title != recipient || entry.isShowingHintText || entry.text?.toString() != text) {
                        return failed("The chat or draft didn't match the approval.")
                    }
                    reason = "Couldn't identify a single Send button. Check WhatsApp for an unsent draft."
                    val send = find("send", "send_btn") ?: continue
                    if (!matchesRecipient(title) || !valid(header) || header.text?.toString() != title ||
                        !valid(entry) || !entry.isEditable || entry.isShowingHintText || entry.text?.toString() != text ||
                        !valid(send) || !send.isClickable || window()?.id != windowId) {
                        return failed("Couldn't verify the recipient, draft and Send button in one uncovered window.")
                    }
                    blocked()?.let { return it }
                    if (cancelled()) return stopped()
                    // Never retry a click, even if the service dies while returning the result.
                    val accepted = runCatching { send.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
                    // Give WhatsApp time to consume the click before destroying its activity.
                    // Once attempted, even loss of the window must not trigger a second send.
                    val cleared = accepted && runCatching {
                        SystemClock.sleep(650)
                        valid(entry) && emptyComposer(entry)
                    }.getOrDefault(false)
                    return ToolResult(ActionStatus.DISPATCHED, if (cleared)
                        "WhatsApp cleared the message field on the hidden screen. Delivery unconfirmed."
                    else "Send attempted on the hidden screen. Check WhatsApp before trying again.")
                } finally {
                    @Suppress("DEPRECATION")
                    if (android.os.Build.VERSION.SDK_INT < 33) nodes.forEach { it.recycle() }
                }
            }
            return failed(reason)
        }

        private fun emptyComposer(node: AccessibilityNodeInfo): Boolean =
            node.isEditable && !node.isPassword && (node.isShowingHintText || node.text?.isEmpty() == true ||
                (node.text == null && node.textSelectionStart == 0 && node.textSelectionEnd == 0))

        private fun matchesRecipient(title: String): Boolean = matchesWhatsAppHeader(title, name, digits) {
            if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                return@matchesWhatsAppHeader emptyList()
            }
            context.contentResolver.query(
                Phone.CONTENT_URI, arrayOf(Phone.DISPLAY_NAME, Phone.NORMALIZED_NUMBER, Phone.NUMBER),
                "${Phone.DISPLAY_NAME} = ?", arrayOf(title), null,
            )?.use { rows ->
                buildList {
                    while (rows.moveToNext()) {
                        if (rows.getString(0) != title) return@matchesWhatsAppHeader emptyList()
                        add(rows.getString(1)?.takeIf { it.isNotBlank() } ?: rows.getString(2).orEmpty())
                    }
                }
            }.orEmpty()
        }
    }
}

/** A full number, or an exact contact title that resolves only to the approved number. */
internal fun matchesWhatsAppHeader(title: String, name: String?, digits: String, numbersForTitle: () -> List<String>): Boolean {
    fun matchesNumber(value: String): Boolean {
        val compact = value.filterNot { it == ' ' || it == '\u00a0' || it == '\u202f' || it in "()-." }
        return compact.removePrefix("+") == digits
    }
    if (matchesNumber(title)) return true
    if (title.none { it.isLetter() } || (name != null && name != title)) return false
    val numbers = numbersForTitle()
    return numbers.isNotEmpty() && numbers.all(::matchesNumber)
}
