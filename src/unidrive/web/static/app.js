"use strict";

// All user-controlled text is rendered with textContent, never innerHTML.
const TOKEN = document.querySelector('meta[name="ud-token"]').content;
const $ = (id) => document.getElementById(id);

const CATEGORIES = ["Images", "Videos", "Audio", "Documents", "Spreadsheets",
  "Presentations", "Archives", "Code", "Other"];
const catVar = (c) => `var(--c-${(CATEGORIES.includes(c) ? c : "Other").toLowerCase()})`;

let cwd = "/";
// Who is signed in. Local mode: the single owner, with every permission.
let ME = { mode: "local", email: null, role: "admin" };
let accountCount = null; // unknown until the first usage load
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

// ------------------------------------------------------------------ helpers
function el(tag, props = {}, ...kids) {
  const n = document.createElement(tag);
  for (const [k, v] of Object.entries(props)) {
    if (k === "class") n.className = v;
    else if (k === "text") n.textContent = v;
    else if (k === "style") Object.assign(n.style, v);
    else if (k.startsWith("on")) n.addEventListener(k.slice(2), v);
    else n.setAttribute(k, v);
  }
  for (const kid of kids) if (kid != null) n.append(kid);
  return n;
}

function fmtBytes(n) {
  if (n == null) return "—";
  if (!isFinite(n)) return "Unlimited";
  const u = ["B", "KB", "MB", "GB", "TB"];
  let i = 0;
  while (n >= 1024 && i < u.length - 1) { n /= 1024; i++; }
  return `${n >= 100 || i === 0 ? Math.round(n) : n.toFixed(1)} ${u[i]}`;
}
const fmtDate = (t) => new Date(t * 1000).toLocaleString(undefined,
  { dateStyle: "medium", timeStyle: "short" });
const joinPath = (dir, name) => (dir === "/" ? "" : dir) + "/" + name;

async function api(method, url, body) {
  const opts = { method, headers: { "X-UniDrive-Token": TOKEN } };
  if (body !== undefined) {
    opts.headers["Content-Type"] = "application/json";
    opts.body = JSON.stringify(body);
  }
  const res = await fetch(url, opts);
  // Only hosted and shared (LAN) sessions can expire; local mode never answers 401.
  if (res.status === 401) { location.assign("/"); throw new Error("Signed out"); }
  if (!res.ok) throw await apiError(res);
  return res.json();
}
async function apiError(res) {
  let msg = `Request failed (${res.status})`;
  try { const j = await res.json(); msg = j.error || j.detail || msg; } catch (_) { /* keep default */ }
  const e = new Error(typeof msg === "string" ? msg : "Invalid request");
  e.status = res.status;
  return e;
}

let toastTimer;
function toast(msg, isErr = false) {
  const t = $("toast");
  t.textContent = msg;
  t.className = "toast" + (isErr ? " err" : "");
  t.hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { t.hidden = true; }, isErr ? 6000 : 2500);
}

function ask({ title, message = "", value = null, ok = "OK", danger = false }) {
  const d = $("dialog"), input = $("dialog-input"), okBtn = $("dialog-ok");
  $("dialog-title").textContent = title;
  $("dialog-msg").textContent = message;
  $("dialog-msg").hidden = !message;
  input.hidden = value === null;
  input.value = value ?? "";
  okBtn.textContent = ok;
  okBtn.className = "btn " + (danger ? "danger" : "primary");
  d.returnValue = "";
  d.showModal();
  if (value !== null) {
    input.focus();
    const dot = input.value.lastIndexOf(".");
    input.setSelectionRange(0, dot > 0 ? dot : input.value.length);
  }
  return new Promise((resolve) => {
    d.addEventListener("close", () => {
      if (d.returnValue !== "ok") return resolve(null);
      resolve(value === null ? true : input.value.trim());
    }, { once: true });
  });
}

// Tooltip shared by the charts.
const tip = $("tooltip");
function bindTip(node, title, detail) {
  const show = (e) => {
    tip.replaceChildren(el("b", { text: title }), document.createTextNode(detail));
    tip.hidden = false;
    const x = Math.min(e.clientX + 14, window.innerWidth - tip.offsetWidth - 8);
    tip.style.left = x + "px";
    tip.style.top = (e.clientY + 14) + "px";
  };
  node.addEventListener("mousemove", show);
  node.addEventListener("mouseleave", () => { tip.hidden = true; });
}

// ------------------------------------------------------------------ tabs
const VIEWS = ["files", "storage", "accounts", "members"];
function showView(view) {
  document.querySelectorAll(".tabs button").forEach((x) =>
    x.setAttribute("aria-selected", String(x.dataset.view === view)));
  for (const v of VIEWS) $("view-" + v).hidden = v !== view;
  history.replaceState(null, "", view === "files" ? "#" : "#" + view);
  if (view === "storage") loadUsage(true);
  else if (view === "accounts") loadAccounts();
  else if (view === "members") loadMembers();
  else loadFiles();
}
document.querySelectorAll(".tabs button").forEach((b) =>
  b.addEventListener("click", () => showView(b.dataset.view)));

// ------------------------------------------------------------------ files
function renderCrumbs() {
  const parts = cwd.split("/").filter(Boolean);
  const nodes = [el("button", { text: "My UniDrive", onclick: () => go("/") })];
  parts.forEach((p, i) => {
    nodes.push(el("span", { class: "sep", text: "›", "aria-hidden": "true" }));
    nodes.push(el("button", { text: p, onclick: () => go("/" + parts.slice(0, i + 1).join("/")) }));
  });
  $("crumbs").replaceChildren(...nodes);
}

function fileIcon(e) {
  if (e.is_dir) return el("span", { class: "ficon dir", text: "▤", "aria-hidden": "true" });
  const ext = e.name.includes(".") ? e.name.split(".").pop().slice(0, 4).toUpperCase() : "FILE";
  return el("span", { class: "ficon", text: ext, style: { background: catVar(e.category) },
    "aria-hidden": "true" });
}

function go(path) { cwd = path; loadFiles(); }

function copyChips(e) {
  const chips = e.copies.map((holders) => {
    const text = holders.join(" + ");
    const title = holders.length > 1 ? `Split across ${holders.join(" and ")}` : `Full copy on ${text}`;
    return el("span", { class: "chip", text, title });
  });
  if (e.copies.length > 1) {
    chips.push(el("span", { class: "copies", text: `${e.copies.length} copies`,
      title: "If one account is unavailable, another copy is used" }));
  }
  return chips;
}

async function loadFiles() {
  renderCrumbs();
  try {
    const data = await api("GET", "/api/ls?path=" + encodeURIComponent(cwd));
    const rows = data.entries.map((e) => {
      const name = e.is_dir
        ? el("button", { class: "link", text: e.name, title: e.name, onclick: () => go(e.path) })
        : el("span", { class: "fname", text: e.name, title: e.name });
      const type = e.is_dir ? el("span", { class: "muted", text: "Folder" })
        : el("span", { class: "type-pill" },
          el("span", { class: "swatch", style: { background: catVar(e.category) } }),
          document.createTextNode(e.category || "Other"));
      const where = el("td", { class: "col-where" },
        ...(e.is_dir ? [el("span", { class: "muted", text: "—" })] : copyChips(e)));
      const acts = el("div", { class: "row-actions" });
      if (!e.is_dir) acts.append(
        el("button", { class: "icon-btn", text: "Download", onclick: () => download(e) }),
        ...(ME.mode === "lan" ? [] : [el("button", { class: "icon-btn", text: "Locations", title: "Choose which accounts keep this file",
          onclick: () => editLocations(e) })]));
      acts.append(
        el("button", { class: "icon-btn", text: "Rename", onclick: () => rename(e) }),
        el("button", { class: "icon-btn", text: "Move", onclick: () => move(e) }),
        el("button", { class: "icon-btn danger", text: "Delete", onclick: () => remove(e) }));
      return el("tr", {},
        el("td", {}, el("div", { class: "name-cell" }, fileIcon(e), name)),
        el("td", { class: "col-type" }, type),
        el("td", { class: "num col-size" }, document.createTextNode(fmtBytes(e.size))),
        where,
        el("td", { class: "col-mod muted", text: fmtDate(e.modified_at) }),
        el("td", {}, acts));
    });
    $("file-rows").replaceChildren(...rows);
    const noAccounts = rows.length === 0 && cwd === "/" && accountCount === 0;
    $("no-accounts").hidden = !noAccounts;
    $("empty").hidden = rows.length > 0 || noAccounts;
  } catch (err) {
    if (err.status === 404 && cwd !== "/") { cwd = "/"; return loadFiles(); }
    toast(err.message, true);
  }
}

async function download(e) {
  try {
    const res = await fetch("/api/download?path=" + encodeURIComponent(e.path),
      { headers: { "X-UniDrive-Token": TOKEN } });
    if (!res.ok) throw await apiError(res);
    const url = URL.createObjectURL(await res.blob());
    const a = el("a", { href: url, download: e.name });
    document.body.append(a); a.click(); a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 30000);
  } catch (err) { toast(err.message, true); }
}

async function rename(e) {
  const name = await ask({ title: "Rename", value: e.name, ok: "Rename" });
  if (!name || name === e.name) return;
  const parent = e.path.slice(0, e.path.lastIndexOf("/")) || "/";
  await mutate(() => api("POST", "/api/move", { src: e.path, dst: joinPath(parent, name) }),
    "Renamed");
}

async function move(e) {
  const dst = await ask({ title: `Move “${e.name}”`, message: "Destination folder (it must exist):",
    value: cwd, ok: "Move" });
  if (!dst) return;
  await mutate(() => api("POST", "/api/move", { src: e.path, dst }), "Moved");
}

async function remove(e) {
  const ok = await ask({ title: `Delete “${e.name}”?`, ok: "Delete", danger: true,
    message: e.is_dir ? "The folder and everything inside it will be permanently deleted from all drives."
      : "The file will be permanently deleted from all drives." });
  if (!ok) return;
  await mutate(() => api("POST", "/api/delete", { path: e.path, recursive: e.is_dir }), "Deleted");
}

async function mutate(fn, okMsg) {
  try { await fn(); toast(okMsg); } catch (err) { toast(err.message, true); }
  loadFiles(); loadUsage();
}

$("btn-mkdir").addEventListener("click", async () => {
  const name = await ask({ title: "New folder", value: "Untitled folder", ok: "Create" });
  if (name) await mutate(() => api("POST", "/api/mkdir", { path: joinPath(cwd, name) }), "Folder created");
});

// ------------------------------------------------------------------ uploads
function uploadOne(file, dir, overwrite, item) {
  return new Promise((resolve, reject) => {
    const fd = new FormData();
    fd.append("dir", dir);
    fd.append("overwrite", overwrite ? "true" : "false");
    fd.append("targets", (saveTo || []).join(","));
    fd.append("file", file, file.name);
    const xhr = new XMLHttpRequest();
    xhr.open("POST", "/api/upload");
    xhr.setRequestHeader("X-UniDrive-Token", TOKEN);
    xhr.upload.onprogress = (ev) => {
      if (!ev.lengthComputable) return;
      const pct = Math.round((ev.loaded / ev.total) * 100);
      item.bar.style.width = pct + "%";
      item.state.textContent = pct < 100 ? `${pct}%` : "Placing on drives…";
    };
    xhr.onload = () => {
      let body = {};
      try { body = JSON.parse(xhr.responseText); } catch (_) { /* non-JSON */ }
      if (xhr.status >= 200 && xhr.status < 300) resolve(body);
      else {
        const e = new Error(body.error || body.detail || `Upload failed (${xhr.status})`);
        e.status = xhr.status; reject(e);
      }
    };
    xhr.onerror = () => reject(new Error("Network error"));
    xhr.send(fd);
  });
}

async function uploadFiles(fileList) {
  const dir = cwd;
  for (const file of fileList) {
    const bar = el("div");
    const state = el("span", { class: "state muted", text: "Waiting…" });
    const li = el("li", {}, el("span", { text: file.name }), state, el("div", { class: "bar" }, bar));
    $("uploads").prepend(li);
    const item = { bar, state };
    try {
      let res;
      try { res = await uploadOne(file, dir, false, item); } catch (err) {
        if (err.status !== 409) throw err;
        const replace = await ask({ title: "Replace file?", ok: "Replace",
          message: `“${file.name}” already exists in this folder.` });
        if (!replace) { state.textContent = "Skipped"; bar.style.width = "0"; continue; }
        res = await uploadOne(file, dir, true, item);
      }
      bar.style.width = "100%";
      state.textContent = "Saved to " + res.copies.map((c) => c.join(" + ")).join(" and ");
      setTimeout(() => li.remove(), 6000);
    } catch (err) {
      li.classList.add("err");
      bar.style.width = "100%";
      state.textContent = err.message;
    }
    if (dir === cwd) loadFiles();
  }
  loadUsage();
}

$("file-input").addEventListener("change", (e) => {
  uploadFiles([...e.target.files]); e.target.value = "";
});
const dz = $("dropzone");
let dragDepth = 0;
dz.addEventListener("dragenter", (e) => { e.preventDefault(); dragDepth++; dz.classList.add("dragging"); });
dz.addEventListener("dragleave", () => { if (--dragDepth <= 0) { dragDepth = 0; dz.classList.remove("dragging"); } });
dz.addEventListener("dragover", (e) => e.preventDefault());
dz.addEventListener("drop", (e) => {
  e.preventDefault(); dragDepth = 0; dz.classList.remove("dragging");
  const files = [...e.dataTransfer.files];
  if (files.length) uploadFiles(files);
});

// ------------------------------------------------------------------ storage
function tile(k, v, s) {
  return el("div", { class: "tile" }, el("div", { class: "k", text: k }),
    el("div", { class: "v", text: v }), el("div", { class: "s", text: s || "" }));
}

async function loadUsage(full = false) {
  let u;
  try { u = await api("GET", "/api/usage"); } catch (err) {
    $("pool-text").textContent = "Storage unavailable";
    if (full) toast(err.message, true);
    return;
  }
  const p = u.pool;
  const unlimited = p.total == null;
  const firstLoad = accountCount === null;
  accountCount = u.drives.length;
  updateSaveToLabel(u.drives);
  if (firstLoad && !$("view-files").hidden) loadFiles();
  $("pool-text").textContent = u.drives.length === 0 ? "No drives connected"
    : unlimited ? `${fmtBytes(p.used)} used · unlimited`
      : `${fmtBytes(p.used)} of ${fmtBytes(p.total)} used · ${fmtBytes(p.free)} free across ${u.drives.length} drive${u.drives.length === 1 ? "" : "s"}`;
  $("pool-fill").style.width = unlimited || !p.total ? "0" : Math.min(100, (p.used / p.total) * 100) + "%";
  if ($("view-storage").hidden) return;

  const pct = !unlimited && p.total ? Math.round((p.used / p.total) * 100) : null;
  $("tiles").replaceChildren(
    tile("Combined capacity", unlimited ? "Unlimited" : fmtBytes(p.total), `${u.drives.length} drive(s) connected`),
    tile("Used", fmtBytes(p.used), pct != null ? `${pct}% of capacity (includes Gmail/Photos)` : ""),
    tile("Free", unlimited ? "Unlimited" : fmtBytes(p.free), "After safety reserve per drive"),
    tile("Files in UniDrive", u.files.toLocaleString(), fmtBytes(u.stored_bytes) + " stored"));

  // By type: horizontal bars, sorted by size, color fixed per type.
  const max = Math.max(1, ...u.by_type.map((r) => r.bytes));
  const bars = u.by_type.map((r) => {
    const row = el("div", { class: "hbar" },
      el("div", { class: "lbl" }, el("span", { class: "swatch", style: { background: catVar(r.category) } }),
        el("span", { text: r.category })),
      el("div", { class: "track" }, el("div", { class: "fill",
        style: { width: (r.bytes / max) * 100 + "%", background: catVar(r.category) } })),
      el("div", { class: "val", text: `${fmtBytes(r.bytes)} · ${r.files.toLocaleString()} file${r.files === 1 ? "" : "s"}` }));
    const share = u.stored_bytes ? Math.round((r.bytes / u.stored_bytes) * 100) : 0;
    bindTip(row, r.category, `${fmtBytes(r.bytes)} in ${r.files} files · ${share}% of UniDrive data`);
    return row;
  });
  $("by-type").replaceChildren(...(bars.length ? bars
    : [el("p", { class: "muted", text: "Nothing stored yet." })]));

  $("largest").replaceChildren(...(u.largest.length ? u.largest.map((f) => el("tr", {},
    el("td", { class: "path", text: f.path, title: f.path }),
    el("td", {}, el("span", { class: "type-pill" },
      el("span", { class: "swatch", style: { background: catVar(f.category) } }),
      document.createTextNode(f.category || "Other"))),
    el("td", { class: "num", text: fmtBytes(f.size) })))
    : [el("tr", {}, el("td", { class: "muted", colspan: "3", text: "No files yet." }))]));

  // Drives: stacked bar = UniDrive data by type + other account data (hatched) + free (track).
  const present = CATEGORIES.filter((c) => u.drives.some((d) => d.by_type[c]));
  $("drive-legend").replaceChildren(
    ...present.map((c) => el("span", {}, el("span", { class: "swatch", style: { background: catVar(c) } }),
      document.createTextNode(c))),
    el("span", {}, el("span", { class: "swatch seg-other-usage" }),
      document.createTextNode("Other data on the account (Gmail, Photos…)")),
    el("span", {}, el("span", { class: "swatch", style: { background: "var(--track)", border: "1px solid var(--axis)" } }),
      document.createTextNode("Free")));

  $("drives").replaceChildren(...(u.drives.length ? u.drives.map((d) => {
    const badges = [el("span", { class: "badge", text: d.kind === "gdrive" ? "Google Drive" : "Simulated" })];
    if (!d.enabled) badges.push(el("span", { class: "badge", text: "Paused" }));
    if (d.status !== "ok") badges.push(el("span", { class: "badge warn",
      text: d.status === "auth_expired" ? "⚠ Sign-in expired" : "⚠ Unreachable" }));
    const meta = d.total == null
      ? (d.used == null ? "Usage unavailable" : `${fmtBytes(d.used)} used · unlimited`)
      : `${fmtBytes(d.used)} of ${fmtBytes(d.total)} used · ${fmtBytes(d.free)} free for UniDrive`;
    const stack = el("div", { class: "stack", role: "img",
      "aria-label": `${d.label}: ${meta}` });
    if (d.total) {
      for (const c of CATEGORIES) {
        const b = d.by_type[c];
        if (!b) continue;
        const seg = el("div", { style: { width: (b / d.total) * 100 + "%", background: catVar(c) } });
        bindTip(seg, `${c} on ${d.label}`, fmtBytes(b));
        stack.append(seg);
      }
      const other = Math.max(0, d.used - d.unidrive_bytes);
      if (other > 0) {
        const seg = el("div", { class: "seg-other-usage", style: { width: (other / d.total) * 100 + "%" } });
        bindTip(seg, "Other data on this account", fmtBytes(other) + " (not managed by UniDrive)");
        stack.append(seg);
      }
    }
    return el("div", { class: "drive" },
      el("div", { class: "drive-head" },
        el("div", { class: "drive-name" }, el("span", { text: d.label }), ...badges),
        el("div", { class: "drive-meta", text: meta })),
      stack);
  }) : [el("p", { class: "muted", text: "No accounts connected yet. Open the Accounts tab to connect one." })]));
}

// ------------------------------------------------------------------ placement
// null = automatic; otherwise the account ids that get a full copy of each new upload.
let saveTo = null;
try { saveTo = JSON.parse(localStorage.getItem("unidrive.saveTo") || "null"); } catch (_) { saveTo = null; }

async function fetchAccounts() {
  const data = await api("GET", "/api/accounts");
  return data.accounts;
}

function updateSaveToLabel(accounts) {
  if (saveTo && accounts) {
    const known = new Set(accounts.filter((a) => a.enabled).map((a) => a.id));
    saveTo = saveTo.filter((id) => known.has(id));
    if (saveTo.length === 0) saveTo = null;
  }
  const byId = Object.fromEntries((accounts || []).map((a) => [a.id, a.label]));
  $("saveto-label").textContent = !saveTo ? "Automatic"
    : saveTo.length === 1 ? (byId[saveTo[0]] || "1 account") : `${saveTo.length} accounts (copies)`;
  try { localStorage.setItem("unidrive.saveTo", JSON.stringify(saveTo)); } catch (_) { /* optional */ }
}

// Opens the placement dialog. Resolves to null (cancelled), "auto", or a list of account ids.
function choosePlacement({ title, message = "", accounts, selected, allowAuto, need = 0, note = "" }) {
  const d = $("place-dialog"), list = $("place-list");
  $("place-title").textContent = title;
  $("place-msg").textContent = message;
  $("place-msg").hidden = !message;
  $("place-auto-row").hidden = !allowAuto;
  $("place-pick-row").hidden = !allowAuto;
  list.classList.toggle("flush", !allowAuto);
  const pick = !allowAuto || selected !== null;
  $("place-auto").checked = !pick;
  $("place-pick").checked = pick;

  const boxes = accounts.map((a) => {
    const usable = a.enabled && a.status === "ok";
    const fits = a.free == null || a.free >= need || (selected || []).includes(a.id);
    const box = el("input", { type: "checkbox", value: a.id });
    box.checked = (selected || []).includes(a.id);
    box.disabled = !usable && !box.checked;
    const why = !a.enabled ? "paused" : a.status !== "ok" ? "unavailable"
      : a.free == null ? "unlimited" : `${fmtBytes(a.free)} free` + (fits ? "" : " · too small");
    const row = el("label", { class: usable ? "" : "disabled" }, box,
      el("span", { class: "acct-name", text: a.label, title: a.label }),
      el("span", { class: "free", text: why }));
    return box;
  });
  list.replaceChildren(...boxes.map((b) => b.parentNode));

  const refresh = () => {
    const isPick = $("place-pick").checked;
    list.classList.toggle("off", !isPick);
    const n = boxes.filter((b) => b.checked).length;
    const noteEl = $("place-note");
    if (isPick && n === 0) { noteEl.textContent = "Tick at least one account."; noteEl.className = "place-note warn"; }
    else if (isPick && n > 1) { noteEl.textContent = `${n} full copies will be kept${need ? ` (uses ${fmtBytes(need * n)} in total)` : ""}.`; noteEl.className = "place-note muted"; }
    else { noteEl.textContent = note; noteEl.className = "place-note muted"; }
    $("place-ok").disabled = isPick && n === 0;
  };
  for (const b of boxes) b.addEventListener("change", refresh);
  $("place-auto").onchange = refresh;
  $("place-pick").onchange = refresh;
  refresh();

  d.returnValue = "";
  d.showModal();
  return new Promise((resolve) => {
    d.addEventListener("close", () => {
      if (d.returnValue !== "ok") return resolve(null);
      if (!$("place-pick").checked) return resolve("auto");
      resolve(boxes.filter((b) => b.checked).map((b) => b.value));
    }, { once: true });
  });
}

$("btn-saveto").addEventListener("click", async () => {
  let accounts;
  try { accounts = await fetchAccounts(); } catch (err) { return toast(err.message, true); }
  if (accounts.length === 0) return showView("accounts");
  const choice = await choosePlacement({ title: "Where should new uploads go?", accounts,
    selected: saveTo, allowAuto: true });
  if (choice === null) return;
  saveTo = choice === "auto" ? null : choice;
  updateSaveToLabel(accounts);
  toast(saveTo ? "New uploads will be saved to the chosen account(s)" : "New uploads are placed automatically");
});

async function editLocations(e) {
  let accounts;
  try { accounts = await fetchAccounts(); } catch (err) { return toast(err.message, true); }
  const byLabel = Object.fromEntries(accounts.map((a) => [a.label, a.id]));
  const whole = e.copies.filter((c) => c.length === 1).map((c) => byLabel[c[0]]).filter(Boolean);
  const split = e.copies.filter((c) => c.length > 1);
  const choice = await choosePlacement({
    title: `Where should “${e.name}” be kept?`, accounts, selected: whole, allowAuto: false,
    need: e.size,
    message: `${fmtBytes(e.size)} · tick an account to keep a full copy there, untick to remove its copy.`,
    note: split.length ? `Currently split across ${split[0].join(" + ")}. Saving stores a full copy on each ticked account instead.` : "",
  });
  if (!choice) return;
  const same = !split.length && choice.length === whole.length && choice.every((id) => whole.includes(id));
  if (same) return;
  await runFileJob(() => api("POST", "/api/locations", { path: e.path, account_ids: choice }),
    `Updated where “${e.name}” is kept`);
}

async function runFileJob(start, okMsg) {
  try {
    let job = await start();
    toast(job.message || "Working…");
    while (job.status === "running") {
      await sleep(1200);
      job = await api("GET", "/api/jobs/" + job.id);
      if (job.status === "running" && job.message) toast(job.message);
    }
    if (job.status === "done") toast(okMsg); else toast(job.message || "Something went wrong.", true);
  } catch (err) { toast(err.message, true); }
  loadFiles(); loadUsage();
}

// ------------------------------------------------------------------ accounts
$("btn-goto-accounts").addEventListener("click", () => showView("accounts"));



function showJob(text, isErr = false, cancellableId = null) {
  const j = $("job");
  j.hidden = !text;
  j.classList.toggle("err", isErr);
  $("job-text").textContent = text || "";
  const btn = $("btn-job-cancel");
  btn.hidden = !cancellableId;
  btn.dataset.job = cancellableId || "";
}

$("btn-job-cancel").addEventListener("click", async (e) => {
  const id = e.currentTarget.dataset.job;
  if (!id) return;
  e.currentTarget.disabled = true;
  try { await api("POST", `/api/jobs/${id}/cancel`); } catch (_) { /* poll will show status */ }
  e.currentTarget.disabled = false;
});

async function runJob(start, labels) {
  // Start a background task, then follow it until it finishes.
  $("btn-connect").disabled = true;
  try {
    let job = await start();
    showJob(labels.running, false, job.id);
    while (job.status === "running") {
      await sleep(1500);
      job = await api("GET", "/api/jobs/" + job.id);
      if (job.status === "running" && job.message) showJob(job.message, false, job.id);
    }
    if (job.status === "done") { showJob(""); toast(labels.done(job.result)); }
    else if (job.status === "cancelled") { showJob(""); toast(job.message || "Cancelled."); }
    else showJob(job.message || "Something went wrong.", true);
  } catch (err) {
    showJob(err.message, true);
  } finally {
    $("btn-connect").disabled = false;
    loadAccounts(); loadUsage();
  }
}

// Only ever navigate to Google's own sign-in page.
const GOOGLE_AUTH = "https://accounts.google.com/";

async function connect(accountId = null) {
  if (ME.mode === "hosted") {
    // Hosted: this tab goes to Google and comes back here when done.
    try {
      const r = await api("POST", "/api/accounts/google", { account_id: accountId });
      if (typeof r.redirect !== "string" || !r.redirect.startsWith(GOOGLE_AUTH)) throw new Error("Unexpected sign-in address.");
      location.assign(r.redirect);
    } catch (err) { toast(err.message, true); }
    return;
  }
  return runJob(
    () => api("POST", "/api/accounts/google", { account_id: accountId }),
    { running: "A Google sign-in tab has opened. Choose the account and approve access there…",
      done: (r) => `Connected ${r.label}` + (r.restored ? ` · restored ${r.restored} file(s)` : "") });
}

$("btn-connect").addEventListener("click", () => connect());

$("client-input").addEventListener("change", async (e) => {
  const file = e.target.files[0];
  e.target.value = "";
  if (!file) return;
  const fd = new FormData();
  fd.append("file", file, "client.json");
  try {
    const res = await fetch("/api/setup/client", { method: "POST", body: fd,
      headers: { "X-UniDrive-Token": TOKEN } });
    if (!res.ok) throw await apiError(res);
    toast("Google sign-in is set up. Now connect your accounts.");
  } catch (err) { toast(err.message, true); }
  loadAccounts();
});

function statusOf(a) {
  if (!a.enabled) return el("span", { class: "status paused", text: "⏸ Paused" });
  if (a.status === "ok") return el("span", { class: "status ok", text: "✓ Connected" });
  if (a.status === "auth_expired") return el("span", { class: "status bad", text: "⚠ Sign-in expired" });
  return el("span", { class: "status bad", text: "⚠ " + (a.message || "Unreachable") });
}

async function removeAccount(a) {
  // Disconnect only: nothing is moved, and nothing is deleted from the Google account.
  let message = "UniDrive will stop using this account. Nothing in the account is changed.";
  if (a.files > 0) {
    const n = (x) => `${x} file${x === 1 ? "" : "s"}`;
    message = `${n(a.files)} stored here will stay in the account; nothing is deleted. `;
    message += a.only_here > 0
      ? `${n(a.only_here)} only stored here will disappear from UniDrive until you reconnect this account.`
      : "Every one of them has a copy on another account, so they stay available.";
  }
  const ok = await ask({ title: `Disconnect ${a.label}?`, message, ok: "Disconnect", danger: true });
  if (!ok) return;
  try {
    const r = await api("POST", `/api/accounts/${a.id}/remove`);
    toast(`Disconnected ${r.label}` + (r.unavailable ? ` · reconnect it to get ${r.unavailable} file(s) back` : ""));
  } catch (err) { toast(err.message, true); }
  loadAccounts(); loadUsage(); loadFiles();
}

async function setPaused(a, paused) {
  try {
    await api("POST", `/api/accounts/${a.id}/${paused ? "pause" : "resume"}`);
    toast(paused ? `Paused ${a.label}: no new files will go there` : `Resumed ${a.label}`);
  } catch (err) { toast(err.message, true); }
  loadAccounts(); loadUsage();
}

async function loadAccounts() {
  let data;
  try { data = await api("GET", "/api/accounts"); } catch (err) { toast(err.message, true); return; }
  $("setup").hidden = data.client_configured;
  $("accounts-hint").hidden = ME.mode === "hosted";
  $("accounts-panel").hidden = !data.client_configured && data.accounts.length === 0;
  const n = data.accounts.length, p = data.pool;
  $("accounts-sub").textContent = n === 0 ? "No accounts yet. Connect one to start using UniDrive."
    : `${n} account${n === 1 ? "" : "s"} · ${p.free == null ? "unlimited" : fmtBytes(p.free) + " free"} in total`;

  $("accounts").replaceChildren(...data.accounts.map((a) => {
    const actions = el("div", { class: "acct-actions" });
    if (!a.can_manage) {
      // Someone else's account: visible (it's part of the pool) but not changeable.
    } else if (a.kind === "gdrive" && a.status !== "ok") {
      actions.append(el("button", { class: "btn primary", text: "Reconnect", onclick: () => connect(a.id) }));
    } else if (a.kind === "gdrive") {
      actions.append(el("button", { class: "btn", text: "Reconnect", title: "Sign in again",
        onclick: () => connect(a.id) }));
    }
    if (a.can_manage) actions.append(
      el("button", { class: "btn", text: a.enabled ? "Pause" : "Resume",
        title: a.enabled ? "Stop putting new files on this account" : "Use this account again",
        onclick: () => setPaused(a, a.enabled) }),
      el("button", { class: "btn danger", text: "Disconnect", onclick: () => removeAccount(a) }));

    const meta = a.total == null
      ? (a.used == null ? (a.message || "Space unavailable") : `${fmtBytes(a.used)} used · unlimited`)
      : `${fmtBytes(a.used)} of ${fmtBytes(a.total)} used · ${fmtBytes(a.free)} free for UniDrive`;
    const files = `${a.files} file${a.files === 1 ? "" : "s"} (${fmtBytes(a.unidrive_bytes)}) in UniDrive`;
    const meter = el("div", { class: "acct-meter", role: "img", "aria-label": meta });
    if (a.total) {
      meter.append(
        el("div", { class: "uni", style: { width: (a.unidrive_bytes / a.total) * 100 + "%" } }),
        el("div", { class: "oth", style: { width: (Math.max(0, a.used - a.unidrive_bytes) / a.total) * 100 + "%" } }));
    }
    return el("div", { class: "acct" + (a.enabled ? "" : " paused") },
      el("div", { class: "avatar", text: (a.label[0] || "?").toUpperCase(), "aria-hidden": "true" }),
      el("div", { class: "acct-title" }, el("span", { class: "email", text: a.label, title: a.label }),
        el("span", { class: "badge", text: a.kind === "gdrive" ? "Google Drive" : "Simulated" }),
        statusOf(a),
        ME.mode === "hosted" && a.owner
          ? el("span", { class: "owner", text: a.owner === ME.email ? "added by you" : `added by ${a.owner}` })
          : null),
      actions,
      el("div", { class: "acct-meta", text: `${meta} · ${files}` }),
      meter);
  }));
}

// ------------------------------------------------------------------ members (hosted)
async function loadMembers() {
  let data;
  try { data = await api("GET", "/api/members"); } catch (err) { toast(err.message, true); return; }
  const admin = ME.role === "admin";
  $("invite-form").hidden = !admin;
  $("members").replaceChildren(...data.members.map((m) => {
    const actions = el("div", { class: "acct-actions" });
    if (admin && m.email !== ME.email && m.role !== "admin") {
      actions.append(el("button", { class: "btn danger", text: "Remove", onclick: () => removeMember(m) }));
    }
    return el("div", { class: "acct member" },
      el("div", { class: "avatar", text: (m.email[0] || "?").toUpperCase(), "aria-hidden": "true" }),
      el("div", { class: "acct-title" }, el("span", { class: "email", text: m.email, title: m.email }),
        el("span", { class: "badge", text: m.role === "admin" ? "Admin" : "Member" }),
        m.email === ME.email ? el("span", { class: "owner", text: "you" }) : null),
      actions,
      el("div", { class: "acct-meta", text: m.invited_by ? `Invited by ${m.invited_by}` : "Set up by the server" }));
  }));
}

$("invite-form").addEventListener("submit", async (e) => {
  e.preventDefault();
  const input = $("invite-email");
  try {
    const r = await api("POST", "/api/members", { email: input.value });
    input.value = "";
    toast(`Invited ${r.email}. They can now sign in with that Google account.`);
  } catch (err) { toast(err.message, true); }
  loadMembers();
});

async function removeMember(m) {
  let drives = [];
  try { drives = (await api("GET", "/api/accounts")).accounts.filter((a) => a.owner === m.email); } catch (_) { /* best effort */ }
  const onlyThere = drives.reduce((s, a) => s + (a.only_here || 0), 0);
  let message = `${m.email} will be signed out and can't sign in again unless re-invited.`;
  if (drives.length) {
    message += ` The ${drives.length} Google account(s) they added will be disconnected; nothing is deleted from them.`;
    if (onlyThere) message += ` ${onlyThere} file(s) stored only there will leave UniDrive.`;
  }
  if (!(await ask({ title: `Remove ${m.email}?`, message, ok: "Remove", danger: true }))) return;
  try {
    await api("POST", "/api/members/remove", { email: m.email });
    toast(`Removed ${m.email}`);
  } catch (err) { toast(err.message, true); }
  loadMembers(); loadUsage();
}

$("btn-signout").addEventListener("click", async () => {
  try { await api("POST", "/api/logout"); } catch (_) { /* signing out anyway */ }
  location.assign("/?m=signed_out");
});

// Messages passed back after returning from Google (fixed texts only).
function showReturnMessage() {
  const q = new URLSearchParams(location.search);
  const m = q.get("m");
  if (!m) return;
  const n = parseInt(q.get("n") || "0", 10) || 0;
  const texts = {
    connected: "Google account connected" + (n > 0 ? ` · restored ${n} file(s)` : ""),
    cancelled: "Connecting was cancelled.",
    failed: "Connecting that Google account didn't work. Please try again.",
    expired: "That sign-in took too long. Please try again.",
  };
  if (texts[m]) toast(texts[m], m !== "connected");
  history.replaceState(null, "", location.pathname + location.hash);
}

// ------------------------------------------------------------------ boot
(async () => {
  try { ME = await api("GET", "/api/me"); } catch (_) { /* keep local defaults */ }
  if (ME.mode === "hosted") {
    $("me").hidden = false;
    $("me-email").textContent = ME.email;
    $("tab-members").hidden = false;
  }
  if (ME.mode === "lan") {
    // Shared from a computer: files only. Accounts, keys and placement stay on that computer.
    $("me").hidden = false;
    $("me-email").textContent = "Shared from your computer";
    document.querySelector('[data-view="accounts"]').hidden = true;
    $("btn-saveto").hidden = true;
  }
  showReturnMessage();
  const startView = location.hash.slice(1);
  if (VIEWS.includes(startView) && startView !== "files" && (startView !== "members" || ME.mode === "hosted")) showView(startView);
  else loadFiles();
  loadUsage();
})();
