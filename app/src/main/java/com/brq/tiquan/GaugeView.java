package com.brq.tiquan;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.SweepGradient;
import android.util.AttributeSet;
import android.view.View;

/**
 * 提权仪表盘。
 * 待命态(黄)：进度 0，只画轨道+刻度，弧不亮。
 * 完成态(绿)：进度 100，整圈发光弧 + 端点光晕。
 * 注意：本类不用任何 Java 8 API（工程 sourceCompatibility 7）。
 */
public class GaugeView extends View {

    private final Paint pTrack = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pArc = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pTick = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pGlow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pNum = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pSmall = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pCn = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF rect = new RectF();
    private int accent = 0xFFF5B301;   // 默认待命黄
    private int progress = 0;         // 0..100
    private String labelEn = "READY";
    private String labelCn = "待命";
    private String pctText = "0%";
    private float spin;               // 待命态刻度微光相位

    public GaugeView(Context c) { super(c); init(); }
    public GaugeView(Context c, AttributeSet a) { super(c, a); init(); }
    public GaugeView(Context c, AttributeSet a, int d) { super(c, a, d); init(); }

    private void init() {
        setLayerType(LAYER_TYPE_SOFTWARE, null); // 保证发光滤镜在低版本可用
        pTrack.setStyle(Paint.Style.STROKE);
        pTrack.setColor(0xFF1A2438);
        pArc.setStyle(Paint.Style.STROKE);
        pArc.setStrokeCap(Paint.Cap.ROUND);
        pTick.setStyle(Paint.Style.STROKE);
        pTick.setStrokeCap(Paint.Cap.ROUND);
        pGlow.setStyle(Paint.Style.FILL);
        pNum.setColor(Color.WHITE);
        pNum.setTextAlign(Paint.Align.CENTER);
        pNum.setTextSize(sp(40));
        pSmall.setTextAlign(Paint.Align.CENTER);
        pSmall.setTextSize(sp(12));
        pSmall.setLetterSpacing(0.16f);
        pCn.setTextAlign(Paint.Align.CENTER);
        pCn.setTextSize(sp(14));
    }

    private float sp(float v) { return v * getResources().getDisplayMetrics().density; }

    /** 由 MainActivity 调用：切换待命/完成态 */
    public void setAccent(int color) { this.accent = color; invalidate(); }

    public void setProgress(int p) {
        this.progress = Math.max(0, Math.min(100, p));
        this.pctText = this.progress + "%";
        invalidate();
    }

    public void setLabels(String en, String cn) {
        this.labelEn = en == null ? "" : en;
        this.labelCn = cn == null ? "" : cn;
        invalidate();
    }

    /** 执行中：刻度转动相位 */
    public void setSpin(float s) { this.spin = s; invalidate(); }

    @Override
    protected void onDraw(Canvas cv) {
        super.onDraw(cv);
        float w = getWidth(), h = getHeight();
        float cx = w / 2f, cy = h / 2f;
        float r = Math.min(w, h) / 2f - sp(18f);
        if (r < 10f) return;

        float thick = r * 0.115f;
        // 开口朝下：起 138°，扫 264°
        float start = 138f, sweep = 264f;

        rect.set(cx - r, cy - r, cx + r, cy + r);

        // 轨道
        pTrack.setStrokeWidth(thick);
        cv.drawArc(rect, start, sweep, false, pTrack);

        // 刻度：长刻度 + 短刻度
        int total = 36;
        for (int i = 0; i <= total; i++) {
            float a = start + sweep * i / total;
            boolean major = (i % 3 == 0);
            double rad = Math.toRadians(a);
            float c = (float) Math.cos(rad), s = (float) Math.sin(rad);
            float rIn = r - thick / 2f - sp(3f);
            float rOut = rIn - (major ? sp(9f) : sp(5f));
            float k = 1f;
            if (progress == 0 && !major) {
                // 待命态：短刻度做轻微明暗呼吸
                k = 0.45f + 0.35f * (float) Math.abs(Math.sin(Math.toRadians(a * 2f + spin)));
            }
            pTick.setColor(major ? (accent & 0x00FFFFFF | 0x66FFFFFF) : blend(0xFF1A2438, accent, 0.35f * k));
            pTick.setStrokeWidth(major ? sp(1.6f) : sp(1.1f));
            cv.drawLine(cx + rIn * c, cy + rIn * s, cx + rOut * c, cy + rOut * s, pTick);
        }

        // 进度弧
        if (progress > 0) {
            pArc.setStrokeWidth(thick);
            float done = sweep * progress / 100f;
            if (progress >= 100) {
                pArc.setColor(accent);
                pArc.setShader(new SweepGradient(cx, cy,
                        new int[]{accent, accent, accent}, new float[]{0f, 0.5f, 1f}));
                pArc.setMaskFilter(null);
                cv.drawArc(rect, start, sweep, false, pArc);
                pArc.setShader(null);
            } else {
                pArc.setShader(null);
                pArc.setColor(accent);
                pArc.setMaskFilter(new android.graphics.BlurMaskFilter(sp(6f), android.graphics.BlurMaskFilter.Blur.NORMAL));
                cv.drawArc(rect, start, done, false, pArc);
                pArc.setMaskFilter(null);
                // 端点光晕
                double rad = Math.toRadians(start + done);
                float ex = cx + (float) Math.cos(rad) * r, ey = cy + (float) Math.sin(rad) * r;
                pGlow.setColor(accent);
                pGlow.setAlpha(70);
                cv.drawCircle(ex, ey, thick * 1.5f, pGlow);
                pGlow.setAlpha(255);
                pGlow.setColor(Color.WHITE);
                cv.drawCircle(ex, ey, thick * 0.42f, pGlow);
            }
        }

        // 中心文字
        pNum.setColor(progress > 0 ? accent : Color.WHITE);
        cv.drawText(pctText, cx, cy - sp(18f), pNum);
        pSmall.setColor(progress > 0 ? (accent & 0x00FFFFFF | 0x99FFFFFF) : 0xFF7A869E);
        cv.drawText(labelEn, cx, cy + sp(16f), pSmall);
        pCn.setColor(accent);
        cv.drawText(labelCn, cx, cy + sp(38f), pCn);
    }

    /** 按 ratio 把 base 向 tint 混合（仅用于刻度明暗，避免引入 ColorUtils） */
    private static int blend(int base, int tint, float ratio) {
        if (ratio < 0f) ratio = 0f;
        if (ratio > 1f) ratio = 1f;
        int a = (int) (((tint >> 24) & 0xFF) * ratio + ((base >> 24) & 0xFF) * (1 - ratio));
        int rr = (int) (((tint >> 16) & 0xFF) * ratio + ((base >> 16) & 0xFF) * (1 - ratio));
        int g = (int) (((tint >> 8) & 0xFF) * ratio + ((base >> 8) & 0xFF) * (1 - ratio));
        int b = (int) (((tint) & 0xFF) * ratio + ((base) & 0xFF) * (1 - ratio));
        return (a << 24) | (rr << 16) | (g << 8) | b;
    }
}
