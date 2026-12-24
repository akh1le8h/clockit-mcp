# Shared test vectors

Both implementations run these files. Times without a date are local. Every case names its time zone (`tz`).

- `explain.json` (server and app): `{name, rule, explanation, subtitle}`
- `validate.json` (server and app): `{name, rule, ok, normalized?}`, where `rule` has `when`, `how` and `repeat`
- `sleep_start.json` (app): `{name, tz, now, phone, laptop, start}` with local `"YYYY-MM-DDTHH:MM"` strings. `start` is null when unknown
- `next.json` (app): `{name, tz, now, rule, phone?, laptop?, events?, other_rules?, fire, date, note?}`
- `totals.json` (server and app): `{name, facts, blocks, categories, block_totals, totals}`, minutes per category. `blocks` are after corrections

A new behaviour starts with a new case here.
