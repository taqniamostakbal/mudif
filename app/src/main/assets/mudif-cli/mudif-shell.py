#!/usr/bin/env python3
"""Mudif desktop shell INSIDE the guest (owner order 2026-12-19).

The Android overlay shell sat above the X11 surface: the mouse
cursor rendered under it and clicks went to the desktop behind,
so nothing was clickable with the mouse, and portrait broke.
This shell is a real guest X11 program: cursor, icons, taskbar
and start menu live in the same layer, clicks are real.

Gtk3 via PyGObject: the guest rootfs has python3-gi + Gtk-3.0
typelib but NO PyQt6 (p202 death log: ModuleNotFoundError:
No module named 'PyQt6'), so no apt install is needed.

Real installed programs only: parsed from
/usr/share/applications/*.desktop (NoDisplay skipped), real
icons via the icon theme / Icon path, launched by their Exec.
"""
import os, re, subprocess, sys, glob, datetime, fcntl
import gi
gi.require_version("Gtk", "3.0")
gi.require_version("Gdk", "3.0")
from gi.repository import Gtk, Gdk, GLib, GdkPixbuf
import cairo
try:
    import gi._gi_cairo  # noqa: F401  (python3-gi-cairo)
    CAIRO_DRAW_OK = True
except Exception:
    # python3-cairo alone does NOT register the cairo.Context
    # foreign converter: every Gtk draw handler then dies with
    # TypeError and app_paintable windows stay pure black
    # (rig p246 column/taskbar/start corners). Session script
    # installs python3-gi-cairo; until then CSS must paint.
    CAIRO_DRAW_OK = False
try:
    gi.require_version("Wnck", "3.0")
    from gi.repository import Wnck
except Exception:
    Wnck = None

PURPLE = "#593BFE"
PREFER = ["firefox-esr", "firefox", "chromium", "libreoffice-writer",
          "vlc", "pcmanfm-qt", "qterminal",
          "galculator", "org.kde.okular", "okular", "geany",
          "ai.storyteller.craft-anything", "lxqt-config"]

# Settings applets, session actions and chooser stubs are real
# .desktop files but they are not programs for the column/start
# grid (owner p205: grid showed Default Apps / Color Profiles /
# Alternatives truncated in English). They stay reachable via
# search (lxqt-runner) and the main Settings entry.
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

# Arabic labels (owner order): .desktop Name[ar] wins when present,
# otherwise this map by desktop id, so the column/start grid never
# show truncated English for the programs he actually has.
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
    "pavucontrol-qt": "الصوت", "qps": "مراقب النظام",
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
window { background: #F4F2FF; background-image: none; }
.col-label { color: white; font-size: 11px; font-weight: bold;
  text-shadow: 0 1px 3px rgba(0,0,0,0.85); }
.bar { background: rgba(255,255,255,0.97);
  border-top: 1px solid #E2E0F5; }
.bar button { background: transparent; border: none; box-shadow: none;
  padding: 2px; }
.bar button:hover { background: rgba(89,59,254,0.10); }
.bar button:active { background: rgba(89,59,254,0.28);
  border-radius: 10px; }
.bar button:focus { outline: none; box-shadow: none; }
.bar button.running { border-bottom: 3px solid #593BFE;
  background: rgba(89,59,254,0.12); border-radius: 10px; }
.bar button.running-active { border-bottom: 3px solid #593BFE;
  background: rgba(89,59,254,0.24); border-radius: 10px; }
.search { background-image: none; box-shadow: none; background: #F1F0FA; border: 1px solid #E2E0F5;
  border-radius: 14px; color: #475569; padding: 4px 14px; }
.panel { background: #FFFFFF; background-image: none; box-shadow: none;
  border: 1px solid #E2E0F5; border-radius: 18px; }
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
.search-entry { background-image: none; box-shadow: none; background: #F1F0FA; border: 2px solid #593BFE;
  border-radius: 16px; color: #1E1B3A; padding: 8px 14px;
  font-size: 14px; }
.search-entry placeholder { color: #64748B; opacity: 1; }
.search-row { background: transparent; border: none; box-shadow: none;
  padding: 6px 10px; border-radius: 12px; }
.search-row:hover, .search-row:focus { background: rgba(89,59,254,0.12); }
.tray-btn { background: transparent; border: none; box-shadow: none;
  padding: 3px; border-radius: 8px; }
.tray-btn:hover { background: rgba(89,59,254,0.12); }
.tray-btn:active { background: #593BFE; }
.all-apps-btn { background-image: none; box-shadow: none; background: #F1F0FA; border: 1px solid #E2E0F5;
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
.cal-nav { background-image: none; box-shadow: none; background: #F1F0FA; border: 1px solid #E2E0F5;
  border-radius: 9px; color: #1E1B3A; font-weight: bold;
  padding: 2px 12px; box-shadow: none; }
.cal-nav:active { background: #593BFE; color: white; }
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
    return re.sub(r"[^a-z0-9]+", "", (v or "").lower())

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

def shell_log(message):
    try:
        with open("/tmp/mudif-shell.log", "a", encoding="utf-8") as f:
            f.write(message + "\n")
    except OSError:
        pass

def cell(a, icon_px, dark=False, on_click=None, should_click=None):
    btn = Gtk.Button()
    btn.set_relief(Gtk.ReliefStyle.NONE)
    btn.set_size_request(-1, icon_px + 28)
    btn.get_style_context().add_class("cell")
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
        self._cal_offset = 0
        self.column = None
        self.bar = None
        self.clock = None
        self.running_box = None
        self._running_signature = None
        self._wnck_warned = False
        self._root_capture = None
        self._volume_btn = None
        self._volume_label = None
        self._pending_geometry = None
        self._pending_count = 0
        self.W, self.H = self.geometry()
        self.build_column()
        self.build_taskbar()
        try:
            with open("/tmp/mudif-shell.ready", "w") as f:
                f.write("ready\n")
        except OSError:
            pass
        GLib.timeout_add_seconds(20, self.tick)
        self.tick()
        GLib.timeout_add(1000, self._check_geometry)
        GLib.timeout_add(700, self.refresh_running)
        self.refresh_running()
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
        # Flicker root: viewer RandR can report transient sizes
        # while attaching/rotating. Destroying and rebuilding the
        # column+bar on every 1s sample made the shell vanish and
        # reappear. Require the same new geometry twice, ignore
        # tiny jitter, and move/resize existing windows in place
        # for same-orientation changes instead of rebuilding.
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
        if old_landscape != (w >= h):
            for win in (self.column, self.bar):
                if win is not None:
                    win.destroy()
            self.build_column()
            self.build_taskbar()
        else:
            if self.column is not None:
                self.column.resize(92, self.H - 52)
                self.column.move(self.W - 96, 0)
                self._paint_backdrop(
                    self.column, self.W - 96, 0, wallpaper_only=True,
                    width=92, height=self.H - 52)
            if self.bar is not None:
                self.bar.resize(self.W, 48)
                self.bar.move(0, self.H - 48)
                self._paint_backdrop(
                    self.bar, 0, self.H - 48, wallpaper_only=True,
                    overlay_alpha=0.72, width=self.W, height=48)
        self.tick()
        return True
    def window(self, dock=False):
        win = Gtk.Window(type=Gtk.WindowType.TOPLEVEL)
        win.set_decorated(False)
        win.set_skip_taskbar_hint(True)
        win.set_skip_pager_hint(True)
        win.set_keep_above(dock)
        if dock:
            win.set_type_hint(Gdk.WindowTypeHint.DOCK)
        # Opaque visual only: RGBA without a compositor renders
        # card corners black (owner search photo 2026-12-20).
        # app_paintable ONLY when the cairo draw handler can
        # actually run; otherwise Gtk CSS paints the light
        # background and nothing can go black.
        win.set_app_paintable(CAIRO_DRAW_OK)
        return win
    def _current_wallpaper(self):
        settings = "/root/.config/pcmanfm-qt/lxqt/settings.conf"
        try:
            for line in open(settings, encoding="utf-8", errors="ignore"):
                if line.startswith("Wallpaper="):
                    path = line.split("=", 1)[1].strip()
                    if os.path.exists(path):
                        return path
        except OSError:
            pass
        try:
            index = open("/root/.config/mudif/wallpaper-index").read().strip()
        except OSError:
            index = ""
        names = ("mudif-wallpaper-premium.png", "mudif-wallpaper-green.png")
        if index in ("0", "1"):
            path = "/usr/share/backgrounds/" + names[int(index)]
            if os.path.exists(path):
                return path
        for name in names:
            path = "/usr/share/backgrounds/" + name
            if os.path.exists(path):
                return path
        return None
    def _backdrop_pixbuf(self):
        wp = self._current_wallpaper()
        if not wp:
            return None
        key = (wp, self.W, self.H)
        if getattr(self, "_backdrop_key", None) != key:
            try:
                self._backdrop_pb = GdkPixbuf.Pixbuf.new_from_file_at_scale(
                    wp, self.W, self.H, False)
                self._backdrop_key = key
            except Exception:
                self._backdrop_pb = None
                self._backdrop_key = key
        return self._backdrop_pb
    def _capture_root(self):
        # Exact desktop pixels before a card maps. A stretched
        # wallpaper crop never matches pcmanfm's fill/crop mode,
        # so rounded corners showed dark wallpaper parts that
        # are not on screen there: black corners (rig p244).
        # The captured root crop is the screen itself.
        try:
            root = Gdk.get_default_root_window()
            self._root_capture = Gdk.pixbuf_get_from_window(
                root, 0, 0, self.W, self.H)
        except Exception as exc:
            shell_log("root capture failed: %r" % (exc,))
            self._root_capture = None
    def _backdrop_crop(self, x, y, width, height, overlay_alpha=0.0):
        # Exact wallpaper crop as a pixbuf, no cairo needed.
        # p247 CSS fallback made column/taskbar pure white when
        # python3-gi-cairo was missing; owner rejected that:
        # the real wallpaper must show under both docks.
        pb = self._backdrop_pixbuf()
        if pb is None:
            return None
        x = max(0, min(int(x), self.W - 1))
        y = max(0, min(int(y), self.H - 1))
        width = max(1, min(int(width), self.W - x))
        height = max(1, min(int(height), self.H - y))
        crop = pb.new_subpixbuf(x, y, width, height)
        if overlay_alpha:
            glass = GdkPixbuf.Pixbuf.new(
                GdkPixbuf.Colorspace.RGB, False, 8, width, height)
            glass.fill(0xffffffff)
            crop.composite(
                glass, 0, 0, width, height, 0, 0, 1.0, 1.0,
                GdkPixbuf.InterpType.NEAREST,
                int(255 * (1.0 - overlay_alpha)))
            return glass
        return crop.copy()
    def _paint_backdrop(self, win, x, y, wallpaper_only=False,
                        overlay_alpha=0.0, width=None, height=None):
        if not CAIRO_DRAW_OK:
            # No cairo converter: put the exact wallpaper crop
            # in a Gtk.Overlay behind the dock content. This is
            # the same pixels pcmanfm stretches on the desktop,
            # so column/taskbar show wallpaper, never white
            # and never black.
            if width is None or height is None:
                return
            crop = self._backdrop_crop(x, y, width, height,
                                       overlay_alpha)
            if crop is None:
                shell_log("wallpaper backdrop unavailable")
                return
            image = getattr(win, "_mudif_backdrop_image", None)
            if image is not None:
                image.set_from_pixbuf(crop)
                image.set_size_request(width, height)
                win.queue_draw()
                return
            child = win.get_child()
            if child is None:
                return
            win.remove(child)
            overlay = Gtk.Overlay()
            image = Gtk.Image.new_from_pixbuf(crop)
            image.set_size_request(width, height)
            image.set_halign(Gtk.Align.FILL)
            image.set_valign(Gtk.Align.FILL)
            overlay.add(image)
            child.set_hexpand(True)
            child.set_vexpand(True)
            overlay.add_overlay(child)
            win._mudif_backdrop_image = image
            win.add(overlay)
            return
        # Draw the exact wallpaper crop with Cairo instead of Gtk
        # CSS background-position: CSS crop left black triangles
        # at the search card top corners on the owner phone.
        # Opaque fallback first, no shadow, no RGBA, no X shape.
        win._mudif_backdrop_xy = (int(x), int(y))
        win._mudif_wallpaper_only = wallpaper_only
        win._mudif_overlay_alpha = overlay_alpha
        if not getattr(win, "_mudif_backdrop_hooked", False):
            win._mudif_backdrop_hooked = True
            def draw(widget, cr):
                alloc = widget.get_allocation()
                cr.set_source_rgb(244 / 255, 242 / 255, 1.0)
                cr.rectangle(0, 0, alloc.width, alloc.height)
                cr.fill()
                # Permanent docks must show the wallpaper itself,
                # stretched exactly like pcmanfm WallpaperMode=
                # stretch. A root capture can contain the old
                # black dock and perpetuate it forever.
                pb = (self._backdrop_pixbuf()
                      if getattr(widget, "_mudif_wallpaper_only", False)
                      else self._root_capture or self._backdrop_pixbuf())
                if pb is not None:
                    bx, by = getattr(widget, "_mudif_backdrop_xy", (0, 0))
                    Gdk.cairo_set_source_pixbuf(cr, pb, -bx, -by)
                    cr.rectangle(0, 0, alloc.width, alloc.height)
                    cr.fill()
                alpha = getattr(widget, "_mudif_overlay_alpha", 0.0)
                if alpha:
                    cr.set_source_rgba(1.0, 1.0, 1.0, alpha)
                    cr.rectangle(0, 0, alloc.width, alloc.height)
                    cr.fill()
                return False
            win.connect("draw", draw)
        win.queue_draw()
    def build_column(self):
        col = self.window(dock=True)
        col.set_accept_focus(False)
        box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=2)
        max_items = max(0, (self.H - 120) // 64)
        for a in self.apps[:max_items]:
            box.pack_start(cell(a, 34, on_click=self.close_start), False, False, 0)
        col.add(box)
        self._paint_backdrop(col, self.W - 96, 0,
                             wallpaper_only=True,
                             width=92, height=self.H - 52)
        col.set_gravity(Gdk.Gravity.STATIC)
        col.set_resizable(False)
        col.set_size_request(92, self.H - 52)
        col.show_all()
        col.resize(92, self.H - 52)
        col.move(self.W - 96, 0)
        col.present()
        self.column = col
    def _shape_column(self, win, _alloc):
        # No X shape: shaped RGBA areas render black without a
        # compositor. Opaque Cairo backdrop crop fills the column.
        try:
            gdk_win = win.get_window()
            if gdk_win is not None:
                gdk_win.shape_combine_region(None, 0, 0)
            win.shape_combine_region(None)
        except Exception:
            pass
    def build_taskbar(self):
        bar = self.window(dock=True)
        bar.get_style_context().add_class("bar")
        lay = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=2)
        lay.set_direction(Gtk.TextDirection.LTR)
        lay.set_margin_start(10)
        lay.set_margin_end(10)
        lang = Gtk.Button(label="عربي")
        lang.set_relief(Gtk.ReliefStyle.NONE)
        lang.get_style_context().add_class("clock-btn")
        lang.set_tooltip_text("اللغة ولوحة المفاتيح")
        def lang_clicked(_b):
            self.close_start(); self.close_search(); self.close_calendar()
            launch({"exec": "command -v lxqt-config-input >/dev/null && lxqt-config-input || lxqt-config"})
        lang.connect("clicked", lang_clicked)
        lay.pack_start(lang, False, False, 0)
        center = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=2)
        center.set_direction(Gtk.TextDirection.LTR)
        start_btn = Gtk.Button()
        start_btn.set_relief(Gtk.ReliefStyle.NONE)
        start_btn.get_style_context().add_class("start-btn")
        start_btn.set_tooltip_text("قائمة البدء")
        # Real Mudif app icon (penguin), staged by LxqtLook p205.
        # The source PNG is an opaque square, so clip it circular.
        logo = "/usr/share/icons/mudif-sample/mudif-app.png"
        if os.path.exists(logo):
            try:
                pix = circular_pixbuf(logo, 34)
                start_btn.set_image(Gtk.Image.new_from_pixbuf(pix))
            except Exception:
                start_btn.set_label("مضيف")
        else:
            theme = Gtk.IconTheme.get_default()
            try:
                pix = theme.load_icon("start-here", 30, 0)
                start_btn.set_image(Gtk.Image.new_from_pixbuf(pix))
            except Exception:
                start_btn.set_label("مضيف")
        start_btn.set_size_request(42, 42)
        # Touch on this X server can lose the release outside the
        # button, so Gtk clicked never fires. Toggle on press.
        def start_pressed(_b, event):
            if event.button == 1:
                self.toggle_start()
                return True
            return False
        start_btn.connect("button-press-event", start_pressed)
        center.pack_start(start_btn, False, False, 0)
        for a in self.apps[:5 if self.W >= self.H else 3]:
            b = Gtk.Button()
            b.set_relief(Gtk.ReliefStyle.NONE)
            pix = icon_pixbuf(a, 28)
            if pix is not None:
                b.set_image(Gtk.Image.new_from_pixbuf(pix))
            b.set_size_request(40, 40)
            b.set_tooltip_text(a["name"])
            def clicked(_b, a=a):
                self.close_start()
                launch(a)
            b.connect("clicked", clicked)
            center.pack_start(b, False, False, 0)
        self.running_box = Gtk.Box(
            orientation=Gtk.Orientation.HORIZONTAL, spacing=2)
        self.running_box.set_direction(Gtk.TextDirection.LTR)
        center.pack_start(self.running_box, False, False, 0)
        self._running_signature = None
        search = Gtk.Button(label="⌕  ابحث هنا")
        search.get_style_context().add_class("search")
        search.set_size_request(110 if self.W >= 700 else 76, 32)
        def do_task_search(_b):
            self.toggle_search()
        search.connect("clicked", do_task_search)
        center.pack_start(search, False, False, 0)
        lay.pack_start(center, True, False, 0)
        # Tray: every icon is a real button. Bluetooth asks the
        # Android side for its native scan/pair/connect menu via
        # the shared /tmp request file; volume opens the mixer;
        # battery opens LXQt settings. No dead status icons.
        tray = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        tray.set_direction(Gtk.TextDirection.LTR)
        theme = Gtk.IconTheme.get_default()
        for names, tip, exe in (
                (("bluetooth", "bluetooth-active", "bluetooth-symbolic",
                  "bluetooth-active-symbolic"), "بلوتوث", "bluetooth"),
                (("audio-volume-high", "audio-volume-medium",
                  "multimedia-volume-control"), "الصوت", "mkdir -p /run/user/0 ~/.config/pulse; printf 'autospawn = yes\\n' > ~/.config/pulse/client.conf; XDG_RUNTIME_DIR=/run/user/0 pulseaudio --start 2>/dev/null; for i in 1 2 3 4 5 6 7 8 9 10; do XDG_RUNTIME_DIR=/run/user/0 pactl info >/dev/null 2>&1 && break; sleep 0.3; done; if XDG_RUNTIME_DIR=/run/user/0 pactl info >/dev/null 2>&1; then command -v pavucontrol-qt >/dev/null && XDG_RUNTIME_DIR=/run/user/0 pavucontrol-qt || XDG_RUNTIME_DIR=/run/user/0 pavucontrol; else lxqt-config; fi"),
                (("battery-full", "battery-good", "battery"), "البطارية", "lxqt-config")):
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
            # p216: finger-size tray target with the glyph centred
            # in it; the natural 22px button made bluetooth a
            # hit-or-miss tap beside the glyph.
            b.set_size_request(36, 36)
            b.set_tooltip_text(tip)
            if tip == "الصوت":
                # Visible state, not a bare glyph: icon + percent
                # (or muted / unknown), refreshed in tick().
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
            def tray_clicked(_b, e=exe):
                if e == "bluetooth":
                    self.request_bluetooth()
                else:
                    self.close_start()
                    self.close_search()
                    launch({"exec": e})
            b.connect("clicked", tray_clicked)
            tray.pack_start(b, False, False, 0)
        self.clock = Gtk.Label()
        self.clock.get_style_context().add_class("clock")
        self.clock.set_justify(Gtk.Justification.CENTER)
        right = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=10)
        right.set_direction(Gtk.TextDirection.LTR)
        right.pack_start(tray, False, False, 0)
        clock_btn = Gtk.Button()
        clock_btn.set_relief(Gtk.ReliefStyle.NONE)
        clock_btn.get_style_context().add_class("clock-btn")
        clock_btn.add(self.clock)
        clock_btn.set_tooltip_text("الساعة والتقويم")
        clock_btn.connect("clicked", lambda _b: self.toggle_calendar())
        right.pack_start(clock_btn, False, False, 0)
        lay.pack_end(right, False, False, 0)
        bar.add(lay)
        # app_paintable windows get no Gtk CSS background. Without
        # this draw handler the taskbar was pure black (owner
        # photo 2026-12-20). Paint wallpaper + light glass.
        self._paint_backdrop(bar, 0, self.H - 48,
                             wallpaper_only=True, overlay_alpha=0.72,
                             width=self.W, height=48)
        bar.set_gravity(Gdk.Gravity.STATIC)
        bar.set_resizable(False)
        bar.set_size_request(self.W, 48)
        bar.show_all()
        bar.resize(self.W, 48)
        bar.move(0, self.H - 48)
        self.bar = bar
    def refresh_running(self):
        # Real taskbar windows from EWMH via Wnck. Pinned icons
        # alone never prove a program is running.
        if self.running_box is None:
            return True
        if Wnck is None:
            if not self._wnck_warned:
                self._wnck_warned = True
                shell_log("running windows unavailable: Wnck missing")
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
                 bool(active is not None and win.get_xid() == active.get_xid()),
                 win.is_minimized()) for win in windows)
            if signature == self._running_signature:
                # Still (re)write _NET_WM_ICON: Openbox reads it
                # at map time, and a single early write can be
                # missed, leaving the generic blue window icon
                # in the titlebar (rig p246 terminal).
                done = getattr(self, "_icon_done_xids", None)
                if done is None:
                    done = self._icon_done_xids = set()
                for win in windows:
                    if win.get_xid() in done:
                        continue
                    owner = match_window_app(self.apps, win)
                    if owner is not None:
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
                # Prefer the real .desktop icon. Wnck/Openbox often
                # returns a generic blue window when _NET_WM_ICON is
                # absent; that failed icon must never win.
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
                                pix.get_width() != 28 or pix.get_height() != 28):
                            pix = pix.scale_simple(
                                28, 28, GdkPixbuf.InterpType.BILINEAR)
                    except Exception:
                        pix = None
                if pix is None:
                    pix = icon_pixbuf({"icon": "application-x-executable"}, 28)
                if pix is not None:
                    btn.set_image(Gtk.Image.new_from_pixbuf(pix))
                else:
                    btn.set_label("●")
                def running_pressed(_b, event, win=win):
                    if event.button != 1:
                        return False
                    try:
                        screen2 = Wnck.Screen.get_default()
                        screen2.force_update()
                        current = screen2.get_active_window()
                        if current is not None and \
                                current.get_xid() == win.get_xid() and \
                                not win.is_minimized():
                            win.minimize()
                        else:
                            win.unminimize(event.time)
                            win.activate(event.time)
                    except Exception as exc:
                        shell_log("running window action failed: %r" % (exc,))
                    GLib.timeout_add(250, self.refresh_running)
                    return True
                btn.connect("button-press-event", running_pressed)
                self.running_box.pack_start(btn, False, False, 0)
            self.running_box.show_all()
        except Exception as exc:
            shell_log("refresh_running failed: %r" % (exc,))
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
            if m:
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
            tip = "الصوت صامت (%d%%)، اضغط لفتح الخلاط" % percent
        else:
            self._volume_label.set_text("%d%%" % percent)
            tip = "الصوت %d%%، اضغط لفتح الخلاط" % percent
        if self._volume_btn is not None:
            self._volume_btn.set_tooltip_text(tip)
    def tick(self):
        self._refresh_volume()
        now = datetime.datetime.now()
        days = ["الاثنين", "الثلاثاء", "الأربعاء", "الخميس",
                "الجمعة", "السبت", "الأحد"]
        if self.clock is not None:
            self.clock.set_text("%02d:%02d\n%s %d" % (
                now.hour, now.minute, days[now.weekday()], now.day))
        return True
    def _shape_rounded(self, panel, w, h, radius=18):
        # Clear any X shape: shaped RGBA corners rendered black
        # without a compositor. The opaque Cairo backdrop crop
        # fills the rectangle, so rounded card corners show the
        # exact wallpaper with no black and no shadow.
        try:
            gdk_win = panel.get_window()
            if gdk_win is not None:
                gdk_win.shape_combine_region(None, 0, 0)
            panel.shape_combine_region(None)
        except Exception:
            pass
    def _animate_panel(self, panel, w, h, final_y, final_x=None):
        # Windows-style open: rise 24px with cubic ease-out and
        # fade over ~220ms. Shape first so no black corner is
        # visible at any animation frame.
        # Black corners root, measured on rig: X shape is not
        # honoured by this X server, so shaped corners still
        # rendered black. Paint the window itself with the exact
        # wallpaper crop behind the card (same trick as the icon
        # column); the rounded card sits inside it and corners
        # show wallpaper, not black.
        if not getattr(panel, "_mudif_card_wrapped", False):
            panel._mudif_card_wrapped = True
            child = panel.get_child()
            if child is not None:
                panel.remove(child)
                card = Gtk.Box(orientation=Gtk.Orientation.VERTICAL)
                card.get_style_context().add_class("panel")
                card.pack_start(child, True, True, 0)
                panel.add(card)
            panel.get_style_context().remove_class("panel")
        x0 = (self.W - w) // 2 if final_x is None else final_x
        self._capture_root()
        self._paint_backdrop(panel, x0, final_y + 24)
        # Size, position and shape BEFORE mapping: mapping first
        # flashed one black unshaped frame on the owner phone
        # when pressing start (2026-12-20).
        x = (self.W - w) // 2 if final_x is None else final_x
        panel.set_default_size(w, h)
        panel.resize(w, h)
        panel.move(x, final_y + 24)
        self._shape_rounded(panel, w, h)
        panel.set_opacity(1.0)
        panel.show_all()
        panel.resize(w, h)
        panel.move(x, final_y + 24)
        self._shape_rounded(panel, w, h)
        panel.present()
        # Re-shape on every allocation: resize/map can reset the
        # X shape and leave one black corner triangle.
        if not getattr(panel, "_mudif_shape_hooked", False):
            panel._mudif_shape_hooked = True
            panel.connect("size-allocate",
                          lambda _w, a: self._shape_rounded(panel, a.width, a.height))
        state = {"step": 0}
        def frame():
            state["step"] += 1
            t = min(1.0, state["step"] / 14.0)
            ease = 1 - (1 - t) ** 3
            try:
                y = int(final_y + 24 * (1 - ease))
                self._paint_backdrop(panel, x, y)
                panel.set_opacity(1.0)
                panel.move(x, y)
            except Exception as exc:
                shell_log("panel animation failed: %r" % (exc,))
                self._paint_backdrop(panel, x, final_y)
                panel.move(x, final_y); panel.present()
                return False
            if t >= 1.0:
                self._paint_backdrop(panel, x, final_y)
                panel.move(x, final_y)
                self._shape_rounded(panel, w, h)
                panel.present()
            return t < 1.0
        GLib.timeout_add(16, frame)
    def _animate_close(self, panel, done):
        # Reverse of open: sink 18px and fade over ~140ms, then
        # destroy. done() clears the owner's reference at once so
        # a fast re-tap opens a fresh panel instead of fighting
        # the closing one.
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
                self._paint_backdrop(panel, x, yy)
                panel.set_opacity(1.0)
                panel.move(x, yy)
            except Exception:
                panel.destroy()
                return False
            if t >= 1.0:
                panel.destroy()
                return False
            return True
        GLib.timeout_add(16, frame)
        # Never leave an invisible dock panel intercepting drags.
        GLib.timeout_add(400, lambda: panel.destroy() or False)

    def close_calendar(self, animated=False):
        if self.calendar_panel is not None:
            panel = self.calendar_panel
            if animated:
                self._animate_close(
                    panel, lambda: setattr(self, "calendar_panel", None))
            else:
                panel.destroy()
                self.calendar_panel = None
    def toggle_calendar(self):
        if self.calendar_panel is not None:
            self.close_calendar(animated=True)
            return
        self.close_start()
        self.close_search()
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
            now = datetime.datetime.now()
            total = now.year * 12 + (now.month - 1) + self._cal_offset
            year, month = total // 12, total % 12 + 1
            big = Gtk.Label(label="%02d:%02d" % (now.hour, now.minute))
            big.get_style_context().add_class("title")
            big.set_xalign(0.5)
            lay.pack_start(big, False, False, 0)
            full = Gtk.Label(label="%s %d %s %d" % (
                days[now.weekday()], now.day, months[now.month - 1],
                now.year))
            full.get_style_context().add_class("clock")
            full.set_xalign(0.5)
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
            mt.set_ellipsize(3)  # Pango.EllipsizeMode.END
            nav.pack_start(mt, True, True, 0)
            next_b = Gtk.Button(label="›")
            next_b.get_style_context().add_class("cal-nav")
            next_b.set_size_request(36, 32)
            next_b.connect("clicked", lambda _b: go(-1))
            nav.pack_start(next_b, False, False, 0)
            # اليوم always reserves its slot (disabled on the
            # current month): appearing only after a month change
            # squeezed the nav row and clipped its label.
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
                    if day == now.day and month == now.month \
                            and year == now.year:
                        lab.get_style_context().add_class("cal-today")
                    grid.attach(lab, c, r + 1, 1, 1)
            lay.pack_start(grid, False, False, 0)
            lay.show_all()
        render()
        w = min(350, self.W - 24)
        # Tall enough for a six-week month plus the nav row, so
        # the last week / اليوم row is never clipped at the
        # panel bottom.
        h = min(430, max(340, self.H - 116))
        panel.set_gravity(Gdk.Gravity.STATIC)
        panel.set_resizable(False)
        panel.set_size_request(w, h)
        self.calendar_panel = panel
        self._animate_panel(panel, w, h, max(4, self.H - 116 - h),
                            final_x=max(4, self.W - w - 12))

    def close_search(self, animated=False):
        if self.search_panel is not None:
            panel = self.search_panel
            if animated:
                self._animate_close(
                    panel, lambda: setattr(self, "search_panel", None))
            else:
                panel.destroy()
                self.search_panel = None

    def toggle_search(self):
        if self.search_panel is not None:
            self.close_search(animated=True)
            return
        self.close_start()
        self.close_calendar()
        panel = self.window(dock=True)
        panel.get_style_context().add_class("panel")
        lay = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8)
        lay.set_direction(Gtk.TextDirection.LTR)
        for setter, value in ((lay.set_margin_start, 16),
                              (lay.set_margin_end, 16),
                              (lay.set_margin_top, 14),
                              (lay.set_margin_bottom, 12)):
            setter(value)
        # p216: the GtkEntry placeholder did not render on the
        # rig (focused RTL entry, empty box), so the search
        # purpose is a real visible label, not placeholder-only.
        search_title = Gtk.Label(label="ابحث في البرامج المثبتة")
        search_title.get_style_context().add_class("title")
        search_title.set_direction(Gtk.TextDirection.RTL)
        search_title.set_xalign(0.0)
        lay.pack_start(search_title, False, False, 0)
        entry = Gtk.Entry()
        entry.set_direction(Gtk.TextDirection.RTL)
        entry.get_style_context().add_class("search-entry")
        entry.set_placeholder_text("اكتب اسم البرنامج...")
        entry.set_size_request(-1, 40)
        lay.pack_start(entry, False, False, 0)
        results = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=2)
        scroll = Gtk.ScrolledWindow()
        scroll.set_policy(Gtk.PolicyType.NEVER, Gtk.PolicyType.AUTOMATIC)
        scroll.set_kinetic_scrolling(False)
        scroll.set_capture_button_press(False)
        scroll.add(results)
        lay.pack_start(scroll, True, True, 0)
        hint = Gtk.Label(label="Enter للتشغيل  •  Esc للإغلاق")
        hint.get_style_context().add_class("clock")
        lay.pack_start(hint, False, False, 0)
        panel.add(lay)
        shown = []
        def refill(_entry=None):
            for child in list(results.get_children()):
                results.remove(child)
            needle = entry.get_text().strip().lower()
            shown.clear()
            for a in self.apps:
                hay = (a["name"] + " " + a["id"]).lower()
                if needle and needle not in hay:
                    continue
                shown.append(a)
                if len(shown) >= 8:
                    break
            if not shown:
                lab = Gtk.Label(label="لا توجد نتائج")
                lab.get_style_context().add_class("title")
                results.pack_start(lab, False, False, 0)
            for a in shown:
                row = Gtk.Button()
                row.set_relief(Gtk.ReliefStyle.NONE)
                row.get_style_context().add_class("search-row")
                box = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=10)
                box.set_direction(Gtk.TextDirection.LTR)
                pix = icon_pixbuf(a, 28)
                if pix is not None:
                    box.pack_start(Gtk.Image.new_from_pixbuf(pix), False, False, 0)
                lab = Gtk.Label(label=a["name"])
                lab.get_style_context().add_class("title")
                lab.set_xalign(0)
                box.pack_start(lab, True, True, 0)
                row.add(box)
                def clicked(_b, a=a):
                    self.close_search()
                    launch(a)
                row.connect("clicked", clicked)
                results.pack_start(row, False, False, 0)
            results.show_all()
        def activate(_entry):
            if shown:
                app = shown[0]
                self.close_search()
                launch(app)
        def key_press(_w, event):
            if event.keyval == Gdk.KEY_Escape:
                self.close_search()
                return True
            return False
        entry.connect("changed", refill)
        entry.connect("activate", activate)
        panel.connect("key-press-event", key_press)
        refill()
        w = min(520, self.W - 24)
        h = min(430, max(300, self.H - 130))
        self.search_panel = panel
        self._animate_panel(panel, w, h, max(4, self.H - 116 - h))
        entry.grab_focus()

    def request_bluetooth(self):
        # Guest cannot reach Android Bluetooth. Write one request
        # into the shared /tmp bind; ViewerOverlay polls it and
        # opens the real native Bluetooth menu (scan/pair/connect).
        self.close_start()
        self.close_search()
        try:
            with open("/tmp/mudif-bluetooth.request", "w") as f:
                f.write("open\n")
        except OSError:
            pass

    def close_start(self, animated=False):
        # Any launch (column, pinned, search, tray, grid) closes
        # the start menu; p206 rig: column Files opened BEHIND a
        # still-open menu. Toggle-close animates; launches close
        # at once so the program is never behind the card.
        if self.start is not None:
            panel = self.start
            if animated:
                self._animate_close(
                    panel, lambda: setattr(self, "start", None))
            else:
                panel.destroy()
                self.start = None
    def toggle_start(self):
        try:
            self._toggle_start_impl()
        except Exception as exc:
            import traceback
            shell_log("toggle_start failed: %r\n%s" % (
                exc, traceback.format_exc()))
            self.start = None
            self._fallback_start()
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
        h = min(520, max(320, self.H - 112))
        self.start = panel
        self._animate_panel(panel, w, h, max(8, (self.H - h) // 2))
    def _toggle_start_impl(self):
        if self.start is not None:
            self.close_start(animated=True)
            return
        self.close_calendar()
        self.close_search()
        panel = self.window(dock=True)
        panel.get_style_context().add_class("panel")
        lay = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=6)
        lay.set_direction(Gtk.TextDirection.LTR)
        lay.set_margin_start(16)
        lay.set_margin_end(16)
        lay.set_margin_top(10)
        lay.set_margin_bottom(8)
        search = Gtk.Button(label="⌕   ابحث في التطبيقات والملفات والإعدادات")
        search.get_style_context().add_class("search")
        search.set_size_request(-1, 30)
        def do_search(_b):
            if not drag["moved"]:
                self.toggle_search()
        search.connect("clicked", do_search)
        lay.pack_start(search, False, False, 0)
        # Windows layout: Pinned header with an All apps button
        # that slides to the full alphabetical list (owner
        # 2026-12-20: all apps, organised, like Windows).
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
        grid = Gtk.Grid()
        grid.set_column_spacing(4)
        grid.set_row_spacing(4)
        grid.set_column_homogeneous(True)
        cols = 6 if self.W >= self.H else 4
        for i, a in enumerate(self.apps[:12]):
            grid.attach(cell(a, 24, dark=True, on_click=self.close_start,
                             should_click=lambda: not drag["moved"]),
                        i % cols, i // cols, 1, 1)
        lay.pack_start(grid, False, False, 0)
        title2 = Gtk.Label(label="موصى به")
        title2.get_style_context().add_class("title")
        title2.set_xalign(1.0)
        lay.pack_start(title2, False, False, 0)
        # Recommended as an equal grid so every label has the same
        # width and stays visible (p205: labels below scroll fold).
        row = Gtk.Grid()
        row.set_column_spacing(4)
        row.set_column_homogeneous(True)
        for i, a in enumerate(self.apps[12:16] or self.apps[:4]):
            row.attach(cell(a, 20, dark=True,
                            on_click=self.close_start,
                            should_click=lambda: not drag["moved"]), i, 0, 1, 1)
        lay.pack_start(row, False, False, 0)
        # Footer FIXED at panel bottom (p204 rig: it never showed,
        # the body preferred height pushed it out of the fixed
        # panel). Body scrolls, footer always visible: Mudif user
        # with the real penguin icon + power, Arabic labels.
        body = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=6)
        for child in list(lay.get_children()):
            lay.remove(child)
            body.pack_start(child, False, False, 0)
        scroll = Gtk.ScrolledWindow()
        scroll.set_policy(Gtk.PolicyType.NEVER, Gtk.PolicyType.AUTOMATIC)
        # p207 cold rig: grid cells inside this scroll never got
        # the tap (column/pinned outside it worked). Kinetic
        # scrolling captures touch button-press; disable it and
        # the capture so cells receive clicked like the column.
        scroll.set_kinetic_scrolling(False)
        scroll.set_capture_button_press(False)
        # Finger drag-scroll, done by hand: kinetic scrolling
        # ate the tap on this X server (p207), but with it off
        # the all-apps list could not be scrolled by finger at
        # all. A press that moves >8px scrolls the adjustment
        # and suppresses the row click on release; a still tap
        # still launches. Release keeps a short momentum glide.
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
                drag["vel"] = (event.y_root - drag["ly"]) / \
                    max(1, event.time - drag["t"])
            drag["ly"] = event.y_root
            drag["t"] = event.time
            scroll.get_vadjustment().set_value(drag["val"] - dy)
            return True
        def drag_release(_w, event):
            was_moved = drag["moved"]
            vel = drag["vel"]
            drag["y"] = None
            if was_moved:
                # Suppress only the click from this release. Leaving
                # moved=True ate the next real tap (dead first tap).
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
        # Three pages in one card with a slide transition:
        # home (pinned/recommended), all apps (full list grouped
        # by first letter, Windows style), account (footer user
        # button target: real settings/lock/sign-out actions).
        stack = Gtk.Stack()
        stack.set_transition_type(Gtk.StackTransitionType.SLIDE_LEFT_RIGHT)
        stack.set_transition_duration(220)
        # Non-homogeneous: the all-apps page natural width must
        # not stretch the home page and push its All-apps button
        # off the card (rig 2026-12-20: button invisible).
        stack.set_hhomogeneous(False)
        stack.set_vhomogeneous(False)
        stack.add_named(body, "home")
        all_body = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=0)
        all_head = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        all_head.set_direction(Gtk.TextDirection.LTR)
        back_btn = Gtk.Button(label="›  رجوع")
        back_btn.get_style_context().add_class("all-apps-btn")
        back_btn.connect("clicked",
                         lambda _b: (not drag["moved"]) and stack.set_visible_child_name("home"))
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
        acc_back.connect("clicked",
                         lambda _b: (not drag["moved"]) and stack.set_visible_child_name("home"))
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
        # Every account action is real: settings opens the Mudif
        # settings program, lock/sign-out go through lxqt-leave
        # when present. No dead footer button (owner 2026-12-20).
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
        all_btn.connect("clicked",
                        lambda _b: (not drag["moved"]) and stack.set_visible_child_name("all"))
        scroll.add(stack)
        # Dragging on group labels / empty list area scrolls too
        # (events the rows do not consume bubble to the viewport).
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
            # Real power dialog, not a dead close (owner footer
            # defect): lxqt-leave offers lock/logout/shutdown.
            self.close_start()
            launch({"exec": "command -v lxqt-leave >/dev/null "
                            "&& lxqt-leave || lxqt-config"})
        power.connect("clicked", power_clicked)
        foot.pack_start(power, False, False, 0)
        # Footer user is a real button opening the account page
        # (was a plain label: dead to taps, owner 2026-12-20).
        user_btn = Gtk.Button()
        user_btn.set_relief(Gtk.ReliefStyle.NONE)
        user_btn.get_style_context().add_class("all-apps-btn")
        user_box = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        user_box.set_direction(Gtk.TextDirection.LTR)
        user = Gtk.Label(label="مستخدم مضيف")
        user.get_style_context().add_class("title")
        user_box.pack_start(user, False, False, 0)
        logo = "/usr/share/icons/mudif-sample/mudif-app.png"
        if os.path.exists(logo):
            try:
                pix = circular_pixbuf(logo, 28)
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
        # Exact centred card: 560x520 landscape, fits portrait
        # with 16px side margins and 56px top/bottom reserve.
        w = min(560, max(300, self.W - 32))
        h = min(520, max(320, self.H - 112))
        panel.set_gravity(Gdk.Gravity.STATIC)
        panel.set_resizable(False)
        panel.set_size_request(w, h)
        self.start = panel
        self._animate_panel(panel, w, h, max(8, (self.H - h) // 2))

_lock_file = None
def main():
    # One shell only: a second supervisor launch must exit at
    # once instead of stacking duplicate column/bar windows that
    # flicker against each other.
    global _lock_file
    _lock_file = open("/tmp/mudif-shell.lock", "w")
    try:
        fcntl.flock(_lock_file, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        return
    provider = Gtk.CssProvider()
    provider.load_from_data(CSS)
    Gtk.StyleContext.add_provider_for_screen(
        Gdk.Screen.get_default(), provider,
        Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)
    shell = Shell()
    Gtk.main()

if __name__ == "__main__":
    main()
