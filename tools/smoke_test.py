#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Installs a Flickwort APK on a running emulator, types with real taps, and checks what arrives in the text field.

usage: smoke_test.py <apk> <screenshot folder>
"""
import base64
import re
import struct
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

PACKAGE = "io.github.cyberowl7.flickwort.preview"
SPELL_CHECKER = f"{PACKAGE}/io.github.cyberowl7.flickwort.SpellChecker"
IME = f"{PACKAGE}/io.github.cyberowl7.flickwort.FlickwortService"
ACTIVITY = f"{PACKAGE}/io.github.cyberowl7.flickwort.MainActivity"
ROWS = {
    "English": ["qwertyuiop", "asdfghjkl", "zxcvbnm"],
    "Deutsch": ["qwertzuiopü", "asdfghjklöä", "yxcvbnmß"],
}


def adb(*args, binary=False):
    result = subprocess.run(["adb", *args], capture_output=True, check=True, timeout=120)
    return result.stdout if binary else result.stdout.decode(errors="replace")


def shell(command):
    return adb("shell", command)


def wait_for(what, condition, timeout=30):
    end = time.time() + timeout
    while time.time() < end:
        result = condition()
        if result is not None and result is not False:  # an XML node without children counts as false
            return result
        time.sleep(1)
    raise AssertionError(f"timed out waiting for {what}")


class Keyboard:
    """Finds keys the way KeyboardView places them."""

    STRIP, ROW, PADDING, UNDO, TOOLS = 48, 58, 4, 48, 30  # in dp

    def __init__(self):
        dump = shell("dumpsys window InputMethod")
        # the region that takes touches is the visible keyboard, including the suggestions
        region = re.search(r"touchable region=SkRegion\(\((\d+),(\d+),(\d+),(\d+)\)", dump)
        assert region, "keyboard window not found:\n" + dump
        self.left, self.top, self.right, self.bottom = map(int, region.groups())
        density = int(re.findall(r"density: (\d+)", shell("wm density"))[-1]) / 160
        self.strip_height = self.STRIP * density
        self.row_height = self.ROW * density
        self.undo_width = self.UNDO * density
        self.tools_width = self.TOOLS * density
        needed = self.strip_height + 4 * self.row_height + self.PADDING * density
        print(f"keyboard: {self.left},{self.top} to {self.right},{self.bottom}, keys need {needed:.0f}")
        assert self.bottom - self.top >= needed - 2, "the keyboard is cut off"
        self.language = "English"

    def position(self, key):
        width = self.right - self.left
        rows = ROWS[self.language]
        columns = max(map(len, rows))
        if key == " ":
            row, x = 3, 0.5
        elif key == ".":
            row, x = 3, 1 - 2 / columns
        elif key == "enter":
            row, x = 3, 0.93
        elif key == "shift":
            row, x = 2, 0.07
        elif key == "?123":
            row, x = 3, 0.07
        elif key == ",":
            row, x = 3, 2 / columns
        elif key == "language":
            row, x = 3, 3 / columns
        elif key == "backspace":
            row, x = 2, 0.93
        else:
            row = next(i for i, letters in enumerate(rows) if key in letters)
            x = 0.5 + (rows[row].index(key) - (len(rows[row]) - 1) / 2) / columns
        return int(self.left + x * width), int(self.top + self.strip_height + (row + 0.5) * self.row_height)

    def tap_pad(self, keys):
        """Taps keys of the number pad."""
        columns = {0: 3.5, 1: 5.5, 2: 7.5, 3: 9.25}
        rows = ["123<", "456 ", "789°", ",0."]
        for key in keys:
            row = next(i for i, chars in enumerate(rows) if key in chars)
            x = self.left + columns[rows[row].index(key)] / 10 * (self.right - self.left)
            shell(f"input tap {int(x)} {int(self.top + self.strip_height + (row + 0.5) * self.row_height)}")
        time.sleep(1)

    def tap(self, key):
        x, y = self.position(key)
        shell(f"input tap {x} {y}")

    def type(self, text):
        for key in text:
            self.tap(key)
        time.sleep(1)

    def switch_to(self, language):
        """Taps the language key. [language] has to be the next one."""
        self.tap("language")
        self.language = language
        time.sleep(1)

    def middle(self):
        """Where the best suggestion is. The strip has undo and a narrow arrow at its left end and two buttons at its right end."""
        return int(self.left + self.right - self.undo_width + self.tools_width) // 2

    def pick_best_suggestion(self):
        shell(f"input tap {self.middle()} {int(self.top + self.strip_height / 2)}")
        time.sleep(1)

    def open_panel(self):
        """Taps the button at the right end, which opens the emojis."""
        shell(f"input tap {int(self.right - self.undo_width / 2)} {int(self.top + self.strip_height / 2)}")
        time.sleep(1)

    def tap_panel_key(self, key):
        """Taps a key below the emojis or the clipboard."""
        x = {"ABC": 0.75, "emojis": 2, "clipboard": 3, " ": 5, "backspace": 7.75}[key] / 10
        shell(f"input tap {int(self.left + x * (self.right - self.left))} {int(self.top + self.strip_height + 3.5 * self.row_height)}")
        time.sleep(1)

    def emoji_position(self, column, row=0):
        """Where an emoji of the first group is."""
        dp = self.strip_height / self.STRIP
        width = (self.right - self.left) / int((self.right - self.left) / (44 * dp))
        return int(self.left + (column + 0.5) * width), int(self.top + self.strip_height + (28 + (row + 0.5) * 44) * dp)

    def open_search(self):
        """Taps the magnifier above the emojis. The keys stay where they are, below one more strip."""
        shell(f"input tap {int(self.left + 0.5 * (self.right - self.left) / 11)} {int(self.top + self.strip_height / 2)}")
        time.sleep(2)

    def found_position(self, index):
        """Where one of the emojis is that were found."""
        width = (self.right - self.left) / (int((self.right - self.left) / (46 * self.strip_height / self.STRIP)) + 0.5)
        return int(self.left + (index + 0.5) * width), int(self.top + self.strip_height / 2)

    def leave_search(self, to_text):
        x = self.right - 28 * self.strip_height / self.STRIP if to_text else self.left + self.undo_width / 2
        shell(f"input tap {int(x)} {int(self.top - self.strip_height / 2)}")
        time.sleep(2)

    def tap_clip(self, index, button=None):
        """Pastes a copied text, or taps one of its buttons."""
        dp = self.strip_height / self.STRIP
        x = self.right - {"pin": 72, "forget": 28}[button] * dp if button else self.left + 60 * dp
        shell(f"input tap {int(x)} {int(self.top + self.strip_height + (index + 0.5) * 58 * dp)}")
        time.sleep(1)

    def undo(self):
        shell(f"input tap {int(self.left + self.undo_width / 2)} {int(self.top + self.strip_height / 2)}")
        time.sleep(1)

    def check_text(self):
        """Taps the button that checks the text, or the number of mistakes that is there instead."""
        shell(f"input tap {int(self.right - 1.5 * self.undo_width)} {int(self.top + self.strip_height / 2)}")
        time.sleep(4)

    def fix_first(self):
        """Taps the first line of the list of corrections."""
        dp = self.strip_height / self.STRIP
        shell(f"input tap {int(self.left + 80 * dp)} {int(self.top + self.strip_height + 24 * dp)}")
        time.sleep(3)

    def fix_all(self):
        shell(f"input tap {int(self.right - 0.6 * self.undo_width)} {int(self.top + self.strip_height / 2)}")
        time.sleep(4)

    def hold(self, key):
        x, y = self.position(key)
        shell(f"input swipe {x} {y} {x} {y} 1000")
        time.sleep(1)

    def hold_and_slide(self, key, columns):
        """Holds a key until its accents show, and slides to one of them."""
        x, y = self.position(key)
        x2 = int(x + columns * (self.right - self.left) / max(map(len, ROWS[self.language])))
        shell(f"input motionevent DOWN {x} {y}; sleep 1; input motionevent MOVE {x2} {y}; input motionevent UP {x2} {y}")
        time.sleep(1)

    def hold_best_suggestion(self):
        x, y = self.middle(), int(self.top + self.strip_height / 2)
        shell(f"input swipe {x} {y} {x} {y} 1500")
        time.sleep(1)

    def answer(self, hides):
        """Answers whether to hide the suggestion that was held."""
        share = 0.35 if hides else 0.8
        x = self.left + self.undo_width + self.tools_width + share * (self.right - self.left - 3 * self.undo_width - self.tools_width)
        shell(f"input tap {int(x)} {int(self.top + self.strip_height / 2)}")
        time.sleep(1)

    def glide(self, word):
        """Draws straight lines from letter to letter."""
        points = [self.position(letter) for letter in word]
        steps = [f"input motionevent DOWN {points[0][0]} {points[0][1]}"]
        for (x1, y1), (x2, y2) in zip(points, points[1:]):
            steps += [f"input motionevent MOVE {(x1 + x2) // 2} {(y1 + y2) // 2}", f"input motionevent MOVE {x2} {y2}"]
        shell("; ".join(steps + [f"input motionevent UP {points[-1][0]} {points[-1][1]}"]))
        time.sleep(1)

    def slide(self, key, right=0, down=0, ms=600):
        """Slides from a key by this many keys to the right and down."""
        x, y = self.position(key)
        x2 = int(x + right * (self.right - self.left) / max(map(len, ROWS[self.language])))
        shell(f"input swipe {x} {y} {x2} {int(y + down * self.row_height)} {ms}")
        time.sleep(1)


def on_screen():
    for _ in range(5):
        # it writes nothing while the screen keeps changing, and an older file must not be taken for the answer
        answer = shell("rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml 2>&1; true")
        content = adb("exec-out", "cat", "/sdcard/ui.xml", binary=True)
        if content.startswith(b"<?xml"):
            return list(ET.fromstring(content).iter("node"))
        time.sleep(2)
    raise AssertionError(f"the screen can't be read: {answer.strip()}")


def dismiss_slow_launcher():
    """On a slow emulator the home screen can stop responding while it starts, and Android asks about that on top of
    every app. Flickwort's own freezes are not dismissed: crashes() finds them."""
    nodes = on_screen()
    if any(n.get("text", "").endswith("isn't responding") and "Flickwort" not in n.get("text") for n in nodes):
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


def tap_node(node):
    left, top, right, bottom = map(int, re.findall(r"\d+", node.get("bounds")))
    shell(f"input tap {(left + right) // 2} {(top + bottom) // 2}")


def find(text):
    return wait_for(f"{text!r} on the screen", lambda: next((n for n in on_screen() if n.get("text") == text), None))


def tap_text(text):
    tap_node(find(text))
    time.sleep(1)


def scroll_to(text):
    """Scrolls down in a page of the settings until [text] is on the screen."""
    for _ in range(6):
        if any(n.get("text") == text for n in on_screen()):
            return
        shell("input swipe 500 1700 500 1000 400")
        time.sleep(1)


def go_back():
    shell("input keyevent KEYCODE_BACK")
    time.sleep(1)


def color_at(x, y):
    """The color of a pixel on the screen, as six hexadecimal digits."""
    image = adb("exec-out", "screencap", binary=True)
    width, height = struct.unpack("<II", image[:8])
    start = len(image) - width * height * 4 + (y * width + x) * 4  # the header's length depends on the Android version
    return image[start:start + 3].hex()


def select_all():
    """Selects the text, and gives the app time to tell the keyboard. Until then backspace shortens the last word."""
    shell("input keycombination CTRL_LEFT A")
    time.sleep(1)


def expect_enter_color(keyboard, expected):
    x, y = keyboard.position("enter")
    actual = color_at(x - int(0.05 * (keyboard.right - keyboard.left)), y)  # next to the icon
    print(f"enter key: {actual}")
    assert actual == expected, f"expected an enter key in {expected}, got {actual}"


def open_keyboard():
    """Taps the text field, which moves when the screen changes."""
    if not keyboard_shown():
        for attempt in range(3):
            field = wait_for("the text field", text_field)
            tap_node(field)
            try:
                wait_for("the keyboard", keyboard_shown, timeout=15)
                break
            except AssertionError:
                # Android drops taps while the emulator is still busy starting up; the field then has no focus either
                if attempt == 2 or text_field().get("focused") == "true":
                    raise
                print(f"the tap on the text field at {field.get('bounds')} was lost, trying again")
    time.sleep(3)


def crashes():
    lines = shell("logcat -d -b crash").splitlines()
    frozen = [line for line in shell("logcat -d -b system").splitlines() if f"ANR in {PACKAGE}" in line]
    return lines + frozen if frozen or any(PACKAGE in line for line in lines) else []


def red_pixels(node):
    """How many pixels in a part of the screen are as red as the line below a misspelled word."""
    left, top, right, bottom = map(int, re.findall(r"\d+", node.get("bounds")))
    image = adb("exec-out", "screencap", binary=True)
    width, height = struct.unpack("<II", image[:8])
    start = len(image) - width * height * 4
    count = 0
    for y in range(top, bottom):
        row = image[start + (y * width + left) * 4:start + (y * width + right) * 4]
        count += sum(r > 150 and r > 2 * g and r > 2 * b for r, g, b in zip(row[::4], row[1::4], row[2::4]))
    return count


def message_field():
    """The text field of the messaging app, once the questions that Android and the app ask first are answered."""
    nodes = on_screen()
    answers = [n for n in nodes if n.get("class") == "android.widget.Button"
               and n.get("text", "").lower() in ("ok", "next", "allow", "got it", "skip")]
    if answers:
        print(f"answering {answers[0].get('text')!r}")
        tap_node(answers[0])
        time.sleep(1)
        return None
    return next((n for n in nodes if "EditText" in n.get("class") and n.get("package") == "com.android.messaging"), None)


def check_spelling(screenshot):
    """Writes a mistake into another app, past the keyboard, and looks for the line that Android draws below it."""
    shell(f"settings put secure selected_spell_checker {SPELL_CHECKER}")
    shell("settings put secure selected_spell_checker_subtype 0")
    shell("settings put secure spell_checker_enabled 1")
    print(shell("am start -W -a android.intent.action.SENDTO -d smsto:5551234"))
    tap_node(wait_for("a message to write", message_field, timeout=60))
    time.sleep(3)
    shell("input text 'we%sreceive%sit%s'")
    time.sleep(5)
    before = red_pixels(text_field())
    screenshot("17-right-words")
    shell("input text 'and%srecieve%sit%s'")
    try:
        wait_for("the mark below the mistake", lambda: red_pixels(text_field()) > before + 20, timeout=20)
    finally:
        screenshot("18-spell-checker")
        print(shell("dumpsys textservices | head -60"))
    print("the spell checker marked the mistake")


def check_in_keyboard(screenshot):
    """Turns on counting the mistakes, and goes through them in a text field that no spell checker works in."""
    if keyboard_shown():
        go_back()
    tap_text("Typing")
    scroll_to("Count mistakes while you write")
    tap_text("Count mistakes while you write")
    screenshot("19-check-everywhere")
    go_back()
    open_keyboard()
    select_all()
    keyboard = Keyboard()
    keyboard.tap("backspace")
    time.sleep(1)
    shell("input text 'We%srecieve%sit%sand%sthier%scat%sin%san%shouse.%s'")
    time.sleep(3)
    screenshot("20-mistakes")
    keyboard.check_text()
    screenshot("21-corrections")
    keyboard.fix_first()
    expect("We receive it and thier cat in an house. ")
    keyboard.fix_all()
    expect("We receive it and their cat in a house. ")
    keyboard.tap_panel_key("ABC")
    keyboard.type("ok")
    expect("We receive it and their cat in a house. Ok")  # the cursor is still at the end
    keyboard.undo()
    expect("We receive it and their cat in a house. ")
    keyboard.undo()  # takes back all of that at once
    expect("We receive it and thier cat in an house. ")


def check_accents(keyboard):
    select_all()
    keyboard.tap("backspace")
    keyboard.type("in the caf")
    keyboard.hold_and_slide("e", 1)
    keyboard.type(" ")
    expect("In the café ")
    keyboard.hold("e")
    expect("In the café 3")  # what the corner shows is still the first choice


def check_hiding(keyboard, screenshot):
    select_all()
    keyboard.tap("backspace")
    keyboard.type("tomorro")
    keyboard.hold_best_suggestion()
    screenshot("30-hide-question")
    keyboard.answer(hides=False)
    expect("Tomorro")
    keyboard.hold_best_suggestion()
    keyboard.answer(hides=True)
    screenshot("31-hidden")
    keyboard.type(" ")
    expect("Tomorro ")  # it is no longer corrected to the hidden word


def check_shortcuts(keyboard, screenshot):
    go_back()  # closes the keyboard
    tap_text("Typing")
    tap_text("Shortcuts")
    tap_text("Add a shortcut")
    tap_text("Shortcut")
    wait_for("the keyboard", keyboard_shown)
    time.sleep(3)
    dialog = Keyboard()
    dialog.type("mfg")
    dialog.tap("enter")  # closes the keyboard, which can be above the other field
    time.sleep(2)
    tap_text("Text")
    wait_for("the keyboard", keyboard_shown)
    time.sleep(3)
    dialog.type("kind regards")
    screenshot("33-new-shortcut")
    tap_text("Save")
    time.sleep(2)
    screenshot("34-shortcuts")
    for _ in range(2):
        go_back()
        time.sleep(1)
    open_keyboard()
    select_all()
    keyboard.tap("backspace")
    keyboard.type("bye mfg")
    screenshot("35-shortcut")
    keyboard.type(" ")
    expect("Bye Kind regards ")
    keyboard.tap("backspace")
    time.sleep(1)
    expect("Bye Kind regards")
    keyboard.tap("backspace")
    time.sleep(1)
    expect("Bye mfg")


def check_selecting(keyboard, screenshot):
    select_all()
    keyboard.tap("backspace")
    keyboard.type("one two")
    keyboard.tap("shift")
    keyboard.slide(" ", right=-1.5)  # about four letters
    screenshot("32-selected")
    keyboard.tap("backspace")
    time.sleep(1)
    left = text_field().get("text")
    print(f"left after deleting the selection: {left!r}")
    assert left and "One two".startswith(left) and len(left) < len("One two") - 1, left


def check_emojis(keyboard, screenshot):
    select_all()
    keyboard.tap("backspace")
    keyboard.type("hi ")
    keyboard.open_panel()
    screenshot("22-emojis")
    x, y = keyboard.emoji_position(0)
    shell(f"input tap {x} {y}")
    time.sleep(1)
    expect("Hi 😀")
    keyboard.tap_panel_key("backspace")
    expect("Hi ")  # the whole emoji
    shell(f"input tap {x} {y}")
    shell(f"input swipe {x} {y + 200} {x} {y - 200} 200")  # scrolls, but types nothing
    time.sleep(1)
    screenshot("23-scrolled-emojis")
    expect("Hi 😀")
    keyboard.tap_panel_key("ABC")
    keyboard.type(" hwllo ")
    expect("Hi 😀 hello ")
    keyboard.undo()
    keyboard.undo()
    expect("Hi 😀 ")
    keyboard.open_panel()
    screenshot("24-recent-emojis")
    keyboard.tap_panel_key("ABC")


def check_emoji_search(keyboard, screenshot):
    select_all()
    keyboard.tap("backspace")
    keyboard.type("hi ")
    keyboard.open_panel()
    keyboard.open_search()
    keyboard.type("gebrutstag")  # with a typo, in German
    screenshot("38-emoji-search")
    expect("Hi ")  # the keys type into the search
    x, y = keyboard.found_position(0)
    shell(f"input tap {x} {y}")
    time.sleep(1)
    expect("Hi 🎂")
    keyboard.leave_search(to_text=False)
    keyboard.open_search()
    keyboard.type("fire")
    keyboard.tap("enter")  # types the first one and goes back to the text
    time.sleep(2)
    keyboard.type(" ok ")
    expect("Hi 🎂🔥 ok ")
    keyboard.open_panel()
    keyboard.open_search()
    keyboard.leave_search(to_text=True)
    keyboard.type("so ")
    expect("Hi 🎂🔥 ok so ")


def check_clipboard(keyboard, screenshot):
    select_all()
    keyboard.type("one")
    select_all()
    shell("input keycombination CTRL_LEFT C")
    time.sleep(1)
    keyboard.type("two")
    select_all()
    shell("input keycombination CTRL_LEFT C")
    time.sleep(1)
    keyboard.tap("backspace")
    keyboard.open_panel()
    keyboard.tap_panel_key("clipboard")
    screenshot("25-clipboard")
    keyboard.tap_clip(1)
    expect("One")
    keyboard.tap_clip(1, "pin")
    keyboard.tap_clip(0, "forget")
    screenshot("26-pinned")
    keyboard.tap_clip(0)
    expect("OneOne")
    keyboard.tap_panel_key(" ")  # goes back to the letters
    keyboard.type("ok")
    expect("OneOne ok")
    select_all()
    shell("input keycombination CTRL_LEFT C")
    time.sleep(1)
    keyboard.tap("backspace")
    screenshot("26-offer")
    keyboard.pick_best_suggestion()  # the copied text is there instead
    expect("OneOne ok")


def switch_number_row():
    go_back()  # closes the keyboard
    tap_text("Appearance")
    scroll_to("Always show the number row")
    tap_text("Always show the number row")


def check_numbers(keyboard, screenshot):
    """Types on the number pad, and with a row of digits that is always there."""
    select_all()
    keyboard.tap("backspace")
    keyboard.type("ok ")
    keyboard.slide("?123", down=-0.8, ms=150)
    screenshot("27-number-pad")
    keyboard.tap_pad("12.50 7")
    expect("Ok 12.50 7")  # the pad stays after a space
    keyboard.tap("?123")  # ABC is in the same place
    keyboard.type(" ok")
    expect("Ok 12.50 7 ok")
    height = keyboard.bottom - keyboard.top
    switch_number_row()
    screenshot("28-number-row-setting")
    go_back()
    open_keyboard()
    screenshot("29-number-row")
    region = Keyboard()
    row = 0.8 * region.row_height
    assert abs(region.bottom - region.top - height - row) < 4, "the keyboard did not grow by the row of digits"
    shell(f"input tap {int(region.left + 0.45 * (region.right - region.left))} {int(region.top + region.strip_height + row / 2)}")
    region.top += int(row)  # the other keys are where they were
    region.type("q")
    expect("Ok 12.50 7 ok5q")
    switch_number_row()  # off again, the other checks look for the keys without it
    go_back()


def explain_failure(folder):
    """Prints what was on the screen, because the build log is all that is left of a failed run."""
    print("--- crashes\n" + "\n".join(crashes()))
    print("--- focus\n" + shell("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'"))
    print("--- on the screen")
    for node in on_screen():
        if node.get("text") or node.get("content-desc"):
            print(node.get("package"), node.get("class"), repr(node.get("text") or node.get("content-desc")))
    # the one before shows what led to the failure
    for path in sorted(folder.glob("*.png"), key=lambda path: path.stat().st_mtime)[-2:]:
        print(f"--- {path.name}, base64\n" + base64.b64encode(path.read_bytes()).decode())


def main(apk, folder):
    folder = Path(folder)
    folder.mkdir(parents=True, exist_ok=True)

    def screenshot(name):
        (folder / f"{name}.png").write_bytes(adb("exec-out", "screencap", "-p", binary=True))

    try:
        # keeps the system's own errors from covering the app; Flickwort's are checked at the end
        shell("settings put global hide_error_dialogs 1")
        print(adb("install", "-r", apk))
        permissions = shell(f"dumpsys package {PACKAGE}")
        assert "android.permission.INTERNET" not in permissions, "Flickwort must not ask for internet access"

        print(shell(f"am start -W -n {ACTIVITY}"))
        time.sleep(3)
        screenshot("1-setup")

        shell(f"ime enable {IME}")
        shell(f"ime set {IME}")
        shell("settings put secure show_ime_with_hard_keyboard 1")
        # the open setup screen notices that Flickwort is chosen
        wait_for("the end of the setup", lambda: any(n.get("text") == "Flickwort is your keyboard" for n in dismiss_slow_launcher()))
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

        select_all()
        keyboard.tap("backspace")
        keyboard.type("i see teh")
        screenshot("5-correction")
        expect("I see teh")  # nothing changes until the word is finished
        keyboard.type(" ")
        expect("I see the ")
        keyboard.tap("backspace")
        time.sleep(1)
        expect("I see the")  # a period could go here
        keyboard.tap("backspace")
        time.sleep(1)
        expect("I see teh")
        keyboard.type(" teh ")
        expect("I see teh teh ")  # learned from the undo
        keyboard.type("see you their ")
        expect("I see teh teh see you their ")  # a real word stays until more of the sentence is there
        keyboard.type("went too ")
        expect("I see teh teh see you there went too ")  # the sentence decides between two real words
        keyboard.type("the ")
        expect("I see teh teh see you there went to the ")  # and the next word can settle the one before
        print(shell(f"dumpsys meminfo {PACKAGE} | grep -E 'TOTAL (PSS|RSS)|Native Heap|Java Heap'"))

        select_all()
        keyboard.tap("backspace")
        keyboard.glide("keyboard")
        expect("Keyboard")
        keyboard.glide("friend")
        screenshot("14-glide")
        expect("Keyboard friend")  # the space comes by itself
        keyboard.tap("backspace")
        time.sleep(1)
        expect("Keyboard ")  # the whole word at once
        keyboard.slide("e", down=0.9, ms=80)
        expect("Keyboard 3")
        keyboard.type(" we test ")
        expect("Keyboard 3 we test ")
        keyboard.slide("backspace", right=-1)  # far enough for one word
        expect("Keyboard 3 we ")
        keyboard.slide(" ", right=-1)  # into the last word
        screenshot("15-moved-cursor")
        keyboard.pick_best_suggestion()
        moved = text_field().get("text")
        print(f"after picking another word: {moved!r}")
        assert re.fullmatch(r"Keyboard 3 (?!we )\S+ ", moved), f"expected another word in place of 'we', got {moved!r}"

        expect_enter_color(keyboard, "1f6b4a")
        go_back()
        wait_for("the keyboard to close", lambda: not keyboard_shown())
        screenshot("6-settings")
        tap_text("Languages")
        tap_text("Deutsch")
        screenshot("7-languages")
        tap_text("Mix")  # the texts below are in both languages while the keyboard stays open
        go_back()
        tap_text("Typing")
        tap_text("Learned words")
        find("teh")  # the word that the test put back
        screenshot("8-learned-words")
        go_back()
        go_back()
        tap_text("Appearance")
        tap_text("Sea")
        screenshot("9-appearance")
        go_back()
        open_keyboard()
        expect_enter_color(keyboard, "006879")  # the keyboard has the chosen theme
        select_all()
        keyboard = Keyboard()
        keyboard.tap("backspace")
        keyboard.type("hey ")
        expect("Hey ")  # still English, and the space bar is where it should be
        keyboard.switch_to("Deutsch")
        keyboard.type("zu süß ")
        expect("Hey zu süß ")
        keyboard.type("deutschla")
        screenshot("10-german")
        keyboard.switch_to("English")
        expect("Hey zu süß deutschla")  # switching never touches the word
        keyboard.switch_to("Deutsch")
        keyboard.pick_best_suggestion()
        expect("Hey zu süß Deutschland ")
        keyboard.switch_to("English")
        keyboard.type("yes")
        expect("Hey zu süß Deutschland yes")
        keyboard.switch_to("Deutsch")
        select_all()
        keyboard.tap("backspace")
        keyboard.type("wir essen das essen ")
        expect("Wir essen das Essen ")  # the sentence decides which one is a noun
        keyboard.type("ich hoffe das er kommt ")
        screenshot("11-german-sentence")
        expect("Wir essen das Essen ich hoffe, dass er kommt ")  # with the comma that belongs before "dass"
        print(shell(f"dumpsys meminfo {PACKAGE} | grep -E 'TOTAL (PSS|RSS)|Native Heap|Java Heap'"))

        keyboard.switch_to("English")
        select_all()
        keyboard.tap("backspace")
        keyboard.type("he did a god ")
        expect("He did a god ")
        keyboard.type("job ")
        expect("He did a good job ")  # although "god" is also in the German list
        screenshot("16-earlier-word")
        keyboard.tap("backspace")
        time.sleep(1)
        expect("He did a good job")
        keyboard.undo()
        expect("He did a good job ")
        keyboard.undo()
        expect("He did a god job ")
        keyboard.undo()
        expect("He did a god ")
        keyboard.slide("backspace", right=-1)
        expect("He did a ")
        keyboard.undo()
        expect("He did a god ")
        select_all()
        keyboard.type("x")
        expect("X")
        keyboard.undo()
        expect("He did a god ")
        screenshot("17-undo")

        for _ in range(3):
            select_all()
            keyboard.tap("backspace")
            keyboard.type("we feed purple penguins ")
        select_all()  # what was typed is learned when the cursor moves
        keyboard.tap("backspace")
        keyboard.type("we feed purple ")
        screenshot("18-next-words")
        keyboard.pick_best_suggestion()
        expect("We feed purple penguins ")  # nobody else writes that
        keyboard.undo()
        expect("We feed purple ")

        select_all()
        keyboard.tap("backspace")
        keyboard.type("wir treffen uns morgrn after wrok ")
        screenshot("17-both-languages")
        expect("Wir treffen uns morgen after work ")  # German on English keys, then English

        select_all()
        keyboard.tap("backspace")
        keyboard.type("hello how are you.")
        screenshot("19-question-mark")
        expect("Hello how are you?")
        keyboard.tap("backspace")
        time.sleep(1)
        expect("Hello how are you.")
        keyboard.type(" wo bist du. ich bin hier.")
        expect("Hello how are you. Wo bist du? Ich bin hier.")

        check_emojis(keyboard, screenshot)
        check_emoji_search(keyboard, screenshot)
        check_clipboard(keyboard, screenshot)
        check_accents(keyboard)
        check_hiding(keyboard, screenshot)
        check_selecting(keyboard, screenshot)
        check_shortcuts(keyboard, screenshot)
        check_numbers(keyboard, screenshot)

        shell("cmd uimode night yes")
        time.sleep(5)
        open_keyboard()
        screenshot("12-dark")
        expect_enter_color(Keyboard(), "5cd0e4")  # and its dark side

        shell("settings put system accelerometer_rotation 0")
        shell("settings put system user_rotation 1")
        time.sleep(4)
        open_keyboard()
        screenshot("13-landscape")
        shell("settings put system user_rotation 0")
        shell("cmd uimode night no")
        time.sleep(3)
        check_in_keyboard(screenshot)
        check_spelling(screenshot)

        assert not crashes(), "Flickwort crashed or froze"
    except BaseException:
        screenshot("failure")
        explain_failure(folder)
        raise


if __name__ == "__main__":
    main(*sys.argv[1:])
