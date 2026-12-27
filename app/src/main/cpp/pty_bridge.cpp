// Linttix — JNI PTY bridge.
//
// Starts a child on a fresh pseudo-terminal and hands the master side back to
// Kotlin. Same contract Termux's terminal relies on: the child leads its own
// session with the slave as controlling terminal, so closing the master hangs
// it up, and waitFor() distinguishes a normal exit from a kill by signal
// (Android's phantom process killer shows up as -9).

#include <jni.h>

#include <android/log.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

#include <limits>
#include <string>
#include <vector>

#define TAG "LinttixPty"
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

namespace {

// Standard (non real-time) signals: the only ones an app is likely to have
// set to be ignored, and the only ones whose disposition survives execve().
constexpr int kLastStandardSignal = 31;

// Returned when waitpid() itself fails. Lies outside both ranges the contract
// can otherwise produce: 0..255 for an exit status, -1..-64 for a signal.
constexpr jint kWaitFailed = std::numeric_limits<jint>::min();

void throwIoException(JNIEnv* env, const char* what) {
    if (env->ExceptionCheck()) return;
    jclass cls = env->FindClass("java/io/IOException");
    if (cls == nullptr) return;
    char message[256];
    snprintf(message, sizeof(message), "%s: %s", what, strerror(errno));
    env->ThrowNew(cls, message);
}

std::vector<std::string> toStrings(JNIEnv* env, jobjectArray array) {
    const jsize count = env->GetArrayLength(array);
    std::vector<std::string> strings;
    strings.reserve(static_cast<size_t>(count));
    for (jsize i = 0; i < count; ++i) {
        auto item = static_cast<jstring>(env->GetObjectArrayElement(array, i));
        if (item == nullptr) {
            strings.emplace_back();
            continue;
        }
        const char* utf = env->GetStringUTFChars(item, nullptr);
        if (utf != nullptr) {
            strings.emplace_back(utf);
            env->ReleaseStringUTFChars(item, utf);
        }
        env->DeleteLocalRef(item);
    }
    return strings;
}

// NULL-terminated argv/envp over strings that outlive it.
std::vector<char*> toArgv(const std::vector<std::string>& strings) {
    std::vector<char*> pointers;
    pointers.reserve(strings.size() + 1);
    for (const auto& string : strings) pointers.push_back(const_cast<char*>(string.c_str()));
    pointers.push_back(nullptr);
    return pointers;
}

// Runs in the forked child: no stdio and no JNI from here on, only what is
// safe to call while another thread may hold a lock it inherited.
[[noreturn]] void childAbort(const char* what, const char* detail) {
    const int error = errno;
    char message[512];
    int length = snprintf(message, sizeof(message), "linttix: %s '%s': %s\n", what, detail, strerror(error));
    if (length > 0) {
        if (static_cast<size_t>(length) > sizeof(message)) length = sizeof(message);
        write(STDERR_FILENO, message, static_cast<size_t>(length));
    }
    _exit(1);
}

void closeInheritedFds() {
    DIR* fds = opendir("/proc/self/fd");
    if (fds == nullptr) return;
    const int listFd = dirfd(fds);
    while (struct dirent* entry = readdir(fds)) {
        char* end = nullptr;
        const long fd = strtol(entry->d_name, &end, 10);
        // "." and ".." do not parse as numbers.
        if (end == entry->d_name || *end != '\0') continue;
        if (fd <= STDERR_FILENO || fd == listFd) continue;
        close(static_cast<int>(fd));
    }
    closedir(fds);
}

[[noreturn]] void runChild(const char* slaveName, const char* cmd, const char* cwd, char* const argv[],
                           char* const envp[]) {
    // A new session leaves the child a session leader without a controlling
    // terminal, which is what lets it claim the slave as one.
    setsid();
    const int slave = open(slaveName, O_RDWR);
    if (slave < 0) childAbort("open", slaveName);
    ioctl(slave, TIOCSCTTY, 0);
    dup2(slave, STDIN_FILENO);
    dup2(slave, STDOUT_FILENO);
    dup2(slave, STDERR_FILENO);
    if (slave > STDERR_FILENO) close(slave);

    closeInheritedFds();

    // The runtime blocks and hooks a number of signals; the guest must start clean.
    sigset_t mask;
    sigfillset(&mask);
    sigprocmask(SIG_UNBLOCK, &mask, nullptr);
    for (int signalNumber = 1; signalNumber <= kLastStandardSignal; ++signalNumber) {
        if (signalNumber != SIGKILL && signalNumber != SIGSTOP) signal(signalNumber, SIG_DFL);
    }

    if (chdir(cwd) != 0) childAbort("chdir", cwd);
    execve(cmd, argv, envp);
    childAbort("execve", cmd);
}

}  // namespace

extern "C" JNIEXPORT jintArray JNICALL
Java_in_vittix_linttix_core_PtyBridge_createSubprocess(JNIEnv* env, jobject /*thiz*/, jstring jCmd, jstring jCwd,
                                                       jobjectArray jArgs, jobjectArray jEnvVars, jint rows,
                                                       jint columns) {
    const int master = open("/dev/ptmx", O_RDWR | O_CLOEXEC);
    if (master < 0) {
        throwIoException(env, "open /dev/ptmx");
        return nullptr;
    }

    char slaveName[64];
    if (grantpt(master) != 0 || unlockpt(master) != 0 || ptsname_r(master, slaveName, sizeof(slaveName)) != 0) {
        throwIoException(env, "set up pseudo-terminal");
        close(master);
        return nullptr;
    }

    struct winsize size = {};
    size.ws_row = static_cast<unsigned short>(rows);
    size.ws_col = static_cast<unsigned short>(columns);
    // A failure here only costs the initial size; resize() sets it again.
    ioctl(master, TIOCSWINSZ, &size);

    // Every string has to live in C memory before fork(): the child may not touch the JVM.
    const char* cmd = env->GetStringUTFChars(jCmd, nullptr);
    if (cmd == nullptr) {
        close(master);
        return nullptr;
    }
    const char* cwd = env->GetStringUTFChars(jCwd, nullptr);
    if (cwd == nullptr) {
        env->ReleaseStringUTFChars(jCmd, cmd);
        close(master);
        return nullptr;
    }
    std::vector<std::string> argStrings = toStrings(env, jArgs);
    std::vector<std::string> envStrings = toStrings(env, jEnvVars);
    if (env->ExceptionCheck()) {
        env->ReleaseStringUTFChars(jCwd, cwd);
        env->ReleaseStringUTFChars(jCmd, cmd);
        close(master);
        return nullptr;
    }
    std::vector<char*> argv = toArgv(argStrings);
    std::vector<char*> envp = toArgv(envStrings);

    const pid_t pid = fork();
    if (pid == 0) {
        close(master);
        runChild(slaveName, cmd, cwd, argv.data(), envp.data());
    }

    env->ReleaseStringUTFChars(jCwd, cwd);
    env->ReleaseStringUTFChars(jCmd, cmd);

    if (pid < 0) {
        throwIoException(env, "fork");
        close(master);
        return nullptr;
    }

    jint result[2] = {static_cast<jint>(master), static_cast<jint>(pid)};
    jintArray array = env->NewIntArray(2);
    if (array == nullptr) {
        close(master);
        return nullptr;
    }
    env->SetIntArrayRegion(array, 0, 2, result);
    return array;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_in_vittix_linttix_core_PtyBridge_setWindowSize(JNIEnv* /*env*/, jobject /*thiz*/, jint masterFd, jint rows,
                                                    jint columns) {
    struct winsize size = {};
    size.ws_row = static_cast<unsigned short>(rows);
    size.ws_col = static_cast<unsigned short>(columns);
    return ioctl(static_cast<int>(masterFd), TIOCSWINSZ, &size) == 0 ? JNI_TRUE : JNI_FALSE;
}

// Blocks until the child ends. Returns its exit status (0..255), or the
// negated signal number when it was killed, so -9 is a SIGKILL from the OS.
extern "C" JNIEXPORT jint JNICALL
Java_in_vittix_linttix_core_PtyBridge_waitFor(JNIEnv* /*env*/, jobject /*thiz*/, jint pid) {
    int status = 0;
    pid_t waited;
    do {
        waited = waitpid(static_cast<pid_t>(pid), &status, 0);
    } while (waited < 0 && errno == EINTR);

    if (waited != static_cast<pid_t>(pid)) {
        LOGW("waitpid(%d) failed: %s", static_cast<int>(pid), strerror(errno));
        return kWaitFailed;
    }
    if (WIFEXITED(status)) return static_cast<jint>(WEXITSTATUS(status));
    if (WIFSIGNALED(status)) return -static_cast<jint>(WTERMSIG(status));
    return static_cast<jint>(status);
}
