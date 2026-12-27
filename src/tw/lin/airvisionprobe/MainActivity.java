package tw.lin.airvisionprobe;

import android.app.Activity;
import android.app.PendingIntent;
import android.app.Presentation;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.ColorDrawable;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.Matrix;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.view.Choreographer;
import android.view.Display;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.Surface;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Locale;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * AirVision Float v8 (floating-screen zoom).
 *
 * v8: user asked to add enlarge/shrink for the floating screen.
 * v7 already had a size slider but only 50%-120%, which was not
 * enough / not intuitive while wearing the glasses. v8 widens the
 * range to 30%-200% (same 100% baseline, fit into the 1280x720
 * virtual box, anchored at the virtual-canvas centre) and adds
 * four ways to adjust: slider, large -/+ buttons (tap = 10
 * percentage points, long-press repeats), preset buttons
 * (60/100/150/200%), pinch on the phone preview, and the hardware
 * volume keys (+/-5 points, only intercepted while capture /
 * floating display is active and this app is in the foreground,
 * otherwise volume keys behave normally). Size changes animate
 * smoothly over ~150 ms in both the GPU quad and Canvas fallback
 * paths, and the head-tracked pan clamp grows with the displayed
 * size (at least the v7 +/-900/500 px, up to half the displayed
 * width/height) so a larger screen can still be panned to its
 * edges without sticking.
 *
 * v7 (GPU performance):
 *
 * v7: user confirmed v6 works on device but reported latency and
 * degraded image quality. The v5/v6 capture path (VirtualDisplay ->
 * ImageReader, max dimension 1280, ~30 fps throttle, CPU Bitmap copy,
 * Canvas scaling) caused both. v7 renders the glasses Presentation
 * with OpenGL ES 2.0: VirtualDisplay writes directly into a
 * SurfaceTexture, a shader samples the external OES texture onto a
 * quad translated opposite head yaw/pitch (pure-black clear colour
 * keeps the transparent background). When the GPU supports NPOT
 * textures the frame is first rendered into an FBO texture with
 * mipmaps so minification (native capture shrunk to the floating
 * quad) stays sharp instead of aliasing. Capture defaults to the
 * phone's native resolution (quality selector: native / long-edge
 * 1920 / long-edge 1280), the 30 fps cap is gone (frame-available +
 * Choreographer vsync drive rendering at display rate), and the
 * rendered pose is extrapolated forward by a user-adjustable
 * prediction window (default 25 ms) using the latest gyro rates to
 * hide capture+display latency; offset smoothing time constant is
 * reduced from ~32 ms to ~15 ms. If GL initialisation fails, the
 * app falls back to the v6 Canvas + ImageReader path and the UI
 * shows which render path is active. A transparent Canvas overlay
 * above the GL view still draws the test box / HUD / wizard prompt
 * (text), never the captured frame.
 *
 * v6: user confirmed v5 capture/floating works on device and asked
 * for the area outside the phone screen to be transparent. On the
 * M1 micro-OLED, pure-black pixels emit no light = see-through, so
 * in transparent mode (default on) the glasses canvas is filled
 * Color.BLACK (0xFF000000) with no grid/HUD/text; capture mode
 * draws only the captured bitmap (optional thin border, default
 * off), fallback draws only the central box + crosshair. The
 * axis wizard keeps the readable grid/HUD/prompt. Phone preview
 * uses dark gray to indicate the transparent region.
 *
 * v5: MediaProjection captures the phone's default display and the
 * frame is drawn on the glasses' virtual canvas, translated opposite
 * to head yaw/pitch (v4 fusion). Axis mapping verified on device
 * 2026-12-24 (yaw=gy(+1), pitch=gx(-1), roll=gz(+1); user confirmed
 * the box moves correctly, like fixed in space), so it is now the
 * default and the wizard only runs on demand. Settings persist in
 * SharedPreferences. Capture path: VirtualDisplay -> ImageReader
 * (RGBA, max dimension 1280, throttled to ~30 fps) -> Bitmap drawn by
 * the existing canvas view; chosen over SurfaceTexture/TextureView
 * because translation/scale semantics are predictable, the capture
 * survives Presentation dismissal/recreation, and the phone preview
 * deliberately does not draw the captured frame (avoids recursive
 * mirroring). On Android 14+ the capture intent uses
 * MediaProjectionConfig.createConfigForDefaultDisplay() so the glasses
 * Presentation (external display) is never captured. A mediaProjection
 * foreground service (CaptureService) is started before
 * createVirtualDisplay(), the consent token is single-use, and the
 * MediaProjection.Callback is registered before createVirtualDisplay()
 * as Android 14 requires.
 *
 * v4 prototype history:
 * v4 changes after v3 device test (2026-12-24): connection/projection
 * worked (138,890 packets, 0 errors) but the assumed axis mapping was
 * wrong (pitchRef ~ +/-85-89 deg, both invert switches turned on) and
 * calibration stored a bogus gx bias of -11.549 dps (glasses moving
 * during the 2 s calibration).
 *  - Axis auto-detection wizard: after calibration, guided segments
 *    (turn right first, then look down first) record per-axis gyro
 *    RMS / cumulative integral to assign yaw/pitch axes and signs.
 *  - Calibration quality gate: mean / mean-abs / sd thresholds;
 *    failed attempts are discarded and retried automatically.
 *  - Absolute pitch/roll from accelerometer are referenced to the
 *    gravity vector captured at recenter, so level forward gaze
 *    reads pitch ~ 0 deg instead of ~90 deg.
 *
 * Packet format verified on device 2026-12-24 (v2, 16023 packets):
 * 64-byte interrupt IN reports on HID interface 0, endpoint 0x82, ~1000 Hz.
 * byte 8 == 0x02. Little-endian float32:
 *   offset 12/16/20 gyro XYZ (assumed mdps)
 *   offset 24/28/32 accel XYZ (m/s^2, |a| ~ 9.84 at rest)
 *   offset 36/40/44 magnetometer XYZ (not used for yaw by default)
 *
 * Default axis guess before detection (from accel: dominant -Z,
 * secondary +Y at rest): yaw axis = gz (+ = turn right),
 * pitch axis = gx (+ = pitch up), roll axis = gy (+ = tilt right).
 * The wizard replaces this guess with measured assignment/signs;
 * invert switches remain as manual override on top.
 *
 * Accel tilt angle for rotation about axis i uses the cyclic
 * atan2(a_j, a_k) whose time derivative equals +g_i, so the
 * complementary correction stays consistent for any detected axis.
 *
 * Only interface 0 is claimed (force). Interface 3 (touchpad) is never
 * claimed and the OUT endpoint is never written.
 */
public class MainActivity extends Activity {

    private static final String ACTION_USB_PERMISSION =
            "tw.lin.airvisionprobe.USB_PERMISSION";
    private static final int ASUS_VID = 0x0B05;
    private static final int M1_PID = 0x1B3C;
    private static final double PX_PER_DEG = 34.0; // 1920px / ~57deg FOV
    private static final double MAX_OFFSET_X = 900.0;
    private static final double MAX_OFFSET_Y = 500.0;
    // v8 floating-screen zoom range (100% = v5-v7 baseline size).
    private static final double MIN_SCREEN_SCALE = 0.30;
    private static final double MAX_SCREEN_SCALE = 2.00;
    private static final long SCALE_ANIM_MS = 150;
    private static final long CALIBRATION_MS = 2000;
    private static final long WIZ_PREP_MS = 2000;
    private static final long WIZ_SEGMENT_MS = 3000;
    private static final long WIZ_CENTER_MS = 1500;
    // Calibration quality gate (dps): at rest gyro bias/noise is ~0.2 dps.
    private static final double CAL_MAX_MEAN = 2.0;
    private static final double CAL_MAX_MEAN_ABS = 2.0;
    private static final double CAL_MAX_SD = 5.0;
    private static final int WIZ_PREP_YAW = 1;
    private static final int WIZ_YAW = 2;
    private static final int WIZ_PREP_PITCH = 3;
    private static final int WIZ_PITCH = 4;
    private static final int WIZ_CENTER = 5;
    private static final int REQ_CAPTURE = 2001;
    // Capture quality: 0 = native resolution, 1 = long edge 1920
    // ("1080p"), 2 = long edge 1280 ("720p"). Default native: the
    // GPU path has no CPU copy, so full resolution is affordable;
    // lower settings trade sharpness for heat/power.
    private static final int[] CAPTURE_LONG_EDGE = {0, 1920, 1280};
    // Only the Canvas fallback path keeps the v6 ~30 fps throttle
    // (CPU Bitmap copy); the GPU path is uncapped.
    private static final long CAPTURE_MIN_FRAME_MS = 33;
    private static final String PREFS = "airvision_float";

    private final Handler ui = new Handler(Looper.getMainLooper());

    // ---- UI ----
    private TextView statusView;
    private TextView statsView;
    private TextView logView;
    private TextView gainLabel;
    private Button startButton;
    private Button stopButton;
    private Button recenterButton;
    private Button recalibrateButton;
    private Button redetectButton;
    private TextView wizardView;
    private Button showButton;
    private Button captureButton;
    private TextView captureStatusView;
    private TextView screenScaleLabel;
    private SeekBar screenScaleBar;
    private TextView predictLabel;
    private FloatView previewView;

    // ---- USB ----
    private UsbManager usbManager;
    private UsbDevice device;
    private UsbDeviceConnection connection;
    private UsbInterface iface0;
    private UsbEndpoint epIn;
    private Thread readerThread;
    private volatile boolean running = false;
    private boolean receiverRegistered = false;

    // ---- Presentation ----
    private DisplayManager displayManager;
    private FloatPresentation presentation;
    private int presentationDisplayId = -1;
    private GlFloatView glView;       // glasses GPU view (null in Canvas fallback)
    private FloatView overlayView;    // transparent text/test-box overlay above GL
    private volatile boolean glFailed = false; // GL init failed -> v6 Canvas path
    private volatile boolean glReady = false;

    // ---- Sensor state (written by reader thread, read by UI/draw) ----
    private volatile double yawDeg = 0;    // + = head turned right
    private volatile double pitchDeg = 0;  // + = head pitched up
    private volatile double rollDeg = 0;   // + = head tilted right
    private volatile double yawRef = 0;
    private volatile double pitchRef = 0;
    private volatile double rollRef = 0;
    // Axis assignment: index 0/1/2 = gx/gy/gz, sign multiplies the rate.
    // Verified on device 2026-12-24 (v4 wizard + user confirmation).
    private volatile int yawAxis = 1;   // gy
    private volatile int pitchAxis = 0; // gx
    private volatile int rollAxis = 2;  // gz
    private volatile int yawSign = 1;
    private volatile int pitchSign = -1;
    private volatile int rollSign = 1;
    private volatile boolean axesDetected = false;
    // Gravity vector captured at recenter (accel pitch/roll reference).
    private volatile double refAx, refAy, refAz;
    private volatile boolean hasRefGravity = false;
    private volatile boolean wizardActive = false;
    private volatile String wizardPrompt = "";
    private volatile String calQuality = "尚未校準";
    private volatile float rawGx, rawGy, rawGz;       // dps, bias removed
    // Effective yaw/pitch rates (dps, invert applied, lightly smoothed)
    // for render-time pose prediction.
    private volatile double yawRateDps = 0;
    private volatile double pitchRateDps = 0;
    private volatile float rawAx, rawAy, rawAz;       // m/s^2
    private volatile float rawMx, rawMy, rawMz;
    private volatile long packetCount = 0;
    private volatile long invalidCount = 0;
    private volatile long errorCount = 0;
    private volatile int packetRate = 0;
    private volatile boolean calibrating = false;
    private volatile boolean calibrated = false;

    // ---- User settings ----
    private volatile boolean invertX = false;  // left/right
    private volatile boolean invertY = false;  // up/down
    private volatile boolean accelCorrection = true;
    private volatile boolean transparentBg = true; // pure black outside phone screen
    private volatile boolean showBorder = false;   // thin border around captured frame
    private volatile double gain = 1.0;
    private volatile double screenScale = 1.0; // target, 0.30 .. 2.00
    // Smooth zoom animation state (guarded by scaleAnimLock); the
    // renderers read currentAnimatedScale() each frame.
    private final Object scaleAnimLock = new Object();
    private double scaleAnimFrom = 1.0;
    private double scaleAnimTo = 1.0;
    private long scaleAnimStartNanos = 0;
    private final Runnable scaleSaveRunnable = new Runnable() {
        @Override
        public void run() {
            saveSettings();
        }
    };
    private volatile int captureQuality = 0;   // 0 native, 1 1080p, 2 720p
    private volatile int predictMs = 25;       // pose prediction 0..50 ms

    // ---- MediaProjection capture ----
    private MediaProjectionManager projectionManager;
    private MediaProjection mediaProjection;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader; // Canvas fallback path only
    private HandlerThread captureThread;
    private Handler captureHandler;
    private volatile boolean captureActive = false;
    private volatile boolean captureStarting = false;
    private volatile boolean captureUsesGpu = false;
    private volatile Bitmap captureBitmap; // Canvas fallback path only
    private volatile int captureSrcW = 0;
    private volatile int captureSrcH = 0;
    private volatile int contentW = 0; // native captured-content size
    private volatile int contentH = 0;
    private volatile int captureFps = 0;
    private volatile int renderFps = 0;
    private long lastFrameMs = 0;
    private long fpsWindowStartMs = 0;
    private int fpsWindowCount = 0;
    private long renderFpsWindowStartMs = 0;
    private int renderFpsWindowCount = 0;
    private final Object bitmapLock = new Object();
    private int pendingResultCode;
    private Intent pendingResultData;

    // GPU capture surface. The SurfaceTexture is owned here and kept
    // across capture sessions; the GL renderer attaches it to its
    // context. frameDirty/hasCaptureFrame bridge the frame-available
    // callback thread and the GL thread.
    private volatile SurfaceTexture captureSurfaceTexture;
    private volatile Surface captureSurface;
    private volatile boolean surfaceTextureAttached = false;
    private volatile boolean frameDirty = false;
    private volatile boolean hasCaptureFrame = false;

    private final SurfaceTexture.OnFrameAvailableListener frameAvailableListener =
            new SurfaceTexture.OnFrameAvailableListener() {
                @Override
                public void onFrameAvailable(SurfaceTexture surfaceTexture) {
                    frameDirty = true;
                    hasCaptureFrame = true;
                    long nowMs = System.currentTimeMillis();
                    fpsWindowCount++;
                    if (fpsWindowStartMs == 0) {
                        fpsWindowStartMs = nowMs;
                    } else if (nowMs - fpsWindowStartMs >= 1000) {
                        captureFps = (int) (fpsWindowCount * 1000L
                                / (nowMs - fpsWindowStartMs));
                        fpsWindowStartMs = nowMs;
                        fpsWindowCount = 0;
                    }
                    GlFloatView gv = glView;
                    if (gv != null) {
                        gv.requestRender();
                    }
                }
            };

    // Calibration accumulators (reader thread only, except start flag)
    private volatile boolean calibrationRequested = false;
    private volatile boolean wizardRequested = false;
    private volatile boolean pendingWizardAfterCalibration = false;
    private double calSumX, calSumY, calSumZ;
    private double calSqX, calSqY, calSqZ;
    private double calAbsX, calAbsY, calAbsZ;
    private long calCount;
    private long calStartNanos;
    private int calAttempts = 0;
    private volatile double biasX, biasY, biasZ; // dps

    // Wizard state (reader thread only, except wizardActive/prompt)
    private int wizardStage = 0;
    private long wizardStageStartNanos = 0;
    private int wizardLastCountdown = -1;
    private final double[] wizSumSq = new double[3];
    private final double[] wizCum = new double[3];
    private final double[] wizCumExtreme = new double[3];
    private long wizCount = 0;
    private final double[] yawSegRms = new double[3];
    private final double[] pitchSegRms = new double[3];
    private final double[] yawSegExtreme = new double[3];
    private final double[] pitchSegExtreme = new double[3];
    private double centerSumAx, centerSumAy, centerSumAz;
    private long centerCount = 0;

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (ACTION_USB_PERMISSION.equals(action)) {
                UsbDevice dev = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                boolean granted = intent.getBooleanExtra(
                        UsbManager.EXTRA_PERMISSION_GRANTED, false);
                if (granted && dev != null) {
                    log("USB 權限已授權");
                    connectAndStart(dev);
                } else {
                    setStatus("USB 權限被拒絕。請重新按「連接並開始」並允許權限。");
                    log("USB 權限被拒絕");
                }
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                UsbDevice dev = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if (dev != null && device != null
                        && dev.getDeviceId() == device.getDeviceId()) {
                    log("眼鏡 USB 已拔除，停止讀取");
                    stopAll("眼鏡已拔除。接回後再按「連接並開始」。");
                }
            } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
                log("偵測到 USB 裝置接入");
                if (!running) {
                    setStatus("偵測到 USB 裝置接入。按「連接並開始」。");
                }
            }
        }
    };

    private final DisplayManager.DisplayListener displayListener =
            new DisplayManager.DisplayListener() {
                @Override
                public void onDisplayAdded(int displayId) {
                    log("顯示器加入 id=" + displayId);
                    if (running && presentation == null) {
                        tryShowPresentation();
                    }
                }

                @Override
                public void onDisplayRemoved(int displayId) {
                    log("顯示器移除 id=" + displayId);
                    if (displayId == presentationDisplayId) {
                        dismissPresentation();
                        setStatus("眼鏡顯示器已移除。若眼鏡還接著，請關閉 DeX 後按「顯示到眼鏡」重試。");
                    }
                }

                @Override
                public void onDisplayChanged(int displayId) {
                }
            };

    private final Runnable statsTicker = new Runnable() {
        @Override
        public void run() {
            updateStats();
            ui.postDelayed(this, 250);
        }
    };

    // ================= lifecycle =================

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        usbManager = (UsbManager) getSystemService(Context.USB_SERVICE);
        displayManager = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
        projectionManager = (MediaProjectionManager)
                getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        loadSettings();
        buildUi();

        IntentFilter filter = new IntentFilter();
        filter.addAction(ACTION_USB_PERMISSION);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(usbReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(usbReceiver, filter);
        }
        receiverRegistered = true;
        displayManager.registerDisplayListener(displayListener, ui);

        setStatus("尚未連接。接上 AirVision M1（先關閉 DeX），再按「連接並開始」。");
        log("v8 懸浮螢幕就緒（GPU 直通渲染＋原生解析度擷取＋姿態預測＋透明背景；"
                + "懸浮螢幕可放大縮小 30%–200%：滑桿、－/＋按鈕、預設尺寸、"
                + "預覽區雙指 pinch，或懸浮進行中按音量鍵）。軸向用已驗證預設 yaw=gy(+1) pitch=gx(-1) roll=gz(+1)，"
                + "連接後只需靜止校準 2 秒；之後按「開始擷取手機畫面」授權，"
                + "手機畫面就會懸浮顯示在眼鏡裡。");
        ui.post(statsTicker);
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(statsTicker);
        stopCapture("App 結束");
        stopAll(null); // dismisses presentation, detaches SurfaceTexture
        releaseCaptureSurfaceTexture();
        if (receiverRegistered) {
            try {
                unregisterReceiver(usbReceiver);
            } catch (Exception ignored) {
            }
            receiverRegistered = false;
        }
        try {
            displayManager.unregisterDisplayListener(displayListener);
        } catch (Exception ignored) {
        }
        super.onDestroy();
    }

    // ================= UI =================

    private TextView makeText(String text, float sp) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(sp);
        tv.setPadding(0, 6, 0, 6);
        return tv;
    }

    private Button makeButton(String text, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(text);
        b.setOnClickListener(listener);
        return b;
    }

    private void loadSettings() {
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        yawAxis = sp.getInt("yawAxis", 1);
        pitchAxis = sp.getInt("pitchAxis", 0);
        rollAxis = sp.getInt("rollAxis", 2);
        yawSign = sp.getInt("yawSign", 1);
        pitchSign = sp.getInt("pitchSign", -1);
        rollSign = sp.getInt("rollSign", 1);
        axesDetected = sp.getBoolean("axesDetected", false);
        invertX = sp.getBoolean("invertX", false);
        invertY = sp.getBoolean("invertY", false);
        accelCorrection = sp.getBoolean("accelCorrection", true);
        transparentBg = sp.getBoolean("transparentBg", true);
        showBorder = sp.getBoolean("showBorder", false);
        gain = sp.getFloat("gain", 1.0f);
        screenScale = clampScale(sp.getFloat("screenScale", 1.0f));
        synchronized (scaleAnimLock) {
            scaleAnimFrom = screenScale;
            scaleAnimTo = screenScale;
            scaleAnimStartNanos = 0;
        }
        captureQuality = sp.getInt("captureQuality", 0);
        if (captureQuality < 0 || captureQuality > 2) {
            captureQuality = 0;
        }
        predictMs = sp.getInt("predictMs", 25);
        if (predictMs < 0 || predictMs > 50) {
            predictMs = 25;
        }
    }

    private void saveSettings() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putInt("yawAxis", yawAxis)
                .putInt("pitchAxis", pitchAxis)
                .putInt("rollAxis", rollAxis)
                .putInt("yawSign", yawSign)
                .putInt("pitchSign", pitchSign)
                .putInt("rollSign", rollSign)
                .putBoolean("axesDetected", axesDetected)
                .putBoolean("invertX", invertX)
                .putBoolean("invertY", invertY)
                .putBoolean("accelCorrection", accelCorrection)
                .putBoolean("transparentBg", transparentBg)
                .putBoolean("showBorder", showBorder)
                .putFloat("gain", (float) gain)
                .putFloat("screenScale", (float) screenScale)
                .putInt("captureQuality", captureQuality)
                .putInt("predictMs", predictMs)
                .apply();
    }


    // ================= floating-screen zoom (v8) =================

    private static double clampScale(double scale) {
        return Math.max(MIN_SCREEN_SCALE, Math.min(MAX_SCREEN_SCALE, scale));
    }

    /**
     * Sets the target floating-screen size (0.30..2.00) and starts a
     * ~150 ms smooth animation from the currently displayed size, so
     * buttons/presets/volume keys do not jump. Slider and pinch call
     * this continuously; restarting the short animation each event
     * just adds gentle smoothing. UI thread only.
     */
    private void setScreenScale(double target, boolean saveNow) {
        target = clampScale(target);
        long now = System.nanoTime();
        synchronized (scaleAnimLock) {
            scaleAnimFrom = currentAnimatedScaleLocked(now);
            scaleAnimTo = target;
            scaleAnimStartNanos = now;
        }
        screenScale = target;
        updateScreenScaleUi();
        if (saveNow) {
            ui.removeCallbacks(scaleSaveRunnable);
            saveSettings();
        } else {
            // Debounce disk writes during slider/pinch drags.
            ui.removeCallbacks(scaleSaveRunnable);
            ui.postDelayed(scaleSaveRunnable, 350);
        }
    }

    private void adjustScreenScalePoints(double deltaPoints) {
        setScreenScale(screenScale + deltaPoints / 100.0, true);
    }

    private double currentAnimatedScaleLocked(long nowNanos) {
        if (scaleAnimStartNanos == 0) {
            return scaleAnimTo;
        }
        double t = (nowNanos - scaleAnimStartNanos) / (SCALE_ANIM_MS * 1e6);
        if (t >= 1.0) {
            return scaleAnimTo;
        }
        if (t <= 0) {
            return scaleAnimFrom;
        }
        double eased = 1.0 - Math.pow(1.0 - t, 3); // ease-out cubic
        return scaleAnimFrom + (scaleAnimTo - scaleAnimFrom) * eased;
    }

    /** Currently displayed (animated) size; safe from any thread. */
    private double currentAnimatedScale() {
        synchronized (scaleAnimLock) {
            return currentAnimatedScaleLocked(System.nanoTime());
        }
    }

    private void updateScreenScaleUi() {
        if (screenScaleLabel != null) {
            screenScaleLabel.setText(String.format(Locale.US,
                    "懸浮螢幕大小：%.0f%%", screenScale * 100));
        }
        if (screenScaleBar != null) {
            int progress = (int) Math.round(screenScale * 100) - 30;
            if (screenScaleBar.getProgress() != progress) {
                // Listener ignores non-user changes, so no feedback loop.
                screenScaleBar.setProgress(progress);
            }
        }
    }

    /**
     * Displayed content size in 1920x1080 reference pixels at the
     * given scale: captured frame fitted into the 1280x720 virtual
     * box (times scale), or the test box itself when not capturing.
     * Anchored at the virtual-canvas centre in both render paths.
     */
    private double[] referenceContentSize(double scale) {
        if (captureSrcW > 0 && captureSrcH > 0) {
            double fit = Math.min(1280.0 / captureSrcW,
                    720.0 / captureSrcH) * scale;
            return new double[]{captureSrcW * fit, captureSrcH * fit};
        }
        return new double[]{1280.0 * scale, 720.0 * scale};
    }

    // Pan clamp grows with the displayed size: at least the v7
    // +/-900/500 px, and at least half the displayed width/height so
    // the centre can always be panned to the screen edge (a 200%
    // screen is larger than the glasses viewport) without sticking.
    private double maxOffsetX(double scale) {
        return Math.max(MAX_OFFSET_X, referenceContentSize(scale)[0] / 2.0);
    }

    private double maxOffsetY(double scale) {
        return Math.max(MAX_OFFSET_Y, referenceContentSize(scale)[1] / 2.0);
    }

    /** Large zoom button: tap = +/-10 points, long-press repeats. */
    private Button makeZoomButton(String text, final double deltaPoints) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(22);
        final boolean[] longPressed = {false};
        final Runnable[] repeat = new Runnable[1];
        repeat[0] = new Runnable() {
            @Override
            public void run() {
                longPressed[0] = true;
                adjustScreenScalePoints(deltaPoints > 0 ? 2 : -2);
                ui.postDelayed(repeat[0], 90);
            }
        };
        b.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    longPressed[0] = false;
                    ui.postDelayed(repeat[0], 450);
                } else if (action == MotionEvent.ACTION_UP
                        || action == MotionEvent.ACTION_CANCEL) {
                    ui.removeCallbacks(repeat[0]);
                }
                return false; // let the button handle press/click state
            }
        });
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (longPressed[0]) {
                    // The long-press repeat already adjusted; the tap
                    // step would double-count.
                    longPressed[0] = false;
                    return;
                }
                adjustScreenScalePoints(deltaPoints);
            }
        });
        return b;
    }

    private boolean floatingActiveForVolumeKeys() {
        return captureActive || captureStarting
                || (running && presentation != null);
    }

    // Hardware volume keys resize the floating screen while capture /
    // floating display is active (usable blind while wearing the
    // glasses, as long as this app is in the foreground). At all
    // other times they fall through to normal volume adjustment.
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if ((keyCode == KeyEvent.KEYCODE_VOLUME_UP
                || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)
                && floatingActiveForVolumeKeys()) {
            double step = event.getRepeatCount() > 0 ? 2 : 5;
            adjustScreenScalePoints(
                    keyCode == KeyEvent.KEYCODE_VOLUME_UP ? step : -step);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if ((keyCode == KeyEvent.KEYCODE_VOLUME_UP
                || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)
                && floatingActiveForVolumeKeys()) {
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root);

        root.addView(makeText("AirVision 懸浮螢幕 v8", 22));
        root.addView(makeText(
                "流程：關 DeX → 接眼鏡 → 連接並開始 → 保持靜止校準 2 秒 → "
                + "按「開始擷取手機畫面」並授權 → 戴上眼鏡看正前方按重新置中 → "
                + "切到其他 App，手機畫面會懸浮固定在眼鏡前方。", 14));

        statusView = makeText("", 16);
        root.addView(statusView);

        wizardView = makeText("", 20);
        root.addView(wizardView);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        startButton = makeButton("連接並開始", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onStartPressed();
            }
        });
        stopButton = makeButton("停止", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stopAll("已停止。");
            }
        });
        row1.addView(startButton);
        row1.addView(stopButton);
        root.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        recenterButton = makeButton("重新置中", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                recenter();
            }
        });
        recalibrateButton = makeButton("重新校準(靜止2秒)", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (running) {
                    calAttempts = 0;
                    pendingWizardAfterCalibration = false;
                    calibrationRequested = true;
                    setStatus("重新校準中：請保持眼鏡靜止…");
                } else {
                    setStatus("尚未連接，先按「連接並開始」。");
                }
            }
        });
        redetectButton = makeButton("重新偵測軸向", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!running) {
                    setStatus("尚未連接，先按「連接並開始」。");
                } else if (calibrated && !calibrating && !wizardActive) {
                    wizardRequested = true;
                    setStatus("軸向偵測精靈啟動：看正前方準備…");
                } else if (!calibrated) {
                    pendingWizardAfterCalibration = true;
                    calibrationRequested = true;
                    setStatus("先靜止校準，再進行軸向偵測。請保持眼鏡靜止…");
                }
            }
        });
        showButton = makeButton("顯示到眼鏡", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                tryShowPresentation();
            }
        });
        row2.addView(recenterButton);
        row2.addView(recalibrateButton);
        root.addView(row2);

        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        row3.addView(redetectButton);
        row3.addView(showButton);
        root.addView(row3);

        captureButton = makeButton("開始擷取手機畫面", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (captureActive || captureStarting) {
                    stopCapture("使用者停止");
                } else {
                    requestCapture();
                }
            }
        });
        root.addView(captureButton);
        captureStatusView = makeText("擷取狀態：未擷取（眼鏡顯示測試框）", 15);
        root.addView(captureStatusView);

        root.addView(makeText("擷取畫質（預設原生最清晰；若發熱或延遲，改 1080p；"
                + "擷取中切換會立即生效）：", 15));
        RadioGroup qualityGroup = new RadioGroup(this);
        qualityGroup.setOrientation(RadioGroup.HORIZONTAL);
        String[] qualityLabels = {"原生", "1080p", "720p"};
        for (int i = 0; i < qualityLabels.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setText(qualityLabels[i]);
            rb.setId(3000 + i);
            qualityGroup.addView(rb);
        }
        qualityGroup.check(3000 + captureQuality);
        qualityGroup.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup group, int checkedId) {
                captureQuality = checkedId - 3000;
                saveSettings();
                log("擷取畫質 = " + qualityName(captureQuality));
                if (captureActive && contentW > 0 && contentH > 0) {
                    resizeCaptureTo(contentW, contentH);
                }
            }
        });
        root.addView(qualityGroup);

        predictLabel = makeText(String.format(Locale.US,
                "姿態預測：%d ms（補償延遲；畫面衝過頭就調小，拖影跟不上就調大）",
                predictMs), 15);
        root.addView(predictLabel);
        SeekBar predictBar = new SeekBar(this);
        predictBar.setMax(50); // 0..50 ms
        predictBar.setProgress(predictMs);
        predictBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                predictMs = progress;
                predictLabel.setText(String.format(Locale.US,
                        "姿態預測：%d ms（補償延遲；畫面衝過頭就調小，拖影跟不上就調大）",
                        predictMs));
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                saveSettings();
            }
        });
        root.addView(predictBar);

        Switch invertXSwitch = new Switch(this);
        invertXSwitch.setText("左右反轉（轉頭時畫面左右移動方向相反就開這個）");
        invertXSwitch.setChecked(invertX);
        invertXSwitch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean checked) {
                invertX = checked;
                saveSettings();
                yawRef = yawDeg;
                log("左右反轉 = " + checked + "（已自動重新置中 yaw）");
            }
        });
        root.addView(invertXSwitch);

        Switch invertYSwitch = new Switch(this);
        invertYSwitch.setText("上下反轉（點頭/抬頭時畫面上下移動方向相反就開這個）");
        invertYSwitch.setChecked(invertY);
        invertYSwitch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean checked) {
                invertY = checked;
                saveSettings();
                pitchRef = pitchDeg;
                refAx = rawAx;
                refAy = rawAy;
                refAz = rawAz;
                hasRefGravity = true;
                log("上下反轉 = " + checked + "（已自動重新置中 pitch）");
            }
        });
        root.addView(invertYSwitch);

        Switch accelSwitch = new Switch(this);
        accelSwitch.setText("加速度修正 pitch/roll（預設開，以置中時重力為基準；若畫面被拉歪可關掉比較）");
        accelSwitch.setChecked(accelCorrection);
        accelSwitch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean checked) {
                accelCorrection = checked;
                saveSettings();
                log("加速度修正 = " + checked);
            }
        });
        root.addView(accelSwitch);

        Switch transparentSwitch = new Switch(this);
        transparentSwitch.setText("透明背景（預設開：手機畫面外純黑，眼鏡上看穿透明；關閉顯示格線背景）");
        transparentSwitch.setChecked(transparentBg);
        transparentSwitch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean checked) {
                transparentBg = checked;
                saveSettings();
                log("透明背景 = " + checked);
            }
        });
        root.addView(transparentSwitch);

        Switch borderSwitch = new Switch(this);
        borderSwitch.setText("畫面邊框（預設關：開啟時在手機畫面四周畫細邊框幫助辨識邊界）");
        borderSwitch.setChecked(showBorder);
        borderSwitch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean checked) {
                showBorder = checked;
                saveSettings();
                log("畫面邊框 = " + checked);
            }
        });
        root.addView(borderSwitch);

        gainLabel = makeText(String.format(Locale.US,
                "靈敏度 gain：%.2f（約 %.0f px/度）", gain, PX_PER_DEG * gain), 15);
        root.addView(gainLabel);
        SeekBar gainBar = new SeekBar(this);
        gainBar.setMax(180); // 0.20 .. 2.00
        gainBar.setProgress((int) Math.round((gain - 0.20) * 100));
        gainBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                gain = 0.20 + progress / 100.0;
                gainLabel.setText(String.format(Locale.US,
                        "靈敏度 gain：%.2f（約 %.0f px/度）", gain, PX_PER_DEG * gain));
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                saveSettings();
            }
        });
        root.addView(gainBar);

        screenScaleLabel = makeText(String.format(Locale.US,
                "懸浮螢幕大小：%.0f%%", screenScale * 100), 26);
        root.addView(screenScaleLabel);
        root.addView(makeText("放大縮小懸浮螢幕（30%–200%）：拉滑桿、按 －/＋"
                + "（點按 ±10%，長按連續調整）、選預設尺寸、在下方預覽區雙指"
                + " pinch，或在擷取/懸浮進行中按手機音量鍵（上=放大、下=縮小，"
                + "每次 ±5%；App 不在前景或未懸浮時音量鍵照常調整音量）。", 14));
        screenScaleBar = new SeekBar(this);
        screenScaleBar.setMax(170); // 30% .. 200%
        screenScaleBar.setProgress((int) Math.round(screenScale * 100) - 30);
        screenScaleBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser) {
                    setScreenScale((30 + progress) / 100.0, false);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                saveSettings();
            }
        });
        root.addView(screenScaleBar);

        int zoomBtnHeight = (int) (64 * getResources().getDisplayMetrics().density);
        LinearLayout zoomRow = new LinearLayout(this);
        zoomRow.setOrientation(LinearLayout.HORIZONTAL);
        zoomRow.addView(makeZoomButton("－ 縮小", -10),
                new LinearLayout.LayoutParams(0, zoomBtnHeight, 1f));
        zoomRow.addView(makeZoomButton("＋ 放大", 10),
                new LinearLayout.LayoutParams(0, zoomBtnHeight, 1f));
        root.addView(zoomRow);

        LinearLayout presetRow = new LinearLayout(this);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        final String[] presetLabels = {"小 60%", "中 100%", "大 150%", "特大 200%"};
        final double[] presetScales = {0.60, 1.00, 1.50, 2.00};
        int presetBtnHeight = (int) (52 * getResources().getDisplayMetrics().density);
        for (int i = 0; i < presetLabels.length; i++) {
            final double preset = presetScales[i];
            Button presetButton = makeButton(presetLabels[i],
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            setScreenScale(preset, true);
                        }
                    });
            presetButton.setTextSize(16);
            presetRow.addView(presetButton,
                    new LinearLayout.LayoutParams(0, presetBtnHeight, 1f));
        }
        root.addView(presetRow);

        root.addView(makeText("手機預覽（只顯示測試框與姿態，不顯示擷取畫面，避免遞迴鏡像；透明背景開時預覽以深灰示意，眼鏡上該區為透明看穿；在此區雙指 pinch 可放大縮小懸浮螢幕）：", 14));
        previewView = new FloatView(this);
        final ScaleGestureDetector pinchDetector = new ScaleGestureDetector(this,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(ScaleGestureDetector detector) {
                        setScreenScale(screenScale * detector.getScaleFactor(), false);
                        return true;
                    }

                    @Override
                    public void onScaleEnd(ScaleGestureDetector detector) {
                        saveSettings();
                    }
                });
        previewView.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (event.getPointerCount() >= 2 && v.getParent() != null) {
                    // Keep the enclosing ScrollView from stealing pinch.
                    v.getParent().requestDisallowInterceptTouchEvent(true);
                }
                pinchDetector.onTouchEvent(event);
                return true;
            }
        });
        int previewHeight = (int) (220 * getResources().getDisplayMetrics().density);
        previewView.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, previewHeight));
        root.addView(previewView);

        statsView = makeText("", 14);
        root.addView(statsView);

        root.addView(makeText("紀錄：", 14));
        logView = makeText("", 12);
        root.addView(logView);

        setContentView(scroll);
        updateButtons();
    }

    private void updateButtons() {
        if (startButton == null) {
            return;
        }
        startButton.setEnabled(!running);
        stopButton.setEnabled(running);
        recenterButton.setEnabled(running);
        recalibrateButton.setEnabled(running);
        if (redetectButton != null) {
            redetectButton.setEnabled(running);
        }
    }

    private void setStatus(final String text) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                statusView.setText(text);
            }
        });
    }

    private void log(final String text) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                String old = logView.getText().toString();
                String next = text + "\n" + old;
                if (next.length() > 4000) {
                    next = next.substring(0, 4000);
                }
                logView.setText(next);
            }
        });
    }

    private double relYaw() {
        return wrap180(yawDeg - yawRef);
    }

    private double relPitch() {
        return pitchDeg - pitchRef;
    }

    // Pose extrapolated forward by the prediction window using the
    // latest gyro rates, compensating capture+display latency so the
    // floating screen appears where the head will be at photon time.
    private double predictedRelYaw() {
        return relYaw() + yawRateDps * predictMs / 1000.0;
    }

    private double predictedRelPitch() {
        return relPitch() + pitchRateDps * predictMs / 1000.0;
    }

    private static String qualityName(int quality) {
        return quality == 0 ? "原生" : (quality == 1 ? "1080p" : "720p");
    }

    private String renderPathName() {
        if (glFailed) {
            return "Canvas（GL 失敗，v6 路徑）";
        }
        return glReady ? "GPU" : "GPU（初始化中）";
    }

    // Called by whichever view renders the glasses frame (GL renderer
    // thread or Canvas presentation on the UI thread).
    private void noteRenderFrame() {
        long nowMs = System.currentTimeMillis();
        renderFpsWindowCount++;
        if (renderFpsWindowStartMs == 0) {
            renderFpsWindowStartMs = nowMs;
        } else if (nowMs - renderFpsWindowStartMs >= 1000) {
            renderFps = (int) (renderFpsWindowCount * 1000L
                    / (nowMs - renderFpsWindowStartMs));
            renderFpsWindowStartMs = nowMs;
            renderFpsWindowCount = 0;
        }
    }

    private void updateStats() {
        if (statsView == null) {
            return;
        }
        String displayInfo;
        if (presentation != null) {
            displayInfo = "眼鏡畫面：已顯示 (display id=" + presentationDisplayId + ")";
        } else {
            Display d = findPresentationDisplay();
            displayInfo = d != null
                    ? "眼鏡畫面：尚未顯示（找到 presentation display id=" + d.getDisplayId() + "）"
                    : "眼鏡畫面：找不到 presentation display（先關 DeX、確認眼鏡已接上）";
        }
        if (wizardView != null) {
            wizardView.setText(wizardActive ? wizardPrompt
                    : (calibrating ? "校準中：請保持眼鏡靜止，不要轉頭…" : ""));
        }
        statsView.setText(String.format(Locale.US,
                "狀態：%s  校準：%s%s\n"
                + "軸向：yaw=%s(%+d)  pitch=%s(%+d)  roll=%s(%+d)%s\n"
                + "bias dps  gx %.3f  gy %.3f  gz %.3f\n"
                + "校準品質：%s\n"
                + "相對朝向 yaw %.1f°  pitch %.1f°  roll %.1f°（pitchRef %.1f°）\n"
                + "陀螺 dps  gx %.2f  gy %.2f  gz %.2f\n"
                + "加速度 m/s²  ax %.2f  ay %.2f  az %.2f  |a| %.2f\n"
                + "磁力計  %.0f / %.0f / %.0f（僅顯示，不修正 yaw）\n"
                + "封包 %d  速率 %d/s  無效 %d  錯誤/timeout %d\n"
                + "擷取：%s\n%s",
                running ? "讀取中" : "未連接",
                calibrating ? "校準中(靜止)" : (calibrated ? "完成" : "未校準"),
                wizardActive ? "  軸向偵測中" : "",
                axisName(yawAxis), yawSign, axisName(pitchAxis), pitchSign,
                axisName(rollAxis), rollSign,
                axesDetected ? "（精靈偵測，已保存）" : "（已驗證預設，已保存）",
                biasX, biasY, biasZ,
                calQuality,
                relYaw(), relPitch(), rollDeg - rollRef, pitchRef,
                rawGx, rawGy, rawGz,
                rawAx, rawAy, rawAz,
                Math.sqrt(rawAx * rawAx + rawAy * rawAy + rawAz * rawAz),
                rawMx, rawMy, rawMz,
                packetCount, packetRate, invalidCount, errorCount,
                captureActive ? ("擷取中 " + captureSrcW + "x" + captureSrcH
                        + "（" + qualityName(captureQuality) + "）擷取約 "
                        + captureFps + " fps，渲染約 " + renderFps
                        + " fps，路徑 " + renderPathName()
                        + "，預測 " + predictMs + " ms，畫面大小 "
                        + Math.round(screenScale * 100) + "%")
                        : (captureStarting ? "啟動中…"
                        : "未擷取（眼鏡顯示測試框），渲染路徑 "
                        + renderPathName() + "，渲染約 " + renderFps
                        + " fps，畫面大小 " + Math.round(screenScale * 100) + "%"),
                displayInfo));
        if (captureButton != null) {
            captureButton.setText(captureActive || captureStarting
                    ? "停止擷取" : "開始擷取手機畫面");
        }
        if (captureStatusView != null) {
            captureStatusView.setText(captureActive
                    ? "擷取狀態：擷取中（" + renderPathName() + "，"
                    + captureSrcW + "x" + captureSrcH + "，擷取約 "
                    + captureFps + " fps／渲染約 " + renderFps
                    + " fps；切到其他 App，畫面懸浮在眼鏡前方；"
                    + "受保護影片可能黑屏）"
                    : captureStarting ? "擷取狀態：啟動中…"
                    : "擷取狀態：未擷取（眼鏡顯示測試框）");
        }
    }

    // ================= connect / start / stop =================

    private void onStartPressed() {
        if (running) {
            return;
        }
        UsbDevice dev = findM1();
        if (dev == null) {
            setStatus("找不到 AirVision M1（VID 0B05 / PID 1B3C）。"
                    + "請確認眼鏡已接上、線材支援資料傳輸，並先關閉 DeX。");
            log("掃描不到 M1。USB 裝置數="
                    + (usbManager != null ? usbManager.getDeviceList().size() : -1));
            return;
        }
        device = dev;
        if (usbManager.hasPermission(dev)) {
            connectAndStart(dev);
        } else {
            setStatus("請求 USB 權限中，請在系統對話框按允許…");
            Intent intent = new Intent(ACTION_USB_PERMISSION);
            intent.setPackage(getPackageName());
            PendingIntent pi = PendingIntent.getBroadcast(
                    this, 0, intent, PendingIntent.FLAG_MUTABLE);
            usbManager.requestPermission(dev, pi);
        }
    }

    private UsbDevice findM1() {
        if (usbManager == null) {
            return null;
        }
        UsbDevice fallback = null;
        for (UsbDevice dev : usbManager.getDeviceList().values()) {
            if (dev.getVendorId() == ASUS_VID && dev.getProductId() == M1_PID) {
                return dev;
            }
            if (dev.getVendorId() == ASUS_VID && fallback == null) {
                fallback = dev;
            }
        }
        return fallback;
    }

    private synchronized void connectAndStart(UsbDevice dev) {
        if (running) {
            return;
        }
        device = dev;
        UsbInterface foundIface = null;
        UsbEndpoint foundEp = null;
        for (int i = 0; i < dev.getInterfaceCount(); i++) {
            UsbInterface iface = dev.getInterface(i);
            if (iface.getId() != 0) {
                continue; // only interface 0; never claim touchpad (3)
            }
            for (int e = 0; e < iface.getEndpointCount(); e++) {
                UsbEndpoint ep = iface.getEndpoint(e);
                if (ep.getDirection() == UsbConstants.USB_DIR_IN
                        && (ep.getAddress() == 0x82 || foundEp == null)) {
                    foundIface = iface;
                    foundEp = ep;
                }
            }
        }
        if (foundIface == null || foundEp == null) {
            setStatus("找到眼鏡，但找不到 interface 0 的 IN endpoint。請拔插眼鏡後重試。");
            log("interface 0 / IN endpoint 不存在，interfaceCount=" + dev.getInterfaceCount());
            return;
        }

        UsbDeviceConnection conn = usbManager.openDevice(dev);
        if (conn == null) {
            setStatus("openDevice 失敗。請拔插眼鏡、關閉 DeX 後重試。");
            log("openDevice 回傳 null");
            return;
        }
        boolean claimed;
        try {
            claimed = conn.claimInterface(foundIface, true); // force, as verified in v2
        } catch (Exception ex) {
            claimed = false;
            log("claimInterface 例外：" + ex);
        }
        log("force claim interface 0 = " + claimed
                + "，endpoint=0x" + Integer.toHexString(foundEp.getAddress()));
        if (!claimed) {
            try {
                conn.close();
            } catch (Exception ignored) {
            }
            setStatus("claim interface 0 失敗。請拔插眼鏡後重試；若持續失敗請回報紀錄內容。");
            return;
        }

        connection = conn;
        iface0 = foundIface;
        epIn = foundEp;
        packetCount = 0;
        invalidCount = 0;
        errorCount = 0;
        packetRate = 0;
        calibrated = false;
        calAttempts = 0;
        // Keep verified/saved axis mapping; wizard only on demand.
        wizardActive = false;
        wizardPrompt = "";
        pendingWizardAfterCalibration = false;
        calibrationRequested = true;
        running = true;

        readerThread = new Thread(new Runnable() {
            @Override
            public void run() {
                readerLoop();
            }
        }, "airvision-reader");
        readerThread.start();

        ui.post(new Runnable() {
            @Override
            public void run() {
                updateButtons();
            }
        });
        setStatus("已連接，校準中：請保持眼鏡靜止（不要轉頭）2 秒…");
        tryShowPresentation();
    }

    private synchronized void stopAll(String statusText) {
        if (captureActive || captureStarting) {
            stopCapture("停止連接");
        }
        boolean wasRunning = running;
        running = false;
        calibrating = false;
        wizardActive = false;
        wizardPrompt = "";
        yawRateDps = 0;
        pitchRateDps = 0;
        Thread t = readerThread;
        readerThread = null;
        if (t != null && t != Thread.currentThread()) {
            try {
                t.join(600);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        if (connection != null) {
            try {
                if (iface0 != null) {
                    connection.releaseInterface(iface0);
                }
            } catch (Exception ignored) {
            }
            try {
                connection.close();
            } catch (Exception ignored) {
            }
        }
        connection = null;
        iface0 = null;
        epIn = null;
        packetRate = 0;
        dismissPresentation();
        if (statusText != null) {
            setStatus(statusText);
        }
        if (wasRunning) {
            log("已停止讀取並釋放 interface 0");
        }
        ui.post(new Runnable() {
            @Override
            public void run() {
                updateButtons();
            }
        });
    }

    private void recenter() {
        yawRef = yawDeg;
        pitchRef = pitchDeg;
        rollRef = rollDeg;
        refAx = rawAx;
        refAy = rawAy;
        refAz = rawAz;
        hasRefGravity = true;
        log(String.format(Locale.US,
                "重新置中 yawRef=%.1f pitchRef=%.1f rollRef=%.1f refAccel=%.2f/%.2f/%.2f",
                yawRef, pitchRef, rollRef, refAx, refAy, refAz));
        setStatus("已重新置中。慢慢轉頭，觀察畫面是否反向移動、像固定在空間中。");
    }

    private static String axisName(int axis) {
        return axis == 0 ? "gx" : (axis == 1 ? "gy" : "gz");
    }

    // ================= reader / fusion =================

    private void readerLoop() {
        byte[] buf = new byte[64];
        long lastNanos = 0;
        long rateWindowStart = System.nanoTime();
        long rateWindowCount = 0;

        while (running) {
            UsbDeviceConnection conn = connection;
            UsbEndpoint ep = epIn;
            if (conn == null || ep == null) {
                break;
            }
            int len;
            try {
                len = conn.bulkTransfer(ep, buf, buf.length, 50);
            } catch (Exception ex) {
                errorCount++;
                sleepQuietly(20);
                continue;
            }
            if (len < 0) {
                errorCount++;
                sleepQuietly(5); // avoid busy loop if device vanished
                continue;
            }
            if (len < 48 || (buf[8] & 0xFF) != 0x02) {
                invalidCount++;
                continue;
            }

            long now = System.nanoTime();
            packetCount++;
            rateWindowCount++;
            if (now - rateWindowStart >= 1000000000L) {
                packetRate = (int) (rateWindowCount * 1000000000L
                        / (now - rateWindowStart));
                rateWindowStart = now;
                rateWindowCount = 0;
            }

            ByteBuffer bb = ByteBuffer.wrap(buf, 0, len).order(ByteOrder.LITTLE_ENDIAN);
            double gx = bb.getFloat(12) / 1000.0; // mdps -> dps
            double gy = bb.getFloat(16) / 1000.0;
            double gz = bb.getFloat(20) / 1000.0;
            double ax = bb.getFloat(24);
            double ay = bb.getFloat(28);
            double az = bb.getFloat(32);
            rawAx = (float) ax;
            rawAy = (float) ay;
            rawAz = (float) az;
            if (len >= 48) {
                rawMx = bb.getFloat(36);
                rawMy = bb.getFloat(40);
                rawMz = bb.getFloat(44);
            }

            double dt = lastNanos == 0 ? 0.001 : (now - lastNanos) / 1e9;
            lastNanos = now;
            if (dt < 0.0002) {
                dt = 0.0002;
            } else if (dt > 0.05) {
                dt = 0.05;
            }

            // --- calibration state (with quality gate) ---
            if (calibrationRequested) {
                calibrationRequested = false;
                calibrating = true;
                calibrated = false;
                wizardActive = false;
                wizardPrompt = "";
                resetCalibrationAccumulators();
                calStartNanos = now;
                log("校準開始（靜止 2 秒，第 " + (calAttempts + 1) + " 次嘗試）");
                setStatus("校準中：請保持眼鏡靜止，不要轉頭…");
            }
            if (calibrating) {
                calSumX += gx;
                calSumY += gy;
                calSumZ += gz;
                calSqX += gx * gx;
                calSqY += gy * gy;
                calSqZ += gz * gz;
                calAbsX += Math.abs(gx);
                calAbsY += Math.abs(gy);
                calAbsZ += Math.abs(gz);
                calCount++;
                rawGx = (float) gx;
                rawGy = (float) gy;
                rawGz = (float) gz;
                if (now - calStartNanos >= CALIBRATION_MS * 1000000L && calCount > 50) {
                    double[] mean = {calSumX / calCount, calSumY / calCount,
                            calSumZ / calCount};
                    double[] sd = new double[3];
                    double[] meanAbs = {calAbsX / calCount, calAbsY / calCount,
                            calAbsZ / calCount};
                    double[] sq = {calSqX, calSqY, calSqZ};
                    boolean qualityOk = true;
                    for (int i = 0; i < 3; i++) {
                        double var = sq[i] / calCount - mean[i] * mean[i];
                        sd[i] = Math.sqrt(Math.max(0, var));
                        if (Math.abs(mean[i]) > CAL_MAX_MEAN
                                || meanAbs[i] > CAL_MAX_MEAN_ABS
                                || sd[i] > CAL_MAX_SD) {
                            qualityOk = false;
                        }
                    }
                    calQuality = String.format(Locale.US,
                            "mean %.2f/%.2f/%.2f  mean|g| %.2f/%.2f/%.2f  "
                            + "sd %.2f/%.2f/%.2f dps（門檻 mean/mean|g|≤%.0f, sd≤%.0f）",
                            mean[0], mean[1], mean[2],
                            meanAbs[0], meanAbs[1], meanAbs[2],
                            sd[0], sd[1], sd[2],
                            CAL_MAX_MEAN, CAL_MAX_SD);
                    if (!qualityOk) {
                        // Discard this attempt entirely; never store a
                        // bias measured while the glasses were moving.
                        calAttempts++;
                        log(String.format(Locale.US,
                                "校準失敗（第 %d 次）：眼鏡有在動，bias 未儲存。"
                                + "mean gx=%.2f gy=%.2f gz=%.2f，sd %.2f/%.2f/%.2f。"
                                + "自動重試，請保持靜止…",
                                calAttempts, mean[0], mean[1], mean[2],
                                sd[0], sd[1], sd[2]));
                        setStatus("校準失敗：眼鏡有在動，請保持靜止，自動重試中（第 "
                                + (calAttempts + 1) + " 次）…");
                        resetCalibrationAccumulators();
                        calStartNanos = now;
                    } else {
                        biasX = mean[0];
                        biasY = mean[1];
                        biasZ = mean[2];
                        calibrating = false;
                        calibrated = true;
                        log(String.format(Locale.US,
                                "校準完成 samples=%d bias dps gx=%.3f gy=%.3f gz=%.3f；%s",
                                calCount, biasX, biasY, biasZ, calQuality));
                        if (pendingWizardAfterCalibration) {
                            pendingWizardAfterCalibration = false;
                            startWizard(now);
                        } else {
                            yawDeg = 0;
                            pitchDeg = 0;
                            rollDeg = 0;
                            yawRef = 0;
                            pitchRef = 0;
                            rollRef = 0;
                            refAx = ax;
                            refAy = ay;
                            refAz = az;
                            hasRefGravity = true;
                            setStatus("校準完成，已置中。慢慢左右轉頭、上下點頭，"
                                    + "觀察畫面是否反向移動。");
                        }
                    }
                }
                continue;
            }

            double cgx = gx - biasX;
            double cgy = gy - biasY;
            double cgz = gz - biasZ;
            rawGx = (float) cgx;
            rawGy = (float) cgy;
            rawGz = (float) cgz;

            // --- axis detection wizard (translation frozen) ---
            if (wizardRequested && calibrated && !wizardActive) {
                wizardRequested = false;
                startWizard(now);
            }
            if (wizardActive) {
                yawRateDps = 0;
                pitchRateDps = 0;
                handleWizard(now, dt, cgx, cgy, cgz, ax, ay, az);
                continue;
            }
            if (!calibrated) {
                yawRateDps = 0;
                pitchRateDps = 0;
                continue;
            }

            double[] g = {cgx, cgy, cgz};
            double yawRate = yawSign * g[yawAxis];     // + = turn right
            double pitchRate = pitchSign * g[pitchAxis]; // + = pitch up
            double rollRate = rollSign * g[rollAxis];  // + = tilt right
            if (invertX) {
                yawRate = -yawRate;
            }
            if (invertY) {
                pitchRate = -pitchRate;
            }
            // Smoothed rates for render-time pose prediction
            // (~20 ms time constant tames 1 kHz gyro noise).
            double rateAlpha = 1.0 - Math.exp(-dt / 0.020);
            yawRateDps += (yawRate - yawRateDps) * rateAlpha;
            pitchRateDps += (pitchRate - pitchRateDps) * rateAlpha;

            yawDeg += yawRate * dt;
            pitchDeg += pitchRate * dt;
            rollDeg += rollRate * dt;

            // Complementary correction of pitch/roll from accelerometer,
            // referenced to gravity captured at recenter so level gaze
            // is pitch ~ 0. Yaw is gyro-only (indoor magnetometer is
            // unreliable). accAngle derivative equals +g_axis, so the
            // effective sign makes the target consistent with the rate.
            double aMag = Math.sqrt(ax * ax + ay * ay + az * az);
            if (accelCorrection && hasRefGravity && aMag > 8.5 && aMag < 11.0) {
                double k = dt / (0.8 + dt); // ~0.8s time constant
                int effPitchSign = pitchSign * (invertY ? -1 : 1);
                double pitchAccRel = wrap180(effPitchSign
                        * (accAngle(pitchAxis, ax, ay, az)
                        - accAngle(pitchAxis, refAx, refAy, refAz)));
                pitchDeg += k * wrap180((pitchRef + pitchAccRel) - pitchDeg);
                double rollAccRel = wrap180(rollSign
                        * (accAngle(rollAxis, ax, ay, az)
                        - accAngle(rollAxis, refAx, refAy, refAz)));
                rollDeg += k * wrap180((rollRef + rollAccRel) - rollDeg);
            }
        }
        packetRate = 0;
    }

    /**
     * Gravity tilt angle (deg) for rotation about the given gyro axis,
     * cyclic atan2(a_j, a_k). Its time derivative equals +g_axis, which
     * keeps accel correction consistent for any detected axis/sign.
     */
    private static double accAngle(int axis, double ax, double ay, double az) {
        double rad;
        if (axis == 0) {
            rad = Math.atan2(ay, az);
        } else if (axis == 1) {
            rad = Math.atan2(az, ax);
        } else {
            rad = Math.atan2(ax, ay);
        }
        return Math.toDegrees(rad);
    }

    private void resetCalibrationAccumulators() {
        calSumX = calSumY = calSumZ = 0;
        calSqX = calSqY = calSqZ = 0;
        calAbsX = calAbsY = calAbsZ = 0;
        calCount = 0;
    }

    // ================= axis detection wizard =================

    private void startWizard(long now) {
        wizardActive = true;
        wizardStage = WIZ_PREP_YAW;
        wizardStageStartNanos = now;
        wizardLastCountdown = -1;
        wizardPrompt = "準備：看正前方。下一步向右轉頭…";
        setStatus("軸向偵測：看正前方準備，下一步向右轉頭。");
        log("軸向偵測精靈開始（向右轉頭 → 低頭）");
    }

    private void beginWizardSegment(int stage, long now, String prompt) {
        wizardStage = stage;
        wizardStageStartNanos = now;
        wizardLastCountdown = -1;
        wizCount = 0;
        for (int i = 0; i < 3; i++) {
            wizSumSq[i] = 0;
            wizCum[i] = 0;
            wizCumExtreme[i] = 0;
        }
        wizardPrompt = prompt;
        setStatus(prompt);
    }

    private void collectWizardSample(double dt, double cgx, double cgy, double cgz) {
        double[] g = {cgx, cgy, cgz};
        for (int i = 0; i < 3; i++) {
            wizSumSq[i] += g[i] * g[i];
            wizCum[i] += g[i] * dt;
            if (Math.abs(wizCum[i]) > Math.abs(wizCumExtreme[i])) {
                wizCumExtreme[i] = wizCum[i];
            }
        }
        wizCount++;
    }

    private void saveWizardSegment(double[] rmsOut, double[] extremeOut) {
        for (int i = 0; i < 3; i++) {
            rmsOut[i] = wizCount > 0 ? Math.sqrt(wizSumSq[i] / wizCount) : 0;
            extremeOut[i] = wizCumExtreme[i];
        }
    }

    private void updateWizardCountdown(String base, long elapsedMs, long totalMs) {
        long remainMs = Math.max(0, totalMs - elapsedMs);
        int sec = (int) Math.ceil(remainMs / 1000.0);
        if (sec != wizardLastCountdown) {
            wizardLastCountdown = sec;
            wizardPrompt = base + "（" + sec + "）";
        }
    }

    private void handleWizard(long now, double dt,
                              double cgx, double cgy, double cgz,
                              double ax, double ay, double az) {
        long elapsedMs = (now - wizardStageStartNanos) / 1000000L;
        switch (wizardStage) {
            case WIZ_PREP_YAW:
                updateWizardCountdown("準備：看正前方，下一步向右轉頭",
                        elapsedMs, WIZ_PREP_MS);
                if (elapsedMs >= WIZ_PREP_MS) {
                    beginWizardSegment(WIZ_YAW, now,
                            "① 向右轉頭約30°，再轉回正前方");
                }
                break;
            case WIZ_YAW:
                collectWizardSample(dt, cgx, cgy, cgz);
                updateWizardCountdown("① 向右轉頭約30°，再轉回正前方",
                        elapsedMs, WIZ_SEGMENT_MS);
                if (elapsedMs >= WIZ_SEGMENT_MS) {
                    saveWizardSegment(yawSegRms, yawSegExtreme);
                    log(String.format(Locale.US,
                            "偵測段落[向右轉頭] RMS dps gx=%.1f gy=%.1f gz=%.1f；"
                            + "積分極值 deg gx=%.1f gy=%.1f gz=%.1f",
                            yawSegRms[0], yawSegRms[1], yawSegRms[2],
                            yawSegExtreme[0], yawSegExtreme[1], yawSegExtreme[2]));
                    wizardStage = WIZ_PREP_PITCH;
                    wizardStageStartNanos = now;
                    wizardLastCountdown = -1;
                    wizardPrompt = "準備：看正前方，下一步低頭…";
                    setStatus(wizardPrompt);
                }
                break;
            case WIZ_PREP_PITCH:
                updateWizardCountdown("準備：看正前方，下一步低頭",
                        elapsedMs, WIZ_PREP_MS);
                if (elapsedMs >= WIZ_PREP_MS) {
                    beginWizardSegment(WIZ_PITCH, now,
                            "② 低頭看下方，再抬頭回正前方");
                }
                break;
            case WIZ_PITCH:
                collectWizardSample(dt, cgx, cgy, cgz);
                updateWizardCountdown("② 低頭看下方，再抬頭回正前方",
                        elapsedMs, WIZ_SEGMENT_MS);
                if (elapsedMs >= WIZ_SEGMENT_MS) {
                    saveWizardSegment(pitchSegRms, pitchSegExtreme);
                    log(String.format(Locale.US,
                            "偵測段落[低頭] RMS dps gx=%.1f gy=%.1f gz=%.1f；"
                            + "積分極值 deg gx=%.1f gy=%.1f gz=%.1f",
                            pitchSegRms[0], pitchSegRms[1], pitchSegRms[2],
                            pitchSegExtreme[0], pitchSegExtreme[1],
                            pitchSegExtreme[2]));
                    wizardStage = WIZ_CENTER;
                    wizardStageStartNanos = now;
                    wizardLastCountdown = -1;
                    centerSumAx = centerSumAy = centerSumAz = 0;
                    centerCount = 0;
                    wizardPrompt = "看正前方，保持不動（校正中心）";
                    setStatus(wizardPrompt);
                }
                break;
            case WIZ_CENTER:
                centerSumAx += ax;
                centerSumAy += ay;
                centerSumAz += az;
                centerCount++;
                updateWizardCountdown("看正前方，保持不動（校正中心）",
                        elapsedMs, WIZ_CENTER_MS);
                if (elapsedMs >= WIZ_CENTER_MS) {
                    finishWizard();
                }
                break;
            default:
                wizardActive = false;
                wizardPrompt = "";
                break;
        }
    }

    private void finishWizard() {
        // Joint assignment: ordered pair (yawAxis != pitchAxis) that
        // maximises normalised RMS share in the two guided segments.
        double yawSum = yawSegRms[0] + yawSegRms[1] + yawSegRms[2];
        double pitchSum = pitchSegRms[0] + pitchSegRms[1] + pitchSegRms[2];
        int bestYaw = yawAxis;
        int bestPitch = pitchAxis;
        double bestScore = -1;
        for (int y = 0; y < 3; y++) {
            for (int pp = 0; pp < 3; pp++) {
                if (y == pp) {
                    continue;
                }
                double score = (yawSum > 0 ? yawSegRms[y] / yawSum : 0)
                        + (pitchSum > 0 ? pitchSegRms[pp] / pitchSum : 0);
                if (score > bestScore) {
                    bestScore = score;
                    bestYaw = y;
                    bestPitch = pp;
                }
            }
        }
        boolean weak = yawSegRms[bestYaw] < 4.0 || pitchSegRms[bestPitch] < 4.0;
        if (weak) {
            log(String.format(Locale.US,
                    "軸向偵測訊號太弱（yaw RMS %.1f、pitch RMS %.1f dps），"
                    + "保留原軸向 yaw=%s pitch=%s。可按「重新偵測軸向」再試，"
                    + "動作幅度大一點。",
                    yawSegRms[bestYaw], pitchSegRms[bestPitch],
                    axisName(yawAxis), axisName(pitchAxis)));
            setStatus("軸向偵測動作太小，保留原軸向。看正前方已置中；"
                    + "可按「重新偵測軸向」再試，轉頭幅度大一點。");
        } else {
            yawAxis = bestYaw;
            pitchAxis = bestPitch;
            rollAxis = 3 - yawAxis - pitchAxis;
            // Directed motion gives signs: turned right first =>
            // yawRate positive first; looked down first => pitchRate
            // negative first. Invert switches remain manual override.
            if (Math.abs(yawSegExtreme[yawAxis]) >= 3.0) {
                yawSign = yawSegExtreme[yawAxis] >= 0 ? 1 : -1;
            }
            if (Math.abs(pitchSegExtreme[pitchAxis]) >= 3.0) {
                pitchSign = pitchSegExtreme[pitchAxis] >= 0 ? -1 : 1;
            }
            // Roll sign from right-handed frame: (pitch,roll,yaw)
            // direction vectors (left, forward, down) satisfy
            // left x forward = down.
            int[] perm = {pitchAxis, rollAxis, yawAxis};
            int inversions = 0;
            for (int i = 0; i < 3; i++) {
                for (int j = i + 1; j < 3; j++) {
                    if (perm[i] > perm[j]) {
                        inversions++;
                    }
                }
            }
            int parity = (inversions % 2 == 0) ? 1 : -1;
            rollSign = yawSign * pitchSign * parity;
            axesDetected = true;
            saveSettings();
            log(String.format(Locale.US,
                    "軸向偵測完成：yaw=%s(%+d) pitch=%s(%+d) roll=%s(%+d)"
                    + "（yaw RMS %.1f、pitch RMS %.1f dps）",
                    axisName(yawAxis), yawSign,
                    axisName(pitchAxis), pitchSign,
                    axisName(rollAxis), rollSign,
                    yawSegRms[yawAxis], pitchSegRms[pitchAxis]));
            setStatus(String.format(Locale.US,
                    "軸向偵測完成：yaw=%s、pitch=%s，已置中。"
                    + "慢慢轉頭看畫面是否反向移動；方向相反就開反轉開關。",
                    axisName(yawAxis), axisName(pitchAxis)));
        }
        if (centerCount > 0) {
            refAx = centerSumAx / centerCount;
            refAy = centerSumAy / centerCount;
            refAz = centerSumAz / centerCount;
            hasRefGravity = true;
        }
        yawDeg = 0;
        pitchDeg = 0;
        rollDeg = 0;
        yawRef = 0;
        pitchRef = 0;
        rollRef = 0;
        wizardActive = false;
        wizardPrompt = "";
        wizardStage = 0;
    }

    private static double wrap180(double deg) {
        double d = deg % 360.0;
        if (d > 180.0) {
            d -= 360.0;
        } else if (d < -180.0) {
            d += 360.0;
        }
        return d;
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }


    // ================= screen capture (MediaProjection) =================

    private final MediaProjection.Callback projectionCallback =
            new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    // System or user stopped the projection (e.g. from
                    // the status-bar recording chip). Token is dead;
                    // next start needs fresh consent.
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            if (captureActive || captureStarting) {
                                log("系統已停止螢幕擷取（授權失效，下次需重新同意）");
                                stopCaptureInternal("系統停止", false);
                            }
                        }
                    });
                }

                @Override
                public void onCapturedContentResize(final int width, final int height) {
                    // Fold unfold / rotation changed the captured size.
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            handleCaptureResize(width, height);
                        }
                    });
                }

                @Override
                public void onCapturedContentVisibilityChanged(boolean isVisible) {
                    log("擷取內容可見性變化：visible=" + isVisible);
                }
            };

    private final ImageReader.OnImageAvailableListener imageListener =
            new ImageReader.OnImageAvailableListener() {
                @Override
                public void onImageAvailable(ImageReader reader) {
                    Image image = null;
                    try {
                        image = reader.acquireLatestImage();
                        if (image == null) {
                            return;
                        }
                        long nowMs = System.currentTimeMillis();
                        if (nowMs - lastFrameMs < CAPTURE_MIN_FRAME_MS) {
                            return; // throttle to ~30 fps, drop frame
                        }
                        lastFrameMs = nowMs;
                        Image.Plane plane = image.getPlanes()[0];
                        ByteBuffer buffer = plane.getBuffer();
                        int pixelStride = plane.getPixelStride();
                        int rowStride = plane.getRowStride();
                        int w = image.getWidth();
                        int h = image.getHeight();
                        int paddedW = rowStride / pixelStride;
                        synchronized (bitmapLock) {
                            if (captureBitmap == null
                                    || captureBitmap.getWidth() != paddedW
                                    || captureBitmap.getHeight() != h) {
                                if (captureBitmap != null) {
                                    captureBitmap.recycle();
                                }
                                captureBitmap = Bitmap.createBitmap(
                                        paddedW, h, Bitmap.Config.ARGB_8888);
                            }
                            buffer.rewind();
                            try {
                                captureBitmap.copyPixelsFromBuffer(buffer);
                            } catch (Exception ex) {
                                // Last row may be short in the plane
                                // buffer; copy row by row into a padded
                                // staging buffer and retry.
                                ByteBuffer staging = ByteBuffer.allocateDirect(
                                        rowStride * h);
                                for (int y = 0; y < h; y++) {
                                    ByteBuffer row = buffer.duplicate();
                                    row.position(y * rowStride);
                                    row.limit(y * rowStride + w * pixelStride);
                                    staging.position(y * rowStride);
                                    staging.put(row);
                                }
                                staging.rewind();
                                captureBitmap.copyPixelsFromBuffer(staging);
                            }
                            captureSrcW = w;
                            captureSrcH = h;
                            hasCaptureFrame = true;
                        }
                        fpsWindowCount++;
                        if (fpsWindowStartMs == 0) {
                            fpsWindowStartMs = nowMs;
                        } else if (nowMs - fpsWindowStartMs >= 1000) {
                            captureFps = (int) (fpsWindowCount * 1000L
                                    / (nowMs - fpsWindowStartMs));
                            fpsWindowStartMs = nowMs;
                            fpsWindowCount = 0;
                        }
                    } catch (Exception ex) {
                        log("擷取幀處理失敗：" + ex);
                    } finally {
                        if (image != null) {
                            image.close();
                        }
                    }
                }
            };

    private void requestCapture() {
        if (projectionManager == null) {
            setStatus("此裝置不支援 MediaProjection 擷取。");
            return;
        }
        captureStarting = true;
        Intent intent;
        if (Build.VERSION.SDK_INT >= 34) {
            // Capture only the default (phone) display, never the
            // glasses Presentation on the external display.
            intent = projectionManager.createScreenCaptureIntent(
                    MediaProjectionConfig.createConfigForDefaultDisplay());
        } else {
            intent = projectionManager.createScreenCaptureIntent();
        }
        log("請求螢幕擷取授權（每次開始擷取都要同意，授權為單次使用）");
        startActivityForResult(intent, REQ_CAPTURE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_CAPTURE) {
            return;
        }
        if (resultCode != RESULT_OK || data == null) {
            captureStarting = false;
            setStatus("螢幕擷取授權被拒絕。眼鏡維持測試框畫面；"
                    + "要懸浮顯示手機畫面請再按「開始擷取手機畫面」並同意。");
            log("擷取授權被拒絕 resultCode=" + resultCode);
            return;
        }
        pendingResultCode = resultCode;
        pendingResultData = data;
        // Android 14+: mediaProjection foreground service must be
        // running before createVirtualDisplay(). The service calls
        // back once startForeground() completed.
        CaptureService.onStarted = new Runnable() {
            @Override
            public void run() {
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        beginProjection();
                    }
                });
            }
        };
        try {
            Intent svc = new Intent(this, CaptureService.class);
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(svc);
            } else {
                startService(svc);
            }
        } catch (Exception ex) {
            captureStarting = false;
            pendingResultData = null;
            log("啟動擷取前景服務失敗：" + ex);
            setStatus("啟動擷取服務失敗：" + ex.getMessage());
            return;
        }
        // Fallback in case the service callback is missed.
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (captureStarting && pendingResultData != null
                        && CaptureService.running) {
                    beginProjection();
                }
            }
        }, 1500);
    }

    private synchronized void beginProjection() {
        if (pendingResultData == null || captureActive) {
            return;
        }
        int resultCode = pendingResultCode;
        Intent data = pendingResultData;
        pendingResultData = null; // consent token is single-use
        try {
            mediaProjection = projectionManager.getMediaProjection(resultCode, data);
            // Required before createVirtualDisplay() on Android 14+.
            mediaProjection.registerCallback(projectionCallback, ui);
            contentW = phoneDisplayWidth();
            contentH = phoneDisplayHeight();
            int[] size = scaledCaptureSize(contentW, contentH);
            captureSrcW = size[0];
            captureSrcH = size[1];
            captureUsesGpu = !glFailed;
            Surface surface;
            if (captureUsesGpu) {
                // GPU path: VirtualDisplay writes straight into the
                // SurfaceTexture the GL renderer samples. No
                // ImageReader, no Bitmap, no CPU copy, no fps cap.
                ensureCaptureThread();
                SurfaceTexture st = ensureCaptureSurfaceTexture(size[0], size[1]);
                surface = captureSurface;
                if (st == null || surface == null) {
                    throw new IllegalStateException("SurfaceTexture 建立失敗");
                }
            } else {
                // Canvas fallback (GL unavailable): v6 ImageReader path.
                imageReader = createImageReader(size[0], size[1]);
                surface = imageReader.getSurface();
            }
            // Set state before createVirtualDisplay: the first frame
            // can arrive immediately, and resetting the flags after
            // would lose it (static phone screen may produce no
            // further frames).
            captureActive = true;
            captureStarting = false;
            hasCaptureFrame = false;
            frameDirty = false;
            captureFps = 0;
            fpsWindowStartMs = 0;
            fpsWindowCount = 0;
            if (captureUsesGpu && glView != null) {
                glView.attachCaptureTexture();
            }
            virtualDisplay = mediaProjection.createVirtualDisplay(
                    "AirVisionCapture", size[0], size[1],
                    getResources().getDisplayMetrics().densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    surface, null, ui);
            if (captureUsesGpu && glView != null) {
                glView.requestRender();
            }
            log("螢幕擷取開始：" + size[0] + "x" + size[1]
                    + "（畫質 " + qualityName(captureQuality) + "，路徑 "
                    + (captureUsesGpu ? "GPU 直通，不限 fps"
                            : "Canvas fallback，約 30 fps") + "）");
            setStatus("擷取中：切到其他 App，手機畫面會懸浮在眼鏡前方。"
                    + "看正前方按「重新置中」校正中心。");
            if (presentation == null) {
                tryShowPresentation();
            }
        } catch (Exception ex) {
            log("開始擷取失敗：" + ex);
            setStatus("開始擷取失敗：" + ex.getMessage()
                    + "。請重新按「開始擷取手機畫面」授權。");
            stopCaptureInternal("開始失敗", true);
        }
    }

    private void ensureCaptureThread() {
        if (captureThread == null) {
            captureThread = new HandlerThread("airvision-capture");
            captureThread.start();
            captureHandler = new Handler(captureThread.getLooper());
        }
    }

    private ImageReader createImageReader(int w, int h) {
        ensureCaptureThread();
        ImageReader reader = ImageReader.newInstance(
                w, h, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(imageListener, captureHandler);
        return reader;
    }

    // Creates (or reuses) the capture SurfaceTexture. Created with a
    // dummy texture name and detached immediately; the GL renderer
    // attaches it to a real OES texture in its own context. Kept
    // across capture sessions to avoid attach/release races; only
    // released on destroy or when falling back to Canvas.
    private SurfaceTexture ensureCaptureSurfaceTexture(int w, int h) {
        if (captureSurfaceTexture == null) {
            SurfaceTexture st = new SurfaceTexture(0);
            try {
                st.detachFromGLContext();
            } catch (Exception ignored) {
            }
            captureSurfaceTexture = st;
            captureSurface = new Surface(st);
            surfaceTextureAttached = false;
        }
        // Rebind every session: the capture thread is recreated after
        // each stop, so the listener handler must be refreshed.
        ensureCaptureThread();
        captureSurfaceTexture.setOnFrameAvailableListener(
                frameAvailableListener, captureHandler);
        captureSurfaceTexture.setDefaultBufferSize(w, h);
        return captureSurfaceTexture;
    }

    private void releaseCaptureSurfaceTexture() {
        if (captureSurface != null) {
            try {
                captureSurface.release();
            } catch (Exception ignored) {
            }
            captureSurface = null;
        }
        if (captureSurfaceTexture != null) {
            try {
                captureSurfaceTexture.setOnFrameAvailableListener(null);
            } catch (Exception ignored) {
            }
            try {
                captureSurfaceTexture.release();
            } catch (Exception ignored) {
            }
            captureSurfaceTexture = null;
        }
        surfaceTextureAttached = false;
        frameDirty = false;
        hasCaptureFrame = false;
    }

    // GL renderer reported initialisation failure: switch the glasses
    // presentation to the v6 Canvas view and stop any GPU capture
    // (restarting capture will use the ImageReader fallback).
    private void onGlFailed(final String reason) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (glFailed) {
                    return;
                }
                glFailed = true;
                glReady = false;
                log("OpenGL 初始化失敗（" + reason
                        + "），改用 Canvas 渲染路徑（v6 方式）");
                boolean wasCapturing = captureActive && captureUsesGpu;
                if (wasCapturing) {
                    stopCaptureInternal("GL 失敗切換路徑", true);
                }
                dismissPresentation();
                releaseCaptureSurfaceTexture();
                tryShowPresentation();
                setStatus(wasCapturing
                        ? "GPU 渲染失敗，已切換 Canvas 路徑。請重新按「開始擷取手機畫面」。"
                        : "GPU 渲染失敗，已切換 Canvas 路徑。");
            }
        });
    }

    private int phoneDisplayWidth() {
        Point size = new Point();
        getWindowManager().getDefaultDisplay().getRealSize(size);
        return size.x;
    }

    private int phoneDisplayHeight() {
        Point size = new Point();
        getWindowManager().getDefaultDisplay().getRealSize(size);
        return size.y;
    }

    private int[] scaledCaptureSize(int w, int h) {
        if (w <= 0 || h <= 0) {
            return new int[]{1280, 720};
        }
        int cap = CAPTURE_LONG_EDGE[captureQuality];
        double scale = cap <= 0 ? 1.0
                : Math.min(1.0, (double) cap / Math.max(w, h));
        int cw = Math.max(2, (int) Math.round(w * scale) & ~1);
        int ch = Math.max(2, (int) Math.round(h * scale) & ~1);
        return new int[]{cw, ch};
    }

    private void handleCaptureResize(int width, int height) {
        contentW = width;
        contentH = height;
        resizeCaptureTo(width, height);
    }

    // Applies the current quality setting to a native content size.
    // Used for fold/rotation changes and live quality switching.
    private synchronized void resizeCaptureTo(int width, int height) {
        if (!captureActive || virtualDisplay == null) {
            return;
        }
        int[] size = scaledCaptureSize(width, height);
        if (size[0] == captureSrcW && size[1] == captureSrcH) {
            return;
        }
        try {
            if (captureUsesGpu) {
                SurfaceTexture st = captureSurfaceTexture;
                if (st == null || captureSurface == null) {
                    return;
                }
                st.setDefaultBufferSize(size[0], size[1]);
                virtualDisplay.resize(size[0], size[1],
                        getResources().getDisplayMetrics().densityDpi);
                virtualDisplay.setSurface(captureSurface);
            } else {
                if (imageReader == null) {
                    return;
                }
                ImageReader newReader = createImageReader(size[0], size[1]);
                virtualDisplay.resize(size[0], size[1],
                        getResources().getDisplayMetrics().densityDpi);
                virtualDisplay.setSurface(newReader.getSurface());
                ImageReader old = imageReader;
                imageReader = newReader;
                old.close();
            }
            captureSrcW = size[0];
            captureSrcH = size[1];
            // Keep hasCaptureFrame: the renderer redraws the last
            // latched frame at the new size until the next frame
            // arrives, avoiding a black flash on static screens.
            log("擷取尺寸調整為 " + size[0] + "x" + size[1]
                    + "（畫質 " + qualityName(captureQuality) + "）");
            if (glView != null) {
                glView.requestRender();
            }
        } catch (Exception ex) {
            log("擷取尺寸調整失敗：" + ex
                    + "；若畫面比例不對，請停止擷取後重新開始。");
        }
    }

    private void stopCapture(String reason) {
        stopCaptureInternal(reason, true);
    }

    private synchronized void stopCaptureInternal(String reason,
                                                  boolean stopProjection) {
        boolean wasActive = captureActive || captureStarting
                || mediaProjection != null || virtualDisplay != null;
        captureActive = false;
        captureStarting = false;
        captureUsesGpu = false;
        hasCaptureFrame = false;
        frameDirty = false;
        pendingResultData = null;
        CaptureService.onStarted = null;
        if (virtualDisplay != null) {
            try {
                virtualDisplay.release();
            } catch (Exception ignored) {
            }
            virtualDisplay = null;
        }
        if (imageReader != null) {
            try {
                imageReader.close();
            } catch (Exception ignored) {
            }
            imageReader = null;
        }
        if (captureThread != null) {
            captureThread.quitSafely();
            captureThread = null;
            captureHandler = null;
        }
        if (mediaProjection != null) {
            try {
                mediaProjection.unregisterCallback(projectionCallback);
            } catch (Exception ignored) {
            }
            if (stopProjection) {
                try {
                    mediaProjection.stop();
                } catch (Exception ignored) {
                }
            }
            mediaProjection = null;
        }
        try {
            stopService(new Intent(this, CaptureService.class));
        } catch (Exception ignored) {
        }
        synchronized (bitmapLock) {
            if (captureBitmap != null) {
                captureBitmap.recycle();
                captureBitmap = null;
            }
            captureSrcW = 0;
            captureSrcH = 0;
        }
        captureFps = 0;
        if (wasActive) {
            log("螢幕擷取已停止（" + reason + "），眼鏡回到測試框畫面");
        }
    }

    // ================= presentation =================

    private Display findPresentationDisplay() {
        if (displayManager == null) {
            return null;
        }
        Display[] displays = displayManager.getDisplays(
                DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
        Display best = null;
        for (Display d : displays) {
            if (d.getDisplayId() == Display.DEFAULT_DISPLAY) {
                continue;
            }
            Point size = new Point();
            d.getRealSize(size);
            if (size.x == 1920 && size.y == 1080) {
                return d;
            }
            if (best == null) {
                best = d;
            }
        }
        return best;
    }

    private void tryShowPresentation() {
        if (presentation != null) {
            log("眼鏡畫面已在顯示中");
            return;
        }
        Display d = findPresentationDisplay();
        if (d == null) {
            setStatus("找不到 presentation display，眼鏡畫面無法顯示（手機預覽與姿態讀取仍可運作）。"
                    + "請先關閉 DeX、確認眼鏡已接上且不是鏡像模式，再按「顯示到眼鏡」。");
            log("找不到 presentation display");
            return;
        }
        try {
            presentation = new FloatPresentation(this, d);
            presentationDisplayId = d.getDisplayId();
            presentation.show();
            if (!glFailed) {
                // Watchdog: if the GL surface never initialises
                // (e.g. no matching EGL config), fall back to Canvas
                // instead of leaving a black glasses screen.
                final FloatPresentation shown = presentation;
                ui.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (presentation == shown && !glReady && !glFailed) {
                            onGlFailed("GL 初始化逾時");
                        }
                    }
                }, 3000);
            }
            Point size = new Point();
            d.getRealSize(size);
            log("已顯示到眼鏡 display id=" + d.getDisplayId()
                    + " " + size.x + "x" + size.y + " name=" + d.getName());
            if (running && !calibrated && !calibrating) {
                // keep calibration prompt; do not overwrite
            } else if (!running) {
                setStatus("眼鏡畫面已顯示（尚未連接 IMU）。按「連接並開始」後靜止校準 2 秒。");
            }
        } catch (Exception ex) {
            presentation = null;
            presentationDisplayId = -1;
            setStatus("顯示到眼鏡失敗：" + ex.getMessage()
                    + "。請關閉 DeX 後按「顯示到眼鏡」重試。");
            log("Presentation 失敗：" + ex);
        }
    }

    private void dismissPresentation() {
        if (glView != null) {
            // Detach the capture SurfaceTexture on the GL thread
            // before the surface/context goes away, so the next
            // presentation can attach it to a fresh context.
            glView.detachCaptureTexture();
            try {
                glView.onPause();
            } catch (Exception ignored) {
            }
            glView = null;
            glReady = false;
        }
        overlayView = null;
        if (presentation != null) {
            try {
                presentation.dismiss();
            } catch (Exception ignored) {
            }
            presentation = null;
            presentationDisplayId = -1;
        }
    }

    private class FloatPresentation extends Presentation {
        FloatPresentation(Context context, Display display) {
            super(context, display);
            if (glFailed) {
                // v6 Canvas fallback: single view draws everything,
                // including the captured bitmap.
                FloatView view = new FloatView(context);
                view.drawCapture = true;
                setContentView(view);
            } else {
                // GPU path: GL view draws background/grid/captured
                // quad; a transparent Canvas overlay above it draws
                // only text, test box and prompts.
                FrameLayout root = new FrameLayout(context);
                root.setBackgroundColor(Color.BLACK);
                GlFloatView gv = new GlFloatView(context);
                root.addView(gv, new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT));
                FloatView overlay = new FloatView(context);
                overlay.overlayMode = true;
                // Must not cover the GL view: transparent background.
                overlay.setBackgroundColor(Color.TRANSPARENT);
                root.addView(overlay, new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT));
                glView = gv;
                overlayView = overlay;
                setContentView(root);
            }
            if (getWindow() != null) {
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                // Pure black behind the view: no light = see-through on M1.
                getWindow().setBackgroundDrawable(new ColorDrawable(Color.BLACK));
            }
        }
    }

    // ================= floating canvas view =================

    /**
     * Draws a virtual canvas larger than the screen (grid + central
     * 1280x720 box + crosshair) translated opposite to head yaw/pitch,
     * simulating a space-fixed (3DoF) image. Coordinates are in a
     * 1920x1080 reference space, scaled to the actual view size, so the
     * same view works for the glasses and the phone preview.
     */
    private class FloatView extends View {
        boolean drawCapture = false; // true only for glasses Canvas fallback
        boolean overlayMode = false; // transparent overlay above GL view
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private double curOffsetX = 0;
        private double curOffsetY = 0;
        private boolean firstFrame = true;
        private long lastDrawNanos = 0;

        FloatView(Context context) {
            super(context);
            setBackgroundColor(Color.BLACK);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth();
            int h = getHeight();
            if (w == 0 || h == 0) {
                return;
            }
            float s = Math.min(w / 1920f, h / 1080f);

            // Predicted pose hides capture+display latency.
            double ry = predictedRelYaw();
            double rp = predictedRelPitch();
            if (Math.abs(ry) < 0.03) {
                ry = 0;
            }
            if (Math.abs(rp) < 0.03) {
                rp = 0;
            }
            double animScale = currentAnimatedScale();
            double targetX = clamp(-ry * PX_PER_DEG * gain,
                    -maxOffsetX(animScale), maxOffsetX(animScale));
            double targetY = clamp(rp * PX_PER_DEG * gain,
                    -maxOffsetY(animScale), maxOffsetY(animScale));
            if (wizardActive || calibrating) {
                targetX = 0;
                targetY = 0;
            }
            long nowNanos = System.nanoTime();
            if (firstFrame) {
                curOffsetX = targetX;
                curOffsetY = targetY;
                firstFrame = false;
            } else {
                // Time-based low-pass, ~15 ms time constant (v6 used
                // a fixed 0.40/frame at 60 fps ~= 32 ms, which added
                // visible drag; prediction now covers latency).
                double dt = (nowNanos - lastDrawNanos) / 1e9;
                dt = Math.max(0.001, Math.min(0.1, dt));
                double alpha = 1.0 - Math.exp(-dt / 0.015);
                curOffsetX += (targetX - curOffsetX) * alpha;
                curOffsetY += (targetY - curOffsetY) * alpha;
            }
            lastDrawNanos = nowNanos;
            if (drawCapture) {
                noteRenderFrame();
            }

            float cx = w / 2f + (float) (curOffsetX * s);
            float cy = h / 2f + (float) (curOffsetY * s);

            // v6 transparent background: on the M1 micro-OLED pure
            // black emits no light, so black = see-through. In
            // transparent mode the glasses canvas is pure black with
            // no grid/HUD/text (capture mode draws only the bitmap,
            // fallback only box + crosshair). The axis wizard keeps
            // the readable grid/HUD/prompt. Phone preview uses dark
            // gray to indicate the region that is transparent on the
            // glasses.
            boolean transparent = transparentBg && !wizardActive;
            // Overlay mode (above the GL view): GL already drew the
            // background/grid/captured quad; this view only adds the
            // test box, HUD text and prompts on a transparent canvas.
            Bitmap frame = !overlayMode && drawCapture && captureActive
                    ? captureBitmap : null;
            boolean hasFrame = overlayMode
                    ? (captureActive && hasCaptureFrame)
                    : (frame != null && captureSrcW > 0 && captureSrcH > 0);

            if (overlayMode) {
                // Leave canvas transparent; GL content shows through.
            } else if (transparent) {
                canvas.drawColor(drawCapture ? Color.BLACK : Color.rgb(48, 48, 48));
            } else {
                canvas.drawColor(Color.rgb(11, 16, 32));

                // Grid over virtual canvas (+/-1920 x +/-1080), step 120.
                paint.setStyle(Paint.Style.STROKE);
                for (int gx = -1920; gx <= 1920; gx += 120) {
                    float x = cx + gx * s;
                    if (x < 0 || x > w) {
                        continue;
                    }
                    boolean major = (gx % 600 == 0);
                    paint.setColor(gx == 0 ? Color.CYAN
                            : major ? Color.rgb(70, 90, 140) : Color.rgb(35, 45, 75));
                    paint.setStrokeWidth(gx == 0 ? 2f : 1f);
                    canvas.drawLine(x, 0, x, h, paint);
                }
                for (int gy = -1080; gy <= 1080; gy += 120) {
                    float y = cy + gy * s;
                    if (y < 0 || y > h) {
                        continue;
                    }
                    boolean major = (gy % 600 == 0);
                    paint.setColor(gy == 0 ? Color.CYAN
                            : major ? Color.rgb(70, 90, 140) : Color.rgb(35, 45, 75));
                    paint.setStrokeWidth(gy == 0 ? 2f : 1f);
                    canvas.drawLine(0, y, w, y, paint);
                }
            }

            float boxW = (float) (1280.0 * animScale) * s;
            float boxH = (float) (720.0 * animScale) * s;
            if (!overlayMode && hasFrame) {
                // Fit captured phone screen into the 1280x720 virtual
                // box (times user screenScale), centred on the virtual
                // canvas centre, so it inherits the head-tracked offset.
                // In transparent mode this bitmap is the ONLY thing
                // drawn on the glasses; everything else stays pure
                // black (see-through).
                // Clamp to the bitmap actually held (it may lag a
                // resize by one frame in the Canvas fallback).
                int srcW = Math.min(captureSrcW, frame.getWidth());
                int srcH = Math.min(captureSrcH, frame.getHeight());
                double fit = Math.min(1280.0 / srcW, 720.0 / srcH)
                        * animScale;
                float dispW = (float) (srcW * fit * s);
                float dispH = (float) (srcH * fit * s);
                Rect src = new Rect(0, 0, srcW, srcH);
                RectF dst = new RectF(cx - dispW / 2, cy - dispH / 2,
                        cx + dispW / 2, cy + dispH / 2);
                paint.setStyle(Paint.Style.FILL);
                paint.setAlpha(255);
                paint.setFilterBitmap(true);
                synchronized (bitmapLock) {
                    if (!frame.isRecycled()) {
                        canvas.drawBitmap(frame, src, dst, paint);
                    }
                }
                paint.setFilterBitmap(false);
                if (showBorder) {
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setColor(Color.rgb(80, 255, 140));
                    paint.setStrokeWidth(Math.max(1.5f, 3f * s));
                    canvas.drawRect(dst, paint);
                }
            } else if (!hasFrame
                    && !(transparent && (drawCapture || overlayMode) && captureActive)) {
                // Fallback test box (not capturing). In transparent
                // mode only the box + crosshair remain on black.
                // (Capture active but no frame yet on the glasses:
                // draw nothing, stay pure black.)
                paint.setStyle(Paint.Style.STROKE);
                paint.setColor(Color.rgb(80, 255, 140));
                paint.setStrokeWidth(Math.max(2f, 4f * s));
                canvas.drawRect(cx - boxW / 2, cy - boxH / 2,
                        cx + boxW / 2, cy + boxH / 2, paint);

                // Crosshair at virtual centre.
                paint.setColor(Color.rgb(255, 170, 60));
                paint.setStrokeWidth(Math.max(2f, 3f * s));
                float arm = 90f * s;
                canvas.drawLine(cx - arm, cy, cx + arm, cy, paint);
                canvas.drawLine(cx, cy - arm, cx, cy + arm, paint);
                paint.setStyle(Paint.Style.STROKE);
                canvas.drawCircle(cx, cy, 45f * s, paint);

                if (!transparent) {
                    // Moving text (fixed in virtual space).
                    paint.setStyle(Paint.Style.FILL);
                    paint.setColor(Color.WHITE);
                    paint.setTextAlign(Paint.Align.CENTER);
                    paint.setTextSize(Math.max(13f, 54f * s));
                    canvas.drawText("AirVision 懸浮螢幕 v8", cx, cy - boxH / 2 + 80f * s, paint);
                    paint.setTextSize(Math.max(11f, 36f * s));
                    paint.setColor(Color.rgb(180, 220, 255));
                    canvas.drawText("中央 1280×720 測試框", cx, cy - boxH / 2 + 140f * s, paint);
                    canvas.drawText(String.format(Locale.US,
                            "yaw %.1f°   pitch %.1f°   roll %.1f°", relYaw(), relPitch(), rollDeg - rollRef),
                            cx, cy + boxH / 2 - 50f * s, paint);
                    paint.setTextAlign(Paint.Align.LEFT);
                    paint.setTextSize(Math.max(10f, 30f * s));
                    paint.setColor(Color.rgb(140, 255, 180));
                    canvas.drawText("左上", cx - boxW / 2 + 16f * s, cy - boxH / 2 + 44f * s, paint);
                    paint.setTextAlign(Paint.Align.RIGHT);
                    canvas.drawText("右上", cx + boxW / 2 - 16f * s, cy - boxH / 2 + 44f * s, paint);
                    canvas.drawText("右下", cx + boxW / 2 - 16f * s, cy + boxH / 2 - 20f * s, paint);
                    paint.setTextAlign(Paint.Align.LEFT);
                    canvas.drawText("左下", cx - boxW / 2 + 16f * s, cy + boxH / 2 - 20f * s, paint);
                }
            }

            if (!transparent) {
                // Fixed HUD (does not move) for contrast.
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Color.rgb(255, 220, 120));
                paint.setTextSize(Math.max(11f, 32f * s));
                paint.setTextAlign(Paint.Align.LEFT);
                String hud = wizardActive ? "軸向偵測中"
                        : calibrating ? "HUD 校準中：保持靜止…"
                        : String.format(Locale.US, "HUD(固定) yaw %.1f pitch %.1f",
                                relYaw(), relPitch());
                canvas.drawText(hud, 24f * s + 8, 48f * s + 8, paint);
            }

            // Big centred prompt so it can be read through the glasses
            // during axis detection (and calibration when the grid
            // background is shown). In transparent mode only the
            // wizard prompt is drawn; calibration status is on the
            // phone UI.
            String bigPrompt = wizardActive ? wizardPrompt
                    : (calibrating && !transparent ? "校準中：保持靜止，不要轉頭…" : "");
            if (bigPrompt.length() > 0) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Color.rgb(255, 220, 120));
                paint.setTextAlign(Paint.Align.CENTER);
                paint.setTextSize(Math.max(16f, 72f * s));
                canvas.drawText(bigPrompt, w / 2f, h / 2f, paint);
            }

            postInvalidateDelayed(16);
        }

        private double clamp(double v, double lo, double hi) {
            return Math.max(lo, Math.min(hi, v));
        }
    }

    // ================= GPU floating view (OpenGL ES 2.0) =================

    /**
     * Glasses view for the GPU path. VirtualDisplay writes directly
     * into the capture SurfaceTexture; the renderer samples the
     * external OES texture onto a quad translated opposite head
     * yaw/pitch. Rendering is driven by Choreographer vsync (so head
     * motion stays smooth even when the phone screen is static) plus
     * SurfaceTexture frame-available callbacks. No busy loop, no CPU
     * pixel copy.
     */
    private class GlFloatView extends GLSurfaceView {
        private final GlRenderer renderer = new GlRenderer();
        private boolean tickerRunning = false;
        private final Choreographer.FrameCallback frameCallback =
                new Choreographer.FrameCallback() {
                    @Override
                    public void doFrame(long frameTimeNanos) {
                        if (tickerRunning) {
                            requestRender();
                            Choreographer.getInstance()
                                    .postFrameCallback(this);
                        }
                    }
                };

        GlFloatView(Context context) {
            super(context);
            setEGLContextClientVersion(2);
            // RGBA8888 (default config is RGB565, which bands badly).
            setEGLConfigChooser(8, 8, 8, 8, 0, 0);
            setRenderer(renderer);
            setRenderMode(RENDERMODE_WHEN_DIRTY);
            setPreserveEGLContextOnPause(true);
        }

        void attachCaptureTexture() {
            queueEvent(new Runnable() {
                @Override
                public void run() {
                    renderer.attachCaptureTexture();
                }
            });
        }

        void detachCaptureTexture() {
            queueEvent(new Runnable() {
                @Override
                public void run() {
                    renderer.detachCaptureTexture();
                }
            });
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            tickerRunning = true;
            Choreographer.getInstance().postFrameCallback(frameCallback);
        }

        @Override
        protected void onDetachedFromWindow() {
            tickerRunning = false;
            Choreographer.getInstance().removeFrameCallback(frameCallback);
            super.onDetachedFromWindow();
        }
    }

    private class GlRenderer implements GLSurfaceView.Renderer {
        private static final String VERT_TEX =
                "attribute vec4 aPos;\n"
                + "attribute vec2 aTex;\n"
                + "uniform mat4 uTexMatrix;\n"
                + "varying vec2 vTex;\n"
                + "void main() {\n"
                + "  gl_Position = aPos;\n"
                + "  vTex = (uTexMatrix * vec4(aTex, 0.0, 1.0)).xy;\n"
                + "}\n";
        private static final String FRAG_OES =
                "#extension GL_OES_EGL_image_external : require\n"
                + "precision mediump float;\n"
                + "varying vec2 vTex;\n"
                + "uniform samplerExternalOES uTex;\n"
                + "void main() { gl_FragColor = texture2D(uTex, vTex); }\n";
        private static final String FRAG_TEX =
                "precision mediump float;\n"
                + "varying vec2 vTex;\n"
                + "uniform sampler2D uTex;\n"
                + "void main() { gl_FragColor = texture2D(uTex, vTex); }\n";
        private static final String VERT_COLOR =
                "attribute vec4 aPos;\n"
                + "void main() { gl_Position = aPos; }\n";
        private static final String FRAG_COLOR =
                "precision mediump float;\n"
                + "uniform vec4 uColor;\n"
                + "void main() { gl_FragColor = uColor; }\n";

        private int oesProgram = 0;
        private int texProgram = 0;
        private int colorProgram = 0;
        private int oesPosLoc, oesTexLoc, oesMatrixLoc, oesSamplerLoc;
        private int texPosLoc, texTexLoc, texMatrixLoc, texSamplerLoc;
        private int colorPosLoc, colorLoc;
        private int oesTexId = 0;
        private int fboId = 0;
        private int fboTexId = 0;
        private int fboW = 0;
        private int fboH = 0;
        private boolean npotSupported = false;
        private boolean fboFailed = false;
        private boolean fboDirty = true;
        private boolean frameReady = false;
        private int viewW = 0;
        private int viewH = 0;
        private final float[] texMatrix = new float[16];
        private final float[] identityMatrix = new float[16];
        private final FloatBuffer texCoordBuffer = makeBuffer(
                new float[]{0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f});
        private final FloatBuffer fullscreenBuffer = makeBuffer(
                new float[]{-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f});
        private final FloatBuffer posBuffer = makeBuffer(new float[8]);
        private double curOffsetX = 0;
        private double curOffsetY = 0;
        private boolean firstFrame = true;
        private long lastDrawNanos = 0;

        GlRenderer() {
            Matrix.setIdentityM(identityMatrix, 0);
            Matrix.setIdentityM(texMatrix, 0);
        }

        private FloatBuffer makeBuffer(float[] data) {
            FloatBuffer buf = ByteBuffer.allocateDirect(data.length * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
            buf.put(data);
            buf.position(0);
            return buf;
        }

        @Override
        public void onSurfaceCreated(GL10 gl, EGLConfig config) {
            glReady = false;
            frameReady = false;
            fboDirty = true;
            fboId = 0;
            fboTexId = 0;
            fboW = 0;
            fboH = 0;
            String extensions = GLES20.glGetString(GLES20.GL_EXTENSIONS);
            npotSupported = extensions != null
                    && extensions.contains("GL_OES_texture_npot");
            oesProgram = buildProgram(VERT_TEX, FRAG_OES);
            texProgram = buildProgram(VERT_TEX, FRAG_TEX);
            colorProgram = buildProgram(VERT_COLOR, FRAG_COLOR);
            if (oesProgram == 0 || texProgram == 0 || colorProgram == 0) {
                onGlFailed("shader 編譯/連結失敗");
                return;
            }
            oesPosLoc = GLES20.glGetAttribLocation(oesProgram, "aPos");
            oesTexLoc = GLES20.glGetAttribLocation(oesProgram, "aTex");
            oesMatrixLoc = GLES20.glGetUniformLocation(oesProgram, "uTexMatrix");
            oesSamplerLoc = GLES20.glGetUniformLocation(oesProgram, "uTex");
            texPosLoc = GLES20.glGetAttribLocation(texProgram, "aPos");
            texTexLoc = GLES20.glGetAttribLocation(texProgram, "aTex");
            texMatrixLoc = GLES20.glGetUniformLocation(texProgram, "uTexMatrix");
            texSamplerLoc = GLES20.glGetUniformLocation(texProgram, "uTex");
            colorPosLoc = GLES20.glGetAttribLocation(colorProgram, "aPos");
            colorLoc = GLES20.glGetUniformLocation(colorProgram, "uColor");

            int[] ids = new int[1];
            GLES20.glGenTextures(1, ids, 0);
            oesTexId = ids[0];
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0);

            attachCaptureTexture();
            if (!glFailed) {
                glReady = true;
                log("GPU 渲染就緒（OpenGL ES 2.0，NPOT mipmap "
                        + (npotSupported ? "可用" : "不可用") + "）");
            }
        }

        @Override
        public void onSurfaceChanged(GL10 gl, int width, int height) {
            viewW = width;
            viewH = height;
            GLES20.glViewport(0, 0, width, height);
        }

        // GL thread only.
        void attachCaptureTexture() {
            SurfaceTexture st = captureSurfaceTexture;
            if (st == null || oesTexId == 0) {
                return;
            }
            try {
                if (surfaceTextureAttached) {
                    try {
                        st.detachFromGLContext();
                    } catch (Exception ignored) {
                    }
                    surfaceTextureAttached = false;
                }
                st.attachToGLContext(oesTexId);
                surfaceTextureAttached = true;
                frameDirty = true; // latch latest frame on next draw
                frameReady = false;
                fboDirty = true;
            } catch (Exception ex) {
                surfaceTextureAttached = false;
                onGlFailed("SurfaceTexture attach 失敗：" + ex.getMessage());
            }
        }

        // GL thread only.
        void detachCaptureTexture() {
            SurfaceTexture st = captureSurfaceTexture;
            if (st != null && surfaceTextureAttached) {
                try {
                    st.detachFromGLContext();
                } catch (Exception ignored) {
                }
            }
            surfaceTextureAttached = false;
            frameReady = false;
        }

        @Override
        public void onDrawFrame(GL10 gl) {
            noteRenderFrame();
            if (oesProgram == 0 || viewW == 0 || viewH == 0) {
                GLES20.glClearColor(0f, 0f, 0f, 1f);
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
                return;
            }
            float s = Math.min(viewW / 1920f, viewH / 1080f);
            double ry = predictedRelYaw();
            double rp = predictedRelPitch();
            if (Math.abs(ry) < 0.03) {
                ry = 0;
            }
            if (Math.abs(rp) < 0.03) {
                rp = 0;
            }
            double animScale = currentAnimatedScale();
            double targetX = clamp(-ry * PX_PER_DEG * gain,
                    -maxOffsetX(animScale), maxOffsetX(animScale));
            double targetY = clamp(rp * PX_PER_DEG * gain,
                    -maxOffsetY(animScale), maxOffsetY(animScale));
            if (wizardActive || calibrating) {
                targetX = 0;
                targetY = 0;
            }
            long nowNanos = System.nanoTime();
            if (firstFrame) {
                curOffsetX = targetX;
                curOffsetY = targetY;
                firstFrame = false;
            } else {
                double dt = (nowNanos - lastDrawNanos) / 1e9;
                dt = Math.max(0.001, Math.min(0.1, dt));
                double alpha = 1.0 - Math.exp(-dt / 0.015);
                curOffsetX += (targetX - curOffsetX) * alpha;
                curOffsetY += (targetY - curOffsetY) * alpha;
            }
            lastDrawNanos = nowNanos;
            float cx = viewW / 2f + (float) (curOffsetX * s);
            float cy = viewH / 2f + (float) (curOffsetY * s);

            boolean transparent = transparentBg && !wizardActive;
            if (transparent) {
                // Pure black = no light = see-through on the M1.
                GLES20.glClearColor(0f, 0f, 0f, 1f);
            } else {
                GLES20.glClearColor(11 / 255f, 16 / 255f, 32 / 255f, 1f);
            }
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            GLES20.glDisable(GLES20.GL_BLEND);
            GLES20.glDisable(GLES20.GL_DEPTH_TEST);

            if (!transparent) {
                drawGrid(cx, cy, s);
            }

            if (captureActive && captureUsesGpu
                    && captureSrcW > 0 && captureSrcH > 0) {
                SurfaceTexture st = captureSurfaceTexture;
                if (st != null && surfaceTextureAttached
                        && (frameDirty || !frameReady)) {
                    try {
                        st.updateTexImage();
                        st.getTransformMatrix(texMatrix);
                        frameDirty = false;
                        frameReady = true;
                        fboDirty = true;
                    } catch (Exception ex) {
                        frameDirty = false;
                    }
                }
                if (frameReady && hasCaptureFrame) {
                    double fit = Math.min(1280.0 / captureSrcW,
                            720.0 / captureSrcH) * animScale;
                    float dispW = (float) (captureSrcW * fit * s);
                    float dispH = (float) (captureSrcH * fit * s);
                    float left = cx - dispW / 2;
                    float right = cx + dispW / 2;
                    float top = cy - dispH / 2;
                    float bottom = cy + dispH / 2;
                    if (useFbo() && renderFrameToFbo()) {
                        drawTexturedQuad(texProgram, texPosLoc, texTexLoc,
                                texMatrixLoc, texSamplerLoc,
                                GLES20.GL_TEXTURE_2D, fboTexId,
                                identityMatrix, left, top, right, bottom);
                    } else {
                        drawTexturedQuad(oesProgram, oesPosLoc, oesTexLoc,
                                oesMatrixLoc, oesSamplerLoc,
                                GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId,
                                texMatrix, left, top, right, bottom);
                    }
                    if (showBorder) {
                        drawBorder(left, top, right, bottom, s);
                    }
                }
            }
        }

        private boolean useFbo() {
            if (fboFailed) {
                return false;
            }
            // Mipmaps on NPOT textures need GL_OES_texture_npot in
            // ES 2.0; power-of-two capture sizes work regardless.
            return npotSupported
                    || (isPowerOfTwo(captureSrcW) && isPowerOfTwo(captureSrcH));
        }

        private boolean isPowerOfTwo(int v) {
            return v > 0 && (v & (v - 1)) == 0;
        }

        // Renders the latest OES frame into an FBO texture and
        // generates mipmaps, so shrinking native capture to the
        // floating quad minifies cleanly instead of aliasing.
        // Only runs when a new capture frame arrived.
        private boolean renderFrameToFbo() {
            int w = captureSrcW;
            int h = captureSrcH;
            if (w <= 0 || h <= 0) {
                return false;
            }
            if (fboTexId == 0 || fboW != w || fboH != h) {
                if (!createFbo(w, h)) {
                    fboFailed = true;
                    log("FBO 建立失敗，改用 OES texture 直接繪製");
                    return false;
                }
                fboDirty = true;
            }
            if (!fboDirty) {
                return true;
            }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboId);
            GLES20.glViewport(0, 0, w, h);
            GLES20.glClearColor(0f, 0f, 0f, 1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            GLES20.glUseProgram(oesProgram);
            GLES20.glEnableVertexAttribArray(oesPosLoc);
            GLES20.glEnableVertexAttribArray(oesTexLoc);
            fullscreenBuffer.position(0);
            GLES20.glVertexAttribPointer(oesPosLoc, 2, GLES20.GL_FLOAT,
                    false, 0, fullscreenBuffer);
            texCoordBuffer.position(0);
            GLES20.glVertexAttribPointer(oesTexLoc, 2, GLES20.GL_FLOAT,
                    false, 0, texCoordBuffer);
            GLES20.glUniformMatrix4fv(oesMatrixLoc, 1, false, texMatrix, 0);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId);
            GLES20.glUniform1i(oesSamplerLoc, 0);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            GLES20.glDisableVertexAttribArray(oesPosLoc);
            GLES20.glDisableVertexAttribArray(oesTexLoc);
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTexId);
            GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D);
            int err = GLES20.glGetError();
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);
            GLES20.glViewport(0, 0, viewW, viewH);
            if (err != GLES20.GL_NO_ERROR) {
                // Mipmap generation unsupported for this size/driver:
                // fall back to direct OES sampling from now on.
                fboFailed = true;
                log("mipmap 產生失敗（GL error " + err
                        + "），改用 OES texture 直接繪製");
                return false;
            }
            fboDirty = false;
            return true;
        }

        private boolean createFbo(int w, int h) {
            deleteFbo();
            int[] ids = new int[1];
            GLES20.glGenTextures(1, ids, 0);
            fboTexId = ids[0];
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTexId);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                    GLES20.GL_TEXTURE_MIN_FILTER,
                    GLES20.GL_LINEAR_MIPMAP_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                    GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                    GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                    GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
                    w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
            GLES20.glGenFramebuffers(1, ids, 0);
            fboId = ids[0];
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboId);
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER,
                    GLES20.GL_COLOR_ATTACHMENT0,
                    GLES20.GL_TEXTURE_2D, fboTexId, 0);
            int status = GLES20.glCheckFramebufferStatus(
                    GLES20.GL_FRAMEBUFFER);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);
            if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) {
                deleteFbo();
                return false;
            }
            fboW = w;
            fboH = h;
            return true;
        }

        private void deleteFbo() {
            if (fboId != 0) {
                GLES20.glDeleteFramebuffers(1, new int[]{fboId}, 0);
                fboId = 0;
            }
            if (fboTexId != 0) {
                GLES20.glDeleteTextures(1, new int[]{fboTexId}, 0);
                fboTexId = 0;
            }
            fboW = 0;
            fboH = 0;
        }

        private float clipX(float px) {
            return px / viewW * 2f - 1f;
        }

        private float clipY(float py) {
            return 1f - py / viewH * 2f;
        }

        private void drawTexturedQuad(int program, int posLoc, int texLoc,
                                      int matrixLoc, int samplerLoc,
                                      int target, int texId, float[] matrix,
                                      float left, float top,
                                      float right, float bottom) {
            float[] pos = {
                    clipX(left), clipY(bottom),
                    clipX(right), clipY(bottom),
                    clipX(left), clipY(top),
                    clipX(right), clipY(top)};
            posBuffer.position(0);
            posBuffer.put(pos);
            posBuffer.position(0);
            GLES20.glUseProgram(program);
            GLES20.glEnableVertexAttribArray(posLoc);
            GLES20.glEnableVertexAttribArray(texLoc);
            GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT,
                    false, 0, posBuffer);
            texCoordBuffer.position(0);
            GLES20.glVertexAttribPointer(texLoc, 2, GLES20.GL_FLOAT,
                    false, 0, texCoordBuffer);
            GLES20.glUniformMatrix4fv(matrixLoc, 1, false, matrix, 0);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(target, texId);
            GLES20.glUniform1i(samplerLoc, 0);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            GLES20.glDisableVertexAttribArray(posLoc);
            GLES20.glDisableVertexAttribArray(texLoc);
            GLES20.glBindTexture(target, 0);
        }

        private void drawColorLine(float x1, float y1, float x2, float y2,
                                   float r, float g, float b) {
            float[] pos = {clipX(x1), clipY(y1), clipX(x2), clipY(y2)};
            posBuffer.position(0);
            posBuffer.put(pos);
            posBuffer.position(0);
            GLES20.glUniform4f(colorLoc, r, g, b, 1f);
            GLES20.glVertexAttribPointer(colorPosLoc, 2, GLES20.GL_FLOAT,
                    false, 0, posBuffer);
            GLES20.glDrawArrays(GLES20.GL_LINES, 0, 2);
        }

        private void drawGrid(float cx, float cy, float s) {
            GLES20.glUseProgram(colorProgram);
            GLES20.glEnableVertexAttribArray(colorPosLoc);
            GLES20.glLineWidth(1f);
            for (int gx = -1920; gx <= 1920; gx += 120) {
                float x = cx + gx * s;
                if (x < 0 || x > viewW) {
                    continue;
                }
                if (gx == 0) {
                    drawColorLine(x, 0, x, viewH, 0f, 1f, 1f);
                } else if (gx % 600 == 0) {
                    drawColorLine(x, 0, x, viewH,
                            70 / 255f, 90 / 255f, 140 / 255f);
                } else {
                    drawColorLine(x, 0, x, viewH,
                            35 / 255f, 45 / 255f, 75 / 255f);
                }
            }
            for (int gy = -1080; gy <= 1080; gy += 120) {
                float y = cy + gy * s;
                if (y < 0 || y > viewH) {
                    continue;
                }
                if (gy == 0) {
                    drawColorLine(0, y, viewW, y, 0f, 1f, 1f);
                } else if (gy % 600 == 0) {
                    drawColorLine(0, y, viewW, y,
                            70 / 255f, 90 / 255f, 140 / 255f);
                } else {
                    drawColorLine(0, y, viewW, y,
                            35 / 255f, 45 / 255f, 75 / 255f);
                }
            }
            GLES20.glDisableVertexAttribArray(colorPosLoc);
        }

        private void drawBorder(float left, float top,
                                float right, float bottom, float s) {
            float[] pos = {
                    clipX(left), clipY(bottom),
                    clipX(right), clipY(bottom),
                    clipX(right), clipY(top),
                    clipX(left), clipY(top)};
            posBuffer.position(0);
            posBuffer.put(pos);
            posBuffer.position(0);
            GLES20.glUseProgram(colorProgram);
            GLES20.glEnableVertexAttribArray(colorPosLoc);
            GLES20.glLineWidth(Math.max(1.5f, 3f * s));
            GLES20.glUniform4f(colorLoc, 80 / 255f, 1f, 140 / 255f, 1f);
            GLES20.glVertexAttribPointer(colorPosLoc, 2, GLES20.GL_FLOAT,
                    false, 0, posBuffer);
            GLES20.glDrawArrays(GLES20.GL_LINE_LOOP, 0, 4);
            GLES20.glDisableVertexAttribArray(colorPosLoc);
            GLES20.glLineWidth(1f);
        }

        private int buildProgram(String vertSrc, String fragSrc) {
            int vert = compileShader(GLES20.GL_VERTEX_SHADER, vertSrc);
            int frag = compileShader(GLES20.GL_FRAGMENT_SHADER, fragSrc);
            if (vert == 0 || frag == 0) {
                return 0;
            }
            int program = GLES20.glCreateProgram();
            GLES20.glAttachShader(program, vert);
            GLES20.glAttachShader(program, frag);
            GLES20.glLinkProgram(program);
            int[] status = new int[1];
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0);
            GLES20.glDeleteShader(vert);
            GLES20.glDeleteShader(frag);
            if (status[0] == 0) {
                log("GL program 連結失敗："
                        + GLES20.glGetProgramInfoLog(program));
                GLES20.glDeleteProgram(program);
                return 0;
            }
            return program;
        }

        private int compileShader(int type, String src) {
            int shader = GLES20.glCreateShader(type);
            GLES20.glShaderSource(shader, src);
            GLES20.glCompileShader(shader);
            int[] status = new int[1];
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0);
            if (status[0] == 0) {
                log("GL shader 編譯失敗："
                        + GLES20.glGetShaderInfoLog(shader));
                GLES20.glDeleteShader(shader);
                return 0;
            }
            return shader;
        }

        private double clamp(double v, double lo, double hi) {
            return Math.max(lo, Math.min(hi, v));
        }
    }
}
