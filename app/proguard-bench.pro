# Extra rules for -Pbench=true only (see app/build.gradle.kts). They let the instrumented
# speed benchmark run inside the shrunk release app: its test APK calls the app's own classes
# and the Kotlin and coroutine libraries by name, so R8 must not rename or remove them.
-dontobfuscate
-keep class ai.alal.app.** { *; }
-keep class kotlin.** { *; }
-keep class kotlinx.coroutines.** { *; }
-keep class androidx.test.** { *; }
-keep class org.junit.** { *; }
-keep class junit.** { *; }
-dontwarn androidx.test.**
-dontwarn org.junit.**
-dontwarn junit.**
