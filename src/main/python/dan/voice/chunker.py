from __future__ import annotations

import re
from typing import Any

from dan.brain.speech_artifacts import SpeechArtifactFilter
from dan.text_origin import OriginText

TOOL_CALL_OPEN = "<dan_tool_call>"
TOOL_CALL_CLOSE = "</dan_tool_call>"
TOOL_CALL_OPEN_WITH_ATTRIBUTES = "<dan_tool_call "
_TOOL_CALL_TAGS = (
    (TOOL_CALL_OPEN, TOOL_CALL_CLOSE),
    (TOOL_CALL_OPEN_WITH_ATTRIBUTES, TOOL_CALL_CLOSE),
)
SENTENCE_TERMINATORS = (".", "!", "?", "…")
_CLOSERS = "\"'”’»)]"
_QUOTE_OPENERS = {'"': '"', "'": "'", "”": "„“", "’": "‘‚", "»": "«"}
_LEADING_OBJECT = re.compile(r"^(?:na|po|przy|przez)\s+(?:\w+\s+){0,4}$", re.I)

ABBREVIATIONS = (
    "np.",
    "tzn.",
    "itd.",
    "itp.",
    "m.in.",
    "ok.",
    "tzw.",
    "ww.",
    "tj.",
    "dr.",
    "mgr.",
    "inż.",
    "mr.",
    "mrs.",
    "e.g.",
    "i.e.",
    "etc.",
)


def sentence_ending(text: str) -> str:
    """Return a thought boundary, not the dot inside an abbreviation."""
    end = text.rstrip().rstrip(_CLOSERS)
    if not end.endswith(SENTENCE_TERMINATORS):
        return ""
    if end.endswith("..."):
        return "..."
    if end.rstrip("!").endswith("?"):
        return "?"
    lowered = end.lower()
    for abbr in ABBREVIATIONS:
        start = len(lowered) - len(abbr)
        if lowered.endswith(abbr) and (start == 0 or not lowered[start - 1].isalpha()):
            return ""
    return end[-1]


class SentenceChunker:
    def __init__(self, *, min_chars: int, mapped: bool = False) -> None:
        self._min_chars = int(min_chars)
        self._mapped = mapped
        self._artifacts = SpeechArtifactFilter()
        self._buffer = OriginText.plain("")
        self._pending = OriginText.plain("")

    def feed(self, delta: str | OriginText) -> list[Any]:
        if isinstance(delta, OriginText) != self._mapped:
            raise TypeError("SentenceChunker: mapped przyjmuje OriginText, legacy str")
        if not isinstance(delta, (str, OriginText)) or not delta:
            return []
        self._buffer += self._artifacts.feed(delta if self._mapped else OriginText.plain(delta))
        return self._out(self._drain())

    def flush(self, *, finish_artifacts: bool = True) -> list[Any]:
        if finish_artifacts:
            self._buffer += self._artifacts.flush()
        chunks = self._drain(final=True)
        tail = self._buffer
        self._buffer = OriginText.plain("")
        if not self._suspicious(tail.text):
            remainder = OriginText.join(" ", (self._pending, tail.strip())).strip()
            self._pending = OriginText.plain("")
            if remainder:
                chunks.append(remainder)
        else:
            pending = self._pending.strip()
            self._pending = OriginText.plain("")
            if pending:
                chunks.append(pending)
        return self._out(chunks)

    def held_floor(self) -> int | None:
        floors = [held.origins()[0][0] for held in (self._pending, self._buffer) if held.origins()]
        if (held := self._artifacts.held_floor()) is not None:
            floors.append(held)
        return min(floors, default=None)

    def _out(self, chunks: list[OriginText]) -> list[Any]:
        return chunks if self._mapped else [chunk.text for chunk in chunks]

    def _drain(self, *, final: bool = False) -> list[OriginText]:
        chunks: list[OriginText] = []
        while True:
            self._strip_complete_tool_calls()
            emitted, remainder = self._next_sentence(self._buffer)
            if emitted is None:
                break
            self._buffer = remainder
            candidate = (
                OriginText.join(" ", (self._pending, emitted)).strip() if self._pending else emitted
            )
            if len(candidate) < self._min_chars:
                self._pending = candidate
                continue
            self._pending = OriginText.plain("")
            chunks.append(candidate)
        return chunks

    def _strip_complete_tool_calls(self) -> None:
        while True:
            buffer = self._buffer.text
            starts = [
                (start, opening, closing)
                for opening, closing in _TOOL_CALL_TAGS
                if (start := buffer.find(opening)) >= 0
            ]
            if not starts:
                return
            start, opening, closing = min(starts, key=lambda item: item[0])
            end = buffer.find(closing, start + len(opening))
            if end < 0:
                return
            self._buffer = OriginText.join(
                " ", (self._buffer[:start], self._buffer[end + len(closing) :])
            )

    def _next_sentence(self, value: OriginText) -> tuple[OriginText | None, OriginText]:
        value = value.lstrip()
        text = value.text
        limit = self._suspicion_index(text)
        index = 0
        while index < limit:
            char = text[index]
            if char == "{":
                # Keep directives intact for validation, including malformed multiline tags.
                end = text.find("}", index + 1)
                if end < 0 or end >= limit:
                    return None, value
                index = end + 1
                continue
            if char == "\n":
                sentence = value[:index].strip()
                return sentence, value[index + 1 :]
            if char in SENTENCE_TERMINATORS:
                end = index + 1
                while end < limit and text[end] in SENTENCE_TERMINATORS:
                    end += 1
                punctuation_end = end
                while end < limit and text[end] in _CLOSERS:
                    end += 1
                if end < len(text) and text[end].isspace() and sentence_ending(text[:end]):
                    # In 'He heard “Really?” twice.' the question is only an
                    # object. Wait for the next word even across stream deltas.
                    if (text[punctuation_end - 1] in "?!"
                            and (openers := _QUOTE_OPENERS.get(text[punctuation_end]))
                            and any(q in text[:index] for q in openers)):
                        following = text[end:].lstrip(" \t")
                        if not following:
                            return None, value
                        # The subject after a fronted object may be a proper
                        # name. Preserve explicit line breaks between speakers.
                        opening = max(text.rfind(q, 0, index) for q in openers)
                        if following[0].islower() or (
                            following[0].isupper() and _LEADING_OBJECT.fullmatch(text[:opening])
                        ):
                            index = end
                            continue
                    return value[:end].strip(), value[end:].lstrip()
                index = end
                continue
            index += 1
        return None, value

    def _suspicion_index(self, text: str) -> int:

        suspicion = len(text)
        for opening, _closing in _TOOL_CALL_TAGS:
            start = text.find(opening)
            if start >= 0:
                suspicion = min(suspicion, start)
                continue
            max_prefix = min(len(opening) - 1, len(text))
            for length in range(max_prefix, 0, -1):
                if text.endswith(opening[:length]):
                    suspicion = min(suspicion, len(text) - length)
                    break
        return suspicion

    def _suspicious(self, text: str) -> bool:
        return self._suspicion_index(text) < len(text)
