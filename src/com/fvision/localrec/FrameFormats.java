package com.fvision.localrec;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

/** Captures one preview frame in a decoded, format-tagged form. */
public class FrameFormats {
    public enum Mode { YUV420, RGB565, RGBA, MJPEG, UNKNOWN }

    public static class Captured {
        public byte[] data;
        public int[] argb; // only for MJPEG (decoded pixels)
        public int w = 1280;
        public int h = 720;
        public Mode mode = Mode.UNKNOWN;
    }

    public static Captured capture(byte[] f) {
        if (f == null || f.length < 4) return null;
        Captured c = new Captured();
        c.data = f;
        if (f[0] == (byte) 0xFF && f[1] == (byte) 0xD8) {
            c.mode = Mode.MJPEG;
            Bitmap bmp = BitmapFactory.decodeByteArray(f, 0, f.length);
            if (bmp == null) return null;
            c.w = bmp.getWidth();
            c.h = bmp.getHeight();
            c.argb = new int[c.w * c.h];
            bmp.getPixels(c.argb, 0, c.w, 0, 0, c.w, c.h);
            bmp.recycle();
            return c;
        }
        if (f.length >= 1280 * 720 * 4) c.mode = Mode.RGBA;
        else if (f.length >= 1280 * 720 * 2) c.mode = Mode.RGB565;
        else if (f.length >= 1280 * 720 * 3 / 2) c.mode = Mode.YUV420;
        else c.mode = Mode.UNKNOWN;
        return c;
    }

    /** Luminance (0-255) at source pixel (x,y). */
    public static int luminance(Captured c, int x, int y) {
        if (x < 0 || y < 0 || x >= c.w || y >= c.h) return 0;
        switch (c.mode) {
            case YUV420:
                return c.data[y * c.w + x] & 0xFF;
            case RGB565: {
                int si = (y * c.w + x) * 2;
                int px = (c.data[si] & 0xFF) | ((c.data[si + 1] & 0xFF) << 8);
                return ((px >> 5) & 31) * 255 / 31;
            }
            case RGBA:
                return c.data[(y * c.w + x) * 4 + 1] & 0xFF;
            case MJPEG: {
                int p = c.argb[y * c.w + x];
                return (((p >> 16) & 0xFF) + ((p >> 8) & 0xFF) + (p & 0xFF)) / 3;
            }
            default:
                return 0;
        }
    }

    /** RGB (0-255 each) at source pixel (x,y) packed as 0xRRGGBB. */
    public static int rgb(Captured c, int x, int y) {
        if (x < 0 || y < 0 || x >= c.w || y >= c.h) return 0;
        switch (c.mode) {
            case YUV420: {
                // BT.601 limited-range conversion, subsampled chroma (2x2).
                int yy = c.data[y * c.w + x] & 0xFF;
                int cw = c.w / 2;
                int vOff = c.w * c.h;
                int uOff = vOff + cw * (c.h / 2);
                int u = (c.data[uOff + (y / 2) * cw + (x / 2)] & 0xFF) - 128;
                int v = (c.data[vOff + (y / 2) * cw + (x / 2)] & 0xFF) - 128;
                int r = clamp(yy + (int) (1.402f * v));
                int g = clamp(yy - (int) (0.344f * u + 0.714f * v));
                int b = clamp(yy + (int) (1.772f * u));
                return (r << 16) | (g << 8) | b;
            }
            case RGB565: {
                int si = (y * c.w + x) * 2;
                int px = (c.data[si] & 0xFF) | ((c.data[si + 1] & 0xFF) << 8);
                int r = ((px >> 11) & 31) * 255 / 31;
                int g = ((px >> 5) & 31) * 255 / 31;
                int b = (px & 31) * 255 / 31;
                return (r << 16) | (g << 8) | b;
            }
            case RGBA: {
                int si = (y * c.w + x) * 4;
                return ((c.data[si] & 0xFF) << 16) | ((c.data[si + 1] & 0xFF) << 8) | (c.data[si + 2] & 0xFF);
            }
            case MJPEG:
                return c.argb[y * c.w + x] & 0xFFFFFF;
            default:
                return 0;
        }
    }

    private static int clamp(int v) { return v < 0 ? 0 : (v > 255 ? 255 : v); }

    /** Downsampled luminance GW*GH by nearest-neighbour sampling. */
    public static int[] luminanceDownscale(Captured c, int gw, int gh) {
        return luminanceDownscale(c, gw, gh, null);
    }

    /** Reuses the supplied buffer when large enough (avoids per-frame alloc). */
    public static int[] luminanceDownscale(Captured c, int gw, int gh, int[] reuse) {
        int[] lum = (reuse != null && reuse.length >= gw * gh) ? reuse : new int[gw * gh];
        if (c.mode == Mode.YUV420 && c.data != null) {
            // Fast path: Y plane only, precomputed column map (no per-pixel div).
            int[] colMap = new int[gw];
            for (int x = 0; x < gw; x++) colMap[x] = x * c.w / gw;
            for (int y = 0; y < gh; y++) {
                int rowOff = (y * c.h / gh) * c.w;
                int outOff = y * gw;
                for (int x = 0; x < gw; x++) {
                    lum[outOff + x] = c.data[rowOff + colMap[x]] & 0xFF;
                }
            }
            return lum;
        }
        for (int y = 0; y < gh; y++) {
            int sy = y * c.h / gh;
            for (int x = 0; x < gw; x++) {
                int sx = x * c.w / gw;
                lum[y * gw + x] = luminance(c, sx, sy);
            }
        }
        return lum;
    }
}
