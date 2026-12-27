plugins {
    alias(libs.plugins.android.library)
}

// Fetched and patched by scripts/build-xlorie-deps.sh.
val x11Cpp = rootProject.file("build-native/xlorie/termux-x11/lorie/src/main/cpp")
// Set when the script had to build bison because the host has none.
val localBison = rootProject.file("build-native/bison/inst/bin/bison")

android {
    // Upstream package of Termux:X11, so the Java_com_termux_x11_* names and
    // FindClass() calls in libXlorie.so resolve unchanged.
    namespace = "com.termux.x11"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")

        ndk { abiFilters += listOf("arm64-v8a") }

        externalNativeBuild {
            cmake {
                targets += "Xlorie"
                val pageSize = "-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384"
                arguments += listOf(
                    "-DANDROID_PLATFORM=android-26",
                    "-DCMAKE_SHARED_LINKER_FLAGS=$pageSize",
                )
                if (localBison.canExecute()) arguments += "-DBISON_EXECUTABLE=${localBison.absolutePath}"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = x11Cpp.resolve("CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

val checkX11Sources = tasks.register("checkX11Sources") {
    val marker = x11Cpp.resolve("CMakeLists.txt")
    doLast {
        check(marker.isFile) { "Termux:X11 sources are missing: run scripts/build-xlorie-deps.sh" }
    }
}
tasks.matching { it.name == "preBuild" || it.name.startsWith("configureCMake") }.configureEach {
    dependsOn(checkX11Sources)
}
