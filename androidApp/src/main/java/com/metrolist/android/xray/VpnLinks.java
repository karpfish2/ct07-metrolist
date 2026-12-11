package com.metrolist.android.xray;

import android.net.Uri;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Ссылки серверов (vless/vmess/trojan/ss/hysteria2) → выход Xray (JSON outbound с тегом "proxy").
 * Поля сверены с infra/conf ядра v26.11.9: у всех протоколов плоская форма address/port/…,
 * allowInsecure ядро больше не принимает (вместо него pinnedPeerCertSha256 / verifyPeerCertByName).
 */
final class VpnLinks {
    private VpnLinks() {}

    /** Сервер в списке: исходная ссылка (или JSON-конфиг) и подпись. */
    static final class Server {
        String name, link, sub = "";

        Server(String name, String link) {
            this.name = name;
            this.link = link;
        }

        JSONObject toJson() throws JSONException {
            return new JSONObject().put("name", name).put("link", link).put("sub", sub);
        }

        static Server fromJson(JSONObject o) {
            Server s = new Server(o.optString("name"), o.optString("link"));
            s.sub = o.optString("sub");
            return s;
        }

        boolean isJson() {
            return link.startsWith("{");
        }

        /** «VLESS · reality» для подробностей и подписи в списке. */
        String summary() {
            if (isJson()) return "JSON-конфиг";
            try {
                JSONObject o = outbound(link);
                String proto = o.getString("protocol").toUpperCase(Locale.US);
                if (proto.equals("HYSTERIA")) proto = "Hysteria2";
                if (proto.equals("SHADOWSOCKS")) proto = "SS";
                JSONObject ss = o.optJSONObject("streamSettings");
                String sec = ss != null ? ss.optString("security", "none") : "none";
                String net = ss != null ? ss.optString("network", "tcp") : "tcp";
                StringBuilder b = new StringBuilder(proto);
                if (!net.equals("tcp") && !net.equals("raw") && !net.equals("hysteria")) b.append(" · ").append(net);
                if (!sec.equals("none")) b.append(" · ").append(sec);
                return b.toString();
            } catch (Exception e) {
                return "ошибка: " + e.getMessage();
            }
        }

        String address() {
            try {
                if (isJson()) return "";
                JSONObject s = outbound(link).getJSONObject("settings");
                return s.optString("address") + ":" + s.optInt("port");
            } catch (Exception e) {
                return "";
            }
        }

        /** security из streamSettings: «reality», «tls» или «none». */
        String security() {
            if (isJson()) return "none";
            try {
                JSONObject s = outbound(link).optJSONObject("streamSettings");
                return s != null ? s.optString("security", "none") : "none";
            } catch (Exception e) {
                return "none";
            }
        }
    }

    static boolean isLink(String s) {
        String l = s.toLowerCase(Locale.US);
        return l.startsWith("vless://") || l.startsWith("vmess://") || l.startsWith("trojan://")
                || l.startsWith("ss://") || l.startsWith("hysteria2://") || l.startsWith("hy2://");
    }

    static boolean isSubscription(String s) {
        String l = s.trim().toLowerCase(Locale.US);
        return (l.startsWith("https://") || l.startsWith("http://")) && !l.contains("\n")
                && !l.contains("t.me/") && !l.contains("telegram.me/") && !l.contains("telegram.dog/");
    }

    /** Текст (QR, буфер, ответ подписки) похож на VPN-конфиг или подписку. */
    static boolean looksLikeVpn(String text) {
        if (text == null) return false;
        String t = text.trim();
        if (t.isEmpty()) return false;
        return isSubscription(t) || !parseList(t).isEmpty();
    }

    /**
     * Текст (QR, ответ подписки) → серверы. Понимает ссылки по одной на строку, тот же список в base64
     * и JSON-конфиг Xray (объект с outbounds). Нераспознанные строки пропускаются.
     */
    static List<Server> parseList(String text) {
        List<Server> out = new ArrayList<>();
        String t = text.trim();
        if (t.startsWith("{")) {
            try {
                JSONObject o = new JSONObject(t);
                if (o.has("outbounds")) {
                    String name = o.optString("remarks", "JSON-конфиг");
                    out.add(new Server(name, o.toString()));
                }
            } catch (JSONException ignored) {
            }
            return out;
        }
        if (t.startsWith("[")) { // массив JSON-конфигов (так отдают некоторые панели)
            try {
                JSONArray a = new JSONArray(t);
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.optJSONObject(i);
                    if (o != null && o.has("outbounds")) out.add(new Server(o.optString("remarks", "JSON-конфиг " + (i + 1)), o.toString()));
                }
            } catch (JSONException ignored) {
            }
            return out;
        }
        if (!containsLink(t)) {
            String dec = b64(t.replaceAll("\\s", ""));
            if (dec != null && containsLink(dec)) t = dec.trim();
        }
        for (String line : t.split("[\\r\\n]+")) {
            line = line.trim();
            if (!isLink(line)) continue;
            try {
                outbound(line); // проверка, что разбирается
                out.add(new Server(name(line), line));
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    private static boolean containsLink(String t) {
        for (String line : t.split("[\\r\\n]+")) if (isLink(line.trim())) return true;
        return false;
    }

    /** base64 обычный и URL-safe, с паддингом и без; null — не base64 или не UTF-8 текст. */
    static String b64(String s) {
        try {
            String x = s.replace('-', '+').replace('_', '/');
            while (x.length() % 4 != 0) x += "=";
            byte[] b = Base64.decode(x, Base64.DEFAULT);
            String r = new String(b, "UTF-8");
            return r.indexOf('\uFFFD') >= 0 ? null : r;
        } catch (Exception e) {
            return null;
        }
    }

    private static String dec(String s) {
        try {
            return URLDecoder.decode(s.replace("+", "%2B"), "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    /** Имя из #фрагмента (или ps у vmess), иначе host:port. */
    static String name(String link) {
        try {
            if (link.toLowerCase(Locale.US).startsWith("vmess://")) {
                String js = b64(link.substring(8));
                if (js != null) {
                    JSONObject o = new JSONObject(js);
                    String ps = o.optString("ps");
                    if (!ps.isEmpty()) return ps;
                    return o.optString("add") + ":" + o.optString("port");
                }
            }
            int h = link.indexOf('#');
            if (h >= 0 && h < link.length() - 1) {
                String n = dec(link.substring(h + 1)).trim();
                if (!n.isEmpty()) return n;
            }
            Uri u = Uri.parse(link);
            return u.getHost() + ":" + u.getPort();
        } catch (Exception e) {
            return "Сервер";
        }
    }

    // ---------------- outbound ----------------

    static JSONObject outbound(String link) throws Exception {
        String l = link.toLowerCase(Locale.US);
        if (l.startsWith("vless://")) return vless(link);
        if (l.startsWith("vmess://")) return vmess(link);
        if (l.startsWith("trojan://")) return trojan(link);
        if (l.startsWith("ss://")) return shadowsocks(link);
        if (l.startsWith("hysteria2://") || l.startsWith("hy2://")) return hysteria2(link);
        throw new IllegalArgumentException("неизвестная ссылка");
    }

    /** Параметры query без разбора Uri (Uri.getQueryParameter портит «+» в ключах REALITY). */
    private static final class Q {
        final String user, host;
        final int port;
        final java.util.HashMap<String, String> p = new java.util.HashMap<>();

        Q(String link) {
            String s = link.substring(link.indexOf("://") + 3);
            int h = s.indexOf('#');
            if (h >= 0) s = s.substring(0, h);
            int q = s.indexOf('?');
            String query = q >= 0 ? s.substring(q + 1) : "";
            if (q >= 0) s = s.substring(0, q);
            if (s.endsWith("/")) s = s.substring(0, s.length() - 1);
            int at = s.lastIndexOf('@');
            user = at >= 0 ? dec(s.substring(0, at)) : "";
            String hp = at >= 0 ? s.substring(at + 1) : s;
            String hh;
            int pp;
            if (hp.startsWith("[")) { // IPv6
                int e = hp.indexOf(']');
                hh = hp.substring(1, e);
                pp = hp.length() > e + 2 ? Integer.parseInt(hp.substring(e + 2)) : 443;
            } else {
                int c = hp.lastIndexOf(':');
                hh = c >= 0 ? hp.substring(0, c) : hp;
                pp = c >= 0 ? Integer.parseInt(hp.substring(c + 1).replaceAll("[^0-9].*$", "")) : 443;
            }
            host = hh;
            port = pp;
            for (String kv : query.split("&")) {
                if (kv.isEmpty()) continue;
                int e = kv.indexOf('=');
                String k = e >= 0 ? kv.substring(0, e) : kv;
                String v = e >= 0 ? dec(kv.substring(e + 1)) : "";
                p.put(k, v);
            }
            if (host.isEmpty()) throw new IllegalArgumentException("нет адреса сервера");
        }

        String get(String k, String def) {
            String v = p.get(k);
            return v == null || v.isEmpty() ? def : v;
        }
    }

    private static JSONObject vless(String link) throws Exception {
        Q q = new Q(link);
        JSONObject s = new JSONObject()
                .put("address", q.host).put("port", q.port).put("id", q.user)
                .put("encryption", q.get("encryption", "none"));
        String flow = q.get("flow", "");
        if (!flow.isEmpty()) s.put("flow", flow);
        return new JSONObject().put("tag", "proxy").put("protocol", "vless").put("settings", s)
                .put("streamSettings", stream(q, q.get("type", "tcp"), q.get("security", "none")));
    }

    private static JSONObject trojan(String link) throws Exception {
        Q q = new Q(link);
        JSONObject s = new JSONObject().put("address", q.host).put("port", q.port).put("password", q.user);
        return new JSONObject().put("tag", "proxy").put("protocol", "trojan").put("settings", s)
                .put("streamSettings", stream(q, q.get("type", "tcp"), q.get("security", "tls")));
    }

    private static JSONObject hysteria2(String link) throws Exception {
        Q q = new Q(link);
        if (!q.get("obfs", "").isEmpty()) throw new IllegalArgumentException("obfs в Hysteria2 не поддерживается");
        JSONObject s = new JSONObject().put("version", 2).put("address", q.host).put("port", q.port);
        JSONObject ss = new JSONObject().put("network", "hysteria").put("security", "tls");
        JSONObject tls = tls(q, q.host);
        if (!tls.has("alpn")) tls.put("alpn", new JSONArray().put("h3"));
        ss.put("tlsSettings", tls);
        ss.put("hysteriaSettings", new JSONObject().put("version", 2).put("auth", q.user));
        return new JSONObject().put("tag", "proxy").put("protocol", "hysteria").put("settings", s)
                .put("streamSettings", ss);
    }

    private static JSONObject shadowsocks(String link) throws Exception {
        String body = link.substring(5);
        int h = body.indexOf('#');
        if (h >= 0) body = body.substring(0, h);
        int qm = body.indexOf('?');
        if (qm >= 0) body = body.substring(0, qm); // плагины (obfs-local и т. п.) Xray не умеет
        String method, pass, host;
        int port;
        int at = body.lastIndexOf('@');
        if (at < 0) { // старый формат: base64(method:pass@host:port)
            String d = b64(body);
            if (d == null) throw new IllegalArgumentException("плохая ss-ссылка");
            body = d;
            at = body.lastIndexOf('@');
            if (at < 0) throw new IllegalArgumentException("плохая ss-ссылка");
        }
        String user = body.substring(0, at);
        String d = user.contains(":") ? dec(user) : b64(user); // SIP002: userinfo в base64 или открыто (2022)
        if (d == null || !d.contains(":")) throw new IllegalArgumentException("плохая ss-ссылка");
        method = d.substring(0, d.indexOf(':'));
        pass = d.substring(d.indexOf(':') + 1);
        String hp = body.substring(at + 1).replaceAll("/$", "");
        if (hp.startsWith("[")) {
            int e = hp.indexOf(']');
            host = hp.substring(1, e);
            port = Integer.parseInt(hp.substring(e + 2));
        } else {
            int c = hp.lastIndexOf(':');
            host = hp.substring(0, c);
            port = Integer.parseInt(hp.substring(c + 1));
        }
        JSONObject s = new JSONObject().put("address", host).put("port", port)
                .put("method", method).put("password", pass);
        return new JSONObject().put("tag", "proxy").put("protocol", "shadowsocks").put("settings", s);
    }

    private static JSONObject vmess(String link) throws Exception {
        String js = b64(link.substring(8).trim());
        if (js == null) throw new IllegalArgumentException("плохая vmess-ссылка");
        JSONObject v = new JSONObject(js);
        String host = v.getString("add");
        int port = Integer.parseInt(v.optString("port", "443"));
        JSONObject s = new JSONObject().put("address", host).put("port", port).put("id", v.getString("id"))
                .put("security", v.optString("scy", "auto").isEmpty() ? "auto" : v.optString("scy", "auto"));
        // приводим к виду параметров vless-ссылки и строим тот же streamSettings
        StringBuilder fake = new StringBuilder("vless://x@").append(host.contains(":") ? "[" + host + "]" : host)
                .append(':').append(port).append('?');
        String net = v.optString("net", "tcp");
        String type = v.optString("type", "");
        String tls = v.optString("tls", "");
        append(fake, "type", net);
        append(fake, "security", tls.isEmpty() ? "none" : tls);
        append(fake, "host", v.optString("host"));
        append(fake, "path", v.optString("path"));
        append(fake, "sni", v.optString("sni"));
        append(fake, "alpn", v.optString("alpn"));
        append(fake, "fp", v.optString("fp"));
        if (net.equals("grpc")) {
            append(fake, "serviceName", v.optString("path"));
            append(fake, "mode", type.equals("multi") ? "multi" : "gun");
        } else if (net.equals("kcp")) {
            append(fake, "headerType", type);
            append(fake, "seed", v.optString("path"));
        } else if (net.equals("xhttp") || net.equals("splithttp")) {
            append(fake, "mode", type);
        } else {
            append(fake, "headerType", type);
        }
        Q q = new Q(fake.toString());
        return new JSONObject().put("tag", "proxy").put("protocol", "vmess").put("settings", s)
                .put("streamSettings", stream(q, net, q.get("security", "none")));
    }

    private static void append(StringBuilder b, String k, String v) {
        if (v == null || v.isEmpty()) return;
        try {
            b.append(k).append('=').append(java.net.URLEncoder.encode(v, "UTF-8")).append('&');
        } catch (Exception ignored) {
        }
    }

    private static JSONArray list(String csv) {
        JSONArray a = new JSONArray();
        for (String x : csv.split(",")) if (!x.trim().isEmpty()) a.put(x.trim());
        return a;
    }

    private static JSONObject tls(Q q, String defSni) throws JSONException {
        JSONObject t = new JSONObject();
        String sni = q.get("sni", q.get("peer", q.get("host", defSni)));
        t.put("serverName", sni);
        t.put("fingerprint", q.get("fp", "chrome"));
        String alpn = q.get("alpn", "");
        if (!alpn.isEmpty()) t.put("alpn", list(alpn));
        String pcs = q.get("pcs", "");
        if (!pcs.isEmpty()) t.put("pinnedPeerCertSha256", pcs);
        String vcn = q.get("vcn", "");
        if (!vcn.isEmpty()) t.put("verifyPeerCertByName", vcn);
        String ech = q.get("ech", "");
        if (!ech.isEmpty()) t.put("echConfigList", ech);
        return t;
    }

    private static JSONObject stream(Q q, String type, String security) throws JSONException {
        JSONObject ss = new JSONObject();
        type = type.toLowerCase(Locale.US);
        if (type.equals("splithttp")) type = "xhttp";
        if (type.equals("h2") || type.equals("http")) type = "xhttp"; // h2 из ядра убран, ближайшая замена
        ss.put("network", type);
        ss.put("security", security);
        String host = q.get("host", "");
        String path = q.get("path", "");
        switch (type) {
            case "ws": {
                JSONObject w = new JSONObject();
                if (!path.isEmpty()) w.put("path", path);
                if (!host.isEmpty()) w.put("host", host);
                ss.put("wsSettings", w);
                break;
            }
            case "httpupgrade": {
                JSONObject w = new JSONObject();
                if (!path.isEmpty()) w.put("path", path);
                if (!host.isEmpty()) w.put("host", host);
                ss.put("httpupgradeSettings", w);
                break;
            }
            case "grpc": {
                JSONObject g = new JSONObject().put("serviceName", q.get("serviceName", path));
                if (q.get("mode", "").equals("multi")) g.put("multiMode", true);
                String auth = q.get("authority", "");
                if (!auth.isEmpty()) g.put("authority", auth);
                ss.put("grpcSettings", g);
                break;
            }
            case "xhttp": {
                JSONObject x = new JSONObject();
                if (!path.isEmpty()) x.put("path", path);
                if (!host.isEmpty()) x.put("host", host);
                String mode = q.get("mode", "");
                if (!mode.isEmpty()) x.put("mode", mode);
                String extra = q.get("extra", "");
                if (!extra.isEmpty()) {
                    try {
                        x.put("extra", new JSONObject(extra));
                    } catch (JSONException ignored) {
                    }
                }
                ss.put("xhttpSettings", x);
                break;
            }
            case "kcp": {
                JSONObject k = new JSONObject();
                String ht = q.get("headerType", "");
                if (!ht.isEmpty() && !ht.equals("none")) k.put("header", new JSONObject().put("type", ht));
                String seed = q.get("seed", "");
                if (!seed.isEmpty()) k.put("seed", seed);
                ss.put("kcpSettings", k);
                break;
            }
            default: { // tcp/raw
                if (q.get("headerType", "").equals("http")) {
                    JSONObject req = new JSONObject();
                    if (!path.isEmpty()) req.put("path", list(path));
                    if (!host.isEmpty()) req.put("headers", new JSONObject().put("Host", list(host)));
                    ss.put("rawSettings", new JSONObject().put("header",
                            new JSONObject().put("type", "http").put("request", req)));
                }
            }
        }
        if (security.equals("tls")) {
            ss.put("tlsSettings", tls(q, host.isEmpty() ? q.host : host));
        } else if (security.equals("reality")) {
            JSONObject r = new JSONObject()
                    .put("serverName", q.get("sni", ""))
                    .put("fingerprint", q.get("fp", "chrome"))
                    .put("password", q.get("pbk", q.get("password", "")));
            String sid = q.get("sid", "");
            if (!sid.isEmpty()) r.put("shortId", sid);
            String spx = q.get("spx", "");
            if (!spx.isEmpty()) r.put("spiderX", spx);
            String pqv = q.get("pqv", "");
            if (!pqv.isEmpty()) r.put("mldsa65Verify", pqv);
            ss.put("realitySettings", r);
        }
        return ss;
    }
}
