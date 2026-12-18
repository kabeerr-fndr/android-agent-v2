# WhatsApp background acceptance test

Run this through Android Agent's normal voice interface on a phone with a consenting test recipient. The hidden-screen lab can help diagnose failures. The acceptance test covers the whole path from voice request to receipt.

Before each run, clear any replyable WhatsApp notification for the test contact. Use a distinct, harmless message for each attempt so the recipient can count copies.

| Scenario | What to do | What to check |
| --- | --- | --- |
| Another app in use | Keep another app in front, ask Android Agent to message the test contact, and approve. | Approval identifies the intended recipient and exact text. The other app stays in front, WhatsApp does not take over, and the recipient gets exactly one copy. |
| Phone locked | Lock the phone with the screen off before asking. Try to complete the same flow with a fresh message. | Record whether Android Agent heard the request, how approval was presented, whether the screen woke or an unlock was required, and how many copies arrived. If unlocking was required, record where the locked flow stopped. |
| Approval declined | Ask to send a fresh test message and decline the confirmation. | The recipient gets zero copies. |

Record each run separately. Distinguish Android Agent's reported result from what the recipient observed. Tapping Send establishes an attempt. If delivery is uncertain, report it and stop before retrying. Record counts and observations without including names, phone numbers, private messages, or device dumps.
