// SPDX-License-Identifier: AGPL-3.0-only
//
// 遠端連線開著 VPN 時，把 chiaki-lib 的 UDP（STUN、打洞、RUDP、takion）綁回實體網路。
//
// ---------------------------------------------------------------------------
// 為什麼要綁
// ---------------------------------------------------------------------------
// 大陸使用者的 PSN 信令要靠 Clash、v2rayNG 這類 VPN 型代理才連得上，但 VPN 一開，
// 整個 App 的流量（包括 UDP）都進了隧道：STUN 問到的是海外節點的位址、打洞封包繞到海外再回
// 國內主機，會話很快就被關掉。chiaki-ng 整條遠端路徑沒有任何「綁網路」的處理，
// 本機候選位址也是 getifaddrs 的第一個非 loopback IPv4（holepunch.c:3530-3555），
// 開 VPN 時常常拿到的是 TUN 介面的位址。
//
// 做法是兩件事分開：信令照常走 VPN（或 rp_curl_ca.c 的信令代理），UDP 用
// android_setsocknetwork 綁到 Kotlin 端挑好的實體網路（RemoteRoute.bypassNetworkHandle）。
//
// ---------------------------------------------------------------------------
// 怎麼攔（不改 chiaki-ng 原始碼）
// ---------------------------------------------------------------------------
// 與 rp_curl_stun.c 相同，用連結器的 --wrap（CMakeLists.txt 對 remotepad-jni 加
// -Wl,--wrap=socket、-Wl,--wrap=getifaddrs）。靜態連進來的 chiaki-lib、libcurl、miniupnpc
// 對 socket()／getifaddrs() 的呼叫在連結時改接到這裡的 __wrap_*，這裡再用 __real_* 呼叫 bionic。
// 系統的其他 .so（含 Java 層）不受影響：--wrap 只改寫這一次連結的輸入檔裡的未定義參照。
//
// - socket：只綁 AF_INET／AF_INET6 的 SOCK_DGRAM。TCP（libcurl 的 HTTPS、WebSocket）一律不碰，
//   信令要的正是走 VPN。libcurl 這一版沒有開 c-ares 也沒有 HTTP/3（curl_config.h 的 USE_ARES、
//   USE_NGHTTP3 未定義），DNS 走 bionic 的 getaddrinfo（libc 內部，不經這裡），所以不會誤綁到 UDP 的 DNS。
//   Android 上 chiaki 的 stop pipe 用 pipe()（stoppipe.c 的非 Windows／Switch 分支），也不是 UDP socket。
// - getifaddrs：有指定介面時把那個介面的節點搬到串列最前面，讓 get_client_addr_local 的
//   「第一個符合條件的 IPv4」落在實體網路上，而不是 tun0。
//
// 失敗一律不關 socket：綁不上就照舊走預設路由（等同沒有這一層），成功／失敗次數與最後的 errno
// 給 Kotlin 端做失敗歸因（RemoteFailure.VPN_BLOCKING）與診斷記錄。
//
// 只在遠端連線期間打開（RemoteUdpBypass 的 lease）。本地串流開始前 Kotlin 端會清掉
// （RemoteUdpBypass.clearForLocalSession）：Tailscale 這類 VPN 上的本地串流絕不能被綁回實體網路。
//
// ---------------------------------------------------------------------------
// 本地區網直連（debug 開關）多出來的 TCP 那一半
// ---------------------------------------------------------------------------
// debug 的「本地區網直連」會在沒有 lease 時常駐一份基底路由（RemoteUdpBypass.setBaseRoute）。
// 本地連線不只有 UDP：會話請求與控制通道（session.c、ctrl.c，TCP 9295）、配對請求（regist.c）
// 都是 TCP，只綁 UDP 的話這幾條仍會進全隧道的 VPN，主機找得到卻連不上。
// 所以多攔一個 connect（-Wl,--wrap=connect）：rp_bypass_lan_tcp 打開時，目的位址是私有網段的
// TCP 在 connect 之前綁到同一個實體網路。在 connect 而不是 socket 攔，是因為只有這裡看得到目的位址：
// PSN 的 HTTPS（公網位址）照舊留在 VPN，信令不受影響。遠端連線的 lease 不開這個旗標，行為與原本相同。

#include <android/multinetwork.h>

#include <arpa/inet.h>
#include <errno.h>
#include <ifaddrs.h>
#include <jni.h>
#include <net/if.h>
#include <netinet/in.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdint.h>
#include <string.h>
#include <sys/socket.h>

#include "jni_common.h"

int __real_socket(int domain, int type, int protocol);
int __real_getifaddrs(struct ifaddrs **ifap);
int __real_connect(int fd, const struct sockaddr *addr, socklen_t addrlen);

/**
 * 目前要綁的網路與介面名稱。net_handle_t 是 64 位元，armeabi-v7a 上 64 位元 atomic 不保證無鎖，
 * 這裡用一把小鎖；socket() 的呼叫頻率（埠猜測最多一次開 250 個）用鎖完全沒有負擔。
 */
static pthread_mutex_t rp_bypass_mutex = PTHREAD_MUTEX_INITIALIZER;
static net_handle_t rp_bypass_handle = NETWORK_UNSPECIFIED;
static char rp_bypass_ifname[IFNAMSIZ];
/** 連往私有網段的 TCP 要不要也綁到 rp_bypass_handle（只有本地區網直連的基底路由會開）。 */
static bool rp_bypass_lan_tcp = false;

static atomic_int rp_bypass_ok = 0;
static atomic_int rp_bypass_failed = 0;
static atomic_int rp_bypass_last_errno = 0;

static net_handle_t rp_bypass_current(void)
{
	pthread_mutex_lock(&rp_bypass_mutex);
	net_handle_t handle = rp_bypass_handle;
	pthread_mutex_unlock(&rp_bypass_mutex);
	return handle;
}

int __wrap_socket(int domain, int type, int protocol)
{
	int fd = __real_socket(domain, type, protocol);
	if(fd < 0)
		return fd;
	// type 的低 4 位是 socket 種類，其餘是 SOCK_NONBLOCK／SOCK_CLOEXEC 這類旗標（Linux 的 SOCK_TYPE_MASK）
	if((domain != AF_INET && domain != AF_INET6) || (type & 0xf) != SOCK_DGRAM)
		return fd;
	net_handle_t handle = rp_bypass_current();
	if(handle == NETWORK_UNSPECIFIED)
		return fd;

	// 呼叫端看的是 socket() 的 errno 語意，綁定失敗的 errno 不能漏出去
	int saved_errno = errno;
	if(android_setsocknetwork(handle, fd) == 0)
	{
		atomic_fetch_add(&rp_bypass_ok, 1);
	}
	else
	{
		atomic_store(&rp_bypass_last_errno, errno);
		atomic_fetch_add(&rp_bypass_failed, 1);
	}
	errno = saved_errno;
	return fd;
}

/**
 * 是不是區網位址：RFC 1918、link-local，IPv6 的 ULA 與 link-local（含 v4-mapped）。
 *
 * 刻意不含 100.64.0.0/10：那是 Tailscale 這類 VPN 配給節點的位址，走的正是 VPN 介面。
 */
static bool rp_is_lan_ipv4(uint32_t ip)
{
	return (ip & 0xff000000u) == 0x0a000000u // 10.0.0.0/8
		|| (ip & 0xfff00000u) == 0xac100000u // 172.16.0.0/12
		|| (ip & 0xffff0000u) == 0xc0a80000u // 192.168.0.0/16
		|| (ip & 0xffff0000u) == 0xa9fe0000u; // 169.254.0.0/16
}

static bool rp_is_lan_addr(const struct sockaddr *addr, socklen_t addrlen)
{
	if(addr->sa_family == AF_INET && addrlen >= (socklen_t)sizeof(struct sockaddr_in))
		return rp_is_lan_ipv4(ntohl(((const struct sockaddr_in *)addr)->sin_addr.s_addr));
	if(addr->sa_family == AF_INET6 && addrlen >= (socklen_t)sizeof(struct sockaddr_in6))
	{
		const struct in6_addr *a = &((const struct sockaddr_in6 *)addr)->sin6_addr;
		if(IN6_IS_ADDR_V4MAPPED(a))
		{
			uint32_t v4;
			memcpy(&v4, &a->s6_addr[12], sizeof(v4));
			return rp_is_lan_ipv4(ntohl(v4));
		}
		return IN6_IS_ADDR_LINKLOCAL(a) || (a->s6_addr[0] & 0xfe) == 0xfc; // fe80::/10、fc00::/7
	}
	return false;
}

/**
 * 本地區網直連的 TCP 那一半（見檔頭）：旗標開著時，連往區網位址的 TCP 先綁到實體網路再 connect。
 *
 * UDP 在 socket() 就綁過了，這裡只處理 SOCK_STREAM。綁不上照舊 connect（等同沒有這一層）。
 */
int __wrap_connect(int fd, const struct sockaddr *addr, socklen_t addrlen)
{
	pthread_mutex_lock(&rp_bypass_mutex);
	net_handle_t handle = rp_bypass_lan_tcp ? rp_bypass_handle : NETWORK_UNSPECIFIED;
	pthread_mutex_unlock(&rp_bypass_mutex);

	if(handle != NETWORK_UNSPECIFIED && addr && rp_is_lan_addr(addr, addrlen))
	{
		int type = 0;
		socklen_t type_len = sizeof(type);
		if(getsockopt(fd, SOL_SOCKET, SO_TYPE, &type, &type_len) == 0 && type == SOCK_STREAM)
		{
			if(android_setsocknetwork(handle, fd) == 0)
				CHIAKI_LOGI(&rp_log, "LAN TCP bound to the physical network");
			else
				CHIAKI_LOGW(&rp_log, "LAN TCP bind failed: %s", strerror(errno));
		}
	}
	return __real_connect(fd, addr, addrlen);
}

/**
 * 把指定介面的節點搬到串列最前面（穩定分割：兩段各自保持原本的相對順序）。
 *
 * 為什麼重排節點是安全的：bionic 的 getifaddrs 每個節點是一塊獨立配置（ifaddrs_storage，
 * ifa_addr／ifa_netmask／ifa_name 都指向同一塊裡面的欄位），freeifaddrs 只是沿著 ifa_next
 * 一個一個 free（libc/bionic/ifaddrs.cpp）。所以只要回傳的 *ifap 是重排後的新頭、
 * 每個節點都還在串列上恰好一次，呼叫端照常 freeifaddrs(*ifap) 就會把全部節點釋放乾淨。
 */
int __wrap_getifaddrs(struct ifaddrs **ifap)
{
	int rc = __real_getifaddrs(ifap);
	if(rc != 0 || !ifap || !*ifap)
		return rc;

	char name[IFNAMSIZ];
	pthread_mutex_lock(&rp_bypass_mutex);
	bool active = rp_bypass_handle != NETWORK_UNSPECIFIED && rp_bypass_ifname[0];
	memcpy(name, rp_bypass_ifname, sizeof(name));
	pthread_mutex_unlock(&rp_bypass_mutex);
	if(!active)
		return rc;

	struct ifaddrs *match_head = NULL, *match_tail = NULL;
	struct ifaddrs *rest_head = NULL, *rest_tail = NULL;
	struct ifaddrs *node = *ifap;
	while(node)
	{
		struct ifaddrs *next = node->ifa_next;
		node->ifa_next = NULL;
		if(node->ifa_name && strcmp(node->ifa_name, name) == 0)
		{
			if(match_tail)
				match_tail->ifa_next = node;
			else
				match_head = node;
			match_tail = node;
		}
		else
		{
			if(rest_tail)
				rest_tail->ifa_next = node;
			else
				rest_head = node;
			rest_tail = node;
		}
		node = next;
	}

	if(match_head)
	{
		match_tail->ifa_next = rest_head;
		*ifap = match_head;
	}
	else
	{
		// 沒有這個介面（剛斷線）：原樣接回，順序與原本相同
		*ifap = rest_head;
	}
	return rc;
}

/**
 * 設定或清除要綁的網路。handle 是 Kotlin `Network.getNetworkHandle()`，0 代表關掉。
 * 打開時計數歸零（統計的是「這一次遠端連線」）；關掉時保留，讓失敗歸因與診斷讀得到最後一輪的數字。
 */
JNIEXPORT void JNICALL RP_FN(setUdpBypassNetwork)(JNIEnv *env, jobject obj, jlong handle, jstring if_name)
{
	(void)obj;
	char name[IFNAMSIZ] = {0};
	if(handle != 0 && if_name)
	{
		const char *utf = (*env)->GetStringUTFChars(env, if_name, NULL);
		if(utf)
		{
			// 介面名稱超過 IFNAMSIZ 不可能是真的介面，當成沒有（UDP 照綁，只是不重排 getifaddrs）
			if(strlen(utf) < sizeof(name))
				memcpy(name, utf, strlen(utf) + 1);
			(*env)->ReleaseStringUTFChars(env, if_name, utf);
		}
	}

	pthread_mutex_lock(&rp_bypass_mutex);
	rp_bypass_handle = (net_handle_t)(uint64_t)handle;
	memcpy(rp_bypass_ifname, name, sizeof(rp_bypass_ifname));
	pthread_mutex_unlock(&rp_bypass_mutex);

	if(handle != 0)
	{
		atomic_store(&rp_bypass_ok, 0);
		atomic_store(&rp_bypass_failed, 0);
		atomic_store(&rp_bypass_last_errno, 0);
	}
	CHIAKI_LOGI(&rp_log, "UDP bypass %s", handle != 0 ? "enabled" : "disabled");
}

/**
 * 連往區網位址的 TCP 要不要跟著 setUdpBypassNetwork 的網路走（見 __wrap_connect）。
 * 只在有設網路時才有作用；不計入綁定統計（那份統計是給遠端連線的 UDP 做失敗歸因的）。
 */
JNIEXPORT void JNICALL RP_FN(setLanTcpBypass)(JNIEnv *env, jobject obj, jboolean enabled)
{
	(void)env;
	(void)obj;
	pthread_mutex_lock(&rp_bypass_mutex);
	rp_bypass_lan_tcp = enabled == JNI_TRUE;
	pthread_mutex_unlock(&rp_bypass_mutex);
}

/** [成功綁定次數, 失敗次數, 最後一次失敗的 errno]。 */
JNIEXPORT jintArray JNICALL RP_FN(udpBypassStats)(JNIEnv *env, jobject obj)
{
	(void)obj;
	jint values[3] = {
		(jint)atomic_load(&rp_bypass_ok),
		(jint)atomic_load(&rp_bypass_failed),
		(jint)atomic_load(&rp_bypass_last_errno),
	};
	jintArray result = (*env)->NewIntArray(env, 3);
	if(!result)
		return NULL;
	(*env)->SetIntArrayRegion(env, result, 0, 3, values);
	return result;
}
