# Keep AIDL interfaces and on-device JNI/runtime entrypoints
-keep class com.dodo.agent.inference.** { *; }

# Keep Google AI Edge LiteRT-LM JNI classes and methods found by name from native C++
-keep class com.google.ai.edge.litertlm.** { *; }
