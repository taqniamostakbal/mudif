#!/usr/bin/env python3
# Mudif internal Terminal: black window, tabs, + and dropdown,
# real bash prompt and real commands through a real PTY per tab.
import gi
gi.require_version("Gtk", "3.0")
gi.require_version("Gdk", "3.0")
from gi.repository import Gtk, Gdk, GLib, Pango
import os, pty, re, signal, subprocess, sys

ANSI = re.compile(r"\x1b\[[0-9;?]*[ -/]*[@-~]|\x1b\][^\x07]*\x07|\x1b[()][0-9A-B]|\r")


class Tab(Gtk.ScrolledWindow):
    def __init__(self, shell_cmd, cwd):
        super().__init__()
        self.view = Gtk.TextView()
        self.view.set_editable(False)
        self.view.set_cursor_visible(True)
        self.view.override_font(
            Pango.FontDescription("Monospace 12"))
        self.view.get_style_context().add_class("term")
        self.add(self.view)
        self.buf = self.view.get_buffer()
        self.master, slave = pty.openpty()
        env = dict(os.environ, TERM="xterm-256color",
                   PS1=r"\u@mudif:\w\$ ")
        self.proc = subprocess.Popen(
            shell_cmd, stdin=slave, stdout=slave, stderr=slave,
            cwd=cwd, env=env, start_new_session=True,
            close_fds=True)
        os.close(slave)
        os.set_blocking(self.master, False)
        GLib.io_add_watch(self.master, GLib.IO_IN | GLib.IO_HUP,
                          self._readable)
        self.view.connect("key-press-event", self._key)

    def _readable(self, _fd, cond):
        try:
            data = os.read(self.master, 65536)
        except OSError:
            data = b""
        if data:
            text = ANSI.sub("", data.decode("utf-8", "replace"))
            # Backspace handling for line editing echo.
            for ch in text:
                if ch == "\x08":
                    end = self.buf.get_end_iter()
                    start = end.copy(); start.backward_char()
                    self.buf.delete(start, end)
                elif ch == "\x07":
                    pass
                else:
                    self.buf.insert(self.buf.get_end_iter(), ch)
            mark = self.buf.create_mark(
                None, self.buf.get_end_iter(), False)
            self.view.scroll_to_mark(mark, 0.0, False, 0, 1)
            return True
        return False

    def send(self, data):
        try:
            os.write(self.master, data)
        except OSError:
            pass

    def _key(self, _w, event):
        key = Gdk.keyval_name(event.keyval)
        ctrl = event.state & Gdk.ModifierType.CONTROL_MASK
        if ctrl and key.lower() == "c":
            self.send(b"\x03"); return True
        if ctrl and key.lower() == "d":
            self.send(b"\x04"); return True
        if ctrl and key.lower() == "l":
            self.send(b"\x0c"); return True
        special = {"Return": b"\n", "KP_Enter": b"\n",
                   "BackSpace": b"\x7f", "Tab": b"\t",
                   "Escape": b"\x1b", "Up": b"\x1b[A",
                   "Down": b"\x1b[B", "Right": b"\x1b[C",
                   "Left": b"\x1b[D", "Home": b"\x1b[H",
                   "End": b"\x1b[F", "Delete": b"\x1b[3~"}
        if key in special:
            self.send(special[key]); return True
        if event.string:
            self.send(event.string.encode("utf-8")); return True
        return False

    def close(self):
        try:
            os.killpg(os.getpgid(self.proc.pid), signal.SIGHUP)
        except Exception:
            pass


class Terminal(Gtk.Window):
    def __init__(self, cwd):
        super().__init__(title="طرفية مضيف")
        self.set_default_size(1000, 620)
        self.cwd = cwd
        css = Gtk.CssProvider()
        css.load_from_data(b"""
        window{background:#000}
        notebook{background:#000;border:none}
        notebook tab{background:#1c1c1c;color:#eee;padding:6px 14px;
          border:none;border-radius:8px 8px 0 0}
        notebook tab:checked{background:#000;color:#fff}
        .term,.term text{background:#000;color:#e8e8e8;caret-color:#fff}
        .bar{background:#1c1c1c;padding:4px}
        .bar button{background:transparent;border:none;box-shadow:none;
          color:#eee;padding:4px 12px;font-size:16px}
        .bar button:hover{background:#333;border-radius:6px}
        """)
        Gtk.StyleContext.add_provider_for_screen(
            self.get_screen(), css,
            Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)
        root = Gtk.Box(orientation=Gtk.Orientation.VERTICAL)
        bar = Gtk.Box(spacing=2)
        bar.get_style_context().add_class("bar")
        self.nb = Gtk.Notebook()
        self.nb.set_show_border(False)
        plus = Gtk.Button(label="+")
        plus.set_tooltip_text("تبويب جديد")
        plus.connect("clicked", lambda _b: self.new_tab())
        bar.pack_start(plus, False, False, 0)
        arrow = Gtk.Button(label="▾")
        arrow.set_tooltip_text("خيارات")
        arrow.connect("clicked", self._menu)
        bar.pack_start(arrow, False, False, 0)
        root.pack_start(bar, False, False, 0)
        root.pack_start(self.nb, True, True, 0)
        self.add(root)
        self.connect("destroy", Gtk.main_quit)
        self.new_tab()
        self.show_all()
        self.nb.get_nth_page(0).view.grab_focus()

    def new_tab(self, shell_cmd=None):
        shell_cmd = shell_cmd or ["/bin/bash", "--login"]
        tab = Tab(shell_cmd, self.cwd)
        label_box = Gtk.Box(spacing=6)
        label_box.pack_start(
            Gtk.Label(label=os.path.basename(shell_cmd[0])),
            False, False, 0)
        close = Gtk.Button(label="×")
        close.set_relief(Gtk.ReliefStyle.NONE)
        label_box.pack_start(close, False, False, 0)
        label_box.show_all()
        idx = self.nb.append_page(tab, label_box)
        close.connect("clicked", lambda _b, t=tab: self.close_tab(t))
        tab.show_all()
        self.nb.set_current_page(idx)
        tab.view.grab_focus()
        return tab

    def close_tab(self, tab):
        idx = self.nb.page_num(tab)
        if idx >= 0:
            tab.close()
            self.nb.remove_page(idx)
        if self.nb.get_n_pages() == 0:
            self.destroy()

    def _menu(self, button):
        menu = Gtk.Menu()
        for label, cb in (
                ("تبويب جديد (bash)", lambda: self.new_tab()),
                ("تبويب جديد (sh)",
                 lambda: self.new_tab(["/bin/sh"])),
                ("مسح الشاشة", self._clear),
                ("نسخ الكل", self._copy_all),
                ("إغلاق التبويب", lambda: self.close_tab(
                    self.nb.get_nth_page(
                        self.nb.get_current_page())))):
            item = Gtk.MenuItem(label=label)
            item.connect("activate", lambda _i, c=cb: c())
            menu.append(item)
        menu.show_all()
        menu.popup_at_widget(button, Gdk.Gravity.SOUTH_WEST,
                             Gdk.Gravity.NORTH_WEST, None)

    def _current(self):
        return self.nb.get_nth_page(self.nb.get_current_page())

    def _clear(self):
        tab = self._current()
        tab.buf.set_text("")
        tab.send(b"\n")

    def _copy_all(self):
        tab = self._current()
        text = tab.buf.get_text(tab.buf.get_start_iter(),
                                tab.buf.get_end_iter(), False)
        clip = Gtk.Clipboard.get(Gdk.SELECTION_CLIPBOARD)
        clip.set_text(text, -1); clip.store()


if __name__ == "__main__":
    cwd = sys.argv[1] if len(sys.argv) > 1 else os.path.expanduser("~")
    if not os.path.isdir(cwd):
        cwd = os.path.expanduser("~")
    Terminal(cwd)
    Gtk.main()
