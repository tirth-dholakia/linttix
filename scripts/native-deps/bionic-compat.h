/*
 * Linttix: what BusyBox 1.38.0 expects from a libc and Bionic does not have.
 *
 * Force-included (cc -include) into every translation unit when BusyBox is
 * built with the Android NDK, which keeps the release tarball untouched.
 *
 * Only functions that no Kconfig option can switch off belong here: hush,
 * yescrypt and mount use them unconditionally. BusyBox features that need
 * something else Bionic lacks are turned off in the configuration instead;
 * scripts/build-native-deps.sh lists each one with its reason.
 */
#ifndef LINTTIX_BIONIC_COMPAT_H
#define LINTTIX_BIONIC_COMPAT_H

/* kbuild hands CPPFLAGS to its .S files too; leave them nothing to assemble. */
#ifndef __ASSEMBLER__

#include <errno.h>
#include <mntent.h>
#include <signal.h>
#include <stdio.h>
#include <string.h>

/* libbb/yescrypt wipes secrets with the GNU extension explicit_bzero().
 * Bionic only gained memset_explicit(), in API 34. Going through a volatile
 * pointer keeps the compiler from discarding a write it can see is never
 * read back; the same trick glibc and OpenSSL use. */
static inline void explicit_bzero(void *s, size_t n)
{
	void *(*volatile wipe)(void *, int, size_t) = memset;

	wipe(s, 0, n);
}

/* hush asks whether any signal is pending. Bionic's sigset_t is an array of
 * unsigned longs named sig[]; _NSIG_WORDS is its length. */
static inline int sigisemptyset(const sigset_t *set)
{
	size_t i;

	for (i = 0; i < _NSIG_WORDS; i++)
		if (set->sig[i])
			return 0;
	return 1;
}

/* mount keeps /etc/mtab up to date through addmntent() when built with
 * CONFIG_FEATURE_MTAB_SUPPORT, and refers to it from code that is dropped at
 * run time, not at compile time. That option is off in the Linttix
 * configuration; report failure should it ever be turned on. */
static inline int addmntent(FILE *fp, const struct mntent *mnt)
{
	(void)fp;
	(void)mnt;
	errno = ENOSYS;
	return 1;
}

#endif /* __ASSEMBLER__ */

#endif
