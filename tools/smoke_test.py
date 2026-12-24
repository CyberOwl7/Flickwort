#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Installs a Tapling APK on a running emulator, types with real taps, and checks what arrives in the text field.

usage: smoke_test.py <apk> <screenshot folder>
"""
import base64
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

PACKAGE = "io.github.cyberowl7.tapling.preview"
IME = f"{PACKAGE}/io.github.cyberowl7.tapling.TaplingService"
ACTIVITY = f"{PACKAGE}/io.github.cyberowl7.tapling.MainActivity"
ROWS = ["qwertyuiop", "asdfghjkl", "zxcvbnm"]


def adb(*args, binary=False):
    result = subprocess.run(["adb", *args], capture_output=True, check=True, timeout=120)
    return result.stdout if binary else result.stdout.decode(errors="replace")


def shell(command):
    return adb("shell", command)


def wait_for(what, condition, timeout=30):
    end = time.time() + timeout
    while time.time() < end:
        result = condition()
        if result:
            return result
        time.sleep(1)
    raise AssertionError(f"timed out waiting for {what}")


class Keyboard:
    """Finds keys the way KeyboardView places them."""

    STRIP, ROW, PADDING = 44, 54, 4  # in dp

    def __init__(self):
        dump = shell("dumpsys window InputMethod")
        # the region that takes touches is the visible keyboard, including the suggestions
        region = re.search(r"touchable region=SkRegion\(\((\d+),(\d+),(\d+),(\d+)\)", dump)
        assert region, "keyboard window not found:\n" + dump
        self.left, self.top, self.right, self.bottom = map(int, region.groups())
        density = int(re.findall(r"density: (\d+)", shell("wm density"))[-1]) / 160
        self.strip_height = self.STRIP * density
        self.row_height = self.ROW * density
        needed = self.strip_height + 4 * self.row_height + self.PADDING * density
        print(f"keyboard: {self.left},{self.top} to {self.right},{self.bottom}, keys need {needed:.0f}")
        assert self.bottom - self.top >= needed - 2, "the keyboard is cut off"

    def position(self, key):
        width = self.right - self.left
        if key == " ":
            row, x = 3, 0.5
        elif key == ".":
            row, x = 3, 0.8
        elif key == "enter":
            row, x = 3, 0.93
        elif key == "shift":
            row, x = 2, 0.07
        elif key == "?123":
            row, x = 3, 0.07
        elif key == ",":
            row, x = 3, 0.2
        elif key == "backspace":
            row, x = 2, 0.93
        else:
            row = next(i for i, letters in enumerate(ROWS) if key in letters)
            x = 0.5 + (ROWS[row].index(key) - (len(ROWS[row]) - 1) / 2) / 10
        return int(self.left + x * width), int(self.top + self.strip_height + (row + 0.5) * self.row_height)

    def tap(self, key):
        x, y = self.position(key)
        shell(f"input tap {x} {y}")

    def type(self, text):
        for key in text:
            self.tap(key)
        time.sleep(1)

    def pick_best_suggestion(self):
        shell(f"input tap {(self.left + self.right) // 2} {int(self.top + self.strip_height / 2)}")
        time.sleep(1)

    def hold(self, key):
        x, y = self.position(key)
        shell(f"input swipe {x} {y} {x} {y} 1000")
        time.sleep(1)


def on_screen():
    shell("uiautomator dump /sdcard/ui.xml")
    root = ET.fromstring(adb("exec-out", "cat", "/sdcard/ui.xml", binary=True))
    return list(root.iter("node"))


def dismiss_slow_launcher():
    """On a slow emulator the home screen can stop responding while it starts, and Android asks about that on top of
    every app. Tapling's own freezes are not dismissed: crashes() finds them."""
    nodes = on_screen()
    if any(n.get("text", "").endswith("isn't responding") and "Tapling" not in n.get("text") for n in nodes):
        wait = next(n for n in nodes if n.get("text") == "Wait")
        left, top, right, bottom = map(int, re.findall(r"\d+", wait.get("bounds")))
        print("the emulator's home screen is slow, waiting for it")
        shell(f"input tap {(left + right) // 2} {(top + bottom) // 2}")
    return nodes


def text_field():
    return next((node for node in dismiss_slow_launcher() if "EditText" in node.get("class")), None)


def expect(expected):
    actual = text_field().get("text")
    print(f"text field: {actual!r}")
    assert actual == expected, f"expected {expected!r}, got {actual!r}"


def keyboard_shown():
    return "mInputShown=true" in shell("dumpsys input_method")


def open_keyboard():
    """Taps the text field, which moves when the screen changes."""
    if not keyboard_shown():
        field = wait_for("the text field", text_field)
        left, top, right, bottom = map(int, re.findall(r"\d+", field.get("bounds")))
        shell(f"input tap {(left + right) // 2} {(top + bottom) // 2}")
        wait_for("the keyboard", keyboard_shown)
    time.sleep(3)


def crashes():
    lines = shell("logcat -d -b crash").splitlines()
    frozen = [line for line in shell("logcat -d -b system").splitlines() if f"ANR in {PACKAGE}" in line]
    return lines + frozen if frozen or any(PACKAGE in line for line in lines) else []


def explain_failure(folder):
    """Prints what was on the screen, because the build log is all that is left of a failed run."""
    print("--- crashes\n" + "\n".join(crashes()))
    print("--- focus\n" + shell("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'"))
    print("--- on the screen")
    for node in on_screen():
        if node.get("text") or node.get("content-desc"):
            print(node.get("package"), node.get("class"), repr(node.get("text") or node.get("content-desc")))
    print("--- failure.png, base64\n" + base64.b64encode((folder / "failure.png").read_bytes()).decode())


def main(apk, folder):
    folder = Path(folder)
    folder.mkdir(parents=True, exist_ok=True)

    def screenshot(name):
        (folder / f"{name}.png").write_bytes(adb("exec-out", "screencap", "-p", binary=True))

    try:
        # keeps the system's own errors from covering the app; Tapling's are checked at the end
        shell("settings put global hide_error_dialogs 1")
        print(adb("install", "-r", apk))
        permissions = shell(f"dumpsys package {PACKAGE}")
        assert "android.permission.INTERNET" not in permissions, "Tapling must not ask for internet access"

        print(shell(f"am start -W -n {ACTIVITY}"))
        time.sleep(3)
        screenshot("1-setup")

        shell(f"ime enable {IME}")
        shell(f"ime set {IME}")
        shell("settings put secure show_ime_with_hard_keyboard 1")
        # the open setup screen notices that Tapling is chosen
        wait_for("the end of the setup", lambda: any(n.get("text") == "Tapling is your keyboard" for n in dismiss_slow_launcher()))
        open_keyboard()
        screenshot("2-light")

        keyboard = Keyboard()
        keyboard.type("i saw ")
        expect("I saw ")  # capital at the start of a sentence
        keyboard.type("hwllo")
        screenshot("3-suggestions")
        expect("I saw hwllo")
        keyboard.pick_best_suggestion()
        expect("I saw hello ")
        keyboard.type(".")
        expect("I saw hello. ")
        keyboard.type("ok")
        expect("I saw hello. Ok")
        keyboard.tap("backspace")
        time.sleep(1)
        expect("I saw hello. O")
        keyboard.hold("q")
        expect("I saw hello. O1")
        keyboard.tap("enter")
        time.sleep(1)
        expect("I saw hello. O1\n")
        keyboard.tap("?123")
        time.sleep(1)
        screenshot("4-symbols")
        keyboard.tap("a")  # the at sign is close to it on this page
        time.sleep(1)
        keyboard.tap(" ")
        time.sleep(1)
        keyboard.type("me")
        expect("I saw hello. O1\n@ me")

        shell("cmd uimode night yes")
        time.sleep(5)
        open_keyboard()
        screenshot("5-dark")

        shell("settings put system accelerometer_rotation 0")
        shell("settings put system user_rotation 1")
        time.sleep(4)
        open_keyboard()
        screenshot("6-landscape")
        shell("settings put system user_rotation 0")

        assert not crashes(), "Tapling crashed or froze"
    except BaseException:
        screenshot("failure")
        explain_failure(folder)
        raise


if __name__ == "__main__":
    main(*sys.argv[1:])
