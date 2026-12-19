package app.androidagent.tools

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import app.androidagent.confirm.ConfirmRequest
import app.androidagent.store.ActionStatus
import org.json.JSONObject

class VoiceCalls(private val context: Context) {
    fun tool(): Tool = Tool.prepared("call",
        "Place one phone call after approval. Give a contact name, a phone number, or both. " +
            "Only supply a number if the user specified it.",
        params("number" to str("Full phone number"), "name" to str("Contact name"),
            optional = setOf("number", "name")),
    ) { args ->
        val recipient = resolveRecipient(context, args.optionalString("name"), args.optionalString("number"))
        callBlocker(recipient.number)?.let { throw IllegalArgumentException(it) }
        val request = ConfirmRequest("Call ${recipient.name ?: recipient.number}?",
            listOfNotNull(recipient.name, recipient.number).joinToString("\n"), "Call")
        PreparedAction(request) { placeCall(recipient) }
    }

    private fun JSONObject.optionalString(key: String): String? {
        if (isNull(key)) return null
        return requireNotNull(opt(key) as? String) { "What contact name or phone number should I use?" }
    }

    private fun callBlocker(number: String): String? {
        if (context.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            return "Can you allow Phone access for Android Agent in Settings?"
        }
        val emergency = try {
            context.getSystemService(TelephonyManager::class.java)?.isEmergencyNumber(number)
        } catch (_: RuntimeException) {
            null
        }
        return when (emergency) {
            true -> "I can't make emergency calls. Please dial directly in the Phone app."
            null -> "I couldn't check for emergency numbers. Please dial directly in the Phone app."
            false -> null
        }
    }

    private fun placeCall(recipient: Recipient): ToolResult {
        // Permissions and the network's emergency numbers can change while awaiting approval.
        callBlocker(recipient.number)?.let { return ToolResult(ActionStatus.FAILED, it) }
        val telecom = context.getSystemService(TelecomManager::class.java)
            ?: return ToolResult(ActionStatus.FAILED, "Phone calls aren't available on this device.")
        return try {
            telecom.placeCall(Uri.fromParts("tel", recipient.number, null), Bundle())
            ToolResult(ActionStatus.DISPATCHED, "I asked Android to call ${recipient.name ?: recipient.number}.")
        } catch (_: SecurityException) {
            ToolResult(ActionStatus.FAILED, "Android blocked the call. Check Phone permission in Settings.")
        } catch (_: RuntimeException) {
            ToolResult(ActionStatus.DISPATCHED, "Call attempted. Check your Phone app before trying again.")
        }
    }
}
