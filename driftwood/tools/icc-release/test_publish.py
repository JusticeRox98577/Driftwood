#!/usr/bin/env python3
"""
Test of publish.sh on this computer: the real script in a copy of its folders, with a made-up Gradle, Android build tools
and update server (127.0.0.1, answers like hardware/src/releases.ts); and of approval.sh, with a made-up gh (needs jq).
Nothing here reaches the real server or GitHub, and the keys are made up.

    python3 test_publish.py            (exit 0 = all passed; publish.sh itself only on Linux or a Mac)
"""
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import threading
import unittest
import zipfile
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import beta_note  # noqa: E402
import highest_build  # noqa: E402

KEY = "k" * 40
CAR = "0123456789abcdef" * 2
DEX = b"dex\n038 made up"
BASH = shutil.which("bash")
CERT = dict(re.findall(r"^(OWNER|PUBLIC)_CERT=(\w+)$", open(os.path.join(HERE, "publish.sh"), encoding="utf-8").read(), re.M))

GRADLEW = r"""#!/usr/bin/env bash
# the made-up Gradle: an "APK" with its versionCode in it, and the note folder's file as Gradle would add it
v=IccPublic; note=; bridge=
for a in "$@"; do case "$a" in :app:assemble*) v="${a#:app:assemble}";; -PdriftwoodBetaNote=*) note="${a#*=}";; -PdriftwoodBridgeAssets=*) bridge="${a#*=}";; esac; done
[ -z "${RELEASE_KEY:-}" ] || { echo "the key reached Gradle"; exit 1; }
[ ! -e "$FAKE/no-bridge" ] || bridge=
[ ! -e "$FAKE/during-build" ] || { cp "$FAKE/during-build" "$FAKE/releases.json"; }
d="app/build/outputs/apk/${v/Icc/icc}"; mkdir -p "$d"
python3 - "$d/app-${v/Icc/icc}.apk" "$(cat "$FAKE/version")" "${BUILD_NUMBER:-$PUBLIC_BUILD_NUMBER}" "$note" "$bridge" <<'P'
import sys, zipfile
out, version, build, note, bridge = sys.argv[1:]
a, b, c = map(int, version.split("."))
with zipfile.ZipFile(out, "w") as z:
    z.writestr("AndroidManifest.xml", f"versionCode='{(a * 10000 + b * 100 + c) * 1000 + int(build)}' versionName='{version}'")
    if note: z.write(note + "/help/beta_note.txt", "assets/help/beta_note.txt")
    if bridge: z.write(bridge + "/bridge/bridge.dex", "assets/bridge/bridge.dex")
P
"""
AAPT2 = r"""#!/usr/bin/env bash
if [ "$2" = xmltree ]; then
  printf '"%s"\n' org.oceanlive.nova.ui.MainActivity 'org.oceanlive.nova.update.Updater$InstallResult' org.oceanlive.nova.NovaService
else echo "package: name='org.oceanlive.nova' $(python3 -c 'import sys,zipfile; print(zipfile.ZipFile(sys.argv[1]).read("AndroidManifest.xml").decode())' "$3")"; fi
"""
ZIPALIGN = '#!/usr/bin/env bash\ncp "$5" "$6"\n'
APKSIGNER = f"""#!/usr/bin/env bash
if [ "$1" = sign ]; then
  cert={CERT["PUBLIC"]}; case "$*" in *androiddebugkey*) cert={CERT["OWNER"]};; esac
  in="${{@: -1}}"; while [ "$1" != --out ]; do shift; done; cp "$in" "$2"; echo "$cert" > "$2.cert"
else echo "Signer #1 certificate SHA-256 digest: $(cat "${{@: -1}}.cert")"; fi
"""


class Server(BaseHTTPRequestHandler):
    """The part of the update server publish.sh uses, on the test's list of releases (kept in a file)."""

    def log_message(self, *a):
        pass

    def answer(self, body, status=200):
        data = body if isinstance(body, bytes) else json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        u, t = urlparse(self.path), self.server.t
        q = {k: v[0] for k, v in parse_qs(u.query).items()}
        if u.path in t.broken:
            return self.answer(b"<html>busy</html>", t.broken[u.path])
        if u.path.startswith("/api/admin/") and self.headers["Authorization"] != f"Bearer {KEY}":
            return self.answer({"error": "Wrong key."}, 401)
        if u.path == "/api/admin/signing" and q["name"] == "bridge.dex":
            return self.answer(t.dex) if t.dex else self.answer({"error": "No such file."}, 404)
        if u.path == "/api/admin/signing":
            return self.answer({"storePassword": "s", "keyAlias": "a", "keyPassword": "p"})
        if u.path == "/api/admin/releases/cars":
            return self.answer({"cars": [{"id": CAR, "name": ""}] if t.cars else []})
        if u.path != "/api/updates":
            return self.answer({"error": "Not found."}, 404)
        if q["target"] == "app-icc":        # the owner's car, with its own count
            return self.answer({"update": {"id": 1, "target": "app-icc", "version": 101041, "label": "2.21.1 (build 41) x"}})
        sees = {"stable"} | ({"beta"} if q.get("channel") == "beta" else set()) | ({"owner"} if t.cars and self.headers["X-Nova-Library"] == CAR else set())
        # an earlier release: (channel, version, label); one that was retired isn't in the list at all
        rows = [r for r in t.releases() if r[0] in sees]
        best = max(rows, key=lambda r: r[1], default=None)
        self.answer({"update": best and {"id": 1, "target": q["target"], "version": best[1], "label": best[2]}})

    def do_POST(self):
        q = {k: v[0] for k, v in parse_qs(urlparse(self.path).query).items()}
        size = self.rfile.read(int(self.headers["Content-Length"]))
        self.server.t.uploads.append(dict(q, apk=size, auth=self.headers["Authorization"]))
        self.answer({"ok": True, "label": q["label"][:40]})


@unittest.skipIf(os.name == "nt" or not BASH, "publish.sh needs a Linux or Mac shell")
class PublishTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir)
        tools = os.path.join(self.dir, "driftwood", "tools", "icc-release")
        shutil.copytree(HERE, tools, ignore=shutil.ignore_patterns("__pycache__"))
        with open(os.path.join(tools, "publish.sh"), encoding="utf-8") as f:      # with the made-up bridge's checksum
            script, n = re.subn(r"(?m)^BRIDGE_SHA256=\w{64}$", "BRIDGE_SHA256=" + hashlib.sha256(DEX).hexdigest(), f.read())
        self.assertEqual(1, n)
        self.write("driftwood/tools/icc-release/publish.sh", script)
        self.dex = DEX
        self.write("driftwood/android/gradlew", GRADLEW)
        for path, text in (("36.0.0/apksigner", APKSIGNER), ("36.0.0/zipalign", ZIPALIGN), ("34.0.0/aapt2", AAPT2)):
            self.write("sdk/build-tools/" + path, text)
        self.uploads, self.broken, self.cars = [], {}, False
        self.version("2.21.1")
        self.out(("stable", 22101097, "2.21.1 (build 97) What cha"))
        self.http = ThreadingHTTPServer(("127.0.0.1", 0), Server)
        self.http.t = self
        threading.Thread(target=self.http.serve_forever, daemon=True).start()
        self.addCleanup(self.http.server_close)
        self.addCleanup(self.http.shutdown)

    def write(self, path, text):
        path = os.path.join(self.dir, path)
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "w", encoding="utf-8", newline="\n") as f:
            f.write(text)
        os.chmod(path, 0o755)

    def version(self, v):
        self.write("version", v)

    def out(self, *releases, file="releases.json"):
        self.write(file, json.dumps(releases))

    def releases(self):
        with open(os.path.join(self.dir, "releases.json"), encoding="utf-8") as f:
            return json.load(f)

    def publish(self, which, label="Music apps in a row", **env):
        e = {k: v for k, v in os.environ.items() if k not in ("ONLY", "BUILD_NUMBER", "PUBLIC_BUILD_NUMBER", "SIGNING_KEY", "GITHUB_ACTIONS")}
        e.update(RELEASE_KEY=KEY, NOVA_API=f"http://127.0.0.1:{self.http.server_port}", ANDROID_HOME=self.dir + "/sdk", FAKE=self.dir)
        e.update(env)
        r = subprocess.run([BASH, self.dir + "/driftwood/tools/icc-release/publish.sh", label, which], env=e, stdin=subprocess.DEVNULL,
                           stdout=subprocess.PIPE, stderr=subprocess.STDOUT, encoding="utf-8", timeout=120)
        self.assertNotIn(KEY, r.stdout)
        return r

    def published(self, which, channel, version, **env):
        r = self.publish(which, **env)
        self.assertEqual(0, r.returncode, r.stdout)
        up = self.uploads.pop()
        self.assertEqual([], self.uploads)
        self.assertEqual(("app-icc-public", channel, str(version)), (up["target"], up["channel"], up["version"]))
        return up

    def refused(self, which, says, **env):
        r = self.publish(which, **env)
        self.assertNotEqual(0, r.returncode, r.stdout)
        self.assertIn(says, r.stdout)
        self.assertEqual([], self.uploads)

    def test_beta_then_public_of_the_same_version(self):
        up = self.published("beta", "beta", 22101098, BETA_TEST="Move an app", ONLY="beta")
        self.assertEqual("2.21.1 (build 98) Music apps in a row", up["label"])
        self.assertEqual(beta_note.note("Music apps in a row", "Move an app"), up["notes"])
        with open(os.path.join(self.dir, "up.apk"), "wb") as f:
            f.write(up["apk"])
        with zipfile.ZipFile(f.name) as z:
            self.assertEqual(up["notes"] + "\n", z.read("assets/help/beta_note.txt").decode())
            self.assertEqual(DEX, z.read("assets/bridge/bridge.dex"))
        self.out(("stable", 22101097, "2.21.1 (build 97) a"), ("beta", 22101098, "2.21.1 (build 98) b"))
        up = self.published("public", "stable", 22101099)
        self.assertNotIn("notes", up)

    def test_the_count_goes_on_over_every_channel_and_version(self):
        self.cars = True
        self.out(("stable", 22101097, "2.21.1 (build 97) a"), ("beta", 22200098, "2.22.0 (build 98) b"), ("owner", 22200099, "2.22.0 (build 99) c"))
        self.version("2.22.0")
        self.published("beta", "beta", 22200100, BETA_TEST="All")
        self.published("public", "stable", 22200100)
        self.published("tester", "owner", 22200100)
        # a lower version with a higher number counts too
        self.out(("stable", 22101101, "2.21.1 (build 101) a"), ("beta", 22200098, "2.22.0 (build 98) b"))
        self.published("public", "stable", 22200102)

    def test_a_public_build_that_beta_cars_would_not_take_is_refused(self):
        self.out(("stable", 22101097, "2.21.1 (build 97) a"), ("beta", 22200098, "2.22.0 (build 98) b"))
        self.refused("public", "isn't above 22200098")

    def test_another_publish_during_the_build(self):
        self.out(("stable", 22101098, "2.21.1 (build 98) other"), file="during-build")
        self.refused("beta", "isn't above 22101098", BETA_TEST="All")
        # started again, it takes the number after that one
        self.published("beta", "beta", 22101099, BETA_TEST="All")

    def test_no_number_is_guessed(self):
        for path, status, says in (("/api/updates", 403, "403"), ("/api/updates", 200, "JSONDecodeError"),
                                   ("/api/admin/releases/cars", 401, "can't tell the testers' builds")):
            self.broken = {path: status}
            self.refused("beta", says, BETA_TEST="All")
        self.broken = {}
        self.out()
        self.refused("public", "set PUBLIC_BUILD_NUMBER")
        self.published("public", "stable", 22101001, PUBLIC_BUILD_NUMBER="1")

    def test_a_number_by_hand(self):
        self.published("beta", "beta", 22101105, BETA_TEST="All", PUBLIC_BUILD_NUMBER="105")
        self.refused("beta", "isn't above", BETA_TEST="All", PUBLIC_BUILD_NUMBER="97")
        self.refused("beta", "is not 1 to 999", BETA_TEST="All", PUBLIC_BUILD_NUMBER="1000")

    def test_never_without_the_car_data_bridge(self):
        for which in ("public", "beta", "tester", "both"):
            self.dex = None
            self.refused(which, "can't be read from the signing store", BETA_TEST="All")
            self.dex = DEX + b"!"
            self.refused(which, "isn't the one publish.sh names", BETA_TEST="All")
        self.dex = DEX
        self.write("no-bridge", "")
        self.refused("public", "isn't in this build")
        self.dex = None         # the owner's build has its own
        r = self.publish("owner")
        self.assertEqual((0, ["app-icc"]), (r.returncode, [u["target"] for u in self.uploads]), r.stdout)

    def test_only_beta(self):
        for which in ("public", "owner", "both", "tester"):
            self.refused(which, "REFUSED: only", ONLY="beta")

    def test_owner_and_both_as_before(self):
        for which, want in (("owner", [("app-icc", "stable", "22101042")]),
                            ("both", [("app-icc", "stable", "22101042"), ("app-icc-public", "stable", "22101098")])):
            r = self.publish(which)
            self.assertEqual(0, r.returncode, r.stdout)
            self.assertEqual(want, [(u["target"], u["channel"], u["version"]) for u in self.uploads])
            self.uploads.clear()

    def test_a_beta_says_what_to_test(self):
        self.refused("beta", "what to test")
        self.refused("beta", "on one line", BETA_TEST="a\nb")

    def test_nothing_in_the_note_is_run(self):
        what = "$(touch x) `id` \"; exit 0; ' & channel=stable #"
        up = self.published("beta", "beta", 22101098, label=what, BETA_TEST=what)
        self.assertIn("• What changed: " + what, up["notes"])


GH = r"""#!/usr/bin/env python3
# the made-up "gh api <path> --jq <filter>": answers from a file; one that is there only once goes after it was read
import json, os, subprocess, sys
f = os.environ["FAKE_GH"]; answers = json.load(open(f)); path = sys.argv[2].split("JusticeRox98577/Driftwood/")[1]
if path not in answers: sys.exit("gh: Not Found (HTTP 404)")
a = answers[path]
if isinstance(a, dict) and "once" in a: answers[path] = a["then"]; a = a["once"]; json.dump(answers, open(f, "w"))
sys.exit(subprocess.run(["jq", "-r", sys.argv[4]], input=json.dumps(a), text=True).returncode)
"""


@unittest.skipIf(os.name == "nt" or not BASH or not shutil.which("jq"), "approval.sh needs a Linux or Mac shell and jq")
class ApprovalTest(unittest.TestCase):
    JUSTICE, RUN = "JusticeRox98577", "50"

    def run_it(self, what, answers, **env):
        with tempfile.TemporaryDirectory() as d:
            with open(d + "/gh", "w") as f:
                f.write(GH)
            os.chmod(d + "/gh", 0o755)
            with open(d + "/answers.json", "w") as f:
                json.dump(answers, f)
            e = dict(os.environ, PATH=d + os.pathsep + os.environ["PATH"], FAKE_GH=d + "/answers.json", APPROVER=self.JUSTICE, PAUSE="0",
                     GITHUB_REPOSITORY="JusticeRox98577/Driftwood", GITHUB_RUN_ID=self.RUN, OUTSIDE="false")
            r = subprocess.run([BASH, HERE + "/approval.sh", what, "driftwood-beta"], env={**e, **env}, stdin=subprocess.DEVNULL,
                               stdout=subprocess.PIPE, stderr=subprocess.STDOUT, encoding="utf-8", timeout=120)
            return r.returncode == 0, r.stdout

    def test_ready(self):
        def env(*reviewers):
            rule = {"type": "required_reviewers", "reviewers": [{"type": t, "reviewer": {"login": n}} for t, n in reviewers]}
            return {"environments/driftwood-beta": {"protection_rules": [{"type": "branch_policy"}] + ([rule] if reviewers else [])}}
        justice = ("User", self.JUSTICE)
        self.assertEqual((True, ""), self.run_it("ready", env(justice)))
        self.assertIn("belong in the environment", self.run_it("ready", env(justice), OUTSIDE="true")[1])
        for answers in ({}, env(), env(("User", "other")), env(justice, ("User", "other")), env(("Team", None))):
            ok, said = self.run_it("ready", answers)
            self.assertFalse(ok, said)
            self.assertIn("must exist with nobody but JusticeRox98577", said)
        both, other = {"APPROVER": self.JUSTICE + " other"}, ("User", "other")
        for answers in (env(justice, other), env(other, justice), env(justice)):
            self.assertEqual((True, ""), self.run_it("ready", answers, **both))
        for answers in ({}, env(), env(justice, ("User", "third")), env(("Team", "other")), env(("User", "othe"))):
            self.assertFalse(self.run_it("ready", answers, **both)[0])

    def github(self, who=JUSTICE, state="approved", environment="driftwood-beta", others=(), mine="2026-01-01T10:00:00Z"):
        jobs = lambda started, status="in_progress": {"jobs": [{"id": 7, "name": "ready", "status": "completed", "started_at": started},
                                                                {"id": 8, "name": "publish", "status": status, "started_at": started}]}
        a = {"actions/runs/50/approvals": [{"state": state, "user": {"login": who}, "environments": [{"name": environment}]}] if who else [],
             "actions/runs/50/jobs": jobs(mine),
             "actions/workflows/driftwood-beta.yml/runs?status=in_progress": {"workflow_runs": [{"id": 50}]},
             "actions/workflows/driftwood-publish.yml/runs?status=in_progress": {"workflow_runs": [{"id": i} for i, _, _ in others]}}
        a.update({f"actions/runs/{i}/jobs": jobs(started, status) for i, started, status in others})
        return a

    def test_approved(self):
        self.assertEqual((True, ""), self.run_it("approved", self.github()))
        for a in (self.github(who=None), self.github(who="other"), self.github(state="rejected"), self.github(environment="driftwood-release")):
            ok, said = self.run_it("approved", a)
            self.assertFalse(ok)
            self.assertIn("hasn't approved", said)
        self.assertFalse(self.run_it("approved", {})[0])
        both = {"APPROVER": self.JUSTICE + " other"}
        for who, ok in ((self.JUSTICE, True), ("other", True), ("third", False), (None, False)):
            self.assertEqual(ok, self.run_it("approved", self.github(who=who), **both)[0])

    def test_turns(self):
        early, late = "2026-01-01T09:00:00Z", "2026-01-01T11:00:00Z"
        self.assertEqual((True, ""), self.run_it("approved", self.github(others=[(40, early, "waiting")])))      # for its own approval
        self.assertEqual((True, ""), self.run_it("approved", self.github(others=[(60, late, "in_progress")])))   # that one waits for this
        busy = self.github(others=[(40, early, "in_progress")])
        ok, said = self.run_it("approved", busy)
        self.assertFalse(ok)
        self.assertIn("Run 40 is still publishing", said)
        runs = "actions/workflows/driftwood-publish.yml/runs?status=in_progress"
        busy[runs] = {"once": busy[runs], "then": {"workflow_runs": []}}
        self.assertEqual((True, "Waiting for run 40, which is publishing.\n"), self.run_it("approved", busy))


class PartsTest(unittest.TestCase):
    def test_highest(self):
        def u(version, label=""):
            return {"update": {"version": version, "label": label}}
        self.assertEqual((98, 22200098), highest_build.highest([u(22101097), u(22200098, "2.22.0 (build 98) x")]))
        self.assertEqual((0, 0), highest_build.highest([{"update": None}]))
        for bad in ({}, [], None, {"error": "x"}, u("22101097"), u(0), u(True)):
            with self.assertRaises((ValueError, KeyError)):
                highest_build.highest([bad])

    def test_note(self):
        self.assertIn("How to go back", beta_note.note("a", "b"))
        # the server keeps 1000 characters
        self.assertLessEqual(len(beta_note.note("a" * 200, "b" * 300)), 1000)
        for what, test in (("", "b"), ("a", " "), ("a" * 201, "b"), ("a", "b" * 301), ("a\nb", "b"), ("a\u202eb", "b"), ("a", "b\u2028c")):
            with self.assertRaises(SystemExit):
                beta_note.note(what, test)


if __name__ == "__main__":
    unittest.main()
