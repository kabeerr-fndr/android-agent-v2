package app.androidagent.confirm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpokenApprovalTest {
    @Test fun onlyWholeAffirmationsApprove() {
        for (answer in listOf("YES!", " Yes, please. ", "send it", "theek hai", "go ahead")) {
            assertEquals(answer, true, SpokenApproval.parse(answer))
        }
    }

    @Test fun refusalsOverrideCommandWords() {
        for (answer in listOf("Don’t send", "don't call", "do not send it", "no, yes", "yes... no wait",
            "I'm not sure", "cancel the call", "nahi bhej do")) {
            assertEquals(answer, false, SpokenApproval.parse(answer))
        }
    }

    @Test fun questionsAndIncompleteAnswersNeverApprove() {
        for (answer in listOf("", "Did you send it?", "yes but", "call someone else", "is that right?")) {
            assertNull(answer, SpokenApproval.parse(answer))
        }
    }
}
