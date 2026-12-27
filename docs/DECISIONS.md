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
- **A browser the owner has signed in with isn't held up by the locks.** Otherwise a stranger with many addresses could keep the owner out with about 30 wrong tries an hour. Only someone who knew the password can have its cookie, and 5 wrong tries end it, so it helps nobody guess.
- **App names and event titles stand in quotes in tool texts**, with their own double quotes turned into single ones, so that they can't go on as if ClockIt were speaking. The structured data has them unchanged.
- **Five wrong codes end the six digits, not the QR code** they belong to. Its secret can't be guessed, and otherwise any stranger could stop every pairing.
- **`/api/pair` refuses requests that another website sent.** They carry an `Origin`, which the app doesn't send.
- **A key that isn't valid gets HTTP 401 at `/api/ws`**, before there is a socket that could close with 4401. An app that is too old gets 426 at `/api/sync`.
- **A long prompt is cut to 80 characters for the title.** The prompt itself is kept whole.
- **The server turns a one-time rule off** when the phone reports it as `finished`, or as dismissed, missed, suppressed or notified. Not at `rang` or `snoozed`, because it may ring again.
- **`routine.correct` takes the correction beside `date` or inside `correction`.**
- **No routine is sent for a day that isn't sorted**, even if it has corrections.
- **Correcting a missed plan to its own title makes it done.** "I did go to the gym."
- **`get_screen_time` and streaks count as the app does** (see "Core"), so that the agent and the phone name the same numbers. `offset` 1 in `get_routine_stats` is the period before.
- **"Remove everything" removes access, not data.** Rules and history stay for the next phone. Deleting the Worker deletes them.
- **The agent waits for a fresh reading.** `get_calendar`, `get_day` and `get_screen_time` ask a connected phone first, for up to 3 seconds.
- **Laptop news goes to the phone 1.5 seconds after the last beat**, so that a hundred late ones arrive as one message.
- **A late report doesn't undo a newer change.** A one-time rule changed after it rang stays on, and a skip set after the phone forgot an older one stays (the op is refused as `outdated`).
- **Taking back the skip of a one-time rule turns it on again**, because skipping its only day had turned it off.
- **A phone was last there when it last said something or sent a ping**, not when its connection was found to be closed. Otherwise routines sent into a dead connection would be lost.
- **The database notes its version, and numbered steps lead from one to the next** (`server/src/db.ts`). A step that was released is never changed. The first servers noted none, so the first step also works on their databases.
- **`get_day` calls minutes "open"** when the agent can judge them: time in apps that depend, and the gaps between sessions, without what the owner corrected. What was judged before stays open there, because `save_routine` replaces it. The answer to `save_routine` says what is still open after it.
- **`set_app_category` changes all the apps it is given or none**, so an unclear name can't leave the agent saying more than happened. It knows the apps of the last 90 days and those the owner has chosen for.
- **`get_calendar` shows what is coming up**, although the phone also reads some days back, for sorting. Earlier days only come when asked for with `from`.
- **A next time that has passed isn't shown to the agent as the next time.** The phone reported it before it went offline, so the answer says that the next one isn't known.

## Behaviour

- **Default limits for sleep rules are 04:00 and 12:00.** Without any, an afternoon without the phone would end in an alarm at night. The explanation always names them.
- **No known activity means ring at the latest time**, not stay silent.
- **"Already up".** If the sleep alarm would ring only because it reached its latest time, and the owner has clearly slept and is using the phone, it stays silent.
- **One wake per morning.** If the event alarm rings, the sleep alarm for that day is done, and the other way round.
- **Skip next on an interval skips the rest of the day.** Skipping one of eight nudges isn't worth a switch.
- **The 29th to 31st in a shorter month** means its last day. Better a day early than not at all.
- **A one-time rule turns itself off after it fires** and stays in the list until deleted.
- **Repeating notifications stop after 24.**

- **The owner says what an app counts as.** Productive, Personal, Wasted, or Depends, which is also what an app is until they choose. The totals follow at once and don't wait for the agent, which judges only Depends and time away from the phone.
- **Totals aren't stored, they're worked out.** Changing an app changes past days too. A correction of a stretch of a day beats the app choice.

## Differences from the design

- The Figma file shows an "Asleep" card on Routine and an "In bed before 00:00" streak. Both are left out, as asked.
- Tapping a routine block opens a sheet to correct its category. The design has no screen for it, so it uses the design's bottom sheet and radio rows.
- Time in apps that depend shows as a fourth, grey part of the totals until the agent has judged it. The design has three.

## Phone

How `android/app` reads the places the contract leaves open.

- **An alarm stays noted as armed until it has been dealt with.** After a crash, a reboot or a change of time, a time in the past goes off at once, and only then is it decided whether it rings (up to 10 minutes late) or was missed.
- **If anything fails or hangs for 12 seconds while an alarm is being dealt with, it rings** with what the system alarm itself carries: title, snooze time and length.
- **What ringing needs is in storage that opens before the first unlock**: rules, activity, and event times without their titles. Day facts, routines, event titles and the device key stay in the usual storage.
- **Phone use isn't known between a reboot and the first unlock.** The phone then uses what it last read, at most a few hours old, usually minutes.
- **A one-time rule that is over** is reported as `finished`, and the server turns it off. The app shows it as off right away. It doesn't send an op for it, because one that arrives late could turn off a rule the agent has set again.
- **A jump of the time zone over an alarm isn't noted as done.** The zone may jump back at a border, and then the alarm is ahead again and rings.
- **The alarm sound begins when the ringing service is in the foreground**, or after 1.5 seconds without it. Android 17 silences sound that begins before, without an error. The vibration starts at once.
- **Alarms that would only vibrate are named, not made loud.** With the alarm volume at 0, or Do Not Disturb blocking alarms, Home and the agent say so. The app doesn't change the owner's volume. Before Android 11 the rules of Do Not Disturb can't be read, so there the volume, which it turns to 0, has to tell.
- **Reminders turned off in Android's settings** are only told to the agent. The owner did that on purpose.
- **An alarm moved to a later time on a day on which it already rang** rings again that day. Sleep and event rules don't: one wake a day.
- **A one-time rule that arrives after its time** is reported as `missed` with the reason `too_late`, and a sync problem says so.
- **Two alarms that ring together** use the shorter snooze and the longer ringing time.
- **In a phone call** an alarm vibrates and is only just audible, and goes on in full after the call.
- **Locking the phone ends an `until: phone_locked` reminder even if the phone is in use again** when the reminder would come back. Quiet times pass over a repetition, they don't end it.
- **A rule that counts phone use** is looked at again at the earliest moment it could be due. That replaces a service that watches the screen.
- **Calendars hidden in the calendar app don't count.**
- **On Android 8** there are no lock events, so the first app after a break counts as an unlock.
- **Unpairing asks whether to keep the rules.** Pairing with another server replaces them.
- **A new server gets the finished days from before the pairing** as well, so the agent has something to look at from the start. What waits goes out in rounds of about 250 KB, because the server takes at most 1 MB at once.
- **A rule list with a lower `rev` than the one on the phone is left out**, except right after pairing. It can happen when a sync over HTTPS is overtaken by the socket.
- **What apps count as is kept on the phone, with or without a server.** Changes always queue, the last one for each app only. After any pairing, the first list from the server is joined with the phone's, and the phone's choice wins. That includes pairing again with the same server, because it may have been set up anew. From then on the server's list is the right one.
- **A server too old for app choices** refuses them, and they stay on the phone. When it sends a list for the first time, after its update, it gets them all.
- **The daily summary** leaves out totals when nothing counted, and doesn't come at all when there is nothing to say.
- **Redirects aren't followed**, so the device key goes to the owner's server and nowhere else.

## Building

- The app is compiled and tested in GitHub Actions. The debug APK is signed with a key made for that build, because a signing key doesn't belong in a public repository. An APK from a later run therefore can't be installed over an earlier one unless the repository has a signing key in its secrets (see the README).
- **Deploying from the Actions page runs only by hand**, takes the Cloudflare token from repository secrets, and hides the server's address, because the logs of a public repository are public.

## Core

How `android/core` reads the places the contract leaves open.

- **A sleep rule without usage access** rings at `not_after`. It has a `next_at` and the note `no_usage_access`. The laptop alone would make it too early.
- **A sleep time that has already passed** while `not_after` is still ahead rings at once, not the next day.
- **An event moved forward so far that its alarm time has passed** rings at once, if the event is still ahead and the rule wasn't changed after that alarm time.
- **A sleep rule beats an event rule only if it can still ring that day.** One whose `not_after` is past, or that would stay silent as `already_up`, doesn't.
- **Without calendar permission at the moment an event alarm goes off**, it rings on what was known before.
- **`done`** joins the reasons for staying silent: the date was already dealt with. `needs_use` is one for device intervals, and isn't reported.
- **Intervals by the clock** first fire one interval after `from`, and at `to` if it fits exactly. Without times, 00:00 counts only if the interval divides the day. Minutes are real minutes when the clocks change.
- **An interval longer than the time between `from` and `to`** would never fire, so it is refused. A phone that has one anyway reports `unsupported`.
- **A laptop is in use** if its last activity is at most 6 minutes old, because the server passes it on every 5.
- **A one-time window in force** has no next start and isn't finished: `next_at` and `note` are both null, with its `date`.
- **A `type` or value the phone can't make sense of** is kept as it came and never fires. A rule without an id is left out, and the others count.
- **Activity ends when the screen goes off**, not when the phone locks, which may be half an hour later. Unlock counts, first unlock and last lock still go by the lock, and so does a reminder "until you lock your phone".
- **A lost lock event**: the phone counts as locked from when the screen went off, if no app came to the front within 30 minutes, the longest a phone waits before it locks.
- **Use in day facts** (sessions, the first 30 minutes) is time with a counted app in front, so an alarm dismissed on ClockIt's own screen isn't use.
- **"Up" and "down" go by the night, not by 04:00.** Somebody who is still up at 04:00 hasn't got up, and hasn't gone to bed either. So a day can stay open until noon the next day.
- **Screen time periods end with the current day, week or month.** 3M is 13 whole weeks, 1Y the last 12 months. Bars for a week or a month show a daily average, so one that has just begun isn't small. A week takes its month label from its Wednesday, as in the design.
- **A week or longer leads with the total**, on Screen time and Statistics, with the average of a day in small text. Changes still compare the average of a day, as a period that isn't over has a smaller total, so they stand by the average. Chart bars stay a daily average.
- **Comparisons need days to compare with**: 3 for a day or a week, 7 for a month, 14 for 3M, 28 for 6M and 1Y.
- **Statistics**: What time counts as is averaged over all days with data, phone time, unlocks and top apps over the days the phone measured, active time over sorted days. Focus is productive time, Active is blocks of kind `body` that weren't missed. A streak is the latest run that reaches into the last seven days shown, as in the design, so a free weekend doesn't hide it.

## Screens

- **Sheets and menus are drawn inside the screen**, not in windows of their own as in Material 3. They look exactly like the design, and one picture shows the whole screen. Back, dragging, tapping beside them and screen readers work as usual.
- **"Done" on a page of the Days sheet applies the choice at once.** Back leads to the list of options instead. Suggested before the first choice are tomorrow, tomorrow's weekday and the one three days later, and that day of the month.
- **Home has one card for the first sleep rule**, and lists the others below, waiting prompts first. If a missing permission can keep an alarm or rule from working, that shows above it, with the way to fix it.
- **"Pair with your agent again" shows the connector URL and the steps.** The design says "Shows a new pairing code", but the code is for the phone. Tapping "Server" opens a sheet with the setup page and "Disconnect".
- **"Apps" is a page the design doesn't have.** It lists what was used in the last 28 days with the time a day and a badge, and opens the design's sheet with radio rows. The totals card on Routine leads there, with a "Choose apps" button in it until the first choice, and so do Settings and "Counts as" on an app's page.
- **Phone sessions show what they count as only after the first choice.** Before that, each would just say "Depends".
- **In Top apps the colour is the app's category**, not the design's blue. An app that depends is grey, with the part the agent called wasted in red.
- **Full-screen alarms have a row in Settings only when they aren't allowed.** The design has no row for them.
- **A phone use dot on the timeline is always orange.** It would look like work if it followed the Ocean accent.
- **In dark mode the accents are lighter, with dark text on them**, because the light ones are too dim to read there.
- **Text on a fixed shape** (days in a calendar, tab names, chart labels) grows less than the rest when the phone's text is large. Things side by side move below each other from 130%.
- **The camera needs a tap first**, since the code can also be typed.
- **Nobody has to connect to look around.** The welcome page has "Look around first", the agent step has "Do this later", and Home has a card to connect. The design has none of these. The app opens on the welcome page only until the owner has been on Home once. Prompts written before pairing are kept and sent afterwards.
- **A phone entry on the timeline shows the time in use**, not from first to last use, which has breaks in it. Under a minute it is left out.
- **The day's limit covers the phone with a window, not with Android's screen lock**, which the owner could open again at once. No device admin and no accessibility service: ClockIt learns which app is in front from usage events, once a second while the screen is on.
- **Limits are for the owner alone.** They aren't synced, so the agent can't loosen them, and nothing about them leaves the phone.
- **"Time's up" has no way round for one app.** The limit can be changed in ClockIt. The day's limit covers ClockIt too, so there the way is the wait and the sentence.
- **"Active a day" is a dash while no day of the period is sorted.** Only the agent knows what was exercise, and "0m" would claim there was none. The other numbers on Statistics come from the phone and the owner's app choices.
- **Screens are drawn in tests** (`ScreenshotTest`), and the Screens workflow puts the pictures into an artifact and small copies into its log.
