"""Tests and builds the Mint Brush Bridge APK with Android's own tools. No Gradle.

    py build.py

Needs Python 3.8, a JDK (17 or newer) and the Android SDK with one platform and
one build-tools version. Android Studio brings all of that.

Signing: MBB_KEYSTORE and MBB_KEYSTORE_PASSWORD, as the release workflow sets them,
or the folder ../mint-brush-signing. Without either the APK is signed with a throwaway
key and called "unofficial": it works, but cannot update a released version.
"""
import os
import re
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
BUILD = HERE / "build"
SIGNING = HERE.parent / "mint-brush-signing"
EXE = ".exe" if os.name == "nt" else ""


def version():
    """(name, code) from the manifest, the only place they are written."""
    text = (HERE / "AndroidManifest.xml").read_text("utf-8")
    return re.search(r'versionName="([^"]+)"', text)[1], int(re.search(r'versionCode="(\d+)"', text)[1])


def newest(folder, pattern):
    """The highest released version in an SDK folder; previews and extensions do not match."""
    found = [(tuple(int(n) for n in re.findall(r"\d+", p.name)), p) for p in folder.glob("*") if re.fullmatch(pattern, p.name)]
    if not found:
        sys.exit(f"Nothing installed in {folder}. Install it with Android Studio's SDK Manager.")
    return max(found)[1]


def run(*command, secret=None):
    env = dict(os.environ, MBB_SIGN=secret) if secret else None
    result = subprocess.run([str(c) for c in command], capture_output=True, text=True, env=env)
    if result.returncode:
        sys.exit(f"{Path(str(command[0])).name} failed:\n{result.stdout}{result.stderr}")
    return result.stdout


def signing_key(java):
    """(keystore, password, official)"""
    if os.environ.get("MBB_KEYSTORE"):
        return Path(os.environ["MBB_KEYSTORE"]), os.environ["MBB_KEYSTORE_PASSWORD"], True
    if (SIGNING / "release.keystore").exists():
        return SIGNING / "release.keystore", (SIGNING / "password.txt").read_text().strip(), True
    key = BUILD / "throwaway.keystore"
    run(java / f"keytool{EXE}", "-genkeypair", "-keystore", key, "-storepass", "android", "-alias", "throwaway", "-keyalg", "RSA", "-keysize", "2048",
        "-validity", "10000", "-dname", "CN=Unofficial build")
    return key, "android", False


def main():
    sdk = Path(os.environ.get("ANDROID_HOME") or Path(os.environ.get("LOCALAPPDATA", "")) / "Android/Sdk")
    tools = newest(sdk / "build-tools", r"\d+\.\d+\.\d+")
    android = newest(sdk / "platforms", r"android-\d+(\.\d+)?") / "android.jar"
    java = Path(os.environ.get("JAVA_HOME") or "C:/Program Files/Android/Android Studio/jbr") / "bin"
    print(f"{android.parent.name}, build-tools {tools.name}")

    shutil.rmtree(BUILD, ignore_errors=True)
    for name in ("test", "gen", "classes", "dex"):
        (BUILD / name).mkdir(parents=True)
    package = HERE / "src/com/mintbristle/brush"
    javac = [java / f"javac{EXE}", "-encoding", "UTF-8", "-Xlint:-options", "-nowarn"]

    # The parts without Android are tested right here.
    run(*javac, "-d", BUILD / "test", package / "BrushCodec.java", package / "GlassesMessages.java", HERE / "test/com/mintbristle/brush/CodecTest.java")
    print(run(java / f"java{EXE}", "-cp", BUILD / "test", "com.mintbristle.brush.CodecTest").strip())

    run(tools / f"aapt2{EXE}", "compile", "--dir", HERE / "res", "-o", BUILD / "res.zip")
    run(tools / f"aapt2{EXE}", "link", "-I", android, "--manifest", HERE / "AndroidManifest.xml", "--java", BUILD / "gen", "-o", BUILD / "base.apk", BUILD / "res.zip")
    run(*javac, "-source", "17", "-target", "17", "-cp", android, "-d", BUILD / "classes", *package.glob("*.java"), *(BUILD / "gen").rglob("*.java"))
    run(java / f"java{EXE}", "-cp", tools / "lib/d8.jar", "com.android.tools.r8.D8", "--release", "--min-api", "26", "--lib", android,
        "--output", BUILD / "dex", *(BUILD / "classes").rglob("*.class"))
    with zipfile.ZipFile(BUILD / "base.apk", "a", zipfile.ZIP_DEFLATED) as apk:
        apk.write(BUILD / "dex/classes.dex", "classes.dex")
    run(tools / f"zipalign{EXE}", "-f", "4", BUILD / "base.apk", BUILD / "aligned.apk")

    key, password, official = signing_key(java)
    out = HERE / f"mint-brush-bridge-{version()[0]}{'' if official else '-unofficial'}.apk"
    signer = [java / f"java{EXE}", "-jar", tools / "lib/apksigner.jar"]
    run(*signer, "sign", "--ks", key, "--ks-pass", "env:MBB_SIGN", "--out", out, BUILD / "aligned.apk", secret=password)
    certificate = re.search(r"SHA-256 digest: (\w+)", run(*signer, "verify", "--print-certs", out))[1]
    Path(f"{out}.idsig").unlink(missing_ok=True)
    print(f"{out.name}, {out.stat().st_size} bytes\nsigned by {certificate}")


if __name__ == "__main__":
    main()
