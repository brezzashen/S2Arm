package org.s2arm.android;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import android.view.Choreographer;
import android.view.HapticFeedbackConstants;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Self-contained facade wiring Diablo III ARPG touch state, live Vulkan HUD horizontal-strip
 * icon polling, automatic Combat <-> Menu switching (with finger-active lock), throttled
 * Choreographer scheduling, in-game visual layout editor, dual-layer JSON persistence, and
 * dark-gold procedural rendering into TouchPadView / MainActivity.
 */
public final class D3ArpgOverlayController {
    /** Decoupled bridge to NativeBridge.configureHudCapture / pollHudIcons. */
    public interface HudIconSource {
        void configure(boolean enabled, float[] uvRects4, int count, int tilePx, int strideFrames);
        long poll(long lastSeq, ByteBuffer dstRgba);
    }

    /** Callbacks bridging the visual layout editor & one-tap edit button to MainActivity. */
    public interface EditorListener {
        default void onLayoutEditRequested() { }
        default void onEditorStateChanged(String selectionText, boolean editCombatMode,
                                          boolean groupMode, boolean snapEnabled, float scale) { }
        default void onEditorDragStateChanged(boolean dragging) { }
    }

    public static final String PREF_LAYOUT_JSON = "d3_arpg_layout_v1";
    public static final String EXTERNAL_LAYOUT_DIR = "/storage/emulated/0/S2Arm/Games/" + D3HudProfile.TITLE_ID;
    public static final String EXTERNAL_LAYOUT_FILE = EXTERNAL_LAYOUT_DIR + "/d3_touch_layout.json";

    private static final String TAG = "S2Arm.D3Arpg";
    private static final long ICON_POLL_INTERVAL_NS = 140_000_000L; // R3-H: ~7 Hz steady poll cadence (60 Hz during 600ms touch burst)
    private static final long IDLE_POLL_DELAY_MS = 150L;            // R3-H: 150ms steady Choreographer delay; 600ms burst stays per-VSync
    private static final long JOY_VISUAL_INTERVAL_NS = 33_000_000L; // R3-H: 30 Hz joystick visual redraw throttle (0ms native input sampling)
    private static final float JOY_VISUAL_MIN_DELTA_PX = 1.5f;      // R3-H: skip sub-pixel knob visual redraws
    private static final long BURST_WINDOW_NS = 600_000_000L;       // 600ms 60Hz burst window after key press/release
    private static final long BURST_POLL_INTERVAL_NS = 8_000_000L;  // Per-VSync polling during burst window
    private static final int MAX_LAYOUT_JSON_BYTES = 64 * 1024;

    // Zero-allocation pixel-delta dirty gate for static HUD frames (saves RenderThread & SurfaceFlinger)
    private static final int DIRTY_CHANNEL_THRESHOLD = 6;        // Single-channel RGB delta > 6 out of 255
    private static final int DIRTY_MIN_PIXELS_PER_SLOT = 3;      // >= 3 changed sample points in any active icon slot
    private static final float ICON_VISIBLE_RADIUS_FRAC = 0.46f; // Matches D3ArpgTouchRenderer circular clip (0.80/0.87*0.5)
    private static final long ATLAS_FALLBACK_REFRESH_NS = 1_000_000_000L; // 1000 ms combat-only safety refresh

    private final D3HudProfile profile;
    private final D3HudProfile.HudPresenceDetector detector;
    private final D3ArpgTouchState state;
    private final D3ArpgTouchRenderer renderer;
    private final D3ArpgTouchRenderer.EditorOverlay editor = new D3ArpgTouchRenderer.EditorOverlay();
    private final HudIconSource iconSource;
    private final Runnable onInputChanged;

    private final float density;
    private final int[] pointerIds = new int[D3ArpgTouchState.MAX_TOUCH];
    private final boolean[] slotHasIcon = new boolean[D3HudProfile.ICON_SLOT_COUNT];
    private final int[] slotTileIndex = new int[D3HudProfile.ICON_SLOT_COUNT];
    private final int[] nativeCdBuf = new int[30];
    private final int[] slotCdRemTicks = new int[D3HudProfile.ICON_SLOT_COUNT];
    private final int[] slotCdTotalTicks = new int[D3HudProfile.ICON_SLOT_COUNT];
    private final int[] slotPowerSno = new int[D3HudProfile.ICON_SLOT_COUNT];
    private final long[] slotReadyFlashUntilNs = new long[D3HudProfile.ICON_SLOT_COUNT];
    private int lastNativeActiveMask;
    private final int[] lastNativeHudSlots = new int[]{-1, -1, -1, -1, -1, -1, -1};
    private int lastLoggedNativeMask;
    private boolean anyNativeCdActive;
    private boolean fastNativeCdActive;
    private boolean nativeCdBridgeUnavailable;
    private static final long READY_FLASH_NS = 280_000_000L;
    private static final long COOLDOWN_POLL_DELAY_MS = 33L; // 30 FPS smooth clock hand when rem >= 1.5s; 60 FPS when < 1.5s
    { Arrays.fill(slotTileIndex, -1); Arrays.fill(slotPowerSno, -1); }

    private Context appContext;
    private String prefsName = "s2a";
    private long lastLoadedTimestampMs;

    private EditorListener editorListener;
    private String editSnapshotJson;
    private int editDragPointerId = -1;
    private float editDownX, editDownY;

    private View hostView;
    private int widthPx, heightPx;
    private boolean attached;
    private boolean frameLoopRunning;
    private boolean hudCaptureEnabled = D3TuningConfig.DEFAULT_HUD_CAPTURE_ENABLED;
    private int hudTilePx = D3HudProfile.TILE_PX;
    private int hudStrideFrames = D3HudProfile.STRIDE_FRAMES;
    private boolean hudCaptureConfigured;
    private long lastIconSeq;
    private long lastIconPollNs;
    private ByteBuffer iconBuffer;
    private Bitmap atlasBitmap;
    private int iconBufferSlots;
    private int iconBufferTilePx;

    // Pixel-delta dirty gate state (zero-alloc hot path)
    private int[] sampleTileOffsets;
    private int[] lastUploadedIconSamples;
    private int dirtyGateSlots;
    private int dirtyGateTilePx;
    private boolean atlasUploaded;
    private boolean forceAtlasUpload = true;
    private boolean lastWantAtlasUpToDate;
    private long lastAtlasUploadNs;
    private long atlasUploadCount;
    private long atlasSkipCount;
    private boolean lastEvadeFxActive;
    private long lastJoyRedrawNs;
    private float lastJoyKnobXPx = Float.NaN, lastJoyKnobYPx = Float.NaN;
    private boolean lastJoyVisualActive;
    private boolean joyTrailingPending;
    private final Rect joyDirtyPrev = new Rect();
    private final Rect joyDirtyCur = new Rect();
    private final Rect joyDirtyUnion = new Rect();
    private final Runnable joyTrailingRedraw = new Runnable() {
        @Override
        public void run() {
            joyTrailingPending = false;
            if (!attached || hostView == null || !hostView.isShown()) return;
            lastJoyRedrawNs = SystemClock.elapsedRealtimeNanos();
            renderer.computeJoystickBoundsPx(state, joyDirtyCur);
            joyDirtyUnion.set(joyDirtyPrev);
            joyDirtyUnion.union(joyDirtyCur);
            recordJoystickVisualState();
            invalidateViewRect(hostView, joyDirtyUnion);
        }
    };
    @SuppressWarnings("deprecation")
    private static void invalidateViewRect(View v, Rect r) {
        if (v == null) return;
        if (r != null && !r.isEmpty()) v.invalidate(r.left, r.top, r.right, r.bottom);
        else v.invalidate();
    }
    private void recordJoystickVisualState() {
        float jr = state.joyRadius();
        float tx = state.joyDrawX() + (state.lx() / (float) D3ArpgTouchState.STICK_MAX) * jr * 0.78f;
        float ty = state.joyDrawY() - (state.ly() / (float) D3ArpgTouchState.STICK_MAX) * jr * 0.78f;
        lastJoyKnobXPx = tx * density;
        lastJoyKnobYPx = ty * density;
        lastJoyVisualActive = state.isJoystickActive();
        renderer.computeJoystickBoundsPx(state, joyDirtyPrev);
    }

    // Finger-active lock: defer auto Combat <-> Menu switch while any finger is holding controls
    private boolean pendingAutoCombatSwitch;
    private boolean pendingAutoCombatValue;
    private boolean hasSyncedInitialHud;

    // 600ms 60Hz burst polling & one-shot predictive switch acceleration
    private long burstUntilNs;
    private boolean burstStrideActive;
    private long predictiveLeaveUntilNs;
    private long predictiveEnterUntilNs;

    private int lastPublishedButtons, lastPublishedLx, lastPublishedLy, lastPublishedRx, lastPublishedRy;

    private final Choreographer.FrameCallback frameCallback = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            if (!attached || !frameLoopRunning || editor.active) return;
            long nowNs = SystemClock.elapsedRealtimeNanos();
            boolean needRedraw = pollIconsIfDue(nowNs);
            if (pollNativeCooldowns(nowNs)) {
                needRedraw = true;
            }

            state.tick(nowNs);
            if (flushPendingAutoCombatIfIdle()) {
                needRedraw = true;
            }
            if (inputChangedSinceLastNotify()) {
                notifyInputChanged();
                needRedraw = true;
            }
            boolean evadeFxActive = state.evadeFxProgress(nowNs) >= 0f;
            boolean readyFlashActive = false;
            for (int i = 0; i < slotReadyFlashUntilNs.length; i++) {
                if (nowNs < slotReadyFlashUntilNs[i]) { readyFlashActive = true; break; }
            }
            if (evadeFxActive || readyFlashActive || lastEvadeFxActive) {
                needRedraw = true;
            }
            lastEvadeFxActive = evadeFxActive || readyFlashActive;
            if (needRedraw && hostView != null && hostView.isShown()) {
                hostView.invalidate();
            }
            syncBurstStride(nowNs);
            scheduleNextFrame(nowNs);
        }
    };

    public D3ArpgOverlayController(float density, Runnable onInputChanged) {
        this(density, nativeBridgeSource(), onInputChanged);
    }

    public D3ArpgOverlayController(float density, HudIconSource iconSource, Runnable onInputChanged) {
        this.density = density > 0f ? density : 1f;
        this.profile = new D3HudProfile();
        this.detector = new D3HudProfile.HudPresenceDetector();
        this.state = new D3ArpgTouchState();
        this.renderer = new D3ArpgTouchRenderer(this.density);
        this.iconSource = iconSource;
        this.onInputChanged = onInputChanged;
        Arrays.fill(pointerIds, -1);
    }

    /**
     * Reflection-based adapter to NativeBridge.configureHudCapture / pollHudIcons so
     * this controller works cleanly with zero compile-time coupling.
     */
    public static HudIconSource nativeBridgeSource() {
        return new ReflectionNativeBridgeSource();
    }

    public D3HudProfile profile() { return profile; }
    public D3HudProfile.HudPresenceDetector detector() { return detector; }
    public D3ArpgTouchState state() { return state; }
    public long atlasUploadCount() { return atlasUploadCount; }
    public long atlasSkipCount() { return atlasSkipCount; }

    public void setEditorListener(EditorListener listener) {
        this.editorListener = listener;
    }

    public boolean isEditing() {
        return editor.active;
    }

    public boolean isEditorCombatMode() {
        return editor.editCombatMode;
    }

    public boolean isEditorGroupMode() {
        return editor.groupMode;
    }

    public boolean isEditorSnapEnabled() {
        return editor.snapEnabled;
    }

    /** Configures dual-layer persistence (SharedPreferences + external shared JSON) and loads saved layout. */
    public void configurePersistence(Context context, String prefsName) {
        if (context != null) {
            this.appContext = context.getApplicationContext();
        }
        if (prefsName != null && !prefsName.isEmpty()) {
            this.prefsName = prefsName;
        }
        loadPersistedLayout(false);
    }

    /**
     * Loads persisted layout from SharedPreferences and/or external shared storage JSON
     * ({@value #EXTERNAL_LAYOUT_FILE}). External JSON takes precedence whenever prefs are empty
     * or the external file is newer (supports instant external JSON edits & APK reinstalls).
     */
    public boolean loadPersistedLayout(boolean onlyIfExternalNewer) {
        String prefsJson = null;
        long prefsTs = -1L;
        if (!onlyIfExternalNewer && appContext != null) {
            try {
                SharedPreferences sp = appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE);
                prefsJson = sp.getString(PREF_LAYOUT_JSON, null);
                prefsTs = D3ArpgTouchState.peekLayoutUpdatedAt(prefsJson);
            } catch (Throwable ignored) {
                prefsJson = null;
                prefsTs = -1L;
            }
        }

        File extFile = new File(EXTERNAL_LAYOUT_FILE);
        String extJson = null;
        long extTs = -1L;
        if (extFile.isFile() && extFile.canRead()) {
            extJson = readUtf8File(extFile);
            long parsedTs = D3ArpgTouchState.peekLayoutUpdatedAt(extJson);
            if (parsedTs >= 0L) {
                extTs = Math.max(parsedTs, extFile.lastModified());
            } else {
                extJson = null;
            }
        }

        if (onlyIfExternalNewer) {
            if (extJson != null && extTs > lastLoadedTimestampMs) {
                long imported = state.importLayoutJson(extJson);
                if (imported >= 0L) {
                    lastLoadedTimestampMs = extTs;
                    writePrefsJson(extJson);
                    renderer.invalidateStatic();
                    if (hostView != null) hostView.invalidate();
                    Log.i(TAG, "Reloaded newer external D3 layout JSON: " + EXTERNAL_LAYOUT_FILE);
                    return true;
                }
            }
            return false;
        }

        boolean useExternal = extJson != null && (prefsTs < 0L || extTs > prefsTs);
        String chosen = useExternal ? extJson : (prefsTs >= 0L ? prefsJson : null);
        if (chosen == null) return false;

        long imported = state.importLayoutJson(chosen);
        if (imported < 0L) return false;

        lastLoadedTimestampMs = useExternal ? extTs : Math.max(prefsTs, imported);
        if (useExternal) {
            writePrefsJson(chosen);
            Log.i(TAG, "Loaded D3 layout from external JSON: " + EXTERNAL_LAYOUT_FILE);
        } else {
            if (extTs < prefsTs) {
                writeExternalLayoutFile(chosen);
            }
            Log.i(TAG, "Loaded D3 layout from SharedPreferences (" + PREF_LAYOUT_JSON + ")");
        }
        renderer.invalidateStatic();
        if (hostView != null) hostView.invalidate();
        return true;
    }

    /**
     * Persists current layout overrides to SharedPreferences and best-effort mirrors to
     * {@value #EXTERNAL_LAYOUT_FILE}. Returns true if the external JSON file was also written.
     */
    public boolean savePersistedLayout() {
        long now = System.currentTimeMillis();
        String json = state.exportLayoutJson(now);
        writePrefsJson(json);
        boolean externalOk = writeExternalLayoutFile(json);
        long fileMtime = 0L;
        if (externalOk) {
            try {
                fileMtime = new File(EXTERNAL_LAYOUT_FILE).lastModified();
            } catch (Throwable ignored) {
            }
        }
        lastLoadedTimestampMs = Math.max(now, fileMtime);
        Log.i(TAG, "Saved D3 layout (prefs=ok, external=" + externalOk + ", path=" + EXTERNAL_LAYOUT_FILE + ")");
        return externalOk;
    }

    private void writePrefsJson(String json) {
        if (appContext == null || json == null) return;
        try {
            appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
                    .edit()
                    .putString(PREF_LAYOUT_JSON, json)
                    .apply();
        } catch (Throwable t) {
            Log.w(TAG, "Failed writing D3 layout to SharedPreferences: " + t.getMessage());
        }
    }

    private static boolean writeExternalLayoutFile(String json) {
        if (json == null) return false;
        try {
            File dir = new File(EXTERNAL_LAYOUT_DIR);
            if (!dir.isDirectory() && !dir.mkdirs()) {
                return false;
            }
            File target = new File(dir, "d3_touch_layout.json");
            File tmp = new File(dir, "d3_touch_layout.json.tmp");
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(bytes);
                fos.flush();
            }
            if (!tmp.renameTo(target)) {
                try (FileOutputStream fos = new FileOutputStream(target)) {
                    fos.write(bytes);
                    fos.flush();
                }
                // Clean up temp file if direct write succeeded
                tmp.delete();
            }
            return target.isFile();
        } catch (Throwable t) {
            Log.w(TAG, "External D3 layout JSON not writable (" + EXTERNAL_LAYOUT_FILE + "): " + t.getMessage());
            return false;
        }
    }

    private static String readUtf8File(File file) {
        try (FileInputStream fis = new FileInputStream(file)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int total = 0;
            int n;
            while ((n = fis.read(buf)) >= 0) {
                total += n;
                if (total > MAX_LAYOUT_JSON_BYTES) return null;
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }

    // --- Visual Layout Editor lifecycle & controls ---

    public void beginLayoutEdit() {
        if (editor.active) return;
        editSnapshotJson = state.exportLayoutJson(System.currentTimeMillis());
        pendingAutoCombatSwitch = false;
        lastEvadeFxActive = false;
        resetBurstState();
        releaseAll();
        Choreographer.getInstance().removeFrameCallback(frameCallback);

        editor.active = true;
        editor.editCombatMode = state.isCombatMode();
        editor.groupMode = true;
        editor.snapEnabled = true;
        editor.selectedTarget = 0;
        editor.dragging = false;
        editDragPointerId = -1;

        renderer.invalidateStatic();
        notifyEditorStateChanged();
        if (hostView != null) hostView.invalidate();
    }

    public void setEditorGroupMode(boolean group) {
        if (!editor.active) return;
        editor.groupMode = group;
        notifyEditorStateChanged();
        if (hostView != null) hostView.invalidate();
    }

    public void setEditorSnapEnabled(boolean snap) {
        if (!editor.active) return;
        editor.snapEnabled = snap;
        notifyEditorStateChanged();
        if (hostView != null) hostView.invalidate();
    }

    public void setEditorCombatMode(boolean combat) {
        if (!editor.active) return;
        if (editor.editCombatMode != combat) {
            editor.editCombatMode = combat;
            editor.selectedTarget = 0;
            editor.dragging = false;
            editDragPointerId = -1;
            state.endEditDrag();
            if (editorListener != null) editorListener.onEditorDragStateChanged(false);
            notifyEditorStateChanged();
            if (hostView != null) hostView.invalidate();
        }
    }

    public void adjustEditorScale(float deltaScale) {
        if (!editor.active) return;
        if (editor.selectedTarget == D3ArpgTouchState.EDIT_TARGET_NONE) {
            editor.selectedTarget = 0;
        }
        state.scaleEditTarget(editor.editCombatMode, editor.selectedTarget, editor.groupMode, deltaScale);
        notifyEditorStateChanged();
        if (hostView != null) hostView.invalidate();
    }

    public void resetEditorCurrentMode() {
        if (!editor.active) return;
        state.resetOverridesForMode(editor.editCombatMode);
        notifyEditorStateChanged();
        if (hostView != null) hostView.invalidate();
    }

    public void cancelLayoutEdit() {
        if (!editor.active) return;
        if (editSnapshotJson != null) {
            state.importLayoutJson(editSnapshotJson);
        }
        finishEditing();
    }

    public boolean saveAndFinishLayoutEdit() {
        if (!editor.active) return false;
        boolean externalSynced = savePersistedLayout();
        finishEditing();
        return externalSynced;
    }

    private void finishEditing() {
        editor.active = false;
        editor.dragging = false;
        editDragPointerId = -1;
        state.endEditDrag();
        editSnapshotJson = null;
        forceAtlasUpload = true;
        lastEvadeFxActive = false;
        renderer.invalidateStatic();
        if (attached && frameLoopRunning) {
            scheduleNextFrame(SystemClock.elapsedRealtimeNanos());
        }
        notifyInputChanged();
        if (hostView != null) hostView.invalidate();
    }

    private void notifyEditorStateChanged() {
        if (editorListener == null) return;
        String desc = state.describeEditSelection(editor.editCombatMode, editor.selectedTarget, editor.groupMode);
        float scale = state.getEditTargetScale(editor.editCombatMode, editor.selectedTarget, editor.groupMode);
        editorListener.onEditorStateChanged(desc, editor.editCombatMode, editor.groupMode, editor.snapEnabled, scale);
    }

    // --- Standard overlay lifecycle ---

    /**
     * Hot-applies touch feel and HUD capture/hysteresis tuning immediately (0s, no restart).
     * Reconfigures native Vulkan HUD capture and strip atlas buffers whenever HUD settings change.
     */
    public void applyTuning(D3TuningConfig cfg) {
        if (cfg == null) return;
        state.applyTuning(cfg);
        detector.setHysteresisFrames(cfg.hudEnterFrames, cfg.hudLeaveFrames);

        boolean roisChanged = profile.setNativeAspect1610(cfg.nativeAspect1610);
        if (profile.applyRoisOverride(cfg.hudRoisOverride, cfg.hudRoisOverrideCount)) {
            roisChanged = true;
        }

        boolean captureChanged = (this.hudCaptureEnabled != cfg.hudCaptureEnabled)
                || (this.hudTilePx != cfg.hudTilePx)
                || (this.hudStrideFrames != cfg.hudStrideFrames)
                || roisChanged;

        this.hudCaptureEnabled = cfg.hudCaptureEnabled;
        this.hudTilePx = cfg.hudTilePx;
        this.hudStrideFrames = cfg.hudStrideFrames;

        if (captureChanged) {
            lastIconSeq = 0L;
            lastIconPollNs = 0L;
            hasSyncedInitialHud = false;
            forceAtlasUpload = true;
            lastAtlasUploadNs = 0L;
            lastWantAtlasUpToDate = false;
            resetBurstState();
            if (!hudCaptureEnabled) {
                if (iconSource != null) {
                    iconSource.configure(false, null, 0, hudTilePx, hudStrideFrames);
                }
                hudCaptureConfigured = false;
                Arrays.fill(slotHasIcon, false);
                Arrays.fill(slotTileIndex, -1);
                Arrays.fill(slotCdRemTicks, 0);
                Arrays.fill(slotCdTotalTicks, 0);
                Arrays.fill(slotPowerSno, -1);
                Arrays.fill(slotReadyFlashUntilNs, 0L);
                lastNativeActiveMask = 0;
                anyNativeCdActive = false;
                fastNativeCdActive = false;
                recycleAtlasBitmap();
            } else {
                hudCaptureConfigured = false;
                if (attached) {
                    ensureHudCaptureConfigured();
                }
            }
        }
        renderer.invalidateStatic();
        if (hostView != null) hostView.invalidate();
        Log.i(TAG, "Applied D3 tuning to overlay: dz=" + state.joyDeadzoneDp()
                + " travel=" + state.joyTravelDp()
                + " instantRun=" + state.joyInstantRun()
                + " menuDz=" + state.menuJoyDeadzone()
                + " evadeSwipe=" + state.evadeSwipeDp()
                + " evadeMs=" + state.evadePulseMs()
                + " minTapMs=" + state.minTapPulseMs()
                + " hud=" + hudCaptureEnabled + "/" + hudTilePx + "px/s" + hudStrideFrames
                + " enter=" + detector.enterCombatFrames() + " leave=" + detector.leaveCombatFrames()
                + " captureReconfig=" + captureChanged);
    }

    public void onAttached(View view) {
        this.hostView = view;
        this.attached = true;
        if (view != null && Build.VERSION.SDK_INT >= 30) {
            view.requestUnbufferedDispatch(InputDevice.SOURCE_CLASS_POINTER);
        }
        forceAtlasUpload = true;
        lastEvadeFxActive = false;
        renderer.invalidateStatic();
        ensureHudCaptureConfigured();
        if (!frameLoopRunning) {
            frameLoopRunning = true;
        }
        if (!editor.active) {
            scheduleNextFrame(SystemClock.elapsedRealtimeNanos());
        }
        if (view != null) view.invalidate();
    }

    public void onDetached() {
        attached = false;
        if (frameLoopRunning) {
            frameLoopRunning = false;
            Choreographer.getInstance().removeFrameCallback(frameCallback);
        }
        if (hostView != null && joyTrailingPending) {
            hostView.removeCallbacks(joyTrailingRedraw);
            joyTrailingPending = false;
        }
        if (atlasUploadCount + atlasSkipCount > 0L) {
            long totalPolls = atlasUploadCount + atlasSkipCount;
            long skipPct = (atlasSkipCount * 100L) / totalPolls;
            Log.i(TAG, "HUD dirty-gate stats: uploads=" + atlasUploadCount
                    + " skips=" + atlasSkipCount + " (" + skipPct + "% skipped)");
        }
        atlasUploadCount = 0L;
        atlasSkipCount = 0L;
        lastEvadeFxActive = false;
        hasSyncedInitialHud = false;
        lastIconSeq = 0L;
        lastNativeActiveMask = 0;
        lastLoggedNativeMask = 0;
        Arrays.fill(lastNativeHudSlots, -1);
        Arrays.fill(slotCdRemTicks, 0);
        Arrays.fill(slotCdTotalTicks, 0);
        Arrays.fill(slotReadyFlashUntilNs, 0L);
        anyNativeCdActive = false;
        fastNativeCdActive = false;
        detector.reset();
        resetBurstState();
        releaseAll();
        if (hudCaptureConfigured && iconSource != null) {
            iconSource.configure(false, null, 0, hudTilePx, hudStrideFrames);
            hudCaptureConfigured = false;
        }
        renderer.release();
        recycleAtlasBitmap();
        hostView = null;
    }

    public void onSizeChanged(int widthPx, int heightPx,
                              int safeLeftPx, int safeTopPx, int safeRightPx, int safeBottomPx,
                              boolean tablet) {
        if (widthPx <= 0 || heightPx <= 0) return;
        this.widthPx = widthPx;
        this.heightPx = heightPx;
        if (profile.selectDisplayAspect((float) widthPx / (float) heightPx)) {
            hudCaptureConfigured = false;
            lastIconSeq = 0L;
            forceAtlasUpload = true;
            lastAtlasUploadNs = 0L;
            if (attached) ensureHudCaptureConfigured();
        }
        releaseAll();
        state.resize(
                widthPx / density, heightPx / density,
                safeLeftPx / density, safeTopPx / density,
                safeRightPx / density, safeBottomPx / density,
                tablet);
        renderer.invalidateStatic();
        if (editor.active) notifyEditorStateChanged();
        if (hostView != null) hostView.invalidate();
    }

    public void setMode(int mode) {
        pendingAutoCombatSwitch = false;
        state.setModeSetting(mode);
        forceAtlasUpload = true;
        if (!state.isCombatMode()) {
            lastWantAtlasUpToDate = false;
        }
        renderer.invalidateStatic();
        notifyInputChanged();
        if (hostView != null) hostView.invalidate();
    }

    public int getMode() {
        return state.getModeSetting();
    }

    public boolean isCombatMode() {
        return state.isCombatMode();
    }

    public void setOpacity(float alpha) {
        renderer.setOpacity(alpha);
        if (hostView != null) hostView.invalidate();
    }

    public float getOpacity() {
        return renderer.getOpacity();
    }

    /** Updates HUD capture ROIs at runtime and reconfigures native Vulkan capture if attached. */
    public void updateHudRois(float[] uvRects4, int count) {
        profile.updateRois(uvRects4, count, true);
        detector.reset();
        pendingAutoCombatSwitch = false;
        hasSyncedInitialHud = false;
        forceAtlasUpload = true;
        lastAtlasUploadNs = 0L;
        lastWantAtlasUpToDate = false;
        resetBurstState();
        lastIconSeq = 0L;
        hudCaptureConfigured = false;
        if (attached) ensureHudCaptureConfigured();
    }

    public void releaseAll() {
        Arrays.fill(pointerIds, -1);
        state.cancelAll();
        flushPendingAutoCombatIfIdle();
        notifyInputChanged();
        if (hostView != null) hostView.invalidate();
    }

    /**
     * Handles multi-touch events from the host View (or single-pointer drag in layout editor mode).
     */
    public boolean onTouchEvent(MotionEvent e) {
        if (e == null) return false;
        if (editor.active) {
            return handleEditorTouch(e);
        }

        long nowNs = SystemClock.elapsedRealtimeNanos();
        int action = e.getActionMasked();
        int index = e.getActionIndex();
        int prevButtons = state.buttons();
        boolean prevCombat = state.isCombatMode();
        boolean prevEvadeActive = state.evadeFxProgress(nowNs) >= 0f;
        if (joyDirtyPrev.isEmpty()) renderer.computeJoystickBoundsPx(state, joyDirtyPrev);

        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            int slot = allocateSlot(e.getPointerId(index));
            if (slot >= 0) {
                state.onDown(slot, e.getX(index) / density, e.getY(index) / density, nowNs);
                int downBit = state.buttonBitForSlot(slot);
                if (isSwitchTriggerBit(downBit)) {
                    armBurstWindow(nowNs);
                }
            }
        } else if (action == MotionEvent.ACTION_MOVE) {
            int count = e.getPointerCount();
            for (int i = 0; i < count; i++) {
                int slot = findSlot(e.getPointerId(i));
                if (slot >= 0) {
                    state.onMove(slot, e.getX(i) / density, e.getY(i) / density, nowNs);
                }
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
            int slot = findSlot(e.getPointerId(index));
            if (slot >= 0) {
                boolean wasCombat = state.isCombatMode();
                int upBit = state.buttonBitForSlot(slot);
                state.onUp(slot, nowNs);
                pointerIds[slot] = -1;
                armBurstWindow(nowNs);
                if (wasCombat && isCombatLeaveTriggerBit(upBit)) {
                    predictiveLeaveUntilNs = nowNs + BURST_WINDOW_NS;
                    predictiveEnterUntilNs = 0L;
                } else if (!wasCombat && isMenuExitTriggerBit(upBit)) {
                    predictiveEnterUntilNs = nowNs + BURST_WINDOW_NS;
                    predictiveLeaveUntilNs = 0L;
                }
            }
            if (action == MotionEvent.ACTION_UP) {
                for (int sIdx = 0; sIdx < pointerIds.length; sIdx++) {
                    if (pointerIds[sIdx] >= 0) {
                        state.onCancel(sIdx, nowNs);
                        pointerIds[sIdx] = -1;
                    }
                }
            }
        } else if (action == MotionEvent.ACTION_CANCEL) {
            for (int s = 0; s < pointerIds.length; s++) {
                if (pointerIds[s] >= 0) {
                    state.onCancel(s, nowNs);
                    pointerIds[s] = -1;
                }
            }
        }

        boolean editTapped = state.consumeEditRequested();
        flushPendingAutoCombatIfIdle();
        notifyInputChanged();
        boolean hasPulses = state.hasActivePulses(nowNs);
        boolean evadeNow = state.evadeFxProgress(nowNs) >= 0f;
        if (hasPulses || evadeNow || isBurstActive(nowNs)) {
            scheduleNextFrame(nowNs);
        }
        if (hostView != null) {
            boolean moveOnlyJoy = (action == MotionEvent.ACTION_MOVE)
                    && (state.buttons() == prevButtons)
                    && (state.isCombatMode() == prevCombat)
                    && !editTapped && !hasPulses && !evadeNow && !prevEvadeActive;
            if (moveOnlyJoy) {
                float jr = state.joyRadius();
                float txPx = (state.joyDrawX() + (state.lx() / (float) D3ArpgTouchState.STICK_MAX) * jr * 0.78f) * density;
                float tyPx = (state.joyDrawY() - (state.ly() / (float) D3ArpgTouchState.STICK_MAX) * jr * 0.78f) * density;
                boolean joyAct = state.isJoystickActive();
                boolean movedEnough = Float.isNaN(lastJoyKnobXPx) || joyAct != lastJoyVisualActive
                        || Math.abs(txPx - lastJoyKnobXPx) >= JOY_VISUAL_MIN_DELTA_PX
                        || Math.abs(tyPx - lastJoyKnobYPx) >= JOY_VISUAL_MIN_DELTA_PX;
                if (movedEnough) {
                    if (lastJoyRedrawNs != 0L && (nowNs - lastJoyRedrawNs) < JOY_VISUAL_INTERVAL_NS) {
                        if (!joyTrailingPending) {
                            joyTrailingPending = true;
                            hostView.postDelayed(joyTrailingRedraw, 34L);
                        }
                    } else {
                        if (joyTrailingPending) {
                            hostView.removeCallbacks(joyTrailingRedraw);
                            joyTrailingPending = false;
                        }
                        lastJoyRedrawNs = nowNs;
                        renderer.computeJoystickBoundsPx(state, joyDirtyCur);
                        joyDirtyUnion.set(joyDirtyPrev);
                        joyDirtyUnion.union(joyDirtyCur);
                        recordJoystickVisualState();
                        invalidateViewRect(hostView, joyDirtyUnion);
                    }
                }
            } else {
                if (joyTrailingPending) {
                    hostView.removeCallbacks(joyTrailingRedraw);
                    joyTrailingPending = false;
                }
                lastJoyRedrawNs = nowNs;
                recordJoystickVisualState();
                hostView.invalidate();
            }
        }

        if (editTapped && editorListener != null) {
            editorListener.onLayoutEditRequested();
        }
        return true;
    }

    private boolean handleEditorTouch(MotionEvent e) {
        int action = e.getActionMasked();
        int index = e.getActionIndex();
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            if (editDragPointerId < 0) {
                float xDp = e.getX(index) / density;
                float yDp = e.getY(index) / density;
                int hit = state.hitEditTarget(editor.editCombatMode, xDp, yDp);
                if (hit != D3ArpgTouchState.EDIT_TARGET_NONE) {
                    editor.selectedTarget = hit;
                    editor.dragging = true;
                    editDragPointerId = e.getPointerId(index);
                    editDownX = xDp;
                    editDownY = yDp;
                    state.beginEditDrag(editor.editCombatMode, hit, editor.groupMode);
                    if (hostView != null) {
                        hostView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    }
                    if (editorListener != null) editorListener.onEditorDragStateChanged(true);
                    notifyEditorStateChanged();
                    if (hostView != null) hostView.invalidate();
                }
            }
        } else if (action == MotionEvent.ACTION_MOVE) {
            if (editDragPointerId >= 0) {
                int ptrIdx = e.findPointerIndex(editDragPointerId);
                if (ptrIdx >= 0) {
                    float xDp = e.getX(ptrIdx) / density;
                    float yDp = e.getY(ptrIdx) / density;
                    state.updateEditDrag(xDp - editDownX, yDp - editDownY, editor.snapEnabled);
                    notifyEditorStateChanged();
                    if (hostView != null) hostView.invalidate();
                }
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP
                || action == MotionEvent.ACTION_CANCEL) {
            if (editDragPointerId >= 0
                    && (action == MotionEvent.ACTION_CANCEL || e.getPointerId(index) == editDragPointerId)) {
                editDragPointerId = -1;
                editor.dragging = false;
                state.endEditDrag();
                if (editorListener != null) editorListener.onEditorDragStateChanged(false);
                notifyEditorStateChanged();
                if (hostView != null) hostView.invalidate();
            }
        }
        return true;
    }

    /**
     * Frame render entry point called from View.onDraw().
     */
    public void onFrame(Canvas canvas, long nowNs) {
        if (canvas == null) return;
        if (nowNs <= 0L) nowNs = SystemClock.elapsedRealtimeNanos();

        if (!editor.active) {
            if (attached && hudCaptureEnabled && !hudCaptureConfigured) {
                ensureHudCaptureConfigured();
            }
            state.tick(nowNs);
            pollIconsIfDue(nowNs);
            pollNativeCooldowns(nowNs);
            flushPendingAutoCombatIfIdle();
        }

        boolean showLiveIcons = hudCaptureEnabled && atlasUploaded
                && atlasBitmap != null && !atlasBitmap.isRecycled()
                && (detector.isCombatHudActive() || state.getModeSetting() == D3ArpgTouchState.MODE_COMBAT);

        int w = widthPx > 0 ? widthPx : canvas.getWidth();
        int h = heightPx > 0 ? heightPx : canvas.getHeight();
        renderer.draw(canvas, w, h, state, atlasBitmap, hudTilePx, slotTileIndex,
                slotCdRemTicks, slotCdTotalTicks,
                slotReadyFlashUntilNs, showLiveIcons, nowNs, editor.active ? editor : null);
    }

    /**
     * Reads [buttons, lx, ly, rx, ry] into outButtonsAndAxes (length >= 5) for NativeBridge.input().
     */
    public void readInput(int[] outButtonsAndAxes) {
        if (editor.active) {
            if (outButtonsAndAxes != null && outButtonsAndAxes.length >= 5) {
                outButtonsAndAxes[0] = 0;
                outButtonsAndAxes[1] = 0;
                outButtonsAndAxes[2] = 0;
                outButtonsAndAxes[3] = 0;
                outButtonsAndAxes[4] = 0;
            }
            return;
        }
        state.readInput(outButtonsAndAxes, SystemClock.elapsedRealtimeNanos());
    }

    /**
     * Polls live HUD horizontal strip atlas at most once per ICON_POLL_INTERVAL_NS (~40 Hz steady,
     * 60 Hz burst). Always runs HUD presence/mode detection so 19.2ms Combat <-> Menu switching has
     * zero regression, while gating {@code atlasBitmap.copyPixelsFromBuffer} and {@code View.invalidate}
     * behind a zero-allocation pixel-delta check across visible combat icon slots (0..6).
     * Returns true only when overlay redraw is actually required.
     */
    public boolean pollIconsIfDue(long nowNs) {
        if (!attached || editor.active || !hudCaptureEnabled || iconSource == null || !hudCaptureConfigured) return false;
        boolean burst = isBurstActive(nowNs);
        long minInterval = burst ? BURST_POLL_INTERVAL_NS : ICON_POLL_INTERVAL_NS;
        if (lastIconPollNs != 0L && (nowNs - lastIconPollNs) < minInterval) return false;
        lastIconPollNs = nowNs;

        int count = profile.roiCount();
        ensureIconResources(count);
        if (iconBuffer == null || atlasBitmap == null) return false;

        iconBuffer.clear();
        long newSeq = iconSource.poll(lastIconSeq, iconBuffer);
        if (newSeq <= 0L || newSeq == lastIconSeq) return false;
        lastIconSeq = newSeq;

        // 1. Analyze battle HUD presence, Slot 9 bottom anchor & per-slot icon validity (always runs)
        boolean fastLeave = predictiveLeaveUntilNs > 0L && nowNs < predictiveLeaveUntilNs;
        boolean fastEnter = predictiveEnterUntilNs > 0L && nowNs < predictiveEnterUntilNs;
        boolean modeChanged = detector.analyzeStrip(iconBuffer, count, hudTilePx, fastLeave, fastEnter);

        boolean slotMaskChanged = false;
        boolean anySlotHasIcon = false;
        int slotMaskBits = 0;
        for (int i = 0; i < D3HudProfile.ICON_SLOT_COUNT; i++) {
            int tileIdx = detector.slotAtlasTile(i);
            boolean has = tileIdx >= 0;
            if (slotHasIcon[i] != has || slotTileIndex[i] != tileIdx) {
                slotHasIcon[i] = has;
                slotTileIndex[i] = tileIdx;
                slotMaskChanged = true;
            }
            if (has) {
                anySlotHasIcon = true;
                slotMaskBits |= (1 << i);
            }
        }
        if (slotMaskChanged && state.isCombatMode()) {
            Log.i(TAG, String.format(java.util.Locale.US,
                    "HUD dynamic skill map: mask=0x%02x (A->t%d ZR->t%d Y->t%d X->t%d B->t%d ZL->t%d R->t%d)",
                    slotMaskBits,
                    slotTileIndex[D3HudProfile.SLOT_SKILL_A],
                    slotTileIndex[D3HudProfile.SLOT_SKILL_ZR],
                    slotTileIndex[D3HudProfile.SLOT_SKILL_Y],
                    slotTileIndex[D3HudProfile.SLOT_SKILL_X],
                    slotTileIndex[D3HudProfile.SLOT_SKILL_B],
                    slotTileIndex[D3HudProfile.SLOT_SKILL_ZL],
                    slotTileIndex[D3HudProfile.SLOT_POTION_R]));
        }

        boolean uiModeChanged = false;
        boolean initialSync = !hasSyncedInitialHud;
        hasSyncedInitialHud = true;
        if ((initialSync || modeChanged) && state.getModeSetting() == D3ArpgTouchState.MODE_AUTO) {
            boolean nextCombat = detector.isCombatHudActive();
            if (modeChanged) {
                predictiveLeaveUntilNs = 0L;
                predictiveEnterUntilNs = 0L;
            }
            pendingAutoCombatValue = nextCombat;
            if (state.hasActiveTouch()) {
                // Finger-active lock: defer mode transition until all fingers release
                pendingAutoCombatSwitch = true;
            } else {
                pendingAutoCombatSwitch = false;
                if (state.setAutoCombatActive(pendingAutoCombatValue)) {
                    uiModeChanged = true;
                    renderer.invalidateStatic();
                    notifyInputChanged();
                    Log.i(TAG, "Auto mode -> " + (nextCombat ? "COMBAT" : "MENU")
                            + " (init=" + initialSync + " burst=" + burst
                            + " fastL=" + fastLeave + " fastE=" + fastEnter
                            + " life=" + String.format(java.util.Locale.US, "%.2f", detector.lastLifeRedRatio())
                            + " sk=" + detector.lastPopulatedSkills()
                            + " botMean=" + String.format(java.util.Locale.US, "%.1f", detector.lastBotMean())
                            + " botP95=" + detector.lastBotP95()
                            + " scrim=" + detector.isBottomScrimActive() + ")");
                }
            }
        }

        // 2. Gate bitmap upload & overlay invalidation when live icons are hidden (e.g. Menu mode)
        boolean liveIconsEligible = detector.isCombatHudActive()
                || state.getModeSetting() == D3ArpgTouchState.MODE_COMBAT;
        boolean combatIconsVisible = state.isCombatMode() && liveIconsEligible;
        boolean combatIconsPending = pendingAutoCombatSwitch && pendingAutoCombatValue && liveIconsEligible;
        boolean wantAtlasUpToDate = (combatIconsVisible || combatIconsPending) && anySlotHasIcon;
        boolean visibilityChanged = (wantAtlasUpToDate != lastWantAtlasUpToDate);
        lastWantAtlasUpToDate = wantAtlasUpToDate;

        if (!wantAtlasUpToDate) {
            atlasSkipCount++;
            boolean changed = uiModeChanged || visibilityChanged || (combatIconsVisible && slotMaskChanged);
            if (changed) renderer.invalidateDynamicButtons();
            return changed;
        }

        // 3. Zero-allocation pixel-delta dirty gate across visible combat icon slots (0..6)
        boolean fallbackDue = (lastAtlasUploadNs == 0L)
                || ((nowNs - lastAtlasUploadNs) >= ATLAS_FALLBACK_REFRESH_NS);
        boolean needAtlasUpload = !atlasUploaded
                || forceAtlasUpload
                || uiModeChanged
                || modeChanged
                || visibilityChanged
                || slotMaskChanged
                || fallbackDue
                || hasVisibleIconPixelDelta(iconBuffer, count, hudTilePx);

        if (!needAtlasUpload) {
            atlasSkipCount++;
            return false;
        }

        // 4. Single-shot zero-alloc upload into horizontal strip atlas Bitmap + snapshot commit
        iconBuffer.rewind();
        atlasBitmap.copyPixelsFromBuffer(iconBuffer);
        iconBuffer.clear();
        captureIconSampleSnapshot(iconBuffer, count, hudTilePx);
        atlasUploaded = true;
        forceAtlasUpload = false;
        lastAtlasUploadNs = nowNs;
        atlasUploadCount++;
        renderer.invalidateDynamicButtons();
        return true;
    }

    private boolean flushPendingAutoCombatIfIdle() {
        if (!pendingAutoCombatSwitch) return false;
        if (state.getModeSetting() != D3ArpgTouchState.MODE_AUTO) {
            pendingAutoCombatSwitch = false;
            return false;
        }
        if (state.hasActiveTouch()) return false;
        pendingAutoCombatSwitch = false;
        if (state.setAutoCombatActive(pendingAutoCombatValue)) {
            renderer.invalidateStatic();
            notifyInputChanged();
            Log.i(TAG, "Auto mode (deferred release) -> " + (pendingAutoCombatValue ? "COMBAT" : "MENU")
                    + " (life=" + String.format(java.util.Locale.US, "%.2f", detector.lastLifeRedRatio())
                    + " botMean=" + String.format(java.util.Locale.US, "%.1f", detector.lastBotMean())
                    + " botP95=" + detector.lastBotP95()
                    + " scrim=" + detector.isBottomScrimActive() + ")");
            return true;
        }
        return false;
    }

    private boolean isBurstActive(long nowNs) {
        return burstUntilNs > 0L && nowNs < burstUntilNs;
    }

    private void armBurstWindow(long nowNs) {
        long until = nowNs + BURST_WINDOW_NS;
        if (until > burstUntilNs) {
            burstUntilNs = until;
        }
        syncBurstStride(nowNs);
    }

    private void resetBurstState() {
        burstUntilNs = 0L;
        predictiveLeaveUntilNs = 0L;
        predictiveEnterUntilNs = 0L;
        burstStrideActive = false;
    }

    /**
     * Dynamically upgrades native Vulkan HUD capture stride to 1 (60 Hz) during the 600ms
     * burst window and restores the configured steady-state stride afterward.
     * Changing only stride_frames in backend_vulkan_hud_capture.inc performs zero reallocations.
     */
    private void syncBurstStride(long nowNs) {
        boolean wantBurst = attached && !editor.active && hudCaptureEnabled
                && hudCaptureConfigured && hudStrideFrames > 1 && iconSource != null
                && isBurstActive(nowNs);
        if (wantBurst == burstStrideActive) return;
        burstStrideActive = wantBurst;
        int stride = wantBurst ? 1 : hudStrideFrames;
        iconSource.configure(true, profile.copyRoiRects(), profile.roiCount(), hudTilePx, stride);
    }

    private static boolean isSwitchTriggerBit(int bit) {
        return bit == D3ArpgTouchState.BIT_PLUS
                || bit == D3ArpgTouchState.BIT_MINUS
                || bit == D3ArpgTouchState.BIT_DPAD_DOWN
                || bit == D3ArpgTouchState.BIT_A
                || bit == D3ArpgTouchState.BIT_B;
    }

    private static boolean isCombatLeaveTriggerBit(int bit) {
        return bit == D3ArpgTouchState.BIT_PLUS
                || bit == D3ArpgTouchState.BIT_MINUS
                || bit == D3ArpgTouchState.BIT_DPAD_DOWN;
    }

    private static boolean isMenuExitTriggerBit(int bit) {
        return bit == D3ArpgTouchState.BIT_B
                || bit == D3ArpgTouchState.BIT_PLUS
                || bit == D3ArpgTouchState.BIT_MINUS;
    }

    /**
     * Schedules the next Choreographer tick:
     *   - Per-VSync during active 600ms burst windows, evade animations, or short-tap pulses;
     *   - 20ms delayed callback in steady state (aligns to 120Hz 3rd VSync = 25ms / 40Hz).
     */
    /**
     * Zero-allocation sub-microsecond read of Diablo III's native 60Hz skill & potion cooldowns
     * (UI_CooldownProgress start/end ticks + GetCurrentGameTick + exact Switch button_enum map).
     * Returns true if any visual cooldown state or equipped-skill mapping changed.
     */
    private boolean pollNativeCooldowns(long nowNs) {
        if (nativeCdBridgeUnavailable || !attached || editor.active) return false;
        int activeMask;
        try {
            activeMask = NativeBridge.readD3SkillCooldowns(nativeCdBuf);
        } catch (UnsatisfiedLinkError | NoSuchMethodError e) {
            nativeCdBridgeUnavailable = true;
            return false;
        }
        boolean changed = false;
        boolean anyActive = false;
        boolean fastActive = false;

        boolean nativeSlotsChanged = (activeMask != lastNativeActiveMask);
        if (!nativeSlotsChanged && activeMask != 0) {
            for (int i = 0; i < D3HudProfile.ICON_SLOT_COUNT; i++) {
                int hs = ((activeMask & (1 << i)) != 0) ? nativeCdBuf[i * 4 + 2] : -1;
                if (hs != lastNativeHudSlots[i]) {
                    nativeSlotsChanged = true;
                    break;
                }
            }
        }
        if (nativeSlotsChanged) {
            lastNativeActiveMask = activeMask;
            for (int i = 0; i < D3HudProfile.ICON_SLOT_COUNT; i++) {
                lastNativeHudSlots[i] = ((activeMask & (1 << i)) != 0) ? nativeCdBuf[i * 4 + 2] : -1;
            }
            detector.setNativeHotbarState(nativeCdBuf, activeMask);
            for (int i = 0; i < D3HudProfile.ICON_SLOT_COUNT; i++) {
                int tileIdx = detector.slotAtlasTile(i);
                boolean has = tileIdx >= 0;
                if (slotHasIcon[i] != has || slotTileIndex[i] != tileIdx) {
                    slotHasIcon[i] = has;
                    slotTileIndex[i] = tileIdx;
                    changed = true;
                }
            }
        }
        if (activeMask != 0 && state.isCombatMode() && activeMask != lastLoggedNativeMask) {
            lastLoggedNativeMask = activeMask;
            Log.i(TAG, String.format(java.util.Locale.US,
                    "D3 native hotbar: mask=0x%02x (A:h%d/t%d/sno=%d ZR:h%d/t%d/sno=%d Y:h%d/t%d/sno=%d X:h%d/t%d/sno=%d B:h%d/t%d/sno=%d ZL:h%d/t%d/sno=%d R:h%d/t%d)",
                    activeMask,
                    nativeCdBuf[0 * 4 + 2], slotTileIndex[0], nativeCdBuf[0 * 4 + 3],
                    nativeCdBuf[5 * 4 + 2], slotTileIndex[5], nativeCdBuf[5 * 4 + 3],
                    nativeCdBuf[3 * 4 + 2], slotTileIndex[3], nativeCdBuf[3 * 4 + 3],
                    nativeCdBuf[2 * 4 + 2], slotTileIndex[2], nativeCdBuf[2 * 4 + 3],
                    nativeCdBuf[1 * 4 + 2], slotTileIndex[1], nativeCdBuf[1 * 4 + 3],
                    nativeCdBuf[4 * 4 + 2], slotTileIndex[4], nativeCdBuf[4 * 4 + 3],
                    nativeCdBuf[6 * 4 + 2], slotTileIndex[6]));
        }

        for (int i = 0; i < D3HudProfile.ICON_SLOT_COUNT; i++) {
            int rem = (activeMask != 0) ? Math.max(0, nativeCdBuf[i * 4 + 0]) : 0;
            int tot = (activeMask != 0 && rem > 0) ? Math.max(rem, nativeCdBuf[i * 4 + 1]) : 0;
            int sno = (activeMask != 0) ? nativeCdBuf[i * 4 + 3] : -1;
            int prevRem = slotCdRemTicks[i];
            int prevTot = slotCdTotalTicks[i];
            slotPowerSno[i] = sno;

            if (prevRem > 0 && rem == 0 && activeMask != 0) {
                slotReadyFlashUntilNs[i] = nowNs + READY_FLASH_NS;
                changed = true;
                if (state.isCombatMode()) {
                    Log.i(TAG, "D3 native CD READY: slot=" + i + " sno=" + sno);
                }
            } else if (prevRem == 0 && rem > 0 && state.isCombatMode()) {
                changed = true;
                Log.i(TAG, String.format(java.util.Locale.US,
                        "D3 native CD START: slot=%d sno=%d rem=%.2fs total=%.2fs",
                        i, sno, rem / 60.0f, tot / 60.0f));
            } else if (rem != prevRem || tot != prevTot) {
                changed = true;
            }
            slotCdRemTicks[i] = rem;
            slotCdTotalTicks[i] = tot;
            if (rem > 0) {
                anyActive = true;
                if (rem <= 90) fastActive = true; // <1.5s -> 60 FPS for crisp 0.9..0.1 countdown
            }
        }
        anyNativeCdActive = anyActive;
        fastNativeCdActive = fastActive;
        if (changed) {
            renderer.invalidateDynamicButtons();
        }
        return changed;
    }

    private void scheduleNextFrame(long nowNs) {
        if (!attached || !frameLoopRunning || editor.active) return;
        Choreographer ch = Choreographer.getInstance();
        ch.removeFrameCallback(frameCallback);
        boolean readyFlash = false;
        for (int i = 0; i < slotReadyFlashUntilNs.length; i++) {
            if (nowNs < slotReadyFlashUntilNs[i]) { readyFlash = true; break; }
        }
        if (state.hasActivePulses(nowNs)
                || state.evadeFxProgress(nowNs) >= 0f
                || readyFlash
                || fastNativeCdActive
                || isBurstActive(nowNs)) {
            ch.postFrameCallback(frameCallback);
        } else if (anyNativeCdActive) {
            ch.postFrameCallbackDelayed(frameCallback, COOLDOWN_POLL_DELAY_MS);
        } else {
            ch.postFrameCallbackDelayed(frameCallback, IDLE_POLL_DELAY_MS);
        }
    }

    private void ensureHudCaptureConfigured() {
        if (iconSource == null || !hudCaptureEnabled || hudCaptureConfigured) return;
        int count = profile.roiCount();
        ensureIconResources(count);
        iconSource.configure(true, profile.copyRoiRects(), count, hudTilePx, hudStrideFrames);
        hudCaptureConfigured = true;
    }

    private void ensureIconResources(int count) {
        if (count <= 0) return;
        int tilePx = hudTilePx;
        int stripW = count * tilePx;
        int needed = stripW * tilePx * 4;
        if (iconBuffer == null || iconBufferSlots != count || iconBufferTilePx != tilePx || iconBuffer.capacity() != needed) {
            iconBuffer = ByteBuffer.allocateDirect(needed).order(ByteOrder.LITTLE_ENDIAN);
            iconBufferSlots = count;
            iconBufferTilePx = tilePx;
            rebuildDirtyGateBuffers(count, tilePx);
        } else if (sampleTileOffsets == null || lastUploadedIconSamples == null
                || dirtyGateSlots != count || dirtyGateTilePx != tilePx) {
            rebuildDirtyGateBuffers(count, tilePx);
        }
        if (atlasBitmap == null || atlasBitmap.isRecycled()
                || atlasBitmap.getWidth() != stripW || atlasBitmap.getHeight() != tilePx) {
            recycleAtlasBitmap();
            atlasBitmap = Bitmap.createBitmap(stripW, tilePx, Bitmap.Config.ARGB_8888);
        }
    }

    private void recycleAtlasBitmap() {
        if (atlasBitmap != null && !atlasBitmap.isRecycled()) {
            atlasBitmap.recycle();
        }
        atlasBitmap = null;
        atlasUploaded = false;
        forceAtlasUpload = true;
        lastAtlasUploadNs = 0L;
        lastWantAtlasUpToDate = false;
        Arrays.fill(slotHasIcon, false);
                Arrays.fill(slotTileIndex, -1);
    }

    /**
     * Zero-allocation pixel-delta check across visible combat icon slots (0..6) inside the circular
     * mask drawn by {@link D3ArpgTouchRenderer}. Compares against the last uploaded snapshot so
     * gradual dimming/brightening accumulates naturally while filtering micro-noise (<= 6 or < 3
     * points per slot).
     */
    private boolean hasVisibleIconPixelDelta(ByteBuffer buf, int count, int tilePx) {
        int[] offsets = sampleTileOffsets;
        int[] prevSamples = lastUploadedIconSamples;
        if (buf == null || offsets == null || prevSamples == null || count <= 0 || tilePx <= 0) {
            return true;
        }
        int iconSlots = Math.min(D3HudProfile.ICON_SLOT_COUNT, count);
        int sampleCount = offsets.length;
        int rowStride = count * tilePx * 4;
        if (sampleCount <= 0
                || prevSamples.length < iconSlots * sampleCount
                || buf.capacity() < rowStride * tilePx) {
            return true;
        }

        int tileByteWidth = tilePx * 4;
        for (int s = 0; s < iconSlots; s++) {
            int physTile = slotTileIndex[s];
            if (physTile < 0 || physTile >= count) continue;
            int slotBase = physTile * tileByteWidth;
            int snapBase = s * sampleCount;
            int changed = 0;
            for (int i = 0; i < sampleCount; i++) {
                int curPx = buf.getInt(slotBase + offsets[i]);
                int prevPx = prevSamples[snapBase + i];
                if (curPx == prevPx) continue;

                // ByteOrder.LITTLE_ENDIAN: byte0=R, byte1=G, byte2=B (byte3=A forced 255)
                int dr = (curPx & 0xFF) - (prevPx & 0xFF);
                if (dr < 0) dr = -dr;
                if (dr <= DIRTY_CHANNEL_THRESHOLD) {
                    int dg = ((curPx >>> 8) & 0xFF) - ((prevPx >>> 8) & 0xFF);
                    if (dg < 0) dg = -dg;
                    if (dg <= DIRTY_CHANNEL_THRESHOLD) {
                        int db = ((curPx >>> 16) & 0xFF) - ((prevPx >>> 16) & 0xFF);
                        if (db < 0) db = -db;
                        if (db <= DIRTY_CHANNEL_THRESHOLD) {
                            continue;
                        }
                    }
                }
                if (++changed >= DIRTY_MIN_PIXELS_PER_SLOT) {
                    return true;
                }
            }
        }
        return false;
    }

    private void captureIconSampleSnapshot(ByteBuffer buf, int count, int tilePx) {
        int[] offsets = sampleTileOffsets;
        int[] dst = lastUploadedIconSamples;
        if (buf == null || offsets == null || dst == null || count <= 0 || tilePx <= 0) return;
        int iconSlots = Math.min(D3HudProfile.ICON_SLOT_COUNT, count);
        int sampleCount = offsets.length;
        int rowStride = count * tilePx * 4;
        if (sampleCount <= 0
                || dst.length < iconSlots * sampleCount
                || buf.capacity() < rowStride * tilePx) {
            return;
        }
        int tileByteWidth = tilePx * 4;
        for (int s = 0; s < iconSlots; s++) {
            int physTile = slotTileIndex[s];
            if (physTile < 0 || physTile >= count) continue;
            int slotBase = physTile * tileByteWidth;
            int snapBase = s * sampleCount;
            for (int i = 0; i < sampleCount; i++) {
                dst[snapBase + i] = buf.getInt(slotBase + offsets[i]);
            }
        }
    }

    private void rebuildDirtyGateBuffers(int count, int tilePx) {
        if (count <= 0 || tilePx <= 0) {
            sampleTileOffsets = null;
            lastUploadedIconSamples = null;
            dirtyGateSlots = 0;
            dirtyGateTilePx = 0;
            atlasUploaded = false;
            forceAtlasUpload = true;
            lastAtlasUploadNs = 0L;
            return;
        }
        int rowStride = count * tilePx * 4;
        int step = Math.max(1, tilePx / 16);
        int start = step / 2;
        float centerX = (tilePx - 1) * 0.5f;
        float centerY = ((tilePx * D3HudProfile.SKILL_ICON_CROP_FRAC) - 1f) * 0.5f;
        float maxR = tilePx * D3HudProfile.SKILL_ICON_CROP_FRAC * ICON_VISIBLE_RADIUS_FRAC;
        float maxR2 = maxR * maxR;

        int n = 0;
        for (int y = start; y < tilePx; y += step) {
            float dy = y - centerY;
            float dy2 = dy * dy;
            for (int x = start; x < tilePx; x += step) {
                float dx = x - centerX;
                if (dx * dx + dy2 <= maxR2) {
                    n++;
                }
            }
        }

        int[] offsets;
        if (n > 0) {
            offsets = new int[n];
            int idx = 0;
            for (int y = start; y < tilePx; y += step) {
                float dy = y - centerY;
                float dy2 = dy * dy;
                int rowOff = y * rowStride;
                for (int x = start; x < tilePx; x += step) {
                    float dx = x - centerX;
                    if (dx * dx + dy2 <= maxR2) {
                        offsets[idx++] = rowOff + x * 4;
                    }
                }
            }
        } else {
            offsets = new int[]{0};
        }

        int iconSlots = Math.min(D3HudProfile.ICON_SLOT_COUNT, count);
        sampleTileOffsets = offsets;
        lastUploadedIconSamples = new int[iconSlots * offsets.length];
        dirtyGateSlots = count;
        dirtyGateTilePx = tilePx;
        atlasUploaded = false;
        forceAtlasUpload = true;
        lastAtlasUploadNs = 0L;
    }

    private int findSlot(int pointerId) {
        for (int i = 0; i < pointerIds.length; i++) {
            if (pointerIds[i] == pointerId) return i;
        }
        return -1;
    }

    private int allocateSlot(int pointerId) {
        int existing = findSlot(pointerId);
        if (existing >= 0) return existing;
        for (int i = 0; i < pointerIds.length; i++) {
            if (pointerIds[i] < 0) {
                pointerIds[i] = pointerId;
                return i;
            }
        }
        return -1;
    }

    private boolean inputChangedSinceLastNotify() {
        return state.buttons() != lastPublishedButtons
                || state.lx() != lastPublishedLx
                || state.ly() != lastPublishedLy
                || state.rx() != lastPublishedRx
                || state.ry() != lastPublishedRy;
    }

    private void notifyInputChanged() {
        lastPublishedButtons = state.buttons();
        lastPublishedLx = state.lx();
        lastPublishedLy = state.ly();
        lastPublishedRx = state.rx();
        lastPublishedRy = state.ry();
        if (onInputChanged != null) onInputChanged.run();
    }

    private static final class ReflectionNativeBridgeSource implements HudIconSource {
        private boolean resolved;
        private Method configureMethod;
        private Method pollMethod;

        private void resolveOnce() {
            if (resolved) return;
            resolved = true;
            try {
                Class<?> cls = NativeBridge.class;
                configureMethod = cls.getDeclaredMethod("configureHudCapture",
                        boolean.class, float[].class, int.class, int.class, int.class);
                configureMethod.setAccessible(true);
                pollMethod = cls.getDeclaredMethod("pollHudIcons", long.class, ByteBuffer.class);
                pollMethod.setAccessible(true);
            } catch (Throwable ignored) {
                configureMethod = null;
                pollMethod = null;
            }
        }

        @Override
        public void configure(boolean enabled, float[] uvRects4, int count, int tilePx, int strideFrames) {
            resolveOnce();
            if (configureMethod == null) return;
            try {
                configureMethod.invoke(null, enabled, uvRects4, count, tilePx, strideFrames);
            } catch (Throwable ignored) {
            }
        }

        @Override
        public long poll(long lastSeq, ByteBuffer dstRgba) {
            resolveOnce();
            if (pollMethod == null) return lastSeq;
            try {
                Object res = pollMethod.invoke(null, lastSeq, dstRgba);
                return (res instanceof Long) ? (Long) res : lastSeq;
            } catch (Throwable ignored) {
                return lastSeq;
            }
        }
    }
}
