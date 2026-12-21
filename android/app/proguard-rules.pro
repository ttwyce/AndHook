# Keep the JNI callback class and methods referenced by name from frida_jni.c.
# R8 minifies release builds and otherwise strips non-native callback methods
# (onNativeMessage / onNativeDetached), which silently drops all Frida script
# messages, logs, hook records and session detach events.
-keep class com.andhook.app.core.frida.FridaNative { *; }
