# SPDX-FileCopyrightText: 2015 - 2024 Rime community
#
# SPDX-License-Identifier: GPL-3.0-or-later

# OpenCC doesn't put its headers in the binary dir, so copy them manually.
file(
  GLOB LIBOPENCC_HEADERS CONFIGURE_DEPENDS
  "${CMAKE_SOURCE_DIR}/librime/deps/opencc/src/*.hpp")
file(COPY ${LIBOPENCC_HEADERS} DESTINATION "${CMAKE_BINARY_DIR}/include/opencc")

# opencc 生成的 opencc_config.h 落在构建目录里，Common.hpp 用 #include "opencc_config.h" 引它；
# 拷到同一个暂存头目录，靠「先查包含者所在目录」的引号包含规则找到它。
file(
  COPY "${CMAKE_BINARY_DIR}/librime/deps/opencc/src/opencc_config.h"
  DESTINATION "${CMAKE_BINARY_DIR}/include/opencc")
