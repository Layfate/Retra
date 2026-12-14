// What melonDS's Platform layer (nds_melonds_platform.cpp) calls back into. A
// MelonHost is the userdata passed to melonDS::NDS, so every callback reaches
// the instance that made it. Adapted from PokeDaisy's pk_nds_platform.h
// (GPL-3.0-or-later).
#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace retra_nds {

struct MelonHost {
    // The game wrote its save: [data] is the whole save memory ([length]
    // bytes), of which [offset, offset + count) changed.
    void (*onSave)(MelonHost* host, const uint8_t* data, uint32_t length, uint32_t offset, uint32_t count) = nullptr;
    // The emulated DS stopped (powered off, a bad exception vector).
    void (*onStop)(MelonHost* host, int reason) = nullptr;
    void* user = nullptr;
    // Microphone: while set, the DS hears melonDS's recorded "blow" sample,
    // which is what games listen for. No device microphone is ever opened.
    bool micBlow = false;
    size_t micPosition = 0;
};

// Folder melonDS's relative file names resolve against (the app's files/ds).
void setMelonLocalDirectory(const std::string& path);

// Linux thread ids of melonDS's running worker threads (the software 3D
// renderer's), for the emulation thread's performance hint session.
std::vector<int> workerThreadIds();

} // namespace retra_nds
