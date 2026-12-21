// SPDX-License-Identifier: AGPL-3.0-only
//
// 配對（regist）：包一層 chiaki_regist。
// 參考 chiaki-ng android/app/src/main/cpp/chiaki-jni.c 改寫。

#include "jni_common.h"

#include <chiaki/regist.h>

#include <stdlib.h>
#include <string.h>

typedef struct rp_regist_t
{
	ChiakiRegist regist;
	jobject java_cb;
} RpRegist;

// rp_registered_host_to_java 已抽到 jni_common.c：免 PIN 註冊（jni_session.c 的
// CHIAKI_EVENT_REGIST）回的是同一個 ChiakiRegisteredHost，轉換只能有一份（16 §4）。

static void rp_regist_cb(ChiakiRegistEvent *event, void *user)
{
	RpRegist *r = (RpRegist *)user;

	JNIEnv *env = rp_env();
	if(!env)
		return;

	if((*env)->PushLocalFrame(env, 16) < 0)
	{
		(*env)->ExceptionClear(env);
		return;
	}

	jobject java_host = NULL;
	if(event->type == CHIAKI_REGIST_EVENT_TYPE_FINISHED_SUCCESS && event->registered_host)
	{
		java_host = rp_registered_host_to_java(env, event->registered_host);
		rp_check_exception(env, "regist host");
	}

	(*env)->CallVoidMethod(env, r->java_cb, rp_ids.regist_on_finished, (jint)event->type, java_host);
	rp_check_exception(env, "onRegistFinished");

	(*env)->PopLocalFrame(env, NULL);
}

JNIEXPORT void JNICALL RP_FN(registStart)(JNIEnv *env, jobject obj,
		jobject result, jint target, jstring host_str, jboolean broadcast,
		jstring psn_online_id_str, jbyteArray psn_account_id_array, jint pin, jint console_pin, jobject callback)
{
	(void)obj;

	ChiakiErrorCode err = CHIAKI_ERR_SUCCESS;
	RpRegist *r = NULL;
	char *host = NULL;
	char *psn_online_id = NULL;

	host = rp_dup_jstring(env, host_str);
	if(!host)
	{
		err = CHIAKI_ERR_INVALID_DATA;
		goto beach;
	}
	psn_online_id = rp_dup_jstring(env, psn_online_id_str);

	r = CHIAKI_NEW(RpRegist);
	if(!r)
	{
		err = CHIAKI_ERR_MEMORY;
		goto beach;
	}
	memset(r, 0, sizeof(*r));

	r->java_cb = (*env)->NewGlobalRef(env, callback);
	if(!r->java_cb)
	{
		free(r);
		r = NULL;
		err = CHIAKI_ERR_MEMORY;
		goto beach;
	}

	ChiakiRegistInfo info;
	memset(&info, 0, sizeof(info));
	info.target = (ChiakiTarget)target;
	info.host = host;
	info.broadcast = broadcast == JNI_TRUE;
	info.psn_online_id = psn_online_id; // 可為 NULL，此時改用 psn_account_id
	info.pin = (uint32_t)pin;
	info.console_pin = (uint32_t)console_pin; // 主機設有開機密碼時的 4 位數，0 表示無
	info.holepunch_info = NULL;
	info.rudp = NULL;

	if(psn_account_id_array
			&& (*env)->GetArrayLength(env, psn_account_id_array) == (jsize)sizeof(info.psn_account_id))
	{
		(*env)->GetByteArrayRegion(env, psn_account_id_array, 0,
				(jsize)sizeof(info.psn_account_id), (jbyte *)info.psn_account_id);
		rp_check_exception(env, "registStart psnAccountId");
	}

	// chiaki_regist_start 會自己 strdup host 與 psn_online_id，這裡的 buffer 可以馬上釋放
	err = chiaki_regist_start(&r->regist, &rp_log, &info, rp_regist_cb, r);
	if(err != CHIAKI_ERR_SUCCESS)
	{
		CHIAKI_LOGE(&rp_log, "Failed to start pairing: %s", chiaki_error_string(err));
		(*env)->DeleteGlobalRef(env, r->java_cb);
		free(r);
		r = NULL;
	}

beach:
	free(psn_online_id);
	free(host);
	rp_set_create_result(env, result, (int)err, (jlong)(intptr_t)r);
}

JNIEXPORT void JNICALL RP_FN(registStop)(JNIEnv *env, jobject obj, jlong ptr)
{
	(void)env;
	(void)obj;
	RpRegist *r = (RpRegist *)(intptr_t)ptr;
	if(!r)
		return;
	chiaki_regist_stop(&r->regist);
}

JNIEXPORT void JNICALL RP_FN(registFree)(JNIEnv *env, jobject obj, jlong ptr)
{
	(void)obj;
	RpRegist *r = (RpRegist *)(intptr_t)ptr;
	if(!r)
		return;
	chiaki_regist_fini(&r->regist);
	(*env)->DeleteGlobalRef(env, r->java_cb);
	free(r);
}
