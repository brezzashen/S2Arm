package org.s2arm.android;

import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * External unified hot-tuning configuration for Diablo III: Eternal Collection
 * ({@code /storage/emulated/0/S2Arm/Games/01001B300B9BE000/d3_tuning.json}).
 *
 * <ul>
 *   <li>Touch feel &amp; HUD capture/hysteresis parameters hot-reload immediately (0s, no restart)
 *       on {@code onResume()} when the file changes or via the 4-finger menu action.</li>
 *   <li>Engine &amp; display switches take effect on {@code :game} startup before native host
 *       creation, with zero APK rebuild required.</li>
 *   <li>Missing or malformed fields fall back safely to defaults; parse errors keep the previous
 *       valid configuration intact.</li>
 * </ul>
 */
public final class D3TuningConfig {
    public static final String FILE_NAME = "d3_tuning.json";
    public static final String FILE_PATH = D3ArpgOverlayController.EXTERNAL_LAYOUT_DIR + "/" + FILE_NAME;
    public static final int SCHEMA_VERSION = 2;

    private static final String TAG = "S2Arm.D3Tuning";
    private static final int MAX_JSON_BYTES = 64 * 1024;

    // Defaults
    public static final float DEFAULT_JOY_DEADZONE_DP = 6.0f;
    public static final float DEFAULT_JOY_TRAVEL_DP = 60.0f;
    public static final boolean DEFAULT_JOY_INSTANT_RUN = true;
    public static final float DEFAULT_MENU_JOY_DEADZONE = 0.12f;
    public static final float DEFAULT_EVADE_SWIPE_DP = 18.0f;
    public static final int DEFAULT_EVADE_PULSE_MS = 140;
    public static final int DEFAULT_MIN_TAP_PULSE_MS = 55;

    public static final boolean DEFAULT_HUD_CAPTURE_ENABLED = true;
    public static final int DEFAULT_HUD_TILE_PX = D3HudProfile.TILE_PX;
    public static final int DEFAULT_HUD_STRIDE_FRAMES = D3HudProfile.STRIDE_FRAMES;
    public static final int DEFAULT_HUD_ENTER_FRAMES = 2;
    public static final int DEFAULT_HUD_LEAVE_FRAMES = 2;
    private static final int LEGACY_V1_HUD_ENTER_FRAMES = 4;
    private static final int LEGACY_V1_HUD_LEAVE_FRAMES = 8;

    public static final boolean DEFAULT_DOCKED = true;
    public static final boolean DEFAULT_HIGH_QUALITY_EASU = true;
    public static final boolean DEFAULT_NATIVE_ASPECT_1610 = true;
    public static final int DEFAULT_PIPE_WORKERS = 3;
    public static final int DEFAULT_FU_FRAME_MS = 8;
    public static final boolean DEFAULT_DISPLAY_PACE = true;
    public static final boolean DEFAULT_VSYNC = true;

    // Touch feel (instant 0s hot reload)
    public final float joyDeadzoneDp;
    public final float joyTravelDp;
    public final boolean joyInstantRun;
    public final float menuJoyDeadzone;
    public final float evadeSwipeDp;
    public final int evadePulseMs;
    public final int minTapPulseMs;

    // HUD live icon capture & auto combat/menu hysteresis (instant hot reload + Vulkan reconfig)
    public final boolean hudCaptureEnabled;
    public final int hudTilePx;
    public final int hudStrideFrames;
    public final int hudEnterFrames;
    public final int hudLeaveFrames;
    public final float[] hudRoisOverride;     // nullable; length = hudRoisOverrideCount * 4
    public final int hudRoisOverrideCount;

    // Engine & display switches (applied on :game startup)
    public final boolean docked;
    public final boolean highQualityEasu;
    public final boolean nativeAspect1610;
    public final int pipeWorkers;
    public final int fuFrameMs;
    public final boolean displayPace;
    public final boolean vsync;

    // File tracking & diagnostics
    public final long fileLastModifiedMs;
    public final long fileLength;
    public final String rawJson;
    public final boolean createdDefault;
    public final boolean loadedFromFile;
    public final boolean parseError;
    public final int fallbackFieldCount;
    public final String errorMessage;

    private D3TuningConfig(
            float joyDeadzoneDp, float joyTravelDp, boolean joyInstantRun,
            float menuJoyDeadzone, float evadeSwipeDp, int evadePulseMs, int minTapPulseMs,
            boolean hudCaptureEnabled, int hudTilePx, int hudStrideFrames,
            int hudEnterFrames, int hudLeaveFrames, float[] hudRoisOverride, int hudRoisOverrideCount,
            boolean docked, boolean highQualityEasu, boolean nativeAspect1610,
            int pipeWorkers, int fuFrameMs, boolean displayPace, boolean vsync,
            long fileLastModifiedMs, long fileLength, String rawJson,
            boolean createdDefault, boolean loadedFromFile, boolean parseError,
            int fallbackFieldCount, String errorMessage) {
        this.joyDeadzoneDp = joyDeadzoneDp;
        this.joyTravelDp = joyTravelDp;
        this.joyInstantRun = joyInstantRun;
        this.menuJoyDeadzone = menuJoyDeadzone;
        this.evadeSwipeDp = evadeSwipeDp;
        this.evadePulseMs = evadePulseMs;
        this.minTapPulseMs = minTapPulseMs;
        this.hudCaptureEnabled = hudCaptureEnabled;
        this.hudTilePx = hudTilePx;
        this.hudStrideFrames = hudStrideFrames;
        this.hudEnterFrames = hudEnterFrames;
        this.hudLeaveFrames = hudLeaveFrames;
        this.hudRoisOverride = hudRoisOverride;
        this.hudRoisOverrideCount = hudRoisOverrideCount;
        this.docked = docked;
        this.highQualityEasu = highQualityEasu;
        this.nativeAspect1610 = nativeAspect1610;
        this.pipeWorkers = pipeWorkers;
        this.fuFrameMs = fuFrameMs;
        this.displayPace = displayPace;
        this.vsync = vsync;
        this.fileLastModifiedMs = fileLastModifiedMs;
        this.fileLength = fileLength;
        this.rawJson = rawJson;
        this.createdDefault = createdDefault;
        this.loadedFromFile = loadedFromFile;
        this.parseError = parseError;
        this.fallbackFieldCount = fallbackFieldCount;
        this.errorMessage = errorMessage;
    }

    public static D3TuningConfig defaults() {
        return new D3TuningConfig(
                DEFAULT_JOY_DEADZONE_DP, DEFAULT_JOY_TRAVEL_DP, DEFAULT_JOY_INSTANT_RUN,
                DEFAULT_MENU_JOY_DEADZONE, DEFAULT_EVADE_SWIPE_DP, DEFAULT_EVADE_PULSE_MS, DEFAULT_MIN_TAP_PULSE_MS,
                DEFAULT_HUD_CAPTURE_ENABLED, DEFAULT_HUD_TILE_PX, DEFAULT_HUD_STRIDE_FRAMES,
                DEFAULT_HUD_ENTER_FRAMES, DEFAULT_HUD_LEAVE_FRAMES, null, 0,
                DEFAULT_DOCKED, DEFAULT_HIGH_QUALITY_EASU, DEFAULT_NATIVE_ASPECT_1610,
                DEFAULT_PIPE_WORKERS, DEFAULT_FU_FRAME_MS, DEFAULT_DISPLAY_PACE, DEFAULT_VSYNC,
                0L, 0L, null, false, false, false, 0, null);
    }

    /**
     * Loads {@code d3_tuning.json} from the D3 external game directory. If absent, writes a
     * formatted default JSON file first so users and scripts can inspect and edit it directly.
     */
    public static D3TuningConfig loadOrCreateDefault() {
        return loadOrCreateDefault(new File(FILE_PATH));
    }

    static D3TuningConfig loadOrCreateDefault(File file) {
        if (!file.exists()) {
            D3TuningConfig def = defaults();
            String json = def.toFormattedJson();
            boolean wrote = writeUtf8Atomic(file, json);
            long mtime = wrote && file.isFile() ? file.lastModified() : 0L;
            long len = wrote && file.isFile() ? file.length() : 0L;
            if (wrote) {
                Log.i(TAG, "Created default tuning config: " + file.getAbsolutePath());
            } else {
                Log.w(TAG, "Unable to write default tuning config (using in-memory defaults): " + file.getAbsolutePath());
            }
            return new D3TuningConfig(
                    def.joyDeadzoneDp, def.joyTravelDp, def.joyInstantRun,
                    def.menuJoyDeadzone, def.evadeSwipeDp, def.evadePulseMs, def.minTapPulseMs,
                    def.hudCaptureEnabled, def.hudTilePx, def.hudStrideFrames,
                    def.hudEnterFrames, def.hudLeaveFrames, null, 0,
                    def.docked, def.highQualityEasu, def.nativeAspect1610,
                    def.pipeWorkers, def.fuFrameMs, def.displayPace, def.vsync,
                    mtime, len, wrote ? json : null,
                    wrote, wrote, false, 0, wrote ? null : "external storage not writable");
        }
        return parseFromFile(file, defaults());
    }

    /**
     * Reloads {@code d3_tuning.json} if its {@code lastModified}, length, or contents changed
     * (or unconditionally when {@code force} is true). Returns {@code null} when unchanged and
     * {@code !force}. On syntax error, preserves {@code current} values with {@code parseError=true}.
     */
    public static D3TuningConfig reloadIfChanged(D3TuningConfig current, boolean force) {
        return reloadIfChanged(new File(FILE_PATH), current, force);
    }

    static D3TuningConfig reloadIfChanged(File file, D3TuningConfig current, boolean force) {
        D3TuningConfig base = current != null ? current : defaults();
        if (!file.exists()) {
            return loadOrCreateDefault(file);
        }
        long mtime = file.lastModified();
        long len = file.length();
        boolean metaChanged = (mtime != base.fileLastModifiedMs) || (len != base.fileLength);
        if (!force && !metaChanged) {
            // Also guard against same-second same-length edits on FUSE/sdcardfs (file is ~600B).
            String raw = readUtf8File(file);
            if (raw == null || raw.equals(base.rawJson)) {
                return null;
            }
            return parseRaw(raw, mtime, len, base, file);
        }
        return parseFromFile(file, base);
    }

    private static D3TuningConfig parseFromFile(File file, D3TuningConfig fallbackOnError) {
        long mtime = file.lastModified();
        long len = file.length();
        String raw = readUtf8File(file);
        if (raw == null) {
            return withError(fallbackOnError, mtime, len, "failed to read " + FILE_NAME);
        }
        return parseRaw(raw, mtime, len, fallbackOnError, file);
    }

    static D3TuningConfig parseRaw(String raw, long mtime, long len, D3TuningConfig fallbackOnError) {
        return parseRaw(raw, mtime, len, fallbackOnError, null);
    }

    private static D3TuningConfig parseRaw(String raw, long mtime, long len,
                                           D3TuningConfig fallbackOnError, File sourceFile) {
        try {
            Object parsed = Json.parse(raw);
            Map<String, Object> root = Json.object(parsed, FILE_NAME);
            int[] fallbacks = new int[1];
            int[] schemaIgnore = new int[1];
            int fileSchema = readInt(root, "schemaVersion", 1, 1, 100, schemaIgnore);

            float joyTravelDp = readFloat(root, "joyTravelDp", DEFAULT_JOY_TRAVEL_DP, 24.0f, 140.0f, fallbacks);
            float maxDeadzone = Math.min(40.0f, joyTravelDp * 0.8f);
            float joyDeadzoneDp = readFloat(root, "joyDeadzoneDp", DEFAULT_JOY_DEADZONE_DP, 0.0f, maxDeadzone, fallbacks);
            boolean joyInstantRun = readBool(root, "joyInstantRun", DEFAULT_JOY_INSTANT_RUN, fallbacks);
            float menuJoyDeadzone = readFloat(root, "menuJoyDeadzone", DEFAULT_MENU_JOY_DEADZONE, 0.0f, 0.50f, fallbacks);
            float evadeSwipeDp = readFloat(root, "evadeSwipeDp", DEFAULT_EVADE_SWIPE_DP, 6.0f, 80.0f, fallbacks);
            int evadePulseMs = readInt(root, "evadePulseMs", DEFAULT_EVADE_PULSE_MS, 40, 400, fallbacks);
            int minTapPulseMs = readInt(root, "minTapPulseMs", DEFAULT_MIN_TAP_PULSE_MS, 16, 250, fallbacks);

            boolean hudCaptureEnabled = readBool(root, "hudCaptureEnabled", DEFAULT_HUD_CAPTURE_ENABLED, fallbacks);
            int hudTilePx = readInt(root, "hudTilePx", DEFAULT_HUD_TILE_PX, 16, 128, fallbacks);
            int hudStrideFrames = readInt(root, "hudStrideFrames", DEFAULT_HUD_STRIDE_FRAMES, 1, 16, fallbacks);
            int hudEnterFrames = readInt(root, "hudEnterFrames", DEFAULT_HUD_ENTER_FRAMES, 1, 30, fallbacks);
            int hudLeaveFrames = readInt(root, "hudLeaveFrames", DEFAULT_HUD_LEAVE_FRAMES, 1, 60, fallbacks);

            // Auto-migrate untouched schema v1 hysteresis defaults (4/8 -> 2/2) while keeping user overrides.
            boolean migrated = false;
            if (fileSchema < SCHEMA_VERSION) {
                if (hudEnterFrames == LEGACY_V1_HUD_ENTER_FRAMES) {
                    hudEnterFrames = DEFAULT_HUD_ENTER_FRAMES;
                }
                if (hudLeaveFrames == LEGACY_V1_HUD_LEAVE_FRAMES) {
                    hudLeaveFrames = DEFAULT_HUD_LEAVE_FRAMES;
                }
                migrated = true;
            }

            float[] roisOverride = null;
            int roisCount = 0;
            if (root.containsKey("hudRoisOverride") && root.get("hudRoisOverride") != null) {
                float[] parsedRois = parseRoisOverride(root.get("hudRoisOverride"));
                if (parsedRois != null && parsedRois.length >= 4 && parsedRois.length % 4 == 0) {
                    roisOverride = parsedRois;
                    roisCount = parsedRois.length / 4;
                } else {
                    fallbacks[0]++;
                }
            }

            boolean docked = readBool(root, "docked", DEFAULT_DOCKED, fallbacks);
            boolean highQualityEasu = readBool(root, "highQualityEasu", DEFAULT_HIGH_QUALITY_EASU, fallbacks);
            boolean nativeAspect1610 = readBool(root, "nativeAspect1610", DEFAULT_NATIVE_ASPECT_1610, fallbacks);
            int pipeWorkers = readInt(root, "pipeWorkers", DEFAULT_PIPE_WORKERS, 1, 4, fallbacks);
            int fuFrameMs = readInt(root, "fuFrameMs", DEFAULT_FU_FRAME_MS, 1, 100, fallbacks);
            boolean displayPace = readBool(root, "displayPace", DEFAULT_DISPLAY_PACE, fallbacks);
            boolean vsync = readBool(root, "vsync", DEFAULT_VSYNC, fallbacks);

            D3TuningConfig cfg = new D3TuningConfig(
                    joyDeadzoneDp, joyTravelDp, joyInstantRun,
                    menuJoyDeadzone, evadeSwipeDp, evadePulseMs, minTapPulseMs,
                    hudCaptureEnabled, hudTilePx, hudStrideFrames,
                    hudEnterFrames, hudLeaveFrames, roisOverride, roisCount,
                    docked, highQualityEasu, nativeAspect1610,
                    pipeWorkers, fuFrameMs, displayPace, vsync,
                    mtime, len, raw,
                    false, true, false, fallbacks[0], null);
            if (migrated && sourceFile != null) {
                String upgradedJson = cfg.toFormattedJson();
                if (writeUtf8Atomic(sourceFile, upgradedJson)) {
                    long newMtime = sourceFile.isFile() ? sourceFile.lastModified() : mtime;
                    long newLen = sourceFile.isFile() ? sourceFile.length() : len;
                    Log.i(TAG, "Migrated " + FILE_NAME + " schema v" + fileSchema + " -> v" + SCHEMA_VERSION
                            + " (enter=" + hudEnterFrames + ", leave=" + hudLeaveFrames + ")");
                    return new D3TuningConfig(
                            joyDeadzoneDp, joyTravelDp, joyInstantRun,
                            menuJoyDeadzone, evadeSwipeDp, evadePulseMs, minTapPulseMs,
                            hudCaptureEnabled, hudTilePx, hudStrideFrames,
                            hudEnterFrames, hudLeaveFrames, roisOverride, roisCount,
                            docked, highQualityEasu, nativeAspect1610,
                            pipeWorkers, fuFrameMs, displayPace, vsync,
                            newMtime, newLen, upgradedJson,
                            false, true, false, fallbacks[0], null);
                }
            }
            return cfg;
        } catch (Throwable t) {
            Log.w(TAG, "Invalid " + FILE_NAME + " (keeping previous/default config): " + t.getMessage());
            return withError(fallbackOnError, mtime, len, t.getMessage() != null ? t.getMessage() : "JSON parse error");
        }
    }

    private static D3TuningConfig withError(D3TuningConfig keep, long mtime, long len, String msg) {
        D3TuningConfig k = keep != null ? keep : defaults();
        return new D3TuningConfig(
                k.joyDeadzoneDp, k.joyTravelDp, k.joyInstantRun,
                k.menuJoyDeadzone, k.evadeSwipeDp, k.evadePulseMs, k.minTapPulseMs,
                k.hudCaptureEnabled, k.hudTilePx, k.hudStrideFrames,
                k.hudEnterFrames, k.hudLeaveFrames,
                k.hudRoisOverride != null ? k.hudRoisOverride.clone() : null, k.hudRoisOverrideCount,
                k.docked, k.highQualityEasu, k.nativeAspect1610,
                k.pipeWorkers, k.fuFrameMs, k.displayPace, k.vsync,
                mtime, len, k.rawJson,
                false, false, true, 0, msg);
    }

    public boolean hasEngineDiff(D3TuningConfig other) {
        if (other == null) return false;
        return docked != other.docked
                || highQualityEasu != other.highQualityEasu
                || nativeAspect1610 != other.nativeAspect1610
                || pipeWorkers != other.pipeWorkers
                || fuFrameMs != other.fuFrameMs
                || displayPace != other.displayPace
                || vsync != other.vsync;
    }

    /** Returns a copy with updated docked/highQualityEasu flag and persists it to d3_tuning.json. */
    public D3TuningConfig persistEngineBoolean(String key, boolean value) {
        boolean nextDocked = "docked".equals(key) ? value : docked;
        boolean nextEasu = "highQualityEasu".equals(key) ? value : highQualityEasu;
        D3TuningConfig updated = new D3TuningConfig(
                joyDeadzoneDp, joyTravelDp, joyInstantRun,
                menuJoyDeadzone, evadeSwipeDp, evadePulseMs, minTapPulseMs,
                hudCaptureEnabled, hudTilePx, hudStrideFrames,
                hudEnterFrames, hudLeaveFrames,
                hudRoisOverride != null ? hudRoisOverride.clone() : null, hudRoisOverrideCount,
                nextDocked, nextEasu, nativeAspect1610,
                pipeWorkers, fuFrameMs, displayPace, vsync,
                0L, 0L, null, false, true, false, 0, null);
        String json = updated.toFormattedJson();
        File file = new File(FILE_PATH);
        boolean wrote = writeUtf8Atomic(file, json);
        long mtime = wrote && file.isFile() ? file.lastModified() : fileLastModifiedMs;
        long len = wrote && file.isFile() ? file.length() : fileLength;
        return new D3TuningConfig(
                updated.joyDeadzoneDp, updated.joyTravelDp, updated.joyInstantRun,
                updated.menuJoyDeadzone, updated.evadeSwipeDp, updated.evadePulseMs, updated.minTapPulseMs,
                updated.hudCaptureEnabled, updated.hudTilePx, updated.hudStrideFrames,
                updated.hudEnterFrames, updated.hudLeaveFrames,
                updated.hudRoisOverride, updated.hudRoisOverrideCount,
                updated.docked, updated.highQualityEasu, updated.nativeAspect1610,
                updated.pipeWorkers, updated.fuFrameMs, updated.displayPace, updated.vsync,
                mtime, len, wrote ? json : rawJson,
                false, wrote, false, 0, null);
    }

    public float[] copyHudRoisOverride() {
        return hudRoisOverride != null ? hudRoisOverride.clone() : null;
    }

    public String toFormattedJson() {
        StringBuilder sb = new StringBuilder(1024);
        sb.append("{\n");
        sb.append("  \"schemaVersion\": ").append(SCHEMA_VERSION).append(",\n");
        sb.append("  \"joyDeadzoneDp\": ").append(fmtFloat(joyDeadzoneDp)).append(",\n");
        sb.append("  \"joyTravelDp\": ").append(fmtFloat(joyTravelDp)).append(",\n");
        sb.append("  \"joyInstantRun\": ").append(joyInstantRun).append(",\n");
        sb.append("  \"menuJoyDeadzone\": ").append(fmtFloat(menuJoyDeadzone)).append(",\n");
        sb.append("  \"evadeSwipeDp\": ").append(fmtFloat(evadeSwipeDp)).append(",\n");
        sb.append("  \"evadePulseMs\": ").append(evadePulseMs).append(",\n");
        sb.append("  \"minTapPulseMs\": ").append(minTapPulseMs).append(",\n");
        sb.append("  \"hudCaptureEnabled\": ").append(hudCaptureEnabled).append(",\n");
        sb.append("  \"hudTilePx\": ").append(hudTilePx).append(",\n");
        sb.append("  \"hudStrideFrames\": ").append(hudStrideFrames).append(",\n");
        sb.append("  \"hudEnterFrames\": ").append(hudEnterFrames).append(",\n");
        sb.append("  \"hudLeaveFrames\": ").append(hudLeaveFrames).append(",\n");
        sb.append("  \"hudRoisOverride\": ");
        if (hudRoisOverride == null || hudRoisOverrideCount <= 0) {
            sb.append("null,\n");
        } else {
            sb.append("[\n");
            for (int i = 0; i < hudRoisOverrideCount; i++) {
                int o = i * 4;
                sb.append("    [")
                        .append(fmtUv(hudRoisOverride[o])).append(", ")
                        .append(fmtUv(hudRoisOverride[o + 1])).append(", ")
                        .append(fmtUv(hudRoisOverride[o + 2])).append(", ")
                        .append(fmtUv(hudRoisOverride[o + 3])).append("]");
                if (i + 1 < hudRoisOverrideCount) sb.append(",");
                sb.append("\n");
            }
            sb.append("  ],\n");
        }
        sb.append("  \"docked\": ").append(docked).append(",\n");
        sb.append("  \"highQualityEasu\": ").append(highQualityEasu).append(",\n");
        sb.append("  \"nativeAspect1610\": ").append(nativeAspect1610).append(",\n");
        sb.append("  \"pipeWorkers\": ").append(pipeWorkers).append(",\n");
        sb.append("  \"fuFrameMs\": ").append(fuFrameMs).append(",\n");
        sb.append("  \"displayPace\": ").append(displayPace).append(",\n");
        sb.append("  \"vsync\": ").append(vsync).append("\n");
        sb.append("}\n");
        return sb.toString();
    }

    public String formatLogLine(String source) {
        return String.format(Locale.US,
                "[%s] touch(dz=%.1f travel=%.1f instantRun=%s menuDz=%.2f evadeSwipe=%.1f evadeMs=%d minTapMs=%d) "
                        + "hud(on=%s tile=%d stride=%d enter=%d leave=%d roisOverride=%d) "
                        + "engine(docked=%s easu=%s aspect1610=%s pipeWorkers=%d fuFrameMs=%d pace=%s vsync=%s)"
                        + "%s",
                source,
                joyDeadzoneDp, joyTravelDp, joyInstantRun, menuJoyDeadzone, evadeSwipeDp, evadePulseMs, minTapPulseMs,
                hudCaptureEnabled, hudTilePx, hudStrideFrames, hudEnterFrames, hudLeaveFrames, hudRoisOverrideCount,
                docked, highQualityEasu, nativeAspect1610, pipeWorkers, fuFrameMs, displayPace, vsync,
                parseError ? (" ERROR=" + errorMessage)
                        : (fallbackFieldCount > 0 ? (" clamped/fallback=" + fallbackFieldCount) : ""));
    }

    public String formatToastSummary(boolean engineChanged) {
        if (parseError) {
            return "d3_tuning.json 解析失败，已保留原参数：" + errorMessage;
        }
        String base = String.format(Locale.US,
                "d3_tuning.json 已热重载：dz=%.1f travel=%.0f run=%s | HUD=%s %dpx/%df",
                joyDeadzoneDp, joyTravelDp, joyInstantRun ? "瞬跑" : "线性",
                hudCaptureEnabled ? "开" : "关", hudTilePx, hudStrideFrames);
        if (fallbackFieldCount > 0) {
            base += "（" + fallbackFieldCount + "项越界回退）";
        }
        if (engineChanged) {
            base += "；引擎项重启生效";
        }
        return base;
    }

    private static float readFloat(Map<String, Object> map, String key, float def, float min, float max, int[] fallbacks) {
        if (!map.containsKey(key)) return def;
        Object v = map.get(key);
        if (!(v instanceof Number)) {
            fallbacks[0]++;
            return def;
        }
        float f = ((Number) v).floatValue();
        if (!Float.isFinite(f)) {
            fallbacks[0]++;
            return def;
        }
        if (f < min || f > max) {
            fallbacks[0]++;
            return Math.max(min, Math.min(max, f));
        }
        return f;
    }

    private static int readInt(Map<String, Object> map, String key, int def, int min, int max, int[] fallbacks) {
        if (!map.containsKey(key)) return def;
        Object v = map.get(key);
        if (!(v instanceof Number)) {
            fallbacks[0]++;
            return def;
        }
        double d = ((Number) v).doubleValue();
        if (!Double.isFinite(d)) {
            fallbacks[0]++;
            return def;
        }
        int iv = (int) Math.round(d);
        if (iv < min || iv > max) {
            fallbacks[0]++;
            return Math.max(min, Math.min(max, iv));
        }
        return iv;
    }

    private static boolean readBool(Map<String, Object> map, String key, boolean def, int[] fallbacks) {
        if (!map.containsKey(key)) return def;
        Object v = map.get(key);
        if (v instanceof Boolean) return (Boolean) v;
        fallbacks[0]++;
        return def;
    }

    /**
     * Parses {@code hudRoisOverride}: supports
     * <ol>
     *   <li>List of 1..10 four-element lists {@code [[u0,v0,u1,v1], ...]}</li>
     *   <li>Flat list of {@code 4*N} numbers (1 <= N <= 10)</li>
     * </ol>
     */
    @SuppressWarnings("unchecked")
    private static float[] parseRoisOverride(Object val) {
        if (!(val instanceof List)) return null;
        List<Object> list = (List<Object>) val;
        if (list.isEmpty()) return null;

        Object first = list.get(0);
        if (first instanceof List) {
            int count = list.size();
            if (count > 10) return null;
            float[] out = new float[count * 4];
            for (int i = 0; i < count; i++) {
                Object elem = list.get(i);
                if (!(elem instanceof List)) return null;
                List<Object> rect = (List<Object>) elem;
                if (rect.size() != 4) return null;
                if (!fillRect(out, i * 4, rect.get(0), rect.get(1), rect.get(2), rect.get(3))) return null;
            }
            return out;
        }
        if (first instanceof Number) {
            if (list.size() % 4 != 0) return null;
            int count = list.size() / 4;
            if (count < 1 || count > 10) return null;
            float[] out = new float[count * 4];
            for (int i = 0; i < count; i++) {
                int o = i * 4;
                if (!fillRect(out, o, list.get(o), list.get(o + 1), list.get(o + 2), list.get(o + 3))) return null;
            }
            return out;
        }
        return null;
    }

    private static boolean fillRect(float[] out, int off, Object o0, Object o1, Object o2, Object o3) {
        if (!(o0 instanceof Number) || !(o1 instanceof Number)
                || !(o2 instanceof Number) || !(o3 instanceof Number)) return false;
        float u0 = ((Number) o0).floatValue();
        float v0 = ((Number) o1).floatValue();
        float u1 = ((Number) o2).floatValue();
        float v1 = ((Number) o3).floatValue();
        if (!Float.isFinite(u0) || !Float.isFinite(v0) || !Float.isFinite(u1) || !Float.isFinite(v1)) return false;
        u0 = Math.max(0f, Math.min(1f, u0));
        v0 = Math.max(0f, Math.min(1f, v0));
        u1 = Math.max(0f, Math.min(1f, u1));
        v1 = Math.max(0f, Math.min(1f, v1));
        if (u1 <= u0 || v1 <= v0) return false;
        out[off] = u0;
        out[off + 1] = v0;
        out[off + 2] = u1;
        out[off + 3] = v1;
        return true;
    }

    private static String fmtFloat(float v) {
        if (Math.abs(v - Math.rint(v)) < 1e-4f) {
            return String.format(Locale.US, "%.1f", v);
        }
        String s = String.format(Locale.US, "%.3f", v);
        while (s.endsWith("0") && !s.endsWith(".0")) s = s.substring(0, s.length() - 1);
        return s;
    }

    private static String fmtUv(float v) {
        return String.format(Locale.US, "%.5f", v);
    }

    private static String readUtf8File(File file) {
        if (file == null || !file.isFile() || !file.canRead()) return null;
        long len = file.length();
        if (len <= 0L || len > MAX_JSON_BYTES) return null;
        try (FileInputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) len);
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > MAX_JSON_BYTES) return null;
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean writeUtf8Atomic(File target, String content) {
        try {
            File dir = target.getParentFile();
            if (dir != null && !dir.exists() && !dir.mkdirs()) return false;
            File tmp = new File(dir, target.getName() + ".tmp");
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            try (FileOutputStream fos = new FileOutputStream(tmp, false)) {
                fos.write(bytes);
                fos.getFD().sync();
            }
            if (!tmp.renameTo(target)) {
                try (FileOutputStream fos = new FileOutputStream(target, false)) {
                    fos.write(bytes);
                    fos.getFD().sync();
                }
                tmp.delete();
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
