// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 S2Arm contributors
// Arm ASR（Arm Accuracy Super Resolution，MIT）泛型库的 Vulkan 后端接入（实验分支）。
// 预编译 FSR2 着色器是 16bit（SPIR-V Float16 + Int16），要求设备启用 VK_KHR_shader_float16_int8 / shaderFloat16。
#include "nvn_vk_armasr_bridge.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdarg.h>
#include <pthread.h>

#include <host/ffxm_fsr2.h>
#include <host/backends/vk/ffxm_vk.h>
#include <host/ffxm_util.h>
#include <nvn_plat.h>

using namespace arm;

// 打包校验用的标记：libs2arm_android.so 里带上这串字符串就要求 APK 带 assets/licenses/arm-asr-MIT.txt。
__attribute__((used, retain)) static const char k_arm_asr_license_marker[] = "S2ARM_ARM_ASR_mit";

namespace {

struct armasr_state {
    FfxmFsr2Context *ctx;
    FfxmInterface iface;
    void *scratch;
    size_t scratch_size;
    VkDevice device;
    VkPhysicalDevice physical;
    uint32_t render_w, render_h, display_w, display_h;
    int inited;
    int created;
    int failed;
    uint64_t count;
};

armasr_state g_asr;
pthread_mutex_t g_asr_mu = PTHREAD_MUTEX_INITIALIZER;

void asr_note(int level, const char *fmt, ...) {
    char b[320];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(b, sizeof b, fmt, ap);
    va_end(ap);
    nvn_plat_log(level, "armasr", b);
}

void asr_message(FfxmMsgType type, const wchar_t *msg) {
    char b[320];
    size_t i = 0;
    if (msg) {
        for (; msg[i] && i + 1 < sizeof b; i++) {
            wchar_t c = msg[i];
            b[i] = (c >= 32 && c < 127) ? (char)c : '?';
        }
    }
    b[i] = 0;
    asr_note(type == FFXM_MESSAGE_TYPE_ERROR ? NVN_PLAT_LOG_RED : NVN_PLAT_LOG_WARN, "Arm ASR 报：%s", b);
}

FfxmSurfaceFormat map_format(int vkfmt) {
    switch ((VkFormat)vkfmt) {
    case VK_FORMAT_R16G16B16A16_SFLOAT: return FFXM_SURFACE_FORMAT_R16G16B16A16_FLOAT;
    case VK_FORMAT_B10G11R11_UFLOAT_PACK32: return FFXM_SURFACE_FORMAT_R11G11B10_FLOAT;
    case VK_FORMAT_R16G16_SFLOAT: return FFXM_SURFACE_FORMAT_R16G16_FLOAT;
    case VK_FORMAT_R32_SFLOAT:
    case VK_FORMAT_D32_SFLOAT: return FFXM_SURFACE_FORMAT_R32_FLOAT;
    case VK_FORMAT_R8G8B8A8_UNORM: return FFXM_SURFACE_FORMAT_R8G8B8A8_UNORM;
    default: return FFXM_SURFACE_FORMAT_UNKNOWN;
    }
}

FfxmResource make_resource(VkImage img, FfxmSurfaceFormat fmt, uint32_t w, uint32_t h, FfxmResourceUsage usage) {
    FfxmResourceDescription d = {};
    d.type = FFXM_RESOURCE_TYPE_TEXTURE2D;
    d.format = fmt;
    d.width = w;
    d.height = h;
    d.depth = 1;
    d.mipCount = 1;
    d.flags = FFXM_RESOURCE_FLAGS_NONE;
    d.usage = usage;
    return arm::ffxmGetResourceVK(reinterpret_cast<void *>(img), d, nullptr, FFXM_RESOURCE_STATE_GENERIC_READ);
}

void destroy_locked(void) {
    if (g_asr.ctx) {
        if (g_asr.created) arm::ffxmFsr2ContextDestroy(g_asr.ctx);
        free(g_asr.ctx);
        g_asr.ctx = nullptr;
    }
    g_asr.created = 0;
    if (g_asr.scratch) {
        free(g_asr.scratch);
        g_asr.scratch = nullptr;
    }
    g_asr.scratch_size = 0;
    g_asr.inited = 0;
    g_asr.render_w = g_asr.render_h = g_asr.display_w = g_asr.display_h = 0;
    g_asr.count = 0;
}

int init_locked(VkDevice device, VkPhysicalDevice physical, PFN_vkGetDeviceProcAddr gdpa,
                uint32_t rw, uint32_t rh, uint32_t dw, uint32_t dh) {
    if (g_asr.failed) return 0;
    if (g_asr.inited) {
        if (g_asr.render_w != rw || g_asr.render_h != rh || g_asr.display_w != dw || g_asr.display_h != dh) {
            asr_note(NVN_PLAT_LOG_WARN, "Arm ASR 上下文已按 %ux%u -> %ux%u 建好，%ux%u -> %ux%u 不重建，本帧回落",
                     g_asr.render_w, g_asr.render_h, g_asr.display_w, g_asr.display_h, rw, rh, dw, dh);
            return 0;
        }
        return 1;
    }
    g_asr.device = device;
    g_asr.physical = physical;
    g_asr.ctx = static_cast<FfxmFsr2Context *>(calloc(1, sizeof(FfxmFsr2Context)));
    if (!g_asr.ctx) { g_asr.failed = 1; asr_note(NVN_PLAT_LOG_RED, "Arm ASR 上下文结构分配失败"); return 0; }
    g_asr.scratch_size = arm::ffxmGetScratchMemorySizeVK(physical, 1);
    if (!g_asr.scratch_size || posix_memalign(&g_asr.scratch, 64, (g_asr.scratch_size + 63u) & ~(size_t)63u) != 0 || !g_asr.scratch) {
        g_asr.failed = 1; destroy_locked();
        asr_note(NVN_PLAT_LOG_RED, "Arm ASR 后备内存分配失败（需 %zu 字节）", g_asr.scratch_size);
        return 0;
    }
    memset(g_asr.scratch, 0, g_asr.scratch_size);
    VkDeviceContext vdc = {};
    vdc.vkDevice = device;
    vdc.vkPhysicalDevice = physical;
    vdc.vkDeviceProcAddr = gdpa;
    FfxmDevice fdev = arm::ffxmGetDeviceVK(&vdc);
    memset(&g_asr.iface, 0, sizeof g_asr.iface);
    FfxmErrorCode e = arm::ffxmGetInterfaceVK(&g_asr.iface, fdev, g_asr.scratch, g_asr.scratch_size, 1);
    if (e != FFXM_OK) {
        g_asr.failed = 1; destroy_locked();
        asr_note(NVN_PLAT_LOG_RED, "Arm ASR Vulkan 接口建立失败（错误码 %d）", (int)e);
        return 0;
    }
    FfxmFsr2ContextDescription cd = {};
    cd.qualityMode = FFXM_FSR2_SHADER_QUALITY_MODE_PERFORMANCE;
    cd.flags = FFXM_FSR2_ENABLE_HIGH_DYNAMIC_RANGE | FFXM_FSR2_ENABLE_DEPTH_INVERTED | FFXM_FSR2_ENABLE_AUTO_EXPOSURE;
    cd.maxRenderSize.width = rw;
    cd.maxRenderSize.height = rh;
    cd.displaySize.width = dw;
    cd.displaySize.height = dh;
    cd.backendInterface = g_asr.iface;
    cd.fpMessage = asr_message;
    e = arm::ffxmFsr2ContextCreate(g_asr.ctx, &cd);
    if (e != FFXM_OK) {
        g_asr.failed = 1; destroy_locked();
        asr_note(NVN_PLAT_LOG_RED, "Arm ASR 上下文创建失败（错误码 %d）", (int)e);
        return 0;
    }
    g_asr.created = 1;
    g_asr.inited = 1;
    g_asr.render_w = rw; g_asr.render_h = rh;
    g_asr.display_w = dw; g_asr.display_h = dh;
    g_asr.count = 0;
    asr_note(NVN_PLAT_LOG_INFO, "Arm ASR 上下文已建：Performance / HDR / 反向深度 / 自动曝光，%ux%u → %ux%u，scratch %zu KiB",
             rw, rh, dw, dh, g_asr.scratch_size / 1024);
    return 1;
}

} // namespace

extern "C" int s2a_armasr_prepare(VkDevice device, VkPhysicalDevice physical, PFN_vkGetDeviceProcAddr gdpa,
                                  uint32_t render_w, uint32_t render_h, uint32_t display_w, uint32_t display_h) {
    if (!device || !physical || !render_w || !render_h || !display_w || !display_h) return 0;
    pthread_mutex_lock(&g_asr_mu);
    const int ok = init_locked(device, physical, gdpa, render_w, render_h, display_w, display_h);
    pthread_mutex_unlock(&g_asr_mu);
    return ok;
}

extern "C" int s2a_armasr_record(VkCommandBuffer cb, VkImage color, VkImage depth, VkImage motion, VkImage output,
                                 const s2a_armasr_params *p) {
    if (!cb || !p || !color || !depth || !motion || !output) return 0;
    pthread_mutex_lock(&g_asr_mu);
    if (!g_asr.inited) { pthread_mutex_unlock(&g_asr_mu); return 0; }
    const FfxmSurfaceFormat fc = map_format(p->vk_fmt_color);
    const FfxmSurfaceFormat fd = map_format(p->vk_fmt_depth);
    const FfxmSurfaceFormat fm = map_format(p->vk_fmt_motion);
    const FfxmSurfaceFormat fo = map_format(p->vk_fmt_output);
    if (fc == FFXM_SURFACE_FORMAT_UNKNOWN || fd == FFXM_SURFACE_FORMAT_UNKNOWN ||
        fm == FFXM_SURFACE_FORMAT_UNKNOWN || fo == FFXM_SURFACE_FORMAT_UNKNOWN) {
        asr_note(NVN_PLAT_LOG_WARN, "Arm ASR 输入格式不支持：色 %d 深 %d 运动 %d 出 %d",
                 p->vk_fmt_color, p->vk_fmt_depth, p->vk_fmt_motion, p->vk_fmt_output);
        pthread_mutex_unlock(&g_asr_mu);
        return 0;
    }
    FfxmFsr2DispatchDescription d = {};
    d.commandList = arm::ffxmGetCommandListVK(cb);
    d.color = make_resource(color, fc, p->render_w, p->render_h, FFXM_RESOURCE_USAGE_READ_ONLY);
    d.depth = make_resource(depth, fd, p->render_w, p->render_h, FFXM_RESOURCE_USAGE_DEPTHTARGET);
    d.motionVectors = make_resource(motion, fm, p->render_w, p->render_h, FFXM_RESOURCE_USAGE_READ_ONLY);
    d.output = make_resource(output, fo, p->display_w, p->display_h, FFXM_RESOURCE_USAGE_RENDERTARGET);
    d.jitterOffset.x = p->jitter[0];
    d.jitterOffset.y = p->jitter[1];
    d.motionVectorScale.x = p->motion_scale[0];
    d.motionVectorScale.y = p->motion_scale[1];
    d.renderSize.width = p->render_w;
    d.renderSize.height = p->render_h;
    d.enableSharpening = false;
    d.sharpness = 0.0f;
    d.frameTimeDelta = p->frame_time_ms >= 1.0f ? p->frame_time_ms : 33.33f;
    d.preExposure = p->pre_exposure > 0.0f ? p->pre_exposure : 1.0f;
    d.reset = p->reset != 0;
    d.cameraNear = p->camera_near;
    d.cameraFar = p->camera_far;
    d.cameraFovAngleVertical = p->camera_fov_vertical;
    d.viewSpaceToMetersFactor = 1.0f;
    FfxmErrorCode e = arm::ffxmFsr2ContextDispatch(g_asr.ctx, &d);
    if (e != FFXM_OK) {
        asr_note(NVN_PLAT_LOG_RED, "Arm ASR 派发失败（错误码 %d，第 %llu 帧）", (int)e, (unsigned long long)g_asr.count);
        pthread_mutex_unlock(&g_asr_mu);
        return 0;
    }
    g_asr.count++;
    pthread_mutex_unlock(&g_asr_mu);
    return 1;
}

extern "C" void s2a_armasr_release(void) {
    pthread_mutex_lock(&g_asr_mu);
    if (g_asr.inited || g_asr.ctx || g_asr.scratch) {
        destroy_locked();
        g_asr.failed = 0;
        asr_note(NVN_PLAT_LOG_INFO, "Arm ASR 上下文已释放");
    }
    pthread_mutex_unlock(&g_asr_mu);
}
