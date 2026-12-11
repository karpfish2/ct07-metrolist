package com.metrolist.android.xray;

import android.app.Service;

import com.metrolist.android.R;
import android.content.Intent;
import android.os.Binder;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;

/**
 * Встроенный прокси Xray в отдельном процессе :xray (БЕЗ VpnService и БЕЗ TUN).
 * Поднимает локальный SOCKS5-сервер на 127.0.0.1:<port>, к которому подключается TDLib.
 * После остановки процесс завершается, чтобы рантайм Go вернул память системе.
 */
public final class XrayService extends Service {
    static final String ACTION_START = "com.metrolist.android.xray.XRAY_START";
    static final String ACTION_STOP = "com.metrolist.android.xray.XRAY_STOP";
    static final String ACTION_QUERY = "com.metrolist.android.xray.XRAY_QUERY";
    static final String ACTION_TEST = "com.metrolist.android.xray.XRAY_TEST";
    /** Ответ сервиса (broadcast только своему пакету). */
    static final String ACTION_STATE = "com.metrolist.android.xray.XRAY_STATE";

    static final int OFF = 0, CONNECTING = 1, ON = 2;

    private final IBinder binder = new Binder();
    private Handler worker;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile int state = OFF;
    private volatile int port;
    private volatile int seq;
    private volatile String name = "", error;
    private volatile long since;
    private volatile long delayMs = Long.MIN_VALUE;
    private boolean coreLoaded;

    @Override
    public void onCreate() {
        super.onCreate();
        HandlerThread t = new HandlerThread("xray");
        t.start();
        worker = new Handler(t.getLooper());
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public int onStartCommand(Intent i, int flags, int startId) {
        String a = i != null ? i.getAction() : null;
        if (ACTION_START.equals(a)) {
            final String link = i.getStringExtra("link");
            final String n = i.getStringExtra("name");
            final int s = i.getIntExtra("seq", 0);
            worker.post(new Runnable() {
                @Override
                public void run() {
                    connect(link, n, s);
                }
            });
        } else if (ACTION_STOP.equals(a)) {
            worker.post(new Runnable() {
                @Override
                public void run() {
                    disconnect(null);
                }
            });
        } else if (ACTION_TEST.equals(a)) {
            test();
        } else { // QUERY или перезапуск без команды
            broadcast();
            if (state == OFF) stopSelfSoon();
        }
        return START_NOT_STICKY;
    }

    private int pickPort(boolean restart) throws Exception {
        if (restart && port > 0) return port;
        InetAddress lo = InetAddress.getByName("127.0.0.1");
        try {
            ServerSocket ss = new ServerSocket(VpnConfig.DEFAULT_PORT, 1, lo);
            ss.close();
            return VpnConfig.DEFAULT_PORT;
        } catch (Exception busy) {
            ServerSocket ss = new ServerSocket(0, 1, lo);
            int p = ss.getLocalPort();
            ss.close();
            return p;
        }
    }

    private void connect(String link, String n, int reqSeq) {
        error = null;
        delayMs = Long.MIN_VALUE;
        name = n == null ? "" : n;
        seq = reqSeq;
        boolean restart = state == ON && port > 0;
        state = CONNECTING;
        broadcast();
        try {
            if (link == null || link.isEmpty()) throw new Exception("нет конфига сервера");
            if (!coreLoaded) {
                prepareFiles();
                XrayCore.version(); // загрузка libxray.so
                coreLoaded = true;
            }
            int p = pickPort(restart);
            File log = new File(getFilesDir(), "xray.log");
            if (!restart && log.length() > 256 * 1024) log.delete();
            String cfg = VpnConfig.build(new VpnLinks.Server(name, link), p, log.getPath());
            String err = XrayCore.start(cfg, getFilesDir().getPath());
            if (err != null) throw new Exception(err);
            port = p;
            if (!restart) since = SystemClock.elapsedRealtime();
            state = ON;
            XrayProxySelector.writePort(this, p);
            broadcast();
            test(); // сразу показать, идёт ли трафик через сервер
        } catch (Throwable e) {
            disconnect(e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    /** HTTP-запрос через ядро; результат (мс или «нет ответа») уходит в UI. */
    private void test() {
        if (state != ON) return;
        final int curSeq = seq;
        delayMs = Long.MIN_VALUE + 1; // «идёт проверка»
        broadcast();
        new Thread(new Runnable() {
            @Override
            public void run() {
                long d = XrayCore.delay("http://www.gstatic.com/generate_204");
                if (state == ON && seq == curSeq) {
                    delayMs = d;
                    broadcast();
                }
            }
        }, "delay").start();
    }

    /** err != null — остановка из-за ошибки (её покажет UI). */
    private void disconnect(String err) {
        if (coreLoaded) XrayCore.stop();
        state = OFF;
        XrayProxySelector.writePort(this, 0);
        port = 0;
        delayMs = Long.MIN_VALUE;
        error = err;
        if (err != null) appendLog(err);
        broadcast();
        stopSelfSoon();
    }

    /** Рантайм Go не отдаёт память обратно, поэтому процесс :xray завершаем целиком. */
    private void stopSelfSoon() {
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (state != OFF) return;
                stopSelf();
                if (coreLoaded) Process.killProcess(Process.myPid());
            }
        }, 400);
    }

    @Override
    public void onDestroy() {
        if (state != OFF && coreLoaded) XrayCore.stop();
        if (state != OFF) XrayProxySelector.writePort(this, 0);
        super.onDestroy();
    }

    private void broadcast() {
        Intent i = new Intent(ACTION_STATE).setPackage(getPackageName())
                .putExtra("state", state).putExtra("port", port).putExtra("seq", seq)
                .putExtra("name", name).putExtra("error", error)
                .putExtra("since", since).putExtra("delay", delayMs);
        if (state == ON && coreLoaded) {
            long[] t = XrayCore.traffic();
            if (t != null) i.putExtra("up", t[0]).putExtra("down", t[1]);
        }
        sendBroadcast(i);
    }

    /** Полный текст ошибки запуска — в журнал ядра (на экране только суть). Формат как у Xray. */
    private void appendLog(String err) {
        try {
            String ts = new java.text.SimpleDateFormat("yyyy/MM/dd HH:mm:ss.SSSSSS", java.util.Locale.US)
                    .format(new java.util.Date());
            FileOutputStream out = new FileOutputStream(new File(getFilesDir(), "xray.log"), true);
            out.write((ts + " [Error] " + err.replace('\n', ' ') + "\n").getBytes("UTF-8"));
            out.close();
        } catch (Exception ignored) {
        }
    }

    /** roots.pem для Go (SSL_CERT_FILE): в хранилище прошивки нет новых корней. */
    private void prepareFiles() {
        File f = new File(getFilesDir(), "roots.pem");
        if (f.exists()) return;
        try {
            InputStream in = getResources().openRawResource(R.raw.xray_roots);
            FileOutputStream out = new FileOutputStream(f);
            byte[] b = new byte[16384];
            int r;
            while ((r = in.read(b)) > 0) out.write(b, 0, r);
            out.close();
            in.close();
        } catch (Exception ignored) {
        }
    }
}
