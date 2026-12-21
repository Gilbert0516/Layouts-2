# SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
#
# 改自 chiaki-ng 的 cmake/OpenSSLExternalProject.cmake（AGPL-3.0-only with OpenSSL exception）。
# 本檔案透過 CMAKE_MODULE_PATH 的 PREPEND 遮蔽子模組同名檔案，差異：
#   1. 改用 OpenSSL 3.5 LTS（Apache-2.0），不再需要 AGPL 的 OpenSSL 連結例外；
#   2. tarball 以 SHA256 鎖定；
#   3. 只建 libs（no-apps / no-docs / no-tests），縮短三個 ABI 的建置時間。

include_guard(GLOBAL)

include(ExternalProject)
include(ProcessorCount)

set(REMOTEPAD_OPENSSL_VERSION "3.5.8")
set(REMOTEPAD_OPENSSL_URL
    "https://github.com/openssl/openssl/releases/download/openssl-${REMOTEPAD_OPENSSL_VERSION}/openssl-${REMOTEPAD_OPENSSL_VERSION}.tar.gz")
set(REMOTEPAD_OPENSSL_SHA256 "a8f84a39918ec6415ce765d9b429d313ba97b8143169c172e734b9514464f5b2")

set(OPENSSL_INSTALL_DIR "${CMAKE_BINARY_DIR}/openssl-install-prefix")

unset(OPENSSL_OS_COMPILER)
unset(OPENSSL_CONFIG_EXTRA_ARGS)
unset(OPENSSL_BUILD_ENV)

if(ANDROID_ABI)
	if(ANDROID_ABI STREQUAL "armeabi-v7a")
		set(OPENSSL_OS_COMPILER "android-arm")
	elseif(ANDROID_ABI STREQUAL "arm64-v8a")
		set(OPENSSL_OS_COMPILER "android-arm64")
	elseif(ANDROID_ABI STREQUAL "x86")
		set(OPENSSL_OS_COMPILER "android-x86")
	elseif(ANDROID_ABI STREQUAL "x86_64")
		set(OPENSSL_OS_COMPILER "android-x86_64")
	endif()

	# API level：不同 NDK / toolchain 版本暴露的變數名不同，逐一退回
	if(DEFINED ANDROID_NATIVE_API_LEVEL AND ANDROID_NATIVE_API_LEVEL)
		set(REMOTEPAD_ANDROID_API "${ANDROID_NATIVE_API_LEVEL}")
	elseif(DEFINED ANDROID_PLATFORM_LEVEL AND ANDROID_PLATFORM_LEVEL)
		set(REMOTEPAD_ANDROID_API "${ANDROID_PLATFORM_LEVEL}")
	elseif(CMAKE_SYSTEM_VERSION)
		set(REMOTEPAD_ANDROID_API "${CMAKE_SYSTEM_VERSION}")
	else()
		message(FATAL_ERROR "Cannot determine Android API level for the OpenSSL build")
	endif()

	# NDK 根目錄：OpenSSL 3.x 的 Configure 認 ANDROID_NDK_ROOT（同時給 ANDROID_NDK_HOME 相容舊寫法）
	if(DEFINED ANDROID_NDK AND ANDROID_NDK)
		set(REMOTEPAD_NDK_ROOT "${ANDROID_NDK}")
	elseif(DEFINED CMAKE_ANDROID_NDK AND CMAKE_ANDROID_NDK)
		set(REMOTEPAD_NDK_ROOT "${CMAKE_ANDROID_NDK}")
	else()
		message(FATAL_ERROR "Cannot determine the NDK root for the OpenSSL build")
	endif()

	set(OPENSSL_CONFIG_EXTRA_ARGS "-D__ANDROID_API__=${REMOTEPAD_ANDROID_API}")
	get_filename_component(ANDROID_NDK_BIN_PATH "${CMAKE_C_COMPILER}" DIRECTORY)
	set(OPENSSL_BUILD_ENV
		"ANDROID_NDK_ROOT=${REMOTEPAD_NDK_ROOT}"
		"ANDROID_NDK_HOME=${REMOTEPAD_NDK_ROOT}"
		"PATH=${ANDROID_NDK_BIN_PATH}:$ENV{PATH}")
else()
	if(UNIX AND NOT APPLE AND CMAKE_SIZEOF_VOID_P STREQUAL "8")
		set(OPENSSL_OS_COMPILER "linux-x86_64")
	endif()
endif()

if(NOT OPENSSL_OS_COMPILER)
	message(FATAL_ERROR "Failed to match OPENSSL_OS_COMPILER")
endif()

find_program(MAKE_EXE NAMES gmake make)
if(NOT MAKE_EXE)
	message(FATAL_ERROR "make is required to build OpenSSL")
endif()

ProcessorCount(REMOTEPAD_BUILD_JOBS)
if(REMOTEPAD_BUILD_JOBS EQUAL 0)
	set(REMOTEPAD_BUILD_JOBS 4)
endif()

# 可選的共用 tarball 快取，避免三個 ABI 各下載一次
unset(REMOTEPAD_OPENSSL_DOWNLOAD_ARGS)
if(REMOTEPAD_DOWNLOAD_CACHE_DIR)
	set(REMOTEPAD_OPENSSL_DOWNLOAD_ARGS DOWNLOAD_DIR "${REMOTEPAD_DOWNLOAD_CACHE_DIR}")
endif()

ExternalProject_Add(OpenSSL-ExternalProject
		URL "${REMOTEPAD_OPENSSL_URL}"
		URL_HASH "SHA256=${REMOTEPAD_OPENSSL_SHA256}"
		${REMOTEPAD_OPENSSL_DOWNLOAD_ARGS}
		INSTALL_DIR "${OPENSSL_INSTALL_DIR}"
		CONFIGURE_COMMAND ${CMAKE_COMMAND} -E env ${OPENSSL_BUILD_ENV}
			"<SOURCE_DIR>/Configure" "--prefix=<INSTALL_DIR>" "--libdir=lib"
			no-shared no-tests no-apps no-docs
			${OPENSSL_CONFIG_EXTRA_ARGS} "${OPENSSL_OS_COMPILER}"
		BUILD_COMMAND ${CMAKE_COMMAND} -E env ${OPENSSL_BUILD_ENV} "${MAKE_EXE}" -j${REMOTEPAD_BUILD_JOBS} build_libs
		INSTALL_COMMAND ${CMAKE_COMMAND} -E env ${OPENSSL_BUILD_ENV} "${MAKE_EXE}" install_dev
		BUILD_BYPRODUCTS
			"${OPENSSL_INSTALL_DIR}/lib/libcrypto.a"
			"${OPENSSL_INSTALL_DIR}/lib/libssl.a"
		LOG_CONFIGURE ON
		LOG_BUILD ON
		LOG_INSTALL ON
		LOG_OUTPUT_ON_FAILURE ON)

# 讓 include / lib 目錄在 configure 期就存在，否則 INTERFACE_INCLUDE_DIRECTORIES 會被判為不存在
file(MAKE_DIRECTORY "${OPENSSL_INSTALL_DIR}/include")
file(MAKE_DIRECTORY "${OPENSSL_INSTALL_DIR}/lib")

# chiaki-lib 走這個非 IMPORTED 的 INTERFACE 目標
add_library(OpenSSL_Crypto INTERFACE)
add_dependencies(OpenSSL_Crypto OpenSSL-ExternalProject)
target_link_directories(OpenSSL_Crypto INTERFACE "${OPENSSL_INSTALL_DIR}/lib")
target_link_libraries(OpenSSL_Crypto INTERFACE ssl crypto)
target_include_directories(OpenSSL_Crypto INTERFACE "${OPENSSL_INSTALL_DIR}/include")

# 標準的 OpenSSL::* IMPORTED INTERFACE 目標，給 find_package(OpenSSL) 的消費者（curl）用。
# 用 IMPORTED INTERFACE 而不是 IMPORTED STATIC，才不會在 configure 期檢查檔案是否存在，
# 而且 IMPORTED 目標不會被 curl 的 export set 帶出去。
if(NOT TARGET OpenSSL::Crypto)
	add_library(OpenSSL::Crypto INTERFACE IMPORTED GLOBAL)
	set_property(TARGET OpenSSL::Crypto PROPERTY INTERFACE_INCLUDE_DIRECTORIES "${OPENSSL_INSTALL_DIR}/include")
	set_property(TARGET OpenSSL::Crypto PROPERTY INTERFACE_LINK_DIRECTORIES "${OPENSSL_INSTALL_DIR}/lib")
	set_property(TARGET OpenSSL::Crypto PROPERTY INTERFACE_LINK_LIBRARIES crypto)
endif()

if(NOT TARGET OpenSSL::SSL)
	add_library(OpenSSL::SSL INTERFACE IMPORTED GLOBAL)
	set_property(TARGET OpenSSL::SSL PROPERTY INTERFACE_INCLUDE_DIRECTORIES "${OPENSSL_INSTALL_DIR}/include")
	set_property(TARGET OpenSSL::SSL PROPERTY INTERFACE_LINK_DIRECTORIES "${OPENSSL_INSTALL_DIR}/lib")
	set_property(TARGET OpenSSL::SSL PROPERTY INTERFACE_LINK_LIBRARIES "ssl;OpenSSL::Crypto")
endif()

# 標記為已找到，讓 chiaki-ng 的 FindOpenSSL.cmake 直接短路
set(OPENSSL_FOUND TRUE CACHE BOOL "" FORCE)
set(OpenSSL_FOUND TRUE CACHE BOOL "" FORCE)
set(OPENSSL_VERSION "${REMOTEPAD_OPENSSL_VERSION}" CACHE STRING "" FORCE)
set(OPENSSL_INCLUDE_DIR "${OPENSSL_INSTALL_DIR}/include" CACHE PATH "" FORCE)
set(OPENSSL_CRYPTO_LIBRARY "${OPENSSL_INSTALL_DIR}/lib/libcrypto.a" CACHE FILEPATH "" FORCE)
set(OPENSSL_SSL_LIBRARY "${OPENSSL_INSTALL_DIR}/lib/libssl.a" CACHE FILEPATH "" FORCE)
set(OPENSSL_LIBRARIES "${OPENSSL_SSL_LIBRARY};${OPENSSL_CRYPTO_LIBRARY}" CACHE STRING "" FORCE)

# 讓外層拿得到安裝路徑（例如要對 chiaki-lib / curl 補 add_dependencies）
set(REMOTEPAD_OPENSSL_INSTALL_DIR "${OPENSSL_INSTALL_DIR}" CACHE INTERNAL "")
