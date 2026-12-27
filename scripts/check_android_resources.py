"""Check tracked Android files and hashes for approved resources."""
import hashlib
import json
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def unique_paths(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("Duplicate binary resource path")
        result[key] = value
    return result


BLOCKED = re.compile(
    r"(^|/)(?:dist/|\.env(?:\.|$)|(?:local|keystore|signing)\.properties$|sha256sums\.txt$)"
    r"|\.(?:apk|apks|aab|idsig|jks|keystore|p12|pfx|pkcs12|pem|pk8|key)(?:\.|$)",
    re.I,
)
PRIVATE = re.compile(
    rb"-----BEGIN (?:[A-Z0-9 ]+ )?PRIVATE KEY-----"
    rb"|^\s*(?:storePassword|keyPassword|signingPassword)\s*[:=]\s*\S",
    re.I | re.M,
)


def git(*args: str) -> bytes:
    return subprocess.run(
        ["git", *args], cwd=ROOT, check=True, capture_output=True, timeout=30,
    ).stdout


def blob(ref: str, limit: int) -> bytes:
    if int(git("cat-file", "-s", ref)) > limit:
        raise ValueError("文件超过允许大小")
    return git("cat-file", "blob", ref)


RESOURCES = "scripts/android_resources.json"
TEXT_LIMIT = 1024 * 1024
RESOURCE_LIMIT = 8 * TEXT_LIMIT
# 只允许登记工程中使用的图片、字体以及确切位置的包装器和信任库。
RESOURCE_PATH = re.compile(
    r"app/src/main/(?:ic_launcher-playstore\.png|"
    r"assets/blog/(?:[\w-]+\.ttf|katex/fonts/[\w-]+\.woff2)|"
    r"res/(?:font/[\w-]+\.ttf|(?:drawable|mipmap)(?:-[\w-]+)?/[\w-]+\.(?:png|webp|jpg)))"
    r"|gradle/wrapper/gradle-wrapper\.jar|component/src/main/res/raw/hita\.bks",
    re.ASCII,
)
HEADERS = {
    ".png": b"\x89PNG\r\n\x1a\n", ".jpg": b"\xff\xd8\xff", ".webp": b"RIFF",
    ".woff2": b"wOF2", ".ttf": b"\x00\x01\x00\x00", ".jar": b"PK\x03\x04", ".bks": b"\x00\x00\x00\x02",
}


def resource_pins(data: bytes) -> dict[str, str]:
    pins = json.loads(data.decode("utf-8"), object_pairs_hook=unique_paths)
    if not isinstance(pins, dict):
        raise ValueError("Expected a resource dictionary")
    for name, digest in pins.items():
        if not RESOURCE_PATH.fullmatch(name) or not isinstance(digest, str) or not re.fullmatch("[0-9a-f]{64}", digest):
            raise ValueError("Android 资源清单包含未允许的路径或无效 SHA-256")
    return pins


def check_file(path: str, mode: bytes, oid: str, *, expected: str | None = None, reader=None) -> None:
    if mode not in {b"100644", b"100755"} or BLOCKED.search(path):
        raise ValueError("禁止提交安装包、签名材料、本地配置、符号链接或子模块")
    data = (reader or blob)(oid, RESOURCE_LIMIT if expected else TEXT_LIMIT)
    if PRIVATE.search(data):
        raise ValueError("发现疑似签名材料")
    if expected is not None:
        if mode != b"100644" or not RESOURCE_PATH.fullmatch(path):
            raise ValueError("仅允许登记的普通 Android 资源文件")
        suffix = Path(path).suffix
        if not data.startswith(HEADERS[suffix]) or (suffix == ".webp" and data[8:12] != b"WEBP"):
            raise ValueError("Android 资源类型不符")
        if hashlib.sha256(data).hexdigest() != expected:
            raise ValueError("Android 资源 SHA-256 不符")
        return
    if RESOURCE_PATH.fullmatch(path) or b"\0" in data or data.startswith(b"PK\x03\x04"):
        raise ValueError("发现未登记的 Android 资源或二进制文件")
    try:
        data.decode("utf-8")
    except UnicodeDecodeError as exc:
        raise ValueError("仅接受 UTF-8 文本") from exc


def check_index() -> int:
    entries = {}
    for entry in git("ls-files", "--stage", "-z").split(b"\0"):
        if not entry:
            continue
        meta, path = entry.split(b"\t", 1)
        mode, oid, stage = meta.split()
        if stage != b"0":
            raise ValueError("Git 索引有未解决的冲突")
        entries[path.decode("utf-8", errors="surrogateescape")] = mode, oid.decode("ascii")
    if RESOURCES not in entries:
        raise ValueError("Git 索引缺少资源摘要清单")

    # 同一个进程逐项读取暂存的 blob，先看长度再读取内容，避免按工作区内容放行。
    with subprocess.Popen(["git", "cat-file", "--batch"], cwd=ROOT,
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL) as proc:
        def read(oid: str, limit: int) -> bytes:
            proc.stdin.write(oid.encode("ascii") + b"\n")
            proc.stdin.flush()
            header = proc.stdout.readline().split()
            if len(header) != 3 or header[:2] != [oid.encode("ascii"), b"blob"] or not header[2].isdigit():
                raise ValueError("Git 索引对象不可读取")
            size = int(header[2])
            if size > limit:
                raise ValueError("文件超过允许大小")
            data = proc.stdout.read(size)
            if len(data) != size or proc.stdout.read(1) != b"\n":
                raise ValueError("Git 索引对象不完整")
            return data

        pins = resource_pins(read(entries[RESOURCES][1], TEXT_LIMIT))
        if pins.keys() - entries.keys():
            raise ValueError("Android 资源清单中存在未跟踪的文件")
        for path, (mode, oid) in entries.items():
            try:
                check_file(path, mode, oid, expected=pins.get(path), reader=read)
            except ValueError as exc:
                raise ValueError(f"{path!r} 未通过检查，{exc}") from exc
        proc.stdin.close()
        if proc.wait(timeout=30):
            raise ValueError("Git 索引读取失败")
    return len(entries)


if __name__ == "__main__":
    try:
        print(f"Verified {check_index()} tracked files")
    except (ValueError, OSError, subprocess.SubprocessError) as exc:
        sys.exit(f"Android resource check failed: {exc}")
