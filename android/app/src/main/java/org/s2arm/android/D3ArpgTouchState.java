package org.s2arm.android;

import org.json.JSONObject;

import java.util.Arrays;
import java.util.Locale;

/**
 * Diablo III native-style ARPG multi-touch state machine, ported from D2RMobile's
 * dm_touch_controls.c and matched to Switch Diablo III Eternal Collection Npad mappings.
 *
 * Verified Switch Diablo III controls:
 *   - 6 Active Skills : A (Lv1 Primary), ZR (Lv2), X (Lv4), Y (Lv9), B (Lv14), ZL (Lv19)
 *   - Health Potion   : R
 *   - Target Lock     : L
 *   - Character Menu  : PLUS (+)   (Inventory / Skills / Paragon / Quests)
 *   - Pause Menu      : MINUS (-)
 *   - D-Pad           : Right=Town Portal, Down=Map, Up=Quick Equip, Left=Season Journey
 *   - Right Stick     : Evade / Roll
 *
 * S2Arm Npad button bitmap (matches TouchPad.java / GamepadState.java):
 *   0=A, 1=B, 2=X, 3=Y, 4=LS, 5=RS, 6=L, 7=R, 8=ZL, 9=ZR, 10=PLUS, 11=MINUS,
 *   12=DPAD_LEFT, 13=DPAD_UP, 14=DPAD_RIGHT, 15=DPAD_DOWN.
 * Sticks: int32 in [-32767, +32767], Y positive UP.
 */
public final class D3ArpgTouchState {
    // S2Arm Switch Npad button bits
    public static final int BIT_A = 0;
    public static final int BIT_B = 1;
    public static final int BIT_X = 2;
    public static final int BIT_Y = 3;
    public static final int BIT_LS = 4;
    public static final int BIT_RS = 5;
    public static final int BIT_L = 6;
    public static final int BIT_R = 7;
    public static final int BIT_ZL = 8;
    public static final int BIT_ZR = 9;
    public static final int BIT_PLUS = 10;
    public static final int BIT_MINUS = 11;
    public static final int BIT_DPAD_LEFT = 12;
    public static final int BIT_DPAD_UP = 13;
    public static final int BIT_DPAD_RIGHT = 14;
    public static final int BIT_DPAD_DOWN = 15;

    public static final int STICK_MAX = 32767;
    public static final int MAX_TOUCH = 16;

    // Operating modes
    public static final int MODE_AUTO = 0;
    public static final int MODE_COMBAT = 1;
    public static final int MODE_MENU = 2;

    // Button visual / functional roles
    public static final int ROLE_PRIMARY = 0;     // Large dark-gold main attack (A)
    public static final int ROLE_SKILL = 1;       // Arc skill slot with live game icon (ZR/X/Y/B/ZL)
    public static final int ROLE_POTION = 2;      // Potion slot (R) with live icon
    public static final int ROLE_EVADE = 3;       // Dedicated roll/evade button (RX/RY pulse)
    public static final int ROLE_UTILITY = 4;     // Subtle top/edge utility key (+, -, TP, Map, Lock)
    public static final int ROLE_MODE_TOGGLE = 5; // Local Combat <-> Menu quick toggle
    public static final int ROLE_MENU_FACE = 6;   // Menu face buttons (Switch diamond: Right A / Bottom B / Top X / Left Y)
    public static final int ROLE_MENU_TAB = 7;    // Menu wide capsule shoulder buttons (L/R/ZL/ZR)
    public static final int ROLE_MENU_DPAD = 8;   // Menu 4-way D-Pad button
    public static final int ROLE_LAYOUT_EDIT = 9; // Local one-tap visual layout editor trigger

    // Target indices
    public static final int TARGET_NONE = -1;
    public static final int TARGET_JOYSTICK = -2;
    public static final int TARGET_EDGE_GUARD = -3;
    public static final int TARGET_SWIPE_EVADE = -4;

    // Visual layout editor target identifiers
    public static final int EDIT_TARGET_NONE = -1;
    public static final int EDIT_TARGET_JOYSTICK = -10;
    public static final float MIN_USER_SCALE = 0.75f;
    public static final float MAX_USER_SCALE = 1.40f;
    public static final float EDIT_GRID_MINOR_DP = 8.0f;
    public static final float EDIT_GRID_MAJOR_DP = 32.0f;
    private static final float EDIT_EDGE_MARGIN_DP = 6.0f;

    // Timing & gesture constants (ported & tuned from dm_touch_controls.h)
    private static final float JOY_TRAVEL_DP = 60.0f;
    private static final float JOY_DEADZONE_DP = 6.0f;          // 10% deadzone (combat full-speed run)
    private static final float MENU_JOY_DEADZONE_RATIO = 0.12f; // 12% deadzone (menu smooth linear radial wheel)
    private static final float JOY_RESUME_RADIUS_K = 1.5f;
    private static final long JOY_RESUME_NS = 350_000_000L;     // 350ms cancel-resume
    private static final float SWIPE_EVADE_DP = 18.0f;          // Right-half swipe threshold
    private static final float EVADE_DRAG_DEAD_DP = 8.0f;       // Evade button directional drag deadzone
    private static final long EVADE_PULSE_NS = 140_000_000L;    // 140ms right-stick roll pulse
    private static final long MIN_TAP_PULSE_NS = 55_000_000L;   // Short-tap anti-drop >= 55ms

    // Live hot-tunable gesture parameters (updated via D3TuningConfig with zero restart)
    private float joyTravelDp = JOY_TRAVEL_DP;
    private float joyDeadzoneDp = JOY_DEADZONE_DP;
    private boolean joyInstantRun = true;
    private float menuJoyDeadzoneRatio = MENU_JOY_DEADZONE_RATIO;
    private float evadeSwipeDp = SWIPE_EVADE_DP;
    private long evadePulseNs = EVADE_PULSE_NS;
    private long minTapPulseNs = MIN_TAP_PULSE_NS;
    private static final int MIN_TAP_POLLS = 0;                 // And >= 4 HID polls
    private static final long EVADE_FEEDBACK_NS = 200_000_000L;

    public static final class Button {
        public final int id;
        public final int role;
        public final int npadBit;     // -1 if local-only (EVADE, MODE_TOGGLE, LAYOUT_EDIT)
        public final int iconSlot;    // 0..6 for live HUD icon, -1 otherwise
        public final String key;      // Stable JSON persistence key
        public final String displayName; // Human-readable name for the visual layout editor
        public final String label;
        public final String subLabel; // Optional secondary caption (e.g. "确认" under "A", "锁定" under "L")
        public float defaultX, defaultY, defaultR, defaultHalfW, defaultHalfH;
        public float x, y, r;         // Effective center and radius in dp (circular: halfW == halfH == r)
        public float halfW, halfH;    // Effective half-extents in dp for wide capsule buttons
        public float userScale = 1.0f;
        public boolean enabled;
        public boolean pressed;

        Button(int id, int role, int npadBit, int iconSlot, String key, String displayName, String label) {
            this(id, role, npadBit, iconSlot, key, displayName, label, null);
        }

        Button(int id, int role, int npadBit, int iconSlot, String key, String displayName, String label, String subLabel) {
            this.id = id;
            this.role = role;
            this.npadBit = npadBit;
            this.iconSlot = iconSlot;
            this.key = key;
            this.displayName = displayName;
            this.label = label;
            this.subLabel = subLabel;
        }
    }

    private static final class ItemOverride {
        float dx;
        float dy;
        float scale = 1.0f;

        void reset() {
            dx = 0f;
            dy = 0f;
            scale = 1.0f;
        }
    }

    private static final class Finger {
        boolean active;
        int target = TARGET_NONE;
        float x, y;
        float startX, startY;
        long startNs;
        boolean swipeFired;
        boolean cancelled;
    }

    // Combat layout buttons (12: 6 skills + Potion R + Evade + 2 top-right + 2 bottom-bar utilities)
    public static final int COMBAT_BTN_COUNT = 14;
    // Menu layout buttons (13: A/B/X/Y + L/R/ZL/ZR + 4 D-Pad + top-right Pause -)
    public static final int MENU_BTN_COUNT = 13;

    private final Button[] combatButtons = new Button[COMBAT_BTN_COUNT];
    private final Button[] menuButtons = new Button[MENU_BTN_COUNT];
    private final ItemOverride[] combatOverrides = new ItemOverride[COMBAT_BTN_COUNT];
    private final ItemOverride[] menuOverrides = new ItemOverride[MENU_BTN_COUNT];
    private final ItemOverride joyOverride = new ItemOverride();
    private final Finger[] fingers = new Finger[MAX_TOUCH];

    // Magnetic-grid drag session snapshot (prevents incremental rounding stall)
    private boolean editDragActive;
    private boolean editDragCombatMode;
    private boolean editDragGroupMode;
    private int editDragTarget = EDIT_TARGET_NONE;
    private float editDragStartAnchorX, editDragStartAnchorY;
    private float editDragStartJoyX, editDragStartJoyY;
    private final float[] editDragStartBtnX = new float[Math.max(COMBAT_BTN_COUNT, MENU_BTN_COUNT)];
    private final float[] editDragStartBtnY = new float[Math.max(COMBAT_BTN_COUNT, MENU_BTN_COUNT)];

    // Layout dimensions in dp
    private float widthDp = 800f;
    private float heightDp = 450f;
    private float safeLeftDp, safeTopDp, safeRightDp, safeBottomDp;
    private boolean tablet;
    private float visualScale = 1.0f;
    private float inputScale = 1.0f;

    // Mode state (cold start begins in Menu mode, matching HudPresenceDetector.combatHudActive = false)
    private int modeSetting = MODE_AUTO;
    private boolean autoCombatActive = false;
    private boolean editRequested;

    // Floating joystick state (shared by combat mode and menu left-half empty zone)
    private float defaultJoyRestX, defaultJoyRestY, defaultJoyRadius;
    private float joyRestX, joyRestY, joyRadius;
    private float joyZoneRight, joyZoneTop, joyMinX, joyMinY, joyMaxY, edgeBottomGuard;
    private float menuJoyZoneRight, menuJoyZoneTop;
    private int joySlot = TARGET_NONE;
    private float joyOriginX, joyOriginY;   // Drawn center (clamped inside screen)
    private float joyTouchX, joyTouchY;     // Actual touchdown point (used for axis math)
    private long joyLostNs;
    private float joyLostX, joyLostY, joyLostOx, joyLostOy, joyLostTx, joyLostTy;

    // Last facing direction (unit vector, Y positive UP) for tap-to-evade
    private float lastMoveUx = 1f, lastMoveUy = 0f;

    // Right-stick evade pulse state
    private long evadeUntilNs;
    private int evadeRx, evadeRy;
    private long evadeFxStartNs;
    private float evadeFxX, evadeFxY, evadeFxUx, evadeFxUy;

    // Short-tap anti-drop latch (per Npad bit)
    private final long[] pulseUntilNs = new long[16];
    private final int[] pulseReadsLeft = new int[16];

    // Live output state
    private int outButtons;
    private int outLx, outLy, outRx, outRy;
    private boolean layoutDirty = true;

    public D3ArpgTouchState() {
        for (int i = 0; i < MAX_TOUCH; i++) fingers[i] = new Finger();
        for (int i = 0; i < COMBAT_BTN_COUNT; i++) combatOverrides[i] = new ItemOverride();
        for (int i = 0; i < MENU_BTN_COUNT; i++) menuOverrides[i] = new ItemOverride();

        // Combat buttons (D2RMobile compact skill arc + minimalist top-right & bottom-center-right utilities)
        combatButtons[0]  = new Button(0,  ROLE_PRIMARY, BIT_A,          D3HudProfile.SLOT_SKILL_A,  "A",        "主攻 A",  "A");
        combatButtons[1]  = new Button(1,  ROLE_SKILL,   BIT_ZR,         D3HudProfile.SLOT_SKILL_ZR, "ZR",       "技能 ZR", "ZR");
        combatButtons[2]  = new Button(2,  ROLE_SKILL,   BIT_Y,          D3HudProfile.SLOT_SKILL_Y,  "Y",        "技能 Y",  "Y");
        combatButtons[3]  = new Button(3,  ROLE_SKILL,   BIT_X,          D3HudProfile.SLOT_SKILL_X,  "X",        "技能 X",  "X");
        combatButtons[4]  = new Button(4,  ROLE_SKILL,   BIT_B,          D3HudProfile.SLOT_SKILL_B,  "B",        "技能 B",  "B");
        combatButtons[5]  = new Button(5,  ROLE_SKILL,   BIT_ZL,         D3HudProfile.SLOT_SKILL_ZL, "ZL",       "技能 ZL", "ZL");
        combatButtons[6]  = new Button(6,  ROLE_POTION,  BIT_R,          D3HudProfile.SLOT_POTION_R, "POTION_R", "血瓶 R",  "R");
        combatButtons[7]  = new Button(7,  ROLE_EVADE,   -1,             -1,                         "EVADE",    "闪避",    "闪避");
        combatButtons[8]  = new Button(8,  ROLE_UTILITY, BIT_PLUS,       -1,                         "PLUS",     "背包+",   "背包");
        combatButtons[9]  = new Button(9,  ROLE_UTILITY, BIT_MINUS,      -1,                         "MINUS",    "菜单-",   "菜单");
        combatButtons[10] = new Button(10, ROLE_UTILITY, BIT_DPAD_RIGHT, -1,                         "TP",       "回城",    "回城");
        combatButtons[11] = new Button(11, ROLE_UTILITY, BIT_DPAD_DOWN,  -1,                         "MAP",      "地图",    "地图");
        combatButtons[12] = new Button(12, ROLE_UTILITY, BIT_DPAD_UP,    -1,                         "EQUIP_UP", "快装 ▲",  "快装");
        combatButtons[13] = new Button(13, ROLE_UTILITY, BIT_L,          -1,                         "LOCK_L",   "锁定 L",  "L", "锁定");

        // Menu navigation buttons (Nintendo Switch face diamond + top-aligned shoulder tabs + D-Pad + Menu -)
        menuButtons[0]  = new Button(0,  ROLE_MENU_FACE, BIT_A,          -1, "A",          "菜单 A",   "A", "确认");
        menuButtons[1]  = new Button(1,  ROLE_MENU_FACE, BIT_B,          -1, "B",          "菜单 B",   "B", "退出");
        menuButtons[2]  = new Button(2,  ROLE_MENU_FACE, BIT_X,          -1, "X",          "菜单 X",   "X");
        menuButtons[3]  = new Button(3,  ROLE_MENU_FACE, BIT_Y,          -1, "Y",          "菜单 Y",   "Y");
        menuButtons[4]  = new Button(4,  ROLE_MENU_TAB,  BIT_L,          -1, "L",          "翻页 L",   "◀ L");
        menuButtons[5]  = new Button(5,  ROLE_MENU_TAB,  BIT_R,          -1, "R",          "翻页 R",   "R ▶");
        menuButtons[6]  = new Button(6,  ROLE_MENU_TAB,  BIT_ZL,         -1, "ZL",         "肩键 ZL",  "ZL");
        menuButtons[7]  = new Button(7,  ROLE_MENU_TAB,  BIT_ZR,         -1, "ZR",         "肩键 ZR",  "ZR");
        menuButtons[8]  = new Button(8,  ROLE_MENU_DPAD, BIT_DPAD_UP,    -1, "DPAD_UP",    "十字键 ▲", "▲");
        menuButtons[9]  = new Button(9,  ROLE_MENU_DPAD, BIT_DPAD_DOWN,  -1, "DPAD_DOWN",  "十字键 ▼", "▼");
        menuButtons[10] = new Button(10, ROLE_MENU_DPAD, BIT_DPAD_LEFT,  -1, "DPAD_LEFT",  "十字键 ◀", "◀");
        menuButtons[11] = new Button(11, ROLE_MENU_DPAD, BIT_DPAD_RIGHT, -1, "DPAD_RIGHT", "十字键 ▶", "▶");
        menuButtons[12] = new Button(12, ROLE_UTILITY,   BIT_MINUS,      -1, "MINUS",      "菜单-",    "菜单");

        rebuildLayout();
    }

    public static float computeVisualScale(float widthDp, float heightDp, boolean tablet) {
        float fit = Math.min(widthDp / 667.0f, heightDp / 375.0f);
        if (!Float.isFinite(fit) || fit <= 0f) return 1.0f;
        return tablet ? Math.min(1.15f, Math.max(1.0f, fit)) : Math.min(1.0f, fit);
    }

    public void resize(float widthDp, float heightDp,
                       float safeLeftDp, float safeTopDp, float safeRightDp, float safeBottomDp,
                       boolean tablet) {
        if (!Float.isFinite(widthDp) || !Float.isFinite(heightDp) || widthDp <= 0f || heightDp <= 0f) return;
        this.widthDp = widthDp;
        this.heightDp = heightDp;
        this.safeLeftDp = Math.max(0f, safeLeftDp);
        this.safeTopDp = Math.max(0f, safeTopDp);
        this.safeRightDp = Math.max(0f, safeRightDp);
        this.safeBottomDp = Math.max(0f, safeBottomDp);
        this.tablet = tablet;
        cancelAll();
        rebuildLayout();
    }

    private void rebuildLayout() {
        float fit = Math.min(widthDp / 667.0f, heightDp / 375.0f);
        if (!Float.isFinite(fit) || fit <= 0f) fit = 1.0f;
        visualScale = computeVisualScale(widthDp, heightDp, tablet);
        inputScale = Math.min(1.0f, fit); // Physical thumb travel stays constant on tablets

        float k = visualScale;
        float utilR = 17f * k;
        float topY = Math.max(safeTopDp + 17f * k, 18.5f * k);

        // --- Combat ARPG right-thumb 6-skill arc (strictly matched to D2RMobile compact quarter-arc) ---
        // Natural thumb anchor (~87% W, ~80% H on Y700 tablet) so the entire cluster stays below screen
        // midline and every skill + potion + evade sits within effortless one-thumb sweep.
        float padRight;
        float padBottom;
        if (tablet) {
            float extraTabletX = Math.min(34f, Math.max(0f, (widthDp - 840f) * 0.06f));
            float extraTabletY = Math.min(24f, Math.max(0f, (heightDp - 520f) * 0.07f));
            padRight = 116f * k + extraTabletX;
            padBottom = 104f * k + extraTabletY;
        } else {
            padRight = 86f * k;
            padBottom = 74f * k;
        }
        float mainX = widthDp - safeRightDp - padRight;
        float mainY = heightDp - padBottom - Math.max(12f * k, safeBottomDp);
        float minMainY = topY + 194f * k;
        if (mainY < minMainY) mainY = minMainY;

        setDefaultBtn(combatButtons[0], mainX, mainY, 40f * k, true);                          // A  (Lv1 Primary, 80k)
        setDefaultBtn(combatButtons[1], mainX - 96f * k, mainY + 18f * k, 26f * k, true);      // ZR (Lv2 Secondary, inner lower-left)
        setDefaultBtn(combatButtons[2], mainX - 84f * k, mainY - 50f * k, 26f * k, true);      // X  (Lv4, inner mid-left)
        setDefaultBtn(combatButtons[3], mainX - 34f * k, mainY - 92f * k, 26f * k, true);      // Y  (Lv9, inner upper-left)
        setDefaultBtn(combatButtons[4], mainX + 34f * k, mainY - 92f * k, 26f * k, true);      // B  (Lv14, inner top-right)
        setDefaultBtn(combatButtons[5], mainX + 34f * k, mainY - 152f * k, 26f * k, true);     // ZL (Lv19, compact above B, below midline)
        setDefaultBtn(combatButtons[6], mainX - 146f * k, mainY - 42f * k, 24f * k, true);     // R  (Health Potion, outer X)
        setDefaultBtn(combatButtons[7], mainX - 156f * k, mainY + 24f * k, 25f * k, true);     // Evade / Roll (outer ZR)

        // Minimalist combat utilities (leaves entire top-right corner 100% clear for the top-right minimap):
        //   - Top-left: Pause (-) button
        //   - Right-edge vertical center: Bag (+) button (snug to right edge near right skill cluster)
        //   - Bottom center-right: Map (under Evade), Town Portal (under ZR)
        // Keep edge utilities strictly clear of OriginOS 40px (~22dp) side/bottom system gesture bars
        float edgeGuardX = tablet ? 28f : 12f;
        float leftEdge = Math.max(safeLeftDp, edgeGuardX) + 22f * k;
        float rightEdge = widthDp - Math.max(safeRightDp, edgeGuardX) - 22f * k;
        float rightMidY = heightDp * 0.48f;
        float zlClearDx = rightEdge - combatButtons[5].defaultX;
        float minDiag = combatButtons[5].defaultR + utilR + 8f * k;
        if (zlClearDx < minDiag) {
            float maxYAboveZl = combatButtons[5].defaultY - minDiag;
            rightMidY = Math.min(rightMidY, Math.max(topY + utilR + 12f * k, maxYAboveZl));
        }
        setDefaultBtn(combatButtons[9],  leftEdge, topY, utilR, true);                         // MINUS (Pause -, top-left)
        setDefaultBtn(combatButtons[8],  rightEdge, rightMidY, utilR, true);                   // PLUS  (Inventory / Skills +, right-edge mid)
        setDefaultBtn(combatButtons[13], leftEdge, topY + utilR * 2.55f, utilR, true);         // L     (Target Lock, below Pause -)

        // Bottom-right snug under Evade and ZR for effortless right-thumb dip (Quick Equip + Map + Town Portal grouped)
        float botUtilY = heightDp - Math.max(44f * k, safeBottomDp + 40f * k);
        float minBotUtilY = Math.max(
                combatButtons[7].defaultY + combatButtons[7].defaultR + utilR + 6f * k,
                combatButtons[1].defaultY + combatButtons[1].defaultR + utilR + 6f * k);
        if (botUtilY < minBotUtilY) {
            botUtilY = Math.min(heightDp - utilR - 25f * k, minBotUtilY);
        }
        float utilPitchX = Math.max(44f * k, combatButtons[1].defaultX - combatButtons[7].defaultX);
        setDefaultBtn(combatButtons[12], combatButtons[7].defaultX - utilPitchX * 0.85f, botUtilY, utilR, true); // DPAD_UP (Quick Equip / New Skill)
        setDefaultBtn(combatButtons[11], combatButtons[7].defaultX, botUtilY, utilR, true);                      // MAP (D-Pad Down, under Evade)
        setDefaultBtn(combatButtons[10], combatButtons[1].defaultX, botUtilY, utilR, true);                      // TP  (Town Portal, under ZR)

        // --- Dynamic Floating Left Joystick (symmetric elevation on tablets, above native HUD) ---
        defaultJoyRadius = 60f * k;
        defaultJoyRestX = Math.max((tablet ? 116f : 90f) * k, safeLeftDp + 64f * k) + (tablet ? 28f : 26f) * k;
        defaultJoyRestY = heightDp - (tablet ? 148f : 108f) * k - Math.max(0f, safeBottomDp * 0.5f);
        joyZoneRight = widthDp * 0.46f;
        joyZoneTop = Math.max(heightDp * 0.24f, topY + utilR * 3.8f);
        menuJoyZoneRight = widthDp * 0.42f;
        edgeBottomGuard = tablet ? Math.max(14f * k, safeBottomDp) : 0f;

        // --- Menu Navigation Mode Layout (keeps exact Combat skill arc for A/B/X/Y: zero sudden button jump) ---
        // A / B / X / Y stay locked to their exact combat coordinates and sizes so opening Map/Inventory/Vendor
        // never shifts muscle memory under the right thumb.
        setDefaultBtn(menuButtons[0], combatButtons[0].defaultX, combatButtons[0].defaultY, combatButtons[0].defaultR, true); // A (Confirm, same as Combat A)
        setDefaultBtn(menuButtons[1], combatButtons[4].defaultX, combatButtons[4].defaultY, combatButtons[4].defaultR, true); // B (Exit, same as Combat B)
        setDefaultBtn(menuButtons[2], combatButtons[3].defaultX, combatButtons[3].defaultY, combatButtons[3].defaultR, true); // X (same as Combat X)
        setDefaultBtn(menuButtons[3], combatButtons[2].defaultX, combatButtons[2].defaultY, combatButtons[2].defaultR, true); // Y (same as Combat Y)

        // Full Switch menu coverage (Skills / Runes / Inventory / Paragon / Map):
        //   - L / ZL on left edge, R / ZR on right edge (inset clear of OriginOS 40px edge gesture bars)
        //   - Compact 4-way D-Pad in lower-left for crisp slot-by-slot Skill/Rune/Item selection
        //     (floating left stick remains active anywhere in open left-mid area for 360-deg radial wheels)
        float tabHalfW = 34f * k;
        float tabHalfH = 17f * k;
        float upperFaceTop = Math.min(
                combatButtons[3].defaultY - combatButtons[3].defaultR,
                combatButtons[4].defaultY - combatButtons[4].defaultR);
        float tabY = Math.max(topY + utilR + tabHalfH + 10f * k,
                upperFaceTop - 58f * k - tabHalfH);
        float tabY2 = tabY + tabHalfH * 2.45f;
        float tabEdgeInset = tabHalfW + Math.max(12f * k, edgeGuardX);
        float tabLeftX = Math.max(safeLeftDp, 0f) + tabEdgeInset;
        float tabRightX = widthDp - Math.max(safeRightDp, 0f) - tabEdgeInset;
        setDefaultCapsuleBtn(menuButtons[4], tabLeftX,  tabY,  tabHalfW, tabHalfH, true);      // ◀ L  (Page Prev)
        setDefaultCapsuleBtn(menuButtons[5], tabRightX, tabY,  tabHalfW, tabHalfH, true);      // R ▶  (Page Next)
        setDefaultCapsuleBtn(menuButtons[6], tabLeftX,  tabY2, tabHalfW, tabHalfH, false);     // ZL   (Hidden in bag/menu)
        setDefaultCapsuleBtn(menuButtons[7], tabRightX, tabY2, tabHalfW, tabHalfH, false);     // ZR   (Hidden in bag/menu)
        menuJoyZoneRight = widthDp * 0.46f;
        menuJoyZoneTop = topY + utilR + 8f * k;

        // Compact 4-way D-Pad in lower-left for exact Skill / Rune / Inventory stepping
        float dpadOff = 40f * k;
        float dpadR = 21f * k;
        float dpadCx = Math.max(safeLeftDp, edgeGuardX) + dpadOff + dpadR + 12f * k;
        float dpadCy = heightDp - Math.max(safeBottomDp, 18f * k) - dpadOff - dpadR - 8f * k;
        setDefaultBtn(menuButtons[8],  dpadCx, dpadCy - dpadOff, dpadR, false);                // UP (Hidden per user request)
        setDefaultBtn(menuButtons[9],  dpadCx, dpadCy + dpadOff, dpadR, false);                // DOWN (Hidden per user request)
        setDefaultBtn(menuButtons[10], dpadCx - dpadOff, dpadCy, dpadR, false);                // LEFT (Hidden per user request)
        setDefaultBtn(menuButtons[11], dpadCx + dpadOff, dpadCy, dpadR, false);                // RIGHT (Hidden per user request)

        // Menu top-left: single low-profile Pause (-) button (matches combat top-left, zero jump)
        setDefaultBtn(menuButtons[12], leftEdge, topY, utilR, true);                           // MINUS (Pause -, top-left)

        applyOverrides();
    }

    private void applyOverrides() {
        applyButtonOverrides(combatButtons, combatOverrides);
        applyButtonOverrides(menuButtons, menuOverrides);

        float jScale = clampUserScale(joyOverride.scale);
        joyOverride.scale = jScale;
        joyRadius = defaultJoyRadius * jScale;
        float jMarginX = joyRadius + EDIT_EDGE_MARGIN_DP;
        float jMarginY = joyRadius + EDIT_EDGE_MARGIN_DP;
        joyRestX = clamp(defaultJoyRestX + joyOverride.dx, jMarginX, Math.max(jMarginX, widthDp - jMarginX));
        joyRestY = clamp(defaultJoyRestY + joyOverride.dy, jMarginY, Math.max(jMarginY, heightDp - jMarginY));
        joyOverride.dx = joyRestX - defaultJoyRestX;
        joyOverride.dy = joyRestY - defaultJoyRestY;

        joyMinX = joyRadius + 8f * visualScale;
        joyMinY = joyRadius + 8f * visualScale;
        joyMaxY = heightDp - joyRadius - 8f * visualScale;

        layoutDirty = true;
    }

    private void applyButtonOverrides(Button[] btns, ItemOverride[] ovs) {
        for (int i = 0; i < btns.length; i++) {
            Button b = btns[i];
            ItemOverride ov = ovs[i];
            float sc = clampUserScale(ov.scale);
            ov.scale = sc;
            b.userScale = sc;
            b.r = b.defaultR * sc;
            b.halfW = b.defaultHalfW * sc;
            b.halfH = b.defaultHalfH * sc;
            float marginX = b.halfW + EDIT_EDGE_MARGIN_DP;
            float marginY = b.halfH + EDIT_EDGE_MARGIN_DP;
            b.x = clamp(b.defaultX + ov.dx, marginX, Math.max(marginX, widthDp - marginX));
            b.y = clamp(b.defaultY + ov.dy, marginY, Math.max(marginY, heightDp - marginY));
            ov.dx = b.x - b.defaultX;
            ov.dy = b.y - b.defaultY;
        }
    }

    private static void setDefaultBtn(Button b, float x, float y, float r, boolean enabled) {
        b.defaultX = x;
        b.defaultY = y;
        b.defaultR = r;
        b.defaultHalfW = r;
        b.defaultHalfH = r;
        b.x = x;
        b.y = y;
        b.r = r;
        b.halfW = r;
        b.halfH = r;
        b.enabled = enabled;
    }

    private static void setDefaultCapsuleBtn(Button b, float x, float y, float halfW, float halfH, boolean enabled) {
        b.defaultX = x;
        b.defaultY = y;
        b.defaultR = halfH;
        b.defaultHalfW = halfW;
        b.defaultHalfH = halfH;
        b.x = x;
        b.y = y;
        b.r = halfH;
        b.halfW = halfW;
        b.halfH = halfH;
        b.enabled = enabled;
    }

    // --- Group classification helpers for the in-game visual layout editor ---

    public static boolean isRightSkillCluster(int combatBtnIndex) {
        return combatBtnIndex >= 0 && combatBtnIndex <= 7;
    }

    public static boolean isMenuDiamondCluster(int menuBtnIndex) {
        return menuBtnIndex >= 0 && menuBtnIndex <= 3;
    }

    public static boolean isMenuDpadCluster(int menuBtnIndex) {
        return menuBtnIndex >= 8 && menuBtnIndex <= 11;
    }

    public static boolean isInSameEditGroup(boolean combatMode, int selectedTarget, int candidateBtnIndex) {
        if (selectedTarget < 0 || candidateBtnIndex < 0) return false;
        if (combatMode) {
            return isRightSkillCluster(selectedTarget) && isRightSkillCluster(candidateBtnIndex);
        }
        return (isMenuDiamondCluster(selectedTarget) && isMenuDiamondCluster(candidateBtnIndex))
                || (isMenuDpadCluster(selectedTarget) && isMenuDpadCluster(candidateBtnIndex));
    }

    public Button[] buttonsForMode(boolean combatMode) {
        return combatMode ? combatButtons : menuButtons;
    }

    public int hitEditTarget(boolean combatMode, float xDp, float yDp) {
        Button[] btns = buttonsForMode(combatMode);
        int hit = hitButton(btns, xDp, yDp);
        if (hit >= 0) return hit;
        if (combatMode && joyRadius > 0f) {
            float dx = xDp - joyRestX;
            float dy = yDp - joyRestY;
            float r = joyRadius * 1.08f;
            if (dx * dx + dy * dy <= r * r) {
                return EDIT_TARGET_JOYSTICK;
            }
        }
        return EDIT_TARGET_NONE;
    }

    /** Starts a visual-editor drag session, capturing un-snapped starting centers for smooth magnetic snap. */
    public void beginEditDrag(boolean combatMode, int targetId, boolean groupMode) {
        editDragActive = true;
        editDragCombatMode = combatMode;
        editDragGroupMode = groupMode;
        editDragTarget = targetId;
        editDragStartJoyX = joyRestX;
        editDragStartJoyY = joyRestY;
        Button[] btns = buttonsForMode(combatMode);
        for (int i = 0; i < btns.length; i++) {
            editDragStartBtnX[i] = btns[i].x;
            editDragStartBtnY[i] = btns[i].y;
        }
        if (targetId == EDIT_TARGET_JOYSTICK && combatMode) {
            editDragStartAnchorX = joyRestX;
            editDragStartAnchorY = joyRestY;
        } else if (targetId >= 0 && targetId < btns.length) {
            int anchorIdx = editAnchorIndex(combatMode, targetId, groupMode);
            editDragStartAnchorX = btns[anchorIdx].x;
            editDragStartAnchorY = btns[anchorIdx].y;
        } else {
            editDragActive = false;
        }
    }

    /**
     * Updates the active drag session from total finger displacement (totalDxDp, totalDyDp).
     * When {@code snapToGrid} is true:
     *   - Single key / joystick snaps its center onto the nearest 8dp grid intersection (and stays on-grid at edges).
     *   - Group drag snaps the cluster anchor onto the 8dp grid and applies the identical quantized shift to
     *     every cluster member so relative arc/diamond/D-Pad geometry never deforms.
     */
    public void updateEditDrag(float totalDxDp, float totalDyDp, boolean snapToGrid) {
        if (!editDragActive || !Float.isFinite(totalDxDp) || !Float.isFinite(totalDyDp)) return;
        boolean combatMode = editDragCombatMode;
        int targetId = editDragTarget;
        boolean groupMode = editDragGroupMode;

        if (targetId == EDIT_TARGET_JOYSTICK && combatMode) {
            float mX = joyRadius + EDIT_EDGE_MARGIN_DP;
            float mY = joyRadius + EDIT_EDGE_MARGIN_DP;
            float targetX = clampMaybeSnap(editDragStartJoyX + totalDxDp, mX, Math.max(mX, widthDp - mX), snapToGrid);
            float targetY = clampMaybeSnap(editDragStartJoyY + totalDyDp, mY, Math.max(mY, heightDp - mY), snapToGrid);
            joyOverride.dx = targetX - defaultJoyRestX;
            joyOverride.dy = targetY - defaultJoyRestY;
            applyOverrides();
            return;
        }

        Button[] btns = buttonsForMode(combatMode);
        ItemOverride[] ovs = combatMode ? combatOverrides : menuOverrides;
        if (targetId < 0 || targetId >= btns.length) return;

        int[] group = groupMode ? editGroupIndices(combatMode, targetId) : null;
        if (group != null) {
            // Rigid-body allowable displacement range relative to drag start
            float minDx = -Float.MAX_VALUE, maxDx = Float.MAX_VALUE;
            float minDy = -Float.MAX_VALUE, maxDy = Float.MAX_VALUE;
            for (int idx : group) {
                Button b = btns[idx];
                float mX = b.halfW + EDIT_EDGE_MARGIN_DP;
                float mY = b.halfH + EDIT_EDGE_MARGIN_DP;
                minDx = Math.max(minDx, mX - editDragStartBtnX[idx]);
                maxDx = Math.min(maxDx, (widthDp - mX) - editDragStartBtnX[idx]);
                minDy = Math.max(minDy, mY - editDragStartBtnY[idx]);
                maxDy = Math.min(maxDy, (heightDp - mY) - editDragStartBtnY[idx]);
            }
            float appliedDx;
            float appliedDy;
            if (snapToGrid) {
                float minAnchorX = editDragStartAnchorX + minDx;
                float maxAnchorX = editDragStartAnchorX + maxDx;
                float minAnchorY = editDragStartAnchorY + minDy;
                float maxAnchorY = editDragStartAnchorY + maxDy;
                float snappedAnchorX = clampMaybeSnap(editDragStartAnchorX + totalDxDp, minAnchorX, maxAnchorX, true);
                float snappedAnchorY = clampMaybeSnap(editDragStartAnchorY + totalDyDp, minAnchorY, maxAnchorY, true);
                appliedDx = (minDx <= maxDx) ? clamp(snappedAnchorX - editDragStartAnchorX, minDx, maxDx) : 0f;
                appliedDy = (minDy <= maxDy) ? clamp(snappedAnchorY - editDragStartAnchorY, minDy, maxDy) : 0f;
            } else {
                appliedDx = (minDx <= maxDx) ? clamp(totalDxDp, minDx, maxDx) : 0f;
                appliedDy = (minDy <= maxDy) ? clamp(totalDyDp, minDy, maxDy) : 0f;
            }
            for (int idx : group) {
                Button b = btns[idx];
                ovs[idx].dx = (editDragStartBtnX[idx] + appliedDx) - b.defaultX;
                ovs[idx].dy = (editDragStartBtnY[idx] + appliedDy) - b.defaultY;
            }
        } else {
            Button b = btns[targetId];
            float mX = b.halfW + EDIT_EDGE_MARGIN_DP;
            float mY = b.halfH + EDIT_EDGE_MARGIN_DP;
            float targetX = clampMaybeSnap(editDragStartBtnX[targetId] + totalDxDp, mX, Math.max(mX, widthDp - mX), snapToGrid);
            float targetY = clampMaybeSnap(editDragStartBtnY[targetId] + totalDyDp, mY, Math.max(mY, heightDp - mY), snapToGrid);
            ovs[targetId].dx = targetX - b.defaultX;
            ovs[targetId].dy = targetY - b.defaultY;
        }
        applyOverrides();
    }

    public void endEditDrag() {
        editDragActive = false;
        editDragTarget = EDIT_TARGET_NONE;
    }

    /** Returns the reference anchor button index used for group grid-snapping and alignment crosshairs. */
    public static int editAnchorIndex(boolean combatMode, int targetId, boolean groupMode) {
        if (!groupMode || targetId < 0) return targetId;
        if (combatMode && isRightSkillCluster(targetId)) return 0; // Primary A
        return targetId;
    }

    /** Writes the [xDp, yDp] alignment guide anchor for the active editor selection. */
    public boolean getEditGuideAnchor(boolean combatMode, int targetId, boolean groupMode, float[] outXY) {
        if (outXY == null || outXY.length < 2) return false;
        if (targetId == EDIT_TARGET_JOYSTICK && combatMode) {
            outXY[0] = joyRestX;
            outXY[1] = joyRestY;
            return true;
        }
        Button[] btns = buttonsForMode(combatMode);
        if (targetId < 0 || targetId >= btns.length) return false;
        int anchorIdx = editAnchorIndex(combatMode, targetId, groupMode);
        outXY[0] = btns[anchorIdx].x;
        outXY[1] = btns[anchorIdx].y;
        return true;
    }

    private static float clampMaybeSnap(float raw, float lo, float hi, boolean snapToGrid) {
        if (lo > hi) return clamp(raw, hi, lo);
        if (!snapToGrid) return clamp(raw, lo, hi);
        float step = EDIT_GRID_MINOR_DP;
        float snapped = Math.round(raw / step) * step;
        float gridLo = (float) Math.ceil((lo - 1e-3f) / step) * step;
        float gridHi = (float) Math.floor((hi + 1e-3f) / step) * step;
        if (gridLo <= gridHi) {
            return clamp(snapped, gridLo, gridHi);
        }
        return clamp(snapped, lo, hi);
    }

    public float scaleEditTarget(boolean combatMode, int targetId, boolean groupMode, float deltaScale) {
        if (!Float.isFinite(deltaScale)) return 1.0f;
        if (targetId == EDIT_TARGET_JOYSTICK && combatMode) {
            joyOverride.scale = round2(clampUserScale(joyOverride.scale + deltaScale));
            applyOverrides();
            return joyOverride.scale;
        }
        Button[] btns = buttonsForMode(combatMode);
        ItemOverride[] ovs = combatMode ? combatOverrides : menuOverrides;
        if (targetId < 0 || targetId >= btns.length) return 1.0f;

        int[] group = groupMode ? editGroupIndices(combatMode, targetId) : null;
        if (group != null) {
            float oldScale = ovs[group[0]].scale;
            float newScale = round2(clampUserScale(oldScale + deltaScale));
            float ratio = (oldScale > 1e-4f) ? (newScale / oldScale) : 1.0f;

            // Anchor: primary A for combat skill fan; geometric centroid for menu diamond / D-Pad
            float anchorX, anchorY;
            if (combatMode && isRightSkillCluster(targetId)) {
                anchorX = btns[0].x;
                anchorY = btns[0].y;
            } else {
                float sx = 0f, sy = 0f;
                for (int idx : group) {
                    sx += btns[idx].x;
                    sy += btns[idx].y;
                }
                anchorX = sx / group.length;
                anchorY = sy / group.length;
            }

            for (int idx : group) {
                Button b = btns[idx];
                ovs[idx].scale = newScale;
                float scaledX = anchorX + (b.x - anchorX) * ratio;
                float scaledY = anchorY + (b.y - anchorY) * ratio;
                ovs[idx].dx = scaledX - b.defaultX;
                ovs[idx].dy = scaledY - b.defaultY;
            }
            applyOverrides();
            return newScale;
        } else {
            float newScale = round2(clampUserScale(ovs[targetId].scale + deltaScale));
            ovs[targetId].scale = newScale;
            applyOverrides();
            return newScale;
        }
    }

    public void resetOverridesForMode(boolean combatMode) {
        if (combatMode) {
            for (ItemOverride ov : combatOverrides) ov.reset();
            joyOverride.reset();
        } else {
            for (ItemOverride ov : menuOverrides) ov.reset();
        }
        applyOverrides();
    }

    public float getEditTargetScale(boolean combatMode, int targetId, boolean groupMode) {
        if (targetId == EDIT_TARGET_JOYSTICK && combatMode) return joyOverride.scale;
        ItemOverride[] ovs = combatMode ? combatOverrides : menuOverrides;
        if (targetId < 0 || targetId >= ovs.length) return 1.0f;
        int[] group = groupMode ? editGroupIndices(combatMode, targetId) : null;
        return group != null ? ovs[group[0]].scale : ovs[targetId].scale;
    }

    public String describeEditSelection(boolean combatMode, int targetId, boolean groupMode) {
        if (targetId == EDIT_TARGET_JOYSTICK && combatMode) {
            return String.format(Locale.ROOT, "左摇杆  Δ(%+.0f,%+.0f)dp  %.2f×",
                    joyOverride.dx, joyOverride.dy, joyOverride.scale);
        }
        Button[] btns = buttonsForMode(combatMode);
        ItemOverride[] ovs = combatMode ? combatOverrides : menuOverrides;
        if (targetId < 0 || targetId >= btns.length) {
            return "点选或拖拽任意按键调整位置";
        }
        if (groupMode) {
            if (combatMode && isRightSkillCluster(targetId)) {
                ItemOverride ov = combatOverrides[0];
                return String.format(Locale.ROOT, "右侧技能区(整组)  Δ(%+.0f,%+.0f)dp  %.2f×",
                        ov.dx, ov.dy, ov.scale);
            }
            if (!combatMode && isMenuDiamondCluster(targetId)) {
                ItemOverride ov = menuOverrides[0];
                return String.format(Locale.ROOT, "右侧四键(整组)  Δ(%+.0f,%+.0f)dp  %.2f×",
                        ov.dx, ov.dy, ov.scale);
            }
            if (!combatMode && isMenuDpadCluster(targetId)) {
                ItemOverride ov = menuOverrides[8];
                return String.format(Locale.ROOT, "十字键(整组)  Δ(%+.0f,%+.0f)dp  %.2f×",
                        ov.dx, ov.dy, ov.scale);
            }
        }
        Button b = btns[targetId];
        ItemOverride ov = ovs[targetId];
        return String.format(Locale.ROOT, "%s  Δ(%+.0f,%+.0f)dp  %.2f×",
                b.displayName, ov.dx, ov.dy, ov.scale);
    }

    private static int[] editGroupIndices(boolean combatMode, int targetId) {
        if (combatMode && isRightSkillCluster(targetId)) {
            return new int[]{0, 1, 2, 3, 4, 5, 6, 7};
        }
        if (!combatMode && isMenuDiamondCluster(targetId)) {
            return new int[]{0, 1, 2, 3};
        }
        if (!combatMode && isMenuDpadCluster(targetId)) {
            return new int[]{8, 9, 10, 11};
        }
        return null;
    }

    // --- JSON serialization for dual-layer persistence (SharedPreferences + external JSON) ---

    public String exportLayoutJson(long updatedAtMs) {
        try {
            JSONObject root = new JSONObject();
            root.put("version", 1);
            root.put("updatedAt", updatedAtMs);
            root.put("screenWidthDp", round1(widthDp));
            root.put("screenHeightDp", round1(heightDp));

            JSONObject combatObj = new JSONObject();
            for (int i = 0; i < COMBAT_BTN_COUNT; i++) {
                combatObj.put(combatButtons[i].key, encodeOverride(combatOverrides[i]));
            }
            combatObj.put("JOYSTICK", encodeOverride(joyOverride));
            root.put("combat", combatObj);

            JSONObject menuObj = new JSONObject();
            for (int i = 0; i < MENU_BTN_COUNT; i++) {
                menuObj.put(menuButtons[i].key, encodeOverride(menuOverrides[i]));
            }
            root.put("menu", menuObj);
            return root.toString(2);
        } catch (Exception e) {
            return "{}";
        }
    }

    /**
     * Loads overrides from a JSON string. Returns the JSON's {@code updatedAt} timestamp (>= 0)
     * on success, or -1L if the JSON is null/malformed.
     */
    public long importLayoutJson(String jsonText) {
        if (jsonText == null || jsonText.trim().isEmpty()) return -1L;
        try {
            JSONObject root = new JSONObject(jsonText);
            for (ItemOverride ov : combatOverrides) ov.reset();
            for (ItemOverride ov : menuOverrides) ov.reset();
            joyOverride.reset();

            JSONObject combatObj = root.optJSONObject("combat");
            if (combatObj != null) {
                for (int i = 0; i < COMBAT_BTN_COUNT; i++) {
                    decodeOverride(combatObj.optJSONObject(combatButtons[i].key), combatOverrides[i]);
                }
                decodeOverride(combatObj.optJSONObject("JOYSTICK"), joyOverride);
            }
            JSONObject menuObj = root.optJSONObject("menu");
            if (menuObj != null) {
                for (int i = 0; i < MENU_BTN_COUNT; i++) {
                    decodeOverride(menuObj.optJSONObject(menuButtons[i].key), menuOverrides[i]);
                }
            }
            applyOverrides();
            return Math.max(0L, root.optLong("updatedAt", 0L));
        } catch (Exception e) {
            return -1L;
        }
    }

    public static long peekLayoutUpdatedAt(String jsonText) {
        if (jsonText == null || jsonText.trim().isEmpty()) return -1L;
        try {
            JSONObject root = new JSONObject(jsonText);
            if (!root.has("combat") && !root.has("menu")) return -1L;
            return Math.max(0L, root.optLong("updatedAt", 0L));
        } catch (Exception e) {
            return -1L;
        }
    }

    private static JSONObject encodeOverride(ItemOverride ov) throws Exception {
        JSONObject o = new JSONObject();
        o.put("dx", round1(ov.dx));
        o.put("dy", round1(ov.dy));
        o.put("scale", round2(clampUserScale(ov.scale)));
        return o;
    }

    private static void decodeOverride(JSONObject o, ItemOverride dst) {
        if (o == null) return;
        double dx = o.optDouble("dx", 0.0);
        double dy = o.optDouble("dy", 0.0);
        double sc = o.optDouble("scale", 1.0);
        dst.dx = Double.isFinite(dx) ? (float) dx : 0f;
        dst.dy = Double.isFinite(dy) ? (float) dy : 0f;
        dst.scale = Double.isFinite(sc) ? clampUserScale((float) sc) : 1.0f;
    }

    // --- Runtime mode & state accessors ---

    public boolean isCombatMode() {
        if (modeSetting == MODE_COMBAT) return true;
        if (modeSetting == MODE_MENU) return false;
        return autoCombatActive;
    }

    public int getModeSetting() {
        return modeSetting;
    }

    public void setModeSetting(int mode) {
        if (mode != MODE_AUTO && mode != MODE_COMBAT && mode != MODE_MENU) return;
        boolean before = isCombatMode();
        modeSetting = mode;
        if (before != isCombatMode()) {
            cancelAll();
            layoutDirty = true;
        }
    }

    /** Called by HudPresenceDetector when battle HUD presence changes. Returns true if active layout changed. */
    public boolean setAutoCombatActive(boolean active) {
        if (autoCombatActive == active) return false;
        boolean before = isCombatMode();
        autoCombatActive = active;
        if (before != isCombatMode()) {
            cancelAll();
            layoutDirty = true;
            return true;
        }
        return false;
    }

    public boolean consumeEditRequested() {
        boolean r = editRequested;
        editRequested = false;
        return r;
    }

    public Button[] activeButtons() {
        return isCombatMode() ? combatButtons : menuButtons;
    }

    public boolean consumeLayoutDirty() {
        boolean d = layoutDirty;
        layoutDirty = false;
        return d;
    }

    public float widthDp() { return widthDp; }
    public float heightDp() { return heightDp; }
    public float visualScale() { return visualScale; }

    /** Returns the Npad bit of the button currently held by {@code slot}, or -1 if none. */
    public int buttonBitForSlot(int slot) {
        if (slot < 0 || slot >= MAX_TOUCH) return -1;
        Finger f = fingers[slot];
        if (!f.active || f.cancelled || f.target < 0) return -1;
        Button[] btns = activeButtons();
        if (f.target >= btns.length) return -1;
        Button b = btns[f.target];
        return b.enabled ? b.npadBit : -1;
    }

    /** True while any finger is actively holding the joystick, a skill button, or a gesture. */
    public boolean hasActiveTouch() {
        if (joySlot >= 0) return true;
        for (int i = 0; i < MAX_TOUCH; i++) {
            if (fingers[i].active) return true;
        }
        return false;
    }

    /** True while any short-tap anti-drop latch or evade pulse/FX is still ticking down. */
    public boolean hasActivePulses(long nowNs) {
        if (evadeUntilNs > 0L && nowNs < evadeUntilNs) return true;
        if (evadeFxProgress(nowNs) >= 0f) return true;
        for (int bit = 0; bit < 16; bit++) {
            if (pulseUntilNs[bit] > 0L) {
                return true; // keep frame loop running until pulseUntilNs is cleared & release is sent
            }
        }
        return false;
    }

    /**
     * The floating left joystick has no fixed resting position: keep it hidden while idle
     * in both Combat and Menu modes, revealing it immediately under the thumb while dragged.
     */
    public boolean isJoystickVisible() {
        return isJoystickActive();
    }

    public boolean isJoystickActive() {
        return joySlot >= 0;
    }

    public float joyDrawX() { return joySlot >= 0 ? joyOriginX : joyRestX; }
    public float joyDrawY() { return joySlot >= 0 ? joyOriginY : joyRestY; }
    public float joyRestX() { return joyRestX; }
    public float joyRestY() { return joyRestY; }
    public float joyRadius() { return joyRadius; }
    public float joyUserScale() { return joyOverride.scale; }

    public int lx() { return outLx; }
    public int ly() { return outLy; }
    public int rx() { return outRx; }
    public int ry() { return outRy; }
    public int buttons() { return outButtons; }

    /** Applies hot-tunable touch feel parameters immediately without resetting active fingers. */
    public void applyTuning(D3TuningConfig cfg) {
        if (cfg == null) return;
        this.joyTravelDp = cfg.joyTravelDp;
        this.joyDeadzoneDp = cfg.joyDeadzoneDp;
        this.joyInstantRun = cfg.joyInstantRun;
        this.menuJoyDeadzoneRatio = cfg.menuJoyDeadzone;
        this.evadeSwipeDp = cfg.evadeSwipeDp;
        this.evadePulseNs = (long) cfg.evadePulseMs * 1_000_000L;
        this.minTapPulseNs = Math.min(36L, Math.max(20L, (long) cfg.minTapPulseMs)) * 1_000_000L;
    }

    public float joyDeadzoneDp() { return joyDeadzoneDp; }
    public float joyTravelDp() { return joyTravelDp; }
    public boolean joyInstantRun() { return joyInstantRun; }
    public float menuJoyDeadzone() { return menuJoyDeadzoneRatio; }
    public float evadeSwipeDp() { return evadeSwipeDp; }
    public int evadePulseMs() { return (int) (evadePulseNs / 1_000_000L); }
    public int minTapPulseMs() { return (int) (minTapPulseNs / 1_000_000L); }

    /** Returns evade visual effect progress in [0, 1], or -1 if inactive. */
    public float evadeFxProgress(long nowNs) {
        if (evadeFxStartNs <= 0L) return -1f;
        long dt = nowNs - evadeFxStartNs;
        if (dt < 0L || dt >= EVADE_FEEDBACK_NS) return -1f;
        return (float) dt / (float) EVADE_FEEDBACK_NS;
    }

    public float evadeFxX() { return evadeFxX; }
    public float evadeFxY() { return evadeFxY; }
    public float evadeFxUx() { return evadeFxUx; }
    public float evadeFxUy() { return evadeFxUy; }

    public void onDown(int slot, float xDp, float yDp, long nowNs) {
        if (slot < 0 || slot >= MAX_TOUCH || !Float.isFinite(xDp) || !Float.isFinite(yDp)) return;
        Finger f = fingers[slot];
        resetFinger(f);
        f.active = true;
        f.x = f.startX = xDp;
        f.y = f.startY = yDp;
        f.startNs = nowNs;

        Button[] btns = activeButtons();
        int hit = hitButton(btns, xDp, yDp);
        if (hit >= 0) {
            f.target = hit;
            Button b = btns[hit];
            if (b.npadBit >= 0) {
                armMinPulse(b.npadBit, nowNs);
            }
            recompute(nowNs);
            return;
        }

        if (isCombatMode()) {
            // Tablet bottom-edge anti-accidental-touch guard
            if (edgeBottomGuard > 0f && xDp < widthDp * 0.43f && yDp > heightDp - edgeBottomGuard) {
                f.target = TARGET_EDGE_GUARD;
                recompute(nowNs);
                return;
            }

            // Dynamic floating left joystick (with 350ms system-cancel seamless resume)
            boolean inZone = xDp >= 0f && xDp < joyZoneRight && yDp > joyZoneTop && yDp <= heightDp;
            boolean resume = joyLostNs > 0L
                    && (nowNs - joyLostNs) <= JOY_RESUME_NS
                    && xDp < widthDp * 0.43f && yDp > heightDp * 0.25f
                    && hypot(xDp - joyLostX, yDp - joyLostY) <= JOY_RESUME_RADIUS_K * joyRadius;
            if (joySlot == TARGET_NONE && (inZone || resume)) {
                joyLostNs = 0L;
                f.target = TARGET_JOYSTICK;
                joySlot = slot;
                joyOriginX = resume ? joyLostOx : Math.max(xDp, joyMinX);
                joyOriginY = resume ? joyLostOy : Math.max(joyMinY, Math.min(yDp, joyMaxY));
                joyTouchX = resume ? joyLostTx : xDp;
                joyTouchY = resume ? joyLostTy : yDp;
                recompute(nowNs);
                return;
            }

            // Empty right-half screen: arm directional swipe-to-evade gesture
            if (xDp >= widthDp * 0.46f) {
                f.target = TARGET_SWIPE_EVADE;
            }
        } else {
            // Menu mode: empty left-half area spawns dynamic floating left stick for 360-deg radial wheels
            boolean inMenuZone = xDp >= 0f && xDp < menuJoyZoneRight
                    && yDp > menuJoyZoneTop && yDp <= heightDp;
            if (joySlot == TARGET_NONE && inMenuZone) {
                joyLostNs = 0L;
                f.target = TARGET_JOYSTICK;
                joySlot = slot;
                joyOriginX = Math.max(xDp, joyMinX);
                joyOriginY = Math.max(joyMinY, Math.min(yDp, joyMaxY));
                joyTouchX = xDp;
                joyTouchY = yDp;
                recompute(nowNs);
                return;
            }
        }
        recompute(nowNs);
    }

    public void onMove(int slot, float xDp, float yDp, long nowNs) {
        if (slot < 0 || slot >= MAX_TOUCH || !Float.isFinite(xDp) || !Float.isFinite(yDp)) return;
        Finger f = fingers[slot];
        if (!f.active) return;
        f.x = xDp;
        f.y = yDp;

        if (f.target == TARGET_SWIPE_EVADE && !f.swipeFired) {
            float dx = xDp - f.startX;
            float dy = f.startY - yDp; // Y positive UP for Switch stick
            float dist = hypot(dx, dy);
            if (dist >= evadeSwipeDp * inputScale) {
                f.swipeFired = true;
                triggerEvade(dx / dist, dy / dist, f.startX, f.startY, nowNs);
            }
        } else if (f.target >= 0) {
            Button[] btns = activeButtons();
            if (f.target < btns.length) {
                Button b = btns[f.target];
                if (b.role == ROLE_EVADE && !f.swipeFired) {
                    float dx = xDp - f.startX;
                    float dy = f.startY - yDp;
                    float dist = hypot(dx, dy);
                    if (dist >= EVADE_DRAG_DEAD_DP * inputScale) {
                        f.swipeFired = true;
                        triggerEvade(dx / dist, dy / dist, b.x, b.y, nowNs);
                    }
                } else if (b.role == ROLE_MODE_TOGGLE || b.role == ROLE_LAYOUT_EDIT) {
                    if (hypot(xDp - b.x, yDp - b.y) > b.r * 1.45f) {
                        f.cancelled = true;
                    }
                }
            }
        }
        recompute(nowNs);
    }

    public void onUp(int slot, long nowNs) {
        if (slot < 0 || slot >= MAX_TOUCH) return;
        Finger f = fingers[slot];
        if (!f.active) return;

        if (f.target >= 0) {
            Button[] btns = activeButtons();
            if (f.target < btns.length) {
                Button b = btns[f.target];
                if (b.role == ROLE_MODE_TOGGLE && !f.cancelled) {
                    boolean nextCombat = !isCombatMode();
                    resetFinger(f);
                    setModeSetting(nextCombat ? MODE_COMBAT : MODE_MENU);
                    recompute(nowNs);
                    return;
                } else if (b.role == ROLE_LAYOUT_EDIT && !f.cancelled) {
                    resetFinger(f);
                    editRequested = true;
                    recompute(nowNs);
                    return;
                } else if (b.role == ROLE_EVADE && !f.swipeFired) {
                    triggerEvade(lastMoveUx, lastMoveUy, b.x, b.y, nowNs);
                }
            }
        }

        if (slot == joySlot) {
            joySlot = TARGET_NONE;
        }
        resetFinger(f);
        recompute(nowNs);
    }

    public void onCancel(int slot, long nowNs) {
        if (slot < 0 || slot >= MAX_TOUCH) return;
        Finger f = fingers[slot];
        if (!f.active) return;
        if (slot == joySlot) {
            if (isCombatMode()) {
                joyLostNs = nowNs;
                joyLostX = f.x;
                joyLostY = f.y;
                joyLostOx = joyOriginX;
                joyLostOy = joyOriginY;
                joyLostTx = joyTouchX;
                joyLostTy = joyTouchY;
            }
            joySlot = TARGET_NONE;
        }
        resetFinger(f);
        recompute(nowNs);
    }

    public void cancelAll() {
        for (int i = 0; i < MAX_TOUCH; i++) resetFinger(fingers[i]);
        joySlot = TARGET_NONE;
        joyLostNs = 0L;
        evadeUntilNs = 0L;
        evadeRx = evadeRy = 0;
        Arrays.fill(pulseUntilNs, 0L);
        Arrays.fill(pulseReadsLeft, 0);
        clearPressedFlags(combatButtons);
        clearPressedFlags(menuButtons);
        outButtons = 0;
        outLx = outLy = outRx = outRy = 0;
    }

    /** Advances time-based pulses (evade pulse & short-tap latches). */
    public void tick(long nowNs) {
        recompute(nowNs);
    }

    /**
     * Copies current [buttons, lx, ly, rx, ry] into {@code out5} and decrements
     * short-tap poll counters so every brief tap is guaranteed to be seen by the HID pump.
     */
    public void readInput(int[] out5, long nowNs) {
        recompute(nowNs);
        if (out5 != null && out5.length >= 5) {
            out5[0] = outButtons;
            out5[1] = outLx;
            out5[2] = outLy;
            out5[3] = outRx;
            out5[4] = outRy;
        }
        for (int bit = 0; bit < 16; bit++) {
            if (pulseReadsLeft[bit] > 0) pulseReadsLeft[bit]--;
        }
    }

    private void triggerEvade(float ux, float uy, float fxX, float fxY, long nowNs) {
        float mag = hypot(ux, uy);
        if (mag < 1e-4f) { ux = 1f; uy = 0f; } else { ux /= mag; uy /= mag; }
        evadeRx = clampStick(Math.round(ux * STICK_MAX));
        evadeRy = clampStick(Math.round(uy * STICK_MAX));
        evadeUntilNs = nowNs + evadePulseNs;
        evadeFxStartNs = nowNs;
        evadeFxX = fxX;
        evadeFxY = fxY;
        evadeFxUx = ux;
        evadeFxUy = uy;
    }

    private void armMinPulse(int bit, long nowNs) {
        if (bit < 0 || bit >= 16) return;
        pulseUntilNs[bit] = nowNs + minTapPulseNs;
        pulseReadsLeft[bit] = MIN_TAP_POLLS;
    }

    private void recompute(long nowNs) {
        clearPressedFlags(combatButtons);
        clearPressedFlags(menuButtons);

        Button[] btns = activeButtons();
        int mask = 0;
        for (int i = 0; i < MAX_TOUCH; i++) {
            Finger f = fingers[i];
            if (!f.active || f.cancelled || f.target < 0 || f.target >= btns.length) continue;
            Button b = btns[f.target];
            if (!b.enabled) continue;
            b.pressed = true;
            if (b.npadBit >= 0) {
                mask |= (1 << b.npadBit);
            }
        }

        // Apply pure time-based short-tap anti-drop pulses (NEVER deadlock on pulseReadsLeft!)
        for (int bit = 0; bit < 16; bit++) {
            if (pulseUntilNs[bit] > 0L) {
                if (nowNs < pulseUntilNs[bit]) {
                    mask |= (1 << bit);
                } else {
                    pulseUntilNs[bit] = 0L;
                    pulseReadsLeft[bit] = 0;
                }
            }
        }
        outButtons = mask;

        // Left stick:
        // - Combat mode: 10% deadzone, full-speed run past deadzone (ARPG responsiveness)
        // - Menu mode  : 12% deadzone, smooth linear proportional analog for 360-deg radial wheel selection
        outLx = 0;
        outLy = 0;
        if (joySlot >= 0 && joySlot < MAX_TOUCH && fingers[joySlot].active) {
            Finger jf = fingers[joySlot];
            float dx = jf.x - joyTouchX;
            float dy = joyTouchY - jf.y; // Y positive UP for Switch HID
            float dist = hypot(dx, dy);
            float travel = joyTravelDp * inputScale;
            if (isCombatMode()) {
                float dead = joyDeadzoneDp * inputScale;
                if (dist > dead && travel > dead) {
                    float ux = dx / dist;
                    float uy = dy / dist;
                    if (joyInstantRun) {
                        outLx = clampStick(Math.round(ux * STICK_MAX));
                        outLy = clampStick(Math.round(uy * STICK_MAX));
                    } else {
                        float norm = Math.min(1.0f, (dist - dead) / (travel - dead));
                        outLx = clampStick(Math.round(ux * norm * STICK_MAX));
                        outLy = clampStick(Math.round(uy * norm * STICK_MAX));
                    }
                    lastMoveUx = ux;
                    lastMoveUy = uy;
                }
            } else {
                float dead = travel * menuJoyDeadzoneRatio;
                if (dist > dead && travel > dead) {
                    float ux = dx / dist;
                    float uy = dy / dist;
                    float norm = Math.min(1.0f, (dist - dead) / (travel - dead));
                    outLx = clampStick(Math.round(ux * norm * STICK_MAX));
                    outLy = clampStick(Math.round(uy * norm * STICK_MAX));
                }
            }
        }

        // Right stick (evade roll pulse)
        if (evadeUntilNs > 0L && nowNs < evadeUntilNs) {
            outRx = evadeRx;
            outRy = evadeRy;
        } else {
            evadeUntilNs = 0L;
            outRx = 0;
            outRy = 0;
        }
    }

    private static int hitButton(Button[] btns, float xDp, float yDp) {
        int best = -1;
        float bestDistSq = Float.MAX_VALUE;
        for (int i = 0; i < btns.length; i++) {
            Button b = btns[i];
            if (!b.enabled || b.r <= 0f) continue;
            float slack = (b.role == ROLE_UTILITY || b.role == ROLE_MODE_TOGGLE || b.role == ROLE_LAYOUT_EDIT) ? 1.15f
                    : (b.role == ROLE_MENU_TAB ? 1.10f : 1.04f);
            float dx = Math.abs(xDp - b.x);
            float dy = Math.abs(yDp - b.y);
            float d2;
            float hitR;
            if (b.halfW > b.halfH + 0.5f) {
                // Rounded-capsule hit test for wide shoulder buttons (L/R/ZL/ZR)
                float seg = b.halfW - b.halfH;
                float ex = Math.max(0f, dx - seg);
                hitR = b.halfH * slack;
                d2 = ex * ex + dy * dy;
            } else {
                hitR = b.r * slack;
                d2 = dx * dx + dy * dy;
            }
            if (d2 <= hitR * hitR && d2 < bestDistSq) {
                bestDistSq = d2;
                best = i;
            }
        }
        return best;
    }

    private static void clearPressedFlags(Button[] btns) {
        for (Button b : btns) b.pressed = false;
    }

    private static void resetFinger(Finger f) {
        f.active = false;
        f.target = TARGET_NONE;
        f.x = f.y = f.startX = f.startY = 0f;
        f.startNs = 0L;
        f.swipeFired = false;
        f.cancelled = false;
    }

    private static float clampUserScale(float s) {
        if (!Float.isFinite(s)) return 1.0f;
        return Math.max(MIN_USER_SCALE, Math.min(MAX_USER_SCALE, s));
    }

    private static float clamp(float v, float lo, float hi) {
        if (!Float.isFinite(v)) return lo;
        return Math.max(lo, Math.min(hi, v));
    }

    private static float round1(float v) {
        return Math.round(v * 10f) / 10f;
    }

    private static float round2(float v) {
        return Math.round(v * 100f) / 100f;
    }

    private static float hypot(float dx, float dy) {
        return (float) Math.hypot(dx, dy);
    }

    private static int clampStick(int v) {
        return Math.max(-STICK_MAX, Math.min(STICK_MAX, v));
    }
}
