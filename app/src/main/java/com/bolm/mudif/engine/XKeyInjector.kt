package com.bolm.mudif.engine

import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors

/**
 * Direct X11 key injection into the :6 server (TCP 127.0.0.1:6006)
 * via the XTEST extension, from the Android process itself.
 *
 * Why not xdotool in the guest (the old path): it needed xdotool
 * installed by an apt run fired on keyboard show (silent failure
 * when dpkg/network/lock was broken), and every key was a shell
 * command typed into the guest PTY (queued behind whatever the
 * shell was running, echoed, slow). On the owner phone the keys
 * simply did nothing. This path has no guest dependency at all:
 * no xdotool, no apt, no PTY, no shell. It is the same mechanism
 * xdotool itself uses (XTestFakeInput), spoken directly.
 *
 * Proven on the Instabox rig 2026-12-19 against the real
 * Termux:X11 server: XTEST major opcode 132, KeyPress/KeyRelease
 * events with evdev+8 keycodes delivered to the focused window.
 * Server quirks measured there: QueryExtension reply carries
 * present at byte 8 and major opcode at byte 9 (not the textbook
 * 1/8), and GetKeyboardMapping returns an empty map, so keycodes
 * come from the fixed evdev table below (the server's XKB map is
 * the standard pc105 one), never from the core mapping.
 */
object XKeyInjector {

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "mudif-xkey").apply { isDaemon = true }
    }

    private var socket: Socket? = null
    @Volatile private var lastPressMs = 0L
    private var xtestMajor = 0
    private var rootWindow = 0

    /** Last failure, for the keyboard header to surface. */
    @Volatile var lastError: String? = null
        private set

    // One shared sticky-modifier state for pill bar + PC keyboard:
    // pill CTRL then PC-keyboard C must send Ctrl+C (owner p205).
    // Paint listener: pill CTRL stayed purple after the PC
    // keyboard consumed the sticky (rig p209). Every change
    // notifies so all surfaces repaint from the one truth.
    @Volatile var onStickyChanged: (() -> Unit)? = null
    @Volatile var stickyCtrl = false
        set(v) { field = v; onStickyChanged?.invoke() }
    @Volatile var stickyAlt = false
        set(v) { field = v; onStickyChanged?.invoke() }
    fun consumeSticky(): Pair<Boolean, Boolean> {
        val c = stickyCtrl; val a = stickyAlt
        stickyCtrl = false; stickyAlt = false
        return c to a
    }

    // evdev keycodes; X keycode = evdev + 8.
    private const val KEY_ESC = 1
    private const val KEY_BACKSPACE = 14
    private const val KEY_TAB = 15
    private const val KEY_ENTER = 28
    private const val KEY_LEFTCTRL = 29
    private const val KEY_LEFTSHIFT = 42
    private const val KEY_LEFTALT = 56
    private const val KEY_SPACE = 57
    private const val KEY_DELETE = 111
    private const val KEY_LEFT = 105
    private const val KEY_RIGHT = 106
    private const val KEY_UP = 103
    private const val KEY_DOWN = 108
    private const val SPARE_KEYCODE = 200 // X keycode, remapped per exotic char

    private val charEvdev: Map<Char, Int> = buildMap {
        val rows = listOf(
            "1234567890-=" to 2,
            "qwertyuiop[]" to 16,
            "asdfghjkl;'`" to 30,
            "\\zxcvbnm,./" to 43
        )
        for ((chars, first) in rows) {
            chars.forEachIndexed { i, c -> put(c, first + i) }
        }
        put(' ', KEY_SPACE)
    }

    private val shiftedBase: Map<Char, Char> = mapOf(
        '!' to '1', '@' to '2', '#' to '3', '$' to '4', '%' to '5',
        '^' to '6', '&' to '7', '*' to '8', '(' to '9', ')' to '0',
        '_' to '-', '+' to '=', '{' to '[', '}' to ']', '|' to '\\',
        ':' to ';', '"' to '\'', '~' to '`', '<' to ',', '>' to '.',
        '?' to '/'
    )

    /** Type one character (Latin/digit/punct from the table, any
     *  other char via a temporary spare-keycode remap, the same
     *  mechanism xdotool type uses). Modifiers wrap the press. */
    fun typeChar(ch: Char, ctrl: Boolean, alt: Boolean, shift: Boolean) {
        executor.execute {
            val base = shiftedBase[ch]
            val needShift = shift || ch.isUpperCase() || base != null
            val evdev = charEvdev[ch.lowercaseChar()] ?: base?.let { charEvdev[it] }
            if (evdev != null) {
                press(evdev + 8, ctrl, alt, needShift)
            } else {
                pressRemapped(ch, ctrl, alt, shift)
            }
        }
    }

    /** Press a named special key: Escape, Tab, Return, BackSpace,
     *  space, Left/Right/Up/Down, F1..F12. */
    fun pressNamed(name: String, ctrl: Boolean, alt: Boolean, shift: Boolean) {
        val evdev = when (name) {
            "Escape" -> KEY_ESC
            "Tab" -> KEY_TAB
            "Return" -> KEY_ENTER
            "BackSpace" -> KEY_BACKSPACE
            "space" -> KEY_SPACE
            "Delete" -> KEY_DELETE
            "Left" -> KEY_LEFT
            "Right" -> KEY_RIGHT
            "Up" -> KEY_UP
            "Down" -> KEY_DOWN
            else -> {
                val n = name.removePrefix("F").toIntOrNull()
                if (n != null && n in 1..12) {
                    // evdev F1..F10 = 59..68, F11 = 87, F12 = 88.
                    if (n <= 10) 58 + n else 76 + n
                } else return
            }
        }
        executor.execute { press(evdev + 8, ctrl, alt, shift) }
    }

    // ---- held keys + mouse for the touch gamepad ----
    // Games need key DOWN held while another finger presses, and
    // camera mouse motion. Same XTEST socket, no guest dependency.
    // Limit, stated plainly: this is keyboard+mouse emulation, not
    // a virtual /dev/uinput gamepad (that needs root or a guest
    // evdev bridge); games without keyboard/mouse control will
    // not see a controller from this path.

    private fun evdevFor(name: String): Int? = when (name) {
        "Escape" -> KEY_ESC
        "Tab" -> KEY_TAB
        "Return" -> KEY_ENTER
        "BackSpace" -> KEY_BACKSPACE
        "space" -> KEY_SPACE
        "Delete" -> KEY_DELETE
        "Left" -> KEY_LEFT
        "Right" -> KEY_RIGHT
        "Up" -> KEY_UP
        "Down" -> KEY_DOWN
        "Shift" -> KEY_LEFTSHIFT
        "Ctrl" -> KEY_LEFTCTRL
        "Alt" -> KEY_LEFTALT
        else -> if (name.length == 1) charEvdev[name[0].lowercaseChar()] else null
    }

    /** Hold a key down (touch gamepad press). Pair with [keyUp]. */
    fun keyDown(name: String) {
        val evdev = evdevFor(name) ?: return
        executor.execute { sendFake(2, evdev + 8) }
    }

    fun keyUp(name: String) {
        val evdev = evdevFor(name) ?: return
        executor.execute { sendFake(3, evdev + 8) }
    }

    /** Mouse button 1=left 2=middle 3=right, held. */
    fun mouseDown(button: Int) {
        executor.execute { sendFake(4, button) }
    }

    fun mouseUp(button: Int) {
        executor.execute { sendFake(5, button) }
    }

    /** Relative camera motion: XTEST MotionNotify with root
     *  coordinates tracked host-side from the last position. */
    @Volatile private var mouseX = 640
    @Volatile private var mouseY = 360

    fun mouseMoveBy(dx: Int, dy: Int) {
        if (dx == 0 && dy == 0) return
        executor.execute {
            mouseX = (mouseX + dx).coerceIn(0, 4096)
            mouseY = (mouseY + dy).coerceIn(0, 4096)
            sendFake(6, 0, mouseX, mouseY)
        }
    }

    private fun sendFake(type: Int, detail: Int, rootX: Int = 0, rootY: Int = 0) {
        val idle = System.currentTimeMillis() - lastPressMs > 20_000
        if (!ensureConnected(force = idle)) return
        lastPressMs = System.currentTimeMillis()
        try {
            val out = socket!!.getOutputStream()
            out.write(fakeInput(type, detail, rootX, rootY))
            out.flush()
            lastError = null
        } catch (e: Exception) {
            lastError = e.message ?: "X connection failed"
            closeQuietly()
        }
    }

    private fun press(xKeycode: Int, ctrl: Boolean, alt: Boolean, shift: Boolean) {
        // A cached socket looks connected after the X server
        // restarts (owner phone: pill pressable, no function, no
        // error). Reconnect when idle >20s, retry once on failure.
        val idle = System.currentTimeMillis() - lastPressMs > 20_000
        if (!ensureConnected(force = idle)) return
        lastPressMs = System.currentTimeMillis()
        val mods = mutableListOf<Int>()
        if (ctrl) mods += KEY_LEFTCTRL + 8
        if (alt) mods += KEY_LEFTALT + 8
        if (shift) mods += KEY_LEFTSHIFT + 8
        try {
            val out = socket!!.getOutputStream()
            for (m in mods) out.write(fakeInput(2, m))
            out.flush()
            // Modifier dwell: rig p209 Ctrl+C in one flush never
            // interrupted qterminal; xdotool also separates them.
            if (mods.isNotEmpty()) Thread.sleep(40)
            out.write(fakeInput(2, xKeycode))
            out.flush()
            Thread.sleep(30)
            out.write(fakeInput(3, xKeycode))
            for (m in mods.asReversed()) out.write(fakeInput(3, m))
            out.flush()
            lastError = null
        } catch (e: Exception) {
            closeQuietly()
            if (ensureConnected(force = true)) {
                try {
                    val out2 = socket!!.getOutputStream()
                    for (m in mods) out2.write(fakeInput(2, m))
                    out2.write(fakeInput(2, xKeycode))
                    out2.write(fakeInput(3, xKeycode))
                    for (m in mods.asReversed()) out2.write(fakeInput(3, m))
                    out2.flush()
                    lastError = null
                    return
                } catch (_: Exception) { }
            }
            lastError = e.message ?: "X connection failed"
            closeQuietly()
        }
    }

    private fun pressRemapped(ch: Char, ctrl: Boolean, alt: Boolean, shift: Boolean) {
        if (!ensureConnected()) return
        // Unicode keysym: 0x01000000 | codepoint (Latin-1 direct).
        val keysym = if (ch.code < 0x100) ch.code else 0x01000000 or ch.code
        try {
            val out = socket!!.getOutputStream()
            out.write(changeMapping(SPARE_KEYCODE, keysym))
            out.flush()
            Thread.sleep(20)
            press(SPARE_KEYCODE, ctrl, alt, shift)
            Thread.sleep(20)
            socket?.getOutputStream()?.apply {
                write(changeMapping(SPARE_KEYCODE, 0)); flush()
            }
        } catch (e: Exception) {
            lastError = e.message
            closeQuietly()
        }
    }

    /** XTestFakeInput request, 36 bytes. rootX/rootY at bytes
     *  24/26 carry MotionNotify coordinates (ignored for keys). */
    private fun fakeInput(
        type: Int, keycode: Int, rootX: Int = 0, rootY: Int = 0
    ): ByteArray {
        val b = ByteArray(36)
        b[0] = xtestMajor.toByte(); b[1] = 2
        put16(b, 2, 9)
        b[4] = type.toByte(); b[5] = keycode.toByte()
        put32(b, 12, rootWindow)
        put16(b, 24, rootX)
        put16(b, 26, rootY)
        return b
    }

    /** ChangeKeyboardMapping: one keycode, one keysym. */
    private fun changeMapping(keycode: Int, keysym: Int): ByteArray {
        val b = ByteArray(12)
        b[0] = 100; b[1] = 1
        put16(b, 2, 3)
        b[4] = keycode.toByte(); b[5] = 1
        put32(b, 8, keysym)
        return b
    }

    @Synchronized
    private fun ensureConnected(force: Boolean = false): Boolean {
        if (!force && socket?.isConnected == true && socket?.isClosed == false
            && xtestMajor != 0) return true
        closeQuietly()
        return try {
            val s = Socket()
            s.connect(InetSocketAddress("127.0.0.1", 6006), 1500)
            s.soTimeout = 1500
            val out = s.getOutputStream()
            val input = s.getInputStream()
            // Setup, no auth (same access the guest uses).
            out.write(byteArrayOf(0x6C, 0, 11, 0, 0, 0, 0, 0, 0, 0, 0, 0))
            out.flush()
            val head = readFully(input, 8) ?: return fail(s, "no setup reply")
            if (head[0].toInt() != 1) return fail(s, "setup refused")
            val body = readFully(input, u16(head, 6) * 4)
                ?: return fail(s, "short setup")
            val vendorLen = u16(body, 16)
            val numFormats = body[21].toInt() and 0xFF
            val screenOff = 32 + ((vendorLen + 3) and 3.inv()) + numFormats * 8
            rootWindow = u32(body, screenOff)
            // QueryExtension "XTEST".
            val name = "XTEST".toByteArray(Charsets.US_ASCII)
            val req = ByteArray(16)
            req[0] = 98; put16(req, 2, 4); put16(req, 4, name.size)
            name.copyInto(req, 8)
            out.write(req); out.flush()
            val reply = readFully(input, 32) ?: return fail(s, "no XTEST reply")
            // Rig-measured server layout: present at 8, major at 9.
            // Textbook layout (present 1, major 8) kept as fallback.
            xtestMajor = when {
                (reply[8].toInt() and 0xFF) == 1 -> reply[9].toInt() and 0xFF
                (reply[1].toInt() and 0xFF) == 1 -> reply[8].toInt() and 0xFF
                else -> 0
            }
            if (xtestMajor == 0) return fail(s, "XTEST missing")
            s.soTimeout = 0
            socket = s
            lastError = null
            true
        } catch (e: Exception) {
            lastError = e.message
            false
        }
    }

    private fun fail(s: Socket, why: String): Boolean {
        lastError = why
        try { s.close() } catch (_: Exception) {}
        return false
    }

    private fun closeQuietly() {
        try { socket?.close() } catch (_: Exception) {}
        socket = null
        xtestMajor = 0
    }

    private fun readFully(input: InputStream, n: Int): ByteArray? {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = input.read(buf, off, n - off)
            if (r < 0) return null
            off += r
        }
        return buf
    }

    private fun u16(b: ByteArray, off: Int) =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun u32(b: ByteArray, off: Int) =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or ((b[off + 3].toInt() and 0xFF) shl 24)

    private fun put16(b: ByteArray, off: Int, v: Int) {
        b[off] = (v and 0xFF).toByte(); b[off + 1] = ((v shr 8) and 0xFF).toByte()
    }

    private fun put32(b: ByteArray, off: Int, v: Int) {
        for (i in 0..3) b[off + i] = ((v shr (8 * i)) and 0xFF).toByte()
    }
}
