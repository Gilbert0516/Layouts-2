// SPDX-License-Identifier: AGPL-3.0-only
//
// 區網探索：包一層 chiaki_discovery_service。
// 廣播時 lib 端會在同一個 ping 週期分別對 987 與 9302 兩個埠各送一次，
// 兩種主機都掃得到，這裡不需要另外處理。
// 參考 chiaki-ng android/app/src/main/cpp/chiaki-jni.c 改寫。

#include "jni_common.h"

#include <chiaki/discoveryservice.h>

#include <arpa/inet.h>
#include <netinet/in.h>
#include <stdlib.h>
#include <string.h>

// 第一次 ping 前的等待；設短一點讓使用者一進頁面就看到結果
#define RP_DISCOVERY_PING_INITIAL_MS 50

typedef struct rp_discovery_t
{
	ChiakiDiscoveryService service;
	jobject java_cb;
} RpDiscovery;

static void rp_discovery_cb(ChiakiDiscoveryHost *hosts, size_t hosts_count, void *user)
{
	RpDiscovery *d = (RpDiscovery *)user;

	JNIEnv *env = rp_env();
	if(!env)
		return;

	// 一次回呼會建立 hosts_count * 9 個 local ref，用 local frame 一次收乾淨
	if((*env)->PushLocalFrame(env, (jint)(hosts_count * 10 + 8)) < 0)
	{
		(*env)->ExceptionClear(env);
		return;
	}

	jobjectArray array = (*env)->NewObjectArray(env, (jsize)hosts_count, rp_ids.discovered_host_class, NULL);
	if(!array)
	{
		rp_check_exception(env, "discovery NewObjectArray");
		(*env)->PopLocalFrame(env, NULL);
		return;
	}

	for(size_t i = 0; i < hosts_count; i++)
	{
		ChiakiDiscoveryHost *host = hosts + i;
		jobject o = (*env)->NewObject(env, rp_ids.discovered_host_class, rp_ids.discovered_host_ctor,
				(jint)host->state,
				rp_new_string(env, host->host_addr),
				rp_new_string(env, host->system_version),
				rp_new_string(env, host->device_discovery_protocol_version),
				rp_new_string(env, host->host_name),
				rp_new_string(env, host->host_type),
				rp_new_string(env, host->host_id),
				rp_new_string(env, host->running_app_titleid),
				rp_new_string(env, host->running_app_name),
				(jint)host->host_request_port);
		if(rp_check_exception(env, "discovery NewObject") || !o)
			continue;
		(*env)->SetObjectArrayElement(env, array, (jsize)i, o);
		rp_check_exception(env, "discovery SetObjectArrayElement");
	}

	(*env)->CallVoidMethod(env, d->java_cb, rp_ids.discovery_on_hosts_updated, array);
	rp_check_exception(env, "onHostsUpdated");

	(*env)->PopLocalFrame(env, NULL);
}

JNIEXPORT void JNICALL RP_FN(discoveryServiceCreate)(JNIEnv *env, jobject obj,
		jobject result, jint hosts_max, jlong host_drop_pings, jlong ping_ms,
		jstring send_addr_str, jobject callback)
{
	(void)obj;

	ChiakiErrorCode err = CHIAKI_ERR_SUCCESS;
	RpDiscovery *d = NULL;
	char *send_host = NULL;

	char *addr = rp_dup_jstring(env, send_addr_str);
	if(!addr)
	{
		err = CHIAKI_ERR_INVALID_DATA;
		goto beach;
	}

	struct sockaddr_storage send_addr_storage;
	memset(&send_addr_storage, 0, sizeof(send_addr_storage));
	struct sockaddr_in *sin = (struct sockaddr_in *)&send_addr_storage;
	sin->sin_family = AF_INET;
	sin->sin_port = 0;

	if(inet_pton(AF_INET, addr, &sin->sin_addr) != 1)
	{
		// 不是 IPv4 字面值就交給 lib 端在每個 ping 週期 getaddrinfo 解析
		sin->sin_addr.s_addr = INADDR_ANY;
		send_host = strdup(addr);
		if(!send_host)
		{
			err = CHIAKI_ERR_MEMORY;
			goto beach;
		}
	}

	d = CHIAKI_NEW(RpDiscovery);
	if(!d)
	{
		err = CHIAKI_ERR_MEMORY;
		goto beach;
	}
	memset(d, 0, sizeof(*d));

	d->java_cb = (*env)->NewGlobalRef(env, callback);
	if(!d->java_cb)
	{
		free(d);
		d = NULL;
		err = CHIAKI_ERR_MEMORY;
		goto beach;
	}

	ChiakiDiscoveryServiceOptions options;
	memset(&options, 0, sizeof(options));
	options.hosts_max = (size_t)hosts_max;
	options.host_drop_pings = (uint64_t)host_drop_pings;
	options.ping_ms = (uint64_t)ping_ms;
	options.ping_initial_ms = RP_DISCOVERY_PING_INITIAL_MS;
	options.send_addr = &send_addr_storage;
	options.send_addr_size = sizeof(struct sockaddr_in);
	options.broadcast_addrs = NULL;
	options.broadcast_num = 0;
	options.send_host = send_host;
	options.cb = rp_discovery_cb;
	options.cb_user = d;

	err = chiaki_discovery_service_init(&d->service, &options, &rp_log);
	if(err != CHIAKI_ERR_SUCCESS)
	{
		CHIAKI_LOGE(&rp_log, "Failed to start the discovery service: %s", chiaki_error_string(err));
		(*env)->DeleteGlobalRef(env, d->java_cb);
		free(d);
		d = NULL;
	}

beach:
	free(send_host);
	free(addr);
	rp_set_create_result(env, result, (int)err, (jlong)(intptr_t)d);
}

JNIEXPORT void JNICALL RP_FN(discoveryServiceFree)(JNIEnv *env, jobject obj, jlong ptr)
{
	(void)obj;
	RpDiscovery *d = (RpDiscovery *)(intptr_t)ptr;
	if(!d)
		return;
	chiaki_discovery_service_fini(&d->service);
	(*env)->DeleteGlobalRef(env, d->java_cb);
	free(d);
}

JNIEXPORT jint JNICALL RP_FN(discoveryWakeup)(JNIEnv *env, jobject obj,
		jstring host_str, jlong user_credential, jboolean ps5)
{
	(void)obj;
	char *host = rp_dup_jstring(env, host_str);
	if(!host)
		return (jint)CHIAKI_ERR_INVALID_DATA;
	ChiakiErrorCode err = chiaki_discovery_wakeup(&rp_log, NULL, host,
			(uint64_t)user_credential, ps5 == JNI_TRUE);
	free(host);
	return (jint)err;
}
