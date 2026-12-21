// SPDX-License-Identifier: AGPL-3.0-only
//
// chiaki_log 的格式字串保護（連結層 --wrap=chiaki_log，不改 chiaki-ng 原始碼）。
//
// ---------------------------------------------------------------------------
// 為什麼要攔
// ---------------------------------------------------------------------------
// chiaki-ng 有幾處把執行期才拿到的字串直接當 printf 格式字串傳給 CHIAKI_LOGV：
//   holepunch.c:2253 `CHIAKI_LOGV(session->log, json_object_to_json_string_ext(json, ...))`（PSN 推播 JSON）
//   holepunch.c:1312、3002、3010（同上，HTTP 回應 JSON）
//   holepunch.c:4939 `CHIAKI_LOGV(log, payload_str)`（主機傳來的 session message）
// 以前 VERBOSE 被遮罩擋掉，chiaki_log 在 vsnprintf 之前就返回，這些行根本不會格式化。
// 遠端連線改成打洞期間旁聽 VERBOSE（解析主機候選位址，見 core-session 的 ConsoleObservationParser）
// 之後它們會真的被格式化：內容只要帶 `%`（URL 編碼、百分比字樣），就是對不存在的可變參數取值，
// `%s` 讀野指標、`%n` 在 bionic 直接 abort。內容來自網路，不能賭它乾淨。
//
// ---------------------------------------------------------------------------
// 怎麼判斷
// ---------------------------------------------------------------------------
// 原始碼裡寫死的格式字串一定落在某個已載入映像的唯讀段，dladdr 查得到；
// 執行期組出來的字串在 heap 或 stack 上，dladdr 回 0。查不到的一律當純文字（"%s"），
// 查得到的照原本的方式格式化。誤判的方向只會是「少格式化」（印出原樣），不會是「多格式化」。
// 遮罩檢查放在 dladdr 之前，被濾掉的等級不多花任何成本。
#define _GNU_SOURCE
#include <dlfcn.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>

#include <chiaki/log.h>

void __real_chiaki_log(ChiakiLog *log, ChiakiLogLevel level, const char *fmt, ...);

static int rp_is_static_string(const char *fmt)
{
	Dl_info info;
	return dladdr(fmt, &info) != 0 && info.dli_fbase != NULL;
}

void __wrap_chiaki_log(ChiakiLog *log, ChiakiLogLevel level, const char *fmt, ...)
{
	if(log && !(log->level_mask & level))
		return;
	if(!fmt)
		return;

	if(!rp_is_static_string(fmt))
	{
		__real_chiaki_log(log, level, "%s", fmt);
		return;
	}

	// 與 log.c 的 chiaki_log 同一套：先試堆疊緩衝，放不下再配一塊剛好的
	char buf[0x100];
	char *msg = buf;
	va_list args;
	va_start(args, fmt);
	int written = vsnprintf(buf, sizeof(buf), fmt, args);
	va_end(args);
	if(written < 0)
		return;
	if((size_t)written >= sizeof(buf))
	{
		msg = malloc((size_t)written + 1);
		if(!msg)
			return;
		va_start(args, fmt);
		written = vsnprintf(msg, (size_t)written + 1, fmt, args);
		va_end(args);
		if(written < 0)
		{
			free(msg);
			return;
		}
	}
	__real_chiaki_log(log, level, "%s", msg);
	if(msg != buf)
		free(msg);
}
