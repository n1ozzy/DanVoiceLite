from __future__ import annotations

import re
from collections.abc import Callable

_TECHNICAL = re.compile(
    r"(?P<ticks>`{1,3})[\s\S]*?(?:(?P=ticks)|$)|~~~[\s\S]*?(?:~~~|$)"
    r"|(?:[a-z][a-z0-9+.-]*://|www\.)[^\s<>\"„”]+"
    r"|[\w.+-]+@[\w.-]+\.[a-z]{2,}"
    r"|(?<!\w)(?:[A-Z]:[\\/]|~?/|\.{1,2}/)[^\s<>\"„”]+"
    r"|\b[\w.-]+(?:/[^\s<>\"„”]+)+"
    r"|\b\w+(?:\.\w+)+\b",
    re.IGNORECASE,
)
_QUOTE_PAIRS = {"„": "”", "“": "”", "«": "»", '"': '"', "‘": "’", "'": "'"}
_VERBATIM = "verbatim"


def protected_spans(
    text: str, *, quotes: bool = False, quote_context: str | None = None
) -> tuple[list[tuple[int, int]], str | None]:
    if quotes and quote_context == _VERBATIM:
        return [(0, len(text))], _VERBATIM
    technical_matches = list(_TECHNICAL.finditer(text))
    spans = [(match.start(), match.end()) for match in technical_matches]
    if not quotes:
        return spans, None
    closing = quote_context or ""
    start = 0 if closing else None
    technical = iter(spans)
    current = next(technical, None)
    quoted: list[tuple[int, int]] = []
    for index, char in enumerate(text):
        while current is not None and index >= current[1]:
            current = next(technical, None)
        if current is not None and current[0] <= index < current[1]:
            continue
        if closing:
            if char == closing[-1]:
                closing = closing[:-1]
                if not closing:
                    quoted.append((start or 0, index + 1))
                    start = None
            elif char in _QUOTE_PAIRS and char != "'":
                closing += _QUOTE_PAIRS[char]
        elif char in _QUOTE_PAIRS:
            if char == "'" and index and text[index - 1].isalnum():
                continue
            closing, start = _QUOTE_PAIRS[char], index
    if closing:
        quoted.append((start or 0, len(text)))
    quoted.extend((m.start(), m.end()) for m in re.finditer(r"(?m)^\s*>[^\n]*", text))
    if any(
        (ticks := match["ticks"]) and not match[0][len(ticks):].endswith(ticks)
        for match in technical_matches
    ):
        closing = _VERBATIM
    return sorted(spans + quoted), closing or None


def rewrite_unprotected(
    text: str, transform: Callable[[str], str], spans: list[tuple[int, int]]
) -> str:
    if not isinstance(text, str):
        raise TypeError("rewrite_unprotected przyjmuje str; OriginText: sub_regions na rodzicu")
    parts: list[str] = []
    cursor = 0
    for start, end in unprotected_regions(spans, len(text)):
        parts += (text[cursor:start], transform(text[start:end]))
        cursor = end
    return "".join(parts)


def unprotected_regions(spans: list[tuple[int, int]], length: int) -> tuple[tuple[int, int], ...]:
    regions: list[tuple[int, int]] = []
    cursor = 0
    for start, end in spans:
        if end <= cursor:
            continue
        if start > cursor:
            regions.append((cursor, start))
        cursor = end
    regions.append((cursor, length))
    return tuple(regions)


class SpeechQuoteContext:
    def __init__(self) -> None:
        self.closing: str | None = None

    def take(self, text: str) -> str | None:
        if self.closing == _VERBATIM or re.search(r"(?m)^\s*(?:>|```|~~~)", text):
            self.closing = _VERBATIM
            return _VERBATIM
        initial = self.closing
        _, self.closing = protected_spans(text, quotes=True, quote_context=initial)
        return initial
