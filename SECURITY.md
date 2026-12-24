# Security

## Reporting a problem

Please report it privately: on the **Security** tab of this repository, choose **Report a vulnerability**. Only the maintainer sees the report. Don't open a public issue, and leave out real passwords, keys and personal data.

Say what an attacker could do and how to reproduce it. Only test against a server of your own.

Fixes are made on `main`. There are no older versions that get them separately.

## What is protected, and how

A ClockIt server belongs to one person. It holds their rules, screen time, calendar events and daily routine, and it can make their phone ring. Its address isn't a secret. [docs/PROTOCOL.md](docs/PROTOCOL.md) has the details of everything below.

**Someone who knows the address.** Public pages show no data. The setup page and every approval of an agent need the owner password. Weak passwords are refused, and wrong tries lead to a lockout, for one address and overall. Paired devices and connected agents keep working during a lockout, and browsers you have signed in with before can still sign in.

**A page or app that tricks the owner.** Agents sign in with OAuth 2.1 and PKCE. The approval page names the app and where it returns to, and asks for the password each time. Forms are tied to the session and the site, and pages can't be framed.

**A stolen key.** All keys come from 32 random bytes. The server keeps only hashes. Access tokens last an hour. Refresh tokens change on every use, and using an old one again revokes everything that came from it. Device keys last until they're removed on `/setup`, which takes effect at once.

**Someone listening in.** The app and the laptop script send their keys only over HTTPS, apart from local development, and never in an address.

**Text written by other people.** Event titles and app names reach the agent. The tool descriptions tell it to treat them as data. That lowers the risk that a calendar invitation gives your agent orders, but can't rule it out. ClockIt never writes to the calendar, so the worst an agent can do here is change rules, settings and the routine, and read what the server has.

**A server that fails or is cut off.** The phone keeps ringing the alarms it has.

## What isn't protected

- Anyone who knows the address can use up the requests that Cloudflare's free plan allows in a day. Until the next day, the server then doesn't answer, but the phone goes on ringing the alarms it has. A domain of your own with Cloudflare's rate limiting rules helps.
- Whoever controls your Cloudflare account, or the repository it deploys from, controls the server and can read its data. Use two-factor sign-in for both.
- A connected agent can read and change everything the tools offer. There are no partial permissions.
- Someone with your unlocked phone or laptop account can use what is stored there.
- The company behind your agent sees what the agent reads.

## Keep out of the repository

Passwords, keys, tokens, signing keys and personal data, in code, tests, logs and screenshots alike. If you committed one, revoke it first. Deleting the commit isn't enough.
