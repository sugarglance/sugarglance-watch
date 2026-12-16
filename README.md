<div align="center">

<img src="docs/logo-mark.png" width="140" alt="SugarGlance logo: a smiling blood drop with glasses inside a glucose-range arc">

# SugarGlance

**A glucose watch for kids with type 1 diabetes, on a Pixel Watch.**

Their number, big on the wrist. A small trusted circle they can call and text.<br>
Everything else locked away.

![Wear OS](https://img.shields.io/badge/Wear%20OS-4%2B-4CC9F0?logo=wearos&logoColor=white)
![Pixel Watch](https://img.shields.io/badge/Pixel%20Watch-1%E2%80%934-6EE7B7?logo=google&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-app%20%2B%20installer-F26457?logo=kotlin&logoColor=white)
![Watch only](https://img.shields.io/badge/child's%20phone-never%20touched-FF6B80)
![Early access](https://img.shields.io/badge/status-early%20access-FFB703)
[![License: PolyForm Noncommercial](https://img.shields.io/badge/license-PolyForm%20Noncommercial-8D99AE)](LICENSE.md)

[![Get early access at sugarglance.com](https://img.shields.io/badge/sugarglance.com-Get%20early%20access-F26457?style=for-the-badge)](https://sugarglance.com/#request)
[![Fork it and make it your own](https://img.shields.io/badge/fork%20it-make%20it%20your%20own-4CC9F0?style=for-the-badge&logo=github&logoColor=white)](https://github.com/sugarglance/sugarglance-watch/fork)

[Website](https://sugarglance.com) · [Contact](https://sugarglance.com/contact) · [License](LICENSE.md)

</div>

<div align="center">

| <img src="docs/screenshots/face.png" width="200" alt="The face showing 172 and a down arrow in green"> | <img src="docs/screenshots/face-unread-text.png" width="200" alt="The face with a green ring and a speech bubble: unread text"> | <img src="docs/screenshots/face-missed-call.png" width="200" alt="The face with a blue ring and a phone: missed call"> |
|:---:|:---:|:---:|
| **The face**<br><sub>glucose, trend, change, age</sub> | **Unread text**<br><sub>green ring + 💬, tap to read</sub> | **Missed call**<br><sub>blue ring + 📞, tap to call back</sub> |

</div>

> [!WARNING]
> **Not a medical device.** SugarGlance shows readings fetched from a CGM's sharing service. They can be late, wrong or missing. The CGM's own app and alarms stay the primary source.

> [!NOTE]
> **Looking to use it?** SugarGlance is free and in early access. Families request access at **[sugarglance.com](https://sugarglance.com/#request)** and get the Windows installer by email (Mac coming soon). No building or command line needed.
>
> Built by a T1D dad for his 8-year-old. This repo is here so you can see exactly what runs on your child's wrist and where their data goes.
>
> **Developer?** Build and run it yourself from source (see [Build](#-build)), or fork it and make it your own for any noncommercial use.

---

## 📑 Contents

- [What it is](#-what-it-is)
- [How it works](#-how-it-works)
- [Design rules](#-design-rules)
- [Repo layout](#-repo-layout)
- [The installer](#%EF%B8%8F-the-installer)
- [Glucose sources](#-glucose-sources)
- [The face](#-the-face)
- [Calls and texts](#-calls-and-texts)
- [Glucose alarms](#-glucose-alarms)
- [Parental lock](#-parental-lock)
- [Settings on the watch](#-settings-on-the-watch)
- [Build](#-build)
- [Tests](#-tests)
- [Check that it's working](#-check-that-its-working)
- [Manual test checklist](#-manual-test-checklist)
- [Known limits](#%EF%B8%8F-known-limits)

---

## ✨ What it is

| | |
|---|---|
| 🔢 **Glucose, big and bold** | The whole face is the number, colored by range, with trend, change and age. Old numbers are marked as old. |
| 🌙 **The number comes first** | When the screen dims, the watch goes back to the face first, so the dimmed screen shows the glucose. |
| 📞 **Call family** | Up to four people as big 2 × 2 buttons. One tap dials. |
| 💬 **Text family** | Opens the real conversation, with history, voice, emoji and the keyboard. |
| 🟢 **Missed something?** | A blue ring (missed call) or green ring (unread text) lights around the face. A tap opens it. |
| ⏰ **Its own alarms** | Low / high with alarm, chime or vibrate, set in the installer. A backup to the CGM's alerts, not a replacement. |
| 🔒 **Parental lock** | A PIN for everything else. Photos, Google cards and strangers' texts close themselves. |
| 🖥️ **Desktop installer** | Windows app (Mac coming soon): pair, fill in one form, install. Run it again to change settings. |
| 🚫📱 **Phone untouched** | Everything runs on the watch. Nothing is installed on, or changed on, the child's phone. |

It isn't on the Play Store: the lock goes further than Play allows (closing apps, hiding notifications, blocking the face picker). Families install it with the desktop installer over Wireless debugging.

---

## 🧭 How it works

```mermaid
flowchart LR
    CGM["🩸 CGM sensor"] --> Phone["📱 Child's phone<br/>CGM app"]
    Phone -->|shares| Cloud["☁️ Dexcom Share / LibreLinkUp / Nightscout"]
    Watch["⌚ Pixel Watch<br/>SugarGlance app + face"] -->|"every 5 min, the family's own login"| Cloud
    Phone -.->|"notifications, calls, texts<br/>(normal pairing)"| Watch
    PC["🖥️ SugarGlance Installer"] -->|"Wireless debugging, setup only"| Watch
```

- **No SugarGlance servers.** The watch logs in to the family's CGM sharing service itself. Logins are stored on the watch only, encrypted with the Android Keystore.
- **The installer** talks only to the watch, over adb, and only after checking it is a watch.

Two APKs:

| Module | Package | What it is |
|---|---|---|
| `app` | `io.github.sugarglance` | Fetches glucose and provides it as the **SugarGlance** complication. Also the glucose screen with Call/Text, the alarms, the missed-call / unread-text tracker, the parental lock (an accessibility service), and the setup receiver the installer talks to. |
| `watchface` | `io.github.sugarglance.face` | The **SugarGlance** face, Watch Face Format with no code: draws the complication full screen, colors it by range, draws the missed ring. |

---

## 📐 Design rules

> [!IMPORTANT]
> **Watch only. Never touch the child's phone.** It may run insulin dosing apps. Nothing is installed on it, paired with it, adb'd into or changed on it, and no feature may need it. The installer refuses any device that isn't a watch.

- **The glucose is always on screen.** When the screen dims, the watch returns to the face first.
- **Nothing is dismissed on the watch.** Watch notifications mirror the phone's; dismissing one on the watch clears it on the phone too, pump and CGM alerts included. The lock only ever closes screens.
- **An old number is never shown as if it were current.**
- **No secrets in the repo.** Logins live on the watch only. Never commit keystores, tokens or a family's details.

---

## 🗂️ Repo layout

| Path | What |
|---|---|
| `app/` | Watch app (Kotlin). Logic tests in `app/src/test`. |
| `watchface/` | Watch face (Watch Face Format XML). |
| `installer/` | Desktop installer (Compose Desktop, separate Gradle build: `./gradlew -p installer …`). |
| `e2e/` | Emulator test helpers: fake Nightscout, throwaway certificates, screenshots. |
| `.github/workflows/e2e.yml` | Emulator tests on GitHub Actions (run by hand). |
| `docs/` | Logo and screenshots. |

---

## 🖥️ The installer

<img src="docs/screenshots/installer/2-settings.png" width="300" align="right" alt="The installer's settings screen">

Three screens:

1. **Connect.** The parent turns on Developer options and Wireless debugging on the watch, then types the pairing code and address. The installer pairs, connects, and checks `ro.build.characteristics` contains `watch`. **Anything else is disconnected and refused.**
2. **Settings.** Glucose source and login, up to four people (button label, number, names as saved in the child's contacts), PIN, low/high alarms, vibrate only.
3. **Install.** App, then face (separately; together can leave the face's slot empty), permissions, settings, lock, vibrate, then a live check: *"The watch shows 112→, a reading came through, so the login works."*

**Run it again to reconfigure.** It reads the watch's settings back (passwords and PIN masked) and prefills the form; blank secrets mean "keep".

```bash
./gradlew -p installer run            # run it
./gradlew -p installer test           # its unit tests
./gradlew -p installer screenshots    # re-render docs/screenshots/installer (sample data)
./gradlew -p installer packageMsi     # Windows installer (on Windows); packageDmg on a Mac
```

Packaged, it carries `adb` and the two APKs (with `versions.txt`) in its resources folder. Developing, it finds the debug APKs in this repo and adb from `ANDROID_HOME`.

<br clear="right">

---

## 🩸 Glucose sources

| Source | Login | Notes |
|---|---|---|
| **LibreLinkUp** | The parent's follower email + password | Region redirect handled; optional patient ID if one login follows several people. |
| **Dexcom Share** | The sensor wearer's Dexcom username + password, Share on | US / outside US / Japan servers. Unofficial API. |
| **Nightscout** | Site URL + access token (or API secret) | Access tokens go as `?token=`; anything else is sent as a hashed `api-secret`. |
| **My own server** | URL + token | The `/bg` + `/watch-rules` protocol below. |

After a login, account or "refused" error, the watch waits 30 minutes before logging in again, so a wrong password can't get an account locked. Saving new settings clears the wait.

<details>
<summary><b>The "own server" protocol</b></summary>

Both endpoints use `Authorization: Bearer <token>`.

**`GET /bg`** returns plain text: `142↑`, `LO`, `HI` or `--`, with headers:

| Header | Meaning |
|---|---|
| `X-BG-Status` | `ok`, `stale`, `offline` or `none` |
| `X-BG-Reading-Ms` | When the reading was taken (epoch ms) |
| `X-BG-Delta` | `+4`, `-12` or `±0` (omitted if unknown) |

**`GET /watch-rules`** returns the alarm rules (for this source they come from the server, not the installer):

```json
{"snoozeMinutes":15,"rules":[
  {"name":"Low","enabled":true,"from":"00:00","to":"23:59","when":"below","value":70,"alert":"alarm"}]}
```

</details>

---

## 🔢 The face

| Shows | Meaning |
|---|---|
| `142↑` | Current reading and trend |
| `+4 · 3m ago` | Change from ~5 min earlier, and the reading's age |
| `--` · `No reading 23m` | The newest reading is too old to show (15 min) |
| `--` · `Not set up` | Run the installer |
| `--` · `Login failed` / `Check account` / `Service refused` | The CGM service refused the login (then a 30 min wait) |
| `--` · `No connection` / `Server error` / `No CGM data` | Couldn't reach it, it failed, or it has no readings |
| `LO` / `HI` | Below 40 / above the sensor's range |
| grey `--` · `Not updating` | The watch hasn't refreshed for 11 minutes |

**Colors** (in `watchface/src/main/res/raw/watchface.xml`):

| 🔴 under 80 | 🟢 80–180 | 🟡 181–260 | 🟠 over 260 | ⚪ no number |
|:---:|:---:|:---:|:---:|:---:|

**The ring** lights for a missed call or unread text from one of the approved people:

| Ring | Means | Tap the face → |
|---|---|---|
| 🔵 Blue + 📞 | Missed call (the watch's own call history) | Call picker, the caller outlined |
| 🟢 Green + 💬 | Unread text | That conversation |
| Both | Both | The missed call first |

The face reads one value: `reading + 1000 × missed` (0 none, 1 call, 2 text, 3 both); it colors by `value % 1000`.

---

## 📞 Calls and texts

<img src="docs/screenshots/bg-screen.png" width="170" align="right" alt="Glucose screen with Call and Text buttons">

Tapping the face opens the glucose screen with two pills:

- **Call:** a full screen of big buttons (2 × 2) for the approved people. A tap dials.
- **Text:** the same buttons; a tap opens **that conversation** in Google Messages, with history and reply. Messages can't open straight to a conversation, so it opens on its list and the lock taps the right one (the list flashes). With no conversation yet, the quick reply screen opens.

Back returns; 10 s untouched goes to the face.

| <img src="docs/screenshots/call-picker.png" width="170" alt="Call picker: Mom, Dad, Grandma, Grandpa in blue"> | <img src="docs/screenshots/text-picker.png" width="170" alt="Text picker in green"> | <img src="docs/screenshots/call-picker-missed.png" width="170" alt="Call picker with Mom outlined"> |
|:---:|:---:|:---:|
| Call | Text | After a missed call from Mom |

**Unread texts.** The watch keeps texts where apps can't read them, so the app keeps its own log: a pop-up from an approved sender marks it unread (green ring); opening the conversation or replying from the pop-up marks it read.

<br clear="right">

---

## ⏰ Glucose alarms

<img src="docs/screenshots/alarm.png" width="170" align="right" alt="Alarm screen: LOW 65 with a Snooze 15 min button">

Separate from the CGM app's alerts, which must stay on: these are an extra nudge, not a replacement. The installer sets an all-day **Low** and **High**, each on/off with a value and a style:

| Style | What happens |
|---|---|
| 🚨 Alarm | Sound and vibration, full screen, designed to sound even in Do Not Disturb |
| 🔔 Chime | A short sound and vibration |
| 📳 Vibrate | Vibration only |

The rules format supports time windows (wrapping midnight) and more rules; the installer keeps it simple. The alarm screen has **Snooze** (default 15 min); Back dismisses without snoozing.

<br clear="right">

---

## 🔒 Parental lock

<img src="docs/screenshots/pin.png" width="170" align="right" alt="PIN pad">

An accessibility service. Locked, the child can use only the face, the glucose screen and its Call/Text, phone calls, the watch's own emergency SOS (never blocked by the lock) and the system UI. Everything else, **Settings included**, shows a PIN pad. The face picker closes at once. Before setup (no settings yet) nothing is locked.

| | |
|---|---|
| 🔑 **PIN** | Unlocks for 5 minutes, or until the screen turns off. |
| 👆 **Parent's way in** | Tap the face, then **long-press the big number**. |
| 🔕 **Notifications** | Locked, only cards from Messages, Phone and SugarGlance may show. Others close at once; the swipe-up list closes if it holds one. |
| 🙅 **Strangers' texts** | A pop-up from anyone not approved closes at once (sender read from the pop-up). |
| 💬 **Messages** | Only conversations with approved people stay open, judged by the names Messages shows. Inside one, voice, voice-to-text, emoji and keyboard work. |
| 🌙 **Dim to face** | After 12 s without a touch (it dims at 15 s) the watch returns to the face, except during a call, SOS, typing or an approved conversation. |

> [!CAUTION]
> **Never `am force-stop` the app.** Android turns the lock off when you do. Run the installer again to turn it back on. Reinstalling with `adb install -r` keeps it on.

<br clear="right">

---

## ⚙️ Settings on the watch

The installer sends settings to `SetupReceiver`, which only adb can reach (it requires `android.permission.DUMP`). The settings are one JSON blob, sealed with an Android Keystore AES-GCM key (`Settings.kt`).

```bash
R=io.github.sugarglance/.SetupReceiver
adb shell am broadcast -n $R --es cmd get                     # current settings, secrets shown as "(set)"
adb shell am broadcast -n $R --es cmd check                   # fetch now: {"ok":true,"shows":"112→",...}
adb shell am broadcast -n $R --es cmd set --es b64 <base64 JSON>
```

In `set`, a secret that is blank or `"(set)"` keeps the saved value. The watch validates everything (https URL, 4–8 digit PIN, at most four people, contact names present) and answers with a readable reason if it refuses.

Fixed in code (`Config.kt`): `UNLOCK_MINUTES`, `NOTIFICATION_APPS_ALLOWED`, `ALWAYS_ALLOWED`.

---

## 📦 Build

Needs a JDK (21) and the Android SDK (compileSdk 36). Set `JAVA_HOME` / `ANDROID_HOME`, then:

```bash
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk, watchface/.../watchface-debug.apk
./gradlew :app:testDebugUnitTest # logic tests
./gradlew -p installer run       # the installer, using those APKs
```

<details>
<summary><b>Installing by hand (without the installer)</b></summary>

Every adb command targets the watch explicitly: `adb -s <watch-ip:port>`.

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk        # app first
adb install -r watchface/build/outputs/apk/debug/watchface-debug.apk
for p in CALL_PHONE READ_CALL_LOG POST_NOTIFICATIONS; do adb shell pm grant io.github.sugarglance android.permission.$p; done
adb shell settings put secure enabled_accessibility_services io.github.sugarglance/io.github.sugarglance.LockService
adb shell settings put secure accessibility_enabled 1
# then send settings with SetupReceiver (above), and pick the SugarGlance face on the watch
```

The installer appends the lock to any existing accessibility services (TalkBack stays on); the line above replaces them.

</details>

---

## 🧪 Tests

| What | How | Covers |
|---|---|---|
| Watch logic | `./gradlew :app:testDebugUnitTest` | Nightscout / Dexcom / Libre parsing, dates, stale and LO/HI rules, delta, settings validation |
| Installer logic | `./gradlew -p installer test` | adb output parsing, watch check, the form and its JSON, reconfigure prefill |
| **Emulator end-to-end** | GitHub → **Actions → Watch emulator tests → Run workflow** | Below |

**Emulator end-to-end** runs on Wear OS emulators (Wear OS 4, 5 and 6: API 33, 34, 36.1; small and large round, the 41 mm and 45 mm Pixel Watch classes). Each job:

1. Builds the APKs with `-Pe2eRes`, adding a debug-only network config that trusts a throwaway certificate made for that run. Release builds trust system certificates only.
2. Starts `e2e/nightscout.py`, a fake Nightscout serving sample readings (newest always now, 112).
3. Runs the installer's real `Setup` steps (`installer/src/test/.../E2e.kt`): watch check, install, first reading, reconfigure with kept secrets, wrong token → `Login failed` → fixed at once, lock closes Settings.
4. Saves screenshots (face, Call/Text pickers, PIN) and the app log as the job's artifacts.

These run on GitHub's machines because local emulators need CPU virtualization turned on in the PC's firmware. A full run uses roughly 40–80 Actions minutes.

---

## 🩺 Check that it's working

```bash
adb logcat -s SugarGlance
```

```
fetch source=complication result=142↑ status=ok ...
lock: text from Grandma ("Grandma"), allowed
missed: unread text from Grandma
lock: closing notification from Photos
```

<details>
<summary><b>Test switches (adb only)</b></summary>

`TestReceiver` requires `android.permission.DUMP`, like `SetupReceiver`.

```bash
T=io.github.sugarglance/.TestReceiver
adb shell am broadcast -n $T --es cmd lock                                     # lock now and re-check
adb shell am broadcast -n $T --es cmd stranger --es name "Grandma"             # 60 s: treat as a stranger
M=io.github.sugarglance/.MainActivity
adb shell am start -n $M --es test_alarm 65 --es test_style vibrate            # alarm screen
adb shell am start -n $M --es test_pick call --es test_highlight Mom           # a picker
```

</details>

---

## ✅ Manual test checklist

For what the emulator can't do: real calls, texts and Messages. A parent texts or calls the child.

<details>
<summary><b>12 checks on a real watch</b></summary>

| # | Test | Expect |
|:-:|---|---|
| 1 | Look at the face | Current reading, colored; `+4 · 3m ago`; time |
| 2 | Tap the face | Glucose screen; log `fetch source=activity ... status=ok` |
| 3 | **Call** | 2 × 2 picker; Back returns; a tap dials |
| 4 | **Text** → a person | That conversation with history; none yet → quick reply |
| 5 | In a conversation: Voice to text, Voice message | Both stay open |
| 6 | A parent texts (watch worn, phone idle) | Pop-up; **green ring + 💬** |
| 7 | Tap the lit face | That conversation; ring off |
| 8 | A parent calls, nobody answers | **Blue ring + 📞**; tap → picker with the caller outlined |
| 9 | Swipe up for notifications (locked) | Closes if a non-text card is there; with the PIN it opens, nothing cleared |
| 10 | `cmd stranger` with a parent's name, then they text | Pop-up closes |
| 11 | Open Settings or another app | PIN pad. Long-press the face: picker closes |
| 12 | Leave the app list open | Face after 12 s |

</details>

> [!NOTE]
> **Pop-ups only appear while the watch is worn and Do Not Disturb is off.** **Never test by clearing or dismissing notifications:** that reaches the child's phone. `uiautomator dump` restarts the lock.

---

## ⚠️ Known limits

- **Unread texts** register only when the text pops up on the watch (worn, phone not in use).
- **Messages checks go by contact names.** Renaming a contact on the phone means re-running the installer.
- **It depends on Wear OS and Messages screens it doesn't own.** Their element IDs can change in updates; the emulator tests and the checklist catch most of it.
- **Dexcom Share and LibreLinkUp are unofficial APIs.** They can change or block without notice.
- **Where it's been tested.** The lock, calls, texts and rings were developed on a real Pixel Watch 2 (Wear OS 4) with Google Messages, in a single-family build. This multi-source SugarGlance build is tested by the logic tests and the emulator runs; it has not yet been tested end to end on a real watch or against real Dexcom / Libre / Nightscout accounts.

---

<div align="center">

**Not a medical device.** Use at your own risk; see the [Terms of Use](https://sugarglance.com/terms) and [Privacy Policy](https://sugarglance.com/privacy).

SugarGlance is not affiliated with or endorsed by Google, Dexcom, Abbott or the Nightscout Foundation. Pixel Watch, Wear OS, Dexcom, FreeStyle Libre and LibreLinkUp are trademarks of their owners.

If SugarGlance helps your family, consider [donating to the Nightscout Foundation](https://donate.nightscoutfoundation.org/), which supports the open diabetes tools projects like this build on.

**Source-available under the [PolyForm Noncommercial License 1.0.0](LICENSE.md).** Read it, audit it, fork it and change it for your own family or any noncommercial use. Commercial use needs permission: [get in touch](https://sugarglance.com/contact).

© 2026 SugarGlance

</div>
