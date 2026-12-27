# The rule model

ClockIt has one kind of thing: a **rule**. An alarm, a reminder, a quiet period and "wake me 8 hours after I fall asleep" are all rules. A rule says **when**, **how** and **repeat**.

The server stores rules and is the authority on what they say. The phone is the only place that works out *when a rule fires*, so everything keeps working offline. The server never computes a fire time. It shows the one the phone reported.

This file is the contract. `server/` (TypeScript) and `android/core` (Kotlin) implement it, and both test against `docs/vectors/*.json`. If code and this file disagree, one of them has a bug.

## Conventions

| Thing | Format |
|---|---|
| Instant | integer, milliseconds since the Unix epoch (UTC) |
| Clock time | `"HH:MM"`, 24 hour, in the phone's current time zone |
| Date | `"YYYY-MM-DD"`, in the phone's current time zone |
| Weekday | `"mon" "tue" "wed" "thu" "fri" "sat" "sun"` |
| Id | 1 to 64 characters of `[A-Za-z0-9_-]` |

Unknown fields are ignored when reading. Unknown `type` values are rejected on write. A phone that receives a type it doesn't know keeps the rule, shows it, and reports `next_at: null` with the note `unsupported`.

DST and time zones: rules mean wall-clock time where the phone is now. A clock time that doesn't exist (spring forward) fires at the first valid instant after it. One that occurs twice fires on the first. On a time zone change, everything is recomputed.

## Rule

```jsonc
{
  "id": "r_8f3k2m",
  "version": 4,               // server-assigned, +1 on every change
  "status": "active",         // "active" | "waiting"
  "title": "Wake after 8h of sleep",   // 1 to 80 characters
  "enabled": true,
  "when":   { "type": "sleep", "after_min": 480, "not_before": "06:00", "not_after": "09:00" },
  "how":    { "type": "alarm", "snooze_min": 10, "stop_after_min": 10 },
  "repeat": { "type": "daily" },
  "skip_date": null,          // date of the one occurrence day to skip, or null
  "prompt": null,             // what the owner typed on the phone, kept for reference
  "created_at": 1797000000000,
  "updated_at": 1797000000000
}
```

At most 200 rules. A prompt is 1 to 1000 characters.

### Waiting rules

"New rule" on the phone creates a rule with `status: "waiting"`, a `prompt`, a `repeat` and no `when` or `how` (both `null`). Its `title` is the prompt. It never fires. It becomes active when the agent fills in `when` and `how` with `update_rule`. If the agent leaves out `repeat`, the days the owner picked are kept.

On Home a waiting rule is a row without a switch, with the subtitle "Waiting for your agent". **Every** tool answer mentions waiting prompts (see PROTOCOL.md).

## When

| `type` | Fields | Fires |
|---|---|---|
| `time` | `at` | at that clock time |
| `sleep` | `after_min` 60–960, `not_before`, `not_after` | `after_min` after sleep start, held inside the two clock times |
| `event` | `before_min` 0–720, `not_before` (optional, or `null`) | that long before the first calendar event of the day |
| `interval` | `every_min` 5–1440, `during` `"always" \| "phone" \| "laptop"`, `from`, `to` (both or neither, `from` earlier than `to`, and `every_min` must fit between them) | each time that much time has passed |
| `window` | `from`, `to` | is in force between the two times. `to` ≤ `from` means it ends the next day |

`sleep` defaults: `not_before` `"04:00"`, `not_after` `"12:00"`. `not_before` must be earlier than `not_after`.

## How

| `type` | Fields | Does |
|---|---|---|
| `alarm` | `snooze_min` 1–60 (10), `stop_after_min` 1–60 (10) | rings full screen on the alarm stream |
| `notify` | `message` (optional, 200), `again_every_min` 1–240 (optional), `until` `"phone_locked" \| "dismissed"` (optional) | shows a notification. With `again_every_min`, repeats until the condition holds, at most 24 times |
| `mute` | none | silences `notify` rules while a window is in force. Alarms always ring |

Allowed pairs: `window` goes with `mute` and nothing else, and `mute` with `window` and nothing else. `again_every_min` and `until` come together or not at all. `sleep` and `event` normally use `alarm`, but `notify` is valid.

## Repeat

| `type` | Fields | Days it applies |
|---|---|---|
| `once` | `date` | that date |
| `daily` | | every day |
| `weekdays` | | Monday to Friday |
| `days` | `days`, 1 to 7 distinct weekdays, stored Monday first | those days |
| `monthly` | `day`: 1–31 or `"last"` | that day of the month. In a shorter month, 29, 30 and 31 mean its last day |

The **occurrence date** is the local date on which the rule fires. "Weekdays at 00:30" fires in the first half hour of Monday, Tuesday and so on. For a `window` it is the date on which the window starts.

A `once` rule that has fired, been skipped or been missed turns itself off (`enabled: false`). It isn't deleted.

## Skip next

"Skip next" sets `skip_date` to the date of the next occurrence. That day is passed over, and the rule goes on with the following one. For an `interval`, the rest of that day is skipped. The phone clears `skip_date` once the date is in the past. Changing `when` or `repeat` clears it too.

## Activity

Activity is a list of `[from, to]` instants. There are two sources:

- **phone**: from unlock to the screen going off, read from Android usage events. The phone may lock later. If the screen comes on again before it has locked and an app is in front, activity goes on from there. A screen that only lights up, for a notification or without an unlock, is not activity. A phone without a lock screen has no unlocks and locks. There, activity is from the screen going on, if an app comes to the front, to the screen going off, and each of those counts as an unlock. The phone counts as having no lock screen when nothing says it was unlocked or locked, or when the screen was off for more than 30 minutes without locking.
- **laptop**: from the heartbeat script, by way of the server.

Before use, clip both lists to `now`, merge them, and join intervals that overlap or touch.

An open interval (phone unlocked right now) ends at `now`.

## Sleep start

**Sleep start is the end of the last phone or laptop activity**, except that short uses during the night don't move it.

Constants: `ASLEEP_AFTER` = 60 min, `SHORT_USE` = 15 min, `NIGHT_BUDGET` = 15 min.

Walk through the merged intervals in order, with `start = null` and `ignored = 0`. For each interval `[a, b]`:

1. If `start` is null: `start = b`.
2. Otherwise, if `a - start >= ASLEEP_AFTER` **and** `b - a < SHORT_USE` **and** `ignored + (b - a) <= NIGHT_BUDGET`: ignore it. `ignored += b - a`. `start` stays.
3. Otherwise: `start = b` and `ignored = 0`.

`start` at the end is the sleep start. Look back 36 hours. With no activity at all in that time, sleep start is unknown and a `sleep` rule rings at `not_after`, because a late alarm is better than none.

The person counts as **asleep** when `now - start >= ASLEEP_AFTER`. The app says "asleep since 23:12" only then.

## When a sleep rule fires

For occurrence date `D`:

`fire(D) = clamp(sleep_start + after_min, D at not_before, D at not_after)`

`D` is the first applicable date (repeat, skip, not already done) whose `not_after` is still ahead.

Later activity can only push the result later, never earlier, so the phone arms the alarm for the current answer and **works it out again when the alarm goes off**. If the new answer is more than a minute away, it re-arms instead of ringing. That is what makes the rule work offline and without a service that watches the screen. Before deciding, the phone tries for up to 5 seconds to fetch fresh laptop activity. Without a connection it uses what it has.

**Already up.** When the alarm would ring at `not_after` *because of the clamp* (`sleep_start + after_min > D at not_after`), it stays silent if both are true: the last activity ended less than 60 minutes ago, and there was a gap of 3 hours or more between two activities that ended after `D at 00:00` minus 6 hours. That person slept and is up. The occurrence is reported as `suppressed` with reason `already_up`. In every other doubtful case, it rings.

## When an event rule fires

For occurrence date `D`, take the calendar events that start on `D`, are not all-day, are not cancelled, and that the owner hasn't declined. The first one starts at `E`:

`fire(D) = max(E - before_min, D at not_before)`

If that puts the alarm after `E`, use `E`. No event means no alarm that day. If `E - before_min` falls on the day before, it fires then, and `D` is still the occurrence date.

**With a sleep rule.** Only one of the two wakes the owner on a given date. If an enabled `sleep` rule with an `alarm` applies to `D`, the event rule rings only if its time is *earlier* than the sleep rule's time, both worked out at the moment the event rule goes off. Otherwise it is `suppressed` with reason `sleep_rule_earlier`. When the event rule does ring, the sleep rule is done for `D`. This applies only to event rules whose `how` is `alarm`.

Reading the calendar is optional and never writes. The phone reads it at the calendar check time (Settings, default 22:00, can be off), when the app opens, when the agent asks, and again when an event alarm goes off, in case the event moved. Without calendar permission the rule reports `next_at: null` with the note `no_calendar`.

## Intervals

- `always`: fires every `every_min` minutes counted from `from`, or from 00:00 if there is none, on applicable days.
- `phone` / `laptop`: counts minutes of activity on that device since the last time it fired, was enabled, or since a break of 15 minutes or more, whichever is latest. Fires when the count reaches `every_min`. Outside `from`–`to`, nothing is counted.

For `laptop` the phone only knows what the server sends. When it's offline, it doesn't fire. `next_at` is an estimate while the device is in use, else `null` with the note `needs_use`.

## Ringing

- Switching a rule off ends its snooze and its repeating notification, unless its repeat is `once`, because that one turns itself off after it has gone off. Deleting a rule always ends them.
- Dismiss ends it. Snooze rings again after `snooze_min`. An unanswered alarm stops after `stop_after_min`, and is reported as `missed`.
- `until: "phone_locked"` looks at the phone only. If the phone is locked when the rule goes off, nothing is shown.
- Two alarms at the same minute ring as one, showing both titles.
- An alarm whose time passed while the phone was off rings at boot if it is at most 10 minutes late. Otherwise it is reported as `missed` and a notification says so. The time that counts is the one worked out then: a sleep alarm set for 06:45 whose owner used the phone until 00:30 is still ahead at 07:15. The same goes for an alarm that a new time zone jumps over.

## Plain words

The rule page shows an explanation, and Home shows a subtitle. They are generated from the rule, never written by the agent, so they always say what will happen. Both implementations produce the same text (`docs/vectors/explain.json`).

Durations: `45 minutes`, `1 hour`, `8 hours`, `1 hour 30 minutes`. Times are 24 hour. Dates are `Mon 14 Dec`.

**Repeat phrase**, `{days}`: `every day`, `on weekdays`, `on Mon and Thu`, `on Mon, Wed and Fri`, `on the 14th of every month`, `on the last day of every month`, `on Mon 14 Dec`.

**Verb**, `{does}`: alarm `rings`, notify `sends a notification`.

| When | Explanation |
|---|---|
| `time`, once | `This {does} once, on Mon 14 Dec at 08:00.` |
| `time` | `This {does} at 00:30 {days}.` |
| `sleep` | `This {does} 8 hours after you last used your phone or laptop{, days}. Unlocks under 15 minutes don't count, and it never {does} before 06:00 or after 09:00.` |
| `event` | `This {does} 1 hour before the first event in your calendar{, days}{, but never before 06:00}. All-day events don't count{, and if your wake alarm is earlier, that one rings instead}.` |
| `interval`, always | `This {does} every 2 hours {days}{, between 09:00 and 18:00}.` |
| `interval`, device | `This {does} after every 2 hours on your laptop {days}{, between 09:00 and 18:00}. A break of 15 minutes starts the count again.` |
| `window` | `This keeps reminders quiet from 23:00 to 07:00 {days}. Alarms still ring.` |
| waiting | `Your agent hasn't read this yet. It won't start by itself.` |

For `sleep` and `event`, `{, days}` is left out when the repeat is `daily`; otherwise it's a comma, a space and the repeat phrase. The part about the wake alarm appears only when `how` is `alarm`.

With `again_every_min`, the sentence that ends with the days continues, `, then again every 10 minutes until you lock your phone.` followed by ` Laptop activity doesn't count.`, or `, then again every 10 minutes until you dismiss it.` For `sleep` and `event`, it's a sentence of its own at the end: `It repeats every 10 minutes until you dismiss it.` (or `until you lock your phone.`)

**Subtitle** (static part, both sides):

| When | Subtitle |
|---|---|
| `time` | `Every day at 06:30`, `Weekdays at 06:30`, `Mon, Thu at 06:30`, `On the 14th at 06:30`, `Last day of the month at 06:30`, `Mon 14 Dec at 08:00` |
| `sleep` | `8 hours after sleep starts` |
| `event` | `1 hour before` |
| `interval` | `Every 2 hours`, `Every 2 hours on my laptop`, `Every 2 hours on my phone` |
| `window` | `23:00 to 07:00` |
| waiting | `Waiting for your agent` |

The app adds what only it knows: `07:12 · asleep since 23:12` for a sleep rule, `1 hour before · next Tue 06:30` for an event rule, and `Tomorrow at 08:00` for a one-time rule that is today or tomorrow.

## Icons

Chosen from the rule: `sleep` moon, `event` calendar, `window` clock, waiting agent, `time` with alarm → alarm, `until: "phone_locked"` → lock, every other `notify` → bell, `interval` with alarm → alarm.

## Screen time limits

Limits aren't rules. The owner sets them in the app, and they stay on the phone: neither the server nor the agent knows them.

A **limit day** runs from 04:00 to 04:00. What counts is the time an app has been in front with the screen on, as in screen time. Calls and the clock app don't count.

| Limit | Choices | When it is reached |
|---|---|---|
| For one app | 15 minutes to 3 hours a day | "Time's up" covers that app. "Close" goes to the home screen |
| For the day | 30 minutes to 8 hours of all apps together | "Time's up" covers the whole phone, ClockIt included |

**What the day's limit leaves free:** the phone app, a call that rings and the app it is held in, ringing alarms, the clock app and the lock screen.

**Getting back in** takes a wait of 5 minutes and then typing a sentence. The phone is then free for 15 minutes, after which it is covered again. The sentence can be typed for 10 minutes after the wait; later the wait starts over. An app's own limit still holds meanwhile.

Limits need usage access and "Display over other apps". Without either, nothing is covered. This is a help, not a lock: Android always lets the owner switch it off, stop the app or remove it.
