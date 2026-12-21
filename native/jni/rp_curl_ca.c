// SPDX-License-Identifier: AGPL-3.0-only
//
// 每個 chiaki-lib 的 curl handle 建立時統一加上的設定（見 rp_curl_shim.h）：
// - CA 檔（core-session 的 NativeTrustStore）；
// - 連線逾時；
// - PSN 信令代理（core-session 的 RemoteUdpBypass，來源是 RemoteRoute.signalProxy）。
#include <jni.h>
#include <pthread.h>
#include <string.h>
#include <curl/curl.h>
#include "jni_common.h"

static char g_ca_path[1024];

/**
 * PSN 信令代理（libcurl 的代理字串，例如 `socks5h://127.0.0.1:7890`）；空字串代表不用代理。
 *
 * rp_curl_easy_init 可能在任何執行緒上被呼叫（主執行緒的 HTTP、WebSocket 執行緒、清單查詢），
 * 而 setSignalProxy 在 Kotlin 端的協程上設，所以讀寫都要持鎖。curl 的字串選項在 setopt 時就會
 * 複製一份（libcurl 7.17 起），持鎖期間把指標交給它即可，不必再拷一份出來。
 */
static pthread_mutex_t g_proxy_mutex = PTHREAD_MUTEX_INITIALIZER;
static char g_proxy[512];

/**
 * 建立連線（DNS、TCP、TLS 握手）的上限，秒。
 *
 * chiaki-ng 的推播 WebSocket 是 CURLOPT_TIMEOUT 0、沒有設 CONNECTTIMEOUT（holepunch.c:2104），
 * 連不上的時候只能等系統的 TCP 逾時（數分鐘）。這期間 chiaki_holepunch_session_create 一直在等
 * WS_OPEN（holepunch.c:918），使用者看到的是轉圈轉到天荒地老。設 10 秒讓它至少早點失敗，
 * 失敗之後的卡死由 Kotlin 端的 HolepunchSession 看門狗收（CREATE_WATCHDOG_MS）。
 * 一般 HTTP 請求上游另有 CURLOPT_TIMEOUT，這個值只會讓「連不上」更早出結果，不影響正常傳輸。
 */
#define RP_CURL_CONNECT_TIMEOUT_SEC 10L

/** 由 NativeTrustStore 在任何 PSN 呼叫之前設好；空字串代表沿用 curl 預設（裝置上等於沒有 CA）。 */
void *rp_curl_easy_init(void)
{
	CURL *curl = curl_easy_init();
	if(!curl)
		return NULL;
	if(g_ca_path[0])
		curl_easy_setopt(curl, CURLOPT_CAINFO, g_ca_path);
	// 上游之後若自己設了 CONNECTTIMEOUT，以上游的為準（後設的蓋前設的）
	curl_easy_setopt(curl, CURLOPT_CONNECTTIMEOUT, RP_CURL_CONNECT_TIMEOUT_SEC);
	pthread_mutex_lock(&g_proxy_mutex);
	if(g_proxy[0])
		curl_easy_setopt(curl, CURLOPT_PROXY, g_proxy);
	pthread_mutex_unlock(&g_proxy_mutex);
	return curl;
}

JNIEXPORT void JNICALL RP_FN(setCurlCaBundlePath)(JNIEnv *env, jobject obj, jstring path)
{
	(void)obj;
	if(!path)
	{
		g_ca_path[0] = '\0';
		return;
	}
	const char *utf = (*env)->GetStringUTFChars(env, path, NULL);
	if(!utf)
		return;
	strncpy(g_ca_path, utf, sizeof(g_ca_path) - 1);
	g_ca_path[sizeof(g_ca_path) - 1] = '\0';
	(*env)->ReleaseStringUTFChars(env, path, utf);
}

/**
 * 設定或清除 PSN 信令代理；null 或空字串＝清除。只影響之後才建立的 handle，
 * 已經連上的 WebSocket 不會中途換路（也不該換）。
 */
JNIEXPORT void JNICALL RP_FN(setSignalProxy)(JNIEnv *env, jobject obj, jstring proxy)
{
	(void)obj;
	const char *utf = proxy ? (*env)->GetStringUTFChars(env, proxy, NULL) : NULL;
	pthread_mutex_lock(&g_proxy_mutex);
	if(utf && utf[0] && strlen(utf) < sizeof(g_proxy))
	{
		memcpy(g_proxy, utf, strlen(utf) + 1);
	}
	else
	{
		// 太長的字串不截斷：截斷後的代理位址是錯的，寧可直連也不要連去一個不存在的埠
		g_proxy[0] = '\0';
	}
	bool enabled = g_proxy[0] != '\0';
	pthread_mutex_unlock(&g_proxy_mutex);
	if(utf)
		(*env)->ReleaseStringUTFChars(env, proxy, utf);
	// 不印代理位址本身：logcat 與等待頁的「詳細資料」都看得到這一行
	CHIAKI_LOGI(&rp_log, "PSN signaling proxy %s", enabled ? "set" : "cleared");
}
