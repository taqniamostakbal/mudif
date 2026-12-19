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
import os, re, subprocess, sys, glob, datetime
import gi
gi.require_version("Gtk", "3.0")
gi.require_version("Gdk", "3.0")
from gi.repository import Gtk, Gdk, GLib, GdkPixbuf
import cairo

PURPLE = "#593BFE"
PREFER = ["firefox-esr", "firefox", "chromium", "libreoffice-writer",
          "libreoffice-startcenter", "vlc", "pcmanfm-qt", "qterminal",
          "galculator", "okular", "geany"]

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
.cell-dark { color: #1E1B3A; font-size: 11px; font-weight: bold; }
.title { color: #1E1B3A; font-size: 14px; font-weight: bold; }
.clock { font-size: 11px; color: #1E1B3A; }
.lang { font-size: 12px; color: #1E1B3A; }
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
    apps.sort(key=lambda a: (PREFER.index(a["id"]) if a["id"] in PREFER else 99,
                             a["name"]))
    return apps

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
    env.setdefault("XDG_RUNTIME_DIR", "/run/user/0")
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
    box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=1)
    pix = icon_pixbuf(a, icon_px)
    img = Gtk.Image.new_from_pixbuf(pix) if pix is not None else Gtk.Image()
    img.set_size_request(icon_px, icon_px)
    box.pack_start(img, False, False, 0)
    lab = Gtk.Label(label=a["name"])
    lab.set_line_wrap(False)
    lab.set_ellipsize(3)  # Pango.EllipsizeMode.END
    lab.set_max_width_chars(15)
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
        self.column = None
        self.bar = None
        self.clock = None
        self.W, self.H = self.geometry()
        self.build_column()
        self.build_taskbar()
        GLib.timeout_add_seconds(20, self.tick)
        self.tick()
        GLib.timeout_add(1000, self._check_geometry)
    def geometry(self):
        disp = Gdk.Display.get_default()
        mon = disp.get_primary_monitor() or disp.get_monitor(0)
        g = mon.get_geometry()
        return g.width, g.height
    def _check_geometry(self):
        w, h = self.geometry()
        if (w, h) != (self.W, self.H):
            self.W, self.H = w, h
            if self.start is not None:
                self.start.destroy()
                self.start = None
            for win in (self.column, self.bar):
                if win is not None:
                    win.destroy()
            self.build_column()
            self.build_taskbar()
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
            box.pack_start(cell(a, 34), False, False, 0)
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
                launch(a)
                b.get_style_context().add_class("running")
            b.connect("clicked", clicked)
            center.pack_start(b, False, False, 0)
        search = Gtk.Button(label="⌕  ابحث هنا")
        search.get_style_context().add_class("search")
        search.set_size_request(110 if self.W >= 700 else 76, 32)
        search.connect("clicked",
                       lambda _b: launch({"exec": "lxqt-runner"}))
        center.pack_start(search, False, False, 0)
        lay.pack_start(center, True, False, 0)
        self.clock = Gtk.Label()
        self.clock.get_style_context().add_class("clock")
        self.clock.set_justify(Gtk.Justification.CENTER)
        lay.pack_end(self.clock, False, False, 0)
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
    def toggle_start(self):
        if self.start is not None:
            self.start.destroy()
            self.start = None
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
            launch({"exec": "lxqt-runner"})
            self.toggle_start()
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
            grid.attach(cell(a, 20, dark=True, on_click=self.toggle_start),
                        i % cols, i // cols, 1, 1)
        lay.pack_start(grid, False, False, 0)
        title2 = Gtk.Label(label="موصى به")
        title2.get_style_context().add_class("title")
        title2.set_xalign(1.0)
        lay.pack_start(title2, False, False, 0)
        row = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=4)
        for a in (self.apps[12:16] or self.apps[:4]):
            row.pack_start(cell(a, 16, dark=True,
                                on_click=self.toggle_start), False, False, 0)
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
        scroll.add(body)
        lay.pack_start(scroll, True, True, 0)
        lay.pack_start(Gtk.Separator(
            orientation=Gtk.Orientation.HORIZONTAL), False, False, 0)
        foot = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        foot.set_direction(Gtk.TextDirection.LTR)
        power = Gtk.Button(label="⏻  طاقة")
        power.set_relief(Gtk.ReliefStyle.NONE)
        power.get_style_context().add_class("title")
        power.connect("clicked", lambda _b: self.toggle_start())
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
        # Fixed height above taskbar (48) + pill (~52): preferred
        # size underestimated the panel and the footer hid behind
        # the pill on p203 rig. Footer is last in lay, always in.
        h = min(440, max(280, self.H - 140))
        panel.set_gravity(Gdk.Gravity.STATIC)
        panel.set_resizable(False)
        panel.set_size_request(w, h)
        panel.show_all()
        panel.resize(w, h)
        panel.move((self.W - w) // 2, max(4, self.H - 132 - h))
        panel.present()
        self.start = panel

def main():
    provider = Gtk.CssProvider()
    provider.load_from_data(CSS)
    Gtk.StyleContext.add_provider_for_screen(
        Gdk.Screen.get_default(), provider,
        Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)
    shell = Shell()
    Gtk.main()

if __name__ == "__main__":
    main()
