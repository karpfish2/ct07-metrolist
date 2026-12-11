package com.metrolist.android.xray;

import android.content.Context;
import android.os.SystemClock;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.util.Collections;
import java.util.List;

/**
 * Global ProxySelector for every process of the app (OkHttp, HttpURLConnection, ExoPlayer, Coil).
 * While the embedded Xray runs, traffic goes through its local SOCKS5 inbound; OkHttp hands
 * unresolved host names to SOCKS, so DNS goes through the tunnel too.
 *
 * Processes share state through two files in filesDir: {@code xray.port} (written by XrayService
 * while the core is up) and {@code xray.strict} ("only through Xray": no direct fallback).
 */
public final class XrayProxySelector extends ProxySelector {
    static final String PORT_FILE = "xray.port";
    static final String STRICT_FILE = "xray.strict";
    /** Closed port for strict mode: connections fail fast instead of leaking around the proxy. */
    private static final int DEAD_PORT = 9;
    private static final long RECHECK_MS = 700;

    private final File portFile, strictFile;
    private final ProxySelector fallback;
    private volatile long checkedAt = -RECHECK_MS;
    private volatile int port;
    private volatile boolean strict;

    private XrayProxySelector(File dir, ProxySelector fallback) {
        portFile = new File(dir, PORT_FILE);
        strictFile = new File(dir, STRICT_FILE);
        this.fallback = fallback;
    }

    /** Call as early as possible in each process, before OkHttp clients are built. */
    public static synchronized void install(Context c) {
        ProxySelector prev = ProxySelector.getDefault();
        if (prev instanceof XrayProxySelector) return;
        ProxySelector.setDefault(new XrayProxySelector(c.getFilesDir(), prev));
    }

    /** Re-read the files on the next connection (same process). */
    static void invalidate() {
        ProxySelector s = ProxySelector.getDefault();
        if (s instanceof XrayProxySelector) ((XrayProxySelector) s).checkedAt = -RECHECK_MS;
    }

    static void writePort(Context c, int port) {
        File f = new File(c.getFilesDir(), PORT_FILE);
        if (port <= 0) {
            f.delete();
        } else {
            try {
                File tmp = new File(f.getPath() + ".tmp");
                FileOutputStream out = new FileOutputStream(tmp);
                out.write(Integer.toString(port).getBytes("US-ASCII"));
                out.close();
                tmp.renameTo(f);
            } catch (IOException ignored) {
            }
        }
        invalidate();
    }

    static void writeStrict(Context c, boolean on) {
        File f = new File(c.getFilesDir(), STRICT_FILE);
        if (on) {
            try {
                new FileOutputStream(f).close();
            } catch (IOException ignored) {
            }
        } else {
            f.delete();
        }
        invalidate();
    }

    private void refresh() {
        long now = SystemClock.elapsedRealtime();
        if (now - checkedAt < RECHECK_MS) return;
        int p = 0;
        if (portFile.exists()) {
            try {
                FileInputStream in = new FileInputStream(portFile);
                byte[] b = new byte[8];
                int n = in.read(b);
                in.close();
                if (n > 0) p = Integer.parseInt(new String(b, 0, n, "US-ASCII").trim());
            } catch (Exception ignored) {
                p = 0;
            }
        }
        port = p;
        strict = strictFile.exists();
        checkedAt = now;
    }

    @Override
    public List<Proxy> select(URI uri) {
        if (uri == null) throw new IllegalArgumentException("uri == null");
        String host = uri.getHost();
        if (host == null || isLocal(host)) return direct(uri);
        refresh();
        int p = port > 0 ? port : strict ? DEAD_PORT : 0;
        if (p == 0) return direct(uri);
        return Collections.singletonList(new Proxy(Proxy.Type.SOCKS, new InetSocketAddress(loopback(), p)));
    }

    private List<Proxy> direct(URI uri) {
        if (fallback != null) {
            try {
                return fallback.select(uri);
            } catch (RuntimeException ignored) {
            }
        }
        return Collections.singletonList(Proxy.NO_PROXY);
    }

    @Override
    public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
        // Xray restarts are announced through xray.port; nothing to remember here.
    }

    private static InetAddress loopback() {
        try {
            return InetAddress.getByAddress("localhost", new byte[]{127, 0, 0, 1});
        } catch (Exception e) {
            return InetAddress.getLoopbackAddress();
        }
    }

    /** Loopback and private LAN literals stay direct (cast proxy, Device Connect, local servers). */
    static boolean isLocal(String host) {
        String h = host.toLowerCase(java.util.Locale.ROOT);
        if (h.startsWith("[")) h = h.substring(1, h.length() - 1);
        if (h.equals("localhost") || h.endsWith(".local") || h.equals("::1")) return true;
        if (h.startsWith("fe80:") || h.startsWith("fc") || h.startsWith("fd")) return h.contains(":");
        String[] o = h.split("\\.");
        if (o.length != 4) return false;
        int[] v = new int[4];
        for (int i = 0; i < 4; i++) {
            try {
                v[i] = Integer.parseInt(o[i]);
            } catch (NumberFormatException e) {
                return false;
            }
            if (v[i] < 0 || v[i] > 255) return false;
        }
        return v[0] == 127 || v[0] == 10 || (v[0] == 192 && v[1] == 168) || (v[0] == 172 && v[1] >= 16 && v[1] < 32)
                || (v[0] == 169 && v[1] == 254) || v[0] == 0;
    }
}
