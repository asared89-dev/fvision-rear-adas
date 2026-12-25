package com.fvision.localrec;

/**
 * From-scratch lane-departure warning with AI-assisted detection and
 * AUTO-CALIBRATION.
 *
 * Per preview frame (luminance at 320x180):
 *  1. Sobel edges in a trapezoid ROI.
 *  2. Edge column candidates sampled in horizontal bands across the road.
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

    private static final int ROI_TOP = 100;
    /** Band centre rows (y) used to sample lane edge columns. */
    private static final int[] BANDS = {112, 128, 146, 162, 175};
    private static final int BAND_HALF = 5;
    private static final float BOTTOM_Y = 176f;

    private static final int CALIB_MIN = 24;     // frames for initial calibration (~1-2 s)
    private static final int CALIB_WINDOW = 120; // rolling window of valid samples
    private static final int CALIB_REFINE = 8;   // recompute medians every N new samples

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
    private float lastAL = 0f, lastBL = 0f, lastAR = 0f, lastBR = 0f;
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
    private final int[] candN = new int[BANDS.length];
    private final int[] bandY = new int[BANDS.length];
    private final float[] bandEff = new float[MAX_CAND];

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
            refLaneWidth = clamp(nw, 60f, 300f);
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
            int halfW = 85 + (y - ROI_TOP) * 75 / 79; // 85 at ROI top -> full width at bottom
            int x0 = Math.max(1, 160 - halfW);
            int x1 = Math.min(GW - 2, 160 + halfW);
            for (int x = x0; x <= x1; x++) {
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
            int halfW = 85 + (y - ROI_TOP) * 75 / 79;
            int x0 = Math.max(1, 160 - halfW);
            int x1 = Math.min(GW - 2, 160 + halfW);
            for (int x = x0; x <= x1; x += 3) {
                double d = mag[y * GW + x] - mean;
                var += d * d;
            }
        }
        double std = Math.sqrt(var / Math.max(1, cnt / 3));
        float thr = (float) (mean + manualSens * std);

        // --- 2) candidate edge columns per band + 3) AI scoring -----------
        int[] lxs = new int[BANDS.length];
        int[] rxs = new int[BANDS.length];
        java.util.Arrays.fill(lxs, -1);
        java.util.Arrays.fill(rxs, -1);
        int nL = 0, nR = 0;
        for (int bi = 0; bi < BANDS.length; bi++) {
            int yC = BANDS[bi];
            bandY[bi] = yC;
            java.util.Arrays.fill(hist, 0);
            for (int y = Math.max(ROI_TOP + 1, yC - BAND_HALF); y <= Math.min(GH - 2, yC + BAND_HALF); y++) {
                int row = y * GW;
                for (int x = 1; x < GW - 1; x++) {
                    if (mag[row + x] > thr) hist[x]++;
                }
            }
            System.arraycopy(hist, 0, histKeep[bi], 0, GW);
            int nCand = collectCandidates(hist, 6, GW - 7, MAX_CAND, candX[bi], candScore[bi]);
            candN[bi] = nCand;
            if (nCand < 2) continue;
            boolean aiReady = ai.isReady();
            for (int k = 0; k < nCand; k++) {
                float prob = ai.predict(laneFeatures(lum, candX[bi][k], yC, candScore[bi][k] / (2f * BAND_HALF + 1f)));
                float eff = aiReady ? candScore[bi][k] * (0.6f + 0.8f * prob) : candScore[bi][k];
                // Temporal consistency vs the last confident fit (strong once
                // calibrated, mild during acquisition): transient edges such
                // as the following vehicle's outline are deprioritised.
                if (hasLastFit) {
                    int pl = clampInt(Math.round(lastAL * yC + lastBL), 0, GW - 1);
                    int pr = clampInt(Math.round(lastAR * yC + lastBR), 0, GW - 1);
                    int d = Math.min(Math.abs(candX[bi][k] - pl), Math.abs(candX[bi][k] - pr));
                    eff *= calibrated
                            ? (d < 8 ? 1.15f : d < 20 ? 1.0f : d < 40 ? 0.85f : 0.65f)
                            : (d < 8 ? 1.10f : d < 20 ? 1.0f : d < 40 ? 0.90f : 0.75f);
                }
                bandEff[k] = eff;
            }
            // Best pair by combined strength + midpoint consistency with the
            // expected lane centre (rejects off-centre vehicle-edge pairs).
            float expectedC = 160f + (calibrated ? centerBias : 0f) + manualBiasAdj;
            if (!calibrated && hasLastFit) {
                expectedC = 0.5f * ((lastAL * yC + lastBL) + (lastAR * yC + lastBR));
            }
            int best1 = -1, best2 = -1;
            float bestPairScore = -1e9f;
            for (int i = 0; i < nCand; i++) {
                for (int j = i + 1; j < nCand; j++) {
                    int xi = candX[bi][i], xj = candX[bi][j];
                    if (Math.abs(xj - xi) < 28) continue;
                    float pairScore = bandEff[i] + bandEff[j]
                            - 0.12f * Math.abs((xi + xj) * 0.5f - expectedC);
                    if (pairScore > bestPairScore) {
                        bestPairScore = pairScore; best1 = i; best2 = j;
                    }
                }
            }
            if (best1 < 0 || best2 < 0) continue;
            int x1 = candX[bi][best1], x2 = candX[bi][best2];
            if (x1 < x2) { lxs[bi] = x1; rxs[bi] = x2; }
            else { lxs[bi] = x2; rxs[bi] = x1; }
            nL++; nR++;
        }

        // --- 4) robust line fit (outlier rejection) ------------------------
        float[] fitL = fitLineRobust(lxs, bandY);
        float[] fitR = fitLineRobust(rxs, bandY);
        boolean ok = fitL != null && fitR != null;
        result.diagBands = nL;
        if (!ok) { result.diagStage = 0; result.diagWidth = 0; result.diagHz = -1; }
        float aL = 0, bL = 0, aR = 0, bR = 0;
        if (ok) {
            aL = fitL[0]; bL = fitL[1];
            aR = fitR[0]; bR = fitR[1];
            // Lane lines must diverge toward the bottom of the image. Individual
            // slopes can be near-vertical when the car sits far off the lane centre,
            // so validate on the opening angle between the two lines instead.
            float opening = aR - aL;
            ok = opening > 0.12f && opening < 6f;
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
            float xLB = aL * BOTTOM_Y + bL;
            float xRB = aR * BOTTOM_Y + bR;
            float width = xRB - xLB;
            float hz = (bR - bL) / (aL - aR);
            float widthTop = width - (aR - aL) * (BOTTOM_Y - 112f);
            result.diagBands = nL;
            result.diagWidth = width;
            result.diagHz = hz;
            result.diagStage = 1;
            if (width < Math.max(30f, 60f + manualWidthAdj) || width > 300f + manualWidthAdj
                    || hz < 35f + manualHorizonAdj || hz > 115f + manualHorizonAdj || widthTop < 12f
                    || xLB < -20f || xRB > GW + 20f) {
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
                    float support = (nL + nR) / (2f * BANDS.length);
                    float contrast = (float) Math.max(0f, Math.min(1f, (thr / (mean + 1.0) - 1f) / 2.2f));
                    lastAL = aL; lastBL = bL; lastAR = aR; lastBR = bR; hasLastFit = true;
                    boolean speedOk = egoSpeedKmh > 8f; // unknown(parked/no-fix) must not collect
                    // Stable-road gate: only learn calibration from sustained,
                    // low-trend fits so a lane change in progress cannot drag
                    // centerBias onto the new lane.
                    float candOff = rawOff - (centerBias + manualBiasAdj);
                    long candDt = lastTimeMs == 0 ? 100 : Math.max(1, nowMs - lastTimeMs);
                    float candTrend = hasSmoothed
                            ? (candOff - smoothedOffset) * 1000f / candDt : 0f;
                    boolean stableNow = support >= 0.75f && Math.abs(candTrend) <= 18f;
                    stableStreak = stableNow ? stableStreak + 1 : 0;
                    boolean collectOk = horizonOk && speedOk && stableStreak >= 8;
                    float aiProb = trainAi(lum, aL, bL, aR, bR, speedOk);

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
                    float topY = Math.max(30f, Math.min(150f, horizonY));
                    result.leftBottomX = aL * (GH - 2) + bL;
                    result.rightBottomX = aR * (GH - 2) + bR;
                    result.leftTopX = aL * topY + bL;
                    result.rightTopX = aR * topY + bR;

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
        if (calibrated && hasLastFit && egoSpeedKmh > 8f) trainAiFromPredicted(lum, thr);
        if (!noLane(nowMs)) {
            // short-lived coasted geometry published by noLane()
        }
        return result;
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
        result.leftBottomX = lastAL * (GH - 2) + lastBL;
        result.rightBottomX = lastAR * (GH - 2) + lastBR;
        result.leftTopX = lastAL * lastFitTopY + lastBL;
        result.rightTopX = lastAR * lastFitTopY + lastBR;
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
    private float trainAi(int[] lum, float aL, float bL, float aR, float bR, boolean doTrain) {
        float probSum = 0f;
        int probN = 0;
        for (int bi = 0; bi < BANDS.length; bi++) {
            int yC = BANDS[bi];
            int xl = clampInt(Math.round(aL * yC + bL), 6, GW - 7);
            int xr = clampInt(Math.round(aR * yC + bR), 6, GW - 7);
            // positives: lane edge columns predicted by the geometric fit,
            // scored with the ACTUAL histogram feature (no synthetic shortcut).
            float hsL = (histKeep[bi][xl - 1] + histKeep[bi][xl] + histKeep[bi][xl + 1])
                    / (2f * BAND_HALF + 1f);
            float hsR = (histKeep[bi][xr - 1] + histKeep[bi][xr] + histKeep[bi][xr + 1])
                    / (2f * BAND_HALF + 1f);
            float pL = ai.predict(laneFeatures(lum, xl, yC, hsL));
            if (doTrain) ai.train(feat, 1f);
            float pR = ai.predict(laneFeatures(lum, xr, yC, hsR));
            if (doTrain) ai.train(feat, 1f);
            probSum += pL + pR;
            probN += 2;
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
            int xl = clampInt(Math.round(lastAL * yC + lastBL), 6, GW - 7);
            int xr = clampInt(Math.round(lastAR * yC + lastBR), 6, GW - 7);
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

    // ---- robust linear fit -------------------------------------------------

    private float[] fitLineRobust(int[] xs, int[] ys) {
        int n = xs.length;
        boolean[] use = new boolean[n];
        int used = 0;
        for (int i = 0; i < n; i++) {
            if (xs[i] >= 0) { use[i] = true; used++; }
        }
        if (used < 3) return null;
        float[] ab = null;
        for (int iter = 0; iter < 3; iter++) {
            ab = fitLine(xs, ys, use);
            if (ab == null) return null;
            int worst = -1;
            float worstRes = 8f;
            for (int i = 0; i < n; i++) {
                if (!use[i]) continue;
                float r = Math.abs(ab[0] * ys[i] + ab[1] - xs[i]);
                if (r > worstRes) { worstRes = r; worst = i; }
            }
            if (worst < 0 || used <= 3) break;
            use[worst] = false;
            used--;
        }
        return ab;
    }

    private float[] fitLine(int[] xs, int[] ys, boolean[] use) {
        float nn = 0, sy = 0, sx = 0, syy = 0, sxy = 0;
        for (int i = 0; i < xs.length; i++) {
            if (!use[i]) continue;
            nn++;
            sy += ys[i];
            sx += xs[i];
            syy += ys[i] * ys[i];
            sxy += ys[i] * xs[i];
        }
        if (nn < 3) return null;
        float den = nn * syy - sy * sy;
        if (den < 1e-3f) return null;
        float a = (nn * sxy - sy * sx) / den;
        float b = (sx - a * sy) / nn;
        return new float[]{a, b};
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
            refLaneWidth = clamp(mW, 60f, 300f);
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
