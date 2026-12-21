# SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL
#
# 改自 chiaki-ng 的 cmake/FindOpus.cmake，透過 CMAKE_MODULE_PATH 的 PREPEND 遮蔽它。
# 我們用 FetchContent 在同一棵 build tree 裡建靜態 libopus，目標名固定為 opus，
# 標頭以橋接目錄提供 <opus/opus.h>，所以不需要（也不能）真的去 find_path / find_library。
#
#  Opus_FOUND
#  Opus_INCLUDE_DIRS
#  Opus_LIBRARIES

if(TARGET opus AND REMOTEPAD_OPUS_INCLUDE_DIR)
	set(Opus_INCLUDE_DIRS "${REMOTEPAD_OPUS_INCLUDE_DIR}")
	set(Opus_LIBRARIES opus)
	set(Opus_FOUND TRUE)
	return()
endif()

# 沒有走 FetchContent 時退回原本的系統搜尋
find_path(Opus_INCLUDE_DIRS
	NAMES opus/opus.h
	PATH_SUFFIXES include
)
find_library(Opus_LIBRARIES NAMES opus)

include(FindPackageHandleStandardArgs)
find_package_handle_standard_args(Opus
	DEFAULT_MSG
	Opus_INCLUDE_DIRS Opus_LIBRARIES
)
