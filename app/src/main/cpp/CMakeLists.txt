cmake_minimum_required(VERSION 3.22.1)

project("pjm")

add_library(
    pjm
    SHARED
    native-lib.cpp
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
