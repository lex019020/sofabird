# Sofabird protocol

Protocol version: **1**. This document is the source of truth for the Android app and the companion.
Since the rename from VLC Remote the discovery names are `_sofabird._tcp`, `SOFABIRD_DISCOVER` and the `sofabird://`
pairing link (were `_vlcremote._tcp`, `VLCREMOTE_DISCOVER`, `vlcr://`): apps and companions of the two names do not
find each other; the messages themselves did not change.

The app talks to the companion using NDJSON over WebSocket (LAN) or RFCOMM (Bluetooth). Described below and in
[messages.schema.json](messages.schema.json). The companion drives VLC through its HTTP interface,
[vlc-http.md](vlc-http.md); the app's direct mode on that interface (levels 0/1) was removed in 0.5, so `vlc.level`
is always 2 now.

## Transport

- WebSocket: `wss://<host>:47557/ws` (encrypted, see "Encryption"). Text frames, one JSON object per frame. The same
  NDJSON (a trailing `\n`) is allowed and ignored when parsing. Since 0.5 there is no plain `ws`: a plain `/ws` or
  `/art` gets `426 Upgrade Required`.
- RFCOMM (Bluetooth Classic): service with UUID **`47fe5bd6-98ad-4d9f-9812-174b3394037d`**, SDP name `Sofabird`.
  A UTF-8 byte stream, one JSON line per message, `\n` as the separator, at most 1 MiB per line. The same messages,
  handshake and token as over WebSocket. The channel is encrypted by Bluetooth pairing; the token is still required.
- Diagnostics without WebSocket: `GET http://<host>:47555/info` (or `https://<host>:47557/info`) →
  `{"name","version","protocol":1,"vlc":{...},"wsPort":47555,"needsPairing":bool,"tls":{...}}` (no authorization,
  what the beacon says too: for the list of discovered PCs and the scripts). The plain port answers only this.

## Encryption

The companion has a self-signed certificate (ECDSA P-256, made at its first start, kept in the Windows user's
certificate store) and listens with TLS on `tlsPort` (47557): `/ws`, `/info`, `/art` and `/audio`. It names the port and the
certificate's SHA-256 (DER, upper-case hex) as `"tls": {"port": 47557, "sha256": "…"}` in `/info`, `beacon` and
`welcome` (absent without a certificate — then no phone can connect, and the log says so).

- **Pinning, trust on first use.** A phone trusts no authority and no host name, only the certificate it pinned:
  the first encrypted connection that the companion accepts (a pairing code or the stored token) pins the
  certificate it showed, after checking that `welcome.tls.sha256` names the same one. From then on the phone uses
  that certificate only, and another one is an error (`CertificateChanged`) until the user pairs again with a code
  (how a reinstalled companion with a new certificate is trusted again).
- A phone that does not know the port yet (found by an address only) tries 47557.
- **Artwork.** `artUrl` points at the encrypted listener (`https://<pc>:47557/art?plId=…`); the phone trusts the
  pinned certificate there too, so the token in `Authorization` is never sent in plain text.
- Bluetooth needs none of this: the RFCOMM link is encrypted by the Bluetooth pairing.

## Discovery

- DNS-SD: service type `_sofabird._tcp`, name = PC name, port 47555, TXT: `v=1`, `name=<PC name>`, `id=<stable installation GUID>`.
- UDP beacon: the app broadcasts the text `SOFABIRD_DISCOVER 1` to `255.255.255.255:47556`;
  the companion replies with unicast JSON `{"t":"beacon","name":"...","id":"...","wsPort":47555,"protocol":1,"needsPairing":bool}`.

### Wake-on-LAN

- The companion lists in `macs` (`["AA:BB:CC:DD:EE:FF", …]`, wired first) the MAC addresses of the adapters that will
  wake it from sleep: connected, "Wake on Magic Packet" on, allowed to wake the PC, and able to (driver and firmware,
  `powercfg /devicequery wake_from_any`) — in `/info`, `beacon` and `welcome`. `[]` — the PC cannot be woken (a phone
  then forgets the MACs and offers no waking); absent — not known yet (the first look, ~1 s
  after the start, is not done): a phone keeps what it knew.
- A phone keeps them with the PC. When the PC does not answer, the phone offers "Wake up the PC": it sends the magic
  packet (6 × `0xFF` + the MAC 16 times) for every MAC as a UDP broadcast (`255.255.255.255` and the subnet-directed
  broadcast, ports 9 and 7) and reconnects for up to 90 s. Nothing in the protocol is needed while the PC sleeps.
- The PC's side (the adapter's "Wake on Magic Packet", "Allow this device to wake the computer") is an item of the
  companion's setup window.

### Bluetooth

- The companion reports its Bluetooth adapter address in the `bt` field (`"AA:BB:CC:DD:EE:FF"`, upper case, `:`-separated)
  in `/info`, `beacon` and `welcome`. No adapter or Bluetooth turned off — the field is absent.
- A phone that has connected to the PC over LAN remembers `bt` together with the token. If the LAN is unavailable (no Wi-Fi or the PC
  does not respond for ~3 s), and the address is known and the PC is among the phone's paired Bluetooth devices, the phone connects
  over RFCOMM to the service UUID with the same token. When the LAN is available again, it returns to WebSocket (RFCOMM has higher
  latency).
- First connection over Bluetooth only: the user picks the PC from the phone's paired devices
  ("Connect via Bluetooth"), then the usual `hello` → `pairing_required` → code on the PC screen → token.
- Pairing of the Bluetooth devices (phone ↔ laptop) is done by Windows and Android; the companion does not initiate it.

## General message shape

```json
{"t":"<type>", "id":"<string, optional, for matching the response>", ...fields}
```

Responses to requests carry the same `id`. Errors: `{"t":"err","id":"...","code":"<code>","msg":"..."}`.
Codes: `pairing_required`, `unauthorized`, `bad_request`, `vlc_not_running`, `vlc_error`, `unsupported`, `internal`.

## Handshake and pairing

1. Phone → `{"t":"hello","v":1,"device":{"name":"Pixel 8","id":"<uuid>","locale":"ru-RU"},"token":"<token or null>","pairCode":"<6 digits or null>"}`
   `device.locale` (optional) — the phone's UI language (BCP 47); the companion writes `err.msg` in it.
   Without it — in English. The companion's own UI on the PC follows the Windows language.
2. PC → `{"t":"welcome","v":1,"name":"<PC name>","id":"<GUID>","caps":[...],"token":"<new token, only on a successful pairCode>","vlc":{...as in state.vlc}}`
   or an error and the connection is closed:
   - `{"t":"err","code":"pairing_required","msg":"..."}` — the phone is not paired (no token or the token is unknown) and there is no code
     in `hello`. **The companion itself opens a window with the code** on the TV/laptop screen (on top of all windows, with the phone
     name from `device.name`) if there is no active code yet; the phone shows an "Enter the code from the computer screen" field
     and reconnects with `pairCode`.
   - `{"t":"err","code":"unauthorized","msg":"..."}` — the code is wrong or expired (the code window stays/refreshes),
     or the attempts are exhausted.
3. A code lives 5 minutes and 5 attempts; on successful pairing the window closes. The window can also be opened manually from the
   tray menu ("Pair a phone…"). The token is 32 bytes base64url; the PC stores its SHA-256. A repeated `pairing_required`
   from the same phone while the code is active does not create the window again (it only brings it to the front).

The companion also answers `unauthorized` when no valid `hello` came in time; the phone treats that (to a `hello`
without `pairCode`) as an ordinary failure and retries, not as a pairing error.

`caps` — strings: `currentTrack`, `chapterNames`, `audioDevices`, `pushEvents`, `launchVlc`,
`windowControl`, `power`, `systemVolume`, `metadata`, `bluetooth`, `history`, `library`, `libraryRescan`, `moonlight`,
`youtube`, `sleepTimer`, `input`, `phoneAudio`.

## Player commands: `cmd`

`{"t":"cmd","id":"7","name":"<name>","args":{...}}` → response `{"t":"ok","id":"7"}` (or `err`),
and state changes arrive in a separate `state`.

| name | args | VLC equivalent |
|---|---|---|
| `play` | `{"plId": int?}` | `pl_play&id=` / `pl_forceresume` |
| `pause` | — | `pl_forcepause` |
| `togglePause` | — | `pl_pause` |
| `stop` | — | `pl_stop` |
| `next` / `prev` | — | `pl_next` / `pl_previous` |
| `seek` | `{"seconds": int}` absolute or `{"delta": int}` | `seek&val=` |
| `volume` | `{"value": 0..512}` or `{"delta": int}` | `volume&val=` |
| `mute` | `{"on": bool}` | the companion remembers the level, sets 0 / restores it |
| `rate` | `{"value": float}` | `rate&val=` |
| `track` | `{"kind":"audio"|"subtitle"|"video","id": int}` (`-1` = turn off) | `audio_track`/`subtitle_track`/`video_track` |
| `chapter` | `{"index": int}` or `{"delta": ±1}` | `chapter&val=` |
| `title` | `{"index": int}` | `title&val=` |
| `delay` | `{"kind":"audio"|"subtitle","seconds": float}` | `audiodelay`/`subdelay` |
| `fullscreen` | `{"on": bool?}` (no argument — toggle) | `fullscreen` (the companion verifies the state) |
| `aspect` | `{"value": "16:9"|"default"...}` | `aspectratio&val=` |
| `open` | `{"uri": string, "enqueue": bool?, "subtitle": string?, "audioTrack": int?, "subtitleTrack": int?}` | `in_play`/`in_enqueue` (+ `addsubtitle`, track selection after start) |
| `playlistRemove` | `{"plId": int}` | `pl_delete` (unreliable, the companion re-checks) |
| `playlistClear` | — | `pl_empty` |
| `random` / `loop` / `repeat` | `{"on": bool}` | `pl_random`/`pl_loop`/`pl_repeat` (toggle, the companion verifies) |
| `launch` | `{"uri": string?}` | starts `vlc.exe` with the required parameters (on the preferred monitor) |
| `quit` | — | RC `quit` or `in_play&input=vlc://quit` |
| `resume` | `{"choice": "resume"\|"restart"}` | answer to the resume prompt (see «Watch history») |
| `dismissNext` | — | hide the «next episode» offer |

## System commands: `sys` (require the corresponding `caps`)

| name | args | cap |
|---|---|---|
| `listDisplays` | — → `{"t":"displays","id":..,"items":[{"id","name","kind","primary","current","preferred","bounds"}],"preferredId":string?}` | `windowControl` |
| `moveToDisplay` | `{"displayId": string}` | `windowControl` |
| `preferredDisplay` | `{"displayId": string \| null}` | `windowControl` |
| `keepAwake` | `{"on": bool}` | `power` |
| `displayPower` | `{"on": bool}` | `power` |
| `sleep` / `shutdown` | — | `power` |
| `sleepTimer` | `{"minutes": 1..720}` or `{"endOfItem": true}`, with `"action": "pause"\|"sleep"` (default `pause`); neither — off | `sleepTimer` |
| `audioDevice` | `{"id": string}` (`""` = default) | `audioDevices` |
| `systemVolume` | `{"value": 0..100}` or `{"delta": int}` or `{"mute": bool}` | `systemVolume` |
| `moonlightHosts` | `{"refresh"?: bool}` → `{"t":"moonlightHosts","id":..,"items":[{"name","apps":[string],"stale"?: true}]}` | `moonlight` |
| `moonlightStart` | `{"host"?: string, "app"?: string}` (defaults: the first computer paired in Moonlight, `Desktop`) | `moonlight` |
| `moonlightStop` | — | `moonlight` |
| `youtubeOpen` | `{"url": string}` — a link or the text the YouTube app shares | `youtube` |
| `youtubeAdBlock` | `{"on": bool}` — block ads with uBlock Origin in the TV browser | `youtube` |
| `youtubeSponsorBlock` | `{"on": bool}` — skip sponsor segments with SponsorBlock in the TV browser | `youtube` |
| `youtube` | `{"action": "play"\|"pause"\|"toggle"\|"seek"\|"next"\|"previous"\|"fullscreen"\|"skipAd"\|"close"\|"captions"\|"quality", "time"?: seconds, "value"?: string}` (`time` for `seek`; `value` — a subtitle code, `""` = off, or a quality) | `youtube` |

Sleep timer (cap `sleepTimer`, owner's request): the companion keeps it, so it runs out with the phone asleep; it is
not kept over a companion restart. When it runs out the companion pauses what plays (VLC, YouTube) and, with
`"action": "sleep"`, puts the PC to sleep 3 s later (phones get `event sleeping`). `endOfItem` runs out when the movie,
episode or video that plays now ends (VLC stops at its end or goes on to the next playlist item; YouTube's video
ends). `state.system.sleepTimer = {"endsAt": unix ms, "action"}` or `{"endOfItem": true, "action"}`; absent — off.
A new `sleepTimer` replaces the old one.

Moonlight (cap `moonlight`: Moonlight-qt is installed on the PC): `moonlightHosts` lists the computers paired in
Moonlight with their apps, `"Desktop"` first, then the host's order (apps hidden in Moonlight are left out): as
Moonlight remembers them from the last time it saw each computer, or — with `"refresh": true` — as each computer says
now: the companion runs `Moonlight.exe list <host> --csv` for all of them at once (no window; up to 15 s each). A
computer that does not answer (off, asleep) or whose list cannot be read keeps the remembered list and gets
`"stale": true`; a fresh list is kept by the companion until it restarts (for later requests and `moonlightStart`).
`apps` empty — Moonlight does not know them yet; `Desktop` can be started all the same. A refresh may take ~15 s: the
companion answers it beside the session's other messages (pings, input and commands are not held up behind it), so
the phone waits longer for this reply than for others. `moonlightStart` pauses VLC, closes Moonlight's own
window and runs `Moonlight.exe stream <host> <app> --display-mode borderless --background-gamepad`; an already running stream is kept.
`moonlightStop` runs `Moonlight.exe quit <host>` for the streamed host (the app on the host ends, and so does the
stream) and closes any Moonlight window left. Errors: `unsupported` (not installed), `bad_request` (no paired
computer, or Moonlight exited at once). `state.system.moonlightHost` is the computer on the TV while a stream runs,
else the first paired one (absent — none), `moonlightStreaming` whether a stream is on the screen (also one started by
hand in Moonlight).

During a stream the phone's `input` reaches Moonlight's window, so its own shortcuts work as `key` messages with
`"mods": ["ctrl","alt","shift"]`: `s` — the performance stats overlay, `m` — the mouse mode (remote-desktop cursor or
captured game mouse), `d` — minimise the stream, `q` — leave the stream with the app still running on the other
computer (`v` — paste, which `text` uses). The remote offers stats and mouse mode.

YouTube (cap `youtube`: a browser for it — Firefox or LibreWolf — is installed on the PC): the companion keeps a
browser profile of its own for the TV (`tv-browser` in its data folder; the user signs in to YouTube there once).
`youtubeOpen` finds a YouTube video link in the text (`youtu.be/ID`, `youtube.com/watch?v=ID`, `/shorts/ID`,
`/live/ID`, with `list` and `t` kept) and opens only the canonical watch page built from it, never the text itself;
VLC is paused first. The browser starts in kiosk mode, comes to the front and YouTube's player is made fullscreen.
`youtube` controls it: through the companion's TV extension in the browser when it is there (YouTube's own player
API: exact position and seeking, ads told apart), otherwise through Windows' media controls (SMTC); `fullscreen` brings
the browser to the front and makes the player fullscreen again (the automatic one waits for the video itself, after the
ads); `skipAd` presses the ad's "Skip" button (only with the extension, while `adSkippable`); `close` closes the TV
browser. One thing on the TV at a time: `cmd open` (not `enqueue`), `cmd launch` and `cmd play` with a `plId` close the
TV browser too, so that VLC is what the TV shows. Errors: `unsupported` (no browser), `bad_request` (not a YouTube
video link, YouTube not open). The state:

```json
"youtube": {"open": true, "playing": true, "videoId": "aqz-KE-bpKQ", "title": "Big Buck Bunny", "channel": "Blender",
            "time": 60.0, "length": 634.6, "canNext": false, "canPrevious": false, "ad": false, "adSkippable": false,
            "adBlock": true, "sponsorBlock": false,
            "captions": [{"code": "en", "name": "English"}, {"code": "ru", "name": "Russian (auto-generated)", "auto": true}],
            "caption": "en", "qualities": ["hd1080", "hd720", "large", "medium", "auto"], "quality": "hd1080"}
```

`time` is the position when the state was built; the phone moves it on from the arrival time while `playing`.
`videoId` is the video on the page (with the extension; also the next one YouTube played by itself), else the one last
opened from a phone (thumbnail: `https://i.ytimg.com/vi/<id>/hqdefault.jpg`); `title`, `channel`, `time` and `length`
come from the browser and are absent until it reports them. `ad` — an ad plays (`time`/`length` are the ad's then),
`adSkippable` — its "Skip" button is shown; both only with the extension. `adBlock` — ads are blocked with uBlock
Origin (`youtubeAdBlock`: turning it on downloads uBlock Origin from addons.mozilla.org — `bad_request` when that fails —
and an open TV browser restarts at the same video and position); `sponsorBlock` — sponsor segments are skipped with
SponsorBlock (`youtubeSponsorBlock`, the same way). `captions` — the video's subtitles (YouTube's own and, with
`auto`, auto-generated), `caption` — the code of the ones shown (absent — off), `qualities`/`quality` — what YouTube
offers and what plays; all four only with the extension 1.1+ and not during an ad. `captions` with `value` shows those
subtitles (`""` turns them off), `quality` with `value` (one of `qualities`) fixes the quality. `youtube` is present
(with `open: false`) whenever a
browser for it is installed. The PC's volume
(`systemVolume`) is the one that applies to YouTube.

Monitors (`listDisplays`):
- `id` — a **stable** monitor identifier (the monitor device path from `DisplayConfigGetDeviceInfo` /
  `monitorDevicePath`; if absent — the GDI device name `\\.\DISPLAYn`). Does not change when the TV is turned off and
  on. Commands work by `id` only (the old list `index` went in 0.5).
- `name` — a friendly name from EDID (`monitorFriendlyDeviceName`, e.g. "LG TV SSCR2"); if empty — the model/
  "Screen N"; `kind` — `internal` (the laptop's built-in panel) or `external` (HDMI/DP/…); `primary` — the primary one.
- `current` — the VLC window is here now; `preferred` — VLC opens here by default (`preferredId` duplicates it).

Companion behaviour:
- `moveToDisplay` moves the VLC window (leave fullscreen → move → restore fullscreen if it was on) **and
  remembers the monitor as preferred**. If VLC is not running — it only remembers, without an error.
- `preferredDisplay` — only remember for VLC (`null` — "do not manage": the companion does not touch the VLC window).
- One TV screen: with both commands an open TV browser (YouTube) and Moonlight's stream window move to the chosen
  monitor right away, and they open on the preferred monitor from then on.
- When a new VLC window appears (started by the companion **or manually**, e.g. by double-clicking a movie),
  the companion moves it to the preferred monitor if that monitor is connected (once per window; if the user
  later drags the window themselves, the companion does not move it back). If `launchFullscreen` is on when the companion starts VLC,
  the window goes fullscreen already on the right monitor.
- The preferred monitor is not connected (TV turned off) — the window is left alone.
- In `state.system`: `displayId` (id of the monitor where VLC is now), `preferredDisplayId`.

## Data requests

- `{"t":"browse","id":"3","uri":"file:///D:/shared/"}` → `{"t":"entries","id":"3","uri":"...","items":[{"name","uri","type":"dir"|"file","size":long?,"modified":unixSec?}]}`.
  `uri` = `"file:///"` → list of drives. The `..` element is not returned (the phone builds "up" itself).
- `{"t":"getState","id":"4"}` → the full `state`.
- `{"t":"getPlaylist","id":"5"}` → `{"t":"playlist","id":"5","items":[{"plId","name","uri","durationSec","current":bool}]}`.
- `{"t":"getTracks","id":"6"}` → `{"t":"tracks","id":"6", ...as in state.tracks}`.
- `{"t":"getAudioDevices","id":"8"}` → `{"t":"audioDevices","id":"8","items":[{"id","name","current":bool}]}`.

## State: `state`

The companion sends `state` on changes (no more than 4 times per second; during playback at least once
per second with an updated `time`). Always the full object (not a diff) — simpler and more robust when packets are lost.

```json
{
  "t": "state",
  "vlc": {"running": true, "status": "running", "version": "3.0.23", "apiVersion": 3, "level": 2},
  "playback": {"state": "playing|paused|stopped", "time": 904, "length": 10705, "position": 0.084, "rate": 1.0, "updatedAt": 1760280000123},
  "item": {"plId": 3, "uri": "file:///D:/shared/x.mkv", "title": "The Lord of the Rings", "artUrl": "https://<host>:47557/art?plId=3"},
  "tracks": {
    "audio":    [{"id": 1, "name": "Dub Мосфильм / AC3 5.1", "lang": "Russian", "codec": "a52"}],
    "subtitle": [{"id": 7, "name": "Мосфильм / SRT", "lang": "Russian", "codec": "subt"}],
    "video":    [{"id": 0, "name": "...", "lang": null, "codec": "hevc"}],
    "currentAudio": 4, "currentSubtitle": -1, "currentVideo": 0
  },
  "chapters": {"index": 2, "count": 40, "names": ["Prologue", "..."]},
  "titles": {"index": 0, "count": 1},
  "volume": {"value": 256, "muted": false},
  "video": {"fullscreen": true, "aspect": "default"},
  "delays": {"audio": 0.0, "subtitle": 0.0},
  "flags": {"random": false, "loop": false, "repeat": false},
  "system": {"volume": 60, "muted": false, "audioDevice": "{0.0.0.00000000}.{guid}", "displayId": "\\?\DISPLAY#GSM5B7F#...", "preferredDisplayId": "...", "keepAwake": true, "moonlightHost": "GAMING-PC", "moonlightStreaming": false, "sleepTimer": {"endsAt": 1793311200000, "action": "pause"}}
}
```

(The track names above are real media metadata, "Mosfilm" in Russian; track names are passed through as-is.)

`vlc.status` — the state of VLC on the PC (always sent since 0.5; a value the phone does not know is taken from `running`):

| status | Meaning | `running` | What the phone shows |
|---|---|---|---|
| `notInstalled` | VLC not found on the PC | false | "VLC was not found on the computer" |
| `notRunning` | no process | false | "VLC is not running" + a "Launch VLC" button (`cmd launch`) |
| `starting` | being started by the companion | false | a "VLC is starting…" indicator |
| `noControl` | the process exists, but the web interface does not respond with the companion's password (VLC was opened manually before the companion configured it) | false | "VLC is open without phone control" + a "Restart with control" button (`cmd launch`) |
| `running` | full control | true | the remote |

`running` still means "can be controlled". The companion tries to keep `noControl` from happening: while VLC is not
running, it writes the web interface and RC with its own password into `%APPDATA%\vlc\vlcrc`, so VLC opened
in any way is controllable right away. `cmd launch` in `noControl` restarts VLC with the same file (the position is lost).

The fields `tracks.current*`, `chapters.names`, `system` may be absent if the level/`caps` do not provide them.
`artUrl` is served by the companion (it proxies VLC's `/art`); authorization is the `Authorization: Bearer <token>` header.

## Watch history and resume (capability `history`)

Product decisions (user, 2026-10-13): ask on the phone whether to resume; with no phone or no answer VLC waits paused;
resume is offered after 5 minutes watched; "finished" = less than 5% left; audio/subtitle choices are remembered per
folder; the next episode is only *offered* on the phone, never auto-played; history is kept for 6 months.

**Storage (companion = source of truth).** The companion records every input VLC plays — launched from a phone or
opened manually — in `history.json` in its data dir (atomic writes, debounced). One entry per file:

| field | meaning |
|---|---|
| `uri` | normalized file URI (key; drive letter lower-case, percent-encoding normalized) |
| `name`, `size` | file name and size — a secondary key, so an entry survives a path change (`D:\shared\x.mkv` ↔ `\\host\shared\x.mkv`) |
| `title` | VLC's title (metadata or file name) |
| `folderUri` | parent folder URI |
| `position`, `length` | seconds; `position` is the resume point (0 when finished) |
| `finished` | `true` once less than 5% was left (or set manually) |
| `lastWatched` | unix ms of the last playback |
| `playCount` | number of opens |

Per-folder track preferences in the same file: `{folderUri: {audio: {lang, name, codec}, subtitle: {lang, name, codec} | "off"}}`.
They are written whenever the user picks a track (from the phone or in VLC) and applied to every new file of that
folder by best match (language → name → codec; subtitles "off" stays off). Track ids are per file and are not stored.

Recording: the position is saved every 10 s while playing and on pause, stop, input change and VLC exit. Entries
older than 183 days (`lastWatched`) are deleted at startup and once a day.

**Resume prompt.** When a new input starts and its entry has `position >= 300` and `finished == false`:
1. the companion pauses VLC right away (before applying the folder track preferences, which happens at the same time);
2. `state.resume = {"uri", "title", "position", "length", "pending": true}` and `event {"name":"resumePrompt", ...same}`;
3. every connected phone shows a modal choice «Continue from 1:23:45» / «From the beginning»; the first answer wins:
   `cmd resume {"choice": "resume"|"restart"}` → the companion seeks (or stays at 0), plays, and clears `state.resume`;
4. no phone / no answer → VLC stays paused indefinitely; a phone connecting later sees `state.resume.pending` and shows
   the choice; if the user presses Play in VLC itself, the prompt is cleared and playback continues from the current
   position (the beginning).
VLC's own "continue playback?" feature is disabled by the companion (`qt-continue=0` in `vlcrc`) to avoid a double
question.

**Next episode.** When an input becomes `finished` (or ends) and its folder contains a next video file (natural sort
order of video files in the same folder) that is not finished, the companion sets `state.next = {"uri", "title"}` and
sends `event {"name":"nextEpisode", ...}`. The phone shows a card «Next: <title>» with «Play» (`cmd open {uri}`) and
«Dismiss» (`cmd dismissNext`). Nothing is played automatically. `state.next` is cleared when another input starts.

**Requests.**
- `{"t":"getHistory","id":"9","filter":"continue"|"all","limit":50,"offset":0}` → `{"t":"history","id":"9","total":N,
  "items":[{"uri","title","name","folderUri","position","length","progress","finished","lastWatched","playCount","artUrl"?}]}`;
  `continue` = not finished and `position >= 300`, plus for each series folder the next unfinished episode after the last
  finished one (marked `"next": true`); sorted by `lastWatched` descending. A file of the media library gets an
  absolute `artUrl` from TMDB (the episode's still, else the movie's or series' backdrop, else its poster; the phone
  loads it itself); other files have none.
- `{"t":"historyUpdate","id":"10","uri":"...","finished":true|false}` (mark watched / unwatched; unwatched resets
  `position` to 0) or `{"t":"historyUpdate","id":"10","uri":"...","remove":true}` → `ok`.
- `{"t":"historyClear","id":"11"}` → `ok` (the YouTube history too).
- `entries` items of `browse` get optional `progress` (0..1) and `finished` for files that are in the history.
- `state.history = {"revision": n}` changes whenever the history changes, so phones can refresh lists.

**YouTube videos** (user request, 2026-10-29). With the TV extension (cap `youtube`) the companion also keeps the
videos played in the TV browser — sent from a phone or played by YouTube itself — in `youtube-history.json`: the
title, channel, length and where it stopped (saved every 10 s while it plays, on pause and when the video is left;
ads are not recorded; less than 5% left = finished; kept 183 days, at most 500). They come in the same lists as
items with `"kind": "youtube"`, `"channel"`, `uri` = `https://www.youtube.com/watch?v=<id>` and an absolute
`artUrl` (`https://i.ytimg.com/vi/<id>/hqdefault.jpg`, the phone loads it itself); no `name`/`folderUri`:
- `getHistory` `all` — files and videos together, newest first; `continue` — plus videos not finished and watched
  at least 15 s (YouTube videos are short; files need 5 min); the new filter `youtube` — the videos only.
- `cmd open {"uri": "<a YouTube link>"}` opens the video in the TV browser (not VLC), so a tap on such an item works
  like a file's — also in older apps. A video opened this way or with `youtubeOpen` without `t` continues where it
  stopped (when not finished and at least 15 s in); no prompt (YouTube does the same for a signed-in account).
- `historyUpdate` / `historyClear` accept them too; `state.history.revision` changes for them as well.

## Library (capability `library`)

The movies and series of the **media folders** chosen in the companion's setup window (local disks or network
shares). The companion walks them (at the start, when the folders change and every 30 minutes; a network folder is
not read by the timer, only when a phone asks for the library and its last scan is older than 30 minutes),
recognizes titles from the file names (release-style names: `The.Matrix.1999.2160p….mkv`, `Show.S01E02….mkv`,
`Show/Season 2/E05.mkv`, `Show (1973) 04 серия.mkv`) and groups them: a series is every episode with the same title, wherever its files are; two files of the same movie
are its versions. Metadata comes from **TMDB** in the PC's Windows language (title, year, overview, poster, backdrop,
rating; episode names and stills), kept by the companion for at most 6 months (TMDB terms), so the phones only show
it. Images are full `https://image.tmdb.org/…` URLs: the phone loads them itself (they are not sent over Bluetooth).
Without a TMDB token or a match the item keeps the title parsed from its file name and has no images.

- `{"t":"getLibrary","id":"5"}` → `{"t":"library","id":"5","revision":12,"scanning":false,"movies":[…],"shows":[…],"missingFolders":[…]}`;
  `missingFolders` — media folders the PC cannot reach now (a disconnected disk, a network folder whose computer is
  off): their titles are missing until they are back, and the phone says so instead of "no movies".
  A movie: `{"key","title","year"?,"overview"?,"poster"?,"backdrop"?,"rating"?,"files":[file…]}` (several files =
  versions, the biggest first). A series: the same fields without `files`, plus `"episodes": n, "unwatched": n`.
  A file: `{"uri","name","size","progress"?,"finished"?}` (`progress`/`finished` from the watch history).
- `{"t":"getShow","id":"6","key":"<series key>"}` → `{"t":"show","id":"6","show":{series},"episodes":[{"season",
  "episode","title"?,"overview"?,"still"?,"file":{file}}…]}` by season and episode; an unknown key → `bad_request`.
  The episodes are a separate request so that `library` stays small enough for one Bluetooth line (≤ 1 MiB).
- `state.library = {"revision": n, "scanning": bool}`: the revision changes when files appear or disappear and when
  metadata arrives (at most every 3 s while posters are being fetched); phones re-read the library when it changes.
- `{"t":"sys","id":"7","name":"libraryRescan"}` (capability `libraryRescan`) → `ok`: every media folder is read again
  now, network folders too (a computer that was off or a share that was unreachable is back); `state.library.scanning`
  turns `true` at once and the revision changes if anything did.
- Playing goes through the usual commands: `cmd open {"uri"}` (a movie's first file, an episode).

## Events: `event`

`{"t":"event","name":"vlcStarted"|"vlcExited"|"inputChanged"|"endReached"|"paired"|"resumePrompt"|"nextEpisode"|"sleeping", ...}`.

`sleeping`: Windows suspends in a moment (`sys sleep` — sent after its reply —, the Start menu, the lid, the idle
timer). The phone ends the link at once instead of noticing a missed `pong` up to 40 s later, shows that the PC is
asleep with "Wake up the PC" (`macs`), and retries with its backoff (the first time after ~8 s, so that it does not
catch the PC in its last second) in case the PC wakes by itself.

## Touchpad and keyboard: `input`

Phone → companion, no reply, no `id` (cap `input`); the companion injects it with `SendInput` into whatever has the
focus on the PC (a Moonlight stream passes it on to its computer):

- `{"t":"input","kind":"move","dx":12,"dy":-3}` — relative mouse move in pixels (at most ±4000 a message; a phone sends
  one per frame, ~60/s, with the moves of the frame added up).
- `{"kind":"click","button":"left"|"right"|"middle"}` (default `left`); `down` / `up` hold a button (dragging).
- `{"kind":"scroll","dy":120,"dx":0}` — the wheel, 120 = one notch; positive `dy` scrolls down, `dx` right.
- `{"kind":"text","text":"Привет"}` — typed as Unicode characters (any language, no layout needed). Into a Moonlight
  stream (which does not pass Unicode keys on) it is put on the PC's clipboard and Moonlight's Ctrl+Alt+Shift+V types
  it on the other computer.
- `{"kind":"key","key":"enter","mods":["alt"]}` — a key (sent as a scan code): `enter`, `backspace`, `tab`, `escape`,
  `space`, `left`/`up`/`right`/`down`, `home`, `end`, `pageup`, `pagedown`, `delete`, `win`, `f4`, `f5`, `f11`,
  `volumeup`/`volumedown`/`volumemute`, `a`, `c`, `d`, `l`, `m`, `q`, `s`, `v`, `z`; `mods` of `ctrl`, `alt`, `shift`,
  `win` are held around it (Ctrl+Alt+Shift with `s`, `m`, `d`, `q` are Moonlight's shortcuts, see above). Unknown kinds,
  keys or modifiers do nothing.

Windows of programs running as administrator do not take this input (Windows' UIPI).

## Sound in the phone's headphones: `/audio` (capability `phoneAudio`)

While a movie plays, its sound can go to the phone (and whatever it plays through: Bluetooth or wired headphones)
instead of the TV:

- The phone opens a WebSocket `wss://<host>:<tlsPort>/audio` with the token in `Authorization: Bearer <token>` (or
  `?token=`), the same pinned certificate as `/ws`. No token — `401`; not a WebSocket — `400`; there is no plain-port
  variant (Bluetooth has none either).
- The companion sends **binary** frames of raw PCM: 48 kHz, 16-bit signed little-endian, stereo (4 bytes a frame,
  192 000 bytes/s), roughly every 20 ms. It is the sound of VLC alone (Windows process loopback of VLC's process tree,
  Windows 10 2004+), whatever device VLC plays on. While VLC is not running nothing is sent, and while it is paused or
  stopped the frames may pause or carry silence. The phone sends nothing; it closes the socket to stop.
- While at least one phone listens and VLC plays, the companion **mutes the output device VLC plays on** (the device's
  own mute, after the capture point, so the stream keeps the full sound). It puts the mute back as it was when the
  last phone leaves, when VLC is closed, and — written down in the data folder while it lasts — at its next start
  after an unclean stop.
- **Sync** is the phone's job: the sound reaches the ears later than VLC renders it (Wi-Fi, the phone's buffer,
  Bluetooth), so the phone measures that latency from its own output timestamps and delays the picture with the
  ordinary `delay` command (`{"kind":"audio","seconds": -latency}`). A change of the audio delay by the user meanwhile
  is kept as an offset on top; a delay back at 0 (VLC resets it for another file) is set again. When the phone stops,
  it puts back the delay it found if the delay is still the one it set.

## Keep-alive

`{"t":"ping"}` ↔ `{"t":"pong"}`; the phone sends it every 30 s over WS and every 15 s over RFCOMM. No `pong`
within 10 s → reconnect.
