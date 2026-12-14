// Host shim: Android logging goes to stderr when RETRA_BENCH_LOG is set.
#pragma once
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
enum { ANDROID_LOG_VERBOSE = 2, ANDROID_LOG_DEBUG, ANDROID_LOG_INFO, ANDROID_LOG_WARN, ANDROID_LOG_ERROR };
inline int __android_log_print(int, const char* tag, const char* fmt, ...)
{
    if (!std::getenv("RETRA_BENCH_LOG")) return 0;
    std::va_list args;
    va_start(args, fmt);
    std::fprintf(stderr, "[%s] ", tag);
    std::vfprintf(stderr, fmt, args);
    std::fputc('\n', stderr);
    va_end(args);
    return 0;
}
