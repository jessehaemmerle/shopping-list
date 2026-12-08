# kotlinx.serialization: keep generated serializers of the API models.
-keepclassmembers class at.example.einkauf.api.models.** { *** Companion; }
-keepclasseswithmembers class at.example.einkauf.api.models.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,allowobfuscation interface at.example.einkauf.api.apis.**
