// SPDX-License-Identifier: AGPL-3.0-only
//
// 以 -include 掛進 chiaki-lib 的每個編譯單元：把 chiaki-ng（holepunch.c）裡所有 curl_easy_init()
// 轉接到我們的 rp_curl_easy_init()，好在每個 handle 上設 CURLOPT_CAINFO。
//
// 為什麼不用環境變數：curl 開了 CURL_CA_FALLBACK 後 OpenSSL 會讀 SSL_CERT_FILE，但 Android 的
// app 行程由 zygote 降權 fork 出來，AT_SECURE 為真，OpenSSL 的 ossl_safe_getenv 一律回 NULL
// （2026-09-16 實機驗證：設了環境變數仍是 "SSL peer certificate ... not OK"）。
// 不改 chiaki-ng 的原始碼，只在編譯期換名字。
#ifndef RP_CURL_SHIM_H
#define RP_CURL_SHIM_H
void *rp_curl_easy_init(void);
#define curl_easy_init rp_curl_easy_init
#endif
