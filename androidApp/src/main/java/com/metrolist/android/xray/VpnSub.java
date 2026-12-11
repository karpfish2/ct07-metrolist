package com.metrolist.android.xray;

import android.content.Context;

import com.metrolist.android.R;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.Enumeration;
import java.util.List;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/**
 * Загрузка подписки. В хранилище прошивки (2016 г.) нет ISRG Root X1 и других новых корней,
 * поэтому доверяем системным корням + res/raw/roots.pem.
 */
final class VpnSub {
    private static SSLContext ctx;

    private VpnSub() {}

    /** Скачать и разобрать (не в главном потоке). Бросает исключение с понятным текстом. */
    static List<VpnLinks.Server> fetch(Context c, String url) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        if (con instanceof HttpsURLConnection) {
            ((HttpsURLConnection) con).setSSLSocketFactory(ssl(c).getSocketFactory());
        }
        con.setConnectTimeout(15000);
        con.setReadTimeout(20000);
        // панели (Marzban, Remnawave, 3x-ui) по User-Agent v2rayNG отдают список ссылок в base64
        con.setRequestProperty("User-Agent", "v2rayNG/1.10.0");
        con.setRequestProperty("Accept", "*/*");
        int code = con.getResponseCode();
        if (code != 200) throw new Exception("сервер ответил " + code);
        String body = VpnStore.read(con.getInputStream());
        con.disconnect();
        List<VpnLinks.Server> list = VpnLinks.parseList(body);
        if (list.isEmpty()) throw new Exception("в подписке нет серверов");
        return list;
    }

    private static synchronized SSLContext ssl(Context c) throws Exception {
        if (ctx != null) return ctx;
        KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
        ks.load(null, null);
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        String pem = VpnStore.read(c.getResources().openRawResource(R.raw.xray_roots));
        int n = 0, at = 0;
        while (true) {
            int b = pem.indexOf("-----BEGIN CERTIFICATE-----", at);
            if (b < 0) break;
            int e = pem.indexOf("-----END CERTIFICATE-----", b);
            if (e < 0) break;
            e += "-----END CERTIFICATE-----".length();
            at = e;
            try {
                InputStream in = new ByteArrayInputStream(pem.substring(b, e).getBytes("US-ASCII"));
                ks.setCertificateEntry("extra" + (n++), cf.generateCertificate(in));
            } catch (Exception ignored) {
                // алгоритм, которого нет в Android 6
            }
        }
        try {
            KeyStore sys = KeyStore.getInstance("AndroidCAStore");
            sys.load(null, null);
            for (Enumeration<String> en = sys.aliases(); en.hasMoreElements(); ) {
                String a = en.nextElement();
                Certificate cert = sys.getCertificate(a);
                if (cert != null) ks.setCertificateEntry(a, cert);
            }
        } catch (Exception ignored) {
        }
        TrustManagerFactory f = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        f.init(ks);
        X509TrustManager tm = null;
        for (TrustManager t : f.getTrustManagers()) if (t instanceof X509TrustManager) tm = (X509TrustManager) t;
        SSLContext s = SSLContext.getInstance("TLS");
        s.init(null, new TrustManager[]{tm}, null);
        return ctx = s;
    }
}
