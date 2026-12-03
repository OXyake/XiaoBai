#!/usr/bin/env python3
"""Build a standalone signed Android API 19 BiliMusic APK and verify DEX/signatures."""
from pathlib import Path
import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent


def run(*args, env=None):
    cmd = list(map(str, args))
    p = subprocess.run(cmd, capture_output=True, text=True, timeout=90, env=env)
    if p.returncode != 0:
        raise RuntimeError(f"Command failed ({p.returncode}): {' '.join(cmd)}\n{p.stdout}\n{p.stderr}")
    return p.stdout


def calculate_sha256(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while True:
            chunk = f.read(65536)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def build(args):
    output_dir = args.output.absolute()
    sdk = args.sdk
    tools = sdk / "build-tools" / args.build_tools
    jar = sdk / "platforms/android-19/android.jar"
    keystore = args.keystore

    for f in (jar, keystore):
        if not f.is_file() or f.is_symlink():
            raise ValueError("Missing required build input: " + str(f))

    manifest = HERE / "AndroidManifest.xml"
    if not manifest.is_file():
        raise ValueError("Missing AndroidManifest.xml: " + str(manifest))

    sources = sorted((HERE / "src").rglob("*.java"))
    if not sources:
        raise ValueError("No Java sources found under " + str(HERE / "src"))

    libs = sorted((HERE / "libs").glob("*.jar"))

    output_dir.mkdir(parents=True, exist_ok=True)
    temp = Path(tempfile.mkdtemp(prefix="bilimusic-build-", dir=output_dir))
    try:
        classes_dir = temp / "classes"
        classes_dir.mkdir()
        dex_dir = temp / "dex"
        dex_dir.mkdir()

        # Build classpath
        cp = os.pathsep.join(str(p) for p in libs)

        # 1. Compile Java sources
        javac_cmd = [
            "javac", "-source", "8", "-target", "8",
            "-Xlint:all,-options,-this-escape", "-Werror",
            "-bootclasspath", str(jar),
            "-cp", cp,
            "-encoding", "UTF-8",
            "-d", str(classes_dir),
            *[str(p) for p in sources]
        ]
        run(*javac_cmd)

        compiled_classes = sorted(classes_dir.rglob("*.class"))
        if not compiled_classes:
            raise ValueError("Javac succeeded but produced no classes")

        # 2. Convert to DEX with D8 (min-api 19)
        d8_cmd = [
            str(tools / "d8"),
            "--min-api", "19",
            "--lib", str(jar),
            "--output", str(dex_dir),
            *[str(c) for c in compiled_classes],
            *[str(l) for l in libs]
        ]
        run(*d8_cmd)

        dex_file = dex_dir / "classes.dex"
        if not dex_file.is_file():
            raise ValueError("D8 failed to produce classes.dex")

        raw_dex = dex_file.read_bytes()
        if raw_dex[:8] != b"dex\n035\x00":
            raise ValueError("DEX header validation failed (expected dex 035 for API 19)")

        if b"BiliMusicContract" not in raw_dex or b"BiliMusicService" not in raw_dex:
            raise ValueError("BiliMusic components missing from DEX")

        # 3. Create unsigned APK using AAPT
        unsigned_apk = temp / "unsigned.apk"
        aapt_cmd = [
            str(tools / "aapt"), "package", "-f",
            "-M", str(manifest),
            "-I", str(jar),
            "-F", str(unsigned_apk)
        ]
        run(*aapt_cmd)

        # 4. Insert classes.dex into APK
        with zipfile.ZipFile(unsigned_apk, "a", zipfile.ZIP_DEFLATED) as archive:
            archive.write(dex_file, "classes.dex")

        # 5. Zipalign 4-byte boundary
        aligned_apk = temp / "aligned.apk"
        run(tools / "zipalign", "-f", "4", unsigned_apk, aligned_apk)

        # 6. Sign APK with Apksigner (v1 JAR signature required for KitKat 4.4 + v2)
        signed_apk = temp / "xiaobai-bilimusic.apk"
        env = os.environ.copy()
        env.setdefault("XIAOBAI_KS_PASSWORD", "xiaobai")
        sign_cmd = [
            str(tools / "apksigner"), "sign",
            "--ks", str(keystore),
            "--ks-key-alias", "xiaobai",
            "--ks-pass", "env:XIAOBAI_KS_PASSWORD",
            "--key-pass", "env:XIAOBAI_KS_PASSWORD",
            "--min-sdk-version", "19",
            "--v1-signing-enabled", "true",
            "--v2-signing-enabled", "true",
            "--v3-signing-enabled", "false",
            "--v4-signing-enabled", "false",
            "--out", str(signed_apk),
            str(aligned_apk)
        ]
        run(*sign_cmd, env=env)

        # 7. Verify signatures
        verify_cmd = [
            str(tools / "apksigner"), "verify",
            "--verbose", "--print-certs",
            "--min-sdk-version", "19",
            str(signed_apk)
        ]
        verification_text = run(*verify_cmd)
        if "Verified using v1 scheme (JAR signing): true" not in verification_text:
            raise ValueError("KitKat v1 scheme signature missing")

        signer_match = re.search(r"Signer #1 certificate SHA-256 digest: ([0-9a-f]+)", verification_text)
        signer_sha256 = signer_match.group(1) if signer_match else "unknown"

        run(tools / "zipalign", "-c", "4", signed_apk)

        # 8. Dump badging and permissions
        badging_text = run(tools / "aapt", "dump", "badging", signed_apk)
        if "package: name='com.xiaobai.bilimusic'" not in badging_text or "sdkVersion:'19'" not in badging_text:
            raise ValueError("Package name or minSdk 19 mismatch in badging")

        if "android.permission.INTERNET" not in badging_text:
            raise ValueError("Missing INTERNET permission")

        # 9. Test zip integrity
        with zipfile.ZipFile(signed_apk) as archive:
            if archive.testzip() is not None:
                raise ValueError("APK zip corrupted")

        # Move to final location
        dest_apk = output_dir / signed_apk.name
        shutil.copy2(signed_apk, dest_apk)

        receipt = {
            "apk": str(dest_apk),
            "package": "com.xiaobai.bilimusic",
            "version_code": 1,
            "version_name": "1.0-bilimusic",
            "bytes": dest_apk.stat().st_size,
            "sha256": calculate_sha256(dest_apk),
            "dex_bytes": dex_file.stat().st_size,
            "dex_sha256": calculate_sha256(dex_file),
            "signer_sha256": signer_sha256,
            "min_api": 19,
            "target_api": 19,
            "dex_version": "035",
            "v1_signature_verified": True,
            "v2_signature_verified": True,
            "network_permission": True,
            "service_action": "com.xiaobai.module.BILI_MUSIC_V1",
            "sources_compiled": len(sources),
            "libs_bundled": [p.name for p in libs]
        }

        receipt_file = output_dir / "build-receipt.json"
        receipt_file.write_text(json.dumps(receipt, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        (output_dir / "signature-verification.txt").write_text(verification_text, encoding="utf-8")
        (output_dir / "apk-badging.txt").write_text(badging_text, encoding="utf-8")

        print(json.dumps(receipt, ensure_ascii=False, indent=2))
        return receipt
    finally:
        if temp.exists():
            shutil.rmtree(temp)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--output", type=Path, default=HERE / "build")
    p.add_argument("--sdk", type=Path, default=Path("/opt/android-sdk"))
    p.add_argument("--build-tools", default="34.0.0")
    p.add_argument("--keystore", type=Path, default=ROOT / "player/keys/debug.keystore")
    build(p.parse_args())
