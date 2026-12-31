# Publishing Driftwood

Cars get their builds from hardware.oceanlive.org. `publish.sh` builds, signs, checks and publishes; its first lines say how
to run it by hand. On GitHub there are two buttons:

| Actions | Goes to | Tests | Approval |
|---|---|---|---|
| **Publish Driftwood** | every car (or the owner's) | none: test first | JusticeRox98577, each time |
| **Publish Driftwood beta** | every car with **Beta updates** on | the whole suite, on that commit | JusticeRox98577 or cariacou, each time |

## A beta

1. Actions, **Publish Driftwood beta**, Run workflow, on `main`. Say what changed and what to test, in plain words for
   drivers, and whether it sends new commands to the car. Those need Justice's OK before the beta is started.
2. The tests run. Then the approvers get GitHub's mail; one of them reads the note and the changes on the run's page, and approves
   or rejects it (**Review deployments**).
3. After the approval it takes the next build number, builds and publishes. The run's page shows the number.

Each button runs one at a time: the next run waits until this one is approved, rejected or cancelled. The two buttons don't hold
each other up while they wait for an approval; only while one publishes does the other wait. A beta that waited while a newer
commit was published from GitHub stops: start a new one.

Drivers read the note under **What's new**, and one line on Home says it is there. The update card shows only the start of
"what changed" (the server keeps 40 characters of a label).

**To everybody:** once the beta is good, run **Publish Driftwood** with "public". Public, beta and tester builds share one
count, so that build has a higher number and the beta cars take it too. Its version can't be lower than the beta's: such a
publish is refused.

**Going back:** Android never puts an older build over a newer one. A car whose driver turns off Beta updates keeps the beta
until the next public build. To take a bad beta back from every car, undo the change on `main` and publish again, as a
beta or as a public build: it gets a higher number. "Retire" in /admin only stops more cars from getting it.

**The car data bridge:** its payload (`bridge.dex`) isn't in this repository and must not be. `publish.sh` gets it from the
server's private signing store, after the approval, checks it against `BRIDGE_SHA256` and puts it in every public, beta and
tester build. Without exactly that file it publishes nothing. For a new bridge, put the file in the store
(`PUT /api/admin/signing?name=bridge.dex`) and its SHA-256 in `publish.sh`.

**After retiring the newest build,** give the next one its number by hand (one past the retired one). The server no longer
tells of a retired build, so its number would be used again and the cars that have it would skip the new one.

## Set up once (the repository's owner)

Settings, Environments, New environment, twice: `driftwood-release` (for Publish Driftwood) and `driftwood-beta`. In each:

- **Required reviewers**: JusticeRox98577, for `driftwood-beta` also cariacou, and nobody else. Leave "Prevent self-review"
  off, or nobody can approve what they started themselves.
- **Allow administrators to bypass**: off. A run that was let through that way stops anyway.
- **Deployment branches and tags**: Selected branches and tags, `main`.
- **Environment secrets**: `DRIFTWOOD_PUBLISH_KEY` (the upload key) and `DRIFTWOOD_PUBLISH_API` (the Worker's workers.dev
  address); `DRIFTWOOD_PUBLISH_SIGNING_KEY` as well once the server has `SIGNING_KEY_SHA256`.

These names must not be among the repository's own secrets, which every job can read. Each run stops at its first step while
its environment, the reviewer or the place of the secrets isn't right.

The upload key itself can publish to every channel. What keeps a beta a beta is the workflow and `ONLY=beta` in `publish.sh`.

Test of the script, without the real server or keys: `python3 test_publish.py`.
