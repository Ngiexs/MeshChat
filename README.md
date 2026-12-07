


> stay anonymous_
MESHCHAT
🎭 No name. No number. No trace.
An encrypted group and private chat app for Android that runs entirely over Tor. No accounts, no central server — one phone in the group hosts, the others connect to its hidden service, and a backup takes over if the host goes down.
NO ACCOUNTSNO SERVERSTOR ONLY
Hidden service
AES-GCM · PBKDF2 200k
Crypto
> How it works
1
Pick a group name and a secret passphrase. The group key is derived from the passphrase (PBKDF2, 200k rounds) and every message is AES-GCM encrypted with it.
2
One phone hosts: it starts Tor, publishes a hidden service, and holds the group's history. Join by scanning its QR code or pasting its credential string — that string is a secret, treat it like one.
3
A backup phone keeps a replica and watches the host's heartbeat. If the host dies, the backup promotes itself and everyone reconnects to it.
🔒 End-to-end encrypted. Messages never leave Tor, and the passphrase is never sent anywhere — it's only used on your phone to derive the key.
> What's in the app
Encrypted group chat & DMs
Built
Group and private messages over a Tor hidden service. No accounts, no servers, no phone numbers — a group name and a secret passphrase are the whole identity.Host election & backup takeover
Built · untested
One phone hosts; a backup watches the heartbeat. If the host dies, the backup wins the election and promotes itself — “You are now the host”. The two-phone test is still to run (see checklist).Photos, reactions, replies & disappearing messages
Built
Photos downscaled to 1024px / ≤400KB and sent encrypted like messages, plus reactions, replies and TTL messages that vanish on schedule.Twitch-style live room
Built
Anyone can Go Live with a title. A red 🔴 announcement posts to chat, the header shows ● LIVE and a 👁 viewer count, and every sender's name gets its own colour. No video — Tor can't carry it — so live is a live room plus live chat.Posts feed
Built
Chat | Posts tabs. Post from the “Post something to the group…” composer; posts are encrypted, stored and replayed so late joiners see them, with ❤️ likes (tap again to unlike) and 💬 comments. A 🔴 LIVE NOW card tops the feed while someone is live. Text only for now.Live voice room
Built · untested
🎙️ Join Voice Room in the drawer, with mute. IMA-ADPCM in pure Kotlin: 16 kHz mono at ~8 KB/s, 100 ms frames, ~300 ms jitter buffer. Voice is live-only — never stored, acked or replayed. Expect a few hundred ms of delay; that's Tor, not a bug.Stays alive when swiped away
Built
Three layers: a 1-second alarm restart after a swipe, a watchdog requested every 10 s (Android throttles it to ~1 min awake, ~15 min in deep Doze), and an in-service Tor watch that reconnects if Tor dies underneath. Sessions restore by themselves; leaving a group turns auto-connect off.Instant, replyable notifications
Built
The service owns the listeners, so messages notify even with the app closed — on a high-importance channel, with an inline Reply action. A reply sent mid-restart is queued and sent once connected.
> Still to test
1/5 done
Two-phone failover testPhone A hosts, phone B joins as backup with the full QR/paste credentials (including the secret key). Force-stop A or put it in airplane mode — B should show “You are now the host” within about 60–90 seconds, then A rejoins as a client to B. Agreed to run on 29 Nov; not run yet.×
Voice room test on two phonesBoth phones join the voice room and talk. Expect a few hundred ms of delay over Tor; report how choppy it is so the ~300 ms jitter buffer can be tuned.×
Full build in Android StudioNo Android SDK on the build machine, so the Kotlin fixes were never compile-verified here. Open meshchat/ in Android Studio, sync Gradle, and build before trusting it on a phone.×
Decide: photo postsPosts are text-only for now (photos still work in chat). Open question from the Posts build: add a 📷 button to the Posts composer so photos appear in the feed card, reusing the chat photo pipeline.×
Stuck “Connecting…” status fixConfirmed working by Dylon on 29 Nov — the chat now asks the service for its real state on opening instead of waiting for a status event it already missed.×
Add a test
Add test
> Security & fixes
FIXED — 29 NOV 2026
Hardcoded test passphrase removed — no shared fallback key; the app refuses to connect or send without a real passphrase.
Cleartext traffic switched off in the manifest.
Passphrase and group key encrypted at rest with AndroidKeyStore.
Group key no longer handed to anyone who says HELLO — clients must prove they hold the key (HELLO-PROOF) before key, roster or history is sent.
Messages sent before authentication are dropped server-side; the unauthenticated CLAIM kill-switch is ignored.
Backup takeover actually fires: the election winner promotes itself to host.
Lost-message bugs fixed: single reader per connection, messages only marked seen after successful decrypt, un-ACKed messages expire instead of re-sending forever.
Photo cache's 8 MB limit made real (it was counting entries, not bytes); oversized payloads rejected.
Stuck “Connecting…” status fixed — confirmed working.
STILL OPEN — KNOW THE LIMITS
The group key is shared by the whole group, by design — and the QR / clipboard credential string contains the passphrase and onion identity in Base64. Treat it like a secret.
If AndroidKeyStore is unavailable, the KeyStore helper falls back to storing secrets in plaintext. That fallback is unchanged.
No full Android build has been run — there's no Android SDK on the build machine, so the Kotlin is verified by audit, not by compiling.
arm64-v8a only: the bundled libtor.so won't run on 32-bit or x86 phones.
Samsung's battery optimiser can still kill even a foreground service. Battery → Unrestricted is the manual fix; no code can override it.
A live session doesn't survive a host takeover — the new host has to go live again.
> Under the hood
Screens
LaunchActivity · MainActivity · ChatActivity (3,066 lines)
Mesh
MeshService · MeshServer · MeshNode · Replica · OutboundQueue · ElectionCoordinator · Heartbeat · Protocol
Crypto & storage
CryptoUtils (AES-GCM, PBKDF2 200k) · GroupKeyHolder · KeyStoreHelper · SessionStore · GroupRegistry · AppConfig
Tor
TorManager — runs libtor.so, SOCKS 9050, hidden service on 8888, per-group identity in tor_hs/<group>
Voice
VoiceEngine — IMA-ADPCM codec, capture, jitter buffer
System
BootReceiver · ReplyReceiver · ServiceRestartReceiver
Wire protocol, in brief: HELLO-PROOF authenticates a joiner before anything is shared; MSG / DM carry the encrypted traffic; POST / COMMENT / REACT / UNREACT ride inside the MSG envelope for the feed; LIVE_START / LIVE_END / LIVE_JOIN / LIVE_VIEWERS run the live room; VOICE frames are passed through live and never stored.




Source: ~/workspace/meshchat · Android Studio project, arm64 only · Not yet compile-verified — see “Still to test”.
See [CHANGELOG.md](CHANGELOG.md) for a detailed history of changes.
