package com.fvision.localrec;

import android.Manifest;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.opengl.GLSurfaceView;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import com.fvision.camera.bean.DevFileName;
import com.fvision.camera.iface.ICoreClientCallback;
import com.fvision.camera.manager.DevFileNameManager;
import com.huiying.cameramjpeg.UvcCamera;
import com.serenegiant.usb.IFrameCallback;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * FVision Rear ADAS activity: UVC rear-camera preview, lane-departure and
 * vehicle/radar overlays, fully on-device with no license or network use.
 */
public class MainActivity extends Activity {
    private static final String TAG = "LocalRec";
    private static final String AI_PREFS = "adas_ai";
    private static final int PERM_REQ = 1;

    private GLSurfaceView surfaceView;
    private OverlayView overlayView;
    private TextView statusView;
    private TextView cameraStateView;
    private TextView pillView;
    private TextView debugView;
    private Chip laneChip, rearChip, overtakeChip, speedChip, objectsChip;
    private Button adasButton;
    private Button ldwButton;
    private Button settingsButton;
    private TextView liveDot;
    private View topBarView;
    private View bottomRowView;
    private boolean settingsOpen = false;
    private volatile boolean ldwEnabled = true;
    private boolean debugEnabled = false;
    private long lastTickMs = 0;
    private long lastTickFrames = 0;
    private long lastWatchFrames = -1;
    private int staleTicks = 0;
    private UvcCamera camera;
    private volatile long previewFrames = 0;
    private volatile String frameFormat = "?";
    private volatile int lastFrameLen = 0;
    private volatile boolean customEnabled = true;
    private final AtomicBoolean frameBusy = new AtomicBoolean(false);
    private final LdwDetector ldw = new LdwDetector();
    private final VehicleDetector vehicleDetector = new VehicleDetector();
    private volatile float gpsSpeedKmh = -1f;
    private volatile long lastGpsFixMs = 0;
    private Button flipButton;
    private FrameLayout videoContainer;
    private FrameLayout surfaceContainer;
    private ScrollView buttonsScroll;
    private LinearLayout buttonsColA, buttonsColB;
    private View chipsRowView;
    private TextView versionView;
    private FlippedYuvView yuvFlipView;
    private volatile boolean flipView = true;
    private LocationManager locationManager;
    private final LocationListener locationListener = new LocationListener() {
        @Override public void onLocationChanged(Location loc) {
            if (loc != null && loc.hasSpeed()) {
                float inst = loc.getSpeed() * 3.6f;
                gpsSpeedKmh = gpsSpeedKmh < 0 ? inst : 0.6f * gpsSpeedKmh + 0.4f * inst;
                lastGpsFixMs = System.currentTimeMillis();
            }
        }
        @Override public void onStatusChanged(String p, int s, Bundle e) {}
        @Override public void onProviderEnabled(String p) {}
        @Override public void onProviderDisabled(String p) {}
    };
    private int aiSaveTick = 0;
    private String appVersionName = "?";
    private View lanePanelView;
    private TextView laneSub;
    private TextView horizVal, biasVal, widthVal, sensVal;
    private LinearLayout laneRowsWrap, laneColA, laneColB;
    private LinearLayout rowHorizon, rowBias, rowWidth, rowSens;
    private LinearLayout laneBtnRow;
    private boolean lanePanelOpen = false;
    private boolean lanePanelCompact = false;
    private int lastRootWidth = 0, lastRootHeight = 0;
    private float manHadj = 0f, manBadj = 0f, manWadj = 0f, manSens = 1.5f;
    private int calibTapCount = 0;
    private final float[] calibTapX = new float[4];
    private final float[] calibTapY = new float[4];
    private boolean calibGuideValid = false;
    private float calibGuideAL, calibGuideBL, calibGuideAR, calibGuideBR, calibGuideHz;
    private static final String CALIB_INTRO =
            "Tap the top and bottom of one lane line, then the top and bottom of the other lane line.";
    private int ldwLogTick = 0;
    private int[] lumReuse = null;
    private boolean surfaceReady = false;
    private boolean cameraStarted = false;
    private static final String USB_PERMISSION_ACTION = "com.fvision.localrec.USB_PERMISSION";
    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (USB_PERMISSION_ACTION.equals(action)) {
                boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                Log.i(TAG, "USB permission granted=" + granted);
                toast("USB permission=" + granted);
                if (granted) maybeInitCamera();
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                Log.i(TAG, "USB device detached");
                cameraStarted = false;
                staleTicks = 0;
                lastWatchFrames = -1;
            } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
                Log.i(TAG, "USB device attached");
                if (!cameraStarted) ui.postDelayed(() -> maybeInitCamera(), 1000);
            }
        }
    };
    private HandlerThread adasThread;
    private Handler adasHandler;
    private HandlerThread detectThread;
    private Handler detectHandler;
    private final AtomicBoolean detectBusy = new AtomicBoolean(false);
    private volatile long lastDetectSubmitMs = 0;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private static final int COLOR_OK = 0xFF39D98A;
    private static final int COLOR_WARN = 0xFFFFB020;
    private static final int COLOR_DANGER = 0xFFFF4D4F;
    private static final int COLOR_TEXT = 0xFFEEF4FB;
    private static final int COLOR_MUTED = 0xFF9FB0C3;

    private final Runnable statusTick = new Runnable() {
        @Override public void run() {
            long now = System.currentTimeMillis();
            long frames = previewFrames;
            long dt = now - lastTickMs;
            int fps = lastTickMs == 0 ? 0
                    : (int) Math.round((frames - lastTickFrames) * 1000.0 / Math.max(1, dt));
            lastTickFrames = frames;
            lastTickMs = now;

            LdwDetector.Result r = ldw.getResult();
            if (laneChip != null) {
                if (!customEnabled) laneChip.set("paused", COLOR_MUTED);
                else if (!ldwEnabled) laneChip.set("off", COLOR_MUTED);
                else if (!r.laneFound) laneChip.set("no lane", COLOR_MUTED);
                else if (r.warning) laneChip.set(r.warningSide < 0 ? "LEFT!" : "RIGHT!", COLOR_DANGER);
                else if (Math.abs(r.offsetPx) > r.laneWidthPx * 0.22f) {
                    boolean driftLeft = (r.offsetPx > 0) == AdasConfig.MIRRORED;
                    laneChip.set(driftLeft ? "left drift" : "right drift", COLOR_WARN);
                }
                else laneChip.set("centered", COLOR_OK);
            }
            if (rearChip != null) {
                if (!customEnabled) rearChip.set("paused", COLOR_MUTED);
                else if (vehicleDetector.rearCollisionWarning)
                    rearChip.set(String.format(java.util.Locale.US, "closing %.1fs", vehicleDetector.rearTtcSec), COLOR_DANGER);
                else if (!vehicleDetector.rearVehicleLabel.isEmpty())
                    rearChip.set(vehicleDetector.rearVehicleLabel
                            + (vehicleDetector.rearDistanceM > 0
                            ? " " + Math.round(vehicleDetector.rearDistanceM) + "m" : ""), COLOR_TEXT);
                else rearChip.set("clear", COLOR_OK);
            }
            if (overtakeChip != null) {
                if (!customEnabled) overtakeChip.set("paused", COLOR_MUTED);
                else if (vehicleDetector.cutInWarning) {
                    String t = String.format(java.util.Locale.US, "cut-in %s%s",
                            vehicleDetector.cutInSide < 0 ? "L" : "R",
                            vehicleDetector.cutInTtcSec > 0
                                    ? " " + String.format(java.util.Locale.US, "%.1fs", vehicleDetector.cutInTtcSec) : "");
                    overtakeChip.set(t, vehicleDetector.cutInTtcSec > 0 && vehicleDetector.cutInTtcSec < 1.5f
                            ? COLOR_DANGER : COLOR_WARN);
                } else if (vehicleDetector.overtakeWarning) {
                    String t = String.format(java.util.Locale.US, "%s %s",
                            vehicleDetector.overtakeSide < 0 ? "LEFT" : "RIGHT",
                            vehicleDetector.overtakeTtcSec > 0
                                    ? String.format(java.util.Locale.US, "%.1fs", vehicleDetector.overtakeTtcSec) : "");
                    overtakeChip.set(t.trim(), vehicleDetector.overtakeTtcSec > 0 && vehicleDetector.overtakeTtcSec < 1.5f
                            ? COLOR_DANGER : COLOR_WARN);
                } else overtakeChip.set("clear", COLOR_OK);
            }
            if (speedChip != null) {
                speedChip.set(effectiveSpeedKmh() < 0 ? "—" : String.format(java.util.Locale.US, "%.0f km/h", effectiveSpeedKmh()),
                        effectiveSpeedKmh() < 0 ? COLOR_MUTED : COLOR_TEXT);
            }
            if (overlayView != null) overlayView.setHudSpeed(effectiveSpeedKmh());
            if (objectsChip != null) {
                int n = vehicleDetector.detections != null ? vehicleDetector.detections.size() : 0;
                objectsChip.set(n == 0 ? "none" : String.valueOf(n), n > 0 ? COLOR_TEXT : COLOR_MUTED);
            }
            if (cameraStateView != null) {
                cameraStateView.setText(!cameraStarted ? "camera not started"
                        : frames == 0 ? "waiting for camera…"
                        : "live · " + fps + " fps · " + frameFormat + " · v" + appVersionName);
            }
            if (liveDot != null) {
                liveDot.setTextColor(!cameraStarted ? COLOR_DANGER
                        : frames == 0 ? COLOR_WARN : COLOR_OK);
            }
            if (pillView != null) {
                if (!ldwEnabled) pillView.setText("LDW off");
                else if (r.calibrated) pillView.setText("AI OK");
                else pillView.setText("AI CALIBRATING " + Math.round(r.calibProgress * 100) + "%");
            }
            if (++ldwLogTick >= 5) {
                ldwLogTick = 0;
                Log.i(TAG, "LDW lane=" + r.laneFound
                        + " cal=" + Math.round(r.calibProgress * 100) + "%"
                        + " conf=" + String.format(java.util.Locale.US, "%.2f", r.calibConfidence)
                        + " hz=" + String.format(java.util.Locale.US, "%.0f", r.horizonY)
                        + " prior=" + String.format(java.util.Locale.US, "%.0f", r.horizonPrior)
                        + " bias=" + String.format(java.util.Locale.US, "%.1f", r.centerBias)
                        + " refW=" + String.format(java.util.Locale.US, "%.0f", r.refLaneWidthPx)
                        + " off=" + String.format(java.util.Locale.US, "%.0f", r.offsetPx)
                        + " w=" + String.format(java.util.Locale.US, "%.0f", r.laneWidthPx)
                        + " aiN=" + r.aiSamples
                        + " aiLoss=" + String.format(java.util.Locale.US, "%.3f", r.aiLoss)
                        + " diagB=" + r.diagBands + " st=" + r.diagStage
                        + " wFit=" + String.format(java.util.Locale.US, "%.0f", r.diagWidth)
                        + " hzFit=" + String.format(java.util.Locale.US, "%.0f", r.diagHz)
                        + " coast=" + r.laneCoasted + " geo=" + r.geometryValid
                        + " latC=" + String.format(java.util.Locale.US, "%.2f", r.laneConfidence)
                        + " age=" + r.fitAgeMs);
            }
            if (statusView != null) {
                statusView.setText(clipDebug("previewFrames=" + frames + " fps=" + fps
                        + " fmt=" + frameFormat + " len=" + lastFrameLen
                        + " lane=" + r.laneFound
                        + " off=" + String.format(java.util.Locale.US, "%.0f", r.offsetPx)
                        + " w=" + String.format(java.util.Locale.US, "%.0f", r.laneWidthPx)
                        + " LDW=" + (r.warning ? (r.warningSide < 0 ? "LEFT!" : "RIGHT!") : "-")
                        + " cal=" + Math.round(r.calibProgress * 100) + "%"
                        + " conf=" + String.format(java.util.Locale.US, "%.2f", r.calibConfidence)
                        + " q=" + String.format(java.util.Locale.US, "%.2f", r.sceneQuality)
                        + " prior=" + String.format(java.util.Locale.US, "%.0f", r.horizonPrior)
                        + " calSamples=" + r.calibSamples
                        + " hz=" + String.format(java.util.Locale.US, "%.0f", r.horizonY)
                        + " bias=" + String.format(java.util.Locale.US, "%.1f", r.centerBias)
                        + " refW=" + String.format(java.util.Locale.US, "%.0f", r.refLaneWidthPx)
                        + " aiN=" + r.aiSamples
                        + " aiLoss=" + String.format(java.util.Locale.US, "%.3f", r.aiLoss)
                        + " aiP=" + String.format(java.util.Locale.US, "%.2f", r.aiLaneProb)
                        + " gps=" + String.format(java.util.Locale.US, "%.0f", effectiveSpeedKmh()) + "km/h"
                        + " rearVeh=" + vehicleDetector.rearVehicleLabel
                        + " dist=" + String.format(java.util.Locale.US, "%.0f", vehicleDetector.rearDistanceM)
                        + " REAR=" + vehicleDetector.rearCollisionWarning
                        + String.format(java.util.Locale.US, "%.1f", vehicleDetector.rearTtcSec)
                        + " OVERTAKE=" + vehicleDetector.overtakeWarning
                        + " side=" + vehicleDetector.overtakeSide
                        + String.format(java.util.Locale.US, "%.1f", vehicleDetector.overtakeTtcSec)
                        + " CUTIN=" + vehicleDetector.cutInWarning
                        + " cutSide=" + vehicleDetector.cutInSide
                        + String.format(java.util.Locale.US, "%.1f", vehicleDetector.cutInTtcSec)
                        + " risk=" + String.format(java.util.Locale.US, "%.2f", vehicleDetector.topRisk)
                        + " veh=" + vehicleDetector.vehicleCount
                        + " obj=" + vehicleDetector.topLabel + String.format(java.util.Locale.US, "%.2f", vehicleDetector.topScore)
                        + " detMs=" + String.format(java.util.Locale.US, "%.0f", vehicleDetector.detectMs)
                        + " det=" + vehicleDetector.detectCount
                        + " lock=" + vehicleDetector.lockedCount
                        + " radL=" + vehicleDetector.radarLeft.state + ":" + vehicleDetector.radarLeft.trackId
                        + "@" + String.format(java.util.Locale.US, "%.0f", vehicleDetector.radarLeft.distanceM)
                        + " radR=" + vehicleDetector.radarRight.state + ":" + vehicleDetector.radarRight.trackId
                        + "@" + String.format(java.util.Locale.US, "%.0f", vehicleDetector.radarRight.distanceM)
                        + " latConf=" + String.format(java.util.Locale.US, "%.2f", vehicleDetector.laneConfidence)
                        + " custom=" + customEnabled + " ldw=" + ldwEnabled));
            }
            if (overlayView != null) overlayView.invalidate();
            ui.postDelayed(this, 1000);
        }
    };

    /** Preview watchdog: restart preview if frames stall, re-init camera if still stuck. */
    private final Runnable watchdog = new Runnable() {
        @Override public void run() {
            if (cameraStarted) {
                long f = previewFrames;
                if (f == lastWatchFrames) {
                    staleTicks++;
                    if (staleTicks == 2) {
                        Log.w(TAG, "preview stalled at frames=" + f + ", restarting preview");
                        restartPreview();
                    } else if (staleTicks >= 4) {
                        Log.w(TAG, "preview still stalled, re-initializing camera");
                        reinitCamera();
                    }
                } else {
                    staleTicks = 0;
                    lastWatchFrames = f;
                }
            }
            ui.postDelayed(this, 3000);
        }
    };

    private void restartPreview() {
        try {
            if (camera != null) {
                camera.stopPreview();
                camera.startPreview();
            }
        } catch (Throwable e) {
            Log.e(TAG, "restartPreview failed", e);
        }
    }

    private void reinitCamera() {
        cameraStarted = false;
        staleTicks = 0;
        lastWatchFrames = -1;
        try { if (camera != null) camera.releaseUvccamera(); } catch (Throwable ignored) {}
        camera = null;
        ui.postDelayed(MainActivity.this::maybeInitCamera, 800);
    }

    /** Main preview frame callback: feeds the from-scratch LDW detector.
     *  Anonymous class (like the original ADAS callback) so native JNI
     *  method lookup on the callback object works reliably. */
    private final IFrameCallback previewCallback = new IFrameCallback() {
        @Override public void onFrame(byte[] frame) {
            if (frame == null || frame.length == 0) return;
            previewFrames++;
            lastFrameLen = frame.length;
            if (previewFrames <= 5 || previewFrames % 300 == 0) {
                StringBuilder hex = new StringBuilder();
                for (int i = 0; i < Math.min(8, frame.length); i++) {
                    hex.append(String.format("%02X", frame[i] & 0xFF));
                }
                Log.i(TAG, "preview frame #" + previewFrames + " len=" + frame.length + " head=" + hex);
            }
            if (yuvFlipView != null) yuvFlipView.publishFrame(frame);
            if (!customEnabled) return;
            if (!frameBusy.compareAndSet(false, true)) return; // drop if detector busy
            // No clone: the native side allocates a fresh array per frame
            // (same assumption as the original ForegroundService ADAS path).
            adasHandler.post(() -> {
                try { processPreviewFrame(frame); } finally { frameBusy.set(false); }
            });
        }
    };

    /** GPS speed with staleness check (unknown = -1 when no fresh fix). */
    private float effectiveSpeedKmh() {
        return (lastGpsFixMs != 0 && System.currentTimeMillis() - lastGpsFixMs < 10000)
                ? gpsSpeedKmh : -1f;
    }

    /** Feed the latest lane geometry into object classification (radar fusion). */
    private void pushLaneGeometryToDetector() {
        LdwDetector.Result r = ldw.getResult();
        vehicleDetector.laneGeometryValid = r.geometryValid;
        vehicleDetector.laneCoasted = r.laneCoasted;
        vehicleDetector.laneConfidence = r.laneConfidence;
        vehicleDetector.laneFitAgeMs = r.fitAgeMs;
        vehicleDetector.laneFitTopY = r.fitTopY;
        if (r.laneFound || r.laneCoasted) {
            vehicleDetector.laneLeftBottomX = r.leftBottomX;
            vehicleDetector.laneRightBottomX = r.rightBottomX;
            vehicleDetector.laneLeftTopX = r.leftTopX;
            vehicleDetector.laneRightTopX = r.rightTopX;
        }
    }

    private void processPreviewFrame(byte[] frame) {
        try {
            FrameFormats.Captured c = FrameFormats.capture(frame);
            if (c == null) return;
            frameFormat = c.mode.name() + " " + c.w + "x" + c.h;
            if (ldwEnabled) {
                lumReuse = FrameFormats.luminanceDownscale(c, LdwDetector.GW, LdwDetector.GH, lumReuse);
                int[] lum = lumReuse;
                ldw.setEgoSpeedKmh(effectiveSpeedKmh());
                LdwDetector.Result r = ldw.process(lum, System.currentTimeMillis());
                // Lane-departure warnings are visual only (banner + chips).
                // Persist the online-learned lane-edge classifier frequently
                // so continuous learning is never lost on process kill.
                if (++aiSaveTick >= 150) {
                    aiSaveTick = 0;
                    saveAiState();
                    saveLaneCalibState();
                }
            }
            // Time-based detection scheduling (~5 Hz) on the detect thread:
            // consistent warning latency regardless of frame rate or LDW load.
            vehicleDetector.egoSpeedKmh = effectiveSpeedKmh();
            pushLaneGeometryToDetector();
            long nowMs = System.currentTimeMillis();
            // Blind-spot priority: scan at full rate while a nearby/closing
            // threat or occupied rear-left/right side is present; slightly
            // slower when only distant locked objects are coasting.
            long scanGapMs = vehicleDetector.hasUrgentTraffic() ? 200
                    : (vehicleDetector.lockedCount > 0 ? 350 : 200);
            if (vehicleDetector.ensureInit(this) && detectHandler != null
                    && nowMs - lastDetectSubmitMs >= scanGapMs
                    && detectBusy.compareAndSet(false, true)) {
                lastDetectSubmitMs = nowMs;
                final FrameFormats.Captured dc = c;
                detectHandler.post(() -> {
                    try {
                        vehicleDetector.detect(dc);
                    } finally { detectBusy.set(false); }
                });
            }
            if (overlayView != null) overlayView.postInvalidateOnAnimation();
            } catch (Throwable e) {
            Log.e(TAG, "frame process failed", e);
        }
    }

    private final ICoreClientCallback coreCallback = new ICoreClientCallback() {
        @Override public void initCmd(boolean ok, String err) {
            Log.i(TAG, "initCmd ok=" + ok + " err=" + err);
            // From-scratch ADAS: no dongle license/init needed for preview frames.
        }
        @Override public void onConnect() {
            Log.i(TAG, "onConnect");
            runOnUiThread(() -> {
                if (camera != null) {
                    // Register after native init (registering before init gets wiped).
                    camera.setAdasFrameCallback(previewCallback);
                    camera.startPreview();
                }
            });
        }
        @Override public void onDisconnect() { Log.i(TAG, "onDisconnect"); }
        @Override public void onInit(boolean z, int i, String s) { Log.i(TAG, "onInit " + z + " " + i + " " + s); }
        @Override public void onIsAvailable(boolean z) { Log.i(TAG, "onIsAvailable " + z); }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        adasThread = new HandlerThread("adas");
        adasThread.start();
        adasHandler = new Handler(adasThread.getLooper());
        // Vehicle detection runs on its own thread so a slow TFLite inference
        // never blocks lane-departure processing (low-latency warnings).
        detectThread = new HandlerThread("detect");
        detectThread.start();
        detectHandler = new Handler(detectThread.getLooper());
        // Original App.onCreate(): enable native ADAS frame upload; without
        // this flag the native get-data thread never delivers frames to the
        // ADAS callback (display still works, Java callback stays silent).
        try {
            UvcCamera.getInstance().SetUploadAdasDataStatus(true);
            Log.i(TAG, "uploadAdasData=" + UvcCamera.getInstance().GetUploadAdasDataStatus());
        } catch (Throwable e) {
            Log.w(TAG, "SetUploadAdasDataStatus failed: " + e);
        }
        loadAiState();
        loadLaneCalibState();
        try {
            appVersionName = getPackageManager()
                    .getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable ignored) {}
        Log.i(TAG, "app version v" + appVersionName);
        manHadj = getSharedPreferences(AI_PREFS, MODE_PRIVATE).getFloat("lane_hadj", 0f);
        manBadj = getSharedPreferences(AI_PREFS, MODE_PRIVATE).getFloat("lane_badj", 0f);
        manWadj = getSharedPreferences(AI_PREFS, MODE_PRIVATE).getFloat("lane_wadj", 0f);
        manSens = getSharedPreferences(AI_PREFS, MODE_PRIVATE).getFloat("lane_sens", 1.5f);
        ldw.setManualParams(manHadj, manBadj, manWadj, manSens);
        flipView = getSharedPreferences(AI_PREFS, MODE_PRIVATE).getBoolean("flip_view", true);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF0A0E14);
        surfaceView = new GLSurfaceView(this);
        surfaceView.setEGLContextClientVersion(2);
        surfaceView.setRenderer(new GLSurfaceView.Renderer() {
            @Override public void onSurfaceCreated(GL10 gl, EGLConfig config) {
                Log.i(TAG, "GL surface created, initGles");
                UvcCamera.getInstance().initGles(1280, 720);
            }
            @Override public void onSurfaceChanged(GL10 gl, int w, int h) {
                Log.i(TAG, "GL surface changed " + w + "x" + h);
                UvcCamera.getInstance().changeESLayout(w, h);
                surfaceReady = true;
                maybeInitCamera();
            }
            @Override public void onDrawFrame(GL10 gl) {
                // Once YUV frames are arriving, FlippedYuvView renders the
                // picture (mirrored or raw) on top; skip the hidden native
                // draw so it does not burn GPU/CPU under an opaque surface.
                if (yuvFlipView == null || !yuvFlipView.hasFrame()) {
                    UvcCamera.getInstance().drawESFrame();
                }
            }
        });
        surfaceView.setRenderMode(GLSurfaceView.RENDERMODE_CONTINUOUSLY);
        // Video layer container: resized in lane-calibration mode so the
        // calibration panel never covers the camera picture or blocks taps.
        videoContainer = new FrameLayout(this);
        videoContainer.setBackgroundColor(0xFF000000);
        root.addView(videoContainer, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // Native surface kept as a fallback until the first YUV frame arrives.
        surfaceContainer = new FrameLayout(this);
        surfaceContainer.addView(surfaceView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        surfaceContainer.setScaleX(1f); // view transforms are ignored by the native surface here
        videoContainer.addView(surfaceContainer, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // Software-rendered preview (letterboxed, mirror toggle in shader).
        // Falls back to the native preview whenever no YUV420 frame arrives.
        yuvFlipView = new FlippedYuvView(this);
        yuvFlipView.setVisibility(View.VISIBLE);
        yuvFlipView.setMirror(flipView);
        videoContainer.addView(yuvFlipView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        overlayView = new OverlayView(this, ldw, vehicleDetector);
        overlayView.setFlipped(flipView);
        videoContainer.addView(overlayView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // ---- top bar ------------------------------------------------------
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout brand = new LinearLayout(this);
        brand.setOrientation(LinearLayout.HORIZONTAL);
        brand.setGravity(Gravity.CENTER_VERTICAL);
        brand.setBackground(panelBg(0xC40A0E14, 12, 0x1AFFFFFF));
        brand.setPadding(dp(12), dp(7), dp(14), dp(7));
        TextView dot = new TextView(this);
        dot.setText("\u25CF");
        dot.setTextColor(COLOR_OK);
        dot.setTextSize(12);
        dot.setPadding(0, 0, dp(8), 0);
        brand.addView(dot);
        LinearLayout brandText = new LinearLayout(this);
        brandText.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(this);
        title.setText("Rear ADAS Live");
        title.setTextColor(COLOR_TEXT);
        title.setTextSize(14);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        brandText.addView(title);
        cameraStateView = new TextView(this);
        cameraStateView.setText("starting…");
        cameraStateView.setTextColor(COLOR_MUTED);
        cameraStateView.setTextSize(11);
        brandText.addView(cameraStateView);
        brand.addView(brandText);
        topBar.addView(brand);

        View spacer = new View(this);
        topBar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView pill = new TextView(this);
        pill.setText("AI CALIBRATING 0%");
        pill.setTextColor(0xFFD9EFE3);
        pill.setTextSize(11);
        pill.setBackground(panelBg(0xC40A0E14, 999, 0x1AFFFFFF));
        pill.setPadding(dp(14), dp(8), dp(14), dp(8));
        pillView = pill;
        topBar.addView(pill);

        FrameLayout.LayoutParams topLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        topLp.gravity = Gravity.TOP;
        topLp.setMargins(dp(14), dp(10), dp(14), 0);
        root.addView(topBar, topLp);
        topBarView = topBar;
        topBar.setVisibility(View.GONE); // hidden in driving view; shown via Settings

        // ---- bottom row: chips + controls ---------------------------------
        LinearLayout bottomRow = new LinearLayout(this);
        bottomRow.setOrientation(LinearLayout.HORIZONTAL);
        bottomRow.setGravity(Gravity.BOTTOM);

        LinearLayout chipsRow = new LinearLayout(this);
        chipsRow.setOrientation(LinearLayout.HORIZONTAL);
        chipsRow.setGravity(Gravity.BOTTOM);
        laneChip = new Chip("Lane");
        rearChip = new Chip("Rear");
        overtakeChip = new Chip("Overtake");
        speedChip = new Chip("Speed");
        objectsChip = new Chip("Objects");
        chipsRow.addView(laneChip.view);
        chipsRow.addView(rearChip.view);
        chipsRow.addView(overtakeChip.view);
        chipsRow.addView(speedChip.view);
        chipsRow.addView(objectsChip.view);
        chipsRowView = chipsRow;
        bottomRow.addView(chipsRow, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        // Settings controls use a compact two-column grid inside a bounded
        // ScrollView so the button stack never crowds/overlaps the top bar or
        // runs off small split-screen displays.
        LinearLayout buttonsGrid = new LinearLayout(this);
        buttonsGrid.setOrientation(LinearLayout.HORIZONTAL);
        buttonsGrid.setGravity(Gravity.BOTTOM);
        LinearLayout colA = new LinearLayout(this);
        colA.setOrientation(LinearLayout.VERTICAL);
        colA.setGravity(Gravity.END);
        LinearLayout colB = new LinearLayout(this);
        colB.setOrientation(LinearLayout.VERTICAL);
        colB.setGravity(Gravity.END);
        buttonsColA = colA;
        buttonsColB = colB;
        adasButton = makeButton("ADAS ON", true);
        adasButton.setOnClickListener(v -> {
            customEnabled = !customEnabled;
            updateAdasButton();
            if (overlayView != null) overlayView.setAdasOn(customEnabled);
            toast(customEnabled ? "ADAS enabled" : "ADAS paused (preview only)");
        });
        ldwButton = makeButton("LDW ON", true);
        ldwButton.setOnClickListener(v -> {
            ldwEnabled = !ldwEnabled;
            updateLdwButton();
            if (overlayView != null) overlayView.setLdwOn(ldwEnabled);
            toast(ldwEnabled ? "Lane departure warning enabled" : "Lane departure warning off");
        });
        ldwButton.setOnLongClickListener(v -> {
            ldw.resetCalibration();
            toast("Lane calibration reset — recalibrating");
            return true;
        });
        Button debugButton = makeButton("Debug", false);
        debugButton.setOnClickListener(v -> {
            debugEnabled = !debugEnabled;
            if (debugView != null) debugView.setVisibility(debugEnabled ? View.VISIBLE : View.GONE);
        });
        Button restartButton = makeButton("Restart camera", false);
        restartButton.setOnClickListener(v -> reinitCamera());
        Button resetCalibButton = makeButton("Reset lane calib.", false);
        resetCalibButton.setOnClickListener(v -> {
            ldw.resetCalibration();
            toast("Lane calibration reset — recalibrating");
        });
        versionView = new TextView(this);
        versionView.setText("v" + appVersionName);
        versionView.setTextColor(COLOR_MUTED);
        versionView.setTextSize(11);
        versionView.setTypeface(Typeface.DEFAULT_BOLD);
        versionView.setGravity(Gravity.END);
        versionView.setPadding(0, 0, dp(4), dp(2));

        // Two columns (ADAS/LDW/view/lane on the left, tools on the right).
        addSettingView(colA, versionView, false);
        addSettingButton(colA, adasButton);
        addSettingButton(colA, ldwButton);
        addSettingButton(colA, flipButton = makeButton(flipView ? "Flip view ON" : "Flip view OFF", false));
        flipButton.setOnClickListener(v -> {
            flipView = !flipView;
            getSharedPreferences(AI_PREFS, MODE_PRIVATE).edit()
                    .putBoolean("flip_view", flipView).apply();
            if (yuvFlipView != null) {
                yuvFlipView.setMirror(flipView);
            }
            if (overlayView != null) overlayView.setFlipped(flipView);
            updateFlipButton();
            toast(flipView ? "Camera view mirrored" : "Camera view raw");
        });
        Button laneCalibButton = makeButton("Lane calib.", false);
        laneCalibButton.setOnClickListener(v -> openLaneCalibration());
        addSettingButton(colA, laneCalibButton);

        addSettingButton(colB, debugButton);
        addSettingButton(colB, restartButton);
        addSettingButton(colB, resetCalibButton);

        LinearLayout.LayoutParams colLpA = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        colLpA.rightMargin = dp(6);
        buttonsGrid.addView(colA, colLpA);
        buttonsGrid.addView(colB, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(false);
        scroll.addView(buttonsGrid, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        buttonsScroll = scroll;
        bottomRow.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams bottomLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        bottomLp.gravity = Gravity.BOTTOM;
        bottomLp.setMargins(dp(14), 0, dp(14), dp(12));
        root.addView(bottomRow, bottomLp);
        bottomRowView = bottomRow;
        // ---- manual lane calibration panel (opened from Settings) --------
        LinearLayout lanePanel = new LinearLayout(this);
        lanePanel.setOrientation(LinearLayout.VERTICAL);
        lanePanel.setBackground(panelBg(0xE60A0E14, 14, 0x33FFFFFF));
        lanePanel.setPadding(dp(16), dp(14), dp(16), dp(14));
        TextView laneTitle = new TextView(this);
        laneTitle.setText("Manual lane calibration");
        laneTitle.setTextColor(COLOR_TEXT);
        laneTitle.setTextSize(16);
        laneTitle.setTypeface(Typeface.DEFAULT_BOLD);
        lanePanel.addView(laneTitle);
        laneSub = new TextView(this);
        laneSub.setText(CALIB_INTRO);
        laneSub.setTextColor(COLOR_MUTED);
        laneSub.setTextSize(11);
        lanePanel.addView(laneSub);
        horizVal = new TextView(this);
        biasVal = new TextView(this);
        widthVal = new TextView(this);
        sensVal = new TextView(this);
        laneRowsWrap = new LinearLayout(this);
        laneRowsWrap.setOrientation(LinearLayout.VERTICAL);
        laneColA = new LinearLayout(this);
        laneColA.setOrientation(LinearLayout.VERTICAL);
        laneColB = new LinearLayout(this);
        laneColB.setOrientation(LinearLayout.VERTICAL);
        rowHorizon = stepperRow("Horizon", horizVal,
                () -> { manHadj = Math.max(-40f, manHadj - 4f); applyManualLane(); },
                () -> { manHadj = Math.min(40f, manHadj + 4f); applyManualLane(); });
        rowBias = stepperRow("Center shift", biasVal,
                () -> { manBadj = Math.max(-120f, manBadj - 4f); applyManualLane(); },
                () -> { manBadj = Math.min(120f, manBadj + 4f); applyManualLane(); });
        rowWidth = stepperRow("Width adj", widthVal,
                () -> { manWadj = Math.max(-40f, manWadj - 8f); applyManualLane(); },
                () -> { manWadj = Math.min(240f, manWadj + 8f); applyManualLane(); });
        rowSens = stepperRow("Edge thresh.", sensVal,
                () -> { manSens = Math.max(0.75f, manSens - 0.25f); applyManualLane(); },
                () -> { manSens = Math.min(2.25f, manSens + 0.25f); applyManualLane(); });
        laneColA.addView(rowHorizon);
        laneColA.addView(rowBias);
        laneColA.addView(rowWidth);
        laneColA.addView(rowSens);
        laneRowsWrap.addView(laneColA, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        lanePanel.addView(laneRowsWrap);
        laneBtnRow = new LinearLayout(this);
        laneBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        Button resetManualBtn = makeButton("Reset manual", false);
        resetManualBtn.setOnClickListener(v -> {
            manHadj = 0; manBadj = 0; manWadj = 0; manSens = 1.5f;
            calibTapCount = 0;
            calibGuideValid = false;
            applyManualLane();
            syncCalibOverlay(CALIB_INTRO);
        });
        Button laneBackBtn = makeButton("Back", true);
        laneBackBtn.setOnClickListener(v -> {
            lanePanelOpen = false;
            if (lanePanelView != null) lanePanelView.setVisibility(View.GONE);
            if (bottomRowView != null) bottomRowView.setVisibility(View.VISIBLE);
            if (settingsButton != null) settingsButton.setVisibility(View.VISIBLE);
            if (topBarView != null) topBarView.setVisibility(settingsOpen ? View.VISIBLE : View.GONE);
            if (overlayView != null) {
                overlayView.setRulerOn(false);
                overlayView.endLaneCalib();
            }
            applyLanePanelVideoInset();
            calibTapCount = 0;
            calibGuideValid = false;
        });
        laneBtnRow.addView(resetManualBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        laneBtnRow.addView(laneBackBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        lanePanel.addView(laneBtnRow);
        lanePanelView = lanePanel;
        FrameLayout.LayoutParams laneLp = new FrameLayout.LayoutParams(dp(300), FrameLayout.LayoutParams.WRAP_CONTENT);
        laneLp.gravity = Gravity.RIGHT | Gravity.CENTER_VERTICAL;
        laneLp.setMargins(0, 0, dp(14), 0);
        lanePanel.setVisibility(View.GONE);
        root.addView(lanePanel, laneLp);
        applyManualLane();
        bottomRow.setVisibility(View.GONE); // hidden in driving view; shown via Settings

        // ---- debug text (toggle with Debug) -------------------------------
        statusView = new TextView(this);
        statusView.setText("starting…");
        statusView.setTextColor(0xB3FFFFFF);
        statusView.setTextSize(10);
        statusView.setTypeface(Typeface.MONOSPACE);
        statusView.setBackground(panelBg(0xB80A0E14, 8, 0x14FFFFFF));
        statusView.setPadding(dp(8), dp(6), dp(8), dp(6));
        statusView.setMaxLines(2);
        statusView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        statusView.setVisibility(View.GONE);
        FrameLayout.LayoutParams dbgLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        dbgLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        dbgLp.setMargins(dp(14), dp(64), dp(14), 0);
        root.addView(statusView, dbgLp);
        debugView = statusView;

        // ---- minimal driving chrome: live dot + Settings toggle ----------
        liveDot = new TextView(this);
        liveDot.setText("●");
        liveDot.setTextSize(14);
        liveDot.setTextColor(COLOR_WARN);
        liveDot.setIncludeFontPadding(false);
        liveDot.setBackground(panelBg(0xC40A0E14, 999, 0x1AFFFFFF));
        liveDot.setPadding(dp(9), dp(6), dp(9), dp(7));
        FrameLayout.LayoutParams dotLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        dotLp.gravity = Gravity.TOP | Gravity.START;
        dotLp.setMargins(dp(14), dp(10), 0, 0);
        root.addView(liveDot, dotLp);

        settingsButton = makeButton("Settings", false);
        settingsButton.setOnClickListener(v -> toggleSettings());
        FrameLayout.LayoutParams gearLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        gearLp.gravity = Gravity.BOTTOM | Gravity.END;
        gearLp.setMargins(0, 0, dp(14), dp(12));
        settingsButton.setLayoutParams(gearLp);
        root.addView(settingsButton, gearLp);

        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, orr, ob) -> {
            if (r - l != orr - ol || b - t != ob - ot) applyResponsiveLayout(r - l, b - t);
        });

        setContentView(root);
        updateAdasButton();
        updateLdwButton();
        updateFlipButton();

        IntentFilter filter = new IntentFilter(USB_PERMISSION_ACTION);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        registerReceiver(usbReceiver, filter);

        goImmersive();
        ui.post(statusTick);
        ui.postDelayed(watchdog, 3000);
        ensurePermissions();
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    /** Clip debug status text so the small overlay stays readable. */
    private String clipDebug(String s) {
        if (s.length() <= 240) return s;
        return s.substring(0, 238) + "\u2026";
    }

    private GradientDrawable panelBg(int color, float radiusDp, int strokeColor) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        g.setStroke(Math.max(1, (int) dp(1)), strokeColor);
        return g;
    }

    private Button makeButton(String text, boolean primary) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(12);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(primary ? 0xFFE8FFF2 : COLOR_TEXT);
        b.setBackground(primary
                ? panelBg(0xD924573C, 12, 0x5966E3A4)
                : panelBg(0xD10A0E14, 12, 0x1FFFFFFF));
        b.setPadding((int) dp(14), (int) dp(10), (int) dp(14), (int) dp(10));
        b.setMinimumHeight((int) dp(56));
        b.setStateListAnimator(null);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = (int) dp(6);
        b.setLayoutParams(lp);
        return b;
    }

    private void addSettingView(LinearLayout col, View v, boolean margin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        if (margin) lp.bottomMargin = dp(6);
        col.addView(v, lp);
    }

    private void addSettingButton(LinearLayout col, Button b) {
        addSettingView(col, b, true);
    }

    private void styleSettingButtons(LinearLayout col, boolean compact) {
        if (col == null) return;
        for (int i = 0; i < col.getChildCount(); i++) {
            View child = col.getChildAt(i);
            if (!(child instanceof Button)) continue;
            Button b = (Button) child;
            b.setMinimumHeight(dp(compact ? 44 : 56));
            b.setTextSize(compact ? 11 : 12);
            int hp = dp(compact ? 10 : 14);
            int vp = dp(compact ? 5 : 10);
            b.setPadding(hp, vp, hp, vp);
        }
    }

    /** Show/hide all non-essential chrome (brand, pill, chips, buttons).
     *  Driving view stays clean fullscreen video + ADAS overlays only. */
    private void applyManualLane() {
        ldw.setManualParams(manHadj, manBadj, manWadj, manSens);
        try {
            getSharedPreferences(AI_PREFS, MODE_PRIVATE).edit()
                    .putFloat("lane_hadj", manHadj).putFloat("lane_badj", manBadj)
                    .putFloat("lane_wadj", manWadj).putFloat("lane_sens", manSens).apply();
        } catch (Throwable ignored) {}
        if (horizVal != null) horizVal.setText(String.format(java.util.Locale.US, "%+d", (int) manHadj));
        if (biasVal != null) biasVal.setText(String.format(java.util.Locale.US, "%+d", (int) manBadj));
        if (widthVal != null) widthVal.setText(String.format(java.util.Locale.US, "%+d", (int) manWadj));
        if (sensVal != null) sensVal.setText(String.format(java.util.Locale.US, "%.2f", manSens));
        Log.i(TAG, "manual lane h=" + manHadj + " b=" + manBadj + " w=" + manWadj + " s=" + manSens);
    }

    private void startLaneTapCalibration() {
        calibTapCount = 0;
        calibGuideValid = false;
        if (overlayView != null) overlayView.beginLaneCalib(this::onLaneCalibTap);
        syncCalibOverlay(CALIB_INTRO);
    }

    private void syncCalibOverlay(String prompt) {
        if (laneSub != null) laneSub.setText(prompt);
        if (overlayView != null) {
            overlayView.setCalibState(calibTapX, calibTapY, calibTapCount,
                    calibGuideValid, calibGuideAL, calibGuideBL,
                    calibGuideAR, calibGuideBR, calibGuideHz, prompt);
        }
    }

    private void onLaneCalibTap(float rawX, float rawY) {
        if (calibTapCount >= 4) {
            calibTapCount = 0;
            calibGuideValid = false;
        }
        int idx = calibTapCount;
        calibTapX[idx] = rawX;
        calibTapY[idx] = rawY;
        calibTapCount++;
        if (calibTapCount == 1) {
            syncCalibOverlay("Point 1 set. Tap the bottom end of the same lane line.");
        } else if (calibTapCount == 2) {
            if (Math.abs(calibTapY[1] - calibTapY[0]) < 8f) {
                calibTapCount = 1;
                syncCalibOverlay("Points too close vertically. Tap the bottom end of that lane line.");
                return;
            }
            syncCalibOverlay("Line 1 marked. Tap the top and bottom of the other lane line.");
        } else if (calibTapCount == 3) {
            syncCalibOverlay("Point 3 set. Tap the bottom end of the other lane line.");
        } else {
            if (Math.abs(calibTapY[3] - calibTapY[2]) < 8f) {
                calibTapCount = 3;
                syncCalibOverlay("Points too close vertically. Tap the bottom end of the other lane line.");
                return;
            }
            float[] g = computeTappedLaneGeometry();
            if (g == null) {
                calibTapCount = 0;
                calibGuideValid = false;
                syncCalibOverlay("Those two lines do not form a valid lane. Tap the lane lines again.");
                return;
            }
            applyTappedLane(g);
            syncCalibOverlay("Lane marked and applied. Tap again to re-mark, fine-tune with steppers, or Back.");
        }
    }

    /** Returns {aL,bL,aR,bR,hz,width,rawOff} in detector coordinates, or null. */
    private float[] computeTappedLaneGeometry() {
        float x1 = calibTapX[0], y1 = calibTapY[0];
        float x2 = calibTapX[1], y2 = calibTapY[1];
        float x3 = calibTapX[2], y3 = calibTapY[2];
        float x4 = calibTapX[3], y4 = calibTapY[3];
        float a1 = (x2 - x1) / (y2 - y1);
        float b1 = x1 - a1 * y1;
        float a2 = (x4 - x3) / (y4 - y3);
        float b2 = x3 - a2 * y3;
        float bottomY = 176f, widthTopY = 100f;
        float xb1 = a1 * bottomY + b1;
        float xb2 = a2 * bottomY + b2;
        float aL, bL, aR, bR;
        if (xb1 <= xb2) {
            aL = a1; bL = b1; aR = a2; bR = b2;
        } else {
            aL = a2; bL = b2; aR = a1; bR = b1;
        }
        float opening = aR - aL;
        if (opening <= 0.08f || opening > 6f) return null;
        float hz = (bR - bL) / (aL - aR);
        if (hz < 25f || hz > 140f) return null;
        float xLB = aL * bottomY + bL;
        float xRB = aR * bottomY + bR;
        float width = xRB - xLB;
        if (width < 24f || width > 400f) return null;
        float widthTop = width - opening * (bottomY - widthTopY);
        if (widthTop < 4f) return null;
        float rawOff = (xLB + xRB) / 2f - LdwDetector.GW / 2f;
        return new float[]{aL, bL, aR, bR, hz, width, rawOff};
    }

    private void applyTappedLane(float[] g) {
        LdwDetector.Result r = ldw.getResult();
        calibGuideAL = g[0];
        calibGuideBL = g[1];
        calibGuideAR = g[2];
        calibGuideBR = g[3];
        calibGuideHz = g[4];
        calibGuideValid = true;
        manHadj = clampF(manHadj + (g[4] - r.horizonY), -40f, 40f);
        manWadj = clampF(g[5] - r.refLaneWidthPx, -40f, 240f);
        manBadj = clampF(g[6] - r.centerBias, -120f, 120f);
        applyManualLane();
    }

    private static float clampF(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private LinearLayout stepperRow(String label, TextView valueView, Runnable minus, Runnable plus) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(4), 0, dp(4));
        TextView lab = new TextView(this);
        lab.setText(label);
        lab.setTextColor(COLOR_TEXT);
        lab.setTextSize(13);
        lab.setTypeface(Typeface.DEFAULT_BOLD);
        row.addView(lab, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button minusBtn = makeButton("-", false);
        minusBtn.setOnClickListener(v -> minus.run());
        minusBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(56), dp(56)));
        Button plusBtn = makeButton("+", false);
        plusBtn.setOnClickListener(v -> plus.run());
        plusBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(56), dp(56)));
        valueView.setTextColor(COLOR_TEXT);
        valueView.setTextSize(13);
        valueView.setTypeface(Typeface.DEFAULT_BOLD);
        valueView.setGravity(Gravity.CENTER);
        valueView.setMinimumWidth(dp(56));
        row.addView(minusBtn);
        row.addView(valueView);
        row.addView(plusBtn);
        return row;
    }

    private void openLaneCalibration() {
        lanePanelOpen = true;
        if (bottomRowView != null) bottomRowView.setVisibility(View.GONE);
        if (settingsButton != null) settingsButton.setVisibility(View.GONE);
        if (topBarView != null) topBarView.setVisibility(View.GONE);
        if (lanePanelView != null) lanePanelView.setVisibility(View.VISIBLE);
        if (overlayView != null) overlayView.setRulerOn(true);
        int w = lastRootWidth > 0 ? lastRootWidth : getWindow().getDecorView().getWidth();
        boolean compact = isCompactWidth(w);
        applyLanePanelLayout(compact);
        if (lanePanelView != null) lanePanelView.post(this::applyLanePanelVideoInset);
        startLaneTapCalibration();
    }

    private boolean isCompactWidth(int widthPx) {
        float density = getResources().getDisplayMetrics().density;
        return widthPx / Math.max(0.1f, density) < 900f;
    }

    /**
     * Layout the calibration panel for the current window: docked right on
     * wide/fullscreen windows, docked bottom with a 2-column stepper grid on
     * narrow split-screen panes so the video stays unobstructed above it.
     */
    private void applyLanePanelLayout(boolean compact) {
        if (lanePanelView == null || laneRowsWrap == null) return;
        if (compact != lanePanelCompact || laneColA.getChildCount() == 0) {
            lanePanelCompact = compact;
            laneColA.removeAllViews();
            laneColB.removeAllViews();
            laneRowsWrap.removeAllViews();
            if (compact) {
                laneRowsWrap.setOrientation(LinearLayout.HORIZONTAL);
                laneColA.setLayoutParams(new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                cbLp.leftMargin = dp(8);
                laneColB.setLayoutParams(cbLp);
                laneColA.addView(rowHorizon);
                laneColA.addView(rowBias);
                laneColB.addView(rowWidth);
                laneColB.addView(rowSens);
                laneRowsWrap.addView(laneColA);
                laneRowsWrap.addView(laneColB);
            } else {
                laneRowsWrap.setOrientation(LinearLayout.VERTICAL);
                laneColA.setLayoutParams(new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                laneColA.addView(rowHorizon);
                laneColA.addView(rowBias);
                laneColA.addView(rowWidth);
                laneColA.addView(rowSens);
                laneRowsWrap.addView(laneColA);
            }
            styleStepperRow(rowHorizon, compact);
            styleStepperRow(rowBias, compact);
            styleStepperRow(rowWidth, compact);
            styleStepperRow(rowSens, compact);
        }
        int padH = dp(compact ? 12 : 16);
        int padV = dp(compact ? 10 : 14);
        ((LinearLayout) lanePanelView).setPadding(padH, padV, padH, padV);
        if (laneSub != null) laneSub.setTextSize(compact ? 10 : 11);
        if (laneBtnRow != null) {
            for (int i = 0; i < laneBtnRow.getChildCount(); i++) {
                View v = laneBtnRow.getChildAt(i);
                if (v instanceof Button) {
                    Button b = (Button) v;
                    b.setMinimumHeight(dp(compact ? 44 : 56));
                    b.setTextSize(compact ? 11 : 12);
                }
            }
        }
        FrameLayout.LayoutParams lp;
        if (compact) {
            lp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            lp.setMargins(dp(10), 0, dp(10), dp(10));
        } else {
            lp = new FrameLayout.LayoutParams(dp(300), FrameLayout.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.RIGHT | Gravity.CENTER_VERTICAL;
            lp.setMargins(0, 0, dp(14), 0);
        }
        lanePanelView.setLayoutParams(lp);
    }

    private void styleStepperRow(LinearLayout row, boolean compact) {
        if (row == null || row.getChildCount() < 4) return;
        int btn = dp(compact ? 40 : 56);
        int valW = dp(compact ? 40 : 56);
        row.setPadding(0, dp(compact ? 2 : 4), 0, dp(compact ? 2 : 4));
        View lab = row.getChildAt(0);
        if (lab instanceof TextView) ((TextView) lab).setTextSize(compact ? 11 : 13);
        for (int idx : new int[]{1, 3}) {
            View v = row.getChildAt(idx);
            if (v instanceof Button) {
                v.setLayoutParams(new LinearLayout.LayoutParams(btn, btn));
                ((Button) v).setMinimumHeight(btn);
                ((Button) v).setTextSize(compact ? 14 : 16);
                int p = dp(compact ? 4 : 8);
                v.setPadding(p, 0, p, 0);
            }
        }
        View val = row.getChildAt(2);
        if (val instanceof TextView) {
            ((TextView) val).setTextSize(compact ? 11 : 13);
            ((TextView) val).setMinimumWidth(valW);
        }
    }

    /** Keep the video container clear of the calibration panel (docked right
     *  in fullscreen, bottom in split-screen) so no part of the picture or
     *  tap target is covered. */
    private void applyLanePanelVideoInset() {
        if (videoContainer == null) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) videoContainer.getLayoutParams();
        if (!lanePanelOpen || lanePanelView == null || lanePanelView.getVisibility() != View.VISIBLE) {
            lp.setMargins(0, 0, 0, 0);
            videoContainer.setLayoutParams(lp);
            return;
        }
        boolean compact = isCompactWidth(lastRootWidth > 0 ? lastRootWidth
                : getWindow().getDecorView().getWidth());
        if (compact) {
            int ph = lanePanelView.getHeight();
            if (ph <= 0) {
                if (lanePanelView.getWidth() > 0) lanePanelView.post(this::applyLanePanelVideoInset);
                lp.setMargins(0, 0, 0, 0);
                videoContainer.setLayoutParams(lp);
                return;
            }
            lp.setMargins(0, 0, 0, ph + dp(18));
        } else {
            lp.setMargins(0, 0, dp(320), 0);
        }
        videoContainer.setLayoutParams(lp);
    }

    private void toggleSettings() {
        settingsOpen = !settingsOpen;
        if (topBarView != null) topBarView.setVisibility(settingsOpen ? View.VISIBLE : View.GONE);
        if (bottomRowView != null) bottomRowView.setVisibility(settingsOpen ? View.VISIBLE : View.GONE);
        if (liveDot != null) liveDot.setVisibility(settingsOpen ? View.GONE : View.VISIBLE);
        if (settingsButton != null) {
            settingsButton.setText(settingsOpen ? "Close" : "Settings");
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
            if (settingsOpen) {
                // Top-right below the pill: always on-window, even in split view.
                lp.gravity = Gravity.TOP | Gravity.END;
                lp.setMargins(0, dp(58), dp(14), 0);
            } else {
                lp.gravity = Gravity.BOTTOM | Gravity.END;
                lp.setMargins(0, 0, dp(14), dp(12));
            }
            settingsButton.setLayoutParams(lp);
        }
    }

    /** Collapse secondary HUD elements in narrow (split-screen) windows so
     *  brand, pill, chips and buttons never overlap. Full layout restored
     *  when the window is wide again. */
    private void applyResponsiveLayout(int widthPx, int heightPx) {
        lastRootWidth = widthPx;
        lastRootHeight = heightPx;
        float density = getResources().getDisplayMetrics().density;
        float wDp = widthPx / Math.max(0.1f, density);
        boolean compact = wDp < 900f;
        if (overlayView != null) overlayView.setCompact(compact);
        if (pillView != null) pillView.setVisibility(compact ? View.GONE : View.VISIBLE);
        if (versionView != null) versionView.setVisibility(compact ? View.GONE : View.VISIBLE);
        styleSettingButtons(buttonsColA, compact);
        styleSettingButtons(buttonsColB, compact);
        if (settingsButton != null) {
            settingsButton.setMinimumHeight(dp(compact ? 44 : 56));
            settingsButton.setTextSize(compact ? 11 : 12);
            int hp = dp(compact ? 10 : 14);
            int vp = dp(compact ? 5 : 10);
            settingsButton.setPadding(hp, vp, hp, vp);
        }
        if (buttonsScroll != null) {
            int btnH = dp(compact ? 44 : 56);
            int rows = Math.max(buttonsColA != null ? buttonsColA.getChildCount() : 5,
                    buttonsColB != null ? buttonsColB.getChildCount() : 5);
            int desired = dp(20) + rows * (btnH + dp(6));
            int maxH = Math.max(dp(100), heightPx - dp(138));
            android.view.ViewGroup.LayoutParams lp = buttonsScroll.getLayoutParams();
            lp.height = Math.min(desired, maxH);
            buttonsScroll.setLayoutParams(lp);
        }
        if (chipsRowView != null) {
            // On very narrow panes keep the chips out of the control grid's way.
            chipsRowView.setVisibility(wDp < 440f ? View.GONE : View.VISIBLE);
        }
        if (lanePanelOpen && lanePanelView != null) {
            applyLanePanelLayout(compact);
            lanePanelView.post(this::applyLanePanelVideoInset);
        }
        if (cameraStateView != null) cameraStateView.setVisibility(compact ? View.GONE : View.VISIBLE);
        int chipMin = compact ? 0 : dp(96);
        Chip[] chips = {laneChip, rearChip, overtakeChip, speedChip, objectsChip};
        for (Chip c : chips) {
            if (c == null || c.view == null) continue;
            c.view.setMinimumWidth(chipMin);
            if (c.key != null) {
                c.key.setTextSize(compact ? 8 : 9);
                c.key.setLetterSpacing(compact ? 0f : 0.08f);
            }
        }
        if (speedChip != null && speedChip.view != null)
            speedChip.view.setVisibility(compact ? View.GONE : View.VISIBLE);
        if (objectsChip != null && objectsChip.view != null)
            objectsChip.view.setVisibility(compact ? View.GONE : View.VISIBLE);
    }

    private void updateAdasButton() {
        if (adasButton == null) return;
        adasButton.setText(customEnabled ? "ADAS ON" : "ADAS OFF");
        adasButton.setBackground(customEnabled
                ? panelBg(0xD924573C, 12, 0x5966E3A4)
                : panelBg(0xD11A1F27, 12, 0x33FFFFFF));
        adasButton.setTextColor(customEnabled ? 0xFFE8FFF2 : COLOR_MUTED);
    }

    private void updateFlipButton() {
        if (flipButton == null) return;
        flipButton.setText(flipView ? "Flip view ON" : "Flip view OFF");
        flipButton.setBackground(flipView
                ? panelBg(0xD924573C, 12, 0x5966E3A4)
                : panelBg(0xD11A1F27, 12, 0x33FFFFFF));
        flipButton.setTextColor(flipView ? 0xFFE8FFF2 : COLOR_MUTED);
    }

    private void updateLdwButton() {
        if (ldwButton == null) return;
        ldwButton.setText(ldwEnabled ? "LDW ON" : "LDW OFF");
        ldwButton.setBackground(ldwEnabled
                ? panelBg(0xD924573C, 12, 0x5966E3A4)
                : panelBg(0xD11A1F27, 12, 0x33FFFFFF));
        ldwButton.setTextColor(ldwEnabled ? 0xFFE8FFF2 : COLOR_MUTED);
    }

    private void goImmersive() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) goImmersive();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (surfaceView != null) surfaceView.onResume();
        if (yuvFlipView != null) yuvFlipView.onResume();
    }

    @Override
    protected void onPause() {
        saveAiState();
        saveLaneCalibState();
        if (surfaceView != null) surfaceView.onPause();
        if (yuvFlipView != null) yuvFlipView.onPause();
        super.onPause();
    }

    /** Persist validated lane calibration geometry across restarts. */
    private void saveLaneCalibState() {
        try {
            getSharedPreferences(AI_PREFS, MODE_PRIVATE).edit()
                    .putString("lane_calib_v1", ldw.exportCalibState()).apply();
        } catch (Throwable ignored) {}
    }

    private void loadLaneCalibState() {
        try {
            String state = getSharedPreferences(AI_PREFS, MODE_PRIVATE)
                    .getString("lane_calib_v1", null);
            if (state != null && !state.isEmpty()) {
                ldw.importCalibState(state);
                Log.i(TAG, "lane calib restored samples=" + ldw.getResult().calibSamples
                        + " calibrated=" + ldw.getResult().calibrated);
            }
        } catch (Throwable e) {
            Log.w(TAG, "lane calib restore failed: " + e);
        }
    }

    /** Restore the online-learned lane-edge classifier (persists across drives). */
    private void loadAiState() {
        try {
            SharedPreferences sp = getSharedPreferences(AI_PREFS, MODE_PRIVATE);
            String state = sp.getString("lane_ai_state_v2", null);
            if (state != null && !state.isEmpty()) {
                ldw.importAiState(state);
                Log.i(TAG, "lane AI restored samples=" + ldw.aiSampleCount()
                        + " loss=" + String.format(java.util.Locale.US, "%.3f", ldw.aiLossValue()));
            }
        } catch (Throwable e) {
            Log.w(TAG, "lane AI restore failed: " + e);
        }
    }

    private void saveAiState() {
        try {
            getSharedPreferences(AI_PREFS, MODE_PRIVATE).edit()
                    .putString("lane_ai_state_v2", ldw.exportAiState()).apply();
        } catch (Throwable ignored) {}
    }

    /** Small translucent stat chip: uppercase label + bold value. */
    private class Chip {
        final LinearLayout view;
        final TextView key;
        final TextView value;

        Chip(String label) {
            view = new LinearLayout(MainActivity.this);
            view.setOrientation(LinearLayout.VERTICAL);
            view.setBackground(panelBg(0xC40A0E14, 10, 0x1AFFFFFF));
            view.setPadding((int) dp(10), (int) dp(8), (int) dp(12), (int) dp(8));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = (int) dp(7);
            lp.bottomMargin = (int) dp(2);
            view.setLayoutParams(lp);
            view.setMinimumWidth((int) dp(96));
            view.setMinimumHeight((int) dp(56));

            key = new TextView(MainActivity.this);
            key.setText(label.toUpperCase(java.util.Locale.US));
            key.setTextColor(COLOR_MUTED);
            key.setTextSize(9);
            key.setSingleLine(true);
            key.setLetterSpacing(0.08f);
            key.setTypeface(Typeface.DEFAULT_BOLD);
            view.addView(key);

            value = new TextView(MainActivity.this);
            value.setText("—");
            value.setTextColor(COLOR_TEXT);
            value.setTextSize(14);
            value.setTypeface(Typeface.DEFAULT_BOLD);
            value.setSingleLine(true);
            view.addView(value);
        }

        void set(String text, int color) {
            if (text.length() > 14) text = text.substring(0, 13) + "\u2026";
            value.setText(text);
            value.setTextColor(color);
        }
    }

    private void ensurePermissions() {
        if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                    Manifest.permission.ACCESS_FINE_LOCATION}, PERM_REQ);
        } else {
            startLocation();
            maybeInitCamera();
        }
    }

    private void startLocation() {
        try {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                    != PackageManager.PERMISSION_GRANTED) return;
            if (locationManager == null) {
                locationManager = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
            }
            if (locationManager != null) {
                locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER,
                        1000, 1, locationListener);
            }
        } catch (Throwable e) {
            Log.i(TAG, "location start failed: " + e.getMessage());
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] perms, int[] results) {
        super.onRequestPermissionsResult(requestCode, perms, results);
        if (requestCode == PERM_REQ) {
            startLocation();
            maybeInitCamera();
        }
    }

    private void maybeInitCamera() {
        if (!surfaceReady || cameraStarted) return;
        if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) return;
        if (!ensureUsbPermission()) return;
        try {
            File vsfile = plantMarkers();
            camera = UvcCamera.getInstance();
            camera.addListener(coreCallback);
            // Video frames for ADAS arrive on the ADAS frame callback
            // (setFrameCallback is the AUDIO callback in this SDK).
            // Register before init like the original ForegroundService.
            camera.setAdasFrameCallback(previewCallback);
            // Original flow: search volumes for the recorder TF card (VSFILE).
            Log.i(TAG, "initUvccamera() search flow");
            camera.initUvccamera();
            if (!camera.isInit()) {
                // Fallback: planted internal markers.
                Log.i(TAG, "search init failed, internal fallback " + vsfile.getAbsolutePath());
                DevFileNameManager.getInstance().setCurrentDev(
                        new DevFileName("VSFILE", "HWC", "com.fvision.camera"));
                camera.setDevpath(vsfile.getAbsolutePath());
                camera.initUvccameraByPath(vsfile.getAbsolutePath());
            }
            cameraStarted = true;
            staleTicks = 0;
            lastWatchFrames = -1;
        } catch (Throwable e) {
            Log.e(TAG, "init failed", e);
            toast("init failed: " + e.getMessage());
        }
    }

    /** Request UsbManager permission for the recorder dongle (1902:3241) if needed. */
    private boolean ensureUsbPermission() {
        UsbManager usbManager = (UsbManager) getSystemService(Context.USB_SERVICE);
        if (usbManager == null) return true;
        UsbDevice target = null;
        for (UsbDevice d : usbManager.getDeviceList().values()) {
            Log.i(TAG, "USB device vid=" + d.getVendorId() + " pid=" + d.getProductId()
                    + " name=" + d.getDeviceName());
            if (d.getVendorId() == 6402 && d.getProductId() == 12865) target = d;
        }
        if (target == null) {
            Log.i(TAG, "recorder USB device not found");
            return true; // let native init fail/report; retry button can re-try
        }
        if (usbManager.hasPermission(target)) return true;
        Log.i(TAG, "requesting USB permission for " + target.getDeviceName());
        Intent intent = new Intent(USB_PERMISSION_ACTION);
        intent.setPackage(getPackageName());
        PendingIntent pi = PendingIntent.getBroadcast(this, 0, intent, 0);
        usbManager.requestPermission(target, pi);
        toast("Allow USB access for recorder on headunit screen");
        return false;
    }

    private File plantMarkers() throws Exception {
        File base = Environment.getExternalStorageDirectory();
        File androidDir = new File(base, "Android");
        if (!androidDir.exists()) androidDir.mkdirs();
        File vsfile = new File(androidDir, "VSFILE");
        copyAsset("VSFILE", vsfile);
        // Sibling HWC (same directory as VSFILE): the camera driver derives
        // the HWC path from the devpath by replacing VSFILE with HWC.
        File hwcSib = new File(androidDir, "HWC");
        if (!hwcSib.exists()) copyAsset("HWC", hwcSib);
        // HWC/cmd file expected by initCmd(): devpath with "VSFILE"
        // replaced by "Android/data/HWC/<package>".
        String devBase = vsfile.getParent();
        File hwcCmdDir = new File(devBase, "Android/data/HWC");
        File hwcCmdFile = new File(hwcCmdDir, "com.fvision.camera");
        if (!hwcCmdFile.exists()) {
            hwcCmdDir.mkdirs();
            copyAsset("HWC", hwcCmdFile);
        }

        File cmdDir = new File(androidDir, "Android/data/com.fvision.adas");
        if (!cmdDir.exists()) cmdDir.mkdirs();
        File hwc = new File(cmdDir, "HWC");
        if (!hwc.exists()) copyAsset("HWC", hwc);
        // Native init may derive the cmd path with the original package name.
        File cmdDir2 = new File(androidDir, "Android/data/com.fvision.camera");
        if (!cmdDir2.exists()) cmdDir2.mkdirs();
        File hwc2 = new File(cmdDir2, "HWC");
        if (!hwc2.exists()) copyAsset("HWC", hwc2);
        Log.i(TAG, "markers planted vsfile=" + vsfile + " hwc=" + hwc);
        // Use the /mnt/sdcard form that the original app's search returned.
        return new File("/mnt/sdcard/Android/VSFILE");
    }

    private void copyAsset(String name, File out) throws Exception {
        try (InputStream in = getAssets().open(name);
             FileOutputStream fos = new FileOutputStream(out)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
        }
    }

    private void toast(String msg) {
        runOnUiThread(() -> Toast.makeText(this, msg, Toast.LENGTH_LONG).show());
    }

    @Override
    protected void onDestroy() {
        try { if (locationManager != null) locationManager.removeUpdates(locationListener); } catch (Throwable ignored) {}
        try { unregisterReceiver(usbReceiver); } catch (Exception ignored) {}
        ui.removeCallbacks(statusTick);
        ui.removeCallbacks(watchdog);
        saveAiState();
        saveLaneCalibState();
        if (adasThread != null) adasThread.quitSafely();
        if (detectThread != null) detectThread.quitSafely();
        try {
            if (camera != null) {
                camera.stopPreview();
                camera.releaseUvccamera();
            }
        } catch (Throwable ignored) {}
        super.onDestroy();
    }
}
