package com.fvision.localrec;

/**
 * From-scratch lane-departure warning with AI-assisted detection and
 * AUTO-CALIBRATION.
 *
 * Per preview frame (luminance at 320x180):
 *  1. Sobel edges in a full-width near-field ROI (bottom third only, a few
 *     metres behind the vehicle - no scan up to the horizon).
 *  2. Edge column candidates sampled in dense near-field horizontal bands;
 *     lanes wider than the frame are handled via off-frame edge extrapolation.
 *  3. LaneAi (tiny online-learning neural net) scores each candidate as a
 *     lane-line edge vs clutter; it trains itself on every confident fit.
 *  4. Robust line fit (x = a*y + b, outlier rejection) for the left and right
 *     lane edges; their intersection gives the vanishing point / horizon row.
 *  5. Horizon brightness prior from the sky/road row profile validates the fit.
 *  6. Auto-calibration: running weighted medians of horizon row, bottom lane
 *     width and neutral lane-centre offset (camera mounting bias) learned
 *     from stable frames - no manual setup. Confidence grows with scene
 *     quality and sample count; calibrated mode keeps refining slowly.
 *  7. Lane-departure decision uses the calibrated neutral offset and lane
 *     width, so an off-centre camera does not cause a permanent drift bias.
 */
public class LdwDetector {
    public static final int GW = 320;
    public static final int GH = 180;

    private static final int ROI_TOP = 112;
    /** Near-field scan only: roughly the bottom third of the rear view (a few
     *  metres behind the bumper), never all the way up to the horizon. The
     *  overlay uses the same top row so the drawn lane matches the scan area. */
    public static final float SCAN_TOP_Y = 115f;
    /** Band centre rows (y) used to sample lane edge columns. Dense near-field
     *  bands resolve dashed/wide lane lines while ignoring distant clutter. */
    private static final int[] BANDS = {117, 123, 129, 135, 141, 147, 153, 159, 165, 171};
    private static final int BAND_HALF = 2;
    private static final float BOTTOM_Y = 176f;
    private static final float WIDTH_TOP_Y = 117f;
    /** Rows are centred on this y for quadratic lane curves x = q2*u^2 + q1*u + q0
     *  (u = y - Y_CENTER), keeping coefficients numerically small and stable. */
    private static final float Y_CENTER = 146f;
    /** Lane-width acceptance / calibration range. Wide lanes at the bottom of
     *  a close rear camera may exceed the image width itself. */
    private static final float MIN_LANE_WIDTH = 44f;
    private static final float MAX_LANE_WIDTH = 640f;
    /** Allow fitted bottom edges to leave the frame on wide/off-centre lanes. */
    private static final float MAX_LANE_EDGE_OVERHANG = 300f;

    private static final int CALIB_MIN = 24;     // frames for initial calibration (~1-2 s)
    private static final int CALIB_WINDOW = 480; // long rolling window of valid samples;
                                                 // long enough that a lane change/curve
                                                 // cannot drag the median for ~tens of s
    private static final int CALIB_REFINE = 240; // recompute medians rarely once calibrated

    private static final int MAX_CAND = 6;

    public static class Result {
        public volatile boolean laneFound = false;
        public volatile float offsetPx = 0f;      // lane centre - image centre (GW scale)
        public volatile float laneWidthPx = 0f;   // lane width at the bottom of the image
        public volatile float trendPxPerSec = 0f; // outward positive when leaving lane
        public volatile boolean warning = false;
        public volatile int warningSide = 0;      // -1 left, +1 right, 0 none
        // Exposed for overlay drawing (GW-scale coordinates).
        public volatile float leftBottomX = 0f;
        public volatile float rightBottomX = 0f;
        public volatile float leftTopX = 0f;
        public volatile float rightTopX = 0f;
        /** Quadratic lane curves in raw GW/GH coords: x = q2*u^2 + q1*u + q0,
         *  u = y - 136. Used by the HUD to draw curved filled lane areas. */
        public volatile float leftC2 = 0f, leftC1 = 0f, leftC0 = 0f;
        public volatile float rightC2 = 0f, rightC1 = 0f, rightC0 = 0f;
        public volatile boolean laneCurved = false;
        // Auto-calibration state.
        public volatile boolean calibrated = false;
        public volatile float calibProgress = 0f;  // 0..1 sample progress
        public volatile float calibConfidence = 0f; // 0..1 quality-weighted confidence
        public volatile int calibSamples = 0;
        public volatile float horizonY = 88f;      // vanishing-point row
        public volatile float horizonPrior = -1f;  // sky/road brightness boundary (-1 none)
        public volatile float centerBias = 0f;     // neutral lane-centre offset (mounting bias)
        public volatile float refLaneWidthPx = 170f;
        // AI state.
        public volatile float aiLaneProb = 0.5f;   // mean AI probability on accepted lane edges
        public volatile long aiSamples = 0;
        public volatile float aiLoss = 0f;
        public volatile float sceneQuality = 0f;   // 0..1 frame quality score
        // Fit diagnostics for calibration tuning (stage: 0 no-fit, 1 width/hz
        // reject, 2 offset reject, 3 accepted).
        public volatile int diagBands = 0;
        public volatile int diagStage = 0;
        public volatile float diagWidth = 0f;
        public volatile float diagHz = -1f;
        public volatile float manualBiasAdj = 0f;
        public volatile float manualWidthAdj = 0f;
        /** True for a short coasted-lane publication after a fresh fit fails. */
        public volatile boolean laneCoasted = false;
        /** Geometry usable by object fusion (fresh fit or short coast). */
        public volatile boolean geometryValid = false;
        /** Confidence of current/coasted geometry, 0..1. */
        public volatile float laneConfidence = 0f;
        /** Age of the fitted lane geometry in ms. */
        public volatile long fitAgeMs = 0;
        /** Row (GH scale) at which leftTop/rightTop endpoints were evaluated. */
        public volatile float fitTopY = 88f;
    }

    private int priorSkip = 0;
    private float lastPrior = -1f;
    private float smoothedOffset = 0f;
    private boolean hasSmoothed = false;
    // Last confident lane-line fit, used to keep the AI learning on frames
    // where the geometric fit temporarily fails (curves, occlusion).
    private float lastL2 = 0f, lastL1 = 0f, lastL0 = 0f;
    private float lastR2 = 0f, lastR1 = 0f, lastR0 = 0f;
    private boolean hasLastFit = false;
    private float lastFitWidth = 0f;
    private float lastFitTopY = 88f;
    private float lastFitConfidence = 0f;
    private long lastFitMs = 0;
    private int stableStreak = 0;
    private long lastTimeMs = 0;
    private int warnStreak = 0;
    private final Result result = new Result();

    // Reusable buffers (single consumer thread).
    private final float[] mag = new float[GW * GH];
    private final int[] hist = new int[GW];
    private final int[][] histKeep = new int[BANDS.length][GW];
    private final LaneAi ai = new LaneAi();
    private final float[] feat = new float[LaneAi.N_IN];
    private final int[][] candX = new int[BANDS.length][MAX_CAND];
    private final float[][] candScore = new float[BANDS.length][MAX_CAND];
    private final float[][] candEff = new float[BANDS.length][MAX_CAND];
    private final int[] candN = new int[BANDS.length];
    private final int[] fitLX = new int[BANDS.length];
    private final int[] fitRX = new int[BANDS.length];
    private final float[] fitLW = new float[BANDS.length];
    private final float[] fitRW = new float[BANDS.length];

    // Auto-calibration state.
    private final float[] hzBuf = new float[CALIB_WINDOW];
    private final float[] wBuf = new float[CALIB_WINDOW];
    private final float[] offBuf = new float[CALIB_WINDOW];
    private final float[] qBuf = new float[CALIB_WINDOW];
    private int bufPos = 0;
    private int bufCount = 0;
    private int sinceRefine = 0;
    private boolean calibrated = false;
    private float horizonY = 88f;
    private float centerBias = 0f;
    private float refLaneWidth = 170f;
    private float calibConfidence = 0f;
    // Manual calibration adjustments (Settings UI, persisted by app):
    // horizonAdj shifts hz validation + overlay horizon, biasAdj shifts the
    // effective lane-centre bias, widthAdj shifts width validation range,
    // sens is the edge-threshold factor (default 1.5).
    private float manualHorizonAdj = 0f, manualBiasAdj = 0f, manualWidthAdj = 0f;
    private float manualSens = 1.5f;

    public Result getResult() { return result; }

    /** Forget learned calibration (e.g. camera re-mounted). AI weights are kept. */
    public void resetCalibration() {
        bufPos = 0;
        bufCount = 0;
        sinceRefine = 0;
        calibrated = false;
        horizonY = 88f;
        centerBias = 0f;
        refLaneWidth = 170f;
        calibConfidence = 0f;
        hasSmoothed = false;
        hasLastFit = false;
        stableStreak = 0;
        warnStreak = 0;
        result.calibrated = false;
        result.calibProgress = 0f;
        result.calibConfidence = 0f;
        result.calibSamples = 0;
    }

    /** Persist / restore the online-learned lane-edge classifier. */
    public String exportAiState() { return ai.exportState(); }
    public void importAiState(String state) { ai.importState(state); }
    public long aiSampleCount() { return ai.samples(); }

    /** GPS ego speed (km/h, -1 unknown) fed by MainActivity; used to avoid
     *  collecting calibration/training samples while parked. */
    private float egoSpeedKmh = -1f;
    public void setEgoSpeedKmh(float kmh) { egoSpeedKmh = kmh; }

    public void setManualParams(float horizonAdj, float biasAdj, float widthAdj, float sens) {
        manualHorizonAdj = horizonAdj;
        manualBiasAdj = biasAdj;
        manualWidthAdj = widthAdj;
        manualSens = sens;
    }
    public float aiLossValue() { return ai.loss(); }

    /** Export validated calibration (params + rolling sample window). */
    public String exportCalibState() {
        StringBuilder sb = new StringBuilder("v1");
        sb.append(';').append(horizonY).append(';').append(centerBias).append(';')
          .append(refLaneWidth).append(';').append(calibConfidence).append(';')
          .append(calibrated ? 1 : 0).append(';').append(bufCount).append(';').append(bufPos);
        for (int i = 0; i < bufCount; i++) {
            sb.append(';').append(hzBuf[i]).append(',').append(wBuf[i]).append(',')
              .append(offBuf[i]).append(',').append(qBuf[i]);
        }
        return sb.toString();
    }

    /** Restore validated calibration exported by exportCalibState(). */
    public void importCalibState(String state) {
        if (state == null || state.isEmpty()) return;
        try {
            String[] parts = state.split(";");
            if (parts.length < 8 || !"v1".equals(parts[0])) return;
            float nh = Float.parseFloat(parts[1]);
            float nb = Float.parseFloat(parts[2]);
            float nw = Float.parseFloat(parts[3]);
            float nc = Float.parseFloat(parts[4]);
            boolean ncal = "1".equals(parts[5]);
            int ncount = Integer.parseInt(parts[6]);
            int npos = Integer.parseInt(parts[7]);
            if (ncount < 0 || ncount > CALIB_WINDOW) return;
            if (parts.length < 8 + ncount) return;
            float[] nhz = new float[CALIB_WINDOW];
            float[] nwt = new float[CALIB_WINDOW];
            float[] nv = new float[CALIB_WINDOW];
            float[] nq = new float[CALIB_WINDOW];
            for (int i = 0; i < ncount; i++) {
                String[] q = parts[8 + i].split(",");
                if (q.length != 4) return;
                nhz[i] = Float.parseFloat(q[0]);
                nwt[i] = Float.parseFloat(q[1]);
                nv[i] = Float.parseFloat(q[2]);
                nq[i] = Float.parseFloat(q[3]);
            }
            horizonY = clamp(nh, 45f, 112f);
            refLaneWidth = clamp(nw, MIN_LANE_WIDTH, MAX_LANE_WIDTH);
            centerBias = clamp(nb, -0.35f * refLaneWidth, 0.35f * refLaneWidth);
            calibConfidence = clamp(nc, 0f, 1f);
            calibrated = ncal && ncount >= CALIB_MIN;
            bufCount = ncount;
            bufPos = Math.max(0, Math.min(CALIB_WINDOW - 1, npos));
            System.arraycopy(nhz, 0, hzBuf, 0, CALIB_WINDOW);
            System.arraycopy(nwt, 0, wBuf, 0, CALIB_WINDOW);
            System.arraycopy(nv, 0, offBuf, 0, CALIB_WINDOW);
            System.arraycopy(nq, 0, qBuf, 0, CALIB_WINDOW);
            sinceRefine = 0;
            result.calibrated = calibrated;
            result.calibProgress = calibrated ? 1f : Math.min(1f, bufCount / (float) CALIB_MIN);
            result.calibConfidence = calibConfidence;
            result.calibSamples = bufCount;
        } catch (Throwable ignored) {
            // keep current calibration on malformed state
        }
    }

    /** @param lum luminance pixels at GW*GH (0-255), row-major */
    public Result process(int[] lum, long nowMs) {
        // --- 1) Sobel |gx| + |gy| in the ROI ------------------------------
        double sum = 0;
        int cnt = 0;
        for (int y = ROI_TOP + 1; y < GH - 1; y++) {
            // Full-width near-field ROI: wide lanes can enter/exit the frame
            // at the edges rather than converging inside a narrow trapezoid.
            for (int x = 1; x <= GW - 2; x++) {
                int i = y * GW + x;
                int gx = -lum[i - GW - 1] - 2 * lum[i - 1] - lum[i + GW - 1]
                        + lum[i - GW + 1] + 2 * lum[i + 1] + lum[i + GW + 1];
                int gy = -lum[i - GW - 1] - 2 * lum[i - GW] - lum[i - GW + 1]
                        + lum[i + GW - 1] + 2 * lum[i + GW] + lum[i + GW + 1];
                float m = Math.abs(gx) + Math.abs(gy);
                mag[i] = m;
                sum += m;
                cnt++;
            }
        }

        // --- horizon brightness prior (sky/road boundary) -----------------
        // Computed every 2nd frame (only gates/blends calibration samples;
        // halving its cost matters on the weak headunit CPU).
        float prior = lastPrior;
        float priorStrength = 0f;
        if ((priorSkip++ & 1) == 0) {
        for (int y = 48; y <= 102; y++) {
            float top = 0, bot = 0;
            int n = 0;
            for (int yy = y - 4; yy < y; yy++) {
                int row = yy * GW;
                for (int x = 70; x < 250; x += 2) { top += lum[row + x] & 0xFF; n++; }
            }
            for (int yy = y; yy < y + 4; yy++) {
                int row = yy * GW;
                for (int x = 70; x < 250; x += 2) { bot += lum[row + x] & 0xFF; }
            }
            float diff = top / Math.max(1, n) - bot / Math.max(1, n);
            float a = Math.abs(diff);
            if (a > priorStrength) { priorStrength = a; prior = y; }
        }
        if (priorStrength < 18f) prior = -1f;
        lastPrior = prior;
        } else {
            prior = lastPrior;
        }
        result.horizonPrior = prior;
        result.aiSamples = ai.samples();
        result.aiLoss = ai.loss();

        if (cnt == 0) { noLane(nowMs); return result; }
        double mean = sum / cnt;
        double var = 0;
        for (int y = ROI_TOP + 1; y < GH - 1; y += 3) {
            for (int x = 1; x <= GW - 2; x += 3) {
                double d = mag[y * GW + x] - mean;
                var += d * d;
            }
        }
        double std = Math.sqrt(var / Math.max(1, cnt / 3));
        float thr = (float) (mean + manualSens * std);

        // --- 2) candidate edge columns per band + 3) AI scoring -----------
        java.util.Arrays.fill(fitLX, -1);
        java.util.Arrays.fill(fitRX, -1);
        java.util.Arrays.fill(fitLW, 0f);
        java.util.Arrays.fill(fitRW, 0f);
        boolean havePred = hasLastFit && lastFitMs > 0 && nowMs >= lastFitMs
                && (nowMs - lastFitMs) <= 1500;
        boolean aiReady = ai.isReady();
        // Reject candidate edges whose peak gradient is barely above the image
        // gradient mean (noise/texture only, e.g. blank or featureless frames).
        float edgeGate = Math.max(30f, (float) mean * 4.0f);
        for (int bi = 0; bi < BANDS.length; bi++) {
            int yC = BANDS[bi];
            java.util.Arrays.fill(hist, 0);
            int yFrom = Math.max(ROI_TOP + 1, yC - BAND_HALF);
            int yTo = Math.min(GH - 2, yC + BAND_HALF);
            int rows = Math.max(1, yTo - yFrom + 1);
            for (int y = yFrom; y <= yTo; y++) {
                int row = y * GW;
                for (int x = 1; x < GW - 1; x++) {
                    if (mag[row + x] > thr) hist[x]++;
                }
            }
            System.arraycopy(hist, 0, histKeep[bi], 0, GW);
            int nRaw = collectCandidates(hist, 2, GW - 3, MAX_CAND, candX[bi], candScore[bi]);
            int nCand = 0;
            for (int k = 0; k < nRaw; k++) {
                int x = candX[bi][k];
                float peak = 0f;
                for (int y = yFrom; y <= yTo; y++) {
                    float mv = mag[y * GW + x];
                    if (mv > peak) peak = mv;
                }
                if (peak < edgeGate) continue;
                candX[bi][nCand] = x;
                candScore[bi][nCand] = candScore[bi][k];
                nCand++;
            }
            candN[bi] = nCand;
            if (nCand == 0) continue;

            float predL = 0f, predR = 0f;
            boolean bandPred = false;
            if (havePred) {
                predL = qEval(lastL2, lastL1, lastL0, yC);
                predR = qEval(lastR2, lastR1, lastR0, yC);
                if (predR - predL > 16f) bandPred = true;
            }
            for (int k = 0; k < nCand; k++) {
                int x = candX[bi][k];
                float prob = ai.predict(laneFeatures(lum, x, yC, candScore[bi][k] / rows));
                float eff = aiReady ? candScore[bi][k] * (0.6f + 0.8f * prob)
                        : candScore[bi][k];
                // Temporal consistency vs the last confident fit (strong once
                // calibrated, mild during acquisition): transient edges such
                // as the following vehicle's outline are deprioritised.
                if (bandPred) {
                    float d = Math.min(Math.abs(x - predL), Math.abs(x - predR));
                    float tf = d < 8f ? 1.15f : d < 20f ? 1.0f : d < 40f ? 0.85f : 0.65f;
                    eff *= calibrated ? tf : (0.35f + 0.65f * tf);
                }
                candEff[bi][k] = eff;
            }

            // Reference lane-edge positions for this band: either the temporal
            // prediction from the last confident fit, or the calibrated
            // perspective prior (vanishing point + lane centre bias + width).
            if (bandPred) {
                selectBand(bi, nCand, predL, predR,
                        clamp(0.22f * lastFitWidth + 10f, 16f, 64f));
            } else {
                float hzRef = calibrated ? horizonY : 88f + manualHorizonAdj;
                float tY = clamp((yC - hzRef) / Math.max(12f, BOTTOM_Y - hzRef), 0.08f, 1.15f);
                float expC = 160f + (centerBias + manualBiasAdj) * tY;
                float halfW = expectedHalfWidth(tY);
                selectBand(bi, nCand, expC - halfW, expC + halfW,
                        initialSearchGate(halfW, tY));
            }
        }

        // --- 4) robust curved fit (quadratic, with straight fallback) --------
        float[] fitL = fitLaneBoundary(fitLX, fitLW, BANDS);
        float[] fitR = fitLaneBoundary(fitRX, fitRW, BANDS);
        boolean ok = fitL != null && fitR != null;
        if (!ok && havePred) {
            // The temporal prediction may be stale after an abrupt lane shift:
            // retry with the geometric perspective prior in the same frame.
            java.util.Arrays.fill(fitLX, -1);
            java.util.Arrays.fill(fitRX, -1);
            java.util.Arrays.fill(fitLW, 0f);
            java.util.Arrays.fill(fitRW, 0f);
            float hzRef = calibrated ? horizonY : 88f + manualHorizonAdj;
            for (int bi = 0; bi < BANDS.length; bi++) {
                int nCand = candN[bi];
                if (nCand == 0) continue;
                int yC = BANDS[bi];
                float tY = clamp((yC - hzRef) / Math.max(12f, BOTTOM_Y - hzRef), 0.08f, 1.15f);
                float expC = 160f + (centerBias + manualBiasAdj) * tY;
                float halfW = expectedHalfWidth(tY);
                selectBand(bi, nCand, expC - halfW, expC + halfW,
                        initialSearchGate(halfW, tY));
            }
            fitL = fitLaneBoundary(fitLX, fitLW, BANDS);
            fitR = fitLaneBoundary(fitRX, fitRW, BANDS);
            ok = fitL != null && fitR != null;
        }
        int inlL = ok ? countCurveInliers(fitLX, BANDS, fitL[0], fitL[1], fitL[2]) : 0;
        int inlR = ok ? countCurveInliers(fitRX, BANDS, fitR[0], fitR[1], fitR[2]) : 0;
        result.diagBands = inlL + inlR;
        if (!ok) { result.diagStage = 0; result.diagWidth = 0; result.diagHz = -1; }
        float l2 = 0, l1 = 0, l0 = 0, r2 = 0, r1 = 0, r0 = 0;
        if (ok) {
            l2 = fitL[0]; l1 = fitL[1]; l0 = fitL[2];
            r2 = fitR[0]; r1 = fitR[1]; r0 = fitR[2];
            // Lane boundaries must still open outward near the bottom. Use the
            // local slope of each curve at BOTTOM_Y instead of a straight slope.
            float opening = qSlope(r2, r1, r0, BOTTOM_Y) - qSlope(l2, l1, l0, BOTTOM_Y);
            ok = opening > 0.08f && opening < 8f;
        }
        // Gentle temporal smoothing when the new fit is consistent with the
        // previous one: stabilises sparse/dashed frames without lagging a lane
        // change (large jumps bypass smoothing).
        if (ok && havePred) {
            float xLB0 = qEval(l2, l1, l0, BOTTOM_Y), xRB0 = qEval(r2, r1, r0, BOTTOM_Y);
            float pLB = qEval(lastL2, lastL1, lastL0, BOTTOM_Y);
            float pRB = qEval(lastR2, lastR1, lastR0, BOTTOM_Y);
            float tol = Math.max(18f, 0.22f * lastFitWidth);
            if (Math.abs(xLB0 - pLB) <= tol && Math.abs(xRB0 - pRB) <= tol) {
                float sl2 = 0.65f * l2 + 0.35f * lastL2;
                float sl1 = 0.65f * l1 + 0.35f * lastL1;
                float sl0 = 0.65f * l0 + 0.35f * lastL0;
                float sr2 = 0.65f * r2 + 0.35f * lastR2;
                float sr1 = 0.65f * r1 + 0.35f * lastR1;
                float sr0 = 0.65f * r0 + 0.35f * lastR0;
                float op2 = qSlope(sr2, sr1, sr0, BOTTOM_Y)
                        - qSlope(sl2, sl1, sl0, BOTTOM_Y);
                if (op2 > 0.08f && op2 < 8f) {
                    l2 = sl2; l1 = sl1; l0 = sl0;
                    r2 = sr2; r1 = sr1; r0 = sr0;
                }
            }
        }

        result.calibrated = calibrated;
        result.calibProgress = calibrated ? 1f : Math.min(1f, bufCount / (float) CALIB_MIN);
        result.calibConfidence = calibConfidence;
        result.calibSamples = bufCount;
        result.horizonY = horizonY + manualHorizonAdj;
        result.manualBiasAdj = manualBiasAdj; result.manualWidthAdj = manualWidthAdj;
        result.centerBias = centerBias;
        result.refLaneWidthPx = refLaneWidth;

        if (ok) {
            float xLB = qEval(l2, l1, l0, BOTTOM_Y);
            float xRB = qEval(r2, r1, r0, BOTTOM_Y);
            float width = xRB - xLB;
            float hz = curveHorizonY(l2, l1, l0, r2, r1, r0, result.horizonY);
            float widthTop = qEval(r2, r1, r0, WIDTH_TOP_Y) - qEval(l2, l1, l0, WIDTH_TOP_Y);
            float widthMid = qEval(r2, r1, r0, Y_CENTER) - qEval(l2, l1, l0, Y_CENTER);
            result.diagBands = inlL + inlR;
            result.diagWidth = width;
            result.diagHz = Float.isNaN(hz) ? -1f : hz;
            result.diagStage = 1;
            if (Float.isNaN(hz) || width < Math.max(24f, MIN_LANE_WIDTH + manualWidthAdj)
                    || width > MAX_LANE_WIDTH + manualWidthAdj
                    || hz < 35f + manualHorizonAdj || hz > 115f + manualHorizonAdj
                    || widthTop < 8f || widthMid < 8f
                    || xLB < -MAX_LANE_EDGE_OVERHANG || xRB > GW + MAX_LANE_EDGE_OVERHANG) {
                ok = false;
            } else {
                float rawOff = (xLB + xRB) / 2f - GW / 2f;
                // Geometric plausibility: lane centre must stay near the vehicle
                // (allowing drifting up to ~0.65 lane widths from calibrated centre).
                if (Math.abs(rawOff - (centerBias + manualBiasAdj)) > width * 0.65f) { ok = false; result.diagStage = 2; }
                else {
                    // --- 5) calibration sample (skip if horizon cue disagrees)
                    boolean horizonOk = prior <= 0 || Math.abs(hz - prior) <= 48f;
                    // scene quality: fit support + edge contrast + AI agreement
                    float support = (inlL + inlR) / (2f * BANDS.length);
                    float contrast = (float) Math.max(0f, Math.min(1f, (thr / (mean + 1.0) - 1f) / 2.2f));
                    lastL2 = l2; lastL1 = l1; lastL0 = l0;
                    lastR2 = r2; lastR1 = r1; lastR0 = r0;
                    hasLastFit = true;
                    boolean speedOk = egoSpeedKmh > 8f; // unknown(parked/no-fix) must not collect
                    // Stable-road gate: only learn calibration from sustained,
                    // low-trend fits so a lane change in progress cannot drag
                    // centerBias onto the new lane.
                    float candOff = rawOff - (centerBias + manualBiasAdj);
                    long candDt = lastTimeMs == 0 ? 100 : Math.max(1, nowMs - lastTimeMs);
                    float candTrend = hasSmoothed
                            ? (candOff - smoothedOffset) * 1000f / candDt : 0f;
                    boolean stableNow = support >= 0.45f && Math.abs(candTrend) <= 55f;
                    stableStreak = stableNow ? stableStreak + 1 : 0;
                    boolean collectOk = horizonOk && speedOk && stableStreak >= 6;
                    float aiProb = trainAi(lum, l2, l1, l0, r2, r1, r0, speedOk);

                    if (collectOk) {
                        float hzSample = prior > 0 ? (0.85f * hz + 0.15f * prior) : hz;
                        float quality = clamp(0.45f * support + 0.35f * contrast + 0.20f * aiProb, 0f, 1f);
                        result.sceneQuality = quality;
                        collectCalibrationSample(hzSample, width, rawOff, quality);
                    } else {
                        result.sceneQuality = 0f;
                    }
                    result.aiLaneProb = aiProb;

                    float offset = rawOff - (centerBias + manualBiasAdj);
                    long dtMs = lastTimeMs == 0 ? 100 : Math.max(1, nowMs - lastTimeMs);
                    float trend = 0f;
                    if (hasSmoothed) {
                        trend = (offset - smoothedOffset) * 1000f / dtMs;
                    } else {
                        smoothedOffset = offset;
                        hasSmoothed = true;
                    }
                    smoothedOffset += 0.35f * (offset - smoothedOffset);
                    lastTimeMs = nowMs;

                    result.laneFound = true;
                    result.diagStage = 3;
                    result.offsetPx = smoothedOffset;
                    result.laneWidthPx = width;
                    result.trendPxPerSec = trend;
                    float topY = Math.max(30f, Math.min(150f, horizonY + manualHorizonAdj));
                    result.leftC2 = l2; result.leftC1 = l1; result.leftC0 = l0;
                    result.rightC2 = r2; result.rightC1 = r1; result.rightC0 = r0;
                    result.laneCurved = Math.abs(l2) > 0.0015f || Math.abs(r2) > 0.0015f;
                    result.leftBottomX = qEval(l2, l1, l0, GH - 2);
                    result.rightBottomX = qEval(r2, r1, r0, GH - 2);
                    result.leftTopX = qEval(l2, l1, l0, topY);
                    result.rightTopX = qEval(r2, r1, r0, topY);

                    // --- 6) departure decision ------------------------
                    float offAbs = Math.abs(smoothedOffset);
                    boolean outward = Math.signum(trend) == Math.signum(smoothedOffset);
                    boolean warn = (offAbs > width * 0.38f)
                            || (offAbs > width * 0.26f && outward && Math.abs(trend) > 12f);
                    if (warn) warnStreak++;
                    else warnStreak = 0;
                    result.warning = warnStreak >= 2;
                    // offset > 0 means lane centre appears right of the image centre.
                    // In a mirrored rear view that means the car sits left of the lane
                    // centre, i.e. drifting toward the LEFT line.
                    int rawSide = smoothedOffset > 0 ? -1 : 1;
                    result.warningSide = result.warning ? (AdasConfig.MIRRORED ? rawSide : -rawSide) : 0;
                    result.calibrated = calibrated;
                    result.calibProgress = calibrated ? 1f : Math.min(1f, bufCount / (float) CALIB_MIN);
                    result.calibConfidence = calibConfidence;
                    result.calibSamples = bufCount;
                    result.horizonY = horizonY + manualHorizonAdj;
        result.manualBiasAdj = manualBiasAdj; result.manualWidthAdj = manualWidthAdj;
                    result.centerBias = centerBias;
                    result.refLaneWidthPx = refLaneWidth;
                    result.aiSamples = ai.samples();
                    result.aiLoss = ai.loss();
                    float fitConf = clamp(0.20f + 0.35f * support + 0.20f * contrast
                            + 0.20f * aiProb + (calibrated ? 0.05f : 0f), 0f, 1f);
                    lastFitWidth = width;
                    lastFitTopY = topY;
                    lastFitConfidence = fitConf;
                    lastFitMs = nowMs;
                    result.laneCoasted = false;
                    result.geometryValid = true;
                    result.laneConfidence = fitConf;
                    result.fitAgeMs = 0;
                    result.fitTopY = topY;
                    return result;
                }
            }
        }
        // Keep learning from calibrated expectations even when this frame's
        // geometric fit failed, so the classifier never goes stale.
        if (calibrated && hasLastFit && nowMs >= lastFitMs && nowMs - lastFitMs <= 1500
                && egoSpeedKmh > 8f) trainAiFromPredicted(lum, thr);
        if (!noLane(nowMs)) {
            // short-lived coasted geometry published by noLane()
        }
        return result;
    }

    /** Search half-width around an expected lane edge during acquisition.
     *  Slightly wider than the width prior so wide lanes are still captured. */
    private static float initialSearchGate(float halfW, float tY) {
        float maxHalf = 0.5f * MAX_LANE_WIDTH * tY;
        float wideGate = Math.max(0f, maxHalf - halfW) + 40f;
        return clamp(Math.max(0.65f * halfW + 70f, wideGate), 80f, 180f);
    }

    private float expectedHalfWidth(float tY) {
        float w = Math.max(MIN_LANE_WIDTH, refLaneWidth + manualWidthAdj);
        return 0.5f * w * tY;
    }

    /** Chooses the left and right lane-edge candidate for one band near the
     *  reference edges. Left and right are selected independently so a
     *  missing/dashed line on one side never discards the other side. */
    private void selectBand(int bi, int nCand, float refL, float refR, float gate) {
        int bL = -1, bR = -1;
        float sL = -1e9f, sR = -1e9f;
        for (int k = 0; k < nCand; k++) {
            int x = candX[bi][k];
            float eff = candEff[bi][k];
            float dL = Math.abs(x - refL);
            float dR = Math.abs(x - refR);
            if (dL <= gate && dL <= dR) {
                float s = eff - 0.30f * dL;
                if (s > sL) { sL = s; bL = k; }
            } else if (dR <= gate) {
                float s = eff - 0.30f * dR;
                if (s > sR) { sR = s; bR = k; }
            }
        }
        if (bL >= 0) { fitLX[bi] = candX[bi][bL]; fitLW[bi] = Math.max(1f, candEff[bi][bL]); }
        if (bR >= 0) { fitRX[bi] = candX[bi][bR]; fitRW[bi] = Math.max(1f, candEff[bi][bR]); }
    }

    /** Publishes a short-lived coasted lane (<=700ms) after a fresh fit.
     *  Returns true when coasted geometry was published. */
    private boolean publishCoastedLane(long nowMs) {
        if (!calibrated || !hasLastFit) return false;
        long age = nowMs - lastFitMs;
        if (age < 0 || age > 700) return false;
        result.laneFound = false;
        result.warning = false;
        result.warningSide = 0;
        result.laneCoasted = true;
        result.geometryValid = true;
        result.laneConfidence = lastFitConfidence * (1f - 0.5f * (age / 700f));
        result.fitAgeMs = age;
        result.fitTopY = lastFitTopY;
        result.offsetPx = smoothedOffset;
        result.laneWidthPx = lastFitWidth;
        result.trendPxPerSec = 0f;
        result.leftC2 = lastL2; result.leftC1 = lastL1; result.leftC0 = lastL0;
        result.rightC2 = lastR2; result.rightC1 = lastR1; result.rightC0 = lastR0;
        result.laneCurved = Math.abs(lastL2) > 0.0015f || Math.abs(lastR2) > 0.0015f;
        result.leftBottomX = qEval(lastL2, lastL1, lastL0, GH - 2);
        result.rightBottomX = qEval(lastR2, lastR1, lastR0, GH - 2);
        result.leftTopX = qEval(lastL2, lastL1, lastL0, lastFitTopY);
        result.rightTopX = qEval(lastR2, lastR1, lastR0, lastFitTopY);
        result.diagStage = 4;
        warnStreak = 0;
        return true;
    }

    private boolean noLane(long nowMs) {
        if (publishCoastedLane(nowMs)) return true;
        result.laneFound = false;
        result.warning = false;
        result.warningSide = 0;
        result.trendPxPerSec = 0f;
        result.offsetPx = 0f;
        result.laneWidthPx = 0f;
        result.laneCoasted = false;
        result.geometryValid = false;
        result.laneConfidence = 0f;
        result.fitAgeMs = 0;
        result.calibrated = calibrated;
        result.horizonY = horizonY + manualHorizonAdj;
        result.manualBiasAdj = manualBiasAdj; result.manualWidthAdj = manualWidthAdj;
        result.centerBias = centerBias;
        result.refLaneWidthPx = refLaneWidth;
        result.aiSamples = ai.samples();
        result.aiLoss = ai.loss();
        warnStreak = 0;
        hasSmoothed = false;
        stableStreak = 0;
        return false;
    }

    // ---- candidate extraction + AI features -------------------------------

    /** Greedy local-maxima picker; returns up to maxN columns separated by >= 6 px. */
    private int collectCandidates(int[] h, int from, int to, int maxN, int[] outX, float[] outScore) {
        if (from < 2) from = 2;
        if (to > GW - 3) to = GW - 3;
        int count = 0;
        for (int k = 0; k < maxN; k++) {
            int bestX = -1, bestScore = 0;
            for (int x = from; x <= to; x++) {
                int s = h[x - 1] + h[x] + h[x + 1];
                if (s < 4 || s <= bestScore) continue;
                if (s < h[x - 2] + h[x - 1] + h[x]) continue;
                if (s < h[x] + h[x + 1] + h[x + 2]) continue;
                boolean close = false;
                for (int q = 0; q < count; q++) {
                    if (Math.abs(outX[q] - x) < 6) { close = true; break; }
                }
                if (close) continue;
                bestScore = s;
                bestX = x;
            }
            if (bestX < 0) break;
            outX[count] = bestX;
            outScore[count] = bestScore;
            count++;
        }
        return count;
    }

    /** 8 normalised features of a candidate edge column (uses shared feat[]). */
    private float[] laneFeatures(int[] lum, int x, int y, float histScoreNorm) {
        if (x < 2) x = 2;
        if (x > GW - 3) x = GW - 3;
        if (y < 2) y = 2;
        if (y > GH - 3) y = GH - 3;
        int i = y * GW + x;
        float gx = -lum[i - GW - 1] - 2f * lum[i - 1] - lum[i + GW - 1]
                + lum[i - GW + 1] + 2f * lum[i + 1] + lum[i + GW + 1];
        float gy = -lum[i - GW - 1] - 2f * lum[i - GW] - lum[i - GW + 1]
                + lum[i + GW - 1] + 2f * lum[i + GW] + lum[i + GW + 1];
        float agx = Math.abs(gx), agy = Math.abs(gy);
        feat[0] = Math.min(1f, histScoreNorm);
        feat[1] = Math.min(1f, mag[i] / 1024f);
        feat[2] = agx / (agx + agy + 1e-3f);              // horizontal-gradient dominance
        feat[3] = (lum[i] & 0xFF) / 255f;                 // local brightness
        float nb = ((lum[y * GW + Math.max(0, x - 5)] & 0xFF)
                + (lum[y * GW + Math.min(GW - 1, x + 5)] & 0xFF)) * 0.5f;
        feat[4] = clamp(((lum[i] & 0xFF) - nb + 128f) / 256f, 0f, 1f); // brighter than surroundings
        int cont = 0;
        for (int dy = -2; dy <= 2; dy++) {
            int yy = y + dy;
            if (yy < 0 || yy >= GH) continue;
            if (mag[yy * GW + x] > 60f) cont++;
        }
        feat[5] = cont / 5f;                              // vertical continuity
        feat[6] = 1f - Math.abs(x - 160) / 160f;          // centre prior
        feat[7] = (y - 100) / 80f;                        // image row position
        return feat;
    }

    /** Self-supervised update on a confident fit; returns mean AI prob on lane edges. */
    private float trainAi(int[] lum, float l2, float l1, float l0,
                          float r2, float r1, float r0, boolean doTrain) {
        float probSum = 0f;
        int probN = 0;
        for (int bi = 0; bi < BANDS.length; bi++) {
            int yC = BANDS[bi];
            int xl = clampInt(Math.round(qEval(l2, l1, l0, yC)), 6, GW - 7);
            int xr = clampInt(Math.round(qEval(r2, r1, r0, yC)), 6, GW - 7);
            // positives: lane edge columns predicted by the geometric fit,
            // scored with the ACTUAL histogram feature (no synthetic shortcut).
            float hsL = (histKeep[bi][xl - 1] + histKeep[bi][xl] + histKeep[bi][xl + 1])
                    / (2f * BAND_HALF + 1f);
            float hsR = (histKeep[bi][xr - 1] + histKeep[bi][xr] + histKeep[bi][xr + 1])
                    / (2f * BAND_HALF + 1f);
            // Edge evidence in a 5-column window around the predicted edge
            // (covers Sobel peaks on either side of a stripe). Dashed-line gaps
            // have no evidence, so they must not train as positives.
            float evL = 0f, evR = 0f;
            for (int d = -2; d <= 2; d++) {
                int cl = clampInt(xl + d, 0, GW - 1);
                int cr = clampInt(xr + d, 0, GW - 1);
                evL += histKeep[bi][cl];
                evR += histKeep[bi][cr];
            }
            float pL = ai.predict(laneFeatures(lum, xl, yC, hsL));
            if (doTrain && evL >= 2.5f) ai.train(feat, 1f);
            float pR = ai.predict(laneFeatures(lum, xr, yC, hsR));
            if (doTrain && evR >= 2.5f) ai.train(feat, 1f);
            if (evL >= 2.5f) { probSum += pL; probN++; }
            if (evR >= 2.5f) { probSum += pR; probN++; }
            // negative: strongest candidate edge in this band that is NOT on a lane
            int negX = -1;
            float negHs = 0.25f;
            for (int k = 0; k < candN[bi]; k++) {
                int cx = candX[bi][k];
                if (Math.abs(cx - xl) > 8 && Math.abs(cx - xr) > 8) {
                    negX = cx;
                    negHs = candScore[bi][k] / (2f * BAND_HALF + 1f);
                    break;
                }
            }
            if (negX < 0) {
                negX = (bi % 2 == 0) ? 60 : 260;
                if (Math.abs(negX - xl) <= 8 || Math.abs(negX - xr) <= 8) negX = -1;
            }
            if (negX >= 0 && doTrain) {
                ai.train(laneFeatures(lum, negX, yC, negHs), 0f);
            }
        }
        return probN > 0 ? probSum / probN : 0.5f;
    }

    /**
     * Light always-on update used when the geometric fit fails: predicted
     * lane columns from the last confident fit train as positives only when
     * real edge evidence is present there; the strongest off-lane candidate
     * per band trains as a negative. Keeps the classifier adapting through
     * curves/occlusions without poisoning it on empty frames.
     */
    private void trainAiFromPredicted(int[] lum, float thr) {
        for (int bi = 0; bi < BANDS.length; bi++) {
            int yC = BANDS[bi];
            int xl = clampInt(Math.round(qEval(lastL2, lastL1, lastL0, yC)), 6, GW - 7);
            int xr = clampInt(Math.round(qEval(lastR2, lastR1, lastR0, yC)), 6, GW - 7);
            float hsL = (histKeep[bi][xl - 1] + histKeep[bi][xl] + histKeep[bi][xl + 1])
                    / (2f * BAND_HALF + 1f);
            float hsR = (histKeep[bi][xr - 1] + histKeep[bi][xr] + histKeep[bi][xr + 1])
                    / (2f * BAND_HALF + 1f);
            if (mag[yC * GW + xl] > thr * 0.7f) {
                ai.train(laneFeatures(lum, xl, yC, hsL), 1f);
            }
            if (mag[yC * GW + xr] > thr * 0.7f) {
                ai.train(laneFeatures(lum, xr, yC, hsR), 1f);
            }
            int negX = -1;
            float negScore = -1f;
            for (int k = 0; k < candN[bi]; k++) {
                int cx = candX[bi][k];
                if (Math.abs(cx - xl) > 10 && Math.abs(cx - xr) > 10
                        && candScore[bi][k] > negScore) {
                    negScore = candScore[bi][k];
                    negX = cx;
                }
            }
            if (negX >= 0) {
                ai.train(laneFeatures(lum, negX, yC,
                        negScore / (2f * BAND_HALF + 1f)), 0f);
            }
        }
    }

    // ---- curved (quadratic) lane boundary fit ------------------------------

    /** x at row y for a centred quadratic lane curve. */
    public static float qEval(float q2, float q1, float q0, float y) {
        float u = y - Y_CENTER;
        return (q2 * u + q1) * u + q0;
    }

    /** dx/dy at row y for a centred quadratic lane curve. */
    private static float qSlope(float q2, float q1, float q0, float y) {
        return 2f * q2 * (y - Y_CENTER) + q1;
    }

    /** Fits one lane boundary as x = q2*u^2 + q1*u + q0 (robust, quadratic
     *  preferred; falls back to a straight line when too few bands exist or
     *  no curved consensus is found). Returns {q2,q1,q0} or null. */
    private float[] fitLaneBoundary(int[] xs, float[] w, int[] ys) {
        int valid = 0, minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
        for (int i = 0; i < xs.length; i++) {
            if (xs[i] >= 0) {
                valid++;
                if (ys[i] < minY) minY = ys[i];
                if (ys[i] > maxY) maxY = ys[i];
            }
        }
        if (valid < 3) return null;
        // Quadratic extrapolation from a narrow y-span is ill-conditioned
        // (e.g. very wide lanes whose edges leave the frame near the bottom);
        // use the robust straight-line fit unless enough rows support a curve.
        if (valid >= 4 && maxY - minY >= 24) {
            float[] q = fitQuadraticRobust(xs, w, ys);
            if (q != null) return q;
        }
        float[] line = fitLineRobust(xs, w, ys);
        if (line == null) return null;
        // x = a*y + b  ->  x = 0*u^2 + a*u + (a*Y_CENTER + b)
        return new float[]{0f, line[0], line[0] * Y_CENTER + line[1]};
    }

    /**
     * Robust weighted quadratic fit with exhaustive 3-point consensus over the
     * (at most 8) valid bands, then inlier-refit least squares. Requires >= 4
     * agreeing bands so a single noisy frame cannot invent curvature.
     */
    private float[] fitQuadraticRobust(int[] xs, float[] w, int[] ys) {
        int n = xs.length;
        boolean found = false;
        float best2 = 0f, best1 = 0f, best0 = 0f, bestScore = -1e18f;
        for (int i = 0; i < n; i++) {
            if (xs[i] < 0) continue;
            for (int j = i + 1; j < n; j++) {
                if (xs[j] < 0) continue;
                for (int k = j + 1; k < n; k++) {
                    if (xs[k] < 0) continue;
                    float[] q = quadraticThrough(ys[i], xs[i], ys[j], xs[j], ys[k], xs[k]);
                    if (q == null) continue;
                    if (Math.abs(q[0]) > 0.12f) continue; // implausible bend
                    float wsum = 0f, esum = 0f;
                    int inl = 0;
                    for (int m = 0; m < n; m++) {
                        if (xs[m] < 0) continue;
                        float r = Math.abs(qEval(q[0], q[1], q[2], ys[m]) - xs[m]);
                        if (r <= 5.5f) {
                            float wk = Math.max(0.5f, w[m]);
                            wsum += wk;
                            esum += wk * r * r;
                            inl++;
                        }
                    }
                    if (inl < 4) continue;
                    float score = wsum - 0.10f * esum;
                    if (!found || score > bestScore) {
                        found = true;
                        bestScore = score;
                        best2 = q[0]; best1 = q[1]; best0 = q[2];
                    }
                }
            }
        }
        if (!found) return null;
        float q2 = best2, q1 = best1, q0 = best0;
        for (int iter = 0; iter < 2; iter++) {
            float[] q = fitQuadraticWeighted(xs, ys, w, q2, q1, q0, iter == 0 ? 6.5f : 5f);
            if (q != null) { q2 = q[0]; q1 = q[1]; q0 = q[2]; }
        }
        if (Math.abs(q2) > 0.12f) return null;
        if (countCurveInliers(xs, ys, q2, q1, q0) < 4) return null;
        return new float[]{q2, q1, q0};
    }

    /** Exact quadratic through three (y,x) samples, in centred u coords. */
    private static float[] quadraticThrough(float y1, float x1, float y2, float x2,
                                            float y3, float x3) {
        double u1 = y1 - Y_CENTER, u2 = y2 - Y_CENTER, u3 = y3 - Y_CENTER;
        double d1 = (u1 - u2) * (u1 - u3);
        double d2 = (u2 - u1) * (u2 - u3);
        double d3 = (u3 - u1) * (u3 - u2);
        if (Math.abs(d1) < 1e-4 || Math.abs(d2) < 1e-4 || Math.abs(d3) < 1e-4) return null;
        double q2 = x1 / d1 + x2 / d2 + x3 / d3;
        double q1 = -(x1 * (u2 + u3) / d1 + x2 * (u1 + u3) / d2 + x3 * (u1 + u2) / d3);
        double q0 = x1 * u2 * u3 / d1 + x2 * u1 * u3 / d2 + x3 * u1 * u2 / d3;
        if (!isFinite(q2) || !isFinite(q1) || !isFinite(q0)) return null;
        return new float[]{(float) q2, (float) q1, (float) q0};
    }

    private static boolean isFinite(double v) {
        return !Double.isNaN(v) && !Double.isInfinite(v);
    }

    /** Weighted least-squares quadratic refit on inliers of a seed curve. */
    private static float[] fitQuadraticWeighted(int[] xs, int[] ys, float[] w,
                                                float q2, float q1, float q0, float tol) {
        double[][] a = new double[3][4];
        int inl = 0;
        for (int i = 0; i < xs.length; i++) {
            if (xs[i] < 0) continue;
            double u = ys[i] - Y_CENTER;
            if (Math.abs(qEval(q2, q1, q0, ys[i]) - xs[i]) > tol) continue;
            double wi = Math.max(0.5f, w[i]);
            double u2 = u * u;
            a[0][0] += wi * u2 * u2; a[0][1] += wi * u2 * u; a[0][2] += wi * u2;
            a[1][1] += wi * u2;      a[1][2] += wi * u;      a[2][2] += wi;
            a[0][3] += wi * u2 * xs[i];
            a[1][3] += wi * u * xs[i];
            a[2][3] += wi * xs[i];
            inl++;
        }
        if (inl < 4) return null;
        a[1][0] = a[0][1]; a[2][0] = a[0][2]; a[2][1] = a[1][2];
        // Gaussian elimination with partial pivoting.
        for (int col = 0; col < 3; col++) {
            int piv = col;
            for (int r = col + 1; r < 3; r++) {
                if (Math.abs(a[r][col]) > Math.abs(a[piv][col])) piv = r;
            }
            if (Math.abs(a[piv][col]) < 1e-9) return null;
            if (piv != col) { double[] tmp = a[col]; a[col] = a[piv]; a[piv] = tmp; }
            double div = a[col][col];
            for (int c = col; c < 4; c++) a[col][c] /= div;
            for (int r = 0; r < 3; r++) {
                if (r == col) continue;
                double f = a[r][col];
                if (f == 0) continue;
                for (int c = col; c < 4; c++) a[r][c] -= f * a[col][c];
            }
        }
        float r2 = (float) a[0][3], r1 = (float) a[1][3], r0 = (float) a[2][3];
        if (!isFinite(r2) || !isFinite(r1) || !isFinite(r0)) return null;
        return new float[]{r2, r1, r0};
    }

    private static int countCurveInliers(int[] xs, int[] ys, float q2, float q1, float q0) {
        int c = 0;
        for (int i = 0; i < xs.length; i++) {
            if (xs[i] >= 0 && Math.abs(qEval(q2, q1, q0, ys[i]) - xs[i]) <= 6.5f) c++;
        }
        return c;
    }

    /** Intersection row of the two fitted curves (lane vanishing point). For
     *  a quadratic curve pair pick the root closest to hint within the image. */
    private static float curveHorizonY(float l2, float l1, float l0,
                                       float r2, float r1, float r0, float hint) {
        double a = r2 - l2, b = r1 - l1, c = r0 - l0;
        if (Math.abs(a) < 1e-5) {
            if (Math.abs(b) < 1e-5) return Float.NaN;
            double y = -c / b + Y_CENTER;
            return (float) y;
        }
        double disc = b * b - 4.0 * a * c;
        if (disc < 0) return Float.NaN;
        double sq = Math.sqrt(disc);
        double y1 = (-b + sq) / (2.0 * a) + Y_CENTER;
        double y2 = (-b - sq) / (2.0 * a) + Y_CENTER;
        boolean ok1 = y1 > 15.0 && y1 < 170.0;
        boolean ok2 = y2 > 15.0 && y2 < 170.0;
        if (ok1 && ok2) return (float) (Math.abs(y1 - hint) <= Math.abs(y2 - hint) ? y1 : y2);
        if (ok1) return (float) y1;
        if (ok2) return (float) y2;
        return Float.NaN;
    }

    // ---- robust linear fit -------------------------------------------------

    /**
     * Robust weighted line fit x = a*y + b over per-band samples (x<0 = missing
     * band). Exhaustive two-point consensus over the valid near-field samples
     * picks the line with the largest weighted inlier support; noisy or stray
     * shoulder/vehicle edges therefore cannot pull the fit. Falls back to null
     * unless at least 3 bands agree.
     */
    private float[] fitLineRobust(int[] xs, float[] w, int[] ys) {
        int n = xs.length;
        int valid = 0;
        for (int i = 0; i < n; i++) if (xs[i] >= 0) valid++;
        if (valid < 3) return null;
        boolean found = false;
        float bestA = 0f, bestB = 0f, bestScore = -1e18f;
        for (int i = 0; i < n; i++) {
            if (xs[i] < 0) continue;
            for (int j = i + 1; j < n; j++) {
                if (xs[j] < 0) continue;
                float dy = ys[j] - ys[i];
                if (Math.abs(dy) < 4f) continue;
                float a = (xs[j] - xs[i]) / dy;
                if (a < -16f || a > 16f) continue;
                float b = xs[i] - a * ys[i];
                float wsum = 0f, esum = 0f;
                int inl = 0;
                for (int k = 0; k < n; k++) {
                    if (xs[k] < 0) continue;
                    float r = Math.abs(a * ys[k] + b - xs[k]);
                    if (r <= 5.5f) {
                        float wk = Math.max(0.5f, w[k]);
                        wsum += wk;
                        esum += wk * r * r;
                        inl++;
                    }
                }
                if (inl < 3) continue;
                float score = wsum - 0.10f * esum;
                if (!found || score > bestScore) {
                    found = true; bestScore = score; bestA = a; bestB = b;
                }
            }
        }
        if (!found) return null;
        float a = bestA, b = bestB;
        for (int iter = 0; iter < 2; iter++) {
            float[] ab = fitLineWeighted(xs, ys, w, a, b, iter == 0 ? 6.5f : 5f);
            if (ab != null) { a = ab[0]; b = ab[1]; }
        }
        if (countInliers(xs, ys, a, b) < 3) return null;
        return new float[]{a, b};
    }

    private float[] fitLineWeighted(int[] xs, int[] ys, float[] w, float a0, float b0, float tol) {
        float sw = 0, sy = 0, sx = 0, syy = 0, sxy = 0;
        int inl = 0;
        for (int i = 0; i < xs.length; i++) {
            if (xs[i] < 0) continue;
            if (Math.abs(a0 * ys[i] + b0 - xs[i]) > tol) continue;
            float wi = Math.max(0.5f, w[i]);
            sw += wi; sy += wi * ys[i]; sx += wi * xs[i];
            syy += wi * ys[i] * ys[i]; sxy += wi * ys[i] * xs[i];
            inl++;
        }
        if (inl < 3) return null;
        float den = sw * syy - sy * sy;
        if (den < 1e-3f) return null;
        float a = (sw * sxy - sy * sx) / den;
        float b = (sx - a * sy) / sw;
        return new float[]{a, b};
    }

    private static int countInliers(int[] xs, int[] ys, float a, float b) {
        int c = 0;
        for (int i = 0; i < xs.length; i++) {
            if (xs[i] >= 0 && Math.abs(a * ys[i] + b - xs[i]) <= 6.5f) c++;
        }
        return c;
    }

    // ---- auto-calibration --------------------------------------------------

    private void collectCalibrationSample(float hz, float width, float rawOff, float quality) {
        hzBuf[bufPos] = hz;
        wBuf[bufPos] = width;
        offBuf[bufPos] = rawOff;
        qBuf[bufPos] = quality;
        bufPos = (bufPos + 1) % CALIB_WINDOW;
        if (bufCount < CALIB_WINDOW) bufCount++;
        if (bufCount < CALIB_MIN) {
            calibConfidence = computeConfidence();
            return;
        }
        if (!calibrated || ++sinceRefine >= CALIB_REFINE) {
            sinceRefine = 0;
            float[] a = new float[bufCount];
            float[] b = new float[bufCount];
            float[] c = new float[bufCount];
            System.arraycopy(hzBuf, 0, a, 0, bufCount);
            System.arraycopy(wBuf, 0, b, 0, bufCount);
            System.arraycopy(offBuf, 0, c, 0, bufCount);
            float mHz = median(a);
            float mW = median(b);
            float mOff = median(c);
            horizonY = clamp(mHz, 45f, 112f);
            refLaneWidth = clamp(mW, MIN_LANE_WIDTH, MAX_LANE_WIDTH);
            centerBias = clamp(mOff, -0.35f * refLaneWidth, 0.35f * refLaneWidth);
            calibrated = true;
        }
        calibConfidence = computeConfidence();
    }

    /** Quality-weighted calibration confidence in 0..1. */
    private float computeConfidence() {
        int n = bufCount;
        if (n == 0) return 0f;
        float qSum = 0f;
        for (int i = 0; i < n; i++) qSum += qBuf[i];
        float meanQ = qSum / n;
        float sampleFactor = Math.min(1f, n / (float) CALIB_MIN);
        return clamp(meanQ * (0.35f + 0.65f * sampleFactor), 0f, 1f);
    }

    private static float median(float[] arr) {
        java.util.Arrays.sort(arr);
        int n = arr.length;
        if (n == 0) return 0f;
        return (n & 1) == 1 ? arr[n / 2] : (arr[n / 2 - 1] + arr[n / 2]) / 2f;
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static int clampInt(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
