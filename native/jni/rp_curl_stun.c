// SPDX-License-Identifier: AGPL-3.0-only
//
// 內建 STUN 伺服器清單：讓 chiaki-lib 的 get_stun_servers()（holepunch.c）不必連 GitHub。
//
// ---------------------------------------------------------------------------
// 為什麼要攔
// ---------------------------------------------------------------------------
// 每開一個打洞會話，get_stun_servers 都會先後下載兩份清單：
//   https://raw.githubusercontent.com/pradt2/always-online-stun/master/valid_hosts.txt
//   https://raw.githubusercontent.com/pradt2/always-online-stun/master/valid_ipv6s.txt
// 每份各 10 秒 curl 逾時。中國大陸網路下 raw.githubusercontent.com 常常連不上，
// 2026-09-17 實機量到光這兩次下載就吃掉約 20 秒；IPv4 那份失敗時還會退回 stun.h 的內建清單，
// 而那份幾乎全是 Google（大陸不通，每台再等 5 秒）。IPv6 那份則根本沒人用：
// holepunch.c:94 的 ENABLE_IPV6 是 false。
//
// ---------------------------------------------------------------------------
// 怎麼攔（不改 chiaki-ng 原始碼）
// ---------------------------------------------------------------------------
// 用連結器的 --wrap（CMakeLists.txt 對 remotepad-jni 加 -Wl,--wrap=...）：
// 靜態庫 chiaki-lib 裡對 curl_easy_setopt / curl_easy_perform / curl_easy_cleanup 的呼叫
// 在連結時改接到這裡的 __wrap_*，這裡再用 __real_* 呼叫 libcurl 本尊。
//
// 為什麼不沿用 rp_curl_shim.h 那種「編譯期 #define 換名字」：curl.h 自己會把 curl_easy_setopt
// 定義成函式型巨集（GCC 走 typecheck-gcc.h，clang 走 curl.h:3253 的「原樣展開」那一條），
// 而 -include 的 shim 一定排在 curl.h 之前，定義會被 curl.h 蓋掉、展開結果又回到本尊。
// 在連結層換就完全不受 header 巨集與 typecheck 開關影響。
//
// 做法：setopt 時記下每個 handle 的 URL 種類、WRITEFUNCTION、WRITEDATA（照樣轉給本尊），
// perform 時如果是那兩個 URL，就直接用 handle 自己的寫入回呼餵內建內容並回 CURLE_OK，
// 完全不碰網路。cleanup 時把記錄清掉，避免 handle 指標被重用時拿到舊記錄。
//
// 餵的內容對照 get_stun_servers 的解析方式：
// - IPv4：`host:port` 一行一台，最多讀 10 行（`num_stun_servers <= 9` 那個迴圈）；
// - IPv6：只給一個換行。curl_write_cb 會補結尾 0，strtok 拿不到任何 token，
//   `num_stun_servers_ipv6` 留 0、函式回 SUCCESS，IPv4 那份不受影響。
//   **不能什麼都不餵**：data 是 malloc(0) 且沒有結尾 0，strtok 會讀到界外。
//
// 攔不到（記錄表滿、沒設寫入回呼）時一律退回本尊，行為與沒攔一樣，只是慢。
#include <curl/curl.h>

#include <pthread.h>
#include <stdarg.h>
#include <stdbool.h>
#include <string.h>

#include "jni_common.h"

CURLcode __real_curl_easy_setopt(CURL *curl, CURLoption option, ...);
CURLcode __real_curl_easy_perform(CURL *curl);
void __real_curl_easy_cleanup(CURL *curl);

#define RP_STUN_HOSTS_URL "https://raw.githubusercontent.com/pradt2/always-online-stun/master/valid_hosts.txt"
#define RP_STUN_HOSTS_URL_IPV6 "https://raw.githubusercontent.com/pradt2/always-online-stun/master/valid_ipv6s.txt"

/**
 * 內建 IPv4 清單，順序即嘗試順序：全球（含中國大陸）都連得到的排前面。
 *
 * stun_port_allocation_test 要湊滿 **4 台**回應才算得出埠分配增量，前面幾台不通就會多等
 * 每台約 5 秒，所以大陸可達的 Cloudflare、小米、Nextcloud、Moonlight 放前四名；
 * Google 三台殿後，只在海外網路下當補位。上限 10 行（get_stun_servers 只讀 10 行）。
 */
static const char rp_bundled_stun_hosts[] =
	"stun.cloudflare.com:3478\n"
	"stun.miwifi.com:3478\n"
	"stun.nextcloud.com:443\n"
	"stun.moonlight-stream.org:3478\n"
	"global.stun.twilio.com:3478\n"
	"stun.syncthing.net:3478\n"
	"stun.chat.bilibili.com:3478\n"
	"stun.l.google.com:19302\n"
	"stun1.l.google.com:19302\n"
	"stun2.l.google.com:19302\n";

#define RP_BUNDLED_STUN_COUNT 10

typedef enum
{
	RP_STUN_URL_NONE = 0,
	RP_STUN_URL_IPV4,
	RP_STUN_URL_IPV6,
} RpStunUrlKind;

typedef struct
{
	CURL *handle;
	RpStunUrlKind kind;
	curl_write_callback write_fn;
	void *write_data;
} RpCurlSlot;

/**
 * 同時活著的 handle 很少（每個會話一條 WebSocket 加上一次一個的 HTTP 請求），16 格很寬裕。
 * 滿了就輪流覆蓋最舊的一格：最壞只是那一次 STUN 清單退回走網路。
 */
#define RP_CURL_SLOTS 16

static pthread_mutex_t rp_slots_mutex = PTHREAD_MUTEX_INITIALIZER;
static RpCurlSlot rp_slots[RP_CURL_SLOTS];
static size_t rp_slots_next = 0;

/** 呼叫端須持鎖。 */
static RpCurlSlot *rp_slot_find(CURL *curl)
{
	for(size_t i = 0; i < RP_CURL_SLOTS; i++)
	{
		if(rp_slots[i].handle == curl)
			return &rp_slots[i];
	}
	return NULL;
}

/** 呼叫端須持鎖。 */
static RpCurlSlot *rp_slot_find_or_claim(CURL *curl)
{
	RpCurlSlot *slot = rp_slot_find(curl);
	if(slot)
		return slot;
	slot = rp_slot_find(NULL);
	if(!slot)
	{
		slot = &rp_slots[rp_slots_next];
		rp_slots_next = (rp_slots_next + 1) % RP_CURL_SLOTS;
	}
	memset(slot, 0, sizeof(*slot));
	slot->handle = curl;
	return slot;
}

static RpStunUrlKind rp_stun_url_kind(const char *url)
{
	if(!url)
		return RP_STUN_URL_NONE;
	if(strcmp(url, RP_STUN_HOSTS_URL) == 0)
		return RP_STUN_URL_IPV4;
	if(strcmp(url, RP_STUN_HOSTS_URL_IPV6) == 0)
		return RP_STUN_URL_IPV6;
	return RP_STUN_URL_NONE;
}

/**
 * 可變參數要照 libcurl 自己讀的型別原樣轉發（lib/setopt.c 依 CURLOPTTYPE_* 區段 va_arg）：
 * long、物件指標、函式指標、curl_off_t、blob 指標。型別讀錯在 arm32 上會錯位，所以不能一律當 void*。
 */
CURLcode __wrap_curl_easy_setopt(CURL *curl, CURLoption option, ...)
{
	va_list args;
	va_start(args, option);
	CURLcode res;

	if(option < CURLOPTTYPE_OBJECTPOINT)
	{
		long value = va_arg(args, long);
		res = __real_curl_easy_setopt(curl, option, value);
	}
	else if(option < CURLOPTTYPE_FUNCTIONPOINT)
	{
		void *value = va_arg(args, void *);
		if(curl && (option == CURLOPT_URL || option == CURLOPT_WRITEDATA))
		{
			pthread_mutex_lock(&rp_slots_mutex);
			RpCurlSlot *slot = rp_slot_find_or_claim(curl);
			if(option == CURLOPT_URL)
				slot->kind = rp_stun_url_kind((const char *)value);
			else
				slot->write_data = value;
			pthread_mutex_unlock(&rp_slots_mutex);
		}
		res = __real_curl_easy_setopt(curl, option, value);
	}
	else if(option < CURLOPTTYPE_OFF_T)
	{
		void (*value)(void) = va_arg(args, void (*)(void));
		if(curl && option == CURLOPT_WRITEFUNCTION)
		{
			pthread_mutex_lock(&rp_slots_mutex);
			rp_slot_find_or_claim(curl)->write_fn = (curl_write_callback)value;
			pthread_mutex_unlock(&rp_slots_mutex);
		}
		res = __real_curl_easy_setopt(curl, option, value);
	}
	else if(option < CURLOPTTYPE_BLOB)
	{
		curl_off_t value = va_arg(args, curl_off_t);
		res = __real_curl_easy_setopt(curl, option, value);
	}
	else
	{
		struct curl_blob *value = va_arg(args, struct curl_blob *);
		res = __real_curl_easy_setopt(curl, option, value);
	}

	va_end(args);
	return res;
}

CURLcode __wrap_curl_easy_perform(CURL *curl)
{
	RpStunUrlKind kind = RP_STUN_URL_NONE;
	curl_write_callback write_fn = NULL;
	void *write_data = NULL;

	pthread_mutex_lock(&rp_slots_mutex);
	RpCurlSlot *slot = curl ? rp_slot_find(curl) : NULL;
	if(slot)
	{
		kind = slot->kind;
		write_fn = slot->write_fn;
		write_data = slot->write_data;
	}
	pthread_mutex_unlock(&rp_slots_mutex);

	// 沒設寫入回呼的話 curl 預設寫 stdout，那不是 get_stun_servers 的用法；不確定就走本尊
	if(kind == RP_STUN_URL_NONE || !write_fn)
		return __real_curl_easy_perform(curl);

	// 寫入回呼的參數是 char *（非 const），給一份可寫的副本，不要把字串常數交出去
	char body[sizeof(rp_bundled_stun_hosts)];
	size_t len;
	if(kind == RP_STUN_URL_IPV4)
	{
		memcpy(body, rp_bundled_stun_hosts, sizeof(rp_bundled_stun_hosts));
		len = sizeof(rp_bundled_stun_hosts) - 1;
		CHIAKI_LOGI(&rp_log, "Using bundled STUN server list (%d servers)", RP_BUNDLED_STUN_COUNT);
	}
	else
	{
		body[0] = '\n';
		body[1] = '\0';
		len = 1;
	}

	size_t written = write_fn(body, 1, len, write_data);
	return written == len ? CURLE_OK : CURLE_WRITE_ERROR;
}

void __wrap_curl_easy_cleanup(CURL *curl)
{
	if(curl)
	{
		pthread_mutex_lock(&rp_slots_mutex);
		RpCurlSlot *slot = rp_slot_find(curl);
		if(slot)
			memset(slot, 0, sizeof(*slot));
		pthread_mutex_unlock(&rp_slots_mutex);
	}
	__real_curl_easy_cleanup(curl);
}
