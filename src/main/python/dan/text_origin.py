from __future__ import annotations

import bisect
import re
import unicodedata
from collections.abc import Callable, Iterable, Sequence
from dataclasses import dataclass
from itertools import pairwise
from operator import attrgetter
from typing import Final

COPY: Final = "copy"
ATOM: Final = "atom"

Range = tuple[int, int]
Replacement = str | Sequence[int | str]
_NFC_WINDOW = re.compile(r"[^\x00-˿]+")
_RUN_END = attrgetter("end")


@dataclass(frozen=True, slots=True)
class OriginRun:
    start: int
    end: int
    kind: str
    sources: tuple[Range, ...]


@dataclass(frozen=True, slots=True, repr=False)
class OriginText:
    text: str
    runs: tuple[OriginRun, ...] = ()

    def __post_init__(self) -> None:
        if not isinstance(self.text, str):
            raise TypeError("OriginText.text must be str")
        cursor = 0
        previous: OriginRun | None = None
        for run in self.runs:
            if not cursor <= run.start < run.end <= len(self.text):
                raise ValueError("origin runs must be non-empty, increasing and inside the text")
            if run.kind == COPY:
                if len(run.sources) != 1:
                    raise ValueError("COPY has exactly one source range")
                ((source_start, source_end),) = run.sources
                if source_start < 0 or source_end - source_start != run.end - run.start:
                    raise ValueError("COPY is affine 1:1")
                if (
                    previous is not None
                    and previous.kind == COPY
                    and previous.end == run.start
                    and previous.sources[0][1] == source_start
                ):
                    raise ValueError("adjacent copies must be merged")
            elif run.kind == ATOM:
                if (
                    not run.sources
                    or any(not 0 <= start < end for start, end in run.sources)
                    or any(left[1] >= right[0] for left, right in pairwise(run.sources))
                ):
                    raise ValueError("ATOM has a non-empty, increasing, disjoint union of sources")
            else:
                raise ValueError(f"unknown run kind: {run.kind!r}")
            cursor, previous = run.end, run

    @classmethod
    def plain(cls, text: str) -> OriginText:
        return cls(text)

    @classmethod
    def tracked(cls, text: str, *, offset: int = 0) -> OriginText:
        if isinstance(offset, bool) or not isinstance(offset, int) or offset < 0:
            raise ValueError("offset to nieujemny int")
        if not text:
            return cls(text)
        return cls(text, (OriginRun(0, len(text), COPY, ((offset, offset + len(text)),)),))

    @classmethod
    def join(cls, separator: str, parts: Iterable[OriginText]) -> OriginText:
        builder = _Builder()
        for index, part in enumerate(parts):
            if not isinstance(part, OriginText):
                raise TypeError("join accepts only OriginText")
            if index:
                builder.synthetic(separator)
            builder.extend(part)
        return builder.build()

    def __len__(self) -> int:
        return len(self.text)

    def __repr__(self) -> str:
        return f"OriginText(len={len(self.text)}, runs={self.runs!r})"

    def __add__(self, other: object) -> OriginText:
        if not isinstance(other, OriginText):
            return NotImplemented
        return OriginText.join("", (self, other))

    def __getitem__(self, key: slice) -> OriginText:
        if not isinstance(key, slice):
            raise TypeError("OriginText slices only with [a:b]")
        start, stop, step = key.indices(len(self.text))
        if step != 1:
            raise ValueError("OriginText slice has no step")
        return self._slice(start, stop)

    def origins(self) -> tuple[Range, ...]:
        merged: list[Range] = []
        for start, end in sorted(source for run in self.runs for source in run.sources):
            if merged and start <= merged[-1][1]:
                merged[-1] = (merged[-1][0], max(merged[-1][1], end))
            else:
                merged.append((start, end))
        return tuple(merged)

    def strip(self, chars: str | None = None) -> OriginText:
        start = len(self.text) - len(self.text.lstrip(chars))
        return self._slice(start, len(self.text.rstrip(chars)))

    def lstrip(self, chars: str | None = None) -> OriginText:
        return self._slice(len(self.text) - len(self.text.lstrip(chars)), len(self.text))

    def rstrip(self, chars: str | None = None) -> OriginText:
        return self._slice(0, len(self.text.rstrip(chars)))

    def split(self, separator: str, maxsplit: int = -1) -> list[OriginText]:
        if not isinstance(separator, str):
            raise TypeError("split requires an explicit str separator")
        pieces: list[OriginText] = []
        cursor = 0
        for piece in self.text.split(separator, maxsplit):
            pieces.append(self._slice(cursor, cursor + len(piece)))
            cursor += len(piece) + len(separator)
        return pieces

    def sub(
        self,
        pattern: str | re.Pattern[str],
        repl: str | Callable[[re.Match[str]], Replacement],
        count: int = 0,
    ) -> OriginText:
        return self.sub_regions(pattern, repl, ((0, len(self.text)),), count)

    def sub_regions(
        self,
        pattern: str | re.Pattern[str],
        repl: str | Callable[[re.Match[str]], Replacement],
        regions: tuple[Range, ...],
        count: int = 0,
    ) -> OriginText:
        compiled = re.compile(pattern) if isinstance(pattern, str) else pattern
        replacement = _replacement_callable(repl)
        edits: list[tuple[int, int, str]] = []
        expected: list[str] = []
        cursor = 0
        for lo, hi in _checked_regions(regions, len(self.text)):

            def record(match: re.Match[str], lo: int = lo) -> str:
                pieces = _replacement_pieces(replacement(match))
                self._record(edits, match, pieces, lo)
                return expand_replacement(match, pieces)

            expected.append(self.text[cursor:lo])
            expected.append(compiled.sub(record, self.text[lo:hi], count=count))
            cursor = hi
        expected.append(self.text[cursor:])
        if not edits:
            return self
        result = self._apply_edits(edits)
        if result.text != "".join(expected):
            raise RuntimeError("replacement map diverged from the re.sub result")
        return result

    def nfc(self) -> OriginText:
        text = self.text
        if unicodedata.is_normalized("NFC", text):
            return self
        builder = _Builder()
        copied = 0
        for window in _NFC_WINDOW.finditer(text):
            window_start = max(window.start() - 1, 0)
            if unicodedata.is_normalized("NFC", text[window_start : window.end()]):
                continue
            for start, end, piece in _nfc_changes(text, window_start, window.end()):
                builder.extend(self._slice(copied, start))
                builder.atom(piece, self._slice(start, end).origins())
                copied = end
        builder.extend(self._slice(copied, len(text)))
        result = builder.build()
        normalized = unicodedata.normalize("NFC", text)
        if result.text == normalized:
            return result
        fallback = _Builder()
        fallback.atom(normalized, self.origins())
        return fallback.build()

    def _slice(self, start: int, stop: int) -> OriginText:
        if start >= stop:
            return _EMPTY
        if start == 0 and stop == len(self.text):
            return self
        runs: list[OriginRun] = []
        index = bisect.bisect_right(self.runs, start, key=_RUN_END)
        while index < len(self.runs) and self.runs[index].start < stop:
            run = self.runs[index]
            index += 1
            low, high = max(run.start, start), min(run.end, stop)
            if run.kind == COPY:
                source = run.sources[0][0] + low - run.start
                sources = ((source, source + high - low),)
                runs.append(OriginRun(low - start, high - start, COPY, sources))
            elif run.start >= start:
                runs.append(OriginRun(low - start, high - start, ATOM, run.sources))
        return OriginText(self.text[start:stop], tuple(runs))

    def _record(
        self,
        edits: list[tuple[int, int, str]],
        match: re.Match[str],
        pieces: tuple[int | str, ...],
        lo: int,
    ) -> None:
        cursor = match.start()
        literal: list[str] = []
        for piece in pieces:
            if isinstance(piece, str):
                literal.append(piece)
                continue
            start, end = match.span(piece)
            if start < 0:
                continue
            if start < cursor or end > match.end():
                raise ValueError("kept groups must be increasing, disjoint and inside the match")
            self._edit(edits, lo + cursor, lo + start, "".join(literal))
            literal.clear()
            cursor = end
        self._edit(edits, lo + cursor, lo + match.end(), "".join(literal))

    def _edit(self, edits: list[tuple[int, int, str]], start: int, end: int, literal: str) -> None:
        if literal != self.text[start:end]:
            edits.append((start, end, literal))

    def _apply_edits(self, edits: list[tuple[int, int, str]]) -> OriginText:
        closures = iter(self._closures(edits))
        closure = next(closures, None)
        replacements: list[tuple[int, int, str, tuple[Range, ...]]] = []
        index = 0
        while index < len(edits):
            start, end, literal = edits[index]
            if closure is None or not _inside(edits[index], *closure):
                replacements.append((start, end, literal, self._slice(start, end).origins()))
                index += 1
                continue
            closure_start, closure_end = closure
            parts: list[str] = []
            cursor = closure_start
            while index < len(edits) and _inside(edits[index], closure_start, closure_end):
                start, end, literal = edits[index]
                parts += (self.text[cursor:start], literal)
                cursor = end
                index += 1
            parts.append(self.text[cursor:closure_end])
            sources = self._slice(closure_start, closure_end).origins()
            replacements.append((closure_start, closure_end, "".join(parts), sources))
            closure = next(closures, None)
        builder = _Builder()
        cursor = 0
        for start, end, literal, sources in replacements:
            builder.extend(self._slice(cursor, start))
            builder.atom(literal, sources)
            cursor = end
        builder.extend(self._slice(cursor, len(self.text)))
        return builder.build()

    def _closures(self, edits: list[tuple[int, int, str]]) -> list[Range]:
        intervals: list[Range] = []
        for start, end, _literal in edits:
            index = bisect.bisect_right(self.runs, start, key=_RUN_END)
            while index < len(self.runs) and self.runs[index].start < end:
                run = self.runs[index]
                index += 1
                if run.kind == ATOM and not (start <= run.start and run.end <= end):
                    intervals += ((run.start, run.end), (start, end))
        merged: list[Range] = []
        for start, end in sorted(intervals):
            if merged and start < merged[-1][1]:
                merged[-1] = (merged[-1][0], max(merged[-1][1], end))
            else:
                merged.append((start, end))
        return merged


_EMPTY: Final = OriginText("")


def _replacement_callable(
    repl: str | Callable[[re.Match[str]], Replacement],
) -> Callable[[re.Match[str]], Replacement]:
    if not isinstance(repl, str):
        return repl
    if "\\" in repl:
        raise ValueError("template with a backreference: pass a callable with group numbers")
    return lambda match: repl


def _checked_regions(regions: tuple[Range, ...], length: int) -> tuple[Range, ...]:
    bounds = tuple(regions)
    cursor = 0
    for lo, hi in bounds:
        if (
            any(isinstance(value, bool) or not isinstance(value, int) for value in (lo, hi))
            or not cursor <= lo <= hi <= length
        ):
            raise ValueError(
                "regions are increasing, disjoint [lo, hi) ranges of the parent string"
            )
        cursor = hi
    return bounds


def _inside(edit: tuple[int, int, str], start: int, end: int) -> bool:
    edit_start, edit_end, _literal = edit
    if edit_start == edit_end:
        return start < edit_start < end
    return start <= edit_start and edit_end <= end


def expand_replacement(match: re.Match[str], replacement: Replacement) -> str:
    if isinstance(replacement, str):
        return replacement
    return "".join(
        piece if isinstance(piece, str) else match.group(piece) or ""
        for piece in _replacement_pieces(replacement)
    )


def _replacement_pieces(replacement: Replacement) -> tuple[int | str, ...]:
    if isinstance(replacement, str):
        return (replacement,)
    pieces = tuple(replacement)
    for piece in pieces:
        if isinstance(piece, bool) or not isinstance(piece, (int, str)):
            raise TypeError("a replacement piece is a group number (int) or new text (str)")
    return pieces


def _nfc_changes(text: str, start: int, end: int) -> list[tuple[int, int, str]]:
    boundaries = [
        index
        for index in range(start + 1, end)
        if unicodedata.combining(text[index]) == 0
        and unicodedata.combining(unicodedata.normalize("NFD", text[index])[0]) == 0
    ]
    boundaries.append(end)
    segments: list[tuple[int, int, str]] = []
    segment_start, segment_end = start, boundaries[0]
    piece = unicodedata.normalize("NFC", text[segment_start:segment_end])
    for boundary in boundaries[1:]:
        following = unicodedata.normalize("NFC", text[segment_end:boundary])
        joined = unicodedata.normalize("NFC", text[segment_start:boundary])
        if joined == piece + following:
            segments.append((segment_start, segment_end, piece))
            segment_start, piece = segment_end, following
        else:
            piece = joined
        segment_end = boundary
    segments.append((segment_start, segment_end, piece))
    return [segment for segment in segments if segment[2] != text[segment[0] : segment[1]]]


class _Builder:
    __slots__ = ("_length", "_parts", "_runs")

    def __init__(self) -> None:
        self._parts: list[str] = []
        self._runs: list[OriginRun] = []
        self._length = 0

    def extend(self, value: OriginText) -> None:
        shift = self._length
        for run in value.runs:
            self._push(OriginRun(run.start + shift, run.end + shift, run.kind, run.sources))
        self.synthetic(value.text)

    def synthetic(self, text: str) -> None:
        if text:
            self._parts.append(text)
            self._length += len(text)

    def atom(self, text: str, sources: tuple[Range, ...]) -> None:
        if text and sources:
            self._push(OriginRun(self._length, self._length + len(text), ATOM, sources))
        self.synthetic(text)

    def _push(self, run: OriginRun) -> None:
        last = self._runs[-1] if self._runs else None
        if (
            last is not None
            and run.kind == COPY
            and last.kind == COPY
            and last.end == run.start
            and last.sources[0][1] == run.sources[0][0]
        ):
            self._runs[-1] = OriginRun(
                last.start, run.end, COPY, ((last.sources[0][0], run.sources[0][1]),)
            )
        else:
            self._runs.append(run)

    def build(self) -> OriginText:
        return OriginText("".join(self._parts), tuple(self._runs))
