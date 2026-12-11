package com.metrolist.android.xray;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.provider.Settings;

/**
 * «Режим мыши» прошивки CT07: курсор вместо D-pad для пакетов из Settings.Global
 * "mouse_support_list", куда прошивка сама дописывает каждое установленное/обновлённое приложение.
 * Вычеркиваем себя (нужен WRITE_SECURE_SETTINGS, выдаётся через adb — см. install.sh).
 */
public final class MouseMode {
    static final String KEY = "mouse_support_list";
    static final Uri URI = Settings.Global.getUriFor(KEY);

    private MouseMode() {}

    /** Курсор на время входа в аккаунт: веб-формы Google не ходят по D-pad. */
    public static boolean addSelf(Context ctx) {
        try {
            ContentResolver cr = ctx.getContentResolver();
            String self = ctx.getPackageName();
            String v = Settings.Global.getString(cr, KEY);
            if (v == null) v = "";
            for (String p : v.split(",")) if (p.trim().equals(self)) return true;
            Settings.Global.putString(cr, KEY, (v.isEmpty() || v.endsWith(",") ? v : v + ",") + self + ",");
            return true;
        } catch (Exception e) {
            return false; // нет разрешения
        }
    }

    public static boolean removeSelf(Context ctx) {
        try {
            ContentResolver cr = ctx.getContentResolver();
            String self = ctx.getPackageName();
            String v = Settings.Global.getString(cr, KEY);
            if (v == null) return false;
            StringBuilder sb = new StringBuilder();
            boolean found = false;
            for (String p : v.split(",")) {
                if (p.trim().equals(self)) { found = true; continue; }
                if (!p.isEmpty()) sb.append(p).append(',');
            }
            if (found) Settings.Global.putString(cr, KEY, sb.toString());
            return found;
        } catch (Exception e) {
            return false; // нет разрешения
        }
    }
}
