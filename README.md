# MeshChat / Bitzlink — 0.5.0-beta1

## What is MeshChat?

MeshChat is a private group chat app for Android. There are no
accounts, no servers, no phone numbers and no sign-up. One phone
in the group acts as the host; everyone else connects to it over
Tor (the network that hides your location), so messages never go
through a company server. Everything is encrypted with a group
key that only the group knows.

What you can do in it:

- **Chat** — group chat and one-to-one DMs, with replies,
  reactions, disappearing messages and photos.
- **Posts** — a Facebook-style feed with text and photo posts,
  likes and comments. Late joiners still see old posts.
- **Go Live** — a Twitch-style live room: anyone can go live
  with a title, the chat becomes the live chat, and the header
  shows a red ● LIVE badge and viewer count.
- **Voice room** — live voice chat in the group (about 8 KB/s,
  a few hundred ms of delay over Tor).
- **Real video** — live video, but direct between phones, not
  over Tor (see the limits below).
- **Key rotation** — the host can rotate the group key from the
  drawer; current members pick it up, removed members can't
  get back in.

## How to build it

1. Open the `meshchat/` folder in Android Studio.
2. Sync Gradle and Run. No extra setup: the Tor binary
   (`app/src/main/jniLibs/arm64-v8a/libtor.so`, Tor 0.4.9.11,
   7.3 MB) is already in the project.
3. Only arm64 phones are supported (Gradle filters to
   arm64-v8a only). It will not run on 32-bit or x86 phones.

No full Android build was run here (no Android SDK on this
machine) — compile in Android Studio and test on two phones
before trusting it.

## Signing a release — keep the key off GitHub

- Make a new signing key in Android Studio before your next
  release: the old `release.keystore` was uploaded to the
  public GitHub repo by mistake, so it is burned — never use
  it again, even though the file has now been deleted from
  the repo (it is still in the repo's history).
- Never upload a keystore or `release.properties` (it holds
  the keystore password) to GitHub. Keep both on your computer
  only. `.gitignore` now blocks `*.keystore`, `*.jks` and
  `release.properties` — but the GitHub repo's own `.gitignore`
  is still the Android Studio default, where the keystore lines
  are commented out, so replace that file with this project's
  `.gitignore` before you push again, and check the file list
  on GitHub before you commit.

## How to use it

1. **Join:** install the app, pick your 2-digit number and
   tap Connect. No QR, no invite, no typing an address — there
   is one public room and every phone shares the same onion
   address, so your phone finds the group on its own. The
   first phone to open the room hosts it; the rest join
   automatically.
2. **Chat, post, go live:** use the Chat | Posts tabs at the
   top. Tap 📷 in the post composer to attach a photo to a
   post. "📹 Go Live with Video" in the drawer starts direct
   video.
3. **Backup:** every phone in the room is a backup and takes
   over as host if the host's phone dies (about 60–90 seconds).
4. **Staying connected:** the app tries to stay alive when
   swiped away and to notify you of new messages with an
   inline reply. See the limits below — Android throttles this.

## Public room keys

There is one public room. Its onion address, hidden-service
keys and passphrase live ONLY in
`app/src/main/java/com/bitzlink/PublicRoomSecrets.kt` — a plain
Kotlin file, no Gradle wiring needed, just drop in the files
and build. It is NEVER in the source code anywhere else and
NEVER on GitHub — `.gitignore` blocks it.

The group key is derived on every phone from that fixed
passphrase with the legacy group-name salt, so every phone
computes the identical key. No QR, no paste, no invite: anyone
with the built APK can join the room and read everything in it.
That is the design — a public room with encrypted transport,
not a private group. Do NOT upload `PublicRoomSecrets.kt`,
or a zip containing it, to GitHub. If the room ever needs to
go private again, generate new keys, put them in a new
`PublicRoomSecrets.kt`, and ship a new build to everyone.

## Colours

Black background, Aboriginal yellow `#FFD100` as the main
accent, red `#C8102E`, and Australian flag blue `#00247D`,
with a red/yellow/blue strip across the launch, join and chat
screens. Status and prompt lines are hacker-terminal green
`#00FF41`.

## Honest limits

- **Not compatible with 0.4.4 or older.** Every phone in a
  group must be on 0.5.0 (0.5.0 works with 0.4.5–0.4.9).
- **Stay-alive is best-effort.** Android throttles the
  watchdog alarm to about once a minute while the phone is
  awake and up to about 15 minutes in deep Doze (asleep). A
  message may take up to a minute to notify you while awake.
  Samsung's battery optimiser can kill it anyway — set
  Battery to Unrestricted for MeshChat if it keeps dying.
- **Video needs the same WiFi.** Real video goes direct
  between phones, not over Tor, so both phones must be on the
  same WiFi or one phone's hotspot. On mobile data it will
  not connect. It also shows the broadcaster's local address
  to the group.
- **Tor is slow.** Expect a few hundred ms of delay on voice
  and a slow first connect while Tor builds a circuit.
- **No build verified here.** Everything was checked by
  reading the code only — no full Android build has been run
  on this machine.

## Security — what to know

- This is a PUBLIC room, not a private group. The group key
  is shared by the whole room, by design, and it is derived
  from a fixed passphrase that lives in `PublicRoomSecrets.kt`
  (see "Public room keys" above). Anyone with the built APK
  can join and read everything. The encryption (AES-GCM over
  Tor) keeps anyone WITHOUT the app from reading traffic.
- Anyone with the group key can send a message under any
  name: the HELLO proof proves you know the key, not who you
  are. Real per-member identity would need each member to
  have their own signing key — not built yet.
- DMs use the shared group key, so the host (and any member)
  can read any DM. Real per-member DM keys are not built yet.
- Android backup is off and screenshots are blocked
  (`FLAG_SECURE`), and saved photos go to the app's private
  folder, not the shared gallery.
- The Tor hidden-service private key is stored as a plain
  file because Tor needs it that way. It can't leave the
  phone in a backup, but it is readable on a rooted phone.

## Version history

### Photo posts — 0.5.0-beta1 (2026-12-08)

Posts can now have a photo, not just text. Tap 📷 in the post
composer, pick a picture, and post it — with or without text.
Photos are compressed the same way as chat photos (max 1024 px,
max 400 KB) and shown full-width in the post card; tap a feed
photo to see it full-screen.

- Wire format: the POST message gains two optional fields at
  the end — `<mime>` and `<b64>` — so a photo post is
  `POST<author><postId><ts><text><mime><b64>`. No new verb.
- Backward compatible: old builds (0.4.5–0.4.9) read only the
  first five fields, so a photo post shows as a text post on
  them and never crashes them. 0.5.0 is still NOT compatible
  with 0.4.4 or older.
- Safety: a missing, oversized or corrupt photo is treated as
  "no photo", and feed photos are always decoded sampled down,
  never at full resolution.

### Video "abandoned" fix — 0.4.9-beta1 (2026-12-02)

Going live with video failed with "abandoned": the chat's video
card starts hidden, so its TextureView has no SurfaceTexture
until the card is shown — and a texture from before the card
was hidden is abandoned. `ChatActivity` used to grab whatever
texture was there right after showing the card, which could be
that stale abandoned texture, so the camera session failed. It
now tracks whether the texture is live (`videoTextureReady`,
set in `onSurfaceTextureAvailable`, cleared in
`onSurfaceTextureDestroyed`) and only uses a texture when it
is live. No protocol change: 0.4.9 is compatible with
0.4.5/0.4.6/0.4.7/0.4.8, still NOT compatible with 0.4.4 or
older.

### Real video, direct connection — 0.4.8-beta1 (2026-12-02)

Real live video — but NOT over Tor. Tor is too slow and laggy
for video, so the video goes **direct** from the broadcaster's
phone to each viewer over a plain TCP socket, while only the
announcement ("who is streaming, on what address") travels
over the Tor mesh. The trade-off: it only works when the
phones can reach each other directly — **both on the same
WiFi, or one phone's hotspot**. On mobile data it will not
connect (carrier NAT blocks inbound connections). The video
itself is still AES-GCM encrypted with the group key, so only
group members can watch.

- "📹 Go Live with Video" in the drawer. The broadcaster
  serves H.264 640×480 at 15 fps (~600 kbps) on
  `AppConfig.VIDEO_PORT` (8890). Viewers try each advertised
  local address in turn; if none connects it says so plainly.
- New verbs `VIDEO_START` / `VIDEO_END` (announcement only,
  over Tor). The server tracks one video at a time; the
  broadcaster is the authenticated HELLO name.
- 0.4.8 is compatible with 0.4.5/0.4.6/0.4.7, still NOT
  compatible with 0.4.4 or older.

### Version label fix — 0.4.7-beta1 (2026-12-02)

The launch screen hard-coded "Version 0.4.4-beta1", so every
build still showed 0.4.4 and there was no way to tell whether
the 0.4.6 join fix was actually installed. The launch screen
now shows `AppConfig.VERSION_LABEL` (0.4.7-beta1). No protocol
change: 0.4.7 is compatible with 0.4.5 and 0.4.6, still NOT
compatible with 0.4.4 or older.

### Join fix — 0.4.6-beta1 (2026-12-02)

Fixes the second-phone join loop: the client retried ~15 times,
connected once, then dropped and retried again. Both timeouts
were too tight for Tor. **Install on both phones** — the
challenge fix is on the joining phone, the idle fix is on the
host. 0.4.6 is compatible with 0.4.5, still NOT compatible
with 0.4.4 or older.

- **Challenge wait 3 s → 15 s** (`CHALLENGE_TIMEOUT_MS`):
  the client only waited 3 s for the host's HELLO nonce; over
  a slow Tor circuit it can take longer, so the client sent a
  nonce-less proof, the server rejected it, and it retried.
- **Host idle timeout 90 s → 180 s**: the host dropped a
  client it had not heard from; keepalive pings can stall over
  a slow circuit, so a healthy client could be dropped as
  "stale" right after connecting.

### Security + reliability — 0.4.5-beta1 (2026-12-01)

**This build is not compatible with 0.4.4 or older: every
phone in a group must be on 0.4.5.**

- **Group key rotation.** The host can rotate the group key
  from the drawer ("🔑 Rotate group key", host only). The new
  key is broadcast encrypted under the OLD key. The old key
  stays usable as a grace key for 24 hours so briefly-offline
  members can reconnect and pick it up; after that it is dead.
  New wire verb `REKEY`.
- **HELLO challenge (anti-replay).** The server sends a fresh
  random nonce on every connection and the HELLO proof must
  echo it, so a captured proof can't be replayed.
- **Random salt per group.** New groups get a fresh random
  16-byte salt, stored and shared in the credential. Old
  groups fall back to the legacy group-name salt.
- **Credential v3.** The QR / paste string is now
  `MESHCHAT2|group|passphrase|salt|onion|secret|public|groupKey`
  (8 fields). The parser still accepts old 6-field credentials.
- **Android backup is off** (`allowBackup=false`, backup rules
  exclude everything), so the group key, passphrase and Tor
  hidden-service private key can't leave the phone in a backup.
- **No screenshots.** `FLAG_SECURE` on ChatActivity and
  MainActivity: no screenshots, recordings or recent-apps
  preview.
- **Saved photos stay private.** They now go to the app's
  private external folder, not the shared Pictures/MeshChat
  folder.
- **Grace-key decrypt.** Server, client and chat screen try
  the current key first and the rotated-out key second, so a
  message encrypted just before a rotation still opens.
- **Joining a new group needs the QR / paste.** Because the
  salt is now random, typing just the group name + passphrase
  no longer joins a group made on 0.4.5.

### 0.4.4 and earlier (2026-11-29)

The first working app, built in one day from supplied source
(21 Kotlin files, later 23). Highlights:

- **Security fixes:** hardcoded test passphrase removed;
  cleartext traffic off; group passphrase and key encrypted
  with AndroidKeyStore; the group key is only sent after an
  encrypted HELLO-PROOF (clients that can't prove they know
  the key get nothing); messages sent before HELLO are dropped.
- **Reliability audit:** backup takeover actually works (a
  backup that wins the election promotes itself to host);
  sends no longer vanish silently; lost messages on connect
  fixed; duplicate sends on reconnect fixed; broadcasts go
  through one ordered thread; Tor identity import no longer
  deletes the old identity before validating the new one.
- **Twitch-style live room:** Go Live with a title, red live
  announcement in chat, ● LIVE badge + viewer count, coloured
  sender names. Verbs LIVE_START / LIVE_END / LIVE_JOIN /
  LIVE_VIEWERS. No video in the live room itself.
- **Posts feed:** Chat | Posts tabs, text posts with ❤️ Like
  (tap again to unlike) and 💬 comments, 🔴 LIVE NOW card at
  the top when someone is live. Posts travel encrypted like
  messages and are stored/replayed for late joiners.
- **Live voice room:** 🎙️ Join Voice Room, IMA-ADPCM in pure
  Kotlin (16 kHz mono, ~8 KB/s, 100 ms frames, ~300 ms jitter
  buffer), VOICE wire verb, live-only frames never stored or
  replayed, "🎙️ <name> is speaking" indicator.
- **Staying alive + notifications:** the service restores the
  saved session on a null-intent restart, restarts itself on
  swipe-away via an exact alarm, and the watchdog re-arms about
  every minute while awake (up to ~15 min in deep Doze).
  Messages notify on a HIGH-importance channel with an inline
  Reply action.
- **Anonymous look:** black background, mask (🎭), "No name.
  No number. No trace.", Aboriginal + flag colours, terminal
  green `#00FF41` for status lines.
- **Project:** full Kotlin source, package `com.bitzlink`,
  layouts rebuilt (all `R.id.*` verified), original `res/`
  including launcher icons, `libtor.so` arm64 only, Gradle
  files. No full Android build was run here.

## What's in the project

- 26 Kotlin files, 10,583 lines, package `com.bitzlink`
  - Activities: LaunchActivity, MainActivity, ChatActivity
  - Mesh: MeshService, MeshServer, MeshNode, Replica,
    OutboundQueue, ElectionCoordinator, Heartbeat, Protocol
  - Crypto / storage: CryptoUtils (AES-GCM, PBKDF2 200k),
    GroupKeyHolder, KeyStoreHelper, SessionStore, GroupRegistry,
    AppConfig
  - Tor: TorManager — runs `libtor.so`, SOCKS port 9050,
    hidden service on port 8888, per-group hidden-service
    identity in `tor_hs/<group>`
  - Media: VoiceEngine (IMA-ADPCM), VideoStreamer,
    VideoViewer, VideoWire (AES-GCM frames)
  - BootReceiver, ReplyReceiver, ServiceRestartReceiver
- `app/src/main/AndroidManifest.xml`, layouts
  (`activity_launch.xml`, `activity_main.xml`,
  `activity_chat.xml`), colours, styles, drawables, launcher
  icons (all mipmap densities)
- Gradle files: `settings.gradle.kts`, `build.gradle.kts`,
  `app/build.gradle.kts` (ZXing core +
  zxing-android-embedded), `gradle.properties`
- `CHANGELOG.md` — version history, newest first
