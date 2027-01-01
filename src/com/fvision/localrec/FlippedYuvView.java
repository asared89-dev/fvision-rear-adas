package com.fvision.localrec;

import android.content.Context;
import android.graphics.PixelFormat;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * YUV420 preview surface for the rear camera, with a shader-based horizontal
 * mirror toggle and 16:9 letterboxing.
 *
 * The native library draws the raw rear feed to its own surface and ignores
 * View transforms on this ROM, so both the mirrored and raw modes are rendered
 * here from the YUV frames uploaded by the preview callback. Rendering raw
 * through this view as well keeps letterboxing and overlay alignment identical
 * in both modes (the native full-pane preview is only used until the first
 * YUV frame arrives). The surface is translucent until a valid YUV420 frame
 * arrives, so the native preview shows through as a fallback for other formats.
 */
public class FlippedYuvView extends GLSurfaceView {
    private static final String TAG = "LocalRec";
    private static final int W = 1280, H = 720;
    private static final int Y_SIZE = W * H;              // 921600
    private static final int UV_SIZE = (W / 2) * (H / 2); // 230400

    private volatile byte[] frame = null;
    private volatile int seq = 0;
    private volatile boolean mirror = true;
    private volatile boolean hasFrame = false;

    public FlippedYuvView(Context ctx) {
        super(ctx);
        setEGLContextClientVersion(2);
        setEGLConfigChooser(8, 8, 8, 8, 16, 0);
        getHolder().setFormat(PixelFormat.TRANSLUCENT);
        setRenderer(new RendererImpl());
        setRenderMode(GLSurfaceView.RENDERMODE_WHEN_DIRTY);
    }

    /** Called from the preview callback thread with each new raw frame. */
    public void publishFrame(byte[] f) {
        if (f == null || f.length < Y_SIZE + 2 * UV_SIZE) return;
        if (f[0] == (byte) 0xFF && f[1] == (byte) 0xD8) return; // MJPEG: no YUV planes
        frame = f;
        seq++;
        hasFrame = true;
        requestRender();
    }

    public boolean hasFrame() {
        return hasFrame;
    }

    /** Switch between mirrored rear-view and raw unmirrored orientation. */
    public void setMirror(boolean m) {
        if (mirror != m) {
            mirror = m;
            requestRender();
        }
    }

    private class RendererImpl implements GLSurfaceView.Renderer {
        private int program = 0;
        private int texY = 0, texU = 0, texV = 0;
        private int posLoc = -1, uvLoc = -1;
        private int uYLoc = -1, uULoc = -1, uVLoc = -1, uMirrorLoc = -1;
        private int uploadedSeq = -1;
        private boolean ready = false;
        private FloatBuffer posBuf = null, uvBuf = null;
        // Direct buffers are REQUIRED: heap buffers segfault some Mali drivers in glTexSubImage2D.
        private ByteBuffer yDirect, uDirect, vDirect;

        private static final String VERT =
                "attribute vec4 aPos;\n" +
                "attribute vec2 aUv;\n" +
                "varying vec2 vUv;\n" +
                "void main(){ vUv = aUv; gl_Position = aPos; }\n";
        private static final String FRAG =
                "precision mediump float;\n" +
                "uniform sampler2D uY;\n" +
                "uniform sampler2D uU;\n" +
                "uniform sampler2D uV;\n" +
                "uniform float uMirror;\n" +
                "varying vec2 vUv;\n" +
                "void main(){\n" +
                "  vec2 uv = vec2(uMirror > 0.5 ? 1.0 - vUv.x : vUv.x, vUv.y);\n" +
                "  float y = texture2D(uY, uv).r;\n" +
                "  float u = texture2D(uU, uv).r - 0.5;\n" +
                "  float v = texture2D(uV, uv).r - 0.5;\n" +
                "  vec3 rgb = vec3(y + 1.402 * v, y - 0.34413 * u - 0.71414 * v, y + 1.772 * u);\n" +
                "  gl_FragColor = vec4(clamp(rgb, 0.0, 1.0), 1.0);\n" +
                "}\n";

        private int compile(int type, String src) {
            int sh = GLES20.glCreateShader(type);
            GLES20.glShaderSource(sh, src);
            GLES20.glCompileShader(sh);
            int[] ok = new int[1];
            GLES20.glGetShaderiv(sh, GLES20.GL_COMPILE_STATUS, ok, 0);
            if (ok[0] == 0) {
                Log.w(TAG, "flip shader compile failed: " + GLES20.glGetShaderInfoLog(sh));
                return 0;
            }
            return sh;
        }

        private int makeTex(int w, int h) {
            int[] tex = new int[1];
            GLES20.glGenTextures(1, tex, 0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0]);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE, w, h, 0,
                    GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, null);
            return tex[0];
        }

        @Override public void onSurfaceCreated(GL10 gl, EGLConfig config) {
            int vs = compile(GLES20.GL_VERTEX_SHADER, VERT);
            int fs = compile(GLES20.GL_FRAGMENT_SHADER, FRAG);
            program = GLES20.glCreateProgram();
            if (vs != 0) GLES20.glAttachShader(program, vs);
            if (fs != 0) GLES20.glAttachShader(program, fs);
            GLES20.glLinkProgram(program);
            posLoc = GLES20.glGetAttribLocation(program, "aPos");
            uvLoc = GLES20.glGetAttribLocation(program, "aUv");
            uYLoc = GLES20.glGetUniformLocation(program, "uY");
            uULoc = GLES20.glGetUniformLocation(program, "uU");
            uVLoc = GLES20.glGetUniformLocation(program, "uV");
            uMirrorLoc = GLES20.glGetUniformLocation(program, "uMirror");
            texY = makeTex(W, H);
            texU = makeTex(W / 2, H / 2);
            texV = makeTex(W / 2, H / 2);
            yDirect = ByteBuffer.allocateDirect(Y_SIZE).order(ByteOrder.nativeOrder());
            uDirect = ByteBuffer.allocateDirect(UV_SIZE).order(ByteOrder.nativeOrder());
            vDirect = ByteBuffer.allocateDirect(UV_SIZE).order(ByteOrder.nativeOrder());
            ready = program != 0 && texY != 0 && texU != 0 && texV != 0;
            float[] posArr = {-1f, -1f, 0f, 1f, -1f, 0f, -1f, 1f, 0f, 1f, 1f, 0f};
            float[] uvArr = {0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f};
            posBuf = ByteBuffer.allocateDirect(posArr.length * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
            posBuf.put(posArr).position(0);
            uvBuf = ByteBuffer.allocateDirect(uvArr.length * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
            uvBuf.put(uvArr).position(0);
            Log.i(TAG, "flip renderer ready=" + ready);
        }

        private int viewW = 1280, viewH = 720;

        @Override public void onSurfaceChanged(GL10 gl, int width, int height) {
            viewW = width; viewH = height;
        }

        @Override public void onDrawFrame(GL10 gl) {
            if (!ready) {
                GLES20.glClearColor(0f, 0f, 0f, 0f);
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
                return;
            }
            byte[] f = frame;
            int s = seq;
            if (f != null && s != uploadedSeq && f.length >= Y_SIZE + 2 * UV_SIZE
                    && yDirect != null && uDirect != null && vDirect != null) {
                yDirect.clear(); yDirect.put(f, 0, Y_SIZE); yDirect.position(0);
                // Source is YV12 (V plane first): P1=V, P2=U.
                uDirect.clear(); uDirect.put(f, Y_SIZE + UV_SIZE, UV_SIZE); uDirect.position(0);
                vDirect.clear(); vDirect.put(f, Y_SIZE, UV_SIZE); vDirect.position(0);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texY);
                GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, W, H,
                        GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, yDirect);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texU);
                GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, W / 2, H / 2,
                        GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, uDirect);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE2);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texV);
                GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, W / 2, H / 2,
                        GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, vDirect);
                uploadedSeq = s;
            }
            if (uploadedSeq < 0) {
                GLES20.glClearColor(0f, 0f, 0f, 0f);
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
                return;
            }
            // Letterbox: clear opaque black, then draw the quad in a
            // 16:9-fit viewport (preserves aspect in split/portrait panes).
            GLES20.glViewport(0, 0, viewW, viewH);
            GLES20.glClearColor(0f, 0f, 0f, 1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            int fitW = viewW, fitH = viewH;
            float sa = viewH == 0 ? 1.7778f : (float) viewW / viewH;
            float va = 1280f / 720f;
            if (sa > va) fitW = (int) (viewH * va); else fitH = (int) (viewW / va);
            GLES20.glViewport((viewW - fitW) / 2, (viewH - fitH) / 2, fitW, fitH);
            GLES20.glUseProgram(program);
            GLES20.glUniform1f(uMirrorLoc, mirror ? 1f : 0f);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texY);
            GLES20.glUniform1i(uYLoc, 0);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texU);
            GLES20.glUniform1i(uULoc, 1);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE2);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texV);
            GLES20.glUniform1i(uVLoc, 2);

            posBuf.position(0);
            uvBuf.position(0);
            GLES20.glEnableVertexAttribArray(posLoc);
            GLES20.glVertexAttribPointer(posLoc, 3, GLES20.GL_FLOAT, false, 0, posBuf);
            GLES20.glEnableVertexAttribArray(uvLoc);
            GLES20.glVertexAttribPointer(uvLoc, 2, GLES20.GL_FLOAT, false, 0, uvBuf);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            GLES20.glDisableVertexAttribArray(posLoc);
            GLES20.glDisableVertexAttribArray(uvLoc);
        }
    }
}
