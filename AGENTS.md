# Working on Android Agent V2

- Read [CONTRIBUTING.md](CONTRIBUTING.md) and trace the closest existing feature from the user request through approval, execution, and result reporting. Identify what you can reuse and which behaviors callers depend on.
- Follow the surrounding Kotlin naming, structure, threading, and error handling. For actions that need approval, use the existing confirmation flow and preserve its handling of refusal, timeout, and competing answers.
- State assumptions that affect the design. Make the smallest complete change for the requested use case. Keep unrelated cleanup out of the diff and introduce abstractions only when they solve a current problem.
- Before implementing, describe an observable outcome and what would count as failure. For device-dependent behavior, record which scenarios ran on a phone and which still need testing.
- In the pull request, explain what changed, how you checked it, and any remaining uncertainty. Keep personal messages and device data out of test evidence.

The [WhatsApp background acceptance test](docs/whatsapp-background-acceptance.md) defines the first V2 experiment. The working principles above draw on the [Karpathy-inspired coding guidelines](https://github.com/multica-ai/andrej-karpathy-skills).
