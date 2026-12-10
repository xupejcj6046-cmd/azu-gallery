# 下載 PP-OCRv5 mobile 的找字（det）、認字（rec）模型，並核對來源。
# 用法：python -I download.py <下載到哪個資料夾（要是新的、空的）>
#
# 核對的事：
#   1. Hugging Face 上的帳號是 PaddlePaddle 官方（組織已驗證），授權 apache-2.0
#   2. 指定版本（commit）下載，不拿「最新版」
#   3. 每個檔的 SHA-256 要跟 Hugging Face 記的（LFS）一樣，也要跟下面寫死的一樣
import hashlib
import json
import os
import sys
import urllib.request

sys.stdout.reconfigure(encoding="utf-8")  # 用 python -I 跑時不吃 PYTHONIOENCODING

REPOS = {
    "det": ("PaddlePaddle/PP-OCRv5_mobile_det_onnx", "e6f4fa85f00e168c862bc462aebca69eef9b3d3d"),
    "rec": ("PaddlePaddle/PP-OCRv5_mobile_rec_onnx", "ed152b8b495f84de93cda5709d768548a9127622"),
}
FILES = ["inference.onnx", "inference.yml"]
# 第一次下載時記下的 SHA-256（2026-12-10）；之後重下要一模一樣
EXPECTED = {
    "det/inference.onnx": "a431985659dc921974177a95adcfbb90fd9e51989a5e04d70d0b75f597b6e61d",
    "det/inference.yml": "98069072e1b6b37d727fd9d9f11725faa46d6ea0de012f2ed26caea011c37699",
    "rec/inference.onnx": "da72dc72ca4dc220df0dfde68c1dedc31c58d3e76a25871122e5056227d50092",
    "rec/inference.yml": "5dfeb2777f6d0db8177d8128a8acfcf6e6276dc4ac73ea3bf0dc06d6a5e85d8e",
}
TIMEOUT = 60

# 繁轉簡的字表：OpenCC（BYVoid/OpenCC，Apache-2.0）的 TSCharacters.txt，指定 commit
OPENCC = ("BYVoid/OpenCC", "5c764a5a886f46eb365656ed91a0410d7162fac6")
OPENCC_FILES = {
    "data/dictionary/TSCharacters.txt": "9ff46a7d30e5765375eb13d33f2b03a34d298913caf2b120380679f33ae1642d",
    "LICENSE": "b534e465949558eec2597b04f5092b5e161236a68dfbfd04d547592ac3964308",
}


def get_json(url):
    with urllib.request.urlopen(url, timeout=TIMEOUT) as r:
        return json.load(r)


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def main():
    out = sys.argv[1]
    if os.path.exists(out) and os.listdir(out):
        sys.exit(f"{out} 不是空的資料夾，請給一個新的")
    org = get_json("https://huggingface.co/api/organizations/PaddlePaddle/overview")
    if org.get("name") != "PaddlePaddle" or not org.get("isVerified"):
        sys.exit("PaddlePaddle 組織不是已驗證的官方帳號，停止")
    for kind, (repo, rev) in REPOS.items():
        info = get_json(f"https://huggingface.co/api/models/{repo}/revision/{rev}")
        if info.get("author") != "PaddlePaddle" or info.get("sha") != rev:
            sys.exit(f"{repo}：作者或版本不對（{info.get('author')} {info.get('sha')}）")
        lic = (info.get("cardData") or {}).get("license")
        if lic != "apache-2.0":
            sys.exit(f"{repo}：授權是 {lic}，不是 apache-2.0")
        tree = {t["path"]: t for t in get_json(f"https://huggingface.co/api/models/{repo}/tree/{rev}")}
        os.makedirs(os.path.join(out, kind), exist_ok=True)
        for name in FILES:
            dest = os.path.join(out, kind, name)
            url = f"https://huggingface.co/{repo}/resolve/{rev}/{name}"
            with urllib.request.urlopen(url, timeout=TIMEOUT) as r, open(dest, "wb") as f:
                while True:
                    block = r.read(1 << 20)
                    if not block:
                        break
                    f.write(block)
            got = sha256(dest)
            lfs = (tree.get(name) or {}).get("lfs") or {}
            if lfs and lfs.get("oid") != got:
                sys.exit(f"{kind}/{name}：SHA-256 跟 Hugging Face 記的不一樣")
            want = EXPECTED.get(f"{kind}/{name}")
            if want and want != got:
                sys.exit(f"{kind}/{name}：SHA-256 跟之前記下的不一樣（{got}）")
            print(f"{kind}/{name}\t{os.path.getsize(dest)}\t{got}\t{'LFS 核對過' if lfs else '小檔（沒有 LFS 紀錄）'}")
    repo, rev = OPENCC
    info = get_json(f"https://api.github.com/repos/{repo}")
    if info.get("full_name") != repo or (info.get("license") or {}).get("spdx_id") != "Apache-2.0":
        sys.exit(f"{repo}：不是預期的 repo 或授權不是 Apache-2.0")
    os.makedirs(os.path.join(out, "opencc"), exist_ok=True)
    for path, want in OPENCC_FILES.items():
        dest = os.path.join(out, "opencc", os.path.basename(path))
        with urllib.request.urlopen(f"https://raw.githubusercontent.com/{repo}/{rev}/{path}", timeout=TIMEOUT) as r, open(dest, "wb") as f:
            f.write(r.read())
        got = sha256(dest)
        if got != want:
            sys.exit(f"opencc/{path}：SHA-256 跟之前記下的不一樣（{got}）")
        print(f"opencc/{os.path.basename(path)}	{os.path.getsize(dest)}	{got}")
    print("OK", out)


if __name__ == "__main__":
    main()
