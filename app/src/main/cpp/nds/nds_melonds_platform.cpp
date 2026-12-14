// Retra's implementation of melonDS's Platform interface (melonDS/src/Platform.h):
// files, threads, logging, battery saves and the microphone. Local Wi-Fi,
// cameras, DSi AAC and add-on carts are stubbed: Retra boots retail DS games.
// Based on PokeDaisy's pk_nds_platform.cpp (GPL-3.0-or-later).

#include "nds_melonds_host.h"

#ifndef RETRA_NDS_MELONDS

namespace retra_nds {
void setMelonLocalDirectory(const std::string&) {}
std::vector<int> workerThreadIds() { return {}; }
} // namespace retra_nds

#else

#include <Platform.h>
#include <SPI_Firmware.h>
#include <frontend/mic_blow.h>

#include <android/log.h>
#include <dlfcn.h>
#include <sys/stat.h>
#include <unistd.h>
#if defined(__linux__)
#include <pthread.h>
#include <sys/resource.h>
#endif

#include <algorithm>
#include <chrono>
#include <condition_variable>
#include <cstdarg>
#include <cstdio>
#include <mutex>
#include <thread>
#include <vector>

namespace retra_nds {
namespace {
std::string gLocalDirectory = "/data/local/tmp";
std::mutex gWorkersLock;
std::vector<int> gWorkers;   // live melonDS worker threads (Linux thread ids)
}

std::vector<int> workerThreadIds()
{
    std::lock_guard<std::mutex> lock(gWorkersLock);
    return gWorkers;
}
void setMelonLocalDirectory(const std::string& path)
{
    if (!path.empty()) gLocalDirectory = path;
}
} // namespace retra_nds

namespace melonDS::Platform {

void SignalStop(StopReason reason, void* userdata)
{
    __android_log_print(ANDROID_LOG_INFO, "RetraDS", "melonDS stopped (reason %d)", static_cast<int>(reason));
    auto* host = static_cast<retra_nds::MelonHost*>(userdata);
    if (host && host->onStop) host->onStop(host, static_cast<int>(reason));
}

// ---------------------------------------------------------------- files

struct FileHandle { FILE* f; };

static const char* modeString(FileMode mode)
{
    const bool text = mode & FileMode::Text;
    if (mode & FileMode::Append) return text ? "a+" : "a+b";
    if ((mode & FileMode::Read) && (mode & FileMode::Write)) {
        if (mode & FileMode::Preserve) return text ? "r+" : "r+b";
        return text ? "w+" : "w+b";
    }
    if (mode & FileMode::Write) return text ? "w" : "wb";
    return text ? "r" : "rb";
}

std::string GetLocalFilePath(const std::string& filename)
{
    if (!filename.empty() && filename[0] == '/') return filename;
    return retra_nds::gLocalDirectory + "/" + filename;
}

FileHandle* OpenFile(const std::string& path, FileMode mode)
{
    if ((mode & FileMode::ReadWrite) == FileMode::None) return nullptr;
    if ((mode & FileMode::NoCreate) && access(path.c_str(), F_OK) != 0) return nullptr;
    if ((mode & FileMode::Preserve) && (mode & FileMode::Write) && access(path.c_str(), F_OK) != 0) {
        FILE* make = fopen(path.c_str(), "wb");
        if (!make) return nullptr;
        fclose(make);
    }
    FILE* f = fopen(path.c_str(), modeString(mode));
    return f ? new FileHandle{f} : nullptr;
}

FileHandle* OpenLocalFile(const std::string& path, FileMode mode) { return OpenFile(GetLocalFilePath(path), mode); }
bool FileExists(const std::string& name) { return access(name.c_str(), F_OK) == 0; }
bool LocalFileExists(const std::string& name) { return FileExists(GetLocalFilePath(name)); }
bool CheckFileWritable(const std::string& filepath)
{
    return access(filepath.c_str(), F_OK) != 0 || access(filepath.c_str(), W_OK) == 0;
}
bool CheckLocalFileWritable(const std::string& filepath) { return CheckFileWritable(GetLocalFilePath(filepath)); }
bool CloseFile(FileHandle* file)
{
    if (!file) return false;
    const bool ok = fclose(file->f) == 0;
    delete file;
    return ok;
}
bool IsEndOfFile(FileHandle* file) { return feof(file->f) != 0; }
bool FileReadLine(char* str, int count, FileHandle* file) { return fgets(str, count, file->f) != nullptr; }
u64 FilePosition(FileHandle* file) { return static_cast<u64>(ftello(file->f)); }
bool FileSeek(FileHandle* file, s64 offset, FileSeekOrigin origin)
{
    const int whence = origin == FileSeekOrigin::Start ? SEEK_SET : origin == FileSeekOrigin::Current ? SEEK_CUR : SEEK_END;
    return fseeko(file->f, offset, whence) == 0;
}
void FileRewind(FileHandle* file) { rewind(file->f); }
u64 FileRead(void* data, u64 size, u64 count, FileHandle* file) { return fread(data, size, count, file->f); }
bool FileFlush(FileHandle* file) { return fflush(file->f) == 0; }
u64 FileWrite(const void* data, u64 size, u64 count, FileHandle* file) { return fwrite(data, size, count, file->f); }
u64 FileWriteFormatted(FileHandle* file, const char* fmt, ...)
{
    va_list args;
    va_start(args, fmt);
    const int n = vfprintf(file->f, fmt, args);
    va_end(args);
    return n < 0 ? 0 : static_cast<u64>(n);
}
u64 FileLength(FileHandle* file)
{
    struct stat st{};
    return fstat(fileno(file->f), &st) == 0 ? static_cast<u64>(st.st_size) : 0;
}

// ---------------------------------------------------------------- log

void Log(LogLevel level, const char* fmt, ...)
{
    if (level < LogLevel::Warn) return;
    char buf[1024];
    va_list args;
    va_start(args, fmt);
    vsnprintf(buf, sizeof(buf), fmt, args);
    va_end(args);
    __android_log_print(level >= LogLevel::Error ? ANDROID_LOG_ERROR : ANDROID_LOG_WARN, "melonDS", "%s", buf);
}

// ---------------------------------------------------------------- threads

// melonDS starts one thread: the software renderer's 3D thread, which draws
// the frame's 3D scene while the emulation thread runs the CPUs and waits for
// it at the end of the frame. It is started by whichever thread loaded the
// game, at the default priority: it gets the emulation thread's (Android's
// THREAD_PRIORITY_DISPLAY, -4), and its id joins the emulation thread's
// performance hint session (workerThreadIds).
constexpr int WORKER_NICE = -4;

struct Thread { std::thread t; };
Thread* Thread_Create(std::function<void()> func)
{
    return new Thread{std::thread([func = std::move(func)] {
#if defined(__linux__)
        const int tid = static_cast<int>(gettid());
        pthread_setname_np(pthread_self(), "Retra-DS3D");
        setpriority(PRIO_PROCESS, static_cast<id_t>(tid), WORKER_NICE);
        {
            std::lock_guard<std::mutex> lock(retra_nds::gWorkersLock);
            retra_nds::gWorkers.push_back(tid);
        }
#endif
        func();
#if defined(__linux__)
        std::lock_guard<std::mutex> lock(retra_nds::gWorkersLock);
        auto& workers = retra_nds::gWorkers;
        workers.erase(std::remove(workers.begin(), workers.end(), tid), workers.end());
#endif
    })};
}
void Thread_Free(Thread* thread)
{
    if (thread->t.joinable()) thread->t.detach();
    delete thread;
}
void Thread_Wait(Thread* thread)
{
    if (thread->t.joinable()) thread->t.join();
}

struct Semaphore {
    std::mutex m;
    std::condition_variable cv;
    int count = 0;
};
Semaphore* Semaphore_Create() { return new Semaphore(); }
void Semaphore_Free(Semaphore* sema) { delete sema; }
void Semaphore_Reset(Semaphore* sema)
{
    std::lock_guard<std::mutex> lock(sema->m);
    sema->count = 0;
}
void Semaphore_Wait(Semaphore* sema)
{
    std::unique_lock<std::mutex> lock(sema->m);
    sema->cv.wait(lock, [sema] { return sema->count > 0; });
    sema->count--;
}
bool Semaphore_TryWait(Semaphore* sema, int timeout_ms)
{
    std::unique_lock<std::mutex> lock(sema->m);
    if (timeout_ms == 0) {
        if (sema->count == 0) return false;
    } else if (!sema->cv.wait_for(lock, std::chrono::milliseconds(timeout_ms), [sema] { return sema->count > 0; })) {
        return false;
    }
    sema->count--;
    return true;
}
void Semaphore_Post(Semaphore* sema, int count)
{
    {
        std::lock_guard<std::mutex> lock(sema->m);
        sema->count += count;
    }
    sema->cv.notify_all();
}

struct Mutex { std::mutex m; };
Mutex* Mutex_Create() { return new Mutex(); }
void Mutex_Free(Mutex* mutex) { delete mutex; }
void Mutex_Lock(Mutex* mutex) { mutex->m.lock(); }
void Mutex_Unlock(Mutex* mutex) { mutex->m.unlock(); }
bool Mutex_TryLock(Mutex* mutex) { return mutex->m.try_lock(); }

void Sleep(u64 usecs) { std::this_thread::sleep_for(std::chrono::microseconds(usecs)); }
u64 GetMSCount()
{
    using namespace std::chrono;
    return duration_cast<milliseconds>(steady_clock::now().time_since_epoch()).count();
}
u64 GetUSCount()
{
    using namespace std::chrono;
    return duration_cast<microseconds>(steady_clock::now().time_since_epoch()).count();
}

// ---------------------------------------------------------------- saves

void WriteNDSSave(const u8* savedata, u32 savelen, u32 writeoffset, u32 writelen, void* userdata)
{
    auto* host = static_cast<retra_nds::MelonHost*>(userdata);
    if (host && host->onSave) host->onSave(host, savedata, savelen, writeoffset, writelen);
}
void WriteGBASave(const u8*, u32, u32, u32, void*) {}
void WriteFirmware(const Firmware&, u32, u32, void*) {}
void WriteDateTime(int, int, int, int, int, int, void*) {}

// ---------------------------------------------------------------- stubs

void MP_Begin(void*) {}
void MP_End(void*) {}
int MP_SendPacket(u8*, int, u64, void*) { return 0; }
int MP_RecvPacket(u8*, u64*, void*) { return 0; }
int MP_SendCmd(u8*, int, u64, void*) { return 0; }
int MP_SendReply(u8*, int, u64, u16, void*) { return 0; }
int MP_SendAck(u8*, int, u64, void*) { return 0; }
int MP_RecvHostPacket(u8*, u64*, void*) { return 0; }
u16 MP_RecvReplies(u8*, u64, u16, void*) { return 0; }
int Net_SendPacket(u8*, int, void*) { return 0; }
int Net_RecvPacket(u8*, void*) { return 0; }
void Camera_Start(int, void*) {}
void Camera_Stop(int, void*) {}
void Camera_CaptureFrame(int, u32*, int, int, bool, void*) {}
void Mic_Start(void*) {}
void Mic_Stop(void*) {}

int Mic_ReadInput(s16* data, int maxlength, void* userdata)
{
    auto* host = static_cast<retra_nds::MelonHost*>(userdata);
    if (!data || maxlength <= 0) return 0;
    if (!host || !host->micBlow) {
        std::fill(data, data + maxlength, static_cast<s16>(0));
        return maxlength;
    }
    // Loop melonDS's recorded "blow into the mic" sample while held.
    constexpr size_t sampleCount = sizeof(mic_blow) / sizeof(mic_blow[0]);
    for (int i = 0; i < maxlength; ++i) {
        data[i] = mic_blow[host->micPosition];
        host->micPosition = (host->micPosition + 1) % sampleCount;
    }
    return maxlength;
}

AACDecoder* AAC_Init() { return nullptr; }
void AAC_DeInit(AACDecoder*) {}
bool AAC_Configure(AACDecoder*, int, int) { return false; }
bool AAC_DecodeFrame(AACDecoder*, const void*, int, void*, int) { return false; }
bool Addon_KeyDown(KeyType, void*) { return false; }
void Addon_RumbleStart(u32, void*) {}
void Addon_RumbleStop(void*) {}
float Addon_MotionQuery(MotionQueryType type, void*) { return type == MotionAccelerationZ ? 1.0f : 0.0f; }

DynamicLibrary* DynamicLibrary_Load(const char* lib)
{
    return reinterpret_cast<DynamicLibrary*>(dlopen(lib, RTLD_NOW | RTLD_LOCAL));
}
void DynamicLibrary_Unload(DynamicLibrary* lib)
{
    if (lib) dlclose(lib);
}
void* DynamicLibrary_LoadFunction(DynamicLibrary* lib, const char* name) { return lib ? dlsym(lib, name) : nullptr; }

} // namespace melonDS::Platform

#endif // RETRA_NDS_MELONDS
