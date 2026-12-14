// The DS benchmark runs melonDS's software renderer: Retra's GL compositor
// (nds_gl.cpp) is replaced by this stand-in, which keeps the 3D on the CPU the
// way nds_gl.cpp does at 1x.
#include "nds_gl.h"

#include <GPU.h>
#include <GPU3D_Soft.h>
#include <NDS.h>

namespace retra_nds::gl {
Scope::Scope() {}
Scope::~Scope() {}
int setScale(melonDS::NDS& nds, int, bool threaded3D)
{
    static_cast<melonDS::SoftRenderer&>(nds.GPU.GetRenderer3D()).SetThreaded(threaded3D, nds.GPU);
    return 1;
}
int scale() { return 1; }
int supported() { return 0; }
void end(melonDS::NDS*) {}
void setWindow(ANativeWindow*) {}
void setWindowEnabled(bool) {}
bool present(melonDS::NDS&, const Layout&) { return false; }
bool readback(melonDS::NDS&, const Layout&, uint32_t*) { return false; }
void releaseCurrent() {}
} // namespace retra_nds::gl
