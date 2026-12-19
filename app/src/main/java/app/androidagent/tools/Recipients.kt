package app.androidagent.tools

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract.CommonDataKinds.Phone

internal data class Recipient(val name: String?, val number: String)
internal data class ContactPhone(val contactId: Long, val name: String, val number: String)

/** Resolve once before approval. Keep this result for execution even if Contacts changes. */
internal fun resolveRecipient(context: Context, name: String?, number: String?): Recipient {
    if (name.isNullOrBlank()) return selectRecipient(name, number, emptySequence())
    require(context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
        "Can you allow Contacts access or give me just the phone number?"
    }

    // SQLite LIKE folds ASCII case only. Narrow the query, then match literal names in Kotlin.
    val pattern = name.trim().replace(Regex("[^a-zA-Z0-9]+"), "%")
    val unavailable = "I couldn't read your contacts. What phone number should I use?"
    try {
        val cursor = context.contentResolver.query(
            Phone.CONTENT_URI, arrayOf(Phone.CONTACT_ID, Phone.DISPLAY_NAME, Phone.NUMBER),
            "${Phone.DISPLAY_NAME} LIKE ?", arrayOf("%$pattern%"), null,
        ) ?: throw IllegalArgumentException(unavailable)
        return cursor.use { c ->
            val phones = generateSequence {
                if (c.moveToNext()) ContactPhone(c.getLong(0), c.getString(1).orEmpty(), c.getString(2).orEmpty())
                else null
            }
            selectRecipient(name, number, phones)
        }
    } catch (e: IllegalArgumentException) {
        throw e
    } catch (e: RuntimeException) {
        throw IllegalArgumentException(unavailable, e)
    }
}

private val spaces = Regex("\\s+")
private val separators = Regex("[- ().\\u00a0\\u202f\\u2011]")
private val phoneNumber = Regex("\\+?[0-9]{7,15}")

// Strip formatting only. Never turn a service code, post-dial sequence or extension into a number.
internal fun normalizePhoneNumber(raw: String): String? =
    raw.trim().replace(separators, "").takeIf { phoneNumber.matches(it) }

internal fun selectRecipient(name: String?, number: String?, phones: Sequence<ContactPhone>): Recipient {
    val requested = number?.takeIf { it.isNotBlank() }?.let {
        requireNotNull(normalizePhoneNumber(it)) {
            "What full phone number should I use, without service codes or extensions?"
        }
    }
    if (name.isNullOrBlank()) {
        return Recipient(null, requireNotNull(requested) { "What contact name or phone number should I use?" })
    }

    val query = name.trim().replace(spaces, " ")
    val matches = phones.filter {
        val display = it.name.trim().replace(spaces, " ")
        " $display ".contains(" $query ", ignoreCase = true)
    }.filter { requested == null || normalizePhoneNumber(it.number) == requested }.toList()

    require(matches.isNotEmpty()) {
        if (requested != null) "That number doesn't match a saved number for $query. What number should I use?"
        else "I couldn't find a phone number for $query. What's their full name or number?"
    }
    val first = matches.first()
    require(matches.all { it.contactId == first.contactId }) {
        "More than one contact matches $query. What's their full name or phone number?"
    }
    val numbers = matches.map { normalizePhoneNumber(it.number) }.distinct()
    require(numbers.size == 1) { "Which phone number should I use for ${first.name}?" }
    return Recipient(first.name, requireNotNull(numbers.single()) {
        "What's the full phone number for ${first.name}, without service codes or extensions?"
    })
}
