package com.dowetechnologies.taximeter;

import android.content.Context;
import android.graphics.*;
import android.view.View;

final class LedView extends View {
    private static final int[] MASK = {63, 6, 91, 79, 102, 109, 125, 7, 127, 111};
    private static final float[][] SHAPES = {
            {7,0, 43,0, 49,5, 43,10, 7,10, 1,5},
            {46,13, 51,8, 56,13, 56,42, 51,47, 46,42},
            {46,54, 51,49, 56,54, 56,83, 51,88, 46,83},
            {7,86, 43,86, 49,91, 43,96, 7,96, 1,91},
            {-2,54, 3,49, 8,54, 8,83, 3,88, -2,83},
            {-2,13, 3,8, 8,13, 8,42, 3,47, -2,42},
            {11,43, 42,43, 47,48, 42,53, 11,53, 6,48}
    };
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private int accent;
    private String value = "";
    private final int slots;

    LedView(Context context, int accent, int slots) {
        super(context);
        this.accent = accent;
        this.slots = slots;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    void show(String value, String description) {
        if (!this.value.equals(value)) { this.value = value; invalidate(); }
        if (!description.contentEquals(getContentDescription() == null ? "" : getContentDescription())) setContentDescription(description);
    }

    void setColor(int color) {
        if (accent == color) return;
        accent = color;
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        float scale = Math.min(getHeight() / 102f, getWidth() / (slots * 66f + 17));
        String clean = value.replace(".", "");
        int count = Math.max(slots, clean.length());
        scale = Math.min(scale, getWidth() / (count * 66f + 17));
        int dotAfter = value.indexOf('.');
        int pad = count - clean.length();
        float x = (getWidth() - (count * 66f + (dotAfter >= 0 ? 12 : 0)) * scale) / 2;
        float y = (getHeight() - 96 * scale) / 2;
        int unlit = Color.argb(35, Color.red(accent), Color.green(accent), Color.blue(accent));
        for (int i = 0; i < count; i++) {
            int mask = i < pad ? 0 : MASK[clean.charAt(i - pad) - '0'];
            canvas.save();
            canvas.translate(x + 5 * scale, y);
            canvas.scale(scale, scale);
            for (int bit = 0; bit < SHAPES.length; bit++) {
                float[] points = SHAPES[bit];
                path.reset();
                for (int j = 0; j < points.length; j += 2) {
                    float skewedX = points[j] + (96 - points[j + 1]) * .09f;
                    if (j == 0) path.moveTo(skewedX, points[j + 1]);
                    else path.lineTo(skewedX, points[j + 1]);
                }
                path.close();
                paint.setColor((mask & (1 << bit)) == 0 ? unlit : accent);
                canvas.drawPath(path, paint);
            }
            canvas.restore();
            x += 66 * scale;
            if (dotAfter >= 0 && i == pad + dotAfter - 1) {
                paint.setColor(accent);
                canvas.drawRoundRect(x - 1 * scale, y + 86 * scale, x + 9 * scale, y + 96 * scale, 2 * scale, 2 * scale, paint);
                x += 12 * scale;
            }
        }
    }
}
