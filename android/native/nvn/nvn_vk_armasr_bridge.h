// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 S2Arm contributors
// Arm Accuracy Super Resolution（Arm ASR / FSR2，MIT）实验桥（仅 Android 实验分支）。
// 后端 C 文件只看到这个 C ABI；Arm ASR 的 C++ 泛型库与内部 Vulkan 后端在 nvn_vk_armasr_bridge.cpp 里。
#pragma once

#include <stdint.h>
#include <vulkan/vulkan.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct s2a_armasr_params {
    uint32_t render_w, render_h, display_w, display_h;
    float jitter[2];
    float motion_scale[2];
    float pre_exposure;
    float frame_time_ms;
    float camera_near, camera_far, camera_fov_vertical;
    uint32_t reset;
    int vk_fmt_color, vk_fmt_depth, vk_fmt_motion, vk_fmt_output;
} s2a_armasr_params;

// 在回放线程调用：建 / 检查 Arm ASR 上下文（按 render/display 尺寸固定；尺寸变化返回 0，由回放层回落）。
int s2a_armasr_prepare(VkDevice device, VkPhysicalDevice physical, PFN_vkGetDeviceProcAddr gdpa,
                       uint32_t render_w, uint32_t render_h, uint32_t display_w, uint32_t display_h);

// 必须由回放后端的两级录制线程（vk_dq_call 回调）调用：把 FSR2 全部 pass 录进 cb。
// 返回 1 = 已录制；0 = 输入格式不支持 / 派发失败（已打红/黄行）。
int s2a_armasr_record(VkCommandBuffer cb, VkImage color, VkImage depth, VkImage motion, VkImage output,
                      const s2a_armasr_params *p);

// 后端关闭时调（调用方保证 GPU 已空闲）。
void s2a_armasr_release(void);

#ifdef __cplusplus
}
#endif
