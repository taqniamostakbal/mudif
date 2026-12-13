/*
 * fakelink_nolibc.c v2 — LD_PRELOAD shim with ZERO libc dependencies.
 *
 * Problem: Android SELinux blocks link() (hard links). Xvfb needs link()
 * for /tmp/.X0-lock and dies without it.
 *
 * v2 fix: ONLY emulate link() for X lock files (/tmp/.X*-lock).
 * All other link() calls go through via DIRECT syscall (bypassing
 * LD_PRELOAD), so tools like xkbcomp are unaffected.
 *
 * aarch64: linkat=37, openat=56, read=63, write=64, close=57, unlinkat=35
 * x86_64:  linkat=265, openat=257, read=0, write=1, close=3, unlinkat=263
 */
#ifdef __aarch64__
#define SYS_linkat 37
#define SYS_openat 56
#define SYS_read 63
#define SYS_write 64
#define SYS_close 57
#define SYS_unlinkat 35
static long do_syscall6(long n, long a, long b, long c, long d, long e, long f) {
    long ret;
    __asm__ volatile (
        "mov x8, %1\n mov x0, %2\n mov x1, %3\n mov x2, %4\n"
        "mov x3, %5\n mov x4, %6\n mov x5, %7\n svc #0\n mov %0, x0\n"
        : "=r" (ret)
        : "r" (n), "r" (a), "r" (b), "r" (c), "r" (d), "r" (e), "r" (f)
        : "x0","x1","x2","x3","x4","x5","x8","memory");
    return ret;
}
#else
#define SYS_linkat 265
#define SYS_openat 257
#define SYS_read 0
#define SYS_write 1
#define SYS_close 3
#define SYS_unlinkat 263
static long do_syscall6(long n, long a, long b, long c, long d, long e, long f) {
    long ret;
    __asm__ volatile ("syscall"
        : "=a" (ret)
        : "a" (n), "D" (a), "S" (b), "d" (c), "r" (d), "r" (e), "r" (f)
        : "rcx", "r11", "memory");
    return ret;
}
#endif

#define AT_FDCWD -100
#define O_RDONLY 0
#define O_WRONLY 1
#define O_CREAT 0100
#define O_TRUNC 01000

/* Returns 1 if path looks like /tmp/.X<number>-lock */
static int is_x_lock(const char *p) {
    if (!p) return 0;
    /* match "/tmp/.X" prefix and "-lock" suffix */
    const char *t = "/tmp/.X";
    for (int i = 0; t[i]; i++) if (p[i] != t[i]) return 0;
    p += 8;
    /* digits */
    if (*p < '0' || *p > '9') return 0;
    while (*p >= '0' && *p <= '9') p++;
    /* "-lock" */
    const char *s = "-lock";
    for (int i = 0; s[i]; i++) if (p[i] != s[i]) return 0;
    return p[5] == '\0';
}

static long sys_openat(const char *p, int fl, int m) {
    return do_syscall6(SYS_openat, AT_FDCWD, (long)p, fl, m, 0, 0);
}

int link(const char *oldpath, const char *newpath) {
    if (!is_x_lock(newpath)) {
        /* Not an X lock: real link() via direct syscall (bypasses us). */
        long r = do_syscall6(SYS_linkat, AT_FDCWD, (long)oldpath,
                             AT_FDCWD, (long)newpath, 0, 0);
        if (r < 0) return -1;
        return 0;
    }
    /* X lock file: best-effort copy emulation, ALWAYS report success.
     * The lock is just a stale-instance guard; we run a single Xvfb,
     * so claiming success is safe. (Returning -1 without a proper errno
     * makes Xvfb die with "No error information" - worse than no lock.) */
    long src = sys_openat(oldpath, O_RDONLY, 0);
    if (src >= 0) {
        long dst = sys_openat(newpath, O_WRONLY | O_CREAT | O_TRUNC, 0600);
        if (dst >= 0) {
            char buf[8192];
            while (1) {
                long n = do_syscall6(SYS_read, src, (long)buf, sizeof(buf), 0, 0, 0);
                if (n <= 0) break;
                long off = 0;
                while (off < n) {
                    long w = do_syscall6(SYS_write, dst, (long)(buf + off), n - off, 0, 0, 0);
                    if (w <= 0) break;
                    off += w;
                }
            }
            do_syscall6(SYS_close, dst, 0, 0, 0, 0, 0);
        }
        do_syscall6(SYS_close, src, 0, 0, 0, 0, 0);
    }
    return 0;
}
