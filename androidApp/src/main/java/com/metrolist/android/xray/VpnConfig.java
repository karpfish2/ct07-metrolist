package com.metrolist.android.xray;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Полный конфиг Xray для выбранного сервера: локальный SOCKS5-вход (127.0.0.1:port, без TUN),
 * всё через выход proxy, кроме частных сетей (без geo-файлов: экономия ОЗУ).
 */
final class VpnConfig {
    static final int DEFAULT_PORT = 10808;

    private static final String[] PRIVATE = {
            "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "100.64.0.0/10",
            "127.0.0.0/8", "224.0.0.0/4", "255.255.255.255/32", "fc00::/7", "fe80::/10", "ff00::/8",
    };

    private VpnConfig() {}

    static String build(VpnLinks.Server s, int port, String logPath) throws Exception {
        JSONObject c;
        if (s.isJson()) {
            c = new JSONObject(s.link);
            JSONArray outs = c.getJSONArray("outbounds");
            ensureProxyTag(c, outs);
            ensureOut(outs, "direct", "freedom");
            ensureOut(outs, "block", "blackhole");
            JSONObject routing = c.optJSONObject("routing");
            if (routing == null) c.put("routing", routing = new JSONObject());
            JSONArray rules = routing.optJSONArray("rules");
            JSONArray nr = new JSONArray();
            nr.put(privateRule());
            if (rules != null) for (int i = 0; i < rules.length(); i++) nr.put(rules.get(i));
            routing.put("rules", nr);
        } else {
            c = new JSONObject();
            JSONArray outs = new JSONArray();
            outs.put(VpnLinks.outbound(s.link)); // первый выход — по умолчанию ("proxy")
            outs.put(new JSONObject().put("tag", "direct").put("protocol", "freedom"));
            outs.put(new JSONObject().put("tag", "block").put("protocol", "blackhole"));
            c.put("outbounds", outs);
            c.put("routing", new JSONObject().put("domainStrategy", "AsIs")
                    .put("rules", new JSONArray().put(privateRule())));
        }
        c.put("log", new JSONObject().put("loglevel", "warning").put("error", logPath).put("access", "none"));
        c.put("inbounds", new JSONArray().put(new JSONObject()
                .put("tag", "socks-in")
                .put("listen", "127.0.0.1")
                .put("port", port)
                .put("protocol", "socks")
                .put("settings", new JSONObject().put("auth", "noauth").put("udp", false))));
        c.put("stats", new JSONObject());
        JSONObject policy = c.optJSONObject("policy");
        if (policy == null) c.put("policy", policy = new JSONObject());
        JSONObject levels = policy.optJSONObject("levels");
        if (levels == null) policy.put("levels", levels = new JSONObject());
        JSONObject l0 = levels.optJSONObject("0");
        if (l0 == null) levels.put("0", l0 = new JSONObject());
        if (!l0.has("bufferSize")) l0.put("bufferSize", 4); // КБ на соединение: 512 МБ ОЗУ
        policy.put("system", new JSONObject().put("statsOutboundUplink", true).put("statsOutboundDownlink", true));
        c.remove("api");
        c.remove("observatory");
        c.remove("burstObservatory");
        return c.toString();
    }

    private static JSONObject privateRule() throws JSONException {
        JSONArray ip = new JSONArray();
        for (String p : PRIVATE) ip.put(p);
        return new JSONObject().put("ip", ip).put("outboundTag", "direct");
    }

    private static void ensureOut(JSONArray outs, String tag, String proto) throws JSONException {
        for (int i = 0; i < outs.length(); i++) {
            if (tag.equals(outs.getJSONObject(i).optString("tag"))) return;
        }
        outs.put(new JSONObject().put("tag", tag).put("protocol", proto));
    }

    /** Счётчики трафика смотрят выход "proxy": если такого тега нет, им становится первый выход. */
    private static void ensureProxyTag(JSONObject c, JSONArray outs) throws JSONException {
        for (int i = 0; i < outs.length(); i++) {
            if ("proxy".equals(outs.getJSONObject(i).optString("tag"))) return;
        }
        if (outs.length() == 0) throw new IllegalArgumentException("в конфиге нет outbounds");
        JSONObject first = outs.getJSONObject(0);
        String old = first.optString("tag");
        first.put("tag", "proxy");
        JSONObject routing = c.optJSONObject("routing");
        JSONArray rules = routing != null ? routing.optJSONArray("rules") : null;
        if (old.isEmpty() || rules == null) return;
        for (int i = 0; i < rules.length(); i++) {
            JSONObject r = rules.optJSONObject(i);
            if (r != null && old.equals(r.optString("outboundTag"))) r.put("outboundTag", "proxy");
        }
    }
}
