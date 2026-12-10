# Sofabird

Sofabird turns a Windows PC or laptop connected to a TV into a media station you run from the couch with your
Android phone: your movies and series as a poster library that remembers where you stopped, YouTube on the TV, games
and the desktop of another computer through [Moonlight](https://moonlight-stream.org/), and the phone as the PC's
touchpad and keyboard. A small Windows app on the PC (Sofabird for Windows) does the work; movies play in the free
[VLC media player](https://www.videolan.org/vlc/), as they are — no media server, no transcoding.

[![CI](https://github.com/lex019020/sofabird/actions/workflows/ci.yml/badge.svg)](https://github.com/lex019020/sofabird/actions/workflows/ci.yml)
[![Release](https://github.com/lex019020/sofabird/actions/workflows/release.yml/badge.svg)](https://github.com/lex019020/sofabird/releases)

<p align="center">
  <img src="docs/images/home.png" width="200" alt="Home: what to watch when nothing plays — continue watching, Library, YouTube, another PC, the touchpad">
  <img src="docs/images/remote.png" width="200" alt="Remote: cover, playback controls, tracks and chapters">
  <img src="docs/images/library.png" width="200" alt="Library with movie posters">
  <img src="docs/images/movie.png" width="200" alt="Movie card with backdrop, rating, description and Play">
</p>
<p align="center">
  <img src="docs/images/series.png" width="200" alt="Series page with seasons, episode names and stills">
  <img src="docs/images/touchpad.png" width="200" alt="Touchpad and keyboard: the phone moves the PC's pointer, clicks, scrolls and types">
  <img src="docs/images/connection.png" width="200" alt="Connection: the PC found on the network, paired; Bluetooth and a manual address">
  <img src="docs/images/settings.png" width="200" alt="Settings: volume keys, seek steps, vibration, theme">
</p>

**Website:** [sofabird.app](https://sofabird.app/) ·
**Download:** [latest release](https://github.com/lex019020/sofabird/releases/latest)

The phone finds the PC by itself, pairs once with a code shown on the TV, keeps working over Bluetooth when Wi‑Fi is
gone and wakes a sleeping PC. The apps follow the system language: English and Russian.

## What it can do

**On the phone**
- Play/pause, seek with ±10/30 s buttons (hold to repeat) and a scrub bar with chapter marks, volume, chapters,
  playback speed, aspect ratio, fullscreen; the phone's volume keys control the PC.
- Audio and subtitle tracks with their languages, audio/subtitle delay.
- The movie's sound in the phone's headphones (Bluetooth or wired): one switch under "Audio" — the TV goes silent,
  the phone plays the sound, and the picture waits for it, so lips match the voice (the PC needs Windows 10 2004 or
  later).
- Browse the PC's drives and network shares, favourite folders, play or enqueue; playlist with swipe to remove.
- "Continue watching" and a watch history: resume where you stopped, mark as watched, the next episode of a series;
  YouTube videos played on the TV are there too.
- When nothing is on the TV, the remote opens on "What shall we watch?": continue watching (with TMDB stills and
  YouTube thumbnails), the Library, YouTube and another PC's screen.
- A media notification with lock-screen controls while a movie plays.
- A sleep timer: pause the TV after 15 min … 2 h or at the end of the episode, and put the PC to sleep if you like.
- The phone as the PC's touchpad and keyboard: by itself while a Moonlight stream is on the TV, and any time with
  the mouse button in the top bar, the home screen's "Touchpad", a long press on the app's icon or a Quick Settings
  tile — move the pointer, tap to click, two fingers to scroll or right-click, hold to drag; type in any language
  (the text goes over as you type), plus Esc, Tab, Win and the arrows.
- Updates itself from GitHub Releases: test builds or releases only (Android asks you to confirm each update).

**On the PC (the companion)**
- Automatic discovery and one-time pairing with a 6-digit code shown on the TV; the connection is encrypted (TLS,
  the PC's certificate is pinned when the phone pairs).
- A media library: pick the media folders once, and the phone shows movies and series as posters with
  descriptions, ratings, seasons and episodes (metadata from TMDB). Network shares work too: the companion does not
  wake the computer they are on every half hour, and a folder that cannot be reached is named on the phone;
  "Rescan" on the phone reads the folders again at once.
- Plays movies in VLC: starts it with the right settings and puts its window fullscreen on the TV; choose the TV and the audio device
  (speakers / TV / headphones) from the phone.
- Bluetooth fallback: the remote keeps working with Wi‑Fi off and switches back when it returns.
- Wake-on-LAN: when the PC sleeps, "Wake up the PC" on the phone wakes it over the network (the setup window turns it
  on; it needs a network card that can wake the PC from sleep — usually a desktop's over a cable — and the setup window
  says when the PC's cannot).
- YouTube on the TV: share a video to Sofabird from the YouTube app (or paste a link) and it plays fullscreen on the
  TV in Firefox, with a TV profile of its own you sign in to once. A small Sofabird extension in that browser gives
  exact control: precise seeking, fullscreen after the ads, "Skip" for an ad as soon as YouTube allows it, the
  video's subtitles and quality from the phone. The remote,
  the phone's notification, lock screen and volume keys control it, and a movie started from the phone closes it.
  Ads can be blocked with uBlock Origin and sponsor segments skipped with SponsorBlock (a switch each, on the phone
  or in the setup window); the setup window installs Firefox and opens the YouTube sign-in. You can also cast from
  the YouTube app itself: the PC shows up in its cast list on the same network, the video plays on the TV the same way
  and the YouTube app's own controls and volume keys work too (no Google account is needed on the PC; a switch in the
  setup window turns it off).
- One TV screen: the display chosen on the phone (or in the tray) is where VLC, YouTube and Moonlight open; choosing
  it moves whatever is on the TV.
- Another PC's screen: start a [Moonlight](https://moonlight-stream.org/) stream of another computer on the TV —
  choose the computer and what to show (its desktop, Steam Big Picture, a game; the list can be refreshed from the
  computers themselves, and the last choice is remembered) — and end it the same way (Moonlight and Sunshine are
  installed separately). Meanwhile the remote is that computer's touchpad and keyboard, with Moonlight's stats overlay
  and mouse mode a tap away.
- PC controls: system volume, turn the screen off, sleep, "keep awake during a movie".
- Media station mode: the laptop keeps working with the lid closed, survives the TV being switched off and on
  (VLC pauses and comes back fullscreen on the TV).
- A setup window for the firewall, autostart and VLC (it installs VLC media player when it is missing), and quiet
  automatic updates.

## Install

Everything is on the [Releases](https://github.com/lex019020/sofabird/releases) page. Every merge to `main`
publishes a test build; releases are published from time to time.

1. **PC:** download and run `Sofabird-Setup.exe`. It installs for the current user (the .NET 10
   runtime is added when missing, with one administrator prompt), opens the setup window — allow the firewall rules
   there — and then keeps itself up to date. Without VLC media player, **Install VLC** in that window downloads it
   from videolan.org and installs it (one more administrator prompt).
2. **Phone (Android 8+):** install `Sofabird-<version>.apk` from the same release. After that the app offers its
   own updates (Settings → "Updates": test builds or releases only); Android asks you to confirm each one.
3. Open the app: it finds the PC, the PC shows a code on the TV, enter it on the phone. Done.

The phone app needs the companion: it no longer talks to VLC's web interface directly (that mode was removed in 0.5).

<details>
<summary>Installing with scripts (also installs VLC and puts the APK on a phone via adb)</summary>

```powershell
$d = "$env:TEMP\sofabird"; New-Item -ItemType Directory -Force $d | Out-Null
$tag = @(Invoke-RestMethod 'https://api.github.com/repos/lex019020/sofabird/releases?per_page=1')[0].tag_name
'deploy-lib.ps1', 'deploy-windows.ps1', 'deploy-android.ps1' | ForEach-Object {
    Invoke-WebRequest "https://github.com/lex019020/sofabird/releases/download/$tag/$_" -OutFile "$d\$_" -UseBasicParsing }
& $d\deploy-windows.ps1 -Firewall -Autostart   # the companion on this PC
& $d\deploy-android.ps1                         # the app on an allowed phone via adb (see CLAUDE.md)
```

No GitHub account is needed. From a working copy: `scripts\deploy-windows.ps1`, `scripts\deploy-android.ps1`
(`-Local` builds from source); all switches are in [CLAUDE.md](CLAUDE.md).
</details>

## Repository

| Folder | What it is |
|---|---|
| [`android/`](android/README.md) | Android app: Kotlin, Jetpack Compose, modules `:app` and `:core:protocol` |
| [`companion/`](companion/README.md) | Windows companion: .NET 10 tray app (WebSocket / UDP / DNS-SD / Bluetooth RFCOMM, VLC manager) |
| [`companion/lua/`](companion/lua) | Lua pages for VLC's HTTP interface (`tracks.json`, `setvar.json`) |
| [`protocol/`](protocol/README.md) | The phone ↔ companion protocol (v1) and VLC's HTTP interface with its quirks |
| [`docs/`](docs/PLAN.md) | Plan, architecture decisions (ADRs), research and live VLC measurements |
| [`scripts/`](scripts) | Install / deploy scripts, release notes, remote debugging of the TV laptop |

## Building

```powershell
# Companion (.NET SDK 10)
dotnet build companion\Sofabird.sln -c Release
dotnet test  companion\Sofabird.sln

# Android (JDK 17/21, Android SDK 35)
android\gradlew.bat -p android detekt test :app:assembleDebug
android\gradlew.bat -p android :app:verifyRoborazziDebug   # screenshot tests of the screens
```

CI builds and tests every pull request and checks its title and release notes; merges to `main` produce test
builds. Conventions for code, pull requests, versions and releases are in [CLAUDE.md](CLAUDE.md).

## Roadmap

In 0.4.0: the app updates itself, a YouTube history, Wake-on-LAN, an encrypted connection and the home screen. In 0.5.0: a sleep timer, YouTube subtitles and quality from the phone, the phone as the PC's touchpad and keyboard, choosing the Moonlight computer and app, and the setup window installs VLC; it works only with the companion and only over the encrypted connection. In 0.6 so far: casting from the YouTube app. Later: a Quick Settings tile, widgets, Wear OS, subtitle download, VLC 4. The full plan is in [docs/PLAN.md](docs/PLAN.md).

## License

Copyright (C) 2026 lex019020

Sofabird is free software: you can redistribute it and/or modify it under the terms of the
[GNU General Public License](LICENSE) as published by the Free Software Foundation, either version 3 of the License,
or (at your option) any later version. It is distributed in the hope that it will be useful, but WITHOUT ANY
WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.

Third-party libraries keep their own licenses (MIT / Apache-2.0). Movie and series metadata and images come from
[TMDB](https://www.themoviedb.org/): this product uses the TMDB API but is not endorsed or certified by TMDB.
VLC is a trademark of VideoLAN; YouTube is a trademark of Google LLC; Firefox is a trademark of the Mozilla
Foundation. This project is not affiliated with VideoLAN, Google, Mozilla or the Moonlight project.

Until October 2026 the project was called VLC Remote.
