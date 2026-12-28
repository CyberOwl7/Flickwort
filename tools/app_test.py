#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Tries Flickwort's features in text fields of other apps on a running emulator: in websites, in the address bar of the
browser, and in a few apps that come with Android.

usage: app_test.py <apk> <screenshot folder> [package of a browser, instead of Android's test browser]
"""
import json
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from smoke_test import (
    IME, PACKAGE, Keyboard, adb, crashes, dismiss_slow_launcher, keyboard_shown, on_screen, select_all, shell, tap_node,
    wait_for,
)

PORT = 8765
TEST_BROWSER = "org.chromium.webview_shell"
FIELDS = {
    "text": "<input id=f>",
    "no autofill": "<input id=f autocomplete=off>",
    "search": "<input id=f type=search autocomplete=off>",
    "address": "<input id=f type=url>",
    "email": "<input id=f type=email>",
    "long text": "<textarea id=f></textarea>",
    "chat": "<div id=f contenteditable></div>",
    "password": "<input id=f type=password>",
}
PAGE = """<!doctype html><meta name=viewport content="width=device-width">
<style>#f { display: block; box-sizing: border-box; width: 100%; height: 30vh; font-size: 20px; border: 1px solid }</style>
FIELD
<script>
const field = document.getElementById("f")
const state = () => [performance.timeOrigin + performance.now(), field.value ?? field.innerText, document.activeElement === field]
const tell = () => fetch("/value", { method: "POST", body: JSON.stringify(state()) })
for (const event of ["input", "focus"]) field.addEventListener(event, tell)
tell()
</script>"""


class Website(BaseHTTPRequestHandler):
    """Serves a page for each of the FIELDS, and hears from it what is in the field."""

    value, focused, loaded = None, False, False
    told, lock = 0, threading.Lock()

    def do_GET(self):
        name = self.path.partition("?")[0].strip("/").replace("-", " ")
        self.send_response(200 if name in FIELDS else 404)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.end_headers()
        self.wfile.write(PAGE.replace("FIELD", FIELDS.get(name, "")).encode())

    def do_POST(self):
        told, value, focused = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        with Website.lock:
            if told >= Website.told:  # two changes right after each other can arrive in the wrong order
                Website.told, Website.value, Website.focused = told, value, focused
                Website.loaded = True
        self.send_response(204)
        self.end_headers()

    def log_message(self, *args):
        pass


class Tests:
    def __init__(self, folder, browser):
        self.folder, self.browser = folder, browser
        self.failures = []

    def run(self, name, test):
        print(f"=== {name}")
        try:
            test()
        except Exception as error:  # the other apps are still worth trying
            print(f"FAILED: {error}")
            self.failures.append(f"{name}: {error}")
            path = self.folder / f"failed-{name.replace(' ', '-')}.png"
            path.write_bytes(adb("exec-out", "screencap", "-p", binary=True))
            for node in on_screen():
                if node.get("text") or node.get("content-desc") or "EditText" in node.get("class"):
                    print("   ", node.get("package"), node.get("class"), node.get("bounds"), repr(node.get("text") or node.get("content-desc")))

    def open_page(self, name):
        Website.loaded, Website.focused = False, False
        # a browser would not load the page again if it had the same address
        address = f"http://localhost:{PORT}/{name.replace(' ', '-')}?{time.time_ns()}"
        shell(f"am start -a android.intent.action.VIEW -d {address} {self.browser}")
        wait_for("the page", lambda: Website.loaded, timeout=60)

    def website(self, name):
        self.open_page(name)
        width, height = map(int, shell("wm size").split()[-1].split("x"))

        def focus():
            if Website.focused and keyboard_shown():
                return True
            shell(f"input tap {width // 2} {height // 4}")
            time.sleep(2)
            return False

        wait_for("the keyboard", focus)
        time.sleep(2)
        keyboard = Keyboard()
        print_type()
        if name == "password":
            keyboard.glide("hello")
            keyboard.type("ab")
            # nothing guesses words in a password, so this is only the letter where the finger was lifted
            return expect(lambda: Website.value, "oab")
        try_gestures(keyboard, lambda: Website.value, space="" if name == "email" else " ")
        if name in ("no autofill", "long text", "chat"):
            select_all()
            keyboard.tap("backspace")
            keyboard.type("i see teh ")
            expect(lambda: Website.value, "i see the ")

    def address_bar(self):
        self.open_page("text")
        field = wait_for("the address bar", edit_text)
        try_app_field(field)

    def app(self, intent):
        shell("input keyevent KEYCODE_HOME")  # so that no other text field is behind the app
        shell(f"am start -W {intent}")
        time.sleep(3)
        # contacts first asks for an account to back them up
        cancel = next((n for n in on_screen() if n.get("text").lower() == "cancel"), None)
        if cancel is not None:
            tap_node(cancel)
            time.sleep(3)
            shell(f"am start -W {intent}")  # that has closed the app
        try_app_field(wait_for("a text field", edit_text))


def edit_text():
    """The first text field that is the app's own and not the FIELD of a website, whose id is f."""
    fields = [n for n in dismiss_slow_launcher() if n.get("class").endswith(("EditText", "AutoCompleteTextView"))]
    return next((n for n in fields if n.get("resource-id") != "f"), None)


def print_type():
    lines = [line.strip() for line in shell("dumpsys input_method").splitlines() if "inputType=0x" in line and "inputType=0x0 " not in line]
    print("asks for", lines[-1] if lines else "?")


def expect(value, expected):
    """Compares without capitals, which are up to the app, and takes a no-break space for a space."""
    def matches():
        return value().replace("\xa0", " ").rstrip("\n").lower() == expected

    try:
        wait_for(repr(expected), matches, timeout=5)
    except AssertionError:
        raise AssertionError(f"expected {expected!r}, got {value()!r}") from None
    print(f"text field: {value()!r}")


def try_gestures(keyboard, value, space=" "):
    keyboard.glide("hello")
    expect(value, "hello")
    keyboard.glide("friend")
    expect(value, f"hello{space}friend")
    keyboard.tap("backspace")
    expect(value, f"hello{space}")
    if not space:
        return
    keyboard.glide("friend")
    keyboard.slide("backspace", right=-1)
    expect(value, "hello ")
    keyboard.slide(" ", right=-1.5)  # to somewhere in the word
    keyboard.glide("friend")
    expect(value, "friend ")  # in place of all of it
    keyboard.slide(" ", right=-1.5)
    keyboard.type("x")
    text = value().replace("\xa0", " ").lower()
    print(f"text field: {text!r}")
    assert len(text) == 8 and "x" in text[:-1], f"the cursor did not move: {text!r}"


def try_app_field(field):
    tap_node(field)
    wait_for("the keyboard", keyboard_shown)
    time.sleep(2)
    select_all()
    keyboard = Keyboard()
    print_type()
    keyboard.tap("backspace")
    time.sleep(1)
    try_gestures(keyboard, lambda: edit_text().get("text"))


def choose_keyboard():
    """Android goes back to its own keyboard a moment after Flickwort was installed or cleared."""
    for _ in range(6):
        time.sleep(5)
        if shell("settings get secure default_input_method").strip() == IME:
            return
        shell(f"ime enable {IME}")
        shell(f"ime set {IME}")
    raise AssertionError("Android does not keep Flickwort as its keyboard")


def main(apk, folder, browser=TEST_BROWSER):
    sys.stdout.reconfigure(line_buffering=True)  # shows in the build log right away
    folder = Path(folder)
    folder.mkdir(parents=True, exist_ok=True)
    adb("install", "-r", apk)
    shell(f"pm clear {PACKAGE}")
    choose_keyboard()
    shell("settings put global hide_error_dialogs 1")
    shell("settings put secure show_ime_with_hard_keyboard 1")
    server = ThreadingHTTPServer(("127.0.0.1", PORT), Website)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    adb("reverse", f"tcp:{PORT}", f"tcp:{PORT}")

    tests = Tests(folder, browser)
    for name in FIELDS:
        tests.run(name, lambda: tests.website(name))
    tests.run("address bar", tests.address_bar)
    if browser == TEST_BROWSER:
        tests.run("settings", lambda: tests.app("-a android.settings.APP_SEARCH_SETTINGS"))
        tests.run("messages", lambda: tests.app("-a android.intent.action.SENDTO -d sms:5551234"))
        tests.run("contacts", lambda: tests.app("-a android.intent.action.INSERT -t vnd.android.cursor.dir/contact"))
    if crashes():
        tests.failures.append("\n".join(crashes()))
    assert not tests.failures, "these failed:\n" + "\n".join(tests.failures)
    print("everything works in every app")


if __name__ == "__main__":
    main(*sys.argv[1:])
