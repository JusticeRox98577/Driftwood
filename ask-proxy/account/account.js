// Ocean Live account page (account.oceanlive.org).
//
// The session lives in an HttpOnly cookie the server sets after sign-in; this script never sees the
// token and stores nothing in the browser. All calls are same-origin, so the browser sends the cookie
// and the Origin header the server checks before any change.

const $ = (id) => document.getElementById(id);

const views = { loading: $("loading"), signin: $("signin"), account: $("account") };
const status = $("status");
let pendingEmail = "";
/** Which request for a code this is: sent back with the code, so other people's wrong guesses can't use up its tries. */
let pendingRequest;
let googleNonce = "";

const ERRORS = {
  bad_email: "That doesn't look like an email address.",
  rate_limited: "Too many tries. Wait an hour and try again.",
  email_failed: "The email couldn't be sent. Try again in a few minutes.",
  daily_limit: "No more sign-in emails can be sent today. Try again tomorrow.",
  method_unavailable: "This way of signing in isn't set up yet.",
  wrong_code: "That code isn't right. Check it and try again.",
  code_expired: "That code has expired or was tried too often. Ask for a new one.",
  invalid_token: "Google sign-in didn't work. Try again.",
  email_code_required: "Google can't confirm that this address is yours. Sign in with an email code instead.",
  provider_unavailable: "Google couldn't be reached. Try again in a minute.",
  signin_required: "You've been signed out. Sign in again.",
  no_account: "No Ocean Live account uses this sign-in. Accounts are made in the app: sign in there first, or use the email or Google account you signed in with in the app.",
  accounts_unavailable: "Accounts are unavailable right now. Try again later.",
  origin: "This request was blocked. Reload the page and try again.",
};

function message(code) {
  return ERRORS[code] || "Something went wrong. Try again.";
}

/** Calls the server. Returns { ok, status, data }. Network errors come back as status 0. */
async function api(path, method = "GET", body) {
  try {
    const res = await fetch(path, {
      method,
      headers: body ? { "Content-Type": "application/json" } : {},
      body: body ? JSON.stringify(body) : undefined,
      credentials: "same-origin",
      cache: "no-store",
    });
    let data = {};
    try { data = await res.json(); } catch { /* empty body */ }
    return { ok: res.ok, status: res.status, data };
  } catch {
    return { ok: false, status: 0, data: { error: "network" } };
  }
}

function say(text) {
  status.textContent = text;
}

function show(name) {
  for (const [key, el] of Object.entries(views)) el.hidden = key !== name;
  views.loading.setAttribute("aria-busy", String(name === "loading"));
}

function focusHeading(id) {
  const h = $(id);
  if (h) h.focus();
}

function busy(button, on) {
  button.disabled = on;
  button.setAttribute("aria-busy", String(on));
}

// ── Signed in ───────────────────────────────────────────────

const PROVIDERS = { email: "Email code", google: "Google", apple: "Apple" };

function showAccount(a, focus = true) {
  $("acc-email").textContent = a.email || "None";
  $("acc-name").textContent = a.name || "None";
  const created = new Date(a.created);
  $("acc-created").textContent = isNaN(created) ? a.created : created.toLocaleDateString(undefined, { year: "numeric", month: "long", day: "numeric" });
  $("acc-providers").textContent = (a.providers || []).map((p) => PROVIDERS[p] || p).join(", ") || "None";
  $("name").value = a.name || "";
  showWallet(a);
  show("account");
  if (focus) focusHeading("account-title");
  loadRoadmap(true);
}

const BADGES = {
  early_supporter: { name: "Early supporter", icon: "/icons/early-supporter-badge.svg", about: "Pre-registered on Google Play or pre-ordered on the App Store." },
};

/** Balance (US cents from the server; left out when it couldn't be read) and badges. Spending happens in the app. */
function showWallet(a) {
  $("acc-balance").textContent = Number.isFinite(a.balanceCents)
    ? new Intl.NumberFormat(undefined, { style: "currency", currency: "USD" }).format(a.balanceCents / 100)
    : "Not available right now";
  const list = $("badge-list");
  list.replaceChildren();
  for (const id of a.badges || []) {
    const b = BADGES[id];
    if (!b) continue;
    const li = document.createElement("li");
    const img = document.createElement("img");
    img.src = b.icon;
    img.width = 56;
    img.height = 56;
    img.alt = "";
    const text = document.createElement("div");
    const strong = document.createElement("strong");
    strong.textContent = b.name;
    const p = document.createElement("p");
    p.className = "small muted";
    p.textContent = b.about;
    text.append(strong, p);
    li.append(img, text);
    list.append(li);
  }
  $("badges").hidden = list.children.length === 0;
}

$("name-form").addEventListener("submit", async (e) => {
  e.preventDefault();
  const btn = e.submitter || e.target.querySelector("button");
  $("name-error").textContent = "";
  busy(btn, true);
  const r = await api("/account", "PATCH", { name: $("name").value });
  busy(btn, false);
  if (r.ok) {
    showAccount(r.data, false);
    say("Name saved.");
  } else if (r.status === 401) {
    signedOut(message("signin_required"));
  } else {
    $("name-error").textContent = message(r.data.error);
  }
});

$("signout").addEventListener("click", async () => {
  const btn = $("signout");
  busy(btn, true);
  const r = await api("/auth/signout", "POST", {});
  busy(btn, false);
  if (r.ok) signedOut("You're signed out on this browser.");
  else say(message(r.data.error));
});

$("signout-all").addEventListener("click", async () => {
  const btn = $("signout-all");
  busy(btn, true);
  const r = await api("/auth/signout-all", "POST", {});
  busy(btn, false);
  if (r.ok) signedOut("You're signed out everywhere: on this browser, your phones and Driftwood.");
  else if (r.status === 401) signedOut(message("signin_required"));
  else say(message(r.data.error));
});

// Delete: a dialog with a typed confirmation.
const dialog = $("delete-dialog");
const confirmInput = $("delete-confirm");
const deleteGo = $("delete-go");

$("delete-open").addEventListener("click", () => {
  confirmInput.value = "";
  deleteGo.disabled = true;
  $("delete-error").textContent = "";
  dialog.showModal();
  confirmInput.focus();
});
$("delete-cancel").addEventListener("click", () => dialog.close());
dialog.addEventListener("close", () => $("delete-open").focus());
confirmInput.addEventListener("input", () => {
  deleteGo.disabled = confirmInput.value.trim().toLowerCase() !== "delete";
});

$("delete-form").addEventListener("submit", async (e) => {
  e.preventDefault();
  if (confirmInput.value.trim().toLowerCase() !== "delete") return;
  busy(deleteGo, true);
  const r = await api("/account", "DELETE");
  busy(deleteGo, false);
  if (r.ok) {
    dialog.close();
    signedOut("Your account has been deleted. Your phones are signed out too.");
  } else if (r.status === 401) {
    dialog.close();
    signedOut(message("signin_required"));
  } else {
    $("delete-error").textContent = message(r.data.error);
  }
});

// ── Signed out ──────────────────────────────────────────────

function signedOut(note = "") {
  say(note);
  resetEmail();
  show("signin");
  offerGoogle();
  focusHeading("signin-title");
  // At /roadmap the list stays, read-only; elsewhere it goes with the account.
  if (ON_ROADMAP) loadRoadmap(false);
  else hideRoadmap();
}

function resetEmail() {
  pendingEmail = "";
  pendingRequest = undefined;
  $("email-form").hidden = false;
  $("code-form").hidden = true;
  $("code").value = "";
  $("email-error").textContent = "";
  $("code-error").textContent = "";
}

async function sendCode(email) {
  const r = await api("/auth/email/start", "POST", { email });
  if (r.ok) pendingRequest = r.data.request;
  return r;
}

const sendError = (r) => message(r.data.reason === "daily_limit" ? "daily_limit" : r.data.error);

$("email-form").addEventListener("submit", async (e) => {
  e.preventDefault();
  const btn = e.submitter || e.target.querySelector("button");
  const email = $("email").value.trim();
  $("email-error").textContent = "";
  if (!email) {
    $("email-error").textContent = "Enter your email address.";
    $("email").focus();
    return;
  }
  busy(btn, true);
  const r = await sendCode(email);
  busy(btn, false);
  if (!r.ok) {
    $("email-error").textContent = sendError(r);
    $("email").focus();
    return;
  }
  pendingEmail = email;
  $("code-sent").textContent = `We sent a 6-digit code to ${email}. It works for 10 minutes.`;
  $("email-form").hidden = true;
  $("code-form").hidden = false;
  say("Code sent. Check your email.");
  $("code").focus();
});

$("code-form").addEventListener("submit", async (e) => {
  e.preventDefault();
  const btn = e.submitter || e.target.querySelector("button[type=submit]");
  const code = $("code").value.replace(/\D/g, "");
  $("code-error").textContent = "";
  if (code.length !== 6) {
    $("code-error").textContent = "Enter the 6 digits from the email.";
    $("code").focus();
    return;
  }
  busy(btn, true);
  const r = await api("/auth/email/verify", "POST", { email: pendingEmail, code, request: pendingRequest });
  busy(btn, false);
  if (r.ok && r.data.account) {
    say("You're signed in.");
    showAccount(r.data.account);
  } else {
    $("code-error").textContent = message(r.data.error);
    $("code").focus();
  }
});

$("code-resend").addEventListener("click", async () => {
  if (!pendingEmail) return;
  const btn = $("code-resend");
  $("code-error").textContent = "";
  busy(btn, true);
  const r = await sendCode(pendingEmail);
  busy(btn, false);
  if (r.ok) {
    $("code").value = "";
    say("A new code is on its way. The earlier one no longer works.");
    $("code").focus();
  } else {
    $("code-error").textContent = sendError(r);
  }
});

$("code-back").addEventListener("click", () => {
  resetEmail();
  $("email").focus();
});

// ── Google (only when the server has a web client ID) ───────

function randomNonce() {
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  return Array.from(bytes, (b) => b.toString(16).padStart(2, "0")).join("");
}

/** The server's web client ID, once known. */
let googleClientId = "";
let googleAsked = false;

/** Shows Google's button on the sign-in view. Its script is only loaded once, and never for someone signed in. */
function offerGoogle() {
  if (!googleClientId || googleAsked) return;
  googleAsked = true;
  setUpGoogle(googleClientId);
}

function setUpGoogle(clientId) {
  const script = document.createElement("script");
  script.src = "https://accounts.google.com/gsi/client";
  script.async = true;
  script.onload = () => {
    const gsi = window.google && window.google.accounts && window.google.accounts.id;
    if (!gsi) return;
    googleNonce = randomNonce();
    gsi.initialize({ client_id: clientId, callback: onGoogle, nonce: googleNonce, auto_select: false, cancel_on_tap_outside: true });
    gsi.renderButton($("google-button"), { theme: "outline", size: "large", text: "signin_with", shape: "pill", width: 300 });
    $("google").hidden = false;
  };
  // Blocked or offline: the next time the sign-in view shows, it is tried again.
  script.onerror = () => {
    googleAsked = false;
    script.remove();
  };
  document.head.appendChild(script);
}

async function onGoogle(response) {
  $("google-error").textContent = "";
  const r = await api("/auth/google", "POST", { idToken: response.credential, nonce: googleNonce });
  if (r.ok && r.data.account) {
    say("You're signed in.");
    showAccount(r.data.account);
  } else {
    $("google-error").textContent = message(r.data.error);
  }
}

// ── Roadmap ─────────────────────────────────────────────────
//
// Votes need a signed-in account (the session cookie). Titles and descriptions are set with textContent only.

const ON_ROADMAP = /^\/roadmap\/?$/.test(location.pathname);
const ROADMAP_GROUPS = [
  ["in_progress", "In progress"],
  ["planned", "Planned"],
  ["done", "Done"],
];
const VOTE_ERRORS = {
  signin_required: "You've been signed out. Sign in again to vote.",
  review_account: "This account can't vote.",
  closed: "That's done, so it can't get new votes.",
  no_item: "That item is no longer on the roadmap. Reload the page.",
  rate_limited: "That's a lot of votes for one day. Try again tomorrow.",
  origin: "This request was blocked. Reload the page and try again.",
  network: "Can't reach Ocean Live. Check your connection.",
};
let roadmapGen = 0;
let focusRoadmapWhenLoaded = false;

function hideRoadmap() {
  roadmapGen++;
  $("roadmap").hidden = true;
  $("roadmap-groups").replaceChildren();
}

function votesText(n) {
  return n === 1 ? "1 vote" : `${n} votes`;
}

function roadmapEntry(item, canVote) {
  const li = document.createElement("li");
  li.className = "rm-item";
  const body = document.createElement("div");
  body.className = "rm-body";
  const title = document.createElement("strong");
  title.textContent = item.title;
  body.appendChild(title);
  if (item.description) {
    const p = document.createElement("p");
    p.className = "small muted rm-desc";
    p.textContent = item.description;
    body.appendChild(p);
  }
  const side = document.createElement("div");
  side.className = "rm-side";
  const count = document.createElement("span");
  count.className = "rm-count";
  count.textContent = votesText(item.votes);
  side.appendChild(count);
  if (canVote && item.status !== "done") {
    const b = document.createElement("button");
    b.type = "button";
    const paint = () => {
      b.className = item.voted ? "btn btn-primary rm-vote" : "btn btn-ghost rm-vote";
      b.textContent = item.voted ? "Voted" : "Vote";
      b.setAttribute("aria-pressed", String(!!item.voted));
      b.setAttribute("aria-label", `Vote for: ${item.title}`);
      count.textContent = votesText(item.votes);
    };
    paint();
    b.addEventListener("click", async () => {
      $("roadmap-error").textContent = "";
      busy(b, true);
      const r = await api(item.voted ? "/roadmap/unvote" : "/roadmap/vote", "POST", { itemId: item.id });
      busy(b, false);
      if (r.status === 401) {
        signedOut(VOTE_ERRORS.signin_required);
        return;
      }
      if (!r.ok) {
        $("roadmap-error").textContent = VOTE_ERRORS[r.data.error] || message(r.data.error);
        return;
      }
      item.voted = r.data.voted;
      item.votes = r.data.votes;
      paint();
      say(item.voted ? `Voted for "${item.title}".` : `Vote taken back from "${item.title}".`);
    });
    side.appendChild(b);
  }
  li.append(body, side);
  return li;
}

/** Loads the roadmap. `signedIn`: the page thinks it's signed in (the server decides who can vote). */
async function loadRoadmap(signedIn) {
  const gen = ++roadmapGen;
  const r = await api("/roadmap/items");
  if (gen !== roadmapGen) return;
  $("roadmap").hidden = false;
  $("roadmap-error").textContent = "";
  const groups = $("roadmap-groups");
  groups.replaceChildren();
  if (!r.ok) {
    $("roadmap-error").textContent = r.status === 0 ? VOTE_ERRORS.network : "The roadmap isn't available right now. Try again later.";
    return;
  }
  const canVote = !!r.data.canVote;
  $("roadmap-signin").hidden = !!r.data.signedIn || signedIn;
  $("roadmap-review").hidden = !r.data.signedIn || canVote;
  const items = r.data.items || [];
  for (const [status, name] of ROADMAP_GROUPS) {
    const list = items.filter((i) => i.status === status);
    if (!list.length) continue;
    const wrap = document.createElement("div");
    wrap.className = "stack";
    const h = document.createElement("h3");
    h.className = "rm-group";
    h.textContent = name;
    const ul = document.createElement("ul");
    ul.className = "rm-list";
    ul.append(...list.map((i) => roadmapEntry(i, canVote)));
    wrap.append(h, ul);
    groups.appendChild(wrap);
  }
  if (!items.length) {
    const p = document.createElement("p");
    p.className = "muted";
    p.textContent = "Nothing on the roadmap yet.";
    groups.appendChild(p);
  }
  if (focusRoadmapWhenLoaded) {
    focusRoadmapWhenLoaded = false;
    $("roadmap").scrollIntoView();
    focusHeading("roadmap-title");
  }
}

// ── Start ───────────────────────────────────────────────────

async function start() {
  const [config, me] = await Promise.all([api("/auth/config"), api("/account")]);
  // "... after your 10 free ones each day": the server's real daily free limit.
  if (config.ok && Number.isInteger(config.data.freeDailyQuestions)) $("free-daily").textContent = String(config.data.freeDailyQuestions);
  if (config.ok && config.data.google && config.data.googleWebClientId) googleClientId = config.data.googleWebClientId;
  if (me.ok) {
    showAccount(me.data, false);
    if (ON_ROADMAP) focusRoadmapWhenLoaded = true;
    return;
  }
  if (ON_ROADMAP) loadRoadmap(false);
  show("signin");
  if (me.status === 0) say("Can't reach Ocean Live. Check your connection and reload.");
  else if (me.status !== 401) say(message(me.data.error));
  if (config.ok && config.data.email === false) {
    $("email-error").textContent = message("method_unavailable");
  }
  offerGoogle();
}

start();
