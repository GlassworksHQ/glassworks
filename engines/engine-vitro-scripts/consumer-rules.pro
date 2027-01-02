# native/src/jni.c finds these by name (tools/release/check_jni_names.py): the class's own functions, and the two calls it makes back.
-keep class dev.glassworks.scripts.NativeEngine { native <methods>; }
-keep interface dev.glassworks.scripts.EngineHome { *; }
# ScriptService is in the manifest, which keeps it.
