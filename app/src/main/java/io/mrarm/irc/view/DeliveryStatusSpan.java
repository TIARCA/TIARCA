package io.mrarm.irc.view;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.style.ReplacementSpan;
import io.mrarm.chatlib.dto.MessageInfo.DeliveryState;

/** A 10dp mark with 2dp separation from the time; no font/glyph dependency. */
final class DeliveryStatusSpan extends ReplacementSpan {
    private final DeliveryState state;
    private final float density;
    private final boolean beforeTimestamp;

    DeliveryStatusSpan(Context context, DeliveryState state, boolean beforeTimestamp) {
        this.state = state;
        this.beforeTimestamp = beforeTimestamp;
        density = context.getResources().getDisplayMetrics().density;
    }

    static int width(Context context) {
        return (int) Math.ceil(12 * context.getResources().getDisplayMetrics().density);
    }

    @Override public int getSize(Paint paint, CharSequence text, int start, int end, Paint.FontMetricsInt fm) {
        return (int) Math.ceil(12 * density);
    }

    @Override public void draw(Canvas canvas, CharSequence text, int start, int end,
                               float x, int top, int y, int bottom, Paint paint) {
        if (state == DeliveryState.NONE) return;
        Paint p = new Paint(paint);
        p.setAntiAlias(true);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.25f * density);
        p.setStrokeCap(Paint.Cap.ROUND);
        float cx = x + (beforeTimestamp ? 5 : 7) * density;
        float cy = y + (paint.ascent() + paint.descent()) / 2;
        float d = density;
        switch (state) {
            case CONFIRMED:
                p.setColor(0xff43a047);
                canvas.drawLine(cx-3*d, cy, cx-d, cy+2*d, p);
                canvas.drawLine(cx-d, cy+2*d, cx+3.5f*d, cy-2.5f*d, p);
                break;
            case FAILED:
                p.setColor(0xffe53935);
                canvas.drawCircle(cx, cy, 4*d, p);
                canvas.drawLine(cx, cy-2*d, cx, cy, p);
                canvas.drawPoint(cx, cy+2*d, p);
                break;
            case PENDING:
                canvas.drawCircle(cx, cy, 4*d, p);
                canvas.drawLine(cx, cy, cx, cy-2.5f*d, p);
                canvas.drawLine(cx, cy, cx+2*d, cy, p);
                break;
            default:
                // No echo support or a timeout is not a rejection.
                canvas.drawLine(cx-3*d, cy, cx+3*d, cy, p);
                break;
        }
    }
}
