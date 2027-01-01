# Il codice C++ di ARMSX2 cerca per nome classi, metodi e costruttori (FindClass/GetStaticMethodID/
# RegisterNatives): NativeApp (nostra, stessi nomi), HttpClient, BiosInfo e le classi di SDL3.
# Niente rinomina né rimozione.
-keep class kr.co.iefriends.pcsx2.** { *; }
-keep class org.libsdl.app.** { *; }
-keep class com.armsx2.BiosInfo { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}
# SDL3 fa riferimento a classi opzionali di Android che qui non ci sono.
-dontwarn org.libsdl.app.**
