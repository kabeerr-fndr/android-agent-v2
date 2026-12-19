package app.androidagent.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class RecipientsTest {
    private val aditya = ContactPhone(1, "Aditya Kumar", "+1 (202) 555-0101")

    @Test fun acceptsOneDistinctNumberAndDuplicateRows() {
        val duplicate = aditya.copy(number = "+12025550101")
        assertEquals(Recipient("Aditya Kumar", "+12025550101"),
            selectRecipient("aditya", null, sequenceOf(aditya, duplicate)))
    }

    @Test fun rejectsOtherPeopleAndMultipleNumbers() {
        for (other in listOf(aditya.copy(contactId = 2), aditya.copy(contactId = 2, name = "Aditya Singh"),
            aditya.copy(number = "+12025550102"))) {
            assertThrows(IllegalArgumentException::class.java) {
                selectRecipient("Aditya", null, sequenceOf(aditya, other))
            }
        }
    }

    @Test fun matchesWholeNamePartsAndChecksExplicitNumber() {
        assertThrows(IllegalArgumentException::class.java) {
            selectRecipient("Adi", null, sequenceOf(aditya))
        }
        assertThrows(IllegalArgumentException::class.java) {
            selectRecipient("Aditya", "+12025550102", sequenceOf(aditya))
        }
        assertEquals(Recipient(null, "+12025550101"), selectRecipient(null, "+1 202 555 0101", emptySequence()))
    }

    @Test fun rejectsServiceCodesExtensionsAndIncompleteNumbers() {
        for (input in listOf("112", "911", "*123#", "+12025550101;99", "12025550101,2", "1234567 ext 111",
            "1234567890123456", "123+4567", "")) assertNull(input, normalizePhoneNumber(input))
    }
}
