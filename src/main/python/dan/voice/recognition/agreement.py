from __future__ import annotations

import json
from collections.abc import Iterable
from typing import Any

_LATIN_MAX = "ɏ"
_PUNCT = ".,!?…;:\"'()[]«»„”"

def norm_word(w: str) -> str:
    return w.lower().strip(_PUNCT)

def is_latin(w: str) -> bool:
    return all((not ch.isalpha()) or ch <= _LATIN_MAX for ch in w)

def has_alnum(w: str) -> bool:
    return any(ch.isalnum() for ch in w)

class Agreement:

    DUP_S = 0.12

    def __init__(self, eps: float = 0.02):
        self.eps = eps
        self.committed: list[tuple[str, float, float]] = []
        self.prev: list[tuple[str, float, float]] = []

    @property
    def last_end(self) -> float:
        return self.committed[-1][2] if self.committed else -1.0

    def _after_committed(self, words):
        cut = self.last_end - self.eps
        out = [w for w in words if w[1] >= cut]
        if (
            out
            and self.committed
            and norm_word(out[0][0]) == norm_word(self.committed[-1][0])
            and out[0][1] < self.last_end + self.DUP_S
        ):
            out = out[1:]
        return out

    def update(self, words) -> list[tuple[str, float, float]]:
        words = [tuple(w) for w in words if has_alnum(w[0])]
        cand = self._after_committed(words)
        prevc = self._after_committed(self.prev)
        n = 0
        for a, b in zip(prevc, cand, strict=False):
            if norm_word(a[0]) != norm_word(b[0]) or not is_latin(b[0]):
                break
            n += 1
        new = cand[:n]
        self.committed.extend(new)
        self.prev = words
        return new

    def draft(self, words) -> list[str]:
        words = [tuple(w) for w in words if has_alnum(w[0]) and is_latin(w[0])]
        return [w for w, _s, _e in self._after_committed(words)]

    def reset(self) -> None:
        self.committed, self.prev = [], []

def final_words(committed, window_words, base: float, eps: float = 0.05):
    prefix = [tuple(w) for w in committed if w[2] <= base + eps]
    if not prefix:
        return [tuple(w) for w in window_words]
    last_word, _start, last_end = prefix[-1]
    tail = [tuple(w) for w in window_words if w[1] >= last_end - eps]
    if (
        tail
        and norm_word(tail[0][0]) == norm_word(last_word)
        and tail[0][1] < last_end + Agreement.DUP_S
    ):
        tail = tail[1:]
    return prefix + tail

def words_after_prime(
    tokens: Iterable[Any], *, cut: float | None, base: float, offset: float
) -> list[tuple[str, float, float]]:
    words: list[list[Any]] = []
    for tok in tokens:
        text = tok.text.replace("▁", " ")
        if text.startswith(" ") or not words:
            words.append([text.strip(), tok.start, tok.end, tok.start])
        else:
            words[-1][0] += text.strip()
            words[-1][2] = tok.end
        if any(ch.isalnum() for ch in text):
            words[-1][3] = tok.end
    kept = []
    for word, start, end, speech_end in words:
        if not word or (cut is not None and speech_end <= cut):
            continue
        first = round(base + max(start - offset, 0.0), 3)
        kept.append((word, first, round(base + end - offset, 3)))
    return kept

def event(ev: str, **fields) -> str:
    return json.dumps({"ev": ev, **fields}, ensure_ascii=False) + "\n"

def parse_event(line: str):
    line = str(line).strip()
    if not line.startswith("{"):
        return None
    try:
        d = json.loads(line)
    except ValueError:
        return None
    return d if isinstance(d, dict) and "ev" in d else None
