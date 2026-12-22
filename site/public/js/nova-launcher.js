// /driftwood: version, size and SHA-256 of the Driftwood launcher from /downloads/nova/latest.json
// (written by site/tools/downloads.mjs, served by src/worker.js). When there is no release (404) the button
// is hidden and the page says the first release is on its way. When the details can't be loaded right now, the
// button stays: the APK's address is always the same.
(function () {
  var a = document.getElementById("nova-dl");
  var meta = document.getElementById("nova-meta");
  if (!a || !meta || !window.fetch) return;
  function notYet() {
    if (a.parentNode) a.parentNode.removeChild(a);
    meta.textContent = "The first release is on its way. Check back soon.";
  }
  function unknown() {
    meta.textContent += " Version details aren't available right now.";
  }
  var ctrl = "AbortController" in window ? new AbortController() : null;
  var timer = setTimeout(function () { if (ctrl) ctrl.abort(); }, 8000);
  fetch("/downloads/nova/latest.json", { cache: "no-cache", credentials: "same-origin", signal: ctrl ? ctrl.signal : undefined })
    .then(function (r) { if (r.status === 404) return null; if (!r.ok) throw new Error(r.status); return r.json(); })
    .then(function (rel) {
      clearTimeout(timer);
      if (!rel) return notYet();
      var f = rel.files && rel.files.nova;
      if (!f || f.path !== "/downloads/nova/OceanLive-Nova.apk" || !/^[0-9a-f]{64}$/.test(f.sha256) || !(f.size > 0)) return unknown();
      var version = typeof rel.short === "string" && /^\d+(\.\d+)+$/.test(rel.short) ? rel.short : "";
      var name = typeof f.name === "string" && /^[\w.-]+\.apk$/.test(f.name) ? f.name : "OceanLive-Nova.apk";
      a.setAttribute("download", name);
      a.textContent = "Download the Driftwood launcher" + (version ? " " + version : "");
      meta.textContent = name + " · " + (f.size / 1048576).toFixed(1) + " MB · signed with the official Ocean Live key · Android 11 or newer";
      var d = document.createElement("details");
      d.className = "file-hash";
      var s = document.createElement("summary");
      s.textContent = "SHA-256 " + f.sha256.slice(0, 12) + "…";
      var code = document.createElement("code");
      code.textContent = f.sha256;
      d.appendChild(s);
      d.appendChild(code);
      meta.insertAdjacentElement("afterend", d);
    })
    .catch(function () {
      clearTimeout(timer);
      unknown();
    });
})();
