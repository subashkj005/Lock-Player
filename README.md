# Lock Player

A personal lock screen remote for audio that is **already playing** in any app,
including browsers. It shows album art, title, artist, previous / play-pause / next
and a draggable timeline over the lock screen, without unlocking.

It does not play or download media. It has no internet permission and does not log or
send any data. It uses a notification listener only so that Android lets it see active
media sessions, and so Style 3 can show notifications from the apps you pick (calls,
WhatsApp, Slack, GPay, SMS by default). Those are held in memory only while shown: never
stored, logged or sent, and never dismissed or changed. If your lock screen hides
notification content, the player shows only a summary such as "3 new messages".

## How it behaves

- When playback starts while the phone is locked (and the screen is on), the player opens.
- When the screen turns on, the phone is locked and audio is playing, the player opens.
- Tap **✕** (or Back) to close it. It stays closed until the screen next turns on.
- The timeline is disabled when the playing app does not support seeking or the
  duration is unknown.

## Player styles

Choose a style on the setup screen (open the Lock Player app). The choice is saved on the
phone.

- **Classic**: blurred album art behind the player, white controls, slim timeline.
- **Pulse**: colours taken from the album art, controls raised for one-handed reach, and a
  glowing band timeline. Its top swells upward in a shape that is different for each
  track. While music plays, an energy glow runs from the start to the playing point.
- **Glow**: the date and a large clock on top, big album art, and a shadowed controls card
  with a round play button. The timeline thumb glides smoothly and the energy glow is
  slower and softer.

## Calls

While a phone or calling-app call is ringing or in progress, Lock Player never shows, so
the call screen is always on top. If the player was open, it steps aside. When the call
ends it comes back if music is playing.

Music in MIUI **Dual Apps** clones can't be seen. Play it in the normal app instead.

## Browsers that fall asleep

Brave and Chrome put a paused web page to sleep after a few minutes. After that they
ignore play from any remote, including the phone's own lock screen controls, until the
browser is opened. If play doesn't start, Lock Player shows **"Brave is asleep. Tap to
wake it"**. Tapping it asks you to unlock and opens the tab, and playback resumes. If the
browser is under MIUI App Lock, you will unlock twice.

When the screen turns on, the player also appears for music paused in the last 30
minutes, so you can resume it.

## Build versions (pinned)

| Tool | Version |
|---|---|
| JDK | 17 (Temurin) |
| Gradle | 8.2 |
| Android Gradle Plugin | 8.1.4 |
| Kotlin | 1.9.22 |
| compileSdk / targetSdk | 33 |
| minSdk | 26 |
| Build tools | 33.0.2 |

There is no Gradle wrapper jar in the repo. CI installs Gradle 8.2 with
`gradle/actions/setup-gradle`.

Builds are signed with a fixed key from the repository secrets
`LOCKPLAYER_KEYSTORE_B64` and `LOCKPLAYER_KEYSTORE_PASSWORD`, so new APKs install over
old ones and keep their permissions. Without those secrets the default debug key is used.

Fonts: Manrope, under the SIL Open Font License (`licenses/OFL-Manrope.txt`).

## 1. Push to GitHub

```bash
cd "Swipe Music"
git init -b main            # skip if already a repo
git add .
git commit -m "Lock Player"
gh repo create lock-player --private --source . --push
# or, with an existing empty repo:
# git remote add origin https://github.com/<you>/lock-player.git
# git push -u origin main
```

Every push to `main` runs **Build APK** (`.github/workflows/build.yml`). You can also
start it by hand: **Actions → Build APK → Run workflow**.

## 2. Download the APK

1. On GitHub, open **Actions → Build APK** and select the latest green run.
2. Under **Artifacts**, download **lock-player-apk** (a zip).
3. Unzip it to get `app-debug.apk`.

With the GitHub CLI:

```bash
gh run download --name lock-player-apk
```

## 3. Install on the Redmi Note 10 Pro

1. Copy `app-debug.apk` to the phone and open it in the file manager.
2. Allow **Install unknown apps** for the file manager when asked.
3. If MIUI shows a security scan warning, choose to install anyway (it is a debug build
   you built yourself).

Or with USB debugging: `adb install -r app-debug.apk`.

## 4. Permissions and MIUI settings

Open **Lock Player** to see the setup screen.

1. **Notification access** → *Open settings* → turn on Lock Player.
   (On Android 13, if the switch is greyed out: *Settings → Apps → Lock Player → ⋮ →
   Allow restricted settings*, then try again.)
2. **Display over other apps** → *Open settings* → allow.
3. MIUI / HyperOS, in *Settings → Apps → Manage apps → Lock Player*:
   - **Autostart**: on
   - **Other permissions → Show on Lock screen**: allow
   - **Other permissions → Open new windows while running in the background**: allow
   - **Battery saver**: No restrictions
4. Optional: in Recents, long-press Lock Player's card and lock it so MIUI does not clear it.

Both status lines should show **Granted**. Start music in any app, lock the phone and
turn the screen on: the player should appear. *Open player now* on the setup screen opens
it straight away for testing.

## Project layout

```
app/src/main/java/com/example/lockplayer/
  MainActivity.kt          setup screen
  PlayerActivity.kt        lock screen player UI
  MediaListenerService.kt  notification listener: media sessions, chosen apps' notifications, screen-on receiver
  NotifHub.kt / NotifStack.kt  in-memory notifications and Style 3's swipeable cards
  MediaHub.kt              in-process shared state
  PulseTimelineView.kt     animated wave timeline (Pulse style)
  ArtPalette.kt            colours from album art (Pulse style)
  PlayerPrefs.kt           saved player style
.github/workflows/build.yml
```
