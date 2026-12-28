"""Check the install and the core dialer screens on a stock Android emulator."""
import re
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = "org.airfiber.phone"
APK = "app/build/outputs/apk/debug/app-debug.apk"


def adb(*args):
    return subprocess.check_output(("adb", *args), text=True, timeout=45)


def ui():
    adb("shell", "uiautomator", "dump", "/sdcard/airfiber-smoke.xml")
    return ET.fromstring(adb("shell", "cat", "/sdcard/airfiber-smoke.xml"))


def find(label):
    for _ in range(3):
        found = next((node for node in ui().iter("node") if (
            node.get("text") == label or node.get("content-desc") == label
        )), None)
        if found is not None:
            return found
        time.sleep(1)
    raise AssertionError(f"Could not find {label!r} in the app")


def tap(label):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", find(label).get("bounds", "")))
    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))


adb("install", "-r", APK)
adb("shell", "am", "start", "-W", "-n", f"{PACKAGE}/.MainActivity")
for label in ("AirFiber Phone", "Search contacts", "Favorites", "Recent calls"):
    find(label)
tap("Contacts")
find("Allow contacts")
adb("shell", "pm", "grant", PACKAGE, "android.permission.READ_CONTACTS")
adb("shell", "am", "force-stop", PACKAGE)
adb("shell", "am", "start", "-W", "-n", f"{PACKAGE}/.MainActivity")
tap("Contacts")
find("No contacts with phone numbers")
tap("Keypad")
tap("1")
tap("2")
tap("3")
tap("Delete")
find("12")
tap("Call over Wi-Fi")
find("Connect your SIP account before placing a call.")
tap("SIP settings")
find("SIP identity user")
assert find("SIP password").get("password") == "true"
print("Installed and passed home, permission, contacts, keypad, offline call and SIP settings checks.")
