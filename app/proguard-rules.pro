-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod

# Android manifest-instantiated components are retained by the Android Gradle Plugin.
# Keep generic signatures used by platform callbacks and Kotlin reflection metadata.
-keep class kotlin.Metadata { *; }
