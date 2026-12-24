# Decisions

Choices made while building, so nobody has to guess why. Newest at the bottom of each section. Behaviour itself is described in [RULES.md](RULES.md) and [PROTOCOL.md](PROTOCOL.md).

## Architecture

- **The phone decides when things fire, the server never does.** Alarms have to ring offline, so the phone needs the whole engine anyway. A second one on the server would only disagree with it. The server shows what the phone reported.
- **One Durable Object for everything.** One owner, one phone. Everything is consistent straight away, which matters for lockout and "revoke all". The object uses SQLite, the kind the free plan has.
- **OAuth lives in the Durable Object, not in Cloudflare's OAuth library.** The library keeps tokens in Workers KV, where a revoked token can go on working for a minute. The price is more security code of our own, so it has its own tests and review.
- **Device keys are random bearer keys, not key pairs.** The server makes them, shows them once and stores a hash. The phone keeps its key encrypted with the Android Keystore.
- **Whole rule list on every change.** No deltas to get wrong.
- **Sleep alarms are worked out again at the moment they go off.** Activity only ever moves them later, so nothing has to watch the screen at night.

## Server

- **The laptop and the phone are told apart by their key.** A phone key can't post laptop activity and a laptop key can't sync.
- **Referrer policy is `same-origin`, not `no-referrer`.** With `no-referrer`, browsers send `Origin: null` with form posts, and the `Origin` check would refuse every form. Other sites get no referrer either way.
- **A bad authorization request is shown as a page, never sent back by redirect.** Anyone can register an app, so an automatic redirect would make the server an open redirector. The browser is only sent to an app after the owner pressed Allow or Cancel.
- **A code is spent by the first try**, also when the PKCE proof is wrong. Two refresh tokens that came from the same one within the 30 seconds may not both be used later: that revokes the sign-in.
- **Signing out agents keeps their registration**, so an agent can sign in again without being added from scratch. When 50 are registered, a new one takes the place of the oldest that isn't signed in.
- **Pairing also locks an address** after 10 wrong tries, whatever happened to the code. That is the `429 locked` in the protocol.
- **A key that isn't valid gets HTTP 401 at `/api/ws`**, before there is a socket that could close with 4401. An app that is too old gets 426 at `/api/sync`.
- **A long prompt is cut to 80 characters for the title.** The prompt itself is kept whole.
- **The server turns a one-time rule off** when the phone reports it as `finished`, or as dismissed, missed, suppressed or notified. Not at `rang` or `snoozed`, because it may ring again.
- **`routine.correct` takes the correction beside `date` or inside `correction`.**
- **No routine is sent for a day that isn't sorted**, even if it has corrections.
- **Correcting a missed plan to its own title makes it done.** "I did go to the gym."
- **`get_screen_time` counts back from today** (`week` is the last 7 days, `month` 30), because a calendar week says little on a Monday. `get_routine_stats` uses calendar periods, and its `offset` 1 is the period before.
- **A streak still runs when it has the newest sorted day before today**, if that is at most two days ago. Other days without the habit, sorted or not, end it.
- **"Remove everything" removes access, not data.** Rules and history stay for the next phone. Deleting the Worker deletes them.
- **The agent waits for a fresh reading.** `get_calendar`, `get_day` and `get_screen_time` ask a connected phone first, for up to 3 seconds.
- **Laptop news goes to the phone 1.5 seconds after the last beat**, so that a hundred late ones arrive as one message.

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
