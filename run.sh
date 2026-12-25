#!/usr/bin/env bash
# Hermes Agent 启动脚本
# 用法:
#   ./run.sh          # 后台启动 backend/app.py (nohup, 日志 logs/hermes.log)
#   ./run.sh stop     # 停止
#   ./run.sh status   # 查看状态
#   ./run.sh restart  # 重启
# 环境变量透传: PORT / LLM_BASE_URL / LLM_MODEL / LLM_API_KEY
#   优先级: 当前 shell 已导出的变量 > 同目录 .env 文件 > 下方默认值
#   .env 只放在服务器上 (chmod 600), 不要提交进仓库。模板见 .env.example
set -euo pipefail

cd "$(dirname "$0")"
ROOT="$(pwd)"
LOG_DIR="$ROOT/logs"
LOG_FILE="$LOG_DIR/hermes.log"
PID_FILE="$ROOT/.hermes.pid"
mkdir -p "$LOG_DIR"

# 加载 .env (若存在), 但不覆盖 shell 里已经显式传进来的变量
if [ -f "$ROOT/.env" ]; then
  while IFS='=' read -r key value || [ -n "$key" ]; do
    case "$key" in
      ''|'#'*) continue ;;
    esac
    # 去掉 value 两端可选的引号
    value="${value%\"}"; value="${value#\"}"
    value="${value%\'}"; value="${value#\'}"
    if [ -z "${!key:-}" ]; then
      export "$key=$value"
    fi
  done < "$ROOT/.env"
fi

export PORT="${PORT:-8765}"
export LLM_BASE_URL="${LLM_BASE_URL:-https://developer.amd.com.cn/radeon/api/v1}"
export LLM_MODEL="${LLM_MODEL:-DeepSeek-V4.1-Flash-1214}"
export LLM_API_KEY="${LLM_API_KEY:-}"
# 可选备选 (SenseNova), 未设置则不透传空值干扰后端判断
[ -n "${SENSENOVA_BASE_URL:-}" ] && export SENSENOVA_BASE_URL
[ -n "${SENSENOVA_MODEL:-}" ] && export SENSENOVA_MODEL
[ -n "${SENSENOVA_API_KEY:-}" ] && export SENSENOVA_API_KEY
export PYTHONUNBUFFERED=1

is_running() {
  [ -f "$PID_FILE" ] && kill -0 "$(cat "$PID_FILE")" 2>/dev/null
}

start() {
  if is_running; then
    echo "已在运行 pid=$(cat "$PID_FILE") port=$PORT"
    return 0
  fi
  if [ ! -f "$ROOT/backend/app.py" ]; then
    echo "错误: 找不到 backend/app.py (当前目录: $ROOT)" >&2
    exit 1
  fi
  if [ -z "$LLM_API_KEY" ]; then
    echo "警告: LLM_API_KEY 为空, 服务能启动但调用模型会失败。请在服务器 .env 里填 key。" >&2
  fi
  # 优先用项目 venv, 没有就用系统 python3
  PY="python3"
  [ -x "$ROOT/.venv/bin/python" ] && PY="$ROOT/.venv/bin/python"
  [ -x "$ROOT/backend/.venv/bin/python" ] && PY="$ROOT/backend/.venv/bin/python"

  echo "[$(date '+%F %T')] starting hermes-agent port=$PORT model=$LLM_MODEL base=$LLM_BASE_URL" >> "$LOG_FILE"
  nohup "$PY" "$ROOT/backend/app.py" >> "$LOG_FILE" 2>&1 &
  echo $! > "$PID_FILE"
  sleep 1
  if is_running; then
    echo "已启动 pid=$(cat "$PID_FILE") port=$PORT 日志: $LOG_FILE"
    echo "本机检查: curl -s http://127.0.0.1:$PORT/ | head"
  else
    echo "启动失败, 看日志: tail -n 50 $LOG_FILE" >&2
    tail -n 50 "$LOG_FILE" >&2 || true
    exit 1
  fi
}

stop() {
  if is_running; then
    kill "$(cat "$PID_FILE")" || true
    sleep 1
    kill -9 "$(cat "$PID_FILE")" 2>/dev/null || true
    echo "已停止"
  else
    echo "未在运行"
  fi
  rm -f "$PID_FILE"
}

case "${1:-start}" in
  start)   start ;;
  stop)    stop ;;
  restart) stop; start ;;
  status)
    if is_running; then echo "running pid=$(cat "$PID_FILE") port=$PORT"; else echo "stopped"; exit 1; fi
    ;;
  *) echo "用法: $0 [start|stop|restart|status]" >&2; exit 2 ;;
esac
