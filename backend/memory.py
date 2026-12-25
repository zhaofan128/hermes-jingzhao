"""记忆与情绪模块（纯标准库）。

供 app.py 使用的契约::

    from memory import MemoryStore

    store = MemoryStore("data/memory.json")
    store.load()
    store.add("user", "我喜欢喝咖啡，今天好开心")
    store.recent(10)                 # -> [{"role": ..., "content": ..., "ts": ...}, ...]
    store.extract_preferences("记住我每天七点起床")  # -> ["我每天七点起床"]
    store.detect_emotion("有点累")   # -> "疲惫"
    store.state()                    # -> {"emotion": ..., "preferences": [...],
                                     #     "memory_count": ..., "companion_days": ...,
                                     #     "first_seen": ...}

数据以 JSON 文件持久化；首次创建时记录 ``first_seen``，
``companion_days`` 为从 ``first_seen`` 当天算起的陪伴天数（首日为 1）。
"""

from __future__ import annotations

import json
import os
import re
import threading
from copy import deepcopy
from datetime import date, datetime
from pathlib import Path
from typing import Any, Optional, Union

__all__ = ["MemoryStore", "EMOTIONS"]

#: detect_emotion 可能返回的全部情绪标签。
EMOTIONS = ("开心", "低落", "焦虑", "疲惫", "平静")

_DEFAULT_EMOTION = "平静"
_MAX_MEMORIES = 10_000
_MAX_PREFERENCES = 200
_MAX_PREFERENCE_LEN = 120

# ---------------------------------------------------------------------------
# 情绪词表：(关键词, 权重)。长词/强词权重更高；否定短语单独处理（见下方）。
# ---------------------------------------------------------------------------
_EMOTION_KEYWORDS: dict[str, tuple[tuple[str, float], ...]] = {
    "开心": (
        ("太开心", 3.0), ("好开心", 3.0), ("开心", 2.0), ("高兴", 2.0),
        ("快乐", 2.0), ("幸福", 2.0), ("兴奋", 2.0), ("激动", 1.5),
        ("太好了", 2.5), ("好棒", 2.5), ("太棒了", 2.5), ("哈哈", 2.0),
        ("嘿嘿", 1.5), ("愉快", 2.0), ("满足", 1.5), ("惊喜", 2.0),
        ("好耶", 2.5), ("耶", 1.0), ("不错", 1.0), ("顺利", 1.5),
        ("成功了", 2.0), ("笑了", 1.5), ("想笑", 1.5), ("喜欢", 1.0),
        ("爱你", 1.5), ("感动", 1.5), ("期待", 1.0), ("舒服", 1.0),
        ("happy", 2.0), ("great", 1.5), ("awesome", 2.0), ("excited", 2.0),
        ("😊", 2.0), ("😄", 2.0), ("😂", 2.0), ("🥰", 2.0), ("❤️", 1.5),
        ("🎉", 2.0),
    ),
    "低落": (
        ("难过", 2.5), ("伤心", 2.5), ("想哭", 3.0), ("哭了", 2.5),
        ("低落", 2.5), ("失落", 2.5), ("郁闷", 2.5), ("沮丧", 2.5),
        ("孤独", 2.5), ("寂寞", 2.5), ("委屈", 2.5), ("崩溃", 3.0),
        ("绝望", 3.0), ("难受", 2.0), ("心痛", 2.5), ("遗憾", 1.5),
        ("后悔", 1.5), ("没意思", 2.0), ("没劲", 1.5), ("不开心", 2.5),
        ("不高兴", 2.5), ("不快乐", 2.5), ("心情不好", 2.5),
        ("心情很差", 2.5), ("好烦", 2.0), ("烦死了", 2.5), ("烦", 1.0),
        ("sad", 2.0), ("lonely", 2.5), ("depressed", 3.0), ("cry", 2.0),
        ("😢", 2.5), ("😭", 3.0), ("💔", 2.5), ("😞", 2.5),
    ),
    "焦虑": (
        ("焦虑", 3.0), ("紧张", 2.5), ("担心", 2.5), ("害怕", 2.5),
        ("恐惧", 3.0), ("压力大", 2.5), ("压力好大", 3.0), ("不安", 2.5),
        ("忐忑", 2.5), ("慌", 1.5), ("好怕", 2.5), ("怕", 1.0),
        ("怎么办", 1.5), ("睡不着", 2.0), ("失眠", 2.0),
        ("anxious", 3.0), ("anxiety", 3.0), ("nervous", 2.5),
        ("worried", 2.5), ("stressed", 2.5), ("scared", 2.5),
        ("😰", 2.5), ("😱", 2.5), ("😨", 2.5),
    ),
    "疲惫": (
        ("疲惫", 3.0), ("疲倦", 3.0), ("好累", 3.0), ("太累", 3.0),
        ("累了", 2.5), ("累", 1.5), ("好困", 3.0), ("困了", 2.5),
        ("想睡觉", 2.5), ("想睡", 2.0), ("没精神", 2.5),
        ("没有精神", 2.5), ("乏力", 2.5), ("熬夜", 1.5),
        ("头疼", 2.0), ("头痛", 2.0), ("身体不舒服", 2.5),
        ("不舒服", 1.5), ("生病", 2.0), ("tired", 2.5),
        ("exhausted", 3.0), ("sleepy", 2.5),
        ("😴", 2.5), ("🥱", 2.5), ("😪", 2.5),
    ),
    "平静": (
        ("平静", 2.5), ("安静", 1.5), ("放松", 2.0), ("淡定", 2.0),
        ("还好", 1.0), ("没事", 1.0), ("一般般", 1.0), ("calm", 2.5),
        ("relaxed", 2.0), ("😌", 2.0),
    ),
}

# 否定短语：命中后给目标情绪加分，并把该片段从原文抹掉，
# 避免其中的正向词（如“不开心”里的“开心”）被重复计分。
_NEGATED_PHRASES: tuple[tuple[str, str, float], ...] = (
    ("不开心", "低落", 2.5),
    ("不高兴", "低落", 2.5),
    ("不快乐", "低落", 2.5),
    ("不难过", "平静", 1.5),
    ("不伤心", "平静", 1.5),
    ("不焦虑", "平静", 2.0),
    ("不紧张", "平静", 2.0),
    ("不害怕", "平静", 2.0),
    ("不担心", "平静", 1.5),
    ("不累", "平静", 2.0),
    ("不困", "平静", 2.0),
)

# 明确表达平静的词：只有命中这些词（或非平静情绪）时才更新当前情绪，
# 普通闲聊（无情绪词）不会把之前的情绪冲刷成“平静”。
_EXPLICIT_CALM = ("平静", "安静", "放松", "淡定", "calm", "relaxed", "😌",
                  "不难过", "不焦虑", "不紧张", "不累", "不困")

# ---------------------------------------------------------------------------
# 偏好提取
# ---------------------------------------------------------------------------
# 一段偏好内容到句读为止，且不在“也/还/但是+喜欢”之前吞掉后半句，
# 这样“我喜欢咖啡，也喜欢茶”能提取出两条。
_TAIL = (
    r"((?:(?![，。；;！？!?\n]"
    r"|(?:也|还|但是|但|不过|可是|然而)(?:很|特别|非常|真的)?"
    r"(?:喜欢|不喜欢|讨厌)).)+)"
)
# 顺序即优先级：不喜欢/讨厌 必须在 喜欢 之前匹配并占位。
# like/dislike 的 group(1) 是动词、group(2) 是内容；remember 的 group(1) 是内容。
_PREFERENCE_PATTERNS: tuple[tuple[str, re.Pattern[str]], ...] = (
    ("dislike", re.compile(
        r"(?:我)?(?:真的|实在|特别|非常|很|超|最)?"
        r"(不喜欢|不爱|讨厌|受不了|反感)\s*" + _TAIL)),
    ("like", re.compile(
        r"(?:我)?(?:真的|实在|特别|非常|很|超|最|比较)?"
        r"(喜欢|爱吃|爱喝|爱看|爱听|爱玩|爱)\s*" + _TAIL)),
    ("remember", re.compile(
        r"(?:请|帮我|麻烦你?)?记住[：:，,]?\s*" + _TAIL)),
)

_TRAILING_PARTICLES = "啦呀啊呢吧哦嘛哟哈了"
# 内容以这些开头时多半不是偏好对象（如“我喜欢的时候……”“可爱的小猫”）。
_BAD_PREFERENCE_PREFIXES = ("的", "吗", "么", "什么", "谁", "哪")
# “记住我喜欢咖啡”中喜欢部分已被提取，remember 只剩代词时丢弃。
_PRONOUN_ONLY = {"我", "你", "他", "她", "它", "我们", "你们"}


def _now_iso() -> str:
    return datetime.now().astimezone().isoformat(timespec="seconds")


def _clean_preference_body(body: str) -> str:
    """清理偏好内容尾巴：转折后半句、语气词、空白。"""
    body = body.strip().strip("：:，,。；;！？!?、 ")
    # “喜欢咖啡但是不喜欢茶” -> 只取转折前；后半句会另行匹配。
    for sep in ("但是", "但", "不过", "可是", "然而"):
        if sep in body:
            body = body.split(sep, 1)[0].strip()
    # “喜欢喝咖啡也喜欢茶”中也/还引出的部分另行匹配，此处截断。
    body = re.split(r"(?:也|还)(?:很|特别|非常)?(?:喜欢|不喜欢|讨厌)", body)[0]
    body = body.strip().rstrip(_TRAILING_PARTICLES).strip()
    for suffix in ("也可以", "也行", "就行"):
        if body.endswith(suffix) and len(body) > len(suffix):
            body = body[: -len(suffix)].strip()
    return body[:_MAX_PREFERENCE_LEN].strip()


def _parse_date(value: Any) -> Optional[date]:
    if not isinstance(value, str) or not value.strip():
        return None
    text = value.strip()
    try:
        return datetime.fromisoformat(text.replace("Z", "+00:00")).date()
    except ValueError:
        pass
    try:
        return date.fromisoformat(text[:10])
    except ValueError:
        return None


class MemoryStore:
    """JSON 文件持久化的记忆 + 偏好 + 情绪状态。

    参数:
        path: JSON 文件路径（``str`` 或 ``Path``）；传目录时使用其下的
            ``memory.json``；省略时使用本文件同目录的 ``memory.json``。
    """

    def __init__(self, path: Union[str, Path, None] = None) -> None:
        if path is None:
            self.path = Path(__file__).resolve().with_name("memory.json")
        else:
            p = Path(path).expanduser()
            # 只有明确的目录（已存在或是以 / 结尾）才在其下放 memory.json，
            # 其余一律按文件路径处理。
            self.path = (
                p / "memory.json"
                if p.is_dir() or str(path).endswith(("/", os.sep))
                else p
            )
        self._lock = threading.RLock()
        self.first_seen: str = _now_iso()
        self.emotion: str = _DEFAULT_EMOTION
        self.preferences: list[str] = []
        self.memories: list[dict[str, Any]] = []
        existed = self.path.exists()
        self.load()
        if not existed:
            # 立刻落盘，固定 first_seen，避免重启后陪伴天数归零。
            self.save()

    # ------------------------------------------------------------------
    # 持久化
    # ------------------------------------------------------------------
    def load(self) -> "MemoryStore":
        """从 JSON 文件重新载入；文件不存在或损坏时以空记忆启动，不抛错。"""
        with self._lock:
            data: Any = None
            if self.path.exists():
                try:
                    data = json.loads(self.path.read_text(encoding="utf-8"))
                except (OSError, ValueError):
                    self._backup_corrupt()
                    data = None
            self._apply(data)
            return self

    def save(self) -> bool:
        """原子地把当前状态写入 JSON 文件（临时文件 + os.replace）。"""
        with self._lock:
            payload = {
                "first_seen": self.first_seen,
                "emotion": self.emotion,
                "preferences": list(self.preferences),
                "memories": deepcopy(self.memories),
            }
            try:
                self.path.parent.mkdir(parents=True, exist_ok=True)
                tmp = self.path.with_name(self.path.name + ".tmp")
                tmp.write_text(
                    json.dumps(payload, ensure_ascii=False, indent=2),
                    encoding="utf-8",
                )
                os.replace(tmp, self.path)
                return True
            except OSError:
                return False

    def _backup_corrupt(self) -> None:
        try:
            stamp = datetime.now().strftime("%Y%m%d%H%M%S")
            self.path.replace(self.path.with_name(
                f"{self.path.name}.corrupt-{stamp}.bak"))
        except OSError:
            pass

    def _apply(self, data: Any) -> None:
        """把磁盘数据（容忍几种旧格式）装入内存。"""
        if isinstance(data, list):  # 旧格式：顶层就是消息列表
            data = {"memories": data}
        if not isinstance(data, dict):
            data = {}

        raw_memories = (
            data.get("memories") or data.get("messages")
            or data.get("history") or []
        )
        memories: list[dict[str, Any]] = []
        if isinstance(raw_memories, list):
            for item in raw_memories:
                if isinstance(item, dict) and "content" in item:
                    ts = str(item.get("ts") or item.get("timestamp")
                             or item.get("time") or _now_iso())
                    memories.append({
                        "role": str(item.get("role") or "user"),
                        "content": str(item["content"]),
                        "ts": ts,
                        "timestamp": ts,
                    })
        self.memories = memories[-_MAX_MEMORIES:]

        raw_prefs = data.get("preferences") or []
        if isinstance(raw_prefs, dict):  # {"喜欢": [...]} 之类
            flattened: list[str] = []
            for key, value in raw_prefs.items():
                if isinstance(value, (list, tuple)):
                    flattened.extend(f"{key}{v}" for v in value)
                elif value:
                    flattened.append(f"{key}{value}")
            raw_prefs = flattened
        prefs: list[str] = []
        if isinstance(raw_prefs, (list, tuple)):
            for pref in raw_prefs:
                text = str(pref).strip()
                if text and text not in prefs:
                    prefs.append(text)
        self.preferences = prefs[-_MAX_PREFERENCES:]

        emotion = data.get("emotion")
        self.emotion = emotion if emotion in EMOTIONS else _DEFAULT_EMOTION

        first_seen = data.get("first_seen") or data.get("created_at")
        if _parse_date(first_seen) is None:
            # 无 first_seen 时用最早一条记忆的时间，再没有就用现在。
            first_seen = self.memories[0]["ts"] if self.memories else _now_iso()
        self.first_seen = str(first_seen)

    # ------------------------------------------------------------------
    # 记忆
    # ------------------------------------------------------------------
    def add(self, role: str, content: str) -> Optional[dict[str, Any]]:
        """追加一条记忆并落盘；用户消息会自动提取偏好、更新情绪。

        返回新增的记忆条目 ``{"role", "content", "ts", "timestamp"}``；
        内容为空时不记录，返回 ``None``。
        """
        text = str(content).strip() if content is not None else ""
        if not text:
            return None
        entry = {
            "role": str(role or "user").strip().lower(),
            "content": text,
            "ts": _now_iso(),
        }
        entry["timestamp"] = entry["ts"]
        with self._lock:
            self.memories.append(entry)
            if len(self.memories) > _MAX_MEMORIES:
                del self.memories[: len(self.memories) - _MAX_MEMORIES]
            if entry["role"] in ("user", "human"):
                self._extract_preferences_locked(text)
                self._update_emotion_locked(text)
            self.save()
            return deepcopy(entry)

    def recent(self, n: int = 10) -> list[dict[str, Any]]:
        """最近 ``n`` 条记忆，按时间先后（旧 -> 新）排列。"""
        with self._lock:
            if n is None:
                items = self.memories
            elif int(n) <= 0:
                return []
            else:
                items = self.memories[-int(n):]
            return deepcopy(items)

    # ------------------------------------------------------------------
    # 偏好
    # ------------------------------------------------------------------
    def extract_preferences(self, text: str) -> list[str]:
        """识别“喜欢 / 不喜欢 / 记住”，存入偏好并返回本次新提取的条目。

        例: ``"我喜欢喝咖啡，不喜欢香菜，记住我七点起床"``
        -> ``["喜欢喝咖啡", "不喜欢香菜", "我七点起床"]``。
        已存在的偏好不重复添加；新旧矛盾时（如先喜欢后不喜欢同一事物）
        以最新表述为准。
        """
        if not text:
            return []
        with self._lock:
            new = self._extract_preferences_locked(str(text))
            if new:
                self.save()
            return new

    def _extract_preferences_locked(self, text: str) -> list[str]:
        found: list[tuple[int, str, str]] = []  # (位置, 类别, 偏好文本)
        masked = list(text)
        for kind, pattern in _PREFERENCE_PATTERNS:
            for match in pattern.finditer("".join(masked)):
                verb = match.group(1) if kind != "remember" else ""
                raw_body = match.group(2) if kind != "remember" else match.group(1)
                body = _clean_preference_body(raw_body)
                if not body or body.startswith(_BAD_PREFERENCE_PREFIXES):
                    continue
                if kind == "remember" and body in _PRONOUN_ONLY:
                    continue
                # 双重否定“我不是不喜欢X”实为喜欢。
                prefix = text[max(0, match.start() - 3):match.start()]
                effective = kind
                if kind == "dislike" and prefix.endswith(("不是", "并非")):
                    effective = "like"
                if effective == "like":
                    # “爱吃火锅” -> “喜欢吃火锅”，保留动词后半截。
                    extra = verb[1:] if verb.startswith("爱") else ""
                    pref = f"喜欢{extra}{body}"
                elif effective == "dislike":
                    pref = f"不喜欢{body}"
                else:  # remember：原样保存要记住的事
                    pref = body
                found.append((match.start(), effective, pref))
                # 占位，避免“不喜欢”里的“喜欢”被再次匹配。
                for i in range(match.start(), match.end()):
                    masked[i] = " "

        new: list[str] = []
        for _, kind, pref in sorted(found):
            body = pref
            for head in ("不喜欢", "喜欢"):
                if body.startswith(head):
                    body = body[len(head):]
                    break
            if kind in ("like", "dislike"):
                opposite = ("不喜欢" if kind == "like" else "喜欢") + body
                if opposite in self.preferences:
                    self.preferences.remove(opposite)
            if pref not in self.preferences:
                self.preferences.append(pref)
                new.append(pref)
        if len(self.preferences) > _MAX_PREFERENCES:
            del self.preferences[: len(self.preferences) - _MAX_PREFERENCES]
        return new

    # ------------------------------------------------------------------
    # 情绪
    # ------------------------------------------------------------------
    def detect_emotion(self, text: str) -> str:
        """识别文本情绪，返回 开心/低落/焦虑/疲惫/平静 之一。

        命中明确情绪时同步更新当前情绪状态（``state()["emotion"]``）；
        无情绪词的普通文本返回“平静”，但不覆盖之前的情绪。
        """
        label = self._score_emotion(str(text or ""))
        if text:
            with self._lock:
                if self._update_emotion_locked(str(text), label):
                    self.save()
        return label

    @staticmethod
    def _score_emotion(text: str) -> str:
        if not text.strip():
            return _DEFAULT_EMOTION
        lowered = text.lower()
        scores: dict[str, float] = {label: 0.0 for label in EMOTIONS}
        work = list(lowered)
        for phrase, label, weight in _NEGATED_PHRASES:
            start = 0
            while True:
                idx = "".join(work).find(phrase, start)
                if idx < 0:
                    break
                scores[label] += weight
                for i in range(idx, idx + len(phrase)):
                    work[i] = " "
                start = idx + len(phrase)
        masked = "".join(work)
        length = max(len(masked), 1)
        for label, keywords in _EMOTION_KEYWORDS.items():
            for keyword, weight in keywords:
                start = 0
                while True:
                    idx = masked.find(keyword, start)
                    if idx < 0:
                        break
                    # 越靠后的情绪词越接近说话人当下状态，略加权。
                    scores[label] += weight * (1.0 + 0.2 * idx / length)
                    start = idx + len(keyword)
        best = max(EMOTIONS, key=lambda label: scores[label])
        return best if scores[best] > 0 else _DEFAULT_EMOTION

    def _update_emotion_locked(
        self, text: str, label: Optional[str] = None
    ) -> bool:
        """有明确情绪信号时更新当前情绪；返回是否发生变化。"""
        label = label or self._score_emotion(text)
        explicit = label != _DEFAULT_EMOTION or any(
            word in text.lower() for word in _EXPLICIT_CALM
        )
        if explicit and label != self.emotion:
            self.emotion = label
            return True
        return False

    # ------------------------------------------------------------------
    # 状态
    # ------------------------------------------------------------------
    def state(self) -> dict[str, Any]:
        """当前状态快照，供前端展示陪伴信息。"""
        with self._lock:
            first = _parse_date(self.first_seen) or date.today()
            companion_days = max((date.today() - first).days + 1, 1)
            return {
                "emotion": self.emotion,
                "preferences": list(self.preferences),
                "memory_count": len(self.memories),
                "companion_days": companion_days,
                "first_seen": self.first_seen,
            }

    # 常用别名，方便 app.py 以不同命名调用。
    get_state = state
    add_message = add
    history = recent

    @property
    def messages(self) -> list[dict[str, Any]]:
        return deepcopy(self.memories)

    def __len__(self) -> int:
        return len(self.memories)
