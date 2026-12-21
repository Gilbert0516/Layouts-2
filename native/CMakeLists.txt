# SPDX-License-Identifier: AGPL-3.0-only
#
# 原生層根 CMake：驅動 chiaki-ng 子模組、第三方相依，以及我們自己的 JNI 動態庫 remotepad-jni。
# 由 :core:session 的 externalNativeBuild 呼叫（targets 已限定為 remotepad-jni）。

cmake_minimum_required(VERSION 3.22)
project(remotepad-native C CXX)

# chiaki-ng 的 CMakeLists 用 list(APPEND CMAKE_MODULE_PATH ...) 加自己的 cmake/，
# 所以只要我們先 PREPEND，native/cmake/ 裡的同名模組（OpenSSLExternalProject、FindOpus）就會優先命中。
list(PREPEND CMAKE_MODULE_PATH "${CMAKE_CURRENT_SOURCE_DIR}/cmake")

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# 直接用 SDK 的 CMake 跑（不透過 Gradle）時沒有 prefab 提供的 oboe，可以打開這個開關跳過音訊輸出。
option(REMOTEPAD_SKIP_OBOE "Build without Oboe (only for direct CMake runs without Gradle prefab)" OFF)
# 可選：三個 ABI 共用同一份 tarball 下載快取，省下重複下載
set(REMOTEPAD_DOWNLOAD_CACHE_DIR "" CACHE PATH "Shared tarball download cache directory")

# ---------------------------------------------------------------------------
# 主機端工具：protoc 與帶 protobuf 的 python（nanopb 產生器需要）
# ---------------------------------------------------------------------------

if(NOT PROTOC)
	find_program(PROTOC NAMES protoc HINTS /opt/homebrew/bin /usr/local/bin)
endif()
if(NOT PROTOC)
	message(FATAL_ERROR "protoc not found. Install protobuf (e.g. brew install protobuf) or pass -DPROTOC=<path>.")
endif()
message(STATUS "remotepad: protoc = ${PROTOC}")

# nanopb 0.4.9.1 的產生器需要 google.protobuf.runtime_version（protobuf >= 5.27）。
# 系統上可能同時存在多個 python3，挑第一個真的能用的，避免落到沒有 protobuf 的那個。
if(NOT PYTHON_EXECUTABLE)
	foreach(_rp_py_name IN ITEMS python3.14 python3.13 python3.12 python3.11 python3.10 python3)
		find_program(_rp_py_found NAMES "${_rp_py_name}" HINTS /opt/homebrew/bin /usr/local/bin)
		if(_rp_py_found)
			execute_process(
				COMMAND "${_rp_py_found}" -c "from google.protobuf import runtime_version"
				RESULT_VARIABLE _rp_py_rc OUTPUT_QUIET ERROR_QUIET)
			if(_rp_py_rc EQUAL 0)
				set(PYTHON_EXECUTABLE "${_rp_py_found}" CACHE FILEPATH "Python interpreter used by the nanopb generator" FORCE)
				break()
			endif()
		endif()
		unset(_rp_py_found CACHE)
	endforeach()
	unset(_rp_py_found CACHE)
endif()
if(PYTHON_EXECUTABLE)
	message(STATUS "remotepad: python = ${PYTHON_EXECUTABLE}")
else()
	message(WARNING "remotepad: no python3 with a usable protobuf module was found; "
		"the nanopb generator may fail. Install it with: pip3 install 'protobuf>=5.27'")
endif()

# ---------------------------------------------------------------------------
# libopus（Xiph BSD-3-Clause）：chiaki-lib 用 find_package(Opus REQUIRED) 取用
# ---------------------------------------------------------------------------

include(FetchContent)

set(BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_SHARED_LIBRARY OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_PROGRAMS OFF CACHE BOOL "" FORCE)
set(OPUS_INSTALL_PKG_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
set(OPUS_INSTALL_CMAKE_CONFIG_MODULE OFF CACHE BOOL "" FORCE)

FetchContent_Declare(opus
	URL https://downloads.xiph.org/releases/opus/opus-1.5.2.tar.gz
	URL_HASH SHA256=65c1d2f78b9f2fb20082c38cbe47c951ad5839345876e46941612ee87f9a7ce1)
FetchContent_MakeAvailable(opus)

# chiaki-lib 的原始碼寫的是 #include <opus/opus.h>，但 tarball 的標頭直接放在 include/ 底下。
# 仿 chiaki-ng JsoncExternalProject.cmake 的 symlink 手法做一層橋接目錄。
set(REMOTEPAD_OPUS_INCLUDE_DIR "${CMAKE_BINARY_DIR}/_deps/opus-prefix-include")
file(MAKE_DIRECTORY "${REMOTEPAD_OPUS_INCLUDE_DIR}")
if(NOT EXISTS "${REMOTEPAD_OPUS_INCLUDE_DIR}/opus")
	file(CREATE_LINK "${opus_SOURCE_DIR}/include" "${REMOTEPAD_OPUS_INCLUDE_DIR}/opus" SYMBOLIC)
endif()
set(REMOTEPAD_OPUS_INCLUDE_DIR "${REMOTEPAD_OPUS_INCLUDE_DIR}" CACHE INTERNAL "")
# 即使 native/cmake/FindOpus.cmake 沒被命中，這兩個 cache 變數也會讓原本的 find_path / find_library 短路
set(Opus_INCLUDE_DIRS "${REMOTEPAD_OPUS_INCLUDE_DIR}" CACHE PATH "" FORCE)
set(Opus_LIBRARIES opus CACHE STRING "" FORCE)

# ---------------------------------------------------------------------------
# chiaki-ng 選項
# ---------------------------------------------------------------------------

# 純布林選項
set(CHIAKI_ENABLE_TESTS                    OFF CACHE BOOL "" FORCE)
set(CHIAKI_ENABLE_CLI                      OFF CACHE BOOL "" FORCE)
set(CHIAKI_ENABLE_GUI                      OFF CACHE BOOL "" FORCE)
set(CHIAKI_ENABLE_BOREALIS                 OFF CACHE BOOL "" FORCE)
set(CHIAKI_ENABLE_STEAM_SHORTCUT           OFF CACHE BOOL "" FORCE)
set(CHIAKI_LIB_ENABLE_MBEDTLS              OFF CACHE BOOL "" FORCE)
set(CHIAKI_LIB_MBEDTLS_EXTERNAL_PROJECT    OFF CACHE BOOL "" FORCE)
set(CHIAKI_LIB_ENABLE_OPUS                 ON  CACHE BOOL "" FORCE)
set(CHIAKI_LIB_OPENSSL_EXTERNAL_PROJECT    ON  CACHE BOOL "" FORCE)
set(CHIAKI_LIB_JSONC_EXTERNAL_PROJECT      ON  CACHE BOOL "" FORCE)
set(CHIAKI_LIB_MINIUPNPC_EXTERNAL_PROJECT  ON  CACHE BOOL "" FORCE)
# 必須 ON：lib/CMakeLists.txt 靠它跳過 libevent。副作用是會 add_subdirectory(android/app)
# 產生 chiaki-jni 目標，我們不建它（Gradle 的 targets 已限定為 remotepad-jni）。
set(CHIAKI_ENABLE_ANDROID                  ON  CACHE BOOL "" FORCE)

# tri_option（AUTO / ON / OFF，型別是 STRING）：留 AUTO 會去找 pkg-config、fftw、hidapi 等桌面相依
set(CHIAKI_ENABLE_SETSU                    OFF CACHE STRING "" FORCE)
set(CHIAKI_ENABLE_STEAMDECK_NATIVE         OFF CACHE STRING "" FORCE)
set(CHIAKI_ENABLE_SPEEX                    OFF CACHE STRING "" FORCE)
set(CHIAKI_ENABLE_FFMPEG_DECODER           OFF CACHE STRING "" FORCE)
set(CHIAKI_ENABLE_PI_DECODER               OFF CACHE STRING "" FORCE)
set(CHIAKI_USE_SYSTEM_NANOPB               OFF CACHE STRING "" FORCE)
set(CHIAKI_USE_SYSTEM_JERASURE             OFF CACHE STRING "" FORCE)
set(CHIAKI_USE_SYSTEM_CURL                 OFF CACHE STRING "" FORCE)

# curl 的 CA 來源。交叉編譯時 curl 的 cmake 不會自動偵測 CA bundle／path（那些是 host 的路徑），
# 結果是 libcurl + OpenSSL 手上**沒有任何** CA，裝置上每一個 HTTPS 都以
# 「SSL peer certificate or SSH remote key was not OK」失敗——PSN 主機清單、session manager
# 全都走 libcurl（holepunch.c），遠端連線因此在真機上一次都通不了（2026-09-16 實機查出）。
# 解法：明確不內建路徑、開 CURL_CA_FALLBACK，讓 OpenSSL 走 X509_STORE_set_default_paths，
# 也就是讀環境變數 SSL_CERT_FILE（我們隨 app 附的 Mozilla cacert.pem）與 SSL_CERT_DIR
# （Android 系統 CA 目錄）。環境變數由 core-session 的 NativeTrustStore 在載入原生庫前設好。
set(CURL_CA_BUNDLE                         "none" CACHE STRING "" FORCE)
set(CURL_CA_PATH                           "none" CACHE STRING "" FORCE)
set(CURL_CA_FALLBACK                       ON  CACHE BOOL "" FORCE)

if(REMOTEPAD_SKIP_OBOE)
	# 直接跑 CMake 時沒有 prefab 的 oboe，給 chiaki-ng android/app 的
	# find_package(oboe REQUIRED CONFIG) 一個空殼 config，讓 configure 過得去。
	set(REMOTEPAD_FAKE_OBOE_DIR "${CMAKE_BINARY_DIR}/fake-oboe")
	file(MAKE_DIRECTORY "${REMOTEPAD_FAKE_OBOE_DIR}")
	file(WRITE "${REMOTEPAD_FAKE_OBOE_DIR}/oboeConfig.cmake"
		"if(NOT TARGET oboe::oboe)\n  add_library(oboe::oboe INTERFACE IMPORTED)\nendif()\n")
	set(oboe_DIR "${REMOTEPAD_FAKE_OBOE_DIR}" CACHE PATH "" FORCE)
endif()

add_subdirectory(chiaki-ng)

# OpenSSL 是 ExternalProject，configure 期還沒有標頭；用 target 級相依保證建置順序。
add_dependencies(chiaki-lib OpenSSL-ExternalProject)
foreach(_rp_curl_target IN ITEMS libcurl_static libcurl_shared libcurl_object)
	if(TARGET ${_rp_curl_target})
		get_target_property(_rp_curl_alias ${_rp_curl_target} ALIASED_TARGET)
		if(NOT _rp_curl_alias)
			add_dependencies(${_rp_curl_target} OpenSSL-ExternalProject)
		endif()
	endif()
endforeach()

# ---------------------------------------------------------------------------
# remotepad-jni
# ---------------------------------------------------------------------------

# 注意：oboe 的 IMPORTED 目標必須在「本層」建立才看得到。
# chiaki-ng android/app 的 find_package(oboe) 只作用在它自己的子目錄範圍，
# 而且要放在 add_subdirectory 之後才不會讓子目錄重複 add_library 撞名。
if(NOT REMOTEPAD_SKIP_OBOE)
	find_package(oboe REQUIRED CONFIG)
endif()

set(REMOTEPAD_JNI_SOURCES
	jni/jni_common.c
	jni/jni_common.h
	jni/jni_log.c
	jni/jni_discovery.c
	jni/jni_regist.c
	jni/jni_session.c
	jni/jni_holepunch.c
	jni/jni_upnp.c
	jni/rp_curl_shim.h
	jni/rp_curl_ca.c
	jni/rp_curl_stun.c
	jni/rp_net_bypass.c
	jni/rp_log_guard.c
	jni/audio_output.h
	jni/audio_output.cpp
	jni/audio_tap.h
	jni/audio_tap.cpp
	jni/ring_buffer.hpp)

add_library(remotepad-jni SHARED ${REMOTEPAD_JNI_SOURCES})

# chiaki-lib 裡的 curl_easy_init() 全部轉接到 jni/rp_curl_ca.c 的 rp_curl_easy_init()，
# 每個 handle 都帶上 CA 檔（理由見 jni/rp_curl_shim.h）。只換名字，不動 chiaki-ng 原始碼。
target_compile_options(chiaki-lib PRIVATE "-include" "${CMAKE_CURRENT_SOURCE_DIR}/jni/rp_curl_shim.h")

# 打洞會話每次都去 raw.githubusercontent.com 下載兩份 STUN 清單（各 10 秒逾時，中國大陸常連不上），
# 改由 jni/rp_curl_stun.c 直接餵內建清單。setopt 在 curl.h 裡是函式型巨集，編譯期換名字會被蓋掉，
# 所以在連結層用 --wrap 把這三個呼叫接到 __wrap_*（理由與做法見 jni/rp_curl_stun.c 檔頭）。
target_link_options(remotepad-jni PRIVATE
	"-Wl,--wrap=curl_easy_setopt"
	"-Wl,--wrap=curl_easy_perform"
	"-Wl,--wrap=curl_easy_cleanup")

# 遠端連線開著 VPN（Clash、v2rayNG 等）時，chiaki-lib 的 UDP（STUN、打洞、takion）會一起進隧道，
# 會話繞海外節點再回國內主機、很快就被關掉；本機候選位址也可能取到 tun0 的位址
# （holepunch.c:3530-3555 取 getifaddrs 的第一個非 loopback IPv4）。
# jni/rp_net_bypass.c 在 socket() 之後把 UDP 綁回 Kotlin 端挑好的實體網路（android_setsocknetwork，
# 來自 libandroid，下面已連結），並把實體介面排到 getifaddrs 串列最前面。理由與做法見該檔檔頭。
# connect 是給 debug 的本地區網直連用的：旗標開著時，連往私有網段的 TCP（會話請求、控制通道、配對）
# 也綁到同一個實體網路；旗標預設關，遠端連線不受影響。
target_link_options(remotepad-jni PRIVATE
	"-Wl,--wrap=socket"
	"-Wl,--wrap=getifaddrs"
	"-Wl,--wrap=connect")

# 打洞期間旁聽 VERBOSE 之後，chiaki-ng 幾處把網路來的 JSON 直接當 printf 格式字串印
# （holepunch.c:2253 等）會真的被格式化，內容帶 `%` 就是未定義行為。jni/rp_log_guard.c 攔下
# chiaki_log：格式字串不在任何已載入映像的唯讀段（執行期組出來的）就當純文字印。理由見該檔檔頭。
target_link_options(remotepad-jni PRIVATE
	"-Wl,--wrap=chiaki_log")

set_target_properties(remotepad-jni PROPERTIES
	C_STANDARD 11
	C_STANDARD_REQUIRED ON
	CXX_STANDARD 17
	CXX_STANDARD_REQUIRED ON)

target_include_directories(remotepad-jni PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/jni")

find_library(REMOTEPAD_LIB_LOG log)
find_library(REMOTEPAD_LIB_ANDROID android)
target_link_libraries(remotepad-jni chiaki-lib "${REMOTEPAD_LIB_LOG}" "${REMOTEPAD_LIB_ANDROID}")

if(REMOTEPAD_SKIP_OBOE)
	target_compile_definitions(remotepad-jni PRIVATE REMOTEPAD_NO_OBOE=1)
else()
	target_link_libraries(remotepad-jni oboe::oboe)
endif()

# curl 的建置順序：chiaki-ng 的 lib/CMakeLists.txt 連結 CURL::libcurl，而那是它自己的
# cmake/FindCURL.cmake 造出來的 UNKNOWN IMPORTED target，指向 third-party/curl 產出的
# libcurl-d.a（Debug；Release 為 libcurl.a）。IMPORTED target 不帶任何建置邊，ninja 併行時
# 可能在 curl 靜態庫歸檔完成前就先連結 remotepad-jni，隨機噴錯：
#   clang++: error: no such file or directory: 'chiaki-ng/third-party/curl/lib/libcurl-d.a'
# 這裡對真正產出 .a 的 target 補上明確相依，把歸檔順序固定在建置 remotepad-jni 之前。
foreach(_rp_curl_dep IN ITEMS CURL::libcurl_static libcurl_static)
	if(TARGET ${_rp_curl_dep})
		get_target_property(_rp_curl_real ${_rp_curl_dep} ALIASED_TARGET)
		if(_rp_curl_real)
			add_dependencies(remotepad-jni ${_rp_curl_real})
		else()
			add_dependencies(remotepad-jni ${_rp_curl_dep})
		endif()
		break()
	endif()
endforeach()
unset(_rp_curl_dep)
unset(_rp_curl_real)

if(CMAKE_C_COMPILER_ID STREQUAL "GNU" OR CMAKE_C_COMPILER_ID MATCHES "Clang")
	target_compile_options(remotepad-jni PRIVATE -Wall)
endif()

# 16KB page size：NDK r28 預設已經是這個對齊，仍然明寫，避免換工具鏈時默默退回 4KB
target_link_options(remotepad-jni PRIVATE
	"-Wl,-z,max-page-size=16384"
	"-Wl,-z,common-page-size=16384")

message(STATUS "remotepad: opus 1.5.2, ABI ${ANDROID_ABI}, 16KB page alignment enabled")
