package com.rbxlauncher.ru;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.widget.TextView;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

public class TranslateService extends Service {
    static volatile boolean running;

    private WindowManager wm;
    private OverlayView overlay;
    private TextView bubble;
    private WindowManager.LayoutParams blp;
    private MediaProjection proj;
    private VirtualDisplay vd;
    private ImageReader reader;
    private int w, h, dpi;
    private final Handler main = new Handler(Looper.getMainLooper());
    private HandlerThread ht;
    private Handler work;
    private TextRecognizer rec;
    private Translator tr;
    private SharedPreferences p;
    private volatile boolean busy, paused, started;
    private int[] lastSig;
    private Bitmap lastFrame;
    private int empty;
    // перетаскивание кнопки
    private float dx, dy;
    private int sx, sy;
    private long t0;
    private boolean moved;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent in, int flags, int id) {
        if (started) return START_NOT_STICKY;
        if (in == null || !in.hasExtra("data")) { stopSelf(); return START_NOT_STICKY; }
        started = true;
        running = true;
        startFg();
        MediaProjectionManager m = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        Intent data = in.getParcelableExtra("data");
        proj = m.getMediaProjection(in.getIntExtra("code", 0), data);
        proj.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(() -> stopSelf()); }
        }, main);

        p = getSharedPreferences("cfg", 0);
        tr = new Translator(this);
        rec = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
        ht = new HandlerThread("ocr");
        ht.start();
        work = new Handler(ht.getLooper());
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);

        DisplayMetrics dm = metrics();
        w = dm.widthPixels; h = dm.heightPixels; dpi = dm.densityDpi;
        reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
        vd = proj.createVirtualDisplay("tr", w, h, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, null);
        addViews();
        main.postDelayed(tick, 800);
        return START_NOT_STICKY;
    }

    private void startFg() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("tr", "Перевод", NotificationManager.IMPORTANCE_LOW));
        PendingIntent pi = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, "tr")
            .setContentTitle("Перевод включён")
            .setContentText("Нажми, чтобы открыть настройки")
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setContentIntent(pi).build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(1, n);
    }

    private DisplayMetrics metrics() {
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        return dm;
    }

    private void addViews() {
        overlay = new OverlayView(this);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(-1, -1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT);
        if (Build.VERSION.SDK_INT >= 28)
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        wm.addView(overlay, lp);

        float d = getResources().getDisplayMetrics().density;
        bubble = new TextView(this);
        bubble.setText("RU");
        bubble.setTextColor(Color.WHITE);
        bubble.setTextSize(13);
        bubble.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(0xFF2D6BFF);
        bubble.setBackground(g);
        bubble.setAlpha(0.85f);
        int sz = (int) (44 * d);
        blp = new WindowManager.LayoutParams(sz, sz, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT);
        blp.gravity = Gravity.TOP | Gravity.START;
        blp.x = 0;
        blp.y = (int) (120 * d);
        bubble.setOnTouchListener((v, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                sx = blp.x; sy = blp.y; dx = e.getRawX(); dy = e.getRawY();
                t0 = SystemClock.uptimeMillis(); moved = false;
                return true;
            } else if (a == MotionEvent.ACTION_MOVE) {
                float mx = e.getRawX() - dx, my = e.getRawY() - dy;
                if (Math.abs(mx) + Math.abs(my) > 12) moved = true;
                if (moved) { blp.x = (int) (sx + mx); blp.y = (int) (sy + my); wm.updateViewLayout(bubble, blp); }
                return true;
            } else if (a == MotionEvent.ACTION_UP) {
                if (!moved) {
                    if (SystemClock.uptimeMillis() - t0 > 600) { // долгое нажатие: пауза автоперевода
                        paused = !paused;
                        bubble.setText(paused ? "II" : "RU");
                    } else cycle(true); // короткое: перевести сейчас
                }
                return true;
            }
            return false;
        });
        wm.addView(bubble, blp);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            int iv = p.getInt("interval", 1500); // читаем каждый раз: смена частоты применяется сразу
            if (!paused && iv > 0) cycle(false);
            main.postDelayed(this, iv > 0 ? iv : 500);
        }
    };

    private void cycle(boolean force) {
        if (busy) return;
        busy = true;
        DisplayMetrics dm = metrics();
        if (dm.widthPixels != w || dm.heightPixels != h) resize(dm);
        final boolean hide = overlay.hasBoxes();
        if (hide) overlay.setAlpha(0f); // чтобы в кадр не попал наш же перевод
        main.postDelayed(() -> {
            Bitmap b = grab();
            overlay.setAlpha(1f);
            if (b != null) lastFrame = b;
            else if (!force) { busy = false; return; } // экран не менялся
            final Bitmap fb = lastFrame;
            if (fb == null) { busy = false; return; }
            work.post(() -> process(fb, force));
        }, hide ? 150 : 0);
    }

    private void resize(DisplayMetrics dm) {
        w = dm.widthPixels; h = dm.heightPixels; dpi = dm.densityDpi;
        ImageReader old = reader;
        reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
        vd.resize(w, h, dpi);
        vd.setSurface(reader.getSurface());
        old.close();
        lastSig = null; lastFrame = null;
        overlay.setBoxes(new ArrayList<>());
    }

    private Bitmap grab() {
        Image img = reader.acquireLatestImage();
        if (img == null) return null;
        try {
            Image.Plane pl = img.getPlanes()[0];
            ByteBuffer buf = pl.getBuffer();
            int ps = pl.getPixelStride(), rs = pl.getRowStride();
            int pad = rs - ps * w;
            Bitmap b = Bitmap.createBitmap(w + pad / ps, h, Bitmap.Config.ARGB_8888);
            b.copyPixelsFromBuffer(buf);
            return pad > 0 ? Bitmap.createBitmap(b, 0, 0, w, h) : b;
        } finally { img.close(); }
    }

    private void process(Bitmap bmp, boolean force) {
        try {
            int[] sig = sig(bmp);
            if (!force && lastSig != null && same(sig, lastSig)) return; // картинка почти не изменилась
            lastSig = sig;
            Text t = Tasks.await(rec.process(InputImage.fromBitmap(bmp, 0)));
            List<Rect> rects = new ArrayList<>();
            List<String> src = new ArrayList<>();
            for (Text.TextBlock b : t.getTextBlocks()) {
                String s = b.getText().replace('\n', ' ').trim();
                Rect r = b.getBoundingBox();
                if (r != null && ok(s)) { rects.add(r); src.add(s); }
            }
            if (src.isEmpty()) {
                if (++empty >= 2) main.post(() -> overlay.setBoxes(new ArrayList<>()));
                return;
            }
            empty = 0;
            List<String> out = tr.translate(src);
            final List<OverlayView.Box> boxes = new ArrayList<>();
            for (int i = 0; i < src.size(); i++) {
                String o = out.get(i);
                if (o == null) { lastSig = null; continue; } // не вышло — повторим в следующем цикле
                if (!o.equalsIgnoreCase(src.get(i))) boxes.add(new OverlayView.Box(rects.get(i), o));
            }
            main.post(() -> overlay.setBoxes(boxes));
        } catch (Exception e) {
            lastSig = null;
        } finally { busy = false; }
    }

    private static int[] sig(Bitmap b) {
        int[] s = new int[32 * 18];
        int bw = b.getWidth(), bh = b.getHeight();
        for (int y = 0; y < 18; y++)
            for (int x = 0; x < 32; x++) {
                int px = b.getPixel(x * bw / 32 + bw / 64, y * bh / 18 + bh / 36);
                s[y * 32 + x] = (Color.red(px) * 3 + Color.green(px) * 6 + Color.blue(px)) / 10;
            }
        return s;
    }

    private static boolean same(int[] a, int[] b) {
        int diff = 0;
        for (int i = 0; i < a.length; i++) if (Math.abs(a[i] - b[i]) > 14) diff++;
        return diff < 4;
    }

    /** Нужен перевод: есть латиница и текст ещё не русский. */
    private static boolean ok(String s) {
        int lat = 0, cyr = 0, let = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isLetter(c)) continue;
            let++;
            if (c < 0x250) lat++;
            else if (c >= 0x400 && c <= 0x4FF) cyr++;
        }
        return s.length() >= 3 && lat >= 2 && cyr * 3 < let;
    }

    @Override public void onDestroy() {
        running = false;
        main.removeCallbacksAndMessages(null);
        try { wm.removeView(overlay); } catch (Exception ignored) {}
        try { wm.removeView(bubble); } catch (Exception ignored) {}
        try { if (vd != null) vd.release(); } catch (Exception ignored) {}
        try { if (reader != null) reader.close(); } catch (Exception ignored) {}
        try { if (proj != null) proj.stop(); } catch (Exception ignored) {}
        try { if (rec != null) rec.close(); } catch (Exception ignored) {}
        if (ht != null) ht.quitSafely();
        super.onDestroy();
    }
}
