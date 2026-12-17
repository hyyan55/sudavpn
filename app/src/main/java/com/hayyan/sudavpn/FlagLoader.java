package com.hayyan.sudavpn;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Outline;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Real country flag images from Flagpedia's FlagCDN
 * (https://flagcdn.com/w80/{code}.png). Flagpedia states the flags are
 * public domain and completely free for commercial and non-commercial
 * use, including mobile apps (flagpedia.net download pages, checked
 * 2026-12-17). Fetched per country code and cached on disk + memory,
 * so flags add nothing to the APK size. A globe icon is the fallback
 * while loading or when a code has no flag.
 */
final class FlagLoader {
    private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(4);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final LruCache<String, Bitmap> MEMORY = new LruCache<>(64);

    private FlagLoader() {}

    /** Flag in a clean rounded frame with the country code under it. */
    static View flagView(Activity a, String countryCode, int widthDp) {
        String code = countryCode == null ? "" : countryCode.trim().toLowerCase(Locale.ROOT);
        int w = Ui.dp(a, widthDp);
        int h = Math.round(w * 0.72f);

        LinearLayout wrap = Ui.column(a);
        wrap.setGravity(Gravity.CENTER_HORIZONTAL);

        FrameLayout frame = new FrameLayout(a);
        frame.setBackground(Ui.rounded(a, Ui.SURFACE_2, 8));
        frame.setClipToOutline(true);
        frame.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(),
                        Ui.dp(a, 8));
            }
        });
        ImageView fallback = new ImageView(a);
        fallback.setImageResource(R.drawable.ic_globe);
        fallback.setColorFilter(Ui.FAINT);
        int fs = Ui.dp(a, 20);
        FrameLayout.LayoutParams fp = new FrameLayout.LayoutParams(fs, fs);
        fp.gravity = Gravity.CENTER;
        fallback.setLayoutParams(fp);
        frame.addView(fallback);

        ImageView flag = new ImageView(a);
        flag.setScaleType(ImageView.ScaleType.CENTER_CROP);
        flag.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        frame.addView(flag);
        wrap.addView(frame, new LinearLayout.LayoutParams(w, h));

        TextView codeText = Ui.number(a,
                code.isEmpty() ? "—" : code.toUpperCase(Locale.ROOT),
                10, Ui.FAINT, true);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        cp.topMargin = Ui.dp(a, 3);
        cp.gravity = Gravity.CENTER_HORIZONTAL;
        wrap.addView(codeText, cp);

        if (code.length() == 2) load(a, code, flag);
        return wrap;
    }

    private static void load(Activity a, String code, ImageView target) {
        Bitmap cached = MEMORY.get(code);
        if (cached != null) {
            target.setImageBitmap(cached);
            return;
        }
        target.setTag(code);
        EXECUTOR.execute(() -> {
            Bitmap bmp = loadBlocking(a, code);
            if (bmp == null) return;
            MEMORY.put(code, bmp);
            MAIN.post(() -> {
                if (code.equals(target.getTag())) target.setImageBitmap(bmp);
            });
        });
    }

    private static Bitmap loadBlocking(Activity a, String code) {
        File dir = new File(a.getFilesDir(), "flags");
        File file = new File(dir, code + ".png");
        try {
            if (file.exists() && file.length() > 0) {
                Bitmap bmp = BitmapFactory.decodeFile(file.getAbsolutePath());
                if (bmp != null) return bmp;
            }
            HttpURLConnection conn = (HttpURLConnection) new URL(
                    "https://flagcdn.com/w80/" + code + ".png").openConnection();
            conn.setConnectTimeout(10_000);
            conn.setReadTimeout(15_000);
            conn.setRequestProperty("User-Agent", "SudaVPN/0.3.0 (Android)");
            if (conn.getResponseCode() != 200) {
                conn.disconnect();
                return null;
            }
            byte[] bytes;
            try (InputStream in = conn.getInputStream()) {
                bytes = readAll(in);
            } finally {
                conn.disconnect();
            }
            Bitmap bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            if (bmp == null) return null;
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(bytes);
            } catch (Exception ignored) {
                // Cache write failure is fine; the bitmap still shows.
            }
            return bmp;
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
        return out.toByteArray();
    }
}
