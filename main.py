#!/usr/bin/env python3
"""Build Root Files and run it on your phone or on a virtual phone.

  python3 main.py                          build, install and open it
  python3 main.py --screenshot shot.png    build, run it out of sight, save a picture of it
  python3 main.py --prepare-check          set up the hidden virtual phone used for pictures
  python3 main.py --emulator               use a virtual phone even if a real one is connected
  python3 main.py --device SERIAL          use one particular device (see: adb devices)

To run it, a phone connected with USB debugging is used first, then a virtual phone. On a real
phone the app is only installed and opened: no permission is switched on for you.

Pictures are taken on a hidden virtual phone of their own (kept in build/check-phone, a few GB),
so they never interrupt your phone or show your files. It is set up once, which takes some
minutes; after that it resumes from a saved state in seconds.
"""

import argparse
import os
import shutil
import signal
import subprocess
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
PACKAGE = "io.github.revdfdev.rootfiles"
ACTIVITY = PACKAGE + "/com.rootfiles.app.ui.MainActivity"
APK = HERE / "mobile" / "build" / "outputs" / "apk" / "debug" / "mobile-debug.apk"
PORT = 5586
CHECK_PORT = 5590
CHECK_HOME = HERE / "build" / "check-phone"
CHECK_AVD = "rootfiles-check"
SNAPSHOT = "ready"


def sdk_dir() -> Path:
    local = HERE / "local.properties"
    if local.exists():
        for line in local.read_text().splitlines():
            if line.startswith("sdk.dir="):
                return Path(line.split("=", 1)[1].strip())
    for name in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        if os.environ.get(name):
            return Path(os.environ[name])
    return Path.home() / "Android" / "Sdk"


SDK = sdk_dir()
ADB = str(SDK / "platform-tools" / "adb")
EMULATOR = str(SDK / "emulator" / "emulator")


def adb(serial, *args, check=True, timeout=180, binary=False):
    result = subprocess.run(
        [ADB, "-s", serial, *args], capture_output=True, timeout=timeout, text=not binary,
    )
    if check and result.returncode != 0:
        raise SystemExit(f"adb {' '.join(args)} failed: {result.stderr}")
    return result.stdout


def ready_devices():
    out = subprocess.run([ADB, "devices"], capture_output=True, text=True, timeout=60).stdout
    rows = [line.split("\t") for line in out.splitlines() if "\t" in line]
    return [serial for serial, state in rows if state == "device"]


def is_emulator(serial):
    return serial.startswith("emulator-")


def virtual_phone_names():
    names = subprocess.run([EMULATOR, "-list-avds"], capture_output=True, text=True, timeout=60).stdout
    found = [line.strip() for line in names.splitlines() if line.strip() and " " not in line.strip()]
    if not found:
        raise SystemExit("No virtual phone is set up. Create one in Android Studio's Device Manager.")
    return found


def launch(command, log_name, env=None):
    (HERE / "build").mkdir(exist_ok=True)
    log = open(HERE / "build" / log_name, "w")
    return subprocess.Popen(
        [EMULATOR, *command], stdout=log, stderr=subprocess.STDOUT, start_new_session=True, env=env,
    )


def start_virtual_phone():
    """Your own virtual phone, with its window."""
    command = ["-avd", virtual_phone_names()[0], "-port", str(PORT), "-no-boot-anim", "-no-audio"]
    return f"emulator-{PORT}", launch(command, "emulator.log")


def create_check_phone():
    """A virtual phone of our own, modelled on the first one you have. Yours isn't touched."""
    folder = CHECK_HOME / (CHECK_AVD + ".avd")
    config = folder / "config.ini"
    if config.exists():
        return
    home = Path(os.environ.get("ANDROID_AVD_HOME") or Path.home() / ".android" / "avd")
    pointer = home / (virtual_phone_names()[0] + ".ini")
    source = next(
        Path(line.split("=", 1)[1].strip()) for line in pointer.read_text().splitlines() if line.startswith("path=")
    )
    changes = {
        "AvdId": CHECK_AVD, "avd.ini.displayname": CHECK_AVD, "hw.ramSize": "2048", "hw.sdCard": "no",
        "disk.dataPartition.size": "6G", "hw.camera.back": "none", "hw.camera.front": "none",
        "hw.audioInput": "no", "showDeviceFrame": "no",
    }
    kept = {}
    for line in (source / "config.ini").read_text().splitlines():
        key, equals, value = line.partition("=")
        if equals and not key.startswith(("fastboot.", "sdcard.")):
            kept[key.strip()] = value.strip()
    kept.update(changes)
    folder.mkdir(parents=True, exist_ok=True)
    config.write_text("".join(f"{key}={value}\n" for key, value in kept.items()))
    (CHECK_HOME / (CHECK_AVD + ".ini")).write_text(
        f"avd.ini.encoding=UTF-8\npath={folder}\ntarget={kept.get('target', 'android-35')}\n",
    )


def start_check_phone(saving: bool):
    env = {**os.environ, "ANDROID_AVD_HOME": str(CHECK_HOME), "ANDROID_SDK_ROOT": str(SDK)}
    command = [
        "-avd", CHECK_AVD, "-port", str(CHECK_PORT), "-no-window", "-no-audio", "-no-boot-anim",
        "-gpu", "host", "-cores", "4", "-no-snapshot-save",
    ]
    # saving starts from cold; a picture run resumes and keeps nothing it changes
    command += ["-no-snapshot-load"] if saving else ["-read-only", "-snapshot", SNAPSHOT]
    return f"emulator-{CHECK_PORT}", launch(command, "check-phone.log", env)


def stop_phone(serial, process):
    subprocess.run([ADB, "-s", serial, "emu", "kill"], capture_output=True, timeout=60)
    try:
        process.wait(timeout=60)
    except subprocess.TimeoutExpired:
        process.kill()


def check_phone_ready():
    return (CHECK_HOME / (CHECK_AVD + ".avd") / "snapshots" / SNAPSHOT).is_dir()


def prepare_check_phone():
    print("Setting up the hidden virtual phone for pictures. This happens once and takes some minutes.", flush=True)
    shutil.rmtree(CHECK_HOME, ignore_errors=True)
    create_check_phone()
    serial, process = start_check_phone(saving=True)
    try:
        wait_for_boot(serial, process, limit=900)
        # let the first-start work finish, so resuming is quiet
        time.sleep(90)
        out = adb(serial, "emu", "avd", "snapshot", "save", SNAPSHOT, timeout=600)
        if "KO" in out or not check_phone_ready():
            raise SystemExit("The virtual phone's state could not be saved: " + out.strip())
    finally:
        stop_phone(serial, process)
    print("The picture phone is ready.", flush=True)


def wait_for_boot(serial, process, limit=420):
    end = time.time() + limit
    while time.time() < end:
        if process is not None and process.poll() is not None:
            raise SystemExit("The virtual phone stopped while starting. See the logs in build/.")
        out = subprocess.run(
            [ADB, "-s", serial, "shell", "getprop", "sys.boot_completed"],
            capture_output=True, text=True, timeout=60,
        ).stdout.strip()
        # shared storage is mounted a little after the phone says it has started
        if out == "1" and subprocess.run(
            [ADB, "-s", serial, "shell", "ls", "/sdcard/Android"], capture_output=True, timeout=60,
        ).returncode == 0:
            return
        time.sleep(1)
    raise SystemExit("The virtual phone did not start in time.")


def build():
    gradlew = HERE / ("gradlew.bat" if os.name == "nt" else "gradlew")
    done = subprocess.run([str(gradlew), ":mobile:assembleDebug", "--console=plain", "-q"], cwd=HERE)
    if done.returncode != 0:
        raise SystemExit("The build failed.")


def install(serial):
    if is_emulator(serial):
        adb(serial, "install", "-r", "-g", str(APK), timeout=300)
        adb(serial, "shell", "appops", "set", PACKAGE, "MANAGE_EXTERNAL_STORAGE", "allow", check=False)
    else:
        adb(serial, "install", "-r", str(APK), timeout=300)


def focused(serial):
    out = adb(serial, "shell", "dumpsys", "window", check=False)
    return next((line for line in out.splitlines() if "mCurrentFocus" in line), "")


def screenshot(serial, path: Path):
    adb(serial, "shell", "input", "keyevent", "KEYCODE_WAKEUP", check=False)
    if is_emulator(serial):
        adb(serial, "shell", "wm", "dismiss-keyguard", check=False)
        # a clean start; on a real phone the app is only brought to the front
        adb(serial, "shell", "am", "force-stop", PACKAGE)
    adb(serial, "shell", "am", "start", "-W", "-n", ACTIVITY)
    end = time.time() + 45
    while PACKAGE not in focused(serial):
        if time.time() > end:
            raise SystemExit("The app's window did not appear: " + focused(serial))
        # a slow system app can put its "isn't responding" box over everything
        adb(serial, "shell", "am", "broadcast", "-a", "android.intent.action.CLOSE_SYSTEM_DIALOGS", check=False)
        time.sleep(1)
    # time to list the folder and draw well over 120 frames
    time.sleep(8 if is_emulator(serial) else 4)
    if PACKAGE not in focused(serial):
        raise SystemExit("The app closed or was covered: " + focused(serial))
    picture = adb(serial, "exec-out", "screencap", "-p", binary=True)
    if not picture.startswith(b"\x89PNG"):
        raise SystemExit("Could not take the picture.")
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(picture)
    print(f"Saved {path}", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--screenshot", metavar="FILE.png", help="save a picture of the app and exit")
    parser.add_argument("--prepare-check", action="store_true", help="set up the hidden virtual phone and exit")
    parser.add_argument("--device", metavar="SERIAL", help="the device to use (see: adb devices)")
    parser.add_argument("--emulator", action="store_true", help="use a virtual phone, not a connected real one")
    parser.add_argument("--no-build", action="store_true", help="use the app that was already built")
    args = parser.parse_args()
    target = Path(args.screenshot).resolve() if args.screenshot else None
    # being asked to stop still switches off a phone we started
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(1))

    if args.prepare_check:
        prepare_check_phone()
        return
    if not args.no_build:
        build()
    if not APK.exists():
        raise SystemExit("The app has not been built yet.")

    started = None
    serial = args.device
    if serial is None and target is not None:
        if not check_phone_ready():
            prepare_check_phone()
        serial, started = start_check_phone(saving=False)
    elif serial is None:
        ready = ready_devices()
        phones = [] if args.emulator else [s for s in ready if not is_emulator(s)]
        virtual = [s for s in ready if is_emulator(s)]
        if phones or virtual:
            serial = (phones or virtual)[0]
        else:
            serial, started = start_virtual_phone()
    try:
        wait_for_boot(serial, started)
        install(serial)
        if target is None:
            adb(serial, "shell", "am", "start", "-n", ACTIVITY)
            print(f"Root Files is open on {serial}.")
        else:
            screenshot(serial, target)
    finally:
        # only the hidden phone is switched off again
        if started is not None and target is not None:
            stop_phone(serial, started)


if __name__ == "__main__":
    sys.exit(main())
