#!/usr/bin/env python3
"""Make the signed app for a GitHub release (which ShizuStore downloads from).

  python3 release.py

The first time, it creates your signing key in ~/RootFiles-signing/ and asks you to choose a
password. Keep that folder and the password somewhere safe: without them you can never publish an
update that installs over this one. They are not part of the project and must never be uploaded.

For automation, RF_KEY (key file) and RF_KEY_PASSWORD (its password) can be set.
"""

import os
import re
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
ALIAS = "rootfiles"


def sdk_dir() -> Path:
    local = HERE / "local.properties"
    if local.exists():
        for line in local.read_text().splitlines():
            if line.startswith("sdk.dir="):
                return Path(line.split("=", 1)[1].strip())
    return Path(os.environ.get("ANDROID_HOME") or Path.home() / "Android" / "Sdk")


def run(*command):
    if subprocess.run([str(part) for part in command], cwd=HERE).returncode != 0:
        raise SystemExit(f"Stopped: {Path(str(command[0])).name} reported an error (see above).")


def main():
    if len(sys.argv) > 1:
        print(__doc__)
        return
    windows = os.name == "nt"
    version = re.search(r'versionName = "([^"]+)"', (HERE / "mobile" / "build.gradle.kts").read_text()).group(1)
    key = Path(os.environ.get("RF_KEY") or Path.home() / "RootFiles-signing" / "release.jks")
    from_env = "RF_KEY_PASSWORD" in os.environ

    if not key.exists():
        print(f"Creating your signing key: {key}\nChoose a password of at least 6 characters.", flush=True)
        key.parent.mkdir(parents=True, exist_ok=True)
        secret = ["-storepass:env", "RF_KEY_PASSWORD"] if from_env else []
        run(
            "keytool", "-genkeypair", "-keystore", key, "-alias", ALIAS, "-keyalg", "RSA", "-keysize", "4096",
            "-validity", "10000", "-dname", "CN=Root Files", *secret,
        )

    run(HERE / ("gradlew.bat" if windows else "gradlew"), ":mobile:testDebugUnitTest", ":mobile:assembleRelease",
        "--console=plain", "-q")
    tools = sorted((sdk_dir() / "build-tools").iterdir(), key=lambda p: [int(n) for n in re.findall(r"\d+", p.name)])
    if not tools:
        raise SystemExit("The Android build tools are not installed.")
    signer = tools[-1] / ("apksigner.bat" if windows else "apksigner")
    release_dir = HERE / "mobile" / "build" / "outputs" / "apk" / "release"
    candidates = sorted(release_dir.glob("mobile-*-release-unsigned.apk"))
    if not candidates:
        legacy = release_dir / "mobile-release-unsigned.apk"
        if not legacy.exists():
            raise SystemExit(f"No unsigned release APKs found in {release_dir}.")
        candidates = [legacy]
    secret = ["--ks-pass", "env:RF_KEY_PASSWORD"] if from_env else []
    signed_files = []
    for unsigned in candidates:
        match = re.fullmatch(r"mobile-(.+)-release-unsigned\.apk", unsigned.name)
        abi = match.group(1) if match else "universal"
        out_name = f"root-files-{version}-release.apk" if abi == "universal" else f"root-files-{version}-{abi}-release.apk"
        signed = HERE / "dist" / out_name
        signed.parent.mkdir(exist_ok=True)
        run(signer, "sign", "--ks", key, "--ks-key-alias", ALIAS, *secret, "--out", signed, unsigned)
        run(signer, "verify", "--print-certs", signed)
        # a side file apksigner writes for newer signature schemes; the release doesn't need it
        Path(str(signed) + ".idsig").unlink(missing_ok=True)
        signed_files.append(signed)
    print(f"\nSigned {len(signed_files)} APK(s) for v{version}:")
    for path in signed_files:
        print(f"  {path}")
    print(f"Upload these files to the GitHub release tagged v{version}.")


if __name__ == "__main__":
    main()
