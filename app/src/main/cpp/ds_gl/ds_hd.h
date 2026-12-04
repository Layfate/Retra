// HD Nintendo DS rendering: an offscreen OpenGL ES 3 context for melonDS's
// hardware renderer, and the pass that turns its upscaled screens into one
// ARGB frame in Retra's screen layout.
//
// Every function must be called with native-lib's coreMutex held. The context
// is made current only for the duration of a call (Scope), because DS entry
// points run on both the emulation thread and the UI thread.
#pragma once

#include <cstdint>

namespace retra_ds_hd {

struct Rect {
    int x = 0, y = 0, w = 0, h = 0;
};

// Creates the EGL context on first use. False when the device has no usable
// OpenGL ES 3 (with indexed colour masks); DS then stays on the software renderer.
bool ensureContext();
bool contextReady();
// Frees the output pass and the context. Needs no current context beforehand.
void destroyContext();

// Makes the context current on this thread until the scope ends. Nested
// scopes on the same thread are free.
class Scope {
public:
    Scope();
    ~Scope();
    Scope(const Scope&) = delete;
    Scope& operator=(const Scope&) = delete;
    bool ok() const { return ok_; }
private:
    bool ok_ = false;
    bool owner_ = false;
};

// Draws the texture bound to GL_TEXTURE_2D on unit 0 (melonDS's composited
// output: top screen in rows [0, 192*scale), bottom in [194*scale, 386*scale))
// into a width x height frame at the given rectangles (w == 0: hidden), and
// reads it back as Android ARGB_8888 into `destination`. Needs a Scope.
bool composeAndRead(int width, int height, int scale, const Rect& top, const Rect& bottom,
                    uint32_t* destination);

} // namespace retra_ds_hd
