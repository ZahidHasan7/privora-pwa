# LibSignal uses JNI. Preserve native method names and JNI-facing classes.
-keep class org.signal.libsignal.** { *; }
-keepclasseswithmembernames class * { native <methods>; }

# Persisted conversation JSON uses these field names as on-disk schema.
-keep class com.privora.app.domain.model.** { *; }
-keepattributes Signature,RuntimeVisibleAnnotations,AnnotationDefault
