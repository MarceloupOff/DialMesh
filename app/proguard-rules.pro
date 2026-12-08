# ProGuard / R8 rules for DialMesh
-keep class com.dialmesh.** { *; }
-keep class kotlinx.serialization.** { *; }
-keep class com.google.crypto.tink.** { *; }
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**
-dontwarn com.google.crypto.tink.**
-dontwarn javax.naming.**
