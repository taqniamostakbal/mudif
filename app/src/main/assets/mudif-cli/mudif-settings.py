#!/usr/bin/env python3
# Mudif Settings (p292): Deepin Control Center shape and order,
# every control applies a real change (appearance.json, pactl,
# setxkbmap, mimeapps, gtk settings, Android request bridge, apt).
import gi, json, os, re, subprocess, sys, time
gi.require_version("Gtk", "3.0")
from gi.repository import Gtk, GLib, GdkPixbuf
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from mudif_common import (ACCENTS, appearance, apply_css, fade_in,
                          is_dark, lang, lan_ip, request,
                          save_appearance, t, terminal, which)

HOME = os.path.expanduser("~")
PCMANFM = os.path.join(HOME, ".config/pcmanfm-qt/lxqt/settings.conf")
NOTIF_FILE = os.path.expanduser("~/.config/mudif/notifications.json")
VERSION = "0.3.0 (p292)"

def conf_put(path, key, value, section="Desktop"):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    try:
        text = open(path, encoding="utf-8").read()
    except OSError:
        text = ""
    if "[%s]" % section not in text:
        text = text.rstrip() + "\n[%s]\n" % section
    if re.search(r"^%s=" % re.escape(key), text, re.M):
        text = re.sub(r"^%s=.*$" % re.escape(key),
                      "%s=%s" % (key, value), text, flags=re.M)
    else:
        text = text.replace("[%s]" % section,
                            "[%s]\n%s=%s" % (section, key, value), 1)
    open(path, "w", encoding="utf-8").write(text)

def sh(cmd):
    return subprocess.run(["bash", "-lc", cmd], capture_output=True,
                          text=True, timeout=10).stdout.strip()

def restart_desktop():
    subprocess.run(["pkill", "-f", "pcmanfm-qt --desktop"])
    GLib.timeout_add(500, lambda: subprocess.Popen(
        ["pcmanfm-qt", "--desktop", "--profile=lxqt"],
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL) or False)

class Settings(Gtk.Window):
    # Deepin order from the reference photos.
    CATS = [
        ("accounts", "الحسابات", "Accounts", "avatar-default"),
        ("cloud", "حساب السحابة", "Cloud Account", "folder-cloud"),
        ("display", "العرض", "Display", "video-display"),
        ("biometric", "المصادقة الحيوية", "Biometric Authentication",
         "fingerprint"),
        ("defaults", "التطبيقات الافتراضية", "Default Applications",
         "preferences-desktop-default-applications"),
        ("personal", "التخصيص", "Personalization", "preferences-desktop-theme"),
        ("network", "الشبكة", "Network", "network-wireless"),
        ("notification", "الإشعارات", "Notification",
         "preferences-system-notifications"),
        ("bluetooth", "بلوتوث", "Bluetooth", "bluetooth"),
        ("sound", "الصوت", "Sound", "audio-volume-high"),
        ("datetime", "التاريخ والوقت", "Date and Time", "clock"),
        ("power", "الطاقة", "Power", "battery-full"),
        ("mouse", "الفأرة", "Mouse", "input-mouse"),
        ("keyboard", "لوحة المفاتيح واللغة", "Keyboard and Language",
         "input-keyboard"),
        ("general", "الإعدادات العامة", "General Settings",
         "preferences-system"),
        ("updates", "التحديثات", "Updates", "software-update-available"),
        ("about", "حول هذا الجهاز", "About This PC", "computer"),
    ]

    def __init__(self, start="accounts"):
        super().__init__(title=t("settings"))
        try:
            from gi.repository import Gdk as _Gdk
            _geo = _Gdk.Display.get_default().get_primary_monitor().get_geometry()
            self.set_default_size(min(940, _geo.width - 24), min(580, _geo.height - 70))
        except Exception:
            self.set_default_size(940, 580)
        self.cfg = apply_css(Gtk)
        self.history = []
        root = Gtk.Box(spacing=0)
        self.add(root)
        side = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=2)
        side.get_style_context().add_class("side")
        side.set_size_request(262, -1)
        head = Gtk.Box(spacing=6)
        logo = Gtk.Image.new_from_icon_name("preferences-system",
                                            Gtk.IconSize.LARGE_TOOLBAR)
        head.pack_start(logo, False, False, 4)
        self.back_btn = Gtk.Button(label="‹")
        self.back_btn.get_style_context().add_class("ghost")
        self.back_btn.connect("clicked", lambda _b: self._back())
        head.pack_start(self.back_btn, False, False, 0)
        side.pack_start(head, False, False, 6)
        self.stack = Gtk.Stack()
        self.stack.set_transition_type(
            Gtk.StackTransitionType.SLIDE_LEFT_RIGHT)
        self.stack.set_transition_duration(
            280 if self.cfg.get("animations", True) else 0)
        self.nav = {}
        builders = {k: getattr(self, "_" + k) for k, *_ in self.CATS}
        scroll_side = Gtk.ScrolledWindow()
        scroll_side.set_policy(Gtk.PolicyType.NEVER,
                               Gtk.PolicyType.AUTOMATIC)
        nav_box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=2)
        nav_box.set_valign(Gtk.Align.START)
        for key, ar, en, icon in self.CATS:
            self.stack.add_named(builders[key](), key)
            b = Gtk.Button()
            row = Gtk.Box(spacing=10)
            row.pack_start(Gtk.Image.new_from_icon_name(
                icon, Gtk.IconSize.LARGE_TOOLBAR), False, False, 2)
            lab = Gtk.Label(label=ar if lang() != "en" else en)
            lab.set_xalign(0)
            row.pack_start(lab, True, True, 0)
            b.add(row); b.set_size_request(-1, 46)
            b.connect("clicked", lambda _b, k=key: self._go(k))
            nav_box.pack_start(b, False, False, 0)
            self.nav[key] = b
        scroll_side.add(nav_box)
        side.pack_start(scroll_side, True, True, 0)
        root.pack_start(side, False, False, 0)
        right = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8)
        for m in ("start", "end", "top", "bottom"):
            getattr(right, "set_margin_" + m)(14)
        top = Gtk.Box(spacing=8)
        self.search = Gtk.SearchEntry()
        self.search.get_style_context().add_class("search")
        self.search.set_placeholder_text(
            "بحث" if lang() != "en" else "Search")
        self.search.set_size_request(340, -1)
        self.search.connect("search-changed", self._on_search)
        top.pack_start(self.search, False, False, 0)
        top.pack_start(Gtk.Box(), True, True, 0)
        dots = Gtk.MenuButton(label="•••")
        dots.get_style_context().add_class("ghost")
        menu = Gtk.Menu()
        for label, cb in ((self._ar("حول مضيف", "About Mudif"),
                           lambda: self._go("about")),
                          (self._ar("إعادة المظهر الافتراضي",
                                    "Reset appearance"),
                           self._reset_appearance)):
            item = Gtk.MenuItem(label=label)
            item.connect("activate", lambda _i, c=cb: c())
            menu.append(item)
        menu.show_all(); dots.set_popup(menu)
        top.pack_start(dots, False, False, 0)
        right.pack_start(top, False, False, 0)
        scroll = Gtk.ScrolledWindow()
        scroll.set_policy(Gtk.PolicyType.NEVER, Gtk.PolicyType.AUTOMATIC)
        scroll.add(self.stack)
        right.pack_start(scroll, True, True, 0)
        root.pack_start(right, True, True, 0)
        self.current = None
        self._go(start if start in self.nav else "accounts")
        self.connect("destroy", Gtk.main_quit)
        self.show_all(); fade_in(self, GLib)

    def _ar(self, ar, en):
        return ar if lang() != "en" else en

    def _go(self, key, push=True):
        if push and self.current and self.current != key:
            self.history.append(self.current)
        self.current = key
        self.stack.set_visible_child_name(key)
        for k, b in self.nav.items():
            ctx = b.get_style_context()
            (ctx.add_class if k == key else ctx.remove_class)("active")

    def _back(self):
        if self.history:
            self._go(self.history.pop(), push=False)

    def _on_search(self, entry):
        q = entry.get_text().strip().lower()
        if not q:
            return
        for key, ar, en, _i in self.CATS:
            if q in ar.lower() or q in en.lower() or q in key:
                self._go(key); return

    def _reset_appearance(self):
        save_appearance(theme="light", accent="#0081FF",
                        transparency=0.2, window_effect=True)
        self._relaunch()

    def _relaunch(self):
        subprocess.Popen(["mudif-settings", self.current or "personal"])
        self.destroy()

    # ---------- building blocks (Deepin rows/cards) ----------
    def _page(self, title, desc=""):
        box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=10)
        lab = Gtk.Label(label=title); lab.get_style_context().add_class("title")
        lab.set_xalign(0); box.pack_start(lab, False, False, 2)
        if desc:
            d = Gtk.Label(label=desc); d.get_style_context().add_class("sub")
            d.set_xalign(0); d.set_line_wrap(True)
            box.pack_start(d, False, False, 0)
        return box

    def _card(self, box, title, desc="", *widgets):
        card = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8)
        card.get_style_context().add_class("card")
        if title:
            lab = Gtk.Label(label=title); lab.set_xalign(0)
            card.pack_start(lab, False, False, 0)
        if desc:
            d = Gtk.Label(label=desc); d.get_style_context().add_class("sub")
            d.set_xalign(0); d.set_line_wrap(True)
            card.pack_start(d, False, False, 0)
        for w in widgets:
            card.pack_start(w, False, False, 0)
        box.pack_start(card, False, False, 0)
        return card

    def _row(self, label, *widgets):
        row = Gtk.Box(spacing=10)
        row.get_style_context().add_class("rowcard")
        lab = Gtk.Label(label=label); lab.set_xalign(0)
        row.pack_start(lab, True, True, 0)
        for w in widgets:
            row.pack_start(w, False, False, 0)
        return row

    def _btn(self, label, cb, pill=True):
        b = Gtk.Button(label=label)
        b.get_style_context().add_class("pill" if pill else "ghost")
        b.set_valign(Gtk.Align.CENTER)
        b.connect("clicked", lambda _b: cb())
        return b

    def _switch(self, state, cb):
        s = Gtk.Switch(); s.set_active(bool(state))
        s.connect("notify::active", lambda sw, _p: cb(sw.get_active()))
        return s

    def _combo(self, items, active, cb):
        c = Gtk.ComboBoxText()
        for it in items:
            c.append_text(it)
        c.set_active(active if 0 <= active < len(items) else 0)
        c.connect("changed", lambda cbx: cb(cbx.get_active_text()))
        return c

    # ---------- Accounts + avatar picker (photo 1) ----------
    AVATARS = {
        "person": [("#F8BBD0", "avatar-default"), ("#FFE0B2", "avatar-default"),
                   ("#BBDEFB", "avatar-default"), ("#C8E6C9", "avatar-default"),
                   ("#D1C4E9", "avatar-default"), ("#FFCDD2", "avatar-default"),
                   ("#B2DFDB", "avatar-default"), ("#FFF9C4", "avatar-default"),
                   ("#F0F4C3", "avatar-default"), ("#D7CCC8", "avatar-default")],
        "animal": [("#FFE0B2", "face-cat"), ("#C8E6C9", "face-dog"),
                   ("#BBDEFB", "face-fish"), ("#F8BBD0", "face-bird"),
                   ("#FFF9C4", "face-bear"), ("#D1C4E9", "face-panda")],
        "expression": [("#FFF9C4", "face-smile"), ("#FFE0B2", "face-laugh"),
                       ("#BBDEFB", "face-cool"), ("#F8BBD0", "face-wink"),
                       ("#C8E6C9", "face-love"), ("#D1C4E9", "face-surprise")],
    }

    def _avatar_path(self):
        return os.path.join(HOME, ".config/mudif/avatar.json")

    def _accounts(self):
        box = self._page(self._ar("الحسابات", "Accounts"))
        try:
            av = json.load(open(self._avatar_path(), encoding="utf-8"))
        except Exception:
            av = {"color": "#C8E6C9", "icon": "avatar-default",
                  "name": "Mudif"}
        self._av = av
        head = Gtk.Box(spacing=16)
        self.avatar_img = Gtk.Image.new_from_icon_name(
            av.get("icon", "avatar-default"), Gtk.IconSize.DIALOG)
        self.avatar_img.set_pixel_size(96)
        head.pack_start(self.avatar_img, False, False, 8)
        name = Gtk.Entry(); name.set_text(av.get("name", "Mudif"))
        name.set_placeholder_text(self._ar("اسم المستخدم", "User name"))
        def save_name(_e):
            self._av["name"] = name.get_text().strip() or "Mudif"
            self._save_avatar()
        name.connect("activate", save_name)
        head.pack_start(name, False, False, 0)
        head.pack_start(self._btn(self._ar("تغيير الصورة", "Change picture"),
                                  self._avatar_dialog), False, False, 0)
        self._card(box, "", "", head)
        self._card(box, self._ar("مجلد المستخدم", "Home folder"), HOME,
                   self._btn(self._ar("فتح المجلد", "Open home"),
                             lambda: subprocess.Popen(
                                 ["pcmanfm-qt", HOME]), pill=False))
        return box

    def _save_avatar(self):
        os.makedirs(os.path.dirname(self._avatar_path()), exist_ok=True)
        json.dump(self._av, open(self._avatar_path(), "w",
                                 encoding="utf-8"), ensure_ascii=False)
        svg = ('<svg xmlns="http://www.w3.org/2000/svg" width="256" '
               'height="256"><rect width="256" height="256" rx="48" '
               'fill="%s"/><text x="128" y="150" font-size="110" '
               'text-anchor="middle" fill="#FFFFFF" '
               'font-family="Cairo">%s</text></svg>'
               % (self._av.get("color", "#C8E6C9"),
                  (self._av.get("name", "M") or "M")[0]))
        open(os.path.join(HOME, ".face"), "w", encoding="utf-8").write(svg)

    def _avatar_dialog(self):
        dlg = Gtk.Dialog(title=self._ar("صورة الحساب", "Account picture"),
                         parent=self, modal=True)
        dlg.set_default_size(760, 520)
        area = dlg.get_content_area()
        body = Gtk.Box(spacing=12)
        cats = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=4)
        cats.get_style_context().add_class("side")
        stack = Gtk.Stack()
        stack.set_transition_type(Gtk.StackTransitionType.CROSSFADE)
        stack.set_transition_duration(220)
        chosen = dict(self._av)
        labels = {"person": self._ar("شخص", "Person"),
                  "animal": self._ar("حيوان", "Animal"),
                  "expression": self._ar("تعبير", "Expression")}
        for cat, tiles in self.AVATARS.items():
            grid = Gtk.FlowBox(); grid.set_max_children_per_line(5)
            grid.set_selection_mode(Gtk.SelectionMode.NONE)
            head = Gtk.Label(label=self._ar("أسلوب ثلاثي", "Dimensional Style")
                             if cat == "person" else labels[cat])
            head.set_xalign(0)
            page = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8)
            page.pack_start(head, False, False, 0)
            for color, icon in tiles:
                b = Gtk.Button(); b.get_style_context().add_class("avatar-tile")
                img = Gtk.Image.new_from_icon_name(icon, Gtk.IconSize.DIALOG)
                img.set_pixel_size(64)
                b.add(img); b.set_size_request(92, 92)
                b.get_style_context().add_class("active") \
                    if chosen.get("color") == color else None
                def pick(_b, c=color, i=icon):
                    chosen.update(color=c, icon=i)
                b.connect("clicked", pick)
                grid.add(b)
            page.pack_start(grid, False, False, 0)
            stack.add_named(page, cat)
            cb = Gtk.Button(label=labels[cat])
            cb.connect("clicked",
                       lambda _b, c=cat: stack.set_visible_child_name(c))
            cats.pack_start(cb, False, False, 0)
        custom = Gtk.Button(label=self._ar("صورة مخصصة…", "Custom Picture…"))
        def pick_file(_b):
            fc = Gtk.FileChooserDialog(
                title=self._ar("اختيار صورة", "Choose picture"), parent=dlg,
                action=Gtk.FileChooserAction.OPEN)
            fc.add_buttons(Gtk.STOCK_CANCEL, Gtk.ResponseType.CANCEL,
                           Gtk.STOCK_OPEN, Gtk.ResponseType.OK)
            if fc.run() == Gtk.ResponseType.OK:
                chosen["file"] = fc.get_filename()
            fc.destroy()
        custom.connect("clicked", pick_file)
        cats.pack_start(custom, False, False, 0)
        body.pack_start(cats, False, False, 0)
        body.pack_start(stack, True, True, 0)
        area.add(body)
        dlg.add_button(self._ar("إلغاء", "Cancel"), Gtk.ResponseType.CANCEL)
        save = dlg.add_button(self._ar("حفظ", "Save"), Gtk.ResponseType.OK)
        save.get_style_context().add_class("pill")
        dlg.show_all()
        if dlg.run() == Gtk.ResponseType.OK:
            self._av.update(chosen); self._save_avatar()
            self.avatar_img.set_from_icon_name(
                self._av.get("icon", "avatar-default"), Gtk.IconSize.DIALOG)
            self.avatar_img.set_pixel_size(96)
        dlg.destroy()

    def _cloud(self):
        box = self._page(self._ar("حساب السحابة", "Cloud Account"),
                         self._ar("مضيف بلا حساب سحابي إجباري: ملفاتك عندك. "
                                  "المشاركة والنسخ من هنا حقيقيان.",
                                  "No forced cloud account: your files stay "
                                  "yours. Sharing and backup here are real."))
        self._card(box, self._ar("مشاركة الملفات في الشبكة", "LAN file sharing"),
                   self._ar("خادم محلي برمز سري من مركز الأوضاع",
                            "Local server with secret token, from Modes Center"),
                   self._btn(self._ar("فتح مركز الأوضاع", "Open Modes Center"),
                             lambda: subprocess.Popen(["mudif-hub"])))
        self._card(box, self._ar("النسخ الاحتياطي", "Backup"),
                   self._ar("من صفحة الملف الشخصي في تطبيق أندرويد",
                            "From the profile page in the Android app"))
        return box

    def _display(self):
        box = self._page(self._ar("العرض", "Display"))
        walls = Gtk.FlowBox(); walls.set_max_children_per_line(4)
        walls.set_selection_mode(Gtk.SelectionMode.NONE)
        for name in sorted(os.listdir("/usr/share/backgrounds")) \
                if os.path.isdir("/usr/share/backgrounds") else []:
            if not name.lower().endswith((".png", ".jpg")):
                continue
            path = "/usr/share/backgrounds/" + name
            b = Gtk.Button(); b.get_style_context().add_class("avatar-tile")
            try:
                pix = GdkPixbuf.Pixbuf.new_from_file_at_scale(
                    path, 150, 88, True)
                b.add(Gtk.Image.new_from_pixbuf(pix))
            except Exception:
                b.set_label(name)
            b.set_tooltip_text(name)
            b.connect("clicked", lambda _b, p=path: self._wallpaper(p))
            walls.add(b)
        self._card(box, self._ar("الخلفية", "Wallpaper"),
                   self._ar("تطبق فورا على سطح المكتب",
                            "Applies to the desktop now"), walls)
        sizes = Gtk.Box(spacing=8)
        for label, px in ((self._ar("صغيرة", "Small"), 32),
                          (self._ar("متوسطة", "Medium"), 48),
                          (self._ar("كبيرة", "Large"), 64)):
            sizes.pack_start(self._btn(
                label, lambda p=px: self._icon_size(p), pill=(px == 48)),
                False, False, 0)
        self._card(box, self._ar("حجم أيقونات سطح المكتب",
                                 "Desktop icon size"), "", sizes)
        self._card(box, self._ar("سطوع الهاتف", "Phone brightness"), "",
                   self._btn(self._ar("فتح إعدادات الهاتف", "Open phone settings"),
                             lambda: request("battery"), pill=False))
        return box

    def _wallpaper(self, path):
        conf_put(PCMANFM, "Wallpaper", path)
        conf_put(PCMANFM, "WallpaperMode", "stretch")
        restart_desktop()

    def _icon_size(self, px):
        conf_put(PCMANFM, "DesktopIconSize", str(px)); restart_desktop()

    def _biometric(self):
        box = self._page(self._ar("المصادقة الحيوية",
                                  "Biometric Authentication"),
                         self._ar("البصمة والوجه يديرهما أندرويد نفسه؛ "
                                  "مضيف لا يخزن أي بيانات حيوية.",
                                  "Fingerprint/face are managed by Android "
                                  "itself; Mudif stores no biometric data."))
        self._card(box, self._ar("قفل الهاتف", "Phone lock"), "",
                   self._btn(self._ar("فتح إعدادات الأمان في الهاتف",
                                      "Open phone security settings"),
                             lambda: request("battery")))
        return box

    def _defaults(self):
        box = self._page(self._ar("التطبيقات الافتراضية",
                                  "Default Applications"))
        apps = {}
        for d in ("/usr/share/applications",
                  os.path.expanduser("~/.local/share/applications")):
            if os.path.isdir(d):
                for f in os.listdir(d):
                    if f.endswith(".desktop"):
                        apps[f[:-8]] = f
        names = sorted(apps)
        def setter(mimes):
            def cb(choice):
                if not choice:
                    return
                for mime in mimes:
                    subprocess.Popen(["xdg-mime", "default",
                                      apps[choice], mime])
            return cb
        for label, mimes, guess in (
                (self._ar("المتصفح", "Browser"),
                 ["x-scheme-handler/http", "x-scheme-handler/https",
                  "text/html"], "firefox"),
                (self._ar("مدير الملفات", "File manager"),
                 ["inode/directory"], "pcmanfm"),
                (self._ar("الموسيقى", "Music"),
                 ["audio/mpeg", "audio/ogg", "audio/flac"], "vlc"),
                (self._ar("الصور", "Images"),
                 ["image/png", "image/jpeg"], "lximage"),
                (self._ar("النصوص", "Text"), ["text/plain"], "mousepad")):
            cur = sh("xdg-mime query default %s" % mimes[0])[:-8]
            active = names.index(cur) if cur in names else next(
                (i for i, n in enumerate(names) if guess in n), 0)
            box.pack_start(self._row(label, self._combo(
                names, active, setter(mimes))), False, False, 0)
        return box

    # ---------- Personalization (photo 3) ----------
    def _personal(self):
        box = self._page(self._ar("التخصيص", "Personalization"))
        sub = Gtk.Box(spacing=8)
        for label in (self._ar("عام", "General"),
                      self._ar("ثيم الأيقونات", "Icon Theme"),
                      self._ar("ثيم المؤشر", "Cursor Theme"),
                      self._ar("الخط", "Font")):
            b = Gtk.Button(label=label)
            b.get_style_context().add_class("chip")
            if label in ("عام", "General"):
                b.get_style_context().add_class("active")
            sub.pack_start(b, False, False, 0)
        box.pack_start(sub, False, False, 0)
        themes = Gtk.Box(spacing=12)
        for key, label in (("light", self._ar("فاتح", "Light")),
                           ("auto", self._ar("تلقائي", "Auto")),
                           ("dark", self._ar("داكن", "Dark"))):
            b = Gtk.Button()
            b.get_style_context().add_class("theme-card")
            if self.cfg.get("theme") == key:
                b.get_style_context().add_class("active")
            inner = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=6)
            inner.pack_start(Gtk.Image.new_from_icon_name(
                "video-display", Gtk.IconSize.DIALOG), False, False, 0)
            inner.pack_start(Gtk.Label(label=label), False, False, 0)
            b.add(inner); b.set_size_request(150, 110)
            b.connect("clicked", lambda _b, k=key: (
                save_appearance(theme=k), self._relaunch()))
            themes.pack_start(b, False, False, 0)
        self._card(box, self._ar("الثيم", "Theme"), "", themes)
        dots = Gtk.Box(spacing=8)
        for color in ACCENTS:
            b = Gtk.Button(); b.get_style_context().add_class("accent-dot")
            if self.cfg.get("accent") == color:
                b.get_style_context().add_class("active")
            css = Gtk.CssProvider()
            css.load_from_data((".accent-dot{background:%s}" % color).encode())
            b.get_style_context().add_provider(
                css, Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION + 1)
            b.connect("clicked", lambda _b, c=color: (
                save_appearance(accent=c), self._relaunch()))
            dots.pack_start(b, False, False, 0)
        self._card(box, self._ar("اللون المميز", "Accent Color"), "", dots)
        box.pack_start(self._row(
            self._ar("تأثير النوافذ", "Window Effect"),
            self._switch(self.cfg.get("window_effect", True),
                         lambda v: (save_appearance(window_effect=v),
                                    self._relaunch()))),
            False, False, 0)
        trans = Gtk.Scale.new_with_range(
            Gtk.Orientation.HORIZONTAL, 0, 1, 0.05)
        trans.set_size_request(260, -1)
        trans.set_value(float(self.cfg.get("transparency", 0.2)))
        trans.set_digits(2)
        trans.connect("button-release-event", lambda s, _e: (
            save_appearance(transparency=round(s.get_value(), 2)),
            self._relaunch()))
        box.pack_start(self._row(self._ar("الشفافية", "Transparency"),
                                 trans), False, False, 0)
        icon_themes = sorted(os.listdir("/usr/share/icons")) \
            if os.path.isdir("/usr/share/icons") else []
        if icon_themes:
            cur = self.cfg.get("icon_theme", "")
            box.pack_start(self._row(
                self._ar("ثيم الأيقونات", "Icon Theme"),
                self._combo(icon_themes,
                            icon_themes.index(cur) if cur in icon_themes else 0,
                            lambda v: (save_appearance(icon_theme=v),
                                       self._gtk_setting(
                                           "gtk-icon-theme-name", v),
                                       self._relaunch()))),
                False, False, 0)
            box.pack_start(self._row(
                self._ar("ثيم المؤشر", "Cursor Theme"),
                self._combo(icon_themes, 0,
                            lambda v: (save_appearance(cursor_theme=v),
                                       self._gtk_setting(
                                           "gtk-cursor-theme-name", v)))),
                False, False, 0)
        font = Gtk.Scale.new_with_range(Gtk.Orientation.HORIZONTAL, 9, 16, 1)
        font.set_size_request(220, -1)
        font.set_value(int(self.cfg.get("font_size", 11)))
        font.connect("button-release-event", lambda s, _e: (
            save_appearance(font_size=int(s.get_value())),
            self._gtk_setting("gtk-font-name",
                              "Cairo %d" % int(s.get_value())),
            self._relaunch()))
        box.pack_start(self._row(self._ar("حجم خط Cairo", "Cairo font size"),
                                 font), False, False, 0)
        return box

    def _gtk_setting(self, key, value):
        path = os.path.expanduser("~/.config/gtk-3.0/settings.ini")
        conf_put(path, key, value, section="Settings")

    def _network(self):
        box = self._page(self._ar("الشبكة", "Network"))
        self._card(box, "Wi-Fi",
                   self._ar("عنوان الشبكة المحلية: ", "LAN address: ")
                   + lan_ip(),
                   self._btn(self._ar("فتح Wi-Fi في الهاتف", "Open phone Wi-Fi"),
                             lambda: request("wifi")),
                   self._btn(self._ar("وضع الطيران", "Airplane mode"),
                             lambda: request("airplane"), pill=False),
                   self._btn(self._ar("نقطة الاتصال", "Hotspot"),
                             lambda: request("hotspot"), pill=False))
        self._card(box, "VPN / SSH / SOCKS",
                   self._ar("من مختبر الشبكة في مركز الأوضاع",
                            "From the network lab in Modes Center"),
                   self._btn(self._ar("فتح مركز الأوضاع", "Open Modes Center"),
                             lambda: subprocess.Popen(["mudif-hub"])))
        self._card(box, "DNS", sh("cat /etc/resolv.conf"),
                   self._btn(self._ar("فحص الاتصال", "Check connection"),
                             lambda: terminal(
                                 "cat /etc/resolv.conf; ping -c2 example.com"),
                             pill=False))
        return box

    # ---------- Notification (photo 4) ----------
    def _notif_cfg(self):
        try:
            return json.load(open(NOTIF_FILE, encoding="utf-8"))
        except Exception:
            return {"system": True, "sound": True, "lockscreen": True,
                    "preview": True, "only_center": False, "apps": {}}

    def _save_notif(self, cfg):
        os.makedirs(os.path.dirname(NOTIF_FILE), exist_ok=True)
        json.dump(cfg, open(NOTIF_FILE, "w", encoding="utf-8"),
                  ensure_ascii=False)

    def _notification(self):
        cfg = self._notif_cfg()
        box = self._page(self._ar("الإشعارات", "Notification"))
        box.pack_start(self._row(
            self._ar("إشعارات النظام", "System Notifications"),
            self._switch(cfg.get("system", True),
                         lambda v: (cfg.update(system=v),
                                    self._save_notif(cfg)))),
            False, False, 0)
        apps = [("calendar", self._ar("التقويم", "Calendar")),
                ("computer", self._ar("الحاسوب", "Computer")),
                ("files", self._ar("مدير الملفات", "File Manager")),
                ("welcome", self._ar("الترحيب", "Welcome")),
                ("printer", self._ar("مدير الطابعات", "Printer Manager")),
                ("trash", self._ar("المهملات", "Trash")),
                ("album", self._ar("الألبوم", "Album")),
                ("store", self._ar("متجر التطبيقات", "App Store")),
                ("boot", self._ar("صانع الإقلاع", "Boot Maker"))]
        for key, label in apps:
            box.pack_start(self._row(label, self._switch(
                cfg.get("apps", {}).get(key, True),
                lambda v, k=key: (cfg.setdefault("apps", {}).update({k: v}),
                                  self._save_notif(cfg)))),
                False, False, 0)
        for key, label in (("sound", self._ar("تشغيل صوت", "Play a sound")),
                           ("lockscreen", self._ar(
                               "إظهار الرسائل على شاشة القفل",
                               "Show messages on lockscreen")),
                           ("only_center", self._ar(
                               "الإظهار في مركز الإشعارات فقط",
                               "Show only in notification center")),
                           ("preview", self._ar(
                               "إظهار معاينة الرسالة",
                               "Show message preview"))):
            chk = Gtk.CheckButton(label=label)
            chk.set_active(bool(cfg.get(key, False)))
            chk.connect("toggled", lambda c, k=key: (
                cfg.update({k: c.get_active()}), self._save_notif(cfg)))
            box.pack_start(chk, False, False, 0)
        self._card(box, self._ar("اختبار", "Test"),
                   self._ar("يرسل إشعارا حقيقيا لمركز الإشعارات",
                            "Sends a real notification to the center"),
                   self._btn(self._ar("إرسال إشعار اختبار", "Send test"),
                             lambda: terminal(
                                 "notify-send 'Mudif' 'إشعار اختبار' "
                                 "2>/dev/null || echo 'notify-send غير مثبت'"),
                             pill=False))
        return box

    def _bluetooth(self):
        box = self._page(self._ar("بلوتوث", "Bluetooth"))
        self._card(box, "Bluetooth",
                   self._ar("يديره أندرويد؛ يفتح بلوحة الهاتف الحقيقية",
                            "Managed by Android; opens the real phone panel"),
                   self._btn(self._ar("فتح بلوتوث الهاتف", "Open phone Bluetooth"),
                             lambda: request("bluetooth")))
        return box

    def _sound(self):
        box = self._page(self._ar("الصوت", "Sound"))
        vol = Gtk.Scale.new_with_range(Gtk.Orientation.HORIZONTAL, 0, 100, 1)
        vol.set_size_request(300, -1); vol.set_value(70)
        vol.connect("value-changed", lambda s: subprocess.Popen(
            ["bash", "-lc",
             "XDG_RUNTIME_DIR=/run/user/0 pactl set-sink-volume "
             "@DEFAULT_SINK@ %d%%" % int(s.get_value())],
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL))
        row = Gtk.Box(spacing=10); row.pack_start(vol, False, False, 0)
        row.pack_start(self._btn(
            self._ar("كتم", "Mute"),
            lambda: subprocess.Popen(
                ["bash", "-lc", "XDG_RUNTIME_DIR=/run/user/0 pactl "
                 "set-sink-mute @DEFAULT_SINK@ toggle"]), pill=False),
            False, False, 0)
        self._card(box, self._ar("حجم صوت النظام", "System volume"),
                   self._ar("يطبق فورا", "Applies now"), row)
        return box

    def _datetime(self):
        box = self._page(self._ar("التاريخ والوقت", "Date and Time"))
        clock = Gtk.Label()
        clock.get_style_context().add_class("title")
        def tick():
            clock.set_text(time.strftime("%Y-%m-%d  %H:%M:%S"))
            return True
        tick(); GLib.timeout_add(1000, tick)
        self._card(box, self._ar("الآن", "Now"), "", clock)
        zones = ["Africa/Casablanca", "Africa/Cairo", "Asia/Riyadh",
                 "Asia/Dubai", "Europe/Paris", "UTC"]
        cur = sh("cat /etc/timezone 2>/dev/null") or zones[0]
        box.pack_start(self._row(
            self._ar("المنطقة الزمنية", "Time zone"),
            self._combo(zones, zones.index(cur) if cur in zones else 0,
                        lambda v: sh("echo %s > /etc/timezone; "
                                     "ln -sf /usr/share/zoneinfo/%s "
                                     "/etc/localtime" % (v, v)))),
            False, False, 0)
        return box

    def _power(self):
        box = self._page(self._ar("الطاقة", "Power"))
        self._card(box, self._ar("بطارية الهاتف", "Phone battery"), "",
                   self._btn(self._ar("عرض البطارية", "Show battery"),
                             lambda: request("battery")))
        self._card(box, self._ar("استهلاك النظام", "System usage"),
                   sh("uptime; free -h | head -2"))
        return box

    def _mouse(self):
        box = self._page(self._ar("الفأرة", "Mouse"))
        speed = Gtk.Scale.new_with_range(
            Gtk.Orientation.HORIZONTAL, -1, 1, 0.1)
        speed.set_size_request(280, -1); speed.set_value(0)
        speed.connect("button-release-event", lambda s, _e: terminal(
            "for id in $(xinput list --id-only 2>/dev/null); do "
            "xinput set-prop $id 'libinput Accel Speed' %.2f 2>/dev/null; "
            "done; echo applied" % s.get_value()))
        self._card(box, self._ar("سرعة المؤشر", "Pointer speed"),
                   self._ar("تطبق على أجهزة الإدخال الحقيقية",
                            "Applies to real input devices"), speed)
        dbl = Gtk.Scale.new_with_range(
            Gtk.Orientation.HORIZONTAL, 200, 800, 50)
        dbl.set_size_request(280, -1); dbl.set_value(400)
        dbl.connect("button-release-event", lambda s, _e: self._gtk_setting(
            "gtk-double-click-time", str(int(s.get_value()))))
        self._card(box, self._ar("سرعة النقر المزدوج", "Double-click time"),
                   "", dbl)
        return box

    def _keyboard(self):
        box = self._page(self._ar("لوحة المفاتيح واللغة",
                                  "Keyboard and Language"),
                         self._ar("اللغة المختارة تطبق على مضيف كله؛ "
                                  "الدارجة لا تطغى إلا إذا اخترتها",
                                  "Chosen language applies across Mudif; "
                                  "Darija only when you pick it"))
        langs = Gtk.Box(spacing=8)
        for label, code in (("العربية", "ar"),
                            ("الدارجة المغربية", "ar-MA"),
                            ("English", "en")):
            langs.pack_start(self._btn(
                label, lambda c=code: self._set_lang(c),
                pill=(lang() == code)), False, False, 0)
        self._card(box, self._ar("لغة مضيف", "Mudif language"), "", langs)
        layouts = Gtk.Box(spacing=8)
        for label, layout in (("عربي", "ara,fr"), ("Français", "fr"),
                              ("English", "us")):
            layouts.pack_start(self._btn(
                label,
                lambda l=layout: subprocess.Popen(
                    ["setxkbmap", "-layout", l]), pill=False),
                False, False, 0)
        self._card(box, self._ar("تخطيط لوحة المفاتيح", "Keyboard layout"),
                   "", layouts)
        return box

    def _set_lang(self, code):
        path = os.path.join(HOME, ".config/mudif/language")
        os.makedirs(os.path.dirname(path), exist_ok=True)
        open(path, "w").write(code + "\n")
        self._relaunch()

    def _general(self):
        box = self._page(self._ar("الإعدادات العامة", "General Settings"))
        box.pack_start(self._row(
            self._ar("الحركات والأنيميشن", "Animations"),
            self._switch(self.cfg.get("animations", True),
                         lambda v: save_appearance(animations=v))),
            False, False, 0)
        self._card(box, self._ar("التخزين", "Storage"),
                   sh("df -h / | tail -1"),
                   self._btn(self._ar("عرض المساحة", "Show space"),
                             lambda: terminal(
                                 "df -h / /mnt/mudif-shared; "
                                 "du -sh ~/Desktop ~/Documents 2>/dev/null"),
                             pill=False))
        self._card(box, self._ar("البرامج المثبتة", "Installed programs"), "",
                   self._btn(self._ar("عرض القائمة", "Show list"),
                             lambda: terminal(
                                 "ls /usr/share/applications | "
                                 "sed 's/.desktop$//' | sort"), pill=False))
        entry = Gtk.Entry(); entry.set_placeholder_text("package-name")
        row = Gtk.Box(spacing=8); row.pack_start(entry, False, False, 0)
        row.pack_start(self._btn(
            self._ar("إلغاء التثبيت", "Uninstall"),
            lambda: entry.get_text().strip() and terminal(
                "apt-get remove %s" % entry.get_text().strip()),
            pill=False), False, False, 0)
        self._card(box, self._ar("إلغاء تثبيت برنامج", "Uninstall a program"),
                   self._ar("اسم حزمة Debian، سيطلب تأكيدا في الطرفية",
                            "Debian package name، terminal asks to confirm"),
                   row)
        return box

    def _updates(self):
        box = self._page(self._ar("التحديثات", "Updates"))
        self._card(box, self._ar("تحديث نظام Debian", "Debian system update"),
                   sh("cat /etc/debian_version 2>/dev/null"),
                   self._btn(self._ar("تحديث الآن", "Update now"),
                             lambda: terminal(
                                 "apt-get update && "
                                 "DEBIAN_FRONTEND=noninteractive "
                                 "apt-get upgrade -y")))
        self._card(box, self._ar("تحديث تطبيق مضيف", "Mudif app update"),
                   self._ar("من صفحة الملف الشخصي في تطبيق أندرويد، "
                            "المصدر الرسمي GitHub",
                            "From the profile page in the Android app، "
                            "official GitHub source"))
        return box

    # ---------- About This PC (photo 2) ----------
    def _about(self):
        box = self._page(self._ar("حول هذا الجهاز", "About This PC"))
        tabs = Gtk.Box(spacing=8)
        tabs.pack_start(self._btn(self._ar("حول هذا الجهاز", "About This PC"),
                                  lambda: None), False, False, 0)
        tabs.pack_start(self._btn(
            self._ar("الاتفاقيات وسياسة الخصوصية",
                     "Agreements and Privacy Policy"),
            lambda: terminal("cat /usr/share/doc/*/copyright 2>/dev/null "
                             "| head -40; echo; echo 'Mudif: no telemetry, "
                             "no account, files stay on your phone.'"),
            pill=False), False, False, 0)
        box.pack_start(tabs, False, False, 0)
        img = Gtk.Image.new_from_icon_name("computer", Gtk.IconSize.DIALOG)
        img.set_pixel_size(150); img.set_halign(Gtk.Align.CENTER)
        box.pack_start(img, False, False, 6)
        host = sh("hostname") or "mudif-PC"
        name_row = Gtk.Box(spacing=8)
        name_row.set_halign(Gtk.Align.CENTER)
        entry = Gtk.Entry(); entry.set_text(host)
        entry.connect("activate", lambda e: sh(
            "echo %s > /etc/hostname; hostname %s"
            % (e.get_text().strip(), e.get_text().strip())))
        name_row.pack_start(entry, False, False, 0)
        name_row.pack_start(Gtk.Label(label="✎"), False, False, 0)
        box.pack_start(name_row, False, False, 4)
        arch = sh("uname -m")
        rows = [(self._ar("اسم النظام:", "OS Name:"), "Mudif، مضيف"),
                (self._ar("الإصدار:", "Version:"), VERSION),
                (self._ar("الطبعة:", "Edition:"),
                 self._ar("المجتمع", "Community")),
                (self._ar("النوع:", "Type:"),
                 ("64-bit " if "64" in arch else "") + arch),
                (self._ar("المعالج:", "Processor:"),
                 sh("grep -m1 'model name' /proc/cpuinfo | cut -d: -f2")
                 or sh("uname -p")),
                (self._ar("الذاكرة:", "Memory:"),
                 sh("free -h | awk 'NR==2{print $2}'")),
                (self._ar("التخزين:", "Storage:"),
                 sh("df -h / | awk 'NR==2{print $4\" free / \"$2}'")),
                ("Debian:", sh("cat /etc/debian_version 2>/dev/null"))]
        for label, value in rows:
            box.pack_start(self._row(label, Gtk.Label(label=value or "، ")),
                           False, False, 0)
        copy = Gtk.Label(label="Mudif  Copyright© 2026 Anas Boualem، "
                               + self._ar("حاسوب لينكس عربي داخل هاتفك، بلا روت",
                                          "An Arabic Linux computer in your "
                                          "phone, no root"))
        copy.get_style_context().add_class("sub")
        box.pack_start(copy, False, False, 6)
        return box

if __name__ == "__main__":
    Settings(sys.argv[1] if len(sys.argv) > 1 else "accounts")
    Gtk.main()
