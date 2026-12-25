// Tests for what the page builders share (site-layout.mjs), and that check-site notices what it is there for.
// Run: node --test tools/pages.test.mjs
import { test } from "node:test";
import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { cpSync, mkdtempSync, mkdirSync, readFileSync, readdirSync, rmSync, symlinkSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { BUILD_TOOLS, CODE_MODULES, firstWords, inShopList, scannedModules } from "./site-layout.mjs";

const SITE = fileURLToPath(new URL("..", import.meta.url));
const read = (f) => readFileSync(join(SITE, "public", f), "utf8");

test("each confirmed code points at the module it is about, and the module back at the code", () => {
  assert.deepEqual(CODE_MODULES.U199701, ["WTC"]);
  assert.deepEqual(CODE_MODULES.U199702, ["BTC"]);
  assert.deepEqual(CODE_MODULES.U114581, ["ICC"]);
  assert.deepEqual(CODE_MODULES.U1145F1, ["ICC"]);
  assert.deepEqual(CODE_MODULES.U15AD87, ["EPS"]);
  const codes = JSON.parse(read("data/ocean-codes.json")).codes.flatMap((e) => e.codes);
  assert.deepEqual(Object.keys(CODE_MODULES).sort(), [...codes].sort());
  const ids = scannedModules().map((m) => m.id);
  for (const id of Object.values(CODE_MODULES).flat()) assert.ok(ids.includes(id), id);
  assert.match(read("codes/u199702.html"), /href="\/modules\/btc"/);
  assert.doesNotMatch(read("codes/u199702.html"), /href="\/modules\/bms"/);
  assert.match(read("modules/btc.html"), /href="\/codes\/u199702"/);
  assert.doesNotMatch(read("modules/bms.html"), /href="\/codes\/u199702"/);
  assert.match(read("modules/icc.html"), /href="\/codes\/u1145f1"/);
});

test("the qualified-shop note covers every variant of a module it names", () => {
  const s = "Airbag (ACU), brake (ESP, IBOOSTER), steering (EPS) and high-voltage (BMS, PDU, PIU, MCU) faults";
  for (const id of ["ACU", "ESP", "IBOOSTER", "EPS", "EPS2", "BMS", "PDU", "PIU", "MCU_F", "MCU_R"]) assert.equal(inShopList(id, s), true, id);
  for (const id of ["BCM", "WTC", "PWC_L", "TBOX_EU", "GW"]) assert.equal(inShopList(id, s), false, id);
  assert.match(read("modules/eps2.html"), /should go to a qualified shop/);
});

test("PRIVACY.md and the privacy page name the same companies for Driftwood, and PRIVACY.md has no line twice", () => {
  const md = readFileSync(join(SITE, "..", "PRIVACY.md"), "utf8");
  const plain = (s) => s.replace(/<[^>]+>|\*\*/g, "").replace(/\s+/g, " ").trim();
  const who = (s) => plain(/Who processes it: (?:<strong>|\*\*)Cloudflare(?:<\/strong>|\*\*) runs Ocean Live's servers[\s\S]*?(?=<\/p>|\n\n)/.exec(s)[0]);
  assert.equal(who(md), who(read("privacy.html")));
  const long = md.split("\n").filter((l) => /^\* .{50}/.test(l)); // the first line of each longer point
  assert.deepEqual(long.filter((l, i) => long.indexOf(l) !== i), []);
});

test("PRIVACY.md and the privacy page say the same about CoastPlay: off by default, what is shared, how to stop and delete", () => {
  const plain = (s) => s.replace(/<[^>]+>|\*\*/g, "").replace(/&quot;/g, '"').replace(/\s+/g, " ").trim();
  const md = plain(readFileSync(join(SITE, "..", "PRIVACY.md"), "utf8"));
  const page = plain(read("privacy.html"));
  // from one bold title to the next one's
  const between = (s, from, to) => { const i = s.indexOf(from); assert.ok(i > 0, from); return s.slice(i, s.indexOf(to, i)); };
  const sharing = between(md, "Sharing your trips with CoastPlay and CoastPilot (only if you turn it on).", "Notifications. If you give");
  assert.equal(sharing, between(page, "Sharing your trips with CoastPlay and CoastPilot (only if you turn it on).", "Notifications. If you give"));
  // the switch by the name it has in the car (ui/TripsScreen.kt)
  const name = "Share trips, routes, charges and 12V history with CoastPlay/CoastPilot";
  assert.ok(readFileSync(join(SITE, "../driftwood/android/app/src/main/java/org/oceanlive/nova/ui/TripsScreen.kt"), "utf8").includes(`SettingSwitch("${name}"`));
  for (const s of [`"${name}"`, "off by default", "also from before you turned it on", "sends nothing to Ocean Live", "To stop, turn the switch off", "deletes the saved routes",
    "Clear history", "delete them there"]) assert.ok(sharing.includes(s), s);
  const coast = between(md, 'CoastPlay. Unless you turn off "Install CoastPlay" in Settings', "Maps, chargers and weather.");
  assert.equal(coast, between(page, 'CoastPlay. Unless you turn off "Install CoastPlay" in Settings', "Maps, chargers and weather."));
  assert.equal(/Last updated: ([^(]*)/.exec(md)[1], /Last updated: ([^(]*)/.exec(page)[1]);
});

test("the launcher demo shows the Driftwood version the report form calls the newest", () => {
  const newest = /<option value="([\d.]+)">\1 \(the newest\)/.exec(read("driftwood/report.html"))[1];
  const demo = read("launcher.html");
  assert.deepEqual([/<b>([\d.]+) · up to date<\/b>/, /data-toast="About Driftwood ([\d.]+)"/, /<b>About Driftwood<\/b><span>([\d.]+)<\/span>/]
    .map((r) => r.exec(demo)[1]), [newest, newest, newest]);
});

test("a form whose button waits for its script asks for that script by a versioned address", () => {
  // Under its bare name a browser can still have the script from before, which never switches the button on.
  const html = readdirSync(join(SITE, "public"), { recursive: true }).filter((f) => f.endsWith(".html"));
  const forms = html.filter((f) => /\sis-loading"|<button[^>]*\sdisabled/.test(read(f)) && /src="\/js\/(list|nova-report)\.js/.test(read(f)));
  assert.deepEqual(forms.sort(), ["driftwood/report.html", "index.html", "list/confirm.html", "list/unsubscribe.html", "news.html"]);
  for (const f of forms) assert.match(read(f), /src="\/js\/(list|nova-report)\.js\?v=\d+"/, f);
  // The boards on /inside are packed in a way the script from before can't read.
  assert.match(read("inside.html"), /src="\/js\/inside\.js\?v=\d+"/);
  assert.equal([...read("js/inside.js").matchAll(/loadBoard\('\/models\/[\w-]+\.glb\?v=\d+'/g)].length, 2);
});

test("a release's summary ends at a sentence or a word", () => {
  assert.equal(firstWords("Landscape and split-screen layout, like 1.9. More."), "Landscape and split-screen layout, like 1.9");
  assert.equal(firstWords("**Faults:** tap one to open it. More."), "Faults: tap one to open it");
  assert.equal(firstWords("A much longer label than that: and the rest"), "A much longer label than that");
  assert.equal(firstWords("no end"), "no end");
  assert.equal(firstWords("a \"b\" & c", 5), "a &quot;b&quot;…", "never half an entity");
  assert.equal(firstWords("one two three", 8), "one two…");
  assert.equal(firstWords("one two three", 7), "one two…");
  assert.equal(firstWords("one two three", 13), "one two three");
});

test("check-site finds a stale page, a stale data file, joined Cache-Control and a wrong checksum", () => {
  const dir = mkdtempSync(join(tmpdir(), "ol-site-"));
  try {
    // site/public and site/tools copied, everything else the tools read linked. (The big models are linked too.)
    const site = join(dir, "site"), repo = join(SITE, "..");
    const big = (p) => /\/(tools\/\.cache|node_modules)$|\/(nova-core|video-card)\.glb$/.test(p);
    mkdirSync(site);
    for (const f of readdirSync(SITE)) {
      if (f === "public" || f === "tools") cpSync(join(SITE, f), join(site, f), { recursive: true, filter: (p) => !big(p) });
      else symlinkSync(join(SITE, f), join(site, f));
    }
    for (const f of ["nova-core.glb", "video-card.glb"]) symlinkSync(join(SITE, "public/models", f), join(site, "public/models", f));
    for (const f of readdirSync(repo)) if (f !== "site") symlinkSync(join(repo, f), join(dir, f));
    const check = (env = {}) => {
      const r = spawnSync(process.execPath, ["tools/check-site.mjs"], { cwd: site, encoding: "utf8", env: { ...process.env, WORKERS_CI: "", ...env } });
      return { ok: r.status === 0, out: r.stdout + r.stderr };
    };
    const clean = check();
    assert.ok(clean.ok, clean.out.slice(-1500));
    const change = (f, a, b) => {
      const p = join(site, "public", f);
      const s = readFileSync(p, "utf8");
      assert.ok(s.includes(a), `${f}: ${a}`);
      writeFileSync(p, s.replace(a, b));
    };
    // An app release whose changelog is ahead of the site: an error here, a warning in Cloudflare's live deploy.
    const log = join(dir, "CHANGELOG.md");
    const text = readFileSync(log, "utf8");
    rmSync(log); // the link
    writeFileSync(log, text.replace(/^(\* |- )/m, "$1One more thing. "));
    const behind = check();
    assert.equal(behind.ok, false);
    assert.match(behind.out, /FAIL build-releases: releases/);
    const deploy = check({ WORKERS_CI: "1" });
    assert.ok(deploy.ok, deploy.out.slice(-1500));
    assert.match(deploy.out, /WARN build-releases: releases/);
    writeFileSync(log, text);
    // The privacy policy edited by hand stops the live deploy too.
    change("privacy.html", "</h1>", " </h1>");
    assert.equal(check({ WORKERS_CI: "1" }).ok, false);
    change("modules/btc.html", "HV coolant heater", "HV coolant heeter");
    change("releases.html", "GitHub</a>", "Github</a>");
    change("data/ocean-codes.json", "power steering", "power steerng");
    change("sitemap.xml", "https://oceanlive.org/about", "https://oceanlive.org/abuot");
    change("_headers", "! Cache-Control", "# Cache-Control");
    change("driftwood-shell.html", "6671331be530b548", "0671331be530b548");
    const bad = check();
    assert.equal(bad.ok, false);
    for (const re of [/build-reference: modules\/btc\.html/, /build-releases: releases\.html/, /build-codes: data\/ocean-codes\.json/, /build-index: sitemap\.xml/,
      /_headers.*sets Cache-Control without/, /SHA-256 it prints is not that of/]) assert.match(bad.out, re);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test("build-all runs the tools check-site checks", () => {
  assert.match(readFileSync(join(SITE, "tools/build-all.mjs"), "utf8"), /of BUILD_TOOLS\)/);
  assert.match(readFileSync(join(SITE, "tools/check-site.mjs"), "utf8"), /of BUILD_TOOLS\)/);
  assert.equal(new Set(BUILD_TOOLS).size, 7);
});
