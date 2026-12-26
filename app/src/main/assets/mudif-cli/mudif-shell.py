#!/usr/bin/env python3
"""Mudif desktop shell INSIDE the guest (owner order 2026-12-19).

The Android overlay shell sat above the X11 surface: the mouse
cursor rendered under it and clicks went to the desktop behind,
so nothing was clickable with the mouse, and portrait broke.
This shell is ONLY the bottom taskbar + start/search/calendar
cards (owner order 2026-12-21: Windows desktop, NO layers).
Desktop icons are pcmanfm-qt's own, drawn on the wallpaper
itself. No icon column window, no wallpaper crop, no root
capture, no transparency/compositor anywhere in this shell.

Gtk3 via PyGObject: the guest rootfs has python3-gi + Gtk-3.0
typelib but NO PyQt6 (p202 death log: ModuleNotFoundError:
No module named 'PyQt6'), so no apt install is needed.

Real installed programs only: parsed from
/usr/share/applications/*.desktop (NoDisplay skipped), real
icons via the icon theme / Icon path, launched by their Exec.
"""
import os, re, subprocess, sys, glob, datetime, fcntl, json, shlex, shutil, urllib.parse
from shlex import quote as _shlex_quote
import gi
gi.require_version("Gtk", "3.0")
gi.require_version("Gdk", "3.0")
from gi.repository import Gtk, Gdk, GLib, GdkPixbuf
try:
    # Without this import Gdk.Window has no get_xid (rig log
    # 2026-12-21: strut failed twice, never set). Importing
    # GdkX11 registers X11Window so get_window() returns it.
    gi.require_version("GdkX11", "3.0")
    from gi.repository import GdkX11  # noqa: F401
except Exception:
    pass
try:
    gi.require_version("Wnck", "3.0")
    from gi.repository import Wnck
except Exception:
    Wnck = None

PURPLE = "#0081FF"


def ltr(text):
    return "\u2066" + str(text) + "\u2069"


PREFER = [
    'pcmanfm-qt', 'firefox-esr', 'firefox',
    'chromium', 'qterminal', 'lxqt-config',
    'libreoffice-writer', 'lximage-qt', 'galculator',
    'vlc', 'org.kde.okular', 'okular',
    'geany', 'ai.storyteller.craft-anything',
]

# Start-menu pinned/recommended are CURATED user apps in this
# order (only ones actually installed are shown), never the
# first N alphabetical .desktop files: that filled the pinned
# row with rootfs dev junk (FLUID, Qt tools, Vim) in English
# on the Arabic desktop (p284). Remaining slots fill only
# with other apps that already have an Arabic name.
PINNED_IDS = [
    'pcmanfm-qt', 'firefox-esr', 'firefox', 'chromium',
    'chromium-browser', 'qterminal', 'com.github.lxqt.qterminal',
    'lxqt-config', 'galculator', 'lximage-qt',
    'libreoffice-writer', 'libreoffice-calc', 'libreoffice-impress',
    'vlc', 'org.kde.okular', 'okular', 'l3afpad',
    'org.xfce.mousepad', 'lxqt-archiver', 'org.gnome.FileRoller',
    'pavucontrol-qt', 'pavucontrol', 'org.pulseaudio.pavucontrol',
    'qlipper', 'gimp', 'blender', 'krita', 'qbittorrent',
    'org.qbittorrent.qBittorrent', 'geany', 'mudif-launcher',
    'mudif-settings', 'ai.storyteller.craft-anything',
    'mudif-about', 'lxqt-about',
]

HIDE_IDS = {
    "libreoffice-startcenter", "libreoffice-xsltfilter",
    "lxqt-hibernate", "lxqt-leave", "lxqt-lockscreen", "lxqt-logout",
    "lxqt-reboot", "lxqt-shutdown", "lxqt-suspend", "lxqt-panel",
    "panel-preferences", "panel-desktop-handler", "openbox",
    "qterminal-drop", "debian-xterm", "debian-uxterm", "xterm",
    "uxterm", "texdoctk", "xfce4-session-logout", "xfce4-run",
    "xfce4-web-browser", "xfce4-file-manager", "xfce4-mail-reader",
    "xfce4-terminal-emulator", "pcmanfm-qt-desktop-pref",
    "thunar-bulk-rename", "gcr-prompter", "gcr-viewer",
    # Dev-tool junk that ships in the guest rootfs but is not a
    # user app (p284 start menu: FLUID, Qt Assistant/Designer/
    # Linguist, Vim, ImageMagick filled the pinned row). Hidden
    # from every shell list; still installed and runnable from
    # the terminal, only not presented as user programs.
    "fluid", "assistant", "designer", "linguist", "qdbusviewer",
    "vim", "gvim", "nvim", "imagemagick", "display-im6.q16",
    "display-im6", "display-im7.q16", "org.qtproject.qtdesigner",
    "org.qtproject.qtlinguist", "org.qtproject.qtassistant",
}

HIDE_PREFIXES = ("lxqt-config-", "okularApplication_",
                 "org.kde.kded", "org.kde.kiod", "org.kde.kwallet",
                 "org.freedesktop.impl.portal")


def hidden(app_id):
    if app_id in HIDE_IDS or app_id.startswith(HIDE_PREFIXES):
        return True
    if app_id.endswith("-settings") and app_id != "mudif-settings":
        return True
    if app_id.endswith("-preferences"):
        return True
    if app_id.endswith("-config") and app_id != "lxqt-config":
        return True
    return False


AR_NAMES = {
    "firefox-esr": "فايرفوكس", "firefox": "فايرفوكس",
    "chromium": "كروميوم", "chromium-browser": "كروميوم",
    "libreoffice-writer": "ليبر أوفيس",
    "libreoffice-startcenter": "ليبر أوفيس",
    "libreoffice-calc": "جداول ليبر", "libreoffice-impress": "عروض ليبر",
    "libreoffice-draw": "رسم ليبر", "libreoffice-base": "قواعد ليبر",
    "libreoffice-math": "رياضيات ليبر",
    "vlc": "في إل سي", "pcmanfm-qt": "الملفات",
    "qterminal": "الطرفية", "galculator": "الآلة الحاسبة",
    "okular": "أوكولار", "geany": "جني",
    "htop": "مراقب العمليات", "l3afpad": "المفكرة",
    "imagemagick": "معالج الصور", "gimp": "جيمب",
    "blender": "بلندر", "krita": "كريتا", "qbittorrent": "كيو بت تورنت",
    "org.qbittorrent.qBittorrent": "كيو بت تورنت",
    "lxqt-config": "الإعدادات", "lxqt-runner": "تشغيل",
    "pavucontrol-qt": "الصوت", "pavucontrol": "الصوت",
    "qps": "مراقب النظام",
    "lximage-qt": "عارض الصور", "lxqt-archiver": "الأرشيف",
    "com.github.lxqt.qterminal": "الطرفية",
    "ai.storyteller.craft-anything": "كرافت",
    "org.debian.galternatives": "البدائل",
    "xfce4-mime-settings": "التطبيقات الافتراضية",
    "xfce4-color-settings": "الألوان",
    "org.kde.okular": "أوكولار", "R": "لغة R",
    "btop": "مراقب النظام", "guvcview": "الكاميرا",
    "lxqt-about": "حول النظام", "xfce4-about": "حول النظام",
    "mudif-about": "حول مضيف", "mudif-launcher": "مشغّل مضيف",
    "mudif-settings": "إعدادات مضيف", "notepad": "المفكرة",
    "org.gnome.FileRoller": "الأرشيف",
    "org.kde.ghostwriter": "الكاتب", "org.xfce.mousepad": "المفكرة",
    "org.pulseaudio.pavucontrol": "الصوت",
    "qlipper": "الحافظة", "system-config-printer": "الطابعة",
    "thunar": "الملفات", "x11vnc": "مشاركة الشاشة",
    "xtigervncviewer": "عارض VNC", "xfce4-appfinder": "باحث التطبيقات",
    "display-im7.q16": "معالج الصور", "python3.13": "بايثون",
    "kvantummanager": "المظاهر", "lxqt-config": "الإعدادات",
}


CSS = b"""
* { font-family: Cairo, sans-serif; }
label { padding-top: 2px; padding-bottom: 2px; }
button label { padding-top: 2px; padding-bottom: 3px; }
tooltip { background: #FFFFFF; background-image: none; color: #1E1B3A;
  border: 1px solid #E5E5E5; border-radius: 8px; box-shadow: none; }
tooltip label { color: #1E1B3A; font-size: 11px; }
window { background: #FFFFFF; background-image: none; }
.col-label { color: white; font-size: 11px; font-weight: bold;
  text-shadow: 0 1px 3px rgba(0,0,0,0.85); }
.bar { background: rgba(247,247,247,0.92); border: 1px solid rgba(0,0,0,0.08); border-radius: 18px; }
.bar label { color: #1B1B1B; }
.bar button.pill-home { background: #593BFE; background-image: none; color: #fff;
  border: none; border-radius: 999px; padding: 6px 20px; font-weight: bold; }
.bar button.pill-home:hover { background: #7B5CFF; }
.bar button.pill-home label { color: #fff; font-size: 13px; font-weight: bold; }
.bar button.search { background: #F3F3F3; background-image: none; color: #475569;
  border: 1px solid #E5E5E5; border-radius: 999px; padding: 3px 16px;
  box-shadow: none; min-height: 30px; }
.bar button.search:hover { background: #EDE9FF; border-color: #C9C2FF; }
.bar button.search:active { background: #E7E3FF; }
.bar button.search label { color: #475569; font-size: 12px; }
.cell.tile0,.cell.tile1,.cell.tile2,.cell.tile3,.cell.tile4,.cell.tile5{background:#FFFFFF;border:1px solid #E5E5E5;border-radius:12px}
.tile0 label,.tile1 label,.tile2 label,.tile3 label,.tile4 label,.tile5 label{color:#1B1B1B}
.quick-on{background:#593BFE;color:white;border-radius:12px}.quick-off{background:#FFFFFF;color:#1B1B1B;border:1px solid #E5E5E5;border-radius:12px}
.bar button { background: transparent; border: none; box-shadow: none;
  padding: 2px; }
.bar button:hover { background: rgba(0,0,0,0.06); }
.bar button:active { background: rgba(89,59,254,0.28);
  border-radius: 10px; }
.bar button:focus { outline: none; box-shadow: none; }
.bar button.running { border-bottom: 3px solid #593BFE;
  background: rgba(89,59,254,0.12); border-radius: 10px; }
.bar button.running-active { border-bottom: 3px solid #593BFE;
  background: rgba(89,59,254,0.24); border-radius: 10px; }
.search { background-image: none; box-shadow: none; background: #F3F3F3; border: 1px solid #E5E5E5;
  border-radius: 999px; color: #475569; padding: 4px 16px; min-height: 30px; }
.search:hover { background: #EDE9FF; border-color: #C9C2FF; }
.panel { background: #FFFFFF; background-image: none; box-shadow: none;
  border: 2px solid #E7E3FF; border-radius: 18px; }
.mudif-card { background: #F6F4FF; border: 1px solid #E7E3FF; border-radius: 16px; padding: 10px 12px; }
.mudif-btn { background: #593BFE; color: white; border: none; border-radius: 14px; padding: 8px 14px; font-weight: bold; box-shadow: none; }
.mudif-btn:active { background: #7B2FF7; }
.mudif-soft { background: #F6F4FF; color: #1E1B3A; border: 1px solid #E7E3FF; border-radius: 14px; padding: 8px 12px; box-shadow: none; }
.mudif-soft:active { background: #593BFE; color: white; }
scale trough { min-height: 8px; border-radius: 4px; background: #E7E3FF; }
scale highlight { min-height: 8px; border-radius: 4px; background: #593BFE; }
scale slider { min-width: 22px; min-height: 22px; border-radius: 999px; background: #593BFE; border: 3px solid white; box-shadow: none; }
.start-btn { background: transparent; background-image: none; border: none;
  box-shadow: none; border-radius: 999px; padding: 0;
  min-width: 40px; min-height: 40px; }
.start-btn:hover { background: rgba(89,59,254,0.12); }
.start-btn:active { background: rgba(89,59,254,0.30); }
.cell-dark { color: #1E1B3A; font-size: 10px; font-weight: bold; }
.cell { background: transparent; border: none; box-shadow: none;
  padding: 2px; min-height: 0; min-width: 0; }
.cell:hover { background: rgba(89,59,254,0.08); border-radius: 10px; }
.title { color: #1E1B3A; font-size: 14px; font-weight: bold; }
.clock { font-size: 11px; color: #1E1B3A; }
.lang { font-size: 12px; color: #1E1B3A; }
.search-entry { background-image: none; box-shadow: none; background: #F3F3F3; border: 2px solid #593BFE;
  border-radius: 16px; color: #1E1B3A; padding: 8px 14px;
  font-size: 14px; }
.search-entry placeholder { color: #64748B; opacity: 1; }
.search-row { background: transparent; border: none; box-shadow: none;
  padding: 6px 10px; border-radius: 16px; }
.search-row:hover, .search-row:focus { background: rgba(89,59,254,0.12); }
.filter-chip { background: #F6F4FF; color: #1E1B3A; border: 1px solid #E7E3FF;
  border-radius: 999px; padding: 4px 14px; box-shadow: none; font-weight: bold; }
.filter-on { background: #593BFE; color: white; border: 1px solid #593BFE;
  border-radius: 999px; padding: 4px 14px; box-shadow: none; font-weight: bold; }
.tray-btn { background: transparent; border: none; box-shadow: none;
  padding: 3px; border-radius: 8px; }
.tray-btn:hover { background: rgba(89,59,254,0.12); }
.tray-btn:active { background: #593BFE; }
.all-apps-btn { background-image: none; box-shadow: none; background: #F3F3F3; border: 1px solid #E5E5E5;
  border-radius: 9px; color: #1E1B3A; font-size: 11px;
  font-weight: bold; padding: 4px 10px; box-shadow: none; }
.all-apps-btn:hover { background: rgba(89,59,254,0.14); }
.all-apps-btn:active { background: #593BFE; color: white; }
.group-title { color: #593BFE; font-size: 12px; font-weight: bold;
  padding: 6px 8px 0px 8px; }
.app-row { background: transparent; border: none; box-shadow: none;
  padding: 3px 10px; border-radius: 10px; min-height: 0; }
.app-row:hover, .app-row:focus { background: rgba(89,59,254,0.10); }
.app-row:active { background: rgba(89,59,254,0.22); }
.app-row-name { color: #1E1B3A; font-size: 13px; font-weight: bold; }
.app-row-id { color: #64748B; font-size: 10px; }
.clock-btn { background: transparent; border: none; box-shadow: none;
  padding: 2px 8px; border-radius: 10px; }
.clock-btn:hover { background: rgba(89,59,254,0.10); }
.clock-btn:active { background: rgba(89,59,254,0.28); }
.cal-day { color: #1E1B3A; font-size: 12px; padding: 4px 0;
  border-radius: 999px; }
.cal-today { background: #593BFE; color: white; font-weight: bold; }
.cal-head { color: #64748B; font-size: 11px; font-weight: bold;
  padding: 4px 0; }
.cal-nav { background-image: none; box-shadow: none; background: #F3F3F3; border: 1px solid #E5E5E5;
  border-radius: 9px; color: #1E1B3A; font-weight: bold;
  padding: 2px 12px; box-shadow: none; }
.cal-nav:active { background: #593BFE; color: white; }
menu.desktop-menu { background: #FFFFFF; background-image: none;
  border: 2px solid #E7E3FF; border-radius: 14px; padding: 6px;
  box-shadow: none; }
menu.desktop-menu menuitem { background: transparent;
  color: #1E1B3A; border-radius: 9px; padding: 6px 14px; }
menu.desktop-menu menuitem label { color: #1E1B3A; font-size: 12px; }
menu.desktop-menu menuitem:hover { background: rgba(89,59,254,0.12); }
menu.desktop-menu menuitem:disabled label { color: #94A3B8; }
menu.desktop-menu separator { background: #E7E3FF;
  margin: 4px 8px; min-height: 1px; }
"""


def parse_desktop(path):
    d = {}
    try:
        for line in open(path, encoding="utf-8", errors="ignore"):
            line = line.strip()
            if line.startswith("[") and d:
                break
            if "=" in line:
                k, v = line.split("=", 1)
                d.setdefault(k.strip(), v.strip())
    except OSError:
        return None
    if d.get("NoDisplay", "").lower() == "true":
        return None
    if d.get("Type", "Application") != "Application":
        return None
    app_id = os.path.basename(path)[:-8]
    name = AR_NAMES.get(app_id) or d.get("Name[ar]") or d.get("Name")
    exe = d.get("Exec")
    if not name or not exe:
        return None
    exe = re.sub(r"\s*%[fFuUdDnNickvm]", "", exe).replace("%%", "%")
    if d.get("Terminal", "").lower() == "true":
        exe = "qterminal -e " + exe
    return {"id": app_id, "name": name,
            "icon": d.get("Icon", ""), "exec": exe,
            "wmclass": d.get("StartupWMClass", "")}


def load_apps():
    apps = []
    for p in sorted(glob.glob("/usr/share/applications/*.desktop")):
        a = parse_desktop(p)
        if a:
            apps.append(a)
    apps = [a for a in apps if not hidden(a["id"])]
    apps.sort(key=lambda a: (PREFER.index(a["id"]) if a["id"] in PREFER else 99,
                             a["name"]))
    # One entry per display name (p205: LibreOffice Writer and
    # StartCenter both showed as ليبر أوفيس in column and pinned).
    seen, out = set(), []
    for a in apps:
        if a["name"] in seen:
            continue
        seen.add(a["name"])
        out.append(a)
    return out


_icon_cache = {}


def icon_pixbuf(a, size):
    ic = (a.get("icon") or "").strip()
    key = (ic, size)
    if key in _icon_cache:
        return _icon_cache[key]
    pix = None
    if ic.startswith("/") and os.path.exists(ic):
        try:
            pix = GdkPixbuf.Pixbuf.new_from_file_at_size(ic, size, size)
        except Exception:
            pix = None
    else:
        name = re.sub(r"\.(png|svg|xpm)$", "", os.path.basename(ic))
        theme = Gtk.IconTheme.get_default()
        if name:
            try:
                pix = theme.load_icon(name, size, 0)
            except Exception:
                pix = None
            if pix is None:
                pats = ["/usr/share/icons/*/*/apps/%s.*" % name,
                        "/usr/share/icons/*/*/*/apps/%s.*" % name,
                        "/usr/share/icons/hicolor/*/apps/%s.*" % name,
                        "/usr/share/pixmaps/%s.*" % name,
                        "/usr/local/share/icons/*/*/apps/%s.*" % name]
                hits = []
                for pat in pats:
                    hits += [h for h in glob.glob(pat)
                             if h.rsplit(".", 1)[-1].lower() in ("png", "svg", "xpm")]
                def dist(h):
                    m = re.search(r"/(\d+)x\d+/", h)
                    return abs(int(m.group(1)) - size) if m else 999
                hits.sort(key=dist)
                for h in hits:
                    try:
                        pix = GdkPixbuf.Pixbuf.new_from_file_at_size(h, size, size)
                        break
                    except Exception:
                        continue
        if pix is None:
            # Known real icon names per program: qterminal's
            # Icon=qterminal is absent from some themes and the
            # old chain fell to the generic blue window (rig
            # p244 terminal title/taskbar). Try the program's
            # real themed names first, generic last.
            known = {
                "qterminal": ("utilities-terminal", "terminal",
                              "org.lxqt.qterminal", "lxterminal"),
                "pcmanfm-qt": ("system-file-manager", "file-manager"),
                "lxqt-config": ("preferences-system", "systemsettings"),
                "pavucontrol-qt": ("multimedia-volume-control",
                                   "audio-volume-high"),
            }
            app_key = os.path.basename(
                (a.get("exec") or "").split()[0]) if a.get("exec") else ""
            for fb in known.get(app_key, ()) + known.get(
                    a.get("id", ""), ()):
                try:
                    pix = theme.load_icon(fb, size, 0)
                    break
                except Exception:
                    continue
        if pix is None:
            for fb in ("application-x-executable", "system-run",
                       "preferences-system"):
                try:
                    pix = theme.load_icon(fb, size, 0)
                    break
                except Exception:
                    continue
    if pix is not None and (pix.get_width() > size or pix.get_height() > size):
        # Theme/file icons can arrive far larger than requested;
        # an unscaled pixbuf inflated start-grid/recommended cells
        # and pushed the footer/recommended row out (p204/p205 rig).
        pix = pix.scale_simple(size, size, GdkPixbuf.InterpType.BILINEAR)
    _icon_cache[key] = pix
    return pix


def _norm_icon_key(v):
    k = re.sub(r"[^a-z0-9]+", "", (v or "").lower())
    # pavucontrol-qt window class vs pavucontrol exec/desktop id
    # (rig: Volume Control generic icon). Same for pcmanfm-qt.
    return k[:-2] if k.endswith("qt") and len(k) > 2 else k


def match_window_app(apps, win):
    """Real .desktop owner of a window, by WM_CLASS/app/exec/name."""
    keys = []
    for getter in ("get_class_group_name", "get_class_instance_name", "get_name"):
        try:
            keys.append(getattr(win, getter)() or "")
        except Exception:
            pass
    try:
        app = win.get_application()
        if app is not None:
            keys.append(app.get_name() or "")
    except Exception:
        pass
    wanted = {_norm_icon_key(k) for k in keys if _norm_icon_key(k)}
    for a in apps:
        exe = os.path.basename((a.get("exec") or "").split()[0]) if a.get("exec") else ""
        candidates = {_norm_icon_key(a.get("id")), _norm_icon_key(a.get("wmclass")),
                      _norm_icon_key(exe), _norm_icon_key(a.get("name"))}
        if wanted & candidates:
            return a
    return None


def set_net_wm_icon(win, pix):
    """Write the real app icon to _NET_WM_ICON for titlebar/Alt-Tab.

    Gtk3 PyGObject has no property_change at all (rig log:
    AttributeError on Gdk.Window, X11Window and Gdk module),
    so write the X property directly via libX11 ctypes.
    """
    if pix is None:
        return False
    try:
        import ctypes
        w, h = pix.get_width(), pix.get_height()
        raw = pix.get_pixels(); stride = pix.get_rowstride()
        nch = pix.get_n_channels()
        vals = [w, h]
        for y in range(h):
            row = y * stride
            for x in range(w):
                i = row + x * nch
                r, g, b = raw[i], raw[i + 1], raw[i + 2]
                a = raw[i + 3] if nch > 3 else 255
                vals.append((a << 24) | (r << 16) | (g << 8) | b)
        x11 = ctypes.CDLL("libX11.so.6")
        x11.XOpenDisplay.restype = ctypes.c_void_p
        x11.XInternAtom.restype = ctypes.c_ulong
        disp = x11.XOpenDisplay(os.environ.get("DISPLAY", ":6").encode())
        if not disp:
            return False
        try:
            atom = x11.XInternAtom(ctypes.c_void_p(disp),
                                   b"_NET_WM_ICON", False)
            cardinal = x11.XInternAtom(ctypes.c_void_p(disp),
                                       b"CARDINAL", False)
            arr = (ctypes.c_ulong * len(vals))(*vals)
            # XChangeProperty(dpy, w, property, type, format=32,
            # mode=PropModeReplace=0, data, nelements). Format 32
            # data is array of long on 64-bit Xlib.
            x11.XChangeProperty(ctypes.c_void_p(disp),
                                ctypes.c_ulong(win.get_xid()),
                                ctypes.c_ulong(atom),
                                ctypes.c_ulong(cardinal), 32, 0,
                                arr, len(vals))
            x11.XFlush(ctypes.c_void_p(disp))
        finally:
            x11.XCloseDisplay(ctypes.c_void_p(disp))
        return True
    except Exception as exc:
        shell_log("set _NET_WM_ICON failed: %r" % (exc,))
        return False


class _EwmhWin:
    """One real window from EWMH properties (Wnck fallback)."""
    def __init__(self, xid, name, wm_class, minimized):
        self._xid = xid; self._name = name
        self._class = wm_class; self._min = minimized
    def get_xid(self):
        return self._xid
    def get_name(self):
        return self._name
    def get_class_group_name(self):
        return self._class
    def get_class_instance_name(self):
        return self._class
    def is_minimized(self):
        return self._min


def ewmh_windows():
    """(windows, active_xid) from _NET_CLIENT_LIST via libX11.

    Wnck typelib is absent on some guests; the taskbar running
    programs must still show real icon + underline, so read
    EWMH directly. Desktop/dock/skip-tasklist windows excluded.
    """
    import ctypes
    x11 = ctypes.CDLL("libX11.so.6")
    x11.XOpenDisplay.restype = ctypes.c_void_p
    x11.XDefaultRootWindow.restype = ctypes.c_ulong
    x11.XInternAtom.restype = ctypes.c_ulong
    # No XSetErrorHandler here: the process-global handler
    # above owns it (a local callback here dangled, p284).
    disp = x11.XOpenDisplay(
        os.environ.get("DISPLAY", ":6").encode())
    if not disp:
        return [], None
    D = ctypes.c_void_p(disp)
    root = x11.XDefaultRootWindow(D)

    def prop(win, name):
        atom = x11.XInternAtom(D, name.encode(), False)
        atype = ctypes.c_ulong(0); afmt = ctypes.c_int(0)
        nitems = ctypes.c_ulong(0); after = ctypes.c_ulong(0)
        data = ctypes.c_void_p(0)
        r = x11.XGetWindowProperty(
            D, ctypes.c_ulong(win), ctypes.c_ulong(atom), 0, 1024,
            False, 0, ctypes.byref(atype), ctypes.byref(afmt),
            ctypes.byref(nitems), ctypes.byref(after),
            ctypes.byref(data))
        if r != 0 or not data.value or not nitems.value:
            return None, 0
        return data, nitems.value

    def atoms(win, name):
        data, n = prop(win, name)
        if not data:
            return []
        vals = list((ctypes.c_ulong * n).from_address(data.value))
        x11.XFree(data)
        return vals

    def text(win, name):
        data, n = prop(win, name)
        if not data:
            return ""
        raw = ctypes.string_at(data.value, n)
        x11.XFree(data)
        return raw.split(b"\x00")[0].decode("utf-8", "replace")

    def atom(name):
        return x11.XInternAtom(D, name.encode(), False)

    skip_types = {atom("_NET_WM_WINDOW_TYPE_DESKTOP"),
                  atom("_NET_WM_WINDOW_TYPE_DOCK"),
                  atom("_NET_WM_WINDOW_TYPE_SPLASH"),
                  atom("_NET_WM_WINDOW_TYPE_TOOLBAR"),
                  atom("_NET_WM_WINDOW_TYPE_MENU")}
    skip_states = {atom("_NET_WM_STATE_SKIP_TASKBAR"),
                   atom("_NET_WM_STATE_SKIP_PAGER")}
    hidden = atom("_NET_WM_STATE_HIDDEN")
    active_list = atoms(root, "_NET_ACTIVE_WINDOW")
    active = active_list[0] if active_list else None
    windows = []
    for xid in atoms(root, "_NET_CLIENT_LIST"):
        types = atoms(xid, "_NET_WM_WINDOW_TYPE")
        if types and set(types) & skip_types:
            continue
        states = atoms(xid, "_NET_WM_STATE")
        if set(states) & skip_states:
            continue
        name = text(xid, "_NET_WM_NAME") or text(xid, "WM_NAME")
        wm_class = text(xid, "WM_CLASS")
        windows.append(_EwmhWin(xid, name, wm_class,
                                hidden in states))
    x11.XCloseDisplay(D)
    return windows, active


def ewmh_activate(xid, minimize=False):
    import ctypes
    x11 = ctypes.CDLL("libX11.so.6")
    x11.XOpenDisplay.restype = ctypes.c_void_p
    x11.XDefaultRootWindow.restype = ctypes.c_ulong
    x11.XInternAtom.restype = ctypes.c_ulong
    disp = x11.XOpenDisplay(
        os.environ.get("DISPLAY", ":6").encode())
    if not disp:
        return
    D = ctypes.c_void_p(disp)
    root = x11.XDefaultRootWindow(D)
    if minimize:
        x11.XIconifyWindow(D, ctypes.c_ulong(xid), 0)
    else:
        class Ev(ctypes.Structure):
            _fields_ = [("type", ctypes.c_int),
                        ("serial", ctypes.c_ulong),
                        ("send_event", ctypes.c_int),
                        ("display", ctypes.c_void_p),
                        ("window", ctypes.c_ulong),
                        ("message_type", ctypes.c_ulong),
                        ("format", ctypes.c_int),
                        ("data", ctypes.c_long * 5)]
        ev = Ev()
        ev.type = 33  # ClientMessage
        ev.window = xid
        ev.message_type = x11.XInternAtom(
            D, b"_NET_ACTIVE_WINDOW", False)
        ev.format = 32
        ev.data[0] = 1  # source: application
        ev.data[1] = 0  # CurrentTime
        x11.XSendEvent(D, ctypes.c_ulong(root), False,
                       ctypes.c_long(0x180000), ctypes.byref(ev))
        x11.XMapRaised(D, ctypes.c_ulong(xid))
    x11.XFlush(D)
    x11.XCloseDisplay(D)

def set_strut(win, vals):
    """Reserve screen edge via _NET_WM_STRUT_PARTIAL (12 cardinals).

    Openbox margins alone only affect maximize/initial placement;
    a dragged window could slide under the column/taskbar layer
    (owner photo 2026-12-21). A real strut makes the window
    manager keep every window out of the reserved edge.
    """
    try:
        import ctypes
        x11 = ctypes.CDLL("libX11.so.6")
        x11.XOpenDisplay.restype = ctypes.c_void_p
        x11.XInternAtom.restype = ctypes.c_ulong
        disp = x11.XOpenDisplay(os.environ.get("DISPLAY", ":6").encode())
        if not disp:
            return False
        try:
            for name, data in (("_NET_WM_STRUT_PARTIAL", vals),
                               ("_NET_WM_STRUT", vals[:4])):
                atom = x11.XInternAtom(ctypes.c_void_p(disp),
                                       name.encode(), False)
                cardinal = x11.XInternAtom(ctypes.c_void_p(disp),
                                           b"CARDINAL", False)
                arr = (ctypes.c_ulong * len(data))(*data)
                gdk_win = win.get_window()
                xid = gdk_win.get_xid() if gdk_win is not None else 0
                if not xid:
                    shell_log("set strut failed: no xid (GdkX11?)")
                    return False
                x11.XChangeProperty(ctypes.c_void_p(disp),
                                    ctypes.c_ulong(xid),
                                    ctypes.c_ulong(atom),
                                    ctypes.c_ulong(cardinal), 32, 0,
                                    arr, len(data))
            x11.XFlush(ctypes.c_void_p(disp))
        finally:
            x11.XCloseDisplay(ctypes.c_void_p(disp))
        shell_log("strut set xid=%s vals=%s" % (xid, vals[:4]))
        return True
    except Exception as exc:
        shell_log("set strut failed: %r" % (exc,))
        return False


def launch(a):
    env = dict(os.environ)
    env.setdefault("DISPLAY", ":6")
    env["HOME"] = "/root"
    env["XDG_RUNTIME_DIR"] = "/run/user/0"
    if "DBUS_SESSION_BUS_ADDRESS" not in env and \
            os.path.exists("/run/user/0/bus"):
        env["DBUS_SESSION_BUS_ADDRESS"] = "unix:path=/run/user/0/bus"
    shell_log("launch: " + a["exec"])
    try:
        subprocess.Popen(a["exec"], shell=True, env=env,
                         stdout=open("/tmp/mudif-shell.log", "ab"),
                         stderr=subprocess.STDOUT,
                         start_new_session=True)
    except Exception as exc:
        shell_log("launch failed: %r" % (exc,))


def circular_pixbuf(path, size):
    # mudif-app.png is an opaque square. Clip it to a true circle
    # with transparent corners instead of showing a purple square.
    pix = GdkPixbuf.Pixbuf.new_from_file_at_size(path, size, size)
    if not pix.get_has_alpha():
        pix = pix.add_alpha(False, 0, 0, 0)
    # Pure-pixbuf circular clip: Gdk.cairo_set_source_pixbuf
    # needs gi-cairo too, and its failure turned the penguin
    # start button into the text label (rig p246).
    w, h = pix.get_width(), pix.get_height()
    stride, nch = pix.get_rowstride(), pix.get_n_channels()
    raw = bytearray(pix.get_pixels())
    cx, cy, r = w / 2.0, h / 2.0, min(w, h) / 2.0
    for yy in range(h):
        for xx in range(w):
            if (xx + 0.5 - cx) ** 2 + (yy + 0.5 - cy) ** 2 > r * r:
                raw[yy * stride + xx * nch + 3] = 0
    return GdkPixbuf.Pixbuf.new_from_bytes(
        GLib.Bytes.new(bytes(raw)), GdkPixbuf.Colorspace.RGB,
        True, 8, w, h, stride)


def mudif_logo_pixbuf(size):
    for logo in (os.environ.get("MUDIF_START_ICON", ""),
                 "/usr/share/icons/mudif-sample/mudif-app.png",
                 "/usr/share/icons/hicolor/192x192/apps/mudif.png",
                 "/usr/share/pixmaps/mudif.png"):
        if logo and os.path.exists(logo):
            return circular_pixbuf(logo, size)
    return None


def shell_log(message):
    try:
        with open("/tmp/mudif-shell.log", "a", encoding="utf-8") as f:
            f.write(message + "\n")
    except OSError:
        pass


# Rounded window corners WITHOUT cairo: the guest has no
# pycairo/gi-cairo (see circular_pixbuf), so the old
# cairo-surface shape in Shell.window raised ImportError,
# was swallowed, and every panel showed black square corners
# outside its CSS border-radius (p284 calendar/start). Shape
# the X window directly with libXext XShapeCombineRectangles
# (scanline rectangles), same ctypes pattern as the strut and
# desktop-menu grab. No compositor needed: the X server clips.
_SHAPE_X = {"disp": None, "lib": None, "failed": False}


def apply_rounded_shape(widget, radius):
    """Clip widget's X window to a rounded rect of `radius`.

    Call on size-allocate and map; a no-op until the widget is
    realized. Radius must match the CSS border-radius, else
    the band between the two radii paints window background.
    """
    try:
        alloc = widget.get_allocation()
        w, h = alloc.width, alloc.height
        gdk_win = widget.get_window()
        if gdk_win is None or w <= 2 * radius or h <= 2 * radius:
            return False
        import ctypes, math
        if _SHAPE_X["disp"] is None and not _SHAPE_X["failed"]:
            x11 = ctypes.CDLL("libX11.so.6")
            x11.XOpenDisplay.restype = ctypes.c_void_p
            x11.XOpenDisplay.argtypes = [ctypes.c_char_p]
            disp = x11.XOpenDisplay(
                os.environ.get("DISPLAY", ":6").encode())
            if not disp:
                _SHAPE_X["failed"] = True
                shell_log("rounded shape: cannot open display")
                return False
            _SHAPE_X["disp"] = disp
            _SHAPE_X["lib"] = ctypes.CDLL("libXext.so.6")
        if _SHAPE_X["failed"]:
            return False

        class XRectangle(ctypes.Structure):
            _fields_ = [("x", ctypes.c_short), ("y", ctypes.c_short),
                        ("width", ctypes.c_ushort),
                        ("height", ctypes.c_ushort)]

        rects = []
        for y in range(h):
            if y < radius:
                dy = radius - y - 0.5
            elif y >= h - radius:
                dy = y - (h - radius) + 0.5
            else:
                dy = 0.0
            inset = 0
            if dy:
                inset = int(math.ceil(
                    radius - math.sqrt(max(0.0, radius * radius
                                           - dy * dy))))
            rects.append(XRectangle(inset, y, w - 2 * inset, 1))
        arr = (XRectangle * len(rects))(*rects)
        xext = _SHAPE_X["lib"]
        # ShapeBounding=0, ShapeSet=0, Unsorted=0.
        xext.XShapeCombineRectangles(
            ctypes.c_void_p(_SHAPE_X["disp"]),
            ctypes.c_ulong(gdk_win.get_xid()), 0, 0, 0,
            arr, len(rects), 0, 0)
        x11 = ctypes.CDLL("libX11.so.6")
        x11.XFlush(ctypes.c_void_p(_SHAPE_X["disp"]))
    except Exception as exc:
        if not _SHAPE_X["failed"]:
            _SHAPE_X["failed"] = True
            shell_log("rounded shape failed: %r" % (exc,))
    return False


# One process-global X error handler, kept alive for the whole
# process. XSetErrorHandler is global in Xlib: installing a
# fresh ctypes callback inside a function (ewmh_windows did,
# every 700 ms) leaves Xlib holding a dangling function
# pointer once that callback is garbage-collected, and the
# next X error on any connection segfaults the shell. That
# is what killed the shell when pcmanfm restarted (p284).
_X_ERRORS = []
_X_ERR_CB = None
try:
    import ctypes as _ctypes

    class _XError(_ctypes.Structure):
        _fields_ = [("type", _ctypes.c_int),
                    ("display", _ctypes.c_void_p),
                    ("resourceid", _ctypes.c_ulong),
                    ("serial", _ctypes.c_ulong),
                    ("error_code", _ctypes.c_ubyte),
                    ("request_code", _ctypes.c_ubyte),
                    ("minor_code", _ctypes.c_ubyte)]

    def _on_x_error(_d, e):
        err = _ctypes.cast(e, _ctypes.POINTER(_XError)).contents
        _X_ERRORS.append((err.error_code, err.request_code))
        del _X_ERRORS[:-32]
        return 0

    _X_ERR_CB = _ctypes.CFUNCTYPE(
        _ctypes.c_int, _ctypes.c_void_p, _ctypes.c_void_p)(
            _on_x_error)
    _ctypes.CDLL("libX11.so.6").XSetErrorHandler(_X_ERR_CB)
except Exception:
    pass


def cell(a, icon_px, dark=False, on_click=None, should_click=None, tile=None):
    btn = Gtk.Button()
    btn.set_relief(Gtk.ReliefStyle.NONE)
    btn.set_size_request(-1, icon_px + 28)
    btn.get_style_context().add_class("cell")
    if tile is not None:
        btn.get_style_context().add_class("tile%d" % (tile % 6))
    btn.set_tooltip_text(a["name"])
    box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=1)
    pix = icon_pixbuf(a, icon_px)
    img = Gtk.Image.new_from_pixbuf(pix) if pix is not None else Gtk.Image()
    img.set_size_request(icon_px, icon_px)
    box.pack_start(img, False, False, 0)
    lab = Gtk.Label(label=a["name"])
    lab.set_line_wrap(True)
    lab.set_lines(2)
    lab.set_ellipsize(3)  # Pango.EllipsizeMode.END
    lab.set_max_width_chars(13)
    lab.set_justify(Gtk.Justification.CENTER)
    lab.get_style_context().add_class("cell-dark" if dark else "col-label")
    box.pack_start(lab, False, False, 0)
    btn.add(box)
    def clicked(_b):
        if should_click is not None and not should_click():
            return
        launch(a)
        if on_click:
            on_click()
    btn.connect("clicked", clicked)
    return btn


class Shell:
    def __init__(self):
        self.apps = load_apps()
        self.start = None
        self.search_panel = None
        self.calendar_panel = None
        self.action_panel = None
        self.taskview_panel = None
        self.extra_panel = None
        self._extra_key = None
        self._menu_signal_sent = False
        self._menu_signal_pending = None
        self._menu_signal_source = None
        self._quick = {}
        self._cal_offset = 0
        self.bar = None
        self.clock = None
        self.clock_btn = None
        self.running_box = None
        self._running_signature = None
        self._wnck_warned = False
        self._volume_btn = None
        self._volume_label = None
        self._pending_geometry = None
        self._pending_count = 0
        self._now = None
        self._cal_big = None
        self._cal_full = None
        self._cal_render = None
        self._cal_date = None
        self.W, self.H = self.geometry()
        self.build_taskbar()
        try:
            with open("/tmp/mudif-shell.ready", "w") as f:
                f.write("ready\n")
        except OSError:
            pass
        GLib.timeout_add_seconds(20, self.tick)
        # Clock: 1 s tick, label writes only on minute change.
        # The old 20 s-only tick left the taskbar up to a
        # minute behind a freshly opened calendar, and the
        # calendar never updated while open (audit p285).
        GLib.timeout_add(1000, self._clock_tick)
        self.tick()
        GLib.timeout_add(1000, self._check_geometry)
        GLib.timeout_add(700, self.refresh_running)
        self.refresh_running()
        self.desktop_menu = DesktopMenu(self)

    def geometry(self):
        try:
            disp = Gdk.Display.get_default()
            mon = disp.get_primary_monitor() or disp.get_monitor(0)
            g = mon.get_geometry()
            if g.width > 0 and g.height > 0:
                return g.width, g.height
        except Exception:
            pass
        return 1280, 720

    def _check_geometry(self):
        w, h = self.geometry()
        if abs(w - self.W) <= 4 and abs(h - self.H) <= 4:
            self._pending_geometry = None
            self._pending_count = 0
            return True
        if (w, h) == self._pending_geometry:
            self._pending_count += 1
        else:
            self._pending_geometry = (w, h)
            self._pending_count = 1
            return True
        if self._pending_count < 2:
            return True
        old_landscape = self.W >= self.H
        self.W, self.H = w, h
        self._pending_geometry = None
        self._pending_count = 0
        self.close_start()
        self.close_search()
        self.close_calendar()
        self.close_action()
        self.close_taskview()
        if old_landscape != (w >= h):
            if self.bar is not None:
                self.bar.destroy()
            self.build_taskbar()
            self._running_signature = None
            self.refresh_running()
        elif self.bar is not None:
            self.bar.set_size_request(self.W - 16, 56)
            self.bar.resize(self.W - 16, 56)
            self.bar.move(8, self.H - 64)
            set_strut(self.bar, [0, 0, 0, 48,
                                 0, 0, 0, 0, 0, 0, 0, max(0, self.W - 1)])
        self.tick()
        return True

    def window(self, dock=False, rounded=True):
        win = Gtk.Window(type=Gtk.WindowType.TOPLEVEL)
        win.set_accept_focus(False)
        win.set_decorated(False)
        win.set_skip_taskbar_hint(True)
        win.set_skip_pager_hint(True)
        win.set_keep_above(dock)
        if dock:
            win.set_type_hint(Gdk.WindowTypeHint.DOCK)
        win.set_app_paintable(False)
        if rounded:
            # Radius 18 = .panel border-radius. XShape, not
            # cairo: the guest has no pycairo, so the old shape
            # never applied and panels had black corners (p284).
            win.connect("size-allocate",
                        lambda w, _a: apply_rounded_shape(w, 18))
            win.connect("map-event",
                        lambda w, _e: apply_rounded_shape(w, 18))
        return win

    def build_taskbar(self):
        bar = self.window(dock=True, rounded=False)
        bar.get_style_context().add_class("bar")
        lay = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=2)
        lay.set_direction(Gtk.TextDirection.LTR)
        lay.set_margin_start(10)
        lay.set_margin_end(10)
        lang = Gtk.Button(label="عربي")
        lang.set_relief(Gtk.ReliefStyle.NONE)
        lang.get_style_context().add_class("clock-btn")
        lang.set_tooltip_text("اللغة ولوحة المفاتيح")
        def lang_clicked():
            self.toggle_panel("language")
        self._press(lang, "lang", lang_clicked)
        center = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=2)
        center.set_direction(Gtk.TextDirection.LTR)
        start_btn = Gtk.Button()
        start_btn.set_relief(Gtk.ReliefStyle.NONE)
        start_btn.get_style_context().add_class("start-btn")
        start_btn.set_tooltip_text("قائمة البدء")
        try:
            pix = mudif_logo_pixbuf(34)
        except Exception:
            pix = None
        if pix is not None:
            start_btn.set_image(Gtk.Image.new_from_pixbuf(pix))
        else:
            start_btn.set_label("مضيف")
        start_btn.set_size_request(42, 42)
        def start_pressed(_b, event):
            if event.button == 1:
                self.toggle_start()
                return True
            return False
        start_btn.connect("button-press-event", start_pressed)
        pin_n = 4 if self.W >= 850 else 2
        for a in self.apps[:pin_n]:
            b = Gtk.Button()
            b.set_relief(Gtk.ReliefStyle.NONE)
            pix = icon_pixbuf(a, 28)
            if pix is not None:
                b.set_image(Gtk.Image.new_from_pixbuf(pix))
            b.set_size_request(40, 40)
            b.set_tooltip_text(a["name"])
            def clicked(a=a):
                self.close_start()
                launch(a)
            self._press(b, "pin-" + a["id"], clicked)
            center.pack_start(b, False, False, 0)
        self.running_box = Gtk.Box(
            orientation=Gtk.Orientation.HORIZONTAL, spacing=2)
        self.running_box.set_direction(Gtk.TextDirection.LTR)
        center.pack_start(self.running_box, False, False, 0)
        self._running_signature = None
        pill = Gtk.Button(label="مضيف")
        pill.set_relief(Gtk.ReliefStyle.NONE)
        pill.get_style_context().add_class("pill-home")
        pill.set_tooltip_text("لوحة مضيف")
        pill.set_valign(Gtk.Align.CENTER)
        pill.set_margin_top(7); pill.set_margin_bottom(7)
        def pill_clicked():
            import subprocess as _sp
            _sp.Popen(["mudif-hub"])
        self._press(pill, "pill-home", pill_clicked)
        center.pack_start(pill, False, False, 0)
        search = Gtk.Button()
        search.get_style_context().add_class("search")
        sbox = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        sbox.set_direction(Gtk.TextDirection.RTL)
        simg = Gtk.Image.new_from_icon_name(
            "system-search-symbolic", Gtk.IconSize.BUTTON)
        simg.set_pixel_size(16)
        sbox.pack_start(simg, False, False, 0)
        sbox.pack_start(Gtk.Label(label="ابحث هنا"), False, False, 0)
        sbox.set_halign(Gtk.Align.CENTER)
        sbox.set_valign(Gtk.Align.CENTER)
        search.add(sbox)
        search.set_valign(Gtk.Align.CENTER)
        search.set_margin_top(7)
        search.set_margin_bottom(7)
        search.set_size_request(190 if self.W >= 900 else 130, 32)
        self._press(search, "task-search", self.toggle_search)
        center.pack_start(search, False, False, 0)
        center.pack_start(start_btn, False, False, 0)
        tv = Gtk.Button()
        tv.set_relief(Gtk.ReliefStyle.NONE)
        tv.get_style_context().add_class("tray-btn")
        tv.set_size_request(40, 40)
        tv.set_tooltip_text("عرض المهام")
        for _n in ("view-app-grid", "view-grid", "workspace-switcher",
                   "show-apps", "view-app-grid-symbolic",
                   "view-grid-symbolic"):
            try:
                _pix = Gtk.IconTheme.get_default().load_icon(_n, 26, 0)
                _img = Gtk.Image.new_from_pixbuf(_pix)
                _img.set_halign(Gtk.Align.CENTER)
                _img.set_valign(Gtk.Align.CENTER)
                tv.set_image(_img)
                break
            except Exception:
                continue
        else:
            tv.set_label("▦")
        self._press(tv, "task-view", self.toggle_taskview)
        center.pack_start(tv, False, False, 0)
        lay.pack_start(Gtk.Box(), True, True, 0)
        lay.pack_start(center, False, False, 0)
        lay.pack_start(Gtk.Box(), True, True, 0)
        tray = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        tray.set_direction(Gtk.TextDirection.LTR)
        theme = Gtk.IconTheme.get_default()
        for names, tip, exe in (
                (("bluetooth", "bluetooth-active", "bluetooth-symbolic",
                  "bluetooth-active-symbolic"), "بلوتوث", "bluetooth"),
                (("audio-volume-high", "audio-volume-medium",
                  "multimedia-volume-control"), "الصوت", "mkdir -p /run/user/0 ~/.config/pulse; printf 'autospawn = yes\\n' > ~/.config/pulse/client.conf; XDG_RUNTIME_DIR=/run/user/0 pulseaudio --start 2>/dev/null; for i in 1 2 3 4 5 6 7 8 9 10; do XDG_RUNTIME_DIR=/run/user/0 pactl info >/dev/null 2>&1 && break; sleep 0.3; done; if XDG_RUNTIME_DIR=/run/user/0 pactl info >/dev/null 2>&1; then if command -v pavucontrol-qt >/dev/null; then XDG_RUNTIME_DIR=/run/user/0 pavucontrol-qt; elif command -v pavucontrol >/dev/null; then XDG_RUNTIME_DIR=/run/user/0 pavucontrol; else lxqt-config; fi; else lxqt-config; fi"),
                (("battery-full-symbolic", "battery-good-symbolic",
                  "battery-full", "battery-good", "battery"),
                 "البطارية", "lxqt-config")):
            pix = None
            for n in names:
                try:
                    pix = theme.load_icon(n, 20, 0)
                    break
                except Exception:
                    continue
            b = Gtk.Button()
            b.set_relief(Gtk.ReliefStyle.NONE)
            b.get_style_context().add_class("tray-btn")
            if pix is not None:
                img = Gtk.Image.new_from_pixbuf(pix)
                img.set_halign(Gtk.Align.CENTER)
                img.set_valign(Gtk.Align.CENTER)
                b.set_image(img)
            else:
                b.set_label(tip[:2])
            b.set_size_request(36, 36)
            b.set_tooltip_text(tip)
            if tip == "الصوت":
                vbox = Gtk.Box(
                    orientation=Gtk.Orientation.HORIZONTAL, spacing=2)
                if pix is not None:
                    vbox.pack_start(
                        Gtk.Image.new_from_pixbuf(pix), False, False, 0)
                self._volume_label = Gtk.Label(label="…")
                self._volume_label.get_style_context().add_class("clock")
                vbox.pack_start(self._volume_label, False, False, 0)
                old = b.get_child()
                if old is not None:
                    b.remove(old)
                b.add(vbox)
                b.set_size_request(58, 36)
                self._volume_btn = b
            def tray_clicked(e=exe, tip=tip):
                if e == "bluetooth":
                    self.request_bluetooth(); return
                if tip == "الصوت":
                    self.toggle_panel("sound"); return
                if tip == "البطارية":
                    self.toggle_panel("battery"); return
                self.close_start()
                self.close_search()
                self.close_calendar()
                launch({"exec": e})
            self._press(b, "tray-" + tip, tray_clicked)
            tray.pack_start(b, False, False, 0)
        for names, tip, key in (
                (("network-wireless", "network-wireless-symbolic",
                  "network-wired"), "Wi-Fi", "wifi"),
                (("weather-clear-symbolic", "weather-few-clouds-symbolic",
                  "weather-clear", "applications-internet"),
                 "الطقس والأخبار", "news"),
                (("preferences-system-symbolic", "emblem-system-symbolic",
                  "preferences-system", "system-run"),
                 "الإعدادات", "settings")):
            b = Gtk.Button(); b.set_relief(Gtk.ReliefStyle.NONE)
            b.get_style_context().add_class("tray-btn")
            b.set_size_request(36, 36); b.set_tooltip_text(tip)
            for n in names:
                try:
                    b.set_image(Gtk.Image.new_from_pixbuf(
                        theme.load_icon(n, 20, 0))); break
                except Exception:
                    continue
            else:
                b.set_label(tip[:2])
            self._press(b, "tray-" + key,
                        lambda k=key: self.toggle_panel(k))
            tray.pack_start(b, False, False, 0)
        bell = Gtk.Button()
        bell.set_relief(Gtk.ReliefStyle.NONE)
        bell.get_style_context().add_class("tray-btn")
        bell.set_tooltip_text("مركز الإجراءات والإشعارات")
        bell.set_size_request(36, 36)
        for n in ("notifications", "notification",
                  "preferences-system-notifications", "dialog-information"):
            try:
                bell.set_image(Gtk.Image.new_from_pixbuf(
                    theme.load_icon(n, 20, 0)))
                break
            except Exception:
                continue
        else:
            bell.set_label("تنبيه")
        self._press(bell, "action-center", self.toggle_action)
        tray.pack_start(bell, False, False, 0)
        self.clock = Gtk.Label()
        self.clock.get_style_context().add_class("clock")
        self.clock.set_justify(Gtk.Justification.CENTER)
        right = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=10)
        right.set_direction(Gtk.TextDirection.LTR)
        right.pack_start(lang, False, False, 0)
        right.pack_start(tray, False, False, 0)
        clock_btn = Gtk.Button()
        clock_btn.set_relief(Gtk.ReliefStyle.NONE)
        clock_btn.get_style_context().add_class("clock-btn")
        clock_btn.add(self.clock)
        clock_btn.set_tooltip_text("الساعة والتقويم")
        self._press(clock_btn, "clock", self.toggle_calendar)
        self.clock_btn = clock_btn
        right.pack_start(clock_btn, False, False, 0)
        lay.pack_start(right, False, False, 0)
        lay.reorder_child(right, 0)
        bar.add(lay)
        bar.set_gravity(Gdk.Gravity.STATIC)
        bar.set_resizable(False)
        bar.set_size_request(self.W - 16, 56)
        bar.show_all()
        bar.resize(self.W - 16, 56)
        bar.move(8, self.H - 64)
        set_strut(bar, [0, 0, 0, 64,
                        0, 0, 0, 0, 0, 0, 0, max(0, self.W - 1)])
        self.bar = bar

    def refresh_running(self):
        if self.running_box is None:
            return True
        if Wnck is None:
            try:
                windows, active = ewmh_windows()
            except Exception as exc:
                shell_log(f"ewmh windows failed: {exc!r}")
                return True
            signature = tuple(
                (w.get_xid(), w.get_name(),
                 w.get_xid() == active,
                 w.is_minimized()) for w in windows)
            if signature == self._running_signature:
                return True
            self._running_signature = signature
            for child in list(self.running_box.get_children()):
                self.running_box.remove(child); child.destroy()
            for win in windows:
                btn = Gtk.Button()
                btn.set_relief(Gtk.ReliefStyle.NONE)
                btn.get_style_context().add_class(
                    "running-active" if win.get_xid() == active
                    else "running")
                btn.set_size_request(42, 42)
                btn.set_tooltip_text(win.get_name() or "برنامج مشغل")
                owner = match_window_app(self.apps, win)
                pix = icon_pixbuf(owner, 28) if owner else None
                if pix is None:
                    pix = icon_pixbuf(
                        {"icon": "application-x-executable"}, 28)
                if pix is not None:
                    btn.set_image(Gtk.Image.new_from_pixbuf(pix))
                def pressed(_b, event, xid=win.get_xid(),
                            was_active=win.get_xid() == active):
                    if event.button == 1:
                        ewmh_activate(xid, minimize=was_active)
                        GLib.timeout_add(250, self.refresh_running)
                    return True
                btn.connect("button-press-event", pressed)
                self.running_box.pack_start(btn, False, False, 0)
            self.running_box.show_all()
            return True
        try:
            screen = Wnck.Screen.get_default()
            screen.force_update()
            active = screen.get_active_window()
            windows = []
            for win in screen.get_windows():
                try:
                    if win.is_skip_tasklist() or win.is_skip_pager():
                        continue
                    if win.get_window_type() != Wnck.WindowType.NORMAL:
                        continue
                    windows.append(win)
                except Exception:
                    continue
            signature = tuple(
                (win.get_xid(), win.get_name(),
                 bool(active is not None and
                      win.get_xid() == active.get_xid()),
                 win.is_minimized()) for win in windows)
            if signature == self._running_signature:
                done = getattr(self, "_icon_done_xids", None)
                if done is None:
                    done = self._icon_done_xids = set()
                for win in windows:
                    if win.get_xid() in done:
                        continue
                    owner = match_window_app(self.apps, win)
                    if owner is None:
                        continue
                    pix = icon_pixbuf(owner, 48)
                    if pix is not None and set_net_wm_icon(win, pix):
                        done.add(win.get_xid())
                return True
            self._running_signature = signature
            for child in list(self.running_box.get_children()):
                self.running_box.remove(child)
                child.destroy()
            for win in windows:
                btn = Gtk.Button()
                btn.set_relief(Gtk.ReliefStyle.NONE)
                is_active = bool(
                    active is not None and win.get_xid() == active.get_xid())
                btn.get_style_context().add_class(
                    "running-active" if is_active else "running")
                btn.set_size_request(42, 42)
                btn.set_tooltip_text(win.get_name() or "برنامج مشغل")
                pix = None
                owner = match_window_app(self.apps, win)
                if owner is not None:
                    pix = icon_pixbuf(owner, 28)
                    if pix is not None:
                        set_net_wm_icon(win, icon_pixbuf(owner, 48) or pix)
                if pix is None:
                    try:
                        pix = win.get_icon()
                        if pix is not None and (
                                pix.get_width() != 28
                                or pix.get_height() != 28):
                            pix = pix.scale_simple(
                                28, 28, GdkPixbuf.InterpType.BILINEAR)
                    except Exception:
                        pix = None
                if pix is None:
                    pix = icon_pixbuf(
                        {"icon": "application-x-executable"}, 28)
                if pix is not None:
                    btn.set_image(Gtk.Image.new_from_pixbuf(pix))
                else:
                    btn.set_label("●")
                def running_pressed(_b, event, xid=win.get_xid()):
                    if event.button != 1:
                        return False
                    try:
                        screen2 = Wnck.Screen.get_default()
                        screen2.force_update()
                        win = next(
                            (w for w in screen2.get_windows()
                             if w.get_xid() == xid), None)
                        if win is None:
                            return True
                        current = screen2.get_active_window()
                        ts = event.time if event.time else Gdk.CURRENT_TIME
                        shell_log(
                            f"running tap: {win.get_name()!s} "
                            f"active={bool(current is not None and current.get_xid() == win.get_xid())!s}")
                        if current is not None and \
                                current.get_xid() == win.get_xid() and \
                                not win.is_minimized():
                            win.minimize()
                        else:
                            win.unminimize(ts)
                            win.activate(ts)
                    except Exception as exc:
                        shell_log(f"running window action failed: {exc!r}")
                    GLib.timeout_add(250, self.refresh_running)
                    return True
                btn.connect("button-press-event", running_pressed)
                self.running_box.pack_start(btn, False, False, 0)
            self.running_box.show_all()
        except Exception as exc:
            shell_log(f"refresh_running failed: {exc!r}")
        return True

    def _volume_state(self):
        """(percent, muted) from the real mixer, or (None, False)."""
        probes = (
            "pactl get-sink-volume @DEFAULT_SINK@ 2>/dev/null; "
            "pactl get-sink-mute @DEFAULT_SINK@ 2>/dev/null",
            "wpctl get-volume @DEFAULT_AUDIO_SINK@ 2>/dev/null",
            "amixer sget Master 2>/dev/null",
        )
        for cmd in probes:
            try:
                out = subprocess.run(
                    cmd, shell=True, capture_output=True, text=True,
                    timeout=2).stdout
            except Exception:
                continue
            if not out.strip():
                continue
            muted = ("Mute: yes" in out or "[off]" in out
                     or "MUTED" in out)
            m = re.search(r"(\d{1,3})%", out)
            if m:
                return min(100, int(m.group(1))), muted
            m = re.search(r"Volume:\s*([0-9.]+)", out)
            if not m:
                continue
            return min(100, round(float(m.group(1)) * 100)), muted
        return None, False

    def _refresh_volume(self):
        if self._volume_label is None:
            return
        percent, muted = self._volume_state()
        if percent is None:
            self._volume_label.set_text("؟")
            tip = "الصوت: الحالة غير معروفة، اضغط لفتح الخلاط"
        elif muted or percent == 0:
            self._volume_label.set_text("صامت")
            tip = "الصوت صامت %s، اضغط لفتح الخلاط" % ltr("(%d%%)" % percent)
        else:
            self._volume_label.set_text("%d%%" % percent)
            tip = "الصوت %s، اضغط لفتح الخلاط" % ltr("%d%%" % percent)
        if self._volume_btn is not None:
            self._volume_btn.set_tooltip_text(tip)

    def _close_all_panels(self):
        # Every panel toggle closes ALL others. toggle_calendar
        # used to miss taskview + extra panel, so the calendar
        # opened on top of the huge white task-view panel
        # (audit p285); search/start had the same hole.
        self.close_start(); self.close_search()
        self.close_calendar(); self.close_action()
        self.close_taskview(); self.close_panel()

    # Guest-menu signal for the Android PC keyboard: ViewerOverlay
    # polls tmp/mudif-menu-open.request / mudif-menu-close.request
    # (guest /tmp is that bind) every 500 ms, open BEFORE close,
    # deleting each file before acting. So a panel swap
    # (close-all then open) must never leave both files behind --
    # Android would collapse then wrongly re-expand. Transitions
    # are coalesced for 120 ms and only the NET state is written,
    # deduped against the last state actually sent; the opposite
    # file is removed first so at most one request is pending.
    # Same convention as _request()/request_bluetooth(): plain
    # "/tmp/mudif-<name>.request" with a one-word body. IO errors
    # are logged, never raised into the UI.
    def _sync_menu_signal(self):
        self._menu_signal(any(p is not None for p in (
            self.start, self.search_panel, self.calendar_panel,
            self.action_panel, self.taskview_panel,
            getattr(self, "extra_panel", None))))

    def _menu_signal(self, is_open):
        try:
            self._menu_signal_pending = bool(is_open)
            if getattr(self, "_menu_signal_source", None) is None:
                self._menu_signal_source = GLib.timeout_add(
                    120, self._flush_menu_signal)
        except Exception as exc:
            self._menu_signal_source = None
            shell_log(f"menu signal schedule failed: {exc!r}")

    def _flush_menu_signal(self):
        self._menu_signal_source = None
        pending = getattr(self, "_menu_signal_pending", None)
        self._menu_signal_pending = None
        if pending is None or pending == getattr(
                self, "_menu_signal_sent", False):
            return False
        name = "menu-open" if pending else "menu-close"
        opposite = "menu-close" if pending else "menu-open"
        try:
            try:
                os.remove("/tmp/mudif-%s.request" % opposite)
            except OSError:
                pass
            with open("/tmp/mudif-%s.request" % name, "w") as f:
                f.write(("open" if pending else "close") + "\n")
        except OSError as exc:
            shell_log(f"{name} request failed: {exc!r}")
            return False
        self._menu_signal_sent = pending
        shell_log(f"{name} request written")
        return False

    def _clock_tick(self):
        self._update_clock(datetime.datetime.now())
        return True

    def _update_clock(self, now):
        # ONE clock source for taskbar + calendar, same tick:
        # both labels are written from this same `now`, so
        # they can never disagree by a minute.
        prev = self._now
        self._now = now
        if prev is not None and (prev.hour, prev.minute,
                                 prev.date()) == (now.hour,
                                                  now.minute,
                                                  now.date()):
            return
        days = ["الاثنين", "الثلاثاء", "الأربعاء", "الخميس",
                "الجمعة", "السبت", "الأحد"]
        months = ["يناير", "فبراير", "مارس", "أبريل", "ماي",
                  "يونيو", "يوليوز", "غشت", "شتنبر", "أكتوبر",
                  "نونبر", "دجنبر"]
        if self.clock is not None:
            self.clock.set_text("%02d:%02d\n%s %d" % (
                now.hour, now.minute, days[now.weekday()], now.day))
        if self.calendar_panel is not None:
            if self._cal_date is not None and \
                    self._cal_date != now.date() and \
                    self._cal_render is not None:
                self._cal_render()  # day rolled over while open
            else:
                if self._cal_big is not None:
                    self._cal_big.set_text(
                        "%02d:%02d" % (now.hour, now.minute))
                if self._cal_full is not None:
                    self._cal_full.set_text("%s %d %s %d" % (
                        days[now.weekday()], now.day,
                        months[now.month - 1], now.year))

    def tick(self):
        self._refresh_volume()
        self._update_clock(datetime.datetime.now())
        return True

    def _animate_panel(self, panel, w, h, final_y, final_x=None):
        x = (self.W - w) // 2 if final_x is None else final_x
        panel.set_default_size(w, h)
        panel.resize(w, h)
        panel.move(x, final_y + 24)
        panel.show_all()
        panel.resize(w, h)
        panel.move(x, final_y + 24)
        panel.present()
        state = {"step": 0}
        def frame():
            state["step"] += 1
            t = min(1.0, state["step"] / 14.0)
            ease = 1 - (1 - t) ** 3
            try:
                panel.move(x, int(final_y + 24 * (1 - ease)))
            except Exception as exc:
                shell_log(f"panel animation failed: {exc!r}")
                panel.move(x, final_y); panel.present()
                return False
            if t >= 1.0:
                panel.move(x, final_y)
                panel.present()
            return t < 1.0
        GLib.timeout_add(16, frame)

    def _animate_close(self, panel, done):
        done()
        try:
            x, y = panel.get_position()
        except Exception:
            panel.destroy()
            return
        state = {"step": 0}
        def frame():
            state["step"] += 1
            t = min(1.0, state["step"] / 9.0)
            ease = t * t
            try:
                yy = int(y + 18 * ease)
                panel.move(x, yy)
            except Exception:
                panel.destroy()
                return False
            if t >= 1.0:
                panel.destroy()
                return False
            return True
        GLib.timeout_add(16, frame)
        GLib.timeout_add(400, lambda: panel.destroy() or False)

    def close_calendar(self, animated=False):
        self._cal_big = None
        self._cal_full = None
        self._cal_render = None
        self._cal_date = None
        if self.calendar_panel is not None:
            panel = self.calendar_panel
            if animated:
                self._animate_close(
                    panel, lambda: setattr(self, "calendar_panel", None))
            else:
                panel.destroy()
                self.calendar_panel = None
        self._sync_menu_signal()

    def toggle_calendar(self):
        if self._debounced("calendar"):
            return
        if self.calendar_panel is not None:
            self.close_calendar(animated=True)
            self._stamp_toggle("calendar")
            return
        self._close_all_panels()
        self._cal_offset = 0
        panel = self.window(dock=True)
        panel.get_style_context().add_class("panel")
        lay = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8)
        lay.set_direction(Gtk.TextDirection.LTR)
        for setter, value in ((lay.set_margin_start, 16),
                              (lay.set_margin_end, 16),
                              (lay.set_margin_top, 14),
                              (lay.set_margin_bottom, 12)):
            setter(value)
        panel.add(lay)
        months = ["يناير", "فبراير", "مارس", "أبريل", "ماي", "يونيو",
                  "يوليوز", "غشت", "شتنبر", "أكتوبر", "نونبر", "دجنبر"]
        days = ["الاثنين", "الثلاثاء", "الأربعاء", "الخميس",
                "الجمعة", "السبت", "الأحد"]
        def render():
            import calendar as calmod
            for child in list(lay.get_children()):
                lay.remove(child)
                child.destroy()
            # Same source as the taskbar clock (_update_clock
            # refreshes it every second), never a second read.
            now = self._now or datetime.datetime.now()
            self._cal_date = now.date()
            total = now.year * 12 + (now.month - 1) + self._cal_offset
            year, month = total // 12, total % 12 + 1
            big = Gtk.Label(label="%02d:%02d" % (now.hour, now.minute))
            big.get_style_context().add_class("title")
            big.set_xalign(0.5)
            self._cal_big = big
            lay.pack_start(big, False, False, 0)
            full = Gtk.Label(label="%s %d %s %d" % (
                days[now.weekday()], now.day, months[now.month - 1],
                now.year))
            full.get_style_context().add_class("clock")
            full.set_xalign(0.5)
            self._cal_full = full
            lay.pack_start(full, False, False, 0)
            nav = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
            nav.set_direction(Gtk.TextDirection.LTR)
            prev_b = Gtk.Button(label="‹")
            prev_b.get_style_context().add_class("cal-nav")
            prev_b.set_size_request(36, 32)
            def go(delta):
                self._cal_offset += delta
                render()
            prev_b.connect("clicked", lambda _b: go(1))
            nav.pack_start(prev_b, False, False, 0)
            mt = Gtk.Label(label="%s %d" % (months[month - 1], year))
            mt.get_style_context().add_class("title")
            mt.set_xalign(0.5)
            mt.set_ellipsize(3)
            nav.pack_start(mt, True, True, 0)
            next_b = Gtk.Button(label="›")
            next_b.get_style_context().add_class("cal-nav")
            next_b.set_size_request(36, 32)
            next_b.connect("clicked", lambda _b: go(-1))
            nav.pack_start(next_b, False, False, 0)
            today_b = Gtk.Button(label="اليوم")
            today_b.get_style_context().add_class("cal-nav")
            today_b.set_size_request(64, 32)
            today_b.set_sensitive(bool(self._cal_offset))
            def back_today(_b):
                self._cal_offset = 0
                render()
            today_b.connect("clicked", back_today)
            nav.pack_start(today_b, False, False, 0)
            lay.pack_start(nav, False, False, 0)
            grid = Gtk.Grid()
            grid.set_column_homogeneous(True)
            grid.set_row_spacing(2)
            for c, dname in enumerate(["اثنين", "ثلاثاء", "أربعاء",
                                       "خميس", "جمعة", "سبت", "أحد"]):
                hd = Gtk.Label(label=dname)
                hd.get_style_context().add_class("cal-head")
                grid.attach(hd, c, 0, 1, 1)
            weeks = calmod.monthcalendar(year, month)
            for r, week in enumerate(weeks):
                for c, day in enumerate(week):
                    lab = Gtk.Label(label=str(day) if day else "")
                    lab.get_style_context().add_class("cal-day")
                    if day == now.day and month == now.month and \
                            year == now.year:
                        lab.get_style_context().add_class("cal-today")
                    grid.attach(lab, c, r + 1, 1, 1)
            lay.pack_start(grid, False, False, 0)
            lay.show_all()
        self._cal_render = render
        render()
        w = min(350, self.W - 24)
        # Size to content: time + date + nav + weekday head +
        # 6 week rows (reserve the tallest month so navigating
        # never clips) + margins. The old fixed 430 left the
        # bottom ~40% empty white (p284).
        h = min(308, max(248, self.H - 124))
        panel.set_gravity(Gdk.Gravity.STATIC)
        panel.set_resizable(False)
        panel.set_size_request(w, h)
        self.calendar_panel = panel
        # Open above the clock itself (left cluster), centred on
        # the clock button and clamped on screen. It used to be
        # pinned to the right edge while the clock sits left.
        cal_x = 12
        if self.clock_btn is not None and self.bar is not None:
            try:
                # PyGObject returns (x, y) or None here, not
                # the documented (bool, x, y).
                pos = self.clock_btn.translate_coordinates(
                    self.bar, 0, 0)
                if pos is not None:
                    bx = pos[0]
                    bar_x, _bar_y = self.bar.get_position()
                    cx = (bar_x + bx
                          + self.clock_btn.get_allocated_width() // 2)
                    cal_x = min(max(4, cx - w // 2),
                                max(4, self.W - w - 4))
                    shell_log("calendar: x=%d clock_cx=%d w=%d"
                              % (cal_x, cx, w))
            except Exception as exc:
                shell_log(f"calendar anchor failed: {exc!r}")
        self._animate_panel(panel, w, h, max(4, self.H - 116 - h),
                            final_x=cal_x)
        self._stamp_toggle("calendar")
        self._sync_menu_signal()

    def close_search(self, animated=False):
        if self.search_panel is not None:
            panel = self.search_panel
            if animated:
                self._animate_close(
                    panel, lambda: setattr(self, "search_panel", None))
                # _animate_close runs done() synchronously, so
                # the panel attr is already None here.
                self._sync_menu_signal()
                return
            panel.destroy()
            self.search_panel = None
        self._sync_menu_signal()

    def toggle_search(self):
        if self._debounced("search"):
            return
        if self.search_panel is not None:
            self.close_search(animated=True)
            self._stamp_toggle("search")
            return
        self._close_all_panels()
        panel = self.window(dock=True)
        panel.get_style_context().add_class("panel")
        lay = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8)
        lay.set_direction(Gtk.TextDirection.LTR)
        for setter, value in ((lay.set_margin_start, 16),
                              (lay.set_margin_end, 16),
                              (lay.set_margin_top, 14),
                              (lay.set_margin_bottom, 12)):
            setter(value)
        entry = Gtk.Entry()
        entry.set_direction(Gtk.TextDirection.RTL)
        entry.get_style_context().add_class("search-entry")
        entry.set_placeholder_text("ابحث هنا")
        try:
            entry.set_icon_from_icon_name(
                Gtk.EntryIconPosition.PRIMARY, "system-search")
        except Exception:
            pass
        entry.set_size_request(-1, 42)
        lay.pack_start(entry, False, False, 0)
        state = {"filter": "all"}
        chips = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        chips.set_direction(Gtk.TextDirection.RTL)
        chip_btns = {}
        results = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=2)
        scroll = Gtk.ScrolledWindow()
        scroll.set_policy(Gtk.PolicyType.NEVER, Gtk.PolicyType.AUTOMATIC)
        scroll.set_kinetic_scrolling(False)
        scroll.set_capture_button_press(False)
        scroll.add(results)
        hist_path = os.path.expanduser(
            "~/.local/share/mudif/search-history.json")
        def load_hist():
            try:
                data = json.load(open(hist_path, encoding="utf-8"))
                return [str(x) for x in data if str(x).strip()][:8]
            except Exception:
                return []
        def save_hist(q):
            q = (q or "").strip()
            if not q:
                return
            hist = [q] + [x for x in load_hist() if x != q]
            try:
                os.makedirs(os.path.dirname(hist_path), exist_ok=True)
                json.dump(hist[:8], open(hist_path, "w", encoding="utf-8"),
                          ensure_ascii=False)
            except Exception:
                pass
        shown = []
        def theme_pix(names, size=28):
            theme = Gtk.IconTheme.get_default()
            for n in names:
                try:
                    return theme.load_icon(n, size, 0)
                except Exception:
                    continue
            return None
        def add_row(title, subtitle, pix, action):
            row = Gtk.Button()
            row.set_relief(Gtk.ReliefStyle.NONE)
            row.get_style_context().add_class("search-row")
            box = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=10)
            box.set_direction(Gtk.TextDirection.RTL)
            if pix is not None:
                box.pack_start(Gtk.Image.new_from_pixbuf(pix),
                               False, False, 0)
            texts = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=0)
            lab = Gtk.Label(label=title)
            lab.get_style_context().add_class("title")
            lab.set_xalign(1.0)
            texts.pack_start(lab, False, False, 0)
            if subtitle:
                sub = Gtk.Label(label=subtitle)
                sub.get_style_context().add_class("app-row-id")
                sub.set_xalign(1.0)
                sub.set_ellipsize(3)
                texts.pack_start(sub, False, False, 0)
            box.pack_start(texts, True, True, 0)
            row.add(box)
            def clicked(_b, action=action, title=title):
                save_hist(entry.get_text().strip() or title)
                self.close_search()
                action()
            row.connect("clicked", clicked)
            results.pack_start(row, False, False, 0)
            shown.append(action)
        def app_items(needle, settings_only=False, limit=8):
            keys = ("config", "settings", "preferences", "pavucontrol",
                    "إعدادات", "الصوت", "اللغة")
            out = []
            for a in self.apps:
                hay = (a["name"] + " " + a["id"] + " " + a["exec"]).lower()
                if settings_only and not any(k in hay for k in keys):
                    continue
                if needle and needle not in hay:
                    continue
                out.append(a)
                if len(out) >= limit:
                    break
            return out
        def file_items(needle, kind, limit=6):
            if not needle:
                return []
            exts = {
                "docs": (".pdf", ".doc", ".docx", ".odt", ".txt", ".xls",
                         ".xlsx", ".ods", ".ppt", ".pptx", ".odp", ".md",
                         ".csv"),
                "photos": (".png", ".jpg", ".jpeg", ".gif", ".webp",
                           ".bmp", ".svg"),
            }
            roots = [os.path.expanduser(p) for p in (
                "~/Documents", "~/Desktop", "~/Downloads", "~/Pictures",
                "~/Music", "~/Videos", "~")]
            out, seen = [], set()
            for root in roots:
                if not os.path.isdir(root):
                    continue
                for base, dirs, files in os.walk(root):
                    depth = base[len(root):].count(os.sep)
                    if depth >= 2:
                        dirs[:] = []
                    dirs[:] = [d for d in dirs if not d.startswith(".")]
                    names = dirs if kind == "folders" else files
                    for name in names:
                        if needle not in name.lower():
                            continue
                        if kind != "folders" and not name.lower().endswith(
                                exts[kind]):
                            continue
                        path = os.path.join(base, name)
                        if path in seen:
                            continue
                        seen.add(path)
                        out.append(path)
                        if len(out) >= limit:
                            return out
            return out
        def refill(_entry=None):
            for child in list(results.get_children()):
                results.remove(child)
                child.destroy()
            shown.clear()
            needle = entry.get_text().strip().lower()
            f = state["filter"]
            if not needle and f == "all":
                head = Gtk.Box(
                    orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
                head.set_direction(Gtk.TextDirection.RTL)
                lab = Gtk.Label(label="أخيرة")
                lab.get_style_context().add_class("group-title")
                head.pack_start(lab, False, False, 0)
                clear = Gtk.Button(label="مسح السجل")
                clear.set_relief(Gtk.ReliefStyle.NONE)
                clear.get_style_context().add_class("all-apps-btn")
                def do_clear(_b):
                    try:
                        os.remove(hist_path)
                    except OSError:
                        pass
                    refill()
                clear.connect("clicked", do_clear)
                head.pack_end(clear, False, False, 0)
                results.pack_start(head, False, False, 0)
                hist = load_hist()
                if not hist:
                    lab = Gtk.Label(label="لا يوجد سجل بحث بعد")
                    lab.get_style_context().add_class("clock")
                    results.pack_start(lab, False, False, 0)
                for q in hist:
                    def again(q=q):
                        entry.set_text(q)
                        entry.grab_focus()
                    row = Gtk.Button()
                    row.set_relief(Gtk.ReliefStyle.NONE)
                    row.get_style_context().add_class("search-row")
                    box = Gtk.Box(
                        orientation=Gtk.Orientation.HORIZONTAL, spacing=10)
                    box.set_direction(Gtk.TextDirection.RTL)
                    pix = theme_pix(
                        ("document-open-recent", "preferences-system-time"),
                        22)
                    if pix is not None:
                        box.pack_start(Gtk.Image.new_from_pixbuf(pix),
                                       False, False, 0)
                    lab = Gtk.Label(label=q)
                    lab.get_style_context().add_class("title")
                    lab.set_xalign(1.0)
                    box.pack_start(lab, True, True, 0)
                    row.add(box)
                    row.connect("clicked", lambda _b, q=q: again(q))
                    results.pack_start(row, False, False, 0)
                results.show_all()
                return
            added = set()
            if f in ("all", "apps"):
                for a in app_items(needle, limit=6 if f == "all" else 10):
                    added.add(a["name"])
                    add_row(a["name"], "برنامج", icon_pixbuf(a, 28),
                            lambda a=a: launch(a))
            if f in ("all", "settings"):
                for a in app_items(needle, settings_only=True,
                                   limit=3 if f == "all" else 10):
                    if a["name"] in added:
                        continue
                    added.add(a["name"])
                    add_row(a["name"], "إعدادات", icon_pixbuf(a, 28),
                            lambda a=a: launch(a))
            for kind, label, icons in (
                    ("docs", "مستند", ("x-office-document", "text-x-generic")),
                    ("folders", "مجلد", ("folder",)),
                    ("photos", "صورة", ("image-x-generic",))):
                if f in ("all", kind):
                    for path in file_items(needle, kind,
                                           3 if f == "all" else 10):
                        add_row(os.path.basename(path),
                                label + " • " + ltr(path), theme_pix(icons),
                                lambda p=path: launch(
                                    {"exec": "xdg-open " + shlex.quote(p)}))
            if needle and f in ("all", "web"):
                q = entry.get_text().strip()
                add_row("بحث الويب عن " + q, "ويب",
                        theme_pix(("applications-internet", "web-browser")),
                        lambda q=q: launch({"exec": "xdg-open " + shlex.quote(
                            "https://duckduckgo.com/?q="
                            + urllib.parse.quote(q))}))
            if not shown:
                lab = Gtk.Label(label="لا توجد نتائج")
                lab.get_style_context().add_class("title")
                results.pack_start(lab, False, False, 0)
            results.show_all()
        for key, label in (("all", "الكل"), ("apps", "برامج"),
                           ("docs", "مستندات"), ("web", "ويب"),
                           ("settings", "إعدادات"), ("folders", "مجلدات"),
                           ("photos", "صور")):
            b = Gtk.Button(label=label)
            b.set_relief(Gtk.ReliefStyle.NONE)
            b.get_style_context().add_class(
                "filter-on" if key == "all" else "filter-chip")
            def pick(_b, key=key):
                state["filter"] = key
                for k, btn in chip_btns.items():
                    ctx = btn.get_style_context()
                    ctx.remove_class("filter-on")
                    ctx.remove_class("filter-chip")
                    ctx.add_class("filter-on" if k == key else "filter-chip")
                refill()
            b.connect("clicked", pick)
            chip_btns[key] = b
            chips.pack_start(b, False, False, 0)
        lay.pack_start(chips, False, False, 0)
        lay.pack_start(scroll, True, True, 0)
        hint = Gtk.Label(label="Enter للتشغيل  •  Esc للإغلاق")
        hint.get_style_context().add_class("clock")
        lay.pack_start(hint, False, False, 0)
        panel.add(lay)
        def activate(_entry):
            if shown:
                save_hist(entry.get_text())
                action = shown[0]
                self.close_search()
                action()
        def key_press(_w, event):
            if event.keyval == Gdk.KEY_Escape:
                self.close_search()
                return True
            return False
        entry.connect("changed", refill)
        entry.connect("activate", activate)
        panel.connect("key-press-event", key_press)
        refill()
        w = min(560, self.W - 24)
        h = min(520, max(340, self.H - 116))
        self.search_panel = panel
        panel.set_accept_focus(True)
        self._animate_panel(panel, w, h, max(4, self.H - 116 - h))
        entry.grab_focus()
        self._stamp_toggle("search")
        self._sync_menu_signal()

    def close_taskview(self, animated=False):
        if self.taskview_panel is not None:
            panel = self.taskview_panel
            self.taskview_panel = None
            panel.destroy()
        self._sync_menu_signal()

    def toggle_taskview(self):
        if self._debounced("taskview"):
            return
        if self.taskview_panel is not None:
            self.close_taskview(); self._stamp_toggle("taskview")
            return
        self._close_all_panels()
        panel = self.window(dock=True)
        panel.get_style_context().add_class("panel")
        lay = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8)
        lay.set_direction(Gtk.TextDirection.LTR)
        lay.set_margin_start(16); lay.set_margin_end(16)
        lay.set_margin_top(14); lay.set_margin_bottom(12)
        title = Gtk.Label(label="عرض المهام")
        title.get_style_context().add_class("title")
        lay.pack_start(title, False, False, 0)
        wins = []
        if Wnck is not None:
            try:
                scr = Wnck.Screen.get_default()
                scr.force_update()
                wins = [w for w in scr.get_windows()
                        if not w.is_skip_tasklist()]
            except Exception:
                wins = []
        xwins = []
        if not wins:
            try:
                out = subprocess.run(
                    ["xdotool", "search", "--onlyvisible", "--name", "."],
                    capture_output=True, text=True, timeout=3).stdout
                for xid in out.split():
                    name = subprocess.run(
                        ["xdotool", "getwindowname", xid],
                        capture_output=True, text=True,
                        timeout=3).stdout.strip()
                    if not name:
                        continue
                    if name.startswith(("mudif-shell", "pcmanfm-desktop")):
                        continue
                    xwins.append((xid, name))
            except Exception:
                xwins = []
        if not wins and not xwins:
            empty = Gtk.Label(label="لا نوافذ مفتوحة")
            empty.get_style_context().add_class("clock")
            lay.pack_start(empty, False, False, 0)
        grid = Gtk.Grid(); grid.set_column_spacing(8)
        grid.set_row_spacing(8); grid.set_column_homogeneous(True)
        for i, w in enumerate(wins[:12]):
            btn = Gtk.Button(); btn.set_relief(Gtk.ReliefStyle.NONE)
            btn.get_style_context().add_class("all-apps-btn")
            box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=4)
            try:
                pix = w.get_icon()
                if pix is not None:
                    box.pack_start(Gtk.Image.new_from_pixbuf(
                        pix.scale_simple(40, 40, 2)), False, False, 0)
            except Exception:
                pass
            lab = Gtk.Label(label=w.get_name() or "نافذة")
            lab.set_ellipsize(3); lab.set_max_width_chars(18)
            box.pack_start(lab, False, False, 0)
            btn.add(box); btn.set_size_request(-1, 92)
            def act(_b, w=w):
                self.close_taskview()
                try:
                    w.activate(0)
                except Exception as exc:
                    shell_log(f"taskview activate failed: {exc!r}")
            btn.connect("clicked", act)
            grid.attach(btn, i % 4, i // 4, 1, 1)
        for i, (xid, name) in enumerate(xwins[:12]):
            btn = Gtk.Button(label=name)
            btn.get_style_context().add_class("all-apps-btn")
            btn.set_size_request(-1, 92)
            def actx(_b, xid=xid):
                self.close_taskview()
                launch({"exec": "xdotool windowactivate %s" % xid})
            btn.connect("clicked", actx)
            grid.attach(btn, i % 4, i // 4, 1, 1)
        lay.pack_start(grid, False, False, 0)
        panel.add(lay)
        wdt = min(760, max(320, self.W - 32))
        hgt = min(420, max(240, self.H - 140))
        panel.set_gravity(Gdk.Gravity.STATIC); panel.set_resizable(False)
        panel.set_size_request(wdt, hgt)
        self.taskview_panel = panel
        self._animate_panel(
            panel, wdt, hgt, max(8, self.H - 116 - hgt),
            final_x=max(8, (self.W - wdt) // 2))
        self._stamp_toggle("taskview")
        self._sync_menu_signal()

    def _quick_toggle(self, key, on_cmd, off_cmd):
        on = not self._quick.get(key, False)
        self._quick[key] = on
        launch({"exec": on_cmd if on else off_cmd})
        shell_log(f"quick {key!s}={on!s}")
        return on

    def close_action(self, animated=False):
        if self.action_panel is not None:
            panel = self.action_panel
            if animated:
                self._animate_close(
                    panel, lambda: setattr(self, "action_panel", None))
                # _animate_close runs done() synchronously, so
                # the panel attr is already None here.
                self._sync_menu_signal()
                return
            panel.destroy()
            self.action_panel = None
        self._sync_menu_signal()

    def toggle_action(self):
        if self._debounced("action"):
            return
        if self.action_panel is not None:
            self.close_action(animated=True)
            self._stamp_toggle("action")
            return
        self._close_all_panels()
        panel = self.window(dock=True)
        panel.get_style_context().add_class("panel")
        lay = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8)
        lay.set_direction(Gtk.TextDirection.LTR)
        lay.set_margin_start(16); lay.set_margin_end(16)
        lay.set_margin_top(14); lay.set_margin_bottom(12)
        title = Gtk.Label(label="مركز الإشعارات")
        title.get_style_context().add_class("title")
        title.set_direction(Gtk.TextDirection.RTL)
        title.set_xalign(0.0)
        lay.pack_start(title, False, False, 0)
        import json as _json
        notes = []
        path = os.path.expanduser(
            "~/.local/share/mudif/notifications.jsonl")
        try:
            with open(path, encoding="utf-8") as f:
                for line in f:
                    line = line.strip()
                    if not line:
                        continue
                    try:
                        d = _json.loads(line)
                        notes.append((str(d.get("title", "")),
                                      str(d.get("body", ""))))
                    except Exception:
                        continue
        except OSError:
            pass
        if not notes:
            empty = Gtk.Label(label="لا إشعارات جديدة")
            empty.get_style_context().add_class("clock")
            empty.set_direction(Gtk.TextDirection.RTL)
            empty.set_xalign(0.0)
            lay.pack_start(empty, False, False, 0)
        for t, b in notes[-6:][::-1]:
            card = Gtk.Box(
                orientation=Gtk.Orientation.VERTICAL, spacing=2)
            card.set_direction(Gtk.TextDirection.RTL)
            lt = Gtk.Label(label=t)
            lt.get_style_context().add_class("title")
            lt.set_xalign(0.0)
            lt.set_line_wrap(True)
            card.pack_start(lt, False, False, 0)
            if b:
                lb = Gtk.Label(label=b)
                lb.get_style_context().add_class("clock")
                lb.set_xalign(0.0)
                lb.set_line_wrap(True)
                card.pack_start(lb, False, False, 0)
            lay.pack_start(card, False, False, 0)
        if notes:
            clear = Gtk.Button(label="مسح الكل")
            clear.get_style_context().add_class("cal-nav")
            def do_clear(_b):
                try:
                    os.remove(path)
                except OSError:
                    pass
                self.close_action()
            clear.connect("clicked", do_clear)
            lay.pack_start(clear, False, False, 0)
        try:
            mem = {}
            with open("/proc/meminfo") as f:
                for line in f:
                    k, _, v = line.partition(":")
                    mem[k.strip()] = v.strip()
            total = int(mem["MemTotal"].split()[0]) // 1024
            avail = int(mem["MemAvailable"].split()[0]) // 1024
            state = "الذاكرة المتاحة: %s" % ltr(
                "%d / %d MB" % (avail, total))
        except Exception:
            state = "الذاكرة: غير معروفة"
        try:
            st = os.statvfs(os.path.expanduser("~"))
            free_gb = st.f_bavail * st.f_frsize / 1000000000.0
            state += "  •  التخزين الحر: %s" % ltr("%.1f GB" % free_gb)
        except Exception:
            pass
        slab = Gtk.Label(label=state)
        slab.get_style_context().add_class("clock")
        slab.set_direction(Gtk.TextDirection.RTL)
        slab.set_xalign(0.0)
        slab.set_line_wrap(True)
        lay.pack_start(slab, False, False, 0)
        bright = Gtk.Scale.new_with_range(
            Gtk.Orientation.HORIZONTAL, 30, 100, 5)
        bright.set_value(100); bright.set_draw_value(False)
        bright.set_tooltip_text("السطوع")
        def bright_changed(sc):
            v = sc.get_value() / 100.0
            launch({"exec": "xrandr --output $(xrandr | awk "
                    "'/ connected/{print $1; exit}') "
                    "--brightness %.2f 2>/dev/null; true" % v})
        bright.connect("value-changed", bright_changed)
        lay.pack_start(bright, False, False, 0)
        grid = Gtk.Grid()
        grid.set_column_homogeneous(True)
        grid.set_column_spacing(6)
        grid.set_row_spacing(6)
        tiles = [
            ("Wi-Fi", "printf 'wifi\\n' > /tmp/mudif-wifi.request"),
            ("وضع الطيران",
             "printf 'airplane\\n' > /tmp/mudif-airplane.request"),
            ("إضاءة ليلية", "night"),
            ("لقطة شاشة", "screenshot"),
            ("بلوتوث", None),
            ("الصوت", "command -v pavucontrol-qt >/dev/null && "
             "pavucontrol-qt || pavucontrol || lxqt-config"),
            ("الإعدادات", "lxqt-config"),
            ("الملفات", "mudif-explorer"),
            ("الطرفية", "mudif-terminal"),
            ("التقويم", "calendar"),
        ]
        for i, (label, exe) in enumerate(tiles):
            btn = Gtk.Button(label=label)
            btn.get_style_context().add_class("cal-nav")
            btn.set_size_request(-1, 44)
            def tile_clicked(_b, exe=exe, label=label):
                self.close_action()
                if label == "Wi-Fi":
                    self.toggle_panel("wifi")
                    return
                if label == "الإعدادات":
                    self.toggle_panel("settings")
                    return
                if label == "الصوت":
                    self.toggle_panel("sound")
                    return
                if exe == "night":
                    self._quick_toggle(
                        "night",
                        "xrandr --output $(xrandr | awk "
                        "'/ connected/{print $1; exit}') "
                        "--gamma 1:0.85:0.65 2>/dev/null; true",
                        "xrandr --output $(xrandr | awk "
                        "'/ connected/{print $1; exit}') "
                        "--gamma 1:1:1 2>/dev/null; true")
                    return
                if exe == "screenshot":
                    launch({"exec": "mkdir -p ~/Pictures; python3 -c "
                            "\"import gi,datetime; "
                            "gi.require_version('Gdk','3.0'); "
                            "from gi.repository import Gdk; "
                            "r=Gdk.get_default_root_window(); "
                            "pb=Gdk.pixbuf_get_from_window(r,0,0,"
                            "r.get_width(),r.get_height()); "
                            "pb.savev(__import__('os').path.expanduser("
                            "'~/Pictures/mudif-'+datetime.datetime.now()"
                            ".strftime('%Y%m%d-%H%M%S')+'.png'),"
                            "'png',[],[])\""})
                    return
                if exe is None:
                    self.request_bluetooth()
                    return
                if exe == "calendar":
                    self.toggle_calendar()
                    return
                launch({"exec": exe})
            btn.connect("clicked", tile_clicked)
            grid.attach(btn, i % 3, i // 3, 1, 1)
        lay.pack_start(grid, False, False, 0)
        panel.add(lay)
        w = min(340, self.W - 24)
        h = min(self.H - 84, max(420, self.H - 116))
        panel.set_gravity(Gdk.Gravity.STATIC)
        panel.set_resizable(False)
        panel.set_size_request(w, h)
        self.action_panel = panel
        self._animate_panel(
            panel, w, h, max(4, self.H - 116 - h),
            final_x=max(4, self.W - w - 12))
        self._stamp_toggle("action")
        self._sync_menu_signal()

    def close_panel(self):
        if getattr(self, "extra_panel", None) is not None:
            self.extra_panel.destroy(); self.extra_panel = None
            self._extra_key = None
        self._sync_menu_signal()

    def _card(self, lay, title, body=None):
        card = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=4)
        card.get_style_context().add_class("mudif-card")
        card.set_direction(Gtk.TextDirection.RTL)
        t = Gtk.Label(label=title); t.get_style_context().add_class("title")
        t.set_xalign(0.0); t.set_line_wrap(True)
        card.pack_start(t, False, False, 0)
        if body:
            b = Gtk.Label(label=body); b.get_style_context().add_class("clock")
            b.set_xalign(0.0); b.set_line_wrap(True)
            card.pack_start(b, False, False, 0)
        lay.pack_start(card, False, False, 0)
        return card

    def _soft_btn(self, lay, label, cb):
        b = Gtk.Button(label=label)
        b.get_style_context().add_class("mudif-soft")
        b.set_size_request(-1, 44)
        b.connect("clicked", lambda _b: cb())
        lay.pack_start(b, False, False, 0)
        return b

    def toggle_panel(self, key):
        if self._debounced("panel-" + key):
            return
        if getattr(self, "_extra_key", None) == key:
            self.close_panel(); self._stamp_toggle("panel-" + key)
            return
        self._close_all_panels()
        panel = self.window(dock=True)
        panel.get_style_context().add_class("panel")
        lay = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8)
        lay.set_direction(Gtk.TextDirection.LTR)
        lay.set_margin_start(16); lay.set_margin_end(16)
        lay.set_margin_top(14); lay.set_margin_bottom(12)
        titles = {"wifi": "Wi-Fi", "sound": "الصوت",
                  "battery": "البطارية",
                  "language": "اللغة ولوحة المفاتيح",
                  "news": "الطقس والأخبار", "settings": "الإعدادات"}
        title = Gtk.Label(label=titles[key])
        title.get_style_context().add_class("title")
        title.set_direction(Gtk.TextDirection.RTL); title.set_xalign(0.0)
        lay.pack_start(title, False, False, 0)
        scroll = Gtk.ScrolledWindow()
        scroll.set_policy(Gtk.PolicyType.NEVER, Gtk.PolicyType.AUTOMATIC)
        scroll.set_kinetic_scrolling(False); scroll.set_capture_button_press(False)
        body = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8)
        scroll.add(body); lay.pack_start(scroll, True, True, 0)
        getattr(self, "_panel_" + key)(body)
        panel.add(lay)
        w = min(420, self.W - 24); h = min(560, max(380, self.H - 116))
        panel.set_gravity(Gdk.Gravity.STATIC); panel.set_resizable(False)
        panel.set_size_request(w, h)
        self.extra_panel = panel; self._extra_key = key
        self._animate_panel(panel, w, h, max(4, self.H - 116 - h),
                            final_x=12)
        self._stamp_toggle("panel-" + key)
        self._sync_menu_signal()

    def _request(self, name, value="open"):
        try:
            with open("/tmp/mudif-%s.request" % name, "w") as f:
                f.write(value + "\n")
            shell_log(f"{name!s} request {value!s}")
        except OSError as exc:
            shell_log(f"{name!s} request failed: {exc!r}")

    def _panel_wifi(self, lay):
        nets = []
        try:
            out = subprocess.run(
                ["nmcli", "-t", "-f", "IN-USE,SSID,SIGNAL,SECURITY",
                 "dev", "wifi"],
                capture_output=True, text=True, timeout=6).stdout
            for line in out.splitlines():
                p = line.split(":")
                if len(p) >= 3 and p[1]:
                    nets.append((p[0] == "*", p[1], p[2]))
        except Exception:
            pass
        if nets:
            for used, ssid, sig in nets[:10]:
                self._card(lay, ("متصل: " if used else "") + ssid,
                           "الإشارة: %s%%" % ltr(sig))
        else:
            self._card(
                lay, "شبكات Wi-Fi",
                "الضيف ما كيشوفش راديو الهاتف. افتح قائمة Wi-Fi "
                "الحقيقية ديال أندرويد من الزر تحت.")
        self._soft_btn(lay, "فتح Wi-Fi في الهاتف",
                       lambda: self._request("wifi"))
        self._soft_btn(lay, "وضع الطيران",
                       lambda: self._request("airplane"))
        self._soft_btn(lay, "نقطة اتصال الهاتف",
                       lambda: self._request("hotspot"))
        self._soft_btn(lay, "إعدادات الشبكة والإنترنت",
                       lambda: launch({"exec": "lxqt-config"}))

    def _panel_sound(self, lay):
        vol, muted = self._volume_state()
        self._card(
            lay, "مخرج الصوت",
            "الحجم: %s" % (ltr("%d%%" % vol) if vol is not None
                           else "غير معروف")
            + ("  •  صامت" if muted else ""))
        scale = Gtk.Scale.new_with_range(
            Gtk.Orientation.HORIZONTAL, 0, 100, 1)
        scale.set_value(vol if vol is not None else 50)
        scale.set_draw_value(True)
        def changed(sc):
            v = int(sc.get_value())
            launch({"exec": "XDG_RUNTIME_DIR=/run/user/0 pactl "
                    "set-sink-volume @DEFAULT_SINK@ %d%% 2>/dev/null; "
                    "XDG_RUNTIME_DIR=/run/user/0 pactl set-sink-mute "
                    "@DEFAULT_SINK@ 0 2>/dev/null; true" % v})
        scale.connect("value-changed", changed)
        lay.pack_start(scale, False, False, 0)
        self._soft_btn(lay, "كتم / إلغاء الكتم", lambda: launch(
            {"exec": "XDG_RUNTIME_DIR=/run/user/0 pactl set-sink-mute "
                     "@DEFAULT_SINK@ toggle 2>/dev/null; true"}))
        self._soft_btn(lay, "خلاط الصوت الكامل", lambda: launch(
            {"exec": "command -v pavucontrol-qt >/dev/null && "
                     "XDG_RUNTIME_DIR=/run/user/0 pavucontrol-qt || "
                     "XDG_RUNTIME_DIR=/run/user/0 pavucontrol || "
                     "lxqt-config"}))

    def _panel_battery(self, lay):
        cap = status = None
        for base in sorted(glob.glob("/sys/class/power_supply/*")):
            try:
                cap = open(base + "/capacity").read().strip()
                status = open(base + "/status").read().strip()
                break
            except OSError:
                continue
        if cap is not None:
            self._card(lay, "البطارية %s" % ltr(cap + "%"),
                       "الحالة: " + str(status))
        else:
            self._card(
                lay, "البطارية",
                "الضيف ما كيقراش بطارية الهاتف مباشرة. افتح إعدادات "
                "بطارية أندرويد من الزر تحت.")
        self._soft_btn(lay, "بطارية الهاتف",
                       lambda: self._request("battery"))
        self._soft_btn(lay, "إعدادات الطاقة",
                       lambda: launch({"exec": "lxqt-config"}))

    def _panel_language(self, lay):
        for code, label, layout in (
                ("ENG", "Anglais (États-Unis)، Clavier Anglais", "us"),
                ("FRA", "Français (France)، Clavier Français", "fr"),
                ("ع", "Arabe (Maroc)، Clavier Arabe AZERTY", "ara,fr")):
            def pick(layout=layout, code=code):
                launch({"exec": "setxkbmap -layout %s 2>/dev/null; true"
                        % layout})
                shell_log("keyboard layout " + layout)
            self._soft_btn(lay, f"{code!s}   {label!s}", pick)
        self._soft_btn(lay, "تفضيلات اللغة", lambda: launch(
            {"exec": "command -v lxqt-config-input >/dev/null && "
                     "lxqt-config-input || lxqt-config"}))

    def _panel_news(self, lay):
        self._card(lay, "الطقس والأخبار", "كنجيب الطقس الحقيقي دابا...")
        holder = lay.get_children()[-1]
        def fetch():
            import json as _j; import urllib.request
            text = None
            try:
                url = ("https://api.open-meteo.com/v1/forecast?"
                       "latitude=33.27&longitude=-7.59&current="
                       "temperature_2m,relative_humidity_2m,weather_code"
                       "&daily=temperature_2m_max,temperature_2m_min"
                       "&timezone=Africa%2FCasablanca")
                with urllib.request.urlopen(url, timeout=8) as r:
                    d = _j.load(r)
                cur = d["current"]; day = d["daily"]
                text = (
                    f"برشيد الآن: "
                    f"{ltr(str(cur['temperature_2m']) + '°C')!s}، "
                    f"الرطوبة: "
                    f"{ltr(str(cur['relative_humidity_2m']) + '%')!s}\n"
                    f"اليوم: الأعلى "
                    f"{ltr(str(day['temperature_2m_max'][0]) + '°C')!s}، "
                    f"الأدنى "
                    f"{ltr(str(day['temperature_2m_min'][0]) + '°C')!s}")
            except Exception:
                text = "الطقس ما وصلش: ما كاينش اتصال أو المصدر ما جاوبش."
            def show():
                for c in list(holder.get_children())[1:]:
                    holder.remove(c)
                b = Gtk.Label(label=text)
                b.get_style_context().add_class("clock")
                b.set_xalign(0.0); b.set_line_wrap(True)
                holder.pack_start(b, False, False, 0); holder.show_all()
                return False
            GLib.idle_add(show)
        import threading
        threading.Thread(target=fetch, daemon=True).start()
        self._soft_btn(lay, "الأخبار في المتصفح", lambda: launch(
            {"exec": "xdg-open https://news.google.com/?hl=ar "
                     "2>/dev/null; true"}))

    def _panel_settings(self, lay):
        cats = [
            ("النظام", "العرض، الصوت، الإشعارات، الطاقة", "mudif-settings"),
            ("الأجهزة", "Bluetooth، الطابعات، الفأرة", "bluetooth"),
            ("الشبكة والإنترنت", "Wi-Fi، وضع الطيران، VPN", "wifi"),
            ("التخصيص", "الخلفية، شاشة القفل، الألوان", "mudif-settings"),
            ("التطبيقات", "إلغاء التثبيت، الافتراضية", "mudif-settings"),
            ("الوقت واللغة", "الصوت، المنطقة، التاريخ", "language"),
            ("الألعاب", "وضع اللعب والالتقاط", "mudif-hub"),
            ("الخصوصية", "الموقع، الكاميرا، الميكروفون", "mudif-settings"),
        ]
        for name, desc, act in cats:
            def go(act=act):
                if act == "bluetooth":
                    self.request_bluetooth()
                    return
                if act in ("wifi", "language"):
                    self.close_panel(); self.toggle_panel(act)
                    return
                launch({"exec": act})
            card = self._card(lay, name, desc)
            b = Gtk.Button(label="فتح")
            b.get_style_context().add_class("mudif-btn")
            b.connect("clicked", lambda _b: go())
            card.pack_start(b, False, False, 0)

    def request_bluetooth(self):
        self.close_start()
        self.close_search()
        self.close_calendar()
        self.close_action()
        try:
            with open("/tmp/mudif-bluetooth.request", "w") as f:
                f.write("open\n")
            shell_log("bluetooth request written")
        except OSError as exc:
            shell_log(f"bluetooth request failed: {exc!r}")

    def close_start(self, animated=False):
        if self.start is not None:
            panel = self.start
            if animated:
                self._animate_close(
                    panel, lambda: setattr(self, "start", None))
                # _animate_close runs done() synchronously, so
                # the panel attr is already None here.
                self._sync_menu_signal()
                return
            panel.destroy()
            self.start = None
        self._sync_menu_signal()

    def _press(self, btn, key, fn):
        def pressed(_b, event):
            if event.button != 1 or self._debounced(key):
                return False
            fn()
            return True
        btn.connect("button-press-event", pressed)

    def _debounced(self, key):
        import time
        now = time.monotonic()
        last = getattr(self, "_toggle_times", {}).get(key, 0.0)
        if now - last < 0.45:
            return True
        if not hasattr(self, "_toggle_times"):
            self._toggle_times = {}
        self._toggle_times[key] = now
        return False

    def _stamp_toggle(self, key):
        import time
        if not hasattr(self, "_toggle_times"):
            self._toggle_times = {}
        self._toggle_times[key] = time.monotonic()

    def toggle_start(self):
        if self._debounced("start"):
            return
        try:
            self._toggle_start_impl()
        except Exception as exc:
            import traceback
            shell_log(f"toggle_start failed: {exc!r}\n"
                      f"{traceback.format_exc()!s}")
            self.start = None
            self._fallback_start()
        self._stamp_toggle("start")

    def _fallback_start(self):
        panel = self.window(dock=True)
        panel.get_style_context().add_class("panel")
        lay = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=6)
        lay.set_margin_start(16); lay.set_margin_end(16)
        lay.set_margin_top(14); lay.set_margin_bottom(14)
        title = Gtk.Label(label="كل التطبيقات")
        title.get_style_context().add_class("title")
        lay.pack_start(title, False, False, 0)
        for a in self.apps[:12]:
            btn = Gtk.Button(label=a["name"])
            btn.get_style_context().add_class("app-row")
            def clicked(_b, a=a):
                self.close_start(); launch(a)
            btn.connect("clicked", clicked)
            lay.pack_start(btn, False, False, 0)
        panel.add(lay)
        w = min(520, max(300, self.W - 32))
        h = min(520, max(320, self.H - 124))
        self.start = panel
        self._animate_panel(panel, w, h, max(8, self.H - 116 - h))
        self._sync_menu_signal()

    def _toggle_start_impl(self):
        if self.start is not None:
            self.close_start(animated=True)
            return
        self._close_all_panels()
        panel = self.window(dock=True)
        panel.get_style_context().add_class("panel")
        lay = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=6)
        lay.set_direction(Gtk.TextDirection.LTR)
        lay.set_margin_start(16)
        lay.set_margin_end(16)
        lay.set_margin_top(10)
        lay.set_margin_bottom(8)
        search = Gtk.Button()
        sbox = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=8)
        sbox.set_direction(Gtk.TextDirection.RTL)
        try:
            spix = Gtk.IconTheme.get_default().load_icon(
                "system-search", 18, 0)
            sbox.pack_start(Gtk.Image.new_from_pixbuf(spix),
                            False, False, 0)
        except Exception:
            pass
        sbox.pack_start(
            Gtk.Label(label="ابحث في التطبيقات والملفات والإعدادات"),
            False, False, 0)
        sbox.set_halign(Gtk.Align.CENTER)
        sbox.set_valign(Gtk.Align.CENTER)
        search.add(sbox)
        search.get_style_context().add_class("search")
        search.set_size_request(-1, 36)
        def do_search(_b):
            if not drag["moved"]:
                self.toggle_search()
        search.connect("clicked", do_search)
        lay.pack_start(search, False, False, 0)
        header = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        header.set_direction(Gtk.TextDirection.LTR)
        title = Gtk.Label(label="مثبتة")
        title.get_style_context().add_class("title")
        title.set_xalign(1.0)
        header.pack_start(title, False, False, 0)
        all_btn = Gtk.Button(label="كل التطبيقات  ‹")
        all_btn.get_style_context().add_class("all-apps-btn")
        all_btn.set_size_request(150, 32)
        header.pack_end(all_btn, False, False, 0)
        lay.pack_start(header, False, False, 0)
        # Curated user apps only (PINNED_IDS order, installed
        # ones), then other Arabic-named apps as filler. Never
        # the first alphabetical .desktop files: that pinned
        # FLUID/Qt tools/Vim in English (p284).
        by_id = {a["id"]: a for a in self.apps}
        curated = [by_id[i] for i in PINNED_IDS if i in by_id]
        seen_ids = {a["id"] for a in curated}
        arabic = [a for a in self.apps
                  if a["id"] not in seen_ids
                  and any("\u0600" <= ch <= "\u06ff"
                          for ch in a["name"])]
        ordered = curated + arabic
        pinned, recommended = ordered[:8], ordered[8:12]
        grid = Gtk.Grid()
        grid.set_column_spacing(4)
        grid.set_row_spacing(4)
        grid.set_column_homogeneous(True)
        cols = 4
        for i, a in enumerate(pinned):
            grid.attach(cell(a, 28, dark=True, on_click=self.close_start,
                             tile=i,
                             should_click=lambda: not drag["moved"]),
                        i % cols, i // cols, 1, 1)
        lay.pack_start(grid, False, False, 0)
        title2 = Gtk.Label(label="موصى به")
        title2.get_style_context().add_class("title")
        title2.set_xalign(1.0)
        row = Gtk.Grid()
        row.set_column_spacing(4)
        row.set_column_homogeneous(True)
        # One row of 4 tiles like the pinned grid, not a 2x2
        # block floating in empty space (p284).
        for i, a in enumerate(recommended):
            row.attach(cell(a, 28, dark=True,
                            on_click=self.close_start,
                            tile=i,
                            should_click=lambda: not drag["moved"]),
                       i % cols, i // cols, 1, 1)
        if recommended:
            lay.pack_start(title2, False, False, 0)
            lay.pack_start(row, False, False, 0)
        body = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=6)
        for child in list(lay.get_children()):
            lay.remove(child)
            body.pack_start(child, False, False, 0)
        scroll = Gtk.ScrolledWindow()
        scroll.set_policy(Gtk.PolicyType.NEVER, Gtk.PolicyType.AUTOMATIC)
        scroll.set_kinetic_scrolling(False)
        scroll.set_capture_button_press(False)
        drag = {"y": None, "val": 0.0, "moved": False,
                "vel": 0.0, "t": 0, "glide": None}
        def drag_press(_w, event):
            if event.button != 1:
                return False
            if drag["glide"] is not None:
                GLib.source_remove(drag["glide"])
                drag["glide"] = None
            drag["y"] = event.y_root
            drag["ly"] = event.y_root
            drag["val"] = scroll.get_vadjustment().get_value()
            drag["moved"] = False
            drag["vel"] = 0.0
            drag["t"] = event.time
            return False
        def drag_motion(_w, event):
            if drag["y"] is None:
                return False
            dy = event.y_root - drag["y"]
            if abs(dy) > 8:
                drag["moved"] = True
            if not drag["moved"]:
                return False
            if event.time > drag["t"]:
                drag["vel"] = (event.y_root - drag["ly"]) / max(
                    1, event.time - drag["t"])
            drag["ly"] = event.y_root
            drag["t"] = event.time
            scroll.get_vadjustment().set_value(drag["val"] - dy)
            return True
        def drag_release(_w, event):
            was_moved = drag["moved"]
            vel = drag["vel"]
            drag["y"] = None
            if was_moved:
                GLib.idle_add(lambda: drag.__setitem__("moved", False))
            if was_moved and abs(vel) > 0.25:
                state = {"v": -vel * 16}
                def glide():
                    adj = scroll.get_vadjustment()
                    adj.set_value(adj.get_value() + state["v"])
                    state["v"] *= 0.92
                    if abs(state["v"]) < 0.5:
                        drag["glide"] = None
                        return False
                    return True
                drag["glide"] = GLib.timeout_add(16, glide)
            return False
        def attach_drag(widget):
            widget.add_events(Gdk.EventMask.BUTTON_PRESS_MASK
                              | Gdk.EventMask.BUTTON_MOTION_MASK
                              | Gdk.EventMask.BUTTON_RELEASE_MASK)
            widget.connect("button-press-event", drag_press)
            widget.connect("motion-notify-event", drag_motion)
            widget.connect("button-release-event", drag_release)
        for widget in [search, all_btn] + list(grid.get_children()) + \
                list(row.get_children()):
            attach_drag(widget)
        stack = Gtk.Stack()
        stack.set_transition_type(Gtk.StackTransitionType.SLIDE_LEFT_RIGHT)
        stack.set_transition_duration(220)
        stack.set_hhomogeneous(False)
        stack.set_vhomogeneous(False)
        stack.add_named(body, "home")
        all_body = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=0)
        all_head = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        all_head.set_direction(Gtk.TextDirection.LTR)
        back_btn = Gtk.Button(label="›  رجوع")
        back_btn.get_style_context().add_class("all-apps-btn")
        back_btn.connect(
            "clicked",
            lambda _b: (not drag["moved"]) and
            stack.set_visible_child_name("home"))
        attach_drag(back_btn)
        all_head.pack_start(back_btn, False, False, 0)
        all_title = Gtk.Label(label="كل التطبيقات")
        all_title.get_style_context().add_class("title")
        all_title.set_xalign(1.0)
        all_head.pack_end(all_title, False, False, 0)
        all_body.pack_start(all_head, False, False, 0)
        def norm_group(name):
            g = name[:1].upper()
            return "ا" if g in "أإآٱ" else g
        ordered = sorted(
            self.apps,
            key=lambda a: norm_group(a["name"]) + a["name"][1:].casefold())
        last_group = None
        for a in ordered:
            group = norm_group(a["name"])
            if group != last_group:
                last_group = group
                g = Gtk.Label(label=group)
                g.get_style_context().add_class("group-title")
                g.set_direction(Gtk.TextDirection.RTL)
                g.set_xalign(0.0)
                g.set_margin_start(12)
                all_body.pack_start(g, False, False, 0)
            rowb = Gtk.Button()
            rowb.set_relief(Gtk.ReliefStyle.NONE)
            rowb.get_style_context().add_class("app-row")
            rowb.set_size_request(-1, 38)
            rbox = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=10)
            rbox.set_direction(Gtk.TextDirection.LTR)
            names = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=0)
            nm = Gtk.Label(label=a["name"])
            nm.get_style_context().add_class("app-row-name")
            nm.set_xalign(0.0)
            names.pack_start(nm, False, False, 0)
            rbox.pack_start(names, True, True, 0)
            pix = icon_pixbuf(a, 22)
            if pix is not None:
                rbox.pack_start(Gtk.Image.new_from_pixbuf(pix),
                                False, False, 0)
            rowb.add(rbox)
            attach_drag(rowb)
            def app_clicked(_b, a=a):
                if drag["moved"]:
                    drag["moved"] = False
                    return
                self.close_start()
                launch(a)
            rowb.connect("clicked", app_clicked)
            all_body.pack_start(rowb, False, False, 0)
        stack.add_named(all_body, "all")
        account = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8)
        acc_head = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        acc_head.set_direction(Gtk.TextDirection.LTR)
        acc_back = Gtk.Button(label="›  رجوع")
        acc_back.get_style_context().add_class("all-apps-btn")
        acc_back.connect(
            "clicked",
            lambda _b: (not drag["moved"]) and
            stack.set_visible_child_name("home"))
        attach_drag(acc_back)
        acc_head.pack_start(acc_back, False, False, 0)
        acc_title = Gtk.Label(label="الحساب")
        acc_title.get_style_context().add_class("title")
        acc_title.set_xalign(1.0)
        acc_head.pack_end(acc_title, False, False, 0)
        account.pack_start(acc_head, False, False, 0)
        who = Gtk.Label(label="مستخدم مضيف")
        who.get_style_context().add_class("title")
        who.set_xalign(0.5)
        account.pack_start(who, False, False, 0)
        for label, cmd in (
                ("إعدادات الحساب والنظام", "lxqt-config"),
                ("قفل الشاشة",
                 "command -v lxqt-leave >/dev/null && lxqt-leave --lock"),
                ("تسجيل الخروج",
                 "command -v lxqt-leave >/dev/null && lxqt-leave --logout")):
            ab = Gtk.Button(label=label)
            ab.set_relief(Gtk.ReliefStyle.NONE)
            ab.get_style_context().add_class("app-row")
            ab.set_size_request(-1, 44)
            attach_drag(ab)
            def acc_clicked(_b, cmd=cmd):
                if drag["moved"]:
                    drag["moved"] = False
                    return
                self.close_start()
                launch({"exec": cmd})
            ab.connect("clicked", acc_clicked)
            account.pack_start(ab, False, False, 0)
        stack.add_named(account, "account")
        all_btn.connect(
            "clicked",
            lambda _b: (not drag["moved"]) and
            stack.set_visible_child_name("all"))
        scroll.add(stack)
        viewport = scroll.get_child()
        if viewport is not None:
            attach_drag(viewport)
        lay.pack_start(scroll, True, True, 0)
        lay.pack_start(Gtk.Separator(
            orientation=Gtk.Orientation.HORIZONTAL), False, False, 0)
        foot = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        foot.set_direction(Gtk.TextDirection.LTR)
        power = Gtk.Button(label="⏻  طاقة")
        power.set_relief(Gtk.ReliefStyle.NONE)
        power.get_style_context().add_class("all-apps-btn")
        def power_clicked(_b):
            self.close_start()
            launch({"exec": "command -v lxqt-leave >/dev/null "
                            "&& lxqt-leave || lxqt-config"})
        power.connect("clicked", power_clicked)
        foot.pack_start(power, False, False, 0)
        user_btn = Gtk.Button()
        user_btn.set_relief(Gtk.ReliefStyle.NONE)
        user_btn.get_style_context().add_class("all-apps-btn")
        user_box = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        user_box.set_direction(Gtk.TextDirection.LTR)
        user = Gtk.Label(label="مستخدم مضيف")
        user.get_style_context().add_class("title")
        user_box.pack_start(user, False, False, 0)
        try:
            pix = mudif_logo_pixbuf(28)
            if pix is not None:
                user_box.pack_start(Gtk.Image.new_from_pixbuf(pix),
                                    False, False, 0)
        except Exception:
            pass
        user_btn.add(user_box)
        user_btn.connect(
            "clicked",
            lambda _b: stack.set_visible_child_name("account"))
        foot.pack_end(user_btn, False, False, 0)
        foot.set_size_request(-1, 36)
        lay.pack_start(foot, False, False, 0)
        panel.add(lay)
        w = min(560, max(300, self.W - 32))
        # Height fits the home content (search + header +
        # pinned rows + recommended row + footer) instead of a
        # fixed 520 that left the bottom ~40% empty (p284).
        # All-apps/account scroll inside the same height.
        pin_rows = max(1, (len(pinned) + cols - 1) // cols)
        content_h = (36 + 32 + pin_rows * 64
                     + (88 if recommended else 0) + 36 + 74)
        h = min(content_h, max(300, self.H - 124))
        panel.set_gravity(Gdk.Gravity.STATIC)
        panel.set_resizable(False)
        panel.set_size_request(w, h)
        self.start = panel
        self._animate_panel(panel, w, h, max(8, self.H - 116 - h))
        self._sync_menu_signal()



# ---------- Windows desktop right-click menu ----------
# Owner 2026-12-21: right-click on the desktop exactly like his
# Windows pictures, everything working. pcmanfm-qt's own menu
# cannot be reshaped, so the shell passive-grabs button 3 on the
# pcmanfm desktop window only (no overlay window, no layer) and
# shows this menu; every item performs the real action on the
# real desktop (settings.conf / desktop-items-0.conf / files),
# then the desktop process restarts to apply it.
class DesktopMenu:
    SETTINGS = os.path.expanduser(
        "~/.config/pcmanfm-qt/lxqt/settings.conf")
    ITEMS = os.path.expanduser(
        "~/.config/pcmanfm-qt/lxqt/desktop-items-0.conf")
    STATE = os.path.expanduser("~/.config/mudif-desktop-menu.json")
    DESKTOP = os.path.expanduser("~/Desktop")

    def __init__(self, shell):
        self.shell = shell
        self.menu = None
        import threading
        # Right-clicks arrive over a Unix socket: the desktop
        # process (or `mudif-shell --desktop-menu`) connects to
        # /tmp/mudif-desktop-menu.sock and this thread shows the
        # menu at the pointer.
        threading.Thread(target=self._socket_loop,
                         daemon=True).start()
        # The passive grab is the route that actually fires:
        # pcmanfm's desktop window covers the root, so the
        # openbox Desktop-context Right binding never sees the
        # press and pcmanfm shows its own native menu instead.
        # _grab_loop existed but was never started (p284).
        threading.Thread(target=self._grab_loop,
                         daemon=True).start()
        # p291: passive grab on button 1 gets BadAccess (the WM
        # already grabs it), so long-press is detected by polling
        # the pointer button mask instead، no grab needed.
        threading.Thread(target=self._longpress_loop,
                         daemon=True).start()

    def _socket_loop(self):
        import socket
        path = "/tmp/mudif-desktop-menu.sock"
        try:
            os.unlink(path)
        except OSError:
            pass
        srv = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        try:
            srv.bind(path); srv.listen(4)
        except OSError as exc:
            shell_log(f"desktop menu socket: {exc!r}"); return
        shell_log("desktop menu: socket ready")
        while True:
            try:
                conn, _ = srv.accept()
                conn.recv(64); conn.close()
            except OSError:
                continue
            GLib.idle_add(self._show_at_pointer)

    def _show_at_pointer(self):
        display = Gdk.Display.get_default()
        _screen, x, y, _mask = display.get_pointer()
        return self._show(x, y, "socket")

    # ----- X11 passive grab on the desktop window -----
    def _grab_loop(self):
        import ctypes, time
        try:
            x11 = ctypes.CDLL("libX11.so.6")
        except Exception as exc:
            shell_log("desktop menu: no libX11 %r" % (exc,)); return
        x11.XOpenDisplay.restype = ctypes.c_void_p
        x11.XDefaultRootWindow.restype = ctypes.c_ulong
        x11.XInternAtom.restype = ctypes.c_ulong
        # X errors are recorded by the process-global handler
        # (see _X_ERRORS); a silent BadAccess here (openbox
        # already grabbing button 3) is exactly how this menu
        # stayed broken (p284). BadWindow on pcmanfm restart
        # is expected and filtered out below.
        disp = x11.XOpenDisplay(
            os.environ.get("DISPLAY", ":6").encode())
        if not disp:
            shell_log("desktop menu: cannot open display"); return
        D = ctypes.c_void_p(disp)
        root = x11.XDefaultRootWindow(D)
        type_atom = x11.XInternAtom(D, b"_NET_WM_WINDOW_TYPE", False)
        desk_atom = x11.XInternAtom(
            D, b"_NET_WM_WINDOW_TYPE_DESKTOP", False)

        def find_desktop(win, depth=0):
            # _NET_WM_WINDOW_TYPE contains DESKTOP?
            atype = ctypes.c_ulong(0); afmt = ctypes.c_int(0)
            nitems = ctypes.c_ulong(0); after = ctypes.c_ulong(0)
            prop = ctypes.c_void_p(0)
            r = x11.XGetWindowProperty(
                D, ctypes.c_ulong(win), ctypes.c_ulong(type_atom),
                0, 16, False, 0, ctypes.byref(atype),
                ctypes.byref(afmt), ctypes.byref(nitems),
                ctypes.byref(after), ctypes.byref(prop))
            if r == 0 and prop.value and nitems.value:
                vals = (ctypes.c_ulong * nitems.value).from_address(
                    prop.value)
                hit = desk_atom in list(vals)
                x11.XFree(prop)
                if hit:
                    return win
            if depth > 3:
                return None
            rroot = ctypes.c_ulong(0); parent = ctypes.c_ulong(0)
            kids = ctypes.c_void_p(0); nkids = ctypes.c_uint(0)
            if not x11.XQueryTree(D, ctypes.c_ulong(win),
                                  ctypes.byref(rroot),
                                  ctypes.byref(parent),
                                  ctypes.byref(kids),
                                  ctypes.byref(nkids)):
                return None
            found = None
            if kids.value and nkids.value:
                arr = (ctypes.c_ulong * nkids.value).from_address(
                    kids.value)
                for kid in list(arr):
                    found = find_desktop(kid, depth + 1)
                    if found:
                        break
                x11.XFree(kids)
            return found

        class XButtonEvent(ctypes.Structure):
            _fields_ = [("type", ctypes.c_int),
                        ("serial", ctypes.c_ulong),
                        ("send_event", ctypes.c_int),
                        ("display", ctypes.c_void_p),
                        ("window", ctypes.c_ulong),
                        ("root", ctypes.c_ulong),
                        ("subwindow", ctypes.c_ulong),
                        ("time", ctypes.c_ulong),
                        ("x", ctypes.c_int), ("y", ctypes.c_int),
                        ("x_root", ctypes.c_int),
                        ("y_root", ctypes.c_int),
                        ("state", ctypes.c_uint),
                        ("button", ctypes.c_uint),
                        ("same_screen", ctypes.c_int)]

        class XEvent(ctypes.Union):
            _fields_ = [("button", XButtonEvent),
                        ("pad", ctypes.c_long * 24)]

        while True:
            win = find_desktop(root)
            if not win:
                time.sleep(2); continue
            # Passive grab: button 3 on the desktop window and
            # every child window under it (the icon view is a
            # child, so grabbing the top window alone misses
            # right-clicks on the icons themselves).
            # owner_events=False so pcmanfm never sees the press.
            def grab_tree(w, depth=0):
                x11.XGrabButton(D, 3, 0x8000, ctypes.c_ulong(w),
                                False, 0x4, 1, 1, 0, 0)
                # p291 long-press: synchronous grab on button 1.
                # Short press is replayed to pcmanfm untouched;
                # a 550 ms hold opens the icon menu instead.
                x11.XGrabButton(D, 1, 0x8000, ctypes.c_ulong(w),
                                False, 0x4 | 0x8, 0, 1, 0, 0)
                if depth > 4:
                    return
                rroot = ctypes.c_ulong(0); parent = ctypes.c_ulong(0)
                kids = ctypes.c_void_p(0); nkids = ctypes.c_uint(0)
                if x11.XQueryTree(D, ctypes.c_ulong(w),
                                  ctypes.byref(rroot),
                                  ctypes.byref(parent),
                                  ctypes.byref(kids),
                                  ctypes.byref(nkids)):
                    if kids.value and nkids.value:
                        arr = (ctypes.c_ulong * nkids.value).from_address(
                            kids.value)
                        for kid in list(arr):
                            grab_tree(kid, depth + 1)
                        x11.XFree(kids)
            grab_tree(win)
            # StructureNotifyMask: without it DestroyNotify is
            # never delivered to this client, so after pcmanfm
            # restarts (Actualiser, icon size...) the grab died
            # with the old window and was never re-armed.
            x11.XSelectInput(D, ctypes.c_ulong(win), 131072)
            x11.XSync(D, False)
            # Request 28 = GrabButton; other X errors here are
            # unrelated traffic on the shared handler.
            grab_errors = [e for e in _X_ERRORS if e[1] == 28]
            if grab_errors:
                shell_log("desktop menu: grab errors %s on %s"
                          % (grab_errors, win))
                _X_ERRORS[:] = [e for e in _X_ERRORS
                                if e[1] != 28]
            else:
                shell_log("desktop menu: grab on desktop "
                          "window %s" % win)
            import select as _select
            x11.XConnectionNumber.restype = ctypes.c_int
            x11.XPending.restype = ctypes.c_int
            fd = x11.XConnectionNumber(D)
            while True:
                ev = XEvent()
                x11.XNextEvent(D, ctypes.byref(ev))
                if ev.button.type == 4 and ev.button.button == 3:
                    x, y = ev.button.x_root, ev.button.y_root
                    GLib.idle_add(self._show, x, y, "grab")
                elif ev.button.type == 4 and ev.button.button == 1:
                    x, y = ev.button.x_root, ev.button.y_root
                    held = True
                    deadline = time.monotonic() + 0.55
                    while time.monotonic() < deadline:
                        if x11.XPending(D) > 0:
                            ev2 = XEvent()
                            x11.XNextEvent(D, ctypes.byref(ev2))
                            if ev2.button.type == 5:
                                held = False
                                break
                            continue
                        r, _, _ = _select.select(
                            [fd], [], [],
                            max(0.0, deadline - time.monotonic()))
                        if not r:
                            break
                    if held:
                        # Swallow the press; icon menu instead.
                        x11.XAllowEvents(D, 1, 0)  # AsyncPointer
                        GLib.idle_add(self._show_icon, x, y)
                    else:
                        x11.XAllowEvents(D, 2, 0)  # ReplayPointer
                    x11.XSync(D, False)
                elif ev.button.type == 17:  # DestroyNotify
                    break
                # If the desktop window died (restart), the grab
                # dies with it; detect by re-checking existence.
                if not find_desktop(root):
                    break
            time.sleep(1)

    def _longpress_loop(self):
        import ctypes, time
        try:
            x11 = ctypes.CDLL("libX11.so.6")
        except Exception:
            return
        x11.XOpenDisplay.restype = ctypes.c_void_p
        x11.XDefaultRootWindow.restype = ctypes.c_ulong
        disp = x11.XOpenDisplay(
            os.environ.get("DISPLAY", ":6").encode())
        if not disp:
            return
        D = ctypes.c_void_p(disp)
        root = x11.XDefaultRootWindow(D)
        press_at = None; press_xy = None; fired = False
        while True:
            time.sleep(0.05)
            rroot = ctypes.c_ulong(0); child = ctypes.c_ulong(0)
            rx = ctypes.c_int(0); ry = ctypes.c_int(0)
            wx = ctypes.c_int(0); wy = ctypes.c_int(0)
            mask = ctypes.c_uint(0)
            ok = x11.XQueryPointer(
                D, ctypes.c_ulong(root), ctypes.byref(rroot),
                ctypes.byref(child), ctypes.byref(rx),
                ctypes.byref(ry), ctypes.byref(wx),
                ctypes.byref(wy), ctypes.byref(mask))
            if not ok:
                continue
            down = bool(mask.value & 0x100)  # Button1Mask
            if down and press_at is None:
                press_at = time.monotonic()
                press_xy = (rx.value, ry.value); fired = False
            elif down and isinstance(press_at, float) and not fired:
                moved = (abs(rx.value - press_xy[0]) > 12 or
                         abs(ry.value - press_xy[1]) > 12)
                if moved:
                    press_at = None
                elif time.monotonic() - press_at >= 0.55:
                    fired = True
                    # Only on the desktop itself: icon hit-test
                    # decides; elsewhere _show_icon falls back to
                    # the desktop menu, so require an icon here.
                    # Show on release: opening while held lets the
                    # release click close the menu instantly.
                    press_at = "held"
            elif not down:
                if press_at == "held" and press_xy and \
                        self._icon_at(press_xy[0], press_xy[1]):
                    GLib.idle_add(self._show_icon,
                                  press_xy[0], press_xy[1])
                press_at = None; fired = False

    # ----- settings helpers -----
    def _get(self, key, default=""):
        try:
            t = open(self.SETTINGS, encoding="utf-8").read()
        except OSError:
            return default
        m = re.search(r"^%s=(.*)$" % re.escape(key), t, re.M)
        return m.group(1).strip() if m else default

    def _put(self, key, value):
        os.makedirs(os.path.dirname(self.SETTINGS), exist_ok=True)
        try:
            t = open(self.SETTINGS, encoding="utf-8").read()
        except OSError:
            t = ""
        if "[Desktop]" not in t:
            t = t.rstrip() + "\n[Desktop]\n"
        if re.search(r"^%s=" % re.escape(key), t, re.M):
            t = re.sub(r"^%s=.*$" % re.escape(key),
                       "%s=%s" % (key, value), t, flags=re.M)
        else:
            t = t.replace("[Desktop]",
                          "[Desktop]\n%s=%s" % (key, value), 1)
        open(self.SETTINGS, "w", encoding="utf-8").write(t)

    def _state(self):
        try:
            return json.load(open(self.STATE, encoding="utf-8"))
        except Exception:
            return {}

    def _save_state(self, **kw):
        st = self._state(); st.update(kw)
        os.makedirs(os.path.dirname(self.STATE), exist_ok=True)
        json.dump(st, open(self.STATE, "w", encoding="utf-8"))

    def _restart_desktop(self):
        # Real refresh: pcmanfm-qt re-reads settings/positions.
        # No shell string: "pkill -f 'pcmanfm-qt --desktop'; ...
        # setsid pcmanfm-qt --desktop ..." matched pkill's own
        # shell command line (the setsid half), so pkill
        # killed the shell before the restart ran and
        # Actualiser left a black desktop (p284).
        import threading, time
        def go():
            subprocess.run(["pkill", "-f", "pcmanfm-qt --desktop"])
            time.sleep(0.4)
            try:
                log = open("/tmp/mudif-desktop-menu.log", "ab")
            except OSError:
                log = subprocess.DEVNULL
            subprocess.Popen(
                ["pcmanfm-qt", "--desktop", "--profile=lxqt"],
                stdout=log, stderr=subprocess.STDOUT,
                start_new_session=True)
        threading.Thread(target=go, daemon=True).start()

    def _positions(self):
        pos = {}
        try:
            old = open(self.ITEMS, encoding="utf-8").read()
        except OSError:
            return pos
        for m in re.finditer(
                r"^\[([^\]]+)\]\s*\npos=@Point\((-?\d+) (-?\d+)\)",
                old, re.M):
            pos[m.group(1)] = (int(m.group(2)), int(m.group(3)))
        return pos

    def _write_positions(self, pos):
        os.makedirs(os.path.dirname(self.ITEMS), exist_ok=True)
        out = ["[%s]\npos=@Point(%d %d)\n" % (n, x, y)
               for n, (x, y) in sorted(pos.items())]
        open(self.ITEMS, "w", encoding="utf-8").write("\n".join(out))

    # ----- actions -----
    def _icon_size(self, px):
        self._put("DesktopIconSize", str(px))
        self._restart_desktop()

    def _auto_arrange(self, item):
        on = item.get_active()
        self._save_state(auto_arrange=on)
        if on:
            # Windows: icons flow into the grid themselves.
            # Clearing custom positions (Recycle Bin keeps its
            # bottom-right cell) makes pcmanfm lay them out.
            pos = self._positions()
            keep = {k: v for k, v in pos.items()
                    if k == "mudif-trash.desktop"}
            self._write_positions(keep)
            self._restart_desktop()

    def _align_grid(self, item):
        on = item.get_active()
        self._save_state(align_grid=on)
        if on:
            W, H = self.shell.W, self.shell.H
            rows = max(1, (H - 64) // 84)
            pos = self._positions(); used = set(); out = {}
            for name, (x, y) in sorted(pos.items()):
                col = max(0, round((W - 120 - x) / 96))
                row = min(rows - 1, max(0, round((y - 8) / 84)))
                while (col, row) in used:
                    row += 1
                    if row >= rows:
                        row = 0; col += 1
                used.add((col, row))
                out[name] = (max(8, W - 120 - col * 96), 8 + row * 84)
            self._write_positions(out)
            self._restart_desktop()

    def _show_items(self, item):
        self._put("HideDesktopItems",
                  "false" if item.get_active() else "true")
        self._restart_desktop()

    def _sort(self, column):
        self._put("SortColumn", column)
        self._put("SortOrder", "ascending")
        if self._state().get("auto_arrange"):
            pos = self._positions()
            self._write_positions(
                {k: v for k, v in pos.items()
                 if k == "mudif-trash.desktop"})
        self._restart_desktop()

    def _paste(self):
        clip = Gtk.Clipboard.get(Gdk.SELECTION_CLIPBOARD)
        uris = clip.wait_for_uris() or []
        os.makedirs(self.DESKTOP, exist_ok=True)
        for uri in uris:
            src = urllib.parse.unquote(
                urllib.parse.urlparse(uri).path)
            if not os.path.exists(src):
                continue
            dest = os.path.join(self.DESKTOP, os.path.basename(src))
            stem, ext = os.path.splitext(dest); i = 2
            while os.path.lexists(dest):
                dest = "%s (%d)%s" % (stem, i, ext); i += 1
            try:
                if os.path.isdir(src):
                    shutil.copytree(src, dest)
                else:
                    shutil.copy2(src, dest)
            except OSError as exc:
                shell_log("desktop paste failed: %r" % (exc,))
        self._restart_desktop()

    def _unique(self, name):
        dest = os.path.join(self.DESKTOP, name)
        stem, ext = os.path.splitext(dest); i = 2
        while os.path.lexists(dest):
            dest = "%s (%d)%s" % (stem, i, ext); i += 1
        return dest

    def _new_folder(self):
        os.makedirs(self.DESKTOP, exist_ok=True)
        os.makedirs(self._unique("مجلد جديد"), exist_ok=True)
        self._restart_desktop()

    def _new_text(self):
        os.makedirs(self.DESKTOP, exist_ok=True)
        open(self._unique("مستند نصي جديد.txt"), "w").close()
        self._restart_desktop()

    def _new_shortcut(self):
        dlg = Gtk.Dialog(title="إنشاء اختصار", modal=True)
        dlg.add_buttons("إلغاء", Gtk.ResponseType.CANCEL,
                        "إنشاء", Gtk.ResponseType.OK)
        box = dlg.get_content_area(); box.set_spacing(6)
        name_e = Gtk.Entry(placeholder_text="اسم الاختصار")
        cmd_e = Gtk.Entry(
            placeholder_text="الأمر (مثال: firefox-esr)")
        box.pack_start(name_e, False, False, 0)
        box.pack_start(cmd_e, False, False, 0)
        dlg.show_all()
        if dlg.run() == Gtk.ResponseType.OK:
            name = name_e.get_text().strip() or "اختصار جديد"
            cmd = cmd_e.get_text().strip()
            if cmd:
                os.makedirs(self.DESKTOP, exist_ok=True)
                path = self._unique(name + ".desktop")
                with open(path, "w", encoding="utf-8") as f:
                    f.write("[Desktop Entry]\nType=Application\n"
                            "Name=%s\nExec=%s\nIcon=application-x-executable\n"
                            "Terminal=false\n" % (name, cmd))
                os.chmod(path, 0o755)
                # libfm-qt reads metadata::trust from the
                # gvfs-metadata store, not the xattr (p29/p30):
                # set it through gio on the live session bus.
                try:
                    subprocess.run(
                        ["gio", "set", path,
                         "metadata::trust", "true"],
                        timeout=5, stdout=subprocess.DEVNULL,
                        stderr=subprocess.DEVNULL)
                except Exception:
                    pass
                for k in ("user.metadata::trust",
                          "user.metadata::trusted"):
                    try:
                        os.setxattr(path, k, b"true")
                    except OSError:
                        pass
                self._restart_desktop()
        dlg.destroy()

    def _launch(self, cmd):
        subprocess.Popen(cmd, shell=True,
                         stdout=subprocess.DEVNULL,
                         stderr=subprocess.DEVNULL)

    # ----- menu -----
    def _item(self, menu, label, cb=None, check=None):
        if check is None:
            item = Gtk.MenuItem(label=label)
        else:
            item = Gtk.CheckMenuItem(label=label)
            item.set_active(check)
        if cb:
            item.connect("activate", lambda _i, c=cb: c())
        menu.append(item)
        return item

    def _style_menu(self, menu):
        # Arabic RTL menu, rounded like the panels: CSS class
        # (menu.desktop-menu, radius 14) plus the same XShape
        # clip, else the popup window corners stay square/
        # black with no compositor (p284).
        menu.get_style_context().add_class("desktop-menu")
        menu.set_direction(Gtk.TextDirection.RTL)
        menu.connect("size-allocate",
                     lambda w, _a: apply_rounded_shape(w, 14))
        menu.connect("map-event",
                     lambda w, _e: apply_rounded_shape(w, 14))
        return menu

    def _icon_at(self, x, y):
        # pcmanfm-qt mirrors/reflows conf positions (proven p291:
        # seeded pos scattered icons), so map the known visual RTL
        # layout directly: left column modes/settings/system,
        # right column files/trash/launcher/firefox.
        layout = [(215, ["mudif-hub.desktop",
                          "mudif-settings.desktop",
                          "lxqt-config.desktop"]),
                  (1045, ["pcmanfm-qt.desktop",
                           "mudif-trash.desktop",
                           "mudif-launcher.desktop",
                           "firefox-esr.desktop"])]
        best, best_d = None, 1e18
        for vx, names in layout:
            for row, name in enumerate(names):
                vy = 45 + row * 145
                d = (vx - x) ** 2 + (vy - y) ** 2
                if d < best_d:
                    best, best_d = name, d
        if best and best_d < 110 ** 2:
            path = os.path.join(self.DESKTOP, best)
            if os.path.exists(path):
                return path
        return None

    def _show_icon(self, x, y):
        path = self._icon_at(x, y)
        if not path:
            return self._show(x, y, "long-press")
        shell_log("desktop icon menu: %s" % path)
        if self.menu is not None:
            try:
                self.menu.popdown(); self.menu.destroy()
            except Exception:
                pass
            self.menu = None
        menu = self._style_menu(Gtk.Menu())
        self._item(menu, "فتح", lambda: self._launch(
            "xdg-open %s" % _shlex_quote(path)))
        self._item(menu, "فتح موقع الملف", lambda: self._launch(
            "mudif-explorer %s" % _shlex_quote(self.DESKTOP)))
        menu.append(Gtk.SeparatorMenuItem())
        self._item(menu, "إعادة تسمية", lambda: self._rename_icon(path))
        self._item(menu, "نقل إلى المهملات", lambda: self._trash_icon(path))
        menu.append(Gtk.SeparatorMenuItem())
        self._item(menu, "خصائص", lambda: self._launch(
            "mudif-explorer %s" % _shlex_quote(self.DESKTOP)))
        menu.show_all()
        rect = Gdk.Rectangle()
        rect.x, rect.y, rect.width, rect.height = x, y, 1, 1
        menu.popup_at_rect(Gdk.get_default_root_window(), rect,
                           Gdk.Gravity.NORTH_WEST,
                           Gdk.Gravity.NORTH_WEST, None)
        self.menu = menu
        return False

    def _rename_icon(self, path):
        dlg = Gtk.Dialog(title="إعادة تسمية", modal=True)
        dlg.add_buttons("إلغاء", Gtk.ResponseType.CANCEL,
                        "حفظ", Gtk.ResponseType.OK)
        entry = Gtk.Entry(text=os.path.basename(path))
        dlg.get_content_area().pack_start(entry, False, False, 6)
        dlg.show_all()
        if dlg.run() == Gtk.ResponseType.OK:
            name = entry.get_text().strip()
            if name and "/" not in name:
                try:
                    os.rename(path, os.path.join(self.DESKTOP, name))
                except OSError as exc:
                    shell_log("rename icon failed: %r" % (exc,))
                self._restart_desktop()
        dlg.destroy()

    def _trash_icon(self, path):
        try:
            subprocess.run(["gio", "trash", path], timeout=10)
        except Exception as exc:
            shell_log("trash icon failed: %r" % (exc,))
        self._restart_desktop()

    def _show(self, x, y, source="?"):
        # Socket + grab can both fire for one press: never
        # stack two menus.
        if self.menu is not None:
            try:
                self.menu.popdown()
                self.menu.destroy()
            except Exception:
                pass
            self.menu = None
        shell_log("desktop menu: show at %d,%d via %s"
                  % (x, y, source))
        st = self._state()
        size = self._get("DesktopIconSize", "48")
        hidden = self._get("HideDesktopItems", "false") == "true"
        sort = self._get("SortColumn", "name")
        menu = self._style_menu(Gtk.Menu())

        aff = self._style_menu(Gtk.Menu())
        for label, px in (("أيقونات كبيرة", 64),
                          ("أيقونات متوسطة", 48),
                          ("أيقونات صغيرة", 32)):
            self._item(aff, label,
                       lambda p=px: self._icon_size(p),
                       check=(size == str(px)))
        aff.append(Gtk.SeparatorMenuItem())
        auto = Gtk.CheckMenuItem(
            label="ترتيب الأيقونات تلقائيًا")
        auto.set_active(bool(st.get("auto_arrange")))
        auto.connect("toggled", self._auto_arrange); aff.append(auto)
        align = Gtk.CheckMenuItem(
            label="محاذاة الأيقونات على الشبكة")
        align.set_active(bool(st.get("align_grid", True)))
        align.connect("toggled", self._align_grid); aff.append(align)
        show = Gtk.CheckMenuItem(
            label="إظهار عناصر سطح المكتب")
        show.set_active(not hidden)
        show.connect("toggled", self._show_items); aff.append(show)
        top = Gtk.MenuItem(label="العرض"); top.set_submenu(aff)
        menu.append(top)

        tri = self._style_menu(Gtk.Menu())
        for label, col in (("الاسم", "name"), ("الحجم", "size"),
                           ("النوع", "type"),
                           ("تاريخ التعديل", "mtime")):
            self._item(tri, label, lambda c=col: self._sort(c),
                       check=(sort == col))
        top = Gtk.MenuItem(label="فرز حسب"); top.set_submenu(tri)
        menu.append(top)

        self._item(menu, "تحديث", self._restart_desktop)
        menu.append(Gtk.SeparatorMenuItem())
        self._item(menu, "فتح في الطرفية", lambda: self._launch(
            "mudif-terminal %s" % self.DESKTOP))
        clip = Gtk.Clipboard.get(Gdk.SELECTION_CLIPBOARD)
        paste = self._item(menu, "لصق", self._paste)
        paste.set_sensitive(bool(clip.wait_for_uris()))
        menu.append(Gtk.SeparatorMenuItem())

        new = self._style_menu(Gtk.Menu())
        self._item(new, "مجلد", self._new_folder)
        self._item(new, "اختصار", self._new_shortcut)
        new.append(Gtk.SeparatorMenuItem())
        self._item(new, "مستند نصي", self._new_text)
        top = Gtk.MenuItem(label="جديد"); top.set_submenu(new)
        menu.append(top)
        menu.append(Gtk.SeparatorMenuItem())
        self._item(menu, "إعدادات العرض", lambda: self._launch(
            "lxqt-config-monitor 2>/dev/null || lxqt-config"))
        self._item(menu, "تخصيص", lambda: self._launch(
            "pcmanfm-qt --desktop-pref"))
        menu.show_all()
        # Gdk.Rectangle(x=..., y=...) kwargs are silently
        # ignored by PyGObject (boxed init deprecation), which
        # left the rect at 0,0 and opened the menu top-left
        # instead of at the pointer (p284).
        rect = Gdk.Rectangle()
        rect.x, rect.y, rect.width, rect.height = x, y, 1, 1
        menu.popup_at_rect(
            Gdk.get_default_root_window(), rect,
            Gdk.Gravity.NORTH_WEST, Gdk.Gravity.NORTH_WEST, None)
        self.menu = menu
        return False

_lock_file = None
def main():
    if "--desktop-menu" in sys.argv:
        import socket
        try:
            c = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
            c.connect("/tmp/mudif-desktop-menu.sock")
            c.sendall(b"show"); c.close()
        except OSError:
            pass
        return
    # One shell only: a second supervisor launch must exit at
    # once instead of stacking duplicate column/bar windows that
    # flicker against each other.
    global _lock_file
    _lock_file = open("/tmp/mudif-shell.lock", "w")
    try:
        fcntl.flock(_lock_file, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        return

    # Cairo as the shell font: set it on Gtk itself so every
    # label and entry inherits it, not only the CSS rules.
    Gtk.Settings.get_default().set_property("gtk-font-name", "Cairo 11")
    provider = Gtk.CssProvider()
    provider.load_from_data(CSS)
    Gtk.StyleContext.add_provider_for_screen(
        Gdk.Screen.get_default(), provider,
        Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)
    shell = Shell()
    Gtk.main()

if __name__ == "__main__":
    main()
