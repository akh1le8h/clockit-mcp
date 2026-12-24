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

## Core

How `android/core` reads the places the contract leaves open.

- **A sleep rule without usage access** rings at `not_after`. It has a `next_at` and the note `no_usage_access`. The laptop alone would make it too early.
- **A sleep time that has already passed** while `not_after` is still ahead rings at once, not the next day.
- **An event moved forward so far that its alarm time has passed** rings at once, if the event is still ahead and the rule wasn't changed after that alarm time.
- **A sleep rule beats an event rule only if it can still ring that day.** One whose `not_after` is past, or that would stay silent as `already_up`, doesn't.
- **Without calendar permission at the moment an event alarm goes off**, it rings on what was known before.
- **`done`** joins the reasons for staying silent: the date was already dealt with. `needs_use` is one for device intervals, and isn't reported.
- **Intervals by the clock** first fire one interval after `from`, and at `to` if it fits exactly. Without times, 00:00 counts only if the interval divides the day. Minutes are real minutes when the clocks change.
- **An interval longer than the time between `from` and `to`** never fires. It is reported as `unsupported`.
- **A laptop is in use** if its last activity is at most 6 minutes old, because the server passes it on every 5.
- **A one-time window in force** has no next start and isn't finished: `next_at` and `note` are both null, with its `date`.
- **A `type` or value the phone can't make sense of** is kept as it came and never fires. A rule without an id is left out, and the others count.
- **A lost lock event**: the phone counts as locked from when the screen went off, if no app came to the front after that.
- **Use in day facts** (sessions, the first 30 minutes) is time with a counted app in front, so an alarm dismissed on ClockIt's own screen isn't use. A day is final at 04:00.
- **Screen time periods end with the current day, week or month.** 3M is 13 whole weeks, 1Y the last 12 months. Bars for a week or a month show a daily average, so one that has just begun isn't small. A week takes its month label from its Wednesday, as in the design.
- **Comparisons need days to compare with**: 3 for a day or a week, 7 for a month, 14 for 3M, 28 for 6M and 1Y.
- **Statistics**: Focus is productive time, Active is blocks of kind `body` that weren't missed. A streak is the latest run that reaches into the last seven days shown, as in the design, so a free weekend doesn't hide it.
