package com.fvision.localrec;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

/**
 * HUD overlay drawn on top of the live GLES preview: lane lines, vehicle
 * boxes and rear-collision / overtaking / lane-departure warning banners. Reads detector state directly, so it
 * stays in sync with every processed frame.
 */
public class OverlayView extends View {
    private static final int COLOR_LANE = 0xFF4CC9FF;
    private static final int COLOR_LANE_WARN = 0xFFFF4D4F;
    private static final int COLOR_LANE_FILL = 0x554CC9FF;
    private static final int COLOR_LANE_WARN_FILL = 0x66FF4D4F;
    private static final int COLOR_LANE_GLOW = 0x554CC9FF;
    private static final int COLOR_LANE_WARN_GLOW = 0x66FF4D4F;
    private static final int COLOR_BOX = 0xFF4CC9FF;
    private static final int COLOR_BOX_REAR = 0xFFFF4D4F;
    private static final int COLOR_BOX_OVERTAKE = 0xFFFFB020;
    private static final int COLOR_BOX_CUTIN = 0xFFFF8A3D;
    private static final int COLOR_PERSON = 0xFFFFC857;
    private static final int COLOR_BANNER = 0xFFFFB020;
    private static final int COLOR_BANNER_DANGER = 0xFFFF4D4F;

    private final LdwDetector ldw;
    private final VehicleDetector vd;

    private final Paint laneGlow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lanePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint laneFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint boxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint boxFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tagPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tagText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bannerBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bannerText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rulerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rulerText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint calibPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint calibFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint calibText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint osdText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final java.util.List<RectF> placedTags = new java.util.ArrayList<>();
    private final RectF tagRectCandidate = new RectF();
    /** GPS ego speed for the upright HUD badge that replaces the camera OSD. */
    private volatile float hudSpeedKmh = -1f;
    private final Path lanePath = new Path();
    private final RectF tmpRect = new RectF();

    /** Tap-to-mark manual lane calibration state (raw GW/GH coordinates). */
    public interface LaneCalibTapListener {
        void onLaneCalibTap(float rawX, float rawY);
    }
    private boolean calibMode = false;
    private LaneCalibTapListener calibTapListener;
    private int calibPtCount = 0;
    private final float[] calibPts = new float[8]; // x,y pairs, raw detector coords
    private boolean calibGuideValid = false;
    private float calibAL, calibBL, calibAR, calibBR, calibHz;
    private String calibPrompt = "";

    private volatile boolean adasOn = true;
    private volatile boolean ldwOn = true;
    /** Display is mirror-flipped (rear-cam view); overlay coords flip to match. */
    private volatile boolean flipped = true;
    private volatile boolean rulerOn = false;
    private volatile boolean compact = false;

    private long ldwHoldUntil = 0;
    private int ldwSide = 0;
    private long rearHoldUntil = 0;
    private float rearTtc = -1f;
    private float rearDist = -1f;
    private long overtakeHoldUntil = 0;
    private int overtakeSide = 0;
    private float overtakeTtc = -1f;
    private long cutInHoldUntil = 0;
    private int cutInSide = 0;
    private float cutInTtc = -1f;

    public OverlayView(Context context, LdwDetector ldw, VehicleDetector vd) {
        super(context);
        this.ldw = ldw;
        this.vd = vd;
        setWillNotDraw(false);

        laneGlow.setStyle(Paint.Style.STROKE);
        laneGlow.setStrokeCap(Paint.Cap.ROUND);
        laneGlow.setColor(0x3366E3A4);

        lanePaint.setStyle(Paint.Style.STROKE);
        lanePaint.setStrokeCap(Paint.Cap.ROUND);
        lanePaint.setColor(COLOR_LANE);

        laneFill.setStyle(Paint.Style.FILL);
        laneFill.setColor(0x1466E3A4);

        boxPaint.setStyle(Paint.Style.STROKE);
        boxPaint.setStrokeCap(Paint.Cap.ROUND);
        boxPaint.setColor(COLOR_BOX);

        boxFill.setStyle(Paint.Style.FILL);
        boxFill.setColor(0x1A4CC9FF);

        tagPaint.setStyle(Paint.Style.FILL);

        tagText.setColor(0xFF041018);
        tagText.setTypeface(Typeface.DEFAULT_BOLD);
        tagText.setTextAlign(Paint.Align.LEFT);

        bannerBg.setStyle(Paint.Style.FILL);

        bannerText.setColor(0xFF1A1200);
        bannerText.setTypeface(Typeface.DEFAULT_BOLD);
        bannerText.setTextAlign(Paint.Align.CENTER);

        rulerPaint.setStyle(Paint.Style.STROKE);
        rulerPaint.setColor(0x4DFFFFFF);
        rulerPaint.setStrokeWidth(dp(1f));
        rulerPaint.setPathEffect(new DashPathEffect(new float[]{dp(6), dp(6)}, 0));
        rulerText.setColor(0xCCFFFFFF);
        rulerText.setTypeface(Typeface.DEFAULT_BOLD);
        rulerText.setTextAlign(Paint.Align.CENTER);

        calibPaint.setStyle(Paint.Style.STROKE);
        calibPaint.setStrokeCap(Paint.Cap.ROUND);
        calibFill.setStyle(Paint.Style.FILL);
        calibText.setColor(0xFFFFFFFF);
        calibText.setTypeface(Typeface.DEFAULT_BOLD);
        calibText.setTextAlign(Paint.Align.CENTER);

        osdText.setTypeface(Typeface.DEFAULT_BOLD);
        osdText.setColor(0xCCEAF7FF);
    }

    public void setHudSpeed(float kmh) {
        hudSpeedKmh = kmh;
    }

    public void setAdasOn(boolean on) {
        adasOn = on;
        invalidate();
    }

    public void setLdwOn(boolean on) {
        ldwOn = on;
        invalidate();
    }

    public void setFlipped(boolean flipped) {
        this.flipped = flipped;
        invalidate();
    }

    public void setRulerOn(boolean on) {
        rulerOn = on;
        invalidate();
    }

    public void setCompact(boolean compact) {
        this.compact = compact;
        invalidate();
    }

    /** Enter tap-to-mark lane calibration mode: taps are reported in raw
     *  detector coordinates so the caller can derive lane geometry. */
    public void beginLaneCalib(LaneCalibTapListener listener) {
        calibMode = true;
        calibTapListener = listener;
        calibPtCount = 0;
        calibGuideValid = false;
        calibPrompt = "";
        invalidate();
    }

    public void endLaneCalib() {
        calibMode = false;
        calibTapListener = null;
        calibPtCount = 0;
        calibGuideValid = false;
        calibPrompt = "";
        invalidate();
    }

    public void setCalibState(float[] xs, float[] ys, int count,
                              boolean guideValid, float aL, float bL, float aR,
                              float bR, float hz, String prompt) {
        calibPtCount = Math.max(0, Math.min(4, count));
        for (int i = 0; i < calibPtCount; i++) {
            calibPts[i * 2] = xs[i];
            calibPts[i * 2 + 1] = ys[i];
        }
        calibGuideValid = guideValid;
        calibAL = aL; calibBL = bL; calibAR = aR; calibBR = bR; calibHz = hz;
        calibPrompt = prompt == null ? "" : prompt;
        invalidate();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!calibMode || calibTapListener == null) return false;
        if (event.getActionMasked() == MotionEvent.ACTION_UP) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return true;
            computeVideoRect(w, h);
            float px = flipped ? w - event.getX() : event.getX();
            float nx = (px - vidOX) / Math.max(1f, vidW);
            float ny = (event.getY() - vidOY) / Math.max(1f, vidH);
            if (nx >= 0f && nx <= 1f && ny >= 0f && ny <= 1f) {
                float rx = Math.max(0f, Math.min(LdwDetector.GW - 1f, nx * LdwDetector.GW));
                float ry = Math.max(0f, Math.min(LdwDetector.GH - 1f, ny * LdwDetector.GH));
                calibTapListener.onLaneCalibTap(rx, ry);
            }
        }
        return true;
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        long now = System.currentTimeMillis();
        LdwDetector.Result r = ldw.getResult();
        computeVideoRect(w, h);

        if (calibMode || calibGuideValid) drawLaneCalib(canvas, w, h);

        // Replace the camera's burned-in OSD (mirrored when the view is
        // flipped, and on its own stale clock) with an upright app-rendered
        // speed + system-clock badge in the same corner.
        drawCameraOsdCover(canvas);

        if (!adasOn) return;

        // --- lane overlay -------------------------------------------------
        if (ldwOn && r.laneFound) {
            float rawBottom = LdwDetector.GH * 0.985f;
            // Top of the lane area follows the calibrated horizon row.
            float rawTop = Math.max(LdwDetector.GH * 0.20f, Math.min(LdwDetector.GH * 0.62f, r.horizonY));
            boolean warn = r.warning || now < ldwHoldUntil;
            int laneColor = warn ? COLOR_LANE_WARN : COLOR_LANE;

            // Curved filled lane area: blue when tracking normally, red when
            // departing/crossing the lane. Hidden when laneFound == false.
            lanePath.reset();
            appendCurve(lanePath, r.leftC2, r.leftC1, r.leftC0, rawTop, rawBottom, true);
            appendCurve(lanePath, r.rightC2, r.rightC1, r.rightC0, rawTop, rawBottom, false);
            lanePath.close();
            laneFill.setColor(warn ? COLOR_LANE_WARN_FILL : COLOR_LANE_FILL);
            canvas.drawPath(lanePath, laneFill);

            laneGlow.setColor(warn ? COLOR_LANE_WARN_GLOW : COLOR_LANE_GLOW);
            laneGlow.setStrokeWidth(dp(12));
            lanePaint.setColor(laneColor);
            lanePaint.setStrokeWidth(dp(3.5f));

            lanePath.reset();
            appendCurve(lanePath, r.leftC2, r.leftC1, r.leftC0, rawTop, rawBottom, true);
            canvas.drawPath(lanePath, laneGlow);
            canvas.drawPath(lanePath, lanePaint);
            lanePath.reset();
            appendCurve(lanePath, r.rightC2, r.rightC1, r.rightC0, rawTop, rawBottom, true);
            canvas.drawPath(lanePath, laneGlow);
            canvas.drawPath(lanePath, lanePaint);

            // lane center tick at the bottom
            float lB = mapRawX(LdwDetector.qEval(r.leftC2, r.leftC1, r.leftC0, rawBottom));
            float rB = mapRawX(LdwDetector.qEval(r.rightC2, r.rightC1, r.rightC0, rawBottom));
            float bottomY = mapRawY(rawBottom);
            float cx = (lB + rB) / 2f;
            lanePaint.setStrokeWidth(dp(2));
            canvas.drawLine(cx - dp(10), bottomY - dp(6), cx + dp(10), bottomY - dp(6), lanePaint);
        }

        if (rulerOn) drawRuler(canvas, w, h, r);

        // --- vehicle / object boxes ---------------------------------------
        java.util.List<VehicleDetector.Detection> dets = vd.detections;
        if (vd.rearCollisionWarning) {
            rearHoldUntil = now + 1200;
            rearTtc = vd.rearTtcSec;
            rearDist = vd.rearDistanceM;
        }
        if (vd.overtakeWarning) {
            overtakeHoldUntil = now + 1200;
            overtakeSide = vd.overtakeSide;
            overtakeTtc = vd.overtakeTtcSec;
        }
        if (vd.cutInWarning) {
            cutInHoldUntil = now + 1200;
            cutInSide = vd.cutInSide;
            cutInTtc = vd.cutInTtcSec;
        }
        boolean rearActive = vd.rearCollisionWarning || now < rearHoldUntil;
        boolean overtakeActive = vd.overtakeWarning || now < overtakeHoldUntil;
        boolean cutInActive = vd.cutInWarning || now < cutInHoldUntil;
        if (r.warning) {
            ldwHoldUntil = now + 1200;
            ldwSide = r.warningSide;
        }

        placedTags.clear();
        if (dets != null) {
            for (VehicleDetector.Detection d : dets) {
                if (d == null) continue;
                float l = mapNormX(d.left), t = mapNormY(d.top);
                float rr = mapNormX(d.right), b = mapNormY(d.bottom);
                if (l > rr) { float tmpX = l; l = rr; rr = tmpX; }
                if (rr - l < dp(4) || b - t < dp(4)) continue;
                boolean highlight = d.rearRisk || d.cutIn || d.overtaking;
                int color = d.rearRisk ? COLOR_BOX_REAR
                        : d.cutIn ? COLOR_BOX_CUTIN
                        : d.overtaking ? COLOR_BOX_OVERTAKE
                        : d.vehicle ? COLOR_BOX : COLOR_PERSON;
                boxPaint.setColor(color);
                boxPaint.setStrokeWidth(highlight ? dp(3.5f) : dp(2.2f));
                boxFill.setColor(d.rearRisk ? 0x26FF4D4F
                        : d.cutIn ? 0x22FF8A3D
                        : d.overtaking ? 0x26FFB020
                        : d.vehicle ? 0x1A4CC9FF : 0x1AFFC857);
                tmpRect.set(l, t, rr, b);
                float rad = dp(8);
                canvas.drawRoundRect(tmpRect, rad, rad, boxFill);
                canvas.drawRoundRect(tmpRect, rad, rad, boxPaint);

                // label tag
                String text = d.label + " " + String.format(java.util.Locale.US, "%.2f", d.score);
                if (d.cutIn && d.cutInTtc > 0) {
                    text += " · cut-in " + String.format(java.util.Locale.US, "%.1fs", d.cutInTtc);
                } else if (highlight && d.ttc > 0) {
                    text += " · " + String.format(java.util.Locale.US, "%.1fs", d.ttc);
                }
                if (highlight && d.vehicle && d.distanceM > 0 && d.distanceM < 120f) {
                    text += " · " + Math.round(d.distanceM) + "m";
                }
                if (highlight) {
                    text += " · " + Math.round(d.risk * 100) + "%";
                }
                tagText.setTextSize(dp(11));
                float tw = tagText.measureText(text) + dp(12);
                float th = dp(19);
                float minTx = vidOX + dp(2);
                float maxTx = Math.max(minTx, vidOX + vidW - tw - dp(2));
                float tagX = Math.max(minTx, Math.min(l, maxTx));
                // Default position: above the box (or inside its bottom edge
                // in compact split-screen panes). Try a few alternatives so
                // closely spaced boxes do not overprint each other's tags.
                float tagY = t - th - dp(2);
                if (tagY < h * 0.085f) tagY = t + dp(2);
                if (compact) {
                    float insideBottom = b - th - dp(4);
                    if (insideBottom > t + dp(2)) tagY = insideBottom;
                }
                float step = th + dp(2);
                float[] candidates = {
                        tagY, tagY - step, tagY - 2f * step,
                        t + dp(2), b + dp(2), t - th - dp(2), b - th - dp(4)
                };
                float placedY = clampTagY(tagY, th, h);
                for (float cy : candidates) {
                    float yy = clampTagY(cy, th, h);
                    tagRectCandidate.set(tagX, yy, tagX + tw, yy + th);
                    if (!overlapsPlacedTag(tagRectCandidate)) {
                        placedY = yy;
                        break;
                    }
                }
                tagY = placedY;
                placedTags.add(new RectF(tagX, tagY, tagX + tw, tagY + th));
                tagPaint.setColor(color);
                tmpRect.set(tagX, tagY, tagX + tw, tagY + th);
                canvas.drawRoundRect(tmpRect, dp(5), dp(5), tagPaint);
                canvas.drawText(text, tagX + dp(6), tagY + th - dp(6), tagText);
            }
        }

        // --- warning banners (priority: rear collision > cut-in > overtake > lane)
        if (rearActive) {
            String text = "REAR COLLISION";
            if (rearTtc > 0) text += String.format(java.util.Locale.US, "  %.1fs", rearTtc);
            if (rearDist > 0) text += String.format(java.util.Locale.US, "  %.0fm", rearDist);
            drawBanner(canvas, w, h, "\u26A0 " + text, COLOR_BANNER_DANGER, 0xFF2A0000);
        } else if (cutInActive) {
            String text = cutInSide < 0 ? "\u25C0 CUT-IN LEFT" : "CUT-IN RIGHT \u25B6";
            if (cutInTtc > 0) text += String.format(java.util.Locale.US, "  %.1fs", cutInTtc);
            drawBanner(canvas, w, h, text, COLOR_BOX_CUTIN, 0xFF1A0D00);
        } else if (overtakeActive) {
            String text = overtakeSide < 0 ? "\u25C0 OVERTAKING LEFT" : "OVERTAKING RIGHT \u25B6";
            if (overtakeTtc > 0) text += String.format(java.util.Locale.US, "  %.1fs", overtakeTtc);
            drawBanner(canvas, w, h, text, COLOR_BANNER, 0xFF1A1200);
        } else if (ldwOn && now < ldwHoldUntil) {
            String text = ldwSide < 0 ? "\u25C0 LANE DEPARTURE" : "LANE DEPARTURE \u25B6";
            drawBanner(canvas, w, h, text, COLOR_BANNER_DANGER, 0xFF2A0000);
        }
    }


    /**
     * Calibration ruler in RAW detector coordinates (GW=320/GH=180 labelled):
     * vertical grid every 40px, horizon line, image centre, learned+manual
     * bias line, and expected lane-width bar. Positions follow the display
     * flip; numbers always show raw detector values for manual tuning.
     */
    private void drawRuler(Canvas canvas, int w, int h, LdwDetector.Result r) {
        float sx = vidW / (float) LdwDetector.GW;
        float sy = vidH / (float) LdwDetector.GH;
        rulerText.setTextSize(dp(9));
        rulerPaint.setColor(0x4DFFFFFF);
        rulerPaint.setStrokeWidth(dp(1f));
        rulerPaint.setPathEffect(new DashPathEffect(new float[]{dp(6), dp(6)}, 0));
        for (int gx = 0; gx <= LdwDetector.GW; gx += 40) {
            float x = mapNormX(gx / (float) LdwDetector.GW);
            canvas.drawLine(x, vidOY, x, vidOY + vidH, rulerPaint);
            canvas.drawText(String.valueOf(gx), x, vidOY + r.horizonY * sy + dp(14), rulerText);
        }
        float hzY = vidOY + r.horizonY * sy;
        rulerPaint.setColor(0xFFFFB020);
        rulerPaint.setPathEffect(null);
        canvas.drawLine(vidOX, hzY, vidOX + vidW, hzY, rulerPaint);
        rulerPaint.setPathEffect(new DashPathEffect(new float[]{dp(6), dp(6)}, 0));
        float cx = mapNormX(160f / (float) LdwDetector.GW);
        rulerPaint.setColor(0x99FFFFFF);
        canvas.drawLine(cx, vidOY, cx, vidOY + vidH, rulerPaint);
        float biasVal = r.centerBias + r.manualBiasAdj;
        float bx = mapNormX((160f + biasVal) / (float) LdwDetector.GW);
        rulerPaint.setColor(0xFF66E3A4);
        canvas.drawLine(bx, vidOY, bx, vidOY + vidH, rulerPaint);
        float halfW = Math.max(10f, (r.refLaneWidthPx + r.manualWidthAdj) / 2f);
        float x1 = mapNormX((160f + biasVal - halfW) / (float) LdwDetector.GW);
        float x2 = mapNormX((160f + biasVal + halfW) / (float) LdwDetector.GW);
        float barY = vidOY + vidH - dp(48);
        rulerPaint.setColor(0xFFFFB020);
        rulerPaint.setPathEffect(null);
        rulerPaint.setStrokeWidth(dp(3));
        canvas.drawLine(Math.min(x1, x2), barY, Math.max(x1, x2), barY, rulerPaint);
        rulerPaint.setStrokeWidth(dp(1f));
        rulerPaint.setPathEffect(new DashPathEffect(new float[]{dp(6), dp(6)}, 0));
        rulerText.setTextSize(dp(11));
        rulerText.setColor(0xFFFFB020);
        String hzText = "HZ " + Math.round(r.horizonY);
        float hzW = rulerText.measureText(hzText) + dp(10);
        float hzTop = Math.max(dp(2), hzY - dp(17));
        tagPaint.setColor(0xCC0A0E14);
        tmpRect.set(dp(6), hzTop, dp(6) + hzW, hzTop + dp(20));
        canvas.drawRoundRect(tmpRect, dp(4), dp(4), tagPaint);
        canvas.drawText(hzText, dp(6) + hzW / 2f, hzTop + dp(15), rulerText);
        rulerText.setColor(0xFF66E3A4);
        canvas.drawText("BIAS " + String.format(java.util.Locale.US, "%+.0f", biasVal),
                bx, barY - dp(26), rulerText);
        rulerText.setColor(0xFFFFB020);
        canvas.drawText("W " + Math.round(r.refLaneWidthPx + r.manualWidthAdj),
                (x1 + x2) / 2f, barY + dp(18), rulerText);
        rulerText.setColor(0xCCFFFFFF);
    }

    private float mapRawX(float rawX) {
        return mapNormX(rawX / (float) LdwDetector.GW);
    }
    private float mapRawY(float rawY) {
        return mapNormY(rawY / (float) LdwDetector.GH);
    }

    /** Append a sampled quadratic lane curve to a path. If forward is true it
     *  runs top->bottom, otherwise bottom->top (for filled polygon closing). */
    private void appendCurve(Path path, float q2, float q1, float q0,
                             float rawTop, float rawBottom, boolean forward) {
        final int n = 24;
        for (int i = 0; i <= n; i++) {
            int k = forward ? i : (n - i);
            float t = k / (float) n;
            float yRaw = rawTop + (rawBottom - rawTop) * t;
            float xRaw = LdwDetector.qEval(q2, q1, q0, yRaw);
            float x = mapRawX(xRaw);
            float y = mapRawY(yRaw);
            if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
        }
    }

    /** Visual indicator for tap-to-mark lane calibration: numbered points,
     *  connecting marked lines and the resulting lane guide + horizon. */
    private void drawLaneCalib(Canvas canvas, int w, int h) {
        float bottomY = mapRawY(176f);
        if (calibGuideValid) {
            float hzRaw = Math.max(24f, Math.min(140f, calibHz));
            float topY = mapRawY(hzRaw);
            float lB = mapRawX(calibAL * 176f + calibBL);
            float rB = mapRawX(calibAR * 176f + calibBR);
            float lT = mapRawX(calibAL * hzRaw + calibBL);
            float rT = mapRawX(calibAR * hzRaw + calibBR);

            lanePath.reset();
            lanePath.moveTo(lB, bottomY);
            lanePath.lineTo(lT, topY);
            lanePath.lineTo(rT, topY);
            lanePath.lineTo(rB, bottomY);
            lanePath.close();
            calibFill.setColor(0x224CC9FF);
            canvas.drawPath(lanePath, calibFill);

            calibPaint.setPathEffect(new DashPathEffect(new float[]{dp(9), dp(6)}, 0));
            calibPaint.setStrokeWidth(dp(2.5f));
            calibPaint.setColor(0xFF4CC9FF);
            canvas.drawLine(lB, bottomY, lT, topY, calibPaint);
            canvas.drawLine(rB, bottomY, rT, topY, calibPaint);
            calibPaint.setPathEffect(null);

            // Guide horizon tick across the marked lane.
            float hx1 = Math.min(lT, rT) - dp(18);
            float hx2 = Math.max(lT, rT) + dp(18);
            calibPaint.setColor(0xCC4CC9FF);
            calibPaint.setStrokeWidth(dp(2f));
            canvas.drawLine(hx1, topY, hx2, topY, calibPaint);
        }

        // Connecting segment between a completed pair (points 1-2 / 3-4).
        for (int pair = 0; pair < 2; pair++) {
            int i0 = pair * 2, i1 = i0 + 1;
            if (calibPtCount <= i1) continue;
            float x0 = mapRawX(calibPts[i0 * 2]), y0 = mapRawY(calibPts[i0 * 2 + 1]);
            float x1 = mapRawX(calibPts[i1 * 2]), y1 = mapRawY(calibPts[i1 * 2 + 1]);
            calibPaint.setPathEffect(new DashPathEffect(new float[]{dp(5), dp(4)}, 0));
            calibPaint.setStrokeWidth(dp(2f));
            calibPaint.setColor(pair == 0 ? 0xCCFFB020 : 0xCC4CC9FF);
            canvas.drawLine(x0, y0, x1, y1, calibPaint);
            calibPaint.setPathEffect(null);
        }

        // Numbered tap markers.
        calibText.setTextSize(dp(10));
        for (int i = 0; i < calibPtCount; i++) {
            float px = mapRawX(calibPts[i * 2]);
            float py = mapRawY(calibPts[i * 2 + 1]);
            int color = i < 2 ? 0xFFFFB020 : 0xFF4CC9FF;
            calibFill.setColor(0xCC0A0E14);
            canvas.drawCircle(px, py, dp(11), calibFill);
            calibPaint.setStrokeWidth(dp(2.5f));
            calibPaint.setColor(color);
            canvas.drawCircle(px, py, dp(11), calibPaint);
            canvas.drawLine(px - dp(16), py, px + dp(16), py, calibPaint);
            canvas.drawLine(px, py - dp(16), px, py + dp(16), calibPaint);
            calibText.setColor(0xFFFFFFFF);
            canvas.drawText(String.valueOf(i + 1), px, py + dp(3.5f), calibText);
        }

        // Instruction pill at the top of the video (top bar hidden in calib mode).
        if (calibPrompt != null && !calibPrompt.isEmpty()) {
            calibText.setTextSize(dp(12));
            float tw = calibText.measureText(calibPrompt);
            float padX = dp(14), padY = dp(8);
            float maxTw = w - dp(24) - padX * 2;
            if (tw > maxTw && maxTw > 0) {
                calibText.setTextSize(calibText.getTextSize() * maxTw / tw);
                tw = calibText.measureText(calibPrompt);
            }
            float left = (w - tw) / 2f - padX;
            float right = (w + tw) / 2f + padX;
            float top = Math.max(dp(8), vidOY + dp(8));
            float bottom = top + calibText.getTextSize() + padY * 2;
            calibFill.setColor(0xE60A0E14);
            tmpRect.set(left, top, right, bottom);
            canvas.drawRoundRect(tmpRect, dp(10), dp(10), calibFill);
            calibPaint.setStyle(Paint.Style.STROKE);
            calibPaint.setStrokeWidth(dp(1.5f));
            calibPaint.setColor(0xCC4CC9FF);
            canvas.drawRoundRect(tmpRect, dp(10), dp(10), calibPaint);
            calibPaint.setStyle(Paint.Style.STROKE);
            calibText.setColor(0xFFEAF7FF);
            canvas.drawText(calibPrompt, w / 2f, bottom - padY - dp(2), calibText);
        }
    }

    // Letterboxed video rect (matches FlippedYuvView fit viewport): in
    // narrow split panes the 16:9 video is letterboxed with black bars and
    // all overlay coordinates map into this rect, staying aligned.
    private float vidOX, vidOY, vidW, vidH;
    private void computeVideoRect(int w, int h) {
        float sc = Math.min(w / 1280f, h / 720f);
        vidW = 1280f * sc; vidH = 720f * sc;
        vidOX = (w - vidW) / 2f; vidOY = (h - vidH) / 2f;
    }
    private float mapNormX(float normX) {
        float px = vidOX + normX * vidW;
        return flipped ? getWidth() - px : px;
    }
    private float mapNormY(float normY) {
        return vidOY + normY * vidH;
    }

    private float clampTagY(float y, float th, int h) {
        float minY = dp(2);
        float maxY = Math.max(minY, h - th - dp(2));
        return y < minY ? minY : (y > maxY ? maxY : y);
    }

    private boolean overlapsPlacedTag(RectF r) {
        for (RectF o : placedTags) {
            if (r.left < o.right && r.right > o.left
                    && r.top < o.bottom && r.bottom > o.top) return true;
        }
        return false;
    }

    /**
     * Covers the camera's burned-in OSD strip (raw bottom-left, mirrored to
     * bottom-right when the view is flipped) and renders the same information
     * upright using the app's GPS speed and current system clock.
     */
    private void drawCameraOsdCover(Canvas canvas) {
        if (vidW < 120f || vidH < 80f) return;
        float rawX0 = 0f, rawX1 = 0.395f, rawY0 = 0.940f, rawY1 = 1.0f;
        float sx0 = mapNormX(rawX0), sx1 = mapNormX(rawX1);
        float left = Math.max(vidOX, Math.min(sx0, sx1));
        float right = Math.min(vidOX + vidW, Math.max(sx0, sx1));
        float top = mapNormY(rawY0);
        float bottom = Math.min(vidOY + vidH, mapNormY(rawY1));
        if (right - left < 8f || bottom - top < 8f) return;

        // Opaque, otherwise the bright burned-in text ghosts through.
        bannerBg.setColor(0xFF0A0E14);
        canvas.drawRect(left, top, right, bottom, bannerBg);

        String speed = hudSpeedKmh < 0
                ? "-- km/h"
                : String.format(java.util.Locale.US, "%.0f km/h", hudSpeedKmh);
        String clock = new java.text.SimpleDateFormat("yyyy/MM/dd HH:mm:ss",
                java.util.Locale.US).format(new java.util.Date());
        String text = speed + "  " + clock;
        float textH = bottom - top;
        float size = Math.max(dp(12), Math.min(dp(18), textH * 0.62f));
        float avail = (right - left) - dp(16);
        // On the flipped (default) view this strip sits bottom-right under
        // the Settings button; keep the clock left-aligned inside the strip
        // so it never runs under the button.
        if (flipped && avail > dp(120)) avail -= dp(96);
        osdText.setTextSize(size);
        float tw = osdText.measureText(text);
        if (tw > avail && tw > 0) {
            osdText.setTextSize(Math.max(dp(10), size * avail / tw));
        }
        osdText.setTextAlign(Paint.Align.LEFT);
        float tx = left + dp(10);
        float baseline = top + textH * 0.72f;
        canvas.drawText(text, tx, baseline, osdText);
    }

    private void drawBanner(Canvas canvas, int w, int h, String text, int bgColor, int textColor) {
        bannerText.setTextSize(h * 0.048f);
        float tw = bannerText.measureText(text);
        float maxTw = w - dp(32);
        if (tw > maxTw && tw > 0) {
            bannerText.setTextSize(bannerText.getTextSize() * maxTw / tw);
            tw = bannerText.measureText(text);
        }
        float padX = dp(20);
        float padY = dp(11);
        float left = (w - tw) / 2f - padX;
        float right = (w + tw) / 2f + padX;
        float top = h * 0.12f;
        float bottom = top + bannerText.getTextSize() + padY * 2;
        bannerBg.setColor(bgColor);
        tmpRect.set(left, top, right, bottom);
        canvas.drawRoundRect(tmpRect, dp(14), dp(14), bannerBg);
        bannerText.setColor(textColor);
        canvas.drawText(text, w / 2f, bottom - padY - dp(2), bannerText);
    }
}
