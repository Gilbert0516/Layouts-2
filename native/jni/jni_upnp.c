// SPDX-License-Identifier: AGPL-3.0-only
//
// UPnP 埠映射的 JNI 綁定（07 §4.1）。
//
// 這一層只包 miniupnpc 的四個呼叫，不含任何產品政策：要映射哪些埠、租期多長、什麼時候續期，
// 全部在 core-net 的 UpnpMapper 裡，因為那些是「PS5 要 UDP 9302、PS4 要 UDP 987」這種
// 與主機世代有關的決定，不是網路函式庫的事。
//
// 為什麼要自己包而不是用 chiaki_holepunch_upnp_discover：那個只服務打洞流程，回傳的是
// 「有沒有找到閘道」；我們要的是「一鍵把主機的埠映射出去」，還要能撤銷與回讀 WAN IP
// （WAN IP 是 07 §6.2 判定 CGNAT 的第二個訊號）。
//
// 生命週期：UPNP_GetValidIGD 會配置 UPNPUrls 裡的幾個字串，必須用 FreeUPNPUrls 釋放。
// 這裡把它綁在一個 handle 上，Kotlin 端用完呼叫 upnpFree。跟 holepunch 不一樣的是
// 這個 handle 沒有「交給別人」的路徑，所以沒有 detach 那套約定。

#include "jni_common.h"

#include <chiaki/common.h>

#include <miniupnpc.h>
#include <upnpcommands.h>

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

/** upnpDiscover 的等待時間；預設 2000ms 對手機 Wi-Fi 足夠，調小會讓慢路由器來不及回。 */
#define RP_UPNP_DISCOVER_DELAY_MS 2000

/**
 * 「這個呼叫根本沒送出去」的回傳值，對應 Kotlin 的 `UpnpGateway.NO_GATEWAY`。
 *
 * 用 UPNPCOMMAND_UNKNOWN_ERROR(-1) 而不是 UPNPCOMMAND_INVALID_ARGS(-2)：-2 已經被
 * `UpnpMapper.MISSING_ADDRESS`（我們自己沒有區網位址可映射）佔用，讓兩種完全不同的原因
 * 撞同一個碼，UI 就會對「沒有閘道」講出「找不到主機位址」。
 */
#define RP_UPNP_NO_GATEWAY UPNPCOMMAND_UNKNOWN_ERROR

typedef struct rp_upnp_t
{
	struct UPNPUrls urls;
	struct IGDdatas data;
	char lanaddr[64];
	char wanaddr[64];
	/**
	 * UPNP_GetValidIGD 的回傳值：-1 配置失敗、0 找不到、1 已連線的 IGD、
	 * 2 已連線但 WAN 是保留位址、3 是 IGD 但未連線、4 是 UPnP 裝置但不是 IGD。
	 *
	 * **只有 > 0 時 `urls` 才被填過**（`miniupnpc.c:552` 的 calloc 失敗直接回 -1，
	 * 連碰都沒碰 urls），所以釋放與防守都以 `> 0` 為界（10 §2 P1-1）。
	 */
	int igd_status;
} RpUpnp;

static RpUpnp *rp_upnp(jlong ptr)
{
	return (RpUpnp *)(intptr_t)ptr;
}

/**
 * 這個 handle 能不能拿去發 SOAP（10 §2 P1-1）。
 *
 * 兩道都要：`igd_status <= 0` 代表沒有 IGD（-1 甚至是 calloc 都失敗），
 * `controlURL` 為 NULL 則是「狀態說有、字串卻沒填」的殘局——舊版只擋 `== 0`，
 * 於是 -1 會拿一個 NULL controlURL 進 UPNP_AddPortMapping，在 miniupnpc 裡直接解參照。
 */
static int rp_upnp_usable(const RpUpnp *upnp)
{
	return upnp && upnp->igd_status > 0 && upnp->urls.controlURL;
}

/**
 * 找路由器並取得 IGD。
 *
 * **找不到閘道不算失敗**：指標照樣回傳、`upnpIgdStatus` 為 0，呼叫端據此顯示「你的路由器
 * 沒開 UPnP」。把「沒有 UPnP」當成錯誤會讓上層多一種要分辨的失敗，而它其實是一個很常見的
 * 正常狀態（行動網路、公司網路、多數 CGNAT 環境都是）。
 *
 * `delay` 用 2000ms：預設的 2000 對手機 Wi-Fi 足夠，調小會讓某些慢路由器來不及回應。
 */
JNIEXPORT void JNICALL RP_FN(upnpDiscover)(JNIEnv *env, jobject obj, jobject result)
{
	(void)obj;

	RpUpnp *upnp = (RpUpnp *)calloc(1, sizeof(RpUpnp));
	if(!upnp)
	{
		rp_set_create_result(env, result, (int)CHIAKI_ERR_MEMORY, 0);
		return;
	}

	int error = 0;
	struct UPNPDev *devlist = upnpDiscover(RP_UPNP_DISCOVER_DELAY_MS, NULL, NULL, 0, 0, 2, &error);
	if(!devlist)
	{
		// 沒有裝置可問：留一個 igd_status = 0 的 handle，讓呼叫端拿到一致的介面
		CHIAKI_LOGW(&rp_log, "UPnP discovery found nothing (error %d)", error);
		rp_set_create_result(env, result, (int)CHIAKI_ERR_SUCCESS, (jlong)(intptr_t)upnp);
		return;
	}

	upnp->igd_status = UPNP_GetValidIGD(devlist, &upnp->urls, &upnp->data,
			upnp->lanaddr, sizeof(upnp->lanaddr), upnp->wanaddr, sizeof(upnp->wanaddr));
	freeUPNPDevlist(devlist);

	// <= 0 一律釋放：0 是「找不到」（urls 已被 GetValidIGD memset 過），-1 是 calloc 失敗
	// （urls 還是 calloc 給我們的全零）。兩種都不能留著讓後面的呼叫拿 NULL controlURL 發 SOAP。
	if(upnp->igd_status <= 0)
		FreeUPNPUrls(&upnp->urls);

	CHIAKI_LOGI(&rp_log, "UPnP IGD status %d, lan %s, wan %s",
			upnp->igd_status, upnp->lanaddr, upnp->wanaddr);
	rp_set_create_result(env, result, (int)CHIAKI_ERR_SUCCESS, (jlong)(intptr_t)upnp);
}

/**
 * UPNP_GetValidIGD 的回傳值。
 *
 * 原封不動往上帶，不在這裡化約成「可不可用」：Kotlin 端要靠 1 與 2 的差別判 CGNAT
 * （2 = 路由器的 WAN 是保留位址），醫生也要把原始碼寫進報告方便回饋（10 §2 P1-1）。
 */
JNIEXPORT jint JNICALL RP_FN(upnpIgdStatus)(JNIEnv *env, jobject obj, jlong ptr)
{
	(void)env;
	(void)obj;
	RpUpnp *upnp = rp_upnp(ptr);
	return upnp ? (jint)upnp->igd_status : 0;
}

/** 路由器在區網這一側的位址（UPNP_GetValidIGD 回填）。 */
JNIEXPORT jstring JNICALL RP_FN(upnpLanAddress)(JNIEnv *env, jobject obj, jlong ptr)
{
	(void)obj;
	RpUpnp *upnp = rp_upnp(ptr);
	if(!upnp || upnp->lanaddr[0] == '\0')
		return NULL;
	return rp_new_string(env, upnp->lanaddr);
}

/**
 * 路由器自己回報的 WAN 位址（UPNP_GetValidIGD 回填）。
 *
 * 這是 07 §6.2 判定 CGNAT 的第二個訊號：它跟 STUN 看到的外部位址不一樣，代表路由器上面
 * 還有一層 NAT。但要注意 `miniupnpc.c:606` 只有 state 1 會去填 wanaddr，state 2
 * （已連線但 WAN 是保留位址，正是雙層 NAT）反而是空字串——所以那一種要改看 igd_status
 * 本身（10 §2 P1-2 訊號③）。
 */
JNIEXPORT jstring JNICALL RP_FN(upnpWanAddress)(JNIEnv *env, jobject obj, jlong ptr)
{
	(void)obj;
	RpUpnp *upnp = rp_upnp(ptr);
	if(!upnp || upnp->wanaddr[0] == '\0')
		return NULL;
	return rp_new_string(env, upnp->wanaddr);
}

/**
 * 向路由器查目前對外的 IP（UPNP_GetExternalIPAddress）。
 *
 * 與 [upnpWanAddress] 的差別：那個是探索時路由器順便回報的，這一個是實際查詢。
 * 兩者都可能失敗，也都可能回 0.0.0.0（代表路由器自己也沒拿到 WAN 位址）。
 */
JNIEXPORT jstring JNICALL RP_FN(upnpExternalIp)(JNIEnv *env, jobject obj, jlong ptr)
{
	(void)obj;
	RpUpnp *upnp = rp_upnp(ptr);
	if(!rp_upnp_usable(upnp))
		return NULL;

	char external[64] = { 0 };
	int result = UPNP_GetExternalIPAddress(upnp->urls.controlURL,
			upnp->data.first.servicetype, external);
	if(result != 0)
	{
		CHIAKI_LOGW(&rp_log, "UPNP_GetExternalIPAddress failed: %d", result);
		return NULL;
	}
	return rp_new_string(env, external);
}

/**
 * 加一條埠映射。
 *
 * [leaseSeconds] 是有租期的映射，不是永久的：永久映射在使用者刪掉 app 之後會永遠留在
 * 路由器上（07 §4.1 的設計決策）。傳 0 代表永久——呼叫端不該傳 0。
 *
 * 回傳 UPNP_AddPortMapping 的原始錯誤碼，0 是成功。最常見的兩種失敗是 718
 * （ConflictInMappingEntry，埠已經被別的映射佔用）與 725（OnlyPermanentLeasesSupported，
 * 這台路由器不吃租期）。
 */
JNIEXPORT jint JNICALL RP_FN(upnpAddMapping)(JNIEnv *env, jobject obj, jlong ptr,
		jstring protocol, jint external_port, jint internal_port, jstring internal_client,
		jstring description, jint lease_seconds)
{
	(void)obj;
	RpUpnp *upnp = rp_upnp(ptr);
	if(!rp_upnp_usable(upnp))
		return RP_UPNP_NO_GATEWAY;

	char *proto = rp_dup_jstring(env, protocol);
	char *client = rp_dup_jstring(env, internal_client);
	char *desc = rp_dup_jstring(env, description);
	if(!proto || !client || !desc)
	{
		free(proto);
		free(client);
		free(desc);
		return RP_UPNP_NO_GATEWAY;
	}

	char ext[8];
	char in[8];
	char lease[16];
	snprintf(ext, sizeof(ext), "%d", (int)external_port);
	snprintf(in, sizeof(in), "%d", (int)internal_port);
	snprintf(lease, sizeof(lease), "%d", (int)lease_seconds);

	int result = UPNP_AddPortMapping(upnp->urls.controlURL, upnp->data.first.servicetype,
			ext, in, client, desc, proto, NULL, lease);
	if(result != 0)
		CHIAKI_LOGW(&rp_log, "UPNP_AddPortMapping %s %s failed: %d", proto, ext, result);

	free(proto);
	free(client);
	free(desc);
	if(rp_check_exception(env, "upnpAddMapping"))
		return RP_UPNP_NO_GATEWAY;
	return (jint)result;
}

/** 撤銷一條映射。回傳 UPNP_DeletePortMapping 的原始錯誤碼，0 是成功。 */
JNIEXPORT jint JNICALL RP_FN(upnpDeleteMapping)(JNIEnv *env, jobject obj, jlong ptr,
		jstring protocol, jint external_port)
{
	(void)obj;
	RpUpnp *upnp = rp_upnp(ptr);
	if(!rp_upnp_usable(upnp))
		return RP_UPNP_NO_GATEWAY;

	char *proto = rp_dup_jstring(env, protocol);
	if(!proto)
		return RP_UPNP_NO_GATEWAY;

	char ext[8];
	snprintf(ext, sizeof(ext), "%d", (int)external_port);

	int result = UPNP_DeletePortMapping(upnp->urls.controlURL, upnp->data.first.servicetype,
			ext, proto, NULL);
	free(proto);
	if(rp_check_exception(env, "upnpDeleteMapping"))
		return RP_UPNP_NO_GATEWAY;
	return (jint)result;
}

/** 釋放；可重複呼叫。 */
JNIEXPORT void JNICALL RP_FN(upnpFree)(JNIEnv *env, jobject obj, jlong ptr)
{
	(void)env;
	(void)obj;
	RpUpnp *upnp = rp_upnp(ptr);
	if(!upnp)
		return;
	// 與 upnpDiscover 的釋放條件對齊：<= 0 的那幾種在探索當下就已經 FreeUPNPUrls 過了
	if(upnp->igd_status > 0)
		FreeUPNPUrls(&upnp->urls);
	free(upnp);
}
