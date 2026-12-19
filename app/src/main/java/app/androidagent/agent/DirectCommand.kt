package app.androidagent.agent

import org.json.JSONObject

/** Explicit single-action phrases can use the normal approved tools without a model round trip. */
internal data class DirectCommand(val recipient: String, val message: String? = null) {
    val tool: String get() = if (message == null) "call" else "whatsapp_message"

    fun arguments(): JSONObject = JSONObject().apply {
        put(if (recipient.any(Char::isLetter)) "name" else "number", recipient)
        if (message != null) {
            put("text", message)
            put("send", true)
        }
    }

    companion object {
        private val call = Regex("""(?:please\s+)?call\s+([\p{L}\p{M}\p{N} +()'’.-]+?)\.?""", RegexOption.IGNORE_CASE)
        private val whatsapp = Regex(
            """(?:please\s+)?(?:send\s+(?:a\s+)?)?whats\s*app(?:\s+message)?(?:\s+to)?\s+(.+?)(?:,?\s+saying[,:]?\s+|:\s*)(.+)""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

        fun parse(request: String): DirectCommand? {
            val text = request.trim()
            val message = whatsapp.matchEntire(text)
            if (message != null) {
                val who = message.groupValues[1].trim()
                val body = message.groupValues[2].trim()
                if (who.isEmpty() || body.isEmpty()) return null
                return DirectCommand(who, body)
            }
            val who = call.matchEntire(text)?.groupValues?.get(1)?.trim() ?: return null
            if (who.contains("whatsapp", ignoreCase = true) || who.none(Char::isLetterOrDigit)) return null
            return DirectCommand(who)
        }
    }
}
