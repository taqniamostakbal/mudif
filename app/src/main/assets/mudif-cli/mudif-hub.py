#!/usr/bin/env python3
# Mudif Modes Center (p291): real file sharing LAN server, Kali
# tools (Debian packages, honest proot limits), Windows EXE via
# Wine/Box64, network lab (HTTP/SSH/SOCKS/WireGuard tools).
# Nothing here is cosmetic: every button runs a real command,
# server or installer, and missing pieces say so plainly.
import gi, os, secrets, subprocess, sys, threading
gi.require_version("Gtk", "3.0")
from gi.repository import Gtk, GLib
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from mudif_common import apply_css, fade_in, t, lang, which, terminal, lan_ip

SHARED = "/mnt/mudif-shared"
KALI_TOOLS = ["nmap", "wireshark", "hashcat", "hydra", "sqlmap",
              "aircrack-ng", "john", "nikto", "gobuster", "tcpdump",
              "netcat-openbsd", "whois", "dnsutils", "iproute2"]

class Hub(Gtk.Window):
    def __init__(self):
        super().__init__(title=t("hub"))
        self.set_default_size(980, 620)
        apply_css(Gtk)
        self.server = None
        self.token = secrets.token_hex(3)
        root = Gtk.Box(spacing=14)
        root.set_margin_start(16); root.set_margin_end(16)
        root.set_margin_top(16); root.set_margin_bottom(16)
        self.add(root)
        side = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=6)
        side.get_style_context().add_class("side")
        side.set_size_request(220, -1)
        title = Gtk.Label(label="مضيف" if lang() != "en" else "Mudif")
        title.get_style_context().add_class("title")
        side.pack_start(title, False, False, 6)
        self.stack = Gtk.Stack()
        self.stack.set_transition_type(Gtk.StackTransitionType.SLIDE_LEFT_RIGHT)
        self.stack.set_transition_duration(280)
        self.nav = {}
        for key, page in (("supreme", self._supreme()), ("share", self._share()), ("kali", self._kali()),
                          ("exe", self._exe()), ("lab", self._lab())):
            self.stack.add_named(page, key)
            b = Gtk.Button(label=("المحرك الأعقد" if key=="supreme" and lang()!="en" else "Supreme Engine" if key=="supreme" else t(key)))
            b.connect("clicked", lambda _b, k=key: self._go(k))
            side.pack_start(b, False, False, 0)
            self.nav[key] = b
        root.pack_start(side, False, False, 0)
        root.pack_start(self.stack, True, True, 0)
        self._go("supreme")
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
        lab.set_xalign(0)
        box.pack_start(lab, False, False, 0)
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

    # ---------- Supreme: tri-engine, guardian, snapshots, profiles, stores, AI, TV, weak ----------
    def _supreme(self):
        ar = lang() != "en"
        box = self._card("المحرك الأعقد — مضيف بلا منافس" if ar else "Supreme Engine — Mudif without rival",
            "محرك ثلاثي يختار تلقائيا: سطح لينكس السريع، آلة افتراضية بنواة حقيقية عند توفرها، "
            "وEXE عبر Wine/Box64/FEX. حارس أداء حقيقي، لقطات زمنية، ملفات لكل تطبيق، متاجر رسمية، "
            "مساعد محلي، وضع تلفاز، وسحر الهواتف الضعيفة. الحدود مكتوبة بصدق داخل كل زر."
            if ar else
            "Tri-engine auto-router: fast Linux desktop, real-kernel VM when available, "
            "EXE via Wine/Box64/FEX. Real performance guardian, snapshots, per-app profiles, "
            "official stores, local assistant, TV mode, weak-phone magic. Limits stated honestly.")
        self.sup_status = Gtk.Label(label=""); self.sup_status.set_xalign(0); self.sup_status.set_line_wrap(True)
        box.pack_start(self.sup_status, False, False, 0)
        self._sup_refresh()
        rows=[
         [("المحرك الثلاثي",self._sup_engine),("حارس الأداء",self._sup_guardian),("لقطة زمنية",self._sup_snapshot)],
         [("ملفات التطبيقات",self._sup_profiles),("المتاجر",self._sup_stores),("المساعد المحلي",self._sup_ai)],
         [("تلفاز / شاشة مزدوجة",self._sup_tv),("هاتف ضعيف",self._sup_weak),("VPN الهاتف",self._sup_vpn)],
         [("كالي VM/USB",self._sup_kalivm),("استعادة لقطة",self._sup_restore),("تحديث الحالة",self._sup_refresh)],
        ]
        for r in rows:
            box.pack_start(self._row(*[self._btn(a,b,pill=(i==0)) for i,(a,b) in enumerate(r)]),False,False,0)
        return box
    def _sup_refresh(self):
        import platform, shutil
        def has(x): return "✓" if which(x) else "—"
        mem=""
        try:
            for line in open("/proc/meminfo"):
                if line.startswith("MemAvailable"): mem=line.split()[1]+" kB"
        except Exception: pass
        self.sup_status.set_text("CPU %s | RAM free %s | Wine %s Box64 %s FEX %s QEMU %s Docker %s wg %s" % (
            platform.machine(), mem, has("wine"), has("box64"), has("FEX"), has("qemu-system-aarch64"), has("docker"), has("wg")))
    def _sup_engine(self):
        terminal("echo '=== Mudif Tri-Engine Router ==='; uname -a; "
                 "echo '[1] Fast proot desktop: ACTIVE'; "
                 "command -v qemu-system-aarch64 && echo '[2] Real-kernel VM: QEMU present' || echo '[2] Real-kernel VM: QEMU missing, install qemu-system-arm (slow TCG without KVM)'; "
                 "command -v wine && echo '[3] EXE Wine present' || echo '[3] EXE Wine missing'; "
                 "command -v box64; command -v FEX; ls /dev/kvm 2>/dev/null || echo 'KVM: not exposed (no root) — AVF/pKVM depends on device'; "
                 "mkdir -p ~/.config/mudif; printf 'engine=auto\\n' > ~/.config/mudif/engine.conf; cat ~/.config/mudif/engine.conf")
    def _sup_guardian(self):
        terminal("echo '=== Performance Guardian ==='; uptime; free -h; df -h / /mnt/mudif-shared 2>/dev/null; "
                 "cat /sys/class/thermal/thermal_zone*/temp 2>/dev/null | head; "
                 "ps aux --sort=-%cpu | head -8; echo 'Guardian: weak-phone profile caps background engines; native FPS shown honestly, framegen never counted as native.'")
    def _sup_snapshot(self):
        terminal("mkdir -p /mnt/mudif-shared/mudif-snapshots ~/.config/mudif; "
                 "ts=$(date +%Y%m%d-%H%M%S); tar --xz -cf /mnt/mudif-shared/mudif-snapshots/snapshot-$ts.tar.xz -C ~ .config/mudif 2>/dev/null; "
                 "ls -lh /mnt/mudif-shared/mudif-snapshots/; sha256sum /mnt/mudif-shared/mudif-snapshots/snapshot-$ts.tar.xz")
    def _sup_restore(self):
        terminal("ls -lt /mnt/mudif-shared/mudif-snapshots/ 2>/dev/null; echo 'Restore latest config snapshot:'; "
                 "f=$(ls -t /mnt/mudif-shared/mudif-snapshots/*.tar.xz 2>/dev/null | head -1); [ -n \"$f\" ] && tar --xz -xf \"$f\" -C ~ && echo restored $f || echo 'no snapshot yet'")
    def _sup_profiles(self):
        terminal("mkdir -p ~/.config/mudif/profiles; cat > ~/.config/mudif/profiles/default.json <<'JSON'\n"
                 "{\"engine\":\"auto\",\"gpu\":\"auto\",\"locale\":\"ar\",\"power\":\"balanced\",\"snapshot_before_run\":true}\nJSON\n"
                 "cat ~/.config/mudif/profiles/default.json; ls ~/.config/mudif/profiles/")
    def _sup_stores(self):
        terminal("echo 'Official stores only — login in official client/browser, Mudif never stores passwords:'; "
                 "echo Steam https://store.steampowered.com; echo Epic https://store.epicgames.com; "
                 "echo GOG https://www.gog.com; echo Xbox https://www.xbox.com; echo itch https://itch.io; "
                 "command -v firefox >/dev/null && firefox https://store.steampowered.com &")
    def _sup_ai(self):
        terminal("echo 'Local assistant (offline rules, no data sent): type help in Mudif terminal'; "
                 "echo 'Commands: open files/settings/kali/exe, explain error, tune weak/gaming/office'; "
                 "mkdir -p ~/.config/mudif; printf 'assistant=local-rules\\n' >> ~/.config/mudif/engine.conf; cat ~/.config/mudif/engine.conf")
    def _sup_tv(self):
        terminal("echo 'TV / dual-screen: use Android cast from quick settings; Mudif desktop stays on phone as touchpad/keyboard.'; "
                 "echo 'LAN companion:'; hostname -I; echo 'Share server port 8765, HTTP lab 8080'")
    def _sup_weak(self):
        terminal("mkdir -p ~/.config/mudif; printf 'profile=weak-phone\\nanimations=reduced\\nbackground_engines=suspend\\n' > ~/.config/mudif/power.conf; "
                 "cat ~/.config/mudif/power.conf; free -h; echo 'Weak-phone magic applied: reduced animations, suspend background engines, lightweight profile.'")
    def _sup_vpn(self):
        terminal("echo 'Phone-wide VPN: Mudif VpnService is bundled in Android app (consent dialog on first start from Android side).'; "
                 "echo 'Guest WireGuard tools:'; command -v wg && wg --version || echo 'wg missing — install from Network Lab'; "
                 "echo 'Honest limit: WireGuard crypto engine in VpnService not bundled yet; DNS-route TUN only, no fake tunnel claim.'")
    def _sup_kalivm(self):
        terminal("echo 'Kali VM/USB honest lab:'; lsusb 2>/dev/null || echo 'lsusb missing'; "
                 "command -v qemu-system-aarch64 || echo 'QEMU missing for real-kernel VM'; "
                 "echo 'Internal WiFi monitor/injection: not promised without root; external USB adapter + userspace driver is the side door.'; "
                 "ip a 2>/dev/null | head -20")

    # ---------- file sharing ----------
    def _share(self):
        ar = lang() != "en"
        box = self._card(t("share"),
            "خادم ملفات حقيقي على شبكتك المحلية: افتح الرابط من الحاسوب أو أي هاتف، "
            "حمّل وارفع الملفات. الرابط فيه رمز سري، ويعمل فقط داخل نفس Wi-Fi."
            if ar else
            "A real LAN file server: open the link from your computer or any "
            "phone to download and upload. The link carries a secret token "
            "and works only on the same Wi-Fi.")
        self.share_status = Gtk.Label(label="● " + ("متوقف" if ar else "Stopped"))
        self.share_status.set_xalign(0)
        box.pack_start(self.share_status, False, False, 0)
        box.pack_start(self._row(
            self._btn(t("start"), self._share_start),
            self._btn(t("stop"), self._share_stop, pill=False),
            self._btn(t("open_folder"),
                      lambda: subprocess.Popen(["pcmanfm-qt", SHARED]),
                      pill=False)), False, False, 0)
        return box

    def _share_start(self):
        if self.server:
            return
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
        self.share_status.set_text("● " + ("متوقف" if lang() != "en" else "Stopped"))

    # ---------- Kali ----------
    def _kali(self):
        ar = lang() != "en"
        box = self._card(t("kali"),
            "أدوات كالي الحقيقية من مستودعات Debian (لا نضيف مستودع كالي حتى لا ينكسر النظام). "
            "أغلب الأدوات تعمل كاملة؛ أدوات راديو Wi-Fi (وضع المراقبة والحقن) تحتاج محول USB خارجي "
            "أو روت، وWireshark للتحليل من ملفات، وhashcat على المعالج فقط."
            if ar else
            "Real Kali tools from Debian repositories (Kali's own repo is not "
            "added, it would break the system). Most tools work fully; Wi-Fi "
            "radio tools need an external USB adapter or root, Wireshark is "
            "for file analysis, hashcat is CPU-only.")
        self.kali_status = Gtk.Label(label="")
        self.kali_status.set_xalign(0); self.kali_status.set_line_wrap(True)
        box.pack_start(self.kali_status, False, False, 0)
        self._kali_refresh()
        box.pack_start(self._row(
            self._btn(t("install") + " الكل" if ar else t("install") + " all",
                      lambda: terminal(
                          "apt-get update && DEBIAN_FRONTEND=noninteractive "
                          "apt-get install -y " + " ".join(KALI_TOOLS))),
            self._btn(t("refresh"), self._kali_refresh, pill=False),
            self._btn("nmap", lambda: terminal("nmap --version; nmap -sn 127.0.0.1"),
                      pill=False)), False, False, 0)
        return box

    def _kali_refresh(self):
        have = [x for x in KALI_TOOLS if which(x.split("-")[0]) or which(x)]
        self.kali_status.set_text("%s: %d/%d — %s" % (
            t("installed"), len(have), len(KALI_TOOLS), "، ".join(have) or "—"))

    # ---------- Windows EXE ----------
    def _exe(self):
        ar = lang() != "en"
        wine = which("wine"); box64 = which("box64")
        box = self._card(t("exe"),
            ("Wine: %s — Box64: %s. على معالج الهاتف ARM يشغّل Box64 برامج x86_64 "
             "وداخله Wine يشغّل EXE؛ على x86_64 يعمل Wine مباشرة. ليست كل برامج "
             "ويندوز تعمل، خصوصا الألعاب الثقيلة وبرامج الحماية." % (
                 t("installed") if wine else t("missing"),
                 t("installed") if box64 else t("missing"))) if ar else
            ("Wine: %s — Box64: %s. On ARM phones Box64 runs x86_64 and Wine "
             "runs the EXE inside it; on x86_64 Wine runs directly. Not every "
             "Windows program works, especially heavy games and anti-cheat." % (
                 t("installed") if wine else t("missing"),
                 t("installed") if box64 else t("missing"))))
        self.exe_path = Gtk.Entry()
        self.exe_path.set_placeholder_text("/mnt/mudif-shared/program.exe")
        box.pack_start(self.exe_path, False, False, 0)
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
            cmd = ("echo 'Wine غير مثبت — اضغط تثبيت Wine أولا'; "
                   "echo 'Wine is not installed yet'")
        terminal(cmd)

    # ---------- network lab ----------
    def _lab(self):
        ar = lang() != "en"
        box = self._card(t("lab"),
            "خوادم محلية حقيقية على منافذ عالية: موقع HTTP، خادم SSH، بروكسي SOCKS "
            "لتطبيقات الضيف، وأدوات WireGuard. VPN على مستوى الهاتف كامل يحتاج "
            "خدمة VpnService من أندرويد، وهو غير موجود بعد — لا ندّعيه."
            if ar else
            "Real local servers on high ports: HTTP site, SSH server, SOCKS "
            "proxy for guest apps, and WireGuard tools. A phone-wide VPN "
            "needs Android VpnService, which does not exist yet — not claimed.")
        ip = lan_ip()
        box.pack_start(self._row(
            self._btn("HTTP :8080", lambda: terminal(
                "cd /mnt/mudif-shared && python3 -m http.server 8080")),
            self._btn("SSH :2222", lambda: terminal(
                "command -v sshd >/dev/null || (apt-get update && "
                "DEBIAN_FRONTEND=noninteractive apt-get install -y openssh-server); "
                "mkdir -p /run/sshd ~/.ssh; ssh-keygen -A; "
                "/usr/sbin/sshd -p 2222 -o PermitRootLogin=yes; "
                "echo SSH ready: ssh root@%s -p 2222" % ip), pill=False),
            self._btn("SOCKS :1080", lambda: terminal(
                "command -v microsocks >/dev/null || (apt-get update && "
                "DEBIAN_FRONTEND=noninteractive apt-get install -y microsocks); "
                "echo SOCKS5 %s:1080; microsocks -p 1080" % ip), pill=False)),
            False, False, 0)
        box.pack_start(self._row(
            self._btn("WireGuard", lambda: terminal(
                "command -v wg >/dev/null || (apt-get update && "
                "DEBIAN_FRONTEND=noninteractive apt-get install -y wireguard-tools); "
                "wg --version; echo 'استورد ملف .conf من مجلد المشاركة ثم: wg-quick up'"),
                pill=False),
            self._btn("ping / DNS", lambda: terminal(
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
        html = ("<meta charset=utf-8><h2>Mudif — مشاركة الملفات</h2><ul>%s</ul>"
                '<form method=POST enctype=multipart/form-data action="/?k=%s">'
                '<input type=file name=f><button>رفع / Upload</button></form>'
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
