package com.metrolist.android.xray;

/** Ядро Xray (libxray.so, core/main.go) в режиме локального SOCKS5-прокси. Загружается только в процессе :xray. */
final class XrayCore {
    static {
        System.loadLibrary("xray");
    }

    private XrayCore() {}

    /** Запуск с JSON-конфигом (SOCKS5-вход, без TUN); dir — filesDir. Возвращает ошибку или null. */
    static native String start(String config, String dir);

    static native void stop();

    /** [отправлено, получено] байт через proxy. */
    static native long[] traffic();

    static native String version();

    /** HTTP-запрос через ядро, мс; меньше 0 — не прошёл. Не из главного потока. */
    static native long delay(String url);
}
