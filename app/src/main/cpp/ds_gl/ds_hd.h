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
// starts reading it back into a pixel buffer without waiting for the GPU.
// Needs a Scope.
bool compose(int width, int height, int scale, const Rect& top, const Rect& bottom);

// Copies the frame compose() queued most recently into `destination` as
// Android ARGB_8888, waiting for the GPU if it is still drawing it. Returns
// false when no frame is queued. Needs a Scope.
bool readLatest(uint32_t* destination, int width, int height);

// Copies the frame queued before the most recent one (pipelined readback: the
// GPU finished it while the CPU emulated the next frame, so this never waits).
// Returns false when there is none (or it has another size). Needs a Scope.
bool readPrevious(uint32_t* destination, int width, int height);

// Forgets queued frames (after a resize, renderer switch or state load).
void dropQueued();

} // namespace retra_ds_hd

