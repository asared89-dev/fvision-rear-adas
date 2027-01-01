package com.fvision.localrec;

import android.content.Context;
import android.util.Log;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.tensorflow.lite.Interpreter;
import org.tensorflow.lite.DataType;

/**
 * Rear-camera vehicle/object detection + tracking with the COCO SSD
 * MobileNetV1 quantized TFLite model. Runs entirely on-device from preview
 * frames: no dongle license, TF card or network required.
 *
 * Rear-view ADAS logic:
 *  - REAR COLLISION: a vehicle in the ego lane (centre of the rear view) whose
 *    bounding box grows quickly => it is closing on us from behind. Time to
 *    collision is estimated from the height growth rate (h / dh/dt).
 *  - OVERTAKING: a vehicle in an adjacent lane (left/right side of the rear
 *    view) that is growing rapidly (approaching from behind to pass us) or is
 *    already large/alongside (in the blind-spot zone while it passes).
 */
public class VehicleDetector {
    private static final String TAG = "LocalRec";
    private static final float SCORE_MIN = 0.45f;
    private static final int MAX_TRACKS = 12;
    private static final int MAX_SNAPSHOT = 8;
    private static final long TRACK_TTL_MS = 1500;
    /** Locked (confirmed) tracks are remembered longer through missed scans. */
    private static final long LOCKED_TTL_MS = 3500;
    /** Blind-spot / rear-radar priority range. Vehicles beyond this are not
     *  retained or locked; the closest same-lane and adjacent-lane objects
     *  are prioritized for both tracking resources and HUD display. */
    private static final float PRIORITY_RANGE_M = 45f;
    private static final float CLOSE_RANGE_M = 25f;
    private static final float ADJACENT_RANGE_M = 35f;

    private Interpreter interp;
    private List<String> labels = new ArrayList<>();
    private int inW = 300, inH = 300;
    private boolean inputFloat = false;
    private boolean initTried = false;

    // Reused inference buffers (allocated once at init; avoids per-frame
    // allocateDirect/HashMap churn on the detection thread).
    private ByteBuffer inputBuf = null;
    private float[] inputArr = null;
    private final Object[] inputWrap = new Object[1];
    private int[] colMapCache = null;
    private int[] rowMapCache = null;

    private void ensureSampleMaps(int iw, int ih) {
        if (colMapCache == null || colMapCache.length != inW) colMapCache = new int[inW];
        if (rowMapCache == null || rowMapCache.length != inH) rowMapCache = new int[inH];
        for (int x = 0; x < inW; x++) colMapCache[x] = x * iw / inW;
        for (int y = 0; y < inH; y++) rowMapCache[y] = y * ih / inH;
    }
    private Map<Integer, Object> outputMap = null;
    private final Object outputsLock = new Object();
    private float[][][] locBuf = null;
    private float[][] clsBuf = null;
    private float[][] scrBuf = null;
    private float[] numBuf = null;
    private float[][][] combinedBuf = null;
    private float detectMsEma = -1f;
    /** EMA inference time in ms (debug/telemetry). */
    public volatile float detectMs = -1f;

    // ---- aggregate state read by UI/overlay -------------------------------
    public volatile String topLabel = "none";
    public volatile float topScore = 0f;
    public volatile long detectCount = 0;
    public volatile int vehicleCount = 0;

    /** A vehicle in the ego lane (directly behind us). */
    public volatile String rearVehicleLabel = "";
    /** Estimated gap (m) to the nearest ego-lane vehicle behind, or -1. */
    public volatile float rearDistanceM = -1f;
    /** GPS ego speed (km/h) fed by MainActivity; -1 when unknown/stale. */
    public volatile float egoSpeedKmh = -1f;
    // Fused lane geometry (raw detector coordinates, set by MainActivity).
    public volatile float laneLeftBottomX = -1f, laneRightBottomX = -1f;
    public volatile float laneLeftTopX = -1f, laneRightTopX = -1f;
    public volatile float laneFitTopY = 88f;
    public volatile boolean laneGeometryValid = false;
    public volatile float laneConfidence = 0f;
    public volatile boolean laneCoasted = false;
    public volatile long laneFitAgeMs = 0;
    /** Number of locked vehicle tracks currently remembered. */
    public volatile int lockedCount = 0;
    /** Ego-lane vehicle is closing fast -> collision risk from behind. */
    public volatile boolean rearCollisionWarning = false;
    public volatile float rearTtcSec = -1f;
    public volatile String rearWarnLabel = "";
    /** Adjacent-lane vehicle approaching / passing (overtaking us). */
    public volatile boolean overtakeWarning = false;
    /** -1 = left side, +1 = right side (vehicle-relative, mirror-corrected). */
    public volatile int overtakeSide = 0;
    public volatile float overtakeTtcSec = -1f;
    public volatile String overtakeLabel = "";
    /** Adjacent-lane vehicle predicted to merge into our lane (lateral AI). */
    public volatile boolean cutInWarning = false;
    public volatile int cutInSide = 0;
    public volatile float cutInTtcSec = -1f;
    public volatile String cutInLabel = "";

    /** Per-side rear-radar occupancy derived from lane-relative tracks. */
    public static class RadarState {
        public static final int CLEAR = 0, APPROACHING = 1, ALONGSIDE = 2, ENTERING = 3;
        public volatile int state = CLEAR;
        public volatile float distanceM = -1f;
        public volatile float closingMps = 0f;
        public volatile float lateralLanes = 0f;
        public volatile float confidence = 0f;
        public volatile int trackId = -1;
        public volatile String label = "";
        public volatile long updatedMs = 0;
        public volatile boolean stale = false;
    }
    /** Vehicle-relative left/right radar (side -1 left, +1 right). */
    public final RadarState radarLeft = new RadarState();
    public final RadarState radarRight = new RadarState();
    /** Highest AI threat score (0..1) among current tracks. */
    public volatile float topRisk = 0f;

    /** Snapshot of tracked objects for the HUD overlay (normalized coords). */
    public static class Detection {
        public final String label;
        public final float score;
        public final float left, top, right, bottom;
        public final boolean vehicle;
        /** -1 left, +1 right, 0 centre (vehicle-relative, mirror-corrected). */
        public final int side;
        /** Estimated time-to-collision in seconds, or -1 when not closing. */
        public final float ttc;
        public final boolean rearRisk;
        public final boolean overtaking;
        public final int trackId;
        /** AI risk score 0..1 (blends TTC, closing rate, proximity, lateral motion). */
        public final float risk;
        public final boolean cutIn;
        /** Predicted time until a cut-in vehicle reaches our lane, or -1. */
        public final float cutInTtc;
        /** Estimated gap distance in meters (apparent-size estimate), or -1. */
        public final float distanceM;
        /** Lane-relative lateral offset in lane widths, or NaN when unknown. */
        public final float lateralLanes;
        /** Closing speed m/s (positive = gap shrinking), or -1 when unknown. */
        public final float closingMps;
        /** Track age (s) / hit count for radar confidence. */
        public final float trackAgeSec;
        public final int hits;
        /** True when this box is a coasted (predicted, unconfirmed) box. */
        public final boolean coasted;

        Detection(String label, float score, float l, float t, float r, float b,
                  boolean vehicle, int side, float ttc, boolean rearRisk,
                  boolean overtaking, int trackId, float risk, boolean cutIn, float cutInTtc,
                  float distanceM) {
            this(label, score, l, t, r, b, vehicle, side, ttc, rearRisk,
                    overtaking, trackId, risk, cutIn, cutInTtc, distanceM,
                    Float.NaN, -1f, 0f, 0, false);
        }

        Detection(String label, float score, float l, float t, float r, float b,
                  boolean vehicle, int side, float ttc, boolean rearRisk,
                  boolean overtaking, int trackId, float risk, boolean cutIn, float cutInTtc,
                  float distanceM, float lateralLanes, float closingMps,
                  float trackAgeSec, int hits, boolean coasted) {
            this.label = label; this.score = score;
            this.left = l; this.top = t; this.right = r; this.bottom = b;
            this.vehicle = vehicle; this.side = side; this.ttc = ttc;
            this.rearRisk = rearRisk; this.overtaking = overtaking;
            this.trackId = trackId;
            this.risk = risk; this.cutIn = cutIn; this.cutInTtc = cutInTtc;
            this.distanceM = distanceM;
            this.lateralLanes = lateralLanes;
            this.closingMps = closingMps;
            this.trackAgeSec = trackAgeSec;
            this.hits = hits;
            this.coasted = coasted;
        }
    }

    public volatile List<Detection> detections = Collections.emptyList();

    // ---- internal tracker -------------------------------------------------
    private static class Track {
        int id;
        float left, top, right, bottom;
        float score;
        int cls;
        String label = "";
        boolean vehicle;
        int hits;
        long lastMs;
        float prevRawH, prevRawCx;
        long prevRawMs;
        float dhDt;   // normalized height growth per second (smoothed)
        float dcxDt;  // normalized lateral velocity per second (smoothed)
        float ttc = -1f;
        int side = 0;
        boolean rearRisk = false;
        int rearStreak = 0;
        boolean overtaking = false;
        float risk = 0f;
        boolean cutIn = false;
        float cutInTtc = -1f;
        float distanceM = -1f;
        boolean locked = false;
        float lateralLanes = Float.NaN;
        float closingMps = -1f;
        long firstMs = 0;
        float prevLatLanes = Float.NaN;
        long prevLatMs = 0;
        float latVelLanes = 0f;
    }

    private final List<Track> tracks = new ArrayList<>();
    private int nextTrackId = 1;

    public synchronized boolean ensureInit(Context ctx) {
        if (interp != null) return true;
        if (initTried) return false;
        initTried = true;
        try {
            labels = loadLabels(ctx);
            MappedByteBuffer model = loadModel(ctx);
            Interpreter.Options opts = new Interpreter.Options();
            opts.setNumThreads(4);
            try { opts.setUseXNNPACK(true); } catch (Throwable ignored) {}
            try {
                interp = new Interpreter(model, opts);
                Log.i(TAG, "detector created (xnnpack requested)");
            } catch (Throwable xe) {
                Log.w(TAG, "xnnpack create failed, falling back: " + xe);
                Interpreter.Options opts2 = new Interpreter.Options();
                opts2.setNumThreads(4);
                interp = new Interpreter(model, opts2);
            }
            int[] shape = interp.getInputTensor(0).shape();
            if (shape.length == 4) { inH = shape[1]; inW = shape[2]; }
            inputFloat = interp.getInputTensor(0).dataType() == DataType.FLOAT32;
            StringBuilder sb = new StringBuilder("detector init in=" + inW + "x" + inH
                    + " float=" + inputFloat + " outputs=");
            for (int i = 0; i < interp.getOutputTensorCount(); i++) {
                sb.append(java.util.Arrays.toString(interp.getOutputTensor(i).shape())).append(" ");
            }
            Log.i(TAG, sb.toString());
            // Pre-allocate reused input/output buffers.
            if (inputFloat) {
                inputArr = new float[inW * inH * 3];
            } else {
                inputBuf = ByteBuffer.allocateDirect(inW * inH * 3);
                inputBuf.order(ByteOrder.nativeOrder());
            }
            outputMap = new HashMap<>();
            if (interp.getOutputTensorCount() >= 4) {
                locBuf = new float[1][10][4];
                clsBuf = new float[1][10];
                scrBuf = new float[1][10];
                numBuf = new float[1];
                outputMap.put(0, locBuf);
                outputMap.put(1, clsBuf);
                outputMap.put(2, scrBuf);
                outputMap.put(3, numBuf);
            } else {
                combinedBuf = new float[1][10][6];
                outputMap.put(0, combinedBuf);
            }
            return true;
        } catch (Throwable e) {
            Log.e(TAG, "detector init failed", e);
            return false;
        }
    }

    private List<String> loadLabels(Context ctx) throws Exception {
        List<String> out = new ArrayList<>();
        try (InputStream in = ctx.getAssets().open("labels.txt");
             BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"))) {
            String line;
            while ((line = br.readLine()) != null) out.add(line.trim());
        }
        // labels.txt starts with a "???" background placeholder that the
        // model does not emit; without dropping it every class shifts by
        // one (cars read as "bicycle" and are treated as non-vehicles).
        if (!out.isEmpty() && out.get(0).equals("???")) out.remove(0);
        return out;
    }

    private MappedByteBuffer loadModel(Context ctx) throws Exception {
        try (InputStream in = ctx.getAssets().open("detect.tflite")) {
            byte[] bytes = readAll(in);
            ByteBuffer buf = ByteBuffer.allocateDirect(bytes.length);
            buf.order(ByteOrder.nativeOrder());
            buf.put(bytes);
            buf.rewind();
            return (MappedByteBuffer) buf;
        }
    }

    private byte[] readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    /** Detect on a captured frame. Thread-safe; drops if interpreter busy (synchronized). */
    public synchronized void detect(FrameFormats.Captured c) {
        if (interp == null || c == null) return;
        try {
            Object input = buildInput(c);
            inputWrap[0] = input;
            long t0 = System.nanoTime();
            interp.runForMultipleInputsOutputs(inputWrap, outputMap);
            float ms = (System.nanoTime() - t0) / 1.0e6f;
            detectMsEma = detectMsEma < 0 ? ms : 0.8f * detectMsEma + 0.2f * ms;
            detectMs = detectMsEma;
            detectCount++;
            if (detectCount % 30 == 0) {
                Log.i(TAG, "detect ms=" + String.format(java.util.Locale.US, "%.0f", detectMsEma)
                        + " count=" + detectCount);
            }
            List<Det> dets = new ArrayList<>();
            if (combinedBuf != null) {
                for (int i = 0; i < 10; i++) {
                    float[] d = combinedBuf[0][i];
                    dets.add(new Det(d[4], d[5], d[0], d[1], d[2], d[3]));
                }
            } else {
                int n = numBuf != null ? Math.min(10, (int) numBuf[0]) : 10;
                if (n <= 0) n = 10;
                for (int i = 0; i < n; i++) {
                    float[] b = locBuf[0][i]; // ymin, xmin, ymax, xmax (normalized)
                    dets.add(new Det(clsBuf[0][i], scrBuf[0][i], b[1], b[0], b[3], b[2]));
                }
            }
            updateTracks(dets, System.currentTimeMillis());
        } catch (Throwable e) {
            Log.e(TAG, "detect failed", e);
        }
    }

    private Object buildInput(FrameFormats.Captured c) {
        boolean yuv = c.mode == FrameFormats.Mode.YUV420 && c.data != null
                && c.data.length >= c.w * c.h * 3 / 2;
        if (inputFloat) {
            float[] arr = inputArr != null ? inputArr : new float[inW * inH * 3];
            int idx = 0;
            if (yuv) {
                ensureSampleMaps(c.w, c.h);
                byte[] d = c.data;
                int iw = c.w, ih = c.h, cw = iw / 2;
                int vOff = iw * ih, uOff = vOff + cw * (ih / 2);
                for (int y = 0; y < inH; y++) {
                    int sy = rowMapCache[y];
                    int yRow = sy * iw, uvRow = (sy / 2) * cw;
                    for (int x = 0; x < inW; x++) {
                        int sx = colMapCache[x];
                        int yy = d[yRow + sx] & 0xFF;
                        int u = (d[uOff + uvRow + (sx / 2)] & 0xFF) - 128;
                        int v = (d[vOff + uvRow + (sx / 2)] & 0xFF) - 128;
                        arr[idx++] = clamp255(yy + (int) (1.402f * v)) / 127.5f - 1f;
                        arr[idx++] = clamp255(yy - (int) (0.344f * u + 0.714f * v)) / 127.5f - 1f;
                        arr[idx++] = clamp255(yy + (int) (1.772f * u)) / 127.5f - 1f;
                    }
                }
            } else {
                for (int y = 0; y < inH; y++) {
                    for (int x = 0; x < inW; x++) {
                        int rgb = FrameFormats.rgb(c, x * c.w / inW, y * c.h / inH);
                        arr[idx++] = ((rgb >> 16) & 0xFF) / 127.5f - 1f;
                        arr[idx++] = ((rgb >> 8) & 0xFF) / 127.5f - 1f;
                        arr[idx++] = (rgb & 0xFF) / 127.5f - 1f;
                    }
                }
            }
            return arr;
        }
        ByteBuffer buf = inputBuf != null ? inputBuf : ByteBuffer.allocateDirect(inW * inH * 3);
        buf.clear();
        buf.order(ByteOrder.nativeOrder());
        if (yuv) {
            ensureSampleMaps(c.w, c.h);
            byte[] d = c.data;
            int iw = c.w, ih = c.h, cw = iw / 2;
            int vOff = iw * ih, uOff = vOff + cw * (ih / 2);
            for (int y = 0; y < inH; y++) {
                int sy = rowMapCache[y];
                int yRow = sy * iw, uvRow = (sy / 2) * cw;
                for (int x = 0; x < inW; x++) {
                    int sx = colMapCache[x];
                    int yy = d[yRow + sx] & 0xFF;
                    int u = (d[uOff + uvRow + (sx / 2)] & 0xFF) - 128;
                    int v = (d[vOff + uvRow + (sx / 2)] & 0xFF) - 128;
                    buf.put((byte) clamp255(yy + (int) (1.402f * v)));
                    buf.put((byte) clamp255(yy - (int) (0.344f * u + 0.714f * v)));
                    buf.put((byte) clamp255(yy + (int) (1.772f * u)));
                }
            }
        } else {
            for (int y = 0; y < inH; y++) {
                for (int x = 0; x < inW; x++) {
                    int rgb = FrameFormats.rgb(c, x * c.w / inW, y * c.h / inH);
                    buf.put((byte) ((rgb >> 16) & 0xFF));
                    buf.put((byte) ((rgb >> 8) & 0xFF));
                    buf.put((byte) (rgb & 0xFF));
                }
            }
        }
        buf.rewind();
        return buf;
    }

    private static int clamp255(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }

    private static class Det {
        final float cls, score, left, top, right, bottom;
        Det(float cls, float score, float l, float t, float r, float b) {
            this.cls = cls; this.score = score; this.left = l; this.top = t; this.right = r; this.bottom = b;
        }
    }

    private String labelFor(int ci) {
        return (ci >= 0 && ci < labels.size()) ? labels.get(ci) : ("class" + ci);
    }

    /** Classes worth tracking: vehicles plus objects that can move
     *  (people/animals/bicycles). Static scene classes (plants, traffic
     *  lights, furniture...) are dropped before tracking to cut load. */
    private static boolean isTrackable(String label) {
        return isVehicle(label)
                || label.equals("person") || label.equals("bicycle")
                || label.equals("dog") || label.equals("cat")
                || label.equals("bird") || label.equals("horse");
    }

    private static boolean isMoving(Track t) {
        return Math.hypot(t.dcxDt, t.dhDt) > 0.04f;
    }

    private static boolean isVehicle(String label) {
        return label.equals("car") || label.equals("truck") || label.equals("bus")
                || label.equals("motorcycle");
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    // ---- blind-spot range + priority -------------------------------------

    /** Max retained/locked range (m) by role: ego lane behind gets the full
     *  priority range, rear-left/right lanes a shorter blind-spot range,
     *  moving non-vehicles only close to the car. */
    private static float rangeLimitFor(Track t) {
        if (!t.vehicle) return CLOSE_RANGE_M;
        if (t.side != 0) return ADJACENT_RANGE_M;
        return PRIORITY_RANGE_M;
    }

    private static boolean outOfRange(Track t) {
        return t.distanceM > 0 && t.distanceM > rangeLimitFor(t);
    }

    private static boolean inRangeForNew(String label, float distanceM) {
        float limit = isVehicle(label) ? PRIORITY_RANGE_M : CLOSE_RANGE_M;
        return distanceM > 0 && distanceM <= limit;
    }

    /** Blind-spot priority (lower = more important): closest around the car
     *  wins, with ego-lane traffic behind first, then rear left/right. A
     *  same-lane vehicle closing in is boosted to the top. */
    private static float priorityKey(Track t) {
        int tier = !t.vehicle ? 2 : (t.side == 0 ? 0 : 1);
        float d = t.distanceM > 0 ? t.distanceM : 60f;
        float key = tier * 100f + d;
        if (t.vehicle) {
            if (t.side == 0 && (t.rearRisk || t.closingMps > 0.3f || t.dhDt > 0.02f)) key -= 12f;
            if (t.rearRisk || t.cutIn || t.overtaking) key -= 6f;
            if (d <= CLOSE_RANGE_M) key -= 4f;
        }
        return key;
    }

    private static float priorityKey(Detection d) {
        int tier = !d.vehicle ? 2 : (d.side == 0 ? 0 : 1);
        float dist = d.distanceM > 0 ? d.distanceM : 60f;
        float key = tier * 100f + dist;
        if (d.vehicle) {
            if (d.side == 0 && (d.rearRisk || d.closingMps > 0.3f)) key -= 12f;
            if (d.rearRisk || d.cutIn || d.overtaking) key -= 6f;
            if (dist <= CLOSE_RANGE_M) key -= 4f;
            if (d.coasted) key += 3f;
        }
        return key;
    }

    /** Priority key for a not-yet-tracked detection (slot allocation). */
    private float detPriorityKey(Det d) {
        String dl = labelFor((int) d.cls);
        boolean veh = isVehicle(dl);
        float dist = distanceFor(dl, d.bottom - d.top);
        if (dist <= 0) dist = 60f;
        int tier = 2;
        if (veh) {
            float cx = (d.left + d.right) / 2f;
            int rawSide;
            if (laneGeometryValid && laneConfidence > 0.25f) {
                float lat = lateralLanesFor(cx, d.bottom);
                if (!Float.isNaN(lat)) rawSide = lat > 0.5f ? 1 : (lat < -0.5f ? -1 : 0);
                else rawSide = cx < 0.43f ? -1 : (cx > 0.57f ? 1 : 0);
            } else {
                rawSide = cx < 0.43f ? -1 : (cx > 0.57f ? 1 : 0);
            }
            int side = AdasConfig.MIRRORED ? rawSide : -rawSide;
            tier = side == 0 ? 0 : 1;
        }
        return tier * 100f + dist;
    }

    /** True when blind-spot priority traffic is present: a warned/closing
     *  vehicle or an occupied rear-left/right radar side. MainActivity keeps
     *  the detector at full scan rate while this is true. */
    public boolean hasUrgentTraffic() {
        if (rearCollisionWarning || overtakeWarning || cutInWarning) return true;
        if (radarLeft.state != RadarState.CLEAR || radarRight.state != RadarState.CLEAR) return true;
        List<Detection> d = detections;
        if (d != null) {
            for (Detection x : d) {
                if (x.vehicle && x.distanceM > 0 && x.distanceM <= CLOSE_RANGE_M) return true;
            }
        }
        return false;
    }

    // ---- multi-object tracker --------------------------------------------

    private void updateTracks(List<Det> dets, long nowMs) {
        // filter detections by confidence + class and drop objects already
        // beyond the blind-spot priority range (tiny boxes far down the road)
        List<Det> good = new ArrayList<>();
        String bestL = "none";
        float bestS = 0f;
        for (Det d : dets) {
            if (d.score < SCORE_MIN) continue;
            String dl = labelFor((int) d.cls);
            if (!isTrackable(dl)) continue; // vehicles + moving-capable classes only
            good.add(d); // kept so far objects can still update/release existing tracks
            float dEst = distanceFor(dl, d.bottom - d.top);
            if (inRangeForNew(dl, dEst) && d.score > bestS) { bestS = d.score; bestL = dl; }
        }
        topLabel = bestL;
        topScore = bestS;

        // Closest / highest-priority detections first: with fixed track slots
        // and a capped snapshot, the nearest objects around the car (same lane
        // behind, then rear left/right) win.
        Collections.sort(good, (a, b) -> Float.compare(detPriorityKey(a), detPriorityKey(b)));

        // prune stale tracks (locked tracks remembered longer) and remove the
        // lock + track as soon as an object leaves its priority range
        for (int i = tracks.size() - 1; i >= 0; i--) {
            Track pt = tracks.get(i);
            if (outOfRange(pt)) {
                pt.locked = false;
                tracks.remove(i);
                continue;
            }
            long ttl = pt.locked ? LOCKED_TTL_MS : TRACK_TTL_MS;
            if (nowMs - pt.lastMs > ttl) tracks.remove(i);
        }

        boolean[] used = new boolean[good.size()];
        List<Track> current = new ArrayList<>();
        List<Track> drop = null;

        // 1) match existing tracks to detections: predicted centre + IoU +
        //    size ratio; vehicle subclass may drift (car<->truck) but the
        //    vehicle/non-vehicle split must agree.
        for (Track t : tracks) {
            float dtAge = clamp((nowMs - t.lastMs) / 1000f, 0f, 1f);
            float pcx = (t.left + t.right) / 2f + t.dcxDt * dtAge;
            float hPred = Math.max(0.02f, (t.bottom - t.top) + t.dhDt * dtAge);
            float pcy = t.bottom - hPred * 0.5f;
            int best = -1;
            float bestScore = -1e9f;
            for (int i = 0; i < good.size(); i++) {
                if (used[i]) continue;
                Det d = good.get(i);
                String dl = labelFor((int) d.cls);
                boolean dv = isVehicle(dl);
                if (dv != t.vehicle) continue;
                if (!dv && !dl.equals(t.label)) continue;
                float dcx = (d.left + d.right) / 2f;
                float dcy = (d.top + d.bottom) / 2f;
                float dist = Math.abs(dcx - pcx) + Math.abs(dcy - pcy);
                if (dist > 0.22f) continue;
                float ix = Math.min(t.right, d.right) - Math.max(t.left, d.left);
                float iy = Math.min(t.bottom, d.bottom) - Math.max(t.top, d.top);
                float inter = (ix > 0 && iy > 0) ? ix * iy : 0f;
                float union = (t.right - t.left) * (t.bottom - t.top)
                        + (d.right - d.left) * (d.bottom - d.top) - inter;
                float iou = union > 0 ? inter / union : 0f;
                float th = Math.max(0.01f, t.bottom - t.top);
                float dh = d.bottom - d.top;
                float sizeRatio = Math.min(th, dh) / Math.max(th, dh);
                float score = 2.0f * iou - 2.0f * dist + 0.5f * sizeRatio
                        + 0.25f * d.score;
                if (score > bestScore) { bestScore = score; best = i; }
            }
            if (best >= 0) {
                used[best] = true;
                updateTrack(t, good.get(best), nowMs);
                if (outOfRange(t)) {
                    // Receded beyond the priority range -> lock removed + dropped.
                    t.locked = false;
                    if (drop == null) drop = new ArrayList<>();
                    drop.add(t);
                } else {
                    current.add(t);
                }
            }
        }
        if (drop != null) tracks.removeAll(drop);

        // 2) create tracks for unmatched detections, closest/most important
        //    first; when slots are full evict the lowest-priority track.
        for (int i = 0; i < good.size(); i++) {
            if (used[i]) continue;
            Det d = good.get(i);
            String dl = labelFor((int) d.cls);
            if (!inRangeForNew(dl, distanceFor(dl, d.bottom - d.top))) continue; // never create far tracks
            if (tracks.size() >= MAX_TRACKS) {
                // slots full: drop the lowest-priority existing track when the
                // new detection is closer/more important (even if the old one
                // matched this frame, so nearby traffic is never refused).
                int worstIdx = -1;
                float worstKey = -1e9f;
                for (int k = 0; k < tracks.size(); k++) {
                    float kk = priorityKey(tracks.get(k));
                    if (kk > worstKey) { worstKey = kk; worstIdx = k; }
                }
                if (worstIdx < 0 || detPriorityKey(d) >= worstKey) continue;
                Track evicted = tracks.remove(worstIdx);
                current.remove(evicted);
            }
            Track t = new Track();
            t.id = nextTrackId++;
            t.left = d.left; t.top = d.top; t.right = d.right; t.bottom = d.bottom;
            t.score = d.score; t.cls = (int) d.cls;
            t.label = labelFor(t.cls);
            t.vehicle = isVehicle(t.label);
            t.hits = 1;
            t.lastMs = nowMs;
            t.firstMs = nowMs;
            t.prevLatMs = nowMs;
            t.prevRawH = d.bottom - d.top;
            t.prevRawCx = (d.left + d.right) / 2f;
            t.prevRawMs = nowMs;
            t.distanceM = distanceFor(t.label, t.prevRawH);
            tracks.add(t);
            current.add(t);
        }

        // 3) aggregate warnings + detection snapshot for this frame
        List<Detection> snapshot = new ArrayList<>();
        int vehCount = 0;
        String rearVeh = "";
        float rearDist = -1f;
        boolean rearWarn = false;
        float rearTtc = -1f;
        float rearSelDist = Float.MAX_VALUE;
        String rearWarnLabel = "";
        boolean overt = false;
        int overtSide = 0;
        float overtTtc = -1f;
        String overtLabel = "";
        boolean cutIn = false;
        int cutInSideAgg = 0;
        float cutInTtc = -1f;
        String cutInLabelAgg = "";
        float topRiskAgg = 0f;

        for (Track t : current) {
            float h = t.bottom - t.top;
            float cx = (t.left + t.right) / 2f;
            if (t.vehicle) vehCount++;
            if (t.risk > topRiskAgg) topRiskAgg = t.risk;
            // Moving-object gate: stationary non-vehicles (standing people,
            // parked bicycles) are tracked silently but not drawn/reported.
            if (!t.vehicle && !isMoving(t)) continue;
            // Snapshot NMS: skip near-duplicate boxes (same object detected
            // several times) so the HUD shows one box per object.
            boolean dup = false;
            for (Detection kept : snapshot) {
                float ix = Math.min(kept.right, t.right) - Math.max(kept.left, t.left);
                float iy = Math.min(kept.bottom, t.bottom) - Math.max(kept.top, t.top);
                if (ix <= 0 || iy <= 0) continue;
                float inter = ix * iy;
                float union = (kept.right - kept.left) * (kept.bottom - kept.top)
                        + (t.right - t.left) * (t.bottom - t.top) - inter;
                if (union > 0 && inter / union > 0.45f) { dup = true; break; }
            }
            if (!dup) {
                snapshot.add(new Detection(t.label, t.score, t.left, t.top, t.right, t.bottom,
                        t.vehicle, t.side, t.ttc, t.rearRisk, t.overtaking, t.id,
                        t.risk, t.cutIn, t.cutInTtc, t.distanceM,
                        t.lateralLanes, t.closingMps,
                        (nowMs - Math.max(t.firstMs, 1)) / 1000f, t.hits, false));
            }
            if (!t.vehicle) continue;

            if (t.side == 0 && t.bottom > 0.45f && h > 0.07f) {
                rearVeh = t.label;
                if (t.distanceM > 0 && (rearDist < 0 || t.distanceM < rearDist)) {
                    rearDist = t.distanceM;
                }
                if (t.rearRisk) {
                    float candTtc = rearTtcFor(t);
                    boolean better = !rearWarn
                            || (candTtc > 0 && (rearTtc <= 0 || candTtc < rearTtc))
                            || (candTtc <= 0 && rearTtc <= 0
                                && t.distanceM > 0 && t.distanceM < rearSelDist);
                    if (better) {
                        rearWarn = true;
                        rearTtc = candTtc;
                        rearSelDist = t.distanceM > 0 ? t.distanceM : Float.MAX_VALUE;
                        rearWarnLabel = t.label;
                    }
                }
            }
            if (t.overtaking) {
                if (!overt) {
                    overt = true; overtSide = t.side; overtTtc = t.ttc; overtLabel = t.label;
                } else if (t.ttc > 0 && (overtTtc < 0 || t.ttc < overtTtc)) {
                    overtTtc = t.ttc; overtSide = t.side; overtLabel = t.label;
                }
            }
            if (t.cutIn) {
                if (!cutIn || (t.cutInTtc > 0 && (cutInTtc < 0 || t.cutInTtc < cutInTtc))) {
                    cutIn = true; cutInSideAgg = t.side; cutInTtc = t.cutInTtc; cutInLabelAgg = t.label;
                }
            }
        }
        // prefer the nearest overtaking threat if one is on each side: keep first/worst ttc
        // Coast locked tracks that missed this scan: keep predicted boxes
        // (extrapolated by dh/dt and dcx/dt) for up to ~1.2s so confirmed
        // objects stay remembered without a full detector run every frame.
        // Warnings are not re-fired from coasted tracks (matched only).
        java.util.HashSet<Integer> currentIds = new java.util.HashSet<>();
        for (Track ct : current) currentIds.add(ct.id);
        int lockedAgg = 0;
        for (Track lt : tracks) {
            if (!lt.locked) continue;
            lockedAgg++;
            if (currentIds.contains(lt.id)) continue;
            long ageMs = nowMs - lt.lastMs;
            if (ageMs > 1200) continue;
            float age = ageMs / 1000f;
            float h0 = Math.max(0.02f, lt.bottom - lt.top);
            float hNew = clamp(h0 + lt.dhDt * age, 0.02f, 0.95f);
            float dCoast = distanceFor(lt.label, hNew);
            if (dCoast > 0 && dCoast > rangeLimitFor(lt)) {
                lt.locked = false;
                continue;
            }
            if (dCoast > 0) lt.distanceM = dCoast;
            float ratio = hNew / h0;
            float cx0 = (lt.left + lt.right) / 2f;
            float cxNew = clamp(cx0 + lt.dcxDt * age, 0.02f, 0.98f);
            float w0 = (lt.right - lt.left) * ratio;
            float bNew = clamp(lt.bottom + lt.dhDt * age * 0.7f, hNew, 1.0f);
            float lNew = clamp(cxNew - w0 / 2f, 0f, 1f);
            float rNew = clamp(cxNew + w0 / 2f, 0f, 1f);
            snapshot.add(new Detection(lt.label, lt.score, lNew, bNew - hNew, rNew, bNew,
                    lt.vehicle, lt.side, lt.ttc, false, false, lt.id,
                    lt.risk * 0.8f, false, -1f, lt.distanceM,
                    lt.lateralLanes, lt.closingMps,
                    (nowMs - Math.max(lt.firstMs, 1)) / 1000f, lt.hits, true));
        }
        lockedCount = lockedAgg;
        // Priority order for the HUD: closest same-lane (closing first), then
        // rear left/right blind-spot vehicles, then remaining nearby objects;
        // capped so only the most relevant objects around the car are shown.
        Collections.sort(snapshot, (a, b) -> Float.compare(priorityKey(a), priorityKey(b)));
        if (snapshot.size() > MAX_SNAPSHOT) {
            snapshot = new ArrayList<>(snapshot.subList(0, MAX_SNAPSHOT));
        }

        // Rear risk fires on image TTC or the GPS-gap/close-gap rules alone;
        // always publish a finite TTC (never Float.MAX_VALUE) to the HUD.
        if (!rearWarn) {
            for (Track rt : current) {
                if (rt.vehicle && rt.rearRisk) {
                    rearWarn = true;
                    rearWarnLabel = rt.label;
                    rearTtc = rearTtcFor(rt);
                    break;
                }
            }
        }
        updateRadar(current, tracks, nowMs);
        detections = snapshot;
        vehicleCount = vehCount;
        rearVehicleLabel = rearVeh;
        rearDistanceM = rearVeh.isEmpty() ? -1f : rearDist;
        rearCollisionWarning = rearWarn;
        rearTtcSec = (rearWarn && rearTtc > 0 && rearTtc < 60f) ? rearTtc : -1f;
        overtakeWarning = overt;
        overtakeSide = overt ? overtSide : 0;
        overtakeTtcSec = overt ? overtTtc : -1f;
        overtakeLabel = overt ? overtLabel : "";
        cutInWarning = cutIn;
        cutInSide = cutIn ? cutInSideAgg : 0;
        cutInTtcSec = cutIn ? cutInTtc : -1f;
        cutInLabel = cutIn ? cutInLabelAgg : "";
        topRisk = topRiskAgg;
    }

    /** Lane-relative lateral position (lane widths; + = vehicle-left side)
     *  from the object's bottom-contact centre. NaN when geometry invalid. */
    private float lateralLanesFor(float cxNorm, float bottomNorm) {
        if (!laneGeometryValid) return Float.NaN;
        float yTop = Math.max(1f, laneFitTopY);
        float yBot = (float) LdwDetector.GH - 2f;
        float t = 0f;
        if (yBot > yTop) t = clamp((bottomNorm * LdwDetector.GH - yTop) / (yBot - yTop), 0f, 1f);
        float lx = laneLeftTopX + (laneLeftBottomX - laneLeftTopX) * t;
        float rx = laneRightTopX + (laneRightBottomX - laneRightTopX) * t;
        float width = rx - lx;
        if (width < 40f) return Float.NaN;
        // Raw image coordinates: +x is image-right = vehicle LEFT (raw rear).
        float centre = (lx + rx) * 0.5f;
        float objX = cxNorm * LdwDetector.GW;
        return (objX - centre) / width;
    }

    /** Best available TTC for a rear-risk track: image TTC when valid, else
     *  gap / closing-speed time; -1 when neither can be estimated. */
    private static float rearTtcFor(Track t) {
        if (t.ttc > 0f) return t.ttc;
        if (t.distanceM > 0f && t.closingMps > 0.2f) {
            return clamp(t.distanceM / t.closingMps, 0.1f, 60f);
        }
        return -1f;
    }

    private static float closingFor(float distM, float dhDt, float labelHNorm) {
        if (distM <= 0 || dhDt <= 0 || labelHNorm <= 0) return -1f;
        return clamp(distM * (dhDt / labelHNorm), 0f, 60f);
    }

    /** Per-side radar occupancy from current + coasted vehicle tracks. The
     *  closest (highest-priority) vehicle within blind-spot range wins. */
    private void updateRadar(List<Track> current, List<Track> all, long nowMs) {
        RadarState left = radarLeft, right = radarRight;
        Track bestL = null, bestR = null;
        float bestConfL = -1f, bestConfR = -1f;
        float bestKeyL = Float.MAX_VALUE, bestKeyR = Float.MAX_VALUE;
        java.util.HashSet<Integer> curIds = new java.util.HashSet<>();
        for (Track ct : current) curIds.add(ct.id);
        for (Track t : all) {
            if (!t.vehicle) continue;
            long ageMs = nowMs - t.lastMs;
            boolean cur = curIds.contains(t.id);
            if (!cur && ageMs > 1200) continue;
            if (Float.isNaN(t.lateralLanes)) continue;
            if (t.distanceM <= 0 || t.distanceM > ADJACENT_RANGE_M) continue;
            float conf = t.score * clamp(t.hits / 5f, 0.2f, 1f)
                    * (cur ? 1f : 0.65f) * (laneGeometryValid ? Math.max(0.3f, laneConfidence) : 0.3f);
            if (conf < 0.18f) continue;
            // closest vehicle per side; confirmed / merging gets a small nudge
            float key = t.distanceM + (cur ? 0f : 4f)
                    - ((t.cutIn || t.overtaking) ? 3f : 0f);
            if (t.side < 0 && key < bestKeyL) { bestKeyL = key; bestConfL = conf; bestL = t; }
            if (t.side > 0 && key < bestKeyR) { bestKeyR = key; bestConfR = conf; bestR = t; }
        }
        applyRadarSide(left, bestL, bestConfL, nowMs);
        applyRadarSide(right, bestR, bestConfR, nowMs);
    }

    private void clearRadarSide(RadarState st) {
        st.state = RadarState.CLEAR;
        st.distanceM = -1f; st.closingMps = 0f; st.lateralLanes = 0f;
        st.confidence = 0f; st.trackId = -1; st.label = ""; st.stale = false;
    }

    private void applyRadarSide(RadarState st, Track t, float conf, long nowMs) {
        if (t == null || conf < 0.18f) { clearRadarSide(st); return; }
        boolean cur = (nowMs - t.lastMs) < 900;
        st.stale = !cur;
        float lat = Math.abs(t.lateralLanes);
        int s;
        if (t.cutIn) {
            s = RadarState.ENTERING;
        } else if (lat > 0.3f && lat < 0.72f) {
            s = RadarState.ENTERING;
        } else if ((t.distanceM > 0 && t.distanceM < 14f) || t.bottom > 0.62f) {
            s = RadarState.ALONGSIDE;
        } else {
            s = RadarState.APPROACHING;
        }
        st.state = s;
        st.distanceM = t.distanceM;
        st.closingMps = t.closingMps;
        st.lateralLanes = t.lateralLanes;
        st.confidence = conf;
        st.trackId = t.id;
        st.label = t.label;
        st.updatedMs = nowMs;
    }

    private void updateTrack(Track t, Det d, long nowMs) {
        float dt = Math.max(0.03f, Math.min(1.0f, (nowMs - t.prevRawMs) / 1000f));
        float newH = d.bottom - d.top;
        float newCx = (d.left + d.right) / 2f;
        float rateH = clamp((newH - t.prevRawH) / dt, -1.5f, 1.5f);
        float rateCx = clamp((newCx - t.prevRawCx) / dt, -2f, 2f);
        if (t.hits <= 1) {
            t.dhDt = rateH;
            t.dcxDt = rateCx;
        } else if (t.hits == 2) {
            t.dhDt = 0.50f * t.dhDt + 0.50f * rateH;
            t.dcxDt = 0.50f * t.dcxDt + 0.50f * rateCx;
        } else {
            // Slightly heavier smoothing after lock-on: detector box-height
            // jitter must not create phantom closing/TTC spikes.
            t.dhDt = 0.65f * t.dhDt + 0.35f * rateH;
            t.dcxDt = 0.65f * t.dcxDt + 0.35f * rateCx;
        }
        t.prevRawH = newH;
        t.prevRawCx = newCx;
        t.prevRawMs = nowMs;

        // smooth box for stable drawing
        float a = 0.55f;
        t.left += a * (d.left - t.left);
        t.top += a * (d.top - t.top);
        t.right += a * (d.right - t.right);
        t.bottom += a * (d.bottom - t.bottom);
        t.score = 0.5f * t.score + 0.5f * d.score;
        t.cls = (int) d.cls;
        t.label = labelFor(t.cls);
        t.vehicle = isVehicle(t.label);
        t.hits++;
        t.lastMs = nowMs;
        if (t.hits >= 3) classify(t);
        // Lock only within the object's priority range (blind-spot zone).
        if (outOfRange(t)) {
            t.locked = false;
        } else if (t.vehicle && t.hits >= 4 && t.score >= 0.5f) {
            t.locked = true;
        }
    }

    // Estimated gap distance from apparent size: dist = focal * realHeight / boxHeightPx.
    // Focal ~514px assumes ~70deg vertical FOV at 720p (typical UVC rear cam);
    // accuracy ~+-30% - used for HUD display and GPS-speed-fused thresholds.
    private static final float CAM_FOCAL_PX = 514f;

    private static float distanceFor(String label, float hNorm) {
        if (hNorm < 0.01f) return -1f;
        float realH = label.equals("truck") || label.equals("bus") ? 3.0f
                : label.equals("motorcycle") ? 1.2f
                : label.equals("car") ? 1.45f : 1.5f;
        float d = CAM_FOCAL_PX * realH / (hNorm * 720f);
        return d > 300f ? -1f : d;
    }

    /**
     * AI threat classification per track: TTC, rear-collision risk, overtaking,
     * cut-in prediction from lateral velocity, and a blended risk score 0..1.
     */
    private void classify(Track t) {
        float h = t.bottom - t.top;
        float cx = (t.left + t.right) / 2f;
        t.ttc = (t.dhDt > 0.02f && h > 0.06f) ? clamp(h / t.dhDt, 0.1f, 30f) : -1f;
        t.distanceM = distanceFor(t.label, h);
        t.closingMps = (t.distanceM > 0 && h > 0) ? closingFor(t.distanceM, t.dhDt, h) : -1f;
        float latNow = lateralLanesFor(cx, t.bottom);
        long nowTrack = t.lastMs;
        if (!Float.isNaN(latNow) && !Float.isNaN(t.prevLatLanes) && nowTrack > t.prevLatMs) {
            float dtLat = (nowTrack - t.prevLatMs) / 1000f;
            if (dtLat > 0.02f && dtLat < 2f) {
                float inst = clamp((latNow - t.prevLatLanes) / dtLat, -3f, 3f);
                t.latVelLanes = t.hits <= 3 ? inst : 0.55f * t.latVelLanes + 0.45f * inst;
            }
        }
        if (!Float.isNaN(latNow)) { t.prevLatLanes = latNow; t.prevLatMs = nowTrack; }
        t.lateralLanes = latNow;
        t.side = 0;
        t.rearRisk = false;
        t.overtaking = false;
        t.cutIn = false;
        t.cutInTtc = -1f;
        t.risk = 0f;

        // Risk features: urgency (TTC), closing speed, proximity, apparent size.
        float timeScore = (t.ttc > 0) ? clamp((3.5f - t.ttc) / 3.5f, 0f, 1f) : 0f;
        float closingScore = clamp(t.dhDt / 0.35f, 0f, 1f);
        float proximity = clamp((t.bottom - 0.40f) / 0.60f, 0f, 1f);
        float sizeScore = clamp((h - 0.06f) / 0.45f, 0f, 1f);
        float baseRisk = 0.40f * timeScore + 0.20f * closingScore
                + 0.20f * proximity + 0.12f * sizeScore;
        if (!t.vehicle) {
            // pedestrians / cyclists / other objects: proximity-dominant score
            t.rearStreak = 0;
            t.risk = clamp(0.65f * baseRisk + 0.12f * proximity, 0f, 1f);
            return;
        }

        // Lane-relative side when fused geometry is valid; fixed image
        // zones only as the uncalibrated fallback.
        boolean laneFused = !Float.isNaN(t.lateralLanes) && laneConfidence > 0.25f;
        int rawSide;
        if (laneFused) {
            // lateralLanes>0 = image-right = vehicle LEFT in raw rear view.
            rawSide = t.lateralLanes > 0.5f ? 1 : (t.lateralLanes < -0.5f ? -1 : 0);
        } else {
            rawSide = cx < 0.43f ? -1 : (cx > 0.57f ? 1 : 0);
        }
        int side = AdasConfig.MIRRORED ? rawSide : -rawSide;
        t.side = side;

        if (rawSide == 0) {
            // Ego lane (directly behind the car): collision risk from image
            // TTC, fused with GPS ego speed + estimated gap distance.
            boolean ttcRisk = t.ttc > 0 && t.ttc < 3.0f && h > 0.10f;
            float vMs = egoSpeedKmh > 2 ? egoSpeedKmh / 3.6f : -1f;
            // Short following gap while closing (gap < ~1.2s of travel).
            boolean gapRisk = vMs > 5f && t.distanceM > 0
                    && t.distanceM < vMs * 1.2f && h > 0.06f
                    && (t.dhDt > 0.02f || (t.closingMps > 0.6f && t.dhDt > 0.008f));
            // Very close follower even at low/unknown ego speed: only needs a
            // slight positive closing rate. With a valid low speed the limit
            // scales slightly; at standstill or unknown GPS the fixed 4 m
            // close-range rule still protects against a follower about to hit.
            float closeLimitM = vMs > 2f ? Math.max(4.0f, vMs * 0.35f) : 4.0f;
            boolean closeRisk = t.distanceM > 0
                    && t.distanceM < closeLimitM && h > 0.10f
                    && t.dhDt > 0.008f;
            boolean candidate = t.bottom > 0.45f && (ttcRisk || gapRisk || closeRisk);
            // Require two consecutive classifications so a single noisy box
            // growth cannot fire the rear-collision banner.
            if (candidate) t.rearStreak++;
            else t.rearStreak = 0;
            t.rearRisk = t.rearStreak >= 2;
        } else {
            // Adjacent lane: approaching quickly from behind, or already large
            // alongside (passing / in the blind-spot zone).
            t.rearStreak = 0;
            boolean adjacent = t.bottom > 0.42f && h > 0.08f && cx > 0.03f && cx < 0.97f;
            boolean fastApproach = t.ttc > 0 && t.ttc < 3.5f && h > 0.12f && t.dhDt > 0.04f;
            boolean alongside = h > 0.30f && t.bottom > 0.55f;
            t.overtaking = adjacent && (fastApproach || alongside);
        }

        // Cut-in prediction. With lane fusion: lateral velocity in lane
        // widths/s toward the ego lane (ego drift removed via lane-relative
        // coordinates). Fallback: raw image lateral velocity.
        float latSpeed;
        boolean towardCenter;
        float centerGap;
        if (laneFused) {
            latSpeed = Math.abs(t.latVelLanes);
            towardCenter = (t.lateralLanes > 0.5f && t.latVelLanes < -0.06f)
                    || (t.lateralLanes < -0.5f && t.latVelLanes > 0.06f);
            centerGap = Math.abs(Math.abs(t.lateralLanes) - 0.5f);
        } else {
            latSpeed = Math.abs(t.dcxDt);
            towardCenter = (rawSide < 0 && t.dcxDt > 0.055f)
                    || (rawSide > 0 && t.dcxDt < -0.055f);
            centerGap = Math.abs(0.5f - cx);
        }
        if (rawSide != 0 && t.hits >= 4 && h > 0.12f && t.bottom > 0.42f
                && towardCenter && centerGap < 0.45f && latSpeed > 0.01f) {
            float ct = centerGap / latSpeed;
            if (ct < 2.5f) {
                t.cutIn = true;
                t.cutInTtc = ct;
            }
        }
        float lateralThreat = towardCenter ? clamp(latSpeed / 0.30f, 0f, 1f) : 0f;

        float risk = baseRisk + 0.08f * lateralThreat;
        if (t.cutIn) {
            risk = Math.max(risk, 0.55f + 0.35f * clamp((2.5f - t.cutInTtc) / 2.5f, 0f, 1f));
        }
        if (t.overtaking) risk = Math.max(risk, 0.45f);
        if (t.rearRisk) risk = Math.max(risk, 0.60f);
        t.risk = clamp(risk, 0f, 1f);
    }
}
