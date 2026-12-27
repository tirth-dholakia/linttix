package `in`.vittix.linttix.core

import android.content.Context
import java.io.File
import java.nio.file.Files

/**
 * How a desktop session gets its display, and what Linttix does for it.
 *
 * [X11] draws into the embedded Termux:X11 server. [VNC] starts TigerVNC
 * inside the rootfs and leaves viewing it to a VNC client.
 */
enum class DesktopBackend(val mode: String, val display: String) {
    X11("x11", ":0"),
    VNC("vnc", ":1");

    companion object {
        fun fromMode(mode: String?): DesktopBackend = entries.firstOrNull { it.mode == mode } ?: X11
    }
}

/** A ready-to-run proot invocation. */
class ProotCommand(
    val executable: String,
    /** argv, `argv[0]` first. */
    val args: List<String>,
    /** The whole environment of the child, as `KEY=VALUE` entries. */
    val environment: Map<String, String>,
    /** Directory proot is started in; the guest's `/` maps onto the rootfs. */
    val hostCwd: String,
) {
    val commandLine: String get() = args.joinToString(" ")

    internal fun envEntries(): Array<String> = environment.map { (key, value) -> "$key=$value" }.toTypedArray()
}

/**
 * Assembles the proot command line and the environment around it.
 *
 * Proot's own loader is not at a path it can guess on Android, so every
 * invocation, here and anywhere else that runs proot, has to set
 * `PROOT_TMP_DIR` and `PROOT_LOADER`.
 */
class ProotCommandBuilder(
    /** Where the installer unpacked the APK's `lib/arm64-v8a`, the only place an app may exec from. */
    val nativeLibraryDir: File,
    cacheDir: File,
    filesDir: File,
) {
    constructor(context: Context) : this(
        nativeLibraryDir = File(context.applicationInfo.nativeLibraryDir),
        cacheDir = context.cacheDir,
        filesDir = context.filesDir,
    )

    val prootBinary = File(nativeLibraryDir, "libproot.so")
    val loaderBinary = File(nativeLibraryDir, "libproot-loader.so")
    val busyboxBinary = File(nativeLibraryDir, "libbusybox.so")

    /** Scratch space for proot itself. */
    val prootTmpDir = File(cacheDir, "proot-tmp")

    /**
     * The host directory the guest sees as `/tmp`. Sharing it is how X
     * clients inside the rootfs reach a server socket the app created.
     */
    val sharedTmpDir = File(filesDir, "shared-tmp")

    /** What proot needs to find its loader. The guest inherits it. */
    val prootEnvironment: Map<String, String> = mapOf(
        "PROOT_TMP_DIR" to prootTmpDir.absolutePath,
        "PROOT_LOADER" to loaderBinary.absolutePath,
    )

    /** Prebuilt executables absent from the native library directory, by name. */
    fun missingBinaries(): List<String> =
        listOf(prootBinary, loaderBinary, busyboxBinary).filterNot { it.canExecute() }.map { it.name }

    fun requireBinaries() {
        val missing = missingBinaries()
        check(missing.isEmpty()) {
            "prebuilt PRoot binaries missing from $nativeLibraryDir: ${missing.joinToString()}"
        }
    }

    fun prepare() {
        prootTmpDir.mkdirs()
        sharedTmpDir.mkdirs()
    }

    /**
     * Runs [command] inside [rootfsDir] as a fake root.
     *
     * [command] is the guest's argv, `argv[0]` first. [environment] is merged
     * over [defaultEnvironment]; [cwd] is the guest's starting directory.
     */
    fun build(
        rootfsDir: File,
        command: List<String>,
        environment: Map<String, String> = emptyMap(),
        cwd: String = "/root",
        display: String = DesktopBackend.X11.display,
        storageDir: File? = null,
    ): ProotCommand {
        require(command.isNotEmpty()) { "command must not be empty" }
        prepare()
        ensureMountPoints(rootfsDir)
        ensureResolvConf(rootfsDir)

        val args = buildList {
            add(prootBinary.absolutePath)
            add("--link2symlink")
            add("-0")
            add("-r")
            add(rootfsDir.absolutePath)
            for (source in listOf("/dev", "/proc", "/sys")) {
                add("-b")
                add(source)
            }
            add("-b")
            add("/dev/urandom:/dev/random")
            add("-b")
            add("${sharedTmpDir.absolutePath}:/tmp")
            // Debian's /dev/fd and /dev/std* are symlinks into /proc/self/fd,
            // which resolves to the wrong process under proot. Bind the
            // session's own descriptors there instead.
            add("-b")
            add("/proc/self/fd:/dev/fd")
            for ((fd, name) in STDIO_BINDS) {
                add("-b")
                add("/proc/self/fd/$fd:/dev/$name")
            }
            if (storageDir != null) {
                File(rootfsDir, "sdcard").mkdirs()
                add("-b")
                add("${storageDir.absolutePath}:/sdcard")
            }
            add("-w")
            add(cwd)
            addAll(command)
        }

        val merged = LinkedHashMap(defaultEnvironment(display))
        merged.putAll(environment)

        return ProotCommand(
            executable = prootBinary.absolutePath,
            args = args,
            environment = merged,
            hostCwd = rootfsDir.absolutePath,
        )
    }

    /** The guest's baseline environment, plus what proot itself needs. */
    fun defaultEnvironment(display: String): Map<String, String> = linkedMapOf(
        "PATH" to "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
        "HOME" to "/root",
        "USER" to "root",
        "LOGNAME" to "root",
        "SHELL" to "/bin/bash",
        "TERM" to "xterm-256color",
        "LANG" to "C.UTF-8",
        "TMPDIR" to "/tmp",
        "DISPLAY" to display,
        "PULSE_SERVER" to "127.0.0.1",
        "XDG_RUNTIME_DIR" to "/tmp/runtime-dir",
        "MOZ_FAKE_NO_SANDBOX" to "1",
    ).apply { putAll(prootEnvironment) }

    /**
     * Extracts [archive] into [stagingDir] through proot and busybox tar.
     *
     * Proot is here for `--link2symlink`: app storage does not allow the
     * unprivileged hard links a Debian image contains.
     *
     * BusyBox chooses the applet from `argv[0]`, and only understands
     * `busybox <applet>` when that name ends in "busybox"; asked as
     * `libbusybox.so`, it answers "applet not found". The bind shows the
     * APK's copy under that name for the exec alone. Nothing has to exist or
     * be written outside the native library directory.
     *
     * Busybox matches exclude patterns against the stored member name, before
     * `--strip-components` is applied. A pattern for `dev` with everything
     * under it therefore only covers images with no top-level directory; the
     * same pattern with a leading wildcard covers the ones that have one.
     */
    fun extractCommand(archive: File, stagingDir: File): List<String> = listOf(
        prootBinary.absolutePath,
        "--link2symlink",
        "-0",
        "-b", "${busyboxBinary.absolutePath}:$BUSYBOX_GUEST_PATH",
        BUSYBOX_GUEST_PATH, "tar",
        "-xf", archive.absolutePath,
        "-C", stagingDir.absolutePath,
        "--no-same-owner",
        "--exclude=dev/*",
        "--exclude=*/dev/*",
        "--strip-components=1",
    )

    fun extractEnvironment(): Map<String, String> = mapOf(
        "PATH" to "/usr/bin:/bin",
        "HOME" to "/root",
        "TMPDIR" to prootTmpDir.absolutePath,
    ) + prootEnvironment

    /** Gives proot something to bind-mount the system directories onto. */
    private fun ensureMountPoints(rootfsDir: File) {
        for (name in listOf("dev", "proc", "sys", "tmp", "root")) {
            File(rootfsDir, name).mkdirs()
        }
    }

    /**
     * Writes public resolvers when the image has no usable `resolv.conf`.
     *
     * Stock images leave a symlink into `/run/systemd/resolve`, which goes
     * nowhere without systemd, or a copy of the build machine's file, naming a
     * local stub (`127.0.0.53`) which does not run here. Either gets replaced.
     */
    private fun ensureResolvConf(rootfsDir: File) {
        val file = File(rootfsDir, "etc/resolv.conf")
        if (file.isFile && !Files.isSymbolicLink(file.toPath()) && namesRemoteResolver(file)) return
        if (!rootfsDir.isDirectory) return
        file.delete()
        file.parentFile?.mkdirs()
        file.writeText("nameserver 8.8.8.8\nnameserver 1.1.1.1\n")
    }

    private fun namesRemoteResolver(resolvConf: File): Boolean = resolvConf.readLines().any { line ->
        val fields = line.trim().split(Regex("\\s+"))
        fields.size >= 2 && fields[0] == "nameserver" && !fields[1].startsWith("127.") && fields[1] != "::1"
    }

    private companion object {
        val STDIO_BINDS = listOf(0 to "stdin", 1 to "stdout", 2 to "stderr")

        /** The name the extraction runs `libbusybox.so` under; see [extractCommand]. */
        const val BUSYBOX_GUEST_PATH = "/busybox"
    }
}
