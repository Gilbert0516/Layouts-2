// SPDX-License-Identifier: AGPL-3.0-only
//
// 改自 chiaki-ng android/app/src/main/cpp/audio-output.cpp（同為 AGPL）。
// 差異：改用 Oboe 的 shared_ptr API、自己的環形緩衝、加上靜音、過深緩衝收回到目標深度的
// drop-oldest 策略、啟動預充，以及 underrun／flush／overrun／error 四項計數
// （02 §5；沒有計數器時，這條路徑的異常只能靠人耳猜）。

#include "audio_output.h"

#include <atomic>
#include <chrono>
#include <cstring>

#ifndef REMOTEPAD_NO_OBOE

#include "ring_buffer.hpp"

#include <memory>
#include <mutex>

#include <oboe/Oboe.h>

// 48kHz 立體聲 I16 約 192000 bytes/s；64KB 約等於 170ms，足夠吸收抖動
static constexpr size_t kRingCapacity = 64 * 1024;
// 緩衝深度上限即延遲上限，超過就丟最舊的資料（02 §5：超過 120ms 丟舊資料）
static constexpr size_t kMaxBufferedMs = 120;
// 丟舊資料時收回到的目標深度。不清到 0：清到 0 之後下一次回呼必然拿不到資料，
// 每次 flush 都會夾一段補零的靜音，時鐘漂移下就是每隔幾分鐘一次可聽見的跳躍。
static constexpr size_t kTargetBufferedMs = 50;
// 串流剛開始（或重開流之後）緩衝是空的，消費端先補零墊到目標深度再開始出聲（見 primed）；
// 那段補零不是真的 underrun，不進計數器。
// 連續重開的次數上限：裝置真的壞掉時不要無限重試把 log 洗爆
static constexpr int kMaxReopenAttempts = 3;
// 診斷摘要的最小間隔，避免每一幀都寫 log
static constexpr int64_t kReportIntervalMs = 5000;

struct AudioOutput;

class AudioOutputCallback : public oboe::AudioStreamDataCallback, public oboe::AudioStreamErrorCallback
{
public:
	explicit AudioOutputCallback(AudioOutput *owner) : owner_(owner) {}
	oboe::DataCallbackResult onAudioReady(oboe::AudioStream *stream, void *audio_data, int32_t num_frames) override;
	void onErrorAfterClose(oboe::AudioStream *stream, oboe::Result error) override;

private:
	AudioOutput *owner_;
};

struct AudioOutput
{
	ChiakiLog *log = nullptr;
	std::shared_ptr<oboe::AudioStream> stream;
	AudioOutputCallback callback;
	ByteRingBuffer buffer{kRingCapacity};
	std::mutex stream_mutex;
	std::atomic<bool> muted{false};
	std::atomic<size_t> max_buffered_bytes{kRingCapacity};
	// flush 收回到的目標深度，與 max_buffered_bytes 一樣在開流時依 rate／channels 換算
	std::atomic<size_t> target_buffered_bytes{0};
	// 只給診斷用：把位元組數換算回毫秒
	std::atomic<size_t> bytes_per_ms{1};

	// 上一次 rp_audio_output_settings 拿到的格式，錯誤恢復時用同一組參數重開
	// （只在持有 stream_mutex 時讀寫）
	uint32_t last_channels = 0;
	uint32_t last_rate = 0;
	int reopen_attempts = 0;

	// 診斷計數：生產端與 Oboe 回呼端各自累加，讀取端只看累計值
	std::atomic<uint64_t> underrun_bytes{0};
	std::atomic<uint64_t> ring_overrun_bytes{0};
	std::atomic<uint64_t> flush_requests{0};
	std::atomic<uint64_t> flush_dropped_bytes{0};
	std::atomic<uint64_t> stream_errors{0};
	// 生產端發現緩衝過深時舉手，由消費端在回呼裡丟掉最舊的資料：
	// read 游標平常只有消費端能動（見 ring_buffer.hpp 的 SPSC 約定）
	std::atomic<bool> flush_requested{false};
	// 緩衝第一次達到目標深度之前只補零、不 Pop、不計 underrun
	std::atomic<bool> primed{false};
	// Oboe 錯誤回呼舉手，由生產端在下一幀持 stream_mutex 重開：
	// 在錯誤回呼裡重建 stream 容易和 rp_audio_output_settings 互鎖
	std::atomic<bool> reopen_requested{false};
	std::atomic<int64_t> last_report_ms{0};

	AudioOutput() : callback(this) {}

	/** 每 [kReportIntervalMs] 最多一行；五項計數都是 0 就不印，免得洗版。 */
	void reportIfDue()
	{
		const int64_t now_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
			std::chrono::steady_clock::now().time_since_epoch()).count();
		int64_t last = last_report_ms.load(std::memory_order_relaxed);
		if(now_ms - last < kReportIntervalMs)
			return;
		if(!last_report_ms.compare_exchange_strong(last, now_ms, std::memory_order_relaxed))
			return;

		const uint64_t underrun = underrun_bytes.load(std::memory_order_relaxed);
		const uint64_t overrun = ring_overrun_bytes.load(std::memory_order_relaxed);
		const uint64_t flushes = flush_requests.load(std::memory_order_relaxed);
		const uint64_t dropped = flush_dropped_bytes.load(std::memory_order_relaxed);
		const uint64_t errors = stream_errors.load(std::memory_order_relaxed);
		if(underrun == 0 && overrun == 0 && flushes == 0 && dropped == 0 && errors == 0)
			return;

		const size_t per_ms = bytes_per_ms.load(std::memory_order_relaxed);
		const size_t buffered_ms = buffer.Available() / (per_ms ? per_ms : 1);

		CHIAKI_LOGW(log,
			"Audio output 5s: buffered=%zums underrun=%zub flush=%u(dropped %zub) ring_overrun=%zub errors=%u",
			buffered_ms, (size_t)underrun, (unsigned)flushes, (size_t)dropped,
			(size_t)overrun, (unsigned)errors);
	}
};

oboe::DataCallbackResult AudioOutputCallback::onAudioReady(oboe::AudioStream *stream, void *audio_data, int32_t num_frames)
{
	auto *buf = reinterpret_cast<uint8_t *>(audio_data);

	// 上游的 Android 版有這道檢查，我們以前沒有：格式一旦不是 I16，後面所有換算都是錯的
	if(stream->getFormat() != oboe::AudioFormat::I16)
	{
		CHIAKI_LOGE(owner_->log, "Audio output stream format is not I16, stopping");
		return oboe::DataCallbackResult::Stop;
	}

	const size_t requested = static_cast<size_t>(stream->getBytesPerFrame()) * static_cast<size_t>(num_frames);
	const size_t target = owner_->target_buffered_bytes.load(std::memory_order_relaxed);

	// 生產端說緩衝過深：由這裡（唯一的消費端）丟掉最舊的資料，但只收回到目標深度，
	// 讓後面的回呼還有東西可以放。丟掉的量記在 flush_dropped_bytes，不算 underrun。
	if(owner_->flush_requested.exchange(false, std::memory_order_acq_rel))
	{
		const size_t available = owner_->buffer.Available();
		if(available > target)
		{
			const size_t drop = available - target;
			owner_->buffer.Drop(drop);
			owner_->flush_dropped_bytes.fetch_add(drop, std::memory_order_relaxed);
		}
	}

	// 啟動預充：緩衝第一次到達目標深度之前先出靜音，不 Pop 也不計 underrun。
	// 否則串流剛開始的那幾十毫秒一定是「Pop 拿到 0 → 補零 → 記一筆 underrun」，
	// 計數器一開場就髒掉。flush 之後緩衝還有目標深度，不需要重新預充。
	if(!owner_->primed.load(std::memory_order_relaxed))
	{
		if(target == 0 || owner_->buffer.Available() >= target)
			owner_->primed.store(true, std::memory_order_relaxed);
		else
		{
			memset(buf, 0, requested);
			owner_->reportIfDue();
			return oboe::DataCallbackResult::Continue;
		}
	}

	const size_t delivered = owner_->buffer.Pop(buf, requested);
	if(delivered < requested)
	{
		owner_->underrun_bytes.fetch_add(requested - delivered, std::memory_order_relaxed);
		memset(buf + delivered, 0, requested - delivered);
	}

	if(owner_->muted.load(std::memory_order_relaxed))
		memset(buf, 0, requested);

	owner_->reportIfDue();

	return oboe::DataCallbackResult::Continue;
}

void AudioOutputCallback::onErrorAfterClose(oboe::AudioStream *stream, oboe::Result error)
{
	(void)stream;
	// 這裡只舉手，不在回呼裡重建：重開要 channels／rate 與 stream_mutex，
	// 在錯誤回呼裡拿同一把鎖容易和 rp_audio_output_settings 互鎖。
	// 真正的重開由生產端在下一幀做（rp_audio_output_frame → rp_audio_output_reopen_if_needed）。
	owner_->stream_errors.fetch_add(1, std::memory_order_relaxed);
	owner_->reopen_requested.store(true, std::memory_order_release);
	CHIAKI_LOGE(owner_->log, "Audio output stream error: %s", oboe::convertToText(error));
}

/** 依 channels／rate 把毫秒換成位元組數（I16）。 */
static size_t rp_audio_bytes_for_ms(uint32_t channels, uint32_t rate, size_t ms)
{
	return static_cast<size_t>(rate) * channels * sizeof(int16_t) * ms / 1000;
}

/**
 * 用 [ao->last_channels]／[ao->last_rate] 開啟並啟動 stream，順便重算緩衝門檻、
 * 清空環並重置預充。呼叫端必須持有 [ao->stream_mutex]，且此時消費端必須已經停掉
 * （本函式一進來就會 stop()＋close() 舊的 stream）。回傳是否成功。
 */
static bool rp_audio_output_open_stream_locked(AudioOutput *ao)
{
	if(ao->stream)
	{
		ao->stream->stop();
		ao->stream->close();
		ao->stream.reset();
	}

	const uint32_t channels = ao->last_channels;
	const uint32_t rate = ao->last_rate;

	// 格式改變時，環裡的舊位元組數與新格式已經對不上，留著會變成一開始的爆音。
	// 這一步在消費端已經停掉之後做，所以由生產端清空是安全的。
	ao->buffer.Drop(ao->buffer.Available());
	ao->flush_requested.store(false, std::memory_order_relaxed);
	ao->primed.store(false, std::memory_order_relaxed);

	size_t max_buffered = rp_audio_bytes_for_ms(channels, rate, kMaxBufferedMs);
	if(max_buffered == 0 || max_buffered > kRingCapacity)
		max_buffered = kRingCapacity;
	ao->max_buffered_bytes.store(max_buffered, std::memory_order_relaxed);

	size_t target = rp_audio_bytes_for_ms(channels, rate, kTargetBufferedMs);
	if(target == 0 || target >= max_buffered)
		target = max_buffered / 2;
	ao->target_buffered_bytes.store(target, std::memory_order_relaxed);

	size_t per_ms = rp_audio_bytes_for_ms(channels, rate, 1);
	ao->bytes_per_ms.store(per_ms ? per_ms : 1, std::memory_order_relaxed);

	oboe::AudioStreamBuilder builder;
	builder.setPerformanceMode(oboe::PerformanceMode::LowLatency)
		->setSharingMode(oboe::SharingMode::Exclusive)
		->setFormat(oboe::AudioFormat::I16)
		->setChannelCount(static_cast<int32_t>(channels))
		->setSampleRate(static_cast<int32_t>(rate))
		->setUsage(oboe::Usage::Game)
		->setDataCallback(&ao->callback)
		->setErrorCallback(&ao->callback);

	oboe::Result result = builder.openStream(ao->stream);
	if(result != oboe::Result::OK)
	{
		CHIAKI_LOGE(ao->log, "Failed to open the audio output stream: %s", oboe::convertToText(result));
		ao->stream.reset();
		return false;
	}

	result = ao->stream->requestStart();
	if(result != oboe::Result::OK)
	{
		CHIAKI_LOGE(ao->log, "Failed to start the audio output stream: %s", oboe::convertToText(result));
		ao->stream->close();
		ao->stream.reset();
		return false;
	}

	// 實際開出來的格式與主機送來的 header 不一致時，Oboe 不會替我們重新取樣，
	// 聲音會走音或出現規律雜音。先講清楚，免得下次又從 app 層找原因。
	CHIAKI_LOGI(ao->log,
		"Audio output started: requested %u ch / %u Hz, actual %d ch / %d Hz, %d frames per burst, "
		"target %zu ms / max %zu ms",
		channels, rate,
		ao->stream->getChannelCount(), ao->stream->getSampleRate(), ao->stream->getFramesPerBurst(),
		kTargetBufferedMs, kMaxBufferedMs);
	if(ao->stream->getChannelCount() != static_cast<int32_t>(channels) ||
		ao->stream->getSampleRate() != static_cast<int32_t>(rate))
	{
		CHIAKI_LOGW(ao->log, "Audio output opened with a different format than the stream header");
	}
	return true;
}

/**
 * 生產端執行緒：看到錯誤回呼舉的手就用上一次的格式重開。
 * 放在生產端而不是回呼裡，是為了避開 stream_mutex 的互鎖；此時 Oboe 已經關閉了
 * 出錯的 stream（onErrorAfterClose），消費端不會再進 onAudioReady。
 */
static void rp_audio_output_reopen_if_needed(AudioOutput *ao)
{
	if(!ao->reopen_requested.load(std::memory_order_acquire))
		return;

	std::lock_guard<std::mutex> lock(ao->stream_mutex);
	if(!ao->reopen_requested.exchange(false, std::memory_order_acq_rel))
		return;
	if(ao->last_channels == 0 || ao->last_rate == 0)
	{
		CHIAKI_LOGE(ao->log, "Audio output reopen skipped: no format from rp_audio_output_settings yet");
		return;
	}
	if(ao->reopen_attempts >= kMaxReopenAttempts)
	{
		CHIAKI_LOGE(ao->log,
			"Audio output reopen gave up after %d attempts, staying silent until the next settings change",
			ao->reopen_attempts);
		return;
	}

	ao->reopen_attempts++;
	CHIAKI_LOGW(ao->log, "Audio output reopening after a stream error (attempt %d/%d)",
		ao->reopen_attempts, kMaxReopenAttempts);
	if(!rp_audio_output_open_stream_locked(ao) && ao->reopen_attempts < kMaxReopenAttempts)
	{
		// 開失敗就不會再有錯誤回呼，自己把手舉回去，下一幀再試（仍受上限約束）
		ao->reopen_requested.store(true, std::memory_order_release);
	}
}

extern "C" void *rp_audio_output_new(ChiakiLog *log)
{
	auto *ao = new AudioOutput();
	ao->log = log;
	return ao;
}

extern "C" void rp_audio_output_free(void *audio_output)
{
	if(!audio_output)
		return;
	auto *ao = reinterpret_cast<AudioOutput *>(audio_output);
	{
		std::lock_guard<std::mutex> lock(ao->stream_mutex);
		ao->reopen_requested.store(false, std::memory_order_relaxed);
		if(ao->stream)
		{
			ao->stream->stop();
			ao->stream->close();
			ao->stream.reset();
		}
	}
	delete ao;
}

extern "C" void rp_audio_output_settings(uint32_t channels, uint32_t rate, void *audio_output)
{
	if(!audio_output)
		return;
	auto *ao = reinterpret_cast<AudioOutput *>(audio_output);
	std::lock_guard<std::mutex> lock(ao->stream_mutex);

	ao->last_channels = channels;
	ao->last_rate = rate;
	// 新的格式＝新的一輪，重開次數重新計；否則上一次串流用掉的額度會讓這次一次都不能重開
	ao->reopen_attempts = 0;
	ao->reopen_requested.store(false, std::memory_order_relaxed);

	rp_audio_output_open_stream_locked(ao);
}

extern "C" void rp_audio_output_frame(int16_t *buf, size_t samples_count, void *audio_output)
{
	if(!audio_output || !buf)
		return;
	auto *ao = reinterpret_cast<AudioOutput *>(audio_output);

	// 錯誤恢復只在生產端做（見 rp_audio_output_reopen_if_needed 的說明）
	rp_audio_output_reopen_if_needed(ao);

	const size_t size = samples_count * sizeof(int16_t);
	if(size == 0)
		return;

	const size_t max_buffered = ao->max_buffered_bytes.load(std::memory_order_relaxed);
	// 緩衝深度上限即延遲上限。滿了就舉手請消費端把最舊的資料丟到剩目標深度，這一幀照樣寫入
	// （環容量比上限大，寫得進去），不做半包寫入（會打亂聲道對齊），
	// 也不從生產端動 read 游標（那會和消費端搶同一個原子變數）。
	if(ao->buffer.Available() + size > max_buffered)
	{
		ao->flush_requests.fetch_add(1, std::memory_order_relaxed);
		ao->flush_requested.store(true, std::memory_order_release);
	}

	const size_t pushed = ao->buffer.Push(reinterpret_cast<const uint8_t *>(buf), size);
	if(pushed < size)
	{
		// 只有環容量（64KB）真的滿了才會走到這裡
		ao->ring_overrun_bytes.fetch_add(size - pushed, std::memory_order_relaxed);
		CHIAKI_LOGV(ao->log, "Audio output ring full, %zu bytes dropped", size - pushed);
	}
}

extern "C" void rp_audio_output_set_muted(void *audio_output, bool muted)
{
	if(!audio_output)
		return;
	reinterpret_cast<AudioOutput *>(audio_output)->muted.store(muted, std::memory_order_relaxed);
}

#else // REMOTEPAD_NO_OBOE

// 不帶 Oboe 的建置（只用於不經 Gradle 直接跑 CMake 驗證編譯時）

struct AudioOutputStub
{
	ChiakiLog *log = nullptr;
	std::atomic<bool> muted{false};
};

extern "C" void *rp_audio_output_new(ChiakiLog *log)
{
	auto *ao = new AudioOutputStub();
	ao->log = log;
	return ao;
}

extern "C" void rp_audio_output_free(void *audio_output)
{
	delete reinterpret_cast<AudioOutputStub *>(audio_output);
}

extern "C" void rp_audio_output_settings(uint32_t channels, uint32_t rate, void *audio_output)
{
	(void)channels;
	(void)rate;
	(void)audio_output;
}

extern "C" void rp_audio_output_frame(int16_t *buf, size_t samples_count, void *audio_output)
{
	(void)buf;
	(void)samples_count;
	(void)audio_output;
}

extern "C" void rp_audio_output_set_muted(void *audio_output, bool muted)
{
	if(!audio_output)
		return;
	reinterpret_cast<AudioOutputStub *>(audio_output)->muted.store(muted, std::memory_order_relaxed);
}

#endif // REMOTEPAD_NO_OBOE
