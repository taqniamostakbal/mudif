#!/usr/bin/env python3
# Mudif Explorer: real Windows-style file manager for the guest.
# Real files, real disk numbers, real Gtk theme icons. No layer,
# no composed icons, no pcmanfm red root bar.
import datetime, json, mimetypes, os, re, shlex, shutil, stat, subprocess, sys
import tarfile, time, zipfile
from pathlib import Path
import gi
gi.require_version("Gtk", "3.0")
from gi.repository import Gtk, Gdk, GdkPixbuf, Gio, GLib, Pango

HOME = os.path.expanduser("~")
# Distinctive product name (owner 2026-12-21): never show the
# raw home folder name (fakehome/root) in the title or path.
APP_NAME = "مستكشف مضيف"

def display_path(path):
    if path == HOME:
        return "المنزل"
    if path and path.startswith(HOME + "/"):
        return "المنزل/" + path[len(HOME) + 1:]
    return path
TRASH_FILES = os.path.join(HOME, ".local/share/Trash/files")
TRASH_INFO = os.path.join(HOME, ".local/share/Trash/info")
CONFIG = os.path.join(HOME, ".config/mudif-explorer.json")
PROTECTED = {"/", "/bin", "/boot", "/dev", "/etc", "/lib", "/proc", "/sbin",
             "/sys", "/usr", "/usr/bin", "/usr/lib", "/usr/local/bin"}
def ltr(text):
    # Isolate LTR runs (sizes, dates, paths, drive letters) inside
    # Arabic sentences; without this Pango reorders them and the
    # Arabic reads garbled (owner photo 2026-12-21).
    return "\u2066" + str(text) + "\u2069"

DRIVES = [(f"نظام مضيف {ltr('(C:)')}", "/", "drive-harddisk"),
          (f"ملفاتي {ltr('(D:)')}", HOME, "drive-harddisk"),
          (f"المجلد المشترك {ltr('(E:)')}", "/mnt/mudif-shared", "drive-harddisk"),
          (f"تخزين أندرويد {ltr('(F:)')}", "/data", "drive-harddisk")]
PLACES = [("الأخيرة", "recent:", "document-open-recent"),
          ("المنزل", HOME, "user-home"),
          ("سطح المكتب", f"{HOME}/Desktop", "user-desktop"),
          ("الفيديو", f"{HOME}/Videos", "folder-videos"),
          ("الموسيقى", f"{HOME}/Music", "folder-music"),
          ("الصور", f"{HOME}/Pictures", "folder-pictures"),
          ("المستندات", f"{HOME}/Documents", "folder-documents"),
          ("التنزيلات", f"{HOME}/Downloads", "folder-download"),
          ("هذا الكمبيوتر", None, "computer"),
          ("المجلد المشترك", "/mnt/mudif-shared", "folder-remote"),
          ("سلة المهملات", TRASH_FILES, "user-trash")]

def human(n):
    n = float(n)
    for u in ("B", "KB", "MB", "GB", "TB"):
        if n < 1024 or u == "TB":
            return ltr(f"{int(n)} B" if u == "B" else f"{n:.1f} {u}")
        n /= 1024

def unique_dest(folder, name):
    dest = os.path.join(folder, name)
    if not os.path.lexists(dest):
        return dest
    stem, ext = os.path.splitext(name)
    i = 2
    while os.path.lexists(os.path.join(folder, f"{stem} ({i}){ext}")):
        i += 1
    return os.path.join(folder, f"{stem} ({i}){ext}")

def is_protected(path):
    p = os.path.realpath(path)
    roots = ("/bin", "/boot", "/dev", "/etc", "/lib", "/proc", "/sbin",
             "/sys", "/usr", "/var/lib/dpkg", "/opt/mudif-engine")
    return p in PROTECTED or any(p == r or p.startswith(r + "/") for r in roots)

class Explorer(Gtk.Window):
    def __init__(self, start=None):
        super().__init__(title=APP_NAME)
        self._active_menu = None
        self._menu_signal_sent = False
        self._menu_signal_pending = None
        self._menu_signal_source = None
        self._press = None
        self.set_resizable(True)
        # Default size must fit the real work area: a fixed
        # 1180x700 on a smaller viewer made openbox place /
        # maximize the window against a size it could never
        # show, leaving dead width after maximize (audit p285).
        dw, dh = 1180, 700
        try:
            disp = Gdk.Display.get_default()
            mon = disp.get_primary_monitor() or disp.get_monitor(0)
            wa = mon.get_workarea()
            if wa.width > 0 and wa.height > 0:
                dw = min(dw, max(640, int(wa.width * 0.94)))
                dh = min(dh, max(420, int(wa.height * 0.94)))
        except Exception:
            pass
        self.set_default_size(dw, dh)
        self.connect("window-state-event", self._window_state)
        # Sample B: white client header, no blue WM titlebar.
        hb = Gtk.HeaderBar(title=APP_NAME, show_close_button=True)
        hb.set_decoration_layout(":minimize,maximize,close")
        self.set_titlebar(hb)
        self._header = hb
        self.theme = Gtk.IconTheme.get_default()
        self.history, self.hpos, self.current = [], -1, None
        self.clipboard_paths, self.clipboard_cut = [], False
        self.undo_stack = []
        self.view_mode = "icons"
        self.sort_key = "name"
        self.group_key = "none"
        self.show_hidden = False
        self.show_ext = True
        self.preview_on = False
        self.icon_size = 64
        self.deep_search = True
        self.state = self._load_state()
        os.makedirs(TRASH_FILES, exist_ok=True)
        os.makedirs(TRASH_INFO, exist_ok=True)
        self._css()
        self._build()
        self.connect("destroy", Gtk.main_quit)
        self.connect("key-press-event", self._keys)
        self.go(start if start and os.path.isdir(start) else None)
        self.show_all()
        # p291: open filling the screen; WM maximize left a dead
        # strip on the right in p290/p291 shots, so size directly
        # to the monitor geometry minus the 48px taskbar.
        try:
            disp = Gdk.Display.get_default()
            mon = disp.get_primary_monitor() or disp.get_monitor(0)
            geo = mon.get_geometry()
            self.move(geo.x, geo.y)
            self.resize(geo.width, geo.height - 48)
        except Exception:
            self.maximize()
        self._sync_toggles()

    # ---------- state ----------
    def _load_state(self):
        try:
            with open(CONFIG, encoding="utf-8") as f:
                d = json.load(f)
            recent = d.get("recent", []); pinned = d.get("pinned", [])
            return {"recent": [x for x in recent if isinstance(x, str)][:30]
                    if isinstance(recent, list) else [],
                    "pinned": [x for x in pinned if isinstance(x, str)]
                    if isinstance(pinned, list) else []}
        except Exception:
            return {"recent": [], "pinned": []}

    def _save_state(self):
        try:
            os.makedirs(os.path.dirname(CONFIG), exist_ok=True)
            with open(CONFIG, "w", encoding="utf-8") as f:
                json.dump(self.state, f, ensure_ascii=False)
        except OSError:
            pass

    def _css(self):
        Gtk.Settings.get_default().set_property("gtk-font-name", "Cairo 11")
        css = Gtk.CssProvider()
        css.load_from_data(b"""
        *{font-family:Cairo,sans-serif} label{padding-top:2px;padding-bottom:3px}
        window{background:#fff}
        .ribbon-tabs{background:#fff;border-bottom:1px solid #D6EBFF;padding:0 4px}
        .ribbon-tabs button.tab{background:transparent;border:none;box-shadow:none;border-radius:0;padding:7px 12px;color:#1E1B3A}
        .ribbon-tabs button.tab:hover{background:#EEF6FF}
        .ribbon-tabs button.tab-active{background:#EEF6FF;border-bottom:3px solid #0081FF;font-weight:bold}
        .ribbon-tabs button.tab-file{background:#0081FF;color:#fff;border:none;box-shadow:none;border-radius:0;padding:7px 14px;font-weight:bold}
        .ribbon-body{background:#fff;border-bottom:1px solid #D6EBFF;padding:2px 6px}
        .ribbon-group{padding:0 4px}
        .ribbon-caption{color:#64748B;font-size:10px}
        .ribbon-big{background:transparent;border:1px solid transparent;box-shadow:none;border-radius:10px;padding:2px 3px;min-width:40px}
        .ribbon-small{background:transparent;border:1px solid transparent;box-shadow:none;border-radius:6px;padding:2px 5px}
        .ribbon-big:hover,.ribbon-small:hover{background:#EEF6FF;border-color:#D6EBFF}
        .ribbon-big:active,.ribbon-small:active{background:#D6EBFF}
        .nav-bar button{background:transparent;border:none;box-shadow:none;border-radius:8px;padding:4px 7px}
        .nav-bar button:hover{background:#EEF6FF}
        .nav-bar entry{border:1px solid #D6EBFF;border-radius:6px;padding:3px 10px;box-shadow:none}
        .sidebar{background:#F7F7F7;border-right:1px solid #D6EBFF;padding:8px 4px}
        .side-btn{background:transparent;border:none;box-shadow:none;border-radius:6px;padding:5px 4px}
        .side-btn:hover{background:#EEF6FF}
        .side-active{background:#D6EBFF}
        .side-arrow{background:transparent;border:none;box-shadow:none;padding:5px 2px;color:#64748B}
        .side-head{color:#0081FF;font-weight:bold;padding:6px 10px 2px 10px}
        .tile{background:transparent;border:1px solid transparent;box-shadow:none;border-radius:8px;padding:8px 10px}
        .tile:hover{background:#EEF6FF;border-color:#D6EBFF}
        .tile-compact{padding:2px 10px}
        .section-head{font-size:14px;padding:4px 0}
        progressbar trough{min-height:12px;border-radius:2px;background:#E5E5E5}
        progressbar progress{min-height:12px;border-radius:2px;background:#0081FF}
        progressbar.full progress{background:#d32f2f}
        .status-bar{border-top:1px solid #D6EBFF;padding:2px 8px}
        .status{color:#444;padding:4px 6px}
        headerbar{background:#fff;color:#1b1b1b;border-bottom:1px solid #e5e5e5;box-shadow:none}
        headerbar button{background:transparent;border:none;box-shadow:none}
        """)
        Gtk.StyleContext.add_provider_for_screen(
            self.get_screen(), css, Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)

    def _icon(self, name, size):
        try:
            return Gtk.Image.new_from_pixbuf(self.theme.load_icon(name, size, 0))
        except Exception:
            return Gtk.Image.new_from_pixbuf(
                self.theme.load_icon("text-x-generic", size, 0))

    def _fit_label(self, lab, tooltip=True):
        # Long Arabic labels were clipped on the LEFT: the
        # label kept its natural width inside a fixed-width
        # box, and RTL text overflows toward the left, so the
        # end of the name vanished with no ellipsis. Give the
        # label the box width (hexpand) and ellipsize at the
        # logical end; the full name stays in the tooltip.
        lab.set_ellipsize(Pango.EllipsizeMode.END)
        lab.set_hexpand(True)
        lab.set_xalign(0)
        if tooltip and lab.get_text():
            lab.set_tooltip_text(lab.get_text())
        return lab

    def _window_state(self, _w, event):
        # Maximize must fill the work area (taskbar strut
        # excluded). If the WM left the maximized window
        # narrower than the work area, correct it once per
        # maximize transition instead of leaving dead space.
        try:
            if not (event.new_window_state
                    & Gdk.WindowState.MAXIMIZED):
                return False
            if not (event.changed_mask
                    & Gdk.WindowState.MAXIMIZED):
                return False
            def fill():
                try:
                    disp = Gdk.Display.get_default()
                    mon = disp.get_monitor_at_window(
                        self.get_window())
                    wa = mon.get_workarea()
                    alloc = self.get_allocation()
                    if wa.width - alloc.width > 8 or \
                            wa.height - alloc.height > 8:
                        self.move(wa.x, wa.y)
                        self.resize(wa.width, wa.height)
                except Exception:
                    pass
                return False
            # WM may apply its own size after the state event;
            # retry so the right-hand dead strip cannot survive.
            for delay in (0, 120, 350, 800):
                GLib.timeout_add(delay, fill)
        except Exception:
            pass
        return False

    def _btn(self, icon, label, cb, tip=None):
        b = Gtk.Button()
        box = Gtk.Box(spacing=5)
        box.pack_start(self._icon(icon, 18), False, False, 0)
        if label:
            lab = Gtk.Label(label=label)
            lab.set_ellipsize(Pango.EllipsizeMode.END)
            box.pack_start(lab, False, False, 0)
        b.add(box)
        b.set_tooltip_text(tip or label or icon)
        b.connect("clicked", lambda *_: cb())
        return b

    # ---------- Windows ribbon ----------
    def _ribbon_btn(self, icon, label, cb, big=False):
        b = Gtk.Button()
        b.get_style_context().add_class("ribbon-big" if big else "ribbon-small")
        box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL if big
                      else Gtk.Orientation.HORIZONTAL, spacing=3)
        box.set_halign(Gtk.Align.CENTER)
        img = self._icon(icon, 24 if big else 14)
        img.set_halign(Gtk.Align.CENTER)
        box.pack_start(img, False, False, 0)
        lab = Gtk.Label(label=label)
        lab.set_justify(Gtk.Justification.CENTER)
        # Plain label (p285 readable): wrap/ellipsize made Gtk
        # shrink Arabic ribbon labels to "..." or shred them
        # per-character (p287/p288 shots). The ribbon already
        # sits in a horizontal scroller, so natural width is
        # safe; tooltip carries the full name.
        box.pack_start(lab, False, False, 0)
        b.add(box)
        b.set_tooltip_text(label)
        b.connect("clicked", lambda *_: cb())
        return b

    def _ribbon_group(self, caption, rows):
        # rows: list of columns; each column list of (icon,label,cb,big)
        outer = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=2)
        outer.get_style_context().add_class("ribbon-group")
        body = Gtk.Box(spacing=2)
        body.set_valign(Gtk.Align.START)
        for col in rows:
            vb = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=1)
            for icon, label, cb, big in col:
                vb.pack_start(self._ribbon_btn(icon, label, cb, big),
                              False, False, 0)
            body.pack_start(vb, False, False, 0)
        outer.pack_start(body, True, True, 0)
        cap = Gtk.Label(label=caption)
        cap.get_style_context().add_class("ribbon-caption")
        outer.pack_start(cap, False, False, 0)
        return outer

    def _open_selected(self):
        for p in self._selected_paths()[:1]:
            self._open(p)

    def _open_with_selected(self):
        for p in self._selected_paths()[:1]:
            if os.path.isfile(p):
                self._open_with(p)

    def _unselect_all(self):
        self.iconview.unselect_all()
        self.tree.get_selection().unselect_all()

    def _invert_selection(self):
        if self.view_mode == "icons":
            sel = {tp.to_string() for tp in self.iconview.get_selected_items()}
            for i in range(len(self.store)):
                tp = Gtk.TreePath.new_from_indices([i])
                if tp.to_string() in sel:
                    self.iconview.unselect_path(tp)
                else:
                    self.iconview.select_path(tp)
        else:
            selection = self.tree.get_selection()
            _m, rows = selection.get_selected_rows()
            sel = {r.to_string() for r in rows}
            for i in range(len(self.store)):
                tp = Gtk.TreePath.new_from_indices([i])
                if tp.to_string() in sel:
                    selection.unselect_path(tp)
                else:
                    selection.select_path(tp)

    def _open_settings(self):
        for exe in ("lxqt-config", "gnome-control-center", "systemsettings"):
            if shutil.which(exe):
                subprocess.Popen([exe], stdout=subprocess.DEVNULL,
                                 stderr=subprocess.DEVNULL)
                return
        self.status.set_text("الإعدادات غير مثبتة في النظام")

    def _mail_selected(self):
        paths = self._selected_paths()
        uri = "mailto:?body=" + "%0A".join(
            Gio.File.new_for_path(p).get_uri() for p in paths)
        subprocess.Popen(["xdg-open", uri], stdout=subprocess.DEVNULL,
                         stderr=subprocess.DEVNULL)

    def _set_tab(self, tab):
        self.ribbon_tab = tab
        for c in self.ribbon_body.get_children():
            self.ribbon_body.remove(c)
        for name, btn in self.tab_btns.items():
            ctx = btn.get_style_context()
            ctx.remove_class("tab-active")
            if name == tab:
                ctx.add_class("tab-active")
        groups = []
        if tab == "ملف":
            groups = [("جديد", [[("window-new", "نافذة\nجديدة",
                                   self._new_window, True)],
                                  [("folder-new", "مجلد جديد",
                                    lambda: self._new_item(True), False),
                                   ("document-new", "ملف جديد",
                                    lambda: self._new_item(False), False)]]),
                      ("", [[("document-properties", "خصائص",
                              self._properties, True)],
                             [("window-close", "إغلاق النافذة",
                               self.destroy, False)]])]
        elif tab == "مشاركة":
            groups = [("إرسال", [[("document-send", "مشاركة",
                                    self._share, True)],
                                   [("mail-message-new", "بريد إلكتروني",
                                     self._mail_selected, False),
                                    ("document-print", "طباعة",
                                     self._print, False)]]),
                      ("", [[("package-x-generic", "ضغط ZIP",
                              self._compress, True)],
                             [("user-desktop", "إرسال لسطح المكتب",
                               self._send_desktop, False),
                              ("document-properties", "خصائص",
                               self._properties, False)]])]
        elif tab == "عرض":
            groups = [("اللوحات", [[("view-list-details", "لوحة\nالمعاينة",
                                      self._toggle_preview, True)],
                                     [("view-sort-ascending", "فرز",
                                       self._sort_menu, False),
                                      ("view-list", "تجميع",
                                       self._sort_menu, False)]]),
                      ("التخطيط", [[("view-grid", "أيقونات\nكبيرة",
                                      lambda: (self._set_view("icons"),
                                               self._set_icon_size(64)), True)],
                                     [("view-list", "قائمة",
                                       lambda: self._set_view("list"), False),
                                      ("view-list-details", "تفاصيل",
                                       lambda: self._set_view("details"),
                                       False)]]),
                      ("إظهار/إخفاء", [[("view-hidden", "المخفي",
                                          self._toggle_hidden, False),
                                         ("document-properties",
                                          "الامتدادات",
                                          self._toggle_ext, False)]])]
        elif tab in ("الكمبيوتر", "إدارة"):
            groups = [("الموضع", [[("document-properties", "خصائص",
                                     lambda: self._properties(
                                         self._selected_paths() or
                                         ([self.current] if self.current
                                          else ["/"])), True)],
                                    [("document-open", "فتح",
                                      self._open_selected, False),
                                     ("edit-rename", "إعادة تسمية",
                                      self._rename, False)]]),
                      ("الشبكة", [[("folder-remote", "ربط قرص\nشبكة",
                                     self._map_drive, True)],
                                    [("network-workgroup", "موقع شبكة",
                                      self._map_drive, False)]]),
                      ("النظام", [[("preferences-system", "فتح\nالإعدادات",
                                     self._open_settings, True)],
                                    [("computer", "خصائص النظام",
                                      lambda: self._properties(["/"]),
                                      False)]])]
        else:  # الرئيسية (Home ribbon groups)
            groups = [("الحافظة",
                       [[("edit-paste", "لصق", self._paste, True)],
                        [("edit-cut", "قص", lambda: self._clip(True), False),
                         ("edit-copy", "نسخ", lambda: self._clip(False),
                          False)],
                        [("edit-copy", "نسخ المسار", self._copy_path, False),
                         ("user-desktop", "اختصار لسطح المكتب",
                          self._send_desktop, False)]]),
                      ("تنظيم",
                       [[("edit-delete", "حذف", self._trash_selected, True)],
                        [("edit-rename", "إعادة\nتسمية", self._rename,
                          False)],
                        [("go-jump", "نقل إلى", lambda: self._clip(True),
                          False),
                         ("edit-copy", "نسخ إلى",
                          lambda: self._clip(False), False)]]),
                      ("جديد",
                       [[("folder-new", "مجلد\nجديد",
                          lambda: self._new_item(True), True)],
                        [("document-new", "عنصر جديد",
                          lambda: self._new_item(False), False),
                         ("starred", "تثبيت في الوصول السريع",
                          self._pin, False)]]),
                      ("فتح",
                       [[("document-properties", "خصائص",
                          self._properties, True)],
                        [("document-open", "فتح", self._open_selected,
                          False),
                         ("system-run", "فتح بـ",
                          self._open_with_selected, False)],
                        [("edit-undo", "تراجع", self._undo, False)]]),
                      ("التحديد",
                       [[("edit-select-all", "تحديد الكل",
                          self._select_all, False),
                         ("edit-clear", "إلغاء التحديد",
                          self._unselect_all, False),
                         ("object-flip-horizontal", "عكس التحديد",
                          self._invert_selection, False)]])]
        for caption, rows in groups:
            self.ribbon_body.pack_start(
                self._ribbon_group(caption, rows), False, False, 0)
            sep = Gtk.Separator(orientation=Gtk.Orientation.VERTICAL)
            self.ribbon_body.pack_start(sep, False, False, 0)
        if tab == "عرض":
            # Search filters live in the ribbon, not a stray row.
            self.ribbon_body.pack_start(self.filt, False, False, 6)
        self.ribbon_body.show_all()
        # First group must never start clipped on the left.
        def _ribbon_home():
            try:
                adj = self._ribbon_scroll.get_hadjustment()
                adj.set_value(adj.get_lower())
            except Exception:
                pass
            return False
        GLib.idle_add(_ribbon_home)

    def _build(self):
        self.set_direction(Gtk.TextDirection.LTR)
        root = Gtk.Box(orientation=Gtk.Orientation.VERTICAL)
        self.add(root)
        # Filter widgets are created once and packed into the
        # عرض ribbon; _matches_filters reads them.
        self.filt = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=4)
        self.type_filter = Gtk.ComboBoxText()
        for t in ("كل الأنواع", "مجلدات", "صور", "مستندات", "صوت", "فيديو", "أرشيف"):
            self.type_filter.append_text(t)
        self.type_filter.set_active(0)
        self.size_filter = Gtk.ComboBoxText()
        for t in ("كل الأحجام", "أكبر من 1 MB", "أكبر من 100 MB", "أصغر من 1 MB"):
            self.size_filter.append_text(t)
        self.size_filter.set_active(0)
        self.date_filter = Gtk.ComboBoxText()
        for t in ("كل التواريخ", "اليوم", "آخر 7 أيام", "آخر 30 يوم"):
            self.date_filter.append_text(t)
        self.date_filter.set_active(0)
        for c in (self.type_filter, self.size_filter, self.date_filter):
            c.connect("changed", lambda *_: self._render())
            self.filt.pack_start(c, False, False, 0)
        self.deep_btn = Gtk.CheckButton(label="بحث داخل المجلدات")
        self.deep_btn.set_active(True)
        self.deep_btn.connect("toggled", lambda b: setattr(
            self, "deep_search", b.get_active()) or self._render())
        self.filt.pack_start(self.deep_btn, False, False, 0)

        # Ribbon tabs: ملف filled,
        # then الرئيسية / مشاركة / عرض + contextual tab.
        tabs = Gtk.Box(spacing=0)
        tabs.get_style_context().add_class("ribbon-tabs")
        self.tab_btns = {}
        self.ribbon_tab = "الرئيسية"
        for name in ("ملف", "الرئيسية", "مشاركة", "عرض",
                     "الكمبيوتر"):
            btn = Gtk.Button(label=name)
            btn.get_style_context().add_class(
                "tab-file" if name == "ملف" else "tab")
            btn.connect("clicked", lambda _b, n=name: self._set_tab(n))
            self.tab_btns[name] = btn
            tabs.pack_start(btn, False, False, 0)
        root.pack_start(tabs, False, False, 0)
        self.ribbon_body = Gtk.Box(spacing=4)
        self.ribbon_body.get_style_context().add_class("ribbon-body")
        self.ribbon_body.set_size_request(-1, 104)
        # Scrollable ribbon: the groups' natural width exceeds a
        # 1280px screen; as a plain box it forced the whole window
        # wider than the display and the right side was clipped.
        ribbon_scroll = Gtk.ScrolledWindow()
        ribbon_scroll.set_policy(Gtk.PolicyType.AUTOMATIC,
                                 Gtk.PolicyType.NEVER)
        ribbon_scroll.set_propagate_natural_height(True)
        ribbon_scroll.add(self.ribbon_body)
        self._ribbon_scroll = ribbon_scroll
        root.pack_start(ribbon_scroll, False, False, 0)

        # Navigation bar: back / forward / up, address, search.
        bar = Gtk.Box(spacing=4)
        bar.get_style_context().add_class("nav-bar")
        bar.set_margin_top(6); bar.set_margin_bottom(6)
        bar.set_margin_start(8); bar.set_margin_end(8)
        self.back = self._btn("go-previous", "", self._back, "رجوع")
        self.fwd = self._btn("go-next", "", self._fwd, "تقدم")
        self.up = self._btn("go-up", "", self._up, "فوق")
        self.crumb = Gtk.Box(spacing=2)
        self.crumb.set_hexpand(False)
        self.addr = Gtk.Entry()
        self.addr.connect("activate", self._addr_go)
        self.search = Gtk.SearchEntry()
        self.search.set_placeholder_text("ابحث في: هذا الكمبيوتر")
        # 260px fixed + crumbs + address forced a minimum
        # window width wider than small viewers.
        self.search.set_size_request(170, -1)
        self.search.set_max_width_chars(24)
        self.search.connect("search-changed", lambda *_: self._render())
        for w in (self.back, self.fwd, self.up):
            bar.pack_start(w, False, False, 0)
        bar.pack_start(self.crumb, False, False, 0)
        bar.pack_start(self.addr, True, True, 0)
        bar.pack_start(self.search, False, False, 0)
        root.pack_start(bar, False, False, 0)

        # Sidebar LEFT, content, optional preview right (Windows).
        paned = Gtk.Paned(orientation=Gtk.Orientation.HORIZONTAL)
        self.side = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=1)
        self.side.get_style_context().add_class("sidebar")
        self.side.set_size_request(215, -1)
        self.pc_expanded = True
        right = Gtk.Paned(orientation=Gtk.Orientation.HORIZONTAL)
        self.store = Gtk.ListStore(GdkPixbuf.Pixbuf, str, str, str, str, str,
                                   float, float)
        self.iconview = Gtk.IconView(model=self.store)
        self.iconview.set_pixbuf_column(0); self.iconview.set_text_column(1)
        self.iconview.set_item_width(128)
        self.iconview.set_columns(-1)  # as many as fit width
        self.iconview.set_hexpand(True); self.iconview.set_vexpand(True)
        for cell in self.iconview.get_cells():
            if isinstance(cell, Gtk.CellRendererText):
                # Long Arabic file names: wrap inside the tile,
                # then ellipsize; never clip at the tile edge.
                cell.set_property("wrap-mode",
                                  Pango.WrapMode.WORD_CHAR)
                cell.set_property("wrap-width", 116)
                cell.set_property("ellipsize",
                                  Pango.EllipsizeMode.END)
                cell.set_property("alignment",
                                  Pango.Alignment.CENTER)
        self.iconview.set_column_spacing(10)
        self.iconview.set_row_spacing(14)
        self.iconview.set_selection_mode(Gtk.SelectionMode.MULTIPLE)
        self.iconview.connect("item-activated", self._icon_activated)
        self.iconview.connect("selection-changed", lambda *_: self._preview())
        self.iconview.connect("button-press-event", self._button_press)
        self.tree = Gtk.TreeView(model=self.store)
        self.tree.get_selection().set_mode(Gtk.SelectionMode.MULTIPLE)
        for title, col, pix in (("", 0, True), ("الاسم", 1, False),
                                ("الحجم", 3, False), ("التاريخ", 4, False),
                                ("النوع", 5, False)):
            c = Gtk.TreeViewColumn(title)
            if pix:
                r = Gtk.CellRendererPixbuf(); c.pack_start(r, False)
                c.add_attribute(r, "pixbuf", col)
            else:
                r = Gtk.CellRendererText(); c.pack_start(r, True)
                c.add_attribute(r, "text", col)
                r.set_property("ellipsize", Pango.EllipsizeMode.END)
                c.set_resizable(True); c.set_sort_column_id(col)
                if col == 1:  # name takes the spare width
                    c.set_expand(True); c.set_min_width(160)
            self.tree.append_column(c)
        self.tree.connect("row-activated", self._tree_activated)
        self.tree.get_selection().connect("changed", lambda *_: self._preview())
        self.tree.connect("button-press-event", self._button_press)
        self.tree.set_hexpand(True); self.tree.set_vexpand(True)
        for view in (self.iconview, self.tree):
            view.add_events(Gdk.EventMask.BUTTON_RELEASE_MASK
                            | Gdk.EventMask.POINTER_MOTION_MASK)
            view.connect("button-release-event",
                         self._button_release)
            view.connect("motion-notify-event", self._press_motion)
            try:
                gesture = Gtk.GestureLongPress.new(view)
                gesture.connect(
                    "pressed",
                    lambda _g, x, y, v=view:
                        self._long_press(v, x, y))
                # Keep the gesture alive with the view.
                view._mudif_long_press = gesture
            except Exception:
                pass
        for view in (self.iconview, self.tree):
            view.drag_source_set(Gdk.ModifierType.BUTTON1_MASK,
                                 [Gtk.TargetEntry.new("text/uri-list", 0, 0)],
                                 Gdk.DragAction.COPY | Gdk.DragAction.MOVE)
            view.connect("drag-data-get", self._drag_get)
            view.drag_dest_set(Gtk.DestDefaults.ALL,
                               [Gtk.TargetEntry.new("text/uri-list", 0, 0)],
                               Gdk.DragAction.COPY | Gdk.DragAction.MOVE)
            view.connect("drag-data-received", self._drag_received)
        self.scroll = Gtk.ScrolledWindow()
        self.scroll.set_hexpand(True); self.scroll.set_vexpand(True)
        self.scroll.set_policy(Gtk.PolicyType.AUTOMATIC,
                               Gtk.PolicyType.AUTOMATIC)
        self.this_pc_box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=4)
        self.this_pc_box.set_margin_top(6); self.this_pc_box.set_margin_start(16)
        self.this_pc_box.set_margin_end(16); self.this_pc_box.set_margin_bottom(6)
        self.this_pc_event = Gtk.EventBox()
        self.this_pc_event.add(self.this_pc_box)
        self.this_pc_event.set_hexpand(True)
        self.this_pc_event.set_vexpand(True)
        self.this_pc_box.set_hexpand(True)
        self.this_pc_event.add_events(
            Gdk.EventMask.BUTTON_PRESS_MASK
            | Gdk.EventMask.BUTTON_RELEASE_MASK
            | Gdk.EventMask.POINTER_MOTION_MASK)
        self.this_pc_event.connect(
            "button-press-event", self._this_pc_press)
        self.this_pc_event.connect(
            "button-release-event", self._button_release)
        self.this_pc_event.connect(
            "motion-notify-event", self._press_motion)
        right.pack1(self.scroll, True, False)
        self.preview = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8)
        self.preview.set_size_request(250, -1)
        self.preview.set_margin_top(12); self.preview.set_margin_start(10)
        self.preview.set_margin_end(10)
        right.pack2(self.preview, False, False)
        side_scroll = Gtk.ScrolledWindow()
        side_scroll.set_policy(Gtk.PolicyType.NEVER,
                               Gtk.PolicyType.AUTOMATIC)
        side_scroll.add(self.side)
        paned.set_hexpand(True); paned.set_vexpand(True)
        right.set_hexpand(True); right.set_vexpand(True)
        paned.pack1(side_scroll, False, False)
        paned.pack2(right, True, False)
        root.pack_start(paned, True, True, 0)
        status_bar = Gtk.Box(spacing=6)
        status_bar.get_style_context().add_class("status-bar")
        self.status = Gtk.Label(xalign=0)
        self.status.get_style_context().add_class("status")
        status_bar.pack_start(self.status, True, True, 0)
        # Visible fallback: if right-click / long-press is
        # swallowed by the viewer, the menu is one tap away.
        menu_btn = self._btn("open-menu-symbolic", "القائمة",
                             lambda: self._context_menu(None),
                             "قائمة السياق")
        status_bar.pack_start(menu_btn, False, False, 0)
        for icon, mode, tip in (("view-list-details", "details", "تفاصيل"),
                                ("view-grid", "icons", "أيقونات كبيرة")):
            vb = self._btn(icon, "", lambda m=mode: self._set_view(m), tip)
            status_bar.pack_start(vb, False, False, 0)
        root.pack_start(status_bar, False, False, 0)
        self._build_sidebar()
        self._set_tab("الرئيسية")

    def _build_sidebar(self):
        for c in self.side.get_children():
            self.side.remove(c)
        # Windows navigation pane, left, tree order from the pics:
        # الوصول السريع, هذا الكمبيوتر (expanded children), drives, network.
        self.side.pack_start(
            self._side_btn("الوصول السريع", "recent:",
                           "document-open-recent"), False, False, 0)
        pc_row = Gtk.Box(spacing=0)
        arrow = Gtk.Button(label="▾" if self.pc_expanded else "▸")
        arrow.get_style_context().add_class("side-arrow")
        def toggle_pc(_b):
            self.pc_expanded = not self.pc_expanded
            self._build_sidebar()
        arrow.connect("clicked", toggle_pc)
        pc_row.pack_start(arrow, False, False, 0)
        pc_row.pack_start(self._side_btn("هذا الكمبيوتر", None, "computer"),
                          True, True, 0)
        self.side.pack_start(pc_row, False, False, 0)
        if self.pc_expanded:
            for label, path, icon in PLACES[2:8]:
                if os.path.isdir(path):
                    self.side.pack_start(
                        self._side_btn(label, path, icon, indent=26),
                        False, False, 0)
            for label, path, icon in DRIVES + self._removable_drives():
                if os.path.isdir(path):
                    self.side.pack_start(
                        self._side_btn(label, path, icon, indent=26),
                        False, False, 0)
        if os.path.isdir("/mnt/mudif-shared"):
            self.side.pack_start(
                self._side_btn("الشبكة", "/mnt/mudif-shared",
                               "folder-remote"), False, False, 0)
        self.side.pack_start(
            self._side_btn("سلة المهملات", TRASH_FILES, "user-trash"),
            False, False, 0)
        if self.state["pinned"]:
            lab = Gtk.Label(label="المثبتة", xalign=0)
            lab.get_style_context().add_class("side-head")
            self.side.pack_start(lab, False, False, 4)
            for p in self.state["pinned"]:
                if os.path.isdir(p):
                    self.side.pack_start(
                        self._side_btn(os.path.basename(p.rstrip("/")) or p,
                                       p, "folder"), False, False, 0)
        self.side.show_all()

    def _side_btn(self, label, path, icon, indent=8):
        b = Gtk.Button()
        b.get_style_context().add_class("side-btn")
        if path == self.current:
            b.get_style_context().add_class("side-active")
        hb = Gtk.Box(spacing=8)
        hb.set_margin_start(indent)
        hb.pack_start(self._icon(icon, 18), False, False, 0)
        lab = self._fit_label(Gtk.Label(label=label, xalign=0))
        hb.pack_start(lab, True, True, 0)
        b.add(hb)
        b.set_tooltip_text(label)
        b.connect("clicked", lambda _b, p=path: self.go(p))
        return b

    def _sync_toggles(self):
        pass

    # ---------- navigation ----------
    def go(self, path):
        if self.hpos < len(self.history) - 1:
            self.history = self.history[:self.hpos + 1]
        self.history.append(path); self.hpos += 1
        self.current = path
        self._render()

    def _back(self):
        if self.hpos > 0:
            self.hpos -= 1; self.current = self.history[self.hpos]; self._render()

    def _fwd(self):
        if self.hpos < len(self.history) - 1:
            self.hpos += 1; self.current = self.history[self.hpos]; self._render()

    def _up(self):
        if self.current and self.current not in ("/", "recent:"):
            self.go(os.path.dirname(self.current.rstrip("/")) or "/")

    def _addr_go(self, entry):
        raw = entry.get_text().strip()
        if raw in ("هذا الكمبيوتر", "computer:"):
            self.go(None); return
        if raw in ("الأخيرة", "recent:"):
            self.go("recent:"); return
        p = os.path.expanduser(raw)
        if os.path.isdir(p):
            self.go(p)
        elif os.path.isfile(p):
            self._open(p)
        else:
            self.status.set_text(f"المسار غير موجود: {p}")

    def _crumb_label(self, btn):
        lab = btn.get_child()
        if isinstance(lab, Gtk.Label):
            lab.set_ellipsize(Pango.EllipsizeMode.END)
            lab.set_max_width_chars(18)
            if lab.get_text():
                btn.set_tooltip_text(lab.get_text())

    def _breadcrumbs(self):
        for c in self.crumb.get_children():
            self.crumb.remove(c)
        if not self.current or self.current == "recent:":
            b = Gtk.Button(label="هذا الكمبيوتر" if not self.current else "الأخيرة")
            self._crumb_label(b)
            b.connect("clicked", lambda *_: self.go(self.current))
            self.crumb.pack_start(b, False, False, 0)
            self.crumb.show_all()
            return
        parts = [p for p in self.current.split("/") if p]
        acc = ""
        root_b = Gtk.Button(label="/")
        root_b.connect("clicked", lambda *_: self.go("/"))
        self.crumb.pack_start(root_b, False, False, 0)
        acc = "/" + "/".join(parts[:-4]) if len(parts) > 4 else ""
        for part in parts[-4:]:
            acc += "/" + part
            target = acc
            b = Gtk.Button(label="المنزل" if target == HOME else part)
            self._crumb_label(b)
            b.connect("clicked", lambda _b, p=target: self.go(p))
            self.crumb.pack_start(b, False, False, 0)
        self.crumb.show_all()

    def _open(self, path):
        if os.path.isdir(path):
            self.go(path); return
        if path in self.state["recent"]:
            self.state["recent"].remove(path)
        self.state["recent"].insert(0, path)
        self.state["recent"] = self.state["recent"][:30]
        self._save_state()
        mime = mimetypes.guess_type(path)[0] or ""
        if mime.startswith("image/"):
            PhotoViewer(self, path); return
        if mime.startswith("video/"):
            MediaPlayer(self, path); return
        if mime.startswith("audio/"):
            MediaPlayer(self, path, audio_only=True); return
        subprocess.Popen(["xdg-open", path], stdout=subprocess.DEVNULL,
                         stderr=subprocess.DEVNULL)

    def _selected_paths(self):
        paths = []
        if self.current is None:
            return paths
        if self.view_mode == "icons":
            for tp in self.iconview.get_selected_items():
                paths.append(self.store[tp][2])
        else:
            _m, rows = self.tree.get_selection().get_selected_rows()
            for r in rows:
                paths.append(self.store[r][2])
        return paths

    def _icon_activated(self, _v, tp):
        self._open(self.store[tp][2])

    def _tree_activated(self, _v, tp, _c):
        self._open(self.store[tp][2])

    # ---------- rendering ----------
    def _render(self):
        self.back.set_sensitive(self.hpos > 0)
        self.fwd.set_sensitive(self.hpos < len(self.history) - 1)
        self.up.set_sensitive(bool(self.current and self.current != "/"))
        self._breadcrumbs()
        title = ("هذا الكمبيوتر" if self.current is None else
                 "الأخيرة" if self.current == "recent:" else
                 "المنزل" if self.current == HOME else
                 os.path.basename(self.current.rstrip("/")) or self.current)
        self._header.set_title("%s — %s" % (APP_NAME, title))
        self.set_title("%s — %s" % (APP_NAME, title))
        self.search.set_placeholder_text(f"ابحث في: {title}")
        if hasattr(self, "tab_btns"):
            ctx = self.tab_btns["الكمبيوتر"]
            ctx.set_label("الكمبيوتر" if self.current is None else "إدارة")
            if self.ribbon_tab in ("الكمبيوتر", "إدارة"):
                self.ribbon_tab = "الكمبيوتر"
        self._build_sidebar()
        for c in self.scroll.get_children():
            self.scroll.remove(c)
        if self.current is None:
            self.addr.set_text("هذا الكمبيوتر")
            self._this_pc()
            self.scroll.add(self.this_pc_event)
        else:
            self.addr.set_text("الأخيرة" if self.current == "recent:" else display_path(self.current))
            self._folder()
            self.scroll.add(self.iconview if self.view_mode == "icons" else self.tree)
        self.scroll.show_all()
        self._preview()

    def _removable_drives(self):
        out = []
        try:
            with open("/proc/mounts", encoding="utf-8", errors="ignore") as f:
                for line in f:
                    parts = line.split()
                    if len(parts) < 2:
                        continue
                    mp = parts[1].replace("\\040", " ")
                    if mp.startswith(("/media/", "/mnt/", "/storage/", "/run/media/")) \
                            and mp != "/mnt/mudif-shared" and os.path.isdir(mp):
                        out.append((f"قرص قابل للإزالة {ltr('(' + os.path.basename(mp) + ')')}",
                                    mp, "drive-removable-media"))
        except OSError:
            pass
        return out

    def _this_pc(self):
        for c in self.this_pc_box.get_children():
            self.this_pc_box.remove(c)
        # هذا الكمبيوتر: folder tiles first (icon
        # left, name right, 3 per row, flat), then drives with
        # storage bars (2 per row). Real folders, real numbers.
        folders = [(label, path, icon) for label, path, icon in PLACES[2:8]
                   if os.path.isdir(path)]
        head = Gtk.Label(xalign=0)
        head.set_markup(
            f"<span foreground='#0081FF'>▾ المجلدات ({len(folders)})</span>")
        head.get_style_context().add_class("section-head")
        self.this_pc_box.pack_start(head, False, False, 0)
        fgrid = Gtk.FlowBox(max_children_per_line=3, min_children_per_line=3,
                            selection_mode=Gtk.SelectionMode.NONE,
                            column_spacing=18, row_spacing=4,
                            homogeneous=True)
        for label, path, icon in folders:
            card = Gtk.Button(); card.get_style_context().add_class("tile")
            card.get_style_context().add_class("tile-compact")
            hb = Gtk.Box(spacing=10)
            hb.pack_start(self._icon(icon, 36), False, False, 0)
            name = self._fit_label(
                Gtk.Label(label=label, xalign=0))
            name.set_valign(Gtk.Align.CENTER)
            hb.pack_start(name, True, True, 0)
            card.set_hexpand(True)
            card.add(hb)
            card.connect("clicked", lambda _b, p=path: self.go(p))
            card.connect("button-press-event",
                         lambda _b, e, p=path: self._folder_menu(e, p))
            fgrid.add(card)
        fgrid.set_hexpand(True); fgrid.set_halign(Gtk.Align.FILL)
        self.this_pc_box.pack_start(fgrid, False, False, 0)

        drives = []
        for label, path, icon in DRIVES + self._removable_drives():
            if not os.path.isdir(path):
                continue
            try:
                drives.append((label, path, icon, shutil.disk_usage(path)))
            except OSError as e:
                self.status.set_text(f"خطأ قراءة {path}: {e.strerror}")
        head2 = Gtk.Label(xalign=0)
        head2.set_markup(
            "<span foreground='#0081FF'>▾ الأجهزة ومحركات الأقراص "
            f"({len(drives)})</span>")
        head2.get_style_context().add_class("section-head")
        self.this_pc_box.pack_start(head2, False, False, 2)
        grid = Gtk.FlowBox(max_children_per_line=2, min_children_per_line=2,
                           selection_mode=Gtk.SelectionMode.NONE,
                           column_spacing=28, row_spacing=6,
                           homogeneous=True)
        for label, path, icon, du in drives:
            card = Gtk.Button(); card.get_style_context().add_class("tile")
            card.get_style_context().add_class("tile-compact")
            hb = Gtk.Box(spacing=10)
            hb.pack_start(self._icon(icon, 36), False, False, 0)
            vb = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=2)
            name = self._fit_label(Gtk.Label(xalign=0, label=label))
            vb.pack_start(name, False, False, 0)
            frac = (du.total - du.free) / du.total if du.total else 0
            pb = Gtk.ProgressBar(fraction=frac)
            pb.set_size_request(150, -1); pb.set_hexpand(True)
            if frac > 0.9:
                pb.get_style_context().add_class("full")
            vb.pack_start(pb, False, False, 0)
            vb.pack_start(self._fit_label(Gtk.Label(xalign=0, label=
                f"{human(du.free)} متاح من {human(du.total)}")),
                False, False, 0)
            hb.pack_start(vb, True, True, 0); card.add(hb)
            card.connect("clicked", lambda _b, p=path: self.go(p))
            card.connect("button-press-event",
                         lambda _b, e, p=path, l=label: self._drive_menu(e, p, l))
            grid.add(card)
        grid.set_hexpand(True); grid.set_halign(Gtk.Align.FILL)
        self.this_pc_box.pack_start(grid, False, False, 0)
        self.status.set_text(f"{len(folders) + len(drives)} عنصر")
        self.this_pc_box.show_all()


    def _folder_menu(self, event, path):
        if event.button != 3:
            return False
        menu = Gtk.Menu()
        self._menu_item(menu, "فتح", lambda: self.go(path))
        self._menu_item(menu, "فتح في نافذة جديدة",
                        lambda: subprocess.Popen(
                            [sys.argv[0], path],
                            stdout=subprocess.DEVNULL,
                            stderr=subprocess.DEVNULL))
        self._menu_item(menu, "تثبيت في الوصول السريع",
                        lambda: self._pin_path(path))
        menu.append(Gtk.SeparatorMenuItem())
        self._menu_item(menu, "نسخ المسار",
                        lambda: Gtk.Clipboard.get(
                            Gdk.SELECTION_CLIPBOARD).set_text(path, -1))
        self._menu_item(menu, "إرسال إلى سطح المكتب",
                        lambda: self._send_path_desktop(path))
        menu.append(Gtk.SeparatorMenuItem())
        self._menu_item(menu, "خصائص",
                        lambda: self._properties([path]))
        self._popup_menu(menu, event)
        return True

    def _send_path_desktop(self, path):
        dest = unique_dest(os.path.join(HOME, "Desktop"),
                           os.path.basename(path.rstrip("/")))
        try:
            if os.path.isdir(path):
                shutil.copytree(path, dest)
            else:
                shutil.copy2(path, dest)
            self.status.set_text("تصيفط لسطح المكتب")
        except OSError as e:
            self._error("الإرسال فشل: %s" % e.strerror)

    def _eject(self, path):
        if path in ("/", HOME, "/data", "/mnt/mudif-shared"):
            self.status.set_text("هاد القرص ما يمكنش إخراجو")
            return
        r = subprocess.run(["umount", path], capture_output=True, text=True)
        msg = "تم الإخراج" if r.returncode == 0 else f"الإخراج فشل: {r.stderr.strip()}"
        self._render(); self.status.set_text(msg)

    def _matches_filters(self, path, st):
        q = self.search.get_text().strip().lower()
        if q and q not in os.path.basename(path).lower():
            return False
        t = self.type_filter.get_active_text()
        mime = mimetypes.guess_type(path)[0] or ""
        if t == "مجلدات" and not os.path.isdir(path):
            return False
        if t == "صور" and not mime.startswith("image/"):
            return False
        if t == "مستندات" and not (mime.startswith("text/") or
                                   mime == "application/pdf"):
            return False
        if t == "صوت" and not mime.startswith("audio/"):
            return False
        if t == "فيديو" and not mime.startswith("video/"):
            return False
        if t == "أرشيف" and not path.lower().endswith(
                (".zip", ".tar", ".tar.gz", ".tgz", ".xz", ".7z", ".rar")):
            return False
        s = self.size_filter.get_active_text()
        if s == "أكبر من 1 MB" and st.st_size <= 1024 ** 2:
            return False
        if s == "أكبر من 100 MB" and st.st_size <= 100 * 1024 ** 2:
            return False
        if s == "أصغر من 1 MB" and st.st_size >= 1024 ** 2:
            return False
        d = self.date_filter.get_active_text()
        age = time.time() - st.st_mtime
        if d == "اليوم" and age > 86400:
            return False
        if d == "آخر 7 أيام" and age > 7 * 86400:
            return False
        if d == "آخر 30 يوم" and age > 30 * 86400:
            return False
        return True

    def _collect(self):
        if self.current == "recent:":
            return [p for p in self.state["recent"] if os.path.lexists(p)]
        q = self.search.get_text().strip()
        out = []
        try:
            if q and self.deep_search:
                for base, dirs, files in os.walk(self.current):
                    if not self.show_hidden:
                        dirs[:] = [d for d in dirs if not d.startswith(".")]
                    for name in dirs + files:
                        if not self.show_hidden and name.startswith("."):
                            continue
                        out.append(os.path.join(base, name))
                        if len(out) >= 5000:
                            return out
            else:
                for name in os.listdir(self.current):
                    if not self.show_hidden and name.startswith("."):
                        continue
                    out.append(os.path.join(self.current, name))
        except OSError as e:
            self.status.set_text(f"لا يمكن فتح المجلد: {e.strerror}")
        return out

    def _folder(self):
        self.store.clear()
        rows = []
        for p in self._collect():
            try:
                st = os.stat(p)
            except OSError:
                try:
                    st = os.lstat(p)
                except OSError:
                    continue
            if not self._matches_filters(p, st):
                continue
            rows.append((p, st))
        def key(item):
            p, st = item
            name = os.path.basename(p).lower()
            if self.group_key == "type":
                return (self._type_text(p), name)
            if self.group_key == "date":
                return (datetime.date.fromtimestamp(st.st_mtime).isoformat(), name)
            if self.sort_key == "size":
                return (not os.path.isdir(p), -st.st_size, name)
            if self.sort_key == "date":
                return (not os.path.isdir(p), -st.st_mtime, name)
            if self.sort_key == "type":
                return (self._type_text(p), name)
            return (not os.path.isdir(p), name)
        rows.sort(key=key)
        for p, st in rows:
            name = os.path.basename(p.rstrip("/")) or p
            display = name if self.show_ext or os.path.isdir(p) \
                else os.path.splitext(name)[0]
            self.store.append([self._thumb(p, self.icon_size), display, p,
                               "" if os.path.isdir(p) else human(st.st_size),
                               datetime.datetime.fromtimestamp(
                                   st.st_mtime).strftime("%Y-%m-%d %H:%M"),
                               self._type_text(p), float(st.st_size),
                               float(st.st_mtime)])
        free = ""
        if self.current != "recent:":
            try:
                du = shutil.disk_usage(self.current)
                free = f" | {human(du.free)} متاح من {human(du.total)}"
            except OSError:
                pass
        self.status.set_text(f"{len(rows)} عنصر{free}")

    def _type_text(self, path):
        if os.path.islink(path) and not os.path.exists(path):
            return "رابط مكسور"
        if os.path.isdir(path):
            return "مجلد"
        mime = mimetypes.guess_type(path)[0]
        return mime or "ملف"

    def _thumb(self, path, size):
        mime = mimetypes.guess_type(path)[0] or ""
        if mime.startswith("image/"):
            try:
                return GdkPixbuf.Pixbuf.new_from_file_at_scale(path, size, size, True)
            except Exception:
                pass
        # Real cached thumbnails for video/PDF when the system made them.
        try:
            uri = Gio.File.new_for_path(path).get_uri()
            import hashlib
            h = hashlib.md5(uri.encode()).hexdigest()
            for base in (f"{HOME}/.cache/thumbnails/normal",
                         f"{HOME}/.cache/thumbnails/large"):
                cand = os.path.join(base, h + ".png")
                if os.path.isfile(cand):
                    return GdkPixbuf.Pixbuf.new_from_file_at_scale(
                        cand, size, size, True)
        except Exception:
            pass
        if os.path.isdir(path):
            return self.theme.load_icon("folder", size, 0)
        try:
            info = Gio.File.new_for_path(path).query_info(
                "standard::icon", Gio.FileQueryInfoFlags.NONE, None)
            return self.theme.lookup_by_gicon(info.get_icon(), size, 0).load_icon()
        except Exception:
            return self.theme.load_icon("text-x-generic", size, 0)

    # ---------- preview ----------
    def _preview(self):
        for c in self.preview.get_children():
            self.preview.remove(c)
        if not self.preview_on:
            # Release the pane width too: a hidden preview still
            # reserved 250px, squeezing This PC drives below the
            # fold (owner 2026-12-21: drives hidden, scroll).
            self.preview.set_size_request(0, -1)
            self.preview.hide(); return
        self.preview.set_size_request(250, -1)
        self.preview.show()
        paths = self._selected_paths()
        if paths:
            total = 0
            for q in paths:
                try:
                    if os.path.isfile(q): total += os.path.getsize(q)
                except OSError: pass
            self.status.set_text(f"{len(paths)} عنصر محدد | {human(total)}")
        if not paths:
            self.preview.pack_start(Gtk.Label(label="المعاينة", xalign=0),
                                    False, False, 0)
            self.preview.show_all(); return
        p = paths[0]
        try:
            self.preview.pack_start(
                Gtk.Image.new_from_pixbuf(self._thumb(p, 160)), False, False, 0)
        except Exception:
            pass
        name = Gtk.Label(label=os.path.basename(p.rstrip("/")) or p, xalign=0)
        name.set_line_wrap(True)
        self.preview.pack_start(name, False, False, 0)
        try:
            st = os.stat(p)
            info = (f"النوع: {self._type_text(p)}\n"
                    f"الحجم: {human(st.st_size) if not os.path.isdir(p) else '—'}\n"
                    f"التاريخ: {ltr(datetime.datetime.fromtimestamp(st.st_mtime).strftime('%Y-%m-%d %H:%M'))}\n"
                    f"المسار: {ltr(p)}")
        except OSError as e:
            info = str(e)
        lab = Gtk.Label(label=info, xalign=0); lab.set_line_wrap(True)
        lab.set_selectable(True)
        self.preview.pack_start(lab, False, False, 0)
        mime = mimetypes.guess_type(p)[0] or ""
        if mime.startswith("text/") and os.path.isfile(p):
            try:
                with open(p, encoding="utf-8", errors="replace") as f:
                    text = f.read(4000)
                tv = Gtk.TextView(); tv.set_editable(False)
                tv.get_buffer().set_text(text)
                sw = Gtk.ScrolledWindow(); sw.add(tv)
                sw.set_size_request(-1, 180)
                self.preview.pack_start(sw, False, False, 0)
            except OSError:
                pass
        self.preview.show_all()

    # ---------- context menu / commands ----------
    def _this_pc_press(self, _w, event):
        if event.button == 3:
            self._context_menu(event)
            return True
        if event.button == 1:
            self._arm_long_press(self.this_pc_event, event)
        return False

    def _arm_long_press(self, view, event):
        # Touch long-press arrives through the viewer as a
        # held button-1 (no button-3 ever fires), and the
        # drag source can claim a Gtk gesture, so arm a plain
        # timer: still held + barely moved after 550 ms =
        # context menu. Release / real motion cancels, so
        # normal clicks and drags are untouched.
        self._press = {"view": view, "x": event.x, "y": event.y,
                       "id": None}
        def fire():
            press, self._press = self._press, None
            if press is not None:
                self._long_press(press["view"],
                                 press["x"], press["y"])
            return False
        self._press["id"] = GLib.timeout_add(550, fire)

    def _button_release(self, _w, event):
        if event.button == 1 and self._press is not None:
            if self._press.get("id"):
                GLib.source_remove(self._press["id"])
            self._press = None
        if event.button == 1 and getattr(
                self, "_pending_context", False):
            # Long-press menu deferred to release (see
            # _long_press): pop it now that button-1 is up.
            self._pending_context = False
            GLib.idle_add(lambda: self._context_menu(None)
                          or False)
        return False

    def _press_motion(self, _w, event):
        if self._press is not None and (
                abs(event.x - self._press["x"]) > 12
                or abs(event.y - self._press["y"]) > 12):
            if self._press.get("id"):
                GLib.source_remove(self._press["id"])
            self._press = None
        return False

    def _long_press(self, view, x, y):
        # Gesture and timer can both fire for one hold:
        # open once, and cancel the pending timer.
        if self._press is not None and self._press.get("id"):
            GLib.source_remove(self._press["id"])
        self._press = None
        now = GLib.get_monotonic_time()
        if now - getattr(self, "_menu_opened_at", 0) < 800000:
            return
        self._menu_opened_at = now
        if view in (self.iconview, self.tree):
            self._select_at(view, x, y)
        # Do NOT popup while button-1 is still held: Gtk grabs
        # the menu and the release that ends the long-press
        # dismisses it instantly (p289: menu-open then
        # menu-close 0.5 s later, nothing visible). Defer to
        # _button_release.
        self._pending_context = True

    def _select_at(self, view, x, y):
        try:
            if view is self.tree:
                info = self.tree.get_path_at_pos(int(x), int(y))
                if info and not self.tree.get_selection(
                        ).path_is_selected(info[0]):
                    self.tree.get_selection().unselect_all()
                    self.tree.get_selection().select_path(info[0])
            else:
                tp = self.iconview.get_path_at_pos(int(x), int(y))
                if tp and tp not in self.iconview.get_selected_items():
                    self.iconview.unselect_all()
                    self.iconview.select_path(tp)
        except Exception:
            pass

    def _button_press(self, view, event):
        if event.button == 1:
            self._arm_long_press(view, event)
            return False
        if event.button != 3:
            return False
        self._select_at(view, event.x, event.y)
        self._context_menu(event)
        return True


    # Guest-menu signal for the Android PC keyboard (same bridge
    # as mudif-shell.py): ViewerOverlay polls the shared tmp bind
    # for mudif-menu-open.request / mudif-menu-close.request every
    # 500 ms, open BEFORE close, deleting each before acting.
    # Transitions are coalesced for 120 ms and only the NET state
    # is written, deduped against the last state actually sent --
    # replacing one menu with another (old hide + new popup in the
    # same tick) therefore emits nothing. The opposite file is
    # removed first so at most one request is pending. IO errors
    # are swallowed: a menu must never crash on this signal.
    def _menu_signal(self, is_open):
        try:
            self._menu_signal_pending = bool(is_open)
            if getattr(self, "_menu_signal_source", None) is None:
                self._menu_signal_source = GLib.timeout_add(
                    120, self._flush_menu_signal)
        except Exception:
            self._menu_signal_source = None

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
        except OSError:
            return False
        self._menu_signal_sent = pending
        return False

    def _popup_menu(self, menu, event=None):
        # Keep a Python reference until the next menu replaces
        # it: an unreferenced Gtk.Menu is collected as soon as
        # the button-press handler returns and never becomes
        # visible (the p285 GC fix; verified still in place).
        old = getattr(self, "_active_menu", None)
        if old is not None and old is not menu:
            try:
                old.popdown(); old.destroy()
            except Exception:
                pass
        self._active_menu = menu
        menu.attach_to_widget(self, None)
        def hidden(m):
            try:
                m.detach()
            except Exception:
                pass
            if getattr(self, "_active_menu", None) is m:
                self._active_menu = None
                self._menu_signal(False)
        menu.connect("hide", hidden)
        menu.show_all()
        try:
            if event is not None:
                menu.popup_at_pointer(event)
            else:
                # Long-press / menu button / Menu key: no
                # trigger event exists. popup_at_pointer(None)
                # fails INSIDE Gtk (CRITICAL, no exception, menu
                # never shows -- p288 log), so use the legacy
                # popup which positions at the pointer.
                menu.popup(None, None, None, None, 0,
                           Gtk.get_current_event_time())
        except Exception:
            try:
                menu.popup_at_widget(
                    self, Gdk.Gravity.SOUTH_WEST,
                    Gdk.Gravity.NORTH_WEST, event)
            except Exception:
                menu.popup(None, None, None, None, 0,
                           Gtk.get_current_event_time())
        self._menu_signal(True)

    def _menu_item(self, menu, label, cb, sensitive=True):
        item = Gtk.MenuItem(label=label)
        item.set_sensitive(sensitive)
        item.connect("activate", lambda _i: cb())
        menu.append(item)
        return item

    def _context_menu(self, event=None):
        paths = self._selected_paths()
        in_trash = self.current == TRASH_FILES
        menu = Gtk.Menu()
        if paths:
            self._menu_item(menu, "فتح", lambda: self._open(paths[0]))
            self._menu_item(menu, "فتح بـ...", lambda: self._open_with(paths[0]),
                            not os.path.isdir(paths[0]))
            self._menu_item(menu, "قص", lambda: self._clip(True))
            self._menu_item(menu, "نسخ", lambda: self._clip(False))
            self._menu_item(menu, "نسخ المسار", self._copy_path)
            self._menu_item(menu, "إعادة تسمية", self._rename, len(paths) == 1)
            self._menu_item(menu, "ضغط ZIP", self._compress)
            self._menu_item(menu, "فك الضغط هنا", self._extract,
                            any(p.lower().endswith((".zip", ".tar", ".tar.gz", ".tgz"))
                                for p in paths))
            self._menu_item(menu, "إرسال إلى سطح المكتب", self._send_desktop)
            self._menu_item(menu, "تثبيت في الشريط الجانبي", self._pin,
                            any(os.path.isdir(p) for p in paths))
            if in_trash:
                self._menu_item(menu, "استرجاع", self._restore_trash)
                self._menu_item(menu, "حذف نهائي", self._delete_permanent)
            else:
                self._menu_item(menu, "حذف إلى السلة", self._trash_selected)
            self._menu_item(menu, "فتح في نافذة جديدة", self._new_window,
                            any(os.path.isdir(p) for p in paths))
            self._menu_item(menu, "مشاركة (نسخ الرابط)", self._share)
            self._menu_item(menu, "طباعة", self._print,
                            any(os.path.isfile(p) for p in paths))
            self._menu_item(menu, "خصائص", lambda: self._properties())
            menu.append(Gtk.SeparatorMenuItem())
        self._menu_item(menu, "مجلد جديد", lambda: self._new_item(True))
        self._menu_item(menu, "ملف جديد", lambda: self._new_item(False))
        self._menu_item(menu, "لصق", self._paste, bool(self.clipboard_paths))
        self._menu_item(menu, "تحديد الكل", self._select_all)
        self._menu_item(menu, "ربط قرص شبكة...", self._map_drive)
        self._menu_item(menu, "تحديث", self._render)
        self._popup_menu(menu, event)

    def _new_menu(self):
        menu = Gtk.Menu()
        self._menu_item(menu, "مجلد جديد", lambda: self._new_item(True))
        self._menu_item(menu, "ملف جديد", lambda: self._new_item(False))
        self._popup_menu(menu)

    def _view_menu(self):
        menu = Gtk.Menu()
        for label, mode in (("أيقونات كبيرة", "icons"), ("قائمة", "list"),
                            ("تفاصيل", "details")):
            self._menu_item(menu, label, lambda m=mode: self._set_view(m))
        menu.append(Gtk.SeparatorMenuItem())
        self._menu_item(menu, "إظهار المخفي", self._toggle_hidden)
        self._menu_item(menu, "إظهار الامتدادات", self._toggle_ext)
        self._menu_item(menu, "لوحة المعاينة", self._toggle_preview)
        menu.append(Gtk.SeparatorMenuItem())
        for label, size in (("أيقونات كبيرة جدا", 96), ("أيقونات كبيرة", 64),
                            ("أيقونات متوسطة", 48), ("أيقونات صغيرة", 32)):
            self._menu_item(menu, label, lambda z=size: self._set_icon_size(z))
        self._popup_menu(menu)

    def _sort_menu(self):
        menu = Gtk.Menu()
        for label, key in (("الاسم", "name"), ("الحجم", "size"),
                           ("التاريخ", "date"), ("النوع", "type")):
            self._menu_item(menu, f"فرز: {label}",
                            lambda k=key: self._set_sort(k))
        menu.append(Gtk.SeparatorMenuItem())
        for label, key in (("بلا تجميع", "none"), ("تجميع بالنوع", "type"),
                           ("تجميع بالتاريخ", "date")):
            self._menu_item(menu, label, lambda k=key: self._set_group(k))
        self._popup_menu(menu)

    def _set_view(self, mode):
        self.view_mode = mode if mode in ("icons", "list", "details") else "icons"
        for i, col in enumerate(self.tree.get_columns()):
            col.set_visible(self.view_mode == "details" or i < 2)
        self._render()

    def _set_sort(self, key):
        self.sort_key = key; self._render()

    def _set_group(self, key):
        self.group_key = key; self._render()

    def _set_icon_size(self, size):
        self.icon_size = size
        self.iconview.set_item_width(size + 64)
        self._render()
    def _new_window(self):
        for p in self._selected_paths():
            if os.path.isdir(p):
                Explorer(p); return
        Explorer(self.current)
    def _share(self):
        paths = self._selected_paths()
        if paths:
            Gtk.Clipboard.get(Gdk.SELECTION_CLIPBOARD).set_text(
                "\n".join(Gio.File.new_for_path(p).get_uri() for p in paths), -1)
            self.status.set_text("تم نسخ رابط المشاركة")
    def _print(self):
        paths = [p for p in self._selected_paths() if os.path.isfile(p)]
        if not paths:
            return
        if shutil.which("lp"):
            r = subprocess.run(["lp", paths[0]], capture_output=True, text=True)
            self.status.set_text("تم الإرسال للطباعة" if r.returncode == 0
                                 else f"الطباعة فشلات: {r.stderr.strip()}")
        else:
            self.status.set_text("ما كاين حتى طابعة مهيأة في النظام")
    def _map_drive(self):
        path = self._ask("ربط قرص شبكة (مسار مثبت)", "/mnt/")
        if not path:
            return
        if os.path.isdir(path):
            if path not in self.state["pinned"]:
                self.state["pinned"].append(path)
            self._save_state(); self._build_sidebar(); self.go(path)
        else:
            self._error("المسار غير مثبت أو غير موجود")
    def _toggle_hidden(self):
        self.show_hidden = not self.show_hidden; self._render()

    def _toggle_ext(self):
        self.show_ext = not self.show_ext; self._render()

    def _toggle_preview(self):
        self.preview_on = not self.preview_on; self._preview()

    def _select_all(self):
        if self.view_mode == "icons":
            self.iconview.select_all()
        else:
            self.tree.get_selection().select_all()

    def _ask(self, title, initial=""):
        d = Gtk.Dialog(title=title, transient_for=self, modal=True)
        d.add_buttons("إلغاء", Gtk.ResponseType.CANCEL, "موافق", Gtk.ResponseType.OK)
        e = Gtk.Entry(text=initial)
        e.set_activates_default(True)
        d.get_content_area().pack_start(e, False, False, 8)
        d.set_default_response(Gtk.ResponseType.OK)
        d.show_all()
        r = d.run(); text = e.get_text().strip(); d.destroy()
        return text if r == Gtk.ResponseType.OK and text else None

    def _confirm(self, text):
        d = Gtk.MessageDialog(transient_for=self, modal=True,
                              message_type=Gtk.MessageType.QUESTION,
                              buttons=Gtk.ButtonsType.YES_NO, text=text)
        r = d.run(); d.destroy()
        return r == Gtk.ResponseType.YES

    def _error(self, text):
        self.status.set_text(text)
        d = Gtk.MessageDialog(transient_for=self, modal=True,
                              message_type=Gtk.MessageType.ERROR,
                              buttons=Gtk.ButtonsType.OK, text=text)
        d.run(); d.destroy()

    def _target_dir(self):
        if self.current and self.current != "recent:" and os.path.isdir(self.current):
            return self.current
        return HOME

    def _new_item(self, folder):
        name = self._ask("مجلد جديد" if folder else "ملف جديد",
                         "مجلد جديد" if folder else "ملف جديد.txt")
        if not name or "/" in name or name in (".", "..") or "\n" in name:
            self._error("اسم غير صالح"); return
        dest = unique_dest(self._target_dir(), name)
        try:
            if folder:
                os.makedirs(dest)
            else:
                Path(dest).touch(exist_ok=False)
            self.undo_stack.append(("create", dest))
            self._render()
        except OSError as e:
            self._error(f"الإنشاء فشل: {e.strerror}")

    def _rename(self):
        paths = self._selected_paths()
        if len(paths) > 1:
            if any(is_protected(p) for p in paths):
                self._error("ما يمكنش إعادة تسمية ملفات نظام محمية"); return
            base = self._ask("إعادة تسمية جماعية", "ملف")
            if not base or "/" in base or base in (".", ".."):
                return
            ops = []
            try:
                for i, p in enumerate(paths, 1):
                    ext = "" if os.path.isdir(p) else os.path.splitext(p)[1]
                    dest = unique_dest(os.path.dirname(p.rstrip("/")),
                                       f"{base} ({i}){ext}")
                    os.rename(p, dest); ops.append(("rename", dest, p))
                self.undo_stack.append(("multi", ops)); self._render()
            except OSError as e:
                self._error(f"إعادة التسمية فشلات: {e.strerror}")
            return
        if len(paths) != 1:
            return
        p = paths[0]
        if is_protected(p):
            self._error("ما يمكنش إعادة تسمية ملف نظام محمي"); return
        name = self._ask("إعادة تسمية", os.path.basename(p.rstrip("/")))
        if not name or "/" in name:
            return
        dest = os.path.join(os.path.dirname(p.rstrip("/")), name)
        if os.path.lexists(dest):
            self._error("الاسم موجود أصلا"); return
        try:
            os.rename(p, dest)
            self.undo_stack.append(("rename", dest, p))
            self._render()
        except OSError as e:
            self._error(f"إعادة التسمية فشلات: {e.strerror}")

    def _clip(self, cut):
        self.clipboard_paths = self._selected_paths()
        self.clipboard_cut = cut
        Gtk.Clipboard.get(Gdk.SELECTION_CLIPBOARD).set_text(
            "\n".join(self.clipboard_paths), -1)
        self.status.set_text(f"{'قص' if cut else 'نسخ'} {len(self.clipboard_paths)} عنصر")

    def _copy_path(self):
        paths = self._selected_paths()
        Gtk.Clipboard.get(Gdk.SELECTION_CLIPBOARD).set_text("\n".join(paths), -1)
        self.status.set_text("تم نسخ المسار")

    def _atomic_copy(self, src, dest):
        # Real progress + cancel for large copies; atomic .mudif-part rename.
        files = []
        if os.path.isdir(src) and not os.path.islink(src):
            for base, _dirs, names in os.walk(src):
                for n in names:
                    files.append(os.path.join(base, n))
        else:
            files = [src]
        total = 0
        for f in files:
            try: total += os.path.getsize(f)
            except OSError: pass
        dlg = bar = None; cancelled = [False]
        if total > 5 * 1024 * 1024:
            dlg = Gtk.Window(title="نسخ الملفات", transient_for=self)
            dlg.set_default_size(420, 150); dlg.set_position(Gtk.WindowPosition.CENTER_ON_PARENT)
            box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8)
            box.set_margin_top(12); box.set_margin_bottom(12)
            box.set_margin_start(12); box.set_margin_end(12)
            box.pack_start(Gtk.Label(label=os.path.basename(src.rstrip("/"))),
                           False, False, 0)
            bar = Gtk.ProgressBar(show_text=True); box.pack_start(bar, False, False, 0)
            btn = Gtk.Button(label="إلغاء")
            btn.connect("clicked", lambda *_: cancelled.__setitem__(0, True))
            box.pack_start(btn, False, False, 0); dlg.add(box); dlg.show_all()
        done = [0]
        def copy_file(a_path, b_path):
            with open(a_path, "rb") as a, open(b_path, "wb") as b:
                while True:
                    if cancelled[0]:
                        raise InterruptedError("تم إلغاء النسخ")
                    chunk = a.read(1024 * 256)
                    if not chunk:
                        break
                    b.write(chunk); done[0] += len(chunk)
                    if bar is not None:
                        frac = done[0] / total if total else 1
                        bar.set_fraction(min(frac, 1))
                        bar.set_text(f"{human(done[0])} / {human(total)}")
                        while Gtk.events_pending():
                            Gtk.main_iteration()
                b.flush(); os.fsync(b.fileno())
            shutil.copystat(a_path, b_path)
        tmp = dest + ".mudif-part"
        try:
            if os.path.isdir(src) and not os.path.islink(src):
                if os.path.lexists(tmp):
                    shutil.rmtree(tmp)
                os.makedirs(tmp)
                for base, dirs, names in os.walk(src):
                    rel = os.path.relpath(base, src)
                    out = tmp if rel == "." else os.path.join(tmp, rel)
                    os.makedirs(out, exist_ok=True)
                    for n in names:
                        copy_file(os.path.join(base, n), os.path.join(out, n))
                os.rename(tmp, dest)
            else:
                copy_file(src, tmp); os.rename(tmp, dest)
        except BaseException:
            if os.path.isdir(tmp):
                shutil.rmtree(tmp, ignore_errors=True)
            elif os.path.lexists(tmp):
                os.remove(tmp)
            raise
        finally:
            if dlg is not None:
                dlg.destroy()

    def _paste(self):
        if not self.clipboard_paths:
            clip = Gtk.Clipboard.get(Gdk.SELECTION_CLIPBOARD)
            uris = clip.wait_for_uris() or []
            self.clipboard_paths = [Gio.File.new_for_uri(u).get_path()
                                    for u in uris]
            self.clipboard_paths = [p for p in self.clipboard_paths if p]
            self.clipboard_cut = False
            if not self.clipboard_paths:
                return
        target = self._target_dir()
        done = []
        try:
            for src in self.clipboard_paths:
                if not os.path.lexists(src):
                    continue
                dest = unique_dest(target, os.path.basename(src.rstrip("/")))
                if os.path.realpath(src) == os.path.realpath(dest):
                    continue
                if os.path.isdir(src) and (os.path.realpath(target) == os.path.realpath(src)
                        or os.path.realpath(target).startswith(
                        os.path.realpath(src) + os.sep)):
                    raise ValueError("ما يمكنش لصق مجلد داخل نفسو")
                if self.clipboard_cut:
                    if is_protected(src):
                        raise PermissionError(f"محمي: {src}")
                    shutil.move(src, dest)
                    done.append(("move", dest, src))
                else:
                    self._atomic_copy(src, dest)
                    done.append(("create", dest))
            self.undo_stack.extend(done)
            if self.clipboard_cut:
                self.clipboard_paths = []
            self._render()
        except Exception as e:
            self.undo_stack.extend(done)
            self._render()
            self._error(f"اللصق فشل: {e}")

    def _trash_one(self, path):
        os.makedirs(TRASH_FILES, exist_ok=True)
        os.makedirs(TRASH_INFO, exist_ok=True)
        dest = unique_dest(TRASH_FILES, os.path.basename(path.rstrip("/")))
        info = os.path.join(TRASH_INFO, os.path.basename(dest) + ".trashinfo")
        with open(info, "w", encoding="utf-8") as f:
            f.write("[Trash Info]\n")
            f.write("Path=" + Gio.File.new_for_path(path).get_uri() + "\n")
            f.write("DeletionDate=" + datetime.datetime.now().isoformat() + "\n")
        shutil.move(path, dest)
        return dest, info

    def _trash_selected(self):
        paths = self._selected_paths()
        if not paths:
            return
        if any(is_protected(p) for p in paths):
            self._error("ما يمكنش حذف ملفات نظام محمية"); return
        if not self._confirm(f"حذف {len(paths)} عنصر إلى سلة المهملات؟"):
            return
        try:
            for p in paths:
                dest, info = self._trash_one(p)
                self.undo_stack.append(("trash", dest, p, info))
            self._render()
        except Exception as e:
            self._error(f"الحذف فشل: {e}")

    def _restore_trash(self):
        for p in self._selected_paths():
            info = os.path.join(TRASH_INFO, os.path.basename(p) + ".trashinfo")
            original = None
            try:
                with open(info, encoding="utf-8") as f:
                    for line in f:
                        if line.startswith("Path="):
                            original = Gio.File.new_for_uri(
                                line[5:].strip()).get_path()
            except OSError:
                pass
            if not original:
                original = os.path.join(HOME, os.path.basename(p))
            dest = unique_dest(os.path.dirname(original), os.path.basename(original))
            try:
                os.makedirs(os.path.dirname(dest), exist_ok=True)
                shutil.move(p, dest)
                if os.path.isfile(info):
                    os.remove(info)
            except OSError as e:
                self._error(f"الاسترجاع فشل: {e.strerror}")
        self._render()

    def _delete_permanent(self):
        paths = self._selected_paths()
        if any(is_protected(p) for p in paths):
            self._error("ما يمكنش حذف ملفات نظام محمية"); return
        if not paths or not self._confirm(
                f"حذف نهائي {len(paths)} عنصر؟ ما كاينش تراجع."):
            return
        for p in paths:
            try:
                if os.path.isdir(p) and not os.path.islink(p):
                    shutil.rmtree(p)
                else:
                    os.remove(p)
                info = os.path.join(TRASH_INFO, os.path.basename(p) + ".trashinfo")
                if os.path.isfile(info):
                    os.remove(info)
            except OSError as e:
                self._error(f"الحذف النهائي فشل: {e.strerror}")
        self._render()

    def _undo(self):
        if not self.undo_stack:
            self.status.set_text("ما كاين حتى عملية للتراجع"); return
        op = self.undo_stack.pop()
        try:
            if op[0] == "create" and os.path.lexists(op[1]):
                self._trash_one(op[1])
            elif op[0] == "multi":
                for _k, dest, src in reversed(op[1]):
                    shutil.move(dest, src)
            elif op[0] in ("rename", "move"):
                shutil.move(op[1], op[2])
            elif op[0] == "trash":
                shutil.move(op[1], op[2])
                if os.path.isfile(op[3]):
                    os.remove(op[3])
            self._render()
        except Exception as e:
            self._error(f"التراجع فشل: {e}")

    def _compress(self):
        paths = self._selected_paths()
        if not paths:
            return
        name = self._ask("ضغط ZIP", "أرشيف.zip")
        if not name:
            return
        if not name.lower().endswith(".zip"):
            name += ".zip"
        dest = unique_dest(self._target_dir(), name)
        try:
            with zipfile.ZipFile(dest, "w", zipfile.ZIP_DEFLATED) as z:
                for p in paths:
                    if os.path.isdir(p):
                        for base, _dirs, files in os.walk(p):
                            for fn in files:
                                full = os.path.join(base, fn)
                                z.write(full, os.path.relpath(
                                    full, os.path.dirname(p.rstrip("/"))))
                    else:
                        z.write(p, os.path.basename(p))
            self.undo_stack.append(("create", dest))
            self._render()
        except Exception as e:
            self._error(f"الضغط فشل: {e}")

    def _safe_members(self, names, target):
        root = os.path.realpath(target)
        for n in names:
            dest = os.path.realpath(os.path.join(root, n))
            if dest != root and not dest.startswith(root + os.sep):
                raise ValueError(f"مسار أرشيف خطير: {n}")

    def _extract(self):
        for p in self._selected_paths():
            low = p.lower()
            if not low.endswith((".zip", ".tar", ".tar.gz", ".tgz")):
                self._error("صيغة أرشيف غير مدعومة"); continue
            stem = os.path.basename(p)
            for suf in (".tar.gz", ".tgz", ".tar", ".zip"):
                if low.endswith(suf):
                    stem = stem[:-len(suf)]; break
            target = unique_dest(self._target_dir(), stem)
            try:
                if low.endswith(".zip"):
                    with zipfile.ZipFile(p) as z:
                        self._safe_members(z.namelist(), target)
                        os.makedirs(target)
                        z.extractall(target)
                else:
                    with tarfile.open(p) as t:
                        members = t.getmembers()
                        self._safe_members([m.name for m in members], target)
                        if any(m.issym() or m.islnk() or m.isdev()
                               for m in members):
                            raise ValueError("الأرشيف فيه روابط خطيرة")
                        os.makedirs(target)
                        t.extractall(target, members=members)
                self.undo_stack.append(("create", target))
            except Exception as e:
                if os.path.isdir(target):
                    shutil.rmtree(target, ignore_errors=True)
                self._error(f"فك الضغط فشل: {e}")
        self._render()

    def _send_desktop(self):
        desktop = os.path.join(HOME, "Desktop")
        os.makedirs(desktop, exist_ok=True)
        for p in self._selected_paths():
            name = os.path.basename(p.rstrip("/"))
            link = unique_dest(desktop, name + ".desktop")
            try:
                with open(link, "w", encoding="utf-8") as f:
                    f.write("[Desktop Entry]\nType=Link\n")
                    safe = name.replace("\n", " ")
                    f.write(f"Name={safe}\nURL={Gio.File.new_for_path(p).get_uri()}\n")
                os.chmod(link, 0o755)
                self._trust_desktop_file(link)
            except OSError as e:
                self._error(f"الإرسال فشل: {e.strerror}")
        self.status.set_text("تم الإرسال إلى سطح المكتب")

    def _trust_desktop_file(self, path):
        # Red "!" badge = untrusted .desktop. libfm-qt reads
        # metadata::trust from the gvfs-metadata store, NOT
        # the user xattr (rig-proven p29/p30), so set it
        # through Gio; xattr kept only as a fallback.
        for attr in ("metadata::trust", "metadata::trusted"):
            try:
                Gio.File.new_for_path(path).set_attribute_string(
                    attr, "true",
                    Gio.FileQueryInfoFlags.NONE, None)
            except Exception:
                pass
        for key in ("user.metadata::trust",
                    "user.metadata::trusted"):
            try:
                os.setxattr(path, key, b"true")
            except OSError:
                pass

    def _pin(self):
        for p in self._selected_paths():
            if os.path.isdir(p) and p not in self.state["pinned"]:
                self.state["pinned"].append(p)
        self._save_state(); self._build_sidebar()

    def _open_with(self, path):
        mime = mimetypes.guess_type(path)[0] or "application/octet-stream"
        apps = Gio.AppInfo.get_all_for_type(mime) or Gio.AppInfo.get_all()
        apps = [a for a in apps if a.should_show()]
        if not apps:
            self._error("ما كاين حتى برنامج مناسب"); return
        d = Gtk.Dialog(title="فتح بـ", transient_for=self, modal=True)
        d.add_buttons("إلغاء", Gtk.ResponseType.CANCEL, "فتح", Gtk.ResponseType.OK)
        lb = Gtk.ListBox()
        for app in apps:
            row = Gtk.ListBoxRow()
            row.add(Gtk.Label(label=app.get_display_name(), xalign=0))
            row.app = app
            lb.add(row)
        sw = Gtk.ScrolledWindow(); sw.set_size_request(420, 320); sw.add(lb)
        d.get_content_area().pack_start(sw, True, True, 8)
        d.show_all()
        if lb.get_children():
            lb.select_row(lb.get_children()[0])
        if d.run() == Gtk.ResponseType.OK:
            row = lb.get_selected_row()
            if row:
                try:
                    row.app.launch([Gio.File.new_for_path(path)], None)
                except Exception as e:
                    self._error(f"الفتح فشل: {e}")
        d.destroy()

    def _drive_menu(self, event, path, label=""):
        if event.button != 3:
            return False
        menu = Gtk.Menu()
        self._menu_item(menu, "فتح", lambda: self.go(path))
        self._menu_item(menu, "فتح في نافذة جديدة",
                        lambda: subprocess.Popen(
                            [sys.argv[0], path],
                            stdout=subprocess.DEVNULL,
                            stderr=subprocess.DEVNULL))
        self._menu_item(menu, "تثبيت في الوصول السريع",
                        lambda: self._pin_path(path))
        menu.append(Gtk.SeparatorMenuItem())
        self._menu_item(menu, "تهيئة...",
                        lambda: self._error(
                            "التهيئة ما كتدارش من هنا باش ما يضيعش النظام"),
                        path not in ("/", HOME))
        self._menu_item(menu, "إخراج", lambda: self._eject(path),
                        path not in ("/", HOME, "/data",
                                     "/mnt/mudif-shared"))
        menu.append(Gtk.SeparatorMenuItem())
        self._menu_item(menu, "خصائص",
                        lambda: self._properties([path]))
        self._popup_menu(menu, event)
        return True

    def _pin_path(self, path):
        if path not in self.state["pinned"]:
            self.state["pinned"].append(path)
            self._save_state(); self._build_sidebar()

    def _mount_info(self, path):
        best = ("", "", "")
        try:
            for line in open("/proc/mounts", encoding="utf-8",
                             errors="ignore"):
                parts = line.split()
                if len(parts) < 3:
                    continue
                mp = parts[1].replace("\040", " ")
                if (path == mp or path.startswith(mp.rstrip("/") + "/")) \
                        and len(mp) >= len(best[1]):
                    best = (parts[0], mp, parts[2])
        except OSError:
            pass
        return best

    def _properties(self, paths=None):
        paths = paths or self._selected_paths()
        if not paths:
            return
        p = paths[0]
        try:
            st = os.stat(p)
        except OSError as e:
            self._error(str(e)); return
        is_dir = os.path.isdir(p)
        du = shutil.disk_usage(p) if is_dir else None
        dev, mount, fstype = self._mount_info(p)
        name = os.path.basename(p.rstrip("/")) or p
        if p == HOME:
            name = "المنزل"
        d = Gtk.Dialog(title="خصائص %s" % name,
                       transient_for=self, modal=True)
        d.set_default_size(520, 560)
        d.add_buttons("إغلاق", Gtk.ResponseType.CLOSE)
        nb = Gtk.Notebook()
        d.get_content_area().pack_start(nb, True, True, 0)

        def page(title):
            box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL,
                          spacing=8)
            box.set_margin_top(12); box.set_margin_start(14)
            box.set_margin_end(14); box.set_margin_bottom(12)
            nb.append_page(box, Gtk.Label(label=title))
            return box

        def row(box, label, value):
            hb = Gtk.Box(spacing=10)
            lab = Gtk.Label(label=label, xalign=0)
            lab.set_size_request(170, -1)
            hb.pack_start(lab, False, False, 0)
            val = Gtk.Label(label=str(value), xalign=0)
            val.set_selectable(True); val.set_line_wrap(True)
            hb.pack_start(val, True, True, 0)
            box.pack_start(hb, False, False, 0)

        # General + donut of used/free (real disk numbers)
        g = page("عام")
        row(g, "الاسم", name)
        row(g, "النوع", self._type_text(p))
        row(g, "الموقع", display_path(os.path.dirname(
            p.rstrip("/")) or "/"))
        if du:
            row(g, "نظام الملفات", fstype or "غير معروف")
            area = Gtk.DrawingArea(); area.set_size_request(170, 170)
            frac = (du.total - du.free) / du.total if du.total else 0
            def draw(_a, cr, frac=frac):
                import math
                cr.set_line_width(34)
                cr.set_source_rgb(0.90, 0.90, 0.90)
                cr.arc(85, 85, 62, 0, 2 * math.pi); cr.stroke()
                cr.set_source_rgb(0.35, 0.23, 0.99)
                cr.arc(85, 85, 62, -math.pi / 2,
                       -math.pi / 2 + 2 * math.pi * frac)
                cr.stroke()
                cr.set_source_rgb(0.1, 0.1, 0.1)
                cr.select_font_face("Cairo")
                cr.set_font_size(20)
                text = "%d%%" % round(frac * 100)
                ext = cr.text_extents(text)
                cr.move_to(85 - ext.width / 2, 85 + ext.height / 2)
                cr.show_text(text)
                return False
            area.connect("draw", draw)
            hb = Gtk.Box(spacing=14)
            hb.pack_start(area, False, False, 0)
            vb = Gtk.Box(orientation=Gtk.Orientation.VERTICAL,
                         spacing=6)
            vb.set_valign(Gtk.Align.CENTER)
            for lab, val in (
                    ("المساحة المستعملة", human(du.total - du.free)),
                    ("المساحة الحرة", human(du.free)),
                    ("السعة", human(du.total))):
                vb.pack_start(Gtk.Label(
                    label="%s : %s" % (lab, val), xalign=0),
                    False, False, 0)
            hb.pack_start(vb, True, True, 0)
            g.pack_start(hb, False, False, 0)
        else:
            row(g, "الحجم", human(st.st_size))
        row(g, "تاريخ التعديل", datetime.datetime.fromtimestamp(
            st.st_mtime).strftime("%Y-%m-%d %H:%M"))

        # Outils: real maintenance actions, honest output
        o = page("أدوات")
        out_lab = Gtk.Label(xalign=0); out_lab.set_line_wrap(True)
        def run_tool(cmd):
            r = subprocess.run(cmd, shell=True, capture_output=True,
                               text=True, timeout=120)
            out_lab.set_text((r.stdout + r.stderr).strip()[:600]
                             or "تم")
        for label, cmd in (
                ("فحص الأخطاء",
                 "fsck -n %s 2>&1 | head -5" % shlex.quote(dev or p)),
                ("تحسين (TRIM)",
                 "fstrim -v %s 2>&1" % shlex.quote(mount or p)),
                ("تنظيف (سلة المهملات)",
                 "du -sh %s 2>/dev/null" % shlex.quote(TRASH_FILES))):
            b = Gtk.Button(label=label)
            b.connect("clicked", lambda _b, c=cmd: run_tool(c))
            o.pack_start(b, False, False, 0)
        o.pack_start(out_lab, False, False, 6)

        # Hardware
        m = page("العتاد")
        row(m, "الجهاز", dev or "غير معروف")
        row(m, "نقطة التركيب", mount or display_path(p))
        row(m, "نظام الملفات", fstype or "غير معروف")
        model = ""
        base = os.path.basename(dev or "")
        for cand in ("/sys/class/block/%s/device/model" % base,
                     "/sys/block/%s/device/model" % base):
            if os.path.exists(cand):
                model = open(cand).read().strip(); break
        row(m, "الطراز", model or "غير منشور في هاد الجهاز")

        # Sharing: real symlink into the shared folder
        sh = page("مشاركة")
        shared_link = "/mnt/mudif-shared/" + name
        shared = os.path.islink(shared_link)
        row(sh, "المجلد المشترك",
            "مشترك" if shared else "ماشي مشترك")
        def toggle_share(_b):
            try:
                if os.path.islink(shared_link):
                    os.unlink(shared_link)
                else:
                    os.makedirs("/mnt/mudif-shared", exist_ok=True)
                    os.symlink(p, shared_link)
                d.destroy(); self._properties([p])
            except OSError as e:
                self._error("المشاركة فشلات: %s" % e.strerror)
        b = Gtk.Button(label="إيقاف المشاركة" if shared
                       else "مشاركة هذا المجلد")
        b.connect("clicked", toggle_share)
        sh.pack_start(b, False, False, 0)

        # Security: real permissions grid
        sec = page("الأمان")
        row(sec, "الأذونات", stat.filemode(st.st_mode))
        checks = {}
        grid = Gtk.Grid(column_spacing=12, row_spacing=6)
        for r, (label, bits) in enumerate(
                (("المالك", (stat.S_IRUSR, stat.S_IWUSR,
                                   stat.S_IXUSR)),
                 ("المجموعة", (stat.S_IRGRP, stat.S_IWGRP,
                             stat.S_IXGRP)),
                 ("الآخرون", (stat.S_IROTH, stat.S_IWOTH,
                             stat.S_IXOTH)))):
            grid.attach(Gtk.Label(label=label), 0, r, 1, 1)
            for c, (nm, bit) in enumerate(
                    zip(("قراءة", "كتابة", "تنفيذ"), bits),
                    start=1):
                cb = Gtk.CheckButton(label=nm)
                cb.set_active(bool(st.st_mode & bit))
                checks[bit] = cb
                grid.attach(cb, c, r, 1, 1)
        sec.pack_start(grid, False, False, 0)
        def apply_perms(_b):
            if is_protected(p):
                self._error("ما يمكنش تبديل أذونات ملف نظام محمي")
                return
            mode = 0
            for bit, cb in checks.items():
                if cb.get_active():
                    mode |= bit
            try:
                os.chmod(p, mode)
            except OSError as e:
                self._error("الأذونات فشلات: %s" % e.strerror)
        b = Gtk.Button(label="تطبيق")
        b.connect("clicked", apply_perms)
        sec.pack_start(b, False, False, 0)

        # Versions: real previous copies in Trash, honest if none
        v = page("الإصدارات السابقة")
        versions = []
        if os.path.isdir(TRASH_FILES):
            versions = [f for f in os.listdir(TRASH_FILES)
                        if f.startswith(name)]
        if versions:
            for f in versions:
                row(v, f, human(os.path.getsize(
                    os.path.join(TRASH_FILES, f))))
        else:
            v.pack_start(Gtk.Label(
                label="لا توجد إصدارات سابقة.",
                xalign=0), False, False, 0)

        # Quota: real usage vs a saved limit
        q = page("الحصة")
        cfg = os.path.expanduser("~/.config/mudif-quota.json")
        try:
            quotas = json.load(open(cfg, encoding="utf-8"))
        except Exception:
            quotas = {}
        used = du.total - du.free if du else st.st_size
        row(q, "المستعمل", human(used))
        entry = Gtk.Entry()
        entry.set_text(str(quotas.get(p, "")))
        entry.set_placeholder_text("الحد بالجيجابايت (فارغ = بلا حد)")
        q.pack_start(entry, False, False, 0)
        def save_quota(_b):
            try:
                quotas[p] = float(entry.get_text())
            except ValueError:
                quotas.pop(p, None)
            os.makedirs(os.path.dirname(cfg), exist_ok=True)
            json.dump(quotas, open(cfg, "w", encoding="utf-8"))
            d.destroy(); self._properties([p])
        b = Gtk.Button(label="حفظ الحصة")
        b.connect("clicked", save_quota)
        q.pack_start(b, False, False, 0)
        if quotas.get(p):
            frac = min(1.0, used / (quotas[p] * 1024 ** 3))
            pb = Gtk.ProgressBar(fraction=frac)
            pb.set_text("%d%% من الحصة" % round(frac * 100))
            pb.set_show_text(True)
            q.pack_start(pb, False, False, 0)
        d.show_all()
        d.run(); d.destroy()

    # ---------- drag and drop / keys ----------
    def _drag_get(self, _view, _ctx, data, _info, _time):
        uris = [Gio.File.new_for_path(p).get_uri()
                for p in self._selected_paths()]
        data.set_uris(uris)

    def _drag_received(self, _view, ctx, _x, _y, data, _info, _time):
        target = self._target_dir()
        move = bool(ctx and ctx.get_selected_action() == Gdk.DragAction.MOVE)
        for uri in data.get_uris() or []:
            src = Gio.File.new_for_uri(uri).get_path()
            if not src or not os.path.lexists(src):
                continue
            if os.path.isdir(src) and (os.path.realpath(target) == os.path.realpath(src)
                    or os.path.realpath(target).startswith(
                    os.path.realpath(src) + os.sep)):
                self._error("ما يمكنش سحب مجلد داخل نفسو"); continue
            if os.path.realpath(os.path.dirname(src.rstrip("/"))) == os.path.realpath(target):
                continue
            dest = unique_dest(target, os.path.basename(src.rstrip("/")))
            try:
                if move:
                    if is_protected(src):
                        raise PermissionError("ملف نظام محمي")
                    shutil.move(src, dest)
                    self.undo_stack.append(("move", dest, src))
                else:
                    self._atomic_copy(src, dest)
                    self.undo_stack.append(("create", dest))
            except Exception as e:
                self._error(f"السحب فشل: {e}")
        self._render()

    def _keys(self, _w, event):
        focus = self.get_focus()
        if isinstance(focus, (Gtk.Entry, Gtk.TextView)):
            return False
        ctrl = event.state & Gdk.ModifierType.CONTROL_MASK
        shift = event.state & Gdk.ModifierType.SHIFT_MASK
        key = Gdk.keyval_name(event.keyval).lower()
        if ctrl and key == "c":
            self._clip(False); return True
        if ctrl and key == "x":
            self._clip(True); return True
        if ctrl and key == "v":
            self._paste(); return True
        if ctrl and key == "a":
            self._select_all(); return True
        if ctrl and key == "z":
            self._undo(); return True
        if ctrl and key == "n":
            self._new_window(); return True
        if ctrl and key == "f":
            self.search.grab_focus(); return True
        if ctrl and shift and key == "n":
            self._new_item(True); return True
        if key == "delete":
            if shift:
                self._delete_permanent()
            else:
                self._trash_selected()
            return True
        if key == "f2":
            self._rename(); return True
        if key == "f5":
            self._render(); return True
        if key == "backspace":
            self._up(); return True
        if key == "menu" or (shift and key == "f10"):
            self._context_menu(None); return True
        return False

# ---------- Photo viewer (dark, like the owner's picture) ----------
class PhotoViewer(Gtk.Window):
    def __init__(self, parent, path):
        super().__init__(title="%s — %s" % (APP_NAME,
                                            os.path.basename(path)))
        self.set_default_size(1100, 700)
        self.path = path
        self.zoom = None  # None = fit
        folder = os.path.dirname(path)
        self.files = sorted(
            os.path.join(folder, f) for f in os.listdir(folder)
            if (mimetypes.guess_type(f)[0] or "").startswith("image/"))
        if path not in self.files:
            self.files = [path]
        self.idx = self.files.index(path)
        css = Gtk.CssProvider()
        css.load_from_data(b"""
        window{background:#111} label{color:#eee}
        .bar{background:#1b1b1b;padding:6px}
        .bar button{background:transparent;border:none;box-shadow:none;color:#eee;padding:6px 10px}
        .bar button:hover{background:#333;border-radius:6px}
        """)
        Gtk.StyleContext.add_provider_for_screen(
            self.get_screen(), css,
            Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)
        root = Gtk.Box(orientation=Gtk.Orientation.VERTICAL)
        top = Gtk.Box(spacing=2); top.get_style_context().add_class("bar")
        for label, cb in (("تعديل", self._edit), ("تدوير", self._rotate),
                          ("حذف", self._delete),
                          ("مفضلة", self._favorite),
                          ("معلومات", self._info),
                          ("طباعة", self._print),
                          ("مشاركة", self._share)):
            b = Gtk.Button(label=label)
            b.connect("clicked", lambda _b, c=cb: c())
            top.pack_start(b, False, False, 0)
        self.title_lab = Gtk.Label()
        top.pack_end(self.title_lab, False, False, 8)
        root.pack_start(top, False, False, 0)
        self.image = Gtk.Image()
        ev = Gtk.EventBox(); ev.add(self.image)
        ev.connect("button-press-event", self._click)
        self.scroll = Gtk.ScrolledWindow()
        self.scroll.add(ev)
        root.pack_start(self.scroll, True, True, 0)
        bottom = Gtk.Box(spacing=2)
        bottom.get_style_context().add_class("bar")
        for label, cb in (("السابق", lambda: self._step(-1)),
                          ("التالي", lambda: self._step(1)),
                          ("تصغير", lambda: self._zoom_by(0.8)),
                          ("تكبير", lambda: self._zoom_by(1.25)),
                          ("ملاءمة", self._fit),
                          ("شاشة كاملة", self._fullscreen)):
            b = Gtk.Button(label=label)
            b.connect("clicked", lambda _b, c=cb: c())
            bottom.pack_start(b, False, False, 0)
        self.zoom_lab = Gtk.Label(label="82%")
        bottom.pack_end(self.zoom_lab, False, False, 8)
        root.pack_start(bottom, False, False, 0)
        self.add(root)
        self.connect("key-press-event", self._keys)
        self._load()
        self.show_all()

    def _pixbuf(self):
        return GdkPixbuf.Pixbuf.new_from_file(self.files[self.idx])

    def _load(self):
        self.path = self.files[self.idx]
        self.set_title("%s — %s" % (APP_NAME,
                                    os.path.basename(self.path)))
        self.title_lab.set_text(os.path.basename(self.path))
        self._render()

    def _render(self):
        try:
            pix = self._pixbuf()
        except Exception as e:
            self.title_lab.set_text("ما تقدرش تفتح الصورة: %s" % e)
            return
        alloc = self.scroll.get_allocation()
        aw = max(200, alloc.width - 4); ah = max(200, alloc.height - 4)
        fit = min(aw / pix.get_width(), ah / pix.get_height(), 1.0)
        if self.zoom is None:
            self.zoom = fit
        z = self.zoom
        scaled = pix.scale_simple(max(1, int(pix.get_width() * z)),
                                  max(1, int(pix.get_height() * z)),
                                  GdkPixbuf.InterpType.BILINEAR)
        self.image.set_from_pixbuf(scaled)
        self.zoom_lab.set_text("%d%%" % round(z * 100))

    def _fit(self):
        self.zoom = None; self._render()

    def _zoom_by(self, f):
        self.zoom = min(8.0, max(0.05, (self.zoom or 1.0) * f))
        self._render()

    def _step(self, d):
        self.idx = (self.idx + d) % len(self.files)
        self.zoom = None; self._load()

    def _click(self, _w, event):
        if event.type == Gdk.EventType.DOUBLE_BUTTON_PRESS:
            self._fullscreen()

    def _fullscreen(self):
        if self.get_window().get_state() & Gdk.WindowState.FULLSCREEN:
            self.unfullscreen()
        else:
            self.fullscreen()
        GLib.timeout_add(300, lambda: self._fit() or False)

    def _keys(self, _w, event):
        key = Gdk.keyval_name(event.keyval)
        if key in ("Right", "space"):
            self._step(1)
        elif key == "Left":
            self._step(-1)
        elif key in ("plus", "equal"):
            self._zoom_by(1.25)
        elif key == "minus":
            self._zoom_by(0.8)
        elif key == "Escape":
            self.unfullscreen()
        return False

    def _save_pix(self, pix):
        fmt = "png" if self.path.lower().endswith(".png") else "jpeg"
        pix.savev(self.path, fmt, [], [])
        self.zoom = None; self._render()

    def _rotate(self):
        self._save_pix(self._pixbuf().rotate_simple(
            GdkPixbuf.PixbufRotation.CLOCKWISE))

    def _edit(self):
        d = Gtk.Dialog(title="تعديل الصورة", transient_for=self,
                       modal=True)
        d.add_buttons("إغلاق", Gtk.ResponseType.CLOSE)
        box = d.get_content_area(); box.set_spacing(6)
        for label, cb in (
                ("تدوير يمين", self._rotate),
                ("تدوير يسار", lambda: self._save_pix(
                    self._pixbuf().rotate_simple(
                        GdkPixbuf.PixbufRotation.COUNTERCLOCKWISE))),
                ("قلب أفقي", lambda: self._save_pix(
                    self._pixbuf().flip(True))),
                ("قلب عمودي", lambda: self._save_pix(
                    self._pixbuf().flip(False)))):
            b = Gtk.Button(label=label)
            b.connect("clicked", lambda _b, c=cb: c())
            box.pack_start(b, False, False, 0)
        d.show_all(); d.run(); d.destroy()

    def _delete(self):
        os.makedirs(TRASH_FILES, exist_ok=True)
        dest = unique_dest(TRASH_FILES, os.path.basename(self.path))
        shutil.move(self.path, dest)
        del self.files[self.idx]
        if not self.files:
            self.destroy(); return
        self.idx %= len(self.files); self.zoom = None; self._load()

    def _favorite(self):
        cfg = os.path.expanduser("~/.config/mudif-favorites.json")
        try:
            favs = json.load(open(cfg, encoding="utf-8"))
        except Exception:
            favs = []
        if self.path in favs:
            favs.remove(self.path); msg = "تحيدات من المفضلة"
        else:
            favs.append(self.path); msg = "تزادت للمفضلة"
        os.makedirs(os.path.dirname(cfg), exist_ok=True)
        json.dump(favs, open(cfg, "w", encoding="utf-8"),
                  ensure_ascii=False)
        self.title_lab.set_text(msg)

    def _info(self):
        pix = self._pixbuf(); st = os.stat(self.path)
        d = Gtk.MessageDialog(
            transient_for=self, modal=True,
            text="%s\n%s × %s\nالحجم: %s\nالتاريخ: %s" % (
                os.path.basename(self.path), pix.get_width(),
                pix.get_height(), human(st.st_size),
                datetime.datetime.fromtimestamp(
                    st.st_mtime).strftime("%Y-%m-%d %H:%M")))
        d.add_buttons("إغلاق", Gtk.ResponseType.CLOSE)
        d.run(); d.destroy()

    def _print(self):
        pix = self._pixbuf()
        op = Gtk.PrintOperation()
        def draw(_op, ctx, _page):
            cr = ctx.get_cairo_context()
            scale = min(ctx.get_width() / pix.get_width(),
                        ctx.get_height() / pix.get_height())
            cr.scale(scale, scale)
            Gdk.cairo_set_source_pixbuf(cr, pix, 0, 0)
            cr.paint()
        op.connect("draw-page", draw)
        op.set_n_pages(1)
        op.run(Gtk.PrintOperationAction.PRINT_DIALOG, self)

    def _share(self):
        clip = Gtk.Clipboard.get(Gdk.SELECTION_CLIPBOARD)
        clip.set_text(self.path, -1); clip.store()
        self.title_lab.set_text("تنسخ مسار الصورة للمشاركة")


# ---------- Media Player (video + audio, like the picture) ----------
class MediaPlayer(Gtk.Window):
    def __init__(self, parent, path, audio_only=False):
        super().__init__(title="%s — %s" % (
            APP_NAME, os.path.basename(path)))
        self.set_default_size(1000, 620)
        self.path = path; self.audio_only = audio_only
        folder = os.path.dirname(path)
        exts = (".mp3", ".wav", ".ogg", ".flac", ".m4a") if audio_only \
            else (".mp4", ".mkv", ".webm", ".avi", ".mov")
        self.files = sorted(os.path.join(folder, f)
                            for f in os.listdir(folder)
                            if f.lower().endswith(exts))
        if path not in self.files:
            self.files = [path]
        self.idx = self.files.index(path)
        self.pos = 0.0; self.playing = False; self.volume = 80
        self.duration = self._probe_duration(path)
        self.vproc = None; self.aproc = None; self.gen = 0
        self.subs = self._load_subs(path); self.subs_on = True
        css = Gtk.CssProvider()
        css.load_from_data(b"""
        window{background:#111} label{color:#eee}
        .bar{background:#1b1b1b;padding:6px}
        .bar button{background:transparent;border:none;box-shadow:none;color:#eee;padding:6px 10px}
        .bar button:hover{background:#333;border-radius:6px}
        scale trough{background:#444} scale highlight{background:#0081FF}
        """)
        Gtk.StyleContext.add_provider_for_screen(
            self.get_screen(), css,
            Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)
        root = Gtk.Box(orientation=Gtk.Orientation.VERTICAL)
        self.screen = Gtk.Image()
        self.screen.set_size_request(960, 420)
        root.pack_start(self.screen, True, True, 0)
        self.sub_lab = Gtk.Label()
        root.pack_start(self.sub_lab, False, False, 2)
        self.title_lab = Gtk.Label(
            label=os.path.basename(path))
        root.pack_start(self.title_lab, False, False, 2)
        prog = Gtk.Box(spacing=8)
        prog.get_style_context().add_class("bar")
        self.time_lab = Gtk.Label(label="0:00")
        self.scale = Gtk.Scale.new_with_range(
            Gtk.Orientation.HORIZONTAL, 0, max(1, self.duration), 1)
        self.scale.set_draw_value(False)
        self.scale.connect("change-value", self._seek)
        self.dur_lab = Gtk.Label(label=self._fmt(self.duration))
        prog.pack_start(self.time_lab, False, False, 0)
        prog.pack_start(self.scale, True, True, 0)
        prog.pack_start(self.dur_lab, False, False, 0)
        root.pack_start(prog, False, False, 0)
        bar = Gtk.Box(spacing=2); bar.get_style_context().add_class("bar")
        for label, cb in (
                ("⏮ السابق", lambda: self._step(-1)),
                ("-30", lambda: self._jump(-30)),
                ("-10", lambda: self._jump(-10)),
                ("▶ تشغيل", self._toggle),
                ("+10", lambda: self._jump(10)),
                ("+30", lambda: self._jump(30)),
                ("التالي ⏭", lambda: self._step(1)),
                ("ترجمة", self._toggle_subs),
                ("شاشة كاملة", self._fullscreen)):
            b = Gtk.Button(label=label)
            if "تشغيل" in label:
                self.play_btn = b
            b.connect("clicked", lambda _b, c=cb: c())
            bar.pack_start(b, False, False, 0)
        bar.pack_start(Gtk.Label(label="الصوت"), False, False, 4)
        vol = Gtk.Scale.new_with_range(
            Gtk.Orientation.HORIZONTAL, 0, 100, 1)
        vol.set_value(self.volume); vol.set_size_request(110, -1)
        vol.set_draw_value(False)
        vol.connect("value-changed", self._volume)
        bar.pack_start(vol, False, False, 0)
        root.pack_start(bar, False, False, 0)
        self.add(root)
        self.connect("destroy", self._stop)
        self._cover()
        GLib.timeout_add(500, self._tick)
        self.show_all()
        self._play(0)

    def _fmt(self, sec):
        sec = int(sec or 0)
        return "%d:%02d" % (sec // 60, sec % 60)

    def _probe_duration(self, path):
        try:
            out = subprocess.run(
                ["ffprobe", "-v", "error", "-show_entries",
                 "format=duration", "-of", "csv=p=0", path],
                capture_output=True, text=True, timeout=10)
            return float(out.stdout.strip() or 0)
        except Exception:
            return 0

    def _load_subs(self, path):
        srt = os.path.splitext(path)[0] + ".srt"
        subs = []
        if os.path.exists(srt):
            text = open(srt, encoding="utf-8",
                        errors="ignore").read()
            for block in re.split(r"\n\s*\n", text):
                m = re.search(
                    r"(\d+):(\d+):(\d+)[,.](\d+)\s*-->\s*"
                    r"(\d+):(\d+):(\d+)[,.](\d+)\s*\n(.*)",
                    block, re.S)
                if m:
                    g = [int(x) for x in m.groups()[:8]]
                    start = g[0] * 3600 + g[1] * 60 + g[2] + g[3] / 1000
                    end = g[4] * 3600 + g[5] * 60 + g[6] + g[7] / 1000
                    subs.append((start, end,
                                 m.group(9).replace("\n", " ")))
        return subs

    def _cover(self):
        if not self.audio_only:
            return
        cover = "/tmp/mudif-cover-%d.png" % os.getpid()
        subprocess.run(
            ["ffmpeg", "-y", "-v", "error", "-i", self.path,
             "-an", "-vframes", "1", cover],
            capture_output=True, timeout=15)
        if os.path.exists(cover) and os.path.getsize(cover) > 0:
            pix = GdkPixbuf.Pixbuf.new_from_file_at_scale(
                cover, 360, 360, True)
        else:
            theme = Gtk.IconTheme.get_default()
            pix = theme.load_icon("audio-x-generic", 256, 0)
        self.screen.set_from_pixbuf(pix)

    def _stop_procs(self):
        for proc in (self.vproc, self.aproc):
            if proc and proc.poll() is None:
                proc.terminate()
        self.vproc = self.aproc = None

    def _stop(self, *_):
        self.gen += 1; self._stop_procs()

    def _play(self, pos):
        self._stop_procs()
        self.gen += 1; gen = self.gen
        self.pos = max(0.0, pos); self.started = time.time()
        self.playing = True
        self.play_btn.set_label("⏸ إيقاف")
        # Audio: ffplay real playback with volume.
        self.aproc = subprocess.Popen(
            ["ffplay", "-nodisp", "-autoexit", "-loglevel", "error",
             "-ss", str(self.pos), "-volume", str(self.volume),
             self.path],
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        if not self.audio_only:
            # Video frames: ffmpeg rawvideo pipe into the window.
            probe = subprocess.run(
                ["ffprobe", "-v", "error", "-select_streams", "v:0",
                 "-show_entries", "stream=width,height",
                 "-of", "csv=p=0", self.path],
                capture_output=True, text=True, timeout=10)
            try:
                w0, h0 = [int(x) for x in
                          probe.stdout.strip().split(",")[:2]]
            except Exception:
                w0, h0 = 960, 540
            w = 960; h = max(2, int(h0 * w / max(1, w0)) // 2 * 2)
            self.vproc = subprocess.Popen(
                ["ffmpeg", "-v", "error", "-ss", str(self.pos),
                 "-i", self.path, "-an", "-vf",
                 "scale=%d:%d,fps=20" % (w, h),
                 "-f", "rawvideo", "-pix_fmt", "rgb24", "-"],
                stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
            import threading
            threading.Thread(target=self._frames,
                             args=(gen, w, h), daemon=True).start()

    def _frames(self, gen, w, h):
        size = w * h * 3
        while gen == self.gen and self.vproc:
            data = self.vproc.stdout.read(size)
            if len(data) < size:
                break
            pix = GdkPixbuf.Pixbuf.new_from_bytes(
                GLib.Bytes.new(data), GdkPixbuf.Colorspace.RGB,
                False, 8, w, h, w * 3)
            GLib.idle_add(self.screen.set_from_pixbuf, pix)

    def _toggle(self):
        if self.playing:
            self.pos = self._now(); self.playing = False
            self.gen += 1; self._stop_procs()
            self.play_btn.set_label("▶ تشغيل")
        else:
            self._play(self.pos)

    def _now(self):
        if self.playing:
            return min(self.duration or 1e9,
                       self.pos + time.time() - self.started)
        return self.pos

    def _jump(self, delta):
        self._play(min(max(0, self._now() + delta),
                       max(0, self.duration - 1)))

    def _seek(self, _scale, _scroll, value):
        self._play(value)
        return True

    def _step(self, d):
        self.idx = (self.idx + d) % len(self.files)
        self.path = self.files[self.idx]
        self.duration = self._probe_duration(self.path)
        self.scale.set_range(0, max(1, self.duration))
        self.dur_lab.set_text(self._fmt(self.duration))
        self.title_lab.set_text(os.path.basename(self.path))
        self.set_title("%s — %s" % (APP_NAME,
                                    os.path.basename(self.path)))
        self.subs = self._load_subs(self.path)
        self._cover()
        self._play(0)

    def _volume(self, scale):
        self.volume = int(scale.get_value())
        if self.playing:
            self._play(self._now())

    def _toggle_subs(self):
        self.subs_on = not self.subs_on
        if not self.subs_on:
            self.sub_lab.set_text("")
        elif not self.subs:
            self.sub_lab.set_text("ما كايناش ترجمة لهاد الملف")

    def _fullscreen(self):
        if self.get_window().get_state() & Gdk.WindowState.FULLSCREEN:
            self.unfullscreen()
        else:
            self.fullscreen()

    def _tick(self):
        now = self._now()
        self.time_lab.set_text(self._fmt(now))
        if self.playing:
            self.scale.set_value(now)
            if self.subs_on:
                text = ""
                for start, end, line in self.subs:
                    if start <= now <= end:
                        text = line; break
                self.sub_lab.set_text(text)
            if self.duration and now >= self.duration - 0.3:
                self._step(1)
        return True


if __name__ == "__main__":
    Explorer(sys.argv[1] if len(sys.argv) > 1 else None)
    Gtk.main()
