package app.androidagent.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DirectCommandTest {
    @Test fun spokenCallKeepsFullName() {
        assertEquals(DirectCommand("Aditya Kumar"), DirectCommand.parse(" Please call Aditya Kumar. "))
        assertEquals("call", DirectCommand.parse("call Aditya")?.tool)
    }

    @Test fun acceptsSpokenAndTypedWhatsAppRequests() {
        val expected = DirectCommand("Aditya", "I'm outside, call me.")
        for (request in listOf("WhatsApp Aditya saying I'm outside, call me.",
            "Send a WhatsApp message to Aditya, saying I'm outside, call me.",
            "Whats App Aditya: I'm outside, call me.")) {
            assertEquals(expected, DirectCommand.parse(request))
            assertEquals("whatsapp_message", DirectCommand.parse(request)?.tool)
        }
    }

    @Test fun preservesSpecialCharactersAndPunctuationInMessage() {
        val body = "It's 8:30 & 50% off! 🧁\nA + B"
        assertEquals(DirectCommand("+1 202 555 0101", body),
            DirectCommand.parse("WhatsApp +1 202 555 0101 saying $body"))
    }

    @Test fun leavesAmbiguousActionsAndQuotedCommandsAlone() {
        for (request in listOf("Don't call Aditya", "Remind me to call Aditya", "Call Aditya on WhatsApp",
            "Who called?", "Call *123#", "WhatsApp Aditya saying ", "WhatsApp Aditya", "Call")) {
            assertNull(request, DirectCommand.parse(request))
        }
    }
}
