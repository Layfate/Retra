// Battery save files, replaced in one step. From PokeDaisy's pk_nds_save.h
// (GPL-3.0-or-later, Lidor Itzhari): the new save is written next to the old
// one, synced, and renamed over it, so a crash or a full disk mid-write never
// leaves a half-written save. A folder that takes no new file (some shared
// storage) gets the bytes written over the existing file instead.
#pragma once

#include <cerrno>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <string>
#include <sys/stat.h>
#include <unistd.h>

namespace retra_nds {

inline bool writeBatteryInPlace(const std::string& destination, const uint8_t* bytes, size_t count)
{
    FILE* file = std::fopen(destination.c_str(), "r+b");
    if (!file) return false;
    bool ok = std::fwrite(bytes, 1, count, file) == count && std::fflush(file) == 0;
    ok = ok && ftruncate(fileno(file), static_cast<off_t>(count)) == 0 && fsync(fileno(file)) == 0;
    return std::fclose(file) == 0 && ok;
}

inline bool replaceFile(const std::string& path, const uint8_t* bytes, size_t count)
{
    if (path.empty()) return false;
    // A save can be a link into another folder: replace the data at the
    // target and keep the link.
    std::string destination = path;
    for (int links = 0; links < 40; ++links) {
        struct stat st {};
        if (lstat(destination.c_str(), &st) != 0 || !S_ISLNK(st.st_mode)) break;
        char target[4096];
        const ssize_t n = readlink(destination.c_str(), target, sizeof(target) - 1);
        if (n <= 0) return false;
        target[n] = 0;
        if (target[0] == '/') {
            destination = target;
        } else {
            const auto slash = destination.find_last_of('/');
            destination = (slash == std::string::npos ? std::string() : destination.substr(0, slash + 1)) + target;
        }
    }
    struct stat existing {};
    const bool replacing = stat(destination.c_str(), &existing) == 0;
    if (replacing) {
        if (!S_ISREG(existing.st_mode) || access(destination.c_str(), W_OK) != 0) return false;
    } else if (errno != ENOENT) {
        return false;
    }
    const auto slash = destination.find_last_of('/');
    const size_t prefix = slash == std::string::npos ? 0 : slash + 1;
    std::string temporary = destination.substr(0, prefix) + ".retra-save-XXXXXX";
    const int fd = mkstemp(temporary.data());
    if (fd < 0) return replacing && writeBatteryInPlace(destination, bytes, count);

    FILE* file = fdopen(fd, "wb");
    if (!file) {
        close(fd);
        std::remove(temporary.c_str());
        return false;
    }
    bool ok = std::fwrite(bytes, 1, count, file) == count && std::fflush(file) == 0;
    if (ok && replacing) {
        // Some shared-storage file systems report fixed modes and refuse chmod.
        struct stat staged {};
        const auto mode = existing.st_mode & 0777;
        ok = fstat(fd, &staged) == 0 && ((staged.st_mode & 0777) == mode || fchmod(fd, mode) == 0);
    }
    ok = ok && fsync(fd) == 0;
    const bool closed = std::fclose(file) == 0;
    if (ok && closed && std::rename(temporary.c_str(), destination.c_str()) == 0) return true;
    std::remove(temporary.c_str());
    return false;
}

} // namespace retra_nds
