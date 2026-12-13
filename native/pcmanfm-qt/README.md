# pcmanfm-qt mudif rebuild (F-Droid route)
Shipped: pcmanfm-qt 2.1.0-6mudif1 (arm64+amd64), binary only.
Recovered spec (audit 2026-12-13 + binary inspection):
- Base: Debian pcmanfm-qt 2.1.0 source (LGPL-2.1-or-later).
- Modification 1: per-widget menu-bar stylesheet: the menu bar reads the
  staged per-theme QSS itself (setStyleSheet on QMenuBar), so Mudif themes
  restyle the menu bar without a global stylesheet.
- Modification 2: Arabic translation pcmanfm-qt_ar.ts compiled in.
Rebuild: apt-get source pcmanfm-qt=2.1.0-6 (Debian 13), apply menu-bar QSS
patch in pcmanfm/mainwindow.cpp (setStyleSheet from theme QSS path),
add translations/pcmanfm-qt_ar.ts, dpkg-buildpackage -b.
Status: patch to be re-derived against upstream source in the guest rig;
binary inspection confirms QMenuBar+setStyleSheet symbols present.
