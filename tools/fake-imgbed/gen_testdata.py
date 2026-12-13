# azu24 測試資料產生器：照片內容是程式畫的色塊，EXIF／位置／序號全是假的
# 用法：python gen_testdata.py <輸出資料夾> [set｜張數 前綴]；例如 python gen_testdata.py out/set、python gen_testdata.py out/b500 500 azu24b500
import io, os, struct, sys, random
from PIL import Image, ImageDraw
out = sys.argv[1]
os.makedirs(out, exist_ok=True)

def img(w, h, seed):
    r = random.Random(seed)
    im = Image.new("RGB", (w, h), (r.randrange(256), r.randrange(256), r.randrange(256)))
    d = ImageDraw.Draw(im)
    for _ in range(6):
        x, y = r.randrange(w), r.randrange(h)
        d.rectangle([x, y, x + w // 3, y + h // 3], fill=(r.randrange(256), r.randrange(256), r.randrange(256)))
    d.text((10, 10), f"azu24 test {seed}", fill=(255, 255, 255))
    return im

def be16(v): return struct.pack(">H", v)
def be32(v): return struct.pack(">I", v)
def asc(s): return s.encode("latin1") + b"\0"

def ifd_bytes(entries, base, nxt):
    out = bytearray(); blobs = bytearray()
    data_at = base + 2 + 12 * len(entries) + 4
    out += be16(len(entries))
    for tag, typ, cnt, data in entries:
        out += be16(tag) + be16(typ) + be32(cnt)
        if len(data) <= 4: out += data + b"\0" * (4 - len(data))
        else:
            out += be32(data_at + len(blobs)); blobs += data
            if len(data) % 2: blobs += b"\0"
    out += be32(nxt)
    return bytes(out + blobs)

def size_of(entries):
    return 2 + 12 * len(entries) + 4 + sum((len(d) + len(d) % 2) for _, _, _, d in entries if len(d) > 4)

def exif_tiff(thumb, taken="2019:05:01 10:00:00", orient=6):
    rat = lambda *v: b"".join(be32(a) + be32(1) for a in v)
    ifd0 = [[0x010F, 2, 8, asc("TestCam")], [0x0110, 2, 8, asc("Model X")], [0x0112, 3, 1, be16(orient)],
            [0x0132, 2, 20, asc(taken)], [0x013B, 2, 11, asc("Owner Name")], [0x8769, 4, 1, b"\0" * 4], [0x8825, 4, 1, b"\0" * 4]]
    exif = [[0x927C, 7, 16, b"MAKERSN-SECRET01"], [0x9003, 2, 20, asc(taken)], [0xA430, 2, 11, asc("Owner Name")],
            [0xA431, 2, 12, asc("SN123456789")], [0xA434, 2, 9, asc("Lens 50m")], [0xA435, 2, 11, asc("LENS987654")]]
    gps = [[0, 1, 4, bytes([2, 3, 0, 0])], [1, 2, 2, asc("N")], [2, 5, 3, rat(25, 2, 0)], [3, 2, 2, asc("E")], [4, 5, 3, rat(121, 30, 0)]]
    ifd1 = [[0x0201, 4, 1, b"\0" * 4], [0x0202, 4, 1, be32(len(thumb))]]
    o0 = 8; oe = o0 + size_of(ifd0); og = oe + size_of(exif); o1 = og + size_of(gps); ot = o1 + size_of(ifd1)
    ifd0[5][3] = be32(oe); ifd0[6][3] = be32(og); ifd1[0][3] = be32(ot)
    return b"MM" + be16(42) + be32(8) + ifd_bytes(ifd0, o0, o1) + ifd_bytes(exif, oe, 0) + ifd_bytes(gps, og, 0) + ifd_bytes(ifd1, o1, 0) + thumb

def seg(marker, payload): return bytes([0xFF, marker]) + be16(len(payload) + 2) + payload
XMP = b'<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF><rdf:Description exif:GPSLatitude="25,2.0N" exif:GPSLongitude="121,30.0E" GCamera:MicroVideo="1"/></rdf:RDF></x:xmpmeta>'

def jpeg(im, q=85):
    b = io.BytesIO(); im.save(b, "JPEG", quality=q); return b.getvalue()

def dirty_jpeg(seed, motion=False, w=800, h=600):
    base = jpeg(img(w, h, seed)); thumb = jpeg(img(160, 120, seed))
    app1 = seg(0xE1, b"Exif\0\0" + exif_tiff(thumb))
    xmp = seg(0xE1, b"http://ns.adobe.com/xap/1.0/\0" + XMP)
    com = seg(0xFE, b"owner home address")
    tail = b""
    if motion:
        mdat = b"AUDIO-SECRET-VOICE" * 50
        tail = be32(24) + b"ftypmp42" + be32(0) + b"isommp42" + be32(8) + b"moov" + be32(8 + len(mdat)) + b"mdat" + mdat
    return b"\xFF\xD8" + app1 + xmp + com + base[2:] + tail

def png_chunk(t, d):
    import zlib
    return be32(len(d)) + t + d + be32(zlib.crc32(t + d) & 0xffffffff)

def write(name, data, mtime=1556676000):
    p = os.path.join(out, name)
    with open(p, "wb") as f: f.write(data)
    os.utime(p, (mtime, mtime))

kind = sys.argv[2] if len(sys.argv) > 2 else "set"
if kind == "set":
    write("azu24_gps.jpg", dirty_jpeg(1))
    write("MVIMG_azu24_motion.jpg", dirty_jpeg(2, motion=True))
    b = io.BytesIO(); img(640, 480, 3).save(b, "PNG"); p = b.getvalue()
    write("azu24_gps.png", p[:33] + png_chunk(b"eXIf", exif_tiff(b"")) + png_chunk(b"iTXt", b"XML:com.adobe.xmp\0\0\0\0\0" + XMP) + p[33:])
    b = io.BytesIO(); img(640, 480, 4).save(b, "WEBP", quality=80, exif=exif_tiff(b"")); write("azu24_gps.webp", b.getvalue())
    b = io.BytesIO(); img(320, 240, 5).save(b, "GIF"); write("azu24_plain.gif", b.getvalue())
    # MP4（合成的，只有檔頭和位置區塊，用來測位置抹掉）
    def box(t, body): return be32(8 + len(body)) + t + body
    ftyp = box(b"ftyp", b"isom" + be32(512) + b"isomiso2avc1mp41")
    xyz = box(b"\xa9xyz", be16(18) + be16(0x15c7) + b"+25.0330+121.5654/")
    write("azu24_gps.mp4", ftyp + box(b"moov", box(b"mvhd", b"\0" * 100) + box(b"udta", xyz)) + box(b"mdat", os.urandom(200000)))
    write("azu24_heic.heic", box(b"ftyp", b"heic" + be32(0) + b"mif1heic") + os.urandom(5000))
    write("azu24_heic_renamed.jpg", box(b"ftyp", b"heic" + be32(0) + b"mif1heic") + os.urandom(5000))
    write("azu24_mov.mov", box(b"ftyp", b"qt  " + be32(0) + b"qt  ") + os.urandom(5000))
    # 95 MB 影片（剛好在上限內）和 96 MB（超過）
    big = ftyp + box(b"moov", box(b"mvhd", b"\0" * 100))
    write("azu24_big95.mp4", big + box(b"mdat", b"\0" * (95 * 1024 * 1024 - len(big) - 8)))
    write("azu24_big96.mp4", big + box(b"mdat", b"\0" * (96 * 1024 * 1024 - len(big) - 8)))
    write("azu24_single.jpg", dirty_jpeg(9))
else:
    n = int(kind)
    prefix = sys.argv[3]
    for i in range(n):
        write(f"{prefix}_{i:03d}.jpg", jpeg(img(320, 240, 1000 + i), 70), mtime=1556676000 + i)
