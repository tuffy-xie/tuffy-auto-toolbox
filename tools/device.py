#!/usr/bin/env python3
"""手机操作的唯一工具：看状态、读日志、核对备份、覆盖安装。

  python tools/device.py status                          只读：是否空闲、已装版本、无障碍、闹钟
  python tools/device.py log [关键字]                    只读：今天的 Tuffy 日志，可按关键字过滤
  python tools/device.py check-backup <导出包.zip>        只读：核对今天从 Tuffy 导出的备份
  python tools/device.py install <apk> <导出包.zip> [--dry-run]   全部检查通过后覆盖安装并读回
  python tools/device.py backup <电脑上的空文件夹>        只读：把日志、evidence、故障现场、诊断包全部拉到电脑，
                                                         逐个文件按手机端 SHA-256 核对，并估算自动清理会释放多少

不会卸载、不会清数据、不会点屏幕。adb 取自环境变量 ADB、PATH 或 ~/android-tools/platform-tools。
连接多台设备时先设置 ANDROID_SERIAL。
"""
import hashlib
import json
import os
import re
import shlex
import shutil
import subprocess
import sys
import time
import zipfile
from pathlib import Path

sys.stdout.reconfigure(encoding="utf-8")
PKG = "com.anapocket.auto"
CERT = "ab39397d23fca7803fa7cd3e33125874d010874d5641e6ffd044a2a3b55f484c"
DATA = f"/sdcard/Android/data/{PKG}/files"
LOG = f"{DATA}/logs/ana_auto.log"
# What StorageJanitor may remove (#28) and the log; the backup takes all of it before the first cleanup.
DIAG = ("logs", "exports", "faults_h14", "faults", "evidence")
KEEP_DAYS, KEEP_EXPORTS, LOG_MAX = 14, 30, 2 * 24 * 1024 * 1024
HOME = Path.home()


def find(name, env, *places):
    for p in (os.environ.get(env), shutil.which(name), *map(str, places)):
        if p and Path(p).is_file():
            return p
    sys.exit(f"找不到 {name}，请设置环境变量 {env}")


def adb(*args, timeout=60):
    exe = find("adb", "ADB", HOME / "android-tools/platform-tools/adb.exe")
    r = subprocess.run([exe, *args], capture_output=True, timeout=timeout)
    if r.returncode:
        sys.exit("adb 失败：" + (r.stderr or r.stdout).decode("utf-8", "replace").strip())
    return r.stdout.decode("utf-8", "replace")


def sh(cmd, timeout=60):
    return adb("shell", cmd, timeout=timeout)


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def need(ok, why):
    if not ok:
        sys.exit("已停止：" + why)


def state():
    acc = sh("dumpsys accessibility")
    bound = re.search(r"Bound services:(.*?)(?=^\s*(?:Enabled|Binding|Crashed) services:|\Z)", acc, re.S | re.M)
    alarms, mine = [], False
    for line in sh("dumpsys alarm").splitlines():
        if re.match(r"\s*\w+ #\d+: Alarm\{", line):
            mine = PKG in line
        hit = re.search(r"origWhen=(\d{4}-\d\d-\d\d \d\d:\d\d:\d\d)", line)
        if mine and hit:
            alarms.append(hit.group(1))
            mine = False
    path = sh(f"pm path {PKG}").strip().removeprefix("package:")
    return {
        "手机时间": sh("date").strip(),
        "正在运行任务": "RunForegroundService" in sh(f"dumpsys activity services {PKG}"),
        "已装APK_SHA256": sh(f"sha256sum {path}").split()[0],
        "无障碍已连接": bool(bound and "Service[label=Tuffy" in bound.group(1)),
        "闹钟": sorted(alarms),
    }


def show(data):
    print(json.dumps(data, ensure_ascii=False, indent=2))


def check_backup(path):
    with zipfile.ZipFile(path) as z:
        need(z.testzip() is None, "备份包损坏")
        now = json.loads(z.read("current_state.json"))
        db = json.loads(z.read("sqlite_journal_snapshot.json"))
    need(db["integrity"] == "ok", "备份里的数据库不完整")
    need(now["date"] == sh("date +%F").strip(), "备份不是今天导出的")
    return {"备份SHA256": sha256(path), "导出时间": now["deviceTime"], "记录数": len(db["records"])}


def check_apk(apk):
    sdk = Path(os.environ.get("ANDROID_HOME") or HOME / "android-build/sdk")
    tools = sorted((sdk / "build-tools").glob("*"))
    need(tools, "找不到 Android build-tools，请设置 ANDROID_HOME")
    win = os.name == "nt"
    signer = str(tools[-1] / ("apksigner.bat" if win else "apksigner"))
    env = dict(os.environ)
    env.setdefault("JAVA_HOME", str(HOME / "android-build/jdk"))
    cmd = (["cmd.exe", "/d", "/c"] if win else []) + [signer, "verify", "--print-certs", str(apk)]
    out = subprocess.run(cmd, capture_output=True, text=True, env=env)
    need(out.returncode == 0 and CERT in out.stdout, "APK 签名不是正式证书")
    aapt = str(tools[-1] / ("aapt.exe" if win else "aapt"))
    info = subprocess.run([aapt, "dump", "badging", str(apk)], capture_output=True).stdout.decode("utf-8", "replace")
    need(f"package: name='{PKG}'" in info, "APK 包名不对")
    need("application-debuggable" not in info, "这是调试包，不能装到正式手机")
    return {"APK": Path(apk).name, "APK_SHA256": sha256(apk)}


def install(apk, backup, dry):
    before = state()
    need(not before["正在运行任务"], "Tuffy 正在运行，等它结束再装")
    proof = {**check_apk(apk), **check_backup(backup)}
    show({"检查通过": proof, "装前": before})
    if dry:
        return
    print("开始覆盖安装；手机若弹出确认框，请在手机上处理。", flush=True)
    print(adb("install", "-r", "--no-streaming", str(apk), timeout=300).strip())
    time.sleep(5)
    after = state()
    show({"装后": after})
    need(after["已装APK_SHA256"] == proof["APK_SHA256"], "手机上的版本与 APK 不一致")
    need(after["无障碍已连接"], "无障碍没有重新连接，请在手机设置里检查")
    need(after["闹钟"] == before["闹钟"], "闹钟与装前不同，请打开 Tuffy 核对时间")
    print("安装完成，数据保留。接下来要在真机上跑一次对应功能。")


def remote_files(where):
    """{path relative to DATA: [size, mtime, sha256]} of every file under `where` (folders or files) on the phone."""
    # 12/19: evidence holds ~98,000 files; `find -exec ... {} +` failed with "Argument list too long". Batch through xargs.
    files, each = {}, f"cd {DATA} && find {' '.join(shlex.quote(w) for w in where)} -type f -print0 | xargs -0 -n 200"
    for line in sh(each + " stat -c '%s %Y %n'", 3600).splitlines():
        size, mtime, path = line.split(" ", 2)
        files[path] = [int(size), int(mtime), ""]
    for line in sh(each + " sha256sum", 3600).splitlines():
        digest, path = line.split(None, 1)
        if path in files:
            files[path][2] = digest
    return files


def mismatched(dest, files):
    return [p for p, (size, _, digest) in files.items()
            if not (dest / p).is_file() or (dest / p).stat().st_size != size or sha256(dest / p) != digest]


def estimate(files, now):
    """What StorageJanitor removes on its first pass, and what stays afterwards (same rules as StoragePolicy)."""
    cut, gone, kept = now - KEEP_DAYS * 86400, {}, {}
    for d in ("evidence", "faults_h14", "faults"):
        mine = [(s, m) for p, (s, m, _) in files.items() if p.startswith(d + "/")]
        gone[d] = sum(s for s, m in mine if 0 < m < cut)
        kept[d] = sum(s for s, m in mine) - gone[d]
    zips = sorted(((m, s) for p, (s, m, _) in files.items()
                   if p.startswith("exports/Tuffy_diagnostics_") and p.endswith(".zip")), reverse=True)
    gone["exports"] = sum(s for _, s in zips[KEEP_EXPORTS:])
    kept["exports"] = sum(s for _, s in zips[:KEEP_EXPORTS])
    mb = lambda n: round(n / 2**20)
    return {
        "首次清理释放MB": {k: mb(v) for k, v in gone.items()} | {"合计": mb(sum(gone.values()))},
        "清理后保留MB": {k: mb(v) for k, v in kept.items()} | {"日志上限": mb(LOG_MAX)},
        "长期占用上限MB（按最近14天的量）": mb(sum(kept.values()) + LOG_MAX),
    }


def backup(dest):
    dest = Path(dest)
    need(not dest.exists() or not any(dest.iterdir()), "目标文件夹不是空的，请换一个新文件夹")
    need(not state()["正在运行任务"], "Tuffy 正在运行，等它结束再备份")
    dest.mkdir(parents=True, exist_ok=True)
    present = [d for d in DIAG if sh(f"[ -d {DATA}/{d} ] && echo y; true").strip() == "y"]
    print("拉取：" + "、".join(present), flush=True)
    for d in present:
        adb("pull", "-a", f"{DATA}/{d}", str(dest), timeout=7200)
    files = remote_files(present)
    bad = mismatched(dest, files)
    for _ in range(2):  # the log may have grown while the rest was copied: take those files again
        if not bad:
            break
        for p in bad:
            (dest / p).parent.mkdir(parents=True, exist_ok=True)
            adb("pull", "-a", f"{DATA}/{p}", str(dest / p), timeout=600)
        files.update(remote_files(bad))
        bad = mismatched(dest, {p: files[p] for p in bad})
    with open(dest / "SHA256SUMS.txt", "w", encoding="utf-8", newline="\n") as f:
        for p in sorted(files):
            size, mtime, digest = files[p]
            f.write(f"{digest}  {size}  {mtime}  {p}\n")
    summary = {
        "手机时间": sh("date").strip(),
        "目录": {d: {"文件数": sum(p.startswith(d + "/") for p in files),
                    "MB": round(sum(s for p, (s, _, _) in files.items() if p.startswith(d + "/")) / 2**20)} for d in present},
        "核对": "全部一致" if not bad else f"{len(bad)} 个文件与手机不一致：" + "、".join(bad[:10]),
        **estimate(files, int(sh("date +%s").strip())),
    }
    (dest / "summary.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    show(summary)
    need(not bad, "备份没有完全核对上，不要启用自动清理")
    print("备份完成并已核对。SHA256SUMS.txt 记有每个文件的手机端 SHA-256。")


def main(a):
    if a == ["status"]:
        show(state())
    elif a[:1] == ["log"] and len(a) <= 2:
        day = sh("date +%m-%d").strip()
        # The app rotates the log at 24 MB to ana_auto.1.log; today's first lines may be in that file.
        old = LOG.replace("ana_auto.log", "ana_auto.1.log")
        for line in sh(f"cat {old} {LOG} 2>/dev/null; true").splitlines():
            if line.startswith(day) and (len(a) == 1 or a[1] in line):
                print(line)
    elif a[:1] == ["check-backup"] and len(a) == 2:
        show(check_backup(a[1]))
    elif a[:1] == ["install"] and (len(a) == 3 or (len(a) == 4 and a[3] == "--dry-run")):
        install(a[1], a[2], len(a) == 4)
    elif a[:1] == ["backup"] and len(a) == 2:
        backup(a[1])
    else:
        sys.exit(__doc__)


if __name__ == "__main__":
    main(sys.argv[1:])
