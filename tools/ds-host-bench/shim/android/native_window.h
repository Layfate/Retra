// Host shim: no windows on the host benchmark.
#pragma once
struct ANativeWindow;
inline void ANativeWindow_release(ANativeWindow*) {}
