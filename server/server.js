const http = require("http");
const fs = require("fs");
const path = require("path");
const os = require("os");
const crypto = require("crypto");

const PORT = process.env.PORT || 3000;
const www = path.join(__dirname, "public");
const dataDir = path.join(__dirname, "data");
const dataFile = path.join(dataDir, "school.json");
const VERSION = "1.7.3";

function seedDb() {
  return {
    rev: 1,
    settings: {
      schoolName: "",
      logo: "",
      setupComplete: false,
      academicYear: "۱۴۰۵–۱۴۰۶",
      smsApiKey: "",
      smsLine: "",
      smsAdminMobile: "",
      vpsUrl: "",
      serverUrl: ""
    },
    users: [
      { id: "u1", username: "admin", password: "admin", name: "ادمین", role: "admin" },
      { id: "u-modir", username: "modir", password: "modir", name: "مدیر", role: "manager" },
      { id: "u-moaven", username: "moaven", password: "moaven", name: "معاون", role: "deputy" }
    ],
    grades: ["هفتم", "هشتم", "نهم", "دهم", "یازدهم", "دوازدهم"],
    classes: [],
    subjects: ["ریاضی", "فارسی", "علوم", "انگلیسی"],
    assignments: [],
    students: [],
    assessments: [],
    scores: [],
    attendance: [],
    marks: []
  };
}

function emptyStore() {
  return { db: seedDb(), tokens: {} };
}

function loadStore() {
  try {
    const raw = fs.readFileSync(dataFile, "utf8");
    const j = JSON.parse(raw);
    if (!j.db || !j.db.users) return emptyStore();
    if (!j.tokens) j.tokens = {};
    if (!j.db.rev) j.db.rev = 1;
    return j;
  } catch (e) {
    return emptyStore();
  }
}

function saveStore(store) {
  fs.mkdirSync(dataDir, { recursive: true });
  const tmp = dataFile + ".tmp";
  fs.writeFileSync(tmp, JSON.stringify(store));
  fs.renameSync(tmp, dataFile);
}

let chain = Promise.resolve();
function locked(fn) {
  const run = chain.then(fn, fn);
  chain = run.then(() => {}, () => {});
  return run;
}

function adminish(role) {
  return ["admin", "owner", "maker", "manager", "deputy"].indexOf(role) >= 0;
}

function publicDb(db, user) {
  const copy = JSON.parse(JSON.stringify(db));
  if (!adminish(user.role)) {
    copy.users = (copy.users || []).map((u) => {
      if (u.id === user.id || u.username === user.username) return u;
      const rest = Object.assign({}, u);
      delete rest.password;
      return rest;
    });
  }
  return copy;
}

function mergeById(serverArr, clientArr, role, key) {
  const a = Array.isArray(serverArr) ? serverArr : [];
  const b = Array.isArray(clientArr) ? clientArr : [];
  const map = new Map(a.filter((x) => x && x.id).map((x) => [x.id, x]));
  b.forEach((item) => {
    if (!item || !item.id) return;
    const prev = map.get(item.id) || {};
    if (key === "users" && !adminish(role)) {
      if (!map.has(item.id)) return;
      const merged = Object.assign({}, prev, item);
      merged.password = prev.password || item.password || "";
      if (prev.role) merged.role = prev.role;
      if (prev.username) merged.username = prev.username;
      map.set(item.id, merged);
      return;
    }
    const merged = Object.assign({}, prev, item);
    if (key === "users") merged.password = item.password || prev.password || "";
    map.set(item.id, merged);
  });
  if (adminish(role)) {
    const ids = new Set(b.filter((x) => x && x.id).map((x) => x.id));
    Array.from(map.keys()).forEach((id) => {
      if (!ids.has(id)) map.delete(id);
    });
  }
  return Array.from(map.values());
}

function mergeDb(serverDb, clientDb, role) {
  const out = JSON.parse(JSON.stringify(serverDb));
  const c = clientDb || {};
  ["users", "classes", "students", "assignments", "assessments", "scores", "attendance", "marks"].forEach((k) => {
    out[k] = mergeById(serverDb[k], c[k], role, k);
  });
  if (adminish(role)) {
    if (Array.isArray(c.grades)) out.grades = c.grades;
    if (Array.isArray(c.subjects)) out.subjects = c.subjects;
    out.settings = Object.assign({}, out.settings || {}, c.settings || {});
  }
  out.rev = (Number(serverDb.rev) || 0) + 1;
  return out;
}

function userPublic(u) {
  return { id: u.id, name: u.name, role: u.role, username: u.username };
}

function authUser(store, req) {
  const h = req.headers.authorization || req.headers.Authorization || "";
  const m = String(h).match(/^Bearer\s+(.+)$/i);
  if (!m) return null;
  const rec = store.tokens[m[1].trim()];
  if (!rec) return null;
  if (rec.exp && Date.now() > rec.exp) return null;
  const u = (store.db.users || []).find((x) => x.id === rec.userId);
  return u || null;
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let n = 0;
    req.on("data", (c) => {
      n += c.length;
      if (n > 25 * 1024 * 1024) {
        reject(new Error("big"));
        req.destroy();
        return;
      }
      chunks.push(c);
    });
    req.on("end", () => {
      const s = Buffer.concat(chunks).toString("utf8");
      if (!s) return resolve({});
      try { resolve(JSON.parse(s)); } catch (e) { reject(e); }
    });
    req.on("error", reject);
  });
}

function send(res, code, body, type) {
  const data = Buffer.isBuffer(body) ? body : Buffer.from(body);
  res.writeHead(code, {
    "Content-Type": type || "application/json; charset=utf-8",
    "Access-Control-Allow-Origin": "*",
    "Access-Control-Allow-Headers": "Content-Type, Authorization",
    "Access-Control-Allow-Methods": "GET, POST, PUT, OPTIONS",
    "Content-Length": data.length
  });
  res.end(data);
}

function sendJson(res, code, obj) {
  send(res, code, JSON.stringify(obj), "application/json; charset=utf-8");
}

function localIPs() {
  const nets = os.networkInterfaces();
  const out = [];
  Object.keys(nets).forEach((name) => {
    (nets[name] || []).forEach((n) => {
      if (n.family === "IPv4" && !n.internal) out.push(n.address);
    });
  });
  return out;
}

function statusHtml(ips) {
  const links = ips.map((ip) => {
    const url = "http://" + ip + ":" + PORT;
    return '<div class="linkbox"><a href="' + url + '/">' + url + "</a></div>";
  }).join("") || '<div class="linkbox"><a href="http://127.0.0.1:' + PORT + '/">http://127.0.0.1:' + PORT + "</a></div>";
  return `<!DOCTYPE html>
<html lang="fa" dir="rtl">
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width,initial-scale=1"/>
<meta name="theme-color" content="#5B2C8A"/>
<title>سرور</title>
<style>
body{margin:0;font-family:Tahoma,Arial,sans-serif;background:#f6f1fb;color:#1f1235;font-size:18px;line-height:1.55}
.hdr{background:#5B2C8A;color:#fff;padding:24px 16px;text-align:center}
.card{max-width:480px;margin:20px auto;background:#fff;border-radius:16px;padding:20px;border:1px solid #ebe0f5}
h2{color:#4a2470;margin:0 0 12px;font-size:16px}
.linkbox{background:#f6f1fb;border:1px solid #d9c7ec;border-radius:12px;padding:14px;margin:10px 0;direction:ltr;text-align:left;font-weight:700}
.linkbox a{color:#5B2C8A;text-decoration:none}
.btn{display:block;background:#5B2C8A;color:#fff;text-decoration:none;text-align:center;padding:14px;border-radius:12px;margin-top:12px;font-weight:700}
.muted{color:#6b7280;font-size:15px;line-height:1.6}
</style>
</head>
<body>
<div class="hdr"><h1 style="margin:0">مدیریت کلاس بشری</h1></div>
<div class="card">
  <h2>آدرس سرور برای اپ</h2>
  ${links}
  <div class="linkbox"><a href="http://127.0.0.1:${PORT}/">http://127.0.0.1:${PORT}</a></div>
  <a class="btn" href="/app">باز کردن برنامه</a>
</div>
<div class="card">
  <h2>معرفی</h2>
  <p class="muted">نسخه ۱.۷.۳</p>
  <p class="muted">سازنده: شرکت دانش‌بنیان کیهان سازه پارت</p>
  <p class="muted">پشتیبانی: <a href="tel:09157407617" dir="ltr" style="color:#5B2C8A;font-weight:700">۰۹۱۵۷۴۰۷۶۱۷</a></p>
</div>
</body>
</html>`;
}

const server = http.createServer((req, res) => {
  if (req.method === "OPTIONS") {
    res.writeHead(204, {
      "Access-Control-Allow-Origin": "*",
      "Access-Control-Allow-Headers": "Content-Type, Authorization",
      "Access-Control-Allow-Methods": "GET, POST, PUT, OPTIONS"
    });
    res.end();
    return;
  }
  const url = (req.url || "/").split("?")[0];
  if (url === "/api/health") {
    return sendJson(res, 200, { ok: true, version: VERSION });
  }
  if (url === "/api/login" && req.method === "POST") {
    return locked(async () => {
      let body = {};
      try { body = await readBody(req); } catch (e) { return sendJson(res, 400, { error: "بدنه نامعتبر است" }); }
      const store = loadStore();
      const un = String(body.username || "").trim();
      const pw = String(body.password || "");
      const u = (store.db.users || []).find((x) => x.username === un && x.password === pw);
      if (!u) return sendJson(res, 401, { error: "نام کاربری یا رمز اشتباه است" });
      const token = crypto.randomBytes(24).toString("hex");
      store.tokens[token] = { userId: u.id, exp: Date.now() + 30 * 24 * 3600 * 1000 };
      saveStore(store);
      return sendJson(res, 200, { ok: true, token: token, user: userPublic(u), db: publicDb(store.db, u) });
    }).catch((e) => sendJson(res, 500, { error: "خطای سرور" }));
  }
  if (url === "/api/state" && req.method === "GET") {
    return locked(async () => {
      const store = loadStore();
      const u = authUser(store, req);
      if (!u) return sendJson(res, 401, { error: "ورود لازم است" });
      return sendJson(res, 200, { ok: true, rev: store.db.rev || 1, db: publicDb(store.db, u) });
    }).catch(() => sendJson(res, 500, { error: "خطای سرور" }));
  }
  if (url === "/api/state" && req.method === "PUT") {
    return locked(async () => {
      let body = {};
      try { body = await readBody(req); } catch (e) { return sendJson(res, 400, { error: "بدنه نامعتبر است" }); }
      const store = loadStore();
      const u = authUser(store, req);
      if (!u) return sendJson(res, 401, { error: "ورود لازم است" });
      if (!body.db || typeof body.db !== "object") return sendJson(res, 400, { error: "داده نیست" });
      store.db = mergeDb(store.db, body.db, u.role);
      saveStore(store);
      return sendJson(res, 200, { ok: true, rev: store.db.rev, db: publicDb(store.db, u) });
    }).catch(() => sendJson(res, 500, { error: "خطای سرور" }));
  }
  if (url === "/api/school-config" && req.method === "GET") {
    const store = loadStore();
    return sendJson(res, 200, { vpsUrl: (store.db.settings && store.db.settings.vpsUrl) || "" });
  }
  if (url === "/api/school-config" && req.method === "POST") {
    return locked(async () => {
      let body = {};
      try { body = await readBody(req); } catch (e) { return sendJson(res, 400, { error: "بدنه نامعتبر است" }); }
      const store = loadStore();
      if (!store.db.settings) store.db.settings = {};
      store.db.settings.vpsUrl = String(body.vpsUrl || "").trim();
      store.db.rev = (Number(store.db.rev) || 0) + 1;
      saveStore(store);
      return sendJson(res, 200, { ok: true, vpsUrl: store.db.settings.vpsUrl });
    }).catch(() => sendJson(res, 500, { error: "خطای سرور" }));
  }
  if (url === "/" || url === "/status") {
    return send(res, 200, statusHtml(localIPs()), "text/html; charset=utf-8");
  }
  if (url === "/app" || url === "/app/") {
    const file = path.join(www, "index.html");
    if (fs.existsSync(file)) return send(res, 200, fs.readFileSync(file), "text/html; charset=utf-8");
    return send(res, 404, "app not found", "text/plain; charset=utf-8");
  }
  const safe = path.normalize(url).replace(/^(\.\.[/\\])+/, "");
  const fp = path.join(www, safe);
  if (fp.startsWith(www) && fs.existsSync(fp) && fs.statSync(fp).isFile()) {
    const ext = path.extname(fp).toLowerCase();
    const types = { ".html": "text/html; charset=utf-8", ".js": "application/javascript", ".css": "text/css", ".png": "image/png", ".jpg": "image/jpeg", ".svg": "image/svg+xml" };
    return send(res, 200, fs.readFileSync(fp), types[ext] || "application/octet-stream");
  }
  send(res, 404, "not found", "text/plain; charset=utf-8");
});

server.listen(PORT, "0.0.0.0", () => {
  const ips = localIPs();
  console.log("Boshra School Server " + VERSION);
  console.log("http://127.0.0.1:" + PORT + "/");
  ips.forEach((ip) => console.log("http://" + ip + ":" + PORT + "/"));
  try {
    const { exec } = require("child_process");
    const openUrl = "http://127.0.0.1:" + PORT + "/";
    if (process.platform === "win32") exec('start "" "' + openUrl + '"');
    else if (process.platform === "darwin") exec('open "' + openUrl + '"');
  } catch (e) {}
});
