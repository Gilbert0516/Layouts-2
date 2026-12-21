// SPDX-License-Identifier: AGPL-3.0-only
//
// 全域 log：VERBOSE 以外一律寫 logcat（tag RemotePadNative），另外可選擇再轉發給 Kotlin 的 NativeLogSink。
// VERBOSE 永遠不進 logcat，只在旁聽打開時轉給 sink（見下方「VERBOSE 旁聽」）。
// 參考 chiaki-ng android/app/src/main/cpp/log.c 改寫。

#include "jni_common.h"

#include <android/log.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdlib.h>
#include <string.h>

#define RP_LOG_TAG "RemotePadNative"

// sink 由 setLogSink 設定 / 清除，回呼可能發生在任意 native 執行緒，用鎖保護指標本身
static pthread_mutex_t rp_sink_mutex = PTHREAD_MUTEX_INITIALIZER;
static jobject rp_sink = NULL;

// ---------------------------------------------------------------------------
// VERBOSE 旁聽（setVerboseCapture）
// ---------------------------------------------------------------------------
// 遠端連線失敗歸因要知道主機那一側的網路（候選位址、natType），而 chiaki-ng 只在 VERBOSE 印
// （print_candidate，holepunch.c:1564／5945；推播通知 JSON，holepunch.c:2253）。
// 但 VERBOSE 同時帶著 token、金鑰與封包 hexdump，**原文不能落地**，所以：
// - logcat 永遠不寫 VERBOSE（不管遮罩怎麼設），只轉給 Kotlin 的 sink，由 NativeLog 交給
//   「verbose 旁聽者」解析出結構化欄位後即丟；
// - 遮罩分兩層：rp_base_mask 是 setLogSink 給的那一組，VERBOSE 旁聽打開時再額外疊上
//   CHIAKI_LOG_VERBOSE。關掉旁聽就回到 base，不會把 setLogSink 設的等級弄丟。
// rp_mask_mutex 只守「base + 旁聽旗標 → chiaki_log_set_level」這一段的順序。
static pthread_mutex_t rp_mask_mutex = PTHREAD_MUTEX_INITIALIZER;
static uint32_t rp_base_mask = CHIAKI_LOG_ALL & ~CHIAKI_LOG_VERBOSE;
static atomic_bool rp_verbose_capture = false;

/** 呼叫端須持 rp_mask_mutex。 */
static void rp_log_apply_mask_locked(void)
{
	uint32_t mask = rp_base_mask;
	if(atomic_load(&rp_verbose_capture))
		mask |= CHIAKI_LOG_VERBOSE;
	chiaki_log_set_level(&rp_log, mask);
}

static int rp_android_prio(ChiakiLogLevel level)
{
	switch(level)
	{
		case CHIAKI_LOG_DEBUG:
			return ANDROID_LOG_DEBUG;
		case CHIAKI_LOG_VERBOSE:
			return ANDROID_LOG_VERBOSE;
		case CHIAKI_LOG_INFO:
			return ANDROID_LOG_INFO;
		case CHIAKI_LOG_WARNING:
			return ANDROID_LOG_WARN;
		case CHIAKI_LOG_ERROR:
			return ANDROID_LOG_ERROR;
		default:
			return ANDROID_LOG_INFO;
	}
}

// ---------------------------------------------------------------------------
// UPnP 探索結果的旁聽（給 holepunchUpnpDiscoverGateway 用）
// ---------------------------------------------------------------------------
// chiaki_holepunch_upnp_discover 找不到閘道也回 SUCCESS，而記結果的 gw_status 藏在 holepunch.c
// 私有的 Session 結構裡，不改 chiaki-ng 就讀不到。唯一露出來的是它寫的 log：
//   "Failed to find UPnP-capable devices on network: err=%d"（INFO）
//   "Failed to discover internet gateway via UPnP: err=%d"（INFO）
//   "UPnP discovery timed out after %d ms, skipping"（WARN）
// 探索是同步呼叫（逾時那條也在呼叫執行緒上寫），所以「呼叫期間有沒有看到這三句」就等於找沒找到。
// 上游改了字句的話只會退化成「一律當找到」＝不快取、照舊每次探索，不會誤跳過。
static atomic_int rp_upnp_watchers = 0;
static atomic_bool rp_upnp_not_found_seen = false;

static void rp_log_watch_upnp(const char *msg)
{
	if(!msg || atomic_load(&rp_upnp_watchers) <= 0)
		return;
	if(strstr(msg, "Failed to find UPnP-capable devices")
			|| strstr(msg, "Failed to discover internet gateway via UPnP")
			|| strstr(msg, "UPnP discovery timed out"))
		atomic_store(&rp_upnp_not_found_seen, true);
}

bool rp_log_upnp_watch_begin(void)
{
	// 同時有兩個探索在跑時分不出是誰寫的 log，這一次的結果就不算數
	bool exclusive = atomic_fetch_add(&rp_upnp_watchers, 1) == 0;
	if(exclusive)
		atomic_store(&rp_upnp_not_found_seen, false);
	return exclusive;
}

bool rp_log_upnp_watch_end(void)
{
	bool seen = atomic_load(&rp_upnp_not_found_seen);
	atomic_fetch_sub(&rp_upnp_watchers, 1);
	return seen;
}

// ---------------------------------------------------------------------------
// 會話請求被拒時的 Application Reason 旁聽（給 jni_session.c 的 QUIT 事件用）
// ---------------------------------------------------------------------------
// session.c 對不認得的碼一律記成 SESSION_REQUEST_UNKNOWN，原始碼只寫進 log：
//   "Starting session request for %s"（每次請求開頭，用來清掉上一次的記錄）
//   "Reported Application Reason: %#x (%s)"（ERROR，Kotlin 的等級遮罩一定包含）
// 會話請求與 QUIT 事件都在 session thread 上，thread-local 就能對上是哪一個會話。
// 上游改了字句的話只會退化成「原因不明」，也就是這段存在之前的行為。
static _Thread_local uint32_t rp_session_app_reason = 0;

static void rp_log_watch_app_reason(const char *msg)
{
	if(!msg)
		return;
	if(strstr(msg, "Starting session request"))
	{
		rp_session_app_reason = 0;
		return;
	}
	static const char prefix[] = "Reported Application Reason: ";
	const char *found = strstr(msg, prefix);
	if(!found)
		return;
	rp_session_app_reason = (uint32_t)strtoul(found + sizeof(prefix) - 1, NULL, 0);
}

uint32_t rp_log_session_app_reason(void)
{
	return rp_session_app_reason;
}

static void rp_log_cb(ChiakiLogLevel level, const char *msg, void *user)
{
	(void)user;
	// VERBOSE 只給 sink（見上方「VERBOSE 旁聽」）；sink 是 null 時這一行直接丟掉
	if(level != CHIAKI_LOG_VERBOSE)
	{
		__android_log_write(rp_android_prio(level), RP_LOG_TAG, msg ? msg : "");
		rp_log_watch_upnp(msg);
		rp_log_watch_app_reason(msg);
	}

	// 先看一眼有沒有 sink，沒有就不必為了丟掉一行 log 去 attach 執行緒
	pthread_mutex_lock(&rp_sink_mutex);
	bool has_sink = rp_sink != NULL;
	pthread_mutex_unlock(&rp_sink_mutex);
	if(!has_sink)
		return;

	JNIEnv *env = rp_env();
	if(!env)
		return;
	if((*env)->PushLocalFrame(env, 4) < 0)
	{
		(*env)->ExceptionClear(env);
		return;
	}

	// 1.1.0 線上 SIGSEGV（websocket_thread_func → chiaki_log → rp_log_cb → CallVoidMethod）：
	// 以前出鎖後直接拿 rp_sink 這個 global ref 呼叫，另一條執行緒同時 setLogSink 換掉 sink 並
	// DeleteGlobalRef(old)，這邊就拿著已刪的 ref 進 JNI。改成在鎖內複製一份 local ref，
	// local ref 讓物件在這次呼叫期間保持存活，跟 rp_sink 之後被換掉或刪掉無關。
	// 兩次取鎖之間 sink 可能剛好被清掉，NewLocalRef(NULL) 回 NULL，照樣走乾淨的退出路徑。
	pthread_mutex_lock(&rp_sink_mutex);
	jobject sink = rp_sink ? (*env)->NewLocalRef(env, rp_sink) : NULL;
	pthread_mutex_unlock(&rp_sink_mutex);
	if(!sink)
	{
		(*env)->PopLocalFrame(env, NULL);
		return;
	}

	jstring jmsg = rp_new_string(env, msg);
	(*env)->CallVoidMethod(env, sink, rp_ids.log_on_log, (jint)level, jmsg);
	if((*env)->ExceptionCheck(env))
		(*env)->ExceptionClear(env);
	(*env)->PopLocalFrame(env, NULL);
}

void rp_log_init(void)
{
	pthread_mutex_lock(&rp_mask_mutex);
	chiaki_log_init(&rp_log, rp_base_mask, rp_log_cb, NULL);
	rp_log_apply_mask_locked();
	pthread_mutex_unlock(&rp_mask_mutex);
}

void rp_log_set_sink(JNIEnv *env, jobject sink, uint32_t level_mask)
{
	// 同一個 sink 重設（例如只改 level_mask）時不重建 global ref、不刪舊的：
	// 少一次「換 ref」就少一個跟 rp_log_cb 搶的窗口，也省掉無謂的 JNI 呼叫
	pthread_mutex_lock(&rp_sink_mutex);
	jobject old = rp_sink;
	bool same = (old == NULL && sink == NULL)
		|| (old != NULL && sink != NULL && (*env)->IsSameObject(env, old, sink));
	if(!same)
		rp_sink = sink ? (*env)->NewGlobalRef(env, sink) : NULL;
	pthread_mutex_unlock(&rp_sink_mutex);

	// 舊 ref 在出鎖後才刪：rp_log_cb 只在鎖內複製 local ref，出鎖後不再碰 rp_sink，
	// 所以這裡刪掉不會讓正在回呼的執行緒拿到失效的 ref
	if(!same && old)
		(*env)->DeleteGlobalRef(env, old);

	// level_mask 是 base；VERBOSE 旁聽開著的話照樣疊在上面
	pthread_mutex_lock(&rp_mask_mutex);
	rp_base_mask = level_mask;
	rp_log_apply_mask_locked();
	pthread_mutex_unlock(&rp_mask_mutex);
}

void rp_log_release(JNIEnv *env)
{
	pthread_mutex_lock(&rp_mask_mutex);
	uint32_t base = rp_base_mask;
	pthread_mutex_unlock(&rp_mask_mutex);
	rp_log_set_sink(env, NULL, base);
}

JNIEXPORT void JNICALL RP_FN(setLogSink)(JNIEnv *env, jobject obj, jobject sink, jint level_mask)
{
	(void)obj;
	rp_log_set_sink(env, sink, (uint32_t)level_mask);
}

/**
 * 打開／關掉 VERBOSE 旁聽。打開時 chiaki 的遮罩額外加上 VERBOSE，那些行只會轉給 sink；
 * Kotlin 端（NativeLog.captureVerbose）負責在旁聽期間把 sink 裝著，並以引用計數開關這裡。
 */
JNIEXPORT void JNICALL RP_FN(setVerboseCapture)(JNIEnv *env, jobject obj, jboolean enabled)
{
	(void)env;
	(void)obj;
	pthread_mutex_lock(&rp_mask_mutex);
	atomic_store(&rp_verbose_capture, enabled ? true : false);
	rp_log_apply_mask_locked();
	pthread_mutex_unlock(&rp_mask_mutex);
}
