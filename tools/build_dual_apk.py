#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Cross-platform (Windows/macOS/Linux) dual-edition APK builder for MiniIME Lite & Pro.
Mirrors tools/build_apk.sh step-for-step:
  [0/7] MENC-Seal v2 asset packing (open assets plaintext + SHA-256 manifest,
        3 proprietary assets AES-256-GCM + HKDF + cert-bound + native MK shares)
  [1/7] aapt2 compile (+ Pro strings overlay for MiniIME Pro)
  [2/7] aapt2 link (+ --rename-manifest-package com.minime.ime.pro for Pro)
  [3/7] javac --release 8 (with BuildFlags.REQUIRE_NATIVE_INTEGRITY & IS_PRO)
  [4/7] R8 release shrink & obfuscate (+ archive mapping-VERSION-EDITION.txt)
  [5/7] NDK 3-ABI clang (arm64-v8a w/ runtime ARMv8.2 sdot, armeabi-v7a, x86_64,
        16 KB page alignment, hidden symbols, cert + package anti-repackaging guard)
  [6/7] Package APK (store lib/*.so uncompressed for 16 KB Android 15+ mmap)
  [7/7] zipalign -P 16 4 + apksigner sign & verify
"""
import argparse
import os
import re
import secrets
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path


def run(cmd, env=None, capture=False):
    r = subprocess.run(
        [str(c) for c in cmd],
        env=env,
        capture_output=capture,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    if r.returncode != 0:
        msg = (r.stderr or r.stdout or "") if capture else ""
        raise RuntimeError(f"Command failed (rc={r.returncode}): {' '.join(map(str, cmd))}\n{msg}")
    return r.stdout if capture else ""


def find_exe(base: Path, name: str) -> Path:
    for cand in (base / f"{name}.exe", base / f"{name}.bat", base / f"{name}.cmd", base / name):
        if cand.exists():
            return cand
    raise FileNotFoundError(f"{name} not found in {base}")


def extract_cert_sha256(keytool: Path, ks: Path, ks_pass: str, alias: str) -> str:
    cmd = [keytool, "-list", "-v", "-keystore", ks, "-storepass", ks_pass]
    if alias:
        cmd += ["-alias", alias]
    out = run(cmd, capture=True)
    m = re.search(r"SHA256:\s*([0-9A-Fa-f:]+)", out)
    if not m:
        raise RuntimeError(f"Failed to parse SHA256 from keytool output:\n{out}")
    h = m.group(1).replace(":", "").lower()
    if len(h) != 64:
        raise RuntimeError(f"Unexpected SHA256 length: {h}")
    return h


def build_edition(edition: str, args) -> Path:
    root = Path(args.root).resolve()
    app = root / "app/src/main"
    manifest = app / "AndroidManifest.xml"
    m_ver = re.search(r'android:versionName="([^"]+)"', manifest.read_text(encoding="utf-8"))
    ver = m_ver.group(1) if m_ver else "dev"

    is_pro = (edition == "pro")
    pkg = "com.minime.ime.pro" if is_pro else "com.minime.ime"
    out = root / f"build_{edition}"
    if out.exists():
        shutil.rmtree(out)
    for sub in ("res", "classes", "dex", "gen/com/minime/ime", "packer_classes", "notices/licenses"):
        (out / sub).mkdir(parents=True, exist_ok=True)

    shutil.copy2(root / "NOTICE", out / "notices/NOTICE.txt")
    for lic in (root / "tools/lexicon/licenses").iterdir():
        if lic.is_file():
            shutil.copy2(lic, out / "notices/licenses" / lic.name)

    jdk_bin = Path(args.java_home) / "bin"
    bt = Path(args.build_tools)
    ndk = Path(args.ndk_dir)
    android_jar = Path(args.android_jar)
    env = os.environ.copy()
    env["JAVA_HOME"] = str(Path(args.java_home))
    env["PATH"] = str(jdk_bin) + os.pathsep + env.get("PATH", "")

    java = find_exe(jdk_bin, "java")
    javac = find_exe(jdk_bin, "javac")
    keytool = find_exe(jdk_bin, "keytool")
    aapt2 = find_exe(bt, "aapt2")
    zipalign = find_exe(bt, "zipalign")
    apksigner = find_exe(bt, "apksigner")

    ks = Path(args.keystore)
    is_release = bool(args.keystore)
    ks_pass = args.ks_pass
    key_pass = args.key_pass or ks_pass
    alias = args.key_alias

    cert_hex = extract_cert_sha256(keytool, ks, ks_pass, alias)
    cert_def = []
    if is_release:
        mask = secrets.randbelow(254) + 1
        cbytes = ",".join(f"0x{(int(cert_hex[i:i+2], 16) ^ mask):02x}u" for i in range(0, 64, 2))
        cert_def = [f"-DMINIIME_CERT_BYTES={cbytes}", f"-DMINIIME_CERT_MASK=0x{mask:02x}u"]

    # Stage assets
    asset_src = app / "assets"
    if is_pro:
        pro_model = Path(args.pro_model) if args.pro_model else (root / "models/reranker-12m.safetensors")
        if not pro_model.is_file():
            raise FileNotFoundError(f"Pro model not found: {pro_model}")
        staged = out / "assets_pro_src"
        shutil.copytree(asset_src, staged)
        shutil.copy2(pro_model, staged / "reranker-4m.safetensors")
        asset_src = staged

    # [0/7] MencPacker
    print(f"\n=== Building MiniIME {ver} [{edition.upper()}] ({pkg}) ===", flush=True)
    print("[0/7] pack assets (MENC-Seal v2)", flush=True)
    packer_srcs = [
        app / "java/com/minime/ime/BuildFlags.java",
        app / "java/com/minime/ime/AppStrings.java",
        app / "java/com/minime/ime/NeuralReranker.java",
        app / "java/com/minime/ime/ProtectedAssetStore.java",
        root / "tools/MencPacker.java",
    ]
    run([javac, "-encoding", "UTF-8", "-d", out / "packer_classes"] + packer_srcs, env=env)
    run([
        java, "-cp", out / "packer_classes", "MencPacker",
        asset_src, out / "assets_packed", out / "menc_key_fragments.h", "random", cert_hex,
    ], env=env)
    asset_dir = out / "assets_packed"
    menc_cflags = [f"-I{out}", "-DMINIIME_HAVE_MENC_FRAGMENTS=1"]

    # [1/7] aapt2 compile
    print("[1/7] aapt2 compile", flush=True)
    run([aapt2, "compile", "--dir", app / "res", "-o", out / "res/resources.zip"], env=env)
    extra_link = []
    if is_pro:
        res_pro = out / "res_pro/values"
        res_pro.mkdir(parents=True, exist_ok=True)
        (res_pro / "strings.xml").write_text(
            '<?xml version="1.0" encoding="utf-8"?>\n'
            "<resources>\n"
            '    <string name="app_name">MiniIME Pro</string>\n'
            '    <string name="import_dict_label">导入到 MiniIME Pro 词库</string>\n'
            "</resources>\n",
            encoding="utf-8",
        )
        run([aapt2, "compile", "--dir", out / "res_pro", "-o", out / "res/resources_pro.zip"], env=env)
        extra_link = ["--rename-manifest-package", pkg, "-R", out / "res/resources_pro.zip"]

    # [2/7] aapt2 link
    print(f"[2/7] aapt2 link ({pkg})", flush=True)
    run([
        aapt2, "link",
        "-o", out / "base.apk",
        "-I", android_jar,
        "--manifest", manifest,
        "-A", asset_dir,
        "-A", out / "notices",
        "--java", out / "gen",
        "--min-sdk-version", "21",
        "--target-sdk-version", "34",
        "--auto-add-overlay",
    ] + extra_link + [out / "res/resources.zip"], env=env)

    # [3/7] javac
    print("[3/7] javac", flush=True)
    req_int = "true" if is_release else "false"
    (out / "gen/com/minime/ime/BuildFlags.java").write_text(
        "package com.minime.ime;\n"
        "final class BuildFlags {\n"
        f"    static final boolean REQUIRE_NATIVE_INTEGRITY = {req_int};\n"
        f"    static final boolean IS_PRO = {'true' if is_pro else 'false'};\n"
        "    private BuildFlags() {}\n"
        "}\n",
        encoding="utf-8",
    )
    java_srcs = [p for p in (app / "java").rglob("*.java") if p.name != "BuildFlags.java"]
    java_srcs += list((out / "gen").rglob("*.java"))
    src_list = out / "sources.txt"
    src_list.write_text("\n".join(str(p).replace("\\", "/") for p in java_srcs), encoding="utf-8")
    run([javac, "--release", "8", "-encoding", "UTF-8", "-classpath", android_jar, "-d", out / "classes", f"@{src_list}"], env=env)

    # [4/7] R8
    print("[4/7] R8 shrink & obfuscate", flush=True)
    cls_files = list((out / "classes").rglob("*.class"))
    cls_list = out / "classes.txt"
    cls_list.write_text("\n".join(str(p).replace("\\", "/") for p in cls_files), encoding="utf-8")
    out_dir = Path(args.out_dir).resolve()
    out_dir.mkdir(parents=True, exist_ok=True)
    apk_out = out_dir / f"MiniIME-{ver}-{edition}.apk"
    map_out = out_dir / f"mapping-{ver}-{edition}.txt"
    run([
        java, "-cp", bt / "lib/d8.jar", "com.android.tools.r8.R8",
        "--release", "--min-api", "21", "--lib", android_jar,
        "--pg-conf", root / "app/proguard-rules.pro",
        "--pg-map-output", out / "mapping.txt",
        "--output", out / "dex", f"@{cls_list}",
    ], env=env)
    shutil.copy2(out / "mapping.txt", map_out)

    # [5/7] NDK 3-ABI native JNI
    print("[5/7] NDK 3-ABI JNI (ARMv8.2 sdot + MENC-Seal v2 + cert/pkg guard)", flush=True)
    tc_bins = list((ndk / "toolchains/llvm/prebuilt").glob("*/bin"))
    if not tc_bins:
        raise FileNotFoundError(f"NDK clang toolchain not found under {ndk}")
    clang = find_exe(tc_bins[0], "clang")
    common = [
        "-O3", "-shared", "-fPIC", "-fvisibility=hidden",
        "-ffunction-sections", "-fdata-sections", "-Wall", "-Wextra",
        "-Wl,--gc-sections", "-Wl,-z,relro", "-Wl,-z,now",
        "-Wl,-z,max-page-size=16384", "-Wl,--exclude-libs,ALL", "-s",
    ]
    if is_pro:
        common.append("-DMINIIME_PKG_PRO=1")
    jni_src = app / "jni/minime_lm.c"
    abis = [
        ("arm64-v8a", ["--target=aarch64-linux-android21"]),
        ("armeabi-v7a", ["--target=armv7a-linux-androideabi21", "-mfpu=neon"]),
        ("x86_64", ["--target=x86_64-linux-android21"]),
    ]
    for abi, target_flags in abis:
        abi_dir = out / "native/lib" / abi
        abi_dir.mkdir(parents=True, exist_ok=True)
        so_path = abi_dir / "libminime_lm.so"
        run([clang] + target_flags + common + cert_def + menc_cflags + [jni_src, "-lm", "-o", so_path], env=env)
        print(f"  {abi:14s}: {so_path.stat().st_size:,} B", flush=True)

    # [6/7] Package APK (classes.dex deflated, lib/*.so STORED uncompressed for 16KB mmap)
    print("[6/7] package APK", flush=True)
    unsigned_apk = out / "unsigned.apk"
    shutil.copy2(out / "base.apk", unsigned_apk)
    with zipfile.ZipFile(unsigned_apk, "a") as zf:
        zf.write(out / "dex/classes.dex", "classes.dex", compress_type=zipfile.ZIP_DEFLATED)
        for abi, _ in abis:
            so_path = out / "native/lib" / abi / "libminime_lm.so"
            zf.write(so_path, f"lib/{abi}/libminime_lm.so", compress_type=zipfile.ZIP_STORED)

    # [7/7] zipalign -P 16 4 + apksigner
    print("[7/7] zipalign -P 16 + apksigner", flush=True)
    aligned_apk = out / "aligned.apk"
    run([zipalign, "-f", "-P", "16", "4", unsigned_apk, aligned_apk], env=env)
    run([zipalign, "-c", "-P", "16", "4", aligned_apk], env=env)

    sign_cmd = [apksigner, "sign", "--ks", ks, "--ks-pass", f"pass:{ks_pass}", "--key-pass", f"pass:{key_pass}"]
    if alias:
        sign_cmd += ["--ks-key-alias", alias]
    sign_cmd += ["--out", apk_out, aligned_apk]
    run(sign_cmd, env=env)

    verify_out = run([apksigner, "verify", "--print-certs", apk_out], env=env, capture=True)
    for ln in verify_out.splitlines()[:4]:
        print("  " + ln, flush=True)
    print(f"BUILT: {apk_out} ({apk_out.stat().st_size / 1048576:.2f} MB) | mapping: {map_out.name}", flush=True)
    return apk_out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--root", default=str(Path(__file__).resolve().parent.parent))
    ap.add_argument("--edition", choices=["lite", "pro", "both"], default="both")
    ap.add_argument("--out-dir", default=os.environ.get("OUT_DIR", "."))
    ap.add_argument("--java-home", default=os.environ.get("JAVA_HOME", ""))
    ap.add_argument("--build-tools", default=os.environ.get("BUILD_TOOLS", ""))
    ap.add_argument("--android-jar", default=os.environ.get("ANDROID_JAR", ""))
    ap.add_argument("--ndk-dir", default=os.environ.get("ANDROID_NDK_HOME", os.environ.get("NDK_HOME", "")))
    ap.add_argument("--keystore", default=os.environ.get("RELEASE_KEYSTORE", ""))
    ap.add_argument("--key-alias", default=os.environ.get("RELEASE_KEY_ALIAS", ""))
    ap.add_argument("--ks-pass", default=os.environ.get("RELEASE_KS_PASS", ""))
    ap.add_argument("--key-pass", default=os.environ.get("RELEASE_KEY_PASS", ""))
    ap.add_argument("--pro-model", default="")
    args = ap.parse_args()

    editions = ["lite", "pro"] if args.edition == "both" else [args.edition]
    for ed in editions:
        build_edition(ed, args)


if __name__ == "__main__":
    main()
