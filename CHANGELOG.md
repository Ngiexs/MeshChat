# MeshChat / Bitzlink — Changelog

Newest first. Builds are compiled on Dylon's phone (Code On The
Go, AGP 9); the machine that prepares these zips has no Android
SDK, so no full Android build is run there. 0.5.4-beta1 did
compile on the phone and public-room chat, DM and call worked
between two phones. Every new version still needs its own
compile and two-phone test before trusting it.

## 0.5.4-beta1 — 2026-12-12 — Test release rename

Docs correction (2026-12-12, no code change): README.md was
rewritten to current truth (it still said 0.5.0-beta1 / Tor
0.4.9.11, with no private rooms, app lock or bridges), this
changelog header was corrected, and the HTML breakdown was
fixed to match. The code in this 0.5.4-beta1 zip is unchanged
from the build that compiled and passed public-room chat, DM
and call on two phones. Test this version first; the bug-fix
round is 0.5.5-beta1, after it.

Same code as the last 0.5.3-beta1 zip (45 audit fixes, private
rooms, app lock, bridges), renamed at Dylon's request after it
compiled on his phone and public-room chat, DM and call worked
between two phones, with BRIDGES and APP LOCK showing in the
drawer. Version label only — no code changes. Still to test:
private room create/join, app lock PIN flow, bridges
fail-closed check before adding libLyrebird.so, failover, and
panic on a spare install.

## 0.5.3-beta1 — 2026-12-12 — Tor bridges (hide Tor use)

Bridges hide the fact that this phone is using Tor from the
local network (ISP / Wi-Fi). Off by default — with bridges off,
torrc and behaviour are exactly as before. Version stays
0.5.3-beta1. No new dependencies. The transport binary is NOT
bundled (see below); until it is added, turning bridges on
fails closed: Tor does not start and never silently falls back
to a direct connection.

- Drawer gains a BRIDGES section: mode Off / obfs4 / Snowflake
  / Custom, paste-your-own bridge lines, plain-words status
  (including which transport file is missing). Fresh lines come
  from bridges.torproject.org or the Telegram bot
  @GetBridgesBot; no bridge addresses are hardcoded (they
  rotate). Snowflake needs no lines — it finds a volunteer
  proxy through the public broker — but a current pasted
  Snowflake line overrides the built-in broker config if that
  ever goes stale.
- New TorBridges.kt: app-wide settings (bridges are about this
  phone's network, not a room), pasted lines KeyStore-wrapped
  in their own prefs file, never plaintext, never logged.
  Legacy plain lines from SessionStore are migrated once to
  Custom mode and the plaintext copy cleared. Lines are parsed
  strictly and rebuilt before reaching torrc (no smuggled
  directives): obfs4 needs cert=, webtunnel needs url=https://,
  malformed lines get a plain-words error naming the line, and
  bad settings are refused, not silently ignored.
- TorManager resolves the bridge plan before writing torrc:
  UseBridges 1 + ClientTransportPlugin exec lines pointing at
  the transport binary in the native library dir + the user's
  Bridge lines. Bridges on but unusable (binary missing, bad
  or missing lines) = Tor does not start, status says why.
- Changing bridge settings restarts the live session cleanly
  (MeshService.restartForBridgeChange): node/server and Tor
  cycle through the existing stop/start paths, replica,
  listeners and keys are kept, no orphan Tor processes.
- Status line shows "via obfs4 bridge" / "via Snowflake
  bridge" / "via bridge" while bridges are on. Logs carry mode
  and line count only, never bridge addresses.
- Panic wipe clears bridge settings and lines explicitly, on
  top of the prefs/master-key wipe.
- Transport binary needed: libLyrebird.so (one file covers
  obfs4 + Snowflake + WebTunnel + meek_lite), taken from the
  Tor Browser for Android arm64 APK (lib/arm64-v8a/) and put
  in app/src/main/jniLibs/arm64-v8a/ before building, like
  libtor.so. Older single-transport names libObfs4proxy.so /
  libSnowflake.so (lowercase also accepted) work too. Orbot
  does NOT contain a usable transport executable — its
  IPtProxy runs in-process as a JNI library and cannot be
  exec'd by Tor.
- Honest limits: bridges hide Tor use from the local network
  only. The bridge itself still sees this phone's IP, the
  public room is still public to anyone with the APK, and
  bridge lines go stale/blocked over time.

## 0.5.3-beta1 — 2026-12-12 — App lock (PIN + fingerprint)

Optional app lock, off by default: with no PIN set nothing
changes at all. Version stays 0.5.3-beta1. No new dependencies —
fingerprint uses the framework BiometricPrompt (API 28+), PIN is
the fallback on API 26/27 and phones with no fingerprint set up.

- Drawer gains an APP LOCK section: Set PIN / Change PIN /
  Remove PIN, fingerprint toggle (only offered when the phone
  has biometric hardware + enrolment), and Lock now. Changing
  or removing the PIN asks for the current PIN first.
- PIN is 4–8 digits, stored only as a salted PBKDF2-HMAC-SHA256
  hash (120k iterations) wrapped with the AndroidKeyStore master
  key, in its own app-wide prefs file — never plaintext, never
  per-room. If wrapping fails the PIN is refused, not stored
  plain. Wrong PINs back off: first 4 misses free, then 30 s
  doubling to a 15-minute cap, persisted so force-stopping the
  app does not reset the wait. No wipe-on-failed-attempts — the
  panic button already covers destruction.
- Lock engages on cold start and after 1 minute in the
  background (activity counting in the new MeshChatApp
  Application class). Cold entry is gated before anything
  renders, so no chat or room content sits behind the lock
  screen; the lock screen itself is FLAG_SECURE, and while a
  PIN is set FLAG_SECURE is forced on in Main/Chat/RelayMap so
  the Recents thumbnail cannot show chat while locked (the
  screenshots toggle still controls its own setting; removing
  the PIN restores it). Back on the lock screen backgrounds
  the task, still locked.
- Fingerprint is a convenience gate only, not bound to a
  cryptographic key: anyone whose fingerprint/face is enrolled
  on the phone can unlock if the toggle is on. PIN pad is
  always right there; "Use PIN" on the prompt drops to it.
- Calls while locked ring on the lock screen (full-screen
  intent retargeted there) with Accept/Decline, then Mute/End
  in call — answering never unlocks chat, and hanging up
  returns to the PIN pad. Tapping Accept on the notification
  auto-answers on the lock screen. "Unlock with PIN" during a
  call shows the pad while the call keeps running. Decline from
  the notification still works without unlocking.
- Notifications stay content-hidden; while a PIN is set the
  inline Reply action is dropped (and ReplyReceiver refuses
  stale ones) so nobody can send as you from behind the lock —
  tap, unlock, reply in the app. The lock is a UI gate only:
  service, Tor, message arrival and watchdog keep running.
- Panic wipe clears the PIN/fingerprint settings too (explicit
  AppLock.clearAll, on top of the prefs + master-key wipe).
- Fix spotted on the way: SessionStore.getTorBridges had a
  dangling elvis operator with no right-hand side — a syntax
  error that would have failed the build. Fixed to `?: ""`.

## 0.5.3-beta1 — 2026-12-12 — Private invite-only rooms

Private rooms now sit alongside the public room; the public
room's onion, passphrase, join flow and behaviour are unchanged,
and the version stays 0.5.3-beta1.

- Create a private room from the join screen: Tor itself
  generates the room's hidden-service identity (never hand-rolled
  keys), the passphrase and salt are SecureRandom-generated on
  the creator's phone, and the group key is PBKDF2 600k exactly
  like the public room. Creator hosts first.
- Invite by QR or copyable text
  (`MESHCHAT-PRIVATE-ROOM-V1` + base64url JSON, ~620 chars —
  one QR at error-correction M, paste always available). The
  invite carries the room name, onion, passphrase, salt and the
  hidden-service identity, so any member can host/backup and
  failover works like the public room. Trade-off, stated in the
  invite dialog: anyone with the invite is a full member who can
  also take over hosting; anyone without it cannot find or read
  the room. Bad/partial invites get a plain-words error.
- Join by scanning the QR (zxing, camera asked at scan time) or
  pasting the invite. Same ghost number in every room.
- Saved rooms are stored KeyStore-wrapped, never plaintext.
  Each room is an internal group (`priv-<random id>`) with its
  own session file, Tor identity directory, sender/identity
  keys and settings; switching rooms stops the old session,
  clears the replica and in-memory keys, and starts fresh, so
  history and keys never cross rooms. Drawer shows the current
  room, Switch room, and Invite (private rooms only).
- Everything works the same in a private room: host election,
  backup/failover on the room onion, sealed DMs/calls, sender
  epoch keys, posts/polls, Relay Map city labels, cover
  traffic. Tor refuses to publish a private room without its
  saved identity instead of inventing a random onion.
- Deleting a saved room (with confirm) removes this phone's
  copy only — record, session and identity — not the room for
  other members. Panic wipe explicitly clears saved private
  rooms/invites as well as everything it already wiped.
- Fixes spotted on the way: stray attribute-like text lines in
  the drawer layout removed; a room/group change delivered to a
  live ChatActivity now restarts the screen instead of
  relabelling the old room.

## 0.5.3-beta1 — 2026-12-12 — Second audit: all 45 bugs fixed

Second full code audit (45 findings: 7 crash, 21 wrong behaviour,
12 security, 5 minor) — every one fixed. Version stays
0.5.3-beta1. Both phones should run this build: group messages
that open only with the shared group key (old builds) are now
dropped instead of trusted, and sealed DM/call envelopes carry
GCM context binding (old stored sealed DMs still open via a
legacy fallback).

Crash:
- Panic/traces flow rebinds to the current activity and guards
  every dialog, so rotation mid-flow cannot strand the
  uninstall; the traces MediaStore step is gated to Android 10+
  (API 29) instead of crashing on API 26–28; SAF folder deletion
  runs on a background thread with collected children and a
  depth cap.
- onResume call-peer race (capture once, no `!!`); avatar colour
  no longer crashes on Int.MIN_VALUE hashes (chat + Relay Map).
- Bounded line reader everywhere on the wire (2,000,000 chars —
  above the largest legitimate photo/post line), bounded accept
  pool, pre-HELLO connection cap + 60 s socket timeout: an
  unauthenticated peer can no longer OOM the host.
- ChatActivity onDestroy clears both service listeners, dismisses
  call dialogs, stops the ringtone, unbinds a pending bind;
  dialog shows guard isFinishing/isDestroyed.

Wrong behaviour:
- BACKUP_RANK/CANDIDATE now pack as separate fields (backup rank
  and election candidates were silently ignored); election
  joinedAt updates on re-register; stale-client sweep does the
  same cleanup as disconnect.
- Panic can fire twice in one process (uninstallFired reset).
- Restore/ticker cannot stack duplicate Tor listeners or nodes
  during bootstrap; Tor listeners deduped and capped.
- Call signalling reports real success/failure and only commits
  call state on success; VoiceEngine.start() returns Boolean;
  call-state transitions synchronised; mic-permission accept
  verifies the same peer is still ringing.
- Sender epoch rotation persists immediately; late joiners learn
  existing peers' identity keys; shared-key cache invalidated on
  peer key change.
- History reload keeps photo posts, polls and votes; retry cannot
  render group history into a DM. Replay no longer wipes DM
  history/unread/deleted-sigs; Clear History clears the feed.
- Live group read receipts send (real msgId threaded through);
  host typing sends. Photo goes to the conversation it was
  picked in, not the one active at Send.
- HELLO check-and-register is atomic, second HELLO ignored, ghost
  number validated. Seen-marking happens after successful
  handling everywhere; undecryptable lines are not stored.
- All per-client writes go through one ordered queue per client;
  a slow client is dropped instead of blocking the room.
- stopAll clears pending sends/held DMs/cities/listeners/identity
  state and can cancel watchdog/restart alarms; held DMs are
  bounded and expire; host DMs with no server are held, not lost.
- Tor stop never blocks the UI thread; failed Tor processes are
  destroyed; 5-minute bootstrap watchdog errors listeners.
- City label rejects fixes older than 5 minutes and the resolve
  flag resets on no-fix. Replica TTL sweep runs by each
  message's own TTL regardless of the local setting.
- Traces scan matches regular files/real directories only, SAF
  target verified as the project before deleting, MediaStore
  rows matched by relative path + name.
- Join screen: mic permission moved to call time, notifications
  then battery sequentially. onNewIntent identity change restarts
  the screen so it actually applies.

Security:
- Panic stops the live service (bound-service safe), cancels
  alarms, clears clipboard/WebView/no-backup/external media+OBB,
  deletes the KeyStore master key, takes no persistable SAF
  grant — data cannot resurrect during the traces dialog.
- Group impersonation closed: decryption reports whose key
  opened a message and it must match the claimed sender, for
  chat/photo/post/comment/reaction/poll/vote, live and history.
  Group-key-only messages are dropped, never rendered as the
  claimed ghost.
- DM reactions are sealed to the DM peer only; the group-visible
  signature leak (partner + body hash) is gone.
- Legacy offline DMs are held per-target on the host, never in
  the broadcast replica; clients skip legacy DMs in replay.
- Identity keys pinned on first sight; a changed key warns in the
  UI instead of swapping silently. Sender epochs bounded
  (no jump past highest known + 1). GROUPKEY validated and sent
  only after NAME_TAKEN/FULL checks, accepted once per connection.
- BACKUP_JOIN/CANDIDATE/TYPING/ACK/READ rebuilt with the
  authenticated name; claimed-name fields are never trusted.
- Sealed calls have a replay cache; sealed DM/call ciphertexts
  bind context+nonce as GCM AAD. Call audio epoch fallback only
  when the peer key is genuinely unknown.
- Relay Map WebView fails closed: non-allowlisted requests get
  an empty response, DOM storage off, redirects stay on the
  allowlist — no direct load can leak the real IP.
- Notifications never show message bodies, fire from one place
  (the service), use Ghost.display, and are suppressed during
  replay.
- Logs carry counts, not names; no identity fingerprints, no Tor
  stdout lines. Sealed-blob ACKs rate-limited; oversized
  ciphertexts rejected before trial decryption.

Minor:
- Dead code deleted (incl. TorManager.exportHsBundle, which
  exported the hidden-service secret). Stale comments and
  manifest drift fixed (WAKE_LOCK and camera uses-feature
  removed; USE_EXACT_ALARM kept, SCHEDULE_EXACT_ALARM removed).
- Padding sized by UTF-8 bytes. ECDH key ordering is now
  lexicographic by bytes (both phones on this build derive the
  same keys; pairs whose order flips get new derived keys).
- Secret-wrap failure surfaces to callers and never stores
  plaintext; deleted-sigs capped. LaunchActivity handler
  removed on destroy; search filter covers new bubbles and
  dividers; future timestamps show a date; reply preview never
  splits a surrogate pair; feed collections bounded (200 posts /
  200 comments); live votes on closed polls rejected (history
  votes still count); identical comments dedupe by wire id;
  drawer animation cannot hide a reopened drawer.

Extra bugs found while fixing:
- Sender key is now announced synchronously right after HELLO,
  before pending sends drain, and re-announced on every new
  connection — after a host failover the new host previously
  never learned the key, which under the impersonation fix
  would have dropped every message.
- MeshServer.areBackupsFull, Replica.seen and
  TorManager.shortOnion were dead code; deleted.

## 0.5.3-beta1 — 2026-12-11 — Panic: "Delete traces?" step

- After the in-app wipe and before the uninstall, the panic flow
  now asks whether to delete the traces left on shared storage:
  the extracted project folder (CodeOnTheGoProjects/meshchat —
  full source, including PublicRoomSecrets.kt), the project zip
  in Downloads, and any MeshChat/Bitzlink APK in Downloads. Only
  traces that actually exist are listed; nothing is deleted
  without tapping "Delete all" in that dialog.
- Deletion order per item: direct delete first, then MediaStore
  delete for Downloads files (Android 10+ shows the system's own
  confirmation — that IS the prompt), then a Storage Access
  Framework folder pick for the project folder (user grants the
  folder once, the app deletes it through DocumentsContract).
  Whatever is left is shown with exact paths plus an "Open
  folder" button, so it can be deleted by hand in Files.
- The traces step never blocks the uninstall: Skip, dismissing
  the dialog, cancelling a system picker, or a failed delete all
  still end with the uninstall intent firing. No new permission
  (deliberately no MANAGE_EXTERNAL_STORAGE / All Files Access).
  The panic confirm dialog now also mentions the traces step.

## 0.5.3-beta1 — 2026-12-11 — Audit fixes 3–23 (the other 21 findings)

- Held host DMs: retryPendingHostDmFor kept the target name as the
  message ID, so only the first held DM per target was delivered.
  It now carries the original ID (Triple) through the retry.
- ROSTER: the server sent one pipe-joined field while clients
  require four separate fields, so clients never got roster
  updates. Both server sends now pack four fields; People counts
  stay fresh on clients.
- DM history: received DMs are stored in the local replica (node)
  and rendered from it on reload (activity), so a DM conversation
  survives rotation/reconnect instead of coming back empty.
  Disappearing DMs are now also swept out of storage on expiry.
- Replay order: CITY and SENDER_KEY lines now go out before the
  replay, so a late joiner's history cannot arrive before the keys
  needed to decrypt it.
- Tor bootstrap %: "Bootstrapped " is 12 chars, the code used
  idx + 13, so 100% read as 0%. Now idx + 12.
- Legacy call verbs: the host forwarded the client's claimed
  sender field verbatim. The line is now rebuilt with the
  authenticated HELLO name before routing. Sealed calls were
  already immune and are untouched.
- Legacy DM to an offline target: was silently dropped. It is now
  stored (rewritten with the sender's name, as forwarded) and acked
  as stored, so the recipient gets it on reconnect.
- Call audio: a frame that fails every decryption is now dropped,
  never played as raw audio (ECDH ciphertext as ADPCM was loud
  garbage). Accepting a call now also checks the peer's identity
  key first and declines when it is unknown, instead of accepting
  a call that can never carry audio.
- Zombie calls: beginCallAudio now reports failure, and both the
  incoming accept and the outgoing accept hang up (CALL_END +
  clear state) instead of showing an in-call bar with no audio.
- Accepting a call now checks/requests the microphone permission
  first, like outgoing calls do (grants complete the accept,
  denials decline the call).
- A second incoming-call dialog can no longer stack on the first:
  the old one is dismissed before the new one is built.
- The call timer tick is removed in onDestroy, so it cannot leak
  the destroyed activity.
- trimMsgSenders evicted an arbitrary half of the ACK/READ routing
  table (map order). It now evicts the oldest by recorded
  insertion time.
- IdentityKeys.hex and TorManager.shaPrefix sign-extended bytes
  ("%02x" on a signed Byte), collapsing sealed-hint entropy to as
  little as 8 bits. Both now mask with 0xFF, so hints are full
  64-bit again and nonces are a fixed 16 hex chars.
- Sealed-DM ACKs: every client now acks every sealed blob, so the
  host sees acks from the whole room and cannot tell who the
  recipient is. Read receipts are no longer sent for DMs at all —
  a READ names its reader, and the host sees the line itself, so
  not forwarding it server-side would not have helped.
- Call audio plaintext fallbacks are gone: when sealing fails the
  frame is dropped in the node, the server, and the service
  (ECDH -> epoch key -> drop; no raw Base64 audio any more).
- Panic wipe now cancels all posted notifications first, so no
  message text is left sitting in the shade.
- PONG is now sent as a proper packed line instead of "PONG|#NN".
- Re-joining backups get their rank from join order (how many
  joined before them) instead of map iteration order.
- A failed SENDER_KEY announcement is now retried: the flag is
  only set after a successful write (node) / after the broadcast
  is queued (server).
- Double toast: the ring timeout now marks the call as ended by
  timeout, so a "Call ended" arriving just after does not toast
  on top of "No answer" / "Missed call".
- No full Android build was run here — extract, hit Run, test on
  two phones both on this build (see the test list below the zip).

## 0.5.3-beta1 — 2026-12-11 — Audit fixes 1 + 2 (the two show-stoppers)

- trackAck no longer calls itself: it now stores the line in
  pendingAcks, so a client can actually send messages, photos,
  posts and reactions again instead of crashing the send thread
  with a StackOverflowError and silently dropping everything.
- PAD padding is stripped on decrypt: SenderKeys.decryptCipher
  now runs every decrypted plaintext through unpadPlain, and
  parsePlainAndDispatch strips it too, so plain messages show
  their real text instead of "PAD" and TTL expiry works again
  (the unstripped marker added two extra fields, shifting the
  text and TTL positions). Sealed DMs were never padded and are
  unaffected; stripping is idempotent.
- The other 21 audit findings are now fixed too — see the entry
  directly above this one. No full Android build was run here —
  extract, hit Run, test on two phones both on this build.

## 0.5.3-beta1 — 2026-12-10 — Live + group voice removed, DM calls, slide-in drawer

- Live and the group voice room are gone, code and all: no Live tab,
  no Voice tab, no LIVE NOW banner, no live protocol (LIVE_START /
  LIVE_END / LIVE_JOIN / LIVE_VIEWERS), no Tor video (VIDEO_START /
  VIDEO_END / VIDEO_LOVE / VIDEO_COMMENT, VideoStreamer, VideoViewer,
  VideoWire, the per-phone video onion in TorManager), no group
  voice room (VOICE, startVoiceRoom, broadcastVoice). VoiceEngine
  stays — it now powers 1-to-1 DM calls.
- DM calls: a 📞 button in a private chat header rings the other
  ghost over Tor (CALL_RING / ACCEPT / DECLINE / END / AUDIO, host
  routes to the target only, never broadcast). Ringing dialog +
  ringtone, in-call bar with peer + timer + Mute + End.
- The old menu page is now a Facebook-style slide-in drawer from
  the left: ghost-number avatar in the header opens it, scrim tap
  or Back closes it. Profile at the top (your number + Host /
  Backup / Member status), settings below.
- libtor updated 0.4.9.11 → 0.4.9.17 (taken from Orbot 17.9.8's
  bundled Tor; same ARM64 build, runs as a program, no Kotlin
  changes needed). AppConfig.TOR_VERSION now says 0.4.9.17.
- The two adaptive-icon files (mipmap-anydpi-v26/ic_launcher.xml
  and ic_launcher_round.xml) are gone from the project tree to
  match the phone: they pointed at drawable/ic_launcher_foreground
  and the build kept failing to link it even though the PNG was
  there. Without them the launcher uses the mipmap webp bubble
  icons instead, and the build works.
- Call ring timeout (30 s): an unanswered ring no longer hangs
  forever. Outgoing: after 30 s the call ends and shows "No
  answer" (this also covers ringing an offline phone, whose
  ring the host drops silently). Incoming: after 30 s it
  auto-declines and shows "Missed call". Timeout runs in
  ChatActivity while the UI is up and in MeshService as a
  backstop when it is not; both count from when the ring
  started, so opening the app late does not restart the clock.
- Incoming call when the app is not open: a CALL_RING now
  shows a high-priority incoming-call notification with a
  full-screen intent (new "MeshChat Calls" channel,
  USE_FULL_SCREEN_INTENT) when no activity is in the
  foreground — it opens the right DM and shows the ringing
  dialog, with Accept / Decline actions, and the service
  rings itself. The service ringtone and notification stop
  on answer, decline, hang-up or timeout. Found while doing
  this: the ringing dialog never showed even with the app
  open — ChatActivity never overrode onCallRing, so the
  service's ring went nowhere. It is wired up now.
  Accepting a call also shows the in-call bar on the callee's
  phone now (before, the callee had audio but no bar and no
  way to hang up).
- Calls are now private from the host: call audio is encrypted
  with the ECDH identity key shared with the other ghost
  (same ECDH + HKDF-SHA256 derivation as private DM text,
  fresh IV per frame, AES-GCM). The host only routes opaque
  bytes and cannot decrypt. It falls back to the sender epoch
  key only when the other phone's identity public key is
  unknown. Old builds cannot hear new call audio — both
  phones must be on this build for calls to work (an old
  build on the other end will hear nothing, and a new build
  will hear nothing from an old build whose key it knows).

- Sealed routing (Feature 2) — the host can no longer tell who
  talks to who from the message data:
  - Group messages: the "sender:epoch" tag is gone from the wire.
    A group line is now MSG<msgId><cipher> only — the sender is
    inside the encrypted payload, and receivers decrypt by trial
    (group keys, then every known sender key). The host forwards
    opaque blobs and keeps no sender in its stored/replayed lines.
    Old builds CAN still read new group messages (same encryption,
    tag optional, trial fallback).
  - DMs: now sealed broadcast blobs, DM<msgId><hint><cipher>. The
    hint is the first 8 bytes of HMAC-SHA256 over the ECDH shared
    key of the two parties and the message id, as 16 hex chars.
    The host broadcasts the blob to the whole room; every client
    tries one cheap HMAC per known peer and only the intended
    recipient opens it — everyone else drops it silently, with no
    mark-seen and no ack. The host cannot tell the recipient from
    the data, and sealed DMs are replayed to an offline recipient
    as opaque blobs. If the recipient's identity key is not known
    yet, the DM is held in memory (never sent in a form the host
    could open) and sent when their SENDER_KEY arrives; the sender
    is told it is waiting. Old-format DMs from old builds are
    still understood (and still show sender/target on the wire).
  - Calls: CALL_RING / ACCEPT / DECLINE / END and CALL_AUDIO now
    travel as CALL_SEAL<hint><nonce><cipher> — the inner line
    (CALL_RING<from> etc.) is encrypted with the ECDH shared key
    and broadcast to the room; only the target opens it, and the
    inner caller must match the peer whose key opened it. The 30 s
    ring timeout and the incoming-call notification when the app
    is closed work through the sealed flow (the target's service
    opens the blob and fires onCallRing). A ring is only sent when
    the peer's key is known — otherwise the caller is told to wait
    for their key. CALL_AUDIO falls back to the old plaintext line
    only if the key is unknown mid-call.
  - Sender/target were removed from host routing logs and from
    stored/replayed history wherever the data itself carried them.
  - HONEST LIMIT: the host process can still correlate a message
    with the connection it arrived on, because it is the server —
    this hides who-to-whom from the message data, logs, replays
    and traffic captures; it does not make the server blind at
    the connection level.
  - COMPATIBILITY: all phones must be on this build for DMs and
    calls. Old builds CAN still read new group messages. Old
    builds CANNOT read sealed DMs or sealed calls (dropped
    silently); new builds can still read old-format DMs and calls.
- Panic button (Feature 5): a red PANIC button at the bottom of
  the slide-in drawer, after Leave group, with a warning line
  above it. Tap it and a confirmation dialog says this
  permanently deletes all MeshChat messages, keys, photos,
  settings and Tor data and then uninstalls the app, and cannot
  be undone. On confirm, PanicWipe wipes first, on a background
  thread — SessionStore/shared prefs (cleared, then the files
  deleted), the Android KeyStore master key (meshchat_master_v1),
  in-memory identity and sender keys, all files under filesDir
  (Tor data, hidden-service keys, torrc), caches, external files
  dirs (app-saved photos), and any databases — then fires an
  ACTION_DELETE uninstall intent for the app's own package and
  finishes the app. HONEST LIMIT: Android requires one tap on
  the system uninstall confirmation and an app cannot silently
  uninstall itself without root — but the data wipe happens
  first and is gone even if the user cancels the uninstall
  dialog. No new permissions (ACTION_DELETE needs none). Works
  the same however the app was installed. The project zip in
  Download is not app data and is left alone.
- Cover traffic (Feature 6): a new PAD verb — dummy frames the
  same padded size as a real short message (PAD<msgId><payload>,
  ~420 chars on the wire, random bytes, so an observer cannot
  tell one from a real message by size or content). Every
  connected client sends one every ~10 s with jitter (8–12 s)
  and the host broadcasts one at the same rate, whether or not
  anyone is talking. Receivers drop PAD silently — never stored,
  replayed, acked or shown. A COVER TRAFFIC section in the
  drawer has a toggle, default ON. Battery impact is small: one
  ~420-byte frame every ~10 s per phone. Old builds ignore PAD
  frames — both parsers now have an explicit default-ignore for
  unknown verbs, so a future verb cannot crash or confuse them
  either.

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
- Public room (2026-12-08): the QR code and paste are GONE. There is one public room ("meshchat") and everyone shares the same onion address — 556wn22zeujq3kg3vq6mo3wevtaug33shewrb22yhl7wcgdlcjvkoiyd.onion — and the same group key, derived on every phone from a fixed build-time passphrase with the legacy group-name salt. Install, pick your number, tap Connect: the first phone to open the room hosts it, the rest join automatically, all phones backup-ready as before. Still AES-GCM encrypted over Tor — that keeps anyone WITHOUT the app from reading traffic. But this is a public room, not a private group: anyone with the built APK can join and read everything, because the key is in the APK by design. The "🚨 Onion leaked" button is gone too: the onion is public by design, there is nothing to leak, and rotating it would need a new app version with new build-time keys. The room keys live ONLY in PublicRoomSecrets.kt (a plain gitignored Kotlin file that ships inside the zip — no Gradle changes needed to build) — never in source anywhere else, never in the GitHub repo. Do NOT upload that file, or a zip containing it, to GitHub. Old QR groups do not carry over — everyone installs this 0.5.3 build fresh; the app abandons any old QR-group session on first launch.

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
