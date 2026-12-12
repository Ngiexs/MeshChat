# MeshChat / Bitzlink — 0.5.4-beta1

## What is MeshChat?

MeshChat is a private group chat app for Android. There are no
accounts, no servers, no phone numbers and no sign-up. You are a
ghost number, `#00`–`#99` — no real names anywhere in the app.

One phone in the room acts as the host; everyone else connects to
it over Tor (the network that hides your location), so messages
never go through a company server. Backups take over as host if
the host's phone drops out. Everything is encrypted, and DMs and
1-to-1 calls are encrypted between the two phones so the host
cannot read or hear them.

There are two kinds of room:

- **Public room** — built into the app. Install, pick your ghost
  number, tap Connect. No QR, no invite, no address to type:
  every phone shares the same onion address, so your phone finds
  the room on its own. Anyone with the app can join and read it.
  That is the design — a public room, not a private group.
- **Private rooms** — invite-only rooms alongside the public
  room. Create one and it gets its own onion address and random
  passphrase. You share an invite as a QR code or copy-paste
  text. Anyone with the invite is a full member (and can host if
  you drop out, so failover works the same); anyone without it
  cannot find the room or read a thing. History and keys stay
  separate per room. There is no kicking someone out — make a
  new room and re-invite the rest.

What you can do in it:

- **Chat** — group chat and one-to-one DMs, with replies,
  reactions, disappearing messages and photos.
- **Posts and polls** — a feed with text and photo posts, likes,
  comments and two-option polls. Late joiners still see old
  posts.
- **DM calls** — 1-to-1 voice calls over Tor from a DM, with a
  ringing screen even when the app is closed or locked.
- **People + Relay Map** — who is in the room, and a map/diagram
  of the mesh with coarse major-city pins for host and backups
  only ("Brisbane, Australia", never a suburb). Map tiles are
  fetched over Tor only, and fail closed.
- **App lock** — optional PIN (4–8 digits) plus fingerprint.
  Off by default. Locks on cold start and after about a minute
  in the background; calls can still be answered on the lock
  screen without unlocking chat.
- **Tor bridges** — drawer → BRIDGES: Off (default), obfs4,
  Snowflake, or your own bridge lines, to hide that you are
  using Tor at all. See the `libLyrebird.so` note below.
- **Cover traffic** — dummy frames so an observer cannot tell
  from size or timing alone when you are really talking. On by
  default, toggle in the drawer.
- **Panic wipe** — the red PANIC button in the drawer wipes all
  MeshChat messages, keys, rooms, settings and Tor data on the
  phone, offers to delete the project folder / zip / APK traces
  in Downloads, then uninstalls the app. Cannot be undone. Test
  it only on a spare install.
- **Key rotation** — the host can rotate the group key; current
  members pick it up, removed members cannot get back in. Each
  ghost also has their own sender key that rotates every 24
  hours, so a leaked key covers one day, not forever.

Gone since 0.5.3 (do not go looking for them): Go Live, the
group voice room, and live video were removed. Voice now means
DM calls only.

## How to build it

**On the phone (the way Dylon builds): Code On The Go.**

1. Unzip this project **over** your existing phone project —
   do not delete the old folder first. This zip does **not**
   contain `gradle/libs.versions.toml` (the AGP versions live
   in that file on the phone) and does not contain
   `gradlew` / `gradle-wrapper.jar`. Unzipping over the top
   keeps your `libs.versions.toml`, which the root
   `build.gradle.kts` needs (`alias(libs.plugins...)`). A fresh
   folder with only this zip will not build until that file is
   put back.
2. Hit Run. The Tor binary
   (`app/src/main/jniLibs/arm64-v8a/libtor.so`, Tor 0.4.9.17,
   7.3 MB) is already in the project.
3. **Do not swap the build files for AGP 8 versions.** This
   project builds with AGP 9 / Gradle 9.6.1 / Kotlin 2.3.21 on
   the phone; AGP 8 cannot resolve on the phone and cannot run
   on Gradle 9.6. The comments in both `build.gradle.kts`
   files explain why — believe them.
4. Only arm64 phones are supported (Gradle filters to
   arm64-v8a only, because that is the only `libtor.so`
   supplied). It will not run on 32-bit or x86 phones.
   Minimum Android is API 26 (Android 8).

**Android Studio:** same warning — you need a
`gradle/libs.versions.toml` with AGP 9 plugin versions and a
Gradle wrapper (9.6.1, see `gradle/wrapper/gradle-wrapper.properties`)
before it will sync. Those files are not in this zip, on
purpose, so the phone build is never silently changed.

**Bridges need one extra file.** `libLyrebird.so` (one file
covers obfs4 + Snowflake + WebTunnel) is **not** bundled. Take
it from the Tor Browser for Android **arm64** APK
(`lib/arm64-v8a/`) and put it in
`app/src/main/jniLibs/arm64-v8a/` next to `libtor.so` before
building. Orbot does not contain a usable copy. Until that file
is in, turning bridges on **fails closed**: Tor does not start,
the status line says why, and the app never silently connects
direct instead. Test that fail-closed message first, then add
the file and connect for real.

**This 0.5.4-beta1 code did compile on Dylon's phone**, and
public-room chat, DM and call worked between two phones. The
README, changelog header and HTML breakdown were corrected
afterwards — no code was changed for that docs fix, so this is
the same code that was tested. The newer features below still
need their own two-phone test before you trust them. If `e:`
errors show, send back the full list.

## Signing a release — keep the key off GitHub

- Make a new signing key before your next release: the old
  `release.keystore` was uploaded to the public GitHub repo by
  mistake, so it is burned — never use it again, even though
  the file has now been deleted from the repo (it is still in
  the repo's history).
- Never upload a keystore or `release.properties` (it holds the
  keystore password) to GitHub. Keep both on your computer
  only. `.gitignore` blocks `*.keystore`, `*.jks` and
  `release.properties` — but the GitHub repo's own `.gitignore`
  was the Android Studio default, where the keystore lines are
  commented out, so replace that file with this project's
  `.gitignore` before you push again, and check the file list
  on GitHub before you commit.

## How to use it

1. **Join the public room:** install the app, pick your 2-digit
   ghost number and tap Connect. The first phone to open the
   room hosts it; the rest join automatically. If your number
   is already taken in the room you will be told — pick another.
2. **Private room:** from the join screen, create a room or
   join with an invite (scan the QR, or paste the invite text).
   The drawer shows the current room, Switch room, and Invite
   (private rooms only). Deleting a saved room removes this
   phone's copy only, not the room for everyone else.
3. **Chat, post, call:** Chat | Posts | People tabs at the top.
   Tap a name to DM; the 📞 button in a DM rings that ghost.
   Settings live in the slide-in drawer (tap your ghost-number
   avatar): disappearing messages, backup on/off, location
   sharing, screenshots, cover traffic, bridges, app lock,
   Relay Map, mute/quiet hours, Leave room, and PANIC.
4. **Backup / failover:** phones with backup on are backups and
   one takes over as host if the host's phone dies (roughly
   60–90 seconds). Not every phone is a backup any more — the
   drawer toggle decides.
5. **Staying connected:** the app tries to stay alive when
   swiped away and to notify you of new messages (notifications
   never show message bodies; inline Reply is dropped while an
   app-lock PIN is set). Android throttles this — see limits.

## Public room keys — never GitHub

The public room's onion address, hidden-service keys and
passphrase live ONLY in
`app/src/main/java/com/bitzlink/PublicRoomSecrets.kt` — a plain
Kotlin file, no Gradle wiring needed, just drop in the files
and build. It ships inside Dylon's private zip so the phone
build works, and `.gitignore` blocks it from git. It is NEVER
in the source anywhere else and NEVER on GitHub. Do NOT upload
that file, or a zip containing it, to GitHub or anywhere public.
`PublicRoomSecrets.kt.example` next to it is the safe template
for making your own room with your own keys.

Anyone with the built APK can join the public room and read
everything in it. If the room ever needs to go private again,
generate new keys, put them in a new `PublicRoomSecrets.kt`,
and ship a new build to everyone.

## Colours

Black background, Aboriginal yellow `#FFD100` as the main
accent, red `#C8102E`, and Australian flag blue `#00247D`,
with a red/yellow/blue strip across the launch, join and chat
screens. Status and prompt lines are hacker-terminal green
`#00FF41`.

## Tested vs not tested yet

Tested on real phones (0.5.4-beta1, 2026-12-12): it compiled
on Dylon's phone; public-room chat, DM and call worked between
two phones; BRIDGES and APP LOCK showed in the drawer.

Still to test, in this order:

1. Public room again on both phones: chat, DM, call.
2. Private room: create on one phone, join by invite on the
   other, then kill the host and watch failover.
3. App lock: set a PIN, lock/unlock, wrong PINs, a call while
   locked, Accept from the notification.
4. Bridges: obfs4 **without** `libLyrebird.so` first (expect
   the fail-closed message), then add the file and connect.
5. Panic on a spare install only.
6. Only after 0.5.4 passes: move to 0.5.5-beta1 (the bug-fix
   round) and repeat the same test order.

## Honest limits

- **Both phones should run the same build.** Group messages
  from very old builds (group-key-only, no sender key) are
  dropped instead of trusted, and sealed DMs/calls need a
  recent build on both ends. When in doubt, update both.
- **Known bugs are fixed in 0.5.5, not here.** This 0.5.4 build
  is the tested baseline. A later audit found, among other
  things, that the host listens on all network interfaces (so
  the same Wi-Fi could reach the phone's real IP, bypassing
  Tor) and that a message that is exactly `PAD` is eaten. Test
  0.5.4 first as the baseline, then move to 0.5.5.
- **The host is not blind.** DM/call contents and who-talks-to-
  who are sealed in the message data, but the host phone still
  sees which connection each line arrived on. A malicious host
  can also try to substitute a member's announced keys to
  clients; identity-key changes are pinned and warned about,
  but treat a key-change warning seriously.
- **Private-room invite = full membership.** Anyone holding the
  invite can read, post and take over hosting. Share it like a
  key, not like a link.
- **Bridges hide Tor use from your local network only.** The
  bridge still sees your phone's IP, bridge lines go stale, and
  the public room is still public to anyone with the app.
- **App lock is a UI gate.** Service, Tor and message arrival
  keep running behind it. Fingerprint unlock accepts any
  fingerprint/face enrolled on the phone.
- **Stay-alive is best-effort.** Android throttles the watchdog
  to about once a minute while awake and up to ~15 minutes in
  deep Doze. Samsung's battery optimiser can kill it anyway —
  set Battery to Unrestricted for MeshChat if it keeps dying.
- **Tor is slow.** Expect a few hundred ms of delay on calls
  and a slow first connect while Tor builds a circuit.
- **Docs were corrected after the build.** The code in this
  zip is unchanged from the 0.5.4-beta1 build that compiled on
  the phone; only README/CHANGELOG/HTML wording was fixed.

## Security — what to know

- Encryption: AES-GCM; group key from PBKDF2-HMAC-SHA256 at
  600k iterations; per-sender epoch keys (24 h); EC P-256
  identity keys with ECDH for DMs and call audio; identity keys
  pinned on first sight, changes warned in the UI.
- Secrets at rest are wrapped with the AndroidKeyStore master
  key (passphrases, room invites, bridge lines, PIN hash) —
  never stored plaintext, and a wrap failure refuses the save
  instead of falling back to plain.
- Android backup is off, and backup/transfer rules exclude
  everything, so keys cannot leave the phone in a backup.
  Screenshots can be blocked in the drawer, and are forced
  blocked while an app-lock PIN is set.
- The Tor hidden-service private key is stored as a plain file
  because Tor needs it that way. It cannot leave the phone in a
  backup, but it is readable on a rooted phone.
- Tamper warnings (signing-certificate change, debugger, root,
  Frida) are warnings only, never a block.

## What's in the project

- 40 Kotlin files, 18,474 lines, package `com.bitzlink`
  (`ChatActivity.kt` alone is 5,405 lines)
  - Screens: LaunchActivity, MainActivity (room picker),
    ChatActivity, LockActivity, RelayMapActivity/View/Page
  - Mesh: MeshService, MeshServer, MeshNode, Replica,
    OutboundQueue, ElectionCoordinator, Heartbeat, Protocol,
    PeerState, Ghost
  - Rooms: PrivateRooms, GroupRegistry
  - Crypto / storage: CryptoUtils, SenderKeys, IdentityKeys,
    GroupKeyHolder, KeyStoreHelper, SessionStore, AppConfig
  - Tor: TorManager (runs `libtor.so` 0.4.9.17, SOCKS per room,
    hidden service on port 8888), TorBridges, TorHttp
  - Calls: VoiceEngine (IMA-ADPCM) powering DM calls
  - Security: AppLock, PanicWipe, TracesWipe, TamperCheck,
    CityLabel
  - System: MeshChatApp, BootReceiver, ReplyReceiver,
    ServiceRestartReceiver
- `app/src/main/AndroidManifest.xml`, 5 layouts, colours,
  styles, drawables, launcher icons (all mipmap densities)
- Gradle files: `settings.gradle.kts`, `build.gradle.kts`,
  `app/build.gradle.kts` (ZXing core + zxing-android-embedded
  for invite QR codes), `gradle.properties`,
  `gradle/wrapper/gradle-wrapper.properties`
  (no `libs.versions.toml` / wrapper jar in the zip — see
  "How to build it")
- `CHANGELOG.md` — full version history, newest first
- `RELEASE_NOTES_0.5.3.md` — notes from the 0.5.3 round
