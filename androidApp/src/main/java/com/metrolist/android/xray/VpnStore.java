package com.metrolist.android.xray;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Список VPN-серверов (filesDir/vpn_servers.json) и флаг автоподключения. Пишет только основной процесс. */
final class VpnStore {
    /** Индекс выбранного сервера в servers. */
    int current;
    /** Включён ли встроенный Xray-прокси (сохраняется между запусками). */
    boolean enabled;
    /** Only through Xray: no direct connections while the proxy is down. */
    boolean strict;
    final List<VpnLinks.Server> servers = new ArrayList<>();
    /** Ссылки подписок. */
    final List<String> subs = new ArrayList<>();

    private final SharedPreferences p;
    private final File file;

    VpnStore(Context c) {
        p = c.getSharedPreferences("metrolist_xray", Context.MODE_PRIVATE);
        enabled = p.getBoolean("enabled", false);
        strict = p.getBoolean("strict", false);
        file = new File(c.getFilesDir(), "vpn_servers.json");
        load();
    }

    private static int clamp(int v, int n) {
        return Math.max(0, Math.min(n - 1, v));
    }

    void setEnabled(boolean on) {
        enabled = on;
        p.edit().putBoolean("enabled", on).apply();
    }

    void setStrict(boolean on) {
        strict = on;
        p.edit().putBoolean("strict", on).apply();
    }

    private void load() {
        servers.clear();
        subs.clear();
        try {
            JSONObject o = new JSONObject(read(new FileInputStream(file)));
            JSONArray a = o.getJSONArray("servers");
            for (int i = 0; i < a.length(); i++) servers.add(VpnLinks.Server.fromJson(a.getJSONObject(i)));
            JSONArray s = o.optJSONArray("subs");
            if (s != null) for (int i = 0; i < s.length(); i++) subs.add(s.getString(i));
            current = o.optInt("current", 0);
        } catch (Exception ignored) {
            current = 0;
        }
        current = servers.isEmpty() ? 0 : clamp(current, servers.size());
    }

    void saveServers() {
        try {
            JSONArray a = new JSONArray();
            for (VpnLinks.Server s : servers) a.put(s.toJson());
            JSONArray su = new JSONArray();
            for (String s : subs) su.put(s);
            JSONObject o = new JSONObject().put("servers", a).put("subs", su).put("current", current);
            File tmp = new File(file.getPath() + ".tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            out.write(o.toString().getBytes("UTF-8"));
            out.getFD().sync();
            out.close();
            tmp.renameTo(file);
        } catch (Exception ignored) {
        }
    }

    VpnLinks.Server currentServer() {
        return servers.isEmpty() ? null : servers.get(clamp(current, servers.size()));
    }

    /**
     * Добавить серверы (дубликаты по ссылке пропускаются). sub — подписка, из которой они пришли:
     * её старые серверы заменяются новыми. Возвращает число новых; выбранным становится первый добавленный.
     */
    int add(List<VpnLinks.Server> list, String sub) {
        VpnLinks.Server cur = currentServer();
        if (sub != null) {
            if (!subs.contains(sub)) subs.add(sub);
            for (int i = servers.size() - 1; i >= 0; i--) {
                if (sub.equals(servers.get(i).sub)) servers.remove(i);
            }
        }
        int added = 0, first = -1;
        for (VpnLinks.Server s : list) {
            if (indexOf(s.link) >= 0) continue;
            if (sub != null) s.sub = sub;
            servers.add(s);
            if (first < 0) first = servers.size() - 1;
            added++;
        }
        int keep = cur != null ? indexOf(cur.link) : -1;
        current = keep >= 0 && sub != null ? keep : first >= 0 ? first : Math.max(0, keep);
        current = servers.isEmpty() ? 0 : clamp(current, servers.size());
        saveServers();
        return added;
    }

    int indexOf(String link) {
        for (int i = 0; i < servers.size(); i++) if (servers.get(i).link.equals(link)) return i;
        return -1;
    }

    void remove(int i) {
        VpnLinks.Server s = servers.remove(i);
        if (!s.sub.isEmpty()) {
            boolean left = false;
            for (VpnLinks.Server o : servers) if (s.sub.equals(o.sub)) left = true;
            if (!left) subs.remove(s.sub);
        }
        if (current > i || current >= servers.size()) current = Math.max(0, current - 1);
        saveServers();
    }

    static String read(InputStream in) throws Exception {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int r;
            while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
            return out.toString("UTF-8");
        } finally {
            in.close();
        }
    }

    // ---------------- форматирование ----------------

    static String bytes(long b) {
        if (b < 1024) return b + " Б";
        String[] u = {"КБ", "МБ", "ГБ"};
        double v = b / 1024.0;
        int k = 0;
        while (v >= 1024 && k < u.length - 1) { v /= 1024; k++; }
        if (v >= 100 || k == 0) return Math.round(v) + " " + u[k];
        return String.format(Locale.US, "%.1f", v).replace('.', ',') + " " + u[k];
    }

    static String duration(long ms) {
        long s = Math.max(0, ms / 1000);
        if (s < 3600) return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
        return String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60);
    }
}
