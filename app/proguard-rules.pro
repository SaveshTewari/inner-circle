# Inner Circle ProGuard / R8 Rules (Stage 1 — v0.1.0)

# Keep SQLCipher JNI entry points and database classes intact under R8 minification
-keep class net.zetetic.database.** { *; }
-keep class net.zetetic.database.sqlcipher.** { *; }

# Keep Room generated implementations intact
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }

# Strip Android Log.v / Log.d calls in release builds to avoid any accidental diagnostic leakage
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}

# Offline crypto entry points for the one-to-one engine. No transport calls them yet.
-keep class com.example.security.SignalEngine { public *; }
-keepclassmembers class com.example.AppContainer {
    com.example.security.SignalEngine encryption*(java.lang.String);
}

# libsignal JNI looks up store callbacks (including loadSession) by their
# full descriptor. The library keeps the methods but not this return type.
-keep interface org.signal.libsignal.internal.NativeHandleGuard$Owner
