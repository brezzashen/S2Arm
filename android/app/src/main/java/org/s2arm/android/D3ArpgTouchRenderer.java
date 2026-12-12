package org.s2arm.android;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.graphics.Typeface;

import java.util.HashMap;

/**
 * Diablo III dark-gold / cold-iron procedural touch renderer.
 *
 * Visually modeled after D2RMobile's TouchOverlay.java / DmTouchControlArt.h:
 *   - Zero external PNG dependencies: all forged iron rims, dark-gold bezels, wide
 *     shoulder capsules, inner recessed wells, radial icon vignettes, and compass-etched
 *     floating joystick art are pre-baked at pixel resolution into an LRU-bounded bitmap cache.
 *   - Hardware RenderNode ("D3ArpgStaticHud") caches non-live static controls (utility
 *     buttons and menu layout) to avoid redundant per-frame display-list recording.
 *   - Slices live 64x64 RGBA8 skill & potion icons directly from the horizontal strip
 *     atlas (width = count * tilePx, height = tilePx) captured from Diablo III's Vulkan
 *     HUD, preserving native cooldown sweeps, timers, and resource highlights, with
 *     smooth 0.94x press scale and antique-gold rim glow.
 *   - Supports an in-game visual layout editor overlay (alignment grid, antique-gold
 *     selection halo, group cluster outline, and live drag crosshairs).
 */
public final class D3ArpgTouchRenderer {
    public static final class EditorOverlay {
        public boolean active;
        public boolean editCombatMode = true;
        public boolean groupMode = true;
        public boolean snapEnabled = true;
        public int selectedTarget = D3ArpgTouchState.EDIT_TARGET_NONE;
        public boolean dragging;
    }

    private static final int MAX_ART_CACHE = 96;
    private static final float PRESS_SCALE = 0.94f;
    private static final float ICON_CLIP_RATIO = 0.80f;
    private static final float ICON_COVER_RATIO = 0.87f; // Slight overfill to crop game square border

    private final float density;
    private final HashMap<String, Bitmap> artCache = new HashMap<>();
    private final RenderNode staticNode = new RenderNode("D3ArpgStaticHud");
    private final RenderNode dynamicButtonsNode = new RenderNode("D3ArpgCombatButtons");

    private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint editorGridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint editorGuidePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint editorGuideGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint editorDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint editorGroupPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint editorGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint editorRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] guideAnchorXY = new float[2];
    private final Path clipPath = new Path();
    private final Rect srcRect = new Rect();
    private final RectF dstRect = new RectF();
    private final RectF cdWedgeRect = new RectF();
    private final Paint cdWedgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cdHandShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cdHandPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cdNumStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cdNumFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cdFlashPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    {
        cdWedgePaint.setStyle(Paint.Style.FILL);
        cdHandShadowPaint.setStyle(Paint.Style.STROKE);
        cdHandShadowPaint.setStrokeCap(Paint.Cap.ROUND);
        cdHandPaint.setStyle(Paint.Style.STROKE);
        cdHandPaint.setStrokeCap(Paint.Cap.ROUND);
        android.graphics.Typeface d3Serif = android.graphics.Typeface.create(
                android.graphics.Typeface.SERIF, android.graphics.Typeface.BOLD);
        cdNumStrokePaint.setStyle(Paint.Style.STROKE);
        cdNumStrokePaint.setStrokeJoin(Paint.Join.ROUND);
        cdNumStrokePaint.setTextAlign(Paint.Align.CENTER);
        cdNumStrokePaint.setTypeface(d3Serif);
        cdNumFillPaint.setStyle(Paint.Style.FILL);
        cdNumFillPaint.setTextAlign(Paint.Align.CENTER);
        cdNumFillPaint.setTypeface(d3Serif);
        cdFlashPaint.setStyle(Paint.Style.STROKE);
    }
    private final RectF pillRect = new RectF();
    private final RectF editRect = new RectF();

    private float opacity = 0.80f;
    private boolean staticDirty = true;
    private int lastStaticWidthPx, lastStaticHeightPx;
    private boolean lastStaticCombat;
    private int lastStaticPressedMask;
    private float lastStaticOpacity = -1f;
    private boolean dynamicButtonsDirty = true;
    private int lastDynWidthPx, lastDynHeightPx;
    private int lastDynPressedMask = -1;
    private boolean lastDynHudReady;
    private float lastDynOpacity = -1f;

    public D3ArpgTouchRenderer(float density) {
        this.density = density > 0f ? density : 1f;
        textPaint.setTypeface(Typeface.SERIF);
        textPaint.setTextAlign(Paint.Align.CENTER);
        pillFillPaint.setStyle(Paint.Style.FILL);
        pillStrokePaint.setStyle(Paint.Style.STROKE);
        fxPaint.setStyle(Paint.Style.STROKE);
        fxPaint.setStrokeCap(Paint.Cap.ROUND);

        editorGridPaint.setStyle(Paint.Style.STROKE);
        editorGridPaint.setStrokeWidth(0.6f);
        editorGuidePaint.setStyle(Paint.Style.STROKE);
        editorGuidePaint.setStrokeWidth(1.25f);
        editorGuideGlowPaint.setStyle(Paint.Style.STROKE);
        editorGuideGlowPaint.setStrokeWidth(4.0f);
        editorDotPaint.setStyle(Paint.Style.FILL);
        editorGroupPaint.setStyle(Paint.Style.STROKE);
        editorGroupPaint.setStrokeWidth(1.5f);
        editorGroupPaint.setPathEffect(new DashPathEffect(new float[]{7f, 5f}, 0f));
        editorGlowPaint.setStyle(Paint.Style.STROKE);
        editorRingPaint.setStyle(Paint.Style.STROKE);
    }

    public void setOpacity(float alpha) {
        float clamped = Math.max(0.20f, Math.min(1.0f, alpha));
        if (Math.abs(clamped - this.opacity) > 1e-3f) {
            this.opacity = clamped;
            staticDirty = true;
            dynamicButtonsDirty = true;
        }
    }

    public float getOpacity() {
        return opacity;
    }

    public void invalidateStatic() {
        staticDirty = true;
        dynamicButtonsDirty = true;
    }

    public void invalidateDynamicButtons() {
        dynamicButtonsDirty = true;
    }

    public void computeJoystickBoundsPx(D3ArpgTouchState state, Rect out) {
        if (state == null || out == null || state.joyRadius() <= 0f || !state.isJoystickVisible()) {
            if (out != null) out.setEmpty();
            return;
        }
        float jx = state.joyDrawX();
        float jy = state.joyDrawY();
        float jr = state.joyRadius();
        float tx = jx + (state.lx() / (float) D3ArpgTouchState.STICK_MAX) * jr * 0.78f;
        float ty = jy - (state.ly() / (float) D3ArpgTouchState.STICK_MAX) * jr * 0.78f;
        float th = 23f * state.visualScale() * state.joyUserScale();
        float minX = Math.min(jx - jr, tx - th);
        float minY = Math.min(jy - jr, ty - th);
        float maxX = Math.max(jx + jr, tx + th);
        float maxY = Math.max(jy + jr, ty + th);
        int pad = Math.max(4, Math.round(4f * density));
        out.set((int) Math.floor(minX * density) - pad,
                (int) Math.floor(minY * density) - pad,
                (int) Math.ceil(maxX * density) + pad,
                (int) Math.ceil(maxY * density) + pad);
    }

    public void release() {
        for (Bitmap b : artCache.values()) {
            if (b != null && !b.isRecycled()) b.recycle();
        }
        artCache.clear();
        staticNode.discardDisplayList();
        dynamicButtonsNode.discardDisplayList();
        staticDirty = true;
        dynamicButtonsDirty = true;
    }

    /**
     * Renders the complete ARPG overlay for the current frame.
     */
    public void draw(Canvas canvas, int widthPx, int heightPx,
                     D3ArpgTouchState state,
                     Bitmap atlasBitmap, int tilePx, int[] slotTileIndex, boolean hudReady,
                     long nowNs) {
        draw(canvas, widthPx, heightPx, state, atlasBitmap, tilePx, slotTileIndex, hudReady, nowNs, null);
    }

    /**
     * Renders the ARPG overlay, or the visual dark-gold layout editor when {@code editor.active} is true.
     */
    public void draw(Canvas canvas, int widthPx, int heightPx,
                     D3ArpgTouchState state,
                     Bitmap atlasBitmap, int tilePx, int[] slotTileIndex, boolean hudReady,
                     long nowNs, EditorOverlay editor) {
        draw(canvas, widthPx, heightPx, state, atlasBitmap, tilePx, slotTileIndex,
                null, null, null, hudReady, nowNs, editor);
    }

    public void draw(Canvas canvas, int widthPx, int heightPx,
                     D3ArpgTouchState state,
                     Bitmap atlasBitmap, int tilePx, int[] slotTileIndex,
                     int[] slotCdRemTicks, int[] slotCdTotalTicks, long[] slotReadyFlashUntilNs, boolean hudReady,
                     long nowNs, EditorOverlay editor) {
        if (canvas == null || state == null || widthPx <= 0 || heightPx <= 0) return;

        if (editor != null && editor.active) {
            drawEditorFrame(canvas, widthPx, heightPx, state, atlasBitmap, tilePx, slotTileIndex, hudReady, editor);
            return;
        }

        boolean combat = state.isCombatMode();
        D3ArpgTouchState.Button[] buttons = state.activeButtons();
        int staticPressedMask = computeStaticPressedMask(buttons, combat);

        boolean layoutChanged = state.consumeLayoutDirty();
        if (layoutChanged) {
            staticDirty = true;
            dynamicButtonsDirty = true;
        }
        if (widthPx != lastStaticWidthPx
                || heightPx != lastStaticHeightPx
                || combat != lastStaticCombat
                || staticPressedMask != lastStaticPressedMask
                || opacity != lastStaticOpacity) {
            staticDirty = true;
        }

        // 1. Static layer (utility keys in combat mode, or entire menu layout in menu mode) via RenderNode
        if (canvas.isHardwareAccelerated()) {
            if (staticDirty || !staticNode.hasDisplayList()) {
                staticNode.setPosition(0, 0, widthPx, heightPx);
                Canvas sc = staticNode.beginRecording(widthPx, heightPx);
                sc.save();
                sc.scale(density, density);
                drawStaticButtons(sc, buttons, combat);
                sc.restore();
                staticNode.endRecording();
                lastStaticWidthPx = widthPx;
                lastStaticHeightPx = heightPx;
                lastStaticCombat = combat;
                lastStaticPressedMask = staticPressedMask;
                lastStaticOpacity = opacity;
                staticDirty = false;
            }
            canvas.drawRenderNode(staticNode);
        } else {
            canvas.save();
            canvas.scale(density, density);
            drawStaticButtons(canvas, buttons, combat);
            canvas.restore();
        }

        // 2. Dynamic combat skill/potion sockets cached in RenderNode (joystick drag skips re-recording 8 sockets)
        if (combat) {
            int dynPressedMask = computeDynamicPressedMask(buttons);
            if (canvas.isHardwareAccelerated()) {
                if (dynamicButtonsDirty || !dynamicButtonsNode.hasDisplayList()
                        || widthPx != lastDynWidthPx || heightPx != lastDynHeightPx
                        || dynPressedMask != lastDynPressedMask || hudReady != lastDynHudReady
                        || opacity != lastDynOpacity) {
                    dynamicButtonsNode.setPosition(0, 0, widthPx, heightPx);
                    Canvas dc = dynamicButtonsNode.beginRecording(widthPx, heightPx);
                    dc.save();
                    dc.scale(density, density);
                    for (D3ArpgTouchState.Button b : buttons) {
                        if (!b.enabled || b.r <= 0f) continue;
                        if (isDynamicCombatButton(b.role)) {
                            drawDynamicCombatButton(dc, b, atlasBitmap, tilePx, slotTileIndex, slotCdRemTicks, slotCdTotalTicks, hudReady);
                        }
                    }
                    dc.restore();
                    dynamicButtonsNode.endRecording();
                    lastDynWidthPx = widthPx;
                    lastDynHeightPx = heightPx;
                    lastDynPressedMask = dynPressedMask;
                    lastDynHudReady = hudReady;
                    lastDynOpacity = opacity;
                    dynamicButtonsDirty = false;
                }
                canvas.drawRenderNode(dynamicButtonsNode);
            } else {
                canvas.save();
                canvas.scale(density, density);
                for (D3ArpgTouchState.Button b : buttons) {
                    if (!b.enabled || b.r <= 0f) continue;
                    if (isDynamicCombatButton(b.role)) {
                        drawDynamicCombatButton(canvas, b, atlasBitmap, tilePx, slotTileIndex, slotCdRemTicks, slotCdTotalTicks, hudReady);
                    }
                }
                canvas.restore();
            }
        }

        // 3. Lightweight dynamic layer: joystick + evade ripple
        canvas.save();
        canvas.scale(density, density);

        // Combat mode always draws joystick; menu mode draws it ONLY when actively dragged
        if (state.isJoystickVisible() && state.joyRadius() > 0f) {
            drawJoystick(canvas, state, false);
        }

        if (combat && hudReady && slotReadyFlashUntilNs != null) {
            for (D3ArpgTouchState.Button b : buttons) {
                if (!b.enabled || b.r <= 0f || b.iconSlot < 0 || b.iconSlot >= slotReadyFlashUntilNs.length) continue;
                long until = slotReadyFlashUntilNs[b.iconSlot];
                if (nowNs < until) {
                    float frac = Math.max(0f, Math.min(1f, (until - nowNs) / 280_000_000f));
                    float expand = (1f - frac) * b.r * 0.22f;
                    cdFlashPaint.setColor(rgba(1.0, 0.88, 0.48, frac * 0.88f * opacity));
                    cdFlashPaint.setStrokeWidth(Math.max(2.2f, b.r * 0.10f * frac));
                    canvas.drawCircle(b.x, b.y, b.r * 0.94f + expand, cdFlashPaint);
                }
            }
        }

        float fxP = state.evadeFxProgress(nowNs);
        if (fxP >= 0f) {
            drawEvadeRipple(canvas, state, fxP);
        }

        canvas.restore();
    }

    private void drawEditorFrame(Canvas canvas, int widthPx, int heightPx,
                                 D3ArpgTouchState state,
                                 Bitmap atlasBitmap, int tilePx, int[] slotTileIndex, boolean hudReady,
                                 EditorOverlay editor) {
        state.consumeLayoutDirty();
        float wDp = widthPx / density;
        float hDp = heightPx / density;
        boolean editCombat = editor.editCombatMode;
        D3ArpgTouchState.Button[] buttons = state.buttonsForMode(editCombat);

        float savedOpacity = this.opacity;
        this.opacity = Math.max(savedOpacity, 0.95f);
        try {
            // Subtle dark obsidian scrim so live gameplay/HUD remains visible for reference alignment
            canvas.drawColor(0x6E090705);

            canvas.save();
            canvas.scale(density, density);

            // 1. Subtle antique-gold 40dp alignment grid + screen centerlines
            drawEditorGrid(canvas, wDp, hDp);

            // 2. Render all controls for the currently edited mode directly (no stale RenderNode)
            drawStaticButtons(canvas, buttons, editCombat);
            if (editCombat) {
                for (D3ArpgTouchState.Button b : buttons) {
                    if (!b.enabled || b.r <= 0f) continue;
                    if (isDynamicCombatButton(b.role)) {
                        drawDynamicCombatButton(canvas, b, atlasBitmap, tilePx, slotTileIndex, null, null, hudReady);
                    }
                }
                if (state.joyRadius() > 0f) {
                    drawJoystick(canvas, state, true);
                    drawKeyPill(canvas, "左摇杆", state.joyRestX(),
                            state.joyRestY() + state.joyRadius() * 0.78f,
                            Math.max(9.5f, state.joyRadius() * 0.19f),
                            editor.selectedTarget == D3ArpgTouchState.EDIT_TARGET_JOYSTICK,
                            editor.selectedTarget == D3ArpgTouchState.EDIT_TARGET_JOYSTICK);
                }
            }

            // 3. Dashed cluster bounds in Group mode so the player clearly sees groupable zones
            if (editor.groupMode) {
                if (editCombat) {
                    drawClusterHull(canvas, buttons, 0, 7,
                            D3ArpgTouchState.isRightSkillCluster(editor.selectedTarget));
                } else {
                    drawClusterHull(canvas, buttons, 0, 3,
                            D3ArpgTouchState.isMenuDiamondCluster(editor.selectedTarget));
                }
            }

            // 4. Luminous antique-gold selection ring(s) + active drag alignment crosshairs
            drawEditorSelection(canvas, state, buttons, editor, wDp, hDp);

            canvas.restore();
        } finally {
            this.opacity = savedOpacity;
            staticDirty = true;
        }
    }

    private void drawEditorGrid(Canvas c, float wDp, float hDp) {
        float minor = D3ArpgTouchState.EDIT_GRID_MINOR_DP; // 8dp dense minor grid
        // Minor 8dp lines (refined low-alpha silver-gold, non-glaring)
        editorGridPaint.setStrokeWidth(0.55f);
        editorGridPaint.setColor(0x14C8BA98);
        int col = 1;
        for (float x = minor; x < wDp; x += minor, col++) {
            if ((col & 3) != 0) c.drawLine(x, 0f, x, hDp, editorGridPaint);
        }
        int row = 1;
        for (float y = minor; y < hDp; y += minor, row++) {
            if ((row & 3) != 0) c.drawLine(0f, y, wDp, y, editorGridPaint);
        }

        // Major 32dp lines (every 4 cells, warm antique-gold)
        float major = D3ArpgTouchState.EDIT_GRID_MAJOR_DP; // 32dp major grid
        editorGridPaint.setStrokeWidth(0.85f);
        editorGridPaint.setColor(0x2CD6B260);
        for (float x = major; x < wDp; x += major) {
            c.drawLine(x, 0f, x, hDp, editorGridPaint);
        }
        for (float y = major; y < hDp; y += major) {
            c.drawLine(0f, y, wDp, y, editorGridPaint);
        }

        // Screen center axis reference lines
        editorGridPaint.setStrokeWidth(1.15f);
        editorGridPaint.setColor(0x52E6C26E);
        c.drawLine(wDp * 0.5f, 0f, wDp * 0.5f, hDp, editorGridPaint);
        c.drawLine(0f, hDp * 0.5f, wDp, hDp * 0.5f, editorGridPaint);
    }

    private void drawClusterHull(Canvas c, D3ArpgTouchState.Button[] buttons, int start, int end, boolean active) {
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for (int i = start; i <= end && i < buttons.length; i++) {
            D3ArpgTouchState.Button b = buttons[i];
            if (!b.enabled) continue;
            minX = Math.min(minX, b.x - b.halfW);
            maxX = Math.max(maxX, b.x + b.halfW);
            minY = Math.min(minY, b.y - b.halfH);
            maxY = Math.max(maxY, b.y + b.halfH);
        }
        if (minX >= maxX || minY >= maxY) return;
        float pad = 10f;
        editRect.set(minX - pad, minY - pad, maxX + pad, maxY + pad);
        editorGroupPaint.setColor(active ? 0xCCF5D078 : 0x66C8A252);
        c.drawRoundRect(editRect, 22f, 22f, editorGroupPaint);
    }

    private void drawEditorSelection(Canvas c, D3ArpgTouchState state,
                                     D3ArpgTouchState.Button[] buttons,
                                     EditorOverlay editor, float wDp, float hDp) {
        int sel = editor.selectedTarget;
        if (sel == D3ArpgTouchState.EDIT_TARGET_NONE) return;

        float guideX = -1f, guideY = -1f;
        if (sel == D3ArpgTouchState.EDIT_TARGET_JOYSTICK && editor.editCombatMode) {
            float jx = state.joyRestX();
            float jy = state.joyRestY();
            float jr = state.joyRadius();
            drawCircleSelectionHalo(c, jx, jy, jr, true);
            guideX = jx;
            guideY = jy;
        } else if (sel >= 0 && sel < buttons.length) {
            D3ArpgTouchState.Button primarySel = buttons[sel];
            guideX = primarySel.x;
            guideY = primarySel.y;
            for (int i = 0; i < buttons.length; i++) {
                boolean isPrimary = (i == sel);
                boolean isPeer = editor.groupMode && !isPrimary
                        && D3ArpgTouchState.isInSameEditGroup(editor.editCombatMode, sel, i);
                if (!isPrimary && !isPeer) continue;
                D3ArpgTouchState.Button b = buttons[i];
                if (b.halfW > b.halfH + 0.5f) {
                    drawCapsuleSelectionHalo(c, b.x, b.y, b.halfW, b.halfH, isPrimary);
                } else {
                    drawCircleSelectionHalo(c, b.x, b.y, b.r, isPrimary);
                }
            }
        }

        if (editor.dragging && state.getEditGuideAnchor(editor.editCombatMode, sel, editor.groupMode, guideAnchorXY)) {
            float gx = guideAnchorXY[0];
            float gy = guideAnchorXY[1];
            // Soft outer antique-gold glow + crisp inner crosshair lines along the snapped grid line
            editorGuideGlowPaint.setColor(editor.snapEnabled ? 0x44F7CF6E : 0x2ADAB462);
            c.drawLine(gx, 0f, gx, hDp, editorGuideGlowPaint);
            c.drawLine(0f, gy, wDp, gy, editorGuideGlowPaint);

            editorGuidePaint.setColor(editor.snapEnabled ? 0xDDFCE6A0 : 0xAAE6C67A);
            c.drawLine(gx, 0f, gx, hDp, editorGuidePaint);
            c.drawLine(0f, gy, wDp, gy, editorGuidePaint);

            // Luminous intersection highlight (warm gold aura + bright core diamond)
            editorDotPaint.setColor(0x55F7CF6E);
            c.drawCircle(gx, gy, 8.5f, editorDotPaint);
            editorDotPaint.setColor(0xFFFFF0B8);
            c.drawCircle(gx, gy, 3.2f, editorDotPaint);
        }
    }

    private void drawCircleSelectionHalo(Canvas c, float cx, float cy, float r, boolean primary) {
        float haloR = r + 3.5f;
        editorGlowPaint.setStrokeWidth(primary ? 5.5f : 3.5f);
        editorGlowPaint.setColor(primary ? 0x66F5CF74 : 0x3ADBB45C);
        c.drawCircle(cx, cy, haloR, editorGlowPaint);

        editorRingPaint.setStrokeWidth(primary ? 2.1f : 1.4f);
        editorRingPaint.setColor(primary ? 0xFFFCE6A2 : 0xCCDDB864);
        c.drawCircle(cx, cy, haloR, editorRingPaint);

        if (primary) {
            float tick = Math.min(7f, Math.max(4f, r * 0.16f));
            float outer = haloR + 3.5f;
            editorRingPaint.setStrokeWidth(1.8f);
            c.drawLine(cx - outer, cy, cx - outer + tick, cy, editorRingPaint);
            c.drawLine(cx + outer - tick, cy, cx + outer, cy, editorRingPaint);
            c.drawLine(cx, cy - outer, cx, cy - outer + tick, editorRingPaint);
            c.drawLine(cx, cy + outer - tick, cx, cy + outer, editorRingPaint);
        }
    }

    private void drawCapsuleSelectionHalo(Canvas c, float cx, float cy, float halfW, float halfH, boolean primary) {
        float pad = 3.5f;
        editRect.set(cx - halfW - pad, cy - halfH - pad, cx + halfW + pad, cy + halfH + pad);
        float rr = halfH + pad;
        editorGlowPaint.setStrokeWidth(primary ? 5.5f : 3.5f);
        editorGlowPaint.setColor(primary ? 0x66F5CF74 : 0x3ADBB45C);
        c.drawRoundRect(editRect, rr, rr, editorGlowPaint);

        editorRingPaint.setStrokeWidth(primary ? 2.1f : 1.4f);
        editorRingPaint.setColor(primary ? 0xFFFCE6A2 : 0xCCDDB864);
        c.drawRoundRect(editRect, rr, rr, editorRingPaint);
    }

    private static boolean isDynamicCombatButton(int role) {
        return role == D3ArpgTouchState.ROLE_PRIMARY
                || role == D3ArpgTouchState.ROLE_SKILL
                || role == D3ArpgTouchState.ROLE_POTION
                || role == D3ArpgTouchState.ROLE_EVADE;
    }

    private static int computeDynamicPressedMask(D3ArpgTouchState.Button[] buttons) {
        int mask = 0;
        for (int i = 0; i < buttons.length && i < 30; i++) {
            D3ArpgTouchState.Button b = buttons[i];
            if (!b.enabled || !isDynamicCombatButton(b.role)) continue;
            if (b.pressed) mask |= (1 << i);
        }
        return mask;
    }

    private static int computeStaticPressedMask(D3ArpgTouchState.Button[] buttons, boolean combat) {
        int mask = 0;
        for (int i = 0; i < buttons.length && i < 30; i++) {
            D3ArpgTouchState.Button b = buttons[i];
            if (!b.enabled) continue;
            if (combat && isDynamicCombatButton(b.role)) continue;
            if (b.pressed) mask |= (1 << i);
        }
        return mask;
    }

    private void drawStaticButtons(Canvas c, D3ArpgTouchState.Button[] buttons, boolean combat) {
        int masterAlpha = Math.round(opacity * 255f);
        for (D3ArpgTouchState.Button b : buttons) {
            if (!b.enabled || b.r <= 0f) continue;
            if (combat && isDynamicCombatButton(b.role)) continue;

            c.save();
            if (b.pressed) {
                c.scale(PRESS_SCALE, PRESS_SCALE, b.x, b.y);
            }

            boolean subtleUtility = (b.role == D3ArpgTouchState.ROLE_UTILITY && !b.pressed);
            int btnAlpha = subtleUtility ? Math.round(opacity * 0.72f * 255f) : masterAlpha;
            float textAlpha = (b.pressed ? 1.0f : (subtleUtility ? 0.78f : 0.92f)) * opacity;

            if (b.role == D3ArpgTouchState.ROLE_MENU_TAB && b.halfW > b.halfH + 0.5f) {
                // Wide rounded forged-iron shoulder capsule (L / R / ZL / ZR)
                boolean primaryTab = b.npadBit == D3ArpgTouchState.BIT_L
                        || b.npadBit == D3ArpgTouchState.BIT_R;
                String tabKey = "tab:" + (primaryTab ? 1 : 0) + ":" + (b.pressed ? 1 : 0);
                Bitmap cap = getRectArt(tabKey, 2f * b.halfW, 2f * b.halfH,
                        (bc, w, h) -> drawShoulderCapsuleArt(bc, w, h, primaryTab, b.pressed));
                dstRect.set(b.x - b.halfW, b.y - b.halfH, b.x + b.halfW, b.y + b.halfH);
                bitmapPaint.setAlpha(masterAlpha);
                c.drawBitmap(cap, null, dstRect, bitmapPaint);
                bitmapPaint.setAlpha(255);

                float ts = fitTextSize(b.label, b.halfH * 0.88f, b.halfW * 1.48f, true);
                drawCenteredCaption(c, b.label, b.x, b.y, ts, textAlpha,
                        primaryTab || b.pressed, true);
            } else {
                boolean isPrimaryMenuA = b.role == D3ArpgTouchState.ROLE_MENU_FACE
                        && b.npadBit == D3ArpgTouchState.BIT_A;
                String styleKey = "util:" + b.role + ":" + (isPrimaryMenuA ? 1 : 0) + ":" + (b.pressed ? 1 : 0);
                Bitmap base = getArt(styleKey, 2f * b.r,
                        (bc, side) -> drawUtilitySocketArt(bc, side, b.role, isPrimaryMenuA, b.pressed));
                dstRect.set(b.x - b.r, b.y - b.r, b.x + b.r, b.y + b.r);
                bitmapPaint.setAlpha(btnAlpha);
                c.drawBitmap(base, null, dstRect, bitmapPaint);
                bitmapPaint.setAlpha(255);

                boolean hasSub = b.subLabel != null && !b.subLabel.isEmpty();
                if (b.role == D3ArpgTouchState.ROLE_MENU_FACE) {
                    if (hasSub) {
                        // Two-line menu face button: large primary letter (A/B) + sub-caption (确认/退出)
                        float mainTs = b.r * 0.62f;
                        float subTs = fitTextSize(b.subLabel, b.r * 0.32f, b.r * 1.32f, false);
                        drawCenteredCaption(c, b.label, b.x, b.y - b.r * 0.16f, mainTs, textAlpha,
                                isPrimaryMenuA || b.pressed, true);
                        drawCenteredCaption(c, b.subLabel, b.x, b.y + b.r * 0.42f, subTs,
                                textAlpha * 0.90f, isPrimaryMenuA, false);
                    } else {
                        float mainTs = b.r * 0.62f;
                        drawCenteredCaption(c, b.label, b.x, b.y, mainTs, textAlpha,
                                b.pressed, true);
                    }
                } else if (hasSub) {
                    // Two-line utility button (e.g. "L" + "锁定")
                    float mainTs = b.r * 0.50f;
                    float subTs = fitTextSize(b.subLabel, b.r * 0.34f, b.r * 1.36f, false);
                    drawCenteredCaption(c, b.label, b.x, b.y - b.r * 0.22f, mainTs, textAlpha,
                            true, true);
                    drawCenteredCaption(c, b.subLabel, b.x, b.y + b.r * 0.32f, subTs,
                            textAlpha * 0.92f, false, false);
                } else {
                    float desiredTs = labelSizeForRole(b.role, b.r, b.label.length());
                    float ts = fitTextSize(b.label, desiredTs, b.r * 1.54f, false);
                    boolean warm = b.role == D3ArpgTouchState.ROLE_MODE_TOGGLE
                            || b.role == D3ArpgTouchState.ROLE_LAYOUT_EDIT
                            || b.pressed;
                    drawCenteredCaption(c, b.label, b.x, b.y, ts, textAlpha, warm, false);
                }
            }
            c.restore();
        }
    }

    private void drawDynamicCombatButton(Canvas c, D3ArpgTouchState.Button b,
                                         Bitmap atlasBitmap, int tilePx,
                                         int[] slotTileIndex, int[] slotCdRemTicks, int[] slotCdTotalTicks,
                                         boolean hudReady) {
        int slot = b.iconSlot;
        int tileIdx = (slot >= 0 && slotTileIndex != null && slot < slotTileIndex.length)
                ? slotTileIndex[slot] : -1;
        boolean atlasOk = hudReady && tileIdx >= 0 && tilePx > 0
                && atlasBitmap != null && !atlasBitmap.isRecycled()
                && (tileIdx + 1) * tilePx <= atlasBitmap.getWidth()
                && tilePx <= atlasBitmap.getHeight();
        int cdRem = (slot >= 0 && slotCdRemTicks != null && slot < slotCdRemTicks.length)
                ? slotCdRemTicks[slot] : 0;
        int cdTotal = (slot >= 0 && slotCdTotalTicks != null && slot < slotCdTotalTicks.length)
                ? slotCdTotalTicks[slot] : 0;
        boolean onCooldown = cdRem > 0 && cdTotal > 0;

        boolean isPrimary = b.role == D3ArpgTouchState.ROLE_PRIMARY;
        boolean isPotion = b.role == D3ArpgTouchState.ROLE_POTION;
        boolean isEvade = b.role == D3ArpgTouchState.ROLE_EVADE;

        c.save();
        if (b.pressed) {
            c.scale(PRESS_SCALE, PRESS_SCALE, b.x, b.y);
        }

        int masterAlpha = Math.round(opacity * 255f);
        float side = 2f * b.r;

        // 1. Pre-baked dark-iron / dark-gold recessed socket base
        String baseKey = "sock:" + b.role + ":" + (b.pressed ? 1 : 0) + ":" + (atlasOk ? 1 : 0);
        Bitmap socket = getArt(baseKey, side,
                (bc, s) -> drawCombatSocketArt(bc, s, b.role, b.pressed, atlasOk));
        dstRect.set(b.x - b.r, b.y - b.r, b.x + b.r, b.y + b.r);
        bitmapPaint.setAlpha(masterAlpha);
        c.drawBitmap(socket, null, dstRect, bitmapPaint);

        // 2. Live captured game icon sliced directly from the horizontal strip atlas
        if (atlasOk) {
            float clipR = b.r * ICON_CLIP_RATIO;
            c.save();
            clipPath.reset();
            clipPath.addCircle(b.x, b.y, clipR, Path.Direction.CW);
            c.clipPath(clipPath);

            if (isPotion) {
                float half = b.r * ICON_COVER_RATIO;
                srcRect.set(tileIdx * tilePx, 0, (tileIdx + 1) * tilePx, tilePx);
                dstRect.set(b.x - half, b.y - half, b.x + half, b.y + half);
            } else {
                // Full 1:1 circular skill icon captured cleanly (native Switch .KeyBinding hidden by Mod 4).
                // Tiny 2px (~3%) outer trim removes dark rim halo while keeping ~95% of full skill artwork!
                float half = b.r * 0.83f;
                int inset = Math.max(1, Math.round(tilePx * 0.03f));
                srcRect.set(tileIdx * tilePx + inset, inset, (tileIdx + 1) * tilePx - inset, tilePx - inset);
                dstRect.set(b.x - half, b.y - half, b.x + half, b.y + half);
            }
            bitmapPaint.setAlpha(Math.round((b.pressed ? 1.0f : 0.94f) * opacity * 255f));
            c.drawBitmap(atlasBitmap, srcRect, dstRect, bitmapPaint);

            // Subtle dark radial rim vignette so the cropped game slice melts into the forged bezel
            Bitmap vig = getArt("vig", side, D3ArpgTouchRenderer::drawIconVignetteArt);
            dstRect.set(b.x - b.r, b.y - b.r, b.x + b.r, b.y + b.r);
            bitmapPaint.setAlpha(masterAlpha);
            c.drawBitmap(vig, null, dstRect, bitmapPaint);

            // Native Diablo III clockwise dark radial sweep + crisp glowing clock pointer ("冷却指针")
            if (onCooldown) {
                float remFrac = Math.max(0f, Math.min(1f, cdRem / (float) cdTotal));
                float elapsedFrac = 1f - remFrac;
                float startDeg = -90f + elapsedFrac * 360f;
                float sweepDeg = remFrac * 360f;

                float wr = clipR * 1.15f;
                cdWedgeRect.set(b.x - wr, b.y - wr, b.x + wr, b.y + wr);
                cdWedgePaint.setColor(rgba(0.02, 0.02, 0.04, 0.72f * opacity));
                c.drawArc(cdWedgeRect, startDeg, sweepDeg, true, cdWedgePaint);

                double rad = Math.toRadians(startDeg);
                float ex = b.x + (float) Math.cos(rad) * clipR;
                float ey = b.y + (float) Math.sin(rad) * clipR;
                float handW = Math.max(2.2f, b.r * 0.090f);
                cdHandShadowPaint.setStrokeWidth(handW + 2.2f);
                cdHandShadowPaint.setColor(rgba(0.0, 0.0, 0.0, 0.82f * opacity));
                c.drawLine(b.x, b.y, ex, ey, cdHandShadowPaint);

                cdHandPaint.setStrokeWidth(handW);
                cdHandPaint.setColor(rgba(1.0, 0.97, 0.86, 0.96f * opacity));
                c.drawLine(b.x, b.y, ex, ey, cdHandPaint);

                cdWedgePaint.setColor(rgba(1.0, 0.95, 0.80, 0.95f * opacity));
                c.drawCircle(b.x, b.y, Math.max(1.8f, handW * 0.95f), cdWedgePaint);
            }
            c.restore();

            // Crisp inner bezel overlay so the live icon sits recessed behind the forged metal rim
            String rimKey = "rim:" + b.role + ":" + (b.pressed ? 1 : 0);
            Bitmap rim = getArt(rimKey, side, (bc, s) -> drawBezelOverlayArt(bc, s, b.role, b.pressed));
            dstRect.set(b.x - b.r, b.y - b.r, b.x + b.r, b.y + b.r);
            bitmapPaint.setAlpha(masterAlpha);
            c.drawBitmap(rim, null, dstRect, bitmapPaint);
            bitmapPaint.setAlpha(255);

            // Native Diablo III style bold serif digital countdown ("数字冷却") centered on button
            if (onCooldown) {
                float remSec = cdRem / 60.0f;
                String cdText = remSec >= 1.0f
                        ? Integer.toString((int) Math.ceil(remSec))
                        : String.format(java.util.Locale.US, "%.1f", Math.max(0.1f, remSec));
                float numTs = b.r * (cdText.length() >= 3 ? 0.68f : 0.86f);
                cdNumStrokePaint.setTextSize(numTs);
                cdNumStrokePaint.setStrokeWidth(Math.max(2.6f, numTs * 0.22f));
                cdNumStrokePaint.setColor(rgba(0.0, 0.0, 0.0, 0.92f * opacity));
                cdNumFillPaint.setTextSize(numTs);
                cdNumFillPaint.setColor(rgba(1.0, 0.95, 0.80, 0.98f * opacity));
                Paint.FontMetrics fm = cdNumFillPaint.getFontMetrics();
                float baselineY = b.y - b.r * 0.05f - (fm.ascent + fm.descent) * 0.5f;
                c.drawText(cdText, b.x, baselineY, cdNumStrokePaint);
                c.drawText(cdText, b.x, baselineY, cdNumFillPaint);
            }

            // Crisp high-contrast dark-gold key pill on bottom rim (A / ZR / X / Y / B / ZL / R)
            float pillTs = Math.max(9.2f, b.r * (isPrimary ? 0.31f : 0.35f));
            drawKeyPill(c, b.label, b.x, b.y + b.r * 0.80f, pillTs, b.pressed && !onCooldown, isPrimary);
        } else if (isEvade) {
            Bitmap evadeArt = getArt("evade:" + (b.pressed ? 1 : 0), side,
                    (bc, s) -> drawEvadeEmblemArt(bc, s, b.pressed));
            dstRect.set(b.x - b.r, b.y - b.r, b.x + b.r, b.y + b.r);
            bitmapPaint.setAlpha(masterAlpha);
            c.drawBitmap(evadeArt, null, dstRect, bitmapPaint);
            bitmapPaint.setAlpha(255);
            drawKeyPill(c, b.label, b.x, b.y + b.r * 0.80f, Math.max(8.5f, b.r * 0.30f), b.pressed, false);
        } else {
            // Graceful fallback when HUD capture is not yet ready or slot is unequipped
            bitmapPaint.setAlpha(255);
            if (onCooldown) {
                float clipR = b.r * ICON_CLIP_RATIO;
                float remFrac = Math.max(0f, Math.min(1f, cdRem / (float) cdTotal));
                float startDeg = -90f + (1f - remFrac) * 360f;
                c.save();
                clipPath.reset();
                clipPath.addCircle(b.x, b.y, clipR, Path.Direction.CW);
                c.clipPath(clipPath);
                float wr = clipR * 1.15f;
                cdWedgeRect.set(b.x - wr, b.y - wr, b.x + wr, b.y + wr);
                cdWedgePaint.setColor(rgba(0.02, 0.02, 0.04, 0.72f * opacity));
                c.drawArc(cdWedgeRect, startDeg, remFrac * 360f, true, cdWedgePaint);
                double rad = Math.toRadians(startDeg);
                float ex = b.x + (float) Math.cos(rad) * clipR;
                float ey = b.y + (float) Math.sin(rad) * clipR;
                float handW = Math.max(2.2f, b.r * 0.090f);
                cdHandShadowPaint.setStrokeWidth(handW + 2.2f);
                cdHandShadowPaint.setColor(rgba(0.0, 0.0, 0.0, 0.82f * opacity));
                c.drawLine(b.x, b.y, ex, ey, cdHandShadowPaint);
                cdHandPaint.setStrokeWidth(handW);
                cdHandPaint.setColor(rgba(1.0, 0.97, 0.86, 0.96f * opacity));
                c.drawLine(b.x, b.y, ex, ey, cdHandPaint);
                c.restore();
                float remSec = cdRem / 60.0f;
                String cdText = remSec >= 1.0f
                        ? Integer.toString((int) Math.ceil(remSec))
                        : String.format(java.util.Locale.US, "%.1f", Math.max(0.1f, remSec));
                float numTs = b.r * (cdText.length() >= 3 ? 0.68f : 0.86f);
                cdNumStrokePaint.setTextSize(numTs);
                cdNumStrokePaint.setStrokeWidth(Math.max(2.6f, numTs * 0.22f));
                cdNumStrokePaint.setColor(rgba(0.0, 0.0, 0.0, 0.92f * opacity));
                cdNumFillPaint.setTextSize(numTs);
                cdNumFillPaint.setColor(rgba(1.0, 0.95, 0.80, 0.98f * opacity));
                Paint.FontMetrics fm = cdNumFillPaint.getFontMetrics();
                float baselineY = b.y - b.r * 0.05f - (fm.ascent + fm.descent) * 0.5f;
                c.drawText(cdText, b.x, baselineY, cdNumStrokePaint);
                c.drawText(cdText, b.x, baselineY, cdNumFillPaint);
                drawKeyPill(c, b.label, b.x, b.y + b.r * 0.80f, Math.max(9.2f, b.r * 0.35f), false, isPrimary);
            } else {
                float ts = isPrimary ? b.r * 0.46f : (isPotion ? b.r * 0.48f : b.r * 0.46f);
                drawCenteredCaption(c, b.label, b.x, b.y, ts, (b.pressed ? 1.0f : 0.86f) * opacity,
                        isPrimary, true);
            }
        }

        c.restore();
    }

    private void drawJoystick(Canvas c, D3ArpgTouchState state, boolean editorPreview) {
        float jx = editorPreview ? state.joyRestX() : state.joyDrawX();
        float jy = editorPreview ? state.joyRestY() : state.joyDrawY();
        float jr = state.joyRadius();
        boolean active = editorPreview || state.isJoystickActive();
        int masterAlpha = Math.round(opacity * 255f);

        Bitmap base = getArt("joybase:" + (active ? 1 : 0), 2f * jr,
                (bc, side) -> drawJoyBaseArt(bc, side, active));
        dstRect.set(jx - jr, jy - jr, jx + jr, jy + jr);
        bitmapPaint.setAlpha(masterAlpha);
        c.drawBitmap(base, null, dstRect, bitmapPaint);

        float tx = editorPreview ? jx : jx + (state.lx() / (float) D3ArpgTouchState.STICK_MAX) * jr * 0.78f;
        float ty = editorPreview ? jy : jy - (state.ly() / (float) D3ArpgTouchState.STICK_MAX) * jr * 0.78f;
        float th = 23f * state.visualScale() * state.joyUserScale();
        Bitmap thumb = getArt("joythumb:" + (active ? 1 : 0), 2f * th,
                (bc, side) -> drawJoyThumbArt(bc, side, active));
        dstRect.set(tx - th, ty - th, tx + th, ty + th);
        c.drawBitmap(thumb, null, dstRect, bitmapPaint);
        bitmapPaint.setAlpha(255);
    }

    private void drawEvadeRipple(Canvas c, D3ArpgTouchState state, float progress) {
        float alpha = (1f - progress) * 0.72f * opacity;
        float cx = state.evadeFxX();
        float cy = state.evadeFxY();
        float k = state.visualScale();
        float radius = (18f + 34f * progress) * k;

        fxPaint.setColor(rgba(0.88, 0.76, 0.48, alpha));
        fxPaint.setStrokeWidth(2.2f * k);
        c.drawCircle(cx, cy, radius, fxPaint);

        float angleDeg = (float) Math.toDegrees(Math.atan2(-state.evadeFxUy(), state.evadeFxUx()));
        c.save();
        c.translate(cx, cy);
        c.rotate(angleDeg);
        float tip = radius + 8f * k;
        float wing = 7f * k;
        fxPaint.setColor(rgba(0.96, 0.86, 0.60, Math.min(1f, alpha * 1.2f)));
        fxPaint.setStrokeWidth(2.6f * k);
        c.drawLine(tip - wing, -wing, tip, 0f, fxPaint);
        c.drawLine(tip - wing, wing, tip, 0f, fxPaint);
        c.restore();
    }

    private void drawKeyPill(Canvas c, String text, float cx, float cy, float textSize,
                             boolean pressed, boolean primary) {
        if (text == null || text.isEmpty()) return;
        textPaint.setFakeBoldText(true);
        textPaint.setTextSize(textSize);
        float tw = textPaint.measureText(text);
        textPaint.setFakeBoldText(false);
        float padX = textSize * 0.52f;
        float halfW = Math.max(textSize * 0.76f, tw * 0.5f + padX);
        float halfH = textSize * 0.66f;
        pillRect.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH);

        pillFillPaint.setColor(rgba(0.04, 0.035, 0.032, (pressed ? 0.96 : 0.91) * opacity));
        c.drawRoundRect(pillRect, halfH, halfH, pillFillPaint);

        pillStrokePaint.setStrokeWidth(Math.max(1.0f, textSize * 0.12f));
        pillStrokePaint.setColor(primary
                ? rgba(0.90, 0.72, 0.36, (pressed ? 1.0 : 0.88) * opacity)
                : rgba(0.72, 0.62, 0.44, (pressed ? 0.98 : 0.82) * opacity));
        c.drawRoundRect(pillRect, halfH, halfH, pillStrokePaint);

        drawCenteredCaption(c, text, cx, cy, textSize, (pressed ? 1.0f : 0.96f) * opacity,
                primary, true);
    }

    private float fitTextSize(String value, float desiredSize, float maxWidth, boolean bold) {
        if (value == null || value.isEmpty() || maxWidth <= 0f) return desiredSize;
        textPaint.setFakeBoldText(bold);
        textPaint.setTextSize(desiredSize);
        float tw = textPaint.measureText(value);
        textPaint.setFakeBoldText(false);
        if (tw > maxWidth && tw > 1e-3f) {
            return desiredSize * (maxWidth / tw);
        }
        return desiredSize;
    }

    private void drawCenteredCaption(Canvas c, String value, float cx, float cy,
                                     float size, float alpha, boolean warmGold, boolean bold) {
        if (value == null || value.isEmpty()) return;
        textPaint.setFakeBoldText(bold);
        textPaint.setTextSize(size);
        textPaint.setColor(warmGold
                ? rgba(0.98, 0.88, 0.62, alpha)
                : rgba(0.92, 0.87, 0.75, alpha));
        float baseline = cy - (textPaint.ascent() + textPaint.descent()) * 0.5f;
        c.drawText(value, cx, baseline, textPaint);
        textPaint.setFakeBoldText(false);
    }

    private static float labelSizeForRole(int role, float r, int len) {
        if (role == D3ArpgTouchState.ROLE_MENU_DPAD) return r * 0.64f;
        if (role == D3ArpgTouchState.ROLE_MENU_FACE) return len >= 2 ? r * 0.42f : r * 0.62f;
        if (role == D3ArpgTouchState.ROLE_MENU_TAB) return r * 0.54f;
        if (len >= 3) return r * 0.43f;
        return len >= 2 ? r * 0.48f : r * 0.56f;
    }

    // ---- Pre-baked Procedural Art Generators (ported & enhanced from D2RMobile TouchOverlay.java) ----

    private interface ArtDrawer {
        void draw(Canvas c, float side);
    }

    private interface RectArtDrawer {
        void draw(Canvas c, float w, float h);
    }

    private Bitmap getArt(String key, float sideDp, ArtDrawer drawer) {
        int px = Math.max(2, Math.round(sideDp * density));
        String fullKey = key + ":" + px;
        Bitmap cached = artCache.get(fullKey);
        if (cached != null && !cached.isRecycled()) return cached;

        evictCacheIfFull();

        Bitmap bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
        Canvas bc = new Canvas(bmp);
        float scale = px / sideDp;
        bc.scale(scale, scale);
        drawer.draw(bc, sideDp);
        artCache.put(fullKey, bmp);
        return bmp;
    }

    private Bitmap getRectArt(String key, float wDp, float hDp, RectArtDrawer drawer) {
        int wPx = Math.max(2, Math.round(wDp * density));
        int hPx = Math.max(2, Math.round(hDp * density));
        String fullKey = key + ":" + wPx + "x" + hPx;
        Bitmap cached = artCache.get(fullKey);
        if (cached != null && !cached.isRecycled()) return cached;

        evictCacheIfFull();

        Bitmap bmp = Bitmap.createBitmap(wPx, hPx, Bitmap.Config.ARGB_8888);
        Canvas bc = new Canvas(bmp);
        bc.scale(wPx / wDp, hPx / hDp);
        drawer.draw(bc, wDp, hDp);
        artCache.put(fullKey, bmp);
        return bmp;
    }

    private void evictCacheIfFull() {
        if (artCache.size() >= MAX_ART_CACHE) {
            for (Bitmap old : artCache.values()) {
                if (old != null && !old.isRecycled()) old.recycle();
            }
            artCache.clear();
        }
    }

    /** Forged iron & dark-gold combat socket (Primary A, Arc Skills, Potion R, Evade). */
    private static void drawCombatSocketArt(Canvas c, float side, int role, boolean held, boolean hasIcon) {
        boolean primary = role == D3ArpgTouchState.ROLE_PRIMARY;
        boolean potion = role == D3ArpgTouchState.ROLE_POTION;
        boolean evade = role == D3ArpgTouchState.ROLE_EVADE;
        boolean emptyLook = !hasIcon && !evade;

        RectF rim = inset(side, side * 0.020f);
        RectF face = inset(side, side * 0.068f);
        Paint f = new Paint(Paint.ANTI_ALIAS_FLAG);

        int topC = primary ? rgba(0.42, 0.34, 0.22, 0.94)
                : potion ? rgba(0.36, 0.22, 0.20, 0.92)
                : evade ? rgba(0.28, 0.32, 0.36, 0.88)
                : rgba(0.27, 0.29, 0.29, emptyLook ? 0.55 : 0.92);
        int midC = rgba(0.055, 0.062, 0.068, emptyLook ? 0.62 : 0.96);
        int botC = primary ? rgba(0.28, 0.19, 0.11, 0.88)
                : rgba(0.17, 0.12, 0.10, emptyLook ? 0.45 : 0.78);
        f.setShader(vgrad(rim, topC, midC, botC));
        c.drawOval(rim, f);

        c.drawOval(rim, stroke(rgba(0.01, 0.012, 0.015, 0.92), side * 0.024f));

        f.setShader(vgrad(face,
                rgba(0.020, 0.020, 0.024, emptyLook ? 0.46 : 0.94),
                rgba(0.052, 0.048, 0.046, emptyLook ? 0.56 : 0.94)));
        c.drawOval(face, f);

        int edgeColor;
        if (held) {
            edgeColor = primary ? rgba(0.96, 0.82, 0.48, 0.92) : rgba(0.84, 0.76, 0.58, 0.84);
        } else if (primary) {
            edgeColor = rgba(0.76, 0.58, 0.28, 0.78);
        } else if (potion) {
            edgeColor = rgba(0.68, 0.24, 0.20, 0.68);
        } else {
            edgeColor = rgba(0.42, 0.38, 0.32, emptyLook ? 0.48 : 0.60);
        }
        c.drawOval(face, stroke(edgeColor, side * (held ? 0.020f : 0.012f)));

        if (primary) {
            c.drawOval(inset(side, side * 0.042f),
                    stroke(rgba(0.72, 0.54, 0.26, held ? 0.86 : 0.58), side * 0.012f));
            Paint stud = new Paint(Paint.ANTI_ALIAS_FLAG);
            stud.setColor(rgba(0.86, 0.70, 0.38, held ? 0.92 : 0.68));
            float m = side * 0.5f, rOrb = side * 0.465f, sr = side * 0.018f;
            c.drawCircle(m, m - rOrb, sr, stud);
            c.drawCircle(m, m + rOrb, sr, stud);
            c.drawCircle(m - rOrb, m, sr, stud);
            c.drawCircle(m + rOrb, m, sr, stud);
        }

        if (emptyLook) {
            float m = side * 0.5f, arm = side * 0.08f;
            Paint cross = stroke(rgba(0.64, 0.56, 0.42, held ? 0.42 : 0.16), side * 0.014f);
            cross.setStrokeCap(Paint.Cap.ROUND);
            c.drawLine(m - arm, m, m + arm, m, cross);
            c.drawLine(m, m - arm, m, m + arm, cross);
        }
    }

    /** Crisp bevel ring drawn over the clipped live game icon so the icon sits recessed in metal. */
    private static void drawBezelOverlayArt(Canvas c, float side, int role, boolean held) {
        boolean primary = role == D3ArpgTouchState.ROLE_PRIMARY;
        boolean potion = role == D3ArpgTouchState.ROLE_POTION;
        RectF inner = inset(side, side * 0.095f);

        c.drawOval(inner, stroke(rgba(0.0, 0.0, 0.0, 0.55), side * 0.022f));

        int ringCol = held
                ? (primary ? rgba(0.98, 0.85, 0.50, 0.95) : rgba(0.90, 0.82, 0.62, 0.88))
                : (primary ? rgba(0.82, 0.64, 0.32, 0.72)
                : potion ? rgba(0.76, 0.28, 0.22, 0.65)
                : rgba(0.56, 0.50, 0.40, 0.48));
        c.drawOval(inset(side, side * 0.072f), stroke(ringCol, side * (held ? 0.024f : 0.013f)));

        float m = side * 0.5f, a = side * 0.395f;
        c.drawArc(new RectF(m - a, m - a, m + a, m + a),
                205f, 130f, false,
                stroke(rgba(1.0, 0.96, 0.86, held ? 0.36 : 0.16), side * 0.012f));
    }

    /** Radial edge vignette so cropped game icons blend naturally into the circular well. */
    private static void drawIconVignetteArt(Canvas c, float side) {
        float m = side * 0.5f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new RadialGradient(m, m, side * 0.41f,
                new int[]{rgba(0, 0, 0, 0), rgba(0, 0, 0, 0.06), rgba(0, 0, 0, 0.46)},
                new float[]{0f, 0.68f, 1.0f}, Shader.TileMode.CLAMP));
        c.drawCircle(m, m, side * 0.41f, p);
    }

    /** Vector double-chevron roll/evade emblem. */
    private static void drawEvadeEmblemArt(Canvas c, float side, boolean held) {
        float m = side * 0.5f;
        Paint p = stroke(rgba(0.88, 0.84, 0.72, held ? 0.98 : 0.80), side * 0.055f);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);

        float w = side * 0.13f, h = side * 0.16f;
        float x1 = m - side * 0.06f;
        c.drawLine(x1 - w * 0.7f, m - h, x1 + w * 0.5f, m, p);
        c.drawLine(x1 + w * 0.5f, m, x1 - w * 0.7f, m + h, p);
        float x2 = m + side * 0.10f;
        c.drawLine(x2 - w * 0.7f, m - h, x2 + w * 0.5f, m, p);
        c.drawLine(x2 + w * 0.5f, m, x2 - w * 0.7f, m + h, p);
    }

    /**
     * Smoky dark-gold / forged-iron circular buttons for utility bar & menu controls.
     * Menu primary confirm button (A) receives a distinctive dark-gold aura bezel and cardinal studs.
     */
    private static void drawUtilitySocketArt(Canvas c, float side, int role,
                                             boolean primaryFaceA, boolean held) {
        boolean isGoldAccent = role == D3ArpgTouchState.ROLE_MODE_TOGGLE
                || role == D3ArpgTouchState.ROLE_LAYOUT_EDIT;
        boolean isFace = role == D3ArpgTouchState.ROLE_MENU_FACE;
        float m = side * 0.5f;

        if (primaryFaceA) {
            // Subtle warm dark-gold primary aura around A (Confirm)
            Paint aura = new Paint(Paint.ANTI_ALIAS_FLAG);
            aura.setShader(new RadialGradient(m, m, side * 0.50f,
                    new int[]{
                            rgba(0.85, 0.64, 0.26, held ? 0.42 : 0.28),
                            rgba(0.74, 0.52, 0.18, held ? 0.24 : 0.14),
                            rgba(0.74, 0.52, 0.18, 0.0)
                    },
                    new float[]{0.68f, 0.88f, 1.0f}, Shader.TileMode.CLAMP));
            c.drawCircle(m, m, side * 0.50f, aura);
        }

        RectF rim = inset(side, side * (primaryFaceA ? 0.055f : 0.03f));
        RectF face = inset(side, side * (primaryFaceA ? 0.115f : 0.08f));
        Paint f = new Paint(Paint.ANTI_ALIAS_FLAG);

        if (primaryFaceA) {
            f.setShader(vgrad(rim,
                    rgba(0.50, 0.39, 0.22, held ? 0.96 : 0.86),
                    rgba(0.10, 0.08, 0.055, held ? 0.96 : 0.88),
                    rgba(0.34, 0.23, 0.12, held ? 0.92 : 0.80)));
        } else {
            f.setShader(vgrad(rim,
                    rgba(0.24, 0.22, 0.19, held ? 0.90 : 0.66),
                    rgba(0.05, 0.05, 0.055, held ? 0.94 : 0.72),
                    rgba(0.14, 0.10, 0.08, held ? 0.86 : 0.58)));
        }
        c.drawOval(rim, f);
        c.drawOval(rim, stroke(rgba(0.01, 0.01, 0.012, 0.78), side * 0.025f));

        if (primaryFaceA) {
            f.setShader(vgrad(face,
                    rgba(0.075, 0.058, 0.035, held ? 0.94 : 0.82),
                    rgba(0.14, 0.10, 0.055, held ? 0.96 : 0.84)));
        } else {
            f.setShader(vgrad(face,
                    rgba(0.04, 0.038, 0.036, held ? 0.90 : 0.68),
                    rgba(0.08, 0.068, 0.055, held ? 0.92 : 0.72)));
        }
        c.drawOval(face, f);

        int border = held ? rgba(0.98, 0.85, 0.52, 0.96)
                : primaryFaceA ? rgba(0.88, 0.68, 0.32, 0.90)
                : isGoldAccent ? rgba(0.76, 0.60, 0.30, 0.76)
                : isFace ? rgba(0.70, 0.58, 0.38, 0.72)
                : rgba(0.58, 0.52, 0.42, 0.54);
        c.drawOval(face, stroke(border, side * (held ? 0.030f : (primaryFaceA ? 0.024f : 0.018f))));

        if (primaryFaceA) {
            c.drawOval(inset(side, side * 0.082f),
                    stroke(rgba(0.82, 0.62, 0.28, held ? 0.86 : 0.60), side * 0.012f));
            Paint stud = new Paint(Paint.ANTI_ALIAS_FLAG);
            stud.setColor(rgba(0.92, 0.76, 0.42, held ? 0.96 : 0.78));
            float rOrb = side * 0.422f, sr = side * 0.019f;
            c.drawCircle(m, m - rOrb, sr, stud);
            c.drawCircle(m, m + rOrb, sr, stud);
            c.drawCircle(m - rOrb, m, sr, stud);
            c.drawCircle(m + rOrb, m, sr, stud);
        }
    }

    /** Forged dark-iron wide rounded shoulder capsule for Menu L / R / ZL / ZR bumpers. */
    private static void drawShoulderCapsuleArt(Canvas c, float w, float h,
                                               boolean primaryTab, boolean held) {
        float rimPad = h * 0.055f;
        float facePad = h * 0.145f;
        RectF rim = new RectF(rimPad, rimPad, w - rimPad, h - rimPad);
        RectF face = new RectF(facePad, facePad, w - facePad, h - facePad);
        float rimR = rim.height() * 0.46f;
        float faceR = face.height() * 0.44f;
        Paint f = new Paint(Paint.ANTI_ALIAS_FLAG);

        // Forged cold-iron / warm-bronze outer bezel
        int topC = primaryTab ? rgba(0.36, 0.31, 0.23, held ? 0.96 : 0.84)
                : rgba(0.28, 0.28, 0.29, held ? 0.94 : 0.78);
        int midC = rgba(0.06, 0.062, 0.068, held ? 0.96 : 0.86);
        int botC = primaryTab ? rgba(0.24, 0.17, 0.10, held ? 0.92 : 0.76)
                : rgba(0.16, 0.14, 0.12, held ? 0.90 : 0.72);
        f.setShader(vgrad(rim, topC, midC, botC));
        c.drawRoundRect(rim, rimR, rimR, f);
        c.drawRoundRect(rim, rimR, rimR, stroke(rgba(0.01, 0.012, 0.015, 0.88), h * 0.045f));

        // Recessed dark charcoal-iron inner well
        f.setShader(vgrad(face,
                rgba(0.045, 0.044, 0.046, held ? 0.94 : 0.82),
                rgba(0.10, 0.088, 0.072, held ? 0.96 : 0.84)));
        c.drawRoundRect(face, faceR, faceR, f);

        // Inner bevel rim
        int border = held ? rgba(0.98, 0.85, 0.50, 0.96)
                : primaryTab ? rgba(0.84, 0.66, 0.34, 0.86)
                : rgba(0.64, 0.58, 0.48, 0.72);
        c.drawRoundRect(face, faceR, faceR, stroke(border, h * (held ? 0.052f : 0.036f)));

        // Subtle metallic top lip highlight
        float hiY = face.top + h * 0.065f;
        float hiInset = h * 0.42f;
        if (w > hiInset * 2.2f) {
            Paint hi = stroke(rgba(1.0, 0.95, 0.84, held ? 0.34 : 0.18), h * 0.028f);
            hi.setStrokeCap(Paint.Cap.ROUND);
            c.drawLine(hiInset, hiY, w - hiInset, hiY, hi);
        }

        // Left & right subtle iron rivets
        Paint rivet = new Paint(Paint.ANTI_ALIAS_FLAG);
        rivet.setColor(primaryTab
                ? rgba(0.86, 0.70, 0.38, held ? 0.92 : 0.66)
                : rgba(0.66, 0.62, 0.54, held ? 0.88 : 0.54));
        float rvR = h * 0.048f;
        float rvX = h * 0.34f;
        c.drawCircle(rvX, h * 0.5f, rvR, rivet);
        c.drawCircle(w - rvX, h * 0.5f, rvR, rivet);
    }

    /** D2RMobile-faithful cold-iron compass-etched floating joystick base. */
    private static void drawJoyBaseArt(Canvas c, float side, boolean active) {
        float m = side * 0.5f;
        Paint f = new Paint(Paint.ANTI_ALIAS_FLAG);
        f.setShader(new RadialGradient(m, m, side * 0.48f,
                new int[]{
                        rgba(0.025, 0.025, 0.025, active ? 0.11 : 0.05),
                        rgba(0.025, 0.025, 0.025, active ? 0.24 : 0.13),
                        rgba(0.025, 0.025, 0.025, 0.0)
                },
                new float[]{0f, 0.78f, 1.0f}, Shader.TileMode.CLAMP));
        c.drawCircle(m, m, side * 0.48f, f);

        Paint arc = stroke(rgba(0.70, 0.66, 0.58, active ? 0.16 : 0.07), side * 0.005f);
        arc.setStrokeCap(Paint.Cap.ROUND);
        Paint mark = stroke(rgba(0.78, 0.72, 0.60, active ? 0.30 : 0.15), side * 0.005f);
        mark.setStrokeCap(Paint.Cap.ROUND);

        float r = side * 0.416f;
        RectF ring = new RectF(m - r, m - r, m + r, m + r);
        for (int i = 0; i < 4; i++) {
            double angle = i * Math.PI * 0.5;
            c.drawArc(ring, (float) Math.toDegrees(angle + 0.20),
                    (float) Math.toDegrees(Math.PI * 0.5 - 0.40), false, arc);
            c.save();
            c.translate(m, m);
            c.rotate(i * 90f);
            float x = side * 0.414f, k = side * 0.028f;
            Path p = new Path();
            p.moveTo(x + k, 0f);
            p.lineTo(x - k, -k * 0.65f);
            p.lineTo(x - k * 0.42f, 0f);
            p.lineTo(x - k, k * 0.65f);
            p.close();
            c.drawPath(p, mark);
            c.drawLine(x - k * 0.42f, 0f, x - k * 2.1f, 0f, mark);
            c.restore();
        }
    }

    /** D2RMobile-faithful low-sheen metallic joystick thumb with dual top highlight arcs. */
    private static void drawJoyThumbArt(Canvas c, float side, boolean active) {
        RectF disc = inset(side, side * 0.055f);
        Paint f = new Paint(Paint.ANTI_ALIAS_FLAG);
        float m = side * 0.5f;
        f.setShader(vgrad(disc,
                rgba(0.25, 0.24, 0.23, active ? 0.80 : 0.48),
                rgba(0.14, 0.14, 0.14, active ? 0.84 : 0.52),
                rgba(0.065, 0.065, 0.065, active ? 0.86 : 0.54)));
        c.drawOval(disc, f);
        c.drawOval(disc, stroke(rgba(0.025, 0.025, 0.025, active ? 0.68 : 0.34), side * 0.035f));

        float a = side * 0.437f;
        c.drawArc(new RectF(m - a, m - a, m + a, m + a),
                (float) Math.toDegrees(Math.PI * 1.07), (float) Math.toDegrees(Math.PI * 0.84),
                false, stroke(rgba(0.76, 0.68, 0.54, active ? 0.44 : 0.24), side * 0.015f));
        float b = side * 0.410f;
        c.drawArc(new RectF(m - b, m - b, m + b, m + b),
                (float) Math.toDegrees(Math.PI * 1.12), (float) Math.toDegrees(Math.PI * 0.76),
                false, stroke(rgba(0.46, 0.44, 0.40, active ? 0.22 : 0.12), side * 0.012f));
    }

    private static RectF inset(float side, float d) {
        return new RectF(d, d, side - d, side - d);
    }

    private static Shader vgrad(RectF r, int... colors) {
        return new LinearGradient(0f, r.top, 0f, r.bottom, colors, null, Shader.TileMode.CLAMP);
    }

    private static Paint stroke(int color, float width) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setColor(color);
        p.setStrokeWidth(width);
        return p;
    }

    private static int rgba(double r, double g, double b, double a) {
        return Color.argb(
                Math.max(0, Math.min(255, (int) Math.round(a * 255.0))),
                Math.max(0, Math.min(255, (int) Math.round(r * 255.0))),
                Math.max(0, Math.min(255, (int) Math.round(g * 255.0))),
                Math.max(0, Math.min(255, (int) Math.round(b * 255.0))));
    }
}
