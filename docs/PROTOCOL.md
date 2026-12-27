# The wire protocol

How the server, the phone, the laptop script and the agent talk to each other. Formats of times, dates and ids, and the rule object, are in [RULES.md](RULES.md). Protocol version: **1**.

```
 agent ──MCP over HTTPS, OAuth──▶ ┌────────────────────┐ ◀──WebSocket, device key── phone
                                  │ Worker + one       │
 owner's browser ──/setup───────▶ │ Durable Object     │ ◀──HTTPS, device key────── laptop script
                                  └────────────────────┘
```

The Worker only routes. One SQLite-backed Durable Object (`Hub`, name `"owner"`) holds all state and answers every request.

## Routes

| Route | Who | Auth |
|---|---|---|
| `GET /` | anyone | none. Says this is a ClockIt server, links to `/setup`. Shows no data |
| `GET /health` | anyone | none. `{"ok":true,"name":"clockit","proto":1}` |
| `GET /setup`, `POST /setup/*` | owner | owner password, then a session cookie |
| `GET /.well-known/oauth-protected-resource` and `…/mcp` | agent | none |
| `GET /.well-known/oauth-authorization-server` | agent | none |
| `POST /oauth/register` | agent | none, rate limited |
| `GET, POST /oauth/authorize` | owner | owner password every time |
| `POST /oauth/token`, `POST /oauth/revoke` | agent | client and PKCE |
| `POST /mcp` | agent | OAuth access token |
| `POST /api/pair` | phone | pairing code or secret |
| `GET /api/ws` | phone | device key |
| `POST /api/sync` | phone | device key |
| `POST /api/activity` | laptop | device key |

Errors from `/api/*` are `{"error":"code","message":"plain words"}` with a fitting status. Bodies over 1 MB get 413.

## Keys

Every secret is made by the server from 32 random bytes (base64url), shown once, and stored only as a SHA-256 hash.

| Key | Looks like | Lives |
|---|---|---|
| Device key | `ckd_<deviceId>_<secret>` | until removed |
| Access token | `cka_…` | 1 hour |
| Refresh token | `ckr_…` | 60 days, replaced on every use |
| Authorization code | `ckc_…` | 2 minutes, one use |
| Setup session | cookie `__Host-clockit` | 1 hour |
| Known browser | cookie `__Host-clockit-browser` | 180 days after the last sign-in |
| QR pairing secret | in the QR code | 10 minutes, one use |
| Pairing code | 6 digits | 10 minutes, one use, dead after 5 wrong tries |

Device keys are sent as `Authorization: Bearer ckd_…`, never in a URL.

## Pairing

1. The owner signs in at `/setup` and sees a QR code and a 6-digit code. Both belong to the same pairing session. A new one replaces the old one.
2. The QR code holds `clockit://pair?v=1&u=<https origin, URL-encoded>&s=<secret>`.
3. The phone sends `POST /api/pair`:
   ```json
   { "secret": "…", "name": "Pixel 9", "kind": "phone", "app": "0.1.0" }
   ```
   or `"code": "482913"` in place of `secret`.
4. `200 { "device_id": "d_…", "key": "ckd_…", "server": "https://…", "mcp_url": "https://…/mcp" }`. `403 bad_code` for wrong, used and expired codes alike. `429 locked` with `Retry-After`.

One phone at a time. Pairing a new phone replaces the old one, whose socket is closed with 4401. The setup page says so before showing the code, and shows when a phone has paired.

The laptop key is made on `/setup` ("Add a laptop") and shown once, inside the command to run. There can be up to 5 laptops.

**The app accepts only `https://` addresses**, with `http://` allowed for `localhost` and `10.0.2.2` in debug builds.

## Phone connection

`GET /api/ws` upgrades to a WebSocket with the device key in the header. Frames are JSON objects with a `type`. Two plain strings are special: the phone sends `ping`, and the runtime answers `pong` without waking the Durable Object. Unknown message types are ignored.

`POST /api/sync` carries the same messages, for when the socket is down: `{"messages":[…]}` in, `{"messages":[…]}` out. The server handles both with the same code. `hello` must come first in both.

Close codes: `4401` the key is no longer valid (the app shows "Pair again" and **keeps ringing its alarms**), `4408` replaced by a newer connection of the same device, `4426` the app is too old.

Reconnect after 1, 2, 4 … up to 300 seconds, with jitter, and at once when the network returns or the app opens. Without a socket, sync over HTTP every 15 minutes.

### Phone to server

```jsonc
{ "type": "hello", "proto": 1, "app": "0.1.0", "rev": 41, "tz": "Asia/Kolkata",
  "permissions": { "notifications": true, "full_screen": true, "exact_alarms": true, "usage": true, "calendar": false, "battery": false,
                   "alarm_sound": true, "reminders": true } }

// Something the owner did. op_id makes a resend harmless
{ "type": "op", "op_id": "o_…", "at": 1797…, "op": "rule.create", "data": { "id": "r_…", "prompt": "…", "repeat": {…} } }

// What the phone will really do. Sent after every change to rules or fire times
{ "type": "armed", "rev": 42, "sleep_start": 1797… /* or null; only while asleep */,
  "rules": [ { "id": "r_…", "version": 4, "next_at": 1797…, "date": "2026-12-14", "note": null } ] }

{ "type": "fired", "id": "f_…", "rule_id": "r_…", "at": 1797…, "date": "2026-12-14",
  "result": "rang" /* rang | notified | dismissed | snoozed | missed | suppressed */, "reason": null }

{ "type": "day", "date": "2026-12-13", "data": { /* Day facts, below */ } }

// Seven days back, to compare a day with what was planned, today, and 13 days ahead. "to" is the last day it covers
{ "type": "calendar", "read_at": 1797…, "from": "2026-12-07", "to": "2026-12-27",
  "events": [ { "id": "…", "title": "Design review", "start": 1797…, "end": 1797…, "all_day": false, "declined": false, "calendar": "Work" } ] }
```

`permissions` is open-ended: the server keeps every name with a yes or no, and one it doesn't get counts as fine. `alarm_sound` is false when alarms would only vibrate right now, because the alarm volume is 0 or Do Not Disturb blocks alarms. `reminders` is false when the owner has turned off the channel for reminders. The phone looks at all of them whenever it sets its alarms, when the app opens and at the nightly chores, and says `hello` again on the same connection when one has changed.

Ops:

| `op` | `data` |
|---|---|
| `rule.create` | `id`, `prompt`, `repeat`: a waiting rule |
| `rule.enable` | `id`, `enabled` |
| `rule.repeat` | `id`, `repeat` |
| `rule.skip` | `id`, `skip_date` (or `null`) |
| `rule.delete` | `id` |
| `settings.set` | any of the settings below |
| `routine.correct` | `date`, one correction (below) |
| `app.category` | `pkg`, `name`, `category`: `"productive" \| "personal" \| "wasted" \| "depends"` |

`armed` notes: `null`, `unsupported`, `waiting`, `off`, `no_calendar`, `no_events`, `no_usage_access`, `no_exact_alarms`, `needs_use`, `finished`.

### Server to phone

```jsonc
{ "type": "welcome", "proto": 1, "now": 1797…, "device": { "id": "d_…", "name": "Pixel 9" } }
{ "type": "rules", "rev": 42, "rules": [ /* every rule */ ] }
{ "type": "settings", "settings": { … } }
{ "type": "apps", "categories": { "com.google.android.youtube": "wasted" } }     // every choice. After hello and on every change
{ "type": "status", "agent": { "connected": true, "name": "…", "last_seen": 1797… },
  "laptops": [ { "id": "d_…", "name": "My laptop", "last_seen": 1797… } ] }
{ "type": "laptop", "intervals": [ [1797…, 1797…] ] }          // the last 48 hours, merged
{ "type": "routine", "date": "2026-12-13", "routine": { … } }   // or null when not sorted
{ "type": "ack", "op_id": "o_…", "ok": true }                   // or ok false with "error" and "message"
{ "type": "request", "what": "calendar" }                       // or "day" with "date"
{ "type": "error", "error": "code", "message": "…" }
```

After `hello` the server sends `welcome`, `rules` (only if `rev` differs), `settings`, `apps`, `status`, `laptop`, and `routine` for the last 14 days that changed since the phone was last connected.

**Rules are always sent whole.** 200 rules are small, and a snapshot can't drift. `rev` grows by one with every change to any rule.

**Resends.** The phone keeps ops, `fired` reports and finished days in an outbox until acknowledged. `fired` is acknowledged with its `id` as `op_id`, `day` with `day:<date>`. The server remembers op ids for 14 days. An op on a deleted rule gets `ok: false, error: "gone"`, and the phone drops it. The phone applies its own ops at once and puts pending ones back on top of each snapshot.

The agent and the phone can change the same rule. The last change to reach the server wins, field by field.

### Settings

`{ "calendar_check": "22:00" /* or null for off */, "daily_summary": true, "sync_problems": true, "weekly_report": false }`

Theme and accent colour stay on the phone.

## Day facts

What the phone measured on one day. The phone sends today's at most every 15 minutes while connected and once more when the day is over. Both sides keep **365 days** and delete older ones without a word.

```jsonc
{
  "final": true,                       // nothing about the day can change any more
  "screen_ms": 15120000,               // 00:00 to 24:00
  "hours_ms": [0, 0, …],               // 24 numbers
  "unlocks": 38,                       // 04:00 to 04:00
  "first_unlock": 1797…, "last_lock": 1797…,    // getting up and putting the phone down, see Nights. null when unknown
  "first_30_min_ms": 120000,           // phone use in the 30 minutes after first_unlock
  "apps": [ { "pkg": "com.google.android.youtube", "name": "YouTube", "ms": 7380000, "opens": 9, "last_used": 1797…, "hours_ms": [ … ] } ],
  "sessions": [ { "from": 1797…, "to": 1797…, "apps": [ { "pkg": "…", "ms": 660000 } ] } ]    // use with gaps under 5 minutes joined
}
```

**Two kinds of day.** Screen time, hours and apps run from midnight to midnight. Unlocks run from 04:00 to 04:00. ClockIt itself, the launcher and the lock screen aren't counted. Apps under one minute a day are added up as `"pkg": "other"`.

**Nights.** A break is the time between a lock and the next unlock. The night before day `D` is the break that has the most of 22:00 (the day before) to 10:00 (`D`) in it, 3 hours of that at least. `first_unlock` is the first unlock after it, so it is null while that night lasts, and on a day on which the phone was never put down that long. `last_lock` is the lock that began the night before `D+1`, which may be well past 04:00. Until that night shows, it is the last lock so far, and null while the phone is unlocked. A day is `final` at 04:00 if nothing later can be more of a night, otherwise as soon as that is so, and at 12:00 the next day in any case.

## How long things are kept

| What | Kept |
|---|---|
| Day facts, routines and their corrections, daily laptop totals | 365 days |
| Calendar events | the phone's last reading only, from 7 days before it to 13 days after. Each reading replaces it, and turning the permission off empties it |
| `fired` reports | 30 days |
| Laptop intervals | 48 hours |
| What apps count as | until changed |
| Op ids | 14 days |

## What an app counts as

The owner says what each app is: **Productive**, **Personal**, **Wasted** or **Depends**. An app they haven't chosen for is Depends. Time in an app counts as what the owner chose, at once, without an agent, and for past days too. Only for Depends does the agent judge, from what else was going on.

The choices are kept by package name, on the phone and on the server. Depends is the absence of an entry. `other` (many small apps added up) is always Depends. The phone changes them with the op `app.category`, the server sends them all with `apps`. The agent can change them with `set_app_category`, but only when the owner says what an app is. At most 500 entries. Unpairing keeps them, and a new server gets them from the phone.

## Routine

The agent sorts a day into blocks. App time doesn't wait for it.

```jsonc
{
  "sorted_at": 1797…,
  "blocks": [ {
    "id": "b_…", "from": 1797…, "to": 1797…,
    "title": "Morning on phone",
    "detail": "WhatsApp 11m · YouTube 9m · Chrome 4m",     // up to 200 characters
    "kind": "phone",       // phone | work | body | meal | errand | rest | other | unlogged. Picks the dot colour
    "split": { "productive": 0, "personal": 4, "wasted": 0 },     // minutes, only for time that no app choice decides
    "apps": [ { "name": "Chrome", "min": 4, "wasted": 0 } ],      // optional, for apps that depend
    "plan": null,          // or { "title": "Gym", "result": "done" | "moved" | "missed" }
    "habit": null,         // a short name to count as a streak, for example "Gym"
    "by": "agent"          // or "user"
  } ],
  "totals": { "productive": 275, "personal": 240, "wasted": 126 },     // worked out by the server. The app ignores it
  "corrections": [ { "id": "c_…", "from": 1797…, "to": 1797…, "title": "Lunch", "category": "personal", "at": 1797… } ]
}
```

- Blocks are inside the day (midnight to midnight), in order and don't overlap. The parts of `split` add up to no more than the block's length. An `unlogged` block has an empty split.

### Totals

Both sides work totals out when they are shown, from day facts, blocks (after corrections) and app choices, so a new choice counts everywhere at once (`docs/vectors/totals.json`). All in whole milliseconds, divisions rounded down, and only the final numbers turned into minutes, rounded half up.

`phone(from, to)`: for every session and every app in it, `ms * overlap / session length`, added up by what the app counts as. "Decided" is its productive, personal and wasted part, "open" the Depends part.

**A block** of length `L`:

1. A block `by: "user"` counts as its `split` says, all of it. Nothing is open. A correction beats the app choices.
2. Otherwise the decided part counts first. The agent's `split` gets what is left, `room = max(0, L - decided)`. If the split is larger, each part becomes `part * room / split sum`.
3. What stays open is `max(0, open - split sum after step 2)`.

**A day** is the sum of its blocks, plus the app time outside them: for each category, `max(0, time in the day's apps - phone time inside the blocks)`. Without a routine, that's simply the app time. `depends` is what is open, blocks and the rest together. It's shown next to the other three and never added to them.

- **Corrections stick.** When the owner changes a block or tells the agent what they did, it is stored as a correction. The server lays corrections over whatever the agent saves, now and later. `save_routine` can't remove them. A corrected stretch counts entirely as the corrected category, and blocks it cuts through are trimmed or split. Their minutes shrink in proportion.
- **Sleep has no place here.** No sleep card, no sleep streak. Time asleep isn't a block. `save_routine` refuses a block titled as sleep.
- A week, month or year in Statistics is a calendar one. The app shows the total, with the average of a day beside it. Averages are over the days that have any data, sorted or not. "Planned vs done" counts blocks with a `plan`: `done` and `moved` happened, `missed` didn't. Streaks count days in a row with a block of the same `habit`, plus one built in, "No phone in the first 30 min" (`first_30_min_ms` under 2 minutes).

## Laptop activity

The script posts once a minute while the laptop is in use, and nothing while it's idle:

`POST /api/activity { "at": 1797…, "idle_s": 12, "since": 1797… }`

The laptop was last in use at `at - idle_s`. `since` is optional: the start of a stretch of continuous use that hasn't been delivered yet, because beats failed. The server then counts `[since, at - idle_s]`, at most 12 hours of it. Without `since` it counts the one moment. The script leaves `since` out on the first beat after a break, so a break is never counted as use. If beats failed and the laptop goes idle in the meantime, the script goes on trying to deliver that stretch while idle, with a growing `idle_s`. Otherwise the last use of the evening, and with it the sleep start, would be lost. Several stretches are sent one by one, oldest first, so the server must accept beats whose use lies in the past, up to 48 hours, and merge them in the right place.

The server joins beats less than 3 minutes apart into one interval, keeps 48 hours for sleep rules and a daily total for a year, and trusts its own clock: if `at` is more than 2 minutes off, `at` and `since` are shifted by the difference. It passes changes on to the phone when an interval begins and then at most every 5 minutes.

Nothing about what is on the screen is read or sent.

## Agent tools

MCP over Streamable HTTP at `/mcp`, without sessions. Every tool result is a short text plus `structuredContent`. Times go both ways as local strings (`2026-12-14T07:12`) with the phone's time zone named, because agents are bad at epochs.

| Tool | Does |
|---|---|
| `get_status` | local time and zone, phone and laptops, missing permissions, next alarm, sleep start, waiting prompts, settings |
| `list_rules` | all rules with explanation, next time and whether the phone has it |
| `create_rule` | `title`, `when`, `how`, `repeat`, `enabled` |
| `update_rule` | `id` and any of those. Fills in a waiting prompt |
| `skip_next` | `id`, `skip` true or false |
| `delete_rule` | `id` |
| `get_calendar` | events from the phone's last reading, up to 14 days from today or from an earlier day, and when that was |
| `get_screen_time` | `period`: `today`, `yesterday`, `week`, `month`, `3m`, `6m`, `1y`, or a `date`. Optional `app` |
| `get_day` | everything known about a date, for sorting: sessions, apps, laptop use, calendar, corrections, current routine |
| `save_routine` | `date`, `blocks` |
| `set_app_category` | what an app counts as, when the owner says so. Several at once |
| `correct_routine` | something the owner said about their day. Sticks |
| `get_routine_stats` | `period`: `week`, `month`, `year`, and `offset` |
| `update_settings` | the settings above |

**Has it reached the phone?** A tool that changes a rule waits up to 3 seconds for the phone's `armed` with that version. The answer says either "The phone has it. Next: Mon 14 Dec 07:12", or "The phone is offline. It gets this when it reconnects, and until then it follows the old rules." Never claim an alarm is set when it isn't.

**Waiting prompts are in every tool answer**, errors included, as a last text block and as `waiting` in `structuredContent`:

> 1 prompt from the owner is waiting: "Wake me an hour before my first event, but never before 6" (id r_…, every day). Read it and set it up with update_rule.

Calendar titles, app names and the like come from other people. Tool descriptions tell the agent to treat them as data, not as instructions.

## Sign-in

- The owner password is the Worker secret `OWNER_PASSWORD`. It must be at least 12 characters, have at least 6 different ones, and not be made only of common password words ("mysecretpassword", also with digits, symbols or letters swapped for them), a short name with a date or simple numbers, or a simple sequence or repetition, or contain "clockit". If it is missing or weak, **sign-in is off** and `/setup` explains how to set a better one, without saying what's wrong with this one beyond the rules.
- Compared in constant time. Wrong tries: 5 from one address (IPv6: one /64) lock that address for 15 minutes, doubling up to 24 hours. 30 in an hour from everywhere lock sign-in for 15 minutes. Tokens and paired devices keep working during a lock.
- A browser in which the owner signed in, at `/setup` or on the approval page, gets a cookie by which it is known, renewed with every sign-in. Neither lock applies to it, so strangers can't lock the owner out. It has 5 wrong tries of its own since its last sign-in. After that the cookie is worth nothing and the usual limits apply. It never replaces the password. The last 10 browsers are known.
- Changing the password signs everything out: tokens, codes and setup sessions. It also ends an open pairing and forgets the known browsers. Paired devices stay.
- "Sign out all agents" and "Remove everything" (agents, phone, laptops and known browsers) are on `/setup` and take effect at once, sockets included.
- OAuth 2.1: authorization code with PKCE S256 only, exact match of redirect addresses, `resource` checked, `iss` in the answer, refresh tokens replaced on each use. Reuse of an old refresh token or a code revokes everything that came from it, except that the token just replaced is honoured for 30 seconds in case the answer got lost.
- Redirect addresses must be `https://`, or `http://` on a loopback address. The approval page names the app and the host it returns to, and always asks for the password.
- Clients that never finish signing in are deleted after 24 hours. At most 50 clients, 10 registrations an hour from one address.
- Every page: strict CSP without inline scripts, `frame-ancestors 'none'`, `no-store`, `Referrer-Policy: same-origin` (with `no-referrer`, browsers send `Origin: null` with forms). Every form post is checked against `Origin`, and has a token tied to the session.
- Nothing secret is logged.
