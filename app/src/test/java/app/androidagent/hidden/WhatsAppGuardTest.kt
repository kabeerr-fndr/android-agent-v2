package app.androidagent.hidden

import app.androidagent.store.ActionStatus
import app.androidagent.tools.ToolResult
import app.androidagent.tools.dispatchWhatsApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsAppGuardTest {
    private val digits = "12025550101"
    private val outcome = ToolResult(ActionStatus.DISPATCHED, "Delivery unconfirmed")

    @Test fun requiresFullNumberNotJustLastDigits() {
        assertTrue(matchesWhatsAppHeader("+1 (202) 555-0101", null, digits) { error("No lookup needed") })
        assertFalse(matchesWhatsAppHeader("2025550101", null, digits) { listOf(digits) })
        assertFalse(matchesWhatsAppHeader("+44 2025550101", null, digits) { listOf(digits) })
    }

    @Test fun exactNameMustStillPointToOnlyTheApprovedNumber() {
        fun matches(title: String, vararg numbers: String) =
            matchesWhatsAppHeader(title, "Aditya Kumar", digits) { numbers.toList() }
        assertTrue(matches("Aditya Kumar", "+$digits", digits))
        assertFalse(matches("Aditya", digits))
        assertFalse(matches("Aditya Kumar"))
        assertFalse(matches("Aditya Kumar", digits, "+12025550102"))
        assertFalse(matches("Aditya Kumar", "+12025550102"))
        assertFalse(matches("Aditya Kumar", digits, ""))
    }

    @Test fun noNotificationAttemptsHiddenDisplayOnce() {
        var attempts = 0
        assertSame(outcome, dispatchWhatsApp(false, { null }) { attempts++; outcome })
        assertEquals(1, attempts)
    }

    @Test fun lockedTrialAlwaysExercisesHiddenDisplay() {
        assertSame(outcome, dispatchWhatsApp(true, { error("Unexpected reply") }) { outcome })
    }

    @Test fun anyReplyOutcomeStopsWithoutFallback() {
        for (status in ActionStatus.values()) {
            val reply = ToolResult(status, "Result")
            assertSame(reply, dispatchWhatsApp(false, { reply }) { error("Second send") })
        }
    }
}
