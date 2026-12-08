# kotlinx.serialization (generated API models)
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers @kotlinx.serialization.Serializable class at.example.einkauf.api.models.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class at.example.einkauf.api.models.**$$serializer { *; }
# Retrofit interfaces with suspend functions
-keep,allowobfuscation interface at.example.einkauf.api.apis.**
-keep,allowobfuscation,allowshrinking class kotlin.coroutines.Continuation
