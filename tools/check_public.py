#!/usr/bin/env python3
"""推送前的敏感信息检查。仓库是公开的，有任何一条命中都不要推送。

  python tools/check_public.py              检查当前提交的全部文件
  python tools/check_public.py A..B         另外检查这段提交里新增的内容和提交信息

设备序列号、电脑用户名等个人词不能写进公开脚本，请每行一个放进 .private/words.txt（已被 git 忽略）。
"""
import io
import re
import subprocess
import sys
import tarfile
from pathlib import Path

sys.stdout.reconfigure(encoding="utf-8")
ROOT = Path(__file__).resolve().parent.parent
RULES = {
    "邮箱": r"[\w.+-]+@(?!users\.noreply|localhost|[\w.-]*\.invalid)[\w-]+(?:\.[\w-]+)*\.(?:com|jp|net|org|cn|io)\b",
    "Telegram Token": r"\b\d{8,10}:[A-Za-z0-9_-]{35}\b",
    "GitHub Token": r"gh[pousr]_[A-Za-z0-9]{30,}|github_pat_\w{30,}",
    "私钥": r"BEGIN [A-Z ]*PRIVATE KEY",
    "个人路径": r"[A-Za-z]:[\\/]+Users[\\/]+(?!<)[\w.-]+",
    "密码": r"(?i)(?:storePassword|keyPassword)\s*=\s*[^\s$]{4,}",
}
# .pyc is binary (not scanned below) and carries the local path it was compiled from: 12/19 one slipped in.
PRIVATE_FILE = re.compile(r"(?:^|/)(?:keystore\.properties|signing\.properties|[^/]+\.(?:jks|keystore|key|sqlite|db|pyc))$")
ALLOW = re.compile(r"noreply@|example\.|token_for_test|123456:|this@")


def git(*a):
    return subprocess.run(["git", "-c", "core.quotepath=off", "-C", str(ROOT), *a],
                          capture_output=True, check=True).stdout.decode("utf-8", "replace")


def main():
    words = ROOT / ".private/words.txt"
    rules = {k: re.compile(v) for k, v in RULES.items()}
    if words.is_file():
        own = [re.escape(w.strip()) for w in words.read_text("utf-8-sig").splitlines() if w.strip()]
        if own:
            rules["个人词"] = re.compile("|".join(own), re.I)
    else:
        print("提醒：没有 .private/words.txt，无法检查设备序列号等个人词。")
    hits = []

    def scan(where, text):
        for name, rule in rules.items():
            for m in rule.finditer(text):
                around = text[max(0, m.start() - 20):m.end() + 20]
                if not ALLOW.search(around):
                    hits.append(f"{where}: {name}")

    pack = subprocess.run(["git", "-C", str(ROOT), "archive", "HEAD"], capture_output=True, check=True).stdout
    with tarfile.open(fileobj=io.BytesIO(pack)) as files:
        for item in filter(tarfile.TarInfo.isfile, files):
            path = item.name
            scan(path, path)
            if PRIVATE_FILE.search(path):
                hits.append(f"{path}: 私密文件")
            raw = files.extractfile(item).read()
            if b"\0" not in raw[:4096]:
                scan(path, raw.decode("utf-8", "replace"))
    for span in sys.argv[1:]:
        where = span
        for line in git("log", "-p", "--no-color", "--format=@@C %h%n%B", span).splitlines():
            if line.startswith("@@C "):
                where = line[4:]
            elif line.startswith("+++ b/") and PRIVATE_FILE.search(line):
                hits.append(f"{where} {line[6:]}: 私密文件")
            elif line.startswith("+") or not line.startswith((" ", "-", "@", "diff ", "index ")):
                scan(where, line)
    for h in sorted(set(hits)):
        print("命中", h)
    print("有敏感信息，不要推送。" if hits else "检查通过。")
    sys.exit(bool(hits))


if __name__ == "__main__":
    main()
