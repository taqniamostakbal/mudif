# Mudif guest shared UI helpers (p292 Deepin-style).
# Appearance is real state in ~/.config/mudif/appearance.json:
# theme light|auto|dark, accent color, transparency, window
# effect, animations. Settings writes it; every Mudif guest app
# (settings, hub, shell accents) reads it on launch.
import datetime, json, os, subprocess

LANG_FILE = os.path.expanduser("~/.config/mudif/language")
APPEAR_FILE = os.path.expanduser("~/.config/mudif/appearance.json")
ACCENTS = ["#F06292", "#FF7043", "#FFCA28", "#66BB6A", "#26A69A",
           "#0081FF", "#7B5CFF", "#AB47BC", "#78909C"]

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

def appearance():
    cfg = {"theme": "light", "accent": "#0081FF", "transparency": 0.2,
           "window_effect": True, "animations": True,
           "icon_theme": "", "cursor_theme": "", "font_size": 11}
    try:
        cfg.update(json.load(open(APPEAR_FILE, encoding="utf-8")))
    except Exception:
        pass
    return cfg

def save_appearance(**kw):
    cfg = appearance(); cfg.update(kw)
    os.makedirs(os.path.dirname(APPEAR_FILE), exist_ok=True)
    json.dump(cfg, open(APPEAR_FILE, "w", encoding="utf-8"),
              ensure_ascii=False, indent=1)
    return cfg

def is_dark(cfg=None):
    cfg = cfg or appearance()
    if cfg.get("theme") == "dark":
        return True
    if cfg.get("theme") == "auto":
        return not (7 <= datetime.datetime.now().hour < 19)
    return False

def _rgba(hexcolor, alpha):
    h = hexcolor.lstrip("#")
    r, g, b = (int(h[i:i+2], 16) for i in (0, 2, 4))
    return "rgba(%d,%d,%d,%.2f)" % (r, g, b, alpha)

def css_bytes(cfg=None):
    cfg = cfg or appearance()
    dark = is_dark(cfg)
    accent = cfg.get("accent") or "#0081FF"
    transp = float(cfg.get("transparency", 0.2))
    if not cfg.get("window_effect", True):
        transp = 0.0
    # Deepin palette: light #F7F7F7 window / white cards / #F0F0F0
    # sidebar; dark #2B2B2B / #333 cards / #232323 sidebar.
    if dark:
        win, card, side, text, sub = "#2B2B2B", "#363636", "#232323", "#F2F2F2", "#B8B8B8"
        row, border, entry = "#3A3A3A", "#454545", "#3A3A3A"
    else:
        win, card, side, text, sub = "#F7F7F7", "#FFFFFF", "#F0F0F0", "#1F1F1F", "#7A7A7A"
        row, border, entry = "#F2F2F2", "#E6E6E6", "#ECECEC"
    side_bg = _rgba(side, 1.0 - transp * 0.55)
    css = """
*{font-family:Cairo,sans-serif}
window{background:%(win)s;color:%(text)s}
label{color:%(text)s}
.title{font-size:20px;font-weight:bold;color:%(text)s}
.sub{color:%(sub)s;font-size:12px}
.card{background:%(card)s;border:1px solid %(border)s;border-radius:14px;padding:14px}
.rowcard{background:%(row)s;border:none;border-radius:10px;padding:10px 14px}
.side{background:%(side_bg)s;border-radius:0;padding:10px}
.side button{background:transparent;border:none;box-shadow:none;color:%(text)s;
 border-radius:10px;padding:9px 12px}
.side button:hover{background:%(accent_soft)s}
.side button.active{background:%(accent)s;color:#fff;font-weight:bold}
.side button.active label{color:#fff}
button.pill{background:%(accent)s;color:#fff;border:none;
 border-radius:10px;padding:9px 26px;font-weight:bold;box-shadow:none}
button.pill:hover{background:%(accent_hover)s}
button.pill label{color:#fff}
button.ghost{background:%(row)s;color:%(text)s;border:none;
 border-radius:10px;padding:9px 26px;box-shadow:none}
button.ghost:hover{background:%(accent_soft)s}
button.chip{background:%(row)s;color:%(text)s;border:none;border-radius:999px;
 padding:7px 16px;box-shadow:none}
button.chip.active{background:%(accent)s;color:#fff;font-weight:bold}
button.chip.active label{color:#fff}
entry.search{background:%(entry)s;color:%(text)s;border:none;border-radius:9px;
 padding:8px 14px}
entry{background:%(entry)s;color:%(text)s;border:1px solid %(border)s;
 border-radius:9px;padding:8px 12px}
switch{border-radius:999px;background:%(border)s}
switch:checked{background:%(accent)s}
checkbutton check{border-radius:5px}
checkbutton check:checked{background:%(accent)s;color:#fff}
scale trough{min-height:6px;border-radius:3px;background:%(border)s}
scale highlight{min-height:6px;border-radius:3px;background:%(accent)s}
scale slider{min-width:18px;min-height:18px;border-radius:999px;
 background:#fff;border:1px solid %(border)s;box-shadow:0 1px 4px rgba(0,0,0,0.25)}
combobox button{background:%(row)s;color:%(text)s;border:none;border-radius:9px;
 padding:7px 12px;box-shadow:none}
.accent-dot{border-radius:999px;border:2px solid transparent;padding:0;
 min-width:26px;min-height:26px;box-shadow:none}
.accent-dot.active{border:2px solid %(text)s}
.theme-card{background:%(row)s;border:2px solid transparent;border-radius:12px;
 padding:10px;box-shadow:none}
.theme-card.active{border:2px solid %(accent)s}
.avatar-tile{border-radius:14px;border:2px solid transparent;padding:6px;
 box-shadow:none}
.avatar-tile.active{border:2px solid %(accent)s}
separator{background:%(border)s;min-height:1px}
scrollbar{background:transparent}
scrollbar slider{background:%(border)s;border-radius:999px;min-width:6px}
""" % dict(win=win, card=card, side_bg=side_bg, text=text, sub=sub,
           row=row, border=border, entry=entry, accent=accent,
           accent_soft=_rgba(accent, 0.16),
           accent_hover=_rgba(accent, 0.85))
    return css.encode()

def apply_css(Gtk):
    cfg = appearance()
    Gtk.Settings.get_default().set_property(
        "gtk-font-name", "Cairo %d" % int(cfg.get("font_size", 11)))
    if cfg.get("icon_theme"):
        try:
            Gtk.Settings.get_default().set_property(
                "gtk-icon-theme-name", cfg["icon_theme"])
        except Exception:
            pass
    css = Gtk.CssProvider(); css.load_from_data(css_bytes(cfg))
    Gtk.StyleContext.add_provider_for_screen(
        __import__("gi.repository", fromlist=["Gdk"]).Gdk.Screen.get_default(),
        css, Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)
    return cfg

def fade_in(win, GLib):
    if not appearance().get("animations", True):
        return
    try:
        win.set_opacity(0.0)
        state = {"o": 0.0}
        def step():
            state["o"] = min(1.0, state["o"] + 0.09)
            win.set_opacity(state["o"])
            return state["o"] < 1.0
        GLib.timeout_add(16, step)
    except Exception:
        pass

def which(cmd):
    from shutil import which as _w
    return _w(cmd) is not None

def terminal(cmd, title="Mudif"):
    for term in ("qterminal", "xfce4-terminal", "xterm"):
        if which(term):
            subprocess.Popen(
                [term, "-e", "bash", "-lc",
                 cmd + "; echo; read -p 'Enter…'"],
                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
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
