// SPDX-License-Identifier: AGPL-3.0-only
//
// 遊戲聲的 PCM 分路（docs/28 §7.4 第 1 點）：rp_audio_frame_cb 在本地靜音與 Oboe 之前
// 把解碼後的 PCM 多寫一份到這裡，直播的混音執行緒透過 JNI 用 direct ByteBuffer 取走。
//
// 執行緒（單寫單讀）：
// - 生產端：會話的音訊執行緒（opus decoder 的 settings／frame 回呼，兩者同一條執行緒）。
// - 消費端：Kotlin 的混音執行緒，經 sessionReadAudioTap 進來。開關也從 Kotlin 端呼叫；
//   RemoteSession 的 lock 保證開關與讀取不會同時跑、也不會跟 sessionFree 重疊。
//
// 「開著沒開著」的旗標不在這裡，在 jni_session.c 的 RpSession.tap_enabled：熱路徑關著時只做
// 那一次 atomic 讀取，連這個檔的函式都不進來。

#ifndef REMOTEPAD_AUDIO_TAP_H
#define REMOTEPAD_AUDIO_TAP_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/** 只配置控制結構（幾十個位元組）；約 1 秒的環形緩衝等第一次打開分路才配置。 */
void *rp_audio_tap_new(void);

/** 只能在生產端確定停了之後呼叫（chiaki_session_fini 之後）。 */
void rp_audio_tap_free(void *tap);

/** 生產端：主機送來新的音訊格式。順便請消費端把環裡舊格式的資料清掉。 */
void rp_audio_tap_settings(void *tap, uint32_t channels, uint32_t rate);

/**
 * 準備打開分路：必要時配置環形緩衝（不在熱路徑上），並請消費端在下一次讀取時清空環。
 * 回傳 false 表示配置失敗，呼叫端不可以把 tap_enabled 設成 true。
 */
bool rp_audio_tap_prepare_enable(void *tap);

/**
 * 生產端：多寫一份 PCM。[samples_total] 是含所有聲道的 int16 總數（與 rp_audio_output_frame 相同）。
 * 不阻塞、不配置記憶體；環滿了就整幀丟掉並記數，不做半包寫入（會打亂聲道對齊）。
 * 呼叫端要先確認 tap_enabled 為 true（見 jni_session.c）。
 */
void rp_audio_tap_frame(void *tap, const int16_t *buf, size_t samples_total);

/**
 * 消費端：最多拷 [max_bytes] 個位元組到 [dst]，回傳實際拷了幾個，一定是 `2 * channels` 的倍數。
 * 還沒收到格式或環還沒配置時回 0。
 */
size_t rp_audio_tap_read(void *tap, uint8_t *dst, size_t max_bytes);

#ifdef __cplusplus
}
#endif

#endif // REMOTEPAD_AUDIO_TAP_H
