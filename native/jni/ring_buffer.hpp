// SPDX-License-Identifier: AGPL-3.0-only
//
// 單生產者單消費者的位元組環形緩衝：生產者是會話的音訊執行緒，消費者是 Oboe 的回呼執行緒。
// 概念上取代 chiaki-ng android/app 的 circular-buf.hpp，但這裡用單一連續緩衝加兩個原子游標，
// 不切 chunk，也不需要無鎖佇列。

#ifndef REMOTEPAD_RING_BUFFER_HPP
#define REMOTEPAD_RING_BUFFER_HPP

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <cstring>

class ByteRingBuffer
{
public:
	explicit ByteRingBuffer(size_t capacity)
		: capacity_(capacity), buffer_(new uint8_t[capacity]) {}

	~ByteRingBuffer() { delete[] buffer_; }

	ByteRingBuffer(const ByteRingBuffer &) = delete;
	ByteRingBuffer &operator=(const ByteRingBuffer &) = delete;

	size_t Capacity() const { return capacity_; }

	size_t Available() const
	{
		return write_.load(std::memory_order_acquire) - read_.load(std::memory_order_acquire);
	}

	/** 只能由生產者呼叫。回傳實際寫入的位元組數，緩衝滿時會小於 size。 */
	size_t Push(const uint8_t *src, size_t size)
	{
		const size_t write = write_.load(std::memory_order_relaxed);
		const size_t read = read_.load(std::memory_order_acquire);
		const size_t space = capacity_ - (write - read);
		if(size > space)
			size = space;

		const size_t offset = write % capacity_;
		const size_t first = (offset + size > capacity_) ? (capacity_ - offset) : size;
		memcpy(buffer_ + offset, src, first);
		if(size > first)
			memcpy(buffer_, src + first, size - first);

		write_.store(write + size, std::memory_order_release);
		return size;
	}

	/** 只能由消費者呼叫。回傳實際讀出的位元組數，資料不足時會小於 size。 */
	size_t Pop(uint8_t *dst, size_t size)
	{
		const size_t read = read_.load(std::memory_order_relaxed);
		const size_t write = write_.load(std::memory_order_acquire);
		const size_t available = write - read;
		if(size > available)
			size = available;

		const size_t offset = read % capacity_;
		const size_t first = (offset + size > capacity_) ? (capacity_ - offset) : size;
		memcpy(dst, buffer_ + offset, first);
		if(size > first)
			memcpy(dst + first, buffer_, size - first);

		read_.store(read + size, std::memory_order_release);
		return size;
	}

	/**
	 * 丟掉最舊的 [size] 個位元組；資料不足時只丟掉現有的部分。
	 * 只能由消費者呼叫（或在確定生產者已停止時），因為它動的是 read 游標。
	 * audio_output.cpp 的 drop-oldest 用 `Drop(Available() - target)` 把深度收回目標值，
	 * 不是清空：清到 0 會讓下一次回呼必然補零。
	 */
	void Drop(size_t size)
	{
		const size_t read = read_.load(std::memory_order_relaxed);
		const size_t available = write_.load(std::memory_order_acquire) - read;
		if(size > available)
			size = available;
		read_.store(read + size, std::memory_order_release);
	}

private:
	const size_t capacity_;
	uint8_t *buffer_;
	std::atomic<size_t> read_{0};
	std::atomic<size_t> write_{0};
};

#endif // REMOTEPAD_RING_BUFFER_HPP
