/*
 * Android API-21 compatibility shims for libsoftether.so.
 *
 * The Zig/OpenSSL/libc chain used by SoftEtherZig emits references to three
 * libc symbols that only exist in newer Android releases:
 *
 *   getentropy    - added in API 28
 *   preadv64      - added in API 24
 *   pwritev64     - added in API 24
 *
 * Our target device (Sony Bravia W80C) runs Android 5.0 (API 21) and the debug
 * phone runs Android 6.0.1 (API 23).  Without these definitions the dynamic
 * loader aborts with
 *   "dlopen failed: cannot locate symbol \"getentropy\" referenced by libsoftether.so"
 * which is exactly the failure mode we hit first.
 *
 * The definitions below are intentionally weak so a future libc that provides
 * them still wins if the library is rebuilt against a newer API level.
 */

#if defined(__ANDROID__)

#include <errno.h>
#include <fcntl.h>
#include <stddef.h>
#include <stdint.h>
#include <sys/types.h>
#include <sys/uio.h>
#include <unistd.h>

#ifndef __ANDROID_API__
#define __ANDROID_API__ 21
#endif

/* ---- getentropy (API 28) ------------------------------------------------ */

#if __ANDROID_API__ < 28
__attribute__((weak)) int getentropy(void *buf, size_t len) {
    if (buf == NULL) {
        errno = EFAULT;
        return -1;
    }
    /* Same contract as the real call: no more than 256 bytes per request. */
    if (len > 256) {
        errno = EIO;
        return -1;
    }
    int fd = open("/dev/urandom", O_RDONLY | O_CLOEXEC);
    if (fd < 0) {
        return -1;
    }
    size_t done = 0;
    while (done < len) {
        ssize_t n = read(fd, (uint8_t *)buf + done, len - done);
        if (n < 0) {
            if (errno == EINTR) {
                continue;
            }
            int saved = errno;
            close(fd);
            errno = saved;
            return -1;
        }
        if (n == 0) {
            close(fd);
            errno = EIO;
            return -1;
        }
        done += (size_t)n;
    }
    close(fd);
    return 0;
}
#endif /* __ANDROID_API__ < 28 */

/* ---- preadv64 / pwritev64 (API 24) ------------------------------------- */

#if __ANDROID_API__ < 24

__attribute__((weak)) ssize_t preadv64(int fd, const struct iovec *iov, int iovcnt, off64_t offset) {
    ssize_t total = 0;
    if (iovcnt < 0) {
        errno = EINVAL;
        return -1;
    }
    for (int i = 0; i < iovcnt; i++) {
        if (iov[i].iov_len == 0) {
            continue;
        }
        ssize_t n = pread64(fd, iov[i].iov_base, iov[i].iov_len, offset + (off64_t)total);
        if (n < 0) {
            return total > 0 ? total : n;
        }
        total += n;
        if ((size_t)n < iov[i].iov_len) {
            break;
        }
    }
    return total;
}

__attribute__((weak)) ssize_t pwritev64(int fd, const struct iovec *iov, int iovcnt, off64_t offset) {
    ssize_t total = 0;
    if (iovcnt < 0) {
        errno = EINVAL;
        return -1;
    }
    for (int i = 0; i < iovcnt; i++) {
        if (iov[i].iov_len == 0) {
            continue;
        }
        ssize_t n = pwrite64(fd, iov[i].iov_base, iov[i].iov_len, offset + (off64_t)total);
        if (n < 0) {
            return total > 0 ? total : n;
        }
        total += n;
        if ((size_t)n < iov[i].iov_len) {
            break;
        }
    }
    return total;
}

#endif /* __ANDROID_API__ < 24 */

#endif /* __ANDROID__ */
