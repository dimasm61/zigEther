/*
 * Android compatibility shims for libsoftether.so (api16 tree, minSdk 17).
 *
 * The Zig/OpenSSL/libc chain emits references to libc symbols that appeared in
 * bionic after API 17.  Without these definitions the loader aborts on Android
 * 4.x with
 *   "dlopen failed: cannot locate symbol \"<name>\" referenced by libsoftether.so"
 * which is exactly the failure mode the TV build hit on Android 5.0 with
 * getentropy.
 *
 * Every definition is weak: if a future libc provides the symbol it still wins.
 * The build script audits ALL GLOBAL undefined symbols of the produced .so
 * against the chosen API's stub libraries — see scripts/build_native.sh.
 *
 * Symbol table (bionic introduction level):
 *   arc4random_buf        21   (armed only below 21; 5.0 already has it)
 *   sendmmsg / recvmmsg   21   (syscalls: recvmmsg >= 2.6.33, sendmmsg >= 3.0)
 *   getauxval             18   (implemented over /proc/self/auxv)
 *   getentropy            28
 *   preadv64 / pwritev64  24
 */

#if defined(__ANDROID__)

#include <errno.h>
#include <fcntl.h>
#include <stddef.h>
#include <stdint.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/syscall.h>
#include <sys/types.h>
#include <sys/uio.h>
#include <time.h>
#include <unistd.h>

#ifndef __ANDROID_API__
#define __ANDROID_API__ 21
#endif

/* ---- arc4random_buf (API 21) -------------------------------------------- */

#if __ANDROID_API__ < 21

/* Present in bionic since the beginning; only _buf is new in 5.0. */
extern unsigned int arc4random(void);

__attribute__((weak)) void arc4random_buf(void *buf, size_t len) {
    uint8_t *p = (uint8_t *)buf;
    if (p == NULL) {
        return;
    }
    while (len >= sizeof(uint32_t)) {
        uint32_t r = (uint32_t)arc4random();
        memcpy(p, &r, sizeof(r));
        p += sizeof(r);
        len -= sizeof(r);
    }
    if (len > 0) {
        uint32_t r = (uint32_t)arc4random();
        memcpy(p, &r, len);
    }
}

#endif /* __ANDROID_API__ < 21 */

/* ---- sendmmsg / recvmmsg (API 21) --------------------------------------- */

#if __ANDROID_API__ < 21

/* Not declared by <sys/socket.h> below API 21, so declare them here. */
int sendmmsg(int __fd, struct mmsghdr *__msgs, unsigned int __msg_count, int __flags);
int recvmmsg(int __fd, struct mmsghdr *__msgs, unsigned int __msg_count, int __flags,
             const struct timespec *__timeout);

__attribute__((weak)) int sendmmsg(int fd, struct mmsghdr *msgvec,
                                   unsigned int vlen, int flags) {
    if (vlen == 0) {
        return 0;
    }
#if defined(__NR_sendmmsg)
    /* Present in every Android kernel: added in Linux 3.0.  Exact pass-through
     * keeps the behaviour identical to the libc implementation on 5.0+. */
    int r = (int)syscall(__NR_sendmmsg, fd, msgvec, vlen, flags);
    if (r >= 0 || errno != ENOSYS) {
        return r;
    }
#endif
    /* Kernel without the syscall (pre-3.0): one sendmsg at a time. */
    unsigned int done = 0;
    while (done < vlen) {
        ssize_t n = sendmsg(fd, &msgvec[done].msg_hdr, flags);
        if (n < 0) {
            if (done > 0) {
                break;
            }
            return -1;
        }
        msgvec[done].msg_len = (unsigned int)n;
        done++;
    }
    return (int)done;
}

__attribute__((weak)) int recvmmsg(int fd, struct mmsghdr *msgvec,
                                   unsigned int vlen, int flags,
                                   const struct timespec *timeout) {
    if (vlen == 0) {
        return 0;
    }
#if defined(__NR_recvmmsg)
    int r = (int)syscall(__NR_recvmmsg, fd, msgvec, vlen, flags, timeout);
    if (r >= 0 || errno != ENOSYS) {
        return r;
    }
#endif
    /* Fallback: recvmsg in a loop.  The timeout is honoured only for the first
     * message, which matches what the callers here rely on. */
    unsigned int done = 0;
    while (done < vlen) {
        ssize_t n = recvmsg(fd, &msgvec[done].msg_hdr, flags);
        if (n < 0) {
            if (done > 0) {
                break;
            }
            return -1;
        }
        msgvec[done].msg_len = (unsigned int)n;
        done++;
        if (timeout != NULL) {
            break; /* do not block twice on the same deadline */
        }
    }
    return (int)done;
}

#endif /* __ANDROID_API__ < 21 */

/* ---- getauxval (API 18) -------------------------------------------------- */

#if __ANDROID_API__ < 18

__attribute__((weak)) unsigned long getauxval(unsigned long type) {
    /* bionic reads /proc/self/auxv; do the same instead of faking zero, so
     * callers that look up AT_PAGESZ / AT_HWCAP keep working. */
    int fd = open("/proc/self/auxv", O_RDONLY | O_CLOEXEC);
    if (fd < 0) {
        errno = ENOENT;
        return 0;
    }
    unsigned long pair[2];
    unsigned long result = 0;
    int found = 0;
    while (read(fd, pair, sizeof(pair)) == (ssize_t)sizeof(pair)) {
        if (pair[0] == 0 /* AT_NULL */) {
            break;
        }
        if (pair[0] == type) {
            result = pair[1];
            found = 1;
            break;
        }
    }
    close(fd);
    if (!found) {
        errno = ENOENT;
        return 0;
    }
    return result;
}

#endif /* __ANDROID_API__ < 18 */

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
