package com.metrolist.android.xray;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.hardware.Camera;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Vibrator;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.FrameLayout;

import com.metrolist.android.R;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Сканер QR задней камерой (старый android.hardware.Camera: на MT6737 надёжнее Camera2).
 * Сенсор VGA с автофокусом: превью 640×480, кадры распознаёт quirc в отдельном потоке.
 * Результат — extra "text".
 * Длинный текст (токен Metrolist) приходит серией кодов "MLT1 i/n\n<часть>" в любом порядке (ct07/token-qr.html
 * показывает их сеткой или по очереди): в каждом кадре распознаются все коды, сканер собирает части, пишет прогресс
 * (extra "parts" — формат «%1$d из %2$d») и недостающие номера (extra "missing" — «%1$s»), собрав все, возвращает целое.
 */
public final class ScanActivity extends Activity implements SurfaceHolder.Callback, Camera.PreviewCallback {
    private static final int W = 640, H = 480;

    private SurfaceView surface;
    private Overlay overlay;
    private Camera cam;
    private int pw, ph;
    private boolean hasSurface, torch, autoFocusMode, done;
    private volatile boolean decoding;
    private HandlerThread worker;
    private Handler wh;
    private final Handler h = new Handler();
    private int downCode = -1;
    private static final Pattern PART = Pattern.compile("^MLT1 (\\d{1,3})/(\\d{1,3})\n", Pattern.DOTALL);
    private String[] parts;
    private int partsFound;

    private final Runnable refocus = new Runnable() {
        @Override
        public void run() {
            focus();
            h.postDelayed(this, 2500);
        }
    };

    /** Сканер с подписями софт-клавиш из ресурсов Xray; hint — подсказка, partsFormat — прогресс частей или null. */
    public static Intent intent(Context c, String hint, String partsFormat, String missingFormat) {
        return new Intent(c, ScanActivity.class)
                .putExtra("hint", hint)
                .putExtra("parts", partsFormat)
                .putExtra("missing", missingFormat)
                .putExtra("torch", c.getString(R.string.xray_scan_torch))
                .putExtra("focus", c.getString(R.string.xray_scan_focus))
                .putExtra("cancel", c.getString(R.string.xray_cancel))
                .putExtra("nocam", c.getString(R.string.xray_scan_no_camera));
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        FrameLayout root = new FrameLayout(this);
        surface = new SurfaceView(this);
        overlay = new Overlay(this, getIntent());
        overlay.setFocusable(false);
        root.addView(surface);
        root.addView(overlay);
        setContentView(root);
        surface.getHolder().addCallback(this);
        worker = new HandlerThread("qr");
        worker.start();
        wh = new Handler(worker.getLooper());
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, 1);
            return;
        }
        open();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) open();
        else {
            overlay.hint = overlay.noCamera;
            overlay.invalidate();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        close();
    }

    @Override
    protected void onDestroy() {
        wh.post(new Runnable() {
            @Override
            public void run() {
                Qr.release();
            }
        });
        worker.quitSafely();
        super.onDestroy();
    }

    private void open() {
        if (cam != null || done) return;
        try {
            cam = Camera.open(0);
        } catch (Exception e) {
            cam = null;
            overlay.hint = overlay.noCamera;
            overlay.invalidate();
            return;
        }
        Camera.Parameters p = cam.getParameters();
        Camera.Size best = null;
        for (Camera.Size s : p.getSupportedPreviewSizes()) {
            if (s.width == W && s.height == H) best = s;
        }
        if (best == null) best = p.getPreviewSize();
        pw = best.width;
        ph = best.height;
        p.setPreviewSize(pw, ph);
        List<String> fm = p.getSupportedFocusModes();
        autoFocusMode = false;
        if (fm != null && fm.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
            p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
        } else if (fm != null && fm.contains(Camera.Parameters.FOCUS_MODE_AUTO)) {
            p.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
            autoFocusMode = true;
        }
        try {
            cam.setParameters(p);
        } catch (Exception ignored) {
        }
        cam.setDisplayOrientation(90);
        int size = pw * ph * 3 / 2;
        cam.addCallbackBuffer(new byte[size]);
        cam.addCallbackBuffer(new byte[size]);
        cam.setPreviewCallbackWithBuffer(this);
        if (hasSurface) startPreview();
    }

    private void startPreview() {
        if (cam == null) return;
        try {
            cam.setPreviewDisplay(surface.getHolder());
            cam.startPreview();
            if (autoFocusMode) h.postDelayed(refocus, 600);
        } catch (Exception e) {
            overlay.hint = overlay.noCamera;
            overlay.invalidate();
        }
    }

    private void close() {
        h.removeCallbacks(refocus);
        if (cam == null) return;
        cam.setPreviewCallbackWithBuffer(null);
        try {
            cam.stopPreview();
        } catch (Exception ignored) {
        }
        cam.release();
        cam = null;
        torch = false;
    }

    private void focus() {
        if (cam == null) return;
        try {
            cam.cancelAutoFocus();
            cam.autoFocus(null);
        } catch (Exception ignored) {
        }
    }

    private void toggleTorch() {
        if (cam == null) return;
        try {
            Camera.Parameters p = cam.getParameters();
            List<String> m = p.getSupportedFlashModes();
            if (m == null || !m.contains(Camera.Parameters.FLASH_MODE_TORCH)) return;
            torch = !torch;
            p.setFlashMode(torch ? Camera.Parameters.FLASH_MODE_TORCH : Camera.Parameters.FLASH_MODE_OFF);
            cam.setParameters(p);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onPreviewFrame(final byte[] data, final Camera c) {
        if (decoding || done) {
            if (cam != null) cam.addCallbackBuffer(data);
            return;
        }
        decoding = true;
        final int w = pw, hh = ph;
        wh.post(new Runnable() {
            @Override
            public void run() {
                final byte[][] codes = Qr.decodeAll(data, w, hh); // Y-плоскость NV21 — первые w*h байт
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        decoding = false;
                        if (codes != null) {
                            for (byte[] b : codes) {
                                if (b == null || done) break;
                                String t = Qr.rawText(b);
                                if (!t.isEmpty()) found(t);
                            }
                        }
                        if (!done && cam == c && cam != null) cam.addCallbackBuffer(data);
                    }
                });
            }
        });
    }

    private void found(String t) {
        Matcher m = PART.matcher(t);
        if (m.find()) {
            // Текст сырой (rawText): часть может начинаться или кончаться пробелом или переводом строки.
            int i = Integer.parseInt(m.group(1)), n = Integer.parseInt(m.group(2));
            if (n < 1 || i < 1 || i > n) return;
            if (parts == null || parts.length != n) {
                parts = new String[n];
                partsFound = 0;
            }
            if (parts[i - 1] != null) return;
            parts[i - 1] = t.substring(m.end());
            partsFound++;
            vibrate(25);
            if (partsFound < n) {
                String fmt = getIntent().getStringExtra("parts");
                overlay.hint = fmt != null ? String.format(fmt, partsFound, n) : partsFound + "/" + n;
                StringBuilder missing = new StringBuilder();
                for (int k = 0; k < n; k++) {
                    if (parts[k] != null) continue;
                    if (missing.length() > 0) missing.append(", ");
                    missing.append(k + 1);
                }
                String mf = getIntent().getStringExtra("missing");
                overlay.detail = mf != null ? String.format(mf, missing) : missing.toString();
                overlay.invalidate();
                return;
            }
            StringBuilder sb = new StringBuilder();
            for (String p : parts) sb.append(p);
            t = sb.toString();
        } else {
            t = t.trim();
            if (t.isEmpty()) return;
        }
        done = true;
        vibrate(60);
        setResult(RESULT_OK, new Intent().putExtra("text", t));
        finish();
    }

    private void vibrate(long ms) {
        try {
            ((Vibrator) getSystemService(VIBRATOR_SERVICE)).vibrate(ms);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        hasSurface = true;
        startPreview();
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        hasSurface = false;
    }

    // ---------------- клавиши ----------------

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (e.getRepeatCount() == 0) downCode = code;
        switch (code) {
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_SOFT_RIGHT:
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SOFT_LEFT:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_STAR:
            case KeyEvent.KEYCODE_CALL:
                return true;
        }
        return super.onKeyDown(code, e);
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent e) {
        boolean act = code == downCode && !e.isCanceled();
        if (code == downCode) downCode = -1;
        switch (code) {
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_SOFT_RIGHT:
                if (act) {
                    setResult(RESULT_CANCELED);
                    finish();
                }
                return true;
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SOFT_LEFT:
            case KeyEvent.KEYCODE_STAR:
                if (act) {
                    toggleTorch();
                    overlay.torch = torch;
                    overlay.invalidate();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (act) focus();
                return true;
            case KeyEvent.KEYCODE_CALL:
                return true;
        }
        return super.onKeyUp(code, e);
    }

    /** Видоискатель поверх превью: затемнение вокруг квадрата, уголки, подсказка, бар софт-клавиш. */
    static final class Overlay extends View {
        final float d, sp;
        final String torchText, focusText, cancelText, noCamera;
        String hint;
        String detail; // недостающие части под рамкой
        static final int PRIMARY = 0xFFA8C7FA, SURFACE = 0xFF1D2024, ON_SURFACE = 0xFFE2E2E6;
        boolean torch;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF r = new RectF();
        final Path path = new Path();

        Overlay(Context c, Intent i) {
            super(c);
            d = c.getResources().getDisplayMetrics().density;
            sp = c.getResources().getDisplayMetrics().scaledDensity;
            hint = extra(i, "hint", "QR");
            torchText = extra(i, "torch", "Light");
            focusText = extra(i, "focus", "Focus");
            cancelText = extra(i, "cancel", "Cancel");
            noCamera = extra(i, "nocam", "No camera");
        }

        private String ellipsize(String s, float max) {
            if (p.measureText(s) <= max) return s;
            int end = s.length();
            while (end > 1 && p.measureText(s, 0, end) + p.measureText("…") > max) end--;
            return s.substring(0, end) + "…";
        }

        private static String extra(Intent i, String k, String def) {
            String v = i.getStringExtra(k);
            return v != null ? v : def;
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            float softH = Math.max(28 * d, 15 * sp * 1.9f);
            float side = Math.min(w - 24 * d, (h - softH) * 0.72f);
            float l = (w - side) / 2, top = (h - softH - side) / 2;
            p.setStyle(Paint.Style.FILL);
            p.setColor(0x99000000);
            c.drawRect(0, 0, w, top, p);
            c.drawRect(0, top + side, w, h - softH, p);
            c.drawRect(0, top, l, top + side, p);
            c.drawRect(l + side, top, w, top + side, p);
            // уголки
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(3 * d);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setColor(PRIMARY);
            float k = side * 0.16f;
            path.reset();
            path.moveTo(l, top + k); path.lineTo(l, top); path.lineTo(l + k, top);
            path.moveTo(l + side - k, top); path.lineTo(l + side, top); path.lineTo(l + side, top + k);
            path.moveTo(l + side, top + side - k); path.lineTo(l + side, top + side); path.lineTo(l + side - k, top + side);
            path.moveTo(l + k, top + side); path.lineTo(l, top + side); path.lineTo(l, top + side - k);
            c.drawPath(path, p);
            // подсказка
            p.setStyle(Paint.Style.FILL);
            p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            p.setTextSize(15 * sp);
            p.setColor(0xFFFFFFFF);
            float tw = p.measureText(hint);
            c.drawText(hint, (w - tw) / 2, top / 2 + 5 * sp, p);
            if (detail != null) {
                p.setTextSize(13 * sp);
                String s = ellipsize(detail, w - 16 * d);
                c.drawText(s, (w - p.measureText(s)) / 2, top + side + (h - softH - top - side) / 2 + 5 * sp, p);
                p.setTextSize(15 * sp);
            }
            // бар софт-клавиш
            p.setColor(SURFACE);
            c.drawRect(0, h - softH, w, h, p);
            p.setColor(ON_SURFACE);
            float base = h - softH / 2 + 5 * sp;
            String left = torch ? "[" + torchText + "]" : torchText, right = cancelText, center = focusText;
            c.drawText(left, 10 * d, base, p);
            c.drawText(right, w - 10 * d - p.measureText(right), base, p);
            p.setColor(PRIMARY);
            c.drawText(center, (w - p.measureText(center)) / 2, base, p);
        }
    }
}
