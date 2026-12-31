#!/usr/bin/env python3
"""SET-002 / R-12. Cold-start the installed minified Companion on an explicit test device."""

import argparse
import subprocess
import time


PACKAGE = "org.homebord.bookwave.companion"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="ADB test device serial")
    args = parser.parse_args()

    def adb(*command, check=True):
        result = subprocess.run(
            ["adb", "-s", args.serial, *command], capture_output=True, text=True,
            errors="replace", check=check, timeout=30,
        )
        return result.stdout.strip()

    launcher = ["-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER"]
    activities = adb("shell", "cmd", "package", "resolve-activity", "--brief", *launcher, PACKAGE)
    component = activities.splitlines()[-1] if activities else ""
    if not component.startswith(PACKAGE + "/"):
        raise SystemExit("Companion launcher not found")
    package = adb("shell", "cmd", "package", "list", "packages", "-U", PACKAGE)
    uid = package.partition("uid:")[2].strip()
    if not uid.isdigit():
        raise SystemExit("Cannot identify Companion UID")
    since = adb("shell", "date", "+%s.%3N")
    adb("shell", "am", "start", "-S", *launcher, "-n", component)

    # A successful launch request or even a live PID can belong to a crashing app.
    # Wait for stable window focus and check the crash buffer for this app since launch.
    deadline = time.monotonic() + 30
    started = None
    focused_since = None
    while time.monotonic() < deadline:
        crash = adb("logcat", "-b", "crash", "-d", "--uid=" + uid, "-T", since, "-v", "raw")
        if "FATAL EXCEPTION" in crash or "Fatal signal" in crash:
            reason = "VerifyError" if "java.lang.VerifyError" in crash else "fatal crash"
            raise SystemExit("Companion failed to start: " + reason)
        pid = adb("shell", "pidof", PACKAGE, check=False)
        if started and started != pid:
            raise SystemExit("Companion exited or restarted during launch")
        if pid:
            started = pid
            windows = adb("shell", "dumpsys", "window", "displays")
            if any("mCurrentFocus=" in row and PACKAGE + "/" in row for row in windows.splitlines()):
                focused_since = focused_since or time.monotonic()
                if time.monotonic() - focused_since >= 3:
                    print("Companion cold launch passed")
                    return
            else:
                focused_since = None
        time.sleep(0.5)
    raise SystemExit("Companion never held foreground focus")


if __name__ == "__main__":
    main()
