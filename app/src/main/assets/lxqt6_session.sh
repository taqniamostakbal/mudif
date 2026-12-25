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
# p293 shm fix: proot/Android SysV shm returns ENOSYS (38)
# 'Unable to create shared memory segment'. Disable MIT-SHM in Qt/X11
# and give POSIX shm a writable /dev/shm fallback.
export QT_X11_NO_MITSHM=1
export _X11_NO_MITSHM=1
export XLIB_SKIP_ARGB_VISUALS=1
mkdir -p /dev/shm /tmp/.mudif-shm 2>/dev/null; chmod 1777 /dev/shm 2>/dev/null || true
# p291: guest language follows the Android choice (language file
# staged by LxqtLook.stageShell); Darija only when ar-MA picked.
MUDIF_LANG="$(cat /root/.config/mudif/language 2>/dev/null || echo ar)"
case "$MUDIF_LANG" in
  en) export LANG=en_US.UTF-8 LANGUAGE=en ;;
  ar-MA) export LANG=ar_MA.UTF-8 LANGUAGE=ar ;;
  *) export LANG=ar_MA.UTF-8 LANGUAGE=ar ;;
esac
DBUS_DIR=/usr/share/dbus-1/services
# D-Bus service files whose activation starts the daemons. Proven by
# inspection (p123 probe 1): gvfs Daemon + 5 volume monitors +
# Metadata, org.a11y.Bus. A user-dir shadow file does NOT work (probe
# C/C2: the bus daemon ignores /root/.local/share/dbus-1/services,
# gvfsd respawned twice), so the system files are renamed, which is
# deterministic: no file, no activation. The rename IS the backup.
# org.gtk.vfs.Metadata.service AND org.gtk.vfs.Daemon.service
# are deliberately NOT in this list: Metadata owns the
# gvfs-metadata store where metadata::trust lives (libfm-qt
# reads THAT, not the user xattr, for the red "!" badge,
# rig-proven p29/p30), and Daemon is what makes gvfs the
# default GIO VFS at all. p287 proof: with Daemon disabled,
# gio fell back to the local VFS and every set failed with
# "setting attribute metadata::trust not supported", even
# with gvfsd-metadata started by hand. Volume monitors stay
# disabled; gvfsd itself only starts on demand.
MUDIF_DBUS_SERVICES="org.a11y.Bus.service org.gtk.vfs.AfcVolumeMonitor.service org.gtk.vfs.GoaVolumeMonitor.service org.gtk.vfs.GPhoto2VolumeMonitor.service org.gtk.vfs.MTPVolumeMonitor.service org.gtk.vfs.UDisks2VolumeMonitor.service"
# XDG autostart entries (Hidden=true in ~/.config/autostart shadows
# the system entry per the XDG spec, no system file touched).
MUDIF_AUTOSTART="at-spi-dbus-bus.desktop lxqt-qlipper-autostart.desktop pulseaudio.desktop xiccd.desktop"
# Undo an earlier minimal build renaming Metadata/Daemon away.
for s in org.gtk.vfs.Metadata.service org.gtk.vfs.Daemon.service; do
  if [ -f "$DBUS_DIR/$s.mudif-disabled" ] && [ ! -f "$DBUS_DIR/$s" ]; then
    mv "$DBUS_DIR/$s.mudif-disabled" "$DBUS_DIR/$s"
  fi
done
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
# p255: only point Icon= at a sample PNG that exists. The old
# unconditional sed left blank desktop icons when the PNG was
# absent (marker-gated staging); repair such launchers back to
# their real theme icon name instead of a missing file.
# Owner 2026-12-21: program icons are the programs' own icons.
# Never point a launcher at a composed sample PNG; repair any
# launcher an older build pointed at mudif-sample back to the
# real theme icon name from its own .desktop file.
for pair in "pcmanfm-qt:system-file-manager" "firefox-esr:firefox-esr" "qterminal:qterminal" "lxqt-config:preferences-system" "libreoffice-startcenter:libreoffice-startcenter" "mudif-launcher:mudif-launcher"; do
  f="/root/Desktop/${pair%%:*}.desktop"; real="${pair##*:}"
  if [ -f "$f" ]; then
    sed -i "s|^Icon=/usr/share/icons/mudif-sample/.*|Icon=$real|" "$f"
  fi
done
# Calculator/browser desktop icons fell back to a pale generic
# document/cloud glyph, near-invisible on the purple wallpaper
# text (p284). Repair only a launcher whose Icon= resolves to
# no file in any guest theme, and only to a candidate icon
# that really exists in the guest; a working user icon stays.
python3 - <<'PYEOF'
import glob, os, re
def icon_exists(name):
    if not name:
        return False
    if name.startswith("/"):
        return os.path.exists(name)
    pats = ["/usr/share/icons/*/%s/*/%s.*" % (ctx, name)
            for ctx in ("apps", "places")]
    pats += ["/usr/share/icons/*/*/apps/%s.*" % name,
             "/usr/share/icons/*/scalable/apps/%s.*" % name,
             "/usr/share/pixmaps/%s.*" % name]
    return any(glob.glob(p) for p in pats)
for launcher, candidates in (
        ("galculator", ("galculator", "accessories-calculator",
                        "org.gnome.Calculator")),
        ("firefox-esr", ("firefox-esr-desktop", "firefox-esr",
                         "applications-internet"))):
    f = "/root/Desktop/%s.desktop" % launcher
    try:
        t = open(f, encoding="utf-8").read()
    except OSError:
        continue
    m = re.search(r"^Icon=(.*)$", t, re.M)
    if m and icon_exists(m.group(1).strip()):
        continue
    for cand in candidates:
        if icon_exists(cand):
            t = re.sub(r"^Icon=.*$", "Icon=" + cand, t,
                       count=1, flags=re.M) if m else \
                t.replace("[Desktop Entry]",
                          "[Desktop Entry]\nIcon=" + cand, 1)
            open(f, "w", encoding="utf-8").write(t)
            break
PYEOF
# B calm desktop: trust every desktop launcher (red ! badge = untrusted .desktop)
# p213: do NOT symlink Desktop copies to /usr/share/applications. The
# absolute guest target dangles on the Android host side, so the next
# marker-gated LxqtLook writeText followed it and died ENOENT before
# the marker write, re-running gated staging (and its old rc.xml) on
# every start. Regular files + the trust xattr below are enough.
# Explorer restored exactly as the approved This PC picture
# (owner 2026-12-21): windowed Files opens mudif-explorer, so
# the pcmanfm red Root Instance bar never appears. pcmanfm-qt
# still draws the desktop icons/wallpaper only (old system,
# untouched). Keep the launcher filename, icon, name and the
# owner's saved position; only Exec changes.
if [ -f /root/Desktop/pcmanfm-qt.desktop ]; then
  sed -i 's|^Exec=pcmanfm-qt.*|Exec=mudif-explorer|' /root/Desktop/pcmanfm-qt.desktop
fi
# Dev apps do not belong on the desktop (audit p285: the Qt
# terminal icon sat there; Start already hides these, the
# desktop did not). qterminal.desktop kept QTerminal's own
# name/icon even after its Exec was rewritten to
# mudif-terminal, so it read as a Qt dev leftover. Remove
# the staged launchers (the programs stay installed and in
# Start/search; الطرفية there is mudif's own) and prune
# their saved icon positions so no ghost cell remains.
python3 - <<'PYEOF'
import glob, os, re
DEV = {"qterminal", "com.github.lxqt.qterminal", "assistant",
       "designer", "linguist", "fluid", "qdbusviewer", "vim",
       "gvim", "nvim", "imagemagick", "display-im6",
       "display-im6.q16", "display-im7.q16",
       "org.qtproject.qtdesigner", "org.qtproject.qtlinguist",
       "org.qtproject.qtassistant"}
removed = []
for f in glob.glob("/root/Desktop/*.desktop"):
    if os.path.basename(f)[:-8] in DEV:
        try:
            os.remove(f); removed.append(os.path.basename(f))
        except OSError as e:
            print("desktop dev icon remove failed:", f, e)
if removed:
    print("removed dev desktop icons:", " ".join(sorted(removed)))
    items = "/root/.config/pcmanfm-qt/lxqt/desktop-items-0.conf"
    try:
        old = open(items, encoding="utf-8").read()
        for name in removed:
            old = re.sub(r"^\[%s\]\s*\npos=@Point\([^)]*\)\s*\n?"
                         % re.escape(name), "", old, flags=re.M)
        open(items, "w", encoding="utf-8").write(old)
    except OSError:
        pass
PYEOF
# Recycle Bin on the desktop, bottom-right like the owner's
# Windows picture (2026-12-21). A real launcher into Explorer's
# real Trash folder; pcmanfm's own ShowTrash item has no
# controllable position, so it is turned off in settings below
# to avoid a duplicate. Created only when absent; its saved
# position is preserved like every other icon.
mkdir -p /root/Desktop /root/.local/share/Trash/files
if [ ! -f /root/Desktop/mudif-trash.desktop ]; then
  cat > /root/Desktop/mudif-trash.desktop <<'EOF'
[Desktop Entry]
Type=Application
Name=سلة المهملات
Name[ar]=سلة المهملات
Exec=mudif-explorer /root/.local/share/Trash/files
Icon=user-trash
Terminal=false
EOF
fi
chmod +x /root/Desktop/*.desktop 2>/dev/null
# Both names: guest libfm-qt reads metadata::trust via gvfs,
# other builds read metadata::trusted (local proof 2026-12-21:
# trust-only still showed the Execute dialog, trusted launched).
# Per-file with logging: the old one-liner list comprehension
# aborted on the first setxattr failure (proot/Android FS can
# refuse user xattrs) and silently left every later icon
# untrusted. NOTE: xattr alone never cleared the badge
# (p29/p30); the gio loop after startlxqt below is the fix,
# this stays as belt-and-suspenders.
python3 - <<'PYEOF'
import glob, os
for p in sorted(glob.glob("/root/Desktop/*.desktop")):
    for k in ("user.metadata::trust", "user.metadata::trusted"):
        try:
            os.setxattr(p, k, b"true")
        except OSError as e:
            print("trust xattr failed:", p, k, e)
PYEOF
# Old desktop, improved only: do not force icon size, font,
# terminal, prompt, panel QSS or lxqt.conf on every boot.
# LxqtLook owns first staging; the user's later choices stay.
W="$W" H="$H" python3 - <<'PYEOF'
import os, glob
W=int(os.environ.get("W","1280")); H=int(os.environ.get("H","720"))
order=["pcmanfm-qt.desktop","mudif-shared.desktop","firefox-esr.desktop","mudif-launcher.desktop","ai.storyteller.craft-anything.desktop","galculator.desktop"]
have=[os.path.basename(p) for p in glob.glob("/root/Desktop/*.desktop")]
names=[n for n in order if n in have]+sorted(n for n in have if n not in order and n!="mudif-trash.desktop")
# Windows desktop (owner 2026-12-21, no layers): pcmanfm-qt
# draws these icons on the wallpaper itself, in a regular
# grid of columns from the physical LEFT like his Windows
# picture. pcmanfm RTL mirrors x (pos x=W-120 shows at the
# left edge, x=8 at the right edge; proven in Xvfb proof).
# Rows stop above the 48px taskbar, then next column inward.
rows=max(1,(H-64)//84)
d="/root/.config/pcmanfm-qt/lxqt"; os.makedirs(d,exist_ok=True)
items=d+"/desktop-items-0.conf"
# Owner 2026-12-21: HE places desktop programs anywhere and
# they stay there. pcmanfm-qt writes the dragged position to
# desktop-items-0.conf itself; the old code rewrote this file
# with a fixed grid on EVERY boot, erasing his placement.
# Preserve every existing position verbatim; only seed a
# position for a launcher that has none yet, in a free cell.
import re
old=open(items).read() if os.path.exists(items) else ""
pos={}
for m in re.finditer(r"^\[([^\]]+)\]\s*\npos=@Point\((-?\d+) (-?\d+)\)",old,re.M):
    pos[m.group(1)]=(int(m.group(2)),int(m.group(3)))
used=set(pos.values())
for n in names:
    if n in pos: continue
    i=0
    while True:
        col,row=divmod(i,rows); cell=(max(8,W-120-col*96),8+row*84); i+=1
        if cell not in used: break
    pos[n]=cell; used.add(cell)
# Recycle Bin seeds bottom-right (physical right = pos x 8,
# last row above the taskbar); if the owner drags it elsewhere
# his saved position wins on every later boot.
if "mudif-trash.desktop" in have and "mudif-trash.desktop" not in pos:
    cell=(8,8+(rows-1)*84)
    if cell in used:
        cell=(104,8+(rows-1)*84)
    pos["mudif-trash.desktop"]=cell; used.add(cell)
keep=names+(["mudif-trash.desktop"] if "mudif-trash.desktop" in pos else [])+sorted(n for n in pos if n not in names and n!="mudif-trash.desktop")
out=[f"[{n}]\npos=@Point({pos[n][0]} {pos[n][1]})\n" for n in keep]
open(items,"w").write("\n".join(out))
PYEOF
echo "direct desktop :6 at ${W}x${H} (server size set by the viewer)"
# Desktop right-click = Windows menu (owner 2026-12-21):
# the shell passive-grabs button 3 on the pcmanfm desktop
# window itself (mudif-shell.py DesktopMenu). An openbox
# Desktop-context Right bind passive-grabs the same button
# first, the shell grab then fails BadAccess and pcmanfm
# shows its native menu (proven p284). Remove that bind
# from an existing guest rc.xml, only that bind.
python3 - <<'PYEOF'
import re
rc="/root/.config/openbox/rc.xml"
try:
    t=open(rc,encoding="utf-8").read()
except OSError:
    t=""
if "mudif-shell --desktop-menu" in t:
    t2=re.sub(r'\s*<mousebind button="Right" action="Press">\s*'
              r'<action name="Execute"><command>'
              r'mudif-shell --desktop-menu</command></action>\s*'
              r'</mousebind>', '', t, count=1)
    if t2!=t:
        open(rc,"w",encoding="utf-8").write(t2)
PYEOF
# Cairo cache BEFORE any UI starts, synchronously: backgrounded
# fc-cache raced startlxqt/shell, fontconfig had no Cairo yet and
# every surface fell back to Noto/DejaVu for the whole session
# (owner 2026-12-21: "خط كايرو ما تطبقش"). One dir, fast.
fc-cache -f /usr/share/fonts/truetype/cairo 2>/dev/null
echo "font Cairo resolves to: $(fc-match Cairo 2>/dev/null)"
( gtk-update-icon-cache -f /usr/share/icons/mudif 2>/dev/null; gtk-update-icon-cache -f /usr/share/icons/bloom-dark 2>/dev/null ) &
mkdir -p /root/Desktop
# Old desktop: pcmanfm-qt draws the real /root/Desktop
# launchers on the wallpaper itself. No shell column window,
# no layer. user-dirs.dirs is what pcmanfm resolves.
python3 - <<'PYEOF4'
import os,re
f="/root/.config/user-dirs.dirs"; os.makedirs(os.path.dirname(f),exist_ok=True)
t=open(f).read() if os.path.exists(f) else ""
line='XDG_DESKTOP_DIR="/root/Desktop"'
t=re.sub(r"^XDG_DESKTOP_DIR=.*$",line,t,flags=re.M) if re.search(r"^XDG_DESKTOP_DIR=",t,re.M) else t+line+"\n"
open(f,"w").write(t)
PYEOF4
python3 - <<'PYEOF3'
import os,re
f="/root/.config/pcmanfm-qt/lxqt/settings.conf"; os.makedirs(os.path.dirname(f),exist_ok=True)
t=open(f).read() if os.path.exists(f) else ""
# Improvement only: repair a desktop that would paint black.
# A valid wallpaper and every other user choice stay untouched.
if "[Desktop]" not in t:
    t=t.rstrip()+"\n[Desktop]\n"
def get(k):
    m=re.search(rf"^{k}=(.*)$",t,flags=re.M)
    return m.group(1).strip() if m else ""
def put(k,v):
    global t
    t=re.sub(rf"^{k}=.*$",f"{k}={v}",t,flags=re.M) if re.search(rf"^{k}=",t,re.M) else t.replace("[Desktop]","[Desktop]\n"+k+"="+v,1)
wp=get("Wallpaper"); mode=get("WallpaperMode")
# Sample B (owner choice): purple premium wallpaper. Only the
# old green default is replaced; a user-picked wallpaper stays.
if wp.endswith("mudif-wallpaper-green.png") and os.path.exists("/usr/share/backgrounds/mudif-wallpaper-premium.png"):
    put("Wallpaper","/usr/share/backgrounds/mudif-wallpaper-premium.png"); wp=get("Wallpaper")
if mode=="none" or not wp or not os.path.exists(wp):
    for cand in ("/usr/share/backgrounds/mudif-wallpaper-premium.png",
                 "/usr/share/backgrounds/mudif-wallpaper-green.png",
                 "/usr/share/backgrounds/mudif-wallpaper-gradient.png",
                 "/usr/share/backgrounds/mudif-wallpaper.png"):
        if os.path.exists(cand):
            put("Wallpaper",cand); break
    if mode in ("", "none"):
        put("WallpaperMode","stretch")
if get("BgColor").lower() in ("", "#000000", "black"):
    put("BgColor","#EAF4EA")
# The Recycle Bin is the mudif-trash.desktop launcher seeded
# bottom-right above; pcmanfm's own trash item would duplicate
# it at an uncontrollable position.
if get("ShowTrash").lower() != "false":
    put("ShowTrash","false")
# Desktop label contrast (p284): the staged FgColor=#241B4D
# with a white shadow was picked for the light gradient
# wallpaper; on the dark premium wallpaper the calculator/
# browser labels sit on the big purple text and vanish.
# Repair only the known staged pair, matched to the actual
# wallpaper: dark wallpaper -> white label, dark shadow
# (pcmanfm-qt draws ShadowColor offset behind FgColor);
# light wallpaper -> the staged pair back. A user-picked
# colour pair is never touched.
fg, shadow = get("FgColor").lower(), get("ShadowColor").lower()
wp = get("Wallpaper")  # refresh: repair above may have set it
dark_wp = any(k in wp.lower() for k in ("premium", "dark"))
if dark_wp and fg in ("", "#241b4d", "#000000", "black"):
    put("FgColor", "#FFFFFF"); put("ShadowColor", "#14092E")
elif not dark_wp and fg == "#ffffff" and shadow == "#14092e":
    put("FgColor", "#241B4D"); put("ShadowColor", "#FFFFFF")
open(f,"w").write(t)
PYEOF3
rm -f /tmp/mudif-shell.ready /tmp/mudif-openbox.spawn /tmp/mudif-lxqt-session.spawn /tmp/mudif-shell.spawn /tmp/mudif-pcmanfm.spawn
XDG_DESKTOP_DIR=/root/Desktop DISPLAY=127.0.0.1:6 startlxqt > "/root/lxqt6-session-$(date +%s).log" 2>&1 &
LXQT_PID=$!
echo "$LXQT_PID" > /tmp/mudif-lxqt6.pid
# Red "!" badge root fix: libfm-qt reads metadata::trust from
# the gvfs-metadata store, settable only via gio on the LIVE
# session bus, and a set while pcmanfm-qt runs does not clear
# the badge live (p30). So: wait for the bus, check each
# desktop launcher, gio-set the untrusted ones, then restart
# the desktop process ONCE so icons re-read trusted in this
# same session (not "next launch"). All trusted = no restart,
# no flicker. Logged to /root/icon-trust.log, never silent.
# p286: every gio set FAILED and no gvfs-metadata store was
# ever created, with stderr thrown away. The Metadata service
# file carries SystemdService=gvfs-metadata.service; with no
# systemd user session in proot, bus activation can fail
# before the daemon ever runs. So start gvfsd-metadata
# DIRECTLY on the session bus (it registers its name itself),
# pre-create its store dir, pin HOME/XDG for gio, set BOTH
# trust and trusted, and log gio stderr verbatim.
( mkdir -p /root/.local/share/gvfs-metadata
  meta_started=0
  for i in $(seq 1 40); do
    bus=""
    for pid in $(pgrep -f '[l]xqt-session'); do
      bus=$(tr '\0' '\n' < /proc/$pid/environ 2>/dev/null | grep '^DBUS_SESSION_BUS_ADDRESS=' | cut -d= -f2-)
      [ -n "$bus" ] && break
    done
    [ -z "$bus" ] && [ -S /run/user/0/bus ] && bus="unix:path=/run/user/0/bus"
    if [ -n "$bus" ]; then
      export DBUS_SESSION_BUS_ADDRESS="$bus" HOME=/root \
        XDG_DATA_HOME=/root/.local/share XDG_RUNTIME_DIR=/run/user/0
      if [ "$meta_started" = "0" ] && ! pgrep -f '[g]vfsd-metadata' >/dev/null 2>&1; then
        if [ -x /usr/libexec/gvfsd-metadata ]; then
          echo "starting gvfsd-metadata directly (bus activation bypass)"
          setsid /usr/libexec/gvfsd-metadata >>/root/gvfsd-metadata.log 2>&1 &
        else
          echo "gvfsd-metadata binary MISSING"
        fi
        meta_started=1
        sleep 1
      fi
      changed=0; failed=0
      for f in /root/Desktop/*.desktop; do
        [ -f "$f" ] || continue
        if gio info -a metadata::trust "$f" 2>/dev/null | grep -q 'metadata::trust: true'; then
          echo "trusted: $f"
        elif gio set "$f" metadata::trust true && \
             gio set "$f" metadata::trusted true; then
          echo "gio trust set: $f"; changed=1
        else
          echo "gio trust FAILED: $f"; failed=1
        fi
      done
      if [ "$changed" = "1" ] && pgrep -f 'pcmanfm-qt --desktop' >/dev/null 2>&1; then
        echo "restarting desktop once so badges clear now"
        pkill -f 'pcmanfm-qt --desktop'; sleep 0.4
        DISPLAY=127.0.0.1:6 HOME=/root XDG_RUNTIME_DIR=/run/user/0 \
          XDG_DESKTOP_DIR=/root/Desktop \
          setsid pcmanfm-qt --desktop --profile=lxqt >>/tmp/mudif-session.log 2>&1 &
      fi
      [ "$failed" = "0" ] && break
    fi
    sleep 1
  done
  echo "icon-trust loop done; store:"; ls -la /root/.local/share/gvfs-metadata/ 2>&1
  ) > /root/icon-trust.log 2>&1 &
# System as in the owner's pictures (2026-12-21): pcmanfm-qt =
# wallpaper + desktop icons only, openbox = windows,
# mudif-shell = dark taskbar + Start Tiles + search + tray +
# Action Center (one opaque dock, no column, no layer),
# mudif-explorer = Files. lxqt-panel config is untouched; it
# simply does not run beside the shell (two taskbars = glitch),
# so the supervisor stops it and keeps the shell alive.
( for i in $(seq 1 120); do
    [ -S /tmp/.X11-unix/X6 ] && break; sleep 0.25
  done
  # Give startlxqt a short grace period, then repair any core
  # component that is missing, including one that never started.
  # Per-component throttling prevents a restart storm.
  sleep 8
  while true; do
    for comp in openbox lxqt-session; do
      if ! pgrep -x "$comp" >/dev/null 2>&1; then
        NOW=$(date +%s); LAST=$(cat "/tmp/mudif-$comp.spawn" 2>/dev/null || echo 0)
        if [ $((NOW-LAST)) -ge 15 ]; then
          echo "$NOW" > "/tmp/mudif-$comp.spawn"
          echo "$(date) $comp absent, starting" >>/tmp/mudif-session.log
          DISPLAY=127.0.0.1:6 HOME=/root XDG_RUNTIME_DIR=/run/user/0 \
            XDG_DESKTOP_DIR=/root/Desktop \
            setsid "$comp" >>/tmp/mudif-session.log 2>&1 &
        fi
      fi
    done
    if ! pgrep -f 'pcmanfm-qt --desktop' >/dev/null 2>&1; then
      NOW=$(date +%s); LAST=$(cat /tmp/mudif-pcmanfm.spawn 2>/dev/null || echo 0)
      if [ $((NOW-LAST)) -ge 15 ]; then
        echo "$NOW" > /tmp/mudif-pcmanfm.spawn
        echo "$(date) pcmanfm-qt desktop absent, starting" >>/tmp/mudif-session.log
        DISPLAY=127.0.0.1:6 HOME=/root XDG_RUNTIME_DIR=/run/user/0 \
          XDG_DESKTOP_DIR=/root/Desktop \
          setsid pcmanfm-qt --desktop --profile=lxqt >>/tmp/mudif-session.log 2>&1 &
      fi
    fi
    # One taskbar only: stop lxqt-panel if the session respawned
    # it, and keep mudif-shell alive (throttled, logged).
    pkill -x lxqt-panel 2>/dev/null
    if ! pgrep -f 'mudif-shell' >/dev/null 2>&1; then
      NOW=$(date +%s); LAST=$(cat /tmp/mudif-shell.spawn 2>/dev/null || echo 0)
      if [ $((NOW-LAST)) -ge 15 ]; then
        echo "$NOW" > /tmp/mudif-shell.spawn
        echo "$(date) mudif-shell absent, starting" >>/tmp/mudif-session.log
        DISPLAY=127.0.0.1:6 HOME=/root XDG_RUNTIME_DIR=/run/user/0 \
          XDG_DESKTOP_DIR=/root/Desktop LANG=ar_MA.UTF-8 LANGUAGE=ar \
          setsid mudif-shell >>/tmp/mudif-session.log 2>&1 &
      fi
    fi
    # Ready is live health, never a stale marker.
    if pgrep -x openbox >/dev/null 2>&1 && pgrep -f 'mudif-shell' >/dev/null 2>&1 \
       && pgrep -f 'pcmanfm-qt --desktop' >/dev/null 2>&1; then
      touch /tmp/mudif-shell.ready
    else
      rm -f /tmp/mudif-shell.ready
    fi
    sleep 2
  done ) &
wait "$LXQT_PID"
