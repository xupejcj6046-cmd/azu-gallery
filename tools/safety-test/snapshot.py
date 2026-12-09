"""阿梓相簿 資料安全測試：替手機／模擬器上的測試資料夾拍「快照」，或比對兩份快照出報告。

快照：python -I snapshot.py snap <adb序號> <手機上的資料夾> <輸出.json>
  每個檔案記：SHA-256、大小、修改時間、EXIF 三個日期／時區、有沒有 GPS、圖片寬高、能不能解碼、是不是會動的圖。
  （檔案用 adb pull 拉到電腦暫存資料夾再讀；只讀，不改手機上的任何東西）
比對：python -I snapshot.py diff <前.json> <後.json> <報告.md> [規則.json]
  規則.json：{"檔名": "same" | "changed-keep-dates" | "gone" | "any"}，沒列的預設 "same"。
  "same"：雜湊、大小、修改時間都不能變。
  "changed-keep-dates"：內容可以變，但 EXIF 日期／時區、修改時間要一樣，而且要能解碼。
  新出現的檔案也列出來（例如副本），並檢查日期。
"""
import hashlib
import json
import os
import subprocess
import sys
import tempfile

from PIL import Image

DATE_TAGS = {0x9003: "DateTimeOriginal", 0x9004: "DateTimeDigitized", 0x9011: "OffsetTimeOriginal"}


def adb(serial, *args, binary=False):
    r = subprocess.run(["adb", "-s", serial, *args], capture_output=True)
    if r.returncode != 0:
        raise RuntimeError(r.stderr.decode("utf-8", "replace"))
    return r.stdout if binary else r.stdout.decode("utf-8", "replace")


def file_info(path):
    info = {"sha256": hashlib.sha256(open(path, "rb").read()).hexdigest(), "size": os.path.getsize(path)}
    try:
        with Image.open(path) as im:
            info["dims"] = list(im.size)
            info["frames"] = getattr(im, "n_frames", 1)
            info["format"] = im.format
            ex = im.getexif()
            ifd = ex.get_ifd(0x8769)
            info["exif_dates"] = {n: ifd.get(t) for t, n in DATE_TAGS.items()}
            info["gps"] = bool(ex.get_ifd(0x8825))
            info["orientation"] = ex.get(0x0112)
            im.load()
            info["decodes"] = True
    except Exception as e:
        info["decodes"] = False
        info["decode_error"] = type(e).__name__
    return info


def snap(serial, device_dir, out):
    listing = adb(serial, "shell", f"cd '{device_dir}' && for f in * .*; do [ -f \"$f\" ] && stat -c '%Y|%n' \"$f\"; done; true")
    files = {}
    tmp = tempfile.mkdtemp(prefix="azu_snap_")
    for line in listing.splitlines():
        if "|" not in line:
            continue
        mtime, name = line.split("|", 1)
        local = os.path.join(tmp, "f_" + hashlib.md5(name.encode()).hexdigest())
        # Windows 的 adb 會把單引號弄壞，改用雙引號，裡面的 \ " $ ` 前面加反斜線
        quoted = "".join("\\" + c if c in '\\"$`' else c for c in device_dir + "/" + name)
        data = adb(serial, "exec-out", f'cat "{quoted}"', binary=True)
        open(local, "wb").write(data)
        info = file_info(local)
        info["mtime"] = int(mtime)
        files[name] = info
    json.dump({"dir": device_dir, "files": files}, open(out, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    print(f"快照 {len(files)} 個檔案 → {out}")


def diff(before_p, after_p, report_p, rules_p=None):
    b = json.load(open(before_p, encoding="utf-8"))["files"]
    a = json.load(open(after_p, encoding="utf-8"))["files"]
    rules = json.load(open(rules_p, encoding="utf-8")) if rules_p else {}
    rows, bad = [], 0
    for name, old in b.items():
        rule = rules.get(name, "same")
        new = a.get(name)
        problems = []
        if new is None:
            if rule not in ("gone", "any"):
                problems.append("檔案不見了")
        elif rule == "same":
            for k in ("sha256", "size", "mtime"):
                if old.get(k) != new.get(k):
                    problems.append(f"{k} 變了")
        elif rule == "changed-keep-dates":
            if old.get("mtime") != new.get("mtime"):
                problems.append("修改時間變了")
            if old.get("exif_dates") and old.get("exif_dates") != new.get("exif_dates"):
                problems.append("EXIF 日期變了")
            if not new.get("decodes"):
                problems.append("打不開")
        elif rule == "gone" and new is not None:
            problems.append("應該不見卻還在")
        bad += bool(problems)
        state = "沒變" if new and new.get("sha256") == old.get("sha256") else ("不見" if new is None else "內容有變")
        rows.append(f"| {name} | {rule} | {state} | {'；'.join(problems) or 'OK'} |")
    for name, new in a.items():
        if name in b:
            continue
        problems = []
        if not new.get("decodes") and not name.endswith((".mp4", ".heic", ".avif")):
            problems.append("打不開")
        if name.endswith(".azusave.tmp"):
            problems.append("留下暫存檔")
        rows.append(f"| {name}（新檔） | — | 新增 mtime={new.get('mtime')} 日期={new.get('exif_dates')} | {'；'.join(problems) or 'OK'} |")
        bad += bool(problems)
    text = "| 檔案 | 規則 | 狀態 | 結果 |\n|---|---|---|---|\n" + "\n".join(rows) + f"\n\n**有問題：{bad} 項**\n"
    open(report_p, "w", encoding="utf-8").write(text)
    print(text)
    return bad


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    cmd = sys.argv[1]
    if cmd == "snap":
        snap(*sys.argv[2:5])
    elif cmd == "diff":
        sys.exit(1 if diff(*sys.argv[2:6]) else 0)
    elif cmd == "info":
        print(json.dumps(file_info(sys.argv[2]), ensure_ascii=False, indent=1))
