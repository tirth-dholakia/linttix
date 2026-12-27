package com.termux.x11;

import android.os.ParcelFileDescriptor;
import android.view.Surface;

/**
 * The server side natives of {@code libXlorie.so}.
 *
 * Upstream runs this class under {@code app_process} and talks to it over a
 * binder. Linttix loads the library into the app process, so it is only the
 * name {@code cmdentrypoint.cpp} registers its methods on. Use
 * {@link XlorieServer}, which calls these in the right order.
 */
final class CmdEntryPoint {
    private CmdEntryPoint() {}

    /** Starts the X server thread. The calling thread must have a Looper that keeps running. */
    static native boolean start(String[] args);

    static native void windowChanged(Surface surface);

    static native void cursorWindowChanged(Surface surface);

    static native ParcelFileDescriptor getXConnection();

    static native ParcelFileDescriptor getLogcatOutput();

    static native void reportFatalError(String message);

    static native boolean connected();

    /** True once the server has its screen and input devices and can take a connection. */
    static native boolean ready();
}
