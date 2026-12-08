# MeshChat / Bitzlink — Changelog

Newest first. No full Android build was run here for any version
(no Android SDK on this machine) — compile in Android Studio and
test on two phones before trusting a build.

## 0.5.3-beta1 — 2026-12-08 — Ghost numbers, one group, video love + comments

- Switch-group button removed from the chat drawer: there is only
  one group now (the public room), so there was nothing to switch
  to — it only dumped you back to the join screen. The button,
  its click handler and the switchGroup() dialog are gone.
- Host check no longer looks stuck: the "Checking if another host
  is already live…" probe starts Tor and waits up to 90s for it to
  bootstrap, but its listener swallowed Tor's bootstrap %, so the
  screen sat on that one line with no movement. The probe now
  forwards "Tor bootstrap X%" to the status line while it waits,
  so you can see Tor working. The probe itself is unchanged (it
  still waits up to 90s, then hosts if Tor isn't ready).
- Identity check fixed for real Tor keys: the install check demanded
  the pubkey embedded in the secret file equal the public key file
  (seed||pubkey format). Tor-generated keys are EXPANDED, so that
  check failed on every call — the good new identity was reported
  as "bad public-room identity written, NOT publishing it" and the
  files were re-written on every start. The check is now
  byte-for-byte equality with the known-good constants, which is
  the correct test for Tor's expanded format.
- Faster connect: the host probe waited up to 90s for Tor to be
  ready and up to 30s for the onion to answer — on a warm start
  Tor is ready in seconds and a live host answers in a few, so
  those long waits just burned time (the 19:17 log showed the
  probe sitting on "Connect timed out" for the full 30s when no
  host was live). The probe now waits at most 30s for Tor and
  10s for an answer, then hosts. Cold-start Tor bootstrap itself
  is still network-bound (minutes the very first time, seconds
  once Tor has cached the consensus/guards), so the first run
  after an install is still the slow one.
- Drawer gone, Facebook-style tab bar: the side drawer is removed.
  The header now has your ghost-number avatar (tap it for the
  menu page with your number, status, onion and settings) and a
  tab bar under it — 💬 Chat | 📋 Posts | 👥 People | 🔴 Live |
  🎙️ Voice. People is the member list (tap a name to DM) with
  the member/backup counts. Live opens a chooser (Go Live or Go
  Live with Video); when you're live the tab shows ■ End Live.
  Voice joins/leaves the voice room, and a 🔇 Mute tab appears
  while you're in it. The menu page holds the old drawer
  settings: disappearing messages, copy onion, clear history,
  mute, sound, quiet hours, export log, leave group, version.
- Ghost numbers: no real names anywhere. You are just 2 digits,
  e.g. #73 or #78. The join screen is now a number field (max 2
  digits); every name on screen — chat senders, post and comment
  authors, live/video hosts, "is speaking", member list, DMs —
  shows as "#73", and any old name shows as "#??" instead.
- No duplicates: if a number is already live on another
  connection (heard from in the last 30s), the host answers
  NAME_TAKEN and the join fails with "That number is already
  taken — pick another one". A number silent for over 30s counts
  as a stale reconnect and is allowed to take over, as before.
- One group, no group making: the group name, passphrase and
  Host/Join picker are gone from the join screen. There is one
  shared group (internal default "meshchat", auto-created as host
  with a random passphrase when no group exists). To join, scan
  a friend's QR or paste credentials once — that's how your phone
  finds the host over Tor — then pick your number and tap Connect.
  Old groups (e.g. "inala") keep working if they are the active
  group; only the UI for creating/selecting groups is gone.
- Video love: a ❤️ button in the video card header. Tap it and a
  heart floats up over the video, the title shows the count
  ("📹 #73 is streaming: title  ❤️ 12"), max 1 tap per second.
  New verb VIDEO_LOVE, live only, relayed by the host using the
  authenticated name.
- Video comments: a comment box under the live video, showing the
  last 3 comments as "#73: nice!". New verb VIDEO_COMMENT, live
  only, max 200 chars, never stored or replayed.
- Feed tidy: post cards now have an avatar circle with the 2
  digits, "#73" in bold with a short time label ("now", "2m",
  "1h", "3d"), a divider, then "❤️ Like (n)  💬 Comment (n)".
  Liking, commenting and photo posts work exactly as before.
- Post Share (2026-12-08): post cards now have a ↗ Share action
  like the preview mockup — it copies "#73: <post text>" to the
  clipboard so it can be pasted into chat to share.
- No onion on the login screen (2026-12-08): the HOST ONION field
  is gone from the join screen. The onion still works exactly as
  before, it just lives in memory now — it arrives inside the
  scanned/pasted credential or from the saved session, and is
  never typed or shown on the login page.
- Every phone is a backup host (2026-12-08): the backup checkbox
  is gone — every phone that joins with the full QR credential is
  automatically backup-ready. One phone is the live host at a
  time; if it dies, the earliest-joined backup takes over in
  about 60-90 seconds on the SAME onion address, so nobody
  re-scans. MAX_BACKUPS raised 5 → 30. The onion-leak flow is
  unchanged and still host-only (whoever is host after a
  takeover has the button). Phones that joined with only an
  address (no HS keys) cannot take over. Takeover-path fixes
  found while reading the code: the returning old host used to
  start a second server on the same onion (split-brain) — it
  now probes the onion first and silently joins as a
  client/backup if another host is already live; and after a
  graceful host leave, other phones used to stop retrying and
  never reconnect to the promoted backup — they now rejoin
  after 10 seconds.
- Onion leaked flow (2026-12-08): the drawer 'Rotate group key'
  button is now 'Onion leaked' — key rotates ONLY in this flow.
  It rotates the group key (REKEY, online members get it
  automatically) AND gives the group a brand-new onion address
  (old HS identity backed up locally first, then replaced; Tor
  restarts). Old onion dies immediately; everyone including
  backups must scan the new QR to get back in; offline members
  need it in person. Rotating the key alone never changed the
  onion address — that is why the flow rotates both.
- No protocol change for old features, and the new verbs are
  ignored by older builds: 0.5.3 is compatible with 0.4.5–0.5.2,
  still NOT compatible with 0.4.4 or older.
- UI restyle (2026-12-08): Facebook-like cards + blue — Facebook dark page #18191A, card grey #242526, Facebook blue #1877F2 for buttons/Like/title, Messenger-blue own bubbles; flag strip and terminal-green status lines kept.
- Public room (2026-12-08): the QR code and paste are GONE. There is one public room ("meshchat") and everyone shares the same onion address — <old onion, dead — replaced by a Tor-generated identity> — and the same group key, derived on every phone from a fixed build-time passphrase with the legacy group-name salt. Install, pick your number, tap Connect: the first phone to open the room hosts it, the rest join automatically, all phones backup-ready as before. Still AES-GCM encrypted over Tor — that keeps anyone WITHOUT the app from reading traffic. But this is a public room, not a private group: anyone with the built APK can join and read everything, because the key is in the APK by design. The "🚨 Onion leaked" button is gone too: the onion is public by design, there is nothing to leak, and rotating it would need a new app version with new build-time keys. The room keys live ONLY in PublicRoomSecrets.kt (a plain gitignored Kotlin file that ships inside the zip — no Gradle changes needed to build) — never in source anywhere else, never in the GitHub repo. Do NOT upload that file, or a zip containing it, to GitHub. Old QR groups do not carry over — everyone installs this 0.5.3 build fresh; the app abandons any old QR-group session on first launch.

## 0.5.2-beta1 — 2026-12-08 — Video camera still failed: released Surface fix

- The 0.5.1 stale-texture fix was not the whole bug. The
  2026-12-08 logcat still showed the camera failing three times
  with "Surface had no valid native window" right after the
  camera opened, even though the encoder started fine.
- Real cause, found by reading the code against the log:
  `startVideoBroadcast` created the preview Surface, then
  immediately called `stopVideoViewer()` inside the
  `withVideoSurface` callback — and `stopVideoViewer()` calls
  `releaseVideoSurface()`, which released the very Surface
  just handed to `VideoStreamer`. The camera was given a
  released Surface, so it had no native window. Same trap in
  `startVideoViewer` for the decoder.
- Fix: stop any old streamer/viewer BEFORE asking for a
  surface, never inside the callback. Also set the texture's
  default buffer size to 640x480 before wrapping it in a
  Surface, so the camera can measure it, and stop the
  camera/decoder in `hideVideoUi` before hiding the card
  instead of after.
- No protocol change: 0.5.2 is compatible with 0.4.5–0.5.1,
  still NOT compatible with 0.4.4 or older.

## 0.5.1-beta1 — 2026-12-08 — Video "surface was abandoned" fix

- The camera could fail with "surface was abandoned" when going
  live with video after a previous video had ended. Cause: when
  the video card was hidden, the old SurfaceTexture was never
  released (`onSurfaceTextureDestroyed` returned `true`, meaning
  "I'll release it", but nothing did), so the next Go Live could
  grab that dead texture instead of waiting for a fresh one.
- Fix: the TextureView now releases the stale texture itself
  (destroy returns `false`); hiding the card clears the
  ready-flag; and `withVideoSurface` only uses a texture
  immediately if it is the exact same object the listener last
  reported — otherwise it waits for a fresh one.
- No protocol change: 0.5.1 is compatible with 0.4.5–0.5.0,
  still NOT compatible with 0.4.4 or older.

## 0.5.0-beta1 — 2026-12-08 — Photo posts

- Posts can now have a photo, not just text. Tap 📷 in the post
  composer, pick a picture, and post it — with or without text.
  Photos are compressed like chat photos (max 1024 px, max
  400 KB), shown full-width in the post card; tap a feed photo
  to see it full-screen.
- Wire format: the POST message gains two optional fields at the
  end — `<mime>` and `<b64>` — so a photo post is
  `POST<author><postId><ts><text><mime><b64>`. No new verb.
- Backward compatible: 0.4.5–0.4.9 builds read only the first
  five fields, so a photo post shows as a text post on them and
  never crashes them. Still NOT compatible with 0.4.4 or older.
- Safety: a missing, oversized or corrupt photo is treated as
  "no photo", and feed photos are always decoded sampled down,
  never at full resolution.
- GitHub fix (2026-12-08): `release.keystore` and
  `release.properties` were uploaded to the public repo by
  mistake and then deleted from the current files — but they
  are still in the repo's history, so the old keystore is
  burned and must not be used again. `.gitignore` now also
  blocks `release.properties` (it already blocked
  `*.keystore`/`*.jks`), and `app/build.gradle.kts`
  `versionName` is now 0.5.0-beta1 to match the launch screen
  instead of the stale 0.4.4-beta1. Before pushing again,
  replace the repo's `.gitignore` with this one — the repo
  still has the Android Studio default, where the keystore
  lines are commented out.

## 0.4.9-beta1 — 2026-12-02 — Video "abandoned" fix

- Going live with video failed with "abandoned": the chat's video
  card starts hidden, so its TextureView has no SurfaceTexture
  until the card is shown, and a texture from before the card was
  hidden is abandoned. `ChatActivity` used to grab whatever
  texture was there right after showing the card, which could be
  that stale abandoned texture, so the camera session failed.
- Now tracks whether the texture is live (`videoTextureReady`,
  set in `onSurfaceTextureAvailable`, cleared in
  `onSurfaceTextureDestroyed`) and only uses a texture when it is
  live; otherwise it waits for the fresh one from the listener.
- No protocol change: compatible with 0.4.5/0.4.6/0.4.7/0.4.8,
  still NOT compatible with 0.4.4 or older.

## 0.4.8-beta1 — 2026-12-02 — Real direct video

- Real live video — but NOT over Tor. Tor is too slow and laggy
  for video, so the video goes direct from the broadcaster's phone
  to each viewer over a plain TCP socket; only the announcement
  travels over the Tor mesh.
- Only works when the phones can reach each other directly — both
  on the same WiFi, or one phone's hotspot. On mobile data it will
  not connect (carrier NAT blocks inbound connections).
- "📹 Go Live with Video" in the drawer. Broadcaster serves H.264
  640×480 at 15 fps (~600 kbps) on port 8890; every frame is
  AES-GCM encrypted with the group key, so only group members can
  watch. New verbs `VIDEO_START` / `VIDEO_END` (announcement only).
- Compatible with 0.4.5/0.4.6/0.4.7, still NOT compatible with
  0.4.4 or older.

## 0.4.7-beta1 — 2026-12-02 — Version label fix

- The launch screen hard-coded "Version 0.4.4-beta1", so every
  build still showed 0.4.4 and there was no way to tell whether
  the 0.4.6 join fix was actually installed.
- The launch screen now shows `AppConfig.VERSION_LABEL`
  (0.4.7-beta1). No protocol change: compatible with 0.4.5 and
  0.4.6, still NOT compatible with 0.4.4 or older.

## 0.4.6-beta1 — 2026-12-02 — Join fix

- Fixes the second-phone join loop: the client retried ~15 times,
  connected once, then dropped and retried again. Both timeouts
  were too tight for Tor.
- Challenge wait 3 s → 15 s (`CHALLENGE_TIMEOUT_MS`): the client
  only waited 3 s for the host's HELLO nonce; over a slow Tor
  circuit it can take longer, so the client sent a nonce-less
  proof, the server rejected it, and it retried.
- Host idle timeout 90 s → 180 s: keepalive pings can stall over
  a slow circuit, so a healthy client could be dropped as "stale"
  right after connecting.
- Install on both phones (challenge fix on the joining phone,
  idle fix on the host). Compatible with 0.4.5, still NOT
  compatible with 0.4.4 or older.

## 0.4.5-beta1 — 2026-12-01 — Security batch

- **Not compatible with 0.4.4 or older: every phone in a group
  must be on 0.4.5.**
- Group key rotation: host-only drawer button, new key broadcast
  encrypted under the old key, old key kept as a grace key for
  24 h so briefly-offline members can reconnect and pick it up.
  New wire verb `REKEY`.
- HELLO challenge (anti-replay): server sends a fresh random nonce
  per connection; the proof must echo it.
- Random salt per group: new groups get a fresh random 16-byte
  salt, stored and shared in the credential; old groups fall back
  to the legacy group-name salt.
- Credential v3: `MESHCHAT2|group|passphrase|salt|onion|secret|`
  `public|groupKey` (8 fields). Parser still accepts old 6-field
  credentials. Joining a group made on 0.4.5 needs the full QR /
  paste credential — typing just group name + passphrase no
  longer works.
- Android backup off (`allowBackup=false`, backup rules exclude
  everything).
- `FLAG_SECURE` on ChatActivity and MainActivity: no screenshots,
  recordings or recent-apps preview.
- Saved photos go to the app's private external folder, not the
  shared Pictures/MeshChat folder.
- Grace-key decrypt fallback (current key, then rotated-out key)
  on server, client and chat screen.

## 0.4.4 and earlier — 2026-11-29 — First working app

- Encrypted group + DM chat over Tor, package `com.bitzlink`:
  AES-GCM, PBKDF2 200k, host election, heartbeat, Tor SOCKS 9050,
  mesh port 8888, credential prefix `MESHCHAT2`, photos,
  reactions, replies, disappearing messages.
- Security fixes: hardcoded test passphrase removed; cleartext
  traffic off; group passphrase and key encrypted with
  AndroidKeyStore; group key only sent after an encrypted
  HELLO-PROOF; messages sent before HELLO dropped.
- Reliability audit: backup takeover works (backup that wins the
  election promotes itself to host); sends no longer vanish
  silently; lost messages on connect fixed; duplicate sends on
  reconnect fixed; broadcasts go through one ordered thread.
- Twitch-style live room: Go Live with a title, red live
  announcement in chat, ● LIVE badge + viewer count, coloured
  sender names. Verbs LIVE_START / LIVE_END / LIVE_JOIN /
  LIVE_VIEWERS. No video in the live room itself.
- Posts feed: Chat | Posts tabs, text posts with ❤️ Like (tap
  again to unlike) and 💬 comments, 🔴 LIVE NOW card when
  someone is live. Posts travel encrypted like messages and are
  stored/replayed for late joiners.
- Live voice room: 🎙️ Join Voice Room, IMA-ADPCM in pure Kotlin
  (16 kHz mono, ~8 KB/s, 100 ms frames, ~300 ms jitter buffer),
  VOICE wire verb, live-only frames never stored or replayed,
  "🎙️ <name> is speaking" indicator.
- Staying alive + notifications: service restores the saved
  session on a null-intent restart, restarts itself on
  swipe-away via an exact alarm, watchdog re-arms about every
  minute while awake (up to ~15 min in deep Doze). Messages
  notify on a HIGH-importance channel with an inline Reply.
- Anonymous look: black background, mask (🎭), "No name. No
  number. No trace.", Aboriginal yellow `#FFD100`, red
  `#C8102E`, flag blue `#00247D`, terminal green `#00FF41`
  for status lines.
