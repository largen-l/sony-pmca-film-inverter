package com.filminverter;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Camera;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.filminverter.engine.NegEngine;
import com.sony.scalar.hardware.CameraEx;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Locale;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Film Inverter: inverts color negatives in the camera. Eight UI layouts (Theme.LAYOUTS), "refined minimal" by default.
 *
 * Opens straight into inverted live view (hardware tone curve, see docs/api-usage/probe3.md).
 *   Chips / UP-DOWN: choose Black, White, Gamma, Temp, A–B, G–M.  Slider / LEFT-RIGHT / dials: change it.
 *   Double-tap the slider: reset.  CENTER: positive <-> negative.  SHUTTER / round button: capture.
 *   MENU / ☰: menu (calibrate film base, check alignment, review captures, film (saved bases), save, sidecars, guides,
 *   capture delay, silent shutter, lens controls, controls (hide when idle), circle shape, flip display, develop newest
 *   frame, show log, reset roll, exit; Theme only in --themes builds, BuildOptions.THEMES). In the menu UP/DOWN move, CENTER
 *   selects, MENU closes. PLAYBACK (if the camera passes it on) or Menu › Review captures: browse the positives.
 *
 * Measurements (calibration, alignment) take small JPEG-only captures with a plain curve (smallest
 * 3:2 size), read them back and adjust the camera: the camera gives apps no live-view frames. They are listed in
 * FILMINV/MEASURE.TXT. Every shot closes and reopens the camera (one saved shot per live-view session, 0.20).
 * Every camera setting touched is saved first and restored (and read back) when the app pauses or exits.
 * Hard-won rules kept from the probes: two reused GammaTables per session (more hung the camera), release the
 * shutter after takePicture, 8.3 file names only, hand the screen back in normal landscape on exit.
 */
public class MainActivity extends SonyActivity implements SurfaceHolder.Callback {

    private final Handler ui = new Handler();
    private final StringBuilder logBuf = new StringBuilder();     // lines waiting for the card (see flushLog)
    private File card;

    // ------------------------------------------------------------------ views
    private SurfaceView surface;
    private OverlayViews.Guides guides;
    private TextView modePill, framePill, basePill, wbPill, toast, menuBtn, valueLabel, logText;
    private OverlayViews.CaptureButton captureBtn;
    private LinearLayout menuPanel;
    private ScrollView menuScroll;
    private ScrollView logScroll;
    private Slider slider;
    private final List<TextView> chips = new ArrayList<TextView>();
    private final List<TextView> menuItems = new ArrayList<TextView>();
    private int menuSel;
    private boolean menuOpen;

    // ------------------------------------------------------------------ settings / roll profile
    private List<Theme> themes;
    private int themeIdx;
    /** The chosen theme as "source/name" (stable when theme files are added); null until one was chosen. */
    private String themeKey;
    private int flipMode;                         // 0 normal, 1 upside down (window rotation)
    private boolean guidesOn, silent;
    /** Menu › Save: 0 RAW+JPEG, 1 JPEG only, 2 RAW only (storage-fmt while the app runs; restored on exit). */
    private int saveMode;
    private static final String[] SAVE_NAMES = {"RAW+JPEG", "JPEG only", "RAW only"};
    private static final String[] SAVE_FMT = {"rawjpeg", "jpeg", "raw"};
    /** Menu › Sidecars: editors to write inversion settings for, next to each ARW (Sidecars.LIGHTROOM | ...). */
    private int sidecarMode;
    private static final int[] SIDECAR_CYCLE = {0, Sidecars.LIGHTROOM, Sidecars.DARKTABLE, Sidecars.RAWTHERAPEE,
            Sidecars.LIGHTROOM | Sidecars.DARKTABLE | Sidecars.RAWTHERAPEE};
    private int delaySec;

    private static final int ROW_BLACK = 0, ROW_WHITE = 1, ROW_GAMMA = 2, ROW_TEMP = 3, ROW_AB = 4, ROW_GM = 5;
    private static final int ROW_EXP = 6;                  // rows 6..9: f/, Shutter, ISO, EV (Lens controls on)
    private static final String[] ROW_NAMES = {"Black", "White", "Gamma", "Temp", "A–B", "G–M", "f/", "Shutter", "ISO", "EV"};
    private int row = ROW_BLACK;
    private boolean lensControls;                          // Menu › Lens controls (for electronic lenses)
    private Exposure exposure;
    private TextView pageChip, expPill;
    private boolean lensHintShown;
    private int inLo = 0, inHi = 1023, gammaX100 = 85;     // curve: input [inLo, inHi] -> full output range
    private int temp = 5500, shiftAB = 0, shiftGM = 0;     // WB, applied only when wbActive
    private boolean wbActive;
    private boolean positive = true;

    // ------------------------------------------------------------------ camera
    private volatile boolean surfaceReady, live, busy;
    private volatile boolean resumed;                       // between onResume and onPause: live view may open
    private volatile CameraEx cameraEx;
    private final CameraEx.GammaTable[] tables = new CameraEx.GammaTable[2];
    private int nextTable, tablesCreated;
    private boolean measureCurve;                           // plain identity curve while measuring
    private final Map<String, String> savedParams = new LinkedHashMap<String, String>();
    private boolean paramsChanged;
    private volatile boolean capturing;
    private boolean focusLogged;
    private volatile boolean focusHeld;                    // autofocus locked once: later shots in manual focus (lens stays)
    private volatile boolean afPending;                    // half-press autofocus running
    private String userFocusMode;                           // the camera's focus mode before the app touched it
    private boolean refocusQueued;
    private int afToken;                                    // the autofocus whose callback counts (later ones ignored)
    private final Runnable refocus = new Runnable() { public void run() {
        refocusQueued = false;
        if (cameraEx != null && !busy && !capturing && !afPending) halfPressFocus();
    } };

    private void cancelRefocus() { if (refocusQueued) { refocusQueued = false; ui.removeCallbacks(refocus); } }
    private long lastCurveAt, lastWbAt;
    private boolean curvePending, wbPending;
    private static final long CURVE_MIN_MS = 150;
    private static final String[] SAVED_KEYS = {
        "whitebalance", "color-temperture-white-balance", "white-balance-shift-mode", "white-balance-shift-lb",
        "white-balance-shift-cc", "rgb-matrix-mode", "rgb-matrix", "storage-fmt", "picture-size", "jpeg-quality",
        "silent-shutter-mode", "focus-mode",
    };

    // ================================================================== lifecycle
    @Override
    protected void onCreate(Bundle b) {
        card = Environment.getExternalStorageDirectory();

        installCrashLogger();
        super.onCreate(b);
        exposure = new Exposure(new Exposure.Host() {
            public void log(String s) { out(s); }
            public void toast(String s) { showToast(s); }
            public void changed() { if (row >= ROW_EXP) refreshRow(); else refreshPills(); }
        }, ui);
        loadPrefs();
        loadRoll();
        loadFilms();
        List<String> errs = new ArrayList<String>();
        themes = Theme.all(new File(card, "FILMINV/THEMES"), errs);
        themeIdx = Math.max(0, Math.min(themes.size() - 1, themeIdx));
        if (themeKey != null) {                                       // not found (file removed, no-themes build):
            int found = 0;                                            // Minimal for now, the stored choice is kept
            for (int i = 0; i < themes.size(); i++) if (themeKey.equals(themeKey(themes.get(i)))) found = i;
            themeIdx = found;
        } else if (BuildOptions.THEMES) themeKey = themeKey(themes.get(themeIdx));   // migrate the old list index once
        buildUi();
        applyWindowFlip();
        String ver;                                                   // from the manifest: one place to bump
        try { ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Throwable t) { ver = "?"; }
        out("=== Film Inverter " + ver + ", " + now() + " === theme " + themes.get(themeIdx).name + ", " + themes.size() + " themes");
        try {                                                         // for compatibility reports (no serial number)
            com.github.ma1co.openmemories.framework.DeviceInfo di = com.github.ma1co.openmemories.framework.DeviceInfo.getInstance();
            out("camera: " + di.getModel() + ", firmware " + di.getFirmwareVersion() + ", Android " + di.getAndroidVersion()
                    + " (API " + di.getAndroidSdkVersion() + "), PMCA API " + di.getApiVersion());
        } catch (Throwable t) { out("camera: model unknown (" + t + ")"); }
        for (String e : errs) out("!! theme file " + e);
        if (!errs.isEmpty()) showToast("Theme file error: " + errs.get(0));
    }

    @Override
    protected void onResume() {
        resumed = true;
        super.onResume();
        applyWindowFlip();
        if (surfaceReady && !live) startLiveAsync();
    }

    @Override
    protected void onPause() {
        resumed = false;                                    // first: a shot or calibration in flight must not reopen
        out("onPause, " + now());
        restoreCamera(false);
        saveRoll();
        unflipForExit();
        flushLog(true);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        restoreCamera(false);
        out("=== exit ===");
        flushLog(true);
        super.onDestroy();
    }

    public void surfaceCreated(SurfaceHolder h) { surfaceReady = true; if (!live) startLiveAsync(); }
    public void surfaceChanged(SurfaceHolder h, int f, int w, int ht) { out("surface " + w + "x" + ht); }
    public void surfaceDestroyed(SurfaceHolder h) { surfaceReady = false; }

    // ================================================================== UI
    // Eight layouts, one per UI concept (Theme.LAYOUTS), all dark and all with the same controls: mode, status,
    // base, WB, exposure, every row with its value, slider, menu, shutter. Coordinates are in the 640x480 space of
    // the concept mockups. The live view always fills the screen; side bars left and right of the picture (when the
    // circle-shape setting leaves any) may be decorated. Panels over the picture hide after a few idle seconds
    // (Menu > Controls), so the whole picture can be seen; any key or touch brings them back.
    // Menu > Circle shape (PA, 75-100%) narrows round things and text in case the screen's pixels are not square:
    // 0.18 used 75% (assuming a 16:9 panel), which looked worse than 100%; the owner then picked 80%, the default
    // since 0.20.
    private int sp(float v) { return Math.round(v * themes.get(themeIdx).textScale); }

    private FrameLayout root;
    private String layout = "minimal";
    private float sx = 1f, sy = 1f;
    static float PA = 1f;                                          // pixel aspect correction (see above), Menu > Circle shape
    private int aspectPct = 80;                                    // Menu > Circle shape (default 80%, see above)
    private int calTemp, calGm;                                    // last good base calibration (start point of the next)
    private final int[] baseCodes = new int[3];                    // film base RGB codes after calibration (0 = not calibrated)
    /**
     * Saved base measurements, one per film, in FILMINV/FILMS.TXT (JSON; names can be edited there on a computer).
     * Menu › Film loads one (white balance, base color, black point); Calibrate film base saves its result under the
     * selected film, or as a new "Film N" when none is selected. `stock` is the selected film's name ("" = none).
     */
    private final List<JSONObject> films = new ArrayList<JSONObject>();
    private String stock = "";
    // Review captures: full-screen viewer over the live view (Menu › Review captures, or the playback button)
    private boolean reviewOpen;
    private final List<File> reviewFiles = new ArrayList<File>();
    private int reviewIdx;
    private volatile int reviewSeq;                         // the newest review request; the worker skips older ones
    /** One decode at a time for review (24 MB heap): fast browsing queues requests, and stale ones are skipped. */
    private java.util.concurrent.ExecutorService reviewWorker;
    private OverlayViews.Photo reviewPhoto;
    private TextView reviewCaption;
    private float picL = 50, picR = 590;                             // the picture's x range in mockup space
    private int menuLeft = 12, menuBottom = 116, toastTop = 52;
    private final List<View> rowBoxes = new ArrayList<View>();       // per row: what is highlighted / hidden
    private final List<TextView> rowVals = new ArrayList<TextView>();  // per row: its value (layouts that list them)
    private final OverlayViews.Dial[] dialFor = new OverlayViews.Dial[10];
    private TextView rowTitle, ledText, shootText, baseMark, segNeg, segPos, enlTag;
    private OverlayViews.Histogram histogram;
    private volatile int[][] lastHist;
    private volatile String lastHistName;

    // controls that hide when idle
    private final List<View> chrome = new ArrayList<View>();
    private boolean collect = true, chromeShown = true, autoHide = true, swallowTouch;
    private static final long IDLE_MS = 5000;

    private static final String[] ROW_LONG = {"Black point", "White point", "Gamma", "Color temp", "Amber–blue",
            "Green–magenta", "Aperture", "Shutter speed", "ISO", "Exposure comp."};
    private static final String[] ROW_SHORT = {"BLK", "WHT", "GAM", "TEMP", "A–B", "G–M", "F/", "SHUT", "ISO", "EV"};

    private final View.OnClickListener onMenu = new View.OnClickListener() { public void onClick(View v) { toggleMenu(); } };
    private final View.OnClickListener onShoot = new View.OnClickListener() { public void onClick(View v) { onShutterAction(); } };
    private final View.OnClickListener onMode = new View.OnClickListener() { public void onClick(View v) { togglePositive(); } };

    private void togglePositive() {
        if (menuOpen || busyNow()) return;
        positive = !positive;
        requestCurve();
        refreshPills();
    }

    /** A capture or calibration is running: camera and roll state must not change now (toast shown). */
    private boolean busyNow() {
        if (!busy && !capturing) return false;
        showToast("Busy, try again in a moment");
        return true;
    }

    private final Runnable hideChrome = new Runnable() { public void run() {
        if (!autoHide) return;
        if (menuOpen || busy || capturing || (logScroll != null && logScroll.getVisibility() == View.VISIBLE)) {
            ui.postDelayed(this, 2000);
            return;
        }
        setChrome(false);
    } };

    private void setChrome(boolean shown) {
        chromeShown = shown;
        for (View v : chrome) v.setVisibility(shown ? View.VISIBLE : View.GONE);
    }

    /** Any input: controls back, and hidden again after IDLE_MS (if Controls = hide when idle). */
    private void poke() {
        ui.post(new Runnable() { public void run() {
            if (!chromeShown) setChrome(true);
            ui.removeCallbacks(hideChrome);
            if (autoHide) ui.postDelayed(hideChrome, IDLE_MS);
        } });
    }

    /** While the controls are hidden, a touch only brings them back (it does not also press what is under it). */
    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent e) {
        int a = e.getAction() & android.view.MotionEvent.ACTION_MASK;
        if (reviewOpen) {                                   // left third: previous, right third: next, middle: close
            if (a == android.view.MotionEvent.ACTION_UP) {
                float w = root.getWidth(), x = e.getX();        // the window itself is rotated by Flip
                if (x < w / 3f) reviewStep(-1); else if (x > w * 2f / 3f) reviewStep(+1); else closeReview();
            }
            return true;
        }
        if (a == android.view.MotionEvent.ACTION_DOWN && !chromeShown) swallowTouch = true;
        poke();
        if (swallowTouch) {
            if (a == android.view.MotionEvent.ACTION_UP || a == android.view.MotionEvent.ACTION_CANCEL) swallowTouch = false;
            return true;
        }
        return super.dispatchTouchEvent(e);
    }

    private int X(float v) { return Math.round(v * sx); }
    private int Y(float v) { return Math.round(v * sy); }
    /** Width of something round that is `d` tall (mockup units). */
    private float R(float d) { return d * PA; }

    /** Adds v to the root at mockup coordinates; w/h of -1 (match parent) and -2 (wrap) are passed through. */
    private <T extends View> T put(T v, float l, float t, float w, float h) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w < 0 ? (int) w : X(w), h < 0 ? (int) h : Y(h),
                Gravity.TOP | Gravity.LEFT);
        lp.leftMargin = X(l);
        lp.topMargin = Y(t);
        root.addView(v, lp);
        if (collect) chrome.add(v);
        return v;
    }

    /** As put, anchored to the right edge (`r` from the right). */
    private <T extends View> T putRight(T v, float r, float t, float w, float h) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w < 0 ? (int) w : X(w), h < 0 ? (int) h : Y(h),
                Gravity.TOP | Gravity.RIGHT);
        lp.rightMargin = X(r);
        lp.topMargin = Y(t);
        root.addView(v, lp);
        if (collect) chrome.add(v);
        return v;
    }

    /** As put, centered horizontally. */
    private <T extends View> T putCenter(T v, float t, float w, float h) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w < 0 ? (int) w : X(w), h < 0 ? (int) h : Y(h),
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = Y(t);
        root.addView(v, lp);
        if (collect) chrome.add(v);
        return v;
    }

    private LinearLayout.LayoutParams lp(float w, float h) {
        return new LinearLayout.LayoutParams(w < 0 ? (int) w : X(w), h < 0 ? (int) h : Y(h));
    }

    private LinearLayout.LayoutParams lpw(float h, float weight) {
        return new LinearLayout.LayoutParams(0, h < 0 ? (int) h : Y(h), weight);
    }

    private LinearLayout.LayoutParams topMargin(float m) { LinearLayout.LayoutParams p = lp(-2, -2); p.topMargin = Y(m); return p; }

    private LinearLayout box(boolean vertical) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        return b;
    }

    private View spacer() { return new View(this); }

    private View line(int color) { View v = new View(this); v.setBackgroundColor(color); return v; }

    private TextView text(String s, float size, int color, Typeface tf) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp(size));
        t.setTextColor(color);
        if (tf != null) t.setTypeface(tf);
        return t;
    }

    private TextView button(TextView t, View.OnClickListener l) {
        t.setGravity(Gravity.CENTER);
        t.setClickable(true);
        t.setOnClickListener(l);
        return t;
    }

    private void style(TextView t, float size, int color, Typeface tf, android.graphics.drawable.Drawable bg) {
        t.setTextSize(sp(size));
        t.setTextColor(color);
        if (tf != null) t.setTypeface(tf);
        t.setBackgroundDrawable(bg);
    }

    private GradientDrawable shape(int fill, int stroke, float radius) { return shape(fill, stroke, radius, 1); }

    /** Rounded rectangle; corners are elliptical (x radius * PA) so they look round on the wide pixels. */
    private GradientDrawable shape(int fill, int stroke, float radius, int strokeWidth) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        if (stroke != 0) d.setStroke(strokeWidth, stroke);
        float rx = radius * PA, ry = radius;
        d.setCornerRadii(new float[]{rx, ry, rx, ry, rx, ry, rx, ry});
        return d;
    }

    /** View.setRotation / setAlpha are API 11; the app compiles against API 10 and the a6500 runs API 16. */
    private static void rotate(View v, float deg) {
        try { View.class.getMethod("setRotation", float.class).invoke(v, deg); } catch (Throwable ignored) {}
    }

    private static void alpha(View v, float a) {
        try { View.class.getMethod("setAlpha", float.class).invoke(v, a); } catch (Throwable ignored) {}
    }

    /** Condense every text by PA so letters keep their shape on the wide pixels. */
    private static void fixAspect(View v) {
        if (v instanceof TextView) ((TextView) v).setTextScaleX(PA);
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) fixAspect(g.getChildAt(i));
        }
    }

    private static final Typeface MONO = Typeface.MONOSPACE, MONO_B = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD);
    private static final Typeface COND = Typeface.create("sans-serif-condensed", Typeface.NORMAL);
    private static final Typeface COND_B = Typeface.create("sans-serif-condensed", Typeface.BOLD);
    private static final Typeface MARKER = Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC);
    private static final Typeface BOLD = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD);

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        surface = new SurfaceView(this);
        surface.getHolder().addCallback(this);
        surface.getHolder().setType(SurfaceHolder.SURFACE_TYPE_PUSH_BUFFERS);
        root.addView(surface, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        android.view.Display d = getWindowManager().getDefaultDisplay();
        int w = Math.max(d.getWidth(), d.getHeight()), h = Math.min(d.getWidth(), d.getHeight());
        sx = w / 640f;
        sy = h / 480f;
        computePicture();
        out("screen " + w + "x" + h + ", pixel aspect " + PA + ", picture x " + Math.round(picL) + ".." + Math.round(picR));
        buildOverlay();
    }

    /** Pixel aspect and the picture's x range from Menu > Circle shape (default 80%, see the UI notes above). */
    private void computePicture() {
        PA = aspectPct / 100f;
        float picW = Math.min(640f, 480f * 1.5f * PA);              // 3:2 picture, full height (or full width)
        picL = (640f - picW) / 2f;
        picR = 640f - picL;
    }

    private void applyAspect() {
        computePicture();
        buildOverlay();
    }

    private void buildOverlay() {
        Theme t = themes.get(themeIdx);
        layout = t.layout;
        CharSequence oldLog = logText == null ? "" : logText.getText();
        while (root.getChildCount() > 1) root.removeViewAt(1);
        chips.clear();
        rowBoxes.clear();
        rowVals.clear();
        chrome.clear();
        chromeShown = true;
        java.util.Arrays.fill(dialFor, null);
        rowTitle = ledText = shootText = baseMark = segNeg = segPos = enlTag = null;
        histogram = null;
        makeCommon(t, oldLog);

        collect = false;                                             // live view and side-bar decoration stay
        guides = new OverlayViews.Guides(this);
        guides.setColor(t.accent);
        guides.setVisibility(guidesOn ? View.VISIBLE : View.GONE);
        put(guides, picL, 0, picR - picL, 480);
        collect = true;

        if ("camera".equals(layout)) layoutCamera(t);
        else if ("material".equals(layout)) layoutMaterial(t);
        else if ("glass".equals(layout)) layoutGlass(t);
        else if ("enlarger".equals(layout)) layoutEnlarger(t);
        else if ("lighttable".equals(layout)) layoutLightTable(t);
        else if ("scope".equals(layout)) layoutScope(t);
        else if ("safelight".equals(layout)) layoutSafelight(t);
        else layoutMinimal(t);

        // on top in every layout, never hidden, bottom to top: log, menu, toast (the menu takes taps over the log,
        // and toasts stay readable over the menu)
        collect = false;
        FrameLayout.LayoutParams ll = new FrameLayout.LayoutParams(-1, -1);
        ll.bottomMargin = Y(112);
        root.addView(logScroll, ll);
        FrameLayout.LayoutParams ml = new FrameLayout.LayoutParams(X(300), -2, Gravity.BOTTOM | Gravity.LEFT);
        ml.bottomMargin = Y(menuBottom); ml.leftMargin = X(menuLeft); ml.topMargin = Y(8);
        root.addView(menuScroll, ml);
        FrameLayout.LayoutParams tl = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        tl.topMargin = Y(toastTop); tl.leftMargin = X(24); tl.rightMargin = X(24);
        root.addView(toast, tl);
        collect = true;

        menuPanel.setBackgroundDrawable(shape(t.bar | 0xff000000, t.chipBorder, t.radius));
        refreshRow();
        refreshPills();
        rebuildMenu();
        fixAspect(root);
        poke();
    }

    /** Views every layout uses (attached or not); layouts place and style them. */
    private void makeCommon(Theme t, CharSequence oldLog) {
        modePill = text("POS", 13, t.pillText, null); framePill = text("Live", 13, t.pillText, null);
        basePill = text("Base: not set", 13, t.pillText, null); wbPill = text("Camera WB", 13, t.pillText, null);
        expPill = text("", 13, t.pillText, null);
        expPill.setVisibility(View.GONE);
        toast = text("", 13, t.pillText, null);
        for (TextView p : new TextView[]{modePill, framePill, basePill, wbPill, expPill, toast}) {
            p.setPadding(X(10), Y(4), X(10), Y(4));
            p.setBackgroundDrawable(shape(t.pill, 0, 14));
        }
        button(modePill, onMode);                                    // tap the mode anywhere: positive <-> negative
        toast.setVisibility(View.GONE);
        toast.setGravity(Gravity.CENTER);
        toast.setBackgroundDrawable(shape(t.pill | 0xff000000, t.chipBorder, Math.min(14, t.radius + 4)));

        menuBtn = button(text("Menu", 14, t.text, null), onMenu);
        menuBtn.setContentDescription("Menu");

        for (int i = 0; i < ROW_NAMES.length; i++) {
            final int r = i;
            TextView c = text(ROW_NAMES[i], 13, t.textDim, null);
            c.setPadding(X(11), Y(6), X(11), Y(6));
            c.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { selectRow(r); } });
            chips.add(c);
            rowBoxes.add(c);
            rowVals.add(text("", 13, t.textDim, null));
        }
        pageChip = text("", 13, t.text, null);                  // color <-> exposure rows (Lens controls on)
        pageChip.setPadding(X(11), Y(6), X(11), Y(6));
        pageChip.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            selectRow(row >= ROW_EXP ? ROW_BLACK : ROW_EXP); } });

        slider = new Slider(this);
        slider.setListener(new Slider.Listener() {
            public void onValue(int v, boolean fromUser) { setRowFromSlider(v); }
            public void onReset() { resetRow(); }
        });
        slider.setColors(t.chipBorder, t.accent, t.text);
        valueLabel = text("", 15, t.text, MONO);
        valueLabel.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        captureBtn = new OverlayViews.CaptureButton(this);
        captureBtn.setOnClickListener(onShoot);
        captureBtn.setColor(t.text);

        menuPanel = box(true);
        menuPanel.setPadding(8, 8, 8, 8);
        // in a ScrollView: the menu is taller than the screen; styleMenu keeps the cursor in view
        menuScroll = new ScrollView(this);
        menuScroll.setVerticalScrollBarEnabled(true);
        // never take key focus: a focused ScrollView eats the d-pad (it scrolled instead of moving the cursor, 0.14)
        menuScroll.setFocusable(false);
        menuScroll.setFocusableInTouchMode(false);
        menuScroll.setDescendantFocusability(android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        menuScroll.addView(menuPanel, new FrameLayout.LayoutParams(-1, -2));
        menuScroll.setVisibility(menuOpen ? View.VISIBLE : View.GONE);

        logScroll = new ScrollView(this);
        logScroll.setFocusable(false);
        logScroll.setFocusableInTouchMode(false);
        logScroll.setDescendantFocusability(android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        logText = new TextView(this);
        logText.setTextSize(11);
        logText.setTextColor(Color.WHITE);
        logText.setBackgroundColor(0xd8000000);
        logText.setText(oldLog);
        logScroll.addView(logText);
        logScroll.setVisibility(View.GONE);
    }

    /** Decoration in the dark bars left and right of the picture (never over it, never hidden). */
    private void sideBars(int color, int deco, int decoColor) {
        collect = false;
        OverlayViews.SideBars b = new OverlayViews.SideBars(this);
        b.set(color, X(picL), X(picR), deco, decoColor);
        put(b, 0, 0, -1, -1);
        collect = true;
    }

    /** A status line of pills (mode, frame, exposure ...) in a row. */
    private LinearLayout pillRow(TextView... ps) {
        LinearLayout r = box(false);
        for (int i = 0; i < ps.length; i++) {
            LinearLayout.LayoutParams g = lp(-2, -2);
            if (i > 0) g.leftMargin = X(6);
            r.addView(ps[i], g);
        }
        return r;
    }

    private void pills(Theme t, int fill, int fg, float radius, Typeface tf, float size, TextView... ps) {
        for (TextView p : ps) {
            style(p, size, fg, tf, shape(fill, 0, radius));
            p.setPadding(X(9), Y(4), X(9), Y(4));
        }
    }

    // ------------------------------------------------------------------ 1 Minimal: pills on top, one bottom bar
    private void layoutMinimal(Theme t) {
        put(pillRow(modePill, framePill), 12, 12, -2, -2);
        putRight(pillRow(basePill, wbPill), 12, 12, -2, -2);
        put(pillRow(expPill, pageChip), 12, 50, -2, -2);     // Lens controls: own row (the top row is full)

        LinearLayout bar = box(false);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(X(16), 0, X(16), 0);
        bar.setBackgroundColor(t.bar);
        menuBtn.setBackgroundDrawable(shape(0, t.chipBorder, t.radius));
        bar.addView(menuBtn, lp(64, 52));
        LinearLayout mid = box(true);
        mid.setPadding(X(14), 0, X(14), 0);
        LinearLayout chipRow = box(false);
        for (TextView c : chips) { LinearLayout.LayoutParams cl = lp(-2, -2); cl.rightMargin = X(6); chipRow.addView(c, cl); }
        mid.addView(chipRow);
        LinearLayout sliderRow = box(false);
        sliderRow.setGravity(Gravity.CENTER_VERTICAL);
        sliderRow.addView(slider, lpw(44, 1f));
        sliderRow.addView(valueLabel, lp(84, -2));
        mid.addView(sliderRow);
        bar.addView(mid, lpw(-2, 1f));
        bar.addView(captureBtn, lp(R(76), 76));
        put(bar, 0, 368, -1, 112);
        menuLeft = 12; menuBottom = 116; toastTop = lensControls ? 90 : 52;
    }

    // ------------------------------------------------------------------ 2 Camera: the camera's own menu style
    private void layoutCamera(Theme t) {
        LinearLayout rail = box(true);                       // section rail: menu, mode, shutter
        rail.setBackgroundColor(t.pill);
        rail.setGravity(Gravity.CENTER_HORIZONTAL);
        rail.setPadding(0, Y(8), 0, Y(8));
        style(menuBtn, 13, t.text, COND_B, shape(0, t.chipBorder, t.radius));
        rail.addView(menuBtn, lp(52, 52));
        modePill.setPadding(0, 0, 0, 0);
        style(modePill, 15, t.onAccent, COND_B, shape(t.accent, 0, t.radius));
        LinearLayout.LayoutParams mp = lp(52, 52); mp.topMargin = Y(6);
        rail.addView(modePill, mp);
        rail.addView(spacer(), new LinearLayout.LayoutParams(1, 0, 1f));
        captureBtn.setStyle(OverlayViews.CaptureButton.RING, t.text, t.text, 0, 3);
        rail.addView(captureBtn, lp(R(56), 56));
        put(rail, 0, 0, 64, 480);

        LinearLayout panel = box(true);
        panel.setBackgroundColor(t.bar);
        LinearLayout head = box(false);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(X(14), 0, X(14), 0);
        head.addView(text("Develop", 17, t.text, COND_B));
        head.addView(spacer(), lpw(1, 1f));
        style(framePill, 14, t.textDim, COND, null);
        framePill.setPadding(0, 0, 0, 0);
        head.addView(framePill);
        panel.addView(head, lp(-1, 40));
        panel.addView(line(t.chipBorder), lp(-1, 1));
        LinearLayout list = box(true);
        for (int i = 0; i < chips.size(); i++) list.addView(listRow(t, i, 16, COND, true), lp(-1, 42));
        style(pageChip, 16, t.text, COND, null);
        pageChip.setPadding(X(14), 0, X(14), 0);
        pageChip.setGravity(Gravity.CENTER_VERTICAL);
        list.addView(pageChip, lp(-1, 42));
        panel.addView(list, new LinearLayout.LayoutParams(-1, 0, 1f));
        panel.addView(line(t.chipBorder), lp(-1, 1));
        LinearLayout foot = box(true);
        foot.setPadding(X(6), Y(2), X(10), Y(6));
        pills(t, 0, t.textDim, 0, COND, 13, basePill, wbPill, expPill);
        foot.addView(pillRow(basePill, wbPill));
        foot.addView(expPill);
        slider.setStyle(Slider.LINE);
        foot.addView(slider, lp(-1, 40));
        TextView hint = text("‹ › adjust  ·  up/down row  ·  center pos/neg", 12, t.textDim, COND);
        hint.setPadding(X(8), 0, 0, 0);
        foot.addView(hint);
        panel.addView(foot, lp(-1, -2));
        put(panel, 64, 0, 236, 480);
        menuLeft = 70; menuBottom = 8; toastTop = 52;
    }

    /** A list row: name (the row's chip) left, value right; tap selects. */
    private LinearLayout listRow(Theme t, final int i, float size, Typeface tf, boolean longName) {
        LinearLayout r = box(false);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(X(14), 0, X(14), 0);
        TextView name = chips.get(i), val = rowVals.get(i);
        name.setText(longName ? ROW_LONG[i] : ROW_SHORT[i]);
        name.setPadding(0, 0, 0, 0);
        style(name, size, t.text, tf, null);
        style(val, size, t.textDim, tf, null);
        r.addView(name);
        r.addView(spacer(), lpw(1, 1f));
        r.addView(val);
        r.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { selectRow(i); } });
        rowBoxes.set(i, r);
        return r;
    }

    // ------------------------------------------------------------------ 3 Material: chips on top, bottom sheet
    private void layoutMaterial(Theme t) {
        int chip = 0xd9111414;
        pills(t, chip, t.text, 8, null, 13, modePill, framePill, expPill, basePill, wbPill);
        put(pillRow(modePill, framePill), 16, 16, -2, -2);
        put(pillRow(expPill, pageChip), 16, 56, -2, -2);
        LinearLayout topR = pillRow(basePill, wbPill);
        style(menuBtn, 11, t.text, null, shape(chip, 0, 20));
        LinearLayout.LayoutParams mb = lp(R(44), 40); mb.leftMargin = X(8);
        topR.addView(menuBtn, mb);
        putRight(topR, 16, 16, -2, -2);

        LinearLayout sheet = box(true);
        GradientDrawable sd = new GradientDrawable();
        sd.setColor(t.bar);
        float rr = 28;
        sd.setCornerRadii(new float[]{rr * PA, rr, rr * PA, rr, 0, 0, 0, 0});
        sheet.setBackgroundDrawable(sd);
        sheet.setPadding(X(20), Y(10), X(20), Y(14));
        LinearLayout handleRow = box(false);
        handleRow.setGravity(Gravity.CENTER_HORIZONTAL);
        View handle = new View(this);
        handle.setBackgroundDrawable(shape(t.chipBorder, 0, 2));
        handleRow.addView(handle, lp(32, 4));
        sheet.addView(handleRow, lp(-1, -2));
        LinearLayout chipRow = box(false);
        for (TextView c : chips) {
            c.setPadding(X(12), Y(6), X(12), Y(6));
            LinearLayout.LayoutParams cl = lp(-2, -2); cl.rightMargin = X(8);
            chipRow.addView(c, cl);
        }
        LinearLayout.LayoutParams crp = lp(-1, -2); crp.topMargin = Y(10);
        sheet.addView(chipRow, crp);
        LinearLayout row2 = box(false);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout col = box(true);
        LinearLayout labels = box(false);
        rowTitle = text("", 13, t.textDim, null);
        labels.addView(rowTitle);
        labels.addView(spacer(), lpw(1, 1f));
        style(valueLabel, 13, t.textDim, null, null);
        labels.addView(valueLabel);
        labels.addView(text(" · double-tap to reset", 13, t.textDim, null));
        col.addView(labels, lp(-1, -2));
        slider.setStyle(Slider.THICK);
        slider.setColors(0xff3f4947, t.accent, t.accent);
        col.addView(slider, lp(-1, 36));
        row2.addView(col, lpw(-2, 1f));
        captureBtn.setStyle(OverlayViews.CaptureButton.SQUARE, t.accent, t.accent, t.onAccent, 0);
        LinearLayout.LayoutParams cbp = lp(R(72), 72); cbp.leftMargin = X(16);
        row2.addView(captureBtn, cbp);
        LinearLayout.LayoutParams r2p = lp(-1, -2); r2p.topMargin = Y(8);
        sheet.addView(row2, r2p);
        put(sheet, 0, 312, 640, 168);
        menuLeft = 12; menuBottom = 172; toastTop = lensControls ? 96 : 64;   // below the exposure row at y=56
    }

    // ------------------------------------------------------------------ 4 Glass: floating translucent controls
    private void layoutGlass(Theme t) {
        int edge = 0x2effffff;
        LinearLayout seg = box(false);
        seg.setPadding(X(3), Y(3), X(3), Y(3));
        seg.setBackgroundDrawable(shape(t.pill, edge, 18));
        segNeg = button(text("Negative", 14, t.text, null), new View.OnClickListener() { public void onClick(View v) { if (positive) togglePositive(); } });
        segPos = button(text("Positive", 14, t.text, null), new View.OnClickListener() { public void onClick(View v) { if (!positive) togglePositive(); } });
        segNeg.setPadding(X(16), 0, X(16), 0);
        segPos.setPadding(X(16), 0, X(16), 0);
        seg.addView(segNeg, lp(-2, 30));
        seg.addView(segPos, lp(-2, 30));
        putCenter(seg, 14, -2, -2);

        LinearLayout left = box(true);
        pills(t, t.pill, t.text, 14, null, 13, framePill, basePill, wbPill, expPill);
        for (TextView p : new TextView[]{framePill, basePill, wbPill, expPill}) {
            LinearLayout.LayoutParams g = lp(-2, -2); g.bottomMargin = Y(6);
            left.addView(p, g);
        }
        put(left, 16, 16, -2, -2);
        style(menuBtn, 11, t.text, null, shape(t.pill, edge, 20));
        putRight(menuBtn, 16, 14, R(44), 40);

        LinearLayout panel = box(true);
        panel.setBackgroundDrawable(shape(t.bar, 0x29ffffff, 24));
        panel.setPadding(X(16), Y(8), X(16), Y(6));
        LinearLayout labels = box(false);
        for (int i = 0; i < chips.size(); i++) {
            TextView c = chips.get(i);
            c.setText(ROW_NAMES[i].toUpperCase());
            c.setPadding(0, 0, X(14), 0);
            style(c, 13, 0xb3ffffff, BOLD, null);
            labels.addView(c);
        }
        style(pageChip, 13, t.accent, BOLD, null);
        pageChip.setPadding(0, 0, 0, 0);
        labels.addView(pageChip);
        panel.addView(labels, lp(-1, -2));
        style(valueLabel, 22, t.text, BOLD, null);
        valueLabel.setGravity(Gravity.CENTER);
        panel.addView(valueLabel, lp(-1, -2));
        slider.setStyle(Slider.RULER);
        slider.setColors(0x8cffffff, t.accent, t.text);
        panel.addView(slider, lp(-1, 22));
        put(panel, 16, 368, 520, 96);
        captureBtn.setStyle(OverlayViews.CaptureButton.RING, t.text, t.text, 0, 4);
        putRight(captureBtn, 22, 376, R(84), 84);
        menuLeft = 16; menuBottom = 120; toastTop = 60;
    }

    // ------------------------------------------------------------------ 5 Enlarger: easel blades, filter dials, LED
    private void layoutEnlarger(Theme t) {
        int yellow = t.pillText;
        sideBars(t.pill, OverlayViews.SideBars.TICKS, yellow);
        pills(t, 0xd91a1714, yellow, 3, COND_B, 13, framePill, basePill, wbPill, expPill);
        put(pillRow(basePill, wbPill, expPill), 60, 12, -2, -2);
        enlTag = button(text("", 13, t.pill, COND_B), onMode);           // tap: positive <-> negative
        enlTag.setPadding(X(8), Y(3), X(8), Y(3));
        enlTag.setBackgroundDrawable(shape(yellow, 0, 3));
        putRight(enlTag, 60, 12, -2, -2);

        LinearLayout panel = box(false);
        panel.setBackgroundColor(t.bar);
        panel.setGravity(Gravity.CENTER_VERTICAL);
        panel.setPadding(X(18), 0, X(18), 0);
        int[][] knob = {{0xffb6ecf7, 0xff1e9bb8, 0xff0b4e5e}, {0xfffbf3a8, 0xffc9a417, 0xff7a6208}, {0xfff7b3d8, 0xffc2307f, 0xff6d1146}};
        for (int k = 0; k < 3; k++) {
            final int r = ROW_TEMP + k;
            LinearLayout col = box(true);
            col.setGravity(Gravity.CENTER_HORIZONTAL);
            OverlayViews.Dial d = new OverlayViews.Dial(this, knob[k][0], knob[k][1], knob[k][2]);
            d.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { selectRow(r); } });
            dialFor[r] = d;
            col.addView(d, lp(R(72), 72));
            LinearLayout lab = box(false);
            TextView name = chips.get(r), val = rowVals.get(r);
            name.setText(ROW_SHORT[r] + " ");
            name.setPadding(0, 0, 0, 0);
            style(name, 14, t.text, COND_B, null);
            style(val, 14, t.text, COND_B, null);
            lab.addView(name);
            lab.addView(val);
            col.addView(lab);
            LinearLayout.LayoutParams cp = lp(-2, -2); cp.rightMargin = X(14);
            panel.addView(col, cp);
        }
        LinearLayout right = box(true);
        ledText = text("", 26, t.accent, MONO_B);
        ledText.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        ledText.setPadding(X(12), Y(2), X(12), Y(2));
        ledText.setBackgroundDrawable(shape(0xff120806, 0xff4a4d51, 6, 3));
        ledText.setShadowLayer(8, 0, 0, t.accent);
        ledText.setClickable(true);
        ledText.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            int[] order = lensControls ? new int[]{0, 1, 2, 6, 7, 8, 9} : new int[]{0, 1, 2};
            int next = order[0];
            for (int i = 0; i < order.length; i++) if (order[i] == row) next = order[(i + 1) % order.length];
            selectRow(next); } });
        right.addView(ledText, lp(-1, 48));
        slider.setStyle(Slider.LINE);
        slider.setColors(0xff55585c, t.accent, 0xffe6e6e6);
        right.addView(slider, lp(-1, 34));
        LinearLayout btns = box(false);
        style(menuBtn, 15, 0xffe6e6e6, COND_B, shape(0xff3a3d40, t.chipBorder, 6, 2));
        menuBtn.setText("MENU");
        btns.addView(menuBtn, lpw(50, 1f));
        shootText = button(text("EXPOSE", 17, t.onAccent, COND_B), onShoot);
        shootText.setBackgroundDrawable(shape(0xffb0261d, 0xff5c1410, 6, 2));
        LinearLayout.LayoutParams ep = lpw(50, 1.4f); ep.leftMargin = X(10);
        btns.addView(shootText, ep);
        LinearLayout.LayoutParams bp = lp(-1, -2); bp.topMargin = Y(4);
        right.addView(btns, bp);
        panel.addView(right, lpw(-2, 1f));
        put(panel, 0, 300, 640, 180);
        menuLeft = 60; menuBottom = 184; toastTop = 48;
    }

    // ------------------------------------------------------------------ 6 Light table: film edges, sticky notes
    private void layoutLightTable(Theme t) {
        sideBars(t.chipBorder, OverlayViews.SideBars.SPROCKETS, 0xffd8ccb0);
        pills(t, 0xd9151210, t.pillText, 2, MONO_B, 12, framePill, expPill, wbPill);
        put(pillRow(framePill, expPill), 60, 10, -2, -2);
        baseMark = text("", 22, t.accent, MARKER);
        rotate(baseMark, -6);
        putRight(baseMark, 66, 6, -2, -2);

        LinearLayout notes = box(true);
        LinearLayout row1 = box(false), row2 = box(false);
        int[] r1 = {0, 1, 2, 6, 7}, r2 = {3, 4, 5, 8, 9};
        float rot = -1.5f;
        for (int k = 0; k < 2; k++) {
            LinearLayout rowBox = k == 0 ? row1 : row2;
            for (int i : (k == 0 ? r1 : r2)) {
                LinearLayout n = note(t, i);
                rotate(n, rot);
                rot = -rot * 0.8f;
                LinearLayout.LayoutParams np = lp(-2, -2); np.rightMargin = X(8);
                rowBox.addView(n, np);
            }
        }
        style(modePill, 17, t.text, MARKER, shape(t.pill, 0, 2));
        modePill.setPadding(X(10), Y(5), X(10), Y(5));
        rotate(modePill, 1f);
        row1.addView(modePill);
        style(menuBtn, 17, t.text, MARKER, shape(t.pill, 0, 2));
        menuBtn.setPadding(X(10), Y(5), X(10), Y(5));
        menuBtn.setText("menu");
        rotate(menuBtn, -1f);
        row2.addView(menuBtn);
        style(pageChip, 17, t.text, MARKER, shape(t.pill, 0, 2));
        pageChip.setPadding(X(10), Y(5), X(10), Y(5));
        LinearLayout.LayoutParams pp = lp(-2, -2); pp.leftMargin = X(8);
        row2.addView(pageChip, pp);
        notes.addView(row1);
        LinearLayout.LayoutParams r2p = lp(-2, -2); r2p.topMargin = Y(8);
        notes.addView(row2, r2p);
        put(notes, 60, 316, 440, -2);

        captureBtn.setStyle(OverlayViews.CaptureButton.LOUPE, 0xff4a3c2c, 0xff2a2118, t.text, 6);
        putRight(captureBtn, 60, 316, R(84), 84);

        LinearLayout strip = box(false);
        strip.setBackgroundColor(t.bar);
        strip.setGravity(Gravity.CENTER_VERTICAL);
        strip.setPadding(X(7), Y(2), X(12), Y(2));
        style(wbPill, 13, t.pillText, MONO_B, null);
        strip.addView(wbPill);
        slider.setStyle(Slider.LINE);
        slider.setColors(0xff5a4a38, t.accent, t.text);
        strip.addView(slider, lpw(-1, 1f));
        style(valueLabel, 16, t.text, MONO_B, null);
        strip.addView(valueLabel, lp(84, -2));
        put(strip, 50, 420, 540, 50);
        menuLeft = 60; menuBottom = 64; toastTop = 52;
    }

    /** A sticky note for a row: "black 791" in a marker hand; the selected one is circled in red (styleChips). */
    private LinearLayout note(Theme t, final int i) {
        LinearLayout n = box(false);
        n.setPadding(X(9), Y(5), X(9), Y(5));
        TextView name = chips.get(i), val = rowVals.get(i);
        name.setText(ROW_NAMES[i].toLowerCase() + " ");
        name.setPadding(0, 0, 0, 0);
        style(name, 17, t.text, MARKER, null);
        style(val, 17, t.text, MARKER, null);
        n.addView(name);
        n.addView(val);
        n.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { selectRow(i); } });
        name.setClickable(false);
        rowBoxes.set(i, n);
        return n;
    }

    // ------------------------------------------------------------------ 7 Scope: HUD, readout panel, histogram
    private void layoutScope(Theme t) {
        sideBars(0xff000000, OverlayViews.SideBars.SCALE, 0xff2c2c2c);
        LinearLayout hud = box(false);
        pills(t, 0xb3000000, t.accent, 0, MONO, 12, modePill, framePill, expPill);
        for (TextView p : new TextView[]{modePill, framePill, expPill}) {
            p.setPadding(X(6), Y(2), X(6), Y(2));
            hud.addView(p);
        }
        put(hud, 56, 6, -2, -2);

        LinearLayout side = box(true);
        side.setBackgroundColor(t.bar);
        side.setPadding(X(10), Y(8), X(10), Y(8));
        side.addView(text("LEVELS (IN 0–1023)", 11, t.textDim, MONO));
        for (int i = 0; i < 3; i++) side.addView(scopeRow(t, i), lp(-1, 22));
        side.addView(text("COLOR", 11, t.textDim, MONO), topMargin(6));
        for (int i = 3; i < 6; i++) side.addView(scopeRow(t, i), lp(-1, 22));
        if (lensControls) {
            side.addView(text("EXPOSURE", 11, t.textDim, MONO), topMargin(6));
            for (int i = 6; i < 10; i++) side.addView(scopeRow(t, i), lp(-1, 22));
        }
        side.addView(text("BASE", 11, t.textDim, MONO), topMargin(6));
        pills(t, 0, t.text, 0, MONO, 12, basePill, wbPill);
        basePill.setPadding(0, 0, 0, 0);
        wbPill.setPadding(0, 0, 0, 0);
        side.addView(basePill);
        side.addView(wbPill);
        side.addView(spacer(), new LinearLayout.LayoutParams(1, 0, 1f));
        slider.setStyle(Slider.FLAT);
        slider.setColors(t.chipBorder, t.accent, t.accent);
        side.addView(slider, lp(-1, 30));
        put(side, 470, 0, 170, 344);

        LinearLayout bottom = box(false);
        bottom.setBackgroundColor(t.bar);
        bottom.setPadding(X(10), Y(8), X(10), Y(8));
        histogram = new OverlayViews.Histogram(this);
        histogram.setColors(0xff222222, t.textDim);
        histogram.setBins(lastHist, lastHistName == null ? null : "LAST CAPTURE " + lastHistName + " · RGB");
        bottom.addView(histogram, lpw(-1, 1f));
        LinearLayout btns = box(true);
        shootText = button(text("● REC", 16, t.text, MONO_B), onShoot);
        shootText.setBackgroundDrawable(shape(0xff111111, t.text, 0, 2));
        btns.addView(shootText, lp(112, 66));
        style(menuBtn, 13, t.accent, MONO_B, shape(0, t.accent, 0, 1));
        menuBtn.setText("MENU");
        LinearLayout.LayoutParams mp = lp(112, 40); mp.topMargin = Y(6);
        btns.addView(menuBtn, mp);
        LinearLayout.LayoutParams bp = lp(-2, -1); bp.leftMargin = X(10);
        bottom.addView(btns, bp);
        put(bottom, 0, 344, 640, 136);
        menuLeft = 56; menuBottom = 140; toastTop = 40;
    }

    private LinearLayout scopeRow(Theme t, final int i) {
        LinearLayout r = box(false);
        r.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = chips.get(i), val = rowVals.get(i);
        name.setPadding(0, 0, 0, 0);
        style(name, 13, t.text, MONO, null);
        style(val, 13, t.text, MONO, null);
        r.addView(name);
        r.addView(spacer(), lpw(1, 1f));
        r.addView(val);
        r.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { selectRow(i); } });
        rowBoxes.set(i, r);
        return r;
    }

    // ------------------------------------------------------------------ 8 Safelight: huge targets, red only
    private void layoutSafelight(Theme t) {
        int red = t.accent;
        pills(t, 0xcc000000, red, 4, BOLD, 13, framePill, basePill, wbPill, expPill);
        put(pillRow(framePill, basePill, wbPill, expPill), 56, 10, -2, -2);

        LinearLayout bottom = box(false);
        bottom.setBackgroundColor(t.bar);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        bottom.setPadding(X(16), 0, X(16), 0);
        TextView minus = button(text("−", 40, red, BOLD), new View.OnClickListener() { public void onClick(View v) { if (!menuOpen) stepRow(-1); } });
        minus.setBackgroundDrawable(shape(0xff000000, red, 14, 3));
        bottom.addView(minus, lp(80, 72));
        LinearLayout mid = box(true);
        mid.setGravity(Gravity.CENTER);
        rowTitle = text("", 15, red, BOLD);
        rowTitle.setGravity(Gravity.CENTER);
        mid.addView(rowTitle);
        style(valueLabel, 34, red, BOLD, null);
        valueLabel.setGravity(Gravity.CENTER);
        valueLabel.setLongClickable(true);
        valueLabel.setOnLongClickListener(new View.OnLongClickListener() { public boolean onLongClick(View v) { resetRow(); return true; } });
        mid.addView(valueLabel);
        slider.setStyle(Slider.FLAT);
        slider.setColors(0xff5a1410, red, red);
        mid.addView(slider, lp(-1, 22));
        bottom.addView(mid, lpw(-2, 1f));
        TextView plus = button(text("+", 40, red, BOLD), new View.OnClickListener() { public void onClick(View v) { if (!menuOpen) stepRow(1); } });
        plus.setBackgroundDrawable(shape(0xff000000, red, 14, 3));
        bottom.addView(plus, lp(80, 72));
        put(bottom, 0, 376, 490, 104);

        LinearLayout col = box(true);
        col.setBackgroundColor(t.bar);
        col.setPadding(X(12), Y(14), X(14), Y(14));
        TextView next = button(text("NEXT ROW", 18, red, BOLD), new View.OnClickListener() { public void onClick(View v) { selectRow(row + 1); } });
        next.setBackgroundDrawable(shape(0xff000000, red, 14, 3));
        col.addView(next, lp(-1, 64));
        style(modePill, 18, red, BOLD, shape(0xff000000, red, 14, 3));
        modePill.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams g1 = lp(-1, 64); g1.topMargin = Y(12);
        col.addView(modePill, g1);
        style(menuBtn, 18, red, BOLD, shape(0xff000000, red, 14, 3));
        menuBtn.setText("MENU");
        LinearLayout.LayoutParams g2 = lp(-1, 64); g2.topMargin = Y(12);
        col.addView(menuBtn, g2);
        shootText = button(text("SHOOT", 22, 0xff000000, BOLD), onShoot);
        shootText.setBackgroundDrawable(shape(red, 0, 14));
        LinearLayout.LayoutParams g3 = new LinearLayout.LayoutParams(-1, 0, 1f); g3.topMargin = Y(12);
        col.addView(shootText, g3);
        put(col, 490, 0, 150, 480);
        menuLeft = 56; menuBottom = 108; toastTop = 52;
    }

    /** Selection highlight per layout (and which rows show: the color page or, with Lens controls, exposure). */
    private void styleChips() {
        Theme t = themes.get(themeIdx);
        boolean expPage = row >= ROW_EXP;
        for (int i = 0; i < chips.size(); i++) {
            TextView c = chips.get(i), v = rowVals.get(i);
            View box = rowBoxes.get(i);
            boolean sel = i == row;
            boolean vis = "scope".equals(layout) ? (i < ROW_EXP || lensControls) : (i >= ROW_EXP) == expPage;
            if ("enlarger".equals(layout)) vis = true;
            box.setVisibility(vis ? View.VISIBLE : View.GONE);
            if ("camera".equals(layout)) {
                box.setBackgroundColor(sel ? t.accent : 0);
                c.setTextColor(sel ? t.onAccent : t.text);
                v.setTextColor(sel ? t.onAccent : t.textDim);
                c.setTypeface(sel ? COND_B : COND);
                v.setTypeface(sel ? COND_B : COND);
            } else if ("glass".equals(layout)) {
                c.setTextColor(sel ? t.accent : 0xb3ffffff);
            } else if ("lighttable".equals(layout)) {
                box.setBackgroundDrawable(shape(t.pill, sel ? t.accent : 0, 2, 3));
            } else if ("scope".equals(layout)) {
                c.setText((sel ? "› " : "  ") + ROW_SHORT[i]);
                c.setTextColor(sel ? t.accent : t.text);
                v.setTextColor(sel ? t.accent : t.text);
            } else if ("enlarger".equals(layout)) {
                c.setTextColor(sel ? t.accent : t.text);
                v.setTextColor(sel ? t.accent : t.text);
                if (dialFor[i] != null) dialFor[i].setSelected(sel, t.accent);
            } else if (!"safelight".equals(layout)) {      // minimal, material: chips
                float r = "material".equals(layout) ? 8 : Math.min(8, t.radius);
                c.setTextSize(sp("material".equals(layout) ? 14 : 13));
                c.setTextColor(sel ? t.onAccent : ("material".equals(layout) ? t.text : t.textDim));
                c.setBackgroundDrawable(sel ? shape(t.accent, 0, r) : shape(0, t.chipBorder, r));
            }
        }
        pageChip.setVisibility(lensControls && !"scope".equals(layout) ? View.VISIBLE : View.GONE);
        pageChip.setText("lighttable".equals(layout) ? (expPage ? "‹ color" : "exposure ›") : expPage ? "‹ Color" : "Exposure ›");
        if ("minimal".equals(layout) || "material".equals(layout)) {
            pageChip.setTextSize(sp(13));
            pageChip.setTextColor(t.text);
            pageChip.setBackgroundDrawable(shape(0, t.chipBorder, "material".equals(layout) ? 8 : Math.min(8, t.radius)));
        }
    }

    /** RGB histogram (64 bins) of a capture, for the Scope layout. Worker thread. */
    private void updateHistogram(File jpg) {
        if (!"scope".equals(layout) || jpg == null) return;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(jpg.getAbsolutePath(), o);
            o.inJustDecodeBounds = false;
            o.inSampleSize = Math.max(1, o.outWidth / 320);
            Bitmap bm = BitmapFactory.decodeFile(jpg.getAbsolutePath(), o);
            if (bm == null) return;
            int w = bm.getWidth(), h = bm.getHeight();
            int[] px = new int[w * h];
            bm.getPixels(px, 0, w, 0, 0, w, h);
            bm.recycle();
            int[][] b = new int[3][64];
            for (int c : px) { b[0][((c >> 16) & 255) >> 2]++; b[1][((c >> 8) & 255) >> 2]++; b[2][(c & 255) >> 2]++; }
            lastHist = b;
            lastHistName = jpg.getName();
            ui.post(new Runnable() { public void run() {
                if (histogram != null) histogram.setBins(lastHist, "LAST CAPTURE " + lastHistName + " · RGB"); } });
        } catch (Throwable t) { err("histogram", t); }
    }

    private int rowCount() { return lensControls ? ROW_NAMES.length : ROW_EXP; }

    private void showToast(final String s) {
        out("toast: " + s);
        ui.post(new Runnable() {
            public void run() {
                toast.setText(s);
                toast.setVisibility(View.VISIBLE);
                ui.removeCallbacks(hideToast);
                ui.postDelayed(hideToast, 5000);
            }
        });
    }

    private final Runnable hideToast = new Runnable() { public void run() { toast.setVisibility(View.GONE); } };

    private void refreshPills() {
        ui.post(new Runnable() {
            public void run() {
                modePill.setText(positive ? "POS" : "NEG");
                framePill.setText(busy ? "Working…" : capturing ? "Saving…" : live ? "Live" : "Starting…");
                String film = stock.length() == 0 ? "" : stock.replaceFirst("^(Kodak|Fujifilm) ", "") + " · ";
                basePill.setText(film + (wbActive ? "Base set" : "Base: not set"));
                wbPill.setText(wbActive ? temp + " K · " + shiftLabel() : "Camera WB");
                captureBtn.setBusy(capturing || busy);
                expPill.setVisibility(lensControls && live ? View.VISIBLE : View.GONE);
                if (lensControls) expPill.setText(exposure.summary());
                // layout-specific status
                if (segPos != null) {
                    Theme t = themes.get(themeIdx);
                    segPos.setBackgroundDrawable(positive ? shape(0xebffffff, 0, Y(15)) : null);
                    segPos.setTextColor(positive ? 0xff111111 : 0xd9ffffff);
                    segNeg.setBackgroundDrawable(positive ? null : shape(0xebffffff, 0, Y(15)));
                    segNeg.setTextColor(positive ? 0xd9ffffff : 0xff111111);
                }
                if (baseMark != null) baseMark.setText(wbActive ? "base set" : "no base");
                if (enlTag != null) enlTag.setText((positive ? "POSITIVE" : "NEGATIVE") + " · " + framePill.getText().toString().toUpperCase());
                if (shootText != null) {
                    alpha(shootText, capturing || busy ? 0.5f : 1f);
                    if ("safelight".equals(layout)) shootText.setText(capturing ? "SAVING" : busy ? "WORKING" : "SHOOT");
                }
            }
        });
    }

    private String shiftLabel() {
        String ab = shiftAB == 0 ? "" : (shiftAB > 0 ? "B" : "A") + Math.abs(shiftAB);
        String gm = shiftGM == 0 ? "" : (shiftGM > 0 ? "M" : "G") + Math.abs(shiftGM);
        String s = (ab + " " + gm).trim();
        return s.length() == 0 ? "neutral" : s;
    }

    // ------------------------------------------------------------------ rows
    private void selectRow(int r) {
        if (menuOpen) return;
        row = (r + rowCount()) % rowCount();
        refreshRow();
    }

    private String rowValue() { return rowValue(row); }

    private String rowValue(int row) {
        if (row >= ROW_EXP) { try { return exposure.label(row - ROW_EXP); } catch (Throwable t) { return "–"; } }
        switch (row) {
            case ROW_BLACK: return String.valueOf(inHi);
            case ROW_WHITE: return String.valueOf(inLo);
            case ROW_GAMMA: return String.format("%.2f", gammaX100 / 100.0);
            case ROW_TEMP: return wbActive ? temp + "K" : "cam";
            case ROW_AB: return (shiftAB > 0 ? "B" : shiftAB < 0 ? "A" : "") + Math.abs(shiftAB);
            default: return (shiftGM > 0 ? "M" : shiftGM < 0 ? "G" : "") + Math.abs(shiftGM);
        }
    }

    private int[] sliderRange() { return sliderRange(row); }

    private int[] sliderRange(int row) {   // {max, value}
        if (row >= ROW_EXP) return exposure.range(row - ROW_EXP);
        switch (row) {
            case ROW_BLACK: return new int[]{127, inHi / 8};
            case ROW_WHITE: return new int[]{127, inLo / 8};
            case ROW_GAMMA: return new int[]{40, (gammaX100 - 50) / 5};
            case ROW_TEMP: return new int[]{74, (temp - 2500) / 100};
            case ROW_AB: return new int[]{64, shiftAB + 32};
            default: return new int[]{64, shiftGM + 32};
        }
    }

    private void refreshRow() {
        final int[] r = sliderRange();
        final String v = rowValue();
        ui.post(new Runnable() {
            public void run() {
                slider.setRange(r[0], r[1]);
                valueLabel.setText(v);
                refreshRowValues();
                styleChips();
            }
        });
        refreshPills();
    }

    /** Every row's value where the layout lists them, the dials, the LED and the row title. UI thread. */
    private void refreshRowValues() {
        for (int i = 0; i < rowVals.size(); i++) {
            rowVals.get(i).setText(rowValue(i));
            if (dialFor[i] != null) { int[] r = sliderRange(i); dialFor[i].setFraction(r[1] / (float) Math.max(1, r[0])); }
        }
        if (ledText != null) ledText.setText(ROW_SHORT[row] + " " + rowValue());
        if (rowTitle != null) rowTitle.setText("safelight".equals(layout) ? ROW_LONG[row].toUpperCase() : ROW_LONG[row]);
    }

    private void setRowFromSlider(int p) {
        if (busyNow()) { refreshRow(); return; }               // slider back to the value in use
        if (row >= ROW_EXP) { exposure.setFromSlider(row - ROW_EXP, p); return; }   // label follows the camera's reply
        switch (row) {
            case ROW_BLACK: inHi = Math.max(inLo + 8, Math.min(1023, p * 8 + 7)); requestCurve(); break;
            case ROW_WHITE: inLo = Math.min(inHi - 8, p * 8); requestCurve(); break;
            case ROW_GAMMA: gammaX100 = 50 + 5 * p; requestCurve(); break;
            case ROW_TEMP: temp = 2500 + 100 * p; requestWb(); break;
            case ROW_AB: shiftAB = p - 32; requestWb(); break;
            default: shiftGM = p - 32; requestWb(); break;
        }
        ui.post(new Runnable() { public void run() { valueLabel.setText(rowValue()); refreshRowValues(); } });
        refreshPills();
    }

    private void stepRow(int dir) {
        if (row >= ROW_EXP) { if (!busyNow()) exposure.step(row - ROW_EXP, dir); return; }
        int[] r = sliderRange();
        int v = Math.max(0, Math.min(r[0], r[1] + dir));
        setRowFromSlider(v);
        refreshRow();
    }

    private void resetRow() {
        if (busyNow()) return;
        if (row >= ROW_EXP) { exposure.reset(row - ROW_EXP); return; }
        switch (row) {
            case ROW_BLACK: inHi = 1023; requestCurve(); break;
            case ROW_WHITE: inLo = 0; requestCurve(); break;
            case ROW_GAMMA: gammaX100 = 85; requestCurve(); break;
            // one row only (0.16 reset all three WB rows): Temp back to 5500 K, a shift back to 0. Back to the
            // camera's own WB only when nothing is left to apply.
            case ROW_TEMP: temp = 5500; resetWbRow(); break;
            case ROW_AB: shiftAB = 0; resetWbRow(); break;
            default: shiftGM = 0; resetWbRow(); break;
        }
        out("reset " + ROW_NAMES[row]);
        refreshRow();
    }

    // ------------------------------------------------------------------ menu
    private interface Action { void run(); }

    private final List<Action> menuActions = new ArrayList<Action>();

    private void addMenu(String label, Action a) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setPadding(14, 9, 14, 9);
        final int idx = menuItems.size();
        t.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { menuSel = idx; activateMenu(); } });
        menuPanel.addView(t, new LinearLayout.LayoutParams(-1, -2));
        menuItems.add(t);
        menuActions.add(a);
    }

    private void rebuildMenu() {
        menuPanel.removeAllViews();
        menuItems.clear();
        menuActions.clear();
        addMenu("Calibrate film base", new Action() { public void run() { runAsync(new Runnable() { public void run() { calibrateBase(); } }); } });
        addMenu("Check alignment", new Action() { public void run() { runAsync(new Runnable() { public void run() { checkAlignment(); } }); } });
        addMenu("Review captures", new Action() { public void run() {
            if (capturing || busy) showToast("Busy, try again in a moment"); else openReview(); } });
        addMenu("Film: " + (stock.length() == 0 ? (films.isEmpty() ? "none saved yet" : "none") : stock), new Action() { public void run() {
            if (busyNow()) return;
            if (films.isEmpty()) { showToast("No saved films: Calibrate film base saves one"); return; }
            int i = -1;
            for (int k = 0; k < films.size(); k++) if (films.get(k).optString("name").equals(stock)) i = k;
            selectFilm(i + 1 < films.size() ? films.get(i + 1) : null);
            menuOpen = true; menuScroll.setVisibility(View.VISIBLE); rebuildMenu(); } });   // stay in the menu to keep cycling
        addMenu("Save: " + SAVE_NAMES[saveMode], new Action() { public void run() {
            if (busyNow()) return;
            saveMode = (saveMode + 1) % 3; savePrefs(); setParams("storage-fmt", SAVE_FMT[saveMode]);
            showToast("Save: " + SAVE_NAMES[saveMode] + (saveMode == 1 ? " (no sidecars: no RAW)" : ""));
            menuOpen = true; menuScroll.setVisibility(View.VISIBLE); rebuildMenu(); } });
        addMenu("Sidecars: " + Sidecars.describe(sidecarMode), new Action() { public void run() {
            int i = 0;
            for (int k = 0; k < SIDECAR_CYCLE.length; k++) if (SIDECAR_CYCLE[k] == sidecarMode) i = k;
            sidecarMode = SIDECAR_CYCLE[(i + 1) % SIDECAR_CYCLE.length]; savePrefs();
            showToast("Sidecars: " + Sidecars.describe(sidecarMode)
                    + (sidecarMode != 0 && !(wbActive && baseCodes[1] > 0) ? " (calibrate the film base first)" : ""));
            menuOpen = true; menuScroll.setVisibility(View.VISIBLE); rebuildMenu(); } });
        addMenu("Guides: " + (guidesOn ? "on" : "off"), new Action() { public void run() {
            guidesOn = !guidesOn; guides.setVisibility(guidesOn ? View.VISIBLE : View.GONE); savePrefs(); } });
        addMenu("Capture delay: " + delaySec + " s", new Action() { public void run() { delaySec = delaySec == 0 ? 2 : 0; savePrefs(); } });
        addMenu("Silent shutter: " + (silent ? "on" : "off"), new Action() { public void run() {
            if (busyNow()) return;
            silent = !silent; savePrefs(); setParams("silent-shutter-mode", silent ? "true" : "false"); } });
        addMenu("Lens controls: " + (lensControls ? "on" : "off (manual lens)"), new Action() { public void run() {
            if (busyNow()) return;
            lensControls = !lensControls; savePrefs();
            if (lensControls) {
                synchronized (MainActivity.this) { if (cameraEx != null) exposure.attach(cameraEx, true); }
            } else {
                exposure.detach();
                if (row >= ROW_EXP) row = ROW_BLACK;
            }
            buildOverlay();                       // Scope lists the exposure rows; the toast clears the exposure row
            if (lensControls) showToast(exposure.electronicLens() ? "Lens controls for " + exposure.lensName() + ": tap Exposure ›"
                    : "No electronic lens found: aperture needs a lens with contacts"); } });
        addMenu("Controls: " + (autoHide ? "hide when idle" : "always shown"), new Action() { public void run() {
            autoHide = !autoHide; savePrefs(); poke(); } });
        addMenu("Circle shape: " + aspectPct + "% wide", new Action() { public void run() {
            if (busyNow()) return;
            aspectPct = aspectPct <= 75 ? 100 : aspectPct - 5; savePrefs(); applyAspect();
            showToast("Circle shape " + aspectPct + "%: pick what looks round"); } });
        if (BuildOptions.THEMES) addMenu("Theme: " + themes.get(themeIdx).name, new Action() { public void run() {
            themeIdx = (themeIdx + 1) % themes.size(); themeKey = themeKey(themes.get(themeIdx)); savePrefs(); buildOverlay();
            showToast("Theme " + themes.get(themeIdx).name + " (" + themes.get(themeIdx).source + ")"); } });
        addMenu("Flip display: " + (flipMode == 1 ? "on" : "off"), new Action() { public void run() {
            flipMode = 1 - flipMode; savePrefs(); applyWindowFlip(); } });
        addMenu("Develop newest frame", new Action() { public void run() { runAsync(new Runnable() { public void run() { developNewest(); } }); } });
        addMenu(logScroll.getVisibility() == View.VISIBLE ? "Hide log" : "Show log", new Action() { public void run() {
            logScroll.setVisibility(logScroll.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            scrollLogToEnd(); } });
        addMenu("Reset roll (levels + WB)", new Action() { public void run() {
            if (busyNow()) return;
            inLo = 0; inHi = 1023; gammaX100 = 85; wbActive = false; temp = 5500; shiftAB = 0; shiftGM = 0;
            java.util.Arrays.fill(baseCodes, 0);
            stock = "";                                         // saved films stay; Menu › Film loads one again
            restoreWbOnly(); requestCurve(); saveRoll(); refreshRow(); refreshPills();
            showToast(films.isEmpty() ? "Roll reset" : "Roll reset: Menu › Film loads a saved base"); } });
        addMenu("Exit", new Action() { public void run() { exitApp(); } });
        menuSel = Math.min(menuSel, menuItems.size() - 1);
        if (themes != null) styleMenu();
        fixAspect(menuPanel);
    }

    private void styleMenu() {
        Theme t = themes.get(themeIdx);
        for (int i = 0; i < menuItems.size(); i++) {
            TextView m = menuItems.get(i);
            boolean sel = i == menuSel;
            m.setTextSize(sp(15));
            m.setTextColor(sel ? t.onAccent : t.text);
            m.setBackgroundDrawable(sel ? shape(t.accent, 0, Math.min(8, t.radius)) : null);
        }
        menuScroll.post(new Runnable() { public void run() { scrollMenuToCursor(); } });
    }

    /** Scrolls the menu just enough that the selected item is fully visible. */
    private void scrollMenuToCursor() {
        if (menuSel < 0 || menuSel >= menuItems.size()) return;
        View v = menuItems.get(menuSel);
        int top = v.getTop() - 8, bottom = v.getBottom() + 8, y = menuScroll.getScrollY(), h = menuScroll.getHeight();
        if (h <= 0) return;
        if (top < y) menuScroll.scrollTo(0, Math.max(0, top));
        else if (bottom > y + h) menuScroll.scrollTo(0, bottom - h);
    }

    private void toggleMenu() {
        menuOpen = !menuOpen;
        if (menuOpen) rebuildMenu();
        menuScroll.setVisibility(menuOpen ? View.VISIBLE : View.GONE);
    }

    private void activateMenu() {
        Action a = menuActions.get(menuSel);
        out("menu: " + menuItems.get(menuSel).getText());
        menuOpen = false;
        menuScroll.setVisibility(View.GONE);
        a.run();
    }

    private void runAsync(final Runnable r) {
        if (busyNow()) return;
        busy = true;                                        // set here (UI thread), so no input slips in before the worker
        refreshPills();
        new Thread(new Runnable() { public void run() {
            try { r.run(); } catch (Throwable t) { err("action", t); showToast("Failed: " + t.getMessage()); }
            finally { busy = false; refreshPills(); }
        } }).start();
    }

    // ================================================================== input
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent e) {
        poke();
        int scan = e.getScanCode();
        boolean play = scan == com.sony.scalar.sysutil.ScalarInput.ISV_KEY_PLAY;
        if (reviewOpen) {
            boolean[] k = fourWay(scan, keyCode);                    // the four-way keys follow the flipped screen
            boolean fwd = dialNext(scan) || k[3] || k[1];             // right or down
            boolean back = dialPrev(scan) || k[2] || k[0];            // left or up
            if (fwd) reviewStep(+1);
            else if (back) reviewStep(-1);
            else if (isHalfPress(scan)) return true;
            else closeReview();
            return true;
        }
        if (play) { if (!menuOpen && !capturing && !busy) openReview(); return true; }
        if (isMenuOrBack(scan) || keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_BACK) { toggleMenu(); return true; }
        if (isEnter(scan) || keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            if (menuOpen) activateMenu();
            else togglePositive();
            return true;
        }
        if (isShutter(scan)) { cancelRefocus(); onShutterAction(); return true; }
        if (isHalfPress(scan)) {                            // focus again (autofocus lens in AF; manual: nothing to do)
            // The body sends several key-downs per half-press, and a full press starts with one: focus once per press,
            // and with focus held only refocus on a deliberate half-press (held 0.7 s without shooting).
            if (cameraEx != null && !busy && !capturing && !afPending && !refocusQueued
                    && (exposure.electronicLens() || exposure.lensAnswering(cameraEx))) {
                if (focusHeld) { refocusQueued = true; ui.postDelayed(refocus, 700); }
                else halfPressFocus();
            }
            return true;
        }
        // With Flip on the screen is upside down, so the four-way keys follow what the screen shows: the key at
        // the top of the camera body (now at the bottom of the picture) moves down. The dials are not flipped.
        boolean[] k = fourWay(scan, keyCode);
        boolean up = k[0], down = k[1], left = k[2], right = k[3];
        if (up) {
            if (menuOpen) { menuSel = (menuSel + menuItems.size() - 1) % menuItems.size(); styleMenu(); } else selectRow(row - 1);
            return true;
        }
        if (down) {
            if (menuOpen) { menuSel = (menuSel + 1) % menuItems.size(); styleMenu(); } else selectRow(row + 1);
            return true;
        }
        // Dials only here: 0.35's isNext/isPrev also matched the left/right keys, which skipped the Flip swap above, so with
        // Flip on the right key stepped up like the left one (0.35: "aperture only goes up with the d-pad").
        if (right || dialNext(scan)) { if (!menuOpen) stepRow(+1); return true; }
        if (left || dialPrev(scan)) { if (!menuOpen) stepRow(-1); return true; }
        return super.onKeyDown(keyCode, e);
    }

    /** {up, down, left, right} as the screen shows them: swapped when Flip is on. Shared by live view and review. */
    private boolean[] fourWay(int scan, int keyCode) {
        boolean up = scan == com.sony.scalar.sysutil.ScalarInput.ISV_KEY_UP || keyCode == KeyEvent.KEYCODE_DPAD_UP;
        boolean down = scan == com.sony.scalar.sysutil.ScalarInput.ISV_KEY_DOWN || keyCode == KeyEvent.KEYCODE_DPAD_DOWN;
        boolean left = scan == com.sony.scalar.sysutil.ScalarInput.ISV_KEY_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_LEFT;
        boolean right = scan == com.sony.scalar.sysutil.ScalarInput.ISV_KEY_RIGHT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT;
        if (flipMode == 1) return new boolean[]{down, up, right, left};
        return new boolean[]{up, down, left, right};
    }

    private static boolean dialNext(int scan) {
        return scan == com.sony.scalar.sysutil.ScalarInput.ISV_DIAL_1_CLOCKWISE
                || scan == com.sony.scalar.sysutil.ScalarInput.ISV_DIAL_2_CLOCKWISE;
    }

    private static boolean dialPrev(int scan) {
        return scan == com.sony.scalar.sysutil.ScalarInput.ISV_DIAL_1_COUNTERCW
                || scan == com.sony.scalar.sysutil.ScalarInput.ISV_DIAL_2_COUNTERCW;
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent e) {
        if (isHalfPress(e.getScanCode())) {                 // as PMCADemo: focus is held only while half-pressed
            cancelRefocus();
            if (afPending && cameraEx != null && !capturing) {
                afPending = false;
                afToken++;                                  // its callback (if any) is ignored
                try { cameraEx.getNormalCamera().cancelAutoFocus(); } catch (Throwable t) { err("cancel autofocus", t); }
                if (focusHeld) setParams("focus-mode", "manual");   // released early: keep the lens where it is
            }
            return true;
        }
        return super.onKeyUp(keyCode, e);
    }

    private void exitApp() {
        if (capturing || busy) { showToast("Still saving, try again in a moment"); return; }
        out("exit requested, " + now());
        unflipForExit();
        finish();
    }

    // ================================================================== flip (window rotation; see probe5-8.md)
    private void applyWindowFlip() {
        try {
            setRequestedOrientation(flipMode == 1 ? 8 /* REVERSE_LANDSCAPE, API 9 */
                    : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
        } catch (Throwable t) { err("flip", t); }
    }

    private void unflipForExit() {
        try { setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE); } catch (Throwable ignored) {}
    }

    // ================================================================== prefs + roll profile (8.3 names)
    private void loadPrefs() {
        try {
            android.content.SharedPreferences p = getSharedPreferences("fi", MODE_PRIVATE);
            int old = p.getInt("flip", 0);
            flipMode = p.getInt("flip2", old == 1 || old == 2 ? 1 : 0);
            guidesOn = p.getBoolean("guides", false);
            delaySec = p.getInt("delay", 0);
            silent = p.getBoolean("silent", false);
            saveMode = Math.max(0, Math.min(2, p.getInt("save", 0)));
            sidecarMode = p.getInt("sidecars", 0);
            themeIdx = p.getInt("theme", 0);                           // older builds: list index (see themeKey)
            themeKey = p.getString("themeKey", null);
            lensControls = p.getBoolean("lens", false);
            autoHide = p.getBoolean("autohide", true);
            aspectPct = p.getInt("aspect2", 80);                       // owner: 80% looks round (0.20)
            calTemp = p.getInt("calTemp", 0);
            calGm = p.getInt("calGm", 0);
        } catch (Throwable ignored) {}
    }

    private static String themeKey(Theme t) { return t.source + "/" + t.name; }

    private void savePrefs() {
        try {
            getSharedPreferences("fi", MODE_PRIVATE).edit().putInt("flip2", flipMode).putBoolean("guides", guidesOn)
                    .putInt("delay", delaySec).putBoolean("silent", silent)
                    .putString("themeKey", themeKey).putBoolean("lens", lensControls).putBoolean("autohide", autoHide).putInt("aspect2", aspectPct)
                    .putInt("calTemp", calTemp).putInt("calGm", calGm)
                    .putInt("save", saveMode).putInt("sidecars", sidecarMode).commit();
        } catch (Throwable ignored) {}
    }

    private File rollFile() { return new File(card, "FILMINV/ROLL.TXT"); }

    private File filmsFile() { return new File(card, "FILMINV/FILMS.TXT"); }

    private void loadFilms() {
        films.clear();
        filmsBroken = false;
        try {
            File f = filmsFile();
            if (f.exists() || recoverTmp(f)) {
                org.json.JSONArray a = new JSONObject(readText(f, 64 * 1024)).getJSONArray("films");
                for (int i = 0; i < a.length(); i++) films.add(a.getJSONObject(i));
            }
        } catch (Throwable t) {
            // Keep the file as it is (it may be a hand edit with a typo): no film is saved over it until it is fixed.
            err("load films", t);
            films.clear();
            filmsBroken = true;
            showToast("FILMS.TXT unreadable: films not loaded or saved until it is fixed");
            return;                                         // stock stays (the film may be fine once the file is)
        }
        if (stock.length() > 0 && findFilm(stock) == null) stock = "";
    }

    /** FILMS.TXT could not be read: never write it (that would drop every saved film). */
    private boolean filmsBroken;

    private void saveFilms() {
        if (filmsBroken) { showToast("FILMS.TXT unreadable: film not saved (fix the file on a computer)"); return; }
        try {
            org.json.JSONArray a = new org.json.JSONArray();
            for (JSONObject o : films) a.put(o);
            JSONObject root = new JSONObject();
            root.put("films", a);
            writeSafely(filmsFile(), root.toString(1).getBytes("UTF-8"));
        } catch (Throwable t) { err("save films", t); }
    }

    /** Whole file as UTF-8 text (at most `max` bytes). */
    private static String readText(File f, int max) throws java.io.IOException {
        byte[] b = new byte[(int) Math.min(f.length(), max)];
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        int n = 0;
        try {
            for (int k; n < b.length && (k = in.read(b, n, b.length - n)) > 0; ) n += k;
        } finally { in.close(); }
        return new String(b, 0, n, "UTF-8");
    }

    /** The .TMP next to a file (8.3 names), written first by writeSafely. */
    private static File tmpFor(File f) {
        String n = f.getName();
        int dot = n.lastIndexOf('.');
        return new File(f.getParentFile(), (dot < 0 ? n : n.substring(0, dot)) + ".TMP");
    }

    /** Written in full to the .TMP first, then put in place (renameTo does not overwrite on FAT, so delete first). */
    private static void writeSafely(File f, byte[] data) throws java.io.IOException {
        f.getParentFile().mkdirs();
        File tmp = tmpFor(f);
        FileOutputStream fo = new FileOutputStream(tmp);
        try {
            fo.write(data);
            fo.getFD().sync();
        } finally { fo.close(); }
        if (f.exists() && !f.delete()) throw new java.io.IOException("cannot replace " + f.getName());
        if (!tmp.renameTo(f)) throw new java.io.IOException("cannot rename " + tmp.getName() + " to " + f.getName());
    }

    /** The file is missing but its .TMP is there (power lost between delete and rename): use the .TMP. */
    private static boolean recoverTmp(File f) {
        File tmp = tmpFor(f);
        return !f.exists() && tmp.exists() && tmp.length() > 0 && tmp.renameTo(f);
    }

    private JSONObject findFilm(String name) {
        for (JSONObject o : films) if (o.optString("name").equals(name)) return o;
        return null;
    }

    /** The current base measurement (white balance, base color, black point) under `name`. */
    private JSONObject filmFromCurrent(String name) throws Exception {
        JSONObject o = new JSONObject();
        o.put("name", name);
        o.put("temp", temp); o.put("gm", shiftGM); o.put("ab", shiftAB);
        o.put("baseR", baseCodes[0]); o.put("baseG", baseCodes[1]); o.put("baseB", baseCodes[2]);
        o.put("inHi", inHi);
        o.put("measured", now());
        return o;
    }

    /** Selects a saved film and applies its base measurement; null = no film (the current settings stay). */
    private void selectFilm(JSONObject f) {
        if (f == null) {
            stock = "";
            showToast("Film: none (settings unchanged)");
        } else {
            stock = f.optString("name");
            temp = f.optInt("temp", temp); shiftGM = f.optInt("gm", 0); shiftAB = f.optInt("ab", 0);
            baseCodes[0] = f.optInt("baseR", 0); baseCodes[1] = f.optInt("baseG", 0); baseCodes[2] = f.optInt("baseB", 0);
            setBlackKeepingSpan(f.optInt("inHi", inHi));
            clampRoll();
            applyWb();
            requestCurve();
            refreshRow();
            out("film loaded: " + f);
            showToast("Film: " + stock + " (" + temp + " K, " + shiftLabel() + ")");
        }
        saveRoll();
        refreshPills();
    }

    /** After a good calibration: save it under the selected film, or as a new "Film N". */
    private String saveCalibrationAsFilm() {
        if (filmsBroken) { out("film not saved: FILMS.TXT unreadable"); return null; }
        try {
            String name = stock;
            if (name.length() == 0) {
                int n = films.size() + 1;
                while (findFilm("Film " + n) != null) n++;
                name = "Film " + n;
            }
            JSONObject o = filmFromCurrent(name), old = findFilm(name);
            if (old != null) films.set(films.indexOf(old), o); else films.add(o);
            stock = name;
            saveFilms();
            saveRoll();
            refreshPills();
            return name;
        } catch (Throwable t) { err("save film", t); return null; }
    }

    private void loadRoll() {
        try {
            File f = rollFile();
            if (!f.exists() && !recoverTmp(f)) return;
            JSONObject o = new JSONObject(readText(f, 8192));
            inLo = o.optInt("inLo", 0); inHi = o.optInt("inHi", 1023); gammaX100 = o.optInt("gamma", 85);
            wbActive = o.optBoolean("wb", false); temp = o.optInt("temp", 5500);
            shiftAB = o.optInt("ab", 0); shiftGM = o.optInt("gm", 0);
            stock = o.optString("stock", "");
            baseCodes[0] = o.optInt("baseR", 0); baseCodes[1] = o.optInt("baseG", 0); baseCodes[2] = o.optInt("baseB", 0);
            double g = o.optDouble("gamma", 85);                        // written by hand as 0.85 (the UI's unit)?
            gammaX100 = (int) Math.round(g < 10 ? g * 100 : g);
        } catch (Throwable t) { err("load roll", t); }
        clampRoll();
    }

    /** Keeps hand-edited ROLL.TXT / FILMS.TXT values in the sliders' ranges (gamma 0 gave a black live view). */
    private void clampRoll() {
        gammaX100 = Math.max(50, Math.min(250, gammaX100));
        inLo = Math.max(0, Math.min(1015, inLo));
        inHi = Math.max(inLo + 8, Math.min(1023, inHi));
        temp = Math.max(2500, Math.min(9900, temp));
        shiftAB = Math.max(-32, Math.min(32, shiftAB));
        shiftGM = Math.max(-32, Math.min(32, shiftGM));
    }

    /** Black point = x, at least 64 codes above White, never above 1023 (lowers White instead when needed). */
    private void setBlackKeepingSpan(int x) {
        inHi = Math.min(1023, Math.max(inLo + 64, x));
        if (inHi - inLo < 64) inLo = Math.max(0, inHi - 64);
    }

    private void saveRoll() {
        try {
            JSONObject o = new JSONObject();
            o.put("inLo", inLo); o.put("inHi", inHi); o.put("gamma", gammaX100);
            o.put("wb", wbActive); o.put("temp", temp); o.put("ab", shiftAB); o.put("gm", shiftGM);
            o.put("stock", stock);
            o.put("baseR", baseCodes[0]); o.put("baseG", baseCodes[1]); o.put("baseB", baseCodes[2]);
            writeSafely(rollFile(), o.toString().getBytes("UTF-8"));
        } catch (Throwable t) { err("save roll", t); }
    }

    // ================================================================== camera: live view
    private void startLiveAsync() {
        new Thread(new Runnable() { public void run() { startLive(false); } }).start();
    }

    /**
     * afterShot: reopened by shoot(). The camera's own settings are snapshotted only on a first open, not after a
     * shot, so an app value that survived the close never becomes the "camera's own" value that exit restores.
     */
    private synchronized void startLive(boolean afterShot) {
        if (live || cameraEx != null || !surfaceReady || !resumed) return;
        try {
            cameraEx = CameraEx.open(0, null);
            Camera cam = cameraEx.getNormalCamera();
            Camera.Parameters p = cam.getParameters();
            if (!afterShot || savedParams.isEmpty()) {
                savedParams.clear();
                for (String k : SAVED_KEYS) savedParams.put(k, p.get(k));
                if (userFocusMode == null || !focusHeld) userFocusMode = savedParams.get("focus-mode");
                savedParams.put("focus-mode", userFocusMode);   // what exit restores (held focus reopens in manual)
                out("saved settings: " + savedParams);
            }
            paramsChanged = false;
            if (!SAVE_FMT[saveMode].equals(savedParams.get("storage-fmt"))) setParamsWith(cam, "storage-fmt", SAVE_FMT[saveMode]);
            if (silent) setParamsWith(cam, "silent-shutter-mode", "true");
            if (wbActive) applyWbWith(cam);
            String fm = savedParams.get("focus-mode");
            if (focusHeld && fm != null && !isManualFocus(fm)) setParamsWith(cam, "focus-mode", "manual");
            cam.setPreviewDisplay(surface.getHolder());
            cam.startPreview();
            live = true;
            applyCurve();
            exposure.attach(cameraEx, lensControls);        // off: only reads the lens info (for the hint below)
            if (exposure.electronicLens() && !focusLogged) { focusLogged = true; logFocusSettings(p); }
            if (!lensControls && exposure.electronicLens() && !lensHintShown) {
                lensHintShown = true;
                showToast("Electronic lens found (" + exposure.lensName() + "): Menu › Lens controls");
            }
            refreshRow();
            out("live view started, " + now() + "; Android sees: " + dcimSummary());
        } catch (Throwable t) {
            err("start live view", t);
            showToast("Camera could not start (see log)");
            restoreCamera(false);
        }
    }

    private void requestCurve() {
        long wait = lastCurveAt + CURVE_MIN_MS - System.currentTimeMillis();
        if (wait <= 0) { applyCurve(); return; }
        if (curvePending) return;
        curvePending = true;
        ui.postDelayed(new Runnable() { public void run() { curvePending = false; applyCurve(); } }, wait);
    }

    /** Gamma table (probe 3 format: 1024 x u16 LE, 0..1023), two reused buffers per session. */
    private synchronized void applyCurve() {
        if (cameraEx == null) return;
        lastCurveAt = System.currentTimeMillis();
        try {
            if (tables[nextTable] == null) { tables[nextTable] = cameraEx.createGammaTable(); tablesCreated++; }
            CameraEx.GammaTable t = tables[nextTable];
            byte[] b = new byte[t.getSize()];
            double span = Math.max(8, inHi - inLo), g = gammaX100 / 100.0;
            for (int i = 0; i < 1024 && 2 * i + 1 < b.length; i++) {
                int v;
                if (measureCurve) v = i;
                else {
                    double x = positive ? (inHi - i) / span : (i - inLo) / span;
                    x = Math.max(0, Math.min(1, x));
                    v = (int) Math.round(1023 * Math.pow(x, 1.0 / g));
                }
                v = Math.max(0, Math.min(1023, v));                // 10-bit table: never 0xFFFF from a bad gamma
                b[2 * i] = (byte) v;
                b[2 * i + 1] = (byte) (v >> 8);
            }
            t.write(b);
            cameraEx.setExtendedGammaTable(t);
            nextTable ^= 1;
        } catch (Throwable t) {
            err("apply curve", t);
        }
    }

    /** WB rows: like requestCurve, at most one camera write per CURVE_MIN_MS while a slider is dragged. UI thread. */
    private void requestWb() {
        wbActive = true;
        long wait = lastWbAt + CURVE_MIN_MS - System.currentTimeMillis();
        if (wait <= 0) { applyWb(); return; }
        if (wbPending) return;
        wbPending = true;
        ui.postDelayed(new Runnable() { public void run() { wbPending = false; applyWb(); } }, wait);
    }

    /** During a capture only the fields change: startLive applies them when it opens the camera again. */
    private synchronized void applyWb() {
        wbActive = true;
        lastWbAt = System.currentTimeMillis();
        CameraEx c = cameraEx;
        if (c == null || capturing) return;
        try { applyWbWith(c.getNormalCamera()); } catch (Throwable t) { err("apply WB", t); }
    }

    private void applyWbWith(Camera cam) {
        setParamsWith(cam, "whitebalance", "color-temp", "color-temperture-white-balance", String.valueOf(temp),
                "white-balance-shift-mode", "true", "white-balance-shift-lb", String.valueOf(shiftAB),
                "white-balance-shift-cc", String.valueOf(shiftGM));
    }

    /** Back to the camera's own white balance (as saved when live view first opened); skipped during a capture. */
    private synchronized void restoreWbOnly() {
        if (cameraEx == null || capturing) return;
        String[] k = {"whitebalance", "color-temperture-white-balance", "white-balance-shift-mode", "white-balance-shift-lb", "white-balance-shift-cc"};
        List<String> kv = new ArrayList<String>();
        for (String key : k) if (savedParams.get(key) != null) { kv.add(key); kv.add(savedParams.get(key)); }
        setParams(kv.toArray(new String[kv.size()]));
    }

    private synchronized void setParams(String... kv) {
        if (cameraEx == null) return;
        setParamsWith(cameraEx.getNormalCamera(), kv);
    }

    private void setParamsWith(Camera cam, String... kv) {
        try {
            Camera.Parameters p = cam.getParameters();
            for (int i = 0; i + 1 < kv.length; i += 2) p.set(kv[i], kv[i + 1]);
            cam.setParameters(p);
            paramsChanged = true;
            Camera.Parameters r = cam.getParameters();
            StringBuilder s = new StringBuilder("set");
            for (int i = 0; i + 1 < kv.length; i += 2) {
                String got = r.get(kv[i]);
                s.append(' ').append(kv[i]).append('=').append(kv[i + 1]);
                if (got == null || !got.equals(kv[i + 1])) s.append(" (READBACK ").append(got).append(')');
            }
            out(s.toString());
        } catch (Throwable t) {
            err("setParameters " + java.util.Arrays.toString(kv), t);
        }
    }

    /**
     * Undo everything (settings read back), curve off, preview stopped, tables and camera released.
     * keepHeldFocus: shoot() closing between shots, so a held focus stays in manual.
     */
    private synchronized void restoreCamera(boolean keepHeldFocus) {
        if (cameraEx == null) { live = false; return; }
        long t0 = System.currentTimeMillis();
        try {
            if (paramsChanged && !savedParams.isEmpty()) {
                Camera cam = cameraEx.getNormalCamera();
                Camera.Parameters p = cam.getParameters();
                // Between shots with focus held, stay in manual: switching back to AF while the camera closes makes it
                // focus by itself (seen in the 0.32 log after every shot), which moved the lens off the film.
                boolean keepManual = keepHeldFocus && focusHeld;
                for (Map.Entry<String, String> e : savedParams.entrySet()) {
                    if (e.getValue() == null || (keepManual && "focus-mode".equals(e.getKey()))) continue;
                    p.set(e.getKey(), e.getValue());
                }
                cam.setParameters(p);
                Camera.Parameters r = cam.getParameters();
                StringBuilder s = new StringBuilder("settings restored:");
                for (Map.Entry<String, String> e : savedParams.entrySet()) {
                    if (keepManual && "focus-mode".equals(e.getKey())) { s.append(" focus-mode=held"); continue; }
                    String got = r.get(e.getKey());
                    boolean ok = e.getValue() == null ? got == null : e.getValue().equals(got);
                    s.append(' ').append(e.getKey()).append(ok ? "=ok" : "=MISMATCH(" + got + " vs " + e.getValue() + ")");
                }
                out(s.toString());
            }
        } catch (Throwable t) { err("restore settings", t); }
        exposure.detach();
        try { cameraEx.setExtendedGammaTable(null); } catch (Throwable t) { err("restore: curve off", t); }
        try { Thread.sleep(150); } catch (InterruptedException ignored) {}
        try { cameraEx.getNormalCamera().stopPreview(); } catch (Throwable t) { err("restore: stopPreview", t); }
        for (int i = 0; i < tables.length; i++) {
            if (tables[i] != null) { try { tables[i].release(); } catch (Throwable t) { err("release table", t); } tables[i] = null; }
        }
        try { cameraEx.release(); } catch (Throwable t) { err("camera release", t); }
        out("camera restored in " + (System.currentTimeMillis() - t0) + " ms (" + tablesCreated + " tables)");
        cameraEx = null;
        tablesCreated = 0;
        nextTable = 0;
        live = false;
        paramsChanged = false;
    }

    // ================================================================== capture
    private void onShutterAction() {
        if (menuOpen) return;
        if (capturing || busy) { showToast("Saving, wait a moment"); return; }
        if (exposure.bulb()) {                              // the app holds the shutter 2.5 s: a 2.5 s exposure, then
            showToast("Shutter is on BULB: set a speed first (Exposure › Shutter, or the dial)");   // long-exposure NR
            return;
        }
        if (delaySec > 0) {
            capturing = true;
            refreshPills();
            showToast("Capturing in " + delaySec + " s");
            ui.postDelayed(new Runnable() { public void run() { capturing = false; capture(); } }, delaySec * 1000L);
        } else {
            capture();
        }
    }

    /** Full-quality capture with the current curve (POSITIVE: the JPEG is a full-res positive). */
    private void capture() {
        if (cameraEx == null || capturing) return;
        capturing = true;
        dropPendingFocus();
        refreshPills();
        final boolean pos = positive;
        // Snapshot for the sidecars (the RAW is shot with these): only valid with the calibrated white balance active.
        final boolean sideOk = wbActive && baseCodes[1] > 0;
        final Sidecars.Params side0 = new Sidecars.Params();
        for (int c = 0; c < 3; c++) side0.baseCode[c] = baseCodes[c];
        side0.film = stock;
        out("CAPTURE " + (pos ? "POSITIVE" : "NEGATIVE") + " in " + inLo + ".." + inHi + " g" + gammaX100
                + (wbActive ? " " + temp + "K " + shiftLabel() : " camWB") + (stock.length() > 0 ? ", " + stock : ""));
        new Thread(new Runnable() { public void run() {
            try {
                boolean rawOnly = saveMode == 2;
                ShotResult r = shoot(15000, rawOnly);
                File shown = r.file != null ? r.file : r.raw;
                out("capture saved: " + (r.file == null ? "no JPEG" : r.file.getName()) + ", " + (r.raw == null ? "no RAW" : r.raw.getName()));
                if (r.file != null) rememberSkip(r.file);    // NEG captures too: their JPEG has the levels curve
                if (pos && shown != null) appendLine("FILMINV/POSITIVE.TXT", relPath(shown));
                String side = "";
                if (r.raw != null && sidecarMode != 0) side = writeSidecars(r.raw, side0, sideOk);
                updateHistogram(r.file);
                showToast(shown == null ? "Captured, but no " + (rawOnly ? "RAW" : "JPEG") + " found"
                        : "Captured " + shown.getName() + side);
            } catch (Throwable t) {
                err("capture", t);
                showToast("Capture failed: " + t.getMessage());
            } finally {
                capturing = false;
                refreshPills();
            }
        } }).start();
    }

    /** Absolute paths of every file with this extension under DCIM (all folders: the camera starts a new folder each
     *  day, mid-session too). */
    private java.util.Set<String> dcimFiles(String ext) {
        java.util.Set<String> s = new java.util.HashSet<String>();
        File[] sub = new File(card, "DCIM").listFiles();
        if (sub != null) for (File d : sub) {
            File[] fs = d.listFiles();
            if (fs != null) for (File f : fs) if (f.getName().toUpperCase().endsWith(ext)) s.add(f.getAbsolutePath());
        }
        return s;
    }

    /** The ARW next to a JPEG (same 8.3 base name), or null. */
    private static File rawFor(File jpg) {
        String n = jpg.getName();
        File f = new File(jpg.getParentFile(), n.substring(0, n.length() - 4) + ".ARW");
        return f.exists() ? f : null;
    }

    /** Newest DCIM folder as Android lists it: name, file count, last three names (is the camera's newest file visible?). */
    private String dcimSummary() {
        try {
            File[] dirs = new File(card, "DCIM").listFiles();
            if (dirs == null || dirs.length == 0) return "no DCIM";
            java.util.Arrays.sort(dirs);
            File d = null;                                  // camera folders are 8 digits (NNNYMMDD); FITEST etc. are not
            for (File x : dirs) if (x.getName().matches("\\d{8}") && (d == null || x.getName().compareTo(d.getName()) > 0)) d = x;
            if (d == null) d = dirs[dirs.length - 1];
            String[] n = d.list();
            if (n == null) return d.getName() + "/ unreadable";
            java.util.Arrays.sort(n);
            StringBuilder b = new StringBuilder(d.getName() + "/ " + n.length + " files:");
            for (int i = Math.max(0, n.length - 3); i < n.length; i++) b.append(' ').append(n[i]);
            return b.toString();
        } catch (Throwable t) { return "error " + t; }
    }

    /** Before a shot: if an electronic lens was seen this session, wait (up to 15 s) until it answers again. */
    private void waitForLens(long t0) throws InterruptedException {
        // lensAnswering first: it also marks a lens that was silent when the session started as seen
        if (cameraEx == null || exposure.lensAnswering(cameraEx) || !exposure.lensSeen()) return;
        showToast("Waiting for the lens…");
        long end = System.currentTimeMillis() + 15000;
        while (System.currentTimeMillis() < end) {
            Thread.sleep(300);
            if (cameraEx == null) return;
            if (exposure.lensAnswering(cameraEx)) {
                out("  lens answered after +" + (System.currentTimeMillis() - t0) + " ms");
                return;
            }
        }
        out("  lens did not answer in 15 s: shot taken anyway; lens forgotten: no wait until a lens answers again");
        exposure.forgetLens();
        showToast("Lens not answering: shot taken anyway (check the lens and adapter contacts)");
    }

    /** Logs the body's focus settings once per app start (an autofocus lens is fitted), to learn their names. */
    private void logFocusSettings(Camera.Parameters p) {
        StringBuilder s = new StringBuilder("focus settings:");
        for (String kv : p.flatten().split(";")) {
            String k = kv.toLowerCase(Locale.US);
            if (k.contains("focus") || k.contains("priority") || k.startsWith("af-") || k.contains("-af")) s.append(' ').append(kv).append(';');
        }
        out(s.toString());
    }

    /**
     * With an autofocus lens in AF the camera only releases once focus is found, and on film (flat, low contrast, close
     * up) it often isn't: 0.29 then saved nothing. So focus first and wait for the answer; if focus fails, switch this
     * shot to manual focus (lens stays where AF left it; the setting comes back with the others after the shot).
     */
    private void focusBeforeShot(final long t0) throws InterruptedException {
        if (cameraEx == null || !exposure.electronicLens()) return;
        String mode, modes;
        try {
            Camera.Parameters p = cameraEx.getNormalCamera().getParameters();
            mode = p.get("focus-mode");
            modes = p.get("focus-mode-values");
        } catch (Throwable t) { err("read focus mode", t); return; }
        if (mode == null || isManualFocus(mode)) return;   // manual (lens switch or menu), or focus already held
        final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        final boolean[] ok = new boolean[1];
        ui.post(new Runnable() { public void run() {
            try {
                if (cameraEx == null) { done.countDown(); return; }
                cameraEx.getNormalCamera().autoFocus(new Camera.AutoFocusCallback() {
                    public void onAutoFocus(boolean success, Camera c) { ok[0] = success; done.countDown(); }
                });
            } catch (Throwable t) { err("autofocus", t); done.countDown(); }
        } });
        boolean answered = done.await(4000, java.util.concurrent.TimeUnit.MILLISECONDS);
        out("  autofocus (" + mode + ") " + (!answered ? "no answer" : ok[0] ? "locked" : "failed")
                + " +" + (System.currentTimeMillis() - t0) + " ms");
        if (answered && ok[0]) {                            // hold it: no refocus (or hunting) on the next shots
            focusHeld = true;
            setParams("focus-mode", "manual");
            showToast("Focus locked for the next shots (half-press to focus again)");
            return;
        }
        String manual = null;
        if (modes != null) for (String m : modes.split(",")) if (m.trim().equalsIgnoreCase("manual") || m.trim().equalsIgnoreCase("mf")) { manual = m.trim(); break; }
        if (manual == null) { out("  no manual focus mode in [" + modes + "]: the camera may not release"); return; }
        setParams("focus-mode", manual);
        showToast("Focus not found: shot taken as it is. Half-press to focus, or focus by hand in MF");
    }

    /** A capture starts: a half-press autofocus still running is dropped (its late answer is ignored). */
    private void dropPendingFocus() {
        if (afPending) { afPending = false; afToken++; }
    }

    /** Half-press: autofocus now (from AF, even when focus is held), and hold focus on success. UI thread. */
    private void halfPressFocus() {
        String orig = userFocusMode;
        if (orig == null || isManualFocus(orig)) return;   // the lens or body is set to MF: the owner focuses
        final boolean wasHeld = focusHeld;
        if (wasHeld) setParams("focus-mode", orig);
        afPending = true;
        final int token = ++afToken;
        final long t0 = System.currentTimeMillis();
        try {
            cameraEx.getNormalCamera().autoFocus(new Camera.AutoFocusCallback() {
                public void onAutoFocus(boolean success, Camera c) {
                    // The body answers more than once (locked, then failed); only the first answer counts, and none
                    // during a capture (the camera is being closed and opened again).
                    if (token != afToken || !afPending || capturing) {
                        out("half-press autofocus " + (success ? "locked" : "failed") + " (ignored: later answer)");
                        return;
                    }
                    afPending = false;
                    out("half-press autofocus " + (success ? "locked" : "failed") + " +" + (System.currentTimeMillis() - t0) + " ms");
                    if (success || wasHeld) { focusHeld = true; setParams("focus-mode", "manual"); }
                    showToast(success ? "Focus locked" : wasHeld ? "Focus not found: focus held where the search stopped. Half-press again, or focus by hand in MF"
                            : "Focus not found: try again, or set the lens to MF and focus by hand");
                }
            });
        } catch (Throwable t) { afPending = false; err("autofocus", t); if (wasHeld) setParams("focus-mode", "manual"); }
    }

    private static boolean isManualFocus(String m) {
        String k = m.toLowerCase(Locale.US);
        return k.equals("manual") || k.equals("mf") || k.equals("fixed") || k.equals("infinity");
    }

    /** Result of one shot: the JPEG and the ARW it wrote, each null if none appeared. */
    private static final class ShotResult { File file, raw; }

    /**
     * One capture, run from a worker thread: takePicture on the UI thread, shutter held 2.5 s and released, the camera
     * closed and live view opened again (the only way this body saves the next shot), then the new file looked for by
     * name in every DCIM folder (the app clock is wrong). Nothing is written to the card meanwhile (see out()).
     */
    private ShotResult shoot(long timeoutMs) throws Exception { return shoot(timeoutMs, false); }

    /** rawOnly: the camera saves only an ARW (Menu › Save: RAW only), so wait for that instead of a JPEG. */
    private ShotResult shoot(long timeoutMs, boolean rawOnly) throws Exception {
        if (cameraEx == null) throw new IllegalStateException("live view not running");
        final String ext = rawOnly ? ".ARW" : ".JPG";
        final java.util.Set<String> before = dcimFiles(ext);
        final ShotResult r = new ShotResult();
        final long t0 = System.currentTimeMillis();
        final Throwable[] fail = new Throwable[1];
        waitForLens(t0);
        focusBeforeShot(t0);
        final long ready = System.currentTimeMillis();
        final long[] shutterAt = new long[1];               // when takePicture went out: the file wait counts from here
        ui.post(new Runnable() { public void run() {
            try {
                if (cameraEx == null) throw new IllegalStateException("closed");
                cameraEx.getNormalCamera().takePicture(null, null, null);
                shutterAt[0] = System.currentTimeMillis();
                out("  takePicture +" + (shutterAt[0] - t0) + " ms");
            } catch (Throwable t) { fail[0] = t; err("takePicture", t); }
        } });
        // Hold the shutter 2.5 s, release it, then close the camera and open live view again. On this body a
        // live-view session saves only its first shot (every probe and app log since probe 4); the probe builds
        // "worked" because the owner left and re-entered live view before each capture, which is what this does.
        ui.postDelayed(new Runnable() { public void run() {
            try { if (cameraEx != null) cameraEx.cancelTakePicture(); } catch (Throwable t) { err("release shutter", t); }
            out("  released +" + (System.currentTimeMillis() - t0) + " ms");
        } }, 2500);
        Thread.sleep(3000);
        restoreCamera(true);
        out("  camera closed +" + (System.currentTimeMillis() - t0) + " ms");
        startLive(true);
        if (cameraEx == null) throw new IllegalStateException(resumed ? "live view did not reopen" : "paused");
        out("  live view reopened +" + (System.currentTimeMillis() - t0) + " ms");
        if (fail[0] != null) throw new IllegalStateException("takePicture: " + fail[0].getMessage());
        // Not from t0: the lens and focus waits (up to ~19 s with an adapted lens) must not eat the search window.
        long end = Math.max((shutterAt[0] > 0 ? shutterAt[0] : ready) + timeoutMs, System.currentTimeMillis() + 2000);
        File found = null;
        while (System.currentTimeMillis() < end && found == null) {
            Thread.sleep(400);
            for (String path : dcimFiles(ext)) if (!before.contains(path)) { found = new File(path); break; }
        }
        if (found != null) {
            long len = -1;
            for (int i = 0; i < 20 && found.length() != len; i++) { len = found.length(); Thread.sleep(300); }
            out("  file " + found.getParentFile().getName() + "/" + found.getName() + " +"
                    + (System.currentTimeMillis() - t0) + " ms, " + len + " bytes");
            if (rawOnly) r.raw = found;
            else { r.file = found; r.raw = rawFor(found); }
        } else {
            out("  no new " + ext.substring(1) + " after " + timeoutMs + " ms; Android sees: " + dcimSummary());
        }
        return r;
    }

    /**
     * Inversion settings for raw editors next to the ARW (Menu › Sidecars), from the roll's base calibration. The RAW's
     * own white balance is the calibrated one, so the base is neutral in each editor's as-shot rendering.
     * Returns a short note for the toast.
     */
    private String writeSidecars(File arw, Sidecars.Params p, boolean ok) {
        if (p.baseCode[1] == 0) return " (no sidecars: calibrate the film base)";
        if (!ok) return " (no sidecars: base white balance not active)";
        try {
            List<String> names = Sidecars.write(arw, sidecarMode, p);
            out("sidecars: " + names);
            return " + " + names.size() + " sidecar" + (names.size() == 1 ? "" : "s");
        } catch (Throwable t) {
            err("sidecars", t);
            return " (sidecars failed)";
        }
    }

    /**
     * JPEGs that are not plain negatives: every capture of the app (positives, and NEG captures, which carry the
     * levels and gamma curve) and measurement shots. Develop skips them. Stored as the path on the card, so a plain
     * negative with the same 8.3 name in another folder is not skipped (older lists hold bare names).
     */
    private void rememberSkip(File f) { appendLine("FILMINV/CAPTURED.TXT", relPath(f).toUpperCase()); }

    /** Path on the card, e.g. DCIM/11361121/LTL00016.JPG. */
    private String relPath(File f) {
        String c = card.getAbsolutePath(), p = f.getAbsolutePath();
        return p.startsWith(c) ? p.substring(c.length()).replaceFirst("^/+", "") : p;
    }

    private void appendLine(String rel, String line) {
        try {
            File f = new File(card, rel);
            f.getParentFile().mkdirs();
            FileWriter fw = new FileWriter(f, true);
            try { fw.write(line + "\n"); } finally { fw.close(); }
        } catch (Throwable t) { err("append " + rel, t); }
    }

    private List<String> readLines(String rel) {
        List<String> out = new ArrayList<String>();
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(new File(card, rel)));
            try {
                String line;
                while ((line = r.readLine()) != null) if (line.trim().length() > 0) out.add(line.trim());
            } finally { r.close(); }
        } catch (Throwable ignored) {}
        return out;
    }

    /** CAPTURED.TXT, uppercased (paths on the card; older lists hold bare 8.3 names). */
    private java.util.Set<String> skipList() {
        java.util.Set<String> s = new java.util.HashSet<String>();
        for (String line : readLines("FILMINV/CAPTURED.TXT")) s.add(line.toUpperCase());
        return s;
    }

    // ================================================================== measurement shots
    private static final class Shot { int[] px; int w, h; }

    /** Set once a small JPEG-only measurement shot failed to save: the rest of this calibration or check measures in
     *  the camera's own format. Reset when the next one starts. */
    private volatile boolean measureFullFormat;

    /**
     * Small JPEG-only format for the next shot (the smallest picture size with the current aspect ratio), so a
     * measurement does not leave a 25 MB RAW on the card. Undone when the camera is closed after the shot (both keys
     * are in SAVED_KEYS). 0.13-0.17 blamed this format for the lost shots; the real cause was the one-shot-per-
     * session limit (0.20), and 0.13's first JPEG-only measurement did save.
     */
    private synchronized boolean setMeasureFormat() {
        if (cameraEx == null) return false;
        try {
            Camera cam = cameraEx.getNormalCamera();
            Camera.Parameters p = cam.getParameters();
            String size = null;
            try {
                Camera.Size cur = p.getPictureSize();
                long best = Long.MAX_VALUE;
                for (Camera.Size s : p.getSupportedPictureSizes()) {
                    boolean same = Math.abs((long) s.width * cur.height - (long) s.height * cur.width) <= (long) cur.width * 8;
                    if (same && s.width >= 1200 && (long) s.width * s.height < best) {
                        best = (long) s.width * s.height;
                        size = s.width + "x" + s.height;
                    }
                }
            } catch (Throwable t) { err("picture sizes", t); }
            if (size != null) setParamsWith(cam, "storage-fmt", "jpeg", "picture-size", size);
            else setParamsWith(cam, "storage-fmt", "jpeg");
            return true;
        } catch (Throwable t) {
            err("measurement format", t);
            return false;
        }
    }

    /**
     * Fallback measurement in the camera's own picture size, but always with a JPEG (Save: RAW only would never write
     * one). No picture-size change; undone when the camera is closed after the shot.
     */
    private void fullFormatWithJpeg() {
        if (saveMode == 2) setParams("storage-fmt", SAVE_FMT[0]);
    }

    /**
     * Capture with the plain (identity) curve, small JPEG only, decoded at ~750 px wide. Runs on a worker thread; the
     * JPEG is listed in CAPTURED.TXT (the engine skips it) and MEASURE.TXT (safe to delete later on a computer).
     */
    private Shot measureShot() throws Exception {
        if (cameraEx == null) throw new IllegalStateException("live view not running");
        capturing = true;
        dropPendingFocus();
        refreshPills();
        try {
            measureCurve = true;
            applyCurve();
            boolean small = !measureFullFormat && setMeasureFormat();
            if (!small) fullFormatWithJpeg();
            Thread.sleep(400);                                    // let the curve and settings reach the sensor path
            ShotResult r = shoot(15000);
            if (r.file == null && small) {
                measureFullFormat = true;
                out("measurement: nothing saved in the small JPEG format; retrying in the camera's own format");
                fullFormatWithJpeg();
                Thread.sleep(400);
                r = shoot(15000);
            }
            if (r.raw != null) appendLine("FILMINV/MEASURE.TXT", relPath(r.raw));
            File jpg = r.file;
            if (jpg == null) throw new IllegalStateException("no measurement JPEG appeared");
            rememberSkip(jpg);
            appendLine("FILMINV/MEASURE.TXT", relPath(jpg));
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(jpg.getAbsolutePath(), o);
            o.inJustDecodeBounds = false;
            o.inSampleSize = Math.max(1, o.outWidth / 750);        // ~750 px wide whatever the picture size
            o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap bm = BitmapFactory.decodeFile(jpg.getAbsolutePath(), o);
            if (bm == null) throw new IllegalStateException("could not decode " + jpg.getName());
            Shot s = new Shot();
            s.w = bm.getWidth(); s.h = bm.getHeight();
            s.px = new int[s.w * s.h];
            bm.getPixels(s.px, 0, s.w, 0, 0, s.w, s.h);
            bm.recycle();
            out("measure shot " + jpg.getName() + " " + s.w + "x" + s.h);
            return s;
        } finally {
            measureCurve = false;
            applyCurve();
            capturing = false;
            refreshPills();
        }
    }

    /** Median 8-bit code per channel in the center `frac` of the shot. */
    private static int[] centerMedian(Shot s, double frac) {
        int[][] h = new int[3][256];
        int x0 = (int) (s.w * (1 - frac) / 2), x1 = s.w - x0, y0 = (int) (s.h * (1 - frac) / 2), y1 = s.h - y0;
        int n = 0;
        for (int y = y0; y < y1; y += 2) for (int x = x0; x < x1; x += 2) {
            int c = s.px[y * s.w + x];
            h[0][(c >> 16) & 255]++; h[1][(c >> 8) & 255]++; h[2][c & 255]++; n++;
        }
        int[] m = new int[3];
        for (int ch = 0; ch < 3; ch++) {
            int acc = 0;
            for (int i = 0; i < 256; i++) { acc += h[ch][i]; if (acc * 2 >= n) { m[ch] = i; break; } }
        }
        return m;
    }

    private static double lin(int code) {
        double x = code / 255.0;
        return x <= 0.04045 ? x / 12.92 : Math.pow((x + 0.055) / 1.055, 2.4);
    }

    /** ln(R/G), ln(B/G) of the film base in the center of a measurement shot. */
    private double[] baseRatios(Shot s, int[] codesOut) {
        int[] m = centerMedian(s, 0.4);
        System.arraycopy(m, 0, codesOut, 0, 3);
        double r = lin(Math.max(1, m[0])), g = lin(Math.max(1, m[1])), b = lin(Math.max(1, m[2]));
        return new double[]{Math.log(r / g), Math.log(b / g)};
    }

    private void resetWbRow() {
        if (temp == 5500 && shiftAB == 0 && shiftGM == 0) { wbActive = false; restoreWbOnly(); }
        else if (wbActive) applyWb();
    }

    private void setWbMired(double mired, int gm) {
        temp = (int) Math.max(2500, Math.min(9900, Math.round(1e6 / mired / 100.0) * 100));
        shiftGM = Math.max(-32, Math.min(32, gm));
        applyWb();
        refreshRow();
    }

    /**
     * How the base color responds to the white balance near the answer: d ln(R/G), d ln(B/G) per mired (row 1 col 1,
     * row 2 col 1) and per G–M step (col 2). Measured on the camera at 2800 K (0.20 log, the run that converged).
     */
    private static final double[][] CAL_SLOPE = {{-0.0031, 0.0648}, {0.0031, 0.0503}};

    private static double worst(double[] r) { return Math.max(Math.abs(r[0]), Math.abs(r[1])); }

    /** One measurement shot of the base; null (logged) if a channel is clipped, so the color ratios mean nothing. */
    private double[] calShot(int[] codes, String what) throws Exception {
        double[] r = baseRatios(measureShot(), codes);
        boolean clipped = Math.max(codes[0], Math.max(codes[1], codes[2])) >= 250
                || Math.min(codes[0], Math.min(codes[1], codes[2])) <= 6;
        out(String.format("calib %s: %dK G-M %d -> r=[%.3f %.3f] base codes %d %d %d%s", what, temp, shiftGM,
                r[0], r[1], codes[0], codes[1], codes[2], clipped ? " CLIPPED" : ""));
        return clipped ? null : r;
    }

    /**
     * Make the clear film base neutral with the camera's own white balance (color temperature + G–M shift), from
     * small measurement shots. Starts near the answer (the last good calibration, else 2800 K, where an orange mask
     * lands), steps with the slopes measured on this camera, each step at most 40 mired / 6 G–M, and keeps only shots
     * that got closer: a worse or clipped shot halves the step from the best one. Usually 2 shots, at most 4.
     * 0.20 started from the camera's 5500 K, learned the slopes there (with red clipped) and swung 2500 -> 7600 K.
     * Afterwards the base is gray before our curve; "Black" is set so the base itself maps to black.
     */
    private void calibrateBase() {
        showToast("Calibrating: clear film (base) in the center, don't move…");
        measureFullFormat = false;
        final int oldTemp = temp, oldGM = shiftGM, oldAB = shiftAB;   // put back if the calibration fails
        final boolean oldWb = wbActive;
        boolean haveBest = false;
        double bestM = 0;
        int bestG = 0;
        shiftAB = 0;
        double mired;
        int gm;
        if (wbActive && temp >= 2500 && temp <= 4000) { mired = 1e6 / temp; gm = shiftGM; }
        else if (calTemp > 0) { mired = 1e6 / calTemp; gm = calGm; }
        else { mired = 1e6 / 2800; gm = 0; }
        int[] codes = new int[3];
        try {
            setWbMired(mired, gm);
            double[] r = calShot(codes, "start");
            if (r == null) {
                boolean bright = Math.max(codes[0], Math.max(codes[1], codes[2])) >= 250;
                throw new IllegalStateException(bright ? "base too bright (clipped): lower the exposure"
                        : "base too dark: raise the exposure");
            }
            double a = CAL_SLOPE[0][0], b = CAL_SLOPE[0][1], c = CAL_SLOPE[1][0], d = CAL_SLOPE[1][1];
            bestM = 1e6 / temp;                                      // what was actually set (100 K steps)
            bestG = shiftGM;
            haveBest = true;
            double[] best = r;
            int[] bestCodes = codes.clone();
            double scale = 1;
            double gmStep = 0;                                       // measured effect of one G–M step on r[1]
            for (int step = 1; step <= 3 && worst(best) >= 0.03; step++) {
                double det = a * d - b * c;
                double dm = (-best[0] * d + best[1] * b) / det, dg = (-a * best[1] + c * best[0]) / det;
                double k = scale * Math.min(1, Math.min(40 / Math.max(1e-9, Math.abs(dm)), 6 / Math.max(1e-9, Math.abs(dg))));
                setWbMired(Math.max(101, Math.min(400, bestM + dm * k)), (int) Math.round(bestG + dg * k));
                double tm = 1e6 / temp;
                int tg = shiftGM;
                if (Math.abs(tm - bestM) < 1 && tg == bestG) break;      // the step rounds to the same setting
                double[] rn = calShot(codes, "step " + step);
                // minus the color-temperature part of the same step (c: slope before this step's update)
                if (rn != null && tg != bestG && Math.signum(rn[1]) != Math.signum(best[1]))
                    gmStep = Math.max(gmStep, Math.abs((rn[1] - best[1]) - c * (tm - bestM)) / Math.abs(tg - bestG));
                if (rn != null && worst(rn) < worst(best)) {
                    double xm = tm - bestM, xg = tg - bestG;             // Broyden update of the slopes along the step
                    double n = xm * xm + xg * xg;
                    double e0 = rn[0] - best[0] - (a * xm + b * xg), e1 = rn[1] - best[1] - (c * xm + d * xg);
                    double na = a + e0 * xm / n, nb = b + e0 * xg / n, nc = c + e1 * xm / n, nd = d + e1 * xg / n;
                    double ndet = na * nd - nb * nc;
                    if (ndet * det > 0 && Math.abs(ndet) > Math.abs(det) * 0.2) { a = na; b = nb; c = nc; d = nd; }
                    best = rn; bestM = tm; bestG = tg; bestCodes = codes.clone();
                } else {
                    scale *= 0.5;                                    // worse or clipped: shorter step from the best
                }
            }
            if (Math.abs(1e6 / temp - bestM) >= 1 || shiftGM != bestG) setWbMired(bestM, bestG);
            System.arraycopy(bestCodes, 0, baseCodes, 0, 3);
            int baseIn = Math.round(Math.max(bestCodes[0], Math.max(bestCodes[1], bestCodes[2])) * 1023f / 255f);
            setBlackKeepingSpan(baseIn - 8);
            requestCurve();
            saveRoll();
            refreshRow();
            // The camera's G–M shift moves in whole steps, so the closest setting can be half a step's effect off and
            // "< 0.05" was never reached (Ektacolor, 0.35: 2%/6–10% off every run, nothing saved). Within ~0.6 of one
            // step's measured effect (temperature part removed; CAL_SLOPE says ~0.05) is as neutral as it can get.
            double gmLimit = Math.max(0.05, 0.6 * gmStep);
            boolean good = Math.abs(best[0]) < 0.05 && Math.abs(best[1]) < gmLimit;
            String saved = null;
            if (good) { calTemp = temp; calGm = shiftGM; savePrefs(); saved = saveCalibrationAsFilm(); }
            out(String.format("calib done: %dK G-M %d, r=[%.3f %.3f] (G-M limit %.3f)%s", temp, shiftGM, best[0], best[1], gmLimit,
                    good ? "" : " (not neutral)")
                    + (saved != null ? ", saved as film \"" + saved + "\"" : ""));
            showToast((good ? "Base neutral: " : "Base close (check): ") + temp + " K, " + shiftLabel()
                    + String.format(" (off %.0f%%/%.0f%%)", 100 * Math.abs(best[0]), 100 * Math.abs(best[1]))
                    + (saved != null ? ", saved as " + saved : ""));
        } catch (Throwable t) {
            err("calibrate", t);
            // Don't leave a trial white balance behind: back to the best measured one, else to the settings before.
            if (haveBest) setWbMired(bestM, bestG);
            else {
                temp = oldTemp; shiftGM = oldGM; shiftAB = oldAB;
                if (oldWb) applyWb(); else { wbActive = false; restoreWbOnly(); }
                refreshRow();
            }
            showToast("Calibration failed: " + t.getMessage());
        }
    }

    /** Film-edge tilt from a measurement shot (NegEngine.analyzeFrame), as a plain instruction. */
    private void checkAlignment() {
        showToast("Checking alignment…");
        measureFullFormat = false;
        try {
            Shot s = measureShot();
            NegEngine.Frame fr = NegEngine.analyzeFrame(s.px, s.w, s.h);
            out("alignment: " + fr);
            if (Double.isNaN(fr.tiltDeg)) {
                showToast("No film edge found: include some rebate (clear border) in the frame");
            } else if (Math.abs(fr.tiltDeg) < 0.15) {
                showToast(String.format("Straight (%.2f°)", fr.tiltDeg));
            } else {
                showToast(String.format("Film tilted %.2f° %s: rotate it %.2f° %s", Math.abs(fr.tiltDeg),
                        fr.tiltDeg > 0 ? "clockwise" : "counter-clockwise", Math.abs(fr.tiltDeg),
                        fr.tiltDeg > 0 ? "counter-clockwise" : "clockwise"));
            }
        } catch (Throwable t) {
            err("alignment", t);
            showToast("Alignment check failed: " + t.getMessage());
        }
    }

    // ================================================================== review captures
    /**
     * Full-screen viewer for the positives this app made: captures listed in FILMINV/POSITIVE.TXT (0.21+) and the
     * developed frames in FILMINV/, newest first. Live view keeps running underneath. Left/right or the dials browse,
     * MENU / center / playback close; on the touch screen the left and right thirds browse, the middle closes.
     */
    private void openReview() {
        reviewFiles.clear();
        java.util.Set<String> seen = new java.util.HashSet<String>();
        for (String rel : readLines("FILMINV/POSITIVE.TXT")) {
            File f = new File(card, rel);
            if (f.exists() && seen.add(f.getAbsolutePath())) reviewFiles.add(f);
        }
        File[] dev = new File(card, "FILMINV").listFiles();
        if (dev != null) for (File f : dev) {
            if (f.getName().toUpperCase().endsWith(".JPG") && seen.add(f.getAbsolutePath())) reviewFiles.add(f);
        }
        if (reviewFiles.isEmpty()) { showToast("No positives yet: capture one in positive mode"); return; }
        java.util.Collections.sort(reviewFiles, new java.util.Comparator<File>() {
            public int compare(File x, File y) { return x.lastModified() < y.lastModified() ? 1 : x.lastModified() > y.lastModified() ? -1 : 0; }
        });
        reviewOpen = true;
        reviewIdx = 0;
        reviewPhoto = new OverlayViews.Photo(this);
        root.addView(reviewPhoto, new FrameLayout.LayoutParams(-1, -1));
        reviewCaption = new TextView(this);
        reviewCaption.setTextColor(0xfff2f2f2);
        reviewCaption.setTextSize(sp(13));
        reviewCaption.setShadowLayer(3, 0, 1, 0xff000000);
        reviewCaption.setPadding(X(12), Y(6), X(12), Y(6));
        root.addView(reviewCaption, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        fixAspect(reviewCaption);
        out("review: " + reviewFiles.size() + " positives");
        showReviewItem();
    }

    private void closeReview() {
        if (!reviewOpen) return;
        reviewOpen = false;
        reviewSeq++;
        if (reviewPhoto != null) { reviewPhoto.setBitmap(null); root.removeView(reviewPhoto); }
        if (reviewCaption != null) root.removeView(reviewCaption);
        reviewPhoto = null;
        reviewCaption = null;
        poke();
    }

    private void reviewStep(int d) {
        if (!reviewOpen || reviewFiles.isEmpty()) return;
        reviewIdx = (reviewIdx + d + reviewFiles.size()) % reviewFiles.size();
        showReviewItem();
    }

    /**
     * The camera's own preview inside its JPEG (MPF, 1616x1080 on the a6500, in the last ~300 KB; same colors as the
     * picture, curve included), decoded at half size. Decoding the full 24 MP JPEG instead took several seconds.
     * Null if the file has none (e.g. developed frames, which are small anyway).
     */
    private static Bitmap embeddedPreview(File f) throws Exception {
        if (f.getName().toUpperCase().endsWith(".ARW")) return arwPreview(f);
        long len = f.length();
        int n = (int) Math.min(len, 1536 * 1024);
        byte[] b = new byte[n];
        java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
        try {
            raf.seek(len - n);
            raf.readFully(b);
        } finally { raf.close(); }
        for (int i = n - 4; i > 0; i--) {                          // last JPEG start in the tail that is big enough
            if ((b[i] & 255) != 0xff || (b[i + 1] & 255) != 0xd8 || (b[i + 2] & 255) != 0xff) continue;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(b, i, n - i, o);
            if (o.outWidth < 640 || o.outWidth > 4000) continue;
            int ss = 1;
            while (o.outWidth / (ss * 2) >= 640) ss *= 2;
            o.inJustDecodeBounds = false;
            o.inSampleSize = ss;
            o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap bm = BitmapFactory.decodeByteArray(b, i, n - i, o);
            if (bm != null) return bm;
        }
        return null;
    }

    /**
     * The 1616x1080 preview JPEG inside an a6500 ARW: IFD0 tags 0x201/0x202 (offset/length), ~140 KB into the file;
     * same colors as the camera's JPEG, curve included (checked on probe 4's RAW+JPEG pairs).
     */
    private static Bitmap arwPreview(File f) throws Exception {
        java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
        try {
            byte[] h = new byte[8];
            raf.readFully(h);
            boolean le = h[0] == 'I';
            long ifd = u32(h, 4, le), off = 0, len = 0;
            raf.seek(ifd);
            byte[] c = new byte[2];
            raf.readFully(c);
            int n = (int) (le ? (c[0] & 255) | (c[1] & 255) << 8 : (c[1] & 255) | (c[0] & 255) << 8);
            byte[] e = new byte[12 * Math.min(n, 400)];
            raf.readFully(e);
            for (int i = 0; i * 12 < e.length; i++) {
                int tag = le ? (e[i * 12] & 255) | (e[i * 12 + 1] & 255) << 8 : (e[i * 12 + 1] & 255) | (e[i * 12] & 255) << 8;
                if (tag == 0x201) off = u32(e, i * 12 + 8, le);
                if (tag == 0x202) len = u32(e, i * 12 + 8, le);
            }
            if (off <= 0 || len <= 0 || len > 4 * 1024 * 1024 || off + len > f.length()) return null;
            byte[] j = new byte[(int) len];
            raf.seek(off);
            raf.readFully(j);
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = 2;
            o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeByteArray(j, 0, j.length, o);
        } finally { raf.close(); }
    }

    private static long u32(byte[] b, int i, boolean le) {
        return le ? (b[i] & 255L) | (b[i + 1] & 255L) << 8 | (b[i + 2] & 255L) << 16 | (b[i + 3] & 255L) << 24
                  : (b[i + 3] & 255L) | (b[i + 2] & 255L) << 8 | (b[i + 1] & 255L) << 16 | (b[i] & 255L) << 24;
    }

    /** Decodes the current picture at about screen size on a worker thread (the newest request wins). */
    private void showReviewItem() {
        final File f = reviewFiles.get(reviewIdx);
        final int seq = ++reviewSeq;
        final String where = f.getParentFile().getName() + "/" + f.getName();
        reviewCaption.setText((reviewIdx + 1) + " / " + reviewFiles.size() + "   " + where + "   loading…");
        if (reviewWorker == null) reviewWorker = java.util.concurrent.Executors.newSingleThreadExecutor();
        reviewWorker.execute(new Runnable() { public void run() {
            if (seq != reviewSeq) return;                   // browsed on (or closed) before this one started
            Bitmap bm = null;
            long t0 = System.currentTimeMillis();
            try { bm = embeddedPreview(f); } catch (Throwable t) { err("review preview " + where, t); }
            if (bm != null) out("review: " + where + " preview " + bm.getWidth() + "x" + bm.getHeight() + " in " + (System.currentTimeMillis() - t0) + " ms");
            if (bm == null && seq == reviewSeq) try {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(f.getAbsolutePath(), o);
                int ss = 1;
                while (o.outWidth / (ss * 2) >= 640) ss *= 2;     // >= 640 px wide, a power of two (6000 px: 1/8)
                o.inJustDecodeBounds = false;
                o.inSampleSize = ss;
                o.inPreferredConfig = Bitmap.Config.ARGB_8888;
                bm = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            } catch (Throwable t) { err("review decode " + where, t); }
            final Bitmap shown = bm;
            ui.post(new Runnable() { public void run() {
                if (seq != reviewSeq || reviewPhoto == null) { if (shown != null) shown.recycle(); return; }
                reviewPhoto.setBitmap(shown);
                reviewCaption.setText((reviewIdx + 1) + " / " + reviewFiles.size() + "   " + where
                        + (shown == null ? "   (could not open)" : "") + "      ◀ ▶ browse · MENU back");
            } });
        } });
    }

    // ================================================================== develop (in-camera positive, Mode A seed)
    /** Newest RAW+JPEG pair that is a plain negative (shot outside the app) -> /FILMINV/<same 8.3 name>.JPG, auto-cropped,
     *  1/4 size. */
    private void developNewest() {
        File best = null;
        java.util.Set<String> skip = skipList();
        for (String path : dcimFiles(".JPG")) {
            File f = new File(path);
            if (skip.contains(f.getName().toUpperCase()) || skip.contains(relPath(f).toUpperCase())) continue;
            if (rawFor(f) != null && (best == null || f.lastModified() > best.lastModified())) best = f;
        }
        if (best == null) {
            showToast("No negative to develop: the app's own captures (POS and NEG) are skipped. Shoot the negative "
                    + "outside the app, in RAW+JPEG");
            return;
        }
        File dir = new File(card, "FILMINV");
        File dst = new File(dir, best.getName().toUpperCase());
        if (dst.exists()) {                                  // 8.3 names repeat across folders: never overwrite
            showToast("FILMINV/" + dst.getName() + " exists already: move it off the card to develop " + relPath(best));
            return;
        }
        showToast("Developing " + best.getName() + "…");
        try {
            long t0 = System.currentTimeMillis();
            BitmapFactory.Options d = new BitmapFactory.Options();
            d.inSampleSize = 4;
            d.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap bm = BitmapFactory.decodeFile(best.getAbsolutePath(), d);
            if (bm == null) throw new IllegalStateException("could not decode " + best.getName());
            int w = bm.getWidth(), h = bm.getHeight();
            int[] px = new int[w * h];
            bm.getPixels(px, 0, w, 0, 0, w, h);
            bm.recycle();
            NegEngine.Frame fr = NegEngine.analyzeFrame(px, w, h);
            NegEngine.Profile p = new NegEngine.Profile();
            p.base = fr.base != null ? fr.base : fallbackBase(px);
            NegEngine.Histogram hist = new NegEngine.Histogram(p);
            hist.addArea(px, w, fr, 2);
            NegEngine.levelsFromHistogram(p, hist);
            NegEngine.apply(px, 0, px.length, NegEngine.buildLuts(p), p.film);
            Bitmap full = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
            px = null;
            Bitmap out = Bitmap.createBitmap(full, fr.x0, fr.y0, fr.x1 - fr.x0, fr.y1 - fr.y0);   // auto-crop
            dir.mkdirs();
            File tmp = new File(dir, "DEVELOP.TMP");                // renamed when complete: Review never lists a torn file
            boolean ok;
            FileOutputStream fo = new FileOutputStream(tmp);
            try { ok = out.compress(Bitmap.CompressFormat.JPEG, 92, fo); } finally { fo.close(); }
            if (out != full) out.recycle();
            full.recycle();
            if (!ok || !tmp.renameTo(dst)) { tmp.delete(); throw new java.io.IOException("could not save FILMINV/" + dst.getName()); }
            out("developed " + best.getName() + " frame " + fr + " in " + (System.currentTimeMillis() - t0) + " ms");
            showToast("Saved FILMINV/" + dst.getName() + (Double.isNaN(fr.tiltDeg) ? "" : String.format(" (edge %.2f°)", fr.tiltDeg)));
        } catch (Throwable t) {
            err("develop", t);
            showToast("Develop failed: " + t.getMessage());
        }
    }

    private static double[] fallbackBase(int[] px) {
        long[][] h = new long[3][256];
        long n = 0;
        for (int i = 0; i < px.length; i += 2) {
            int c = px[i];
            int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
            if (r >= 251 || g >= 251 || b >= 251) continue;
            h[0][r]++; h[1][g]++; h[2][b]++; n++;
        }
        double[] base = new double[3];
        for (int ch = 0; ch < 3; ch++) {
            long target = (long) (n * 0.995), acc = 0;
            int code = 255;
            for (int i = 0; i < 256; i++) { acc += h[ch][i]; if (acc >= target) { code = i; break; } }
            base[ch] = lin(code);
        }
        return base;
    }

    // ================================================================== logging
    private final long logT0 = System.currentTimeMillis();

    /**
     * Log lines are kept in memory and appended to FIPROBE.TXT at most once a second (the first new line schedules a
     * flush a second later; lines in between join it), on one log thread so chunks keep their order. The file is
     * opened, written and closed each time, never while a shot is being taken (forced flushes from onPause, onDestroy
     * and the crash handler excepted). 0.12-0.18 kept the file open for the whole session: the camera
     * then saved the first shot of a session and nothing after it, Android never saw that file, and a battery pull
     * lost everything Android had written (Recipe Lab saw the same "no more shots until the app restarts" when it
     * touched the card with the camera open, and opens/closes its log per line).
     */
    private void out(final String s) {
        long ms = System.currentTimeMillis() - logT0;               // seconds since start: the app clock itself is wrong
        synchronized (logBuf) { logBuf.append(String.format(java.util.Locale.US, "[%6.1f] ", ms / 1000.0)).append(s).append('\n'); }
        scheduleLogFlush();
        ui.post(new Runnable() { public void run() {
            if (logText == null) return;
            logText.append(s + "\n");
            if (logText.length() > 20000) logText.setText(logText.getText().subSequence(10000, logText.length()));
            scrollLogToEnd();
        } });
    }

    /** Keeps the newest log line in view while the log is shown (after the next layout). */
    private void scrollLogToEnd() {
        final ScrollView ls = logScroll;
        if (ls == null || ls.getVisibility() != View.VISIBLE) return;
        ls.post(new Runnable() { public void run() {
            View c = ls.getChildAt(0);
            if (c != null) ls.scrollTo(0, Math.max(0, c.getHeight() - ls.getHeight()));
        } });
    }

    /** Set while a flush is scheduled: lines logged before it runs go with it (a throttle, not a debounce). */
    private final java.util.concurrent.atomic.AtomicBoolean logFlushPending = new java.util.concurrent.atomic.AtomicBoolean();
    /** The one thread that writes the log in the background, so chunks reach the card in order. */
    private final java.util.concurrent.ExecutorService logWriter = java.util.concurrent.Executors.newSingleThreadExecutor();

    private void scheduleLogFlush() {
        if (logFlushPending.compareAndSet(false, true)) ui.postDelayed(logFlusher, 1000);
    }

    private final Runnable logFlusher = new Runnable() { public void run() {
        if (capturing) { ui.postDelayed(this, 1000); return; }        // never touch the card during a shot
        logFlushPending.set(false);
        try {
            logWriter.execute(new Runnable() { public void run() { flushLog(false); } });
        } catch (Throwable t) { /* rejected: nothing to do, the next forced flush writes the lines */ }
    } };

    /** Takes the waiting lines and appends them to FIPROBE.TXT as one step (under logFileLock), so two flushes on
     *  different threads cannot swap their chunks. Unless forced, a shot that has started puts the lines back. */
    private void flushLog(boolean force) {
        synchronized (logFileLock) {
            String chunk;
            synchronized (logBuf) {
                if (logBuf.length() == 0) return;
                if (capturing && !force) { scheduleLogFlush(); return; }
                chunk = logBuf.toString();
                logBuf.setLength(0);
            }
            FileWriter w = null;
            try {
                w = new FileWriter(new File(card, "FIPROBE.TXT"), true);
                w.write(chunk);
            } catch (Throwable ignored) {
            } finally {
                if (w != null) try { w.close(); } catch (Throwable ignored) {}
            }
        }
    }

    private final Object logFileLock = new Object();

    private void err(String what, Throwable t) {
        java.io.StringWriter sw = new java.io.StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        out("!! " + what + ": " + t + "\n" + sw.toString().trim());
    }
    @Override
    protected void logWarning(String what, Throwable t) { err(what, t); }

    /** The camera's own clock, as on its file times. Sony's calendar is already local time; OpenMemories' DateTime
     *  adds the time-zone offset a second time (0.28 logged 12:58 for files saved at 18:58, offset -6 h). */
    private String now() {
        try {
            com.sony.scalar.sysutil.PlainCalendar c = com.sony.scalar.sysutil.TimeUtil.getCurrentCalendar();
            return String.format(Locale.US, "%04d-%02d-%02d %02d:%02d:%02d",
                    c.year, c.month, c.day, c.hour, c.minute, c.second);
        } catch (Throwable t) {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new java.util.Date());
        }
    }

    private void installCrashLogger() {
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            public void uncaughtException(Thread th, Throwable t) {
                try {
                    err("CRASH in thread " + th.getName(), t);
                    flushLog(true);
                } catch (Throwable ignored) {}
                restoreCamera(false);
                unflipForExit();
                try { flushLog(true); } catch (Throwable ignored) {}   // the restore lines too
                if (prev != null) prev.uncaughtException(th, t);
            }
        });
    }
}
