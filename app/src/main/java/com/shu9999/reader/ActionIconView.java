package com.shu9999.reader;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/** One consistent 24-unit stroke grid for app actions, independent of font glyphs. */
public final class ActionIconView extends View {
    public static final int HOME = 0, READ = 1, DOWNLOAD = 2, SHELF = 3, REFRESH = 4;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int icon;

    public ActionIconView(Context context, int icon, int color) {
        super(context);
        this.icon = icon;
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.8f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float size = Math.min(getWidth(), getHeight());
        canvas.save();
        canvas.translate((getWidth() - size) / 2f, (getHeight() - size) / 2f);
        canvas.scale(size / 24f, size / 24f);
        Path path = new Path();
        switch (icon) {
            case HOME:
                path.moveTo(3, 11); path.lineTo(12, 3); path.lineTo(21, 11);
                path.moveTo(5, 10); path.lineTo(5, 21); path.lineTo(10, 21);
                path.lineTo(10, 15); path.lineTo(14, 15); path.lineTo(14, 21);
                path.lineTo(19, 21); path.lineTo(19, 10);
                break;
            case READ:
                path.moveTo(12, 6); path.cubicTo(9, 4, 6, 4, 3, 5);
                path.lineTo(3, 20); path.cubicTo(6, 19, 9, 19, 12, 21);
                path.cubicTo(15, 19, 18, 19, 21, 20); path.lineTo(21, 5);
                path.cubicTo(18, 4, 15, 4, 12, 6); path.lineTo(12, 21);
                break;
            case DOWNLOAD:
                path.moveTo(12, 3); path.lineTo(12, 16);
                path.moveTo(7, 11); path.lineTo(12, 16); path.lineTo(17, 11);
                path.moveTo(4, 16); path.lineTo(4, 21); path.lineTo(20, 21); path.lineTo(20, 16);
                break;
            case SHELF:
                canvas.drawRoundRect(new RectF(4, 4, 8, 19), 1, 1, paint);
                canvas.drawRoundRect(new RectF(10, 4, 14, 19), 1, 1, paint);
                path.moveTo(16, 5); path.lineTo(20, 4); path.lineTo(23, 18);
                path.lineTo(19, 19); path.close();
                path.moveTo(2, 22); path.lineTo(23, 22);
                break;
            case REFRESH:
                canvas.drawArc(new RectF(4, 4, 20, 20), 35, 290, false, paint);
                path.moveTo(20, 3); path.lineTo(20, 9); path.lineTo(14, 9);
                break;
            default:
                break;
        }
        canvas.drawPath(path, paint);
        canvas.restore();
    }
}
