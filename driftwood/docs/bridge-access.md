# Bridge access for developer builds

Draft for review by JusticeRox98577 and cariacou. Nothing is built yet.

## Goal

An approved developer can run their own build on their own car, next to public Driftwood, using the official bridge. Justice approves a developer's key once per car. After that, the developer signs and hosts their own builds.

The bridge decides who may send a command and whether it is safe right now. It no longer relies on the app for either.

## How it works today

From main at 6d97c3f. The bridge's own source isn't in the repo, so its side needs your confirmation.

- The bridge listens on `127.0.0.1:8899`. Any app on the screen can connect.
- Driftwood signs in with a key it makes for itself at install. According to the commit that added this (4a4ddae8), a key that isn't approved can still read and set car properties. Only `SH`, `ALLOW` and `CAM` need an approved one.
- The safety rules are in the app (`VhalBridge.WriteRules`, `GatedWrites`, `ClimateControl`): which properties, which values, Park, speed, and no writes during a car software update. A different app could skip them all.

## Design

### 1. The bridge checks which app is calling

For each connection, the bridge looks up the calling app's Android user ID, then its package name and signing certificate. Driftwood already checks CoastPlay by certificate this way in `CarDataProvider`.

| Caller | Access |
|---|---|
| Official Driftwood, by its release certificate (and Justice's own test certificate) | Full, within the safety rules |
| Developer build with a valid approval for this car | What the approval allows, within the safety rules |
| The car's ADB shell | Version and status only |
| Anything else | Refused |

Official versions already in cars keep working, because they are recognized by certificate and don't need a new sign-in.

### 2. An approval is a small signed file

Justice signs it with a key used only for this. The bridge has the matching public key built in. It contains:

- the developer's signing certificate and package name
- the car's ID
- the access level
- a serial number, issue date and expiry date

Every build signed with that certificate works on that car, so new builds need no new approval. A copied approval is no use to another app or in another car.

The bridge works out the car ID itself, without the VIN. It can't come from the app, because Android gives apps with different signing keys different device IDs. The developer reads it in Settings and sends it to Justice.

To withdraw an approval, Justice signs a list of cancelled serial numbers. Official Driftwood delivers it to the bridge with updates and when it checks for them. A car that stays offline keeps its approval until the expiry date.

### 3. The bridge enforces the safety rules

These apply to every caller, including official Driftwood:

- Only listed properties and listed values. Everything else is refused.
- Each property is marked "any gear" (climate, volume, lights), "low speed" (camera views) or "Park only". The bridge reads gear and speed itself. If a reading it needs is missing or invalid, it refuses.
- No writes while the car installs a software update.
- Rate limits per property.
- Commands that stop or release something always go through.
- If an app starts a movement, such as the steering column, and then goes silent, the bridge sends the stop.
- `SH` accepts only a fixed list. A developer build can only grant permissions to itself.

The rules come from one file that generates both the app's and the bridge's copy, so they can't drift apart. The app keeps its own checks too, because only the app knows about taps, confirmations and Demo.

### 4. One app controls the car at a time

Both apps have background features that write by themselves, such as car buttons, brightness and seat heat. Without this rule they would work against each other.

- The bridge gives control to one app. The other can still read.
- The driver switches in Settings, in Park.
- Control goes back to official Driftwood if the developer build is removed, loses its approval or keeps crashing.

Switching back to public needs no uninstall. Each app keeps its own data, so public Driftwood's settings stay as they were.

### 5. Only official Driftwood starts or updates the bridge

Two bridges stop each other, as already seen with Pulse Companion. Developer builds don't include the bridge or the code that starts it. If it isn't running, they ask official Driftwood to start it.

## Access levels

| Level | Allows |
|---|---|
| Read | Car data only |
| Standard | Read, plus everything public Driftwood may write |
| Test | Standard, plus named properties and values that Justice adds, in Park only, for a limited time |

New commands to the car still need Justice's OK. They need either a Test approval or a PR that changes the rules file.

## What this doesn't protect against

The car's own ADB on `127.0.0.1:9250` accepts connections without a key, and it is how the bridge gets started. A hostile app on the screen could use it to start a bridge of its own. This design stops unapproved builds, ordinary apps and mistakes. It doesn't stop someone who sets out to bypass it, so approvals should still go only to people you trust.

## Rollout

1. **Test on one car:** can the bridge reliably identify the caller, and read gear and speed itself?
2. **Safety rules in the bridge, log only:** it records what it would have refused, and we fix the gaps.
3. **Turn on the rules and caller check** for everyone, as a beta first.
4. **Approvals, control switching and the first developer build.** I can be the first tester.

Before step 3, tests run every allowed and refused command against both copies of the rules. On the car we check an unapproved app, a copied approval, an approval for another car, a cancelled one, a missing gear signal, and an app killed during a steering adjustment.

## Decisions for you

1. Can cariacou and I see the bridge source, or will one of you build the bridge side?
2. What does the bridge do today with an unapproved key, and what does `ALLOW` do?
3. Who holds the approval key, and is there a backup? I suggest Justice alone, with a second public key built in as a spare.
4. How long should an approval last? I suggest 12 months.
5. Should developers start at Standard or Read? I suggest Standard, because it allows nothing public Driftwood can't already do.
6. Do CoastPlay or any other apps talk to the bridge directly? They would need an entry in the caller table.

## Not covered here

The developer build itself needs its own design: a separate package name, its own update feed and a home screen choice. One known blocker is that Driftwood's content providers have fixed names (`org.oceanlive.nova.*`), and Android won't install two apps that use the same ones.
