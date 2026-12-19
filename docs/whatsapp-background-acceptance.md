# Android Agent V2: WhatsApp and phone tests

Use a consenting test contact with a unique saved name and one number, preferably including the country code. Replace “Aditya” in the examples with that name. These are **real calls and messages** once approved. Decline the first attempt at each and verify that nothing happened.

## Setup

1. Install the [V2 debug APK](../README.md) on an arm64 phone running Android 12 or newer. It installs alongside V1. Open **Android Agent V2**.
2. Allow Microphone, Contacts, Phone (for calls) and Android Agent's own notifications (for background approval, Stop and results). Calendar, location and SMS are not needed. No sign-in or default assistant change is required for the example phrases.
3. For **WhatsApp only**, start Shizuku using wireless debugging. In V2, open **Settings → Hidden screen test (Shizuku, experimental) → Grant Shizuku**. Enable **Android Agent V2 actions** in Android Accessibility settings. Return to the lab and check for **Ready**. You don't need to run the lab diagnostics to send.
4. To test without an incoming WhatsApp notification, leave Android Agent's **Notification access** off. This is separate from allowing the app to show its own notifications. With notification access enabled, a matching reply action can be used first. Shizuku creates the secondary display; Accessibility is still required to operate WhatsApp there.

## Try a command

Use **Tap to talk** or type the command in Android Agent first. If the name is ambiguous, repeat the full command with a unique full name or full phone number. Check the number and any message text before approving.

- **“Call Aditya”** requests a normal carrier call, not a WhatsApp call. It needs neither Shizuku nor Accessibility. Check that declining places no call and approving rings the intended phone once. Android may show a SIM choice or call screen. A request handed to Android does not prove the call connected.
- **“WhatsApp Aditya saying I'm on my way”** requests a send. Start with WhatsApp off the main screen, already signed in, with no existing draft in the chat. A blocked or uncertain attempt may leave an unsent draft; inspect it before another test.

For voice while using another app, tap **Background mic → Start** in V2, switch apps or lock within 30 seconds, then speak immediately. This arms **one command**, not an always-on wake word. Use the Android Agent notification to approve, cancel or stop. Approval requires an unlocked phone.

## WhatsApp background acceptance test

Before each run, clear any replyable WhatsApp notification for the test contact. Use a distinct, harmless message for each attempt so the recipient can count copies.

| Scenario | What to do | What to check |
| --- | --- | --- |
| Another app in use | Keep another app in front, ask Android Agent to message the test contact, and approve. | Approval identifies the intended recipient and exact text. The other app stays in front, WhatsApp does not take over, and the recipient gets exactly one copy. |
| Phone locked | Lock the phone with the screen off before asking. Try to complete the same flow with a fresh message. | Record whether Android Agent heard the request, how approval was presented, whether the screen woke or an unlock was required, and how many copies arrived. If unlocking was required, record where the locked flow stopped. |
| Execution after locking | In the hidden screen test, turn on **Wait for lock on next WhatsApp send**. Ask while unlocked, approve, then lock within 15 seconds. | This separate test forces the hidden display path after approval. Check whether Android allows it while locked and whether exactly one copy arrives. If the phone doesn't lock in time, expect no attempt. |
| Approval declined | Ask to send a fresh test message and decline the confirmation. | The recipient gets zero copies. |

Record each run separately. Distinguish Android Agent's reported result from what the recipient observed. Tapping Send establishes an attempt. If delivery is uncertain, report it and stop before retrying. Record counts and observations without including names, phone numbers, private messages, or device dumps.
