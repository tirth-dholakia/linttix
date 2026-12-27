package `in`.vittix.linttix.core

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProotCommandBuilderTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun builderWithBinaries(): Triple<ProotCommandBuilder, File, File> {
        val native = temporaryFolder.newFolder("lib", "arm64-v8a")
        for (name in listOf("libproot.so", "libproot-loader.so", "libbusybox.so")) {
            File(native, name).apply {
                writeText("#!/system/bin/sh\n")
                setExecutable(true)
            }
        }
        val builder = ProotCommandBuilder(native, temporaryFolder.newFolder("cache"), temporaryFolder.newFolder("files"))
        return Triple(builder, File(builder.sharedTmpDir.parentFile, "rootfs/debian"), native)
    }

    @Test
    fun `the command line carries the rootfs, the bindings and the guest command, in order`() {
        val (builder, rootfs, native) = builderWithBinaries()
        val command = builder.build(rootfs, listOf("/bin/bash", "-l"), cwd = "/home/user")

        assertEquals(File(native, "libproot.so").absolutePath, command.executable)
        val args = command.args
        assertEquals(command.executable, args[0])
        assertEquals("--link2symlink", args[1])
        assertEquals("-0", args[2])
        assertEquals("-r", args[3])
        assertEquals(rootfs.path, args[4])

        for (binding in listOf("/dev", "/proc", "/sys", "/dev/urandom:/dev/random")) {
            assertTrue("binding $binding", args.indexOf("-b") >= 0 && args.contains(binding))
        }
        assertTrue(args.contains("${builder.sharedTmpDir.path}:/tmp"))
        // Debian's /dev/fd and /dev/std* resolve through /proc/self/fd.
        for (binding in listOf("/proc/self/fd:/dev/fd", "/proc/self/fd/0:/dev/stdin", "/proc/self/fd/1:/dev/stdout", "/proc/self/fd/2:/dev/stderr")) {
            assertTrue("binding $binding", args.contains(binding))
        }
        assertEquals(args.indexOf("-w") + 1, args.indexOf("/home/user"))
        assertEquals(listOf("/bin/bash", "-l"), args.takeLast(2))
        // Every option comes before the guest command.
        assertTrue(args.lastIndexOf("-b") < args.indexOf("-w"))
    }

    @Test
    fun `the environment has what proot needs and the desktop exports`() {
        val (builder, rootfs, _) = builderWithBinaries()
        val environment = builder.build(rootfs, listOf("true"), display = ":1").environment

        assertEquals(builder.prootTmpDir.path, environment["PROOT_TMP_DIR"])
        assertEquals(builder.loaderBinary.path, environment["PROOT_LOADER"])
        assertEquals(":1", environment["DISPLAY"])
        assertEquals("127.0.0.1", environment["PULSE_SERVER"])
        assertEquals("/tmp/runtime-dir", environment["XDG_RUNTIME_DIR"])
        assertEquals("1", environment["MOZ_FAKE_NO_SANDBOX"])
        assertEquals("xterm-256color", environment["TERM"])
        assertEquals("C.UTF-8", environment["LANG"])
        assertTrue(environment["PATH"]!!.startsWith("/usr/local/sbin"))
    }

    @Test
    fun `a caller's environment entry wins over the default`() {
        val (builder, rootfs, _) = builderWithBinaries()
        val command = builder.build(rootfs, listOf("true"), environment = mapOf("TERM" to "screen"))
        assertEquals("screen", command.environment["TERM"])
        assertEquals("xterm-256color", builder.defaultEnvironment(":0")["TERM"])
    }

    @Test
    fun `env entries are KEY equals VALUE`() {
        val (builder, rootfs, _) = builderWithBinaries()
        val command = builder.build(rootfs, listOf("true"), environment = mapOf("FOO" to "bar baz"))
        assertTrue("FOO=bar baz" in command.envEntries())
    }

    @Test
    fun `build creates the scratch directories proot writes to`() {
        val (builder, rootfs, _) = builderWithBinaries()
        builder.build(rootfs, listOf("true"))
        assertTrue(builder.prootTmpDir.isDirectory)
        assertTrue(builder.sharedTmpDir.isDirectory)
    }

    @Test
    fun `resolv conf is written when the image has none`() {
        val (builder, rootfs, _) = builderWithBinaries()
        builder.build(rootfs, listOf("true"))
        assertEquals("nameserver 8.8.8.8\nnameserver 1.1.1.1\n", File(rootfs, "etc/resolv.conf").readText())
    }

    @Test
    fun `a resolv conf that is a dangling symlink is replaced by a real file`() {
        val (builder, rootfs, _) = builderWithBinaries()
        File(rootfs, "etc").mkdirs()
        Files.createSymbolicLink(File(rootfs, "etc/resolv.conf").toPath(), File("../run/systemd/resolve/stub-resolv.conf").toPath())
        builder.build(rootfs, listOf("true"))
        val file = File(rootfs, "etc/resolv.conf")
        assertFalse(Files.isSymbolicLink(file.toPath()))
        assertTrue(file.readText().contains("8.8.8.8"))
    }

    @Test
    fun `a resolv conf naming only a local stub is replaced`() {
        val (builder, rootfs, _) = builderWithBinaries()
        File(rootfs, "etc").mkdirs()
        File(rootfs, "etc/resolv.conf").writeText("# systemd-resolved\nnameserver 127.0.0.53\noptions edns0\n")
        builder.build(rootfs, listOf("true"))
        assertEquals("nameserver 8.8.8.8\nnameserver 1.1.1.1\n", File(rootfs, "etc/resolv.conf").readText())
    }

    @Test
    fun `phone storage is bound only when given`() {
        val (builder, rootfs, _) = builderWithBinaries()
        assertFalse(builder.build(rootfs, listOf("true")).args.any { it.endsWith(":/sdcard") })
        val storage = temporaryFolder.newFolder("storage")
        val args = builder.build(rootfs, listOf("true"), storageDir = storage).args
        assertTrue(args.contains("${storage.absolutePath}:/sdcard"))
    }

    @Test
    fun `an existing resolv conf is left alone`() {
        val (builder, rootfs, _) = builderWithBinaries()
        File(rootfs, "etc").mkdirs()
        File(rootfs, "etc/resolv.conf").writeText("nameserver 192.168.1.1\n")
        builder.build(rootfs, listOf("true"))
        assertEquals("nameserver 192.168.1.1\n", File(rootfs, "etc/resolv.conf").readText())
    }

    @Test
    fun `the directories things get bound onto exist before proot starts`() {
        val (builder, rootfs, _) = builderWithBinaries()
        builder.build(rootfs, listOf("true"))
        for (name in listOf("dev", "proc", "sys", "tmp", "root")) {
            assertTrue("$name is a directory", File(rootfs, name).isDirectory)
        }
    }

    @Test
    fun `missing binaries are named, and there are none once they are in place`() {
        val emptyNative = temporaryFolder.newFolder("empty")
        val builder = ProotCommandBuilder(emptyNative, temporaryFolder.newFolder("c"), temporaryFolder.newFolder("f"))
        assertEquals(listOf("libproot.so", "libproot-loader.so", "libbusybox.so"), builder.missingBinaries())
        assertTrue(builderWithBinaries().first.missingBinaries().isEmpty())
    }

    @Test
    fun `extraction runs busybox tar through proot, excluding device nodes for either layout`() {
        val (builder, _, _) = builderWithBinaries()
        val archive = File("archive.tar.xz")
        val staging = File("staging")
        val args = builder.extractCommand(archive, staging)

        assertEquals(builder.prootBinary.absolutePath, args[0])
        assertEquals(listOf("--link2symlink", "-0"), args.subList(1, 3))
        assertEquals(listOf("-b", "${builder.busyboxBinary.absolutePath}:/busybox", "/busybox", "tar"), args.subList(3, 7))
        assertEquals(listOf("-xf", archive.absolutePath, "-C", staging.absolutePath), args.subList(7, 11))
        assertEquals(
            listOf("--no-same-owner", "--exclude=dev/*", "--exclude=*/dev/*", "--strip-components=1"),
            args.subList(11, args.size),
        )
    }

    @Test
    fun `extraction runs busybox under a name it answers to`() {
        val (builder, _, _) = builderWithBinaries()
        val args = builder.extractCommand(File("archive.tar.xz"), File("staging"))

        // BusyBox takes the applet from argv[1] only when argv[0] ends in
        // "busybox"; it is asked as /busybox, and that is bound to the APK's copy.
        val command = args.indexOf("-b") + 2
        assertEquals("/busybox", args[command])
        assertEquals("-b", args[command - 2])
        assertEquals("${builder.busyboxBinary.absolutePath}:/busybox", args[command - 1])
    }

    @Test(expected = IllegalArgumentException::class)
    fun `an empty command is refused`() {
        val (builder, rootfs, _) = builderWithBinaries()
        builder.build(rootfs, emptyList())
    }

    @Test
    fun `backends map to their mode and display`() {
        assertEquals(DesktopBackend.VNC, DesktopBackend.fromMode("vnc"))
        assertEquals(DesktopBackend.X11, DesktopBackend.fromMode("nonsense"))
        assertEquals(":1", DesktopBackend.VNC.display)
    }
}
