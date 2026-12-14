// Host shim: melonDS's optional dynamic libraries are never loaded here.
#pragma once
#define RTLD_NOW 2
#define RTLD_LOCAL 0
inline void* dlopen(const char*, int) { return nullptr; }
inline int dlclose(void*) { return 0; }
inline void* dlsym(void*, const char*) { return nullptr; }
