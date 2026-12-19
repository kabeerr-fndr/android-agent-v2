package app.androidagent.tools

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import app.androidagent.confirm.ConfirmRequest
import app.androidagent.hidden.HiddenWhatsApp
import app.androidagent.notify.NotificationReader
import app.androidagent.runtime.AgentRuntime
import app.androidagent.store.ActionStatus
import java.util.Locale

internal class WhatsAppMessages(private val context: Context) {
    private val prefs = context.getSharedPreferences("hidden_screen", Context.MODE_PRIVATE)

    fun tool() = Tool.prepared("whatsapp_message",
        "Message one WhatsApp contact in the background. Supply the name as spoken or a user-provided number. " +
            "Only use send=false when explicitly asked to open a visible draft.",
        params("name" to str("Saved contact name"), "number" to str("Phone number including country code"),
            "text" to str("Exact message"), "send" to bool("Send after approval, or false to open a visible draft"),
            optional = setOf("name", "number"))) { args ->
        val text = requireNotNull(args.opt("text") as? String) { "What should the message say?" }
        require(text.isNotBlank()) { "What should the message say?" }
        val send = requireNotNull(args.opt("send") as? Boolean) { "Send the message or open a draft?" }
        val recipient = resolveRecipient(context, args.opt("name") as? String, args.opt("number") as? String)
        val digits = internationalDigits(recipient.number)
        val pkg = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull {
            context.packageManager.getLaunchIntentForPackage(it) != null
        } ?: throw IllegalArgumentException("Install WhatsApp first.")

        if (!send) return@prepared PreparedAction(null) { openDraft(pkg, digits, text) }
        val waitForLock = prefs.getBoolean("wait_for_lock", false)
        val who = recipient.name ?: "+$digits"
        val app = if (pkg == "com.whatsapp.w4b") "WhatsApp Business" else "WhatsApp"
        val title = if (waitForLock) "Send to $who on $app after you lock the phone?"
            else "Send a $app message to $who?"
        val details = if (waitForLock) "Lock within 15 seconds after approval.\n" else ""
        PreparedAction(ConfirmRequest(title, details + "To +$digits\n“$text”", "Send")) {
            sendMessage(pkg, digits, recipient.name, text, waitForLock)
        }
    }

    private fun internationalDigits(number: String): String {
        val phone = context.getSystemService(TelephonyManager::class.java)
        val country = phone?.simCountryIso?.takeIf { it.isNotBlank() }
            ?: phone?.networkCountryIso?.takeIf { it.isNotBlank() } ?: Locale.getDefault().country
        val raw = if (number.startsWith("00")) "+" + number.drop(2) else number
        return requireNotNull(PhoneNumberUtils.formatNumberToE164(raw, country.uppercase(Locale.ROOT))) {
            "What's the full WhatsApp number including the country code?"
        }.removePrefix("+")
    }

    private fun sendMessage(pkg: String, digits: String, name: String?, text: String, waitForLock: Boolean): ToolResult {
        val agent = AgentRuntime.get(context).agent
        if (waitForLock) {
            prefs.edit().remove("wait_for_lock").apply()
            val keyguard = context.getSystemService(KeyguardManager::class.java)
            val deadline = SystemClock.elapsedRealtime() + 15_000
            while (!keyguard.isDeviceLocked && SystemClock.elapsedRealtime() < deadline && !agent.cancelled) {
                Thread.sleep(100)
            }
            if (agent.cancelled) return ToolResult(ActionStatus.DECLINED, "Stopped.")
            if (!keyguard.isDeviceLocked || SystemClock.elapsedRealtime() >= deadline) {
                return ToolResult(ActionStatus.FAILED, "The phone didn't lock in time. Nothing was sent.")
            }
        }
        if (agent.cancelled) return ToolResult(ActionStatus.DECLINED, "Stopped.")
        return dispatchWhatsApp(waitForLock, notification = {
            name?.let { NotificationReader.instance?.replyToWhatsApp(pkg, it, digits, text) { agent.cancelled } }
        }, hidden = {
            HiddenWhatsApp(context).send(pkg, digits, name, text, waitForLock) { agent.cancelled }
        })
    }

    private fun openDraft(pkg: String, digits: String, text: String): ToolResult {
        if (!BackgroundTools.awaitScreen(context)) return ToolResult(ActionStatus.FAILED, BackgroundTools.LOCKED)
        val uri = Uri.parse("https://api.whatsapp.com/send?phone=$digits&text=" + Uri.encode(text))
        context.startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return ToolResult(ActionStatus.DISPATCHED, "Asked WhatsApp to open a draft. Nothing was sent.")
    }
}

/** Only a missing reply action permits another path. Even an inconclusive reply consumes this request. */
internal fun dispatchWhatsApp(waitForLock: Boolean, notification: () -> ToolResult?, hidden: () -> ToolResult): ToolResult {
    if (!waitForLock) notification()?.let { return it }
    return hidden()
}
