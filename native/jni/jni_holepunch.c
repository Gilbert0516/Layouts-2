// SPDX-License-Identifier: AGPL-3.0-only
//
// 遠端連線（PSN 打洞）的 JNI 綁定。
//
// 這一層刻意只做「搬值與錯誤碼透傳」，不含任何流程邏輯。呼叫順序、取消、進度與生命週期都在
// Kotlin 的 HolepunchSession 裡（07 §7.1、§7.3），因為那裡才有協程與 Flow 可以表達
// 「正在建立會話 / 正在交換位址 / 正在打洞」這種要十幾秒的過程。
//
// ---------------------------------------------------------------------------
// 生命週期的關鍵事實（07 §3.2 v1.2 修正）
// ---------------------------------------------------------------------------
// chiaki_session_init 會把 ChiakiConnectInfo.holepunch_session 收進 ChiakiSession
// （lib/src/session.c:183），而**兩條路徑都會自己呼叫 chiaki_holepunch_session_fini**：
//   - chiaki_session_init 的失敗路徑（session.c:279）
//   - chiaki_session_fini（session.c:297）
// 所以指標一旦交給 sessionCreate，所有權就轉移了，Kotlin 端必須 detach，不能再 fini 一次。
// 這一條寫錯就是 double free，而且是那種「跑得過一次、第二次才炸」的錯。
// Kotlin 端的 HolepunchSession.detach() 與 suspend close() 就是為了守住它
// （close 是 suspend 不是 Closeable：fini 含 HTTP DELETE 與執行緒 join，見 10 §1.2）。
//
// 另外 chiaki_holepunch_generate_client_device_uid 刻意沒有綁進來：duid 由 Kotlin 端
// 產生並持久化（core/net 的 PsnDeviceUid，格式由 JVM 單測釘死）。兩邊都有一個產生器
// 遲早會有人呼叫錯那個，導致同一個帳號在 PSN 上留下多個裝置識別碼。

#include "jni_common.h"

// 必須排在 holepunch.h 之前：那個 header 的 ChiakiHolepunchRegistInfo 用了
// INET6_ADDRSTRLEN（holepunch.h:58），但它只夾了 unistd.h，沒有夾定義這個常數的標頭。
// 上游自己的 .c 檔剛好都先夾了網路標頭所以編得過，我們直接夾它就會炸
// （error: use of undeclared identifier 'INET6_ADDRSTRLEN'）。
#include <arpa/inet.h>

#include <chiaki/common.h>
#include <chiaki/remote/holepunch.h>

#include <stdlib.h>
#include <string.h>

/** ChiakiHolepunchConsoleType（holepunch.h）。 */
#define RP_CONSOLE_TYPE_PS4 0
#define RP_CONSOLE_TYPE_PS5 1

/** ChiakiHolepunchPortType（holepunch.h）。 */
#define RP_PORT_TYPE_CTRL 0
#define RP_PORT_TYPE_DATA 1

/** ChiakiHolepunchDeviceInfo.device_uid 的長度（holepunch.h:73）。上游沒有給巨集，這裡自己定。 */
#define RP_CONSOLE_UID_SIZE 32

static ChiakiHolepunchSession rp_holepunch(jlong ptr)
{
	return (ChiakiHolepunchSession)(intptr_t)ptr;
}

/**
 * 建立打洞會話。token 必須是**帶 duid 授權**換來的、而且剛刷新過（holepunch.h:177-186）。
 *
 * `chiaki_holepunch_session_init` 只回指標、不回錯誤碼：它不驗 token，token 有問題要等
 * `holepunchSessionCreate` 打 PSN 時才會以 ChiakiErrorCode 回報。所以這裡 ptr 為 0 時
 * 給 CHIAKI_ERR_UNINITIALIZED，不要假造一個看起來很具體的錯誤碼。
 */
JNIEXPORT void JNICALL RP_FN(holepunchSessionInit)(JNIEnv *env, jobject obj,
		jobject result, jstring token)
{
	(void)obj;

	ChiakiErrorCode err = CHIAKI_ERR_SUCCESS;
	ChiakiHolepunchSession session = NULL;
	char *token_utf = NULL;

	if(!token)
	{
		err = CHIAKI_ERR_INVALID_DATA;
		goto beach;
	}

	token_utf = rp_dup_jstring(env, token);
	if(!token_utf)
	{
		err = CHIAKI_ERR_INVALID_DATA;
		goto beach;
	}

	// make_oauth2_header 會把 token 複製進 session，這裡的字串可以馬上釋放
	session = chiaki_holepunch_session_init(token_utf, &rp_log);
	if(!session)
	{
		CHIAKI_LOGE(&rp_log, "Failed to init the holepunch session");
		err = CHIAKI_ERR_UNINITIALIZED;
		goto beach;
	}

	CHIAKI_LOGI(&rp_log, ">> Holepunch session created");

beach:
	free(token_utf);
	rp_set_create_result(env, result, (int)err, (jlong)(intptr_t)session);
}

/**
 * 釋放打洞會話。**只有在指標沒有交給 sessionCreate 時才能呼叫**（見檔頭的生命週期說明）。
 * 交給 sessionCreate 之後由 chiaki_session_fini 負責，Kotlin 端的 detach() 就是這個約定。
 */
JNIEXPORT void JNICALL RP_FN(holepunchSessionFini)(JNIEnv *env, jobject obj, jlong ptr)
{
	(void)env;
	(void)obj;
	ChiakiHolepunchSession session = rp_holepunch(ptr);
	if(!session)
		return;
	chiaki_holepunch_session_fini(session);
}

// ---------------------------------------------------------------------------
// 埠猜測（07 §3.6）：預設關，只在探測到隨機埠分配或首次失敗後打開
// ---------------------------------------------------------------------------

JNIEXPORT void JNICALL RP_FN(holepunchSetPortGuessing)(JNIEnv *env, jobject obj,
		jlong ptr, jboolean enabled)
{
	(void)env;
	(void)obj;
	ChiakiHolepunchSession session = rp_holepunch(ptr);
	if(!session)
		return;
	chiaki_holepunch_session_force_port_guessing(session, enabled == JNI_TRUE);
}

/** count 傳 0 維持原生預設（75 個猜測埠）。 */
JNIEXPORT void JNICALL RP_FN(holepunchSetPortGuessingPorts)(JNIEnv *env, jobject obj,
		jlong ptr, jint count)
{
	(void)env;
	(void)obj;
	ChiakiHolepunchSession session = rp_holepunch(ptr);
	if(!session)
		return;
	chiaki_holepunch_session_set_port_guessing_ports(session, (int)count);
}

/** count 傳 0 維持原生預設（250 個 socket）。低階裝置上調小可以省資源。 */
JNIEXPORT void JNICALL RP_FN(holepunchSetPortGuessingSocks)(JNIEnv *env, jobject obj,
		jlong ptr, jint count)
{
	(void)env;
	(void)obj;
	ChiakiHolepunchSession session = rp_holepunch(ptr);
	if(!session)
		return;
	chiaki_holepunch_session_set_port_guessing_socks(session, (int)count);
}

// ---------------------------------------------------------------------------
// 呼叫序列（07 §3.2）。全部是阻塞呼叫，呼叫端必須在 IO dispatcher 上跑
// ---------------------------------------------------------------------------

/** 順手試 UPnP；失敗不致命（後面還有打洞與手動埠轉發兩條路）。 */
JNIEXPORT jint JNICALL RP_FN(holepunchUpnpDiscover)(JNIEnv *env, jobject obj, jlong ptr)
{
	(void)env;
	(void)obj;
	ChiakiHolepunchSession session = rp_holepunch(ptr);
	if(!session)
		return (jint)CHIAKI_ERR_UNINITIALIZED;
	return (jint)chiaki_holepunch_upnp_discover(session);
}

/**
 * 同 holepunchUpnpDiscover，但回傳**有沒有找到閘道**：1 找到、0 沒找到、-1 不知道。
 *
 * 上游找不到也回 SUCCESS（gw_status 在私有結構裡讀不到），所以靠旁聽它寫的 log 判斷
 * （jni_log.c 的 rp_log_upnp_watch_*）。這三種情況一律回 -1，讓 Kotlin 端不要快取：
 * 呼叫本身失敗、同時有另一個探索在跑、或 log 等級遮罩把 INFO／WARN 關掉了（那就什麼都聽不到）。
 *
 * Kotlin 端拿「沒找到」做每個網路 24 小時的負面快取，第二次起直接跳過這 7 秒
 * （holepunch.c:816 的 UPNP_DISCOVER_TIMEOUT_MS）。跳過是安全的：沒呼叫探索時 gw_status 維持
 * GATEWAY_STATUS_UNKNOWN，create_offer 對它的處理與 NOT_FOUND 同一支（holepunch.c:2531），
 * fini 也因為 gw.data 為 NULL 而不碰埠映射，後面不會再有別的阻塞探索。
 */
JNIEXPORT jint JNICALL RP_FN(holepunchUpnpDiscoverGateway)(JNIEnv *env, jobject obj, jlong ptr)
{
	(void)env;
	(void)obj;
	ChiakiHolepunchSession session = rp_holepunch(ptr);
	if(!session)
		return -1;
	bool exclusive = rp_log_upnp_watch_begin();
	ChiakiErrorCode err = chiaki_holepunch_upnp_discover(session);
	bool not_found = rp_log_upnp_watch_end();
	bool audible = (rp_log.level_mask & CHIAKI_LOG_INFO) && (rp_log.level_mask & CHIAKI_LOG_WARNING);
	if(err != CHIAKI_ERR_SUCCESS || !exclusive || !audible)
		return -1;
	return not_found ? 0 : 1;
}

/** 在 PSN 上建立遠端會話。逾時約 30 秒。 */
JNIEXPORT jint JNICALL RP_FN(holepunchSessionCreate)(JNIEnv *env, jobject obj, jlong ptr)
{
	(void)env;
	(void)obj;
	ChiakiHolepunchSession session = rp_holepunch(ptr);
	if(!session)
		return (jint)CHIAKI_ERR_UNINITIALIZED;
	return (jint)chiaki_holepunch_session_create(session);
}

/** CTRL 通道的 OFFER 訊息；DATA 通道那一次由 chiaki-lib 內部自己做（session.c:571）。 */
JNIEXPORT jint JNICALL RP_FN(holepunchCreateOffer)(JNIEnv *env, jobject obj, jlong ptr)
{
	(void)env;
	(void)obj;
	ChiakiHolepunchSession session = rp_holepunch(ptr);
	if(!session)
		return (jint)CHIAKI_ERR_UNINITIALIZED;
	return (jint)holepunch_session_create_offer(session);
}

/**
 * 指定要連哪一台主機。consoleUid 是 **PSN 上的主機識別碼**（32 bytes，來自 list_devices），
 * 不是客戶端的 duid——這兩個很容易搞混，傳錯的症狀是 session_start 逾時。
 */
JNIEXPORT jint JNICALL RP_FN(holepunchSessionStart)(JNIEnv *env, jobject obj,
		jlong ptr, jbyteArray console_uid, jint console_type)
{
	(void)obj;
	ChiakiHolepunchSession session = rp_holepunch(ptr);
	if(!session)
		return (jint)CHIAKI_ERR_UNINITIALIZED;

	if(!console_uid)
	{
		CHIAKI_LOGE(&rp_log, "console uid is null");
		return (jint)CHIAKI_ERR_INVALID_DATA;
	}

	jsize len = (*env)->GetArrayLength(env, console_uid);
	if(len != (jsize)RP_CONSOLE_UID_SIZE)
	{
		CHIAKI_LOGE(&rp_log, "console uid has an invalid length: %d", (int)len);
		return (jint)CHIAKI_ERR_INVALID_DATA;
	}

	uint8_t uid[RP_CONSOLE_UID_SIZE];
	(*env)->GetByteArrayRegion(env, console_uid, 0, len, (jbyte *)uid);
	if(rp_check_exception(env, "holepunchSessionStart read uid"))
		return (jint)CHIAKI_ERR_INVALID_DATA;

	return (jint)chiaki_holepunch_session_start(session, uid, (ChiakiHolepunchConsoleType)console_type);
}

/** portType 為 [RP_PORT_TYPE_CTRL]（我們打）或 [RP_PORT_TYPE_DATA]（lib 內部打）。 */
JNIEXPORT jint JNICALL RP_FN(holepunchPunchHole)(JNIEnv *env, jobject obj, jlong ptr, jint port_type)
{
	(void)env;
	(void)obj;
	ChiakiHolepunchSession session = rp_holepunch(ptr);
	if(!session)
		return (jint)CHIAKI_ERR_UNINITIALIZED;
	return (jint)chiaki_holepunch_session_punch_hole(session, (ChiakiHolepunchPortType)port_type);
}

/**
 * 中斷正在進行的建立會話／打洞，給「使用者按取消」用。
 *
 * stopThread 傳 true 會停掉 WebSocket 執行緒；該會話之後就不能再用了，
 * 所以呼叫端必須同時把這個 session 收掉。
 */
JNIEXPORT void JNICALL RP_FN(holepunchCancel)(JNIEnv *env, jobject obj,
		jlong ptr, jboolean stop_thread)
{
	(void)env;
	(void)obj;
	ChiakiHolepunchSession session = rp_holepunch(ptr);
	if(!session)
		return;
	chiaki_holepunch_main_thread_cancel(session, stop_thread == JNI_TRUE);
}

/**
 * 把 ChiakiErrorCode 寫回 Kotlin 端的 `IntArray(1)` 出參（10 §1.4）。
 *
 * 出參為 null 或長度不足時**只是不寫**，流程照走：這個值是拿來分辨「token 被拒」與
 * 「連不上 PSN」的輔助資訊，不是必要條件，不該因為它讓整支呼叫多一種失敗模式。
 */
static void rp_write_error_out(JNIEnv *env, jintArray error_out, ChiakiErrorCode err)
{
	if(!error_out)
		return;
	if((*env)->GetArrayLength(env, error_out) < 1)
		return;
	jint value = (jint)err;
	(*env)->SetIntArrayRegion(env, error_out, 0, 1, &value);
	rp_check_exception(env, "holepunchListDevices write error out");
}

/**
 * 列出 PSN 帳號下可以遠端遊玩的主機（07 §3.5）。
 *
 * 回傳 Java 的 `NativeHolepunchDevice[]`，**在函式內就把 C 端的陣列釋放掉**。
 * v1.0 的 §7.2 原本打算把 `chiaki_holepunch_free_device_list` 也綁給 Kotlin 呼叫，
 * 但那等於讓一個已經用完的指標在 Java 端多活一段時間；在同一次呼叫裡建 Java 物件、
 * 馬上 free C 陣列，就沒有生命週期的問題，也不需要那個綁定。
 *
 * `error_out` 是 10 §1.4 補的 `IntArray(1)` 出參：v1.0 的任何失敗都只回 null，
 * 於是 `CHIAKI_ERR_NETWORK`（飛航模式）與 `CHIAKI_ERR_HTTP_NONOK`（token 過期）
 * 在 Kotlin 端長得一樣，使用者斷網時被要求「請重新登入」。
 *
 * device_name 是主機暱稱，**不是**唯一識別碼——同名主機會撞，使用者在主機上改名也會讓
 * 對應失效，所以比對結果一定要落地（07 §3.5）。
 */
JNIEXPORT jobjectArray JNICALL RP_FN(holepunchListDevices)(JNIEnv *env, jobject obj,
		jintArray error_out, jstring token, jint console_type)
{
	(void)obj;

	if(!token)
	{
		rp_write_error_out(env, error_out, CHIAKI_ERR_INVALID_DATA);
		return NULL;
	}

	char *token_utf = rp_dup_jstring(env, token);
	if(!token_utf)
	{
		rp_write_error_out(env, error_out, CHIAKI_ERR_INVALID_DATA);
		return NULL;
	}

	ChiakiHolepunchDeviceInfo *devices = NULL;
	size_t count = 0;
	ChiakiErrorCode err = chiaki_holepunch_list_devices(
			token_utf, (ChiakiHolepunchConsoleType)console_type, &devices, &count, &rp_log);
	free(token_utf);

	if(err != CHIAKI_ERR_SUCCESS)
	{
		CHIAKI_LOGE(&rp_log, "Failed to list devices: %s", chiaki_error_string(err));
		rp_write_error_out(env, error_out, err);
		return NULL;
	}

	jobjectArray out = (*env)->NewObjectArray(env, (jsize)count, rp_ids.holepunch_device_class, NULL);
	if(!out)
	{
		chiaki_holepunch_free_device_list(&devices);
		rp_check_exception(env, "holepunchListDevices NewObjectArray");
		rp_write_error_out(env, error_out, CHIAKI_ERR_MEMORY);
		return NULL;
	}

	for(size_t i = 0; i < count; i++)
	{
		char name[sizeof(devices[i].device_name) + 1];
		memcpy(name, devices[i].device_name, sizeof(devices[i].device_name));
		name[sizeof(devices[i].device_name)] = '\0';

		jbyteArray uid = rp_new_byte_array(env, devices[i].device_uid, RP_CONSOLE_UID_SIZE);
		jobject device = (*env)->NewObject(env, rp_ids.holepunch_device_class, rp_ids.holepunch_device_ctor,
				(jint)devices[i].type,
				rp_new_string(env, name),
				uid,
				devices[i].remoteplay_enabled ? JNI_TRUE : JNI_FALSE);
		if(!device)
		{
			rp_check_exception(env, "holepunchListDevices NewObject");
			(*env)->DeleteLocalRef(env, uid);
			(*env)->DeleteLocalRef(env, out);
			chiaki_holepunch_free_device_list(&devices);
			rp_write_error_out(env, error_out, CHIAKI_ERR_MEMORY);
			return NULL;
		}
		(*env)->SetObjectArrayElement(env, out, (jsize)i, device);
		(*env)->DeleteLocalRef(env, device);
		(*env)->DeleteLocalRef(env, uid);
	}

	chiaki_holepunch_free_device_list(&devices);
	if(rp_check_exception(env, "holepunchListDevices"))
	{
		rp_write_error_out(env, error_out, CHIAKI_ERR_UNKNOWN);
		return NULL;
	}
	rp_write_error_out(env, error_out, CHIAKI_ERR_SUCCESS);
	return out;
}

/**
 * 取回打洞過程中量到的埠分配行為（07 §3.6）：`out[0]` 是增量，`outRandom[0]` 是否隨機。
 *
 * 給連線醫生與失敗歸因用，也是埠猜測開關的輸入。回傳 false 代表會話指標無效，
 * 此時兩個輸出陣列不會被寫入。
 */
JNIEXPORT jboolean JNICALL RP_FN(holepunchGetStunAllocation)(JNIEnv *env, jobject obj,
		jlong ptr, jintArray out, jbooleanArray out_random)
{
	(void)obj;
	ChiakiHolepunchSession session = rp_holepunch(ptr);
	if(!session || !out || !out_random)
		return JNI_FALSE;
	if((*env)->GetArrayLength(env, out) < 1 || (*env)->GetArrayLength(env, out_random) < 1)
		return JNI_FALSE;

	int32_t increment = 0;
	bool random_allocation = false;
	if(!chiaki_holepunch_session_get_stun_allocation(session, &increment, &random_allocation))
		return JNI_FALSE;

	jint increment_value = (jint)increment;
	jboolean random_value = random_allocation ? JNI_TRUE : JNI_FALSE;
	(*env)->SetIntArrayRegion(env, out, 0, 1, &increment_value);
	(*env)->SetBooleanArrayRegion(env, out_random, 0, 1, &random_value);
	if(rp_check_exception(env, "holepunchGetStunAllocation"))
		return JNI_FALSE;
	return JNI_TRUE;
}
