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
    screen = None
    for _ in range(4):
        screen = ui()
        matches = [node for node in screen.iter("node") if any(
            node.get(attribute, "").casefold() == label.casefold()
            for attribute in ("text", "content-desc", "hint", "resource-id")
        )]
        if matches:
            return matches[-1]
        if any("Pixel Launcher isn't responding" == node.get("text")
               for node in screen.iter("node")):
            close = next((node for node in screen.iter("node") if node.get("text") == "Close app"), None)
            if close is not None:
                tap_node(close)
                launch()
                continue
        time.sleep(1)
    print("Visible UI:", [(node.get("package"), node.get("text"), node.get("content-desc"))
                          for node in screen.iter("node")
                          if node.get("text") or node.get("content-desc")])
    print("Device crash log:", adb("logcat", "-b", "crash", "-d", "-t", "180"))
    raise AssertionError(f"Could not find {label!r} in the app")


def tap_node(node):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds", "")))
    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))


def tap(label):
    tap_node(find(label))


def launch():
    adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
    adb("shell", "wm", "dismiss-keyguard")
    print(adb("shell", "am", "start", "-W", "-n", f"{PACKAGE}/.MainActivity"), flush=True)


adb("shell", "settings", "put", "secure", "anr_show_background", "0")
adb("install", "-r", APK)
launch()
for label in ("AirFiber Phone", "Search contacts", "Favorites", "Recent calls"):
    find(label)
tap("Contacts")
find("Allow contacts")
adb("shell", "pm", "grant", PACKAGE, "android.permission.READ_CONTACTS")
adb("shell", "am", "force-stop", PACKAGE)
launch()
tap("Contacts")
find("No contacts with phone numbers")
print("Home, contacts permission and contacts screen passed.", flush=True)
tap("Keypad")
tap("1")
tap("2")
tap("3")
tap("Delete")
find("12")
tap("Call over Wi-Fi")
find("Connect your SIP account before placing a call.")
print("Keypad entry, delete and offline call guard passed.", flush=True)
tap("SIP settings")
find("SIP identity user")
password = find(f"{PACKAGE}:id/sip_password")
assert password.get("password") == "true", "SIP password field must mask credentials"
print("Installed and passed home, permission, contacts, keypad, offline call and SIP settings checks.")
