# ClockIt

ClockIt lets your AI agent set alarms and reminders on your Android phone. You tell the agent what you want in your own words, and the phone does it.

- **Alarms and reminders** at a time, some hours after you fell asleep, before the first event in your calendar, or after a stretch of phone or laptop use.
- **Quiet times** for reminders. Alarms always ring.
- **Screen time**, with daily limits of your own, and a timeline of your day that the agent sorts for you.

It has two parts, and you run both yourself: a small server in your own Cloudflare account, and an Android app. Any agent that can connect to a remote MCP server works.

[![Deploy to Cloudflare](https://deploy.workers.cloudflare.com/button)](https://deploy.workers.cloudflare.com/?url=https://github.com/akh1le8h/clockit-mcp/tree/main/server)

## How it fits together

```
your agent ──▶ your server on Cloudflare ◀──▶ Android app
                         ▲
                         └── laptop script (optional)
```

The server keeps your rules and passes them on. The phone works out when each one fires and rings by itself, so alarms also ring without a connection. The agent changes things only when you talk to it. If you write a new rule in the app, it waits until your agent next uses ClockIt.

## Setup

You need a phone with Android 8 or later, a free [Cloudflare](https://dash.cloudflare.com/sign-up) account and a GitHub account.

### 1. Deploy the server

First think of an **owner password**. It protects everything, so take a long one from a password manager. It needs at least 12 characters, at least 6 of them different. Passwords made only of common words like "password" or "welcome", simple sequences and repetitions, and anything containing "clockit" are refused.

Then press the button above. Cloudflare asks you to sign in and connect your GitHub (or GitLab) account, copies the `server` folder into a new repository there, and deploys it. On the way it asks for:

- a name for the repository and for the Worker. The Worker's name becomes part of your server's address
- `OWNER_PASSWORD`, your owner password

If you weren't asked for the password, open your Worker in the Cloudflare dashboard, go to **Settings > Variables and Secrets**, add `OWNER_PASSWORD` with the type **Secret**, and deploy.

At the end you get an address such as `https://clockit.your-name.workers.dev`.

#### Without connecting Cloudflare to GitHub

You can also deploy from this repository's Actions page, if it's yours or a fork of yours. It works from a phone's browser, and nothing has to be connected to Cloudflare.

1. In the Cloudflare dashboard, open **Workers & Pages** once, so that your account gets its `workers.dev` address. Copy the **Account ID** shown there.
2. Go to **My Profile > API Tokens > Create Token** and use the template **Edit Cloudflare Workers**. Under **Account Resources** choose only the account you deploy to. ClockIt needs only **Account > Workers Scripts > Edit** from it, so you can remove the other permissions.
3. In the repository, go to **Settings > Secrets and variables > Actions** and add three repository secrets: `CLOUDFLARE_API_TOKEN`, `CLOUDFLARE_ACCOUNT_ID` and `OWNER_PASSWORD`.
4. Go to **Actions > Deploy the server > Run workflow**. A fork has to turn Actions on first.

You find the address in the Cloudflare dashboard, under **Workers & Pages > clockit**. The run doesn't show it, because the logs of a public repository are public. To update the server later, run it again. If you delete the `OWNER_PASSWORD` secret afterwards, the server keeps the password it has.

### 2. Open the setup page

Go to `/setup` on that address and sign in with the owner password. You see a QR code and a 6-digit code for pairing. They work once and for 10 minutes. Reload the page when you need new ones.

If the page says sign-in is off, the password is missing or too weak. It explains how to set another.

### 3. Install the app

The app isn't in a store. GitHub builds it from this repository.

1. Sign in to GitHub. Without that you can't download it.
2. Open the [successful builds of `main`](https://github.com/akh1le8h/clockit-mcp/actions/workflows/ci.yml?query=branch%3Amain+is%3Asuccess) and pick the newest.
3. Under **Artifacts**, download `clockit-debug-apk` and unzip it.
4. Open the `.apk` file on your phone. Android asks you to allow installs from the app you opened it with, such as your browser or file manager. You can take that permission back afterwards.

In some countries Android asks for extra steps before it installs apps from developers Google hasn't verified. Follow what the phone says, or install from a computer with `adb install`.

### 4. Pair the phone

Open ClockIt, tap **Get started** and scan the QR code, or type the server address and the 6-digit code. A server has one phone at a time. Pairing another replaces the first.

You can also tap **Look around first** and connect later from Home. Alarms need the server and your agent, but screen time works without them. What you write down in the app waits until your agent is connected.

### 5. Connect your agent

In your agent's settings, add a remote MCP server (often called a connector) with your server's address and `/mcp` at the end:

```
https://clockit.your-name.workers.dev/mcp
```

The agent opens a page of your server that names the app asking for access and the address it returns to. Check that it's your agent, then enter the owner password.

### 6. Give the app its permissions

Without some of these, the rules that need them can't work. Your agent can tell you which are missing.

| Permission | What it's for |
|---|---|
| Notifications | Reminders, and the notification an alarm needs |
| Full-screen alarms | Showing the alarm over the lock screen |
| Exact alarms | Ringing at the minute, not some time around it |
| Usage access | Knowing when you last used the phone, for sleep alarms and breaks, and showing screen time |
| Display over other apps | Covering an app, or the whole phone, once your screen time limit is used up. Only needed for limits |
| Calendar | Alarms before your first event, and showing the agent your plans. ClockIt only reads it. Optional |
| Ignore battery optimisation | Staying connected, so that changes arrive soon |

**If usage access or display over other apps is greyed out**, Android is holding it back because the app didn't come from a store. Try to turn it on once, then open the phone's settings for ClockIt (**App info**), and choose **Allow restricted settings** from the menu at the top right.

**Some phones stop apps in the background** whatever Android's own settings say, mostly to save battery. Look for settings called autostart, background activity, app battery saver or sleeping apps, and make an exception for ClockIt. [dontkillmyapp.com](https://dontkillmyapp.com) has steps for each maker.

### 7. Add your laptop (optional)

With this, sleep alarms know that you were still on your laptop at midnight, and you can have reminders after a stretch of laptop use. The script sends the time and how many seconds ago you last touched the keyboard or mouse, once a minute while you're using the laptop. If it was offline, it catches up later. It doesn't look at windows, keys or anything else.

It needs Python 3.9 or later.

1. Download [`clockit_laptop.py`](https://raw.githubusercontent.com/akh1le8h/clockit-mcp/main/laptop/clockit_laptop.py).
2. On `/setup`, choose **Add a laptop** and copy the command. The key in it is shown once.
3. Run it in the folder with the download. `--install` makes it start whenever you log in:

```
python3 clockit_laptop.py --server https://clockit.your-name.workers.dev --key ckd_… --install
```

On Windows, write `python` or `py` instead of `python3`, and use Python from python.org. The one from the Microsoft Store can't start things at login.

`--install` keeps a copy of the script and the key in a folder of your user account, so you can delete the download. `--once` shows what the script sees right now, and `--uninstall` removes everything.

On Linux, it works with GNOME, with Wayland desktops that support `ext-idle-notify` (such as KDE Plasma and Sway), and with X11. On other desktops it relies on the desktop telling the system when it goes idle.

## Things to say to your agent

- "Wake me 8 hours after I fall asleep, but not after 9."
- "On weekdays, wake me an hour before my first meeting, never before 6."
- "Remind me to stand up after every 45 minutes on my laptop."
- "At 23:30, tell me to put the phone away, and again every 10 minutes until I lock it."
- "No reminders between 22:00 and 7:00."
- "Skip tomorrow's alarm."
- "How much time did I spend on YouTube this week?"
- "Sort yesterday for me. From 1 to 2 I was at lunch."
- "YouTube is wasted time, Slack is work, and Chrome depends."

"Asleep" means that you haven't used your phone or laptop for an hour. Picking up the phone for a few minutes at night doesn't start the count again. [docs/RULES.md](docs/RULES.md) has the exact rules.

## What it costs

Nothing, as long as you stay inside Cloudflare's free plan. It allows 100,000 requests a day, and 100,000 rows written and 5 million rows read a day in the kind of database ClockIt uses, with 5 GB of storage. ClockIt is made for one person and should stay far below that. A laptop in use around the clock sends 1,440 messages a day.

The limits count for your whole Cloudflare account and start again at 00:00 UTC. If you reach one, the server stops answering until then. The free plan doesn't bill you for going over. Alarms the phone already has still ring.

## Privacy

There is no ClockIt company or shared server. Your data is in three places.

**Your server**, in your own Cloudflare account:

| What | How long |
|---|---|
| Rules and settings | until you delete or change them |
| Screen time per day: apps, hours, unlocks, when you used the phone | 365 days |
| Your days as the agent sorted them, and your corrections | 365 days |
| What you say each app counts as | until you change it |
| When alarms and reminders went off | 30 days |
| When the laptop was in use | 48 hours, and a daily total for 365 days |
| Calendar events from the phone's last reading, with titles | until the next reading, or until you turn the permission off |
| Keys and sign-ins of the agent, phone and laptops | only as hashes, until they expire or you remove them |

**Your phone** keeps the same rules and days. Its key is encrypted with the Android Keystore.

**Your agent** sees what it asks for, which can include app names, screen time and event titles. What happens to that is up to the company that runs it.

On `/setup`, "Sign out all agents" cuts off every agent at once, and "Remove everything" also cuts off the phone and laptops. To delete all the server's data, delete the Worker in Cloudflare.

## Updating

**Server.** If you deployed from the Actions page, run it again. The button, however, made a separate copy, so changes here don't reach it by themselves. To take them over, put the current `server` folder into your copy and push. Cloudflare then deploys it. Your data and password stay.

```sh
git clone https://github.com/akh1le8h/clockit-mcp
git clone https://github.com/YOU/YOUR-COPY
cp -R clockit-mcp/server/. YOUR-COPY/
cd YOUR-COPY
git diff          # if you chose another Worker name, keep yours in the Wrangler config
git add -A
git commit -m "Update ClockIt"
git push
```

**App.** Install the APK of a newer build. Each build is signed with a key made just for it, because a signing key doesn't belong in a public repository, so Android refuses to install a newer build over an older one. Uninstall first, then install and pair again. Your rules come back from the server. While the app is gone, nothing rings.

To avoid that, build it with a key of your own. Fork this repository, turn on Actions in the fork, and make a key:

```sh
keytool -genkeypair -keystore clockit.jks -alias clockit \
  -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=ClockIt"
base64 < clockit.jks | tr -d '\n' > clockit.jks.txt
```

Then add four secrets to the fork under **Settings > Secrets and variables > Actions**:

| Secret | Value |
|---|---|
| `CLOCKIT_KEYSTORE_BASE64` | the text in `clockit.jks.txt` |
| `CLOCKIT_KEYSTORE_PASSWORD` | the password you gave `keytool` |
| `CLOCKIT_KEY_ALIAS` | `clockit` |
| `CLOCKIT_KEY_PASSWORD` | the same password, unless you gave the key its own |

Keep `clockit.jks` somewhere safe and out of the repository. If you lose it, you're back to uninstalling once.

**Laptop script.** Download the new version and run `python3 clockit_laptop.py --install`. It uses the stored server and key.

## Forgotten password

Nobody can look it up, but you can set a new one. In the Cloudflare dashboard, open your Worker, go to **Settings > Variables and Secrets**, change `OWNER_PASSWORD` and deploy. This signs out all agents, so connect them again. The phone and laptops stay paired.

## When something doesn't work

**An alarm didn't ring**

- Did it reach the phone? The agent says so when it sets a rule, and the app shows the next time.
- Is a permission missing? See [step 6](#6-give-the-app-its-permissions).
- Is the alarm volume at 0, or does Do Not Disturb block alarms? Then it only vibrates. Home and your agent warn you about it.
- Did you force-stop the app? Android then cancels its alarms until you open it again.
- Was the phone off? An alarm up to 10 minutes late rings when the phone starts. After that, you get a notification that you missed it.
- Was it a sleep alarm and you were already up and using the phone at the latest time? Then it stays silent on purpose.
- Did you have a sleep alarm and an alarm before your first event? Only the earlier one wakes you.

**The phone is offline**

Open the app. It connects at once if it can. Until it does, it follows the rules it already has. If this happens often, check battery optimisation and your phone maker's background settings in [step 6](#6-give-the-app-its-permissions). If the app says "Pair again", its key was removed or another phone was paired. Its alarms still ring.

**The agent can't sign in**

- The address must start with `https://` and end with `/mcp`.
- Open `/setup`. If sign-in is off, set a better password.
- After 5 wrong passwords, your address is locked out for 15 minutes, and longer each time after that. A browser you have signed in with before has 5 tries of its own. Devices and agents that are already connected keep working.
- The agent has to support remote MCP servers with OAuth sign-in.

**The laptop isn't noticed**

Run `python3 clockit_laptop.py --once`. It says what is wrong.

## Development

[docs/RULES.md](docs/RULES.md) and [docs/PROTOCOL.md](docs/PROTOCOL.md) describe how everything behaves, and [docs/DECISIONS.md](docs/DECISIONS.md) says why. See [CONTRIBUTING.md](CONTRIBUTING.md) before you change something.

**Server** (`server/`, TypeScript, Node 22):

```sh
npm ci
npm test
npm run dev       # put OWNER_PASSWORD=… in server/.dev.vars first
```

**App** (`android/`, Kotlin). GitHub Actions builds and tests it on every push. The same on your computer, with JDK 21 and the Android SDK:

```sh
./gradlew -p core test          # the rule engine, needs no Android SDK
./gradlew testDebugUnitTest
./gradlew :app:assembleDebug
```

**Laptop script** (`laptop/`, Python 3.9 or later, no packages):

```sh
python3 -m unittest discover -s laptop
```

## Licence

[AGPL-3.0](LICENSE). If you change ClockIt and let other people use your version over a network, you have to offer them its source.
