package com.thor.fix120hz;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

public class CurveView extends View {
    private int[] stock = new int[0];
    private int[] active = new int[0];
    private int tapsPerCh = 34;
    private float maxVal = 1023f;

    private final Paint bgPaint = new Paint();
    private final Paint gridPaint = new Paint();
    private final Paint refPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path drawPath = new Path();
    private final int[] refCols = new int[]{0xFF552222, 0xFF225522, 0xFF223366};
    private final int[] actCols = new int[]{0xFFFF5555, 0xFF55DD55, 0xFF5599FF};
    private final float[] gridFracs = new float[]{0.25f, 0.5f, 0.75f};

    public CurveView(Context ctx) {
        super(ctx);
        bgPaint.setColor(0xFF141418);
        gridPaint.setColor(0xFF282832);
        gridPaint.setStrokeWidth(2f);

        refPaint.setStyle(Paint.Style.STROKE);
        refPaint.setStrokeWidth(2f);
        refPaint.setPathEffect(new DashPathEffect(new float[]{8f, 8f}, 0f));

        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(5f);
    }

    public void setCurves(int[] stockCurves, int[] activeCurves) {
        setCurves(stockCurves, activeCurves, 34, 1023f);
    }

    public void setCurves(int[] stockCurves, int[] activeCurves, int tapsPerCh, float maxVal) {
        this.stock = stockCurves;
        this.active = activeCurves;
        this.tapsPerCh = tapsPerCh;
        this.maxVal = maxVal;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        float pad = 24f;
        canvas.drawRect(0, 0, w, h, bgPaint);

        for (float frac : gridFracs) {
            float y = h - pad - frac * (h - 2f * pad);
            canvas.drawLine(pad, y, w - pad, y, gridPaint);
        }
        float xMid = pad + 0.5f * (w - 2f * pad);
        canvas.drawLine(xMid, pad, xMid, h - pad, gridPaint);

        int expectedLen = tapsPerCh * 3;

        if (stock != null && stock.length == expectedLen) {
            for (int ch = 0; ch < 3; ch++) {
                refPaint.setColor(refCols[ch]);
                drawChannel(canvas, stock, ch * tapsPerCh, w, h, pad, refPaint);
            }
        }
        if (active != null && active.length == expectedLen) {
            for (int ch = 0; ch < 3; ch++) {
                linePaint.setColor(actCols[ch]);
                drawChannel(canvas, active, ch * tapsPerCh, w, h, pad, linePaint);
            }
        }
    }

    private void drawChannel(Canvas canvas, int[] data, int offset, float w, float h, float pad, Paint paint) {
        drawPath.rewind();
        float denom = Math.max(1f, tapsPerCh - 1f);
        float innerW = w - 2f * pad;
        float innerH = h - 2f * pad;
        float invMax = 1f / maxVal;
        for (int i = 0; i < tapsPerCh; i++) {
            float x = pad + (i / denom) * innerW;
            float y = h - pad - (data[offset + i] * invMax) * innerH;
            if (i == 0) drawPath.moveTo(x, y);
            else drawPath.lineTo(x, y);
        }
        canvas.drawPath(drawPath, paint);
    }
}
