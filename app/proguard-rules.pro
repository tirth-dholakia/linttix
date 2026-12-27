# pty_bridge.cpp exports JNI entry points by their fully qualified name
# (Java_in_vittix_linttix_core_PtyBridge_*). R8 must not rename or strip them.
-keep class in.vittix.linttix.core.PtyBridge { *; }
