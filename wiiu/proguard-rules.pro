# Il codice C++ di Cemu cerca per nome classi, campi, metodi e costruttori del pacchetto
# info.cemu.cemu.nativeinterface (FindClass/GetMethodID): niente rinomina né rimozione.
-keep class info.cemu.cemu.nativeinterface.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}
