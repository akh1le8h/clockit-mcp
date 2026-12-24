# Contributing

Issues and pull requests are welcome. For anything bigger than a fix, open an issue first. Report security problems [privately](SECURITY.md).

## Changing how something behaves

[docs/RULES.md](docs/RULES.md) and [docs/PROTOCOL.md](docs/PROTOCOL.md) are the contract. The server (TypeScript) and the app (Kotlin) both implement it and must agree. So go in this order:

1. Change the contract. If it was a choice, add a line to [docs/DECISIONS.md](docs/DECISIONS.md).
2. Add a case to [docs/vectors](docs/vectors/README.md) that shows the new behaviour. It should fail now.
3. Change both sides that the vector covers until their tests pass.

If the code and the contract disagree, one of them has a bug. Say which one you think it is.

## Before you open a pull request

Run the tests of the parts you touched. The commands are in the [README](README.md#development). GitHub Actions runs all of them.

- Keep pull requests small and about one thing.
- Write text that people see in short, plain sentences. The same goes for commit messages.
- Avoid new dependencies. The laptop script has none and should stay that way.
- Don't commit secrets, real tokens or personal data, not in tests either.
- If you tried something on a real phone, say which one and which Android version.

By contributing you agree that your work is under the [AGPL-3.0](LICENSE).
