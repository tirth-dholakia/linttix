/*
 * Linttix: what talloc.c includes as "replace.h".
 *
 * Samba builds talloc through waf, which generates lib/replace/replace.h from
 * a configuration run. Building talloc.c on its own, as Linttix does, only
 * needs the handful of answers that header gives it, plus one function.
 */
#ifndef _TALLOC_STANDALONE_REPLACE_H
#define _TALLOC_STANDALONE_REPLACE_H

#include <errno.h>
#include <limits.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/types.h>

#define HAVE_CONSTRUCTOR_ATTRIBUTE 1
#define HAVE_GETAUXVAL 1
#define HAVE_SYS_AUXV_H 1
#define HAVE_VA_COPY 1
#define HAVE_INTPTR_T 1

#define TALLOC_BUILD_VERSION_MAJOR 2
#define TALLOC_BUILD_VERSION_MINOR 4
#define TALLOC_BUILD_VERSION_RELEASE 4

#ifndef MIN
#define MIN(a, b) ((a) < (b) ? (a) : (b))
#endif

/* talloc.c calls memset_s() (C11 Annex K), which Bionic lacks. Samba's
 * lib/replace supplies one; this is the same thing. */
static inline int memset_s(void *s, size_t smax, int c, size_t n)
{
	volatile unsigned char *p = (volatile unsigned char *)s;

	if (s == NULL)
		return -1;
	if (n > smax) {
		errno = ERANGE;
		return -1;
	}
	while (n-- > 0)
		*p++ = (unsigned char)c;
	return 0;
}

#endif
