/*
 * Android API 17..20 shims that cannot live in android_shim.c: the NDK headers
 * declare these names with availability annotations (or an inline wrapper), so
 * defining them next to the include would not compile.  Instead each shim is
 * given the public assembler name explicitly, keeping the C identifier free.
 *
 * Why they are needed at all: on LP32 bionic implements open64/mmap64/
 * sendfile64/__cmsg_nxthdr as header inlines until Android 5.0, so the *symbol*
 * does not exist in 4.x libc (verified on a Lenovo A7600-H, 4.4.2: `open64`,
 * `mmap64`, `sendfile64`, `__cmsg_nxthdr` are absent from /system/lib/libc.so,
 * while `wait4` is present from 4.4 — the stub libs claim 18, hence the guard).
 * Zig's std references them by name, so the loader would abort with
 * "cannot locate symbol" without these wrappers.
 */

#if defined(__ANDROID__) && __ANDROID_API__ < 21

#include <fcntl.h>
#include <stdarg.h>
#include <stddef.h>
#include <sys/socket.h>
#include <sys/syscall.h>
#include <sys/types.h>
#include <unistd.h>

/* ---- open64 (symbol from API 21) ---------------------------------------- */

int shim_open64(const char *path, int flags, ...) __asm__("open64");

__attribute__((weak)) int shim_open64(const char *path, int flags, ...) {
    mode_t mode = 0;
    int need_mode = flags & O_CREAT;
#ifdef O_TMPFILE
    need_mode = need_mode || (flags & O_TMPFILE) == O_TMPFILE;
#endif
    if (need_mode) {
        va_list ap;
        va_start(ap, flags);
        mode = (mode_t)va_arg(ap, int);
        va_end(ap);
    }
    return open(path, flags, mode);
}

/* ---- mmap64 (symbol from API 21) --------------------------------------- */

void *shim_mmap64(void *addr, size_t size, int prot, int flags, int fd,
                  off64_t offset) __asm__("mmap64");

__attribute__((weak)) void *shim_mmap64(void *addr, size_t size, int prot,
                                        int flags, int fd, off64_t offset) {
    /* LP32: mmap takes a 32-bit off_t; the header would rewrite the call to
     * mmap64 again, so the real symbol is reached through its asm name. */
    void *shim_mmap(void *, size_t, int, int, int, off_t) __asm__("mmap");
    return shim_mmap(addr, size, prot, flags, fd, (off_t)offset);
}

/* ---- sendfile64 (symbol from API 21) ----------------------------------- */

ssize_t shim_sendfile64(int out_fd, int in_fd, off64_t *offset,
                        size_t count) __asm__("sendfile64");

__attribute__((weak)) ssize_t shim_sendfile64(int out_fd, int in_fd,
                                              off64_t *offset, size_t count) {
    ssize_t shim_sendfile(int, int, off_t *, size_t) __asm__("sendfile");
    return shim_sendfile(out_fd, in_fd, (off_t *)offset, count);
}

/* ---- __cmsg_nxthdr (symbol from API 21) -------------------------------- */

struct cmsghdr *shim_cmsg_nxthdr(void *ctl, size_t size,
                                 struct cmsghdr *cmsg) __asm__("__cmsg_nxthdr");

__attribute__((weak)) struct cmsghdr *shim_cmsg_nxthdr(void *ctl, size_t size,
                                                       struct cmsghdr *cmsg) {
    struct cmsghdr *ptr =
        (struct cmsghdr *)((unsigned char *)cmsg + CMSG_ALIGN(cmsg->cmsg_len));
    if ((size_t)((unsigned char *)(ptr + 1) - (unsigned char *)ctl) > size) {
        return NULL;
    }
    return ptr;
}

#endif /* __ANDROID_API__ < 21 */

/* ---- wait4 (stub libs say API 18; 4.4 inlines it) ---------------------- */

#if defined(__ANDROID__) && __ANDROID_API__ < 18

pid_t shim_wait4(pid_t pid, int *status, int options, void *rusage) __asm__("wait4");

__attribute__((weak)) pid_t shim_wait4(pid_t pid, int *status, int options,
                                       void *rusage) {
    return (pid_t)syscall(__NR_wait4, pid, status, options, rusage);
}

#endif /* __ANDROID_API__ < 18 */
