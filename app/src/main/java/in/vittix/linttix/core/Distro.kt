package `in`.vittix.linttix.core

private const val RELEASES = "https://github.com/termux/proot-distro/releases/download"

/**
 * The Linux systems Linttix can set up, each as proot-distro ships it for
 * aarch64: built for PRoot on Android, with one top-level directory. Each is
 * installed into its own directory, `rootfs/<id>`, so they can sit side by side.
 */
enum class Distro(val id: String, val label: String, val url: String, val sha256: String) {
    DEBIAN(
        "debian", "Debian",
        "$RELEASES/v4.29.0/debian-trixie-aarch64-pd-v4.29.0.tar.xz",
        "3834a11cbc6496935760bdc20cca7e2c25724d0cd8f5e4926da8fd5ca1857918",
    ),
    UBUNTU(
        "ubuntu", "Ubuntu",
        "$RELEASES/v4.18.0/ubuntu-noble-aarch64-pd-v4.18.0.tar.xz",
        "91acaa786b8e2fbba56a9fd0f8a1188cee482b5c7baeed707b29ddaa9a294daa",
    ),
    ARCH(
        "archlinux", "Arch",
        "$RELEASES/v4.22.1/archlinux-aarch64-pd-v4.22.1.tar.xz",
        "b7e4cfb1414a281f90bfd39a503f72f38e03c31b356927972f797988fb48b5b1",
    ),
    ALPINE(
        "alpine", "Alpine",
        "$RELEASES/v4.25.0/alpine-aarch64-pd-v4.25.0.tar.xz",
        "db9e1aa281f67c118c23ad8194b55ea1cef9c0ff68521e4026a586d68daa58b5",
    ),
    FEDORA(
        "fedora", "Fedora",
        "$RELEASES/v4.27.0/fedora-aarch64-pd-v4.27.0.tar.xz",
        "55409069cbe314cb8e42f9509a89eb865b81a2010be88aa1ead27db29dbf03ee",
    ),
    ;

    companion object {
        fun fromId(id: String?): Distro = entries.firstOrNull { it.id == id } ?: DEBIAN
    }
}
