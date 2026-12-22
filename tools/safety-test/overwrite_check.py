"""阿梓相簿：編輯器「覆蓋原檔」實機／模擬器檢查（12/22 試用者回報「按覆蓋會變成沒有編輯過」「其他程式找不到」）。

python -I overwrite_check.py <序號> [套件名，預設 com.azucat.gallery.debug] [--keep 測完不刪測試資料夾，查問題用]

做的事（只碰自己新建的 /sdcard/Pictures/AzuOWCheck：資料夾已經存在就停下不做；做完只刪自己推進去的檔和空資料夾）：
1. 電腦上產生一張 1200×900 的測試 JPG（EXIF 三個日期 2019:05:01 10:00:00、時區 +08:00，檔案時間 2019-05-01 10:00 +08:00），推進去、請媒體庫收錄。
2. 用相簿看圖頁打開 → 編輯 → 水平翻轉 → 儲存 →「覆蓋原檔」。
3. 檢查：檔案內容是翻轉後的圖、大小不是 0、EXIF 拍攝日期和時區不變、檔案修改時間剛好多 1 秒（12/22 使用者同意的例外）；
   媒體庫查得到這個路徑（images 表）、大小跟檔案一樣、is_pending=0、datetaken 不變、date_modified 剛好多 1 秒。
4. 截一張看圖頁的圖（暫存資料夾 azu_overwrite_check/overwrite_check_<序號>.png），讓人眼確認畫面上是翻轉後的圖。
任何一項不對就印「失敗」，結束代碼 1。
"""
import hashlib
import io
import os
import subprocess
import sys
import tempfile
import time

from PIL import Image, ImageChops, ImageDraw, ImageStat

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import ui  # noqa: E402

DATE = "2019:05:01 10:00:00"
STAMP = 1556676000  # 2019-05-01 10:00 +08:00
FOLDER = "/sdcard/Pictures/AzuOWCheck"
NAME = "ow_check.jpg"


def adb(serial, *args, binary=False):
    out = subprocess.run(["adb", "-s", serial, *args], capture_output=True).stdout
    return out if binary else out.decode("utf-8", "replace")


def make_photo(path):
    im = Image.new("RGB", (1200, 900), (60, 120, 200))
    d = ImageDraw.Draw(im)
    for k in range(0, 1200, 100):
        d.line([(k, 0), (0, k)], fill=(255, 255, 255), width=6)
    d.rectangle([150, 225, 450, 450], fill=(255, 200, 0))  # 左邊的黃色塊：翻轉後要跑到右邊
    ex = Image.Exif()
    ex[0x0132] = DATE
    e = ex.get_ifd(0x8769)
    e[0x9003] = DATE
    e[0x9004] = DATE
    e[0x9011] = "+08:00"
    im.save(path, "JPEG", quality=92, exif=ex.tobytes())
    os.utime(path, (STAMP, STAMP))
    return im


def store_row(serial, path):
    """媒體庫 images 表裡這個路徑的那一筆（dict），沒有就 None"""
    out = adb(serial, "shell", "content query --uri content://media/external/images/media "
              "--projection _id:_size:date_modified:datetaken:is_pending:mime_type "
              f"--where \"_data='{path}'\"")
    for line in out.splitlines():
        if line.startswith("Row:"):
            body = line.split(" ", 2)[2]
            return dict(kv.split("=", 1) for kv in body.split(", "))
    return None


def file_mtime(serial, path):
    """檔案修改時間（秒）；讀不到回傳 None"""
    try:
        return int(adb(serial, "shell", f"stat -c %Y {path}").strip())
    except ValueError:
        return None


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    serial = sys.argv[1]
    args = [a for a in sys.argv[2:] if not a.startswith("--")]
    pkg = args[0] if args else "com.azucat.gallery.debug"
    out_dir = os.path.join(tempfile.gettempdir(), "azu_overwrite_check")
    os.makedirs(out_dir, exist_ok=True)
    local = os.path.join(out_dir, NAME)
    original = make_photo(local)

    # 只用自己這次新建的資料夾：已經存在（上次 --keep 留下、或裡面有別的東西）就不做，免得最後清理刪到別人的檔
    # mkdir 成功（資料夾原本不存在、這次新建的）才算拿到這個資料夾；已經存在就停，免得最後清理刪到別人的檔
    if adb(serial, "shell", f"mkdir {FOLDER} && echo created").strip() != "created":
        print(f"停止：{FOLDER} 已經存在或建不出來。先確認裡面沒有要留的檔、自己移走後再跑")
        return 2
    # 上一輪留下的編輯器、看圖頁先關掉（不然會點到上一輪的畫面）
    adb(serial, "shell", f"am force-stop {pkg}")
    adb(serial, "push", local, f"{FOLDER}/{NAME}")
    adb(serial, "shell", "content call --uri content://media --method scan_volume --arg external_primary")
    time.sleep(3)
    real = "/storage/emulated/0/Pictures/AzuOWCheck/" + NAME
    before = store_row(serial, real)
    mtime_before = file_mtime(serial, f"{FOLDER}/{NAME}")
    if before is None:
        print("失敗：測試圖推進去後媒體庫沒收錄，檢查不下去")
        return 1

    fails = []
    try:
        adb(serial, "shell", f"am start -a android.intent.action.VIEW -d content://media/external/images/media/{before['_id']} "
                             f"-t image/jpeg -n {pkg}/org.fossify.gallery.activities.ViewPagerActivity")
        time.sleep(3)
        steps = ["bottom_edit", "bottom_flip_horizontally", "save_as", "text1"]
        for step in steps:
            if step == "bottom_flip_horizontally" and ui.find(serial, step) is None:
                ui.tap(serial, "bottom_primary_crop_rotate", wait=1.5)  # 有些版本編輯器一打開在別的分頁
            if not ui.tap(serial, step, wait=2.5):
                fails.append(f"畫面上找不到 {step}")
                break
        time.sleep(5)
        shot = os.path.join(out_dir, f"overwrite_check_{serial}_{time.strftime('%H%M%S')}.png")
        adb(serial, "shell", "screencap -p /data/local/tmp/azu_owc.png")
        adb(serial, "pull", "/data/local/tmp/azu_owc.png", shot)
        adb(serial, "shell", "rm /data/local/tmp/azu_owc.png")

        data = adb(serial, "exec-out", f"cat {FOLDER}/{NAME}", binary=True)
        if len(data) == 0:
            fails.append("覆蓋後檔案是 0 位元組")
        else:
            edited = Image.open(io.BytesIO(data))
            flipped = original.transpose(Image.FLIP_LEFT_RIGHT)
            diff_flip = sum(ImageStat.Stat(ImageChops.difference(edited.convert("RGB"), flipped)).mean) / 3
            diff_orig = sum(ImageStat.Stat(ImageChops.difference(edited.convert("RGB"), original)).mean) / 3
            print(f"跟翻轉後的圖平均差 {diff_flip:.1f}，跟原圖平均差 {diff_orig:.1f}（0～255）")
            if not diff_flip < 5 < diff_orig:
                fails.append("檔案內容不是翻轉後的圖")
            exif = edited.getexif()
            sub = exif.get_ifd(0x8769)
            got = (exif.get(0x0132), sub.get(0x9003), sub.get(0x9004), sub.get(0x9011))
            print("EXIF 日期／時區：", got)
            if got != (DATE, DATE, DATE, "+08:00"):
                fails.append(f"EXIF 拍攝日期或時區變了：{got}")
            print("檔案大小", len(data), "md5", hashlib.md5(data).hexdigest())

        # 模擬器有 root 時，順便讀底層（不經 FUSE）的檔案對照；Android 11 曾經從 /sdcard 讀到舊內容
        lower = adb(serial, "shell", f"md5sum /data/media/0/Pictures/AzuOWCheck/{NAME} 2>/dev/null").strip()
        if lower:
            print("底層檔案 md5：", lower.split()[0])
        mtime_after = file_mtime(serial, f"{FOLDER}/{NAME}")
        print("檔案修改時間（秒）前／後：", mtime_before, mtime_after)
        # 12/22 使用者同意的例外：覆蓋後修改時間是原本的 + 1 秒（Google 相簿才會換新圖），多或少都不行
        if mtime_before is None or mtime_after != mtime_before + 1:
            fails.append(f"檔案修改時間應該剛好多 1 秒：{mtime_before} → {mtime_after}")

        after = store_row(serial, real)
        print("媒體庫 前：", before)
        print("媒體庫 後：", after)
        if after is None:
            fails.append("媒體庫（images）查不到覆蓋後的照片")
        else:
            if after.get("_size") != str(len(data)):
                fails.append(f"媒體庫的大小 {after.get('_size')} 跟檔案 {len(data)} 對不上")
            if after.get("is_pending") != "0":
                fails.append("媒體庫停在 is_pending")
            if after.get("datetaken") != before.get("datetaken"):
                fails.append(f"媒體庫 datetaken 變了：{before.get('datetaken')} → {after.get('datetaken')}")
            try:
                moved = int(after.get("date_modified")) - int(before.get("date_modified"))
            except (TypeError, ValueError):
                moved = None
            if moved != 1:
                fails.append(f"媒體庫 date_modified 應該剛好多 1 秒：{before.get('date_modified')} → {after.get('date_modified')}")
        print("看圖頁截圖：", shot)
        # 看圖頁畫面上的黃色塊在哪一邊：原圖在左、翻轉後在右（App 自己的快取沒換掉就會停在左邊）
        screen = Image.open(shot).convert("RGB").resize((270, 600))
        xs = [x for y in range(600) for x in range(270)
              if (lambda p: p[0] > 220 and p[1] > 160 and p[2] < 80)(screen.getpixel((x, y)))]
        if not xs:
            fails.append("看圖頁截圖裡找不到黃色塊（畫面不是那張圖？）")
        else:
            side = sum(xs) / len(xs) / 270
            print(f"看圖頁黃色塊位置：{side:.2f}（< 0.5 是原圖、> 0.5 是編輯後）")
            if side < 0.5:
                fails.append("看圖頁顯示的還是編輯前的圖")
    finally:
        adb(serial, "shell", "input keyevent BACK")
        if "--keep" not in sys.argv:
            # 只刪這次推進去的測試圖、編輯器可能留下的隱藏暫存檔，最後 rmdir（資料夾裡還有別的東西就刪不掉、留著）
            adb(serial, "shell", f"rm -f {FOLDER}/{NAME} {FOLDER}/.{NAME}.*.azusave.tmp; rmdir {FOLDER}")
        adb(serial, "shell", "content call --uri content://media --method scan_volume --arg external_primary")

    if fails:
        for f in fails:
            print("失敗：" + f)
        return 1
    print("全部通過")
    return 0


if __name__ == "__main__":
    sys.exit(main())
