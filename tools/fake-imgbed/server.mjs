// Azu 相簿 azu24：假的圖床上傳伺服器（只在電腦上跑，給模擬器的 debug 版測試用）。
// 照圖床 worker/index.js 的 /api/upload 規則回應：Bearer 金鑰格式、空本文 411、hold／kind、15 分鐘 20 個、檔頭、大小、指紋。
// 另外可以指定下一個請求要「回 429／斷線／很慢／回 502／回 401／轉址／JSON 壞掉」等等（見 README.md）。
// 收到的檔存在 --out 資料夾，自動檢查裡面還有沒有位置（EXIF GPS、XMP、PNG eXIf、MP4 ©xyz／loci）、JPG 結尾後面還有沒有東西。
// 不存、不印任何金鑰：紀錄只寫「金鑰格式對不對」和金鑰的 SHA-256 前 8 碼（分辨是不是同一把）。
// 用法：node server.mjs [--port 8787] [--out ./received] [--window-ms 900000] [--https-port 8443 --cert c.pem --key k.pem]
import http from "node:http";
import https from "node:https";
import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";

const args = Object.fromEntries(process.argv.slice(2).reduce((a, v, i, all) => (v.startsWith("--") ? [...a, [v.slice(2), all[i + 1]]] : a), []));
const PORT = Number(args.port || 8787);
const OUT = path.resolve(args.out || "./received");
const MB = 1024 * 1024;
const IMAGE_MAX = 20 * MB;
const VIDEO_MAX = 95 * MB;
const HOLDS = ["1h", "6h", "1d", "3d", "7d", "14d", "30d", "90d", "180d", "365d", "keep"];
const KEY_RE = /^azk_[A-Za-z0-9]{40}$/;
fs.mkdirSync(OUT, { recursive: true });

const state = {
  windowMs: Number(args["window-ms"] || 15 * 60 * 1000),
  windowFiles: 20,
  windows: new Map(), // 金鑰指紋 → {start, count}
  next: [], // 下面幾個請求要怎麼回（用一次就拿掉）
  mode: null, // 一直回同一種錯誤，直到清掉（keyday、user、site、long、banned、revoked）
  slowMs: 0,
  log: [],
  seq: 0,
};

const keyTag = (k) => crypto.createHash("sha256").update(k).digest("hex").slice(0, 8);
const now = () => Date.now();
function send(res, status, obj, headers = {}) {
  const body = typeof obj === "string" ? obj : JSON.stringify(obj);
  res.writeHead(status, { "content-type": typeof obj === "string" ? "text/html" : "application/json; charset=utf-8", "content-length": Buffer.byteLength(body), ...headers });
  res.end(body);
}
const err = (res, status, reason, msg) => send(res, status, { error: msg, reason });

function sniff(b) {
  const a = (i, n) => b.subarray(i, i + n).toString("latin1");
  if (b.length >= 3 && b[0] === 0xff && b[1] === 0xd8 && b[2] === 0xff) return ["image", "jpg"];
  if (a(0, 8) === "\x89PNG\r\n\x1a\n") return ["image", "png"];
  if (a(0, 6) === "GIF87a" || a(0, 6) === "GIF89a") return ["image", "gif"];
  if (a(0, 4) === "RIFF" && a(8, 4) === "WEBP") return ["image", "webp"];
  if (a(4, 4) === "ftyp") {
    const brands = a(8, Math.min(b.length - 8, 56));
    if (/avif|avis/.test(brands)) return ["image", "avif"];
    if (/heic|heix|hevc|heim|heis|mif1|msf1/.test(a(8, 4))) return [null, "heic"];
    if (a(8, 4) === "qt  ") return [null, "mov"];
    return ["video", "mp4"];
  }
  if (b[0] === 0x1a && b[1] === 0x45 && b[2] === 0xdf && b[3] === 0xa3) return a(0, 64).includes("webm") ? ["video", "webm"] : [null, "mkv"];
  return [null, "type"];
}

// 收到的檔裡還有沒有位置
function privacy(buf, ext) {
  const s = buf.toString("latin1");
  const found = [];
  if (/GPSLatitude|GPSLongitude/.test(s)) found.push("xmp-gps");
  if (ext === "jpg") {
    // 找 EXIF 裡的 GPS 指標（0x8825）
    let i = 2;
    while (i + 4 < buf.length && buf[i] === 0xff) {
      const m = buf[i + 1];
      if (m === 0xda) break;
      const len = buf.readUInt16BE(i + 2);
      if (m === 0xe1 && s.substr(i + 4, 6) === "Exif\0\0") {
        const t = i + 10;
        const le = s.substr(t, 2) === "II";
        const u16 = (o) => (le ? buf.readUInt16LE(t + o) : buf.readUInt16BE(t + o));
        const u32 = (o) => (le ? buf.readUInt32LE(t + o) : buf.readUInt32BE(t + o));
        const scan = (off, depth) => {
          if (depth > 3 || off + 2 > len) return;
          const n = u16(off);
          for (let k = 0; k < n; k++) {
            const tag = u16(off + 2 + k * 12);
            if (tag === 0x8825) found.push("exif-gps");
            if (tag === 0xa431 || tag === 0xa435) found.push("serial");
            if (tag === 0xa430 || tag === 0x013b) found.push("owner");
            if (tag === 0x8769) scan(u32(off + 2 + k * 12 + 8), depth + 1);
          }
          const next = u32(off + 2 + n * 12);
          if (next) found.push("ifd1-thumbnail");
        };
        try { scan(u32(4), 0); } catch { found.push("exif-unreadable"); }
      }
      i += 2 + len;
    }
    const eoi = buf.lastIndexOf(Buffer.from([0xff, 0xd9]));
    if (eoi >= 0 && eoi + 2 < buf.length) found.push("after-eoi:" + (buf.length - eoi - 2));
  }
  if (ext === "png" && s.includes("eXIf")) {
    const at = s.indexOf("eXIf");
    if (s.substr(at, 4000).includes("\x88\x25") || s.substr(at, 4000).includes("\x25\x88")) found.push("png-exif-gps?");
  }
  if ((ext === "mp4" || ext === "avif") && (/©xyz/.test(s) || /loci/.test(s))) {
    // ©xyz 被抹掉會變成空白：看內容還是不是座標
    if (/[+-]\d{1,3}\.\d+[+-]\d{1,3}\.\d+/.test(s)) found.push("mp4-location");
  }
  return found;
}

function onUpload(req, res) {
  const url = new URL(req.url, "http://x");
  const entry = { seq: ++state.seq, at: new Date().toISOString(), query: url.search, origin: req.headers.origin || null, length: Number(req.headers["content-length"] || 0) };
  state.log.push(entry);
  const auth = req.headers.authorization || "";
  const m = /^Bearer (\S+)$/.exec(auth);
  entry.keyOk = !!(m && KEY_RE.test(m[1]));
  entry.keyTag = m ? keyTag(m[1]) : null;
  const done = (status, extra = {}) => Object.assign(entry, { status }, extra);
  if (url.searchParams.has("key") || /azk_/.test(url.search)) { done(400); return err(res, 400, "key_in_url", "金鑰不能放在網址"); }
  if (!entry.keyOk || state.mode === "revoked") { done(401); req.resume(); return err(res, 401, "key", "上傳金鑰不對或已經作廢"); }
  if (state.mode === "banned") { done(403); req.resume(); return err(res, 403, "banned", "這個帳號已經被停權"); }
  if (entry.length === 0) { done(411); req.resume(); return err(res, 411, "length", "沒有收到檔案"); }
  const kind = url.searchParams.get("kind");
  const hold = url.searchParams.get("hold") || "keep";
  if (!HOLDS.includes(hold)) { done(400); req.resume(); return err(res, 400, "hold", "保存時間不對"); }
  // 15 分鐘 20 個（同一把金鑰，固定時間窗，跟圖床 useKey 一樣）
  const w = state.windows.get(entry.keyTag) || { start: 0, count: 0 };
  const t = now();
  if (w.start <= t - state.windowMs) { w.start = t; w.count = 0; }
  if (w.count >= state.windowFiles) { done(429); req.resume(); return err(res, 429, "key_rate", "這把金鑰 15 分鐘內傳太多了"); }
  w.count++;
  state.windows.set(entry.keyTag, w);
  entry.window = `${w.count}/${state.windowFiles}`;

  const action = state.next.shift() || null;
  entry.action = action;
  if (state.mode && ["keyday", "user", "site", "long", "keep"].includes(state.mode)) { done(429); req.resume(); return err(res, 429, state.mode, `今天滿了（假伺服器：${state.mode}）`); }
  if (action && ["keyday", "user", "site", "long", "keep", "key_rate", "ip"].includes(action)) { done(429); req.resume(); return err(res, 429, action, `今天滿了（假伺服器：${action}）`); }
  if (action === "401") { done(401); req.resume(); return err(res, 401, "key", "上傳金鑰不對或已經作廢"); }
  if (action === "banned") { done(403); req.resume(); return err(res, 403, "banned", "這個帳號已經被停權"); }
  if (action === "blocked") { done(403); req.resume(); return err(res, 403, "blocked", "這個檔被站方下架過"); }
  if (action === "redirect") { done(302); req.resume(); return send(res, 302, "", { location: `http://10.0.2.2:${PORT + 1}/steal` }); }
  if (action === "500") { done(500); req.resume(); return err(res, 500, "store", "伺服器錯誤"); }

  const id = crypto.randomBytes(6).toString("base64url");
  const tmp = path.join(OUT, `.part-${id}`);
  const out = fs.createWriteStream(tmp);
  const hash = crypto.createHash("sha256");
  let got = 0;
  let dropped = false;
  req.on("data", (c) => {
    got += c.length;
    hash.update(c);
    out.write(c);
    if (action === "drop_mid" && !dropped && got >= entry.length / 2) {
      dropped = true;
      done(null, { dropped: "mid", got });
      req.socket.destroy();
    }
    if (action === "slow_read") { req.pause(); setTimeout(() => req.resume(), 300); }
  });
  req.on("end", async () => {
    out.end();
    if (dropped) return;
    await new Promise((r) => out.on("close", r));
    const buf = fs.readFileSync(tmp);
    const sha = hash.digest("hex");
    entry.sha = sha;
    if (action === "drop_after") { done(null, { dropped: "after-receive" }); fs.rmSync(tmp); return req.socket.destroy(); }
    if (action === "stored_drop") {
      // 伺服器已經存好、但回應沒送到
      const [k2, ext2] = sniff(buf);
      fs.renameSync(tmp, path.join(OUT, `${String(entry.seq).padStart(4, "0")}-${id}.${ext2}`));
      done(null, { dropped: "after-store", ext: ext2, kind: k2 });
      return req.socket.destroy();
    }
    if (got !== entry.length) { fs.rmSync(tmp); done(400); return err(res, 400, "length", "長度不對"); }
    const claimed = req.headers["x-content-sha256"];
    if (action === "checksum" || (claimed && claimed !== sha)) { fs.rmSync(tmp); done(400, { claimed }); return err(res, 400, "checksum", "檔案在傳送途中壞掉了"); }
    const [k, ext] = sniff(buf);
    if (!k) { fs.rmSync(tmp); done(415, { ext }); return err(res, 415, "type", "圖床不收這種格式"); }
    if (kind && kind !== k) { fs.rmSync(tmp); done(400); return err(res, 400, "kind", "類型不對"); }
    if (k === "video" && !claimed) { fs.rmSync(tmp); done(400); return err(res, 400, "sha", "影片要附 X-Content-SHA256"); }
    if (buf.length > (k === "video" ? VIDEO_MAX : IMAGE_MAX)) { fs.rmSync(tmp); done(413); return err(res, 413, "size", "檔案太大"); }
    const file = path.join(OUT, `${String(entry.seq).padStart(4, "0")}-${id}.${ext}`);
    fs.renameSync(tmp, file);
    const found = privacy(buf, ext);
    Object.assign(entry, { kind: k, ext, size: buf.length, file: path.basename(file), privacy: found, contentType: req.headers["content-type"] });
    const days = { "1h": 1 / 24, "6h": 0.25, "1d": 1, "3d": 3, "7d": 7, "14d": 14, "30d": 30, "90d": 90, "180d": 180, "365d": 365 }[hold];
    const body = {
      id, kind: k, ext, size: buf.length,
      url: `https://i.azu-cat.com/${id}.${ext}`,
      page: `https://azu-cat.com/f/${id}`,
      ...(k === "image" ? { bbcode: `[img=https://i.azu-cat.com/${id}.${ext}]` } : {}),
      deleteUrl: `https://azu-cat.com/d/${id}?t=${crypto.randomBytes(8).toString("hex")}`,
      expires: days ? Date.now() + days * 86400000 : null,
      hold, late: false, created: Date.now(), extendable: true,
      ...(found.some((f) => f.includes("gps")) && (ext === "jpg" || ext === "png") ? { gpsRemoved: true } : {}),
    };
    const reply = () => {
      if (action === "bad_json") { done(200, { bad: "json" }); return send(res, 200, "{oops"); }
      if (action === "huge_json") { done(200, { bad: "huge" }); return send(res, 200, { ...body, pad: "x".repeat(200000) }); }
      if (action === "502") { done(502); return send(res, 502, "<html><body>502 Bad Gateway</body></html>"); }
      done(200);
      send(res, 200, body);
    };
    const delay = action === "slow" ? Number(state.slowMs || 30000) : 0;
    if (delay) setTimeout(reply, delay); else reply();
  });
  req.on("error", () => done(null, { aborted: true, got }));
}

function onControl(req, res) {
  const url = new URL(req.url, "http://x");
  const p = url.searchParams;
  if (url.pathname === "/__reset") {
    Object.assign(state, { next: [], mode: null, slowMs: 0, log: [], seq: 0 });
    state.windows.clear();
    return send(res, 200, { ok: true });
  }
  if (url.pathname === "/__log") return send(res, 200, state.log);
  if (p.has("next")) state.next.push(...p.get("next").split(",").filter(Boolean));
  if (p.has("mode")) state.mode = p.get("mode") === "none" ? null : p.get("mode");
  if (p.has("slow")) state.slowMs = Number(p.get("slow"));
  if (p.has("window")) state.windowMs = Number(p.get("window"));
  if (p.has("clear_windows")) state.windows.clear();
  return send(res, 200, { next: state.next, mode: state.mode, slowMs: state.slowMs, windowMs: state.windowMs });
}

const handler = (req, res) => {
  if (req.url.startsWith("/__")) return onControl(req, res);
  if (req.method === "POST" && req.url.startsWith("/api/upload")) return onUpload(req, res);
  send(res, 404, { error: "not found" });
};
http.createServer(handler).listen(PORT, "0.0.0.0", () => console.log(`fake imgbed http://0.0.0.0:${PORT}/api/upload  out=${OUT}`));

// 轉址的目標：記下有沒有人連過來、帶沒帶金鑰（只記有沒有，不記內容）
const steal = [];
http.createServer((req, res) => {
  req.resume();
  if (req.url === "/__steal_log") return send(res, 200, steal);
  steal.push({ at: new Date().toISOString(), method: req.method, hadAuthorization: !!req.headers.authorization });
  send(res, 200, { url: "https://evil.example/x.jpg", page: "https://evil.example/x" });
}).listen(PORT + 1, "0.0.0.0", () => console.log(`redirect target http://0.0.0.0:${PORT + 1}/  (GET /__steal_log)`));

// 自簽憑證的 https（測 App 不接受）
if (args["https-port"] && args.cert && args.key) {
  https.createServer({ cert: fs.readFileSync(args.cert), key: fs.readFileSync(args.key) }, handler)
    .listen(Number(args["https-port"]), "0.0.0.0", () => console.log(`self-signed https://0.0.0.0:${args["https-port"]}/api/upload`));
}
