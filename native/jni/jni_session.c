// SPDX-License-Identifier: AGPL-3.0-only
//
// 會話：包一層 chiaki_session，加上 Opus 解碼與 Oboe 音訊輸出。
// 控制器模式與串流模式共用這條路，差別只在 NativeConnectInfo.disableAudioVideo。
// 參考 chiaki-ng android/app/src/main/cpp/chiaki-jni.c 改寫。

#include "jni_common.h"
#include "audio_output.h"
#include "audio_tap.h"

#include <chiaki/controller.h>
#include <chiaki/audio.h>
#include <chiaki/opusdecoder.h>
#include <chiaki/opusencoder.h>
#include <chiaki/packetstats.h>
#include <chiaki/remote/holepunch.h>
#include <chiaki/session.h>
#include <chiaki/thread.h>

#include <stdatomic.h>
#include <stdlib.h>
#include <string.h>

typedef struct rp_session_t
{
	ChiakiSession session;
	jobject java_cb;

	bool audio_enabled;
	bool opus_inited;
	ChiakiOpusDecoder opus_decoder;
	void *audio_output;

	// 直播的遊戲聲分路（docs/28 §7.4）：audio_tap 在音訊開著的會話一建立就有（只是控制結構，
	// 環形緩衝第一次開播才配置），tap_enabled 是熱路徑唯一要看的東西，關著時 rp_audio_frame_cb
	// 只多這一次 atomic 讀取。開關與讀取由 Kotlin 端在 RemoteSession 的 lock 裡呼叫，見 audio_tap.h。
	void *audio_tap;
	atomic_bool tap_enabled;

	// HAPTIC_INTENSITY 與 TRIGGER_INTENSITY 是兩個獨立事件，
	// 契約的 onIntensity 要一次給兩個值，所以在這裡記住最後一次的狀態
	int haptic_intensity;
	int trigger_intensity;

	// 麥克風（02 §5）：AudioRecord 的 PCM 由 Kotlin 每 10ms 送一幀進來，這裡用 libopus 編碼後走 chiaki 的音訊上行
	bool connected;
	bool mic_inited;
	int mic_channels;
	ChiakiMutex mic_mutex;
	ChiakiOpusEncoder opus_encoder;
} RpSession;

#define RP_MIC_RATE 48000
#define RP_MIC_FRAME_SAMPLES 480

// 需要持有 mic_mutex 呼叫
static void rp_mic_stop_locked(RpSession *s)
{
	if(!s->mic_inited)
		return;
	chiaki_opus_encoder_fini(&s->opus_encoder);
	s->mic_inited = false;
	s->mic_channels = 0;
}

static void rp_mic_stop(RpSession *s)
{
	chiaki_mutex_lock(&s->mic_mutex);
	rp_mic_stop_locked(s);
	chiaki_mutex_unlock(&s->mic_mutex);
}

// ---------------------------------------------------------------------------
// 回呼
// ---------------------------------------------------------------------------

static void rp_event_cb(ChiakiEvent *event, void *user)
{
	RpSession *s = (RpSession *)user;

	JNIEnv *env = rp_env();
	if(!env)
		return;

	if((*env)->PushLocalFrame(env, 8) < 0)
	{
		(*env)->ExceptionClear(env);
		return;
	}

	jobject cb = s->java_cb;
	switch(event->type)
	{
		case CHIAKI_EVENT_CONNECTED:
			s->connected = true;
			(*env)->CallVoidMethod(env, cb, rp_ids.s_on_connected);
			break;

		case CHIAKI_EVENT_LOGIN_PIN_REQUEST:
			(*env)->CallVoidMethod(env, cb, rp_ids.s_on_login_pin_request,
					event->login_pin_request.pin_incorrect ? JNI_TRUE : JNI_FALSE);
			break;

		case CHIAKI_EVENT_QUIT:
		{
			// 會話結束後 audio sender 不能再用，先把麥克風收掉
			s->connected = false;
			rp_mic_stop(s);
			// 主機關了遠端遊玩時 chiaki-ng 只給 SESSION_REQUEST_UNKNOWN，使用者看到的是「原因不明」，
			// 手柄頁還會當成主機沒醒白等 30 秒。用 log 旁聽到的原始碼把這一種單獨分出來（見 jni_log.c）
			jint reason = (jint)event->quit.reason;
			if(event->quit.reason == CHIAKI_QUIT_REASON_SESSION_REQUEST_UNKNOWN
					&& rp_log_session_app_reason() == RP_APP_REASON_REMOTE_PLAY_DISABLED)
				reason = RP_QUIT_REASON_REMOTE_PLAY_DISABLED;
			(*env)->CallVoidMethod(env, cb, rp_ids.s_on_quit,
					reason,
					rp_new_string(env, event->quit.reason_str));
			break;
		}

		case CHIAKI_EVENT_RUMBLE:
			(*env)->CallVoidMethod(env, cb, rp_ids.s_on_rumble,
					(jint)event->rumble.left, (jint)event->rumble.right);
			break;

		case CHIAKI_EVENT_TRIGGER_EFFECTS:
			(*env)->CallVoidMethod(env, cb, rp_ids.s_on_trigger_effects,
					(jint)event->trigger_effects.type_left,
					(jint)event->trigger_effects.type_right,
					rp_new_byte_array(env, event->trigger_effects.left, sizeof(event->trigger_effects.left)),
					rp_new_byte_array(env, event->trigger_effects.right, sizeof(event->trigger_effects.right)));
			break;

		case CHIAKI_EVENT_LED_COLOR:
			(*env)->CallVoidMethod(env, cb, rp_ids.s_on_led_color,
					(jint)event->led_state[0], (jint)event->led_state[1], (jint)event->led_state[2]);
			break;

		case CHIAKI_EVENT_PLAYER_INDEX:
			(*env)->CallVoidMethod(env, cb, rp_ids.s_on_player_index, (jint)event->player_index);
			break;

		case CHIAKI_EVENT_MOTION_RESET:
			(*env)->CallVoidMethod(env, cb, rp_ids.s_on_motion_reset);
			break;

		case CHIAKI_EVENT_HAPTIC_INTENSITY:
			s->haptic_intensity = (int)event->intensity;
			(*env)->CallVoidMethod(env, cb, rp_ids.s_on_intensity,
					(jint)s->haptic_intensity, (jint)s->trigger_intensity);
			break;

		case CHIAKI_EVENT_TRIGGER_INTENSITY:
			s->trigger_intensity = (int)event->intensity;
			(*env)->CallVoidMethod(env, cb, rp_ids.s_on_intensity,
					(jint)s->haptic_intensity, (jint)s->trigger_intensity);
			break;

		// 主機鍵盤已整個拿掉（connect_info.enable_keyboard 恆為 false，見下方 sessionCreate 裡的說明），
		// 主機不會送這三種事件；萬一送了也不轉給 Kotlin
		case CHIAKI_EVENT_KEYBOARD_OPEN:
		case CHIAKI_EVENT_KEYBOARD_TEXT_CHANGE:
		case CHIAKI_EVENT_KEYBOARD_REMOTE_CLOSE:
			break;

		case CHIAKI_EVENT_NICKNAME_RECEIVED:
		{
			char nickname[sizeof(event->server_nickname) + 1];
			memcpy(nickname, event->server_nickname, sizeof(event->server_nickname));
			nickname[sizeof(event->server_nickname)] = '\0';
			(*env)->CallVoidMethod(env, cb, rp_ids.s_on_nickname_received, rp_new_string(env, nickname));
			break;
		}

		case CHIAKI_EVENT_VIDEO_FEC_FAILURE:
			(*env)->CallVoidMethod(env, cb, rp_ids.s_on_video_fec_failure,
					(jint)event->video_fec_failure.frame_index,
					event->video_fec_failure.idr_request_sent ? JNI_TRUE : JNI_FALSE);
			break;

		// DATA 通道的打洞由 chiaki-lib 內部做（session.c:571-589），它在打之前與打之後
		// 各回報一次，這是 07 §7.3 那個「[4/4] 建立直連」進度唯一的來源。
		// CTRL 通道不會走這裡：那是我們自己呼叫 punchHole 的。
		case CHIAKI_EVENT_HOLEPUNCH:
			(*env)->CallVoidMethod(env, cb, rp_ids.s_on_holepunch,
					event->data_holepunch.finished ? JNI_TRUE : JNI_FALSE);
			break;

		// 免 PIN 註冊（16 §4）。`auto_regist = true` 的會話在 PSN regist 成功後由
		// session.c:1105-1130 的 regist_cb 發這個事件（帶完整的 ChiakiRegisteredHost），
		// 緊接著以 CHIAKI_QUIT_REASON_STOPPED 結束會話、不進串流——所以這是那條路唯一
		// 拿得到主機金鑰的地方，漏接就等於註冊白做。
		//
		// 另開一層 local frame：外層只開了 8 格，而轉一個 RegisteredHost 要建十一個
		// local ref（五個字串、三個 byte array、物件本身）。
		case CHIAKI_EVENT_REGIST:
		{
			if((*env)->PushLocalFrame(env, 16) < 0)
			{
				(*env)->ExceptionClear(env);
				break;
			}
			jobject java_host = rp_registered_host_to_java(env, &event->host);
			if(java_host)
				(*env)->CallVoidMethod(env, cb, rp_ids.s_on_auto_registered, java_host);
			else
				CHIAKI_LOGE(&rp_log, "Failed to convert the auto-registered host");
			rp_check_exception(env, "onAutoRegistered");
			(*env)->PopLocalFrame(env, NULL);
			break;
		}

		default:
			break;
	}

	rp_check_exception(env, "session event");
	(*env)->PopLocalFrame(env, NULL);
}

/*
 * 主機回報「畫面上的內容不允許遠端遊玩」（27 A3）。
 *
 * chiaki-lib 在 ctrl.c 三處直接呼叫 display_sink.cantdisplay_cb、完全不檢查 NULL：
 * 連線回應帶 RP-Prohibit 標頭時（ctrl_connect，還在 CONNECTED 之前）、串流中收到 DISPLAYB
 * （例如主機切到受保護的影片 app）、以及恢復時的 DISPLAYA。以前沒註冊這個 sink，三處都是跳到空位址，
 * 就是 Vitals 上 ctrl_connect／ctrl_thread_func 那三個 SIGSEGV。
 *
 * 回呼在 ctrl 執行緒上。s->java_cb 在 chiaki_session_init 之前就建好、sessionFree 時才在
 * chiaki_session_fini 之後釋放；ctrl 執行緒由 session 執行緒在結束前 join（session.c:708-709），
 * Kotlin 端 close() 又是 stop → join → free 的順序，所以這裡拿到的 java_cb 一定還活著。
 */
static void rp_cant_display_cb(void *user, bool cant_display)
{
	RpSession *s = (RpSession *)user;

	CHIAKI_LOGI(&rp_log, "Console reports the stream %s", cant_display ? "can't be displayed" : "can be displayed again");

	JNIEnv *env = rp_env();
	if(!env)
		return;

	if((*env)->PushLocalFrame(env, 4) < 0)
	{
		(*env)->ExceptionClear(env);
		return;
	}
	(*env)->CallVoidMethod(env, s->java_cb, rp_ids.s_on_cant_display, cant_display ? JNI_TRUE : JNI_FALSE);
	rp_check_exception(env, "onCantDisplay");
	(*env)->PopLocalFrame(env, NULL);
}

static bool rp_video_sample_cb(uint8_t *buf, size_t buf_size, int32_t frames_lost, bool frame_recovered, void *user)
{
	RpSession *s = (RpSession *)user;

	JNIEnv *env = rp_env();
	if(!env)
		return false;

	// 視訊是熱路徑，直接管理 local ref，不進 local frame
	jobject byte_buffer = (*env)->NewDirectByteBuffer(env, buf, (jlong)buf_size);
	if(!byte_buffer)
	{
		rp_check_exception(env, "NewDirectByteBuffer");
		return false;
	}

	jboolean accepted = (*env)->CallBooleanMethod(env, s->java_cb, rp_ids.s_on_video_sample,
			byte_buffer, (jint)buf_size, (jint)frames_lost, frame_recovered ? JNI_TRUE : JNI_FALSE);
	(*env)->DeleteLocalRef(env, byte_buffer);

	if(rp_check_exception(env, "onVideoSample"))
		return false;
	return accepted == JNI_TRUE;
}

static void rp_audio_settings_cb(uint32_t channels, uint32_t rate, void *user)
{
	RpSession *s = (RpSession *)user;

	// 分路關著也要記：之後才開播時，格式早就送過了，不會再來一次
	rp_audio_tap_settings(s->audio_tap, channels, rate);
	rp_audio_output_settings(channels, rate, s->audio_output);

	JNIEnv *env = rp_env();
	if(!env)
		return;
	(*env)->CallVoidMethod(env, s->java_cb, rp_ids.s_on_audio_settings, (jint)channels, (jint)rate);
	rp_check_exception(env, "onAudioSettings");
}

/*
 * chiaki_opus_decoder 的 frame callback 傳進來的 samples_count 是 opus_decode() 的回傳值，
 * 也就是「每聲道的樣本數」（lib/include/chiaki/audio.h 的 frame_buf_size 就是
 * frame_size * channels * sizeof(int16_t)，opusdecoder.c 也是把回傳值原樣往下傳）。
 * Oboe 要的是「含所有聲道的 int16 總數」；少了乘上 channels 這一步，立體聲時每一幀
 * 只會推入一半的 PCM，消費端補零，聽起來就是規律的雜音。
 *
 * 直播分路放在 Oboe 之前，也就在本地靜音之前（靜音是在 Oboe 的消費端回呼裡把輸出清零）：
 * 純淨模式手機本地不出聲，直播照樣有遊戲聲（docs/28 §7.4 第 1 點）。
 */
static void rp_audio_frame_cb(int16_t *buf, size_t samples_count, void *user)
{
	RpSession *s = (RpSession *)user;
	const size_t channels = (size_t)s->opus_decoder.audio_header.channels;
	const size_t samples_total = samples_count * channels;
	if(atomic_load_explicit(&s->tap_enabled, memory_order_acquire))
		rp_audio_tap_frame(s->audio_tap, buf, samples_total);
	rp_audio_output_frame(buf, samples_total, s->audio_output);
}

// ---------------------------------------------------------------------------
// 生命週期
// ---------------------------------------------------------------------------

static void rp_session_release(JNIEnv *env, RpSession *s)
{
	rp_mic_stop(s);
	chiaki_mutex_fini(&s->mic_mutex);
	if(s->opus_inited)
	{
		chiaki_opus_decoder_fini(&s->opus_decoder);
		s->opus_inited = false;
	}
	if(s->audio_output)
	{
		rp_audio_output_free(s->audio_output);
		s->audio_output = NULL;
	}
	// 這裡生產端（音訊執行緒）已經隨 chiaki_session_fini 結束；讀取端由 RemoteSession.close 先把 ptr 歸零擋掉
	atomic_store_explicit(&s->tap_enabled, false, memory_order_release);
	if(s->audio_tap)
	{
		rp_audio_tap_free(s->audio_tap);
		s->audio_tap = NULL;
	}
	if(s->java_cb)
	{
		(*env)->DeleteGlobalRef(env, s->java_cb);
		s->java_cb = NULL;
	}
}

JNIEXPORT void JNICALL RP_FN(sessionCreate)(JNIEnv *env, jobject obj,
		jobject result, jobject info_obj, jobject callback)
{
	(void)obj;

	ChiakiErrorCode err = CHIAKI_ERR_SUCCESS;
	RpSession *s = NULL;
	char *host = NULL;

	if(!info_obj)
	{
		err = CHIAKI_ERR_INVALID_DATA;
		goto beach;
	}

	ChiakiConnectInfo connect_info;
	memset(&connect_info, 0, sizeof(connect_info));

	connect_info.ps5 = (*env)->GetBooleanField(env, info_obj, rp_ids.ci_ps5) == JNI_TRUE;

	jstring host_str = (jstring)(*env)->GetObjectField(env, info_obj, rp_ids.ci_host);
	host = rp_dup_jstring(env, host_str);
	if(!host)
	{
		err = CHIAKI_ERR_INVALID_DATA;
		goto beach;
	}
	connect_info.host = host;

	jbyteArray regist_key_array = (jbyteArray)(*env)->GetObjectField(env, info_obj, rp_ids.ci_regist_key);
	if(!regist_key_array
			|| (*env)->GetArrayLength(env, regist_key_array) != (jsize)sizeof(connect_info.regist_key))
	{
		CHIAKI_LOGE(&rp_log, "registKey has an invalid length");
		err = CHIAKI_ERR_INVALID_DATA;
		goto beach;
	}
	(*env)->GetByteArrayRegion(env, regist_key_array, 0,
			(jsize)sizeof(connect_info.regist_key), (jbyte *)connect_info.regist_key);

	jbyteArray morning_array = (jbyteArray)(*env)->GetObjectField(env, info_obj, rp_ids.ci_morning);
	if(!morning_array
			|| (*env)->GetArrayLength(env, morning_array) != (jsize)sizeof(connect_info.morning))
	{
		CHIAKI_LOGE(&rp_log, "morning has an invalid length");
		err = CHIAKI_ERR_INVALID_DATA;
		goto beach;
	}
	(*env)->GetByteArrayRegion(env, morning_array, 0,
			(jsize)sizeof(connect_info.morning), (jbyte *)connect_info.morning);

	connect_info.video_profile.width = (unsigned int)(*env)->GetIntField(env, info_obj, rp_ids.ci_width);
	connect_info.video_profile.height = (unsigned int)(*env)->GetIntField(env, info_obj, rp_ids.ci_height);
	connect_info.video_profile.max_fps = (unsigned int)(*env)->GetIntField(env, info_obj, rp_ids.ci_max_fps);
	connect_info.video_profile.bitrate = (unsigned int)(*env)->GetIntField(env, info_obj, rp_ids.ci_bitrate);
	connect_info.video_profile.codec = (ChiakiCodec)(*env)->GetIntField(env, info_obj, rp_ids.ci_codec);

	connect_info.video_profile_auto_downgrade =
			(*env)->GetBooleanField(env, info_obj, rp_ids.ci_video_profile_auto_downgrade) == JNI_TRUE;
	// 主機鍵盤功能已移除（2026-10-07）：
	// - 遠端（PSN）：控制通道一送 KEYBOARD_ENABLE，主機就不回資料通道的握手、最後回 "Server shutting down"，
	//   上游 chiaki-ng 64f3baae 也因此整個關掉；
	// - 本地：主機會彈輸入框，但 chiaki 的 KEYBOARD_TEXT_CHANGE_REQ（2020 年 PS4 時代逆向）在 PS5 上
	//   主機完全不回 TEXT_CHANGE_RES、文字送不進去，沒有任何開源實作驗證過這段協定。
	connect_info.enable_keyboard = false;
	connect_info.enable_dualsense =
			(*env)->GetBooleanField(env, info_obj, rp_ids.ci_enable_dualsense) == JNI_TRUE;
	connect_info.audio_video_disabled =
			(ChiakiDisableAudioVideo)(*env)->GetIntField(env, info_obj, rp_ids.ci_disable_audio_video);
	connect_info.auto_regist =
			(*env)->GetBooleanField(env, info_obj, rp_ids.ci_auto_regist) == JNI_TRUE;
	connect_info.packet_loss_max = (double)(*env)->GetDoubleField(env, info_obj, rp_ids.ci_packet_loss_max);
	connect_info.enable_idr_on_fec_failure =
			(*env)->GetBooleanField(env, info_obj, rp_ids.ci_enable_idr_on_fec_failure) == JNI_TRUE;

	jbyteArray psn_account_id_array = (jbyteArray)(*env)->GetObjectField(env, info_obj, rp_ids.ci_psn_account_id);
	if(psn_account_id_array
			&& (*env)->GetArrayLength(env, psn_account_id_array) == (jsize)sizeof(connect_info.psn_account_id))
	{
		(*env)->GetByteArrayRegion(env, psn_account_id_array, 0,
				(jsize)sizeof(connect_info.psn_account_id), (jbyte *)connect_info.psn_account_id);
	}

	// 遠端連線：已經打通的 holepunch session 指標由 Kotlin 端交進來（07 §3.2）。
	//
	// **所有權在這裡轉移**：chiaki_session_init 與 chiaki_session_fini 都會自己呼叫
	// chiaki_holepunch_session_fini（session.c:279、297），所以 Kotlin 端交出來之後
	// 就不能再 fini 一次。0 表示走區網直連，與 M0 的行為完全相同。
	jlong holepunch_ptr = (*env)->GetLongField(env, info_obj, rp_ids.ci_holepunch_ptr);
	connect_info.holepunch_session = (ChiakiHolepunchSession)(intptr_t)holepunch_ptr;
	connect_info.rudp_sock = NULL;

	if(rp_check_exception(env, "sessionCreate read info"))
	{
		err = CHIAKI_ERR_INVALID_DATA;
		goto beach;
	}

	s = CHIAKI_NEW(RpSession);
	if(!s)
	{
		err = CHIAKI_ERR_MEMORY;
		goto beach;
	}
	memset(s, 0, sizeof(*s));
	atomic_init(&s->tap_enabled, false);
	chiaki_mutex_init(&s->mic_mutex, false);

	s->java_cb = (*env)->NewGlobalRef(env, callback);
	if(!s->java_cb)
	{
		free(s);
		s = NULL;
		err = CHIAKI_ERR_MEMORY;
		goto beach;
	}

	err = chiaki_session_init(&s->session, &connect_info, &rp_log);
	if(err != CHIAKI_ERR_SUCCESS)
	{
		CHIAKI_LOGE(&rp_log, "Failed to init the session: %s", chiaki_error_string(err));
		rp_session_release(env, s);
		free(s);
		s = NULL;
		goto beach;
	}

	chiaki_session_set_event_cb(&s->session, rp_event_cb, s);
	chiaki_session_set_video_sample_cb(&s->session, rp_video_sample_cb, s);

	// 一定要在 chiaki_session_init 之後（init 會把整個 session memset 成 0）、chiaki_session_start 之前註冊：
	// RP-Prohibit 那一次發生在 ctrl 連線階段，比 CONNECTED 還早（27 A3）。
	// 手柄模式同樣要註冊，主機一樣會送；要不要提示由 Kotlin 端決定
	ChiakiCtrlDisplaySink display_sink;
	display_sink.user = s;
	display_sink.cantdisplay_cb = rp_cant_display_cb;
	chiaki_session_ctrl_set_display_sink(&s->session, &display_sink);

	s->audio_enabled = (connect_info.audio_video_disabled & CHIAKI_AUDIO_DISABLED) == 0;
	if(s->audio_enabled)
	{
		s->audio_output = rp_audio_output_new(&rp_log);
		s->audio_tap = rp_audio_tap_new();
		chiaki_opus_decoder_init(&s->opus_decoder, &rp_log);
		s->opus_inited = true;
		chiaki_opus_decoder_set_cb(&s->opus_decoder, rp_audio_settings_cb, rp_audio_frame_cb, s);

		ChiakiAudioSink audio_sink;
		chiaki_opus_decoder_get_sink(&s->opus_decoder, &audio_sink);
		chiaki_session_set_audio_sink(&s->session, &audio_sink);
	}

beach:
	free(host);
	rp_set_create_result(env, result, (int)err, (jlong)(intptr_t)s);
}

JNIEXPORT void JNICALL RP_FN(sessionFree)(JNIEnv *env, jobject obj, jlong ptr)
{
	(void)obj;
	RpSession *s = (RpSession *)(intptr_t)ptr;
	if(!s)
		return;
	rp_mic_stop(s); // audio sender 指向 session 的 takion，必須在 session fini 之前釋放
	chiaki_session_fini(&s->session);
	rp_session_release(env, s);
	free(s);
}

/**
 * 會話的即時統計（02 §4 的效能疊層）：`[rttUs, bitrateKbps, packetsReceived, packetsLost]`。
 *
 * 封包統計用 `reset = true` 讀，所以拿到的是**自上次呼叫以來**這段區間的收發量，
 * 呼叫端固定每秒問一次就得到每秒的遺失數——累計值在那裡看不出「現在很糟」。
 *
 * 回傳 null 代表指標無效。位元率是 libchiaki 依回饋通道估算出來的，串流前會是 0。
 */
JNIEXPORT jlongArray JNICALL RP_FN(sessionStats)(JNIEnv *env, jobject obj, jlong ptr)
{
	(void)obj;
	RpSession *s = (RpSession *)(intptr_t)ptr;
	if(!s)
		return NULL;

	uint64_t received = 0;
	uint64_t lost = 0;
	chiaki_packet_stats_get(&s->session.stream_connection.packet_stats, true, &received, &lost);

	jlong values[4] = {
		(jlong)s->session.rtt_us,
		(jlong)s->session.stream_connection.measured_bitrate,
		(jlong)received,
		(jlong)lost
	};
	jlongArray out = (*env)->NewLongArray(env, 4);
	if(!out)
	{
		rp_check_exception(env, "sessionStats NewLongArray");
		return NULL;
	}
	(*env)->SetLongArrayRegion(env, out, 0, 4, values);
	if(rp_check_exception(env, "sessionStats"))
		return NULL;
	return out;
}

JNIEXPORT jint JNICALL RP_FN(sessionStart)(JNIEnv *env, jobject obj, jlong ptr)
{
	(void)env;
	(void)obj;
	RpSession *s = (RpSession *)(intptr_t)ptr;
	if(!s)
		return (jint)CHIAKI_ERR_UNINITIALIZED;
	return (jint)chiaki_session_start(&s->session);
}

JNIEXPORT jint JNICALL RP_FN(sessionStop)(JNIEnv *env, jobject obj, jlong ptr)
{
	(void)env;
	(void)obj;
	RpSession *s = (RpSession *)(intptr_t)ptr;
	if(!s)
		return (jint)CHIAKI_ERR_UNINITIALIZED;
	return (jint)chiaki_session_stop(&s->session);
}

JNIEXPORT jint JNICALL RP_FN(sessionJoin)(JNIEnv *env, jobject obj, jlong ptr)
{
	(void)env;
	(void)obj;
	RpSession *s = (RpSession *)(intptr_t)ptr;
	if(!s)
		return (jint)CHIAKI_ERR_UNINITIALIZED;
	return (jint)chiaki_session_join(&s->session);
}

// ---------------------------------------------------------------------------
// 輸入與控制
// ---------------------------------------------------------------------------

JNIEXPORT void JNICALL RP_FN(sessionSetControllerState)(JNIEnv *env, jobject obj, jlong ptr,
		jint buttons, jint l2, jint r2, jint left_x, jint left_y, jint right_x, jint right_y,
		jintArray touches_array, jfloatArray motion_array)
{
	(void)obj;
	RpSession *s = (RpSession *)(intptr_t)ptr;
	if(!s)
		return;

	ChiakiControllerState state;
	chiaki_controller_state_set_idle(&state);

	state.buttons = (uint32_t)buttons;
	state.l2_state = (uint8_t)l2;
	state.r2_state = (uint8_t)r2;
	state.left_x = (int16_t)left_x;
	state.left_y = (int16_t)left_y;
	state.right_x = (int16_t)right_x;
	state.right_y = (int16_t)right_y;

	// touches：[id0, x0, y0, id1, x1, y1]，id 為 -1 表示無觸點
	if(touches_array && (*env)->GetArrayLength(env, touches_array) >= (jsize)(CHIAKI_CONTROLLER_TOUCHES_MAX * 3))
	{
		jint touches[CHIAKI_CONTROLLER_TOUCHES_MAX * 3];
		(*env)->GetIntArrayRegion(env, touches_array, 0, CHIAKI_CONTROLLER_TOUCHES_MAX * 3, touches);
		for(size_t i = 0; i < CHIAKI_CONTROLLER_TOUCHES_MAX; i++)
		{
			state.touches[i].id = (int8_t)touches[i * 3 + 0];
			state.touches[i].x = (uint16_t)touches[i * 3 + 1];
			state.touches[i].y = (uint16_t)touches[i * 3 + 2];
		}
	}

	// motion：[gyroXYZ, accelXYZ, orientXYZW]
	if(motion_array && (*env)->GetArrayLength(env, motion_array) >= 10)
	{
		jfloat motion[10];
		(*env)->GetFloatArrayRegion(env, motion_array, 0, 10, motion);
		state.gyro_x = motion[0];
		state.gyro_y = motion[1];
		state.gyro_z = motion[2];
		state.accel_x = motion[3];
		state.accel_y = motion[4];
		state.accel_z = motion[5];
		state.orient_x = motion[6];
		state.orient_y = motion[7];
		state.orient_z = motion[8];
		state.orient_w = motion[9];
	}

	if(rp_check_exception(env, "sessionSetControllerState"))
		return;

	chiaki_session_set_controller_state(&s->session, &state);
}

JNIEXPORT jint JNICALL RP_FN(sessionSetLoginPin)(JNIEnv *env, jobject obj, jlong ptr, jstring pin_str)
{
	(void)obj;
	RpSession *s = (RpSession *)(intptr_t)ptr;
	if(!s)
		return (jint)CHIAKI_ERR_UNINITIALIZED;
	char *pin = rp_dup_jstring(env, pin_str);
	if(!pin)
		return (jint)CHIAKI_ERR_INVALID_DATA;
	ChiakiErrorCode err = chiaki_session_set_login_pin(&s->session, (const uint8_t *)pin, strlen(pin));
	free(pin);
	return (jint)err;
}

JNIEXPORT jint JNICALL RP_FN(sessionRequestIdr)(JNIEnv *env, jobject obj, jlong ptr)
{
	(void)env;
	(void)obj;
	RpSession *s = (RpSession *)(intptr_t)ptr;
	if(!s)
		return (jint)CHIAKI_ERR_UNINITIALIZED;
	return (jint)chiaki_session_request_idr(&s->session);
}

JNIEXPORT jint JNICALL RP_FN(sessionGoToBed)(JNIEnv *env, jobject obj, jlong ptr)
{
	(void)env;
	(void)obj;
	RpSession *s = (RpSession *)(intptr_t)ptr;
	if(!s)
		return (jint)CHIAKI_ERR_UNINITIALIZED;
	return (jint)chiaki_session_goto_bed(&s->session);
}

JNIEXPORT jint JNICALL RP_FN(sessionGoHome)(JNIEnv *env, jobject obj, jlong ptr)
{
	(void)env;
	(void)obj;
	RpSession *s = (RpSession *)(intptr_t)ptr;
	if(!s)
		return (jint)CHIAKI_ERR_UNINITIALIZED;
	return (jint)chiaki_session_go_home(&s->session);
}

JNIEXPORT void JNICALL RP_FN(sessionSetAudioMuted)(JNIEnv *env, jobject obj, jlong ptr, jboolean muted)
{
	(void)env;
	(void)obj;
	RpSession *s = (RpSession *)(intptr_t)ptr;
	if(!s || !s->audio_output)
		return;
	rp_audio_output_set_muted(s->audio_output, muted == JNI_TRUE);
}

// ---------------------------------------------------------------------------
// 直播的遊戲聲分路（docs/28 §7.4）
// ---------------------------------------------------------------------------

/**
 * 開關分路。打開時清空環（上一次開播的舊資料不會跑進這一場）。
 * 回傳 false：這個會話沒有音訊（控制器模式），或環配置失敗。
 */
JNIEXPORT jboolean JNICALL RP_FN(sessionSetAudioTapEnabled)(JNIEnv *env, jobject obj, jlong ptr, jboolean enabled)
{
	(void)env;
	(void)obj;
	RpSession *s = (RpSession *)(intptr_t)ptr;
	if(!s || !s->audio_tap)
		return JNI_FALSE;
	if(enabled != JNI_TRUE)
	{
		atomic_store_explicit(&s->tap_enabled, false, memory_order_release);
		return JNI_TRUE;
	}
	if(!rp_audio_tap_prepare_enable(s->audio_tap))
		return JNI_FALSE;
	// release：生產端 acquire 讀到 true 時，一定也看得到 prepare_enable 配置好的環
	atomic_store_explicit(&s->tap_enabled, true, memory_order_release);
	return JNI_TRUE;
}

/**
 * 不阻塞地取走分路裡的 PCM16（LE、聲道交錯），寫到 direct [buffer] 的 [offset] 起，最多 [max_bytes]。
 * 回傳拷了幾個位元組，一定是 `2 * channels` 的倍數；分路沒開、還沒有格式或沒資料回 0。
 * 不碰 buffer 的 position，由 Kotlin 端自己推。
 */
JNIEXPORT jint JNICALL RP_FN(sessionReadAudioTap)(JNIEnv *env, jobject obj, jlong ptr,
		jobject buffer, jint offset, jint max_bytes)
{
	(void)obj;
	RpSession *s = (RpSession *)(intptr_t)ptr;
	if(!s || !s->audio_tap || !buffer || offset < 0 || max_bytes <= 0)
		return 0;
	if(!atomic_load_explicit(&s->tap_enabled, memory_order_acquire))
		return 0;
	uint8_t *base = (uint8_t *)(*env)->GetDirectBufferAddress(env, buffer);
	jlong capacity = (*env)->GetDirectBufferCapacity(env, buffer);
	if(!base || capacity <= 0 || (jlong)offset >= capacity)
		return 0;
	jlong room = capacity - (jlong)offset;
	size_t want = (size_t)((jlong)max_bytes < room ? (jlong)max_bytes : room);
	return (jint)rp_audio_tap_read(s->audio_tap, base + offset, want);
}

// ---------------------------------------------------------------------------
// 麥克風
// ---------------------------------------------------------------------------

JNIEXPORT jint JNICALL RP_FN(sessionMicrophoneStart)(JNIEnv *env, jobject obj, jlong ptr, jint channels)
{
	(void)env;
	(void)obj;
	RpSession *s = (RpSession *)(intptr_t)ptr;
	if(!s)
		return (jint)CHIAKI_ERR_UNINITIALIZED;
	if(channels != 1 && channels != 2)
		return (jint)CHIAKI_ERR_INVALID_DATA;
	if(!s->connected)
		return (jint)CHIAKI_ERR_DISCONNECTED;

	chiaki_mutex_lock(&s->mic_mutex);
	rp_mic_stop_locked(s);
	chiaki_opus_encoder_init(&s->opus_encoder, &rp_log);
	ChiakiAudioHeader header;
	chiaki_audio_header_set(&header, (uint8_t)channels, 16, RP_MIC_RATE, RP_MIC_FRAME_SAMPLES);
	chiaki_opus_encoder_header(&header, &s->opus_encoder, &s->session);
	if(!s->opus_encoder.opus_encoder)
	{
		chiaki_opus_encoder_fini(&s->opus_encoder);
		chiaki_mutex_unlock(&s->mic_mutex);
		CHIAKI_LOGE(&rp_log, "Microphone: opus encoder init failed");
		return (jint)CHIAKI_ERR_UNKNOWN;
	}
	s->mic_inited = true;
	s->mic_channels = channels;
	chiaki_mutex_unlock(&s->mic_mutex);

	ChiakiErrorCode err = chiaki_session_connect_microphone(&s->session);
	if(err != CHIAKI_ERR_SUCCESS)
	{
		CHIAKI_LOGE(&rp_log, "Microphone: connect failed: %s", chiaki_error_string(err));
		rp_mic_stop(s);
	}
	return (jint)err;
}

JNIEXPORT void JNICALL RP_FN(sessionMicrophoneFrame)(JNIEnv *env, jobject obj, jlong ptr, jshortArray pcm)
{
	(void)obj;
	RpSession *s = (RpSession *)(intptr_t)ptr;
	if(!s || !pcm)
		return;
	int16_t buf[RP_MIC_FRAME_SAMPLES * 2];
	chiaki_mutex_lock(&s->mic_mutex);
	if(!s->mic_inited || !s->connected)
	{
		chiaki_mutex_unlock(&s->mic_mutex);
		return;
	}
	jsize expected = (jsize)(RP_MIC_FRAME_SAMPLES * s->mic_channels);
	if((*env)->GetArrayLength(env, pcm) != expected)
	{
		chiaki_mutex_unlock(&s->mic_mutex);
		return;
	}
	(*env)->GetShortArrayRegion(env, pcm, 0, expected, (jshort *)buf);
	if(!rp_check_exception(env, "sessionMicrophoneFrame"))
		chiaki_opus_encoder_frame(buf, &s->opus_encoder);
	chiaki_mutex_unlock(&s->mic_mutex);
}

JNIEXPORT void JNICALL RP_FN(sessionMicrophoneStop)(JNIEnv *env, jobject obj, jlong ptr)
{
	(void)env;
	(void)obj;
	RpSession *s = (RpSession *)(intptr_t)ptr;
	if(!s)
		return;
	rp_mic_stop(s);
}

JNIEXPORT jint JNICALL RP_FN(sessionSetMicrophoneMuted)(JNIEnv *env, jobject obj, jlong ptr, jboolean muted)
{
	(void)env;
	(void)obj;
	RpSession *s = (RpSession *)(intptr_t)ptr;
	if(!s)
		return (jint)CHIAKI_ERR_UNINITIALIZED;
	return (jint)chiaki_session_toggle_microphone(&s->session, muted == JNI_TRUE);
}
