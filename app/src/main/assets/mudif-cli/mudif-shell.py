#!/usr/bin/env python3
"""Mudif desktop shell INSIDE the guest (owner order 2026-12-19).

The Android overlay shell sat above the X11 surface: the mouse
cursor rendered under it and clicks went to the desktop behind,
so nothing was clickable with the mouse, and portrait broke.
This shell is a real guest X11 program: cursor, icons, taskbar
and start menu live in the same layer, clicks are real.

Real installed programs only: parsed from
/usr/share/applications/*.desktop (NoDisplay skipped), real
icons via the icon theme / Icon path, launched by their Exec.
"""
import os, re, subprocess, sys, glob
from PyQt6.QtWidgets import (QApplication, QWidget, QLabel, QVBoxLayout,
                             QHBoxLayout, QGridLayout, QPushButton, QFrame)
from PyQt6.QtCore import Qt, QTimer, QSize
from PyQt6.QtGui import QIcon, QFont

PURPLE = "#593BFE"
PREFER = ["firefox-esr", "firefox", "chromium", "libreoffice-writer",
          "libreoffice-startcenter", "vlc", "pcmanfm-qt", "qterminal",
          "galculator", "okular", "geany"]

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
    name = d.get("Name[ar]") or d.get("Name")
    exe = d.get("Exec")
    if not name or not exe:
        return None
    exe = re.sub(r"\s*%[fFuUdDnNickvm]", "", exe).replace("%%", "%")
    if d.get("Terminal", "").lower() == "true":
        exe = "qterminal -e " + exe
    return {"id": os.path.basename(path)[:-8], "name": name,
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
def icon_for(a, size):
    # Real icon, robustly: theme lookup alone returns null when the
    # guest icon theme is unset or Icon carries an extension, which
    # rendered blank cells. Search the real icon dirs by name.
    ic = (a.get("icon") or "").strip()
    key = (ic, size)
    if key in _icon_cache:
        return _icon_cache[key]
    q = QIcon()
    if ic.startswith("/") and os.path.exists(ic):
        q = QIcon(ic)
    else:
        name = re.sub(r"\.(png|svg|xpm)$", "", os.path.basename(ic))
        if name:
            q = QIcon.fromTheme(name)
            if q.isNull() or q.availableSizes() == []:
                pats = ["/usr/share/icons/*/*/apps/%s.*" % name,
                        "/usr/share/icons/*/*/*/apps/%s.*" % name,
                        "/usr/share/icons/hicolor/*/apps/%s.*" % name,
                        "/usr/share/pixmaps/%s.*" % name,
                        "/usr/local/share/icons/*/*/apps/%s.*" % name]
                hits = []
                for pat in pats:
                    hits += [h for h in glob.glob(pat)
                             if h.rsplit(".", 1)[-1].lower() in ("png", "svg", "xpm")]
                # Prefer the size closest to what we render.
                def dist(h):
                    m = re.search(r"/(\d+)x\d+/", h)
                    return abs(int(m.group(1)) - size) if m else 999
                hits.sort(key=dist)
                if hits:
                    q = QIcon(hits[0])
        if q.isNull() or q.availableSizes() == []:
            for fb in ("application-x-executable", "system-run",
                       "preferences-system"):
                q = QIcon.fromTheme(fb)
                if not q.isNull() and q.availableSizes() != []:
                    break
                hits = glob.glob("/usr/share/icons/*/*/apps/%s.*" % fb) + \
                    glob.glob("/usr/share/icons/hicolor/*/apps/%s.*" % fb)
                if hits:
                    q = QIcon(sorted(hits)[0])
                    break
    _icon_cache[key] = q
    return q

def launch(a):
    env = dict(os.environ)
    env.setdefault("DISPLAY", "127.0.0.1:6")
    env["HOME"] = "/root"
    env.setdefault("XDG_RUNTIME_DIR", "/run/user/0")
    try:
        subprocess.Popen(a["exec"], shell=True, env=env,
                         stdout=open("/tmp/mudif-shell.log", "ab"),
                         stderr=subprocess.STDOUT,
                         start_new_session=True)
    except Exception:
        pass

class Cell(QWidget):
    def __init__(self, a, icon_px, label_pt, dark=False, on_click=None):
        super().__init__()
        self.a = a
        self.on_click = on_click
        self.setCursor(Qt.CursorShape.PointingHandCursor)
        lay = QVBoxLayout(self)
        lay.setContentsMargins(2, 3, 2, 3)
        lay.setSpacing(1)
        img = QLabel()
        img.setAlignment(Qt.AlignmentFlag.AlignCenter)
        img.setFixedSize(icon_px, icon_px)
        pix = icon_for(a, icon_px).pixmap(QSize(icon_px, icon_px))
        if not pix.isNull():
            img.setPixmap(pix.scaled(icon_px, icon_px,
                          Qt.AspectRatioMode.KeepAspectRatio,
                          Qt.TransformationMode.SmoothTransformation))
        lay.addWidget(img)
        lab = QLabel(a["name"])
        lab.setAlignment(Qt.AlignmentFlag.AlignCenter)
        lab.setWordWrap(True)
        f = QFont("Cairo", label_pt)
        f.setBold(True)
        lab.setFont(f)
        lab.setStyleSheet("color:%s;" % ("#1E1B3A" if dark else "white"))
        lay.addWidget(lab)
    def mousePressEvent(self, e):
        if e.button() == Qt.MouseButton.LeftButton:
            launch(self.a)
            if self.on_click:
                self.on_click()

class Shell:
    def __init__(self, app):
        self.app = app
        self.apps = load_apps()
        scr = app.primaryScreen().geometry()
        self.W, self.H = scr.width(), scr.height()
        self.start = None
        self.column = None
        self.bar = None
        self.build_column()
        self.build_taskbar()
        t = QTimer()
        t.timeout.connect(self.tick)
        t.start(20000)
        self.tick()
        # Rotation: X11 geometry changes on rotate; rebuild every
        # fixed-position window for the new size. Poll as backup:
        # geometryChanged is not emitted by every X server resize.
        self._rot = QTimer()
        self._rot.setSingleShot(True)
        self._rot.timeout.connect(self.rebuild)
        scr = app.primaryScreen()
        if scr is not None:
            scr.geometryChanged.connect(lambda _g: self._rot.start(300))
        app.primaryScreenChanged.connect(lambda _s: self._rot.start(300))
        poll = QTimer()
        poll.timeout.connect(self._check_geometry)
        poll.start(1000)
    def _check_geometry(self):
        g = self.app.primaryScreen().geometry()
        if (g.width(), g.height()) != (self.W, self.H):
            self._rot.start(200)
    def rebuild(self):
        g = self.app.primaryScreen().geometry()
        if (g.width(), g.height()) == (self.W, self.H) and self.bar is not None:
            return
        self.W, self.H = g.width(), g.height()
        if self.start is not None:
            self.start.close()
            self.start = None
        for w in (self.column, self.bar):
            if w is not None:
                w.close()
                w.deleteLater()
        self.build_column()
        self.build_taskbar()
        self.tick()
    def frameless(self, w):
        w.setWindowFlags(Qt.WindowType.FramelessWindowHint |
                         Qt.WindowType.WindowStaysOnTopHint |
                         Qt.WindowType.Tool)
        w.setAttribute(Qt.WidgetAttribute.WA_TranslucentBackground)
    def build_column(self):
        col = QWidget()
        self.frameless(col)
        lay = QVBoxLayout(col)
        lay.setContentsMargins(0, 4, 0, 0)
        lay.setSpacing(2)
        max_items = max(0, (self.H - 120) // 64)
        for a in self.apps[:max_items]:
            lay.addWidget(Cell(a, 34, 8))
        lay.addStretch()
        col.setFixedWidth(84)
        col.move(self.W - 90, 0)
        col.resize(84, self.H - 52)
        col.show()
        self.column = col
    def build_taskbar(self):
        bar = QWidget()
        self.frameless(bar)
        bar.setAttribute(Qt.WidgetAttribute.WA_TranslucentBackground, False)
        bar.setStyleSheet("background:rgba(255,255,255,242);"
                          "border-top:1px solid #E2E0F5;")
        lay = QHBoxLayout(bar)
        lay.setContentsMargins(10, 2, 10, 2)
        lang = QLabel("عربي")
        lang.setFont(QFont("Cairo", 10))
        lay.addWidget(lang)
        lay.addStretch()
        start_btn = QPushButton()
        logo = "/usr/share/backgrounds/mudif-wallpaper-green.png"
        start_btn.setIcon(QIcon("/usr/share/icons/mudif-sample/launcher.png")
                          if os.path.exists("/usr/share/icons/mudif-sample/launcher.png")
                          else QIcon.fromTheme("start-here"))
        start_btn.setIconSize(QSize(30, 30))
        start_btn.setFixedSize(40, 40)
        start_btn.setStyleSheet("border:none;background:transparent;")
        start_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        start_btn.clicked.connect(self.toggle_start)
        lay.addWidget(start_btn)
        for a in self.apps[:5 if self.W >= self.H else 3]:
            b = QPushButton()
            b.setIcon(icon_for(a, 28))
            b.setIconSize(QSize(28, 28))
            b.setFixedSize(40, 40)
            b.setToolTip(a["name"])
            b.setStyleSheet("border:none;background:transparent;"
                            "border-bottom:3px solid transparent;")
            b.setCursor(Qt.CursorShape.PointingHandCursor)
            b.clicked.connect(lambda _=False, a=a, b=b: (
                launch(a),
                b.setStyleSheet("border:none;background:rgba(89,59,254,0.12);"
                                "border-bottom:3px solid %s;" % PURPLE)))
            lay.addWidget(b)
        search = QPushButton("⌕  ابحث هنا")
        search.setFont(QFont("Cairo", 10))
        search.setFixedSize(110 if self.W >= 700 else 76, 32)
        search.setStyleSheet("background:#F1F0FA;border:1px solid #E2E0F5;"
                             "border-radius:14px;color:#475569;")
        search.setCursor(Qt.CursorShape.PointingHandCursor)
        search.clicked.connect(lambda: launch({"exec": "lxqt-runner"}))
        lay.addWidget(search)
        lay.addStretch()
        self.clock = QLabel()
        self.clock.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.clock.setFont(QFont("Cairo", 10))
        lay.addWidget(self.clock)
        bar.setFixedSize(self.W, 48)
        bar.move(0, self.H - 48)
        bar.show()
        self.bar = bar
    def tick(self):
        import datetime
        now = datetime.datetime.now()
        days = ["الاثنين", "الثلاثاء", "الأربعاء", "الخميس",
                "الجمعة", "السبت", "الأحد"]
        self.clock.setText("%02d:%02d\n%s %d" % (
            now.hour, now.minute, days[now.weekday()], now.day))
    def toggle_start(self):
        if self.start is not None:
            self.start.close()
            self.start = None
            return
        panel = QWidget()
        self.frameless(panel)
        panel.setAttribute(Qt.WidgetAttribute.WA_TranslucentBackground, False)
        panel.setStyleSheet("background:rgba(255,255,255,247);"
                            "border:1px solid #E2E0F5;border-radius:16px;")
        lay = QVBoxLayout(panel)
        lay.setContentsMargins(16, 10, 16, 8)
        search = QPushButton("⌕   ابحث في التطبيقات والملفات والإعدادات")
        search.setFont(QFont("Cairo", 11))
        search.setFixedHeight(34)
        search.setStyleSheet("background:#F1F0FA;border:1px solid #E2E0F5;"
                             "border-radius:16px;color:#475569;")
        search.clicked.connect(lambda: (launch({"exec": "lxqt-runner"}),
                                        self.toggle_start()))
        lay.addWidget(search)
        title = QLabel("مثبتة")
        title.setFont(QFont("Cairo", 11, QFont.Weight.Bold))
        lay.addWidget(title)
        grid = QGridLayout()
        grid.setSpacing(4)
        cols = 6 if self.W >= self.H else 4
        for i, a in enumerate(self.apps[:12]):
            grid.addWidget(Cell(a, 32, 8, dark=True,
                                on_click=self.toggle_start),
                           i // cols, i % cols)
        lay.addLayout(grid)
        title2 = QLabel("موصى به")
        title2.setFont(QFont("Cairo", 11, QFont.Weight.Bold))
        lay.addWidget(title2)
        row = QHBoxLayout()
        for a in (self.apps[12:16] or self.apps[:4]):
            row.addWidget(Cell(a, 24, 8, dark=True,
                               on_click=self.toggle_start))
        lay.addLayout(row)
        foot = QHBoxLayout()
        power = QPushButton("⏻  طاقة")
        power.setFont(QFont("Cairo", 11, QFont.Weight.Bold))
        power.setStyleSheet("border:none;color:%s;" % PURPLE)
        power.clicked.connect(self.toggle_start)
        foot.addWidget(power)
        foot.addStretch()
        user = QLabel("مستخدم مضيف  ●")
        user.setFont(QFont("Cairo", 11, QFont.Weight.Bold))
        foot.addWidget(user)
        lay.addLayout(foot)
        w = min(560, self.W - 24)
        panel.setFixedWidth(w)
        panel.adjustSize()
        panel.move((self.W - w) // 2, self.H - 56 - panel.height())
        panel.show()
        self.start = panel

def main():
    app = QApplication(sys.argv)
    app.setFont(QFont("Cairo", 10))
    shell = Shell(app)
    sys.exit(app.exec())

if __name__ == "__main__":
    main()
