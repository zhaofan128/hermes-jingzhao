#!/usr/bin/env python3
"""Hermes Agent 接口冒烟测试（仅标准库）。

用法：
    python3 test_api.py                      # 默认测 http://127.0.0.1:8765
    python3 test_api.py http://127.0.0.1:9000
    HERMES_BASE_URL=http://127.0.0.1:9000 python3 test_api.py

可选环境变量：
    HERMES_API_KEY   本地网关若开启了访问鉴权，填这里（不会被打印）
    HERMES_MODEL     /v1/chat/completions 用的模型名，默认 hermes
    HERMES_TIMEOUT   单请求超时秒数，默认 60

依次测试 GET /health、GET /api/state、POST /api/chat、
POST /v1/chat/completions，打印状态码、耗时和响应摘要。
全部返回 2xx 时退出码为 0，否则为 1（单个失败不中断后续测试）。
"""

import json
import os
import sys
import time
import urllib.error
import urllib.request

BASE_URL = (
    sys.argv[1] if len(sys.argv) > 1
    else os.environ.get("HERMES_BASE_URL", "http://127.0.0.1:8765")
).rstrip("/")
API_KEY = os.environ.get("HERMES_API_KEY", "")
MODEL = os.environ.get("HERMES_MODEL", "hermes")
TIMEOUT = float(os.environ.get("HERMES_TIMEOUT", "60"))
MAX_BODY_CHARS = 1200


def request(method, path, payload=None):
    """发一个请求，返回 (状态码或 None, 耗时秒, 响应文本)。"""
    url = BASE_URL + path
    data = None
    headers = {"Accept": "application/json"}
    if payload is not None:
        data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        headers["Content-Type"] = "application/json; charset=utf-8"
    if API_KEY:
        headers["Authorization"] = "Bearer " + API_KEY
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    start = time.monotonic()
    try:
        with urllib.request.urlopen(req, timeout=TIMEOUT) as resp:
            body = resp.read().decode("utf-8", errors="replace")
            return resp.status, time.monotonic() - start, body
    except urllib.error.HTTPError as exc:
        body = exc.read().decode("utf-8", errors="replace")
        return exc.code, time.monotonic() - start, body
    except (urllib.error.URLError, TimeoutError, OSError) as exc:
        return None, time.monotonic() - start, f"连接失败：{exc}"


def summarize(body):
    """JSON 就美化打印（截断），非 JSON 原样截断。"""
    try:
        text = json.dumps(json.loads(body), ensure_ascii=False, indent=2)
    except (ValueError, TypeError):
        text = body.strip()
    if len(text) > MAX_BODY_CHARS:
        text = text[:MAX_BODY_CHARS] + "\n…（已截断）"
    return text or "（空响应）"


def run_case(name, method, path, payload=None):
    status, elapsed, body = request(method, path, payload)
    ok = status is not None and 200 <= status < 300
    mark = "PASS" if ok else "FAIL"
    status_text = str(status) if status is not None else "无响应"
    print(f"[{mark}] {name}  {method} {path}  状态={status_text}  耗时={elapsed:.2f}s")
    for line in summarize(body).splitlines():
        print(f"       {line}")
    print()
    return ok


def main():
    print(f"Hermes Agent 接口测试 -> {BASE_URL}")
    print(f"模型名（/v1/chat/completions）：{MODEL}")
    print("-" * 60)

    results = [
        run_case("健康检查", "GET", "/health"),
        run_case("运行状态", "GET", "/api/state"),
        run_case(
            "原生聊天接口",
            "POST",
            "/api/chat",
            {"message": "你好，请用一句话介绍你自己。"},
        ),
        run_case(
            "OpenAI 兼容接口",
            "POST",
            "/v1/chat/completions",
            {
                "model": MODEL,
                "messages": [
                    {"role": "system", "content": "你是一个简洁的中文助手。"},
                    {"role": "user", "content": "你好，请用一句话介绍你自己。"},
                ],
                "stream": False,
            },
        ),
    ]

    passed = sum(results)
    print("-" * 60)
    print(f"结果：{passed}/{len(results)} 通过")
    if passed != len(results):
        print("提示：先确认服务已启动、端口正确；聊天接口失败时多半是上游模型")
        print("      的 API Key / Base URL / 模型名没配好，检查启动时的环境变量。")
    return 0 if passed == len(results) else 1


if __name__ == "__main__":
    sys.exit(main())
