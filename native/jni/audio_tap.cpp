// SPDX-License-Identifier: AGPL-3.0-only
//
// 遊戲聲 PCM 分路的實作（介面與執行緒約定見 audio_tap.h，docs/28 §7.4 第 1 點）。
//
// 跟 audio_output.cpp 一樣用 ring_buffer.hpp 的 SPSC 環，也一樣守「read 游標只有消費端能動」：
// 生產端發現環太深時只舉手（flush_requested），由消費端在下一次讀取時丟掉最舊的資料；
// 打開分路與換格式時要清空環，同樣是舉手（reset_requested）由消費端自己清。
// 這樣生產端（主機的音訊執行緒）從頭到尾只有原子操作和 memcpy，不拿鎖、不配置記憶體。

#include "audio_tap.h"
#include "ring_buffer.hpp"

#include <atomic>
#include <mutex>

#include <chiaki/log.h>

extern "C" ChiakiLog rp_log;

// 環的實際容量：512 KiB，48kHz 立體聲約 2.7 秒。邏輯上限最多用一半（kMaxBufferedMs 的 1 秒是 192000 位元組，
// 比一半的 262144 小，以 1 秒為準），剩下的是留給「生產端已經舉手、消費端還沒來得及丟」那段時間的餘裕，
// 免得一舉手就開始整幀丟新資料。
//
// 一定要是 2 的冪：ByteRingBuffer 的游標是一路累加的 size_t，用 `% capacity` 取位置。32 位元 ABI
// （armeabi-v7a、x86）上 size_t 累計到 4 GiB 會繞回 0，容量不是 2 的冪時繞回前後的 `% capacity` 不連續，
// 那一刻會讀到一段舊資料（原本的 384 KiB 在 48kHz 立體聲下約每 6.2 小時碰一次）。2 的冪整除 2^32，
// 繞回點剛好落在環的邊界上，位置是連續的。64 位元 ABI 不會繞回，但同一份程式碼一起守。
// ring_buffer.hpp 本身不改（Oboe 輸出那一路也在用，那邊的容量另外看）。
static constexpr size_t kRingCapacity = 512 * 1024;
static_assert((kRingCapacity & (kRingCapacity - 1)) == 0, "kRingCapacity 必須是 2 的冪（size_t 游標繞回時才連續）");
// 環裡最多留多久：超過就請消費端丟最舊的。直播的混音端自己還有一層 80ms 左右的抖動緩衝，
// 這裡只是運輸層，留 1 秒是為了吸收混音執行緒偶爾被排程延遲，不是為了延遲本身。
// rp_audio_tap_settings 會把它夾在 kRingCapacity / 2 以內（一般格式下 1 秒小於一半，不會被夾）。
static constexpr size_t kMaxBufferedMs = 1000;

struct AudioTap
{
	// prepare_enable 與 free 之間的互斥（都在非熱路徑上）。生產端與讀取端都不拿這把鎖。
	std::mutex alloc_mutex;
	std::atomic<ByteRingBuffer *> ring{nullptr};

	// 生產端在 settings 寫、消費端在 read 讀
	std::atomic<uint32_t> channels{0};
	std::atomic<uint32_t> rate{0};
	std::atomic<size_t> max_buffered_bytes{kRingCapacity / 2};

	std::atomic<bool> reset_requested{true};
	std::atomic<bool> flush_requested{false};

	// 診斷計數：只在 free 時印一次摘要，熱路徑不寫 log
	std::atomic<uint64_t> overrun_bytes{0};
	std::atomic<uint64_t> flushes{0};
	std::atomic<uint64_t> flushed_bytes{0};
	std::atomic<uint64_t> delivered_bytes{0};
};

static size_t rp_tap_frame_bytes(uint32_t channels)
{
	return static_cast<size_t>(channels) * sizeof(int16_t);
}

extern "C" void *rp_audio_tap_new(void)
{
	return new AudioTap();
}

extern "C" void rp_audio_tap_free(void *opaque)
{
	if(!opaque)
		return;
	auto *tap = reinterpret_cast<AudioTap *>(opaque);
	ByteRingBuffer *ring;
	{
		std::lock_guard<std::mutex> lock(tap->alloc_mutex);
		ring = tap->ring.exchange(nullptr, std::memory_order_acq_rel);
	}
	if(ring)
	{
		CHIAKI_LOGI(&rp_log, "Audio tap closed: delivered %llu bytes, ring full dropped %llu bytes, %llu flushes (%llu bytes)",
			(unsigned long long)tap->delivered_bytes.load(std::memory_order_relaxed),
			(unsigned long long)tap->overrun_bytes.load(std::memory_order_relaxed),
			(unsigned long long)tap->flushes.load(std::memory_order_relaxed),
			(unsigned long long)tap->flushed_bytes.load(std::memory_order_relaxed));
		delete ring;
	}
	delete tap;
}

extern "C" void rp_audio_tap_settings(void *opaque, uint32_t channels, uint32_t rate)
{
	if(!opaque)
		return;
	auto *tap = reinterpret_cast<AudioTap *>(opaque);

	size_t max_buffered = static_cast<size_t>(rate) * rp_tap_frame_bytes(channels) * kMaxBufferedMs / 1000;
	const size_t frame_bytes = rp_tap_frame_bytes(channels);
	if(max_buffered == 0 || max_buffered > kRingCapacity / 2)
		max_buffered = kRingCapacity / 2;
	if(frame_bytes > 0)
		max_buffered -= max_buffered % frame_bytes;
	tap->max_buffered_bytes.store(max_buffered, std::memory_order_relaxed);

	// 先舉 reset 再換格式：消費端一定先看 reset（acquire）再讀 channels，
	// 最壞情況是一次讀取用新格式對齊了少量舊資料，下一次讀取就被 reset 清掉。換格式在一場串流裡幾乎不會發生。
	tap->reset_requested.store(true, std::memory_order_release);
	tap->rate.store(rate, std::memory_order_relaxed);
	tap->channels.store(channels, std::memory_order_release);
}

extern "C" bool rp_audio_tap_prepare_enable(void *opaque)
{
	if(!opaque)
		return false;
	auto *tap = reinterpret_cast<AudioTap *>(opaque);
	std::lock_guard<std::mutex> lock(tap->alloc_mutex);
	if(!tap->ring.load(std::memory_order_acquire))
	{
		// 第一次開播才配置：沒開過直播的會話不付這 512KB（docs/28 §8.1 第 4 點）
		auto *ring = new ByteRingBuffer(kRingCapacity);
		tap->ring.store(ring, std::memory_order_release);
		CHIAKI_LOGI(&rp_log, "Audio tap ring allocated (%zu bytes)", kRingCapacity);
	}
	// 上一次開播留下的舊資料由消費端在下一次讀取時清掉。
	// 生產端此時還看不到 tap_enabled（呼叫端在這之後才設），不會跟清空搶。
	tap->flush_requested.store(false, std::memory_order_relaxed);
	tap->reset_requested.store(true, std::memory_order_release);
	return true;
}

extern "C" void rp_audio_tap_frame(void *opaque, const int16_t *buf, size_t samples_total)
{
	if(!opaque || !buf || samples_total == 0)
		return;
	auto *tap = reinterpret_cast<AudioTap *>(opaque);
	ByteRingBuffer *ring = tap->ring.load(std::memory_order_acquire);
	if(!ring)
		return;

	const size_t size = samples_total * sizeof(int16_t);
	const size_t available = ring->Available();

	// 太深就舉手請消費端丟最舊的。這一幀照樣寫：環的實際容量是上限的兩倍，寫得下。
	if(available + size > tap->max_buffered_bytes.load(std::memory_order_relaxed))
	{
		if(!tap->flush_requested.exchange(true, std::memory_order_acq_rel))
			tap->flushes.fetch_add(1, std::memory_order_relaxed);
	}

	// 實際容量也滿了（消費端停了很久）：整幀丟掉，不做半包寫入
	if(ring->Capacity() - available < size)
	{
		tap->overrun_bytes.fetch_add(size, std::memory_order_relaxed);
		return;
	}
	ring->Push(reinterpret_cast<const uint8_t *>(buf), size);
}

extern "C" size_t rp_audio_tap_read(void *opaque, uint8_t *dst, size_t max_bytes)
{
	if(!opaque || !dst || max_bytes == 0)
		return 0;
	auto *tap = reinterpret_cast<AudioTap *>(opaque);
	ByteRingBuffer *ring = tap->ring.load(std::memory_order_acquire);
	if(!ring)
		return 0;

	if(tap->reset_requested.exchange(false, std::memory_order_acq_rel))
	{
		ring->Drop(ring->Available());
		tap->flush_requested.store(false, std::memory_order_relaxed);
	}

	const size_t frame_bytes = rp_tap_frame_bytes(tap->channels.load(std::memory_order_acquire));
	if(frame_bytes == 0)
		return 0;

	// 生產端說太深了：丟到剩上限的一半。留一半而不是清空，混音端的抖動緩衝會再收斂到它自己的目標深度
	if(tap->flush_requested.exchange(false, std::memory_order_acq_rel))
	{
		size_t keep = tap->max_buffered_bytes.load(std::memory_order_relaxed) / 2;
		keep -= keep % frame_bytes;
		const size_t available = ring->Available();
		if(available > keep)
		{
			size_t drop = available - keep;
			drop -= drop % frame_bytes;
			ring->Drop(drop);
			tap->flushed_bytes.fetch_add(drop, std::memory_order_relaxed);
		}
	}

	size_t want = ring->Available();
	if(want > max_bytes)
		want = max_bytes;
	want -= want % frame_bytes;
	if(want == 0)
		return 0;
	const size_t got = ring->Pop(dst, want);
	tap->delivered_bytes.fetch_add(got, std::memory_order_relaxed);
	return got;
}
