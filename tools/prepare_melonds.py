#!/usr/bin/env python3
"""Prepare Retra's project-local melonDS checkout: the locked revision with
PokeDaisy's patches applied (third_party/patches/melonds-pokedaisy*.patch).

The patches port melonDS's OpenGL renderer to OpenGL ES 3, add frame skipping
for frames nobody sees, make NDS::Current a plain static, take ROMs as owned
buffers and fix a savestate field. They come from PokeDaisy (GPL-3.0-or-later,
https://pokedaisy.com); see THIRD_PARTY_NOTICES.md. Retra's own patch
(melonds-retra-compact-rewind.patch) lets rewind snapshots leave out the RAM a
DS cannot address.

Re-running is safe: tracked changes in third_party/melonDS are discarded and
the patches applied again from scratch.
"""
from __future__ import annotations

import hashlib
import pathlib
import shutil
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parents[1]
LOCK = ROOT / "third_party" / "melonDS.lock"
DEST = ROOT / "third_party" / "melonDS"
PATCH_DIR = ROOT / "third_party" / "patches"
# Applied in this order.
PATCHES = (
    "melonds-pokedaisy.patch",
    "melonds-pokedaisy-mmap.patch",
    "melonds-pokedaisy-metal.patch",
    "melonds-retra-compact-rewind.patch",
)


def read_lock() -> dict[str, str]:
    result: dict[str, str] = {}
    for raw in LOCK.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        key, sep, value = line.partition("=")
        if not sep:
            raise SystemExit(f"Invalid lock line: {raw}")
        result[key.strip()] = value.strip()
    if not result.get("repository") or not result.get("revision"):
        raise SystemExit("third_party/melonDS.lock must define repository and revision")
    return result


def run(*args: str, cwd: pathlib.Path | None = None) -> str:
    proc = subprocess.run(args, cwd=cwd, text=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if proc.returncode:
        sys.stderr.write(proc.stderr)
        raise SystemExit(proc.returncode)
    return proc.stdout.strip()


def patch_digest() -> str:
    digest = hashlib.sha256()
    for name in PATCHES:
        digest.update(name.encode())
        digest.update((PATCH_DIR / name).read_bytes())
    return digest.hexdigest()


def main() -> None:
    lock = read_lock()
    repo = lock["repository"]
    revision = lock["revision"].lower()

    git = shutil.which("git")
    if not git:
        raise SystemExit("Git is required to prepare the locked melonDS source checkout")
    for name in PATCHES:
        if not (PATCH_DIR / name).is_file():
            raise SystemExit(f"Missing patch third_party/patches/{name}")

    if not DEST.exists():
        DEST.parent.mkdir(parents=True, exist_ok=True)
        run(git, "clone", "--filter=blob:none", "--no-checkout", repo, str(DEST))
    elif not (DEST / ".git").exists():
        raise SystemExit(f"{DEST} exists but is not a Git checkout; move it aside and rerun")

    # The patches are against melonDS's own line endings. Git's autocrlf (the
    # Windows default) would turn LF files into CRLF and make them fail, so
    # this checkout keeps the bytes as committed, and the index is dropped so
    # the reset below writes every file again with that setting.
    run(git, "config", "core.autocrlf", "false", cwd=DEST)
    subprocess.run([git, "rm", "-r", "-q", "--cached", "."], cwd=DEST,
                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

    known = subprocess.run([git, "cat-file", "-e", f"{revision}^{{commit}}"], cwd=DEST,
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode == 0
    if not known:
        run(git, "fetch", "--depth=1", "origin", revision, cwd=DEST)
    # Back to the pristine revision (drops earlier patches and any edits).
    run(git, "checkout", "--force", "--detach", revision, cwd=DEST)
    run(git, "reset", "--hard", revision, cwd=DEST)
    actual = run(git, "rev-parse", "HEAD", cwd=DEST).lower()
    if actual != revision:
        raise SystemExit(f"melonDS revision mismatch: expected {revision}, got {actual}")

    for name in PATCHES:
        patch = str(PATCH_DIR / name)
        run(git, "apply", "--check", "--whitespace=nowarn", patch, cwd=DEST)
        run(git, "apply", "--whitespace=nowarn", patch, cwd=DEST)

    (DEST / ".retra-melonds-revision").write_text(f"{revision}\npatches={patch_digest()}\n", encoding="utf-8")
    print(f"melonDS ready at {revision} with {len(PATCHES)} patches")


if __name__ == "__main__":
    main()
