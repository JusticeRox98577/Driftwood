// Ocean Live Status: reads /api/status (same origin) and draws it. Updates every minute while the tab is open.

const REFRESH_MS = 60_000;
/** A try that takes longer counts as failed. */
const TIMEOUT_MS = 15_000;
/** Results older than this say nothing about now (the checks run every 5 minutes). */
const OLD_MS = 15 * 60_000;
const overall = document.getElementById("overall");
const title = document.getElementById("overall-title");
const checked = document.getElementById("checked");
const notice = document.getElementById("notice");
const list = document.getElementById("services");
const tpl = document.getElementById("service-tpl");

const OVERALL_TEXT = {
  up: "Everything is working",
  partial: "Some services have a problem",
  down: "Ocean Live is down",
  unknown: "Status unknown",
};

const timeFmt = new Intl.DateTimeFormat(undefined, { hour: "2-digit", minute: "2-digit" });
const dateTimeFmt = new Intl.DateTimeFormat(undefined, { day: "numeric", month: "short", hour: "2-digit", minute: "2-digit" });
const dayFmt = new Intl.DateTimeFormat(undefined, { day: "numeric", month: "short", timeZone: "UTC" });

function pct(share) {
  if (share === null) return "No data";
  const p = share * 100;
  return `${p === 100 ? "100" : p.toFixed(p >= 99 ? 2 : 1)}% up`;
}

function minutesAgo(ms) {
  const m = Math.round((Date.now() - ms) / 60_000);
  if (m < 1) return "just now";
  if (m === 1) return "1 minute ago";
  if (m < 120) return `${m} minutes ago`;
  // The time alone only says enough for today.
  const today = new Date(ms).toDateString() === new Date().toDateString();
  return today ? `at ${timeFmt.format(ms)}` : `on ${dateTimeFmt.format(ms)}`;
}

function bars(el, buckets, label) {
  el.replaceChildren(
    ...buckets.map((b) => {
      const s = document.createElement("span");
      s.className = b.total === 0 ? "" : b.up === b.total ? "up" : b.up === 0 ? "down" : "some";
      s.title = `${label(b.start)}: ${b.total ? `${b.up} of ${b.total} checks worked` : "no checks"}`;
      return s;
    }),
  );
}

function drawService(s) {
  const node = tpl.content.firstElementChild.cloneNode(true);
  node.dataset.state = s.state;
  node.querySelector("h3").textContent = s.name;
  node.querySelector(".about-line").textContent = s.about;
  const state = node.querySelector(".service-state");
  state.textContent = s.state === "up" ? "Working" : s.state === "down" ? "Not working" : "Unknown";
  const detail = document.createElement("small");
  if (s.state === "up" && s.latencyMs !== null) detail.textContent = `Answered in ${s.latencyMs} ms`;
  else if (s.state === "down" && s.error) detail.textContent = s.error;
  if (detail.textContent) state.append(detail);

  node.querySelector(".pct-24").textContent = pct(s.uptime24h);
  node.querySelector(".pct-90").textContent = pct(s.uptime90d);
  const b24 = node.querySelector(".bars-24");
  const b90 = node.querySelector(".bars-90");
  bars(b24, s.last24h, (start) => `${timeFmt.format(start)}`);
  bars(b90, s.last90d, (start) => dayFmt.format(new Date(`${start}T00:00:00Z`)));
  b24.setAttribute("aria-label", `${s.name}, last 24 hours: ${pct(s.uptime24h)}`);
  b90.setAttribute("aria-label", `${s.name}, last 90 days: ${pct(s.uptime90d)}`);
  return node;
}

function draw(data) {
  overall.dataset.state = data.overall;
  title.textContent = data.stale && data.checkedAt !== null ? "Checks are running late" : OVERALL_TEXT[data.overall];
  checked.textContent =
    data.checkedAt === null ? "No checks yet. The first one runs within 5 minutes." : `Last checked ${minutesAgo(data.checkedAt)}.`;
  notice.textContent = data.notice;
  notice.hidden = !data.notice;
  list.replaceChildren(...data.services.map(drawService));
}

/** The last answer and when it came, for when a later one doesn't. */
let last = null;
let lastAt = 0;

/** No new results: the ones on the page stay, but once they are old they no longer say that everything works. */
function drawFailure() {
  const old = !last || Date.now() - lastAt > OLD_MS;
  if (old && last) draw({ ...last, overall: "unknown", stale: false, services: last.services.map((s) => ({ ...s, state: "unknown" })) });
  if (old) {
    overall.dataset.state = "unknown";
    title.textContent = OVERALL_TEXT.unknown;
  }
  const from = last && last.checkedAt !== null ? ` These are from the check ${minutesAgo(last.checkedAt)}.` : "";
  checked.textContent = `Could not load the latest results.${from} Trying again in a minute.`;
}

let timer = 0;

async function refresh() {
  clearTimeout(timer);
  try {
    // Older browsers have no AbortSignal.timeout: they load the page without a time limit.
    const signal = AbortSignal.timeout ? AbortSignal.timeout(TIMEOUT_MS) : undefined;
    const res = await fetch("/api/status", { headers: { Accept: "application/json" }, cache: "no-store", signal });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const data = await res.json();
    draw(data);
    last = data;
    lastAt = Date.now();
  } catch {
    drawFailure();
  }
  if (!document.hidden) timer = setTimeout(refresh, REFRESH_MS);
}

document.addEventListener("visibilitychange", () => {
  if (document.hidden) clearTimeout(timer);
  else refresh();
});

refresh();
