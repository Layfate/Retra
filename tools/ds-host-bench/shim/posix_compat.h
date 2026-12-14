// Host shim, force-included on Windows builds of the DS benchmark: the few
// POSIX calls Retra's DS session uses that MinGW does not have. The benchmark
// never writes battery saves, so these only need to compile.
#pragma once
#ifdef _WIN32
#include <io.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <time.h>
#include <unistd.h>
#define lstat stat
#ifndef S_ISLNK
#define S_ISLNK(m) 0
#endif
inline int readlink(const char*, char*, size_t) { return -1; }
inline int fchmod(int, int) { return 0; }
inline int fsync(int fd) { return _commit(fd); }
#ifndef localtime_r
#define localtime_r(t, tm) localtime_s((tm), (t))
#endif
#endif
