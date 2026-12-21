#!/bin/sh
# Mudif direct desktop launcher (take 1, native :6).
# Runs startlxqt directly on the native :6 Termux:X11 server, no
# nested display, no VNC: the :7 Xvfb plus x11vnc plus guest
# vncviewer stack is gone. The session is detached from the app
# (setsid proot) so the desktop processes survive the app dying;
# the :6 server itself lives in the app's :xserver process, so a
# force-stop still cold-starts the desktop (design section 6).
# Production uses startlxqt (not manual component starts) so
# session.conf [Environment] (QT_QPA_PLATFORMTHEME=lxqt, LANG, fonts)
# applies exactly as on :7. lxqt-session is the anchor: the script
# waits on it, so the proot lives exactly as long as the session.
# Usage: lxqt6_session.sh <width> <height>   (default 848x480)
# The width and height are the full :6 viewer resolution, recorded
# in the log only: the :6 size itself is set by the viewer on
# attach (RandR), never by this script, and there is no 8 px
# subtraction anymore (the TigerVNC shrink rule died with :7).
# Env: MUDIF_MINIMAL_SESSION=1 prevents the non-essential daemons
# (gvfs, at-spi, pulseaudio, xiccd, qlipper) from starting; 0 (or
# unset) restores the full session. The app sets it from the Android
# API level: 1 only where the phantom killer exists (API 31+), 0 on
# API 30 and below, so the phone never loses audio, network locations
# in the file manager, or accessibility. The prevention runs BEFORE
# startlxqt, so nothing can activate the daemons mid-session.
W="${1:-848}"
H="${2:-480}"
MINIMAL="${MUDIF_MINIMAL_SESSION:-0}"
export HOME=/root
export LANG=ar_MA.UTF-8
DBUS_DIR=/usr/share/dbus-1/services
# D-Bus service files whose activation starts the daemons. Proven by
# inspection (p123 probe 1): gvfs Daemon + 5 volume monitors +
# Metadata, org.a11y.Bus. A user-dir shadow file does NOT work (probe
# C/C2: the bus daemon ignores /root/.local/share/dbus-1/services,
# gvfsd respawned twice), so the system files are renamed, which is
# deterministic: no file, no activation. The rename IS the backup.
MUDIF_DBUS_SERVICES="org.a11y.Bus.service org.gtk.vfs.Daemon.service org.gtk.vfs.AfcVolumeMonitor.service org.gtk.vfs.GoaVolumeMonitor.service org.gtk.vfs.GPhoto2VolumeMonitor.service org.gtk.vfs.Metadata.service org.gtk.vfs.MTPVolumeMonitor.service org.gtk.vfs.UDisks2VolumeMonitor.service"
# XDG autostart entries (Hidden=true in ~/.config/autostart shadows
# the system entry per the XDG spec, no system file touched).
MUDIF_AUTOSTART="at-spi-dbus-bus.desktop lxqt-qlipper-autostart.desktop pulseaudio.desktop xiccd.desktop"
if [ "$MINIMAL" = "1" ]; then
  echo "minimal session: preventing daemons"
  export NO_AT_BRIDGE=1
  for s in $MUDIF_DBUS_SERVICES; do
    if [ -f "$DBUS_DIR/$s" ]; then mv "$DBUS_DIR/$s" "$DBUS_DIR/$s.mudif-disabled"; fi
  done
  mkdir -p /root/.config/autostart /root/.config/pulse
  for a in $MUDIF_AUTOSTART; do
    printf "[Desktop Entry]\nHidden=true\n" > "/root/.config/autostart/$a"
  done
  # The panel volume plugin would autospawn pulseaudio through
  # libpulse even with the autostart entry shadowed, so autospawn
  # is disabled too. Back up a pre-existing client.conf first, but
  # only if it is not already the minimal state: a previous minimal
  # run that was never restored leaves autospawn = no behind, and
  # backing that up would make the full restore put it straight back
  # (proven 20 Nov: a full probe still had autospawn = no).
  if [ -f /root/.config/pulse/client.conf ] && [ ! -f /root/.config/pulse/client.conf.mudif-bak ] && ! grep -q "autospawn = no" /root/.config/pulse/client.conf; then
    cp /root/.config/pulse/client.conf /root/.config/pulse/client.conf.mudif-bak
  fi
  printf "autospawn = no\n" > /root/.config/pulse/client.conf
else
  echo "full session: restoring daemons"
  for s in $MUDIF_DBUS_SERVICES; do
    if [ -f "$DBUS_DIR/$s.mudif-disabled" ]; then mv "$DBUS_DIR/$s.mudif-disabled" "$DBUS_DIR/$s"; fi
  done
  for a in $MUDIF_AUTOSTART; do
    rm -f "/root/.config/autostart/$a"
  done
  if [ -f /root/.config/pulse/client.conf.mudif-bak ]; then
    if grep -q "autospawn = no" /root/.config/pulse/client.conf.mudif-bak; then
      rm -f /root/.config/pulse/client.conf /root/.config/pulse/client.conf.mudif-bak
    else
      mv /root/.config/pulse/client.conf.mudif-bak /root/.config/pulse/client.conf
    fi
  else
    rm -f /root/.config/pulse/client.conf
  fi
fi
mkdir -p /run/user/0
chmod 700 /run/user/0 2>/dev/null
export XDG_RUNTIME_DIR=/run/user/0
# Firefox must never resurrect the dead Mudif About server tabs
# (127.0.0.1:8898, pre-p149). Session restore brought them back on
# every launch even after the opener was fixed, because the tabs
# live in the profile sessionstore. Before the desktop starts:
# pin sane startup prefs in user.js (homepage, no session restore,
# no crash restore) and delete any sessionstore file whose decoded
# content still references :8898. Skipped while Firefox is running:
# it would rewrite the files on exit and user.js is read at start.
if ! pgrep -x firefox-esr >/dev/null 2>&1 && ! pgrep -x firefox >/dev/null 2>&1; then
  python3 - <<'PYEOF'
import glob, os, struct

def mozlz4_decode(data):
    # mozLz40\0 + uint32 LE uncompressed size + raw LZ4 block.
    if len(data) < 12 or data[:8] != b"mozLz40\x00":
        return data
    size = struct.unpack("<I", data[8:12])[0]
    src, out, i = data[12:], bytearray(), 0
    while i < len(src) and len(out) < size:
        token = src[i]; i += 1
        lit = token >> 4
        if lit == 15:
            while True:
                b = src[i]; i += 1; lit += b
                if b != 255: break
        out += src[i:i + lit]; i += lit
        if i >= len(src):
            break
        off = src[i] | (src[i + 1] << 8); i += 2
        if off == 0:
            break
        mlen = token & 15
        if mlen == 15:
            while True:
                b = src[i]; i += 1; mlen += b
                if b != 255: break
        mlen += 4
        start = len(out) - off
        for k in range(mlen):
            out.append(out[start + k])
    return bytes(out)

PREFS = (
    '// mudif: no dead localhost tab restore\n'
    'user_pref("browser.startup.page", 1);\n'
    'user_pref("browser.startup.homepage", "about:home");\n'
    'user_pref("browser.sessionstore.resume_from_crash", false);\n'
    'user_pref("browser.sessionstore.max_resumed_crashes", 0);\n'
)
for profile in glob.glob("/root/.mozilla/firefox/*"):
    if not os.path.isdir(profile):
        continue
    user_js = os.path.join(profile, "user.js")
    try:
        old = open(user_js).read() if os.path.exists(user_js) else ""
        if "mudif: no dead localhost" not in old:
            with open(user_js, "a") as f:
                f.write(PREFS)
    except OSError:
        pass
    targets = [os.path.join(profile, "sessionstore.jsonlz4")]
    targets += glob.glob(os.path.join(profile, "sessionstore-backups", "*"))
    for path in targets:
        try:
            if os.path.isfile(path) and b"8898" in mozlz4_decode(open(path, "rb").read()):
                os.remove(path)
                print("removed polluted sessionstore:", path)
        except OSError:
            pass
PYEOF
fi
# sample glass icons on desktop launchers
for pair in "pcmanfm-qt:files" "firefox-esr:browser" "qterminal:terminal" "lxqt-config:settings" "mudif-launcher:launcher"; do
  f="/root/Desktop/${pair%%:*}.desktop"; ic="${pair##*:}"
  [ -f "$f" ] && sed -i "s|^Icon=.*|Icon=/usr/share/icons/mudif-sample/$ic.png|" "$f"
done
# B calm desktop: trust every desktop launcher (red ! badge = untrusted .desktop)
# p213: do NOT symlink Desktop copies to /usr/share/applications. The
# absolute guest target dangles on the Android host side, so the next
# marker-gated LxqtLook writeText followed it and died ENOENT before
# the marker write, re-running gated staging (and its old rc.xml) on
# every start. Regular files + the trust xattr below are enough.
chmod +x /root/Desktop/*.desktop 2>/dev/null
python3 -c "import glob,os; [os.setxattr(p,'user.metadata::trust',b'true') for p in glob.glob('/root/Desktop/*.desktop')]" 2>/dev/null
# p188: force sample layout EVERY boot before startlxqt. Root cause
# p187: desktop-items-0.conf absent in guest (marker-gated staging
# stuck at p88), so pcmanfm auto-laid icons in 3 columns.
python3 - <<'PYEOF2'
import os,re
f="/root/.config/pcmanfm-qt/lxqt/settings.conf"; os.makedirs(os.path.dirname(f),exist_ok=True)
t=open(f).read() if os.path.exists(f) else "[Desktop]\n"
for k,v in [("DesktopIconSize","28"),("Font",'"Cairo,7,-1,5,50,0,0,0,0,0"'),("WorkAreaMargins","4, 4, 4, 4"),("DesktopCellMargins","@Size(1 1)")]:
    t=re.sub(rf"^{k}=.*$",f"{k}={v}",t,flags=re.M) if re.search(rf"^{k}=",t,re.M) else t.replace("[Desktop]","[Desktop]\n"+k+"="+v,1)
open(f,"w").write(t)
# qterminal insert-if-absent + clean professional prompt
qf="/root/.config/qterminal.org/qterminal.ini"; os.makedirs(os.path.dirname(qf),exist_ok=True)
t=open(qf).read() if os.path.exists(qf) else "[General]\n"
for k,v in [("fontFamily","DejaVu Sans Mono"),("fontSize","11"),("colorScheme","Mudif"),("TerminalMargin","8"),("HideTabBarWithOneTab","true")]:
    t=re.sub(rf"^{k}=.*$",f"{k}={v}",t,flags=re.M) if re.search(rf"^{k}=",t,re.M) else t.replace("[General]","[General]\n"+k+"="+v,1)
open(qf,"w").write(t)
b="/root/.bashrc"; t=open(b).read() if os.path.exists(b) else ""
# Remove the whole arabic-cli if..fi block: line removal left an
# orphan `fi` (bashrc:24 syntax error on p203 rig).
lines=t.splitlines(); out=[]; skip=False
for ln in lines:
    if skip:
        if ln.strip()=="fi": skip=False
        continue
    if "arabic-cli" in ln and ln.strip().startswith("if"):
        skip=True; continue
    if "arabic-cli" in ln or "نظام مضيف" in ln or ln.startswith("PS1=") or ln.startswith("# mudif-"):
        continue
    out.append(ln)
# Drop a lone orphan fi left by older line-removal if unbalanced.
depth=0; fixed=[]
for ln in out:
    st=ln.strip()
    if st.startswith("if ") or st=="if": depth+=1
    if st=="fi":
        if depth==0: continue
        depth-=1
    fixed.append(ln)
t="\n".join(fixed).rstrip()+"\nPS1='\\[\\e[35m\\]mudif\\[\\e[0m\\] \\[\\e[36m\\]\\w\\[\\e[0m\\] $ '\n"
open(b,"w").write(t)
# underline QSS direct to guest themes (marker zip bypass)
for q in ["/usr/share/lxqt/themes/mudif/lxqt-panel.qss"]:
    if os.path.exists(q):
        t=open(q).read()
        if "p189-underline" not in t: open(q,"a").write("\n/* p189-underline */ LXQtFancyMenuWindow{max-height:540px;max-width:580px;} LXQtFancyMenuWindow QToolButton{padding:2px;font-size:9pt;} LXQtFancyMenuWindow QListView::item{padding:2px;} #TaskBar LXQtTaskButton{border:none;border-radius:8px;background:qlineargradient(x1:0,y1:0,x2:0,y2:1,stop:0 transparent,stop:0.86 transparent,stop:0.87 #593BFE,stop:1 #593BFE);} #TaskBar LXQtTaskButton:on{background:qlineargradient(x1:0,y1:0,x2:0,y2:1,stop:0 rgba(89,59,254,0.18),stop:0.84 rgba(89,59,254,0.18),stop:0.85 #593BFE,stop:1 #593BFE);}\n")
PYEOF2
sed -i 's|^font=Cairo,.*|font=Cairo,9|' /root/.config/lxqt/lxqt.conf 2>/dev/null
W="$W" H="$H" python3 - <<'PYEOF'
import os, glob
W=int(os.environ.get("W","1280")); H=int(os.environ.get("H","720"))
order=["pcmanfm-qt.desktop","mudif-shared.desktop","firefox-esr.desktop","mudif-launcher.desktop","ai.storyteller.craft-anything.desktop","galculator.desktop"]
have=[os.path.basename(p) for p in glob.glob("/root/Desktop/*.desktop")]
names=[n for n in order if n in have]
step=max(56,(H-52)//max(1,len(names)))
x=8  # pcmanfm RTL mirrors x: 8 = physical right column
d="/root/.config/pcmanfm-qt/lxqt"; os.makedirs(d,exist_ok=True)
open(d+"/desktop-items-0.conf","w").write("\n".join(f"[{n}]\npos=@Point({x} {8+i*step})\n" for i,n in enumerate(names)))
# panel: RTL flips alignment; clock physical right = alignment Left,
# start/quicklaunch/taskbar physical left = alignment Right.
pf="/root/.config/lxqt/panel.conf"
if os.path.exists(pf):
    want={"mainmenu":"Right","customcommand":"Right","quicklaunch":"Right","taskbar":"Right","tray":"Left","statusnotifier":"Left","mount":"Left","volume":"Left","worldclock":"Left","kbindicator":"Left"}
    sec=None; out=[]
    for line in open(pf).read().splitlines():
        t=line.strip()
        if t.startswith("[") and t.endswith("]"): sec=t[1:-1]
        if sec in want and t.startswith("alignment="): line="alignment="+want[sec]
        if sec=="taskbar" and t.startswith("buttonStyle="): line="buttonStyle=0"
        if sec=="mainmenu" and t.startswith("type="): line="type=fancymenu"
        if sec in ("spacer","spacer2") and t.startswith("expandable="): line="expandable=true"
        out.append(line)
    out=[("plugins=worldclock, spacer, taskbar, quicklaunch, customcommand, mainmenu, spacer2" if l.startswith("plugins=") else l) for l in out]
    open(pf,"w").write("\n".join(out)+"\n")
# terminal professional: monospace, sane size, clean prompt
qf="/root/.config/qterminal.org/qterminal.ini"
if os.path.exists(qf):
    t=open(qf).read()
    for k,v in [("fontFamily","DejaVu Sans Mono"),("fontSize","11"),("colorScheme","Mudif"),("TerminalMargin","8"),("HideTabBarWithOneTab","true")]:
        t=__import__("re").sub(rf"^{k}=.*$",f"{k}={v}",t,flags=__import__("re").M)
    open(qf,"w").write(t)
PYEOF
echo "direct desktop :6 at ${W}x${H} (server size set by the viewer)"
( gtk-update-icon-cache -f /usr/share/icons/mudif 2>/dev/null; gtk-update-icon-cache -f /usr/share/icons/bloom-dark 2>/dev/null ) &
pkill -f mudif-widget.py 2>/dev/null; rm -f /usr/local/bin/mudif-widget.py
mkdir -p /root/.config/mudif/empty-desktop
# pcmanfm resolves desktop folder via user-dirs.dirs (glib special
# dir), NOT the XDG_DESKTOP_DIR env: point it at the empty dir so
# its icons cannot overlap the Mudif shell column. Wallpaper layer
# stays. Other user dirs preserved.
python3 - <<'PYEOF4'
import os,re
f="/root/.config/user-dirs.dirs"; os.makedirs(os.path.dirname(f),exist_ok=True)
t=open(f).read() if os.path.exists(f) else ""
line='XDG_DESKTOP_DIR="/root/.config/mudif/empty-desktop"'
t=re.sub(r"^XDG_DESKTOP_DIR=.*$",line,t,flags=re.M) if re.search(r"^XDG_DESKTOP_DIR=",t,re.M) else t+line+"\n"
open(f,"w").write(t)
PYEOF4
python3 - <<'PYEOF3'
import os,re
f="/root/.config/pcmanfm-qt/lxqt/settings.conf"; t=open(f).read() if os.path.exists(f) else "[Desktop]\n"
for k,v in [("Wallpaper","/usr/share/backgrounds/mudif-wallpaper-green.png"),("WallpaperMode","stretch"),("HideDesktopItems","true"),("ShowHome","false"),("ShowTrash","false"),("ShowComputer","false"),("ShowNetwork","false")]:
    t=re.sub(rf"^{k}=.*$",f"{k}={v}",t,flags=re.M) if re.search(rf"^{k}=",t,re.M) else t.replace("[Desktop]","[Desktop]\n"+k+"="+v,1)
open(f,"w").write(t)
PYEOF3
rm -f /tmp/mudif-shell.ready
XDG_DESKTOP_DIR=/root/.config/mudif/empty-desktop DISPLAY=127.0.0.1:6 startlxqt > "/root/lxqt6-session-$(date +%s).log" 2>&1 &
LXQT_PID=$!
echo "$LXQT_PID" > /tmp/mudif-lxqt6.pid
# p201: Mudif shell inside the guest (same X11 layer as cursor).
# p202: capture LXQT_PID before this subshell; echo $! after it
# waited on the subshell and the session died ~5s after start.
# p206 supervisor: owner phone shell absent (only pill/edge/
# wallpaper/mouse) with panel killed = no taskbar at all. Relaunch
# the shell whenever it dies, log every exit, never one-shot.
( # Restart the shell only when its code changed. Killing a
  # healthy shell on every desktop entry made column/taskbar
  # vanish and reappear (owner flicker report).
  SHELL_HASH=$(md5sum /usr/local/bin/mudif-shell.py 2>/dev/null | cut -d' ' -f1)
  if [ "$SHELL_HASH" != "$(cat /tmp/mudif-shell.hash 2>/dev/null)" ]; then
    pkill -f mudif-shell.py 2>/dev/null
    echo "$SHELL_HASH" > /tmp/mudif-shell.hash
  fi
  # Root cause owner phone (only pill+wallpaper, no shell):
  # shell imports gi/Gtk3/cairo, but nothing ensured those
  # packages in the guest; rig rootfs had them from other
  # installs, owner rootfs may not, so it died on import and
  # the supervisor relaunched a corpse every 5s while the
  # panel killer removed the fallback taskbar. Heal once.
  if ! python3 -c "import gi; gi.require_version('Gtk','3.0'); gi.require_version('Wnck','3.0'); from gi.repository import Gtk, Wnck; import cairo, gi._gi_cairo" 2>>/tmp/mudif-shell.log; then
    echo "$(date) installing shell deps python3-gi gir1.2-gtk-3.0 gir1.2-wnck-3.0 python3-cairo python3-gi-cairo" >>/tmp/mudif-shell.log
    DEBIAN_FRONTEND=noninteractive apt-get update >>/tmp/mudif-shell.log 2>&1
    DEBIAN_FRONTEND=noninteractive apt-get install -y python3-gi gir1.2-gtk-3.0 gir1.2-wnck-3.0 python3-cairo python3-gi-cairo >>/tmp/mudif-shell.log 2>&1
    # A shell started before python3-gi-cairo landed keeps the
    # no-cairo fallback forever; restart it once so the real
    # wallpaper backdrop draw takes over.
    pkill -f mudif-shell.py 2>/dev/null
  fi
  for i in $(seq 1 120); do
    [ -S /tmp/.X11-unix/X6 ] && break; sleep 0.25
  done
  while true; do
    if ! pgrep -f mudif-shell.py >/dev/null 2>&1; then
      echo "$(date) launching mudif-shell" >>/tmp/mudif-shell.log
      DISPLAY=127.0.0.1:6 HOME=/root XDG_RUNTIME_DIR=/run/user/0 \
        nohup python3 /usr/local/bin/mudif-shell.py >>/tmp/mudif-shell.log 2>&1 &
    fi
    sleep 5
  done ) &
# Mudif shell replaces LXQt panel; pcmanfm desktop stays ONLY as
# penguin wallpaper layer (killing it = black background, p192).
# Its icons are hidden: empty XDG desktop dir + hide keys below.
( while true; do
    # Mudif shell is the taskbar. Kill LXQt panel as soon as it
    # appears; the Android waiting card covers this whole phase.
    pkill -x lxqt-panel 2>/dev/null
    sleep 0.25
  done ) &
wait "$LXQT_PID"
