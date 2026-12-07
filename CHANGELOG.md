# MeshChat / Bitzlink — Changelog

Newest first. No full Android build was run here for any version
(no Android SDK on this machine) — compile in Android Studio and
test on two phones before trusting a build.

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
