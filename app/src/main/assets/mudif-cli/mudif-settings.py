#!/usr/bin/env python3
# Mudif Settings (p291): Windows-11-shaped sidebar, every control
# applies a real change (config file, pactl, setxkbmap, Android
# request bridge, apt) — no decorative rows.
import gi, os, re, subprocess, sys
gi.require_version("Gtk", "3.0")
from gi.repository import Gtk, GLib
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from mudif_common import apply_css, fade_in, t, lang, which, terminal, request

HOME = os.path.expanduser("~")
PCMANFM = os.path.join(HOME, ".config/pcmanfm-qt/lxqt/settings.conf")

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

def restart_desktop():
    subprocess.run(["pkill", "-f", "pcmanfm-qt --desktop"])
    GLib.timeout_add(500, lambda: subprocess.Popen(
        ["pcmanfm-qt", "--desktop", "--profile=lxqt"],
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL) or False)

class Settings(Gtk.Window):
    CATS = [("system", "النظام", "System"), ("devices", "الأجهزة", "Devices"),
            ("network", "الشبكة والإنترنت", "Network & internet"),
            ("personal", "التخصيص", "Personalization"),
            ("apps", "التطبيقات", "Apps"), ("accounts", "الحسابات", "Accounts"),
            ("timelang", "الوقت واللغة", "Time & language"),
            ("gaming", "الألعاب", "Gaming"), ("privacy", "الخصوصية", "Privacy"),
            ("update", "التحديث", "Update"), ("about", "حول", "About")]

    def __init__(self):
        super().__init__(title=t("settings"))
        self.set_default_size(1020, 640)
        apply_css(Gtk)
        root = Gtk.Box(spacing=14)
        for m in ("start", "end", "top", "bottom"):
            getattr(root, "set_margin_" + m)(16)
        self.add(root)
        side = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=4)
        side.get_style_context().add_class("side")
        side.set_size_request(240, -1)
        title = Gtk.Label(label=t("settings"))
        title.get_style_context().add_class("title")
        side.pack_start(title, False, False, 8)
        self.stack = Gtk.Stack()
        self.stack.set_transition_type(Gtk.StackTransitionType.SLIDE_LEFT_RIGHT)
        self.stack.set_transition_duration(280)
        self.nav = {}
        builders = {"system": self._system, "devices": self._devices,
                    "network": self._network, "personal": self._personal,
                    "apps": self._apps, "accounts": self._accounts,
                    "timelang": self._timelang, "gaming": self._gaming,
                    "privacy": self._privacy, "update": self._update,
                    "about": self._about}
        for key, ar, en in self.CATS:
            self.stack.add_named(builders[key](), key)
            b = Gtk.Button(label=ar if lang() != "en" else en)
            b.connect("clicked", lambda _b, k=key: self._go(k))
            side.pack_start(b, False, False, 0)
            self.nav[key] = b
        root.pack_start(side, False, False, 0)
        scroll = Gtk.ScrolledWindow()
        scroll.set_policy(Gtk.PolicyType.NEVER, Gtk.PolicyType.AUTOMATIC)
        scroll.add(self.stack)
        root.pack_start(scroll, True, True, 0)
        self._go("system")
        self.connect("destroy", Gtk.main_quit)
        self.show_all(); fade_in(self, GLib)

    def _go(self, key):
        self.stack.set_visible_child_name(key)
        for k, b in self.nav.items():
            ctx = b.get_style_context()
            (ctx.add_class if k == key else ctx.remove_class)("active")

    def _page(self, title, desc=""):
        box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=12)
        lab = Gtk.Label(label=title); lab.get_style_context().add_class("title")
        lab.set_xalign(0); box.pack_start(lab, False, False, 0)
        if desc:
            d = Gtk.Label(label=desc); d.get_style_context().add_class("sub")
            d.set_xalign(0); d.set_line_wrap(True)
            box.pack_start(d, False, False, 0)
        return box

    def _card(self, box, title, desc, *widgets):
        card = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8)
        card.get_style_context().add_class("card")
        lab = Gtk.Label(label=title); lab.set_xalign(0)
        card.pack_start(lab, False, False, 0)
        if desc:
            d = Gtk.Label(label=desc); d.get_style_context().add_class("sub")
            d.set_xalign(0); d.set_line_wrap(True)
            card.pack_start(d, False, False, 0)
        row = Gtk.Box(spacing=10)
        for w in widgets:
            row.pack_start(w, False, False, 0)
        if widgets:
            card.pack_start(row, False, False, 0)
        box.pack_start(card, False, False, 0)
        return card

    def _btn(self, label, cb, pill=True):
        b = Gtk.Button(label=label)
        b.get_style_context().add_class("pill" if pill else "ghost")
        b.connect("clicked", lambda _b: cb())
        return b

    def _ar(self, ar, en):
        return ar if lang() != "en" else en

    def _system(self):
        box = self._page(self._ar("النظام", "System"))
        vol = Gtk.Scale.new_with_range(Gtk.Orientation.HORIZONTAL, 0, 100, 1)
        vol.set_size_request(260, -1); vol.set_value(70)
        vol.connect("value-changed", lambda s: subprocess.Popen(
            ["bash", "-lc",
             "XDG_RUNTIME_DIR=/run/user/0 pactl set-sink-volume "
             "@DEFAULT_SINK@ %d%%" % int(s.get_value())],
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL))
        self._card(box, self._ar("الصوت", "Sound"),
                   self._ar("حجم صوت النظام — يطبق فورا", "System volume — applies now"),
                   vol,
                   self._btn(self._ar("كتم", "Mute"), lambda: subprocess.Popen(
                       ["bash", "-lc", "XDG_RUNTIME_DIR=/run/user/0 pactl "
                        "set-sink-mute @DEFAULT_SINK@ toggle"]), pill=False))
        self._card(box, self._ar("التخزين", "Storage"), "",
                   self._btn(self._ar("عرض المساحة", "Show space"),
                             lambda: terminal("df -h / /mnt/mudif-shared; du -sh ~/Desktop ~/Documents 2>/dev/null")))
        self._card(box, self._ar("العرض", "Display"),
                   self._ar("حجم أيقونات سطح المكتب", "Desktop icon size"),
                   self._btn(self._ar("صغيرة", "Small"), lambda: self._icon_size(32), pill=False),
                   self._btn(self._ar("متوسطة", "Medium"), lambda: self._icon_size(48)),
                   self._btn(self._ar("كبيرة", "Large"), lambda: self._icon_size(64), pill=False))
        self._card(box, self._ar("الطاقة والبطارية", "Power & battery"), "",
                   self._btn(self._ar("بطارية الهاتف", "Phone battery"),
                             lambda: request("battery")))
        return box

    def _icon_size(self, px):
        conf_put(PCMANFM, "DesktopIconSize", str(px)); restart_desktop()

    def _devices(self):
        box = self._page(self._ar("الأجهزة", "Devices"))
        self._card(box, "Bluetooth", "",
                   self._btn(self._ar("فتح بلوتوث الهاتف", "Open phone Bluetooth"),
                             lambda: request("bluetooth")))
        self._card(box, self._ar("الطابعات وUSB", "Printers & USB"),
                   self._ar("تظهر أجهزة USB بعد توصيلها وموافقة أندرويد",
                            "USB devices appear after plugging in and Android approval"),
                   self._btn("lsusb", lambda: terminal("lsusb; ls /dev/bus/usb 2>/dev/null; lpstat -p 2>/dev/null || echo 'لا طابعات بعد'"), pill=False))
        self._card(box, self._ar("الفأرة ولوحة المفاتيح", "Mouse & keyboard"), "",
                   self._btn(self._ar("إعدادات الإدخال", "Input settings"),
                             lambda: terminal("command -v lxqt-config-input >/dev/null && lxqt-config-input || echo 'lxqt-config-input غير مثبت'")))
        return box

    def _network(self):
        box = self._page(self._ar("الشبكة والإنترنت", "Network & internet"))
        self._card(box, "Wi-Fi", "",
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
        self._card(box, "DNS", "",
                   self._btn(self._ar("فحص الاتصال", "Check connection"),
                             lambda: terminal("cat /etc/resolv.conf; ping -c2 example.com"), pill=False))
        return box

    def _personal(self):
        box = self._page(self._ar("التخصيص", "Personalization"))
        walls = []
        for name in ("mudif-wallpaper-premium.png", "mudif-wallpaper-green.png",
                     "mudif-wallpaper.png"):
            path = "/usr/share/backgrounds/" + name
            if os.path.isfile(path):
                walls.append(self._btn(name.replace("mudif-wallpaper-", "")
                                       .replace(".png", ""),
                                       lambda p=path: self._wallpaper(p),
                                       pill=False))
        self._card(box, self._ar("الخلفية", "Wallpaper"),
                   self._ar("تطبق فورا على سطح المكتب", "Applies to the desktop now"),
                   *walls)
        self._card(box, self._ar("الألوان", "Colors"),
                   self._ar("ثيم مضيف البنفسجي هو الافتراضي؛ تغيير الثيم من تطبيق أندرويد",
                            "Mudif violet is default; theme switching lives in the Android app"))
        return box

    def _wallpaper(self, path):
        conf_put(PCMANFM, "Wallpaper", path)
        conf_put(PCMANFM, "WallpaperMode", "stretch")
        restart_desktop()

    def _apps(self):
        box = self._page(self._ar("التطبيقات", "Apps"))
        self._card(box, self._ar("البرامج المثبتة", "Installed programs"), "",
                   self._btn(self._ar("عرض القائمة", "Show list"),
                             lambda: terminal("ls /usr/share/applications | sed 's/.desktop$//' | sort")))
        entry = Gtk.Entry(); entry.set_placeholder_text("package-name")
        self._card(box, self._ar("إلغاء تثبيت برنامج", "Uninstall a program"),
                   self._ar("اسم حزمة Debian — سيطلب تأكيدا في الطرفية",
                            "Debian package name — terminal asks to confirm"),
                   entry,
                   self._btn(self._ar("إلغاء التثبيت", "Uninstall"),
                             lambda: entry.get_text().strip() and terminal(
                                 "apt-get remove %s" % entry.get_text().strip()),
                             pill=False))
        return box

    def _accounts(self):
        box = self._page(self._ar("الحسابات", "Accounts"))
        self._card(box, self._ar("مستخدم مضيف", "Mudif user"),
                   self._ar("المجلد الرئيسي: ", "Home: ") + HOME,
                   self._btn(self._ar("فتح المجلد الرئيسي", "Open home"),
                             lambda: subprocess.Popen(["pcmanfm-qt", HOME])))
        return box

    def _timelang(self):
        box = self._page(self._ar("الوقت واللغة", "Time & language"),
                         self._ar("اللغة المختارة تطبق على إعدادات ومركز أوضاع مضيف؛ "
                                  "الدارجة لا تطغى إلا إذا اخترتها",
                                  "Chosen language applies to Mudif Settings and "
                                  "Modes Center; Darija only when you pick it"))
        self._card(box, self._ar("لغة مضيف", "Mudif language"), "",
                   self._btn("العربية", lambda: self._set_lang("ar")),
                   self._btn("الدارجة المغربية", lambda: self._set_lang("ar-MA"), pill=False),
                   self._btn("English", lambda: self._set_lang("en"), pill=False))
        self._card(box, self._ar("لوحة المفاتيح", "Keyboard layout"), "",
                   self._btn("عربي", lambda: subprocess.Popen(["setxkbmap", "-layout", "ara,fr"]), pill=False),
                   self._btn("Français", lambda: subprocess.Popen(["setxkbmap", "-layout", "fr"]), pill=False),
                   self._btn("English", lambda: subprocess.Popen(["setxkbmap", "-layout", "us"]), pill=False))
        self._card(box, self._ar("المنطقة الزمنية", "Time zone"),
                   subprocess.run(["bash", "-lc", "date; cat /etc/timezone 2>/dev/null"],
                                  capture_output=True, text=True).stdout.strip())
        return box

    def _set_lang(self, code):
        path = os.path.join(HOME, ".config/mudif/language")
        os.makedirs(os.path.dirname(path), exist_ok=True)
        open(path, "w").write(code + "\n")
        # Relaunch in the new language so it applies visibly now.
        subprocess.Popen(["mudif-settings"])
        self.destroy()

    def _gaming(self):
        box = self._page(self._ar("الألعاب", "Gaming"))
        self._card(box, self._ar("برامج وألعاب ويندوز", "Windows games & programs"),
                   self._ar("Wine + Box64 من مركز الأوضاع",
                            "Wine + Box64 from Modes Center"),
                   self._btn(self._ar("فتح مركز الأوضاع", "Open Modes Center"),
                             lambda: subprocess.Popen(["mudif-hub"])))
        return box

    def _privacy(self):
        box = self._page(self._ar("الخصوصية", "Privacy"))
        self._card(box, self._ar("أذونات الهاتف", "Phone permissions"),
                   self._ar("كل إذن يطلب من أندرويد بشرح عربي قبل منحه",
                            "Each permission is requested from Android with an explanation"),
                   self._btn("Bluetooth", lambda: request("bluetooth"), pill=False),
                   self._btn(self._ar("البطارية", "Battery"),
                             lambda: request("battery"), pill=False))
        return box

    def _update(self):
        box = self._page(self._ar("التحديث", "Update"))
        self._card(box, self._ar("تحديث نظام Debian", "Debian system update"), "",
                   self._btn(self._ar("تحديث الآن", "Update now"),
                             lambda: terminal("apt-get update && DEBIAN_FRONTEND=noninteractive apt-get upgrade -y")))
        self._card(box, self._ar("تحديث تطبيق مضيف", "Mudif app update"),
                   self._ar("من صفحة الملف الشخصي في تطبيق أندرويد — المصدر الرسمي GitHub",
                            "From the profile page in the Android app — official GitHub source"))
        return box

    def _about(self):
        box = self._page(self._ar("حول", "About"))
        info = subprocess.run(
            ["bash", "-lc",
             "cat /etc/debian_version 2>/dev/null; uname -m; free -h | head -2; "
             "cat ~/.mudif_image_version 2>/dev/null || cat /root/.mudif_image_version 2>/dev/null"],
            capture_output=True, text=True).stdout.strip()
        self._card(box, "Mudif — مضيف",
                   self._ar("حاسوب لينكس عربي داخل هاتفك، بلا روت.\n",
                            "An Arabic Linux computer inside your phone, no root.\n")
                   + info)
        return box

if __name__ == "__main__":
    Settings(); Gtk.main()
