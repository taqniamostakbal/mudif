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
window { background: transparent; }
.col-label { color: white; font-size: 11px; font-weight: bold;
  text-shadow: 0 1px 3px rgba(0,0,0,0.85); }
.bar { background: rgba(255,255,255,0.97);
  border-top: 1px solid #E2E0F5; }
.bar button { background: transparent; border: none; box-shadow: none;
  padding: 2px; }
.bar button:hover { background: rgba(89,59,254,0.10); }
.bar button.running { border-bottom: 3px solid #593BFE;
  background: rgba(89,59,254,0.12); }
.search { background: #F1F0FA; border: 1px solid #E2E0F5;
  border-radius: 14px; color: #475569; padding: 4px 14px; }
.panel { background: rgba(255,255,255,0.98);
  border: 1px solid #E2E0F5; border-radius: 16px; }
.cell-dark { color: #1E1B3A; font-size: 10px; font-weight: bold; }
.cell { background: transparent; border: none; box-shadow: none;
  padding: 2px; min-height: 0; min-width: 0; }
.cell:hover { background: rgba(89,59,254,0.08); border-radius: 10px; }
.title { color: #1E1B3A; font-size: 14px; font-weight: bold; }
.clock { font-size: 11px; color: #1E1B3A; }
.lang { font-size: 12px; color: #1E1B3A; }
.search-entry { background: #F1F0FA; border: 2px solid #593BFE;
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
            "icon": d.get("Icon", ""), "exec": exe}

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

def launch(a):
    env = dict(os.environ)
    env.setdefault("DISPLAY", ":6")
    env["HOME"] = "/root"
    env["XDG_RUNTIME_DIR"] = "/run/user/0"
    if "DBUS_SESSION_BUS_ADDRESS" not in env and \
            os.path.exists("/run/user/0/bus"):
        env["DBUS_SESSION_BUS_ADDRESS"] = "unix:path=/run/user/0/bus"
    try:
        subprocess.Popen(a["exec"], shell=True, env=env,
                         stdout=open("/tmp/mudif-shell.log", "ab"),
                         stderr=subprocess.STDOUT,
                         start_new_session=True)
    except Exception:
        pass

def cell(a, icon_px, dark=False, on_click=None):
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
        self.column = None
        self.bar = None
        self.clock = None
        self._pending_geometry = None
        self._pending_count = 0
        self.W, self.H = self.geometry()
        self.build_column()
        self.build_taskbar()
        GLib.timeout_add_seconds(20, self.tick)
        self.tick()
        GLib.timeout_add(1000, self._check_geometry)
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
            if self.bar is not None:
                self.bar.resize(self.W, 48)
                self.bar.move(0, self.H - 48)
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
        screen = win.get_screen()
        visual = screen.get_rgba_visual()
        if visual is not None:
            win.set_visual(visual)
        return win
    def build_column(self):
        col = self.window(dock=True)
        col.set_accept_focus(False)
        box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=2)
        max_items = max(0, (self.H - 120) // 64)
        for a in self.apps[:max_items]:
            box.pack_start(cell(a, 34, on_click=self.close_start), False, False, 0)
        col.add(box)
        # No compositor in guest X11: RGBA renders black. Paint
        # the column with the exact wallpaper crop behind it.
        wp = "/usr/share/backgrounds/mudif-wallpaper-green.png"
        if os.path.exists(wp):
            prov = Gtk.CssProvider()
            prov.load_from_data(
                ("window { background-image: url('file://%s');"
                 " background-size: %dpx %dpx;"
                 " background-position: -%dpx 0px; }"
                 % (wp, self.W, self.H, self.W - 96)).encode())
            col.get_style_context().add_provider(
                prov, Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION + 1)
        col.set_gravity(Gdk.Gravity.STATIC)
        col.set_resizable(False)
        col.set_size_request(92, self.H - 52)
        col.show_all()
        col.resize(92, self.H - 52)
        col.move(self.W - 96, 0)
        col.present()
        self.column = col
    def _shape_column(self, win, _alloc):
        # No compositor in the guest X11: an RGBA window renders
        # black. Shape the column to its cells so the wallpaper
        # shows between icons, real transparency via X shape.
        try:
            region = cairo.Region()
            for child in self._col_box.get_children():
                a = child.get_allocation()
                if a.width > 1 and a.height > 1:
                    region.union(cairo.RectangleInt(a.x, a.y,
                                                    a.width, a.height))
            if not region.is_empty():
                win.shape_combine_region(region)
        except Exception:
            pass
    def build_taskbar(self):
        bar = self.window(dock=True)
        bar.get_style_context().add_class("bar")
        lay = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=2)
        lay.set_direction(Gtk.TextDirection.LTR)
        lay.set_margin_start(10)
        lay.set_margin_end(10)
        lang = Gtk.Label(label="عربي")
        lang.get_style_context().add_class("lang")
        lay.pack_start(lang, False, False, 0)
        center = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=2)
        center.set_direction(Gtk.TextDirection.LTR)
        start_btn = Gtk.Button()
        start_btn.set_relief(Gtk.ReliefStyle.NONE)
        # Real Mudif app icon (penguin), staged by LxqtLook p205.
        # launcher.png is only an M glyph sample icon.
        logo = "/usr/share/icons/mudif-sample/mudif-app.png"
        if os.path.exists(logo):
            try:
                pix = GdkPixbuf.Pixbuf.new_from_file_at_size(logo, 30, 30)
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
        start_btn.set_size_request(40, 40)
        start_btn.connect("clicked", lambda _b: self.toggle_start())
        center.pack_start(start_btn, False, False, 0)
        for a in self.apps[:5 if self.W >= self.H else 3]:
            b = Gtk.Button()
            b.set_relief(Gtk.ReliefStyle.NONE)
            pix = icon_pixbuf(a, 28)
            if pix is not None:
                b.set_image(Gtk.Image.new_from_pixbuf(pix))
            b.set_size_request(40, 40)
            b.set_tooltip_text(a["name"])
            def clicked(_b, a=a, b=b):
                self.close_start()
                launch(a)
                b.get_style_context().add_class("running")
            b.connect("clicked", clicked)
            center.pack_start(b, False, False, 0)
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
                  "multimedia-volume-control"), "الصوت", "pavucontrol-qt"),
                (("battery-full", "battery-good", "battery"), "البطارية", "lxqt-config")):
            pix = None
            for n in names:
                try:
                    pix = theme.load_icon(n, 16, 0)
                    break
                except Exception:
                    continue
            if pix is None:
                continue
            b = Gtk.Button()
            b.set_relief(Gtk.ReliefStyle.NONE)
            b.get_style_context().add_class("tray-btn")
            img = Gtk.Image.new_from_pixbuf(pix)
            img.set_halign(Gtk.Align.CENTER)
            img.set_valign(Gtk.Align.CENTER)
            b.set_image(img)
            # p216: finger-size tray target with the glyph centred
            # in it; the natural 22px button made bluetooth a
            # hit-or-miss tap beside the glyph.
            b.set_size_request(36, 36)
            b.set_tooltip_text(tip)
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
        right.pack_start(self.clock, False, False, 0)
        lay.pack_end(right, False, False, 0)
        bar.add(lay)
        bar.set_gravity(Gdk.Gravity.STATIC)
        bar.set_resizable(False)
        bar.set_size_request(self.W, 48)
        bar.show_all()
        bar.resize(self.W, 48)
        bar.move(0, self.H - 48)
        self.bar = bar
    def tick(self):
        now = datetime.datetime.now()
        days = ["الاثنين", "الثلاثاء", "الأربعاء", "الخميس",
                "الجمعة", "السبت", "الأحد"]
        if self.clock is not None:
            self.clock.set_text("%02d:%02d\n%s %d" % (
                now.hour, now.minute, days[now.weekday()], now.day))
        return True
    def _animate_panel(self, panel, w, h, final_y):
        # Professional rise+fade: start 18px low and transparent,
        # settle above the taskbar/pill in ~180ms. No compositor
        # needed; Gtk opacity + move are real X11 operations.
        panel.set_opacity(0.0)
        panel.show_all()
        panel.resize(w, h)
        x = (self.W - w) // 2
        panel.move(x, final_y + 18)
        panel.present()
        state = {"step": 0}
        def frame():
            state["step"] += 1
            t = min(1.0, state["step"] / 9.0)
            ease = 1 - (1 - t) * (1 - t)
            try:
                panel.set_opacity(ease)
                panel.move(x, int(final_y + 18 * (1 - ease)))
            except Exception:
                return False
            return t < 1.0
        GLib.timeout_add(20, frame)

    def close_search(self):
        if self.search_panel is not None:
            self.search_panel.destroy()
            self.search_panel = None

    def toggle_search(self):
        if self.search_panel is not None:
            self.close_search()
            return
        self.close_start()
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

    def close_start(self):
        # Any launch (column, pinned, search, tray, grid) closes
        # the start menu; p206 rig: column Files opened BEHIND a
        # still-open menu.
        if self.start is not None:
            self.start.destroy()
            self.start = None
    def toggle_start(self):
        if self.start is not None:
            self.close_start()
            return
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
            self.toggle_search()
        search.connect("clicked", do_search)
        lay.pack_start(search, False, False, 0)
        title = Gtk.Label(label="مثبتة")
        title.get_style_context().add_class("title")
        title.set_xalign(1.0)
        lay.pack_start(title, False, False, 0)
        grid = Gtk.Grid()
        grid.set_column_spacing(4)
        grid.set_row_spacing(4)
        grid.set_column_homogeneous(True)
        cols = 6 if self.W >= self.H else 4
        for i, a in enumerate(self.apps[:12]):
            grid.attach(cell(a, 24, dark=True, on_click=self.close_start),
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
                            on_click=self.close_start), i, 0, 1, 1)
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
        scroll.add(body)
        lay.pack_start(scroll, True, True, 0)
        lay.pack_start(Gtk.Separator(
            orientation=Gtk.Orientation.HORIZONTAL), False, False, 0)
        foot = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        foot.set_direction(Gtk.TextDirection.LTR)
        power = Gtk.Button(label="⏻  طاقة")
        power.set_relief(Gtk.ReliefStyle.NONE)
        power.get_style_context().add_class("title")
        power.connect("clicked", lambda _b: self.close_start())
        foot.pack_start(power, False, False, 0)
        user_box = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        user_box.set_direction(Gtk.TextDirection.LTR)
        user = Gtk.Label(label="مستخدم مضيف")
        user.get_style_context().add_class("title")
        user_box.pack_start(user, False, False, 0)
        logo = "/usr/share/icons/mudif-sample/mudif-app.png"
        if os.path.exists(logo):
            try:
                pix = GdkPixbuf.Pixbuf.new_from_file_at_size(logo, 26, 26)
                user_box.pack_start(Gtk.Image.new_from_pixbuf(pix),
                                    False, False, 0)
            except Exception:
                pass
        foot.pack_end(user_box, False, False, 0)
        foot.set_size_request(-1, 36)
        lay.pack_start(foot, False, False, 0)
        panel.add(lay)
        w = min(560, self.W - 24)
        # Panel sits above taskbar (48) + pill (~52) and is tall
        # enough that pinned + recommended labels fit without
        # scrolling in landscape (p205 fold defect).
        h = min(470, max(300, self.H - 120))
        panel.set_gravity(Gdk.Gravity.STATIC)
        panel.set_resizable(False)
        panel.set_size_request(w, h)
        self.start = panel
        self._animate_panel(panel, w, h, max(4, self.H - 116 - h))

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
