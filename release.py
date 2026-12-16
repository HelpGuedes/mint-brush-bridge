"""Publishes a new version. Obtainium offers it to everyone who follows this repository.

    py release.py 0.2.0

First write what changed under "## 0.2.0" in CHANGELOG.md. This script then sets the version,
builds, tests and signs the APK here, puts it in apk/, commits, tags and pushes. GitHub then
builds and tests the code too, and publishes that APK (.github/workflows/release.yml).
"""
import re
import shutil
import subprocess
import sys
from pathlib import Path

import build

HERE = Path(__file__).resolve().parent


def git(*command):
    result = subprocess.run(["git", "-C", str(HERE), *command], capture_output=True, text=True)
    if result.returncode:
        sys.exit(f"git {command[0]} failed:\n{result.stderr}")
    return result.stdout.strip()


def notes(version):
    """What CHANGELOG.md says about one version, or nothing."""
    text = (HERE / "CHANGELOG.md").read_text("utf-8")
    found = re.search(rf"^## {re.escape(version)}\b.*?\n(.*?)(?=^## |\Z)", text, re.S | re.M)
    return found[1].strip() if found else ""


def place_apk():
    """Builds the signed APK into apk/, in place of the version before."""
    apk, official = build.main()
    if not official:
        sys.exit("Only the PC with the signing key can make a release")
    folder = HERE / "apk"
    shutil.rmtree(folder, ignore_errors=True)
    folder.mkdir()
    shutil.move(apk, folder / apk.name)


def main():
    if len(sys.argv) == 3 and sys.argv[1] == "--notes":
        print(notes(sys.argv[2]))
        return
    if len(sys.argv) != 2 or not re.fullmatch(r"\d+\.\d+\.\d+", sys.argv[1]):
        sys.exit("Which version? For example: py release.py 0.2.0")
    new = sys.argv[1]
    old, code = build.version()
    number = lambda text: [int(n) for n in text.split(".")]
    if number(new) <= number(old):
        sys.exit(f"{new} is not newer than {old}")
    if not notes(new):
        sys.exit(f'Write what changed under "## {new}" in CHANGELOG.md first')
    if git("branch", "--show-current") != "main":
        sys.exit("Releases come from the main branch")
    others = [line for line in git("status", "--porcelain").splitlines() if not line.endswith("CHANGELOG.md")]
    if others:
        sys.exit("Commit these first:\n" + "\n".join(others))

    manifest = HERE / "AndroidManifest.xml"
    before = manifest.read_text("utf-8")
    manifest.write_text(before.replace(f'versionName="{old}"', f'versionName="{new}"').replace(f'versionCode="{code}"', f'versionCode="{code + 1}"'), "utf-8", newline="\n")
    try:
        place_apk()
    except BaseException:
        manifest.write_text(before, "utf-8", newline="\n")
        raise
    git("add", "-A")
    git("commit", "-m", f"Release {new}")
    git("tag", f"v{new}")
    git("push", "--atomic", "origin", "main", f"v{new}")
    print(f"Pushed v{new}. GitHub publishes it in a minute or two.")


if __name__ == "__main__":
    main()
