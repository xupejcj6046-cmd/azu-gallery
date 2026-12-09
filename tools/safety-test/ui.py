"""阿梓相簿 資料安全測試：用 adb + uiautomator 點畫面（給模擬器用）。

python -I ui.py <序號> dump                 列出畫面上有字／有 id 的元件
python -I ui.py <序號> tap <文字或id或描述>  點第一個符合的（完全相同優先，其次包含）
python -I ui.py <序號> has <文字>            畫面上有沒有（印 yes／no）
"""
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET


def run(serial, *args):
    return subprocess.run(["adb", "-s", serial, *args], capture_output=True).stdout


def nodes(serial):
    for _ in range(3):
        raw = run(serial, "exec-out", "uiautomator dump /dev/tty")
        txt = raw.decode("utf-8", "replace")
        i = txt.find("<?xml")
        j = txt.rfind("</hierarchy>")
        if i >= 0 and j > 0:
            root = ET.fromstring(txt[i:j + len("</hierarchy>")])
            return list(root.iter("node"))
        time.sleep(1)
    return []


def label(n):
    return n.get("text") or n.get("content-desc") or n.get("resource-id", "").split("/")[-1]


def center(n):
    a, b, c, d = map(int, re.findall(r"\d+", n.get("bounds")))
    return (a + c) // 2, (b + d) // 2


def find(serial, key):
    ns = nodes(serial)
    keys = lambda n: [n.get("text", ""), n.get("content-desc", ""), n.get("resource-id", "").split("/")[-1]]
    for n in ns:
        if key in keys(n):
            return n
    for n in ns:
        if any(key in k for k in keys(n) if k):
            return n
    return None


def tap(serial, key, wait=1.0):
    n = find(serial, key)
    if n is None:
        print(f"找不到：{key}")
        return False
    x, y = center(n)
    run(serial, "shell", "input", "tap", str(x), str(y))
    time.sleep(wait)
    print(f"點了：{label(n)} ({x},{y})")
    return True


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    s, cmd = sys.argv[1], sys.argv[2]
    if cmd == "dump":
        for n in nodes(s):
            if label(n):
                print(label(n), "|", n.get("resource-id", "").split("/")[-1], "|", n.get("bounds"), "| click" if n.get("clickable") == "true" else "")
    elif cmd == "tap":
        sys.exit(0 if tap(s, sys.argv[3]) else 1)
    elif cmd == "has":
        print("yes" if find(s, sys.argv[3]) is not None else "no")
