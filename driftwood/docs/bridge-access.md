# Bridge access for developer builds

Draft for review by JusticeRox98577 and cariacou. Nothing is built yet.

## Goal

An approved developer can run their own build on their own car, next to public Driftwood, using the official bridge. Justice approves a developer's key once per car. After that, the developer signs and hosts their own builds.

The bridge decides who may send a command and whether it is safe right now. It no longer relies on the app for either.

## How it works today

From main at 6d97c3f. The bridge's own source isn't in the repo, so its side needs your confirmation.

- The bridge listens on `127.0.0.1:8899`. Any app on the car with network access can connect.
- Driftwood signs in with a key it makes for itself on first start. If the sign-in isn't approved, it still sends the command (`VhalBridge.auth`). According to the commit that added this (4a4ddae8), a key that isn't approved can still read and set car properties. Only `SH`, `ALLOW` and `CAM` need an approved one.
- The safety rules are in the app (`VhalBridge.WriteRules`, `GatedWrites`, `ClimateControl`): which properties, which values, Park, speed, and the car software update flag. They depend on the command and the value, not just the property: switching ambient lights off needs Park, for example. A different app could skip them all.
- Official Driftwood downloads the bridge and checks only its size before injecting it (`BridgeSetup.downloadDex`).

## Design

### 1. The bridge checks which app is calling

For each connection, the bridge finds the calling app's Android user ID, then checks its package name and signing certificate. A TCP connection doesn't carry the caller's ID the way a Binder call does (`CarDataProvider` gets it from Binder). Android's API for it arrived in Android 10, so on 8.1 the bridge would look up the connection in `/proc/net/tcp`. This is the part the whole design rests on, so it is the first thing to test on the car. If the caller can't be identified for certain, the bridge refuses.

Each entry pins an exact package and certificate pair. The certificate alone isn't enough: Nova Switch is signed with Driftwood's release key, and CoastPlay has a test package (`com.coastplay.hudtest`).

| Caller | Access |
|---|---|
| Official Driftwood, by its release certificate (and Justice's own test certificate) | Full, within the safety rules |
| CoastPlay (`com.coastplay`), by its release certificate | Its own list of properties and values, within the safety rules. Versions already in cars can't sign in, so the certificate check is enough |
| Developer build with a valid approval for this car | What the approval allows, within the safety rules |
| The car's ADB shell | Version and status only. Official Driftwood's start-up check (`LIST V`) moves to `VER` |
| Anything else | Refused |

Official Driftwood and CoastPlay versions already in cars must keep working. They are recognized by certificate and don't need a new sign-in, and the log-only step checks this before anything is refused.

### 2. An approval is a small signed file

Justice signs it with a key used only for this. The bridge has the matching public key built in. It contains:

- the developer's signing certificate and package name
- the car's ID
- the access level
- a serial number, issue date and expiry date

Every build signed with that certificate works on that car, so new builds need no new approval. A copied approval is no use to another app or in another car.

The bridge works out the car ID itself, without the VIN. It can't come from the app, because Android gives apps with different signing keys different device IDs. The developer reads it in Settings and sends it to Justice.

To withdraw an approval, Justice signs a numbered list of cancelled serial numbers. Official Driftwood delivers it to the bridge with updates and when it checks for them. The bridge keeps the newest list and refuses an older one. It checks the approval on every command, not just when an app connects, because connections stay open. A car that stays offline keeps its approval until the expiry date, so approvals should be short.

### 3. The bridge enforces the safety rules

These apply to every caller, including official Driftwood:

- Only listed properties and listed values. Everything else is refused.
- Each property is marked "any gear" (climate, volume, lights), "low speed" (camera views) or "Park only". The bridge reads gear and speed itself. If a reading it needs is missing or invalid, it refuses.
- No writes while the car installs a software update.
- Rate limits per property.
- Commands that stop or release something always go through, for any caller in the table, even during an update.
- A movement, such as the steering column, has one owner and a time limit. The bridge sends the stop if the owner goes silent, leaves Park, loses its approval or loses control.
- A command that takes two steps, such as a climate marker followed by the control, is applied as one, so another app's command can't land between them.
- Rate limits count every caller together.
- `SH` accepts only a fixed list. A developer build can only grant permissions to itself.

The rules come from one file that generates both the app's and the bridge's copy, so they can't drift apart. The app keeps its own checks too, because only the app knows about taps, confirmations and Demo.

### 4. One Driftwood build controls the car at a time

Both Driftwood builds have background features that write by themselves, such as car buttons, brightness and seat heat. Without this rule they would work against each other.

This applies only between Driftwood builds. CoastPlay runs next to Driftwood and keeps sending its climate and car controls whichever Driftwood build is in control. CoastPlay and Driftwood can still send conflicting commands, as they can today, but the two-step commands, movements and rate limits in section 3 keep them from interfering mid-command.

- The bridge gives control to one Driftwood build. The other can still read.
- The driver switches in Settings, in Park.
- Control goes back to official Driftwood if the developer build is removed, loses its approval or keeps crashing.

Switching back to public needs no uninstall. Each app keeps its own data, so public Driftwood's settings stay as they were.

### 5. Only official Driftwood starts or updates the bridge

Two bridges stop each other, as already seen with Pulse Companion. Developer builds don't include the bridge or the code that starts it. If it isn't running, they ask official Driftwood to start it. Without official Driftwood installed, a developer build can't reach the car.

The bridge file is signed with a key used only for this, and official Driftwood checks the signature and version before injecting it. It never goes back to an older bridge.

## Access levels

| Level | Allows |
|---|---|
| Read | Car data only |
| Standard | Read, plus an explicit list of properties, values and conditions taken from public Driftwood's rules. Not `SH`, `ALLOW` or camera commands |
| Test | Standard, plus named properties and values that Justice adds, in Park only, for a limited time |

New commands to the car still need Justice's OK. They need either a Test approval or a PR that changes the rules file.

## What this doesn't protect against

The car's own ADB on `127.0.0.1:9250` accepts connections without a key, and it is how the bridge gets started. A hostile app on the car could use it to start a bridge of its own. Driftwood can also open ADB to the car's Wi-Fi for 30 minutes (`LocalAdb.startBridge`), and anyone on that network can use it then. Approvals protect the official bridge only. This design stops unapproved builds, ordinary apps and mistakes. It doesn't stop someone who sets out to bypass it, so approvals should still go only to people you trust.

## Rollout

1. **Test on one car:** can the bridge reliably identify the caller, including when several apps connect at once, and read gear and speed itself?
2. **Safety rules in the bridge, log only:** for Driftwood and CoastPlay, it records every command type and property it sees (not the values), and what it would have refused. We fix the gaps. cariacou will send the list of properties CoastPlay reads and writes, and test on their car.
3. **Turn on the rules and caller check** for everyone, as a beta first.
4. **Approvals, control switching and the first developer build.** I can be the first tester.

Before step 3, tests run every allowed and refused command against both copies of the rules. On the car we check an unknown app, CoastPlay and Driftwood writing at the same time, a missing gear signal, and an app killed during a steering adjustment.

Before step 4, we check a copied approval, an approval for another car, a cancelled one, and an older cancellation list.

## Decisions for you

1. Can cariacou and I see the bridge source, or will you build the bridge side? (cariacou doesn't have it either.)
2. What does the bridge do today with an unapproved key, and what does `ALLOW` do?
3. Who holds the approval key, and is there a backup? I suggest Justice alone, with a second public key built in as a spare.
4. How long should an approval last? I suggest 6 months, because a car that stays offline can't get a cancellation.
5. Should developers start at Standard or Read? I suggest Read until the Standard list is written out and checked.
6. Does any app besides Driftwood and CoastPlay talk to the bridge directly? It would need an entry in the caller table.

## Not covered here

The developer build itself needs its own design: a separate package name, its own update feed and a home screen choice. One known blocker is that Driftwood's content providers have fixed names (`org.oceanlive.nova.*`), and Android won't install two apps that use the same ones.
