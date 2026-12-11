package com.metrolist.android.xray;

import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;

/**
 * Embedded Xray in the main process: starts the :xray process (local SOCKS5, no TUN, no VpnService),
 * keeps it bound with BIND_IMPORTANT so it lives as long as playback does, and restarts it if the
 * system kills it. Network code picks the proxy up through {@link XrayProxySelector}.
 */
public final class XrayManager {
    public interface Listener {
        void onXrayState();
    }

    private static XrayManager instance;

    private final Context app;
    final VpnStore store;
    private final ArrayList<Listener> listeners = new ArrayList<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private Runnable onPoolReset;

    int state = XrayService.OFF;
    int port;
    String name = "", error;
    long since, up, down;
    long delayMs = Long.MIN_VALUE;
    private int reqSeq;
    private boolean bound;
    private int restarts;

    private final ServiceConnection conn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName cn, IBinder service) {
        }

        @Override
        public void onServiceDisconnected(ComponentName cn) {
            // :xray died (low memory killer): the port file is stale, so clear it and reconnect.
            XrayProxySelector.writePort(app, 0);
            boolean wasUp = state != XrayService.OFF;
            state = XrayService.OFF;
            port = 0;
            delayMs = Long.MIN_VALUE;
            unbind();
            notifyListeners();
            if (wasUp && store.enabled && restarts < 5) {
                restarts++;
                main.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (store.enabled && state == XrayService.OFF) startCurrent();
                    }
                }, 1500);
            }
        }
    };

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            int s = i.getIntExtra("state", XrayService.OFF);
            int oldPort = port;
            state = s;
            port = i.getIntExtra("port", 0);
            String n = i.getStringExtra("name");
            if (n != null) name = n;
            error = shortError(i.getStringExtra("error"));
            since = i.getLongExtra("since", 0);
            up = i.getLongExtra("up", 0);
            down = i.getLongExtra("down", 0);
            delayMs = i.getLongExtra("delay", Long.MIN_VALUE);
            if (s == XrayService.ON) restarts = 0;
            if (s == XrayService.OFF) {
                unbind();
                if (error != null) store.setEnabled(false);
            }
            XrayProxySelector.invalidate();
            if (oldPort != port) resetPool();
            notifyListeners();
        }
    };

    private XrayManager(Context c) {
        app = c.getApplicationContext();
        store = new VpnStore(app);
        app.registerReceiver(receiver, new IntentFilter(XrayService.ACTION_STATE));
    }

    /** Main process only, before any network client is built. */
    public static synchronized XrayManager init(Context c) {
        if (instance != null) return instance;
        XrayProxySelector.install(c);
        instance = new XrayManager(c);
        XrayProxySelector.writeStrict(c, instance.store.enabled && instance.store.strict);
        if (!instance.xrayProcessAlive()) XrayProxySelector.writePort(c, 0);
        instance.autoStartIfEnabled();
        return instance;
    }

    public static XrayManager get(Context c) {
        return init(c);
    }

    /** Called when the proxy port changes, to drop pooled connections of the old route. */
    public void setOnPoolReset(Runnable r) {
        onPoolReset = r;
    }

    private void resetPool() {
        Runnable r = onPoolReset;
        if (r != null) {
            try {
                r.run();
            } catch (RuntimeException ignored) {
            }
        }
    }

    public void addListener(Listener l) {
        if (!listeners.contains(l)) listeners.add(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    private void notifyListeners() {
        for (Listener l : new ArrayList<>(listeners)) l.onXrayState();
    }

    void autoStartIfEnabled() {
        if (store.enabled && store.currentServer() != null) {
            if (xrayProcessAlive()) {
                bind();
                query();
            } else {
                startCurrent();
            }
        }
    }

    public boolean isEnabled() {
        return store.enabled;
    }

    public boolean isOn() {
        return state == XrayService.ON;
    }

    /** Start (or switch to) the selected server. */
    void startCurrent() {
        VpnLinks.Server s = store.currentServer();
        if (s == null) return;
        store.setEnabled(true);
        XrayProxySelector.writeStrict(app, store.strict);
        reqSeq++;
        state = XrayService.CONNECTING;
        name = s.name;
        error = null;
        delayMs = Long.MIN_VALUE;
        bind();
        app.startService(new Intent(app, XrayService.class)
                .setAction(XrayService.ACTION_START)
                .putExtra("link", s.link)
                .putExtra("name", s.name)
                .putExtra("seq", reqSeq));
        notifyListeners();
    }

    void stopUser() {
        store.setEnabled(false);
        XrayProxySelector.writeStrict(app, false);
        unbind();
        state = XrayService.OFF;
        port = 0;
        delayMs = Long.MIN_VALUE;
        if (xrayProcessAlive()) {
            app.startService(new Intent(app, XrayService.class).setAction(XrayService.ACTION_STOP));
        } else {
            XrayProxySelector.writePort(app, 0);
        }
        resetPool();
        notifyListeners();
    }

    void setStrict(boolean on) {
        store.setStrict(on);
        XrayProxySelector.writeStrict(app, on && store.enabled);
        resetPool();
        notifyListeners();
    }

    void query() {
        if (xrayProcessAlive()) {
            app.startService(new Intent(app, XrayService.class).setAction(XrayService.ACTION_QUERY));
        } else if (state != XrayService.OFF) {
            unbind();
            state = XrayService.OFF;
            port = 0;
            delayMs = Long.MIN_VALUE;
            notifyListeners();
        }
    }

    void test() {
        if (state == XrayService.ON) {
            app.startService(new Intent(app, XrayService.class).setAction(XrayService.ACTION_TEST));
        }
    }

    private void bind() {
        if (bound) return;
        try {
            // BIND_IMPORTANT: :xray inherits the importance of the main process (foreground during playback).
            bound = app.bindService(new Intent(app, XrayService.class), conn,
                    Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT);
        } catch (Exception ignored) {
            bound = false;
        }
    }

    private void unbind() {
        if (!bound) return;
        bound = false;
        try {
            app.unbindService(conn);
        } catch (Exception ignored) {
        }
    }

    boolean xrayProcessAlive() {
        ActivityManager am = (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
        List<ActivityManager.RunningAppProcessInfo> l = am.getRunningAppProcesses();
        if (l == null) return false;
        String me = app.getPackageName() + ":xray";
        for (ActivityManager.RunningAppProcessInfo p : l) if (me.equals(p.processName)) return true;
        return false;
    }

    /** Core errors are chains "a: … > b: … > c: cause": only the last link fits a 240 px screen. */
    static String shortError(String e) {
        if (e == null) return null;
        int gt = e.lastIndexOf(" > ");
        if (gt < 0) return e;
        String last = e.substring(gt + 3);
        int colon = last.indexOf(": ");
        if (colon > 0 && last.substring(0, colon).contains("/")) last = last.substring(colon + 2);
        return last;
    }
}
