# Mudif guest shared UI helpers (p291): language, style, animation.
import os, subprocess

LANG_FILE = os.path.expanduser("~/.config/mudif/language")

def lang():
    try:
        v = open(LANG_FILE, encoding="utf-8").read().strip()
    except OSError:
        v = "ar"
    return v if v in ("ar", "ar-MA", "en") else "ar"

STR = {
 "ar": dict(share="مشاركة الملفات", kali="وضع كالي", exe="برامج ويندوز EXE",
   lab="مختبر الشبكة", settings="الإعدادات", hub="مركز أوضاع مضيف",
   start="تشغيل", stop="إيقاف", install="تثبيت", run="تشغيل في الطرفية",
   status="الحالة", open_folder="فتح المجلد المشترك", choose="اختيار ملف",
   installed="مثبت", missing="غير مثبت", refresh="تحديث"),
 "en": dict(share="File sharing", kali="Kali mode", exe="Windows EXE programs",
   lab="Network lab", settings="Settings", hub="Mudif Modes Center",
   start="Start", stop="Stop", install="Install", run="Run in terminal",
   status="Status", open_folder="Open shared folder", choose="Choose file",
   installed="Installed", missing="Not installed", refresh="Refresh"),
}
STR["ar-MA"] = dict(STR["ar"])

def t(key):
    return STR[lang()].get(key, key)

CSS = b"""
*{font-family:Cairo,sans-serif}
window{background:linear-gradient(160deg,#241B4D,#120E2E 55%,#0D0A24)}
label{color:#F3F0FF}
.title{font-size:22px;font-weight:bold;color:#fff}
.sub{color:#C9BFFF}
.card{background:rgba(255,255,255,0.08);border:1px solid rgba(183,166,255,0.35);
 border-radius:18px;padding:14px}
.side{background:rgba(255,255,255,0.05);border-radius:18px;padding:10px}
.side button{background:transparent;border:none;box-shadow:none;color:#EDE9FF;
 border-radius:12px;padding:10px 12px}
.side button:hover{background:rgba(123,92,255,0.35)}
.side button.active{background:linear-gradient(90deg,#7B5CFF,#593BFE);color:#fff;font-weight:bold}
button.pill{background:linear-gradient(90deg,#7B5CFF,#593BFE);color:#fff;border:1px solid #B7A6FF;
 border-radius:999px;padding:9px 22px;font-weight:bold;box-shadow:none}
button.pill:hover{background:linear-gradient(90deg,#8B6FFF,#6D4AFF)}
button.ghost{background:rgba(255,255,255,0.10);color:#fff;border:1px solid rgba(255,255,255,0.35);
 border-radius:999px;padding:9px 22px;box-shadow:none}
button.ghost:hover{background:rgba(255,255,255,0.20)}
entry{background:rgba(255,255,255,0.10);color:#fff;border:1px solid rgba(183,166,255,0.4);
 border-radius:12px;padding:8px 12px}
switch{border-radius:999px}
"""

def apply_css(Gtk):
    Gtk.Settings.get_default().set_property("gtk-font-name", "Cairo 11")
    css = Gtk.CssProvider(); css.load_from_data(CSS)
    Gtk.StyleContext.add_provider_for_screen(
        __import__("gi.repository", fromlist=["Gdk"]).Gdk.Screen.get_default(),
        css, Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)

def fade_in(win, GLib):
    try:
        win.set_opacity(0.0)
        state = {"o": 0.0}
        def step():
            state["o"] = min(1.0, state["o"] + 0.08)
            win.set_opacity(state["o"])
            return state["o"] < 1.0
        GLib.timeout_add(16, step)
    except Exception:
        pass

def which(cmd):
    from shutil import which as _w
    return _w(cmd) is not None

def terminal(cmd, title="Mudif"):
    # Real terminal window running the real command; stays open.
    for term in ("qterminal", "xfce4-terminal", "xterm"):
        if which(term):
            if term == "qterminal":
                argv = [term, "-e", "bash", "-lc", cmd + "; echo; read -p 'Enter…'"]
            else:
                argv = [term, "-e", "bash", "-lc", cmd + "; echo; read -p 'Enter…'"]
            subprocess.Popen(argv, stdout=subprocess.DEVNULL,
                             stderr=subprocess.DEVNULL)
            return True
    return False

def request(name):
    try:
        with open("/tmp/mudif-%s.request" % name, "w") as f:
            f.write("open\n")
        return True
    except OSError:
        return False

def lan_ip():
    import socket
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("8.8.8.8", 80)); ip = s.getsockname()[0]; s.close()
        return ip
    except OSError:
        return "127.0.0.1"
