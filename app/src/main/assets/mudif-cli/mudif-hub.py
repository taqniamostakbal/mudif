#!/usr/bin/env python3
# Mudif Center (p294). The old engine page is removed for good.
# Real pages only: home pill panel, needs you inbox, clipboard
# stash, screenshot, editable local memory, scheduled tasks,
# phone and computer pairing on local WiFi, file sharing, Kali
# tools, Windows EXE, network lab. Every button runs a real
# command, server or file operation. Missing pieces say so.
import gi, json, os, secrets, subprocess, sys, threading, time
gi.require_version("Gtk", "3.0")
from gi.repository import Gtk, GLib, Gdk
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from mudif_common import apply_css, fade_in, t, lang, which, terminal, lan_ip

SHARED = "/mnt/mudif-shared"
CFG = os.path.expanduser("~/.config/mudif")
KALI_TOOLS = ["nmap", "wireshark", "hashcat", "hydra", "sqlmap",
              "aircrack-ng", "john", "nikto", "gobuster", "tcpdump",
              "netcat-openbsd", "whois", "dnsutils", "iproute2"]

def ar():
    return lang() != "en"

def load_json(name, default):
    try:
        return json.load(open(os.path.join(CFG, name), encoding="utf-8"))
    except Exception:
        return default

def save_json(name, data):
    os.makedirs(CFG, exist_ok=True)
    json.dump(data, open(os.path.join(CFG, name), "w", encoding="utf-8"),
              ensure_ascii=False, indent=1)

class Hub(Gtk.Window):
    def __init__(self):
        super().__init__(title="مركز مضيف" if ar() else "Mudif Center")
        # Fit the real screen. Close button must stay visible.
        try:
            mon = Gdk.Display.get_default().get_primary_monitor()
            geo = mon.get_geometry()
            w = min(940, geo.width - 24)
            h = min(580, geo.height - 70)
        except Exception:
            w, h = 940, 580
        self.set_default_size(w, h)
        apply_css(Gtk)
        self.server = None
        self.token = secrets.token_hex(3)
        root = Gtk.Box(spacing=0)
        self.add(root)
        side = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=4)
        side.get_style_context().add_class("side")
        side.set_size_request(205, -1)
        title = Gtk.Label(label="مضيف" if ar() else "Mudif")
        title.get_style_context().add_class("title")
        side.pack_start(title, False, False, 8)
        self.stack = Gtk.Stack()
        self.stack.set_transition_type(Gtk.StackTransitionType.SLIDE_LEFT_RIGHT)
        self.stack.set_transition_duration(260)
        self.nav = {}
        pages = [
            ("home", "الرئيسية" if ar() else "Home", self._home),
            ("memory", "الذاكرة" if ar() else "Memory", self._memory),
            ("tasks", "المهام" if ar() else "Tasks", self._tasks),
            ("clip", "الحافظة" if ar() else "Clipboard", self._clip),
            ("pair", "ربط الحاسوب" if ar() else "Pair computer", self._pair),
            ("share", t("share"), self._share),
            ("kali", t("kali"), self._kali),
            ("exe", t("exe"), self._exe),
            ("lab", t("lab"), self._lab),
        ]
        for key, label, maker in pages:
            scroll = Gtk.ScrolledWindow()
            scroll.set_policy(Gtk.PolicyType.NEVER, Gtk.PolicyType.AUTOMATIC)
            page = maker()
            page.set_margin_start(14); page.set_margin_end(14)
            page.set_margin_top(14); page.set_margin_bottom(14)
            scroll.add(page)
            self.stack.add_named(scroll, key)
            b = Gtk.Button(label=label)
            b.connect("clicked", lambda _b, k=key: self._go(k))
            side.pack_start(b, False, False, 0)
            self.nav[key] = b
        side_scroll = Gtk.ScrolledWindow()
        side_scroll.set_policy(Gtk.PolicyType.NEVER, Gtk.PolicyType.AUTOMATIC)
        side_scroll.set_size_request(205, -1)
        side_scroll.add(side)
        root.pack_start(side_scroll, False, False, 0)
        root.pack_start(self.stack, True, True, 0)
        self._go("home")
        self.connect("destroy", Gtk.main_quit)
        self.show_all(); fade_in(self, GLib)

    def _go(self, key):
        self.stack.set_visible_child_name(key)
        for k, b in self.nav.items():
            ctx = b.get_style_context()
            (ctx.add_class if k == key else ctx.remove_class)("active")

    def _card(self, title, body):
        box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=10)
        box.get_style_context().add_class("card")
        lab = Gtk.Label(label=title); lab.get_style_context().add_class("title")
        lab.set_xalign(0); lab.set_line_wrap(True)
        box.pack_start(lab, False, False, 0)
        if body:
            b = Gtk.Label(label=body); b.get_style_context().add_class("sub")
            b.set_xalign(0); b.set_line_wrap(True)
            box.pack_start(b, False, False, 0)
        return box

    def _btn(self, label, cb, pill=True):
        b = Gtk.Button(label=label)
        b.get_style_context().add_class("pill" if pill else "ghost")
        b.connect("clicked", lambda _b: cb())
        return b

    def _row(self, *widgets):
        r = Gtk.Box(spacing=10)
        for w in widgets:
            r.pack_start(w, False, False, 0)
        return r

    def _status(self, box):
        lab = Gtk.Label(label=""); lab.set_xalign(0); lab.set_line_wrap(True)
        box.pack_start(lab, False, False, 0)
        return lab

    # ---------- home pill panel ----------
    def _home(self):
        box = self._card(
            "لوحة مضيف" if ar() else "Mudif panel",
            "كل ما يحتاجك في مكان واحد. لقطة شاشة، حافظة، ذاكرة، مهام، وربط مع الحاسوب. "
            "كل زر يخدم بصح، والحدود مكتوبة بصدق." if ar() else
            "Everything that needs you in one place. Screenshot, clipboard, "
            "memory, tasks and computer pairing. Every button is real.")
        self.home_status = self._status(box)
        box.pack_start(self._row(
            self._btn("لقطة شاشة" if ar() else "Screenshot", self._screenshot),
            self._btn("الحافظة" if ar() else "Clipboard",
                      lambda: self._go("clip"), pill=False),
            self._btn("الذاكرة" if ar() else "Memory",
                      lambda: self._go("memory"), pill=False)), False, False, 0)
        box.pack_start(self._row(
            self._btn("مهمة جديدة" if ar() else "New task",
                      lambda: self._go("tasks"), pill=False),
            self._btn("ربط الحاسوب" if ar() else "Pair computer",
                      lambda: self._go("pair"), pill=False),
            self._btn("برامج ويندوز" if ar() else "Windows programs",
                      lambda: self._go("exe"), pill=False)), False, False, 0)
        inbox_title = Gtk.Label(
            label="يحتاجك الآن" if ar() else "Needs you now")
        inbox_title.get_style_context().add_class("title")
        inbox_title.set_xalign(0)
        box.pack_start(inbox_title, False, False, 4)
        self.inbox_box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=6)
        box.pack_start(self.inbox_box, False, False, 0)
        self._inbox_refresh()
        box.pack_start(self._row(
            self._btn("تحديث" if ar() else "Refresh",
                      self._inbox_refresh, pill=False),
            self._btn("استعادة سطح المكتب" if ar() else "Restore desktop",
                      self._guard_restore, pill=False)), False, False, 0)
        return box

    def _inbox_refresh(self):
        for child in list(self.inbox_box.get_children()):
            self.inbox_box.remove(child)
        items = load_json("inbox.json", [])
        if not items:
            lab = Gtk.Label(label="لا شيء يحتاجك الآن." if ar()
                            else "Nothing needs you now.")
            lab.set_xalign(0)
            self.inbox_box.pack_start(lab, False, False, 0)
        for it in items[-8:][::-1]:
            lab = Gtk.Label(label="• " + str(it.get("text", "")))
            lab.set_xalign(0); lab.set_line_wrap(True)
            self.inbox_box.pack_start(lab, False, False, 0)
        self.inbox_box.show_all()

    def _guard_restore(self):
        # Guard pattern: state was written before changes. Restart
        # the shell so the desktop always comes back.
        save_json("guard.json", {"restored_at": int(time.time())})
        subprocess.Popen(["bash", "-lc",
                          "pkill -f mudif-shell.py; sleep 1; "
                          "nohup mudif-shell >/tmp/mudif-shell.log 2>&1 &"],
                         stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        self.home_status.set_text(
            "تمت استعادة سطح المكتب." if ar() else "Desktop restored.")

    def _screenshot(self):
        os.makedirs(SHARED, exist_ok=True)
        name = "screenshot-%s.png" % time.strftime("%Y%m%d-%H%M%S")
        path = os.path.join(SHARED, name)
        def work():
            ok = False
            for cmd in (["scrot", path], ["import", "-window", "root", path],
                        ["gnome-screenshot", "-f", path]):
                if which(cmd[0]):
                    ok = subprocess.call(cmd) == 0 and os.path.exists(path)
                    if ok:
                        break
            def done():
                self.home_status.set_text(
                    ("حفظت اللقطة في المجلد المشترك: " + name) if ok and ar()
                    else ("Saved to shared folder: " + name) if ok
                    else ("أداة اللقطة غير مثبتة بعد. ثبت scrot من المتجر."
                          if ar() else "Screenshot tool missing. Install scrot."))
                if ok:
                    items = load_json("inbox.json", [])
                    items.append({"text": "لقطة شاشة جديدة: " + name,
                                  "at": int(time.time())})
                    save_json("inbox.json", items[-50:])
                    self._inbox_refresh()
                return False
            GLib.idle_add(done)
        threading.Thread(target=work, daemon=True).start()
        self.home_status.set_text("كنلتقط الشاشة…" if ar() else "Capturing…")

    # ---------- editable local memory ----------
    def _memory(self):
        box = self._card(
            "ذاكرة مضيف" if ar() else "Mudif memory",
            "ذاكرة محلية على جهازك فقط. تقراها وتعدلها وتحذفها بنفسك. "
            "لا ترسل لأي خادم." if ar() else
            "Local memory on your device only. Read, edit and delete it "
            "yourself. Nothing is sent to any server.")
        self.mem_entry = Gtk.Entry()
        self.mem_entry.set_placeholder_text(
            "اكتب ما تريد أن يتذكره مضيف" if ar() else "Write what Mudif should remember")
        box.pack_start(self.mem_entry, False, False, 0)
        box.pack_start(self._row(
            self._btn("احفظ في الذاكرة" if ar() else "Save to memory",
                      self._mem_add),
            self._btn("انس كل شيء" if ar() else "Forget everything",
                      self._mem_clear, pill=False)), False, False, 0)
        self.mem_box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=6)
        box.pack_start(self.mem_box, False, False, 0)
        self._mem_refresh()
        return box

    def _mem_refresh(self):
        for child in list(self.mem_box.get_children()):
            self.mem_box.remove(child)
        items = load_json("memory.json", [])
        if not items:
            lab = Gtk.Label(label="الذاكرة فارغة." if ar() else "Memory is empty.")
            lab.set_xalign(0)
            self.mem_box.pack_start(lab, False, False, 0)
        for i, it in enumerate(items):
            row = Gtk.Box(spacing=8)
            lab = Gtk.Label(label="• " + str(it.get("text", "")))
            lab.set_xalign(0); lab.set_line_wrap(True)
            row.pack_start(lab, True, True, 0)
            b = Gtk.Button(label="حذف" if ar() else "Delete")
            b.get_style_context().add_class("ghost")
            b.connect("clicked", lambda _b, idx=i: self._mem_delete(idx))
            row.pack_start(b, False, False, 0)
            self.mem_box.pack_start(row, False, False, 0)
        self.mem_box.show_all()

    def _mem_add(self):
        text = self.mem_entry.get_text().strip()
        if not text:
            return
        items = load_json("memory.json", [])
        items.append({"text": text, "at": int(time.time())})
        save_json("memory.json", items)
        self.mem_entry.set_text("")
        self._mem_refresh()

    def _mem_delete(self, idx):
        items = load_json("memory.json", [])
        if 0 <= idx < len(items):
            items.pop(idx)
            save_json("memory.json", items)
        self._mem_refresh()

    def _mem_clear(self):
        save_json("memory.json", [])
        self._mem_refresh()

    # ---------- scheduled tasks ----------
    def _tasks(self):
        box = self._card(
            "المهام المجدولة" if ar() else "Scheduled tasks",
            "اكتب مهمة وعدد الدقائق. عند الوقت تصل إلى صندوق يحتاجك "
            "وتظهر إشعارا داخل النظام." if ar() else
            "Write a task and minutes. At the time it lands in your "
            "needs you inbox with a desktop notification.")
        self.task_entry = Gtk.Entry()
        self.task_entry.set_placeholder_text(
            "مثال: ذكرني بالتسجيل" if ar() else "Example: remind me to record")
        box.pack_start(self.task_entry, False, False, 0)
        self.task_minutes = Gtk.Entry()
        self.task_minutes.set_placeholder_text(
            "بعد كم دقيقة؟ مثال 10" if ar() else "In how many minutes? Example 10")
        box.pack_start(self.task_minutes, False, False, 0)
        self.task_status = self._status(box)
        box.pack_start(self._row(
            self._btn("جدول المهمة" if ar() else "Schedule task",
                      self._task_add)), False, False, 0)
        self.task_box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=6)
        box.pack_start(self.task_box, False, False, 0)
        self._task_refresh()
        return box

    def _task_refresh(self):
        for child in list(self.task_box.get_children()):
            self.task_box.remove(child)
        items = load_json("tasks.json", [])
        if not items:
            lab = Gtk.Label(label="لا مهام مجدولة." if ar() else "No scheduled tasks.")
            lab.set_xalign(0)
            self.task_box.pack_start(lab, False, False, 0)
        for it in items[-10:][::-1]:
            when = time.strftime("%H:%M", time.localtime(it.get("at", 0)))
            lab = Gtk.Label(label="• %s  %s" % (when, it.get("text", "")))
            lab.set_xalign(0); lab.set_line_wrap(True)
            self.task_box.pack_start(lab, False, False, 0)
        self.task_box.show_all()

    def _task_add(self):
        text = self.task_entry.get_text().strip()
        try:
            minutes = max(1, int(self.task_minutes.get_text().strip()))
        except ValueError:
            minutes = 10
        if not text:
            self.task_status.set_text(
                "اكتب المهمة أولا." if ar() else "Write the task first.")
            return
        at = int(time.time()) + minutes * 60
        items = load_json("tasks.json", [])
        items.append({"text": text, "at": at})
        save_json("tasks.json", items)
        # Real runner: detached sleeper writes the inbox and notifies.
        script = (
            "import json,os,subprocess,time\n"
            "time.sleep(%d)\n"
            "cfg=os.path.expanduser('~/.config/mudif')\n"
            "p=os.path.join(cfg,'inbox.json')\n"
            "try:\n items=json.load(open(p,encoding='utf-8'))\n"
            "except Exception:\n items=[]\n"
            "items.append({'text':%r,'at':int(time.time())})\n"
            "json.dump(items[-50:],open(p,'w',encoding='utf-8'),ensure_ascii=False)\n"
            "subprocess.call(['notify-send','مضيف',%r])\n"
            % (minutes * 60, text, text))
        subprocess.Popen([sys.executable, "-c", script],
                         stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                         start_new_session=True)
        self.task_status.set_text(
            "جدولت المهمة بعد %d دقيقة." % minutes if ar()
            else "Scheduled in %d minutes." % minutes)
        self.task_entry.set_text("")
        self._task_refresh()

    # ---------- clipboard stash ----------
    def _clip(self):
        box = self._card(
            "حافظة مضيف" if ar() else "Mudif clipboard",
            "احفظ ما نسخت هنا وارجع له في أي وقت. اضغط استرجاع "
            "فيرجع النص إلى الحافظة." if ar() else
            "Stash what you copied and return to it anytime. Restore "
            "puts the text back on the clipboard.")
        self.clip_status = self._status(box)
        box.pack_start(self._row(
            self._btn("احفظ الحافظة الآن" if ar() else "Stash clipboard now",
                      self._clip_stash),
            self._btn("امسح الكل" if ar() else "Clear all",
                      self._clip_clear, pill=False)), False, False, 0)
        self.clip_box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=6)
        box.pack_start(self.clip_box, False, False, 0)
        self._clip_refresh()
        return box

    def _clip_refresh(self):
        for child in list(self.clip_box.get_children()):
            self.clip_box.remove(child)
        items = load_json("clipboard.json", [])
        if not items:
            lab = Gtk.Label(label="الحافظة فارغة." if ar() else "Stash is empty.")
            lab.set_xalign(0)
            self.clip_box.pack_start(lab, False, False, 0)
        for i, it in enumerate(items[-12:][::-1]):
            row = Gtk.Box(spacing=8)
            text = str(it.get("text", ""))
            lab = Gtk.Label(label="• " + text[:90])
            lab.set_xalign(0); lab.set_line_wrap(True)
            row.pack_start(lab, True, True, 0)
            b = Gtk.Button(label="استرجاع" if ar() else "Restore")
            b.get_style_context().add_class("ghost")
            b.connect("clicked", lambda _b, txt=text: self._clip_restore(txt))
            row.pack_start(b, False, False, 0)
            self.clip_box.pack_start(row, False, False, 0)
        self.clip_box.show_all()

    def _clip_stash(self):
        text = ""
        for cmd in (["xclip", "-o", "-selection", "clipboard"],
                    ["xsel", "--clipboard", "--output"]):
            if which(cmd[0]):
                try:
                    text = subprocess.check_output(
                        cmd, timeout=3).decode("utf-8", "ignore").strip()
                except Exception:
                    text = ""
                if text:
                    break
        if not text:
            self.clip_status.set_text(
                "الحافظة فارغة أو أداة xclip غير مثبتة." if ar()
                else "Clipboard empty or xclip missing.")
            return
        items = load_json("clipboard.json", [])
        items.append({"text": text, "at": int(time.time())})
        save_json("clipboard.json", items[-60:])
        self.clip_status.set_text("حفظت في الحافظة." if ar() else "Stashed.")
        self._clip_refresh()

    def _clip_restore(self, text):
        for cmd in (["xclip", "-i", "-selection", "clipboard"],
                    ["xsel", "--clipboard", "--input"]):
            if which(cmd[0]):
                p = subprocess.Popen(cmd, stdin=subprocess.PIPE)
                p.communicate(text.encode())
                self.clip_status.set_text(
                    "رجع النص إلى الحافظة." if ar() else "Restored to clipboard.")
                return
        self.clip_status.set_text(
            "أداة xclip غير مثبتة." if ar() else "xclip missing.")

    def _clip_clear(self):
        save_json("clipboard.json", [])
        self._clip_refresh()

    # ---------- pairing ----------
    def _pair(self):
        box = self._card(
            "ربط الهاتف بالحاسوب" if ar() else "Pair phone and computer",
            "شغل الربط وافتح الرابط من حاسوبك على نفس WiFi. تنقل الملفات "
            "بين الهاتف والحاسوب برمز سري. لا حساب ولا خادم خارجي." if ar() else
            "Start pairing and open the link from your computer on the same "
            "WiFi. Files move with a secret code. No account, no outside server.")
        self.pair_status = self._status(box)
        box.pack_start(self._row(
            self._btn("شغل الربط" if ar() else "Start pairing",
                      self._share_start_pair),
            self._btn(t("stop"), self._share_stop, pill=False)), False, False, 0)
        return box

    def _share_start_pair(self):
        self._share_start()
        self.pair_status.set_text(self.share_status.get_text())

    # ---------- file sharing ----------
    def _share(self):
        box = self._card(t("share"),
            "خادم ملفات حقيقي على شبكتك المحلية. افتح الرابط من الحاسوب أو أي هاتف "
            "وحمّل وارفع الملفات. الرابط فيه رمز سري ويعمل فقط داخل نفس WiFi."
            if ar() else
            "A real LAN file server. Open the link from your computer or any "
            "phone to download and upload. Secret token, same WiFi only.")
        self.share_status = Gtk.Label(label="● " + ("متوقف" if ar() else "Stopped"))
        self.share_status.set_xalign(0); self.share_status.set_line_wrap(True)
        box.pack_start(self.share_status, False, False, 0)
        box.pack_start(self._row(
            self._btn(t("start"), self._share_start),
            self._btn(t("stop"), self._share_stop, pill=False),
            self._btn(t("open_folder"),
                      lambda: subprocess.Popen(["pcmanfm-qt", SHARED]),
                      pill=False)), False, False, 0)
        return box

    def _share_start(self):
        if not self.server:
            os.makedirs(SHARED, exist_ok=True)
            code = SHARE_SERVER.replace("__TOKEN__", self.token)
            self.server = subprocess.Popen(
                [sys.executable, "-c", code],
                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        url = "http://%s:8765/?k=%s" % (lan_ip(), self.token)
        self.share_status.set_text("● %s" % url)

    def _share_stop(self):
        if self.server:
            self.server.terminate(); self.server = None
        self.share_status.set_text("● " + ("متوقف" if ar() else "Stopped"))

    # ---------- Kali ----------
    def _kali(self):
        box = self._card(t("kali"),
            "أدوات كالي الحقيقية من مستودعات Debian. لا نضيف مستودع كالي حتى لا ينكسر النظام. "
            "أغلب الأدوات تعمل كاملة. أدوات راديو WiFi تحتاج محول USB خارجي أو روت. "
            "Wireshark للتحليل من ملفات وhashcat على المعالج فقط."
            if ar() else
            "Real Kali tools from Debian repositories. Kali repo is not added, "
            "it would break the system. WiFi radio tools need a USB adapter or "
            "root. Wireshark is file analysis, hashcat is CPU only.")
        self.kali_status = self._status(box)
        self._kali_refresh()
        box.pack_start(self._row(
            self._btn(t("install") + (" الكل" if ar() else " all"),
                      lambda: terminal(
                          "apt-get update && DEBIAN_FRONTEND=noninteractive "
                          "apt-get install -y " + " ".join(KALI_TOOLS))),
            self._btn(t("refresh"), self._kali_refresh, pill=False),
            self._btn("nmap", lambda: terminal("nmap --version; nmap -sn 127.0.0.1"),
                      pill=False)), False, False, 0)
        return box

    def _kali_refresh(self):
        have = [x for x in KALI_TOOLS if which(x.split("-")[0]) or which(x)]
        self.kali_status.set_text("%s: %d/%d  %s" % (
            t("installed"), len(have), len(KALI_TOOLS), "، ".join(have)))

    # ---------- Windows EXE ----------
    def _exe(self):
        wine = which("wine"); box64 = which("box64")
        box = self._card(t("exe"),
            ("Wine %s وBox64 %s. على معالج الهاتف ARM يشغل Box64 برامج x86_64 "
             "وداخله Wine يشغل EXE. على x86_64 يعمل Wine مباشرة. ليست كل برامج "
             "ويندوز تعمل. الألعاب الثقيلة وبرامج الحماية هي الأصعب." % (
                 t("installed") if wine else t("missing"),
                 t("installed") if box64 else t("missing"))) if ar() else
            ("Wine %s, Box64 %s. On ARM Box64 runs x86_64 and Wine runs the "
             "EXE inside it. On x86_64 Wine runs directly. Not every Windows "
             "program works. Heavy games and anti cheat are hardest." % (
                 t("installed") if wine else t("missing"),
                 t("installed") if box64 else t("missing"))))
        self.exe_path = Gtk.Entry()
        self.exe_path.set_placeholder_text("/mnt/mudif-shared/program.exe")
        box.pack_start(self.exe_path, False, False, 0)
        self.exe_status = self._status(box)
        box.pack_start(self._row(
            self._btn(t("choose"), self._exe_choose, pill=False),
            self._btn(t("run"), self._exe_run),
            self._btn(t("install") + " Wine",
                      lambda: terminal(
                          "apt-get update && DEBIAN_FRONTEND=noninteractive "
                          "apt-get install -y wine"), pill=False)),
            False, False, 0)
        return box

    def _exe_choose(self):
        dlg = Gtk.FileChooserDialog(title=t("choose"), parent=self,
                                    action=Gtk.FileChooserAction.OPEN)
        dlg.add_buttons("إلغاء", Gtk.ResponseType.CANCEL,
                        "فتح", Gtk.ResponseType.OK)
        if dlg.run() == Gtk.ResponseType.OK:
            self.exe_path.set_text(dlg.get_filename() or "")
        dlg.destroy()

    def _exe_run(self):
        path = self.exe_path.get_text().strip()
        if not path:
            self._exe_choose(); path = self.exe_path.get_text().strip()
        if not path:
            return
        import shlex
        if which("box64") and which("wine"):
            cmd = "box64 wine %s" % shlex.quote(path)
        elif which("wine"):
            cmd = "wine %s" % shlex.quote(path)
        else:
            self.exe_status.set_text(
                "Wine غير مثبت بعد. اضغط تثبيت Wine أولا." if ar()
                else "Wine is not installed yet. Install Wine first.")
            return
        terminal(cmd)

    # ---------- network lab ----------
    def _lab(self):
        box = self._card(t("lab"),
            "خوادم محلية حقيقية على منافذ عالية. موقع HTTP وخادم SSH وبروكسي SOCKS "
            "وأدوات WireGuard. VPN الهاتف الكامل يشتغل من تطبيق أندرويد نفسه."
            if ar() else
            "Real local servers on high ports. HTTP site, SSH server, SOCKS "
            "proxy and WireGuard tools. Phone wide VPN runs from the Android app.")
        ip = lan_ip()
        box.pack_start(self._row(
            self._btn("HTTP 8080", lambda: terminal(
                "cd /mnt/mudif-shared && python3 -m http.server 8080")),
            self._btn("SSH 2222", lambda: terminal(
                "command -v sshd >/dev/null || (apt-get update && "
                "DEBIAN_FRONTEND=noninteractive apt-get install -y openssh-server); "
                "mkdir -p /run/sshd ~/.ssh; ssh-keygen -A; "
                "/usr/sbin/sshd -p 2222 -o PermitRootLogin=yes; "
                "echo SSH ready: ssh root@%s -p 2222" % ip), pill=False),
            self._btn("SOCKS 1080", lambda: terminal(
                "command -v microsocks >/dev/null || (apt-get update && "
                "DEBIAN_FRONTEND=noninteractive apt-get install -y microsocks); "
                "echo SOCKS5 %s:1080; microsocks -p 1080" % ip), pill=False)),
            False, False, 0)
        box.pack_start(self._row(
            self._btn("WireGuard", lambda: terminal(
                "command -v wg >/dev/null || (apt-get update && "
                "DEBIAN_FRONTEND=noninteractive apt-get install -y wireguard-tools); "
                "wg --version"), pill=False),
            self._btn("ping DNS", lambda: terminal(
                "cat /etc/resolv.conf; ping -c2 1.1.1.1; ping -c2 example.com"),
                pill=False)), False, False, 0)
        return box

SHARE_SERVER = r'''
import http.server, os, urllib.parse
TOKEN = "__TOKEN__"; ROOT = "/mnt/mudif-shared"
os.makedirs(ROOT, exist_ok=True)
class H(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def ok(self, q): return urllib.parse.parse_qs(q).get("k", [""])[0] == TOKEN
    def do_GET(self):
        u = urllib.parse.urlparse(self.path)
        if not self.ok(u.query):
            self.send_response(403); self.end_headers(); self.wfile.write(b"forbidden"); return
        name = urllib.parse.unquote(u.path.lstrip("/"))
        path = os.path.join(ROOT, name)
        if name and os.path.isfile(path) and os.path.abspath(path).startswith(ROOT):
            data = open(path, "rb").read()
            self.send_response(200)
            self.send_header("Content-Disposition", "attachment; filename=%s" % os.path.basename(path))
            self.send_header("Content-Length", str(len(data))); self.end_headers()
            self.wfile.write(data); return
        items = "".join('<li><a href="/%s?k=%s">%s</a></li>' % (
            urllib.parse.quote(f), TOKEN, f) for f in sorted(os.listdir(ROOT)))
        html = ("<meta charset=utf-8><h2>Mudif</h2><ul>%s</ul>"
                '<form method=POST enctype=multipart/form-data action="/?k=%s">'
                '<input type=file name=f><button>Upload</button></form>'
                % (items, TOKEN)).encode()
        self.send_response(200); self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(html))); self.end_headers()
        self.wfile.write(html)
    def do_POST(self):
        u = urllib.parse.urlparse(self.path)
        if not self.ok(u.query):
            self.send_response(403); self.end_headers(); return
        length = int(self.headers.get("Content-Length", 0))
        body = self.rfile.read(length)
        ctype = self.headers.get("Content-Type", "")
        boundary = ctype.split("boundary=")[-1].encode()
        for part in body.split(b"--" + boundary):
            if b'filename="' in part:
                name = part.split(b'filename="')[1].split(b'"')[0].decode("utf-8", "ignore")
                data = part.split(b"\r\n\r\n", 1)[1].rstrip(b"\r\n")
                if name:
                    open(os.path.join(ROOT, os.path.basename(name)), "wb").write(data)
        self.send_response(303); self.send_header("Location", "/?k=" + TOKEN); self.end_headers()
http.server.ThreadingHTTPServer(("0.0.0.0", 8765), H).serve_forever()
'''

if __name__ == "__main__":
    Hub(); Gtk.main()
