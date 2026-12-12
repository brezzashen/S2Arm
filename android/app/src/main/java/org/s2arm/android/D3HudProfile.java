package org.s2arm.android;

import java.nio.ByteBuffer;

/**
 * Diablo III: Eternal Collection (Switch TitleID 01001B300B9BE000) HUD capture profile
 * and battle-HUD presence detector.
 *
 * Calibrated from Y700 2560x1600 (16:9 centered viewport x=0, y=80, w=2560, h=1440):
 *   - Switch console HUD has NO circular PC orbs: bottom-left consists of circular portrait,
 *     horizontal crimson health bar, horizontal class resource bar, and a single row of
 *     [Potion R | A | ZR | X | Y | B | ZL] spaced 90px apart (du = 90/2560 = 0.03516).
 *   - 6 Active Skills : A (Lv1), ZR (Lv2), X (Lv4), Y (Lv9), B (Lv14), ZL (Lv19)
 *   - Health Potion   : R
 *   - Target Lock     : L
 *   - Character Menu  : PLUS (+)
 *   - Pause Menu      : MINUS (-)
 *   - D-Pad           : Right=Town Portal, Down=Map, Up=Quick Equip, Left=Season Journey
 *   - Right Stick     : Evade / Roll
 *
 * ROI & Native Capture Layout Contract (matches backend_vulkan_hud_capture.inc):
 *   - uvRects4: normalized [u0, v0, u1, v1] inside the 16:9 game frame (u left->right,
 *     v top->bottom, excluding top/bottom 80px letterbox bars).
 *   - pollHudIcons output: horizontal strip atlas, width = count * tilePx, height = tilePx,
 *     RGBA_8888 (alpha forced 255, Y-upright, visually sRGB-accurate).
 *     Slot i resides at pixel rect [i * tilePx, 0, (i + 1) * tilePx, tilePx].
 *
 * Slot order (9 slots total, <= native max 10):
 *   0 : Skill A  (BIT_A,  HUD bar slot 1)
 *   1 : Skill B  (BIT_B,  HUD bar slot 5)
 *   2 : Skill X  (BIT_X,  HUD bar slot 3)
 *   3 : Skill Y  (BIT_Y,  HUD bar slot 4)
 *   4 : Skill ZL (BIT_ZL, HUD bar slot 6)
 *   5 : Skill ZR (BIT_ZR, HUD bar slot 2)
 *   6 : Potion R (BIT_R,  HUD bar slot 0)
 *   7 : Crimson Health Bar left segment anchor (u=0.11719..0.16500, v=0.85486..0.86597)
 *   8 : Class Resource Bar anchor              (u=0.13086..0.25781, v=0.87569..0.88264)
 */
public final class D3HudProfile {
    public static final String TITLE_ID = "01001B300B9BE000";

    public static final int SLOT_SKILL_A = 0;
    public static final int SLOT_SKILL_B = 1;
    public static final int SLOT_SKILL_X = 2;
    public static final int SLOT_SKILL_Y = 3;
    public static final int SLOT_SKILL_ZL = 4;
    public static final int SLOT_SKILL_ZR = 5;
    public static final int SLOT_POTION_R = 6;
    public static final int SLOT_ANCHOR_LIFE = 7;
    public static final int SLOT_ANCHOR_RESOURCE = 8;
    public static final int SLOT_BOTTOM_ANCHOR = 9;

    public static final int ICON_SLOT_COUNT = 7;   // 6 skills + 1 potion drawn on buttons
    public static final int TOTAL_ROI_COUNT = 10;  // 7 icons + 3 HUD/menu presence anchors (max 10)
    public static final int TILE_PX = 64;          // 64x64 RGBA8 per ROI
    public static final int STRIDE_FRAMES = 4;     // R2-4: 15 Hz steady capture on 60 FPS game (60 Hz during 600ms touch burst)

    public static final float SKILL_ICON_CROP_FRAC = 1.0f; // Full 64x64 1:1 square circular skill icon (native .KeyBinding hidden by Mod 4)

    // Physical left-to-right HUD bar ROIs [u0, v0, u1, v1] for 16:9.
    // Tiles 0..5 = HUD bar slots 1..6 (left->right after Potion R), extended to v=0.9626 so the crisp white
    // Switch button badge (A/B/X/Y/ZR/ZL) is captured at the bottom of each 64x64 tile for dynamic binding.
    // Tile 6 = Potion R (HUD slot 0), Tile 7 = LifeBar, Tile 8 = Resource/XP anchor, Tile 9 = BottomScrim.
    private static final float[] CALIBRATED_ROIS_16_9 = {
        // 0: Physical HUD slot 1 (1:1 square circular icon, native .KeyBinding hidden)
        0.07734f, 0.90764f, 0.09922f, 0.94654f,
        // 1: Physical HUD slot 2
        0.11250f, 0.90764f, 0.13438f, 0.94654f,
        // 2: Physical HUD slot 3
        0.14766f, 0.90764f, 0.16953f, 0.94654f,
        // 3: Physical HUD slot 4
        0.18281f, 0.90764f, 0.20469f, 0.94654f,
        // 4: Physical HUD slot 5
        0.21797f, 0.90764f, 0.23984f, 0.94654f,
        // 5: Physical HUD slot 6
        0.25313f, 0.90764f, 0.27500f, 0.94654f,
        // 6: Potion R (HUD slot 0, tight square)
        0.04297f, 0.90833f, 0.06328f, 0.94444f,
        // 7: Crimson Health Bar left-segment anchor
        0.11719f, 0.85486f, 0.16500f, 0.86597f,
        // 8: Secondary bar anchor
        0.13086f, 0.87569f, 0.25781f, 0.88264f,
        // 9: Bottom center deep-scrim anchor
        0.33200f, 0.95000f, 0.66800f, 0.99000f
    };

    // Physical left-to-right HUD bar ROIs [u0, v0, u1, v1] for native 16:10 (Y700 2560x1600 / iQOO 2304x1440).
    // Live-calibrated from 2304x1440 Act 1 Monk: badge centers u=0.0953, 0.1352, 0.1751 (exact pitch du=0.03990,
    // width 0.02500 so all 6 slots stay dead-centered with zero drift up to Lv19+ slot 6).
    // v=0.9075..0.9625 -> top 42/64 circular icon + bottom 22/64 pure-white Switch button badge (y=34..54).
    private static final float[] CALIBRATED_ROIS_16_10 = {
        // 0: Physical HUD slot 1 (exact 1:1 square 58x58px around 56x56 circular icon, center u=0.0953 v=0.9278)
        0.08280f, 0.90764f, 0.10780f, 0.94792f,
        // 1: Physical HUD slot 2 (center u=0.1352)
        0.12270f, 0.90764f, 0.14770f, 0.94792f,
        // 2: Physical HUD slot 3 (center u=0.1751)
        0.16260f, 0.90764f, 0.18760f, 0.94792f,
        // 3: Physical HUD slot 4 (center u=0.2150)
        0.20250f, 0.90764f, 0.22750f, 0.94792f,
        // 4: Physical HUD slot 5 (center u=0.2549)
        0.24240f, 0.90764f, 0.26740f, 0.94792f,
        // 5: Physical HUD slot 6 (center u=0.2948)
        0.28230f, 0.90764f, 0.30730f, 0.94792f,
        // 6: Potion R (HUD slot 0, tight square)
        0.04453f, 0.90813f, 0.06641f, 0.94313f,
        // 7: Crimson Health Bar left-segment anchor
        0.13477f, 0.85500f, 0.18555f, 0.86625f,
        // 8: Secondary bar anchor
        0.13477f, 0.87688f, 0.28906f, 0.88313f,
        // 9: Bottom center deep-scrim anchor
        0.33200f, 0.95000f, 0.66800f, 0.99000f
    };

    private float[] rois;
    private int roiCount;
    private boolean roisCalibrated;
    private boolean customOverride;
    private boolean using16By10;
    private boolean nativeAspect1610 = true;
    private float lastDisplayAspect;

    public D3HudProfile() {
        this.rois = CALIBRATED_ROIS_16_9.clone();
        this.roiCount = TOTAL_ROI_COUNT;
        this.roisCalibrated = true;
    }

    /**
     * Selects the aspect-matched calibrated HUD ROI profile for the active display.
     * Native 16:10 (e.g. Y700 2560x1600, aspect ~1.60) renders 1600x1000 full-screen so
     * Blizzard HUD elements scale uniformly by 10/9 horizontally and vertically.
     * Returns true if the active ROI array changed and native capture should be reconfigured.
     */
    public boolean selectDisplayAspect(float aspect) {
        if (!Float.isFinite(aspect) || aspect <= 0f) return false;
        lastDisplayAspect = aspect;
        if (customOverride) return false;
        boolean want16By10 = nativeAspect1610 && aspect < 1.70f;
        if (want16By10 == using16By10) return false;
        using16By10 = want16By10;
        this.rois = (want16By10 ? CALIBRATED_ROIS_16_10 : CALIBRATED_ROIS_16_9).clone();
        this.roiCount = TOTAL_ROI_COUNT;
        this.roisCalibrated = true;
        return true;
    }

    public boolean setNativeAspect1610(boolean enabled) {
        if (this.nativeAspect1610 == enabled) return false;
        this.nativeAspect1610 = enabled;
        if (customOverride || lastDisplayAspect <= 0f) return false;
        boolean want16By10 = enabled && lastDisplayAspect < 1.70f;
        if (want16By10 == using16By10) return false;
        using16By10 = want16By10;
        this.rois = (want16By10 ? CALIBRATED_ROIS_16_10 : CALIBRATED_ROIS_16_9).clone();
        this.roiCount = TOTAL_ROI_COUNT;
        this.roisCalibrated = true;
        return true;
    }

    /** Applies custom ROI override from d3_tuning.json, or clears override when null/empty. Returns true if ROIs changed. */
    public boolean applyRoisOverride(float[] uvRects4, int count) {
        if (uvRects4 == null || count <= 0) {
            if (!customOverride) return false;
            customOverride = false;
            boolean want16By10 = nativeAspect1610 && lastDisplayAspect > 0f && lastDisplayAspect < 1.70f;
            using16By10 = want16By10;
            this.rois = (want16By10 ? CALIBRATED_ROIS_16_10 : CALIBRATED_ROIS_16_9).clone();
            this.roiCount = TOTAL_ROI_COUNT;
            this.roisCalibrated = true;
            return true;
        }
        if (count > 10 || uvRects4.length < count * 4) return false;
        float[] copy = new float[count * 4];
        for (int i = 0; i < count * 4; i++) {
            float v = uvRects4[i];
            copy[i] = Float.isFinite(v) ? Math.max(0f, Math.min(1f, v)) : 0f;
        }
        boolean same = customOverride && this.roiCount == count && java.util.Arrays.equals(this.rois, copy);
        this.rois = copy;
        this.roiCount = count;
        this.roisCalibrated = true;
        this.customOverride = true;
        return !same;
    }

    public int roiCount() {
        return roiCount;
    }

    public boolean isCalibrated() {
        return roisCalibrated;
    }

    /** Returns a defensive copy of the [u0, v0, u1, v1] * roiCount array for NativeBridge. */
    public float[] copyRoiRects() {
        return rois.clone();
    }

    /** Updates ROI rectangles at runtime (e.g. from device calibration override). */
    public void updateRois(float[] uvRects4, int count, boolean calibrated) {
        if (uvRects4 == null || count <= 0 || count > 10 || uvRects4.length < count * 4) return;
        float[] copy = new float[count * 4];
        for (int i = 0; i < count * 4; i++) {
            float v = uvRects4[i];
            copy[i] = Float.isFinite(v) ? Math.max(0f, Math.min(1f, v)) : 0f;
        }
        this.rois = copy;
        this.roiCount = count;
        this.roisCalibrated = calibrated;
        this.customOverride = true;
    }

    /**
     * Zero-allocation battle-HUD presence & per-slot icon validity analyzer.
     *
     * Reads directly from the horizontal RGBA_8888 strip atlas returned by pollHudIcons()
     * (width = count * tilePx, height = tilePx, rowStride = count * tilePx * 4 bytes).
     * Uses asymmetric hysteresis:
     *   - Strict entry rules (always require skill/potion/resource corroboration and reject
     *     fullscreen red cutscenes/death flashes);
     *   - Resilient combat retention so <10% HP + potion cooldown + empty resource never
     *     prematurely tears down combat controls into menu mode.
     */
    public static final class HudPresenceDetector {
        private static final int DEFAULT_ENTER_COMBAT_FRAMES = 2;  // ~33-50ms
        private static final int DEFAULT_LEAVE_COMBAT_FRAMES = 2;  // ~33-50ms
        private static final float BOT_SCRIM_ENTER_MEAN = 8.5f;
        private static final int BOT_SCRIM_ENTER_P95 = 16;
        private static final float BOT_SCRIM_EXIT_MEAN = 10.5f;
        private static final int BOT_SCRIM_EXIT_P95 = 18;
        private static final float BOT_PROMPT_HI_RATIO = 0.002f;

        private int enterCombatFrames = DEFAULT_ENTER_COMBAT_FRAMES;
        private int leaveCombatFrames = DEFAULT_LEAVE_COMBAT_FRAMES;

        public void setHysteresisFrames(int enterFrames, int leaveFrames) {
            this.enterCombatFrames = Math.max(1, Math.min(30, enterFrames));
            this.leaveCombatFrames = Math.max(1, Math.min(60, leaveFrames));
        }

        public int enterCombatFrames() { return enterCombatFrames; }
        public int leaveCombatFrames() { return leaveCombatFrames; }

        private static final int SLOT_FP_LEN = 25; // 5x5 interior luminance fingerprint (zero-alloc)
        private static final int SLOT_ENTER_STABLE_FRAMES = 2;
        private static final int SLOT_LEAVE_MISS_FRAMES = 5;
        private final boolean[] slotHasIcon = new boolean[ICON_SLOT_COUNT]; // physical tile presence (0..5=HUD1..6, 6=PotionR)
        private final int[] tileBadge = new int[6];                         // confirmed logical SLOT_SKILL_* for physical tile 0..5 (-1=unknown)
        private final int[] tileBadgeCand = new int[6];
        private final int[] tileBadgeStreak = new int[6];
        private final int[] buttonTileMap = new int[ICON_SLOT_COUNT];       // logical SLOT_SKILL_A..SLOT_POTION_R -> physical tile 0..6 (-1=none)
        private final int[] lastKnownTile = new int[ICON_SLOT_COUNT];       // retained tile for engine-equipped skills
        private final int[] nativeHudSlot = new int[ICON_SLOT_COUNT];       // ConsoleHotbar physical slot index from native hook (-1=unknown)
        private int nativeActiveMask;                                       // bitmask of engine-equipped slots (0=inactive/fallback)
        private final byte[][] slotPrevFp = new byte[ICON_SLOT_COUNT][SLOT_FP_LEN];
        private final boolean[] slotHasPrevFp = new boolean[ICON_SLOT_COUNT];
        private final int[] slotEnterStreak = new int[ICON_SLOT_COUNT];
        private final int[] slotLeaveStreak = new int[ICON_SLOT_COUNT];
        {
            for (int i = 0; i < 6; i++) { tileBadge[i] = -1; tileBadgeCand[i] = -1; }
            for (int i = 0; i < ICON_SLOT_COUNT; i++) { buttonTileMap[i] = -1; lastKnownTile[i] = -1; nativeHudSlot[i] = -1; }
        }
        private final int[] botLumHist = new int[256];
        private boolean combatHudActive;
        private boolean hasEverDetectedHud;
        private boolean bottomScrimActive;
        private int positiveStreak;
        private int negativeStreak;
        private float lastLifeRedRatio;
        private int lastPopulatedSkills;
        private float lastBotMean;
        private int lastBotP95;
        private float lastBotHiRatio;

        public void reset() {
            combatHudActive = false;
            bottomScrimActive = false;
            positiveStreak = 0;
            negativeStreak = 0;
            lastLifeRedRatio = 0f;
            lastPopulatedSkills = 0;
            lastBotMean = 0f;
            lastBotP95 = 0;
            lastBotHiRatio = 0f;
            for (int i = 0; i < ICON_SLOT_COUNT; i++) {
                slotHasIcon[i] = false;
                buttonTileMap[i] = -1;
                slotHasPrevFp[i] = false;
                slotEnterStreak[i] = 0;
                slotLeaveStreak[i] = 0;
            }
            nativeActiveMask = 0;
            for (int i = 0; i < ICON_SLOT_COUNT; i++) {
                lastKnownTile[i] = -1;
                nativeHudSlot[i] = -1;
            }
            for (int i = 0; i < 6; i++) {
                tileBadge[i] = -1;
                tileBadgeCand[i] = -1;
                tileBadgeStreak[i] = 0;
            }
        }

        public boolean isCombatHudActive() {
            return combatHudActive;
        }

        public boolean hasEverDetectedHud() {
            return hasEverDetectedHud;
        }

        /** Returns true if logical button slot (SLOT_SKILL_A..SLOT_POTION_R) currently maps to a populated HUD tile. */
        public boolean slotHasIcon(int slot) {
            return slot >= 0 && slot < ICON_SLOT_COUNT && buttonTileMap[slot] >= 0;
        }

        /** Returns the physical atlas tile index [0..6] bound to logical button slot (SLOT_SKILL_A..SLOT_POTION_R), or -1. */
        public int slotAtlasTile(int slot) {
            return (slot >= 0 && slot < ICON_SLOT_COUNT) ? buttonTileMap[slot] : -1;
        }

        /** Returns remaining cooldown fraction [0.04..1.0] for logical slot, or 0f when ready. */
        /** Updates engine-authoritative equipped skill mask and physical HUD slot indices from native hook. */
        public void setNativeHotbarState(int[] nativeCd30, int activeMask) {
            this.nativeActiveMask = activeMask;
            if (nativeCd30 == null || nativeCd30.length < 28 || activeMask == 0) {
                for (int i = 0; i < ICON_SLOT_COUNT; i++) nativeHudSlot[i] = -1;
                return;
            }
            for (int i = 0; i < ICON_SLOT_COUNT; i++) {
                nativeHudSlot[i] = ((activeMask & (1 << i)) != 0) ? nativeCd30[i * 4 + 2] : -1;
            }
            rebuildButtonTileMap(ICON_SLOT_COUNT);
        }

        private void rebuildButtonTileMap(int iconSlots) {
            for (int i = 0; i < ICON_SLOT_COUNT; i++) {
                buttonTileMap[i] = -1;
            }
            boolean hasNative = (nativeActiveMask & 0x3F) != 0;
            if (iconSlots > SLOT_POTION_R && (slotHasIcon[SLOT_POTION_R] || (nativeActiveMask & (1 << SLOT_POTION_R)) != 0)) {
                buttonTileMap[SLOT_POTION_R] = SLOT_POTION_R;
            }
            if (hasNative) {
                // Engine-authoritative mapping: ConsoleHotbar (SkillsParent.Skills.Slot1..6) compacts all
                // visible equipped skills left-to-right in strict ascending order of nativeHudSlot (0..5).
                int[] order = new int[6];
                int n = 0;
                for (int b = 0; b < 6; b++) {
                    if ((nativeActiveMask & (1 << b)) != 0 && nativeHudSlot[b] >= 0) {
                        order[n++] = b;
                    }
                }
                for (int i = 1; i < n; i++) {
                    int key = order[i];
                    int keySlot = nativeHudSlot[key];
                    int j = i - 1;
                    while (j >= 0 && nativeHudSlot[order[j]] > keySlot) {
                        order[j + 1] = order[j];
                        j--;
                    }
                    order[j + 1] = key;
                }
                for (int rank = 0; rank < n && rank < 6 && rank < iconSlots; rank++) {
                    int b = order[rank];
                    buttonTileMap[b] = rank;
                    lastKnownTile[b] = rank;
                }
            } else {
                boolean[] tileClaimed = new boolean[6];
                // Fallback when native hook has not yet sampled
                final int[] fallbackOrder = {SLOT_SKILL_A, SLOT_SKILL_Y, SLOT_SKILL_ZR, SLOT_SKILL_X, SLOT_SKILL_B, SLOT_SKILL_ZL};
                for (int t = 0; t < 6 && t < iconSlots; t++) {
                    if (!slotHasIcon[t] || tileClaimed[t]) continue;
                    for (int b : fallbackOrder) {
                        if (buttonTileMap[b] < 0) {
                            buttonTileMap[b] = t;
                            lastKnownTile[b] = t;
                            tileClaimed[t] = true;
                            break;
                        }
                    }
                }
            }
        }

        public float lastLifeRedRatio() {
            return lastLifeRedRatio;
        }

        public int lastPopulatedSkills() {
            return lastPopulatedSkills;
        }

        public float lastBotMean() {
            return lastBotMean;
        }

        public int lastBotP95() {
            return lastBotP95;
        }

        public float lastBotHiRatio() {
            return lastBotHiRatio;
        }

        public boolean isBottomScrimActive() {
            return bottomScrimActive;
        }

        /**
         * Inspects the horizontal RGBA8 strip atlas (width = count * tilePx, height = tilePx).
         * Returns true if {@link #isCombatHudActive()} changed state on this sample.
         */
        public boolean analyzeStrip(ByteBuffer rgba, int count, int tilePx) {
            return analyzeStrip(rgba, count, tilePx, false, false);
        }

        /**
         * Inspects the horizontal RGBA8 strip atlas with optional one-shot predictive acceleration
         * after mode-switching button releases (requires pixel confirmation before switching).
         */
        public boolean analyzeStrip(ByteBuffer rgba, int count, int tilePx,
                                    boolean fastLeave, boolean fastEnter) {
            if (rgba == null || count <= 0 || tilePx <= 0) return false;
            int stripWidthPx = count * tilePx;
            int rowStride = stripWidthPx * 4;
            if (rgba.capacity() < rowStride * tilePx) return false;

            int step = Math.max(1, tilePx / 16);
            int margin = Math.max(2, tilePx / 8);

            // 1. Evaluate each icon slot (0..6: 6 skills + Potion R) inside the horizontal strip.
            //    Empty/locked D3 Switch skill slots expose bare 3D game world (ground/NPCs/torches).
            //    Require sharp 2D illustrated edge density + dark circular medallion corners + 3-frame
            //    temporal stability before displaying a slot icon, while keeping rawStrictCount instant
            //    for 19ms Menu -> Combat HUD transition.
            int populatedSkills = 0;
            int strictSkillsNow = 0;
            boolean strictPotionNow = false;
            int iconSlots = Math.min(ICON_SLOT_COUNT, count);
            int skillIconH = tilePx; // Full 1:1 square 64x64 circular skill icon (native .KeyBinding hidden)
            for (int s = 0; s < iconSlots; s++) {
                int xBase = s * tilePx;
                int evalH = (s < 6) ? skillIconH : tilePx;
                // Native Mod 4 hides .KeyBinding and supplies exact nativeHudSlot ordering; skip badge OCR on square icon tile.
                int badgeNow = -1;
                boolean strictIcon = hasStrictIconSignature(rgba, xBase, rowStride, tilePx, evalH, margin, step);
                boolean looseIcon = strictIcon || hasLooseIconTexture(rgba, xBase, rowStride, tilePx, evalH, margin, step);
                float fpDiff = updateAndDiffSlotFingerprint(s, rgba, xBase, rowStride, tilePx, evalH);
                boolean stable = slotHasPrevFp[s] && fpDiff <= 16.0f;

                if (strictIcon || badgeNow >= 0) {
                    if (s < 6) strictSkillsNow++;
                    else if (s == SLOT_POTION_R && strictIcon) strictPotionNow = true;
                }

                if (!slotHasIcon[s]) {
                    slotLeaveStreak[s] = 0;
                    // Badge-first entry: a crisp white Switch button badge (A/B/X/Y/ZL/ZR) proves the slot is
                    // equipped immediately even if the newly unlocked skill has a level-up shimmer, dark art,
                    // or starts on cooldown (empty/locked slots have ZERO white badge pixels).
                    if (badgeNow >= 0 || (strictIcon && stable)) {
                        if (++slotEnterStreak[s] >= SLOT_ENTER_STABLE_FRAMES) {
                            slotHasIcon[s] = true;
                            slotEnterStreak[s] = 0;
                        }
                    } else if (strictIcon && !slotHasPrevFp[s]) {
                        slotEnterStreak[s] = 1;
                    } else {
                        slotEnterStreak[s] = 0;
                    }
                } else {
                    slotEnterStreak[s] = 0;
                    // Badge-anchored retention: NEVER drop an equipped skill while its white Switch badge is
                    // present (fixes cooldown skills disappearing for 15s when the circular icon darkens!).
                    if (badgeNow >= 0 || (looseIcon && (strictIcon || fpDiff <= 18.0f))) {
                        slotLeaveStreak[s] = 0;
                    } else if (++slotLeaveStreak[s] >= SLOT_LEAVE_MISS_FRAMES) {
                        slotHasIcon[s] = false;
                        slotLeaveStreak[s] = 0;
                        if (s < 6) {
                            tileBadge[s] = -1;
                            tileBadgeCand[s] = -1;
                            tileBadgeStreak[s] = 0;
                        }
                    }
                }
                slotHasPrevFp[s] = true;

                if (s < 6 && slotHasIcon[s]) {
                    populatedSkills++;
                    if (badgeNow >= 0) {
                        if (badgeNow == tileBadgeCand[s]) {
                            if (tileBadgeStreak[s] < 4) tileBadgeStreak[s]++;
                            if (tileBadgeStreak[s] >= 2 && tileBadge[s] != badgeNow) {
                                tileBadge[s] = badgeNow;
                            }
                        } else {
                            tileBadgeCand[s] = badgeNow;
                            tileBadgeStreak[s] = 1;
                            if (tileBadge[s] < 0) tileBadge[s] = badgeNow; // instant first lock
                        }
                    }

                    // Live cooldown & clockwise radial sweep tracker on circular skill icon (ty=6..38)
                }
            }
            rebuildButtonTileMap(iconSlots);
            for (int s = iconSlots; s < ICON_SLOT_COUNT; s++) {
                slotHasIcon[s] = false;
                slotHasPrevFp[s] = false;
                slotEnterStreak[s] = 0;
                slotLeaveStreak[s] = 0;
            }
            int effectiveSkills = Math.max(populatedSkills, strictSkillsNow);
            boolean potionPopulated = slotHasIcon[SLOT_POTION_R] || strictPotionNow;
            float potionRedRatio = count > SLOT_POTION_R
                    ? measureCrimsonRatio(rgba, SLOT_POTION_R * tilePx, rowStride, tilePx, margin, step)
                    : 0f;
            lastPopulatedSkills = effectiveSkills;

            // 2. Evaluate Crimson Health Bar left-segment anchor (slot 7: R>110, R-G>70, R-B>70).
            float lifeRedRatio = 0f;
            boolean lifeAnchorChecked = count > SLOT_ANCHOR_LIFE;
            if (lifeAnchorChecked) {
                lifeRedRatio = measureCrimsonRatio(rgba, SLOT_ANCHOR_LIFE * tilePx, rowStride, tilePx, margin, step);
            }
            lastLifeRedRatio = lifeRedRatio;

            // 3. Evaluate Class Resource Bar anchor (slot 8) + crimson wash check to reject fullscreen red flashes.
            boolean resourceAnchorChecked = count > SLOT_ANCHOR_RESOURCE;
            boolean resourceAlive = false;
            float resourceRedRatio = 0f;
            if (resourceAnchorChecked) {
                resourceAlive = measureChromaRatio(rgba, SLOT_ANCHOR_RESOURCE * tilePx, rowStride, tilePx, margin, step) >= 0.14f;
                resourceRedRatio = measureCrimsonRatio(rgba, SLOT_ANCHOR_RESOURCE * tilePx, rowStride, tilePx, margin, step);
            }

            // 4. Evaluate Bottom Center Anchor (slot 9: u=0.332..0.668, v=0.950..0.990)
            //    - Fullscreen menus/maps/stash/blacksmith darken the bottom edge (mean < 8.5, p95 < 16)
            //      and/or display high-contrast white prompt glyphs.
            //    - NPC dialogue popups (e.g. Nek the Brawler / Orek) keep the health bar visible while
            //      pulling a deep black bottom scrim (mean ~3.5-5.4, p95 ~7-12 vs gameplay mean >= 14.3, p95 >= 24).
            boolean bottomAnchorChecked = count > SLOT_BOTTOM_ANCHOR;
            if (bottomAnchorChecked) {
                measureBottomAnchor(rgba, SLOT_BOTTOM_ANCHOR * tilePx, rowStride, tilePx);
                if (!bottomScrimActive) {
                    if (lastBotMean < BOT_SCRIM_ENTER_MEAN && lastBotP95 < BOT_SCRIM_ENTER_P95) {
                        bottomScrimActive = true;
                    }
                } else {
                    if (lastBotMean >= BOT_SCRIM_EXIT_MEAN || lastBotP95 >= BOT_SCRIM_EXIT_P95) {
                        bottomScrimActive = false;
                    }
                }
            } else {
                bottomScrimActive = false;
                lastBotMean = 0f;
                lastBotP95 = 0;
                lastBotHiRatio = 0f;
            }

            // Fullscreen red fade / boss transition / death red flash saturates health, potion & resource
            // anchors simultaneously with uniform crimson -> never misclassify as live combat HUD.
            boolean fullscreenRedWash = lifeAnchorChecked
                    && lifeRedRatio >= 0.75f
                    && potionRedRatio >= 0.75f
                    && (resourceAnchorChecked ? resourceRedRatio >= 0.75f : effectiveSkills == 0);

            // Asymmetric battle HUD heuristic:
            //   - Live combat HUD is NEVER overridden by dark bottom floor/cliff/dungeon pixels while the
            //     bottom-left health/resource/skill bar is present (0% false menu switch in dark dungeons).
            //   - Fullscreen menu fast confirmation: missing health bar (<0.03) + Slot 9 dark bottom bar
            //     (bottomScrimActive) or high-contrast white prompt text immediately confirms Menu mode
            //     even when fullscreen map/UI artwork happens to trigger Slot 8 chroma.
            //   - Entering combat: requires corroboration between health/resource/potion and bottom icon bar
            //     (no standalone lifeRedRatio >= 0.60 bypass that red cutscenes could trigger).
            //   - Staying in combat: resilient down to <10% critical HP even when potion is on cooldown
            //     and class resource is temporarily empty.
            boolean hudLooksPresent;
            if (fullscreenRedWash) {
                hudLooksPresent = false;
            } else if (lifeAnchorChecked && lifeRedRatio < 0.03f && bottomAnchorChecked
                    && (bottomScrimActive || lastBotHiRatio >= BOT_PROMPT_HI_RATIO)) {
                hudLooksPresent = false;
            } else if (lifeAnchorChecked) {
                boolean hasAnyBarIcon = effectiveSkills >= 1 || potionPopulated;
                if (!combatHudActive) {
                    hudLooksPresent = (lifeRedRatio >= 0.22f && hasAnyBarIcon)
                            || (lifeRedRatio >= 0.08f && (potionRedRatio >= 0.06f || resourceAlive) && hasAnyBarIcon)
                            || (effectiveSkills >= 2 && (resourceAlive || potionRedRatio >= 0.06f));
                } else {
                    hudLooksPresent = (lifeRedRatio >= 0.03f && hasAnyBarIcon)
                            || (resourceAlive && hasAnyBarIcon)
                            || (potionRedRatio >= 0.05f && effectiveSkills >= 1)
                            || (effectiveSkills >= 2 && potionPopulated);
                }
            } else {
                hudLooksPresent = effectiveSkills >= 1 && potionPopulated;
            }

            int effEnter = fastEnter ? 1 : enterCombatFrames;
            int effLeave = fastLeave ? 1 : leaveCombatFrames;

            boolean previous = combatHudActive;
            if (hudLooksPresent) {
                negativeStreak = 0;
                if (++positiveStreak >= effEnter) {
                    combatHudActive = true;
                    hasEverDetectedHud = true;
                }
            } else {
                positiveStreak = 0;
                if (++negativeStreak >= effLeave) {
                    combatHudActive = false;
                }
            }
            return combatHudActive != previous;
        }

        private void measureBottomAnchor(ByteBuffer buf, int xBase, int rowStride, int tilePx) {
            java.util.Arrays.fill(botLumHist, 0);
            int margin = Math.max(1, tilePx / 16);
            int step = Math.max(1, tilePx / 32);
            long sumL = 0L;
            int samples = 0;
            int hiCount = 0;
            for (int y = margin; y < tilePx - margin; y += step) {
                int row = y * rowStride;
                for (int x = margin; x < tilePx - margin; x += step) {
                    int off = row + (xBase + x) * 4;
                    int r = buf.get(off) & 0xFF;
                    int g = buf.get(off + 1) & 0xFF;
                    int b = buf.get(off + 2) & 0xFF;
                    int l = (r * 77 + g * 150 + b * 29) >> 8;
                    sumL += l;
                    botLumHist[l]++;
                    int maxC = Math.max(r, Math.max(g, b));
                    int minC = Math.min(r, Math.min(g, b));
                    if (l >= 150 && (maxC - minC) <= 50) {
                        hiCount++;
                    }
                    samples++;
                }
            }
            if (samples <= 0) {
                lastBotMean = 0f;
                lastBotP95 = 0;
                lastBotHiRatio = 0f;
                return;
            }
            lastBotMean = (float) sumL / samples;
            lastBotHiRatio = (float) hiCount / samples;
            int target = (samples * 95 + 99) / 100;
            int cum = 0;
            int p95 = 255;
            for (int v = 0; v < 256; v++) {
                cum += botLumHist[v];
                if (cum >= target) {
                    p95 = v;
                    break;
                }
            }
            lastBotP95 = p95;
        }

        /**
         * Updates the 5x5 interior luminance fingerprint for slot {@code s} and returns the
         * mean absolute luminance difference [0..255] vs the previous sample (0 if unprimed).
         */
        private float updateAndDiffSlotFingerprint(int s, ByteBuffer buf, int xBase,
                                                   int rowStride, int tilePx, int evalH) {
            byte[] fp = slotPrevFp[s];
            boolean hadPrev = slotHasPrevFp[s];
            int totalDiff = 0;
            int idx = 0;
            for (int gy = 0; gy < 5; gy++) {
                int y = (evalH * (2 + gy * 2)) / 12;
                int row = y * rowStride;
                for (int gx = 0; gx < 5; gx++) {
                    int x = (tilePx * (2 + gx * 2)) / 12;
                    int off = row + (xBase + x) * 4;
                    int r = buf.get(off) & 0xFF;
                    int g = buf.get(off + 1) & 0xFF;
                    int b = buf.get(off + 2) & 0xFF;
                    int l = (r * 77 + g * 150 + b * 29) >> 8;
                    if (hadPrev) {
                        totalDiff += Math.abs(l - (fp[idx] & 0xFF));
                    }
                    fp[idx++] = (byte) l;
                }
            }
            return hadPrev ? (float) totalDiff / SLOT_FP_LEN : 0f;
        }

        /**
         * Strict 2D Diablo III circular skill-icon detector:
         *   1. Sharp 2D painted interior edge density (rejects smooth 3D ground / walking NPC cloaks).
         *   2. Dark circular medallion corner rim (D3 Switch icons sit inside a dark iron circular ring;
         *      bare 3D ground/NPCs spill uniform bright pixels straight into the 4 tile corners).
         */
        private static boolean hasStrictIconSignature(ByteBuffer buf, int xBase, int rowStride,
                                                      int tilePx, int evalH, int margin, int step) {
            long sumL = 0, sumL2 = 0, sumEdge = 0;
            int samples = 0, chromatic = 0, bright = 0, strongEdges = 0;
            int d = Math.max(2, step);
            int maxX = tilePx - margin - d;
            int maxY = evalH - margin - d;
            for (int y = margin; y < maxY; y += step) {
                int row = y * rowStride;
                int rowD = (y + d) * rowStride;
                for (int x = margin; x < maxX; x += step) {
                    int off = row + (xBase + x) * 4;
                    int r = buf.get(off) & 0xFF;
                    int g = buf.get(off + 1) & 0xFF;
                    int b = buf.get(off + 2) & 0xFF;
                    int l = (r * 77 + g * 150 + b * 29) >> 8;
                    sumL += l;
                    sumL2 += (long) l * l;
                    if (l >= 48) bright++;
                    int maxC = Math.max(r, Math.max(g, b));
                    int minC = Math.min(r, Math.min(g, b));
                    if (maxC - minC >= 28 && maxC >= 54) chromatic++;

                    int offR = row + (xBase + x + d) * 4;
                    int lr = ((buf.get(offR) & 0xFF) * 77
                            + (buf.get(offR + 1) & 0xFF) * 150
                            + (buf.get(offR + 2) & 0xFF) * 29) >> 8;
                    int offB = rowD + (xBase + x) * 4;
                    int lb = ((buf.get(offB) & 0xFF) * 77
                            + (buf.get(offB + 1) & 0xFF) * 150
                            + (buf.get(offB + 2) & 0xFF) * 29) >> 8;
                    int edge = Math.abs(l - lr) + Math.abs(l - lb);
                    sumEdge += edge;
                    if (edge >= 32) strongEdges++;
                    samples++;
                }
            }
            if (samples <= 0) return false;
            float mean = (float) sumL / samples;
            float variance = (float) sumL2 / samples - mean * mean;
            float stdDev = (float) Math.sqrt(Math.max(0f, variance));
            float meanEdge = (float) sumEdge / samples;

            boolean hasSharpArt = stdDev >= 22f
                    && meanEdge >= 16f
                    && strongEdges >= samples / 5
                    && ((mean >= 24f && bright >= samples / 6)
                        || (mean >= 20f && chromatic >= samples / 8));
            if (!hasSharpArt) return false;

            int cOff = Math.max(1, tilePx / 16);
            int cHiX = tilePx - 1 - cOff;
            int cHiY = evalH - 1 - cOff;
            int darkCorners = 0;
            int[] cxs = {cOff, cHiX, cOff, cHiX};
            int[] cys = {cOff, cOff, cHiY, cHiY};
            for (int k = 0; k < 4; k++) {
                int off = cys[k] * rowStride + (xBase + cxs[k]) * 4;
                int cl = ((buf.get(off) & 0xFF) * 77
                        + (buf.get(off + 1) & 0xFF) * 150
                        + (buf.get(off + 2) & 0xFF) * 29) >> 8;
                if (cl <= 96) darkCorners++;
            }
            return darkCorners >= 3 || (darkCorners >= 2 && strongEdges >= samples / 4 && chromatic >= samples / 6);
        }

        /** Looser retention check for already-confirmed equipped icons during dark cooldown sweeps. */
        /**
         * Reads the pure-white Nintendo Switch button badge (A / B / X / Y / ZL / ZR) rendered
         * by Diablo III at the bottom of every populated HUD skill tile (y = 35..59 on 64px tile).
         * Returns SLOT_SKILL_A..SLOT_SKILL_ZR, or -1 if no crisp white badge is present.
         */
        /**
         * Measures circular skill icon mean luminance and 16 clockwise radial sector averages
         * (starting at 12 o'clock) for zero-allocation live cooldown sweep tracking.
         */
        private static int classifySwitchBadge(ByteBuffer buf, int xBase, int rowStride, int tilePx) {
            // Switch D3 renders the circular skill icon up to ty~41 (v~0.943) and the pure-white button badge
            // across ty=34..53 (v=0.9368..0.9521). Bright white sparks on the circular icon rim can spill into
            // ty=34..41 on the far left/right of single-letter badges (e.g. Monk A), so we FIRST measure the
            // clean, icon-free bottom band (ty=43..55, v>=0.9445) to find the true horizontal span of the badge
            // letters, then restrict the full-height scan (ty=34..55) to that clean X window.
            int botY0 = (tilePx * 43) / 64;
            int botY1 = Math.min(tilePx - 1, (tilePx * 56) / 64);
            int fullY0 = (tilePx * 34) / 64;
            int xMin = 2;
            int xMax = tilePx - 3;

            int botBx0 = tilePx, botBx1 = -1, botWhite = 0;
            for (int y = botY0; y <= botY1; y++) {
                int row = y * rowStride;
                for (int x = xMin; x <= xMax; x++) {
                    int off = row + (xBase + x) * 4;
                    int r = buf.get(off) & 0xFF;
                    int g = buf.get(off + 1) & 0xFF;
                    int b = buf.get(off + 2) & 0xFF;
                    int maxC = Math.max(r, Math.max(g, b));
                    int minC = Math.min(r, Math.min(g, b));
                    int l = (r * 77 + g * 150 + b * 29) >> 8;
                    if (l >= 165 && (maxC - minC) <= 58) {
                        botWhite++;
                        if (x < botBx0) botBx0 = x;
                        if (x > botBx1) botBx1 = x;
                    }
                }
            }
            if (botWhite < 10 || botBx1 < botBx0) return -1;
            int botBw = botBx1 - botBx0 + 1;

            // 1. Wide 2-letter shoulder trigger badges (ZR / ZL):
            //    On 64px tile (u-width 0.0250), ZR/ZL span ~40px in the clean bottom band, while A/B/X <= 22px and Y <= 10px.
            int twoLetterThresh = (tilePx * 28) / 64;
            if (botBw >= twoLetterThresh) {
                // Full-height scan inside [botBx0..botBx1] to classify right letter R vs L
                int by0 = tilePx, by1 = -1;
                for (int y = fullY0; y <= botY1; y++) {
                    int row = y * rowStride;
                    for (int x = botBx0; x <= botBx1; x++) {
                        int off = row + (xBase + x) * 4;
                        int r = buf.get(off) & 0xFF;
                        int g = buf.get(off + 1) & 0xFF;
                        int b = buf.get(off + 2) & 0xFF;
                        int maxC = Math.max(r, Math.max(g, b));
                        int minC = Math.min(r, Math.min(g, b));
                        int l = (r * 77 + g * 150 + b * 29) >> 8;
                        if (l >= 165 && (maxC - minC) <= 58) {
                            if (y < by0) by0 = y;
                            if (y > by1) by1 = y;
                        }
                    }
                }
                if (by1 <= by0) return SLOT_SKILL_ZR;
                int bh = by1 - by0 + 1;
                // Inspect upper-right quadrant of the right letter (R has bright upper bowl; L is empty there)
                int rx0 = botBx0 + (botBw * 56) / 100;
                int rxMid = rx0 + ((botBx1 - rx0 + 1) * 45) / 100;
                int ryBot = by0 + (bh * 62) / 100;
                int urHits = 0, urTotal = 0;
                for (int y = by0; y <= ryBot; y++) {
                    int row = y * rowStride;
                    for (int x = rxMid; x <= botBx1; x++) {
                        int off = row + (xBase + x) * 4;
                        int r = buf.get(off) & 0xFF;
                        int g = buf.get(off + 1) & 0xFF;
                        int b = buf.get(off + 2) & 0xFF;
                        int maxC = Math.max(r, Math.max(g, b));
                        int minC = Math.min(r, Math.min(g, b));
                        int l = (r * 77 + g * 150 + b * 29) >> 8;
                        if (l >= 165 && (maxC - minC) <= 58) urHits++;
                        urTotal++;
                    }
                }
                float urRatio = urTotal > 0 ? (float) urHits / urTotal : 0f;
                return urRatio >= 0.18f ? SLOT_SKILL_ZR : SLOT_SKILL_ZL;
            }

            // 2. Single-letter face button badges (A / B / X / Y):
            //    Strong structural check for Y first: its bottom half (ty=45..55) is a single narrow centered stem (<= 11px),
            //    whereas A, B, and X are full width (~17..22px) at the bottom.
            int stemY0 = (tilePx * 46) / 64;
            int sBx0 = tilePx, sBx1 = -1, sWhite = 0;
            for (int y = stemY0; y <= botY1; y++) {
                int row = y * rowStride;
                for (int x = Math.max(xMin, botBx0 - 2); x <= Math.min(xMax, botBx1 + 2); x++) {
                    int off = row + (xBase + x) * 4;
                    int r = buf.get(off) & 0xFF;
                    int g = buf.get(off + 1) & 0xFF;
                    int b = buf.get(off + 2) & 0xFF;
                    int maxC = Math.max(r, Math.max(g, b));
                    int minC = Math.min(r, Math.min(g, b));
                    int l = (r * 77 + g * 150 + b * 29) >> 8;
                    if (l >= 165 && (maxC - minC) <= 58) {
                        sWhite++;
                        if (x < sBx0) sBx0 = x;
                        if (x > sBx1) sBx1 = x;
                    }
                }
            }
            if (sWhite >= 6 && sBx1 >= sBx0 && (sBx1 - sBx0 + 1) <= (tilePx * 11) / 64) {
                return SLOT_SKILL_Y;
            }

            // Restrict full-height single-letter scan tightly to [botBx0 - 2 .. botBx1 + 2] (excludes all side icon glints!)
            int winX0 = Math.max(xMin, botBx0 - 2);
            int winX1 = Math.min(xMax, botBx1 + 2);
            int bx0 = tilePx, bx1 = -1, by0 = tilePx, by1 = -1, whitePx = 0;
            for (int y = fullY0; y <= botY1; y++) {
                int row = y * rowStride;
                for (int x = winX0; x <= winX1; x++) {
                    int off = row + (xBase + x) * 4;
                    int r = buf.get(off) & 0xFF;
                    int g = buf.get(off + 1) & 0xFF;
                    int b = buf.get(off + 2) & 0xFF;
                    int maxC = Math.max(r, Math.max(g, b));
                    int minC = Math.min(r, Math.min(g, b));
                    int l = (r * 77 + g * 150 + b * 29) >> 8;
                    if (l >= 165 && (maxC - minC) <= 58) {
                        whitePx++;
                        if (x < bx0) bx0 = x;
                        if (x > bx1) bx1 = x;
                        if (y < by0) by0 = y;
                        if (y > by1) by1 = y;
                    }
                }
            }
            if (whitePx < 16 || bx1 <= bx0 || by1 <= by0) return -1;
            int bw = bx1 - bx0 + 1;
            int bh = by1 - by0 + 1;
            if (bh < 6) return -1;

            int[] hits = new int[9];
            int[] tot = new int[9];
            for (int y = by0; y <= by1; y++) {
                int ry = Math.min(2, ((y - by0) * 3) / bh);
                int row = y * rowStride;
                for (int x = bx0; x <= bx1; x++) {
                    int rx = Math.min(2, ((x - bx0) * 3) / bw);
                    int idx = ry * 3 + rx;
                    tot[idx]++;
                    int off = row + (xBase + x) * 4;
                    int r = buf.get(off) & 0xFF;
                    int g = buf.get(off + 1) & 0xFF;
                    int b = buf.get(off + 2) & 0xFF;
                    int maxC = Math.max(r, Math.max(g, b));
                    int minC = Math.min(r, Math.min(g, b));
                    int l = (r * 77 + g * 150 + b * 29) >> 8;
                    if (l >= 165 && (maxC - minC) <= 58) hits[idx]++;
                }
            }
            float tL = tot[0] > 0 ? (float) hits[0] / tot[0] : 0f;
            float tC = tot[1] > 0 ? (float) hits[1] / tot[1] : 0f;
            float tR = tot[2] > 0 ? (float) hits[2] / tot[2] : 0f;
            float mL = tot[3] > 0 ? (float) hits[3] / tot[3] : 0f;
            float mC = tot[4] > 0 ? (float) hits[4] / tot[4] : 0f;
            float mR = tot[5] > 0 ? (float) hits[5] / tot[5] : 0f;
            float bL = tot[6] > 0 ? (float) hits[6] / tot[6] : 0f;
            float bC = tot[7] > 0 ? (float) hits[7] / tot[7] : 0f;
            float bR = tot[8] > 0 ? (float) hits[8] / tot[8] : 0f;

            if (bC >= 0.45f && bL <= 0.14f && bR <= 0.14f) return SLOT_SKILL_Y;

            float sY = 1.6f * bC - 1.4f * (bL + bR) + 0.8f * mC + 0.5f * (tL + tR) - 0.4f * tC;
            float sA = 1.2f * (bL + bR) - 1.5f * bC + 1.1f * tC - 0.6f * (tL + tR) + 0.5f * (mL + mR);
            float sX = 1.0f * (tL + tR + bL + bR + mC) - 1.3f * (tC + bC);
            float sB = 1.2f * (tL + mL + bL) + 1.6f * bC + 1.0f * tC + 0.6f * mR - 1.0f * (bC < 0.18f ? 1f : 0f) - 0.8f * (tL < 0.20f ? 1f : 0f);

            int best = SLOT_SKILL_A;
            float bestS = sA;
            if (sY > bestS) { bestS = sY; best = SLOT_SKILL_Y; }
            if (sX > bestS) { bestS = sX; best = SLOT_SKILL_X; }
            if (sB > bestS) { bestS = sB; best = SLOT_SKILL_B; }
            return best;
        }

        private static boolean hasLooseIconTexture(ByteBuffer buf, int xBase, int rowStride,
                                                   int tilePx, int evalH, int margin, int step) {
            long sumL = 0, sumL2 = 0, sumEdge = 0;
            int samples = 0, chromatic = 0, bright = 0;
            int d = Math.max(2, step);
            int maxX = tilePx - margin - d;
            int maxY = evalH - margin - d;
            for (int y = margin; y < maxY; y += step) {
                int row = y * rowStride;
                int rowD = (y + d) * rowStride;
                for (int x = margin; x < maxX; x += step) {
                    int off = row + (xBase + x) * 4;
                    int r = buf.get(off) & 0xFF;
                    int g = buf.get(off + 1) & 0xFF;
                    int b = buf.get(off + 2) & 0xFF;
                    int l = (r * 77 + g * 150 + b * 29) >> 8;
                    sumL += l;
                    sumL2 += (long) l * l;
                    if (l >= 40) bright++;
                    int maxC = Math.max(r, Math.max(g, b));
                    int minC = Math.min(r, Math.min(g, b));
                    if (maxC - minC >= 24 && maxC >= 48) chromatic++;
                    int offR = row + (xBase + x + d) * 4;
                    int lr = ((buf.get(offR) & 0xFF) * 77
                            + (buf.get(offR + 1) & 0xFF) * 150
                            + (buf.get(offR + 2) & 0xFF) * 29) >> 8;
                    int offB = rowD + (xBase + x) * 4;
                    int lb = ((buf.get(offB) & 0xFF) * 77
                            + (buf.get(offB + 1) & 0xFF) * 150
                            + (buf.get(offB + 2) & 0xFF) * 29) >> 8;
                    sumEdge += Math.abs(l - lr) + Math.abs(l - lb);
                    samples++;
                }
            }
            if (samples <= 0) return false;
            float mean = (float) sumL / samples;
            float variance = (float) sumL2 / samples - mean * mean;
            float stdDev = (float) Math.sqrt(Math.max(0f, variance));
            float meanEdge = (float) sumEdge / samples;
            return meanEdge >= 12f
                    && ((mean >= 20f && stdDev >= 16f && bright >= samples / 8)
                        || (mean >= 18f && stdDev >= 13f && chromatic >= samples / 10));
        }

        /** Matches Switch D3's vivid crimson health bar (avg RGB ~164,11,10) & potion liquid. */
        private static float measureCrimsonRatio(ByteBuffer buf, int xBase, int rowStride,
                                                 int tilePx, int margin, int step) {
            int hits = 0, samples = 0;
            for (int y = margin; y < tilePx - margin; y += step) {
                int row = y * rowStride;
                for (int x = margin; x < tilePx - margin; x += step) {
                    int off = row + (xBase + x) * 4;
                    int r = buf.get(off) & 0xFF;
                    int g = buf.get(off + 1) & 0xFF;
                    int b = buf.get(off + 2) & 0xFF;
                    if (r > 110 && (r - g) > 70 && (r - b) > 70) {
                        hits++;
                    }
                    samples++;
                }
            }
            return samples > 0 ? (float) hits / samples : 0f;
        }

        private static float measureChromaRatio(ByteBuffer buf, int xBase, int rowStride,
                                                int tilePx, int margin, int step) {
            int hits = 0, samples = 0;
            for (int y = margin; y < tilePx - margin; y += step) {
                int row = y * rowStride;
                for (int x = margin; x < tilePx - margin; x += step) {
                    int off = row + (xBase + x) * 4;
                    int r = buf.get(off) & 0xFF;
                    int g = buf.get(off + 1) & 0xFF;
                    int b = buf.get(off + 2) & 0xFF;
                    int maxC = Math.max(r, Math.max(g, b));
                    int minC = Math.min(r, Math.min(g, b));
                    if (maxC >= 60 && maxC - minC >= 30) {
                        hits++;
                    }
                    samples++;
                }
            }
            return samples > 0 ? (float) hits / samples : 0f;
        }
    }
}
