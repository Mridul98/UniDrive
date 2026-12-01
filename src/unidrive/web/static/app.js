"use strict";

// All user-controlled text is rendered with textContent, never innerHTML.
const TOKEN = document.querySelector('meta[name="ud-token"]').content;
const $ = (id) => document.getElementById(id);

const CATEGORIES = ["Images", "Videos", "Audio", "Documents", "Spreadsheets",
  "Presentations", "Archives", "Code", "Other"];
const catVar = (c) => `var(--c-${(CATEGORIES.includes(c) ? c : "Other").toLowerCase()})`;

let cwd = "/";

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
document.querySelectorAll(".tabs button").forEach((b) => b.addEventListener("click", () => {
  document.querySelectorAll(".tabs button").forEach((x) =>
    x.setAttribute("aria-selected", String(x === b)));
  $("view-files").hidden = b.dataset.view !== "files";
  $("view-storage").hidden = b.dataset.view !== "storage";
  history.replaceState(null, "", b.dataset.view === "storage" ? "#storage" : "#");
  if (b.dataset.view === "storage") loadUsage(true); else loadFiles();
}));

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
        ...(e.is_dir ? [el("span", { class: "muted", text: "—" })]
          : e.locations.map((l) => el("span", { class: "chip", text: l, title: l }))));
      const acts = el("div", { class: "row-actions" });
      if (!e.is_dir) acts.append(el("button", { class: "icon-btn", text: "Download",
        onclick: () => download(e) }));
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
    $("empty").hidden = rows.length > 0;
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
      state.textContent = "Saved to " + res.locations.join(" + ");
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
    if (d.status !== "ok") badges.push(el("span", { class: "badge warn", text: "⚠ " + d.status }));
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
  }) : [el("p", { class: "muted", text: "No drives connected. Run `unidrive account add-google`." })]));
}

// ------------------------------------------------------------------ boot
if (location.hash === "#storage") document.querySelector('.tabs [data-view="storage"]').click();
else loadFiles();
loadUsage();
