# MeshChat 0.5.3-beta1 — Ghost numbers, one public room, Facebook-style UI

## What's new

### 👻 Ghost numbers — no real names
You're just 2 digits now, like **#73** or **#78**. Every name on screen — chat, posts, comments, live, video, member list, DMs — shows as a number. Old names show as `#??` instead. Pick your number when you join, and no two people online can have the same one: if a number is already live, you'll get "That number is already taken — pick another one".

### 🌐 One public room — no QR, no paste, no group making
There's one shared room now. Install the app, pick your number, tap **Connect** — that's it. The first phone in hosts it, the rest join automatically. No QR codes, no pasting credentials, no making groups.

### 📱 Facebook-style UI — no more drawer
The side drawer is gone. There's a tab bar under the header now:

**💬 Chat | 📋 Posts | 👥 People | 🔴 Live | 🎙️ Voice**

- **People** is the member list — tap a name to DM them.
- **Live** asks if you want to Go Live or Go Live with Video. While you're live it shows ■ End Live.
- **Voice** joins the voice room, and a 🔇 Mute button appears while you're in it.
- Your ghost number is a round button in the header — tap it for the menu page (your number, status, onion, disappearing messages, sound, quiet hours, and the rest of the settings).

The feed got tidied too: post cards have an avatar circle with your 2 digits, a short time label ("now", "2m", "1h"), and Like / Comment counts. There's a **Share** button on posts that copies `#73: <post text>` so you can paste it into chat.

### ❤️ Live video love + comments
Tap the ❤️ on a live video and a heart floats up over it — the title shows the count. There's a comment box under the live video too, showing the last few comments. Both are live-only: they disappear when the video ends.

### ⚡ Faster to connect
The host check used to sit on "Checking if another host is already live…" for up to 30 seconds with no answer. It now gives up much sooner (10 seconds) and the status line shows Tor's bootstrap % while it works, so you can see it's actually doing something. The very first run after an install is still slow — Tor has to download everything fresh that time — but after that it starts in seconds.

### 🔁 Every phone is a backup host
There's no backup checkbox anymore — every phone that joins is automatically backup-ready. If the host dies, the earliest-joined backup takes over in about 60–90 seconds on the same address, so nobody has to re-scan or rejoin.

## Fixes
- The host check no longer looks stuck: it now shows "Tor bootstrap X%" while Tor loads.
- Fixed the identity check that kept reporting "bad public-room identity" even though the keys were good — it was testing Tor's keys against the wrong format.
- Live video camera fix from 0.5.2 is in here too (the "surface was abandoned" bug).

## ⚠️ Everyone needs this build — fresh install
- **Old groups don't carry over.** The QR groups from 0.4.x are gone. Everyone installs 0.5.3 fresh and joins the one public room.
- **Works with 0.4.5–0.5.2.** Still **not** compatible with 0.4.4 or older.
- **This is a public room, not a private group.** Anyone with the app can join and read everything — that's by design, so everyone shares the one room. Don't use it for anything you need to keep private.

## Building from source
The code builds in Android Studio, but it won't compile as-is from this repo: `PublicRoomSecrets.kt` (the room's onion key + passphrase) is not published here, on purpose. Copy `PublicRoomSecrets.kt.example` to `PublicRoomSecrets.kt` and fill in your own Tor identity and passphrase — a build from source gets its own room. The public room's identity lives in the released APK, not in this repo. Never upload a keystore or `release.properties` to GitHub.
