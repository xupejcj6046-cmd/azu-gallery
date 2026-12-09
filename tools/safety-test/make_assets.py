"""阿梓相簿 資料安全測試：產生一批測試照片（全部是電腦產生的假圖，不含任何人的照片）。

用法：python -I make_assets.py <輸出資料夾>
產生：JPG（EXIF 三個日期＋時區＋GPS）、PNG（含 EXIF）、WebP 有損／無損／會動、GIF 會動、APNG、
超大 JPG（8000×6000）、超大 PNG、中文和特殊符號檔名、MP4 影片；HEIC／AVIF 從 實機測試包/位置測試 複製。
所有檔案的修改時間設成 2019-05-01 10:00（+08:00）。
"""
import os
import shutil
import subprocess
import sys

from PIL import Image, ImageDraw

STAMP = 1556676000  # 2019-05-01 10:00 +08:00
DATE = "2019:05:01 10:00:00"


def exif_bytes(gps=True):
    ex = Image.Exif()
    ex[0x0132] = DATE  # DateTime
    ex[0x010F] = "AzuTest"
    exif_ifd = ex.get_ifd(0x8769)
    exif_ifd[0x9003] = DATE  # DateTimeOriginal
    exif_ifd[0x9004] = DATE  # DateTimeDigitized
    exif_ifd[0x9011] = "+08:00"  # OffsetTimeOriginal
    exif_ifd[0x9012] = "+08:00"  # OffsetTimeDigitized
    exif_ifd[0x9010] = "+08:00"  # OffsetTime
    if gps:
        g = ex.get_ifd(0x8825)
        g[1] = "N"
        g[2] = (25.0, 2.0, 0.0)
        g[3] = "E"
        g[4] = (121.0, 33.0, 0.0)
    return ex.tobytes()


def picture(w, h, seed):
    im = Image.new("RGB", (w, h), ((seed * 40) % 256, 120, 200))
    d = ImageDraw.Draw(im)
    step = max(w, h) // 12
    for i in range(0, max(w, h), step):
        d.line([(i, 0), (0, i)], fill=(255, 255, 255), width=max(2, step // 20))
    d.rectangle([w // 4, h // 4, w // 2, h // 2], fill=(255, 200, 0))
    return im


def frames(n=4, size=(160, 120)):
    return [picture(*size, seed=i) for i in range(n)]


def main(out):
    os.makedirs(out, exist_ok=True)
    made = []

    def save(name, fn):
        p = os.path.join(out, name)
        fn(p)
        made.append(p)

    save("a_edit.jpg", lambda p: picture(1200, 900, 1).save(p, "JPEG", quality=92, exif=exif_bytes()))
    save("b_copy.jpg", lambda p: picture(1200, 900, 2).save(p, "JPEG", quality=92, exif=exif_bytes()))
    save("c_rotate.jpg", lambda p: picture(1200, 900, 3).save(p, "JPEG", quality=92, exif=exif_bytes()))
    save("d_rotate.png", lambda p: picture(800, 600, 4).save(p, "PNG", exif=exif_bytes(gps=False)))
    save("e_lossy.webp", lambda p: picture(800, 600, 5).save(p, "WEBP", quality=80, exif=exif_bytes(gps=False)))
    save("f_lossless.webp", lambda p: picture(800, 600, 6).save(p, "WEBP", lossless=True, exif=exif_bytes(gps=False)))
    save("g_anim.webp", lambda p: frames()[0].save(p, "WEBP", save_all=True, append_images=frames()[1:], duration=200, loop=0))
    save("h_anim.gif", lambda p: frames()[0].save(p, "GIF", save_all=True, append_images=frames()[1:], duration=200, loop=0))
    save("i_anim.png", lambda p: frames()[0].save(p, "PNG", save_all=True, append_images=frames()[1:], duration=200, loop=0))
    save("j_huge.jpg", lambda p: picture(8000, 6000, 7).save(p, "JPEG", quality=90, exif=exif_bytes()))
    save("k_huge.png", lambda p: picture(5000, 4000, 8).save(p, "PNG", exif=exif_bytes(gps=False)))
    save("貓咪 #1 (測試)&'.jpg", lambda p: picture(900, 900, 9).save(p, "JPEG", quality=90, exif=exif_bytes()))
    save("l_bmp.bmp", lambda p: picture(400, 300, 10).save(p, "BMP"))
    save("m_gps.jpg", lambda p: picture(1000, 750, 11).save(p, "JPEG", quality=90, exif=exif_bytes()))

    here = os.path.dirname(os.path.abspath(__file__))
    loc = os.path.join(here, "..", "..", "實機測試包", "位置測試")
    for src, dst in (("loc.heic", "n_photo.heic"), ("loc.avif", "o_photo.avif")):
        s = os.path.join(loc, src)
        if os.path.isfile(s):
            d = os.path.join(out, dst)
            shutil.copyfile(s, d)
            made.append(d)

    vid = os.path.join(out, "p_video.mp4")
    try:
        subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-f", "lavfi", "-i", "testsrc=size=320x240:rate=15",
                        "-t", "2", "-pix_fmt", "yuv420p", vid], check=True)
        made.append(vid)
    except Exception as e:  # 沒有 ffmpeg 就不放影片
        print("影片沒產生：", e)

    for p in made:
        os.utime(p, (STAMP, STAMP))
    print(f"產生 {len(made)} 個檔案到 {out}")


if __name__ == "__main__":
    main(sys.argv[1])
