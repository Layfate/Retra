// The DS's GPU path: melonDS's OpenGL renderer (on OpenGL ES 3 through the
// PokeDaisy patch, third_party/patches/melonds-pokedaisy.patch) and Retra's
// compositor, which draws both screens - 2D lines over the HD 3D, with
// melonDS's own blending maths - straight into the game view's SurfaceTexture.
// No frame is read back or copied through Java on the way to the screen.
//
// Adapted from PokeDaisy's pk_nds_gl.cpp (GPL-3.0-or-later, Lidor Itzhari,
// https://pokedaisy.com): one context of our own, a pbuffer until a window
// comes, the window surface swap-interval 0 so the SurfaceTexture always holds
// the newest frame. Retra's change: the compositor draws Retra's screen
// layouts (stacked, side by side, one screen, large + small, gaps, swap).
#pragma once

#include <cstdint>

struct ANativeWindow;
namespace melonDS { class NDS; }

namespace retra_nds::gl {

struct Rect {
    int x = 0, y = 0, w = 0, h = 0;  // output pixels, origin top-left
};

struct Layout {
    int width = 0, height = 0;       // the whole composed frame
    Rect top, bottom;                // w == 0: that screen is hidden
};

// Makes our context current on this thread for the scope (no-op when there is
// no context). Every call that touches melonDS's GL renderer holds one.
class Scope {
public:
    Scope();
    ~Scope();
    Scope(const Scope&) = delete;
    Scope& operator=(const Scope&) = delete;
    bool ok() const { return ok_; }
private:
    bool ok_ = false;
    bool owned_ = false;
};

// Switches [nds] to the GPU renderer at [scale] (2-4), or to the software
// renderer (scale < 2, or no usable OpenGL ES 3 here). Returns the scale in
// effect. Takes and releases the context itself.
int setScale(melonDS::NDS& nds, int scale, bool threaded3D);
int scale();
// -1 not tried yet, 0 no OpenGL ES 3 renderer here, 1 yes.
int supported();

// Before the NDS goes away: back to software, every GL object released.
void end(melonDS::NDS* nds);

// The game view's window (a SurfaceTexture's Surface), or null; takes the
// reference. Any thread. [enabled] says whether the view shows it right now.
void setWindow(ANativeWindow* window);
void setWindowEnabled(bool enabled);

// After a drawn frame (scope held): composes it into the window. False when
// there is no window to draw into (the caller reads the frame back instead).
bool present(melonDS::NDS& nds, const Layout& layout);
// Composes the last frame into [out] as ARGB_8888 ints, layout.width x
// layout.height, row 0 first. Synchronous; for snapshots and the no-window
// fallback (scope held).
bool readback(melonDS::NDS& nds, const Layout& layout, uint32_t* out);

} // namespace retra_nds::gl
