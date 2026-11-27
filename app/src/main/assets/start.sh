#!/system/bin/sh
# ============================================
# PJM 特权服务启动脚本
# 用法: adb shell sh /sdcard/Android/data/com.dhhxfggg.pjm/files/start.sh
# 以 shell (UID 2000) 身份运行内置文件服务，突破 Android/data 访问限制
# ============================================
APP_PACKAGE=com.dhhxfggg.pjm

# IO 目录（app 外部私有目录，app 与 shell 均可读写）
# 必须按脚本自身位置推导，不能写死 /sdcard：
#  - 工作资料 / 多用户（user 10）下真实路径是 /storage/emulated/10/...，而 adb shell
#    默认以 user 0 执行，写死 /sdcard 会解析到 user 0 的同名目录，与 app 实际写入的
#    目录不是同一个；FileServerMain 的 endsWith("/files/io") 校验照样通过，
#    于是不报任何错，只表现为请求永远超时；
#  - 用 $(dirname "$0") 推导则跟随"被调用的那一份脚本"，与执行者是谁无关。
SCRIPT_DIR=$(cd "$(dirname "$0")" 2>/dev/null && pwd)
if [ -z "$SCRIPT_DIR" ]; then
  echo "[PJM] 错误: 无法确定脚本所在目录 (\$0=$0)"
  exit 1
fi
APP_DIR="$SCRIPT_DIR"
IO_DIR="$APP_DIR/io"
mkdir -p "$IO_DIR"

# pid 与日志放在本应用自己的目录，不要用 /data/local/tmp：
#  - 那是全局共享目录，工作资料/多用户（user 10）与主用户会互相覆盖同一个 pjm_server.pid，
#    第二个用户启动会被误判成「已在运行」而直接退出；
#  - 同一台设备上的其它 shell 会话也能读到不属于自己的日志。
PID_FILE="$APP_DIR/pjm_server.pid"
LOG_FILE="$APP_DIR/pjm_server.log"

# 获取 PJM APK 路径
APK_PATH=$(cmd package path $APP_PACKAGE | cut -d ':' -f2)
if [ -z "$APK_PATH" ]; then
  echo "[PJM] 错误: $APP_PACKAGE 未安装"
  exit 1
fi

# 检查是否已在运行
if [ -f "$PID_FILE" ]; then
  OLD_PID=$(cat "$PID_FILE" 2>/dev/null)
  if [ -n "$OLD_PID" ] && kill -0 "$OLD_PID" 2>/dev/null; then
    echo "[PJM] 特权服务已在运行 (pid=$OLD_PID)"
    exit 0
  fi
fi

echo "[PJM] 启动特权服务 (APK: $APK_PATH)"
# 后台启动，不占用终端
nohup app_process -Djava.class.path="$APK_PATH" /system/bin --nice-name=pjm_privileged_server \
  com.dhhxfggg.pjm.domain.shizuku.FileServerMain "$IO_DIR" > "$LOG_FILE" 2>&1 &

# 记录 PID
echo $! > "$PID_FILE"

# 等待就绪
sleep 1
if kill -0 "$!" 2>/dev/null; then
  echo "[PJM] 特权服务已启动 (pid=$!)"
  echo "[PJM] 日志: $LOG_FILE"
else
  echo "[PJM] 启动失败，查看日志: $LOG_FILE"
  exit 1
fi
