// Retra's implementation of melonDS's Platform interface (melonDS/src/Platform.h).
// melonDS calls these for files, threads, logging, battery saves and the
// microphone. Everything frontend-specific (local Wi-Fi, cameras, DSi AAC,
// add-on carts) is stubbed: Retra only boots retail DS games.

#include <android/log.h>
#include <dlfcn.h>
#include <pthread.h>
#include <sys/stat.h>
#include <unistd.h>

#include <chrono>
#include <condition_variable>
#include <cstdarg>
#include <cstdio>
#include <mutex>
#include <string>
#include <thread>

#include "Platform.h"
#include "SPI_Firmware.h"
#include "ds_core.h"

namespace melonDS::Platform {

void SignalStop(StopReason reason, void* userdata) {
    __android_log_print(ANDROID_LOG_INFO, "RetraDS", "Core stopped (reason %d)", static_cast<int>(reason));
    retra_ds::onCoreStopped();
}

// ---------------------------------------------------------------- files

static std::string modeString(FileMode mode, bool exists) {
    if ((mode & FileMode::ReadWrite) == FileMode::ReadWrite) {
        if (mode & FileMode::Append) return "a+";
        if ((mode & FileMode::Preserve) && exists) return "r+";
        return "w+";
    }
    if (mode & FileMode::Write) {
        if (mode & FileMode::Append) return "a";
        if ((mode & FileMode::Preserve) && exists) return "r+";
        return "w";
    }
    return "r";
}

FileHandle* OpenFile(const std::string& path, FileMode mode) {
    if ((mode & FileMode::ReadWrite) == FileMode::None) return nullptr;
    struct stat info{};
    const bool exists = ::stat(path.c_str(), &info) == 0;
    if ((mode & FileMode::NoCreate) && !exists) return nullptr;
    std::string flags = modeString(mode, exists);
    if (!(mode & FileMode::Text)) flags += "b";
    return reinterpret_cast<FileHandle*>(std::fopen(path.c_str(), flags.c_str()));
}

std::string GetLocalFilePath(const std::string& filename) {
    if (!filename.empty() && filename[0] == '/') return filename;
    return retra_ds::localDirectory() + "/" + filename;
}

FileHandle* OpenLocalFile(const std::string& path, FileMode mode) {
    return OpenFile(GetLocalFilePath(path), mode);
}

bool FileExists(const std::string& name) {
    struct stat info{};
    return ::stat(name.c_str(), &info) == 0;
}

bool LocalFileExists(const std::string& name) { return FileExists(GetLocalFilePath(name)); }

bool CheckFileWritable(const std::string& filepath) {
    if (FileExists(filepath)) return ::access(filepath.c_str(), W_OK) == 0;
    FILE* file = std::fopen(filepath.c_str(), "wb");
    if (!file) return false;
    std::fclose(file);
    ::remove(filepath.c_str());
    return true;
}

bool CheckLocalFileWritable(const std::string& filepath) {
    return CheckFileWritable(GetLocalFilePath(filepath));
}

static FILE* asFile(FileHandle* file) { return reinterpret_cast<FILE*>(file); }

bool CloseFile(FileHandle* file) { return std::fclose(asFile(file)) == 0; }
bool IsEndOfFile(FileHandle* file) { return std::feof(asFile(file)) != 0; }
bool FileReadLine(char* str, int count, FileHandle* file) { return std::fgets(str, count, asFile(file)) != nullptr; }
u64 FilePosition(FileHandle* file) { return static_cast<u64>(std::ftell(asFile(file))); }

bool FileSeek(FileHandle* file, s64 offset, FileSeekOrigin origin) {
    int whence = SEEK_SET;
    if (origin == FileSeekOrigin::Current) whence = SEEK_CUR;
    else if (origin == FileSeekOrigin::End) whence = SEEK_END;
    return fseeko(asFile(file), static_cast<off_t>(offset), whence) == 0;
}

void FileRewind(FileHandle* file) { std::rewind(asFile(file)); }
u64 FileRead(void* data, u64 size, u64 count, FileHandle* file) { return std::fread(data, size, count, asFile(file)); }
bool FileFlush(FileHandle* file) { return std::fflush(asFile(file)) == 0; }
u64 FileWrite(const void* data, u64 size, u64 count, FileHandle* file) { return std::fwrite(data, size, count, asFile(file)); }

u64 FileWriteFormatted(FileHandle* file, const char* fmt, ...) {
    if (!fmt) return 0;
    va_list args;
    va_start(args, fmt);
    const int written = std::vfprintf(asFile(file), fmt, args);
    va_end(args);
    return written > 0 ? static_cast<u64>(written) : 0;
}

u64 FileLength(FileHandle* file) {
    FILE* stream = asFile(file);
    const off_t position = ftello(stream);
    fseeko(stream, 0, SEEK_END);
    const off_t length = ftello(stream);
    fseeko(stream, position, SEEK_SET);
    return length > 0 ? static_cast<u64>(length) : 0;
}

// ---------------------------------------------------------------- logging

void Log(LogLevel level, const char* fmt, ...) {
    if (!fmt) return;
    int priority = ANDROID_LOG_DEBUG;
    switch (level) {
        case LogLevel::Debug: priority = ANDROID_LOG_DEBUG; break;
        case LogLevel::Info: priority = ANDROID_LOG_INFO; break;
        case LogLevel::Warn: priority = ANDROID_LOG_WARN; break;
        case LogLevel::Error: priority = ANDROID_LOG_ERROR; break;
    }
#ifdef NDEBUG
    if (priority < ANDROID_LOG_WARN) return;
#endif
    va_list args;
    va_start(args, fmt);
    __android_log_vprint(priority, "melonDS", fmt, args);
    va_end(args);
}

// ---------------------------------------------------------------- threads

struct Thread { std::thread thread; };

Thread* Thread_Create(std::function<void()> func) {
    auto* thread = new Thread();
    thread->thread = std::thread([func = std::move(func)]() {
        // 3D rendering runs beside the emulation thread; keep it responsive.
        func();
    });
    return thread;
}

void Thread_Free(Thread* thread) {
    if (!thread) return;
    if (thread->thread.joinable()) thread->thread.detach();
    delete thread;
}

void Thread_Wait(Thread* thread) {
    if (thread && thread->thread.joinable()) thread->thread.join();
}

struct Semaphore {
    std::mutex mutex;
    std::condition_variable cv;
    int count = 0;
};

Semaphore* Semaphore_Create() { return new Semaphore(); }
void Semaphore_Free(Semaphore* sema) { delete sema; }

void Semaphore_Reset(Semaphore* sema) {
    std::lock_guard<std::mutex> lock(sema->mutex);
    sema->count = 0;
}

void Semaphore_Wait(Semaphore* sema) {
    std::unique_lock<std::mutex> lock(sema->mutex);
    sema->cv.wait(lock, [sema] { return sema->count > 0; });
    --sema->count;
}

bool Semaphore_TryWait(Semaphore* sema, int timeout_ms) {
    std::unique_lock<std::mutex> lock(sema->mutex);
    if (timeout_ms <= 0) {
        if (sema->count <= 0) return false;
    } else if (!sema->cv.wait_for(lock, std::chrono::milliseconds(timeout_ms),
                                  [sema] { return sema->count > 0; })) {
        return false;
    }
    --sema->count;
    return true;
}

void Semaphore_Post(Semaphore* sema, int count) {
    {
        std::lock_guard<std::mutex> lock(sema->mutex);
        sema->count += count;
    }
    if (count == 1) sema->cv.notify_one();
    else sema->cv.notify_all();
}

struct Mutex { std::mutex mutex; };

Mutex* Mutex_Create() { return new Mutex(); }
void Mutex_Free(Mutex* mutex) { delete mutex; }
void Mutex_Lock(Mutex* mutex) { mutex->mutex.lock(); }
void Mutex_Unlock(Mutex* mutex) { mutex->mutex.unlock(); }
bool Mutex_TryLock(Mutex* mutex) { return mutex->mutex.try_lock(); }

void Sleep(u64 usecs) { std::this_thread::sleep_for(std::chrono::microseconds(usecs)); }

u64 GetMSCount() {
    using namespace std::chrono;
    return static_cast<u64>(duration_cast<milliseconds>(steady_clock::now().time_since_epoch()).count());
}

u64 GetUSCount() {
    using namespace std::chrono;
    return static_cast<u64>(duration_cast<microseconds>(steady_clock::now().time_since_epoch()).count());
}

// ---------------------------------------------------------------- saves

void WriteNDSSave(const u8* savedata, u32 savelen, u32 writeoffset, u32 writelen, void*) {
    retra_ds::onNdsSaveWritten(savedata, savelen, writeoffset, writelen);
}

void WriteGBASave(const u8*, u32, u32, u32, void*) {}
void WriteFirmware(const Firmware&, u32, u32, void*) {}
void WriteDateTime(int, int, int, int, int, int, void*) {}

// ---------------------------------------------------------------- local wireless (unsupported)

void MP_Begin(void*) {}
void MP_End(void*) {}
int MP_SendPacket(u8*, int len, u64, void*) { return len; }
int MP_RecvPacket(u8*, u64*, void*) { return 0; }
int MP_SendCmd(u8*, int len, u64, void*) { return len; }
int MP_SendReply(u8*, int len, u64, u16, void*) { return len; }
int MP_SendAck(u8*, int len, u64, void*) { return len; }
int MP_RecvHostPacket(u8*, u64*, void*) { return 0; }
u16 MP_RecvReplies(u8*, u64, u16, void*) { return 0; }
int Net_SendPacket(u8*, int len, void*) { return len; }
int Net_RecvPacket(u8*, void*) { return 0; }

// ---------------------------------------------------------------- DSi camera / AAC (unsupported)

void Camera_Start(int, void*) {}
void Camera_Stop(int, void*) {}
void Camera_CaptureFrame(int, u32* frame, int width, int height, bool, void*) {
    if (frame && width > 0 && height > 0) std::fill(frame, frame + width * height, 0x80808080u);
}

AACDecoder* AAC_Init() { return nullptr; }
void AAC_DeInit(AACDecoder*) {}
bool AAC_Configure(AACDecoder*, int, int) { return false; }
bool AAC_DecodeFrame(AACDecoder*, const void*, int, void*, int) { return false; }

// ---------------------------------------------------------------- microphone

void Mic_Start(void*) {}
void Mic_Stop(void*) {}

int Mic_ReadInput(s16* data, int maxlength, void*) {
    return retra_ds::readMicInput(data, maxlength);
}

// ---------------------------------------------------------------- add-on carts (unsupported)

bool Addon_KeyDown(KeyType, void*) { return false; }
void Addon_RumbleStart(u32, void*) {}
void Addon_RumbleStop(void*) {}
float Addon_MotionQuery(MotionQueryType type, void*) {
    // A level, motionless cart: gravity on Z only.
    return type == MotionAccelerationZ ? 1.0f : 0.0f;
}

// ---------------------------------------------------------------- dynamic libraries

DynamicLibrary* DynamicLibrary_Load(const char* lib) {
    return reinterpret_cast<DynamicLibrary*>(dlopen(lib, RTLD_NOW | RTLD_LOCAL));
}

void DynamicLibrary_Unload(DynamicLibrary* lib) {
    if (lib) dlclose(lib);
}

void* DynamicLibrary_LoadFunction(DynamicLibrary* lib, const char* name) {
    return lib ? dlsym(lib, name) : nullptr;
}

} // namespace melonDS::Platform
