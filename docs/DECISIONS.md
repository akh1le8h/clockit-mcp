# Decisions

Choices made while building, so nobody has to guess why. Newest at the bottom of each section. Behaviour itself is described in [RULES.md](RULES.md) and [PROTOCOL.md](PROTOCOL.md).

## Architecture

- **The phone decides when things fire, the server never does.** Alarms have to ring offline, so the phone needs the whole engine anyway. A second one on the server would only disagree with it. The server shows what the phone reported.
- **One Durable Object for everything.** One owner, one phone. Everything is consistent straight away, which matters for lockout and "revoke all". The object uses SQLite, the kind the free plan has.
- **OAuth lives in the Durable Object, not in Cloudflare's OAuth library.** The library keeps tokens in Workers KV, where a revoked token can go on working for a minute. The price is more security code of our own, so it has its own tests and review.
- **Device keys are random bearer keys, not key pairs.** The server makes them, shows them once and stores a hash. The phone keeps its key encrypted with the Android Keystore.
- **Whole rule list on every change.** No deltas to get wrong.
- **Sleep alarms are worked out again at the moment they go off.** Activity only ever moves them later, so nothing has to watch the screen at night.

## Behaviour

- **Default limits for sleep rules are 04:00 and 12:00.** Without any, an afternoon without the phone would end in an alarm at night. The explanation always names them.
- **No known activity means ring at the latest time**, not stay silent.
- **"Already up".** If the sleep alarm would ring only because it reached its latest time, and the owner has clearly slept and is using the phone, it stays silent.
- **One wake per morning.** If the event alarm rings, the sleep alarm for that day is done, and the other way round.
- **Skip next on an interval skips the rest of the day.** Skipping one of eight nudges isn't worth a switch.
- **The 29th to 31st in a shorter month** means its last day. Better a day early than not at all.
- **A one-time rule turns itself off after it fires** and stays in the list until deleted.
- **Repeating notifications stop after 24.**

## Differences from the design

- The Figma file shows an "Asleep" card on Routine and an "In bed before 00:00" streak. Both are left out, as asked.
- Tapping a routine block opens a sheet to correct its category. The design has no screen for it, so it uses the design's bottom sheet and radio rows.
- Before a day is sorted, the totals card says it's waiting for the agent. The design only shows sorted days.

## Building

- The app is compiled and tested in GitHub Actions. The debug APK is signed with a key made for that build, because a signing key doesn't belong in a public repository. An APK from a later run therefore can't be installed over an earlier one unless the repository has a signing key in its secrets (see the README).
