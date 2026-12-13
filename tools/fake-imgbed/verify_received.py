# 檢查假伺服器收到的檔：有沒有位置／序號／擁有者，拍攝時間、相機型號、轉向還在不在
# 用法：python verify_received.py <received 資料夾>（要 Pillow）
import sys, os, glob, hashlib
from PIL import Image
SECRETS=[b"GPSLatitude",b"GPSLongitude",b"SN123456789",b"LENS987654",b"Owner Name",b"MAKERSN",b"AUDIO-SECRET",b"+25.0330",b"owner home address",b"xmpmeta"]
for f in sorted(glob.glob(os.path.join(sys.argv[1],"*.*"))):
    b=open(f,"rb").read()
    hits=[s.decode() for s in SECRETS if s in b]
    info=""
    if f.endswith((".jpg",".png",".webp",".gif")):
        try:
            im=Image.open(f); im.load()
            ex=im.getexif()
            gps=ex.get_ifd(0x8825) if hasattr(ex,"get_ifd") else {}
            exif_ifd=ex.get_ifd(0x8769)
            info=f"{im.format} {im.size} orient={ex.get(0x0112)} model={ex.get(0x0110)} taken={exif_ifd.get(0x9003)} gpsIFD={len(gps)} serial={exif_ifd.get(0xA431)} owner={ex.get(0x013B)} thumbIFD1={bool(ex.get_ifd(1)) if False else 'n/a'}"
            if f.endswith(".jpg"):
                info+=f" endsEOI={b[-2:]==bytes([0xff,0xd9])}"
        except Exception as e: info="DECODE FAIL "+repr(e)
    print(os.path.basename(f), len(b), hashlib.md5(b).hexdigest()[:8], "LEAKS:"+",".join(hits) if hits else "clean", info)
