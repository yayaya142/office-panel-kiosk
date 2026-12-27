#!/usr/bin/env python3
"""Heuristic pre-release gate. Report paths and rule names, never matching values."""
import argparse
import pathlib
import re
import subprocess
import sys
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
PATTERNS = {
    "private-key": rb"-----BEGIN (?:RSA |EC |OPENSSH |DSA |ENCRYPTED )?PRIVATE KEY-----",
    "github-token": rb"\b(?:gh[pousr]_[A-Za-z0-9]{30,}|github_pat_[A-Za-z0-9_]{50,})\b",
    "jwt": rb"\beyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\b",
    "cloud-key": rb"\b(?:AKIA|ASIA)[A-Z0-9]{16}\b|\bAIza[A-Za-z0-9_-]{35}\b",
    "service-token": rb"\b(?:xox[baprs]-[A-Za-z0-9-]{20,}|sk-[A-Za-z0-9_-]{30,})\b",
    "internal-path": rb"/workspace/" + rb"scratch/|/mnt/" + rb"data/",
    "private-diagnostic": rb"(?m)^Exported: \d{4}-\d{2}-\d{2}T[^\n]*\nAndroid ",
    "embedded-url-credentials": rb"""(?i)https?://[^\s/\\:@'"]+:[^\s/\\@'"]+@""",
}
PRIVATE_EXT = re.compile(r"(?i)\.(?:jks|p12|pfx|keystore|pem|key|log|sqlite|db|apk|dex|zip)$")
# APKs legitimately include classes.dex and third-party notices. Never allow private configs.
APK_PRIVATE_EXT = re.compile(r"(?i)\.(?:jks|p12|pfx|keystore|pem|key|log|sqlite|db)$")
EMAIL = re.compile(rb"\b[A-Za-z0-9_.%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b")
# Explicit synthetic URI parsing fixture and standard public domains only.
EXAMPLE_EMAILS = {b"evil.com@" + b"github.com"}
def private_path(path, apk=False):
    p = pathlib.PurePosixPath(path)
    name = p.name.lower()
    return bool((APK_PRIVATE_EXT if apk else PRIVATE_EXT).search(name)
                or name in {"local.properties", "signing.properties", "credentials.json", "secrets.yaml"}
                or (name.startswith(".env") and name != ".env.example")
                or any(part.lower() in {".private-signing", "secrets"} for part in p.parts)
                or "signing-password" in name or "keystore-password" in name)

def rules(data, source=False):
    found = [name for name, pattern in PATTERNS.items() if re.search(pattern, data)]
    # Binary strings may coincidentally look like addresses. Check source text only.
    if source and any(m.group() not in EXAMPLE_EMAILS for m in EMAIL.finditer(data)):
        found.append("email-address-review")
    return found

def self_test():
    for name, example in {
        "private-key": b"-----BEGIN " + b"PRIVATE KEY-----",
        "github-token": b"ghp_" + b"x" * 36,
        "jwt": b"eyJ" + b"a" * 15 + b"." + b"b" * 15 + b"." + b"c" * 15,
        "cloud-key": b"AK" + b"IA" + b"X" * 16,
        "service-token": b"sk-" + b"X" * 32,
        "internal-path": b"/workspace/" + b"scratch/example",
        "private-diagnostic": b"Exported: " + b"2000-01-01T12:00\nAndroid TEST",
        "embedded-url-credentials": b"http://" + b"example:password@" + b"example.test",
    }.items():
        assert name in rules(example), name
    assert not rules(b"Example broker port 1883; https://example.test")
    assert rules(b"example@" + b"example.test", True) == ["email-address-review"]
    assert private_path("secret.p12") and private_path(".env")
    assert not private_path("classes.dex", True)
    print("PASS privacy gate synthetic tests")

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=pathlib.Path)
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()
    if args.self_test:
        self_test()
    findings = []
    # Include new, non-ignored files so pre-build checks catch additions before git add.
    files = subprocess.check_output(["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard"], cwd=ROOT)
    paths = sorted(set(p.decode("utf-8") for p in files.split(b"\0") if p))
    apk_path = args.apk.resolve() if args.apk else None
    for rel in paths:
        path = ROOT / rel
        if not path.exists():
            continue  # removed from working tree
        if apk_path == path.resolve():
            continue  # explicit signed release asset scanned below
        if path.is_symlink() or private_path(rel):
            findings.append((rel, "private-or-non-source-path"))
            continue
        if path.is_file():
            if path.stat().st_size > 8 * 1024 * 1024:
                findings.append((rel, "oversized-source-review"))
                continue
            for rule in rules(path.read_bytes(), source=True):
                findings.append((rel, rule))
    if apk_path:
        with zipfile.ZipFile(apk_path) as archive:
            for entry in archive.infolist():
                if private_path(entry.filename, apk=True):
                    findings.append((entry.filename, "private-apk-entry"))
                if entry.file_size > 32 * 1024 * 1024:
                    findings.append((entry.filename, "oversized-apk-entry"))
                    continue
                for rule in rules(archive.read(entry)):
                    findings.append((entry.filename, rule))
    if findings:
        for path, rule in findings:
            print(f"FAIL {rule}: {path}", file=sys.stderr)
        return 1
    print(f"PASS privacy gate: {len(paths)} source paths" + (" and APK contents" if apk_path else ""))
    return 0

if __name__ == "__main__":
    sys.exit(main())
