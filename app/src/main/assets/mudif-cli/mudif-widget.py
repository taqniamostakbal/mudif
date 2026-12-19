#!/usr/bin/env python3
# Mudif desktop widget: real date/time + real weather (IP location, open-meteo, no key)
import json, urllib.request, datetime
def weather():
    try:
        loc=json.load(urllib.request.urlopen('https://ipapi.co/json/',timeout=6))
        lat,lon,city=loc['latitude'],loc['longitude'],loc.get('city','')
        u=f'https://api.open-meteo.com/v1/forecast?latitude={lat}&longitude={lon}&current=temperature_2m,weather_code'
        cur=json.load(urllib.request.urlopen(u,timeout=6))['current']
        return f"{city}  {cur['temperature_2m']}°C"
    except Exception:
        return "الطقس غير متاح"
try:
    from PyQt6.QtWidgets import QApplication, QLabel, QWidget, QVBoxLayout
    from PyQt6.QtCore import Qt, QTimer
except Exception:
  try:
    from PyQt5.QtWidgets import QApplication, QLabel, QWidget, QVBoxLayout
    from PyQt5.QtCore import Qt, QTimer
  except Exception:
    import tkinter as tk
    r=tk.Tk(); r.overrideredirect(True); r.geometry('240x120+590+320'); r.configure(bg='white')
    def tick():
        n=datetime.datetime.now(); c.config(text=n.strftime('%H:%M')); d.config(text=n.strftime('%A %d/%m/%Y')); r.after(1000,tick)
    c=tk.Label(r,font=('Sans',30,'bold'),fg='#241B4D',bg='white'); c.pack()
    d=tk.Label(r,font=('Sans',14),fg='#593BFE',bg='white'); d.pack()
    tk.Label(r,text=weather(),font=('Sans',14),bg='white').pack(); tick(); r.mainloop(); raise SystemExit
import sys
app=QApplication(sys.argv)
w=QWidget(); w.setWindowFlags(Qt.WindowType.FramelessWindowHint|Qt.WindowType.Tool|Qt.WindowType.WindowStaysOnBottomHint)
w.setAttribute(Qt.WidgetAttribute.WA_TranslucentBackground)
lay=QVBoxLayout(w); clock=QLabel(); date=QLabel(); wx=QLabel(weather())
for l in (clock,date,wx): l.setAlignment(Qt.AlignmentFlag.AlignCenter); lay.addWidget(l)
clock.setStyleSheet('font-size:42px;font-weight:bold;color:#241B4D')
date.setStyleSheet('font-size:16px;color:#593BFE'); wx.setStyleSheet('font-size:16px;color:#241B4D')
w.setStyleSheet('background:rgba(255,255,255,180);border-radius:20px;padding:12px')
def tick():
    n=datetime.datetime.now(); clock.setText(n.strftime('%H:%M')); date.setText(n.strftime('%A %d/%m/%Y'))
tick(); t=QTimer(); t.timeout.connect(tick); t.start(1000)
w.resize(300,170); w.move(40,40); w.show(); sys.exit(app.exec())
