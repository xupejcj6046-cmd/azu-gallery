// 本機圖床契約測試：開本機圖床（wrangler dev，本機假資料庫、假登入，不連正式站、不用正式金鑰），
// 現場登入假帳號、產生兩把本機金鑰（一把作廢），再跑 App 的 AzuImgbedContractTest（App 真的上傳程式）。
// 只「讀」圖床倉庫：import 它的 worker/testlib.mjs，不改它任何檔案；本機資料放在系統暫存資料夾。
//
// 用法（在相簿 App 的資料夾）：
//   node tools/imgbed-contract/run.mjs --imgbed <圖床倉庫資料夾> --files <測試圖資料夾> [--gradle-root <放 gradlew 的資料夾>]
// 測試圖資料夾要有：azu24_gps.jpg、MVIMG_azu24_motion.jpg、azu24_gps.png、azu24_gps.webp、azu24_plain.gif、azu24_gps.mp4
// （產生方式見 tools/fake-imgbed/README.md）。需要 JAVA_HOME、ANDROID_HOME。
import { spawnSync } from "node:child_process";
import { readFileSync, existsSync, mkdtempSync } from "node:fs";
import os from "node:os";
import path from "node:path";
import { pathToFileURL, fileURLToPath } from "node:url";

const arg = (name, def) => { const i = process.argv.indexOf("--" + name); return i > 0 ? process.argv[i + 1] : def; };
const imgbed = arg("imgbed");
const files = arg("files");
const gradleRoot = arg("gradle-root", path.resolve(fileURLToPath(new URL("../..", import.meta.url))));
const PORT = Number(arg("port", 8971)), MOCK = Number(arg("mock", 8979));
if (!imgbed || !files) { console.error("要給 --imgbed 和 --files"); process.exit(2); }

const lib = await import(pathToFileURL(path.join(imgbed, "worker", "testlib.mjs")).href);
const discord = lib.mockDiscord(MOCK);
console.log("開本機圖床中…");
// FILE_BASE=local：上傳後的網址由本機 /i/ 直接給檔，才拿得回來檢查
const dev = await lib.startDev({ port: PORT, vars: { ...discord.vars, FILE_BASE: "local" } });
const B = dev.base;
let failed = 0;
const tmp = mkdtempSync(path.join(os.tmpdir(), "azu-contract-"));
try {
  const cookie = await lib.login(B, "bob");
  const mk = async (name) => (await lib.postMine(B, "/api/keys/create", { name }, cookie));
  const k1 = await mk("相簿契約測試"), k2 = await mk("要作廢的");
  if (k1.status !== 200 || k2.status !== 200) throw new Error("產生本機金鑰失敗：" + k1.status + " " + k2.status);
  const rv = await lib.postMine(B, "/api/keys/revoke", { id: k2.j.id }, cookie);
  if (rv.status !== 200) throw new Error("作廢本機金鑰失敗：" + rv.status);
  const before = dev.sql("SELECT COUNT(*) n FROM files")[0].n;

  const out = path.join(tmp, "result.txt");
  const isWin = process.platform === "win32";
  const g = spawnSync(isWin ? "cmd.exe" : "./gradlew", [...(isWin ? ["/c", path.join(gradleRoot, "gradlew.bat")] : []), ":app:testFossDebugUnitTest", "--tests", "org.fossify.gallery.azu.AzuImgbedContractTest", "--rerun", "--no-daemon", "-q"], {
    cwd: gradleRoot, stdio: "inherit",
    // 金鑰只放在這個子程序的環境變數，不寫檔
    env: { ...process.env, AZU_CONTRACT_BASE: B, AZU_CONTRACT_KEY: k1.j.key, AZU_CONTRACT_REVOKED: k2.j.key, AZU_CONTRACT_FILES: files, AZU_CONTRACT_OUT: out },
  });
  lib.check("App 的契約測試（AzuImgbedContractTest）通過", g.status === 0, "gradle 結束碼 " + g.status);
  if (!existsSync(out)) throw new Error("契約測試沒有寫出結果（可能被略過）");
  const lines = readFileSync(out, "utf8").trim().split("\n");
  for (const l of lines) console.log("  " + l);

  // 伺服器收到、存起來的檔：再從本機 /i/ 抓回來，找位置、序號、擁有者
  const after = dev.sql("SELECT COUNT(*) n FROM files")[0].n;
  lib.check("伺服器多了 7 個檔（6 種格式＋1 天的那個；指紋不符、作廢金鑰的沒存）", after - before === 7, { before, after });
  const secrets = ["GPSLatitude", "GPSLongitude", "SN123456789", "LENS987654", "Owner Name", "MAKERSN", "AUDIO-SECRET", "+25.0330", "owner home address", "xmpmeta"];
  for (const l of lines.filter((x) => x.startsWith("upload "))) {
    const url = (l.match(/url=(\S+)/) || [])[1];
    const r = await fetch(url.startsWith("http") ? url : B + url);
    const buf = Buffer.from(await r.arrayBuffer());
    const hits = secrets.filter((s) => buf.includes(Buffer.from(s, "latin1")));
    lib.check(`抓回 ${l.split(" ")[1]}：${r.status}、${buf.length} 位元組、沒有位置／序號／擁有者`, r.status === 200 && buf.length > 0 && hits.length === 0, hits);
  }
  // 金鑰最後用時間有更新、作廢的那把沒有被用成功
  const keys = await (await fetch(B + "/api/keys", { headers: { Cookie: cookie } })).json();
  const list = keys.keys || keys;
  const used = Array.isArray(list) ? list.find((k) => k.id === k1.j.id) : null;
  lib.check("金鑰清單看得到「最後使用」時間", !!(used && used.lastUsed), used ? { lastUsed: used.lastUsed } : keys);
} catch (e) {
  console.error("出錯：" + e.message);
  failed = 1;
} finally {
  dev.stop();
  discord.close();
  // 本機資料庫（dev.persist）和結果檔留在系統暫存資料夾，不在這裡刪（wrangler 剛關時檔案還被鎖著）
  console.log("本機資料：" + dev.persist + "；結果檔：" + tmp);
}
const bad = lib.summary();
process.exit(bad || failed ? 1 : 0);
