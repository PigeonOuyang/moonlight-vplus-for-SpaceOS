"""Supply unchanged, built ARM64 libraries to an Android-only emulator test APK.

The Gradle Java/Kotlin APK must already exist. Sign and align the returned APK
with the normal debug tools before installing it. This is test packaging only.
"""
import argparse
from pathlib import Path
from zipfile import ZipFile, ZIP_STORED

parser = argparse.ArgumentParser()
parser.add_argument("--android-apk", type=Path, required=True)
parser.add_argument("--spatial-apk", type=Path, required=True)
parser.add_argument("--output", type=Path, required=True)
args = parser.parse_args()
if args.output.exists():
    raise SystemExit(f"Use a fresh output path: {args.output}")
with ZipFile(args.spatial_apk) as spatial:
    libraries = [item for item in spatial.infolist()
                 if item.filename.startswith("lib/arm64-v8a/") and item.filename.endswith(".so")]
    if not any(item.filename.endswith("/libmoonlight-core.so") for item in libraries):
        raise SystemExit("The spatial APK does not contain the built Moonlight native library")
    with ZipFile(args.android_apk) as android, ZipFile(args.output, "w") as result:
        for item in android.infolist():
            signature = item.filename.startswith("META-INF/") and (
                item.filename.endswith((".SF", ".RSA", ".DSA", ".EC")) or
                item.filename == "META-INF/MANIFEST.MF")
            if item.filename.startswith("lib/") or signature:
                continue
            result.writestr(item, android.read(item.filename))
        for item in libraries:
            item.compress_type = ZIP_STORED
            result.writestr(item, spatial.read(item.filename))
print(f"Packaged {len(libraries)} ARM64 libraries: {args.output}")
