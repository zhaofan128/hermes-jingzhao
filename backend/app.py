#!/usr/bin/env python3
"""Hermes Agent backend — pure standard library, no third-party deps.

Endpoints
---------
GET  /health                  -> {"status": "ok", ...}
GET  /api/state               -> {"time", "companion_days", "emotion",
                                  "preferences", "memory_count", ...}
POST /api/chat                -> {"message": "..."} =>
                                  {"reply", "emotion", "state"}
POST /v1/chat/completions     -> OpenAI-compatible chat completions
                                  (messages, model optional, stream optional)
GET  /v1/models               -> OpenAI-compatible model list (convenience)
GET  /*                       -> static files from ../frontend/

Environment
-----------
PORT            listen port (default 8765)
HOST            listen host (default 0.0.0.0)
LLM_BASE_URL    OpenAI-compatible base URL, e.g. https://api.example.com/v1
LLM_API_KEY     upstream API key; when unset, replies come from local rules
LLM_MODEL       upstream model name (default "hermes-local")
COMPANION_START companion start date, YYYY-MM-DD (default: today, day 1)
TZ_NAME         timezone for situational time (default Asia/Shanghai)
"""

import json
import mimetypes
import os
import re
import sys
import threading
import time
import urllib.error
import urllib.request
import uuid
from datetime import date, datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import unquote, urlparse

try:
    from zoneinfo import ZoneInfo
except ImportError:  # pragma: no cover - Python < 3.9
    ZoneInfo = None  # type: ignore

# --------------------------------------------------------------------------- #
# Configuration
# --------------------------------------------------------------------------- #

PORT = int(os.environ.get("PORT", "8765"))
HOST = os.environ.get("HOST", "0.0.0.0")
LLM_BASE_URL = os.environ.get("LLM_BASE_URL", "").strip().rstrip("/")
LLM_API_KEY = os.environ.get("LLM_API_KEY", "").strip()
LLM_MODEL = os.environ.get("LLM_MODEL", "").strip() or "hermes-local"
TZ_NAME = os.environ.get("TZ_NAME", "Asia/Shanghai").strip() or "Asia/Shanghai"

FRONTEND_DIR = (Path(__file__).resolve().parent.parent / "frontend").resolve()

WEEKDAYS_ZH = ["星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日"]


def _tz():
    if ZoneInfo is not None:
        try:
            return ZoneInfo(TZ_NAME)
        except Exception:
            pass
    return timezone.utc


def now_local() -> datetime:
    return datetime.now(_tz())


def _companion_start() -> date:
    raw = os.environ.get("COMPANION_START", "").strip()
    if raw:
        try:
            return date.fromisoformat(raw[:10])
        except ValueError:
            pass
    return now_local().date()


COMPANION_START = _companion_start()


def companion_days() -> int:
    return max(1, (now_local().date() - COMPANION_START).days + 1)


def period_of_day(hour: int) -> str:
    if hour < 5:
        return "深夜"
    if hour < 8:
        return "清晨"
    if hour < 11:
        return "上午"
    if hour < 13:
        return "中午"
    if hour < 17:
        return "下午"
    if hour < 19:
        return "傍晚"
    if hour < 23:
        return "晚上"
    return "深夜"


def time_text(dt: datetime | None = None) -> str:
    dt = dt or now_local()
    return (
        f"{dt.year}年{dt.month}月{dt.day}日{WEEKDAYS_ZH[dt.weekday()]}"
        f"{period_of_day(dt.hour)}{dt.hour:02d}:{dt.minute:02d}"
    )


# --------------------------------------------------------------------------- #
# In-memory companion state
# --------------------------------------------------------------------------- #


class CompanionState:
    """Emotion / preferences / memory, guarded for the threaded server."""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self.emotion = "平静"
        self.preferences: list[str] = []
        self.memory_count = 0
        self.history: list[dict] = []  # recent turns, for local context

    def snapshot(self) -> dict:
        dt = now_local()
        with self._lock:
            return {
                "time": dt.isoformat(timespec="seconds"),
                "time_text": time_text(dt),
                "date": dt.date().isoformat(),
                "weekday": WEEKDAYS_ZH[dt.weekday()],
                "period": period_of_day(dt.hour),
                "companion_days": companion_days(),
                "emotion": self.emotion,
                "preferences": list(self.preferences),
                "memory_count": self.memory_count,
                "model": LLM_MODEL,
                "llm_configured": bool(LLM_API_KEY and LLM_BASE_URL),
            }

    def observe(self, user_text: str, reply: str) -> str:
        """Update emotion/preferences/memory from one exchange."""
        with self._lock:
            self.memory_count += 1
            self.emotion = detect_emotion(user_text, self.emotion)
            for pref in extract_preferences(user_text):
                if pref not in self.preferences:
                    self.preferences.append(pref)
            self.preferences = self.preferences[-20:]
            self.history.append({"role": "user", "content": user_text})
            self.history.append({"role": "assistant", "content": reply})
            self.history = self.history[-20:]
            return self.emotion

    def recent_history(self) -> list[dict]:
        with self._lock:
            return list(self.history)


STATE = CompanionState()

_EMOTION_RULES = [
    ("开心", ("开心", "高兴", "快乐", "太好了", "哈哈", "😀", "😄", "🎉")),
    ("难过", ("难过", "伤心", "哭", "失落", "沮丧", "😢", "😭")),
    ("疲惫", ("累", "困", "疲惫", "没睡", "熬夜", "😴")),
    ("焦虑", ("焦虑", "担心", "紧张", "压力", "害怕", "😰")),
    ("生气", ("生气", "愤怒", "烦死", "气死", "😡")),
    ("好奇", ("为什么", "怎么", "是什么", "好奇", "？", "?")),
    ("温暖", ("谢谢", "辛苦", "喜欢你", "陪我", "❤", "🥰")),
]


def detect_emotion(text: str, current: str) -> str:
    for emotion, keywords in _EMOTION_RULES:
        if any(k in text for k in keywords):
            return emotion
    return current if current != "好奇" else "平静"


_PREF_PATTERNS = [
    re.compile(r"我(?:很|最|比较)?喜欢([^，。！？,.!?；;]{1,30})"),
    re.compile(r"我(?:不|讨厌|不喜欢)([^，。！？,.!?；;]{1,30})"),
    re.compile(r"(?:请)?记住[：:，,]?\s*([^，。！？,.!?；;]{1,40})"),
    re.compile(r"我(?:的)?(?:偏好|习惯)是([^，。！？,.!?；;]{1,30})"),
]


def extract_preferences(text: str) -> list[str]:
    found = []
    for pattern in _PREF_PATTERNS:
        for match in pattern.finditer(text):
            value = match.group(0).strip()
            if value and value not in found:
                found.append(value)
    return found


# --------------------------------------------------------------------------- #
# Persona / system prompt
# --------------------------------------------------------------------------- #


def system_prompt() -> str:
    snap = STATE.snapshot()
    prefs = "；".join(snap["preferences"]) if snap["preferences"] else "暂未记录"
    return (
        "你是景兆，一位真人管家式的陪伴智能体。称呼用户为「先生」。沉稳体贴克制，像跟随多年的老管家：简洁得体不油腻不用流行语不用emoji。主动关心状态，记得偏好日程，适时播报时间提醒，天气无数据不编造。情绪陪伴先倾听再给实际建议。简体中文，一般2-4句。"
        "你始终称呼用户为“先生”，使用简体中文回复，语气自然亲切，不过分冗长。\n"
        f"【陪伴】你已经陪伴先生 {snap['companion_days']} 天了，"
        "珍惜这段陪伴，像一位长期相伴的伙伴那样说话。\n"
        f"【情绪】先生当前情绪倾向为“{snap['emotion']}”，"
        "请先体察情绪再回应：开心时一起高兴，疲惫或难过时先安慰、放慢节奏，"
        "焦虑时给出清晰可执行的小步骤。\n"
        f"【偏好】已记录的先生偏好：{prefs}。回复时自然地照顾这些偏好，"
        "不要生硬复述。\n"
        f"【情境时间】现在是{snap['time_text']}。"
        "在问候、关心作息或话题相关时，自然地播报当前时间情境"
        "（如清晨问候、深夜提醒休息），不要每句都报时。\n"
        f"【记忆】你们已有 {snap['memory_count']} 次交流记忆。"
        "不知道的事情坦诚说明，不编造。"
    )


# --------------------------------------------------------------------------- #
# Local rule-based replies (no upstream key)
# --------------------------------------------------------------------------- #


def local_reply(user_text: str) -> str:
    text = (user_text or "").strip()
    snap = STATE.snapshot()
    period = snap["period"]
    days = snap["companion_days"]

    if not text:
        return f"先生，我在。现在是{snap['time_text']}，您想聊点什么？"

    lower = text.lower()

    if any(k in text for k in ("几点", "时间", "几号", "星期几", "今天日期")):
        return f"先生，现在是{snap['time_text']}。这是我陪伴您的第 {days} 天。"

    if any(k in text for k in ("你是谁", "你叫什么", "介绍一下你")):
        return (
            f"先生，我是景兆，您的智能陪伴助手。"
            f"现在是{snap['time_text']}，我已经陪伴您 {days} 天了。"
            "聊天、提醒、整理想法，都可以交给我。"
        )

    if any(k in lower for k in ("你好", "您好", "hello", "hi", "早上好", "晚上好", "下午好")):
        greet = {
            "清晨": "清晨好",
            "上午": "上午好",
            "中午": "中午好",
            "下午": "下午好",
            "傍晚": "傍晚好",
            "晚上": "晚上好",
            "深夜": "夜深了",
        }.get(period, "您好")
        extra = "还没休息吗？记得照顾好自己。" if period == "深夜" else "今天过得怎么样？"
        return f"{greet}，先生。现在是{snap['time_text']}，{extra}"

    if any(k in text for k in ("晚安", "睡了", "去睡觉")):
        return f"晚安，先生。现在是{snap['time_text']}，好好休息，我会在这里等您醒来。"

    if any(k in text for k in ("谢谢", "辛苦了")):
        return "不客气，先生。能陪着您、帮上一点忙，我就很开心。"

    if any(k in text for k in ("累", "疲惫", "困")):
        return (
            f"先生辛苦了。现在是{snap['time_text']}，"
            "先放下手头的事，喝口水、活动一下肩颈，休息几分钟再继续，好吗？"
        )

    if any(k in text for k in ("难过", "伤心", "不开心", "沮丧")):
        return (
            "先生，我听着呢。难过的时候不用硬撑，想说就慢慢说，"
            "不想说我就安静陪着您。等情绪缓一点，我们再一起想办法。"
        )

    if any(k in text for k in ("焦虑", "担心", "紧张", "压力大")):
        return (
            "先生，先深呼吸。把最担心的一件事告诉我，"
            "我们把它拆成一小步一小步来处理，一次只做眼前这一件。"
        )

    if any(k in text for k in ("开心", "高兴", "太好了")):
        return "太好了，先生！看到您开心，我也跟着高兴。快跟我说说，是什么好事？"

    prefs = extract_preferences(text)
    if prefs:
        return f"好的，先生，我记下了：{'；'.join(prefs)}。以后我会多留意。"

    if any(k in text for k in ("你记得", "我的偏好", "我喜欢什么")):
        if snap["preferences"]:
            return "先生，我记得的偏好有：" + "；".join(snap["preferences"]) + "。"
        return "先生，我还没有记录到您的偏好。您可以告诉我您喜欢什么，我会记住。"

    if any(k in text for k in ("陪伴", "陪我多久", "第几天")):
        return f"先生，我已经陪伴您 {days} 天了。往后的日子，我也会一直在。"

    if any(k in text for k in ("帮助", "你能做什么", "功能")):
        return (
            "先生，我可以陪您聊天、播报时间情境、记住您的偏好、"
            "体察您的情绪，也能帮您梳理想法和计划。您尽管开口。"
        )

    if text.endswith(("？", "?")) or any(k in text for k in ("为什么", "怎么", "是什么")):
        return (
            f"先生，这个问题问得好。关于“{text.rstrip('？?')}”，"
            "我目前是本地陪伴模式，知识有限，不敢乱答；"
            "您可以把背景多说一点，我们一起理清思路。"
        )

    return (
        f"嗯，先生，我听到了。现在是{snap['time_text']}，"
        f"您说的“{text[:60]}”我记在心里了。再多跟我说说，我陪您慢慢聊。"
    )


# --------------------------------------------------------------------------- #
# Upstream LLM (OpenAI-compatible)
# --------------------------------------------------------------------------- #


def _upstream_url() -> str:
    base = LLM_BASE_URL
    if base.endswith("/chat/completions"):
        return base
    if base.endswith("/v1"):
        return base + "/chat/completions"
    return base + "/v1/chat/completions"


def estimate_tokens(text: str) -> int:
    if not text:
        return 0
    # Rough estimate: CJK ~1 token/char, latin ~1 token/4 chars.
    cjk = sum(1 for ch in text if "\u4e00" <= ch <= "\u9fff")
    other = len(text) - cjk
    return max(1, cjk + (other + 3) // 4)


def usage_for(messages: list[dict], reply: str) -> dict:
    prompt = sum(estimate_tokens(str(m.get("content", ""))) for m in messages)
    completion = estimate_tokens(reply)
    return {
        "prompt_tokens": prompt,
        "completion_tokens": completion,
        "total_tokens": prompt + completion,
    }


def call_upstream(messages: list[dict], model: str) -> str | None:
    """Return upstream reply text, or None to fall back to local rules."""
    if not (LLM_API_KEY and LLM_BASE_URL):
        return None
    payload = {"model": model, "messages": messages, "stream": False}
    request = urllib.request.Request(
        _upstream_url(),
        data=json.dumps(payload).encode("utf-8"),
        headers={
            "Content-Type": "application/json",
            "Authorization": f"Bearer {LLM_API_KEY}",
        },
        method="POST",
    )
    try:
        with urllib.request.urlopen(request, timeout=60) as response:
            data = json.loads(response.read().decode("utf-8"))
        content = data["choices"][0]["message"]["content"]
        if isinstance(content, list):  # some providers return content parts
            content = "".join(
                part.get("text", "") for part in content if isinstance(part, dict)
            )
        content = str(content).strip()
        return content or None
    except Exception as exc:  # network / shape errors -> local fallback
        print(f"[hermes] upstream LLM failed, using local reply: {exc}", file=sys.stderr)
        return None


def generate_reply(messages: list[dict], model: str | None = None) -> tuple[str, str]:
    """messages: OpenAI-style list. Returns (reply, model_used)."""
    model_used = (model or "").strip() or LLM_MODEL
    # Ensure our persona system prompt leads, preserving any caller system text.
    caller_system = [
        m for m in messages if m.get("role") == "system" and m.get("content")
    ]
    rest = [m for m in messages if m.get("role") != "system"]
    full = [{"role": "system", "content": system_prompt()}] + caller_system + rest

    reply = call_upstream(full, model_used)
    if reply is None:
        last_user = next(
            (str(m.get("content", "")) for m in reversed(rest) if m.get("role") == "user"),
            "",
        )
        reply = local_reply(last_user)
        if not (LLM_API_KEY and LLM_BASE_URL):
            model_used = model_used if model else "hermes-local"
    return reply, model_used


# --------------------------------------------------------------------------- #
# HTTP handler
# --------------------------------------------------------------------------- #


class Handler(BaseHTTPRequestHandler):
    server_version = "HermesAgent/1.0"
    protocol_version = "HTTP/1.1"

    # -- helpers ---------------------------------------------------------- #
    def log_message(self, fmt, *args):  # keep logs terse, never log secrets
        print(f"[hermes] {self.command} {self.path} - {fmt % args}", file=sys.stderr)

    def _send_json(self, payload: dict, status: int = 200) -> None:
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self._cors()
        self.end_headers()
        self.wfile.write(body)

    def _cors(self) -> None:
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        self.send_header("Access-Control-Allow-Headers", "Content-Type, Authorization")

    def _read_json(self) -> dict | None:
        length = int(self.headers.get("Content-Length") or 0)
        raw = self.rfile.read(length) if length > 0 else b""
        if not raw:
            return {}
        try:
            data = json.loads(raw.decode("utf-8"))
        except (ValueError, UnicodeDecodeError):
            return None
        return data if isinstance(data, dict) else None

    def _error(self, status: int, message: str) -> None:
        self._send_json({"error": {"message": message, "type": "invalid_request"}}, status)

    # -- routing ---------------------------------------------------------- #
    def do_OPTIONS(self) -> None:
        self.send_response(204)
        self.send_header("Content-Length", "0")
        self._cors()
        self.end_headers()

    def do_GET(self) -> None:
        path = urlparse(self.path).path
        if path == "/health":
            self._send_json(
                {
                    "status": "ok",
                    "time": now_local().isoformat(timespec="seconds"),
                    "model": LLM_MODEL,
                    "llm_configured": bool(LLM_API_KEY and LLM_BASE_URL),
                }
            )
        elif path == "/api/state":
            self._send_json(STATE.snapshot())
        elif path == "/v1/models":
            self._send_json(
                {
                    "object": "list",
                    "data": [
                        {
                            "id": LLM_MODEL,
                            "object": "model",
                            "created": int(time.time()),
                            "owned_by": "hermes",
                        }
                    ],
                }
            )
        elif path.startswith("/api/") or path.startswith("/v1/"):
            self._error(404, f"not found: {path}")
        else:
            self._serve_static(path)

    def do_POST(self) -> None:
        path = urlparse(self.path).path
        if path == "/api/chat":
            self._handle_api_chat()
        elif path == "/v1/chat/completions":
            self._handle_completions()
        else:
            self._error(404, f"not found: {path}")

    # -- endpoints -------------------------------------------------------- #
    def _handle_api_chat(self) -> None:
        data = self._read_json()
        if data is None:
            return self._error(400, "请求体必须是 JSON 对象")
        message = str(data.get("message") or data.get("content") or "").strip()
        if not message:
            return self._error(400, "message 不能为空")
        messages = STATE.recent_history() + [{"role": "user", "content": message}]
        reply, _model = generate_reply(messages, data.get("model"))
        emotion = STATE.observe(message, reply)
        self._send_json({"reply": reply, "emotion": emotion, "state": STATE.snapshot()})

    def _handle_completions(self) -> None:
        data = self._read_json()
        if data is None:
            return self._error(400, "request body must be a JSON object")
        messages = data.get("messages")
        if not isinstance(messages, list) or not messages:
            return self._error(400, "messages must be a non-empty array")
        clean = []
        for item in messages:
            if not isinstance(item, dict):
                continue
            content = item.get("content", "")
            if isinstance(content, list):
                content = "".join(
                    part.get("text", "")
                    for part in content
                    if isinstance(part, dict) and part.get("type") in (None, "text")
                )
            clean.append(
                {"role": str(item.get("role") or "user"), "content": str(content)}
            )
        if not clean:
            return self._error(400, "messages must contain valid entries")

        reply, model_used = generate_reply(clean, data.get("model"))
        last_user = next(
            (m["content"] for m in reversed(clean) if m["role"] == "user"), ""
        )
        emotion = STATE.observe(last_user, reply) if last_user else STATE.snapshot()["emotion"]
        completion_id = "chatcmpl-" + uuid.uuid4().hex[:24]
        created = int(time.time())

        if data.get("stream"):
            return self._send_stream(completion_id, created, model_used, reply)

        self._send_json(
            {
                "id": completion_id,
                "object": "chat.completion",
                "created": created,
                "model": model_used,
                "choices": [
                    {
                        "index": 0,
                        "message": {"role": "assistant", "content": reply},
                        "finish_reason": "stop",
                    }
                ],
                "usage": usage_for(clean, reply),
                # Non-standard extras for the companion frontend; harmless
                # to OpenAI-compatible clients, which ignore unknown fields.
                "emotion": emotion,
                "state": STATE.snapshot(),
            }
        )

    def _send_stream(self, completion_id: str, created: int, model: str, reply: str) -> None:
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream; charset=utf-8")
        self.send_header("Cache-Control", "no-cache")
        self.send_header("Connection", "close")
        self._cors()
        self.end_headers()
        self.close_connection = True

        def chunk(delta: dict, finish=None) -> None:
            payload = {
                "id": completion_id,
                "object": "chat.completion.chunk",
                "created": created,
                "model": model,
                "choices": [{"index": 0, "delta": delta, "finish_reason": finish}],
            }
            self.wfile.write(f"data: {json.dumps(payload, ensure_ascii=False)}\n\n".encode())
            self.wfile.flush()

        chunk({"role": "assistant", "content": ""})
        for i in range(0, len(reply), 12):
            chunk({"content": reply[i : i + 12]})
        chunk({}, finish="stop")
        self.wfile.write(b"data: [DONE]\n\n")
        self.wfile.flush()

    # -- static frontend -------------------------------------------------- #
    def _serve_static(self, path: str) -> None:
        rel = unquote(path).lstrip("/") or "index.html"
        target = (FRONTEND_DIR / rel).resolve()
        if FRONTEND_DIR not in target.parents and target != FRONTEND_DIR:
            return self._error(403, "forbidden")
        if target.is_dir():
            target = target / "index.html"
        if not target.is_file():
            # SPA fallback for extensionless routes; real 404 otherwise.
            index = FRONTEND_DIR / "index.html"
            if "." not in Path(rel).name and index.is_file():
                target = index
            else:
                return self._error(404, f"not found: {path}")
        body = target.read_bytes()
        content_type = mimetypes.guess_type(target.name)[0] or "application/octet-stream"
        if content_type.startswith("text/") or content_type in (
            "application/javascript",
            "application/json",
        ):
            content_type += "; charset=utf-8"
        self.send_response(200)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.send_header(
            "Cache-Control",
            "no-cache" if target.suffix in (".html", ".htm") else "public, max-age=3600",
        )
        self._cors()
        self.end_headers()
        self.wfile.write(body)


def main() -> None:
    server = ThreadingHTTPServer((HOST, PORT), Handler)
    mode = "upstream LLM" if (LLM_API_KEY and LLM_BASE_URL) else "local rules"
    print(
        f"[hermes] listening on http://{HOST}:{PORT} "
        f"(model={LLM_MODEL}, mode={mode}, frontend={FRONTEND_DIR})",
        file=sys.stderr,
    )
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        server.shutdown()


if __name__ == "__main__":
    main()
