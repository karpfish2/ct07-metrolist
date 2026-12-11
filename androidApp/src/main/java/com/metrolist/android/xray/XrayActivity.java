package com.metrolist.android.xray;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Toast;

import com.metrolist.android.R;
import com.metrolist.android.key.ThemeColors;

import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Xray settings for keypad phones: one custom View, D-pad + OK + soft keys.
 * Rows: on/off, "only through Xray", QR, paste, refresh subscriptions, test, log, then the servers.
 */
public final class XrayActivity extends Activity implements XrayManager.Listener {
    private static final int REQ_SCAN = 1;
    private static final int R_TOGGLE = 0, R_STRICT = 1, R_SCAN = 2, R_PASTE = 3, R_SUBS = 4, R_TEST = 5, R_LOG = 6;
    private static final int ACTIONS = 7;

    private XrayManager xm;
    private ListView view;
    private final Handler h = new Handler();
    private int sel;
    private boolean confirmDelete;
    private boolean logMode;
    private final List<String> logLines = new ArrayList<>();
    private int logTop;
    private int downCode = -1;
    private boolean longFired;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (xm.isOn()) xm.query();
            h.postDelayed(this, 2000);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        xm = XrayManager.get(this);
        view = new ListView(this);
        setContentView(view);
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    /**
     * Only ACTION_VIEW server links are accepted from outside. Nothing is imported or enabled
     * automatically: protocol, address and security are shown for confirmation first.
     * Subscriptions, text/file extras and unknown actions are ignored; clipboard/QR imports
     * call {@link #addText(String)} directly from this app's own UI.
     */
    private void handleIntent(Intent i) {
        if (i == null || !Intent.ACTION_VIEW.equals(i.getAction())) return;
        String caller = getCallingPackage();
        boolean external = caller == null || !caller.equals(getPackageName());
        if (external && (i.hasExtra("text") || i.hasExtra(Intent.EXTRA_TEXT)
                || i.hasExtra("file") || i.hasExtra(Intent.EXTRA_STREAM))) return;
        Uri data = i.getData();
        if (data == null) return;
        if (!isServerScheme(data.getScheme())) {
            if (external) toast(R.string.xray_intent_unsupported);
            return;
        }
        List<VpnLinks.Server> list = VpnLinks.parseList(data.toString());
        if (list.size() != 1) {
            toast(R.string.xray_not_a_link);
            return;
        }
        confirmAdd(list.get(0));
    }

    private static boolean isServerScheme(String scheme) {
        return scheme != null
                && (scheme.equalsIgnoreCase("vless") || scheme.equalsIgnoreCase("vmess")
                || scheme.equalsIgnoreCase("trojan") || scheme.equalsIgnoreCase("ss")
                || scheme.equalsIgnoreCase("hysteria2") || scheme.equalsIgnoreCase("hy2"));
    }

    private void confirmAdd(final VpnLinks.Server server) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.xray_add_confirm_title)
                .setMessage(getString(R.string.xray_add_confirm_message,
                        server.summary(), server.address(), server.security()))
                .setPositiveButton(R.string.xray_add, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        importServer(server);
                    }
                })
                .setNegativeButton(R.string.xray_cancel, null)
                .show();
    }

    /** Add a server opened by another app; never switch or start a running proxy. */
    private void importServer(VpnLinks.Server server) {
        VpnLinks.Server current = xm.store.currentServer();
        List<VpnLinks.Server> one = new ArrayList<>();
        one.add(server);
        int added = xm.store.add(one, null);
        if (added > 0 && current != null && xm.isEnabled()) {
            int keep = xm.store.indexOf(current.link);
            if (keep >= 0) {
                xm.store.current = keep;
                xm.store.saveServers();
            }
        }
        sel = ACTIONS + xm.store.current;
        Toast.makeText(this, getString(R.string.xray_added, added), Toast.LENGTH_SHORT).show();
        view.invalidate();
    }

    @Override
    protected void onResume() {
        super.onResume();
        xm.addListener(this);
        xm.query();
        h.post(tick);
        view.invalidate();
    }

    @Override
    protected void onPause() {
        super.onPause();
        xm.removeListener(this);
        h.removeCallbacks(tick);
    }

    @Override
    public void onXrayState() {
        view.invalidate();
    }

    private int rowCount() {
        return ACTIONS + xm.store.servers.size();
    }

    // ---------------- actions ----------------

    private void activate(int row) {
        confirmDelete = false;
        switch (row) {
            case R_TOGGLE:
                if (xm.isEnabled()) {
                    xm.stopUser();
                } else if (xm.store.currentServer() == null) {
                    toast(R.string.xray_no_servers);
                } else {
                    xm.startCurrent();
                }
                break;
            case R_STRICT:
                xm.setStrict(!xm.store.strict);
                break;
            case R_SCAN:
                Intent si = new Intent(this, ScanActivity.class)
                        .putExtra("hint", getString(R.string.xray_scan_hint))
                        .putExtra("torch", getString(R.string.xray_scan_torch))
                        .putExtra("focus", getString(R.string.xray_scan_focus))
                        .putExtra("cancel", getString(R.string.xray_cancel))
                        .putExtra("nocam", getString(R.string.xray_scan_no_camera));
                startActivityForResult(si, REQ_SCAN);
                break;
            case R_PASTE:
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                ClipData clip = cm != null ? cm.getPrimaryClip() : null;
                CharSequence t = clip != null && clip.getItemCount() > 0 ? clip.getItemAt(0).coerceToText(this) : null;
                if (t == null || t.toString().trim().isEmpty()) toast(R.string.xray_clipboard_empty);
                else addText(t.toString());
                break;
            case R_SUBS:
                refreshSubs();
                break;
            case R_TEST:
                if (xm.isOn()) xm.test();
                else toast(R.string.xray_state_off);
                break;
            case R_LOG:
                openLog();
                break;
            default:
                int i = row - ACTIONS;
                if (i < 0 || i >= xm.store.servers.size()) return;
                xm.store.current = i;
                xm.store.saveServers();
                xm.startCurrent();
                break;
        }
        view.invalidate();
    }

    private void addText(final String text) {
        final String s = text.trim();
        if (VpnLinks.isSubscription(s)) {
            fetchSub(s, true);
            return;
        }
        List<VpnLinks.Server> list = VpnLinks.parseList(s);
        if (list.isEmpty()) {
            toast(R.string.xray_not_a_link);
            return;
        }
        int added = xm.store.add(list, null);
        Toast.makeText(this, getString(R.string.xray_added, added), Toast.LENGTH_SHORT).show();
        if (added > 0) {
            sel = ACTIONS + xm.store.current;
            xm.startCurrent();
        }
        view.invalidate();
    }

    private void fetchSub(final String url, final boolean start) {
        toast(R.string.xray_loading);
        new Thread(new Runnable() {
            @Override
            public void run() {
                List<VpnLinks.Server> l = null;
                String err = null;
                try {
                    l = VpnSub.fetch(XrayActivity.this, url);
                } catch (Exception e) {
                    err = e.getMessage() == null ? e.toString() : e.getMessage();
                }
                final List<VpnLinks.Server> list = l;
                final String error = err;
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        if (list == null) {
                            Toast.makeText(XrayActivity.this, getString(R.string.xray_error, error), Toast.LENGTH_LONG).show();
                            return;
                        }
                        int added = xm.store.add(list, url);
                        Toast.makeText(XrayActivity.this, getString(R.string.xray_added, added), Toast.LENGTH_SHORT).show();
                        if (start && !xm.isEnabled()) xm.startCurrent();
                        view.invalidate();
                    }
                });
            }
        }, "xray-sub").start();
    }

    private void refreshSubs() {
        if (xm.store.subs.isEmpty()) {
            toast(R.string.xray_no_subs);
            return;
        }
        for (String s : new ArrayList<>(xm.store.subs)) fetchSub(s, false);
    }

    private void deleteSelected() {
        int i = sel - ACTIONS;
        if (i < 0 || i >= xm.store.servers.size()) return;
        boolean wasCurrent = i == xm.store.current;
        xm.store.remove(i);
        if (wasCurrent && xm.isEnabled()) {
            if (xm.store.currentServer() != null) xm.startCurrent();
            else xm.stopUser();
        }
        sel = Math.min(sel, rowCount() - 1);
        view.invalidate();
    }

    private void openLog() {
        logLines.clear();
        File f = new File(getFilesDir(), "xray.log");
        try {
            String s = VpnStore.read(new FileInputStream(f));
            for (String line : s.split("\n")) if (!line.trim().isEmpty()) logLines.add(line);
        } catch (Exception ignored) {
        }
        if (logLines.isEmpty()) logLines.add(getString(R.string.xray_log_empty));
        logTop = Math.max(0, logLines.size() - 6);
        logMode = true;
        view.invalidate();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req == REQ_SCAN && res == RESULT_OK && data != null) {
            String t = data.getStringExtra("text");
            if (t != null) addText(t);
        }
    }

    private void toast(int res) {
        Toast.makeText(this, res, Toast.LENGTH_SHORT).show();
    }

    // ---------------- keys ----------------

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (e.getRepeatCount() == 0) {
            downCode = code;
            longFired = false;
        }
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
                move(-1);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                move(1);
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_STAR:
                move(logMode ? -5 : -ACTIONS);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_POUND:
                move(logMode ? 5 : ACTIONS);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                e.startTracking();
                return true;
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_SOFT_RIGHT:
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SOFT_LEFT:
            case KeyEvent.KEYCODE_CALL:
                return true;
        }
        return super.onKeyDown(code, e);
    }

    @Override
    public boolean onKeyLongPress(int code, KeyEvent e) {
        if ((code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) && !logMode && sel >= ACTIONS) {
            longFired = true;
            confirmDelete = true;
            view.invalidate();
            return true;
        }
        return super.onKeyLongPress(code, e);
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent e) {
        boolean act = code == downCode && !e.isCanceled();
        if (code == downCode) downCode = -1;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (act && !longFired) {
                    if (logMode) {
                        logMode = false;
                        view.invalidate();
                    } else if (confirmDelete) {
                        confirmDelete = false;
                        deleteSelected();
                    } else {
                        activate(sel);
                    }
                }
                return true;
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SOFT_LEFT:
                if (act && !logMode && sel >= ACTIONS) {
                    confirmDelete = !confirmDelete;
                    view.invalidate();
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_SOFT_RIGHT:
                if (act) {
                    if (logMode) logMode = false;
                    else if (confirmDelete) confirmDelete = false;
                    else finish();
                    view.invalidate();
                }
                return true;
            case KeyEvent.KEYCODE_CALL:
                return true;
        }
        return super.onKeyUp(code, e);
    }

    private void move(int d) {
        if (logMode) {
            logTop = Math.max(0, Math.min(Math.max(0, logLines.size() - 1), logTop + d));
        } else {
            confirmDelete = false;
            int n = rowCount();
            if (Math.abs(d) == 1) sel = (sel + d + n) % n;
            else sel = Math.max(0, Math.min(n - 1, sel + d));
        }
        view.invalidate();
    }

    // ---------------- drawing ----------------

    private String statusText() {
        switch (xm.state) {
            case XrayService.CONNECTING:
                return getString(R.string.xray_state_connecting);
            case XrayService.ON: {
                String s = getString(R.string.xray_state_on, xm.name);
                if (xm.delayMs == Long.MIN_VALUE + 1) s += " · " + getString(R.string.xray_testing);
                else if (xm.delayMs != Long.MIN_VALUE && xm.delayMs < 0) s += " · " + getString(R.string.xray_no_answer);
                else if (xm.delayMs >= 0) s += " · " + xm.delayMs + " ms";
                return s;
            }
            default:
                if (xm.error != null) return getString(R.string.xray_error, xm.error);
                return getString(xm.isEnabled() ? R.string.xray_state_connecting : R.string.xray_state_off);
        }
    }

    private String trafficText() {
        if (!xm.isOn()) return null;
        long t = xm.since > 0 ? SystemClock.elapsedRealtime() - xm.since : 0;
        return "↑ " + VpnStore.bytes(xm.up) + "  ↓ " + VpnStore.bytes(xm.down) + "  " + VpnStore.duration(t);
    }

    private final class ListView extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF r = new RectF();
        final float d, sp;
        // same palette as the Key* apps: Settings.Global keyapps_accent, dark
        final ThemeColors t = ThemeColors.from(ThemeColors.SEEDS[ThemeColors.defaultSeed(getContext(), 1)], true);
        final int BG = t.surface, SURFACE = t.surfaceContainer, SEL = t.primaryContainer, PRIMARY = t.primary,
                ON_SURFACE = t.onSurface, VARIANT = t.onSurfaceVariant, ERROR = 0xFFFFB4AB, GOOD = 0xFF9BD59B;

        ListView(Context c) {
            super(c);
            d = c.getResources().getDisplayMetrics().density;
            sp = c.getResources().getDisplayMetrics().scaledDensity;
            setFocusable(false);
        }

        private String fit(String s, float w) {
            if (s == null) return "";
            if (p.measureText(s) <= w) return s;
            int n = p.breakText(s, true, w - p.measureText("…"), null);
            return s.substring(0, Math.max(0, n)) + "…";
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), hgt = getHeight();
            c.drawColor(BG);
            float pad = 8 * d;
            p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            // header
            p.setTextSize(18 * sp);
            p.setColor(ON_SURFACE);
            float y = pad + 18 * sp;
            c.drawText("Xray", pad, y, p);
            p.setTypeface(Typeface.DEFAULT);
            p.setTextSize(13 * sp);
            p.setColor(xm.isOn() ? GOOD : xm.error != null ? ERROR : VARIANT);
            y += 17 * sp;
            c.drawText(fit(statusText(), w - 2 * pad), pad, y, p);
            String tr = trafficText();
            if (tr != null) {
                p.setColor(VARIANT);
                y += 16 * sp;
                c.drawText(fit(tr, w - 2 * pad), pad, y, p);
            }
            float top = y + 8 * d;
            float softH = 15 * sp * 1.9f;
            float bottom = hgt - softH;

            if (logMode) drawLog(c, w, top, bottom, pad);
            else drawRows(c, w, top, bottom, pad);

            // soft-key bar
            p.setColor(SURFACE);
            c.drawRect(0, bottom, w, hgt, p);
            p.setTextSize(15 * sp);
            float base = hgt - softH / 2 + 5 * sp;
            String left = !logMode && sel >= ACTIONS ? getString(R.string.xray_delete) : "";
            String center = logMode ? getString(R.string.xray_close) : confirmDelete ? getString(R.string.xray_confirm)
                    : getString(R.string.xray_ok);
            String right = getString(R.string.xray_back);
            p.setColor(ON_SURFACE);
            c.drawText(left, pad, base, p);
            c.drawText(right, w - pad - p.measureText(right), base, p);
            p.setColor(confirmDelete ? ERROR : PRIMARY);
            c.drawText(center, (w - p.measureText(center)) / 2, base, p);
        }

        private void drawRows(Canvas c, int w, float top, float bottom, float pad) {
            float rowH = 15 * sp + 13 * sp + 12 * d;
            int n = rowCount();
            int visible = Math.max(1, (int) ((bottom - top) / rowH));
            int first = Math.max(0, Math.min(sel - visible / 2, n - visible));
            c.save();
            c.clipRect(0, top, w, bottom);
            for (int i = first; i < n && i < first + visible + 1; i++) {
                float y0 = top + (i - first) * rowH;
                if (i == sel) {
                    p.setColor(confirmDelete ? 0xFF5C2B29 : SEL);
                    r.set(4 * d, y0 + 1 * d, w - 4 * d, y0 + rowH - 1 * d);
                    c.drawRoundRect(r, 10 * d, 10 * d, p);
                }
                String title, sub;
                int subColor = VARIANT;
                if (i < ACTIONS) {
                    title = actionTitle(i);
                    sub = actionSub(i);
                    if (i == R_TOGGLE && xm.isOn()) subColor = GOOD;
                } else {
                    VpnLinks.Server s = xm.store.servers.get(i - ACTIONS);
                    boolean cur = i - ACTIONS == xm.store.current;
                    title = (cur ? "● " : "") + s.name;
                    sub = confirmDelete && i == sel ? getString(R.string.xray_delete_confirm) : s.summary();
                    if (confirmDelete && i == sel) subColor = ERROR;
                }
                p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                p.setTextSize(15 * sp);
                p.setColor(ON_SURFACE);
                c.drawText(fit(title, w - 2 * pad - 4 * d), pad + 2 * d, y0 + 6 * d + 15 * sp, p);
                p.setTypeface(Typeface.DEFAULT);
                p.setTextSize(13 * sp);
                p.setColor(subColor);
                c.drawText(fit(sub, w - 2 * pad - 4 * d), pad + 2 * d, y0 + 8 * d + 15 * sp + 13 * sp, p);
                if (i == ACTIONS - 1 && !xm.store.servers.isEmpty()) {
                    p.setColor(SURFACE);
                    c.drawRect(pad, y0 + rowH - 1 * d, w - pad, y0 + rowH, p);
                }
            }
            c.restore();
        }

        private void drawLog(Canvas c, int w, float top, float bottom, float pad) {
            p.setTypeface(Typeface.MONOSPACE);
            p.setTextSize(11 * sp);
            p.setColor(VARIANT);
            float lh = 13 * sp;
            float y = top + lh;
            c.save();
            c.clipRect(0, top, w, bottom);
            for (int i = logTop; i < logLines.size() && y < bottom + lh; i++) {
                String line = logLines.get(i);
                // wrap long lines
                while (!line.isEmpty() && y < bottom + lh) {
                    int k = p.breakText(line, true, w - 2 * pad, null);
                    if (k <= 0) break;
                    c.drawText(line, 0, k, pad, y, p);
                    line = line.substring(k);
                    y += lh;
                }
            }
            c.restore();
        }
    }

    private String actionTitle(int i) {
        switch (i) {
            case R_TOGGLE:
                return getString(R.string.xray_toggle);
            case R_STRICT:
                return getString(R.string.xray_strict);
            case R_SCAN:
                return getString(R.string.xray_scan);
            case R_PASTE:
                return getString(R.string.xray_paste);
            case R_SUBS:
                return getString(R.string.xray_refresh_subs);
            case R_TEST:
                return getString(R.string.xray_test);
            default:
                return getString(R.string.xray_log);
        }
    }

    private String actionSub(int i) {
        switch (i) {
            case R_TOGGLE:
                return getString(xm.isEnabled() ? R.string.xray_on : R.string.xray_off);
            case R_STRICT:
                return getString(xm.store.strict ? R.string.xray_strict_on : R.string.xray_strict_off);
            case R_SCAN:
                return getString(R.string.xray_scan_sub);
            case R_PASTE:
                return getString(R.string.xray_paste_sub);
            case R_SUBS:
                return getString(R.string.xray_subs_count, xm.store.subs.size());
            case R_TEST:
                return "gstatic.com/generate_204";
            default:
                return "xray.log";
        }
    }
}
