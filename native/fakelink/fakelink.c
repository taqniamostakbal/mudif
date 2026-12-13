/*
 * fakelink.c — LD_PRELOAD shim for Android proot environments.
 *
 * Problem: Android's SELinux policy blocks the link() syscall (hard links)
 * for untrusted apps, even in app-private directories with full Unix
 * permissions. X servers (Xvfb/Xorg) REQUIRE link() for their lock file
 * mechanism (/tmp/.X0-lock) and fail fatally without it.
 *
 * Solution: intercept link(). Try the real link() first; if it fails with
 * EPERM/EACCES (SELinux denial), emulate it by copying the file content.
 * For X lock files this is safe: only one X server runs, so the atomicity
 * guarantee of link() is not needed. The lock file will contain our PID,
 * which is exactly what Xvfb checks.
 *
 * Build:
 *   aarch64-linux-gnu-gcc -shared -fPIC -o libfakelink.so fakelink.c -ldl
 *   x86_64-linux-gnu-gcc -shared -fPIC -o libfakelink.so fakelink.c -ldl
 *
 * Use:
 *   LD_PRELOAD=/usr/lib/libfakelink.so Xvfb :0 -screen 0 1280x720x24
 */
#define _GNU_SOURCE
#include <dlfcn.h>
#include <unistd.h>
#include <errno.h>
#include <stdio.h>

typedef int (*link_func_t)(const char *, const char *);

int link(const char *oldpath, const char *newpath) {
    link_func_t real_link = (link_func_t)dlsym(RTLD_NEXT, "link");
    if (real_link) {
        int ret = real_link(oldpath, newpath);
        if (ret == 0) return 0;
        /* Only emulate on permission denials (SELinux). Pass through
           all other errors (EEXIST, EXDEV, etc.) unchanged. */
        if (errno != EPERM && errno != EACCES) return ret;
    }
    /* Emulate link() via copy. Preserves errno on failure. */
    int saved_errno = errno;
    FILE *src = fopen(oldpath, "rb");
    if (!src) { errno = saved_errno; return -1; }
    FILE *dst = fopen(newpath, "wb");
    if (!dst) { fclose(src); errno = saved_errno; return -1; }
    char buf[8192];
    size_t n;
    int ok = 1;
    while ((n = fread(buf, 1, sizeof(buf), src)) > 0) {
        if (fwrite(buf, 1, n, dst) != n) { ok = 0; break; }
    }
    fclose(src);
    if (fclose(dst) != 0) ok = 0;
    if (!ok) { unlink(newpath); errno = saved_errno; return -1; }
    return 0;
}
