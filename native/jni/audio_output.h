// SPDX-License-Identifier: AGPL-3.0-only
//
// Oboe 音訊輸出。改自 chiaki-ng android/app/src/main/cpp/audio-output.h，
// 額外加上靜音旗標、「緩衝過深就把最舊的資料丟到剩目標深度」的 drop-oldest 處理、
// 啟動預充，以及 stream 出錯後由生產端執行緒重開（見 audio_output.cpp）。

#ifndef REMOTEPAD_AUDIO_OUTPUT_H
#define REMOTEPAD_AUDIO_OUTPUT_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#include <chiaki/log.h>

#ifdef __cplusplus
extern "C" {
#endif

void *rp_audio_output_new(ChiakiLog *log);
void rp_audio_output_free(void *audio_output);
/**
 * 串流開始或格式改變時呼叫；會（重新）開啟並啟動 Oboe stream，
 * 順便依 channels／rate 重算緩衝的目標深度與上限、清空環並重置啟動預充，
 * 並把錯誤重開的次數上限重新計。
 */
void rp_audio_output_settings(uint32_t channels, uint32_t rate, void *audio_output);
/**
 * Opus 解碼出來的 PCM。
 *
 * [samples_count] 是**含所有聲道的 int16 總數**，呼叫端負責把解碼器回報的每聲道樣本數
 * 換算過來（見 jni_session.c 的 rp_audio_frame_cb）：這裡直接乘 sizeof(int16_t) 當位元組數，
 * 少乘聲道數就會只推入一半的音訊。
 *
 * 這是生產端執行緒的唯一入口，所以 stream 出錯後的重開也掛在這裡：
 * 每一幀先檢查錯誤回呼有沒有舉手，有就持鎖用上一次的格式重開（最多連續 [3] 次）。
 */
void rp_audio_output_frame(int16_t *buf, size_t samples_count, void *audio_output);
void rp_audio_output_set_muted(void *audio_output, bool muted);

#ifdef __cplusplus
}
#endif

#endif // REMOTEPAD_AUDIO_OUTPUT_H
