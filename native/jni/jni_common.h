// SPDX-License-Identifier: AGPL-3.0-only
//
// JNI 共用層：JavaVM、每執行緒 JNIEnv 快取、字串與位元組陣列工具、全域 log，
// 以及在 JNI_OnLoad 一次性快取好的所有 class / method / field id。
//
// 為什麼要在 JNI_OnLoad 快取：回呼都發生在 native 自己建立的執行緒上，
// 那些執行緒的 class loader 是 system loader，FindClass 找不到 app 的類別。

#ifndef REMOTEPAD_JNI_COMMON_H
#define REMOTEPAD_JNI_COMMON_H

#include <jni.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#include <chiaki/log.h>
#include <chiaki/regist.h>

#ifdef __cplusplus
extern "C" {
#endif

#define RP_JNI_VERSION JNI_VERSION_1_6
#define RP_PKG "com/dylan/remotepad/core/session/jni"
#define RP_FN(name) Java_com_dylan_remotepad_core_session_jni_ChiakiNative_##name

typedef struct rp_jni_ids_t
{
	// CreateResult
	jfieldID create_result_error_code;
	jfieldID create_result_ptr;

	// NativeLogSink
	jmethodID log_on_log;

	// NativeDiscoveredHost / NativeDiscoveryCallback
	jclass discovered_host_class;
	jmethodID discovered_host_ctor;
	jmethodID discovery_on_hosts_updated;

	// NativeRegisteredHost / NativeRegistCallback
	jclass registered_host_class;
	jmethodID registered_host_ctor;
	jmethodID regist_on_finished;

	// NativeHolepunchDevice
	jclass holepunch_device_class;
	jmethodID holepunch_device_ctor;

	// NativeConnectInfo
	jfieldID ci_ps5;
	jfieldID ci_host;
	jfieldID ci_regist_key;
	jfieldID ci_morning;
	jfieldID ci_width;
	jfieldID ci_height;
	jfieldID ci_max_fps;
	jfieldID ci_bitrate;
	jfieldID ci_codec;
	jfieldID ci_video_profile_auto_downgrade;
	jfieldID ci_enable_dualsense;
	jfieldID ci_disable_audio_video;
	jfieldID ci_auto_regist;
	jfieldID ci_psn_account_id;
	jfieldID ci_packet_loss_max;
	jfieldID ci_enable_idr_on_fec_failure;
	/** 已經打通的 ChiakiHolepunchSession 指標；0 表示走區網直連（07 §3.2）。 */
	jfieldID ci_holepunch_ptr;

	// NativeSessionCallback
	jmethodID s_on_connected;
	jmethodID s_on_login_pin_request;
	jmethodID s_on_quit;
	jmethodID s_on_rumble;
	jmethodID s_on_trigger_effects;
	jmethodID s_on_led_color;
	jmethodID s_on_player_index;
	jmethodID s_on_motion_reset;
	jmethodID s_on_intensity;
	jmethodID s_on_nickname_received;
	jmethodID s_on_video_fec_failure;
	jmethodID s_on_video_sample;
	jmethodID s_on_audio_settings;
	/** DATA 通道的打洞進度（chiaki-lib 內部做的兩次回報）。 */
	jmethodID s_on_holepunch;
	/** 免 PIN 註冊成功（auto_regist 會話的 CHIAKI_EVENT_REGIST，16 §4）。 */
	jmethodID s_on_auto_registered;
	/** 主機畫面暫時不能串流／恢復（ctrl 的 display sink，27 A3）。 */
	jmethodID s_on_cant_display;
} RpJniIds;

extern JavaVM *rp_vm;
extern ChiakiLog rp_log;
extern RpJniIds rp_ids;

/**
 * 取得目前執行緒的 JNIEnv。native 執行緒第一次呼叫時 attach，
 * 並登記 pthread key，執行緒結束時自動 detach（不要每次回呼都 attach / detach）。
 */
JNIEnv *rp_env(void);

/** 有 pending exception 就記到 log 並清掉；回傳是否曾發生例外。 */
bool rp_check_exception(JNIEnv *env, const char *where);

/** NewStringUTF 的安全版：null 回 NULL，非 ASCII 位元組換成 '?'，避免非法 modified UTF-8。 */
jstring rp_new_string(JNIEnv *env, const char *str);

jbyteArray rp_new_byte_array(JNIEnv *env, const uint8_t *buf, size_t size);

/**
 * ChiakiRegisteredHost → Kotlin 的 NativeRegisteredHost。
 *
 * 兩條路共用：PIN 配對（jni_regist.c 的 onRegistFinished）與免 PIN 註冊
 * （jni_session.c 的 CHIAKI_EVENT_REGIST → onAutoRegistered，16 §4）。兩邊回的是同一個型別，
 * 轉換也就只能有一份——分成兩份的話，日後 ChiakiRegisteredHost 加欄位一定會漏改一邊。
 *
 * 呼叫端要自己開 local frame（這裡會建出十個以上的 local ref）。失敗回 NULL。
 */
jobject rp_registered_host_to_java(JNIEnv *env, const ChiakiRegisteredHost *host);

/** 回傳 malloc 出來的 C 字串，呼叫端負責 free；jstr 為 null 時回 NULL。 */
char *rp_dup_jstring(JNIEnv *env, jstring jstr);

void rp_set_create_result(JNIEnv *env, jobject result, int error_code, jlong ptr);

// jni_log.c
void rp_log_init(void);
void rp_log_set_sink(JNIEnv *env, jobject sink, uint32_t level_mask);
void rp_log_release(JNIEnv *env);

/**
 * 旁聽 chiaki_holepunch_upnp_discover 的 log 判斷有沒有找到閘道（見 jni_log.c）。
 * begin 回傳這一次是否獨佔（同時有別的探索在跑就是 false，結果不可信）；
 * end 回傳期間有沒有看到「找不到」的那幾句。兩者必須成對呼叫。
 */
bool rp_log_upnp_watch_begin(void);
bool rp_log_upnp_watch_end(void);

/**
 * 主機在會話請求回的 RP-Application-Reason 裡，chiaki-ng 不認得、但我們實機確認過意思的碼。
 * 0x80108b12：主機上「啟用遠端遊玩」關著（2026-09-17 PS5 實機，關掉開關後本地串流與手柄都回這個）。
 */
#define RP_APP_REASON_REMOTE_PLAY_DISABLED 0x80108b12

/**
 * chiaki-ng 的 ChiakiQuitReason 之外補的一種結束原因，值要與 Kotlin `NativeQuitReason` 對齊。
 * 從 100 起跳，上游往 enum 尾巴加值時不會撞到。
 */
#define RP_QUIT_REASON_REMOTE_PLAY_DISABLED 100

/**
 * 目前這條執行緒上，最近一次會話請求被主機拒絕時回報的 Application Reason；沒有就是 0。
 * 會話請求與 QUIT 事件都在同一條 session thread 上發生，所以用 thread-local 記，不會串到別的會話。
 */
uint32_t rp_log_session_app_reason(void);

#ifdef __cplusplus
}
#endif

#endif // REMOTEPAD_JNI_COMMON_H
