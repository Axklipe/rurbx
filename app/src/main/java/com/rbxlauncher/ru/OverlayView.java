package com.rbxlauncher.ru;

import android.content.Context;
import android.graphics.*;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.View;
import java.util.ArrayList;
import java.util.List;

public class OverlayView extends View {
    static class Box {
        final Rect r; final String t;
        Box(Rect r, String t) { this.r = r; this.t = t; }
    }

    private List<Box> boxes = new ArrayList<>();
    private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);

    OverlayView(Context c) {
        super(c);
        bg.setColor(0xF014181F);
        tp.setColor(Color.WHITE);
    }

    boolean hasBoxes() { return !boxes.isEmpty(); }

    void setBoxes(List<Box> b) { boxes = b; invalidate(); }

    @Override protected void onDraw(Canvas c) {
        float d = getResources().getDisplayMetrics().density;
        float sd = getResources().getDisplayMetrics().scaledDensity;
        int pad = (int) (3 * d);
        for (Box b : boxes) {
            int w = Math.max(b.r.width() + 2 * pad, (int) (70 * d));
            StaticLayout sl = null;
            for (int sp = 20; sp >= 9; sp--) {
                tp.setTextSize(sp * sd);
                sl = StaticLayout.Builder.obtain(b.t, 0, b.t.length(), tp, w - 2 * pad).build();
                if (sl.getHeight() <= b.r.height() + pad) break;
            }
            float left = b.r.left - pad, top = b.r.top - pad;
            if (left + w > getWidth()) left = getWidth() - w;
            if (left < 0) left = 0;
            RectF rf = new RectF(left, top, left + w, top + sl.getHeight() + 2 * pad);
            c.drawRoundRect(rf, 8 * d, 8 * d, bg);
            c.save();
            c.translate(left + pad, top + pad);
            sl.draw(c);
            c.restore();
        }
    }
}
