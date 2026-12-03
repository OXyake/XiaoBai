#!/usr/bin/env python3
"""Build a standalone signed Android API 19 Voice ASR APK (com.xiaobai.voice) using iFlytek WebSocket."""
from pathlib import Path
import argparse
import hashlib
import json
import os
import shutil
import subprocess
import sys
import tempfile
import zipfile
import re
import xml.etree.ElementTree as ET

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
MODULE = ROOT / "module-api"


def run(*args, env=None):
    cmd = list(map(str, args))
    p = subprocess.run(cmd, capture_output=True, text=True, timeout=90, env=env)
    if p.returncode != 0:
        raise RuntimeError(f"Command failed ({p.returncode}): {' '.join(cmd)}\n{p.stdout}\n{p.stderr}")
    return p.stdout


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

    libs = sorted((HERE / "libs").glob("*.jar"))
    manifest_root = ET.parse(manifest).getroot()
    android = "{http://schemas.android.com/apk/res/android}"
    version = int(manifest_root.attrib[android + "versionCode"])
    package = manifest_root.attrib["package"]
    inputs = [manifest, Path(__file__).resolve(), MODULE / "aidl/com/xiaobai/module/IVoiceModule.aidl"]
    inputs += sorted((HERE / "src").rglob("*.java")) + libs
    input_hashes = {str(p.relative_to(ROOT)): hashlib.sha256(p.read_bytes()).hexdigest() for p in inputs}
    output_dir.mkdir(parents=True, exist_ok=True)
    temp = Path(tempfile.mkdtemp(prefix="voice-build-", dir=output_dir))

    try:
        classes_dir = temp / "classes"
        classes_dir.mkdir()
        dex_dir = temp / "dex"
        dex_dir.mkdir()
        gen_dir = temp / "generated"
        gen_dir.mkdir()

        # 1. Compile AIDL
        aidl_tool = tools / "aidl"
        aidl_file = MODULE / "aidl/com/xiaobai/module/IVoiceModule.aidl"
        run(aidl_tool, "--lang=java", "--min_sdk_version=19",
            "-I" + str(MODULE / "aidl"), "-p" + str(jar.parent / "framework.aidl"),
            "-o" + str(gen_dir), str(aidl_file))

        # 2. Compile Java sources
        sources = sorted((HERE / "src").rglob("*.java")) + sorted(gen_dir.rglob("*.java"))
        cp = os.pathsep.join([str(jar)] + [str(p) for p in libs])

        javac_cmd = [
            "javac", "-parameters", "-source", "8", "-target", "8",
            "-Xlint:all,-options,-this-escape", "-nowarn",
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

        # 3. D8 min-api 19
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
        raw_dex = dex_file.read_bytes()
        if raw_dex[:8] != b"dex\n035\x00":
            raise ValueError("DEX header validation failed (expected dex 035 for API 19)")

        # 4. Create unsigned APK
        unsigned_apk = temp / "unsigned.apk"
        run(tools / "aapt", "package", "-f", "-M", str(manifest), "-I", str(jar), "-F", str(unsigned_apk))

        # 5. Insert DEX
        with zipfile.ZipFile(unsigned_apk, "a", zipfile.ZIP_DEFLATED) as archive:
            archive.write(dex_file, "classes.dex")

        # 6. Zipalign
        aligned_apk = temp / "aligned.apk"
        run(tools / "zipalign", "-f", "4", unsigned_apk, aligned_apk)

        # 7. Sign APK
        signed_apk = output_dir / "xiaobai-voice.apk"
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

        # 8. Verify
        verify_output = run(tools / "apksigner", "verify", "--verbose", "--print-certs",
                            "--min-sdk-version", "19", str(signed_apk))
        if "Verified using v1 scheme (JAR signing): true" not in verify_output:
            raise ValueError("KitKat v1 JAR signing verification failed")

        run(tools / "zipalign", "-c", "4", signed_apk)
        badging = run(tools / "aapt", "dump", "badging", signed_apk)
        if f"package: name='{package}' versionCode='{version}'" not in badging:
            raise ValueError("APK identity mismatch")
        required = ("android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE", "com.xiaobai.permission.LOCAL_MODULE")
        for permission in required:
            if f"uses-permission: name='{permission}'" not in badging:
                raise ValueError("Missing permission: " + permission)
        if "sdkVersion:'19'" not in badging or "targetSdkVersion:'19'" not in badging:
            raise ValueError("APK SDK mismatch")
        if input_hashes != {str(p.relative_to(ROOT)): hashlib.sha256(p.read_bytes()).hexdigest() for p in inputs}:
            raise ValueError("Build inputs changed during compilation")
        (output_dir / "signature-verification.txt").write_text(verify_output)
        (output_dir / "apk-badging.txt").write_text(badging)
        sha256 = hashlib.sha256(signed_apk.read_bytes()).hexdigest()
        receipt = {
            "apk": str(signed_apk),
            "package": package,
            "version_code": version,
            "version_name": manifest_root.attrib[android + "versionName"],
            "source_sha256": input_hashes,
            "signer_sha256": re.search(r"certificate SHA-256 digest: (\S+)", verify_output).group(1),
            "bytes": signed_apk.stat().st_size,
            "sha256": sha256,
            "min_api": 19,
            "dex": "035",
            "v1_signature_verified": True,
            "network_permission": True
        }
        (output_dir / "build-receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
        print(json.dumps(receipt, indent=2))
        return receipt
    finally:
        if temp.exists():
            shutil.rmtree(temp)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=HERE / "build")
    parser.add_argument("--sdk", type=Path, default=Path("/opt/android-sdk"))
    parser.add_argument("--build-tools", default="34.0.0")
    parser.add_argument("--keystore", type=Path, default=ROOT / "player/keys/debug.keystore")
    build(parser.parse_args())
