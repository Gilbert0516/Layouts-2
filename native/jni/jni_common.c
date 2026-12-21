// SPDX-License-Identifier: AGPL-3.0-only
//
// 部分結構參考 chiaki-ng android/app/src/main/cpp/chiaki-jni.c（同為 AGPL）改寫。

#include "jni_common.h"

#include <chiaki/common.h>
#include <chiaki/session.h>

#include <android/log.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>

JavaVM *rp_vm = NULL;
ChiakiLog rp_log;
RpJniIds rp_ids;

// ---------------------------------------------------------------------------
// 每執行緒 JNIEnv
// ---------------------------------------------------------------------------

static pthread_key_t rp_env_key;
static pthread_once_t rp_env_key_once = PTHREAD_ONCE_INIT;

static void rp_detach_current_thread(void *value)
{
	(void)value;
	if(rp_vm)
		(*rp_vm)->DetachCurrentThread(rp_vm);
}

static void rp_make_env_key(void)
{
	pthread_key_create(&rp_env_key, rp_detach_current_thread);
}

JNIEnv *rp_env(void)
{
	if(!rp_vm)
		return NULL;

	JNIEnv *env = NULL;
	if((*rp_vm)->GetEnv(rp_vm, (void **)&env, RP_JNI_VERSION) == JNI_OK)
		return env;

	pthread_once(&rp_env_key_once, rp_make_env_key);

	if((*rp_vm)->AttachCurrentThread(rp_vm, &env, NULL) != JNI_OK)
	{
		// 不能走 CHIAKI_LOGE：rp_log 的回呼（rp_log_cb）有 sink 時會再呼叫 rp_env()，
		// attach 一直失敗就會無限遞迴把堆疊吃光，所以直接寫 logcat
		__android_log_write(ANDROID_LOG_ERROR, "RemotePadNative", "Failed to attach native thread to the VM");
		return NULL;
	}
	// 只有「我們 attach 的」執行緒才登記自動 detach
	pthread_setspecific(rp_env_key, (void *)1);
	return env;
}

// ---------------------------------------------------------------------------
// 小工具
// ---------------------------------------------------------------------------

bool rp_check_exception(JNIEnv *env, const char *where)
{
	if(!env || !(*env)->ExceptionCheck(env))
		return false;
	// 先把例外印掉再清掉，最後才寫 log：
	// log 出口可能會回呼 Java，帶著 pending exception 呼叫 JNI 是未定義行為
	(*env)->ExceptionDescribe(env);
	(*env)->ExceptionClear(env);
	CHIAKI_LOGE(&rp_log, "Java exception in %s", where ? where : "?");
	return true;
}

jstring rp_new_string(JNIEnv *env, const char *str)
{
	if(!str)
		return NULL;
	size_t len = strlen(str);
	char *copy = (char *)malloc(len + 1);
	if(!copy)
		return NULL;
	for(size_t i = 0; i < len; i++)
	{
		unsigned char c = (unsigned char)str[i];
		copy[i] = (c & 0x80u) ? '?' : (char)c;
	}
	copy[len] = '\0';
	jstring r = (*env)->NewStringUTF(env, copy);
	free(copy);
	if(rp_check_exception(env, "NewStringUTF"))
		return NULL;
	return r;
}

jbyteArray rp_new_byte_array(JNIEnv *env, const uint8_t *buf, size_t size)
{
	jbyteArray r = (*env)->NewByteArray(env, (jsize)size);
	if(!r)
	{
		rp_check_exception(env, "NewByteArray");
		return NULL;
	}
	if(buf && size)
		(*env)->SetByteArrayRegion(env, r, 0, (jsize)size, (const jbyte *)buf);
	rp_check_exception(env, "SetByteArrayRegion");
	return r;
}

char *rp_dup_jstring(JNIEnv *env, jstring jstr)
{
	if(!jstr)
		return NULL;
	const char *borrow = (*env)->GetStringUTFChars(env, jstr, NULL);
	if(!borrow)
	{
		rp_check_exception(env, "GetStringUTFChars");
		return NULL;
	}
	char *r = strdup(borrow);
	(*env)->ReleaseStringUTFChars(env, jstr, borrow);
	return r;
}

jobject rp_registered_host_to_java(JNIEnv *env, const ChiakiRegisteredHost *host)
{
	if(!host)
		return NULL;
	return (*env)->NewObject(env, rp_ids.registered_host_class, rp_ids.registered_host_ctor,
			(jint)host->target,
			rp_new_string(env, host->ap_ssid),
			rp_new_string(env, host->ap_bssid),
			rp_new_string(env, host->ap_key),
			rp_new_string(env, host->ap_name),
			rp_new_byte_array(env, host->server_mac, sizeof(host->server_mac)),
			rp_new_string(env, host->server_nickname),
			rp_new_byte_array(env, (const uint8_t *)host->rp_regist_key, sizeof(host->rp_regist_key)),
			(jint)host->rp_key_type,
			rp_new_byte_array(env, host->rp_key, sizeof(host->rp_key)),
			(jint)host->console_pin);
}

void rp_set_create_result(JNIEnv *env, jobject result, int error_code, jlong ptr)
{
	if(!result)
		return;
	(*env)->SetIntField(env, result, rp_ids.create_result_error_code, (jint)error_code);
	(*env)->SetLongField(env, result, rp_ids.create_result_ptr, ptr);
}

// ---------------------------------------------------------------------------
// JNI_OnLoad：快取所有反射用的 id
// ---------------------------------------------------------------------------

#define RP_DISCOVERED_HOST_SIG "L" RP_PKG "/NativeDiscoveredHost;"
#define RP_REGISTERED_HOST_SIG "L" RP_PKG "/NativeRegisteredHost;"

static bool rp_cache_ids(JNIEnv *env)
{
	jclass cls;

	// CreateResult
	cls = (*env)->FindClass(env, RP_PKG "/CreateResult");
	if(!cls)
		return false;
	rp_ids.create_result_error_code = (*env)->GetFieldID(env, cls, "errorCode", "I");
	rp_ids.create_result_ptr = (*env)->GetFieldID(env, cls, "ptr", "J");
	(*env)->DeleteLocalRef(env, cls);

	// NativeLogSink
	cls = (*env)->FindClass(env, RP_PKG "/NativeLogSink");
	if(!cls)
		return false;
	rp_ids.log_on_log = (*env)->GetMethodID(env, cls, "onLog", "(ILjava/lang/String;)V");
	(*env)->DeleteLocalRef(env, cls);

	// NativeDiscoveredHost
	cls = (*env)->FindClass(env, RP_PKG "/NativeDiscoveredHost");
	if(!cls)
		return false;
	rp_ids.discovered_host_class = (jclass)(*env)->NewGlobalRef(env, cls);
	rp_ids.discovered_host_ctor = (*env)->GetMethodID(env, cls, "<init>",
			"(I"
			"Ljava/lang/String;"  // hostAddr
			"Ljava/lang/String;"  // systemVersion
			"Ljava/lang/String;"  // deviceDiscoveryProtocolVersion
			"Ljava/lang/String;"  // hostName
			"Ljava/lang/String;"  // hostType
			"Ljava/lang/String;"  // hostId
			"Ljava/lang/String;"  // runningAppTitleId
			"Ljava/lang/String;"  // runningAppName
			"I)V");
	(*env)->DeleteLocalRef(env, cls);

	// NativeDiscoveryCallback
	cls = (*env)->FindClass(env, RP_PKG "/NativeDiscoveryCallback");
	if(!cls)
		return false;
	rp_ids.discovery_on_hosts_updated = (*env)->GetMethodID(env, cls, "onHostsUpdated",
			"([" RP_DISCOVERED_HOST_SIG ")V");
	(*env)->DeleteLocalRef(env, cls);

	// NativeRegisteredHost
	cls = (*env)->FindClass(env, RP_PKG "/NativeRegisteredHost");
	if(!cls)
		return false;
	rp_ids.registered_host_class = (jclass)(*env)->NewGlobalRef(env, cls);
	rp_ids.registered_host_ctor = (*env)->GetMethodID(env, cls, "<init>",
			"(I"
			"Ljava/lang/String;"  // apSsid
			"Ljava/lang/String;"  // apBssid
			"Ljava/lang/String;"  // apKey
			"Ljava/lang/String;"  // apName
			"[B"                  // serverMac
			"Ljava/lang/String;"  // serverNickname
			"[B"                  // rpRegistKey
			"I"                   // rpKeyType
			"[B"                  // rpKey
			"I)V");               // consolePin
	(*env)->DeleteLocalRef(env, cls);

	// NativeRegistCallback
	cls = (*env)->FindClass(env, RP_PKG "/NativeRegistCallback");
	if(!cls)
		return false;
	rp_ids.regist_on_finished = (*env)->GetMethodID(env, cls, "onRegistFinished",
			"(I" RP_REGISTERED_HOST_SIG ")V");
	(*env)->DeleteLocalRef(env, cls);

	// NativeHolepunchDevice（遠端連線的主機清單）
	cls = (*env)->FindClass(env, RP_PKG "/NativeHolepunchDevice");
	if(!cls)
		return false;
	rp_ids.holepunch_device_class = (jclass)(*env)->NewGlobalRef(env, cls);
	rp_ids.holepunch_device_ctor = (*env)->GetMethodID(env, cls, "<init>",
			"(I"
			"Ljava/lang/String;"  // name
			"[B"                  // uid（32 bytes）
			"Z)V");               // remotePlayEnabled
	(*env)->DeleteLocalRef(env, cls);

	// NativeConnectInfo
	cls = (*env)->FindClass(env, RP_PKG "/NativeConnectInfo");
	if(!cls)
		return false;
	rp_ids.ci_ps5 = (*env)->GetFieldID(env, cls, "ps5", "Z");
	rp_ids.ci_host = (*env)->GetFieldID(env, cls, "host", "Ljava/lang/String;");
	rp_ids.ci_regist_key = (*env)->GetFieldID(env, cls, "registKey", "[B");
	rp_ids.ci_morning = (*env)->GetFieldID(env, cls, "morning", "[B");
	rp_ids.ci_width = (*env)->GetFieldID(env, cls, "width", "I");
	rp_ids.ci_height = (*env)->GetFieldID(env, cls, "height", "I");
	rp_ids.ci_max_fps = (*env)->GetFieldID(env, cls, "maxFps", "I");
	rp_ids.ci_bitrate = (*env)->GetFieldID(env, cls, "bitrate", "I");
	rp_ids.ci_codec = (*env)->GetFieldID(env, cls, "codec", "I");
	rp_ids.ci_video_profile_auto_downgrade = (*env)->GetFieldID(env, cls, "videoProfileAutoDowngrade", "Z");
	rp_ids.ci_enable_dualsense = (*env)->GetFieldID(env, cls, "enableDualSense", "Z");
	rp_ids.ci_disable_audio_video = (*env)->GetFieldID(env, cls, "disableAudioVideo", "I");
	rp_ids.ci_auto_regist = (*env)->GetFieldID(env, cls, "autoRegist", "Z");
	rp_ids.ci_psn_account_id = (*env)->GetFieldID(env, cls, "psnAccountId", "[B");
	rp_ids.ci_packet_loss_max = (*env)->GetFieldID(env, cls, "packetLossMax", "D");
	rp_ids.ci_enable_idr_on_fec_failure = (*env)->GetFieldID(env, cls, "enableIdrOnFecFailure", "Z");
	rp_ids.ci_holepunch_ptr = (*env)->GetFieldID(env, cls, "holepunchPtr", "J");
	(*env)->DeleteLocalRef(env, cls);

	// NativeSessionCallback
	cls = (*env)->FindClass(env, RP_PKG "/NativeSessionCallback");
	if(!cls)
		return false;
	rp_ids.s_on_connected = (*env)->GetMethodID(env, cls, "onConnected", "()V");
	rp_ids.s_on_login_pin_request = (*env)->GetMethodID(env, cls, "onLoginPinRequest", "(Z)V");
	rp_ids.s_on_quit = (*env)->GetMethodID(env, cls, "onQuit", "(ILjava/lang/String;)V");
	rp_ids.s_on_rumble = (*env)->GetMethodID(env, cls, "onRumble", "(II)V");
	rp_ids.s_on_trigger_effects = (*env)->GetMethodID(env, cls, "onTriggerEffects", "(II[B[B)V");
	rp_ids.s_on_led_color = (*env)->GetMethodID(env, cls, "onLedColor", "(III)V");
	rp_ids.s_on_player_index = (*env)->GetMethodID(env, cls, "onPlayerIndex", "(I)V");
	rp_ids.s_on_motion_reset = (*env)->GetMethodID(env, cls, "onMotionReset", "()V");
	rp_ids.s_on_intensity = (*env)->GetMethodID(env, cls, "onIntensity", "(II)V");
	rp_ids.s_on_nickname_received = (*env)->GetMethodID(env, cls, "onNicknameReceived", "(Ljava/lang/String;)V");
	rp_ids.s_on_video_fec_failure = (*env)->GetMethodID(env, cls, "onVideoFecFailure", "(IZ)V");
	rp_ids.s_on_video_sample = (*env)->GetMethodID(env, cls, "onVideoSample", "(Ljava/nio/ByteBuffer;IIZ)Z");
	rp_ids.s_on_audio_settings = (*env)->GetMethodID(env, cls, "onAudioSettings", "(II)V");
	rp_ids.s_on_holepunch = (*env)->GetMethodID(env, cls, "onHolepunch", "(Z)V");
	rp_ids.s_on_auto_registered = (*env)->GetMethodID(env, cls, "onAutoRegistered",
			"(" RP_REGISTERED_HOST_SIG ")V");
	rp_ids.s_on_cant_display = (*env)->GetMethodID(env, cls, "onCantDisplay", "(Z)V");
	(*env)->DeleteLocalRef(env, cls);

	return !(*env)->ExceptionCheck(env);
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved)
{
	(void)reserved;
	rp_vm = vm;

	JNIEnv *env = NULL;
	if((*vm)->GetEnv(vm, (void **)&env, RP_JNI_VERSION) != JNI_OK)
		return JNI_ERR;

	rp_log_init();

	if(!rp_cache_ids(env))
	{
		rp_check_exception(env, "JNI_OnLoad");
		CHIAKI_LOGE(&rp_log, "Failed to cache JNI ids");
		return JNI_ERR;
	}

	ChiakiErrorCode err = chiaki_lib_init();
	if(err != CHIAKI_ERR_SUCCESS)
	{
		CHIAKI_LOGE(&rp_log, "Core library init failed: %s", chiaki_error_string(err));
		return JNI_ERR;
	}
	CHIAKI_LOGI(&rp_log, "Native library loaded");
	return RP_JNI_VERSION;
}

// ---------------------------------------------------------------------------
// lib 層小函式
// ---------------------------------------------------------------------------

JNIEXPORT jstring JNICALL RP_FN(errorCodeToString)(JNIEnv *env, jobject obj, jint code)
{
	(void)obj;
	return rp_new_string(env, chiaki_error_string((ChiakiErrorCode)code));
}

JNIEXPORT jstring JNICALL RP_FN(quitReasonToString)(JNIEnv *env, jobject obj, jint reason)
{
	(void)obj;
	return rp_new_string(env, chiaki_quit_reason_string((ChiakiQuitReason)reason));
}

JNIEXPORT jboolean JNICALL RP_FN(quitReasonIsError)(JNIEnv *env, jobject obj, jint reason)
{
	(void)env;
	(void)obj;
	return chiaki_quit_reason_is_error((ChiakiQuitReason)reason) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL RP_FN(rpVersionString)(JNIEnv *env, jobject obj, jint target)
{
	(void)obj;
	const char *s = chiaki_rp_version_string((ChiakiTarget)target);
	return s ? rp_new_string(env, s) : NULL;
}

JNIEXPORT jintArray JNICALL RP_FN(videoProfilePreset)(JNIEnv *env, jobject obj, jint resolution_preset, jint fps_preset)
{
	(void)obj;
	ChiakiConnectVideoProfile profile = { 0 };
	chiaki_connect_video_profile_preset(&profile,
			(ChiakiVideoResolutionPreset)resolution_preset,
			(ChiakiVideoFPSPreset)fps_preset);

	jint values[4] = {
		(jint)profile.width,
		(jint)profile.height,
		(jint)profile.max_fps,
		(jint)profile.bitrate
	};
	jintArray r = (*env)->NewIntArray(env, 4);
	if(!r)
	{
		rp_check_exception(env, "videoProfilePreset");
		return NULL;
	}
	(*env)->SetIntArrayRegion(env, r, 0, 4, values);
	return r;
}
