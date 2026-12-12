package org.s2arm.android;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/**
 * Draws TouchPad over the game surface and feeds it the touches. Built in code only (no XML
 * constructor), and a gamepad surface rather than a clickable control: every touch is pad input,
 * so there is no click to report.
 */
@android.annotation.SuppressLint({"ViewConstructor", "ClickableViewAccessibility"})
final class TouchPadView extends View {
    interface Listener {
        void onTouchPad(boolean fromInputEvent);
        /** Exactly four fingers held for MENU_HOLD_MS (the iOS gesture): the in-game touch menu. */
        default void onTouchMenu() { }
        /** Touch landed while virtual controls were auto-hidden by a physical controller. */
        default void onTouchTakeover() { }
        /** Player tapped the top-bar D3 layout editor button. */
        default void onD3LayoutEditRequested() { }
    }
    static final long MENU_HOLD_MS = 1500;

    private final TouchPad pad = new TouchPad();
    private final Listener listener;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int lastButtons;
    private final long[] viewport = new long[8];
    private final GameTouch gameTouch = new GameTouch(this::publishGameTouch);
    private boolean controlsVisible = true;
    private boolean trace;
    private boolean editing;
    private int opacityPercent = 100;
    private boolean viewAttached;
    private boolean d3ArpgEnabled;
    private D3ArpgOverlayController d3Arpg;
    private D3TuningConfig d3Tuning;
    private D3ArpgOverlayController.EditorListener d3EditorUiListener;
    private static final D3ArpgOverlayController.HudIconSource NATIVE_HUD_SOURCE =
        new D3ArpgOverlayController.HudIconSource() {
            @Override public void configure(boolean enabled, float[] uvRects4, int count, int tilePx, int strideFrames) {
                NativeBridge.configureHudCapture(enabled, uvRects4, count, tilePx, strideFrames);
            }
            @Override public long poll(long lastSeq, java.nio.ByteBuffer dstRgba) {
                return NativeBridge.pollHudIcons(lastSeq, dstRgba);
            }
        };

    boolean isD3ArpgEnabled() { return d3ArpgEnabled; }
    boolean isD3LayoutEditing() { return d3ArpgEnabled && d3Arpg != null && d3Arpg.isEditing(); }
    D3ArpgOverlayController d3ArpgController() { return d3Arpg; }

    void applyD3Tuning(D3TuningConfig cfg) {
        this.d3Tuning = cfg;
        if (d3Arpg != null && cfg != null) {
            d3Arpg.applyTuning(cfg);
        }
    }

    void setD3EditorUiListener(D3ArpgOverlayController.EditorListener uiListener) {
        this.d3EditorUiListener = uiListener;
    }

    void setD3ArpgEnabled(boolean enabled) {
        if (d3ArpgEnabled == enabled) return;
        release();
        d3ArpgEnabled = enabled;
        if (enabled) {
            if (d3Arpg == null) {
                float density = effectiveD3Density();
                d3Arpg = new D3ArpgOverlayController(density, NATIVE_HUD_SOURCE, () -> listener.onTouchPad(true));
                d3Arpg.configurePersistence(getContext(), "s2a");
                d3Arpg.setEditorListener(new D3ArpgOverlayController.EditorListener() {
                    @Override public void onLayoutEditRequested() {
                        listener.onD3LayoutEditRequested();
                    }
                    @Override public void onEditorStateChanged(String selectionText, boolean editCombatMode,
                                                               boolean groupMode, boolean snapEnabled, float scale) {
                        D3ArpgOverlayController.EditorListener ui = d3EditorUiListener;
                        if (ui != null) ui.onEditorStateChanged(selectionText, editCombatMode, groupMode, snapEnabled, scale);
                    }
                    @Override public void onEditorDragStateChanged(boolean dragging) {
                        D3ArpgOverlayController.EditorListener ui = d3EditorUiListener;
                        if (ui != null) ui.onEditorDragStateChanged(dragging);
                    }
                });
            }
            if (d3Tuning != null) d3Arpg.applyTuning(d3Tuning);
            d3Arpg.setOpacity(opacityPercent / 100f);
            syncD3Size();
            if (viewAttached && controlsVisible && !editing) d3Arpg.onAttached(this);
        } else if (d3Arpg != null) {
            d3Arpg.onDetached();
        }
        listener.onTouchPad(false);
        invalidate();
    }

    boolean readD3Input(int[] out5) {
        if (isD3LayoutEditing()) {
            if (out5 != null && out5.length >= 5) {
                out5[0] = out5[1] = out5[2] = out5[3] = out5[4] = 0;
            }
            return true;
        }
        if (!d3ArpgEnabled || d3Arpg == null || !controlsVisible || editing) return false;
        d3Arpg.readInput(out5);
        return true;
    }

    void onActivityPause() {
        release();
        if (d3Arpg != null) d3Arpg.onDetached();
    }

    void onActivityResume() {
        if (d3Arpg != null && !d3Arpg.isEditing()) {
            d3Arpg.loadPersistedLayout(true);
        }
        if (viewAttached && d3ArpgEnabled && d3Arpg != null && (controlsVisible || d3Arpg.isEditing()) && !editing) {
            syncD3Size();
            d3Arpg.onAttached(this);
        }
    }

    private float effectiveD3Density() {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        float density = dm.density;
        if (dm.xdpi > 100f && dm.xdpi < 800f && dm.ydpi > 100f && dm.ydpi < 800f) {
            float physDensity = (0.5f * (dm.xdpi + dm.ydpi)) / 160f;
            if (physDensity < density) {
                density = physDensity;
            }
        }
        return Math.max(1.0f, density);
    }

    private boolean isTabletDevice() {
        if (getResources().getConfiguration().smallestScreenWidthDp >= 600) return true;
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        if (dm.xdpi > 100f && dm.xdpi < 800f && dm.ydpi > 100f && dm.ydpi < 800f) {
            double diagIn = Math.hypot(dm.widthPixels / (double) dm.xdpi, dm.heightPixels / (double) dm.ydpi);
            if (diagIn >= 6.8) return true;
        }
        return Math.min(dm.widthPixels, dm.heightPixels) / effectiveD3Density() >= 600f;
    }

    private void syncD3Size() {
        if (d3Arpg != null && getWidth() > 0 && getHeight() > 0) {
            d3Arpg.onSizeChanged(getWidth(), getHeight(), insetLeft, insetTop, insetRight, insetBottom, isTabletDevice());
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        viewAttached = true;
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            try { requestUnbufferedDispatch(android.view.InputDevice.SOURCE_CLASS_POINTER); } catch (Throwable ignored) {}
        }
        if (d3ArpgEnabled && d3Arpg != null && controlsVisible && !editing) {
            syncD3Size();
            d3Arpg.onAttached(this);
        }
    }

    @Override protected void onDetachedFromWindow() {
        viewAttached = false;
        if (d3Arpg != null) d3Arpg.onDetached();
        super.onDetachedFromWindow();
    }

    int opacityPercent() { return opacityPercent; }
    void setOpacityPercent(int percent) {
        opacityPercent = Math.max(0, Math.min(100, percent));
        if (d3Arpg != null) d3Arpg.setOpacity(opacityPercent / 100f);
        invalidate();
    }

    void scaleEditingButtons(double factor) {
        if (!editing) return;
        // Snapshot drags before rebuilding controls; Save/Cancel still own persistence.
        setLayout(pad.editedLayout(TouchLayoutStore.MINE, "My layout").withButtonScale(factor));
    }

    private int appearanceColor(int color) {
        if (editing) return color; // keep controls discoverable even at zero runtime opacity
        int alpha = ((color >>> 24) * opacityPercent + 50) / 100;
        return (color & 0x00FFFFFF) | (alpha << 24);
    }
    private TouchPad.Control dragging;
    private int dragPointer = -1;
    private float dragX, dragY;
    interface EditDragListener { void onEditDrag(boolean dragging); }
    private EditDragListener editDrag = dragging -> { };
    /** The editor bar fades while a control is dragged, so a control can pass under it. */
    void setEditDragListener(EditDragListener listener) { editDrag = listener; }
    private final Runnable menuHold = this::openMenu;
    void setTrace(boolean enabled) {
        trace = enabled;
        TouchInputBridge.touchTrace(enabled);
        pad.setLayoutTrace(enabled ? line -> android.util.Log.i("S2Arm", line) : null);
    }

    boolean gameTouchEnabled() { return gameTouch.enabled(); }
    boolean controlsVisible() { return controlsVisible; }
    void setControlsVisible(boolean visible) {
        if (controlsVisible == visible) return;
        release();
        controlsVisible = visible;
        if (d3Arpg != null) {
            if (visible && d3ArpgEnabled && viewAttached && !editing) {
                syncD3Size();
                d3Arpg.onAttached(this);
            } else {
                d3Arpg.onDetached();
            }
        }
        invalidate();
    }

    void setGameTouchEnabled(boolean enabled) {
        release();
        int result = TouchInputBridge.touchEnable(enabled);
        if (result != 0) throw new IllegalStateException("experimental touch unavailable: " + result);
        gameTouch.enable(enabled);
    }

    // A-W6 candidate: Switch touch region, excluding widescreen extensions.
    // Handheld mode only; compositor supplies geometry/rotation, never guessed here.
    // The diagnostic presenter intentionally never calls it.
    void setGameViewport(long generation, long revision, float left, float top, float width, float height) {
        gameTouch.viewport(generation, revision, left, top, width, height);
    }

    void revokeGameViewport() {
        gameTouch.revokeViewport();
        TouchInputBridge.touchViewportRevoke();
    }

    void retireGameViewport() {
        gameTouch.revokeViewport();
        TouchInputBridge.touchViewportRetire();
    }

    private int publishGameTouch(int[] points, int count, int flags, long ns) {
        int result = TouchInputBridge.touchFrame(points, count, flags, ns, viewport[0], viewport[1]);
        if (trace) android.util.Log.i("S2Arm", "touch publish: count=" + count + " flags=" + flags
            + " result=" + result + (count == 0 ? "" : " first=" + points[0] + ":" + points[1] + "," + points[2]));
        // A compositor change raced this event. Native code already cancelled
        // the old contacts; do not publish coordinates from the previous image.
        if (result == -3) return 0;
        return result;
    }

    private void refreshGameViewport() {
        if (!gameTouch.enabled()) return;
        int result = TouchInputBridge.touchViewport(viewport);
        if (trace) android.util.Log.i("S2Arm", "touch viewport: result=" + result + " generation=" + viewport[0]
            + " revision=" + viewport[1] + " rect=" + viewport[2] + "," + viewport[3] + "," + viewport[4] + "," + viewport[5]
            + " buffer=" + viewport[6] + "x" + viewport[7] + " view=" + getWidth() + "x" + getHeight());
        // viewport[6,7] 是发布坐标系 = 画面 surface 的像素尺寸。本 view 铺满整个窗口
        // （虚拟键留在两侧黑边上），画面 surface 在窗口里居中，所以发布的矩形平移
        // 半个边差即本 view 坐标；surface 还没被布进窗口时撤销等下一次。
        long bw = viewport[6], bh = viewport[7];
        if (result == -4 || bw <= 0 || bh <= 0 || bw > getWidth() || bh > getHeight()) {
            gameTouch.revokeViewport();
            return;
        }
        if (result != 0) throw new IllegalStateException("touch viewport unavailable: " + result);
        setGameViewport(viewport[0], viewport[1],
                viewport[2] + (getWidth() - bw) / 2, viewport[3] + (getHeight() - bh) / 2,
                viewport[4], viewport[5]);
    }

    private void movePointer(int id, float x, float y) {
        TouchRouting.move(pad, gameTouch, id, x, y);
    }

    TouchPadView(Context context, Listener listener) {
        super(context);
        this.listener = listener;
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(3 * context.getResources().getDisplayMetrics().density);
        ring.setColor(0x99FFFFFF);
        text.setColor(0xCCFFFFFF);
        text.setTextAlign(Paint.Align.CENTER);
    }

    private int insetLeft, insetTop, insetRight, insetBottom;

    TouchPad pad() { return pad; }

    /** Use a player layout (null = built-in) and lay it out now. */
    void setLayout(TouchLayout layout) {
        pad.setLayout(layout);
        relayout();
    }

    boolean editing() { return editing || isD3LayoutEditing(); }

    /** Drag mode: every control can be moved; nothing reaches the game or the pad's input state. */
    void beginEditing() {
        release();
        editing = true;
        invalidate();
    }

    /** Leave drag mode; the caller saves pad().editedLayout(...) first, or drops the drags with setLayout. */
    void endEditing() {
        editing = false;
        dragging = null;
        dragPointer = -1;
        relayout();
    }

    /** System bars / cutouts: keep the controls out from under them. */
    void setInsets(int left, int top, int right, int bottom) {
        insetLeft = left; insetTop = top; insetRight = right; insetBottom = bottom;
        relayout();
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) { relayout(); }

    private void relayout() {
        dragging = null;   // layout() rebuilds the controls; an editor drag restarts from the new places
        dragPointer = -1;
        if (getWidth() == 0 || getHeight() == 0) return;
        pad.cancel();
        revokeGameViewport();
        pad.layout(insetLeft, insetTop, getWidth() - insetLeft - insetRight, getHeight() - insetTop - insetBottom);
        syncD3Size();
        if (android.os.Build.VERSION.SDK_INT >= 29 && getWidth() > 0 && getHeight() > 0) {
            // Exclude bottom-left/right AND mid-right/left edge buttons from OriginOS SideSlideGestureBar
            // (total <= 196dp per edge, strictly inside Android 200dp per-edge budget).
            float d = getResources().getDisplayMetrics().density;
            int edgeW = Math.min(getWidth() / 3, Math.round(96f * d));
            int botBandH = Math.min(getHeight(), Math.round(136f * d));
            int midBandH = Math.round(60f * d);
            int midTop = Math.max(0, (getHeight() - midBandH) / 2);
            int botTop = Math.max(midTop + midBandH, getHeight() - botBandH);
            java.util.List<android.graphics.Rect> rects = new java.util.ArrayList<>(4);
            rects.add(new android.graphics.Rect(0, botTop, edgeW, getHeight()));
            rects.add(new android.graphics.Rect(0, midTop, edgeW, midTop + midBandH));
            rects.add(new android.graphics.Rect(getWidth() - edgeW, botTop, getWidth(), getHeight()));
            rects.add(new android.graphics.Rect(getWidth() - edgeW, midTop, getWidth(), midTop + midBandH));
            setSystemGestureExclusionRects(rects);
        }
        listener.onTouchPad(false);
        invalidate();
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (isD3LayoutEditing()) return d3Arpg.onTouchEvent(e);
        if (editing) return handleEditEvent(e);
        watchMenuHold(e);
        if (!controlsVisible && e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            listener.onTouchTakeover();
            if (d3ArpgEnabled && controlsVisible) return true; // 首指仅唤醒触控层，防误触发技能
        }
        if (d3ArpgEnabled && d3Arpg != null) {
            if (!controlsVisible) return true;
            return d3Arpg.onTouchEvent(e);
        }
        try {
            return handleTouchEvent(e);
        } catch (IllegalArgumentException | IllegalStateException error) {
            // Invalid/overflowing contacts or a failed JNI publisher cancel the
            // experiment; they must not crash the Activity or leave controls held.
            gameTouch.enable(false);
            TouchInputBridge.touchEnable(false);
            release();
            android.util.Log.e("S2Arm", "Experimental touch disabled: " + error.getMessage());
            return true;
        }
    }

    private boolean handleTouchEvent(MotionEvent e) {
        refreshGameViewport();
        int index = e.getActionIndex();
        // Pointer transitions also carry updated positions of the other contacts.
        if (gameTouch.enabled() && e.getActionMasked() != MotionEvent.ACTION_MOVE)
            for (int i = 0; i < e.getPointerCount(); i++)
                if (gameTouch.owns(e.getPointerId(i)))
                    gameTouch.move(e.getPointerId(i), e.getX(i), e.getY(i));
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN:
                TouchRouting.down(pad, gameTouch, controlsVisible,
                        e.getPointerId(index), e.getX(index), e.getY(index));
                break;
            case MotionEvent.ACTION_MOVE:
                for (int h = 0; gameTouch.enabled() && h < e.getHistorySize(); h++) {
                    for (int i = 0; i < e.getPointerCount(); i++)
                        movePointer(e.getPointerId(i), e.getHistoricalX(i, h), e.getHistoricalY(i, h));
                    gameTouch.publish(e.getHistoricalEventTime(h) * 1_000_000L);
                }
                for (int i = 0; i < e.getPointerCount(); i++) movePointer(e.getPointerId(i), e.getX(i), e.getY(i));
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
                TouchRouting.up(pad, gameTouch, e.getPointerId(index));
                break;
            case MotionEvent.ACTION_CANCEL:
                android.util.Log.i("S2Arm", "touch MotionEvent ACTION_CANCEL");
                release();
                return true;
            default:
                return true;
        }
        gameTouch.publish(e.getEventTime() * 1_000_000L);
        int pressed = pad.buttons() & ~lastButtons;
        if (pressed != 0) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        lastButtons = pad.buttons();
        listener.onTouchPad(true);
        invalidate();
        return true;
    }

    private void openMenu() {
        // The four fingers may be on the game (passthrough): lift them there before the menu opens.
        release();
        listener.onTouchMenu();
    }

    private void watchMenuHold(MotionEvent e) {
        int action = e.getActionMasked();
        int down = e.getPointerCount() - (action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_UP ? 1 : 0);
        if (action == MotionEvent.ACTION_POINTER_DOWN && down == 4) postDelayed(menuHold, MENU_HOLD_MS);
        else if (down != 4 || action == MotionEvent.ACTION_CANCEL) removeCallbacks(menuHold);
    }

    private boolean handleEditEvent(MotionEvent e) {
        int index = e.getActionIndex();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN:
                if (dragging != null) break;   // one control at a time
                dragging = pad.controlAt(e.getX(index), e.getY(index));
                if (dragging == null) break;
                dragPointer = e.getPointerId(index);
                dragX = dragging.x - e.getX(index); dragY = dragging.y - e.getY(index);
                editDrag.onEditDrag(true);
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                break;
            case MotionEvent.ACTION_MOVE: {
                int i = dragging == null ? -1 : e.findPointerIndex(dragPointer);
                if (i >= 0) pad.moveControl(dragging, e.getX(i) + dragX, e.getY(i) + dragY);
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
                if (e.getPointerId(index) == dragPointer) { dragging = null; dragPointer = -1; editDrag.onEditDrag(false); }
                break;
            case MotionEvent.ACTION_CANCEL:
                dragging = null; dragPointer = -1;
                editDrag.onEditDrag(false);
                break;
            default:
                break;
        }
        invalidate();
        return true;
    }

    /** Lifted fingers we never saw (focus loss, pause): release everything. */
    void release() {
        removeCallbacks(menuHold);
        pad.cancel();
        gameTouch.cancel();
        if (d3Arpg != null) d3Arpg.releaseAll();
        lastButtons = 0;
        listener.onTouchPad(false);
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        if (isD3LayoutEditing()) {
            d3Arpg.onFrame(canvas, android.os.SystemClock.elapsedRealtimeNanos());
            return;
        }
        if (!controlsVisible && !editing) return;
        if (d3ArpgEnabled && d3Arpg != null && !editing) {
            d3Arpg.onFrame(canvas, android.os.SystemClock.elapsedRealtimeNanos());
            return;
        }
        if (editing) canvas.drawColor(0x66000000);   // the game dims; every control can be dragged
        ring.setColor(appearanceColor(0x99FFFFFF));
        text.setColor(appearanceColor(0xCCFFFFFF));
        for (TouchPad.Control c : pad.controls()) {
            fill.setColor(appearanceColor(editing ? (c == dragging ? 0x8800C8FF : 0x40FFFFFF) : c.pressed ? 0x66FFFFFF : 0x26FFFFFF));
            if (c.kind == TouchPad.BUTTON) {
                // F01 key frame; a round key (corner == half side) draws the same disc as before.
                canvas.drawRoundRect(c.x - c.halfWidth, c.y - c.halfHeight, c.x + c.halfWidth, c.y + c.halfHeight,
                        c.corner, c.corner, fill);
                canvas.drawRoundRect(c.x - c.halfWidth, c.y - c.halfHeight, c.x + c.halfWidth, c.y + c.halfHeight,
                        c.corner, c.corner, ring);
            } else {
                canvas.drawCircle(c.x, c.y, c.radius, fill);
                canvas.drawCircle(c.x, c.y, c.radius, ring);
            }
            if (c.kind == TouchPad.STICK) {
                fill.setColor(appearanceColor(c.pressed ? 0xAAFFFFFF : 0x55FFFFFF));
                canvas.drawCircle(c.x + c.knobX * c.radius, c.y + c.knobY * c.radius, c.radius * 0.45f, fill);
            } else if (c.kind == TouchPad.DPAD) {
                float a = c.radius * 0.55f;
                text.setTextSize(c.radius * 0.45f);
                canvas.drawText("▲", c.x, c.y - a + text.getTextSize() / 3, text);
                canvas.drawText("▼", c.x, c.y + a + text.getTextSize() / 3, text);
                canvas.drawText("◀", c.x - a, c.y + text.getTextSize() / 3, text);
                canvas.drawText("▶", c.x + a, c.y + text.getTextSize() / 3, text);
            } else {
                text.setTextSize(Math.min(c.halfWidth, c.halfHeight) * 0.8f);
                canvas.drawText(c.label, c.x, c.y + text.getTextSize() / 3, text);
            }
        }
    }
}
