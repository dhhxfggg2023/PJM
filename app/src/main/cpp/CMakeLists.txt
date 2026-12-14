cmake_minimum_required(VERSION 3.22.1)

project("pjm")

add_library(
    pjm
    SHARED
    native-lib.cpp
    quickjs_bridge.cpp
    quickjs/quickjs.c
    quickjs/cutils.c
    quickjs/libbf.c
    quickjs/libregexp.c
    quickjs/libunicode.c
)

find_library(
    log-lib
    log
)

target_link_libraries(
    pjm
    ${log-lib}
)

# 编译告警与符号可见性（#11）
#
# -Wall/-Wextra：以前这两个开关没开，原生代码里的未使用变量、
# 有符号/无符号混算、缺少返回值等一律静默通过。
# -fvisibility=hidden：默认隐藏所有符号，只显式导出 JNI 入口。
# 否则 so 里会带出全部内部符号，攻击面与体积都白白变大。
target_compile_options(
    pjm
    PRIVATE
    -Wall
    -Wextra
    -fvisibility=hidden
)

# QuickJS 是第三方源码：它自带大量未使用参数/宏分支，
# 全仓 -Wall -Wextra 会被它的告警洪水淹没，反而看不清我们自己的问题。
# 单独给它关掉告警，PJM 自身代码仍保持严格。
set_source_files_properties(
    quickjs/quickjs.c
    quickjs/cutils.c
    quickjs/libbf.c
    quickjs/libregexp.c
    quickjs/libunicode.c
    PROPERTIES COMPILE_FLAGS "-Wno-everything"
)

# quickjs.h 推断 double 等能力需要这个宏；
# 不定义时 libbf 的浮点分支行为与常规构建不一致。
target_compile_definitions(
    pjm
    PRIVATE
    CONFIG_VERSION="2024-01-13"
    CONFIG_BIGNUM
)
