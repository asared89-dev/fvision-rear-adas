package com.fvision.localrec;

/**
 * Tiny on-device neural network (8 inputs -> 8 tanh hidden -> sigmoid) that
 * learns what a real lane-line edge looks like on THIS camera/road and scores
 * lane-edge candidates during detection.
 *
 * Self-supervised online learning: whenever the geometric lane fit is valid,
 * edge candidates on the fitted lane lines are used as positive examples and
 * strong non-lane edge candidates as negatives; weights are updated with SGD
 * (few steps per frame). The model therefore adapts to road paint, lighting,
 * shadows and sensor character over time. Pure Java - no external runtime.
 */
public class LaneAi {
    public static final int N_IN = 8;
    public static final int N_HID = 8;

    private final float[][] w1 = new float[N_HID][N_IN];
    private final float[] b1 = new float[N_HID];
    private final float[] w2 = new float[N_HID];
    private float b2 = 0f;
    private final float[] h = new float[N_HID];

    private long samples = 0;
    private float lossEma = 0.69f;
    private final java.util.Random rnd = new java.util.Random(7);

    public LaneAi() {
        for (int i = 0; i < N_HID; i++) {
            for (int j = 0; j < N_IN; j++) w1[i][j] = (float) (rnd.nextGaussian() * 0.35);
            b1[i] = 0.1f * (float) rnd.nextGaussian();
            w2[i] = (float) (rnd.nextGaussian() * 0.2);
        }
    }

    /** Probability (0..1) that a candidate edge is a real lane-line edge. */
    public float predict(float[] x) {
        float z = b2;
        for (int i = 0; i < N_HID; i++) {
            float s = b1[i];
            for (int j = 0; j < N_IN; j++) s += w1[i][j] * x[j];
            h[i] = (float) Math.tanh(s);
            z += w2[i] * h[i];
        }
        if (z > 20f) return 1f;
        if (z < -20f) return 0f;
        return 1f / (1f + (float) Math.exp(-z));
    }

    /** One SGD step with label y (1 = lane edge, 0 = non-lane), input x in 0..1. */
    public void train(float[] x, float y) {
        float p = predict(x);
        float err = p - y;
        float lr = 0.08f / (1f + samples * 1e-4f);
        if (lr < 0.025f) lr = 0.025f;
        for (int i = 0; i < N_HID; i++) {
            float dh = err * w2[i] * (1f - h[i] * h[i]);
            float gw2 = err * h[i];
            w2[i] -= lr * gw2;
            for (int j = 0; j < N_IN; j++) w1[i][j] -= lr * dh * x[j];
            b1[i] -= lr * dh;
        }
        b2 -= lr * err;
        samples++;
        float pf = Math.max(1e-4f, Math.min(1f - 1e-4f, p));
        float loss = (float) (-(y * Math.log(pf) + (1f - y) * Math.log(1f - pf)));
        lossEma = 0.98f * lossEma + 0.02f * loss;
    }

    public long samples() { return samples; }
    public float loss() { return lossEma; }
    /** True once enough self-supervised examples have been seen to trust the model. */
    public boolean isReady() { return samples >= 100; }

    // ---- persistence helpers (String <-> weights) -------------------------

    public String exportState() {
        StringBuilder sb = new StringBuilder();
        sb.append(samples).append(';').append(lossEma);
        for (int i = 0; i < N_HID; i++) {
            for (int j = 0; j < N_IN; j++) sb.append(';').append(w1[i][j]);
            sb.append(';').append(b1[i]);
            sb.append(';').append(w2[i]);
        }
        sb.append(';').append(b2);
        return sb.toString();
    }

    public void importState(String s) {
        if (s == null || s.isEmpty()) return;
        try {
            String[] parts = s.split(";");
            int idx = 0;
            long smp = Long.parseLong(parts[idx++]);
            float loss = Float.parseFloat(parts[idx++]);
            float[][] nw1 = new float[N_HID][N_IN];
            float[] nb1 = new float[N_HID];
            float[] nw2 = new float[N_HID];
            for (int i = 0; i < N_HID; i++) {
                for (int j = 0; j < N_IN; j++) nw1[i][j] = Float.parseFloat(parts[idx++]);
                nb1[i] = Float.parseFloat(parts[idx++]);
                nw2[i] = Float.parseFloat(parts[idx++]);
            }
            float nb2 = Float.parseFloat(parts[idx]);
            for (int i = 0; i < N_HID; i++) {
                System.arraycopy(nw1[i], 0, w1[i], 0, N_IN);
                b1[i] = nb1[i];
                w2[i] = nw2[i];
            }
            b2 = nb2;
            samples = smp;
            lossEma = loss;
        } catch (Throwable ignored) {
            // keep current weights on malformed state
        }
    }
}
