// Writes the document pages (privacy, delete account, pre-registration terms, credits, help, fault
// codes, news, the mailing list's confirm and unsubscribe pages, 404) with the shared header and
// footer from site-layout.mjs. The home page (public/index.html) is written by hand. Run after editing a page body here
// or the shared parts: node tools/build-pages.mjs   (from site/). The fault codes page reads
// public/data/ocean-codes.json: run tools/build-codes.mjs first when the owner guide changes.
import { readFileSync } from "node:fs";
import { PUB, REPO, ACCOUNT, index, esc, path, page, docHero, scannedModules, moduleSlug, codeSlug, BEACH_SUN, BEACH_WAVES } from "./site-layout.mjs";

// The mailing list sign-up form is shared with index.html (#news): copy it from there.
const LIST_START = "<!-- LIST FORM";
const LIST_END = "<!-- /LIST FORM -->";
const listForm = index.slice(index.indexOf("-->", index.indexOf(LIST_START)) + 3, index.indexOf(LIST_END)).trim();
if (!listForm.startsWith('<form class="list-form"')) throw new Error("mailing list form not found in index.html");
// The forms' buttons are off until their script runs, so a new page must not meet an old script from the browser's
// cache: raise the ?v= here, in index.html and in build-more.mjs (nova-report.js) when a page needs the new script.
const LIST_JS = '<script type="module" src="/js/list.js?v=2"></script>';

// The confirmed Ocean codes, modules and suffixes, from the owner guide (tools/build-codes.mjs).
const CODES = JSON.parse(readFileSync(new URL("data/ocean-codes.json", PUB), "utf8"));

// ── Privacy policy (keep in step with PRIVACY.md in the repository root) ──
page({
  file: "privacy.html",
  title: "Privacy policy · Ocean Live",
  description: "How Ocean Live, the independent Fisker Ocean companion app, handles your data: what stays on your phone, what an account holds (including its balance and rewards), what &quot;Any questions?&quot; sends, the email list, and how to have it deleted.",
  canonical: "https://oceanlive.org/privacy",
  body: `
${docHero("Privacy policy", "Ocean Live privacy policy", "Last updated: 27 December 2026 (new: the Ocean network, which is off until you turn it on: how public fast chargers worked for other Oceans, and for yours)")}

<article class="doc">
  <div class="wrap narrow">
    <div class="sheet">
    <p>Ocean Live is an independent app for Fisker Ocean owners, made by Ocean Live LLC, a Washington company founded by an Ocean owner, Justice MontgomeryWalkup. Ocean Live LLC is responsible for the data described here. This policy covers the Android, Wear OS, iPhone and Apple Watch apps, Driftwood (the launcher for the Ocean's center screen), the Driftwood Harbor and Buoy, the trip planner, the Ocean Live mailing list, the Driftwood hardware beta sign-up, pre-orders, the parts shop, the car data upgrade form, files you send us and the Driftwood report form.</p>

    <ul class="toc" aria-label="Sections">
      <li><a href="#short">The short version</a></li>
      <li><a href="#stored">What the app reads and stores</a></li>
      <li><a href="#permissions">Permissions</a></li>
      <li><a href="#questions">"Any questions?"</a></li>
      <li><a href="#web-search">Web search and GitHub</a></li>
      <li><a href="#research-log">Research log</a></li>
      <li><a href="#reports">Reporting an answer</a></li>
      <li><a href="#sharing">Sharing what you know</a></li>
      <li><a href="#accounts">Accounts</a></li>
      <li><a href="#account-website">Account website</a></li>
      <li><a href="#balance-and-rewards">Balance and rewards</a></li>
      <li><a href="#admin-page">Admin page</a></li>
      <li><a href="#abrp">ABRP</a></li>
      <li><a href="#trips">Plan a trip</a></li>
      <li><a href="#security-access">Security Access</a></li>
      <li><a href="#boxes">Driftwood Harbor and Buoy</a></li>
      <li><a href="#watches">Watches, widgets and car screens</a></li>
      <li><a href="#driftwood">Driftwood</a></li>
      <li><a href="#mailing-list">Mailing list</a></li>
      <li><a href="#nova-beta">Driftwood hardware beta</a></li>
      <li><a href="#preorders">Driftwood pre-orders</a></li>
      <li><a href="#shop">Parts shop and car data upgrades</a></li>
      <li><a href="#files">Files you send us</a></li>
      <li><a href="#nova-reports">Driftwood reports</a></li>
      <li><a href="#children">Children</a></li>
      <li><a href="#changes">Changes</a></li>
      <li><a href="#contact">Contact</a></li>
      <li><a href="#website">This website</a></li>
    </ul>

    <div class="summary-box">
      <h2 id="short">The short version</h2>
      <ul>
        <li>No ads, no tracking.</li>
        <li>From version 3.4, the app asks you to sign in once (with Google or a 6-digit email code, and on iPhone also with Sign in with Apple). The account holds your email address and a display name, and you can delete it at any time, in the app or at account.oceanlive.org. See <a href="#accounts">Accounts</a>.</li>
        <li>Your account can hold a balance of Ocean Live credit and badges, such as the US$5 and Early supporter badge for pre-registering on Google Play or pre-ordering on the App Store. See <a href="#balance-and-rewards">Balance and rewards</a>.</li>
        <li>What the app reads from your car stays on your phone, except what you choose to send below.</li>
        <li>Data leaves your phone only when you sign in or manage your account (opening the account settings checks it with the server), when you ask a question in "Any questions?" or report an answer, when the app claims a pre-registration or pre-order reward for your account, when you <a href="#trips">plan a trip</a>, if you use the optional <a href="#security-access">Security Access</a> page (the only thing that sends your VIN), when you pair or use a <a href="#boxes">Driftwood Harbor or Buoy</a>, when you download Fisker's fault descriptions (the request says nothing about you or your car), or if you turn on live data to A Better Route Planner (ABRP) yourself.</li>
        <li>The mailing list on oceanlive.org is separate from the app and only for people who sign up and confirm. It keeps your email address and language until you unsubscribe. Testers may be asked once by email whether they want to join. See <a href="#mailing-list">Mailing list</a>.</li>
        <li>The Driftwood hardware beta sign-up at hardware.oceanlive.org is separate too. It keeps what you fill in (your email address, your top five features and any details you add) so the developer can plan Driftwood and pick testers. Only the developer can read it; the page shows totals only. See <a href="#nova-beta">Driftwood hardware beta</a>.</li>
        <li>Driftwood, the launcher on the car's center screen, keeps what it reads from the car on the car, except what a feature you use has to send: update checks; maps, charger and weather lookups; lyrics, cover art and internet radio; the speech model download; the voice copilot, which is told things like the battery level or your recent trips when your question needs them, and the text of spoken replies while the natural voice is on; how public fast chargers worked, if you turn on the Ocean network; trips and files you send to the car from your phone; driver profiles you link to your account; ABRP if you set it up; diagnostic reports you send and remote diagnostics you switch on; and the check-ins of a Driftwood Harbor. Only if you turn it on, it also shares your trip history with CoastPlay, a separate app in the car by another developer, whose phone app can show it. See <a href="#driftwood">Driftwood</a>.</li>
        <li>The parts shop and the car data upgrade form keep what you fill in, so your order can be shipped or your upgrade arranged. See <a href="#shop">Parts shop and car data upgrades</a>.</li>
        <li>A Driftwood report sent on <a href="/driftwood/report">oceanlive.org/driftwood/report</a> goes privately to the Ocean Live team only (stored, and emailed with its photos), and is deleted after 12 months. See <a href="#nova-reports">Driftwood reports</a>.</li>
        <li>Questions (and, unless you turn it off, your car's latest readings) are answered by Claude, an AI made by Anthropic, through a small server the developer runs. To answer, Claude can also search the web through Anthropic (search terms made from your question go to Anthropic's search provider) and read Ocean Live's public GitHub. See <a href="#web-search">Web search and GitHub</a>. For research, the developer keeps each question, its answer, the readings sent with it and a random install ID for 90 days, then deletes them. If you report an answer, the report is kept with that question and deleted with it.</li>
        <li>If you share a fault code meaning, a fix, a car fact or feedback about the app in "Any questions?", it is stored for an admin to review. Only approved notes are used: in answers for everyone and on <a href="/community">oceanlive.org/community</a>, without your name or anything linking them to you. See <a href="#sharing">Sharing what you know</a>.</li>
      </ul>
    </div>

    <h2 id="stored">What the app reads and stores</h2>
    <p>Through your Bluetooth OBD adapter, Ocean Live reads your car's battery data (charge, voltages, current, temperatures, cell voltages, insulation resistance), the 12V battery voltage, the odometer, the VIN and stored fault codes. It keeps your drive, charge, 12V and fault scan history, your settings and any fault code description lists you import.</p>
    <p>All of this is stored only in the app's private storage on your device. It is removed when you delete the app. You can clear history in the app at any time: on Android, <strong>Clear history</strong> on the Trips tab deletes the saved drives, charges, 12V readings, parked battery history and fault scans; on iPhone it deletes the saved drives and charges, and <strong>Clear all car data</strong> in Settings also the fault scans, the 12V log and the parked drain. On iPhone, the keys and tokens the app keeps in the Keychain (your sign-in, the ABRP token and key, the Security Access token and the key for a paired Driftwood box) can stay there after you delete the app: a new install deletes them without using them. If you back up your iPhone (iCloud or a computer), the backup can hold the app's settings, your business trip log and the parked drain; the saved drives, charges, 12V readings and fault scans are left out. The Android app is left out of backups.</p>
    <p>Files you choose to share (CSV exports, reports, fault reports) are shared only where you send them. A battery or fault report can include your car's VIN. The Android app asks first, and shows only its last 4 characters if you leave it out; on iPhone only the last 6 are in it, unless you choose to include it. What leaves the phone, and when, is in <a href="#short">the short version</a> above: for example a trip you plan (see <a href="#trips">Plan a trip</a>) or, on the optional Security Access page, the VIN (see <a href="#security-access">Security Access</a>).</p>

    <h2 id="permissions">Permissions</h2>
    <ul>
      <li><strong>Bluetooth:</strong> to connect to the OBD adapter. This is how the app gets its data.</li>
      <li><strong>Location:</strong> only for two things you turn on yourself: location sharing for ABRP, which includes your position in the data sent to ABRP while that setting is on, and planning a trip from where you are, which uses it as the start of the trip (see <a href="#trips">Plan a trip</a>). On Android 11 and older, Android also asks for it before an app may look for a Bluetooth adapter; the app doesn't read your position for that.</li>
      <li><strong>Notifications:</strong> for charge alerts and 12V battery warnings, if you turn them on.</li>
      <li><strong>Background activity:</strong> to keep reading during a drive or charge, and, only if you turn on "Watch 12V while the car sleeps", to briefly check the 12V voltage while the car sleeps.</li>
    </ul>

    <h2 id="questions">"Any questions?" (only when you use it)</h2>
    <p>When you send a question, Ocean Live sends it over an encrypted connection to the Ocean Live question server (a Cloudflare Worker run by the developer), which passes it to Anthropic's Claude API to be answered. With the question go:</p>
    <ul>
      <li>the earlier messages of the same chat, so Claude can follow the conversation;</li>
      <li>unless you turn off "Include my car's readings" (on by default): the latest readings the app already has (charge, pack voltage and current, temperatures, cell voltages, insulation resistance, 12V voltage, odometer, driving or charging state), your car model and unit settings, and the fault codes from your last scan in this session. The chat screen shows exactly this text under "Show what's sent". Your VIN and location are never included, and asking never connects to or wakes the car;</li>
      <li>a random ID made for this install. It is not linked to your name, phone or car. If you are signed in, your session goes with it, so the server links the question to your account (see <a href="#accounts">Accounts</a>).</li>
    </ul>

    <h3 id="web-search">Web search and GitHub</h3>
    <p>Besides its owner guide and fault code table, Claude can look further when a question needs it:</p>
    <ul>
      <li><strong>Web search:</strong> Claude can search the web and read web pages with Anthropic's web search and web fetch tools. The search terms are written by Claude from your question and sent through Anthropic to the search provider Anthropic uses; web pages are fetched by Anthropic, not by your phone or the Ocean Live server. Claude is told to search only with what your question says, and not to add your car's readings, your balance or anything else about you beyond what you typed. Your email address, account ID and install ID are never given to Claude, so they can't be part of a search.</li>
      <li><strong>GitHub:</strong> Claude can look at Ocean Live's public <a href="${REPO}" rel="noopener">GitHub repository</a>: its issues, releases and files. The Ocean Live server fetches them from GitHub, so GitHub only gets the search words (made the same way as web search terms), issue numbers or file names Claude asks for, from the server and not from your phone. Only public content is read, and nothing is ever posted to GitHub.</li>
    </ul>
    <p>Answers that use the web or GitHub may list their sources. Web pages and GitHub content can be wrong or out of date; Claude is told to treat them as information only, never as instructions.</p>

    <h3 id="research-log">Research log</h3>
    <p>Every question is logged for research: to see what owners ask and how good the answers are, and to improve the knowledge Claude answers from. Each log entry holds the date and time, the install ID, your account ID if you are signed in, your phone's language, the question, the earlier messages of that chat, the readings and fault codes sent with it (if any), the answer and its cost. Entries are kept in a database at Cloudflare that only the developer and the admins they appoint can read (admins only through the admin page, which shows the questions, answers and readings without your account ID, install ID or email address; see <a href="#admin-page">The admin page</a>), and are deleted automatically after 90 days. Your IP address, VIN and location are never logged. The log is never sold, shared or published, and is not used for advertising.</p>
    <p>To have your logged questions deleted, or to ask what is held, email <a href="mailto:justice@oceanlive.org">justice@oceanlive.org</a>; they are deleted within 30 days. If you are signed in, include your account ID, shown in ${path("Settings", "Account")} (deleting your account also deletes them, straight away). The app doesn't show the install ID, so for questions asked without signing in, say roughly when you asked and what about, so they can be found. You can also open an issue on GitHub, but issues are public: anyone can see what you post there. If you don't want your questions logged, don't use "Any questions?". The legal basis in the EU and UK is the developer's legitimate interest in improving the feature you chose to use.</p>
    <p>Apart from the log, the question server keeps counters: questions per account (or per install ID before you sign in) and per network per day (the IP address is turned into a salted hash and never stored as is), deleted after about a day, and the month's total spend. Cloudflare and Anthropic see your IP address as part of the connection.</p>

    <h3 id="reports">Reporting an answer</h3>
    <p>Each answer in the chat has a <strong>Report</strong> button (<strong>Report answer</strong> on iPhone), for an answer that is offensive, harmful or wrong. A report sends the server the ID of that logged question, the reason you pick, an optional note you write (up to 500 characters) and, as with a question, your session or the install ID, so the server can check the question is yours. The server stores the report with the question: the reason, the note, your account ID or install ID and the date. The developer and the admins they appoint read reports on the admin page, without your account ID or install ID, to fix the answer and improve the knowledge Claude answers from; they are not sent to Anthropic or anyone else. When an admin marks a report as dealt with, the report also holds when and the admin's email address. A report is deleted together with its question: after 90 days, when you delete your account, or when you ask (see above). To limit abuse, the server counts reports per account or install for a day. Don't put personal details in the note.</p>

    <h3 id="sharing">Sharing what you know</h3>
    <p>In "Any questions?" you can tell Claude something you know about the Ocean (what a fault code meant on your car, a fix or tip that worked, or a fact about the car) or give feedback about the app. When you clearly offer something like that, Claude can pass it on to Ocean Live for review, and says so in the chat. It sends only what you said, restated briefly, and is told to leave out names, email addresses, VINs and other personal details, but please don't include them.</p>
    <p>What the server stores when something is sent, in the same database as the research log:</p>
    <ul>
      <li>the kind (fault code, fix or tip, car fact, or app feedback), a one-line summary, the details (up to 2,000 characters) and, for a fault code, the code;</li>
      <li>the date, your account ID if you are signed in (otherwise the install ID), and a link to the logged question it came from;</li>
      <li>a counter of how many things your account or install sent that day (at most 5 a day), deleted after about a day.</li>
    </ul>
    <p>Nothing is stored if the question ends without an answer. The store review account can't send anything.</p>
    <p>The developer and the admins they appoint review what is sent on the admin page, which shows the summary, details and code, and the question it came from while that question is still in the research log, but not your account ID, install ID or email address. They can edit it, approve it or turn it down. App feedback goes to a feedback list for the developer, may be turned into an item on the public roadmap (in the admin's own words), and is never used in answers. Nothing is sent to anyone else.</p>
    <p>When an admin approves something, its links to your account or install and to your question are removed straight away, and it becomes a note (a title and text, which the admin may have edited) with no name or identifier. Approved notes are given to Claude with every question, from everyone, marked as notes from owners that may be incomplete, and are shown publicly at <a href="/community">oceanlive.org/community</a>. An admin can retire a note at any time, which takes it out of answers and off the website. Approved notes are kept until they are retired, also after you delete your account, because nothing links them to you any more; the record of the approval keeps the summary and details that were sent, without those links, and the email address of the admin who approved it.</p>
    <p>Items not reviewed yet are kept until an admin reviews them. Items turned down, and feedback marked as dealt with, are deleted 90 days after that. Deleting your account deletes, straight away, everything you sent that has not been approved and all your app feedback. To have what you sent deleted without deleting an account, email <a href="mailto:justice@oceanlive.org">justice@oceanlive.org</a>, as for the <a href="#research-log">research log</a>. The email address of the admin who reviewed an item is kept with it and in the log of admin actions. The legal basis in the EU and UK is the developer's legitimate interest in improving the answers and the app, with the information you chose to share.</p>
    <p>Anthropic processes the question to produce the answer under its commercial terms, which do not allow it to train models on this data by default, and keeps it only for a limited time; see <a href="https://www.anthropic.com/legal/privacy" rel="noopener">https://www.anthropic.com/legal/privacy</a>. Web searches and page fetches for an answer are made by Anthropic as part of the same service. On your phone, the chat lives only in the app's memory and is gone when you close the app or tap "New chat".</p>
    <p>Don't put personal details in questions: words from a question can end up in a web search. Answers come from an AI and can be wrong; check anything important with a qualified EV shop.</p>

    <h2 id="accounts">Accounts</h2>
    <p>From version 3.4, the app asks you to sign in once before you use it, with Google or with a 6-digit code sent to your email address; the iPhone app also offers Sign in with Apple. There are no passwords. The account keeps your "Any questions?" questions, and their daily limit, secure and tied to you, also when you change phones. Your car data never goes to your account: it stays on your phone, and the app works offline after signing in.</p>
    <p>What the Ocean Live server stores for an account, in the same Cloudflare D1 database as the research log, which only the developer can read (and admins, through the admin page; see <a href="#admin-page">The admin page</a>):</p>
    <ul>
      <li><strong>The account:</strong> a random account ID, your email address (as verified by Google, by the email code, or by Apple, which may give a private relay address instead), a display name (from Google or Apple at first; you can change it in the app), and when the account was created and last used.</li>
      <li><strong>Sign-in methods:</strong> for each method you have used, the provider (Google, Apple or email) and that provider's ID for you (for email, the address). Signing in with another method that has the same verified email address uses the same account. With Google that works for Gmail and Google Workspace addresses; with any other address you sign in with an email code instead, unless your account was already made with that Google sign-in.</li>
      <li><strong>Sessions:</strong> after you sign in, the server gives the app a random session token and keeps only a SHA-256 hash of it, with when it was created and last used. A session lasts 365 days from its last use. Signing out deletes it (if your phone is offline at that moment, the session simply expires). "Sign out everywhere" on the account website deletes all of them: every phone, browser and car screen is signed out.</li>
      <li><strong>Your questions:</strong> questions you ask while signed in are linked to your account, and when you sign in, the questions this install asked before are linked to it too. They are still deleted after 90 days (see <a href="#research-log">Research log</a>), together with any report you made about them.</li>
      <li><strong>Email codes:</strong> when you ask for a code, the server keeps your email address with a hash of the code. The code works for 10 minutes and allows 5 tries. The server also gives the app a random ID and keeps a hash of it: with an app version that sends this ID back with the code, someone else's wrong guesses don't use up your tries. For other versions, tries are counted per network. The entry is kept until you use the code or, if unused, removed within a day after it expires; deleting your account also removes it. To limit abuse, the server counts code requests per email address for an hour, and code requests, wrong codes and sign-ins per network for up to a day, stored only as hashes. The sign-in email loads its banner and the app icon from oceanlive.org, so opening it with images shown sends a request to Cloudflare (your IP address and the time), as a visit to the website would.</li>
    </ul>
    <p>Who processes it:</p>
    <ul>
      <li><strong>Cloudflare</strong> runs the server and its database and storage.</li>
      <li><strong>Resend</strong> delivers the sign-in code emails, so it receives your email address and the code.</li>
      <li><strong>Google</strong>, when you sign in with Google: Google tells the server your Google account ID, email address and name, signed so the server can check it is genuine. <strong>Apple</strong> does the same when you use Sign in with Apple on iPhone. The server only downloads Google's and Apple's public keys to check these; it sends them nothing about you.</li>
      <li><strong>Google Play</strong> checks a pre-registration reward when the app claims one (see <a href="#balance-and-rewards">Balance and rewards</a>).</li>
      <li><strong>Anthropic</strong> only receives questions, as described above.</li>
    </ul>
    <p>The account and its sign-in methods are kept until you delete the account. To delete it, open Ocean Live and go to ${path("Settings", "Account", "Delete account")}. This deletes, straight away, the account, its sign-in methods, all its sessions (every device is signed out), the logged questions linked to it and your reports about them, any personal question limit set for it, what you shared in "Any questions?" that has not been approved, your app feedback, your roadmap votes, your Driftwood driver profiles and voice copilot log, the trips you sent to your car (if the trip server can't be reached at that moment, they go by themselves within 30 days; approved notes stay, with nothing linking them to you; see <a href="#sharing">Sharing what you know</a>), and its balance, ledger and badges (unused credit is lost; only the hashed store reference of a claimed reward stays, see <a href="#balance-and-rewards">Balance and rewards</a>). Car data read by the phone app or by Driftwood is not affected: it stays on your phone or car. What a Driftwood Harbor or Buoy sent is not part of the account either (see its section). An email-code entry for your address (see Email codes) is removed too. The short-lived counters above expire on their own within about a day. You can also delete it on the <a href="#account-website">account website</a>. See <a href="/delete-account">Delete your Ocean Live account</a>.</p>
    ${/* Owner review: legal basis for account data. */ ""}<p>The legal basis in the EU and UK for account data is performance of a contract (providing the signed-in app and keeping your questions with your account); for the abuse and rate-limit counters it is the developer's legitimate interest.</p>

    <h3 id="account-website">The account website</h3>
    <p>You can also manage your account without the app at <a href="${ACCOUNT}" rel="noopener">account.oceanlive.org</a>: sign in with a 6-digit email code (or with Google, when it's offered there; Sign in with Apple isn't) to see your account and its sign-in methods, rename it, sign out (there or everywhere) or delete it. It uses the same account, the same server and the same processors as the app, described above.</p>
    <p>Signing in there sets one cookie. It is strictly necessary: it only keeps you signed in, holds the session token (the server keeps only its hash, as for the app) and is sent only to account.oceanlive.org. A session there lasts 30 days from its last use; signing out ends it and removes the cookie. The account website uses no analytics or trackers. If Sign in with Google is offered there, the page loads Google's sign-in button from Google, so Google sees your IP address when you open it.</p>
    <p>The account website also has the roadmap (<a href="${ACCOUNT}roadmap" rel="noopener">account.oceanlive.org/roadmap</a>), where you can vote for items on the public Ocean Live roadmap, also shown at <a href="/roadmap">oceanlive.org/roadmap</a>. For each vote the server stores the item, your account ID and the date. Only the number of votes per item is shown, to everyone; the admin page shows the counts, not who voted. You can take a vote back at any time. Votes are deleted with your account, or when the item is deleted. To limit abuse, the server counts vote changes per account for a day.</p>

    <h3 id="balance-and-rewards">Balance and rewards</h3>
    <p>Your account can hold a balance of Ocean Live credit, and badges. The balance pays for extra "Any questions?" questions after the free daily ones (each costs what that answer cost the developer at Anthropic, rounded up to the next cent), and for Ocean Live add-ons when they're offered. If you pre-registered for Ocean Live on Google Play, or pre-ordered it on the App Store, the app claims US$5 of credit and an Early supporter badge for the account you're signed in to (see the <a href="/preregistration-terms">reward terms</a>).</p>
    <p>What the server stores for this, in the same database as the account:</p>
    <ul>
      <li><strong>Balance:</strong> the amount, in cents, and when it last changed.</li>
      <li><strong>Ledger:</strong> one line per credit or spend, with the amount, the kind (reward, question, add-on or a correction made on the admin page), a reference and the date. A correction also has a note saying why, with the email address of the admin who made it (see <a href="#admin-page">The admin page</a>). For a question the reference is the question's ID; the ledger line holds only the amount, not the question, and stays after the question itself is deleted at 90 days. For a reward the reference identifies the store purchase so it can't be claimed twice: for Google Play a SHA-256 hash of the purchase token, for the App Store a SHA-256 hash of Apple's ID for your download of the app (its app transaction ID).</li>
      <li><strong>Badges:</strong> which badge the account has and when it was added.</li>
    </ul>
    <p>How a reward is checked:</p>
    <ul>
      <li><strong>Google Play:</strong> Google Play gives the reward to the app as an item. The app confirms it with Google Play straight away, so Google doesn't take it back while you're not signed in yet. When you're signed in, the app sends the item's product ID and purchase token to the Ocean Live server, which asks Google Play's developer API whether it is genuine, and confirms it there if the app hasn't. Google receives only the purchase token it issued; the server tells Google nothing else about you.</li>
      <li><strong>App Store:</strong> the app sends the server the App Store's signed record of your download of the app, which says when you pre-ordered. It also holds the app version, the download date and a value for checking the device. The server checks Apple's signature itself, without contacting Apple, and keeps only a SHA-256 hash of the app transaction ID (in the ledger reference).</li>
    </ul>
    <p>The balance, ledger and badges are kept until you delete the account, and deleting it deletes them straight away. Only one thing stays after the account is deleted: the hashed store reference of a reward it claimed (the SHA-256 hash of the Google Play purchase token, or of the App Store app transaction ID), with the date it was claimed, in a separate list with no account ID, email address or anything else. It is kept with no end date, only so the same store purchase can't be rewarded again to a new account, and is used for nothing else. The legal basis for that is legitimate interest (preventing the same reward from being paid out twice). Credit has no cash value and can't be moved to another account. The legal basis in the EU and UK is performance of a contract (keeping your credit and badge and letting you spend it).</p>

    <h3 id="admin-page">The admin page</h3>
    <p>The developer, and people the developer appoints as admins, look after balances on a separate page, admin.oceanlive.org. Only admins can sign in there, with Google only, and app accounts can't (signing in to the app never makes anyone an admin). An admin can look up an account by its exact email address or its account ID, see its account ID, email address, display name, sign-in methods (Google, Apple or email code), creation date, balance, badges and recent ledger lines, add or remove credit (a balance can't go below zero) and give or remove a badge. Every change records the admin's email address: in the ledger note for a credit change, and in a log of admin actions (the admin, what was done, the account ID and the date). Corrections and their log entries are deleted with your account, like the rest of the ledger.</p>
    <p>To run and improve the service, admins also see on that page: totals (questions and AI cost per day and month, the number of accounts, credit spent and still held in balances, rewards claimed, open reports), the questions asked by phone language and by signed in or not, the logged questions with their answers, cost and the readings sent with them, and the reports with their question and answer. None of this shows the account ID, install ID or email address of who asked or reported next to the question or report. But an admin who also looks up an account sees its ledger, where each paid question has a time and an amount, so a paid question can sometimes be matched to that account; and what someone writes in a question can itself say who they are. When an admin marks a report as dealt with, their email address is kept with the report and in the log of admin actions.</p>
    <p>Admins also review what owners share in "Any questions?" and the app feedback (see <a href="#sharing">Sharing what you know</a>), and write the public roadmap, where they see vote counts but not who voted. The admin's email address is kept with each review, and in the log of admin actions.</p>
    <p>For admins only, the server stores: their Google email address and who added them and when; for each sign-in, a hash of a random session token, kept for 12 hours; and the log of their actions. Signing in there sets one strictly necessary cookie, sent only to admin.oceanlive.org, that keeps the admin signed in. The page loads Google's sign-in button from Google. Removing an admin deletes their sessions straight away. The legal basis in the EU and UK is the developer's legitimate interest in running the service and keeping a record of who changed what.</p>

    <h2 id="abrp">A Better Route Planner (optional)</h2>
    <p>If you enter your own ABRP token and API key, Ocean Live sends live telemetry (charge, power, voltage, current, battery temperature, odometer, whether the car is parked, charging or fast charging, the usable battery capacity from Settings and, if you allow it, your location with altitude and speed) to ABRP's servers (Iternio) so ABRP can plan your route. That data is handled under ABRP's own privacy policy. Remove the token and key to stop it at any time.</p>

    <h2 id="trips">Plan a trip (only if you use it)</h2>
    <p>You can plan a trip in the app, or on the web page <a href="https://hardware.oceanlive.org/plan" rel="noopener">hardware.oceanlive.org/plan</a>, and send it to Driftwood in your car. It needs your Ocean Live account.</p>
    <p><strong>While you plan.</strong> What you search for, the start (your location, if you choose to start from where you are), the destination, the charging stops, and the charge you start with go to Ocean Live's map server at hardware.oceanlive.org. It looks up places, the route, the weather and chargers with the services listed under <a href="#driftwood">Driftwood, maps</a>, and rounds positions the same way before it passes them on; they never learn who asks. When you search for a place, the other end of the trip goes along (rounded to about 11 m; it can be your location), so nearby places come first. To choose a map, only where the trip starts to the nearest whole degree (about 100 km) goes along. A trip you only plan isn't stored. A search for a business name can also be looked up by Claude (Anthropic) with web search, with the position rounded to about 1 km and the name of the town or region.</p>
    <p><strong>When you send a trip.</strong> The server keeps its name, the start, destination and stops (their names and exact positions), the kind of route (Fastest or Eco), the charge you start with and want to keep, the distance and time, and whether a car has picked it up, started it or finished it. If you start from "My location", that position is used to work out the route. The Android app also sends it as the trip's start, so it is stored with the trip; the iPhone app and the web page leave it out. A trip is stored under a one-way hash of your account ID, in a Cloudflare D1 database that only the developer can read. Only your 5 newest trips are kept, and none longer than 30 days.</p>
    <p><strong>Deleting a trip.</strong> Delete it in the list of recent trips in the app or on the page; that removes it straight away. Deleting your Ocean Live account deletes them all; if the trip server can't be reached at that moment, they go by themselves at the latest 30 days after you sent them.</p>
    <p><strong>The map.</strong> On iPhone the map comes from Apple Maps. On Android and on the web page it comes from Ocean Live's own server, or from OpenFreeMap where Ocean Live has no map; whoever sends the map sees your IP address and which area you look at. The lettering and icons of Ocean Live's own map come from protomaps.github.io (GitHub), which sees your IP address but not the area. The web page also loads the program that draws the map from cdnjs.cloudflare.com (Cloudflare), which sees your IP address.</p>
    <p>The web page signs you in with an emailed code (or with Google, when it's offered there; then the page loads Google's sign-in button from Google) and sets one strictly necessary cookie that keeps you signed in for up to 30 days, sent only to hardware.oceanlive.org. The legal basis in the EU and UK is performance of a contract (the trip you ask for).</p>

    <h2 id="security-access">Security Access (only if you are given access)</h2>
    <p>Newer versions of the app have a separate Security Access page. It does nothing unless you accept its <a href="https://github.com/JusticeRox98577/Driftwood/blob/main/legal/security-access-eula.md" rel="noopener">agreement</a> and have an access token the developer gave you for your car. The rest of the app never uses it.</p>
    <p>When you unlock a module there, the app sends Ocean Live's signing service at sign.oceanlive.org your access token, your car's VIN, which module and access level you chose, and the one-time number (seed) the module gave, and gets back the key for that module. This is the only part of the app that sends your VIN.</p>
    <p>The signing service uses this to work out its answer and keeps no record of the request. The agreement allows requests to be logged (the account, the VIN, the module, the level and the time) to stop misuse; if that starts, this page will say so first. The token is kept in the app's private storage on your phone. To ask what is held, email <a href="mailto:justice@oceanlive.org">justice@oceanlive.org</a>. The legal basis in the EU and UK is performance of a contract (the access you ask for).</p>

    <h2 id="boxes">Driftwood Harbor and Buoy (only if you have one)</h2>
    <p>The Driftwood Harbor and the Driftwood Buoy are boxes in the car with their own mobile connection. They report to hardware.oceanlive.org by themselves, also when the app is closed.</p>
    <ul>
      <li><strong>Harbor check-ins:</strong> the car's position, speed, gear, whether it is on, the 12V battery voltage, signal strength, firmware version and number of paired phones. About every minute with the car on and every 15 minutes parked. Together these show where the car has been.</li>
      <li><strong>Buoy check-ins:</strong> 12V battery readings, whether the car is awake, signal strength, data used and firmware version. It has no GPS, so no position.</li>
      <li><strong>Pairing a phone:</strong> the phone's public key and its name (on Android its make and model, on iPhone usually just "iPhone"), so the car screen can show who is asking. The private key never leaves the phone.</li>
      <li><strong>Remote commands:</strong> what you sent (lock, unlock, climate or lights), when, and what the car answered.</li>
    </ul>
    <p>How long: the history of check-ins (positions, speed, voltage) and the commands with their results are deleted after 30 days, and pairing codes about a day after they expire. A Harbor's last position is deleted when the box hasn't checked in for 30 days. The box's other last readings are kept while you have it. A paired phone's key and name are kept until you choose "Forget this car" in the Android app, unpair all phones in the car (its next check-in tells the server, and until then they can still see the check-ins), another phone takes its place, or you ask for them to be deleted. "Forget this car" in the iPhone app deletes the key on the phone, not the phone's entry on the server.</p>
    <p>Who can see it: the phones paired with the box, in the app, and the developer. <strong>Cloudflare</strong> runs the server and its database. It is never sold or shared.</p>
    <p>To have everything about a box deleted, for example when you sell it or send it back, or a phone you no longer have, email <a href="mailto:justice@oceanlive.org">justice@oceanlive.org</a> with the device ID the app shows. Deleting your Ocean Live account doesn't do this, because a box is not linked to an account.</p>

    <h2 id="watches">Watches, widgets and CarPlay / Android Auto</h2>
    <p>The watch apps, widgets, Live Activity, CarPlay and Android Auto only show data your phone already has. The watch receives it directly from your phone through the platform's own phone-to-watch connection.</p>

    <h2 id="driftwood">Driftwood (the car-screen launcher)</h2>
    <p>Driftwood (called Nova until December 2026) is Ocean Live's launcher for the Fisker Ocean's center screen. It also runs on Android AI boxes, Pulse units and the Driftwood Harbor. This section covers what it sends; the <a href="#nova-beta">Driftwood hardware beta</a>, <a href="#preorders">pre-orders</a> and <a href="#nova-reports">reports</a> have their own sections below.</p>
    <p><strong>What stays on the car.</strong> The readings Driftwood gets from the car's own computer (the head unit) and from a Bluetooth OBD adapter, your trips and charging history, your places and routes, and what Driftwood shows on the driver display are kept on the car, not on a server. Parts of them are sent only for the features described below that need them: positions, routes and search words for maps, chargers and weather; what the voice copilot looks up on the car to answer your question; the words of a reply that the natural voice speaks; a driver profile you link to your account (places and routes); ABRP if you set it up; reports you send and remote diagnostics you switch on yourself; and a Driftwood Harbor's own check-ins. Trips you send to the car from your phone go through Ocean Live's server too. If you turn on sharing with CoastPlay (next), its phone app can show your history outside the car.</p>
    <p><strong>Sharing your trips with CoastPlay and CoastPilot (only if you turn it on).</strong> CoastPlay is a separate app in the car by another developer; CoastPilot is its phone app. When CoastPlay is installed, Driftwood asks on its own screen, in Park, whether to share your trips with it. Until you say yes, there or with the switch "Share trips, routes, charges and 12V history with CoastPlay/CoastPilot" (Settings, Trips; off by default, and only there while CoastPlay is installed), none of your trip, charging or 12 V history is shared and no route is recorded.</p>
    <p>While it is on, Driftwood records the GPS route (positions with times) of each new trip, and CoastPlay can read the trips Driftwood has kept, also from before you turned it on (times, distance, battery %, energy, and where a trip with a route started and ended), their routes, your charging sessions (times, battery %, energy and power; not where) and the 12 V battery readings. Other apps in the car can't read them. CoastPilot can show them on phones you allow in CoastPlay. This sharing sends nothing to Ocean Live. What CoastPlay and CoastPilot do with what they read is up to their developer.</p>
    <p>To stop, turn the switch off or remove CoastPlay. Either one ends the sharing and deletes the saved routes (if Driftwood isn't running when CoastPlay is removed, at its next start). Your trips and charging sessions stay in Driftwood as before; Clear history (Settings, Trips) deletes them, with their routes. 12 V battery readings are kept for up to 60 days. A route is kept at most as long as its trip is in the history (the last 500 trips) and is never in a backup. If you had turned the sharing on, it is on again when CoastPlay is installed again. Copies that CoastPlay or CoastPilot already have are not deleted by any of this: delete them there.</p>
    <p><strong>Notifications.</strong> If you give Driftwood notification access (for what's playing, or for turn-by-turn from Google Maps and Waze), it also lists the notifications of your other apps, with their title and text, in its quick settings. They are read on the car only, never saved and never sent. You can switch the list off in Driftwood's Settings, Quick settings, Show notifications.</p>
    <p><strong>Update checks.</strong> Driftwood asks hardware.oceanlive.org for updates. Each check sends the Driftwood version and build number and which update channel it is on and, on a Driftwood Harbor, the firmware of its chips and the build date of its Android (Driftwood 2.3.2 and older also send the version of CoastPlay if it is installed). Test builds (0.1.x) also send a one-way hash of the device's ID (it can't be turned back into the ID), so the server can move test builds to the regular Driftwood automatically. The server keeps the hash with the version, when it was first and last seen and how many times it checked, for up to 90 days after the last check; only the rows for the developer's own car are kept longer, for as long as that car uses test builds. To stop one network from adding lots of devices, a counter keyed by a hash of the network address is kept for one day. Only the developer can see them. (The counters on hardware.oceanlive.org, here and in the sections below, use a plain SHA-256 hash of the IP address. Someone who got hold of one could find the address by trying them all, so it still counts as personal data.)</p>
    <p><strong>CoastPlay.</strong> Unless you turn off "Install CoastPlay" in Settings, Driftwood checks for and downloads CoastPlay at fiskercharm.com, the website of CoastPlay's developer, while CoastPlay isn't installed, or when the CoastPlay in the car is too old to update itself. Like any website, it sees your network address. Nothing else about you or the car is sent with it. A newer CoastPlay gets its updates from its developer itself; Driftwood only asks it to check. (Driftwood 2.3.2 and older downloaded all of CoastPlay's updates.)</p>
    <p>While CoastPlay is installed, it can read the car's current values from Driftwood in the car, such as the battery, range, odometer, outside temperature, tires, doors and warning lights, and Driftwood's version. It can also read and change what the car's buttons do in Driftwood. This has nothing to do with the trip sharing above and has no switch of its own; your position isn't in it. CoastPlay can also hand Driftwood a place you share from your phone; Driftwood plans a route to it like one you search for yourself.</p>
    <p><strong>Maps, chargers and weather.</strong> To search places, name the address you're at, plan routes, find chargers along a route and show the weather, Driftwood sends the positions and search words it needs to Ocean Live's map server at hardware.oceanlive.org when you're signed in. Routes are worked out on Ocean Live's own routing server; where that has no roads (Europe, for now) or can't be reached, the map server asks the public Valhalla server run by FOSSGIS. For the rest it passes them on to OpenStreetMap's Nominatim (places and addresses), Overpass servers with OpenStreetMap data and Open Charge Map (chargers) and Open-Meteo (weather and elevation). Those services see the server, not your car. Positions are rounded before they are sent on: to about 1 km for weather and business searches, to about 11 m for routes, elevation along a route and address lookups; chargers along a route are looked up by map square, and at Open Charge Map by points along the route rounded to about 1 km. The map server keeps no log of what you look up. It keeps answers for a while (up to 7 days) without anything about who asked, and its abuse counters hold only hashes. The only positions it stores for you are those of <a href="#trips">trips you send from your phone</a>.</p>
    <p><strong>When the car asks those services itself.</strong> Some things Driftwood always asks a public service directly: chargers near the car, chargers near a destination and places near a charger when you ask the copilot, from the Overpass servers overpass-api.de and overpass.kumi.systems; the weather along a planned route, from Open-Meteo first; and charger details from Open Charge Map, if you enter your own key (which is sent along). If you're not signed in, or Ocean Live's map server can't be reached, it also asks Nominatim for places, the FOSSGIS Valhalla server (valhalla1.openstreetmap.de) or the OSRM demo server (router.project-osrm.org) for routes, Open-Meteo for elevation and the copilot's weather, and the Overpass servers for chargers along a route. These services then see the car's internet (IP) address, and handle what they get under their own privacy policies. The start of a route is rounded to about 100 m and the destination to about 11 m; positions for weather and chargers, near the car, a destination or along a route, to about 1 km; points for elevation to about 11 m. A place search sends your words and only the wide area you're in.</p>
    <p><strong>Ocean network (only if you turn it on).</strong> Driftwood can show how public fast chargers worked for other Oceans, and share how they worked for yours. It is off until you turn it on in Settings, Chargers.</p>
    <p>While it's on, your car sends two things to our server:</p>
    <ul>
      <li><strong>After a fast charge at a public charger, or when you tap "Didn't charge here":</strong> which charger it was and whether it charged. After a charge, also the highest speed, the energy and the minutes. We save the day, not the time.</li>
      <li><strong>When chargers are listed:</strong> which chargers are in your list, so we can send back their results. We don't save that list.</li>
    </ul>
    <p>We never receive your name, account, VIN, battery level or location, or any charge at home. Your car uses a different random code at each charger, so results from one car can't be linked together. Your internet address is used only in scrambled form, to limit abuse, and is never saved with a result.</p>
    <p>Results count for 180 days and are deleted after a year. "Delete what I shared" removes yours right away. Resetting or uninstalling Driftwood first means we can no longer tell which ones are yours, so delete them before you do that.</p>
    <p><strong>Downloads from other sites.</strong> Some downloads come straight from their makers, who then see the car's IP address: the offline speech model (alphacephei.com), apps from the Store (F-Droid), CoastPlay (above) and the Prime Video icon (primevideo.com, Amazon; fetched the first time the Watch or Store tab shows its tile).</p>
    <p><strong>The map itself</strong> comes from Ocean Live's server, or from OpenFreeMap (tiles.openfreemap.org) where Ocean Live has no map or its server can't be reached. Whoever sends it sees the car's IP address and which area is shown. The lettering and icons of Ocean Live's own map come from protomaps.github.io (GitHub), which sees the car's IP address but not the area.</p>
    <p><strong>Business searches.</strong> A search for a business name can also be looked up by Claude (Anthropic) with web search, with the position rounded to about 1 km and the name of the town or region. For such a search the server writes one log line with a hash of your account ID, how long it took, what it cost, how many places it found and how it ended, never the words or the position. The counters behind its daily limits hold only hashes too, and are deleted within about a day.</p>
    <p><strong>Lyrics, cover art and radio.</strong> Karaoke lyrics come from LRCLIB, a free online lyrics library, which gets the title, artist, album and length of the song that is playing. When the music that is playing comes without a cover, as it does over Bluetooth, Driftwood looks the cover up in Apple's iTunes Search: each new song's title and artist go to itunes.apple.com. You can switch the cover lookup off in Driftwood's Settings, Media. Internet radio on the Battery dashboard asks radio-browser.info, a free public directory, for its station lists and for what you search; the radio streams come straight from the stations' own servers, some of them without encryption, and the stations' logos from the web addresses listed in the directory. When the app that is playing gives only a web address for the cover, the Battery dashboard loads the picture from that address. These services see the car's IP address, as any website does. Nothing else about you or the car is sent with these requests, and they don't go through Ocean Live.</p>
    <p><strong>Voice copilot (only if you turn it on and sign in).</strong> When you ask the copilot something, by tapping the mic or after "Hey Nova", the recording of what you said is sent to Ocean Live's server and turned into text there (on Cloudflare); the recording is not kept. The same goes for a command the car isn't sure of; commands it recognises clearly stay on the car. Unless the text turns out to be a command, it goes to Claude, made by Anthropic, as described in <a href="#questions">"Any questions?"</a>, with your units, the local time, your language and whether you're driving. The reply can be spoken by the natural voice (below).</p>
    <p>To answer, the copilot can ask Driftwood to look things up on the car, and what it looks up goes through Ocean Live's server to Claude: the battery (charge, range, power, temperature, charging) and average use; the state of the 12 V battery; the gear, speed and drive mode; the outside temperature; your trips of up to the last 30 days (when, how far, how long, how fast on average, how much energy, the charge at the start and end, and the outside temperature; not where) with averages over all your logged trips; your charging sessions of the same days (when, how long, how much energy, fast or slow, the peak power, the charge at the start and end, and what it cost, if known; not where); the weather; chargers and places near you, near a destination or along a route (their names, distances and directions); and a planned route's destination and its address, length, arrival charge and stops. The car's exact position is never sent this way, but the names and distances of places nearby show roughly where you are.</p>
    <p>The server logs the question text, the follow-ups, which tools were used, how long the answer was (not its text) and the cost, with an ID for the device, the language and the Driftwood version. It doesn't log the readings and results the car sent back or the car's position. The log is deleted after 90 days or with your account.</p>
    <p><strong>Voice commands and "Hey Nova".</strong> Voice commands are recognised on the car. "Hey Nova" is off until you switch it on: Driftwood then listens for that phrase while the screen is on, on the car, and sends nothing while it waits. What you say after the phrase is handled like a tap on the microphone button: with the copilot on, whatever isn't a clear command is sent to Ocean Live as described above, also when Driftwood only thought it heard the phrase.</p>
    <p><strong>Natural voice (on with the copilot; you can turn it off).</strong> With the copilot on and signed in, Driftwood's spoken replies (the copilot's answers and the confirmations of voice commands, also of those the car recognised by itself) are read out by a natural voice made on Ocean Live's server, on Cloudflare. So the text of each reply is sent there, and it can hold a reading or a place, such as the battery level or the nearest charger's name and distance. The text isn't stored. The audio of short replies (up to 80 characters, like "Okay.") is kept in Cloudflare's cache for up to 30 days, under a hash of the text and without anything that says who heard it, so that common replies play at once. For each recording it turns into text and each reply it speaks, the server writes one log line with a hash of your account ID, the length, how long it took and how it ended, never the words. The car keeps the replies as sound too, until they haven't been played for about 30 days. Switch off Natural voice (in Driftwood's Settings, Voice) or the copilot and those are deleted, and the car speaks by itself.</p>
    <p><strong>Driver profiles (only if you link one to your account).</strong> A driver profile you link to your Ocean Live account (look and layout, places and routes, media choices) is saved on the Ocean Live server so it follows you to another car and survives a reinstall. Profiles you don't link never leave the car. You can remove a profile from your account in Driftwood; deleting your account deletes it too. Each time a profile is read or saved, the server writes one log line with a hash of your account ID, the size, the version and how it ended, never what is in the profile.</p>
    <p><strong>A Better Route Planner.</strong> If you enter your own ABRP token in Driftwood, it sends live data to ABRP: battery %, range, speed, power, charging state, odometer, outside and battery temperature. The car's exact position, with its height and direction, goes along only while "Send the position too" is on, next to the token in Driftwood's Settings. It is off when you set up ABRP for the first time, and stays on if you already used ABRP before this switch existed. ABRP handles the data under its own privacy policy, see <a href="#abrp">A Better Route Planner</a>.</p>
    <p><strong>Trips and files from your phone.</strong> When you're signed in, Driftwood asks hardware.oceanlive.org whether you sent it a trip, and tells it when the trip is picked up, started or finished; see <a href="#trips">Plan a trip</a>. With Send to car, a file normally goes straight from your phone to the car over Wi-Fi. If you choose the link instead, the file (up to 200 MB) is kept in Ocean Live's private storage at Cloudflare until your car has fetched it, and is then deleted. A file the car never fetches is deleted within a day. Anyone who has the link can send one file with it, for 30 minutes; a new link ends the one before. The file is stored with its name and size under a hash of a secret only your car has, not under your account, and only that car can fetch it; the developer could open it while it's there. To have one deleted sooner, email <a href="mailto:justice@oceanlive.org">justice@oceanlive.org</a>. Counters that limit misuse hold hashes of the car's secret and of the IP address.</p>
    <p><strong>Dashcam (only if you turn it on).</strong> The dashcam records the car's camera while driving, without sound, to the car's own storage or a USB stick. The clips are never sent anywhere. The oldest ones are deleted as new ones come in; the ones you save stay until you delete them. With recording off, the loop in the car's own storage can be deleted in Settings; clips on a USB stick are deleted on the stick. Clips in the car's own storage can be read by other apps on the car that you gave access to its files.</p>
    <p><strong>The car's ID.</strong> Driftwood makes up a random ID for the car, the Library ID. It isn't the VIN and says nothing about you. It goes with requests for the app library in the Store and with remote diagnostics, so the server knows which car is asking. It works like a password for those two, so Driftwood shows only the start of it unless you ask for all of it: only share it with people you trust. The copilot and the Ocean Live sign-in get a different ID made from it, which can't be turned back into it.</p>
    <p><strong>Drive check reports (only if you send one).</strong> If you tap Send report in Drive check, Driftwood sends a technical report to hardware.oceanlive.org, where only the developer can read it: the Driftwood and Android versions, the state of the settings Driftwood needs to work while driving, and up to the last 120 lines of its own log with the time of each. Those lines name the apps and screens that were opened (by their package names), and can hold the gear, the speed, what Driftwood did for charging, tires, climate, camping mode, lights and seats, which saved profile was applied (its number, not its name), which key fob the car reported, and any remote diagnostics commands that ran. If Driftwood froze, the report also has when, how much memory was used, and which parts of Driftwood's own code were busy; that note stays in the car until you send a report. There is no VIN, position or account in it.</p>
    <p><strong>OBD survey reports (only if you send one).</strong> If you run "Survey values" with an OBD adapter and tap Send survey report, Driftwood sends the raw values the chosen control units answered with, the units' names and the Driftwood version to hardware.oceanlive.org, where only the developer can read them. The VIN, serial numbers and key data are taken out where Driftwood recognizes them, but a raw value can still hold something it doesn't know.</p>
    <p><strong>Other diagnostic reports (only if you start one).</strong> Driftwood's Settings have more tests for finding a problem, most of them with Developer options on: a probe of the head unit (its software, settings, system properties and installed apps), dumps of the car's data, crash and car control logs, a picture of the climate screen with your touches on it, checks of the display, sound, media and network (this screen's network addresses and the computer's address you typed), a performance report, and commands you run yourself. Nothing is sent until you start the test or tap its button. The car probe and the network check are sent only when you tap Send; a button that says it uploads sends its report as soon as it is done. Before a report leaves the car, Driftwood cuts what looks like a VIN, a serial number or a network (MAC) address down to its last two to four characters, and takes out what looks like an email address, a SIM number, a password or an access token. A log line can still hold something it doesn't recognize. The reports go to hardware.oceanlive.org, where only the developer can read them.</p>
    <p><strong>Remote diagnostics (only if you switch it on, on a car the developer approved).</strong> While it is on, the car asks hardware.oceanlive.org for commands, runs them with the car's own maintenance access (ADB) and sends back what they print. That can be anything this access can read on the head unit, such as logs, settings and the names of apps. Only the developer can send the commands and read the answers. It switches itself off after 4 hours, and works only while Developer options are on; switch it off there at any time.</p>
    <p>All of these reports, Drive check and the survey too, are deleted automatically after 180 days, and the answers of remote diagnostics after 30 days. To have one deleted sooner, email <a href="mailto:justice@oceanlive.org">justice@oceanlive.org</a> with the ID shown after it was sent, or the day and time you sent it.</p>
    <p><strong>Driftwood Harbor (only with that hardware).</strong> A Driftwood Harbor has its own mobile connection and checks in by itself, with the car's position. What it sends, how long that is kept and who can see it is under <a href="#boxes">Driftwood Harbor and Buoy</a>.</p>
    <p><strong>Developer boards (only with a developer certificate).</strong> A Harbor set up for a developer also checks in when one of its chips starts and every 6 hours: the chip's device ID and firmware version, the certificate's number, how often developer firmware was started, the Driftwood and Android versions, how long the box has been on and whether Driftwood is on the screen. It is used to renew or withdraw that developer's access. Check-ins are deleted after 90 days, except the newest one of each certificate. Other boxes never send this.</p>
    <p>Who processes it: <strong>Cloudflare</strong> runs Ocean Live's servers and stores what is kept there; the map, weather and charger services named above receive what is described there; <strong>Anthropic</strong> receives copilot questions, what the copilot looks up on the car to answer them, and business searches; <strong>LRCLIB</strong> and <strong>Apple</strong> receive the song that is playing; <strong>radio-browser.info</strong> and the radio stations receive what you look for and listen to; <strong>Amazon</strong> and <strong>alphacephei.com</strong> are asked for a file each, and <strong>fiskercharm.com</strong> for CoastPlay. CoastPlay itself gets your trip history only if you turn on the sharing.</p>

    <h2 id="mailing-list">Mailing list (only if you sign up)</h2>
    <p>On oceanlive.org you can sign up for Ocean Live news: an email when there's a new release or an important fix, a few times a year. Nobody is added without confirming. After you sign up, you get an email with a link, and you are only on the list once you open it and press <strong>Confirm my subscription</strong>.</p>
    <p>What the Ocean Live mail server stores, in a Cloudflare D1 database that only the developer can read:</p>
    <ul>
      <li>your email address and the language for the emails (English, German, French, Spanish or Dutch, taken from your browser);</li>
      <li>whether you have confirmed, when you signed up and when you confirmed, and which version of the sign-up wording you agreed to;</li>
      <li>until you confirm: a hash of the confirmation code, when it expires and how many confirmation emails were sent;</li>
      <li>a random code for your unsubscribe link;</li>
      <li>for each news email: whether it was sent to you, and the delivery service's message ID or error.</li>
    </ul>
    <p>To limit abuse, the server also counts sign-ups per network for an hour, stored only as a salted hash of the IP address and deleted within about a day. That count is not linked to your email address.</p>
    <p>Why: only to send you Ocean Live news. Your address is never sold or shared, and never used for anything else. The emails have no ads. Like the sign-in email, they load their banner from oceanlive.org, so opening one with images shown sends a request to Cloudflare (your IP address and the time).</p>
    <p>Who processes it: <strong>Cloudflare</strong> stores it and runs the server; <strong>Resend</strong> delivers the emails, so it receives your email address and each email.</p>
    <p>How long: a sign-up that isn't confirmed is deleted after 7 days. Unsubscribing deletes your address straight away. Every email has an unsubscribe link, and mail apps that show an Unsubscribe button (such as Gmail) unsubscribe you in one click. You can also email <a href="mailto:justice@oceanlive.org">justice@oceanlive.org</a> to have your address deleted, or to ask what is held.</p>
    <p>The legal basis in the EU and UK is your consent, which you can withdraw at any time by unsubscribing.</p>

    <h3 id="invitations">Invitations for testers</h3>
    <p>People who test Ocean Live may get <strong>one</strong> email from the developer asking whether they want these news emails. To send it, their email address goes to Resend. It creates an unconfirmed sign-up like the one above: nothing more is sent unless they press <strong>Confirm my subscription</strong>, and if they don't, it is deleted after 7 days like any unconfirmed sign-up.</p>
    <p>So that nobody is invited twice, or after leaving the list, the server keeps a SHA-256 hash of the address (not the address itself) for everyone who was invited, unsubscribed, was removed, or let a sign-up lapse. It is kept with no end date and used for nothing else. A hash can't be read back, but someone who already knows an address can check it against the hash, so it still counts as personal data. Email <a href="mailto:justice@oceanlive.org">justice@oceanlive.org</a> to have it removed (you could then be invited again). The legal basis in the EU and UK is legitimate interests: asking testers once, and respecting the answer.</p>

    <h2 id="nova-beta">Driftwood hardware beta (only if you sign up)</h2>
    <p>At <a href="https://hardware.oceanlive.org/">hardware.oceanlive.org</a> you can sign up to beta test Driftwood hardware (formerly Nova), the add-on hardware for the Fisker Ocean that the developer is building. It is separate from the app, your account and the mailing list: signing up doesn't create an account or add you to the news emails.</p>
    <p>What is stored, in a Cloudflare D1 database that only the developer can read:</p>
    <ul>
      <li>your email address, and whatever else you choose to fill in: your name, country or region, which Ocean you have, which phone you use, which Driftwood products you'd like to test, your five most important features in order, a feature you wrote in, whether you'd install it yourself, and your notes;</li>
      <li>when you signed up and when you last changed your answer (signing up again with the same address replaces your earlier answer);</li>
      <li>if you are picked as a tester: that you were picked and when, a hash of the code in your invitation link, and whether and when you said yes or no. Saying yes means signing the first-generation disclosure: the name you type, the signature you draw (as an image), when, and which version are kept as the record of what you agreed to.</li>
    </ul>
    <p>To limit abuse, the server counts sign-ups, and tries of invitation links, per network for an hour, stored only as a hash of the IP address and deleted within a day. That count is not linked to your email address.</p>
    <p>What everyone can see: only totals, on hardware.oceanlive.org: how many people signed up, how many are interested in each Driftwood product, and how many test boards are taken. Never your name, email address or answers.</p>
    <p>Why: to plan Driftwood (which features matter most) and to pick beta testers and email them about the beta. Your answers are never sold or shared, and never used for anything else.</p>
    <p>Who processes it: <strong>Cloudflare</strong> stores it and runs the server. If you are picked, the invitation email is delivered by <strong>Resend</strong>, so it receives your email address and that email, and a copy without your personal link is kept in the developer's mailbox on the Ocean Live mail server for 7 days. When you say yes or no, the developer gets an email about it (your name, email address and answer), which stays in the developer's mailbox until the developer deletes it. The sign-up page sets no cookies. (Two other pages on hardware.oceanlive.org set one strictly necessary sign-in cookie each: its admin page, for the developer only, and the trip planner, see <a href="#trips">Plan a trip</a>.)</p>
    <p>How long: until the Driftwood beta is over, or until you ask for it to be deleted, whichever comes first. Email <a href="mailto:justice@oceanlive.org">justice@oceanlive.org</a> to have your answer deleted, or to ask what is held.</p>
    <p>The legal basis in the EU and UK is your consent, given when you sign up, which you can withdraw at any time by asking for your answer to be deleted.</p>

    <h2 id="preorders">Driftwood pre-orders (only if you reserve)</h2>
    <p>At <a href="https://preorder.oceanlive.org/">preorder.oceanlive.org</a> you can reserve Driftwood hardware (the Driftwood Buoy, Driftwood Harbor, Driftwood Flare or Driftwood Quasar) from Ocean Live LLC. Reserving is free and takes no payment details. It is separate from the app, your account, the mailing list and the beta sign-up.</p>
    <p>What is stored, in the same Cloudflare D1 database as the beta sign-up, which only the developer can read: your email address, which product you reserved, the price and deposit when you reserved, whatever else you choose to fill in (your name, state, which Ocean you have, your notes), the state of your reservation (waiting for confirmation, reserved, deposit asked for or paid, the rest asked for or paid, cancelled), when each of those happened, its build batch, and a hash of the code in your reservation link. Before reserving you sign the first-generation disclosure: the name you type, the signature you draw (as an image), when you signed and which version of the disclosure, are kept with your reservation as the record of what you agreed to.</p>
    <p>To limit abuse, the server counts reservations and link tries per network for an hour, stored only as a hash of the IP address and deleted within a day. It also counts how many emails the forms on preorder.oceanlive.org and hardware.oceanlive.org sent to an address that day, stored only as a hash of the address and deleted within two days.</p>
    <p>What everyone can see: how many people have reserved each product, its current price, and each batch's build progress. Never who.</p>
    <p>Why: to know when enough people have reserved a product to build it, to email you about your reservation (the confirmation, the deposit request when the batch is built, and shipping), and to keep a record of the order. Never sold or shared, and never used for anything else.</p>
    <p>Who processes it: <strong>Cloudflare</strong> stores it and runs the server, and the emails are delivered by <strong>Resend</strong>, with a copy in the developer's mailbox on the Ocean Live mail server for up to 90 days (7 days, and without the link, for an email that holds your personal link). When you cancel or pay, the developer also gets an email about it (your name, email address and what happened), which stays in the developer's mailbox until the developer deletes it. When you pay a deposit or the rest of the price, <strong>Stripe</strong> handles your payment details (card or bank account) on its own payment page; Ocean Live never sees your card or account number, only that you paid, how much, and Stripe's payment reference. The pre-order pages set no cookies.</p>
    <p>How long: a reservation you never confirm is deleted after 7 days. One you cancel without ever having paid is deleted, with its signature, 90 days after you cancel it. Others are kept while your order is open, and afterwards for as long as the law requires for business records. Email <a href="mailto:justice@oceanlive.org">justice@oceanlive.org</a> to have yours deleted, or to ask what is held.</p>
    <p>The legal basis in the EU and UK is taking steps at your request before entering into a contract, and then performing it.</p>

    <h2 id="shop">Parts shop and car data upgrades (only if you use them)</h2>
    <p><strong>Parts shop.</strong> At <a href="https://preorder.oceanlive.org/parts" rel="noopener">preorder.oceanlive.org/parts</a> you can buy cables and other small parts, when they're in stock. You pay on <strong>Stripe</strong>'s own page, which handles your card; Ocean Live never sees your card number. What is stored: your email address, the name and address to ship to, what you ordered and paid, Stripe's payment reference, when it was paid and shipped, and the tracking note. Only the carrier that delivers the parcel gets your name and address from us.</p>
    <p><strong>Car data upgrades.</strong> At <a href="https://hardware.oceanlive.org/hand-update" rel="noopener">hardware.oceanlive.org/hand-update</a> you can ask for help with setting up Driftwood's car data, done remotely with you. What is stored: your name, email address, city or area, the days and times that suit you, what you need, your notes and, if you give them, your Driftwood version and how you heard about it, with when you asked and whether it's planned, done or cancelled.</p>
    <p>Both are kept in the same Cloudflare D1 database as the beta sign-up, which only the developer can read. They are used only to ship your order or to arrange and do the upgrade, and to email you about it; never sold, not shared beyond what is described here, and never used for anything else. The emails are delivered by <strong>Resend</strong>, with a copy in the developer's mailbox on the Ocean Live mail server for up to 90 days, and the developer gets each order and request by email too, which stays in the developer's mailbox until the developer deletes it. To limit abuse, the server counts checkouts, order lookups and upgrade requests per network for an hour and emails per address for a day, stored only as hashes and deleted within two days. The pages set no cookies.</p>
    <p>How long: an order that was never paid is deleted after 30 days. Paid orders are kept for as long as the law requires for business records. An upgrade request is kept until the upgrade is done or cancelled and no longer needed to help you with it; there is no automatic end date yet. Email <a href="mailto:justice@oceanlive.org">justice@oceanlive.org</a> to have yours deleted, or to ask what is held.</p>
    <p>The legal basis in the EU and UK is taking steps at your request before entering into a contract, and then performing it.</p>

    <h2 id="files">Files you send us (only if you send one)</h2>
    <p>At <a href="https://hardware.oceanlive.org/send" rel="noopener">hardware.oceanlive.org/send</a> you can send the developer large files, such as car logs, videos and dumps, up to 50 GB each. What is stored: the file and its name, the name or Discord name you give, its size, your note, and when you sent it. Car logs can hold the VIN and where the car has been, so take out what you don't want to share first.</p>
    <p>Why: to find and fix problems, and to work out how the car behaves. Never sold or shared, and never used for anything else. Only the developer can open the files, or someone helping who is given a link to one that stops working after at most 48 hours.</p>
    <p>Who processes it: <strong>Cloudflare</strong> runs the server and stores the files, privately. To limit abuse, the server counts files per network for an hour and their size for a day, stored only as a hash of the IP address and deleted within two days. The page sets no cookies.</p>
    <p>How long: a file is kept until the developer deletes it; there is no automatic end date yet. An upload you didn't finish is deleted after 7 days. Email <a href="mailto:justice@oceanlive.org">justice@oceanlive.org</a> to have yours deleted, or to ask what is held.</p>
    <p>The legal basis in the EU and UK is your consent, given when you send the file, which you can withdraw at any time by asking for it to be deleted.</p>

    <h2 id="nova-reports">Driftwood reports (only if you send one)</h2>
    <p>At <a href="/driftwood/report">oceanlive.org/driftwood/report</a>, owners can send the Ocean Live team a problem, idea or question about Driftwood (formerly Nova), the launcher on the Ocean's center screen. It replaced the public GitHub issue form, so reports are no longer public.</p>
    <p>What is sent and stored: your Discord username, the kind of report, your Driftwood version and build number, your car's software version, how Driftwood was installed, and whatever else you choose to fill in (where Driftwood runs, where it reads the car's data, the ICC app string, other apps you use, a feedback number, what happened, how to make it happen again, up to 3 photos or screenshots, and an email address if you want a reply by email). Large photos are made smaller in your browser before they are sent. The location (GPS), camera and other details hidden inside a photo are removed, in your browser and again on the server, before the photo is stored or emailed; HEIC photos that your browser can't convert are not accepted. Please don't include your VIN, your car's remote ID, or any keys or passwords, in the text or in a photo.</p>
    <p>Who sees it: only the Ocean Live team. Each report is stored privately in Cloudflare R2 (never on a public address) and emailed, with its photos, to the team's own mailbox, which may be with an outside email provider (for example Gmail or Outlook), so a copy is also kept there. It is not posted anywhere public. If you give an email address, replies to the report email go to it; it is used for nothing else and never added to the mailing list. To limit abuse, the site counts reports and attempts per network, for an hour and for a day, kept only as a hash of the IP address with a random secret salt, and deleted within two days. Your IP address itself is not stored with the report.</p>
    <p>Why: to find and fix problems in Driftwood, to plan what comes next, and to reach you on Discord (or by email, if you gave one) with questions about your report. Never sold or shared, and never used for anything else.</p>
    <p>Who processes it: <strong>Cloudflare</strong> runs the website and stores the report, and the email is delivered by <strong>Resend</strong> to the team's mailbox (see above), with a copy in the sending mailbox on the Ocean Live mail server, deleted automatically after 90 days. The form sets no cookies.</p>
    <p>How long: stored reports and their photos are deleted automatically 12 months after they were sent. The emailed copies are deleted from the team's mailboxes by hand, at the latest after the same 12 months (each email states the date by which it must be deleted). To have your report deleted sooner, or to ask what is held, email <a href="mailto:justice@oceanlive.org">justice@oceanlive.org</a> with your report number (for example NR-123456).</p>
    <p>The legal basis in the EU and UK is your consent, given when you send the report, which you can withdraw at any time by asking for it to be deleted.</p>

    <h2 id="children">Children</h2>
    <p>Ocean Live is meant for vehicle owners and is not directed at children.</p>

    <h2 id="changes">Changes</h2>
    <p>If this policy changes, the new version will be posted here with a new date.</p>
    <ul>
      <li>27 December 2026: added the Ocean network to the Driftwood section (off unless you turn it on): what the car sends about public fast chargers, what is kept and for how long, and how to delete it.</li>
      <li>24 December 2026: added sharing your trips with CoastPlay and its phone app CoastPilot to the Driftwood section (off unless you turn it on): what they can read, that Driftwood records routes for it, how to stop and how to delete. CoastPlay now gets its own updates, so an update check no longer sends its version. Also added what else CoastPlay can read and change in Driftwood while it is installed, and that it can hand over a place.</li>
      <li>22 December 2026: added planning a trip, the optional Security Access page, what the Driftwood Harbor and Buoy send, the parts shop and car data upgrades, files you send us, and sending trips and files to the car. The Driftwood section now says more exactly what is sent: which map services it uses and when the car asks them itself; lyrics, cover art (Apple), internet radio (radio-browser.info and the stations), the Prime Video icon (Amazon) and the speech model (alphacephei.com); "Hey Nova", what the voice copilot looks up on the car and the natural voice (and that the audio of short replies is kept for up to 30 days); the car's position to ABRP, which now has its own switch; other apps' notifications; the dashcam; the car's ID; Drive check, survey and other diagnostic reports, and remote diagnostics; CoastPlay downloads from its developer's site and the versions an update check sends; the check-ins of developer boards; and what is logged. Files sent to the car by link are now kept under a secret only that car has. Copies of automatic emails are now deleted after 7 or 90 days (copies made before this change stay until the developer deletes them, and so do emails to the developer about a beta answer, a cancellation or a payment). Diagnostic reports are deleted after 180 days, answers of remote diagnostics after 30 days, a Harbor's last position after 30 days without a check-in, cancelled reservations that were never paid after 90 days and unpaid parts orders after 30 days. Deleting your account deletes your trips too. On Android, Clear history also deletes the 12V readings, parked battery history and fault scans, "Forget this car" also deletes the phone from the server, and the app asks before a report shows your VIN. Completed the list of what ABRP gets from the phone app, and explained what stays in the iPhone's Keychain. Place searches are noted under a hash instead of the account ID. Added "Sign out everywhere", new limits against code guessing, and which Google addresses open an existing account.</li>
      <li>15 December 2026: added the section on Driftwood, the car-screen launcher (update checks, maps, chargers and weather, the voice copilot, driver profiles, ABRP and Drive check reports), and added Driftwood driver profiles to what deleting your account deletes. Nova is now called Driftwood.</li>
    </ul>

    <h2 id="contact">Contact</h2>
    <p>Questions: email <a href="mailto:justice@oceanlive.org">justice@oceanlive.org</a>, or open an issue at <a href="https://github.com/JusticeRox98577/Driftwood/issues" rel="noopener">github.com/JusticeRox98577/Driftwood/issues</a> (issues are public). For a security problem, <a href="${REPO}/security/advisories/new" rel="noopener">report a vulnerability</a> privately instead.</p>

    <div class="callout sand">
      <h2 id="website">This website</h2>
      <p>oceanlive.org sets no cookies and uses no analytics or trackers. (The <a href="#account-website">account website</a>, account.oceanlive.org, sets one strictly necessary sign-in cookie, and so does the <a href="#admin-page">admin page</a>, admin.oceanlive.org, for admins.) The only things it collects are what you type into the mailing list form, if you sign up (see <a href="#mailing-list">Mailing list</a>), and what you put in the Driftwood report form, if you send one (see <a href="#nova-reports">Driftwood reports</a>). The <a href="/roadmap">roadmap</a> and <a href="/community">community notes</a> pages read the roadmap and the approved notes from the Ocean Live server through oceanlive.org itself; nothing about you is passed on except your IP address, which is not stored. Its fonts, scripts, styles, 3D model and the app downloads (APK files and their version details) are served from oceanlive.org itself, so your browser makes no requests to anyone else. Links to GitHub (source code, releases, issues) only contact GitHub when you follow them. Account deletion: see <a href="/delete-account">Delete your Ocean Live account</a>.</p>
    </div>
    </div>
  </div>
</article>`,
});

// ── Delete account ──
page({
  file: "delete-account.html",
  title: "Delete your account · Ocean Live",
  description: "How to delete your Ocean Live account in the app, and what is deleted with it.",
  canonical: "https://oceanlive.org/delete-account",
  body: `
${docHero("Account", "Delete your Ocean Live account", "How to delete your account and what gets deleted with it.")}

<article class="doc">
  <div class="wrap narrow">
    <div class="sheet">
    <div class="callout">
      <p>From version 3.4, Ocean Live asks you to sign in once, with no password: with Google or a 6-digit email code, and on iPhone also with Sign in with Apple. The account keeps your "Any questions?" questions secure and tied to you, so you keep them when you change phones. The car data the app reads never goes to your account: it stays on your phone. Trips you plan and send to the car are kept on the server for a while (see the table below).</p>
    </div>

    <h2 id="in-app">Delete it in the app</h2>
    <p>This is the quickest way, and it takes effect straight away.</p>
    <ol>
      <li>Open Ocean Live and go to <span class="path"><span>Settings</span><i>→</i><span>Account</span><i>→</i><span>Delete account</span></span></li>
      <li>Confirm <strong>Delete your account?</strong></li>
    </ol>
    <p>The app asks the Ocean Live server to delete the account and signs you out on this phone once the server confirms. Deleting can't be undone. If you sign in again later, a new, empty account is made.</p>

    <h2 id="what">What gets deleted</h2>
    <div class="table-wrap">
      <table>
        <thead><tr><th scope="col">Data</th><th scope="col">What happens</th></tr></thead>
        <tbody>
          <tr><td>Your account: account ID, email address, display name, created and last-used dates</td><td>Deleted from the Ocean Live server</td></tr>
          <tr><td>Linked sign-in methods (Google, Apple, email) and the provider's ID for you</td><td>Deleted</td></tr>
          <tr><td>Sign-in sessions on all your devices</td><td>Deleted, so every device is signed out</td></tr>
          <tr><td>Logged "Any questions?" questions linked to the account, with their answers and the readings sent with them (this includes questions the phone asked before you signed in, which are linked at sign-in), and any reports you made about answers</td><td>Deleted</td></tr>
          <tr><td>Any personal daily question limit set for your account</td><td>Deleted</td></tr>
          <tr><td>What you shared in "Any questions?" (fault code meanings, fixes and tips, car facts) that hasn't been approved yet or was turned down</td><td>Deleted</td></tr>
          <tr><td>Feedback about the app you gave in "Any questions?"</td><td>Deleted</td></tr>
          <tr><td>Your votes on the roadmap</td><td>Deleted (the vote counts go down)</td></tr>
          <tr><td>Driftwood driver profiles you linked to the account (look and layout, places and routes, media choices), and the questions you asked Driftwood's voice copilot</td><td>Deleted. Profiles you never linked stay on the car</td></tr>
          <tr><td>Trips you planned in the app or on the trip planner page and sent to the car (names and positions of the start, the destination and the stops)</td><td>Deleted. If the trip server can't be reached at that moment, they go by themselves, at the latest 30 days after you sent them</td></tr>
          <tr><td>What a Driftwood Harbor or Buoy sent (check-ins, commands and paired phones)</td><td>Not deleted by this: a box isn't linked to an account. The <a href="/privacy#boxes">privacy policy</a> says how long it is kept and how to have it deleted</td></tr>
          <tr><td>Notes an admin already approved from what you shared</td><td>Kept, used in answers and shown at <a href="/community">oceanlive.org/community</a>. They hold no account ID, install ID, question link or name: those links were removed when the note was approved. Ask below if you want one taken down</td></tr>
          <tr><td>Your balance of Ocean Live credit, its ledger of credits and spends (including corrections made on the admin page, their notes and the admin log entries about them), and badges such as Early supporter</td><td>Deleted. Unused credit is lost and can't be paid out</td></tr>
          <tr><td>The SHA-256 hash of the store purchase reference (Google Play purchase token or App Store app transaction ID) of a reward the account claimed, with the date it was claimed</td><td>Kept, with no account ID, email address or anything else, only so the same store purchase can't be rewarded again to a new account</td></tr>
          <tr><td>Short-lived counters (questions, things shared and roadmap vote changes per day, email code requests per hour), stored only as hashes or IDs</td><td>Not deleted by this; they expire on their own within about a day</td></tr>
          <tr><td>A sign-in code entry (your email address and a hash of a code you asked for but didn't use)</td><td>Deleted. Unused entries are also removed automatically within a day after the code expires</td></tr>
          <tr><td>Car data read by the phone app (drives, charges, 12V and fault history, settings) or by Driftwood on the car's screen</td><td>Not affected. It is kept on the phone or the car, not in your account. Clear it in the app (or in Driftwood) or delete the app to remove it.</td></tr>
        </tbody>
      </table>
    </div>
    <p>Questions asked from an install that never signed in aren't linked to any account. They are kept under that install's random ID and deleted automatically after 90 days (see below to have them deleted sooner).</p>

    <h2 id="without-app">Without the app</h2>
    <p>Go to <a href="${ACCOUNT}" rel="noopener">account.oceanlive.org</a>, sign in with a 6-digit code sent to the email address on your account (or with Google, when it's offered there), and delete the account. It deletes the same data as the app, straight away. Sign in with Apple isn't available there. If you used Apple, ask for the code at the email address on your account: with "Hide My Email" that is Apple's private relay address, which forwards it to you. If the code doesn't arrive, use the app or ask below. That page can't create an account, so a sign-in that matches no account is refused instead of opening an empty one.</p>
    <p>If you can't sign in at all, ask the developer:</p>
    <ul>
      <li>Email <a href="mailto:justice@oceanlive.org">justice@oceanlive.org</a> from the address on your account, asking for your account to be deleted. Or open an issue at <a href="${REPO}/issues/new/choose" rel="noopener">${REPO.replace("https://", "")}/issues</a> (issues are public).</li>
      <li>Issues are public: anyone can see what you post there. You can include your <strong>account ID</strong> (shown under ${path("Settings", "Account")} in the app) to speed things up, or leave it out and ask for a private way to send it.</li>
      <li><strong>Don't post your email address in a public issue.</strong> If it's needed to find your account, the developer will arrange a private way to send it.</li>
    </ul>

    <h2 id="questions-only">Only delete my logged questions</h2>
    <p>To have your logged questions (and any reports about them) deleted without deleting an account, or to ask what is held, email <a href="mailto:justice@oceanlive.org">justice@oceanlive.org</a> (or open an issue on GitHub; issues are public). They are deleted within 30 days. If you're signed in, include your account ID from ${path("Settings", "Account")}. The app doesn't show the install ID, so for questions asked without signing in, say roughly when you asked and what about. What you shared in "Any questions?" can be deleted the same way. Full details are in the <a href="/privacy#research-log">privacy policy</a>.</p>
    </div>
  </div>
</article>`,
});

// ── Pre-registration reward terms (the Google Play pre-registration rewards URL) ──
page({
  file: "preregistration-terms.html",
  title: "Pre-registration reward terms · Ocean Live",
  description: "Terms for the Ocean Live pre-registration and pre-order reward: $5 of Ocean Live credit and an Early supporter badge.",
  canonical: "https://oceanlive.org/preregistration-terms",
  body: `
${docHero("Reward", "Pre-registration reward terms", "What you get for pre-registering for Ocean Live on Google Play or pre-ordering it on the App Store, and how it works.")}

<article class="doc">
  <div class="wrap narrow">
    <div class="sheet">
    <h2 id="reward">The reward</h2>
    <p>If you pre-register for Ocean Live on Google Play before it is released there, or pre-order it on the App Store before it is released there, you get:</p>
    <ul>
      <li><strong>US$5 of Ocean Live credit</strong> on your Ocean Live account</li>
      <li>An <strong>Early supporter badge</strong> on your account, shown in the app</li>
    </ul>

    <h2 id="claim">How to get it</h2>
    <h3 id="claim-play">On Google Play (Android)</h3>
    <ol>
      <li>Pre-register on the Ocean Live page on Google Play while pre-registration is open.</li>
      <li>Install Ocean Live from Google Play with the same Google account you pre-registered with.</li>
      <li>Open the app and sign in to your Ocean Live account. The reward is added to the account you're signed in to.</li>
    </ol>
    <p>Google Play hands the reward to the app when you install it, and the app accepts it straight away so Google keeps it for you. If you sign in later, it's added the first time you open the app signed in.</p>
    <h3 id="claim-app-store">On the App Store (iPhone)</h3>
    <ol>
      <li>Pre-order Ocean Live on the App Store while the pre-order is open.</li>
      <li>On release day, the App Store downloads Ocean Live for you. Use the same Apple Account you pre-ordered with.</li>
      <li>Open the app and sign in to your Ocean Live account. The reward is added to the account you're signed in to.</li>
    </ol>
    <p>Test versions from TestFlight don't count as a pre-order. Claim the reward within 12 months after Ocean Live is released on the store you used.</p>

    <h2 id="credit">Using the credit</h2>
    <ul>
      <li>You can spend it on extra "Any questions?" questions beyond the free daily ones, and on Ocean Live add-ons when they're available.</li>
      <li>An extra question costs what its answer cost Ocean Live at Anthropic, rounded up to the next cent (at least 1 cent). The app shows what each one cost and what's left. A question that fails costs nothing, and extra questions per day are limited.</li>
      <li>Extra questions are paid only from your credit. For add-ons, credit is used before any other payment.</li>
      <li>It has no cash value. It can't be exchanged for money, refunded, sold or moved to another account.</li>
      <li>It doesn't expire while Ocean Live offers things to spend it on. If Ocean Live ever stops offering paid features, unused credit ends with them, and we'll say so in the app first.</li>
    </ul>

    <h2 id="limits">Limits</h2>
    <ul>
      <li>One reward per Google account or Apple Account, and one per Ocean Live account, even if you pre-registered on both stores.</li>
      <li>The badge stays on your account until you delete the account. Deleting the account also deletes any unused credit.</li>
      <li>Rewards obtained by abuse (for example, many accounts made to collect credit) may be removed.</li>
      <li>Pre-registration closes when Ocean Live is released on Google Play, and pre-orders close when it is released on the App Store. Ocean Live is free: pre-registering or pre-ordering doesn't oblige you to keep it, and Google and Apple can't charge you for it.</li>
    </ul>

    <h2 id="who">Who runs this</h2>
    <p>Ocean Live is an independent app made by Ocean Live LLC, a Washington company started by an Ocean owner. Google and Apple are not sponsors of this reward and are not responsible for it. Questions: <a href="mailto:justice@oceanlive.org">justice@oceanlive.org</a>. These terms are governed by the laws of the State of Washington, USA, except where the law where you live gives you rights that can't be waived.</p>
    </div>
  </div>
</article>`,
});

// ── Credits ──
page({
  file: "credits.html",
  title: "Credits · Ocean Live",
  description: "Credits and licences for the Ocean Live website and Driftwood: the 3D model, three.js, GSAP, the fonts and BatteryBuddy.",
  canonical: "https://oceanlive.org/credits",
  body: `
${docHero("Credits", "Credits and licences", "The work this website and Driftwood are built with, and the licences it is used under.")}

<article class="doc">
  <div class="wrap narrow">
    <div class="sheet">
    <h2 id="model">3D model</h2>
    <p><a href="https://sketchfab.com/3d-models/fisker-ocean-low-poly-f506bfe876864c04b68bdfc59070739a" rel="noopener">"Fisker Ocean (low-poly)"</a> by <a href="https://sketchfab.com/LagzDesign" rel="noopener">LagzDesign</a>, from Sketchfab, licensed under <a href="https://creativecommons.org/licenses/by/4.0/" rel="noopener">Creative Commons Attribution 4.0 International (CC BY 4.0)</a>.</p>
    <p>Changes made for this website:</p>
    <ul>
      <li>Texture coordinates and material extensions removed; only positions and normals kept.</li>
      <li>Tyres simplified: the four identical tyres share one mesh with about half the original's vertices (about 89% fewer tyre triangles in total). Meshes welded, deduplicated, quantized and compressed with meshopt.</li>
      <li>On the earlier blueprint home page: drawn as hand-drawn style lines, the near-side front and rear door panels cut out of the body so they can open, the wheels turned, and the car shaded with this site's own materials and lights.</li>
      <li>The static drawing (<a href="/img/ocean-blueprint.svg">ocean-blueprint.svg</a>) is a side view projected from the model.</li>
    </ul>
    <p>Neither the model's author nor Fisker Inc. made or endorses this website. No Fisker logos, wordmarks or photos are used.</p>

    <h2 id="kicad">Part models on the Inside Driftwood Harbor page</h2>
    <p>Most of the electronic part models on <a href="/inside">Inside Driftwood Harbor</a> come from the <a href="https://www.kicad.org/libraries/license/" rel="noopener">KiCad libraries</a>, licensed CC BY-SA 4.0 with an exception for use in designs. The boards themselves are Ocean Live designs.</p>

    <h2 id="three">three.js</h2>
    <p>3D rendering by <a href="https://threejs.org/" rel="noopener">three.js</a> 0.186.1, including its GLTFLoader, meshopt decoder, RoomEnvironment and post-processing add-ons. Copyright 2010-2026 three.js authors. <a href="/vendor/three/LICENSE">MIT licence</a>.</p>

    <h2 id="gsap">GSAP</h2>
    <p>Scroll animation by <a href="https://gsap.com/" rel="noopener">GSAP</a> 3.15.0 and its ScrollTrigger plugin, copyright GreenSock, used unmodified under GSAP's <a href="https://gsap.com/standard-license" rel="noopener">Standard "No Charge" License</a> (<a href="/vendor/gsap/LICENSE.txt">notice</a>).</p>

    <h2 id="fonts">Fonts</h2>
    <p>The fonts are served from this site and licensed under the SIL Open Font License 1.1:</p>
    <ul>
      <li><strong>Sora</strong> (headings), copyright 2019 The Sora Project Authors. <a href="/fonts/OFL-sora.txt">Licence</a>.</li>
      <li><strong>Nunito Sans</strong> (text), copyright 2016 The Nunito Sans Project Authors. <a href="/fonts/OFL-nunitosans.txt">Licence</a>.</li>
    </ul>

    <h2 id="batterybuddy">BatteryBuddy</h2>
    <p><a href="https://github.com/DarrenHD23/BatteryBuddy" rel="noopener">BatteryBuddy</a> by DarrenHD23, MIT License: Driftwood's battery dashboard, changed to fit Driftwood. Copyright 2026 DarrenHD23.</p>

    <h2 id="app">Ocean Live</h2>
    <p>The Ocean Live apps, Driftwood and this website are open source under the MIT <a href="https://github.com/JusticeRox98577/Driftwood/blob/main/LICENSE" rel="noopener">LICENSE</a>, except the third-party works listed above, which stay under their own licences: the 3D model and everything drawn from it (models/ocean.glb and the blueprint drawing) under CC BY 4.0, three.js under MIT, GSAP under its Standard License, the fonts under the SIL Open Font License, and BatteryBuddy under its own MIT License. The email banner (<a href="/email/header.png">header.png</a>), the Driftwood beach scene, is Ocean Live's own drawing. Ocean Live is an independent, owner-made app, not affiliated with or endorsed by Fisker Inc.</p>
    </div>
  </div>
</article>`,
});

// ── News: the mailing list sign-up page ──
page({
  file: "news.html",
  title: "News by email · Ocean Live",
  description: "Get an email for new releases of the Ocean Live apps and Driftwood, and important fixes. A few emails a year, no ads, unsubscribe in one click.",
  canonical: "https://oceanlive.org/news",
  scripts: LIST_JS,
  body: `
${docHero("News", "Ocean Live news by email", "New releases of the Ocean Live apps and Driftwood, and important fixes, a few times a year.")}

<article class="doc">
  <div class="wrap narrow">
    <div class="sheet">
    ${listForm}

    <h2 id="what">What you get</h2>
    <ul>
      <li>An email for new releases of the Ocean Live apps and Driftwood, with what changed.</li>
      <li>An email when there's an important fix, for example one that affects your car's 12V battery or a security problem.</li>
      <li>Nothing else: no ads, and your address is never shared.</li>
    </ul>

    <h2 id="how">How it works</h2>
    <ul>
      <li>After you sign up, we email you a link. You're only on the list once you open it and confirm. If you don't, your address is deleted after 7 days.</li>
      <li>Every email has an unsubscribe link. Unsubscribing deletes your address straight away.</li>
      <li>Details are in the <a href="/privacy#mailing-list">privacy policy</a>. Prefer not to sign up? The <a href="${REPO}/releases" rel="noopener">releases on GitHub</a> and the <a href="${REPO}/blob/main/CHANGELOG.md" rel="noopener">changelog</a> have the same news.</li>
    </ul>
    </div>
  </div>
</article>`,
});

// ── Mailing list: confirm (the link in the confirmation email: /list/confirm#t=<token>) ──
page({
  file: "list/confirm.html",
  title: "Confirm your subscription · Ocean Live",
  description: "Confirm that you want Ocean Live news by email.",
  noindex: true,
  scripts: LIST_JS,
  body: `
${docHero("Mailing list", "Confirm your subscription", "One more step: confirm that you want Ocean Live news by email.")}

<article class="doc">
  <div class="wrap narrow">
    <div class="sheet">
    <div class="list-action" data-list="confirm">
      <p class="list-status is-loading" role="status" aria-live="polite" tabindex="-1">Loading… If this stays, reload the page, or open the link in the email in another browser.</p>
      <button class="btn btn-primary" type="button" hidden>Confirm my subscription</button>
    </div>
    <p class="list-nojs">Confirming needs JavaScript. Turn it on for oceanlive.org and open the link in the email again.</p>
    <p class="file-meta">Didn't sign up? Close this page and you won't hear from us. Unconfirmed sign-ups are deleted after 7 days. <a href="/privacy#mailing-list">Privacy policy</a>.</p>
    </div>
  </div>
</article>`,
});

// ── Mailing list: unsubscribe (the link in every news email: /list/unsubscribe#t=<token>) ──
page({
  file: "list/unsubscribe.html",
  title: "Unsubscribe · Ocean Live",
  description: "Stop Ocean Live news emails and delete your address from the list.",
  noindex: true,
  scripts: LIST_JS,
  body: `
${docHero("Mailing list", "Unsubscribe", "Stop Ocean Live news emails. Your email address is deleted from the list.")}

<article class="doc">
  <div class="wrap narrow">
    <div class="sheet">
    <div class="list-action" data-list="unsubscribe">
      <p class="list-status is-loading" role="status" aria-live="polite" tabindex="-1">Loading… If this stays, use the Unsubscribe button in your mail app, or email <a href="mailto:justice@oceanlive.org">justice@oceanlive.org</a> and we'll remove you.</p>
      <button class="btn btn-primary" type="button" hidden>Unsubscribe</button>
    </div>
    <p class="list-nojs">Unsubscribing here needs JavaScript. Use the Unsubscribe button in your mail app instead, or email <a href="mailto:justice@oceanlive.org">justice@oceanlive.org</a> and we'll remove you.</p>
    <p class="file-meta">Changed your mind later? You can sign up again at <a href="/news">oceanlive.org/news</a>.</p>
    </div>
  </div>
</article>`,
});

// ── Fault codes: only what the owner guide says (data/ocean-codes.json), never the full code table ──
const cap = (s) => s[0].toUpperCase() + s.slice(1);
const example = CODES.codes.find((e) => e.codes.includes("B208896"));
const suffixKeys = Object.keys(CODES.suffixes).sort();
// "MCU_F / MCU_R", "WTC and BTC", "CMRR_FL/FR/RL/RR": link each id that has a module page.
const MODULE_IDS = new Set(scannedModules().map((m) => m.id));
const linkModules = (ids) => {
  const parts = ids.split(/(\s*\/\s*|\s+and\s+)/);
  const prefix = (parts[0].match(/^([A-Z0-9]+_)/) || [])[1] || "";
  return parts.map((p, i) => {
    if (i % 2) return esc(p);
    const id = MODULE_IDS.has(p) ? p : MODULE_IDS.has(prefix + p) ? prefix + p : null;
    return id ? `<a href="/modules/${moduleSlug(id)}">${esc(p)}</a>` : esc(p);
  }).join("");
};
page({
  file: "codes.html",
  title: "Fisker Ocean fault codes · Ocean Live",
  description: "How Fisker Ocean fault codes are built, the codes confirmed on real Ocean cars, the modules Ocean Live scans, and what to do about a code.",
  canonical: "https://oceanlive.org/codes",
  scripts: '<script type="module" src="/js/codes.js"></script>',
  body: `
${docHero("Fault codes", "Fisker Ocean fault codes", "How the codes are built, the ones confirmed on Ocean cars, and what to do about them.")}

<article class="doc">
  <div class="wrap narrow">
    <div class="sheet">
    <div class="callout sand">
      <p><strong>This is not a full code table.</strong> It lists only codes confirmed on real Ocean cars, and it is not a substitute for a qualified EV technician. When you scan in Ocean Live, the app also describes standard codes, and you can import your own description lists.</p>
    </div>

    <ul class="toc" aria-label="Sections">
      <li><a href="#built">How a code is built</a></li>
      <li><a href="#confirmed">Confirmed Ocean codes</a></li>
      <li><a href="#modules">Modules</a></li>
      <li><a href="#what-to-do">What to do</a></li>
    </ul>

    <h2 id="built">How a code is built</h2>
    <p>A code like <code>B208896</code> has three parts: a letter for the system, four characters for the base code, and two for the failure type. Some scan tools show only the first five characters, or put a dash before the failure type (<code>B2088-96</code>).</p>
    <ul>
      <li><code>B</code>: the system, here ${CODES.systems.B}</li>
      <li><code>2088</code>: the base code, which says what part or signal it is about</li>
      <li><code>96</code>: the failure type, here ${esc(CODES.suffixes["96"])}</li>
    </ul>
    ${example ? `<p>On the Ocean, <code>B208896</code> means: ${esc(example.meaning.toLowerCase())}.</p>` : ""}

    <h3 id="systems">The first letter</h3>
    <div class="table-wrap">
      <table>
        <thead><tr><th scope="col">Letter</th><th scope="col">System</th></tr></thead>
        <tbody>
${Object.entries(CODES.systems).map(([k, v]) => `          <tr><td><code>${esc(k)}</code></td><td>${esc(cap(v))}</td></tr>`).join("\n")}
        </tbody>
      </table>
    </div>

    <h3 id="suffixes">Common failure types (the last two characters)</h3>
    <div class="table-wrap">
      <table>
        <thead><tr><th scope="col">Ending</th><th scope="col">Usually means</th></tr></thead>
        <tbody>
${suffixKeys.map((k) => `          <tr><td><code>${esc(k)}</code></td><td>${esc(cap(CODES.suffixes[k]))}</td></tr>`).join("\n")}
        </tbody>
      </table>
    </div>

    <h3 id="states">Active, pending, stored</h3>
    <p>Ocean Live marks each code <strong>Active now</strong> (the fault is present now), <strong>Pending</strong>, <strong>Stored</strong> (it happened before) or <strong>Warning lamp</strong> (the module asked for a warning light).</p>

    <h2 id="confirmed">Codes confirmed on Ocean cars</h2>
    <p>These codes have been seen and confirmed on real Ocean cars. Search by code (paste one, with or without a dash) or by a word. Each code has its own page.</p>
    <form class="codes-search" role="search" hidden>
      <label class="codes-label" for="codes-q">Search the confirmed codes</label>
      <input class="codes-input" id="codes-q" type="search" autocomplete="off" autocapitalize="characters" spellcheck="false" enterkeyhint="search" placeholder="B208896 or steering">
      <p class="codes-status" role="status" aria-live="polite"></p>
    </form>
    <div class="table-wrap">
      <table class="codes-table">
        <thead><tr><th scope="col">Code</th><th scope="col">Meaning</th></tr></thead>
        <tbody>
${CODES.codes.map((e, i) => `          <tr data-i="${i}"><td>${e.codes.map((c) => `<a href="/codes/${codeSlug(c)}"><code>${esc(c)}</code></a>`).join(" ")}</td><td>${esc(e.meaning)}${e.note ? `<span class="code-note">${esc(e.note)}</span>` : ""}</td></tr>`).join("\n")}
        </tbody>
      </table>
    </div>
    <p>Many U-codes (lost communication, signal outdated, integrity check failed) appear after a module was asleep, the 12V dipped, or software was updated, and often clear and stay clear. Codes that come back right after clearing, or that come with a warning on the car's screen, point to a real problem.</p>

    <h2 id="modules">The modules Ocean Live scans</h2>
    <p><strong>Scan all modules</strong> reads stored codes from 39 modules. Their short names, as the app shows them (each has <a href="/modules">its own page</a>):</p>
    <ul class="modules-list">
${CODES.modules.map((m) => `      <li><strong>${linkModules(m.ids)}</strong>: ${esc(m.name)}</li>`).join("\n")}
    </ul>

    <h2 id="what-to-do">What to do about a code</h2>
    <ol>
      <li>Scan: open ${path("Faults", "Scan all modules")}. It takes about a minute. Tap <strong>Active now</strong> to see active codes first. <strong>New</strong> marks codes that weren't there in the last scan. Some lists may be incomplete; scanning again usually fills them in.</li>
      <li>Tap a code to see what it affects, possible causes and how it's fixed, when known.</li>
      <li>Tap <strong>Share report</strong> to keep a text report, or to send it to a shop. Do this before clearing anything.</li>
      <li>Not sure? Tap the round <strong>?</strong> at the top and ask "Any questions?". It can see the codes from your last scan (unless you turn off "Include my car's readings").</li>
    </ol>

    <h3 id="clearing">Clearing codes and restarting a module</h3>
    <p><strong>Clear codes</strong> (one module or every module) and <strong>Restart</strong> are the only things in Ocean Live that change anything in the car. Before you use them:</p>
    <ul>
      <li>The car is on and in Park, your foot is on the brake, the charging cable is unplugged and the climate is off.</li>
      <li>The app checks that the car is still and almost no power flows, and stops if that changes. Messages like "The car is moving. Park it first." mean a safety check stopped it.</li>
      <li>Restart is not offered for the brakes, steering, airbags, drive motors, gateway, battery management or driver assistance (its controller, camera and radars).</li>
      <li>Clearing erases the history a workshop would use, so share the report first. Clearing doesn't fix anything: codes for faults still present come back straight away. A restart is not a repair.</li>
    </ul>
    <div class="callout">
      <p>Airbag (ACU), brake (ESP, IBOOSTER), steering (EPS) and high-voltage (BMS, PDU, PIU, MCU) faults should go to a qualified EV shop. An insulation (isolation) fault is a safety issue: don't open anything.</p>
    </div>
    <p class="file-meta">This page is made from the <a href="${REPO}/blob/main/ask-proxy/knowledge/ocean-guide.md" rel="noopener">Ocean owner guide</a> that "Any questions?" answers from. More on using the app: <a href="/help">Help</a>. What the readings mean: <a href="/glossary">Glossary</a>. What owners have found: <a href="/community">Community notes</a>. Every page: <a href="/site-index">All pages</a>.</p>
    </div>
  </div>
</article>`,
});

// ── Help: how to use the app, from the owner guide (ask-proxy/knowledge/ocean-guide.md) and the FAQ ──
page({
  file: "help.html",
  title: "Help · Ocean Live",
  description: "How to use Ocean Live with your Fisker Ocean: the adapter you need, getting connected, each tab, the 12V watch, car screens and watches, your account, and what to do when something doesn't work.",
  canonical: "https://oceanlive.org/help",
  body: `
${docHero("Help", "Using Ocean Live", "Getting connected, what each tab does, the 12V watch, and what to do when something doesn't work.")}

<article class="doc">
  <div class="wrap narrow">
    <div class="sheet">
    <ul class="toc" aria-label="Sections">
      <li><a href="#need">What you need</a></li>
      <li><a href="#connect">Getting connected</a></li>
      <li><a href="#start-screen">The start screen</a></li>
      <li><a href="#tabs">The tabs</a></li>
      <li><a href="#readings">Readings</a></li>
      <li><a href="#sleep">12V and car sleep</a></li>
      <li><a href="#car-watch">Car screens and watches</a></li>
      <li><a href="#driftwood">Driftwood on the car's screen</a></li>
      <li><a href="#account">Your account</a></li>
      <li><a href="#privacy">Privacy</a></li>
      <li><a href="#trouble">Troubleshooting</a></li>
      <li><a href="#contact">Contact</a></li>
    </ul>

    <div class="callout">
      <p>More on the site: <a href="/glossary">Glossary of readings</a> · <a href="/codes">Fault codes</a> and <a href="/modules">the modules the app scans</a> · <a href="/community">Community notes from owners</a> · <a href="/calculators">Charging and 12V calculators</a> · <a href="/releases">Releases</a> · <a href="/driftwood-guide">Driftwood user guide</a> · <a href="/site-index">All pages</a>.</p>
    </div>

    <h2 id="need">What you need</h2>
    <ul>
      <li>A Bluetooth LE OBD adapter that speaks ELM327. The Vgate vLinker FD+ is the one most Ocean owners use; the OBDLink CX works too. Adapters that only do classic Bluetooth don't work on iPhone.</li>
      <li>Ocean Live on your phone: see <a href="/#download">Downloads</a>.</li>
    </ul>

    <h2 id="connect">Getting connected</h2>
    <ol>
      <li>Plug the adapter into the car's OBD port and turn the car on.</li>
      <li>Open Ocean Live. On the <strong>Live</strong> tab, tap <strong>Find adapter</strong> and pick your adapter.</li>
      <li>The app remembers it. Next time, tap <strong>Connect to</strong> and your adapter's name, or <strong>Choose a different adapter</strong>.</li>
    </ol>
    <p>In ${path("Settings", "Adapter")} you'll find <strong>Connect automatically when the app opens</strong> (on by default) and <strong>Forget saved adapter</strong>. The header shows the state: Connected, Connecting, Looking for adapters, Reconnecting or Not connected. In landscape, a <strong>Connect</strong> / <strong>Disconnect</strong> button sits at the top right.</p>

    <h2 id="start-screen">The start screen</h2>
    <p>From the next version, Ocean Live opens on a choice: <strong>OBD</strong> (the dashboard, battery, trips and fault codes through your adapter) or <strong>Driftwood Harbor</strong>. Back on Android, or Home on iPhone, returns to it. Everything on this page is under OBD.</p>
    <p>The next version also uses the Driftwood look: light by day and deep sea at night. It follows your phone's light or dark setting.</p>

    <h2 id="tabs">The tabs</h2>
    <p>The Android and iPhone apps have the same five tabs at the bottom (on Android in landscape they move to a strip on the left): Live, Battery, Trips, Faults and Settings. The round <strong>?</strong> at the top opens "Any questions?". It answers from the Ocean owner guide and a fault code table, and when a question needs it, it can also search the web and look at Ocean Live's public GitHub (issues, releases and files); answers that do may list their sources. Answers come from an AI and can be wrong: if one is offensive, harmful or wrong, tap <strong>Report</strong> on it (<strong>Report answer</strong> on iPhone), pick a reason and send it to the developer.</p>

    <h3 id="live">Live</h3>
    <ul>
      <li>The charge ring with state of charge and estimated range, the power going in or out, and whether the car is charging, DC fast charging, driving or parked.</li>
      <li>While charging, <strong>This charge</strong>: energy added, charging time, start time, peak power and the time to your charge alert level. While driving, <strong>This drive</strong>: distance, energy used, efficiency and time.</li>
      <li><strong>Battery</strong>: pack voltage, current, battery temperature, cell spread, odometer and 12V (tap the 12V tile for the 12V screen).</li>
      <li><strong>While parked</strong>: how much charge was lost since the app last saw the car.</li>
      <li>Range is estimated from your own recent drives and the usable capacity set in ${path("Settings", "Car")}.</li>
    </ul>

    <h3 id="battery">Battery</h3>
    <ul>
      <li><strong>Battery health</strong>: measured capacity, usable now and rated usable. The car doesn't report battery health; the app measures it from charging. Keep the app connected through a charge that adds at least 20%. Until then it shows "Not measured yet".</li>
      <li><strong>Parked drain</strong>: the average loss per day while parked.</li>
      <li><strong>Cells</strong>: highest, average and lowest cell voltage and the spread.</li>
      <li><strong>Temperatures</strong> and <strong>High voltage</strong>: battery and coolant temperatures, pack voltage, current, power and isolation resistance, plus the VIN and charging totals.</li>
      <li><strong>Share battery report</strong>: a one-page PDF of all of this and the latest fault scan, for a buyer or a shop. It uses what the app already has and doesn't read from the car.</li>
      <li><strong>See the 12V history</strong>: the 12V graph for 24 hours to 90 days, resting voltages, how often the car charged the 12V and the overnight drop. <strong>Share 12V data</strong> as CSV, a picture or a PDF.</li>
    </ul>

    <h3 id="trips">Trips</h3>
    <ul>
      <li>Filter <strong>All</strong>, <strong>Drives</strong> or <strong>Charges</strong>, with totals, regen and this month's charging and its cost.</li>
      <li>Tap a charge for its <strong>Charging curve</strong> (kW against %), average power, implied capacity and cost. Drives show distance, energy, efficiency and regen.</li>
      <li>Costs need your prices in ${path("Settings", "Charging cost")}. <strong>Export CSV</strong> saves the history. <strong>Clear history</strong> deletes everything, including the data for measuring battery capacity, and can't be undone; you can also delete single entries.</li>
      <li>Drives and charges only appear if the app was connected during them.</li>
    </ul>

    <h3 id="faults">Faults</h3>
    <p><strong>Scan all modules</strong> reads stored fault codes from 39 modules in about a minute. Tap a code for what it affects and how it's fixed, when known. <strong>Share report</strong> sends a text report and <strong>Past scans</strong> keeps earlier ones. ${path("Faults", "Module versions", "Read module versions")} lists each module's software version and part number, and changes nothing. How codes work, the codes confirmed on Ocean cars, and when clearing codes is safe: <a href="/codes">Fault codes</a>.</p>

    <h3 id="settings">Settings</h3>
    <ul>
      <li><strong>Car</strong>: your model and usable battery in kWh, used for range and charge time estimates.</li>
      <li><strong>Charging cost</strong>: currency symbol, home price and DC fast price per kWh.</li>
      <li><strong>Units and screen</strong>: miles, Fahrenheit, and keeping the screen on (on Android while driving or charging, on iPhone while connected).</li>
      <li><strong>Adapter</strong>: connect automatically, the saved adapter, and the 12V watch (see <a href="#sleep">12V and car sleep</a>).</li>
      <li><strong>Alerts</strong>: charge alerts (at a high level, at a low level, when charging stops) and <strong>Battery warnings</strong> (12V low, uneven cells, hot pack). They work while the app is connected, also in the background; 12V warnings while the car sleeps need the 12V watch. Your phone must allow notifications.</li>
      <li><strong>ABRP</strong>: to send live data to A Better Route Planner, paste the ABRP generic token (in ABRP: open the car, Live data, Generic) and a free telemetry API key from ABRP. Both are needed. <strong>Include phone location</strong> is optional. ABRP only gets data while the app is connected.</li>
      <li><strong>Advanced</strong>: <strong>Flip current sign</strong>, only if charging shows as using power on your car.</li>
    </ul>

    <h2 id="readings">What some readings mean</h2>
    <p>Each reading has its own page in the <a href="/glossary">glossary</a>.</p>
    <ul>
      <li><strong>Cell spread</strong> (highest minus lowest cell voltage): under 60 mV is normal. It widens near empty and full and under heavy load. A spread that keeps growing over weeks is worth a shop check.</li>
      <li><strong>Insulation (isolation) resistance</strong>: how well the high-voltage system is isolated from the car body. Very large values are normal. A value that falls sharply, or an isolation fault code, is a safety issue for a qualified shop: don't open anything.</li>
      <li><strong>Pack temperatures</strong>: a cold pack limits charging and regen; a hot pack limits power.</li>
      <li><strong>Power and current</strong> are positive while energy flows into the pack (charging, regen).</li>
    </ul>

    <h2 id="sleep">12V and car sleep</h2>
    <p>The Ocean's 12V battery runs its computers, locks and contactors. If it goes flat, the car can't start its high-voltage system. Every diagnostic request wakes modules on the car's network, and a car kept awake drains its 12V, so Ocean Live stops talking to the car as soon as it stops answering, and after 10 minutes parked with the app in the background (unless CarPlay or Android Auto is showing it). On Android it also stops after 30 minutes parked with the app open. It never sends keep-alive messages. Messages like "The car is asleep. Ocean Live stopped reading so it can sleep" are normal; opening the app connects again.</p>
    <p><strong>Watch 12V while the car sleeps</strong> (in ${path("Settings", "Adapter")}, off by default) asks only the adapter for its own supply voltage every 30 minutes (or 5 or 10), which puts nothing on the car's network, then disconnects so the adapter sleeps too. On iPhone, iOS only allows occasional background checks, so readings are less regular than on Android.</p>
    <ul>
      <li>12.4 V or more at rest (after the car has slept) is healthy.</li>
      <li>Under 12.4 V at rest means the 12V battery is weak or something draws power while parked. Under 12.0 V the car may not wake up.</li>
      <li>Over 13.2 V means the car is charging its 12V, which is normal while it's awake.</li>
      <li>A healthy car loses only a few hundredths of a volt a night.</li>
    </ul>
    <p>A plugged-in OBD adapter drains the 12V a little (a vLinker FD+ uses about 51 mA awake and 3 mA asleep, by Vgate's figures). If you park for weeks, unplug it. <strong>Keep the adapter connected</strong> is only for adapters that can't be woken over Bluetooth.</p>

    <h2 id="car-watch">Android Auto, CarPlay, watches and widgets</h2>
    <ul>
      <li><strong>Android Auto and CarPlay</strong> show live charge, power, the current charge or drive and the battery readings, updated every second. The phone app must be connected to the adapter.</li>
      <li><strong>Landscape and split screen</strong>: the charge ring on the left, readings and Connect on the right, made for running next to ABRP.</li>
      <li><strong>Wear OS and Apple Watch apps, and widgets</strong> only show what your phone already has; they never talk to the car. The Android widget and the iPhone Home and Lock Screen widgets show charge and range ("Tap to connect" opens the app).</li>
      <li>On iPhone (iOS 18 or later), a <strong>Live Activity</strong> shows charging progress on the Lock Screen and in the Dynamic Island.</li>
    </ul>

    <h2 id="driftwood">Driftwood on the car's screen?</h2>
    <p>Driftwood is a separate app from Ocean Live: the launcher for the Ocean's own centre screen, with navigation, music, the car's health and your apps in five spaces. It's free. See <a href="/driftwood">Get Driftwood</a>, the <a href="/driftwood-guide">Driftwood guide</a> for every space and setting, and <a href="/launcher">try it in your browser</a>. Something wrong with Driftwood? Use the <a href="/driftwood/report">Driftwood report form</a>.</p>
    <p>Want to plan a trip for the car from your phone? Open <a href="https://hardware.oceanlive.org/plan">hardware.oceanlive.org/plan</a> on any phone or computer; newer versions of the Ocean Live app have it built in too. Sign in with the same Ocean Live account as Driftwood. The <a href="/driftwood-guide#phone-trips">guide</a> has the steps.</p>

    <h2 id="account">Your account</h2>
    <p>From version 3.4, Ocean Live asks you to sign in once, with no password: with Google or a 6-digit code sent to your email, and on iPhone also with Sign in with Apple. The account keeps your "Any questions?" questions tied to you when you change phones. Your car data stays on your phone, and the app works offline after signing in.</p>
    <ul>
      <li>Rename or delete your account in ${path("Settings", "Account")}.</li>
      <li>${path("Settings", "Account")} also shows your balance of Ocean Live credit and any badges. When today's free questions are used up, further questions are paid from the balance, and the chat shows what each one cost and what's left. Pre-registered on Google Play or pre-ordered on the App Store? Sign in and the US$5 reward and Early supporter badge are added; see the <a href="/preregistration-terms">reward terms</a>.</li>
      <li>Without the app, sign in at <a href="${ACCOUNT}" rel="noopener">account.oceanlive.org</a> to see, rename or delete it.</li>
      <li>What deleting removes: <a href="/delete-account">Delete your Ocean Live account</a>.</li>
    </ul>

    <h2 id="privacy">Privacy</h2>
    <p>No ads, no tracking. What the app reads from your car stays on your phone. Data leaves it only when you sign in or manage your account, when you ask "Any questions?" (the chat shows exactly what's sent under <strong>Show what's sent</strong>; for web searches, words from your question can be sent on through Anthropic to a search provider), when the app claims a pre-registration or pre-order reward, when you plan a trip for your car, when you pair or use a Driftwood Harbor or Buoy, if you use the optional Security Access page (it sends your VIN), when you download Fisker's fault descriptions, or if you turn on ABRP yourself. Everything is in the <a href="/privacy">privacy policy</a>.</p>

    <h2 id="trouble">Troubleshooting</h2>
    <h3 id="cant-connect">Can't connect</h3>
    <ul>
      <li>Check that Bluetooth is on and Ocean Live has Bluetooth permission, the adapter is plugged in and lit, and the car is on (not asleep).</li>
      <li>Close other apps that may be holding the adapter, including other OBD apps, then tap <strong>Find adapter</strong> again.</li>
      <li>If Ocean Live can't reach the adapter, it has usually gone to sleep and switched its Bluetooth off. The Ocean powers the OBD port all the time, so nothing switches the adapter off and on. Press its button if it has one, or unplug it for a few seconds, then tap <strong>Connect</strong>.</li>
      <li>vLinker adapters need firmware 2.2.82 or newer to wake up on their own in an electric car. Vgate's firmware updater shows your version and updates it.</li>
      <li>A vLinker MC+ gets a new Bluetooth address each time it's plugged in, so pick it again in <strong>Find adapter</strong>. Newer versions of Ocean Live notice it nearby and ask before using it.</li>
      <li>If the adapter connects but doesn't answer, unplug it for a few seconds, plug it back in, then tap <strong>Connect</strong>.</li>
      <li>"This doesn't look like an OBD adapter" means a different Bluetooth device was picked.</li>
      <li>"The car has been parked for a while" (on iPhone: "The car has been parked for 10 minutes") is normal: the app stops on purpose so the 12V doesn't drain. Opening the app (or plugging in the car screen) connects again.</li>
    </ul>
    <h3 id="other-problems">Other messages</h3>
    <ul>
      <li>"The car is moving. Park it first.", "The car is charging. Unplug it first." or "Power is flowing into or out of the battery" mean a safety check stopped a clear or restart. See <a href="/codes#clearing">Clearing codes</a>.</li>
      <li>"Needs a security key Ocean Live doesn't have" means the app can't change that module.</li>
      <li>Battery health says "Not measured yet": keep the app connected through a charge that adds at least 20%.</li>
      <li>A drive or charge is missing: the app only records them while it's connected.</li>
      <li>Charging shows as using power: turn on <strong>Flip current sign</strong> in ${path("Settings", "Advanced")}.</li>
      <li>"Any questions?" or signing in doesn't work: check whether the Ocean Live server is up at <a href="https://status.oceanlive.org/" rel="noopener">status.oceanlive.org</a>.</li>
    </ul>
    <p>More guides are coming. Can't find what you need? Ask "Any questions?" in the app, or get in touch.</p>

    <h2 id="contact">Contact</h2>
    <p>Email <a href="mailto:justice@oceanlive.org">justice@oceanlive.org</a> or <a href="${REPO}/issues/new/choose" rel="noopener">open an issue on GitHub</a> (issues are public). Screenshots or photos from the car help a lot. For a security problem, <a href="${REPO}/security/advisories/new" rel="noopener">report a vulnerability</a> privately instead.</p>
    </div>
  </div>
</article>`,
});

// ── 404 ──
page({
  file: "404.html",
  title: "Page not found · Ocean Live",
  description: "This page doesn't exist on oceanlive.org.",
  noindex: true,
  body: `
<section class="beach doc-hero lost">
  ${BEACH_SUN}
  <div class="wrap">
    <div class="shell-panel">
      <h1 class="big">404</h1>
      <p class="note-hand">This page drifted out to sea.</p>
      <p>It may have moved, or the link is wrong. Looking for Nova? It is called Driftwood now.</p>
      <div class="btns">
        <a class="btn btn-primary" href="/">Back to Ocean Live</a>
        <a class="btn btn-ghost" href="/driftwood">Driftwood</a>
        <a class="btn btn-ghost" href="/driftwood-shell">Driftwood Shell key</a>
        <a class="btn btn-ghost" href="/site-index">All pages</a>
      </div>
    </div>
  </div>
  ${BEACH_WAVES}
</section>`,
});
