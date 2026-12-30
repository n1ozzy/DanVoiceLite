"""Remove written artifacts from speech without changing the displayed answer."""

from __future__ import annotations

import re

from dan.text_origin import OriginText

_OPENERS = re.compile(
    r"(?P<log>^[ \t]*(?:\d{4}-\d\d-\d\d(?=[ T])|Traceback(?=[ \t])"
    r"|(?:\[(?:TRACE|DEBUG|INFO|WARN(?:ING)?|ERROR|CRITICAL|FATAL)\]"
    r"|(?:TRACE|DEBUG|INFO|WARN(?:ING)?|ERROR|CRITICAL|FATAL)(?=[: ]))))"
    r"|(?P<code>`+|~{3,})|(?P<link>!?\[)"
    r"|(?P<url><?(?:\b(?:https?|ftp|file)://|\b(?:www\.|mailto:))[^\s<>\[\]]*)"
    r"|(?P<domain>\b(?:[a-z0-9._%+-]+@)?(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\.)+"
    r"(?:com|org|net|edu|gov|pl|eu|io|dev|cloud|ovh|biz|co|uk|de|fr|app|invalid)(?![\w-]|\.[a-z0-9])[/?#]?[^\s<>\[\]]*)",
    re.IGNORECASE | re.MULTILINE,
)
_LOG_TIMESTAMP = re.compile(r"[ \t]*\d{4}-\d\d-\d\d[T ]\d\d:\d\d")
_TRACEBACK_HEADER = re.compile(r"[ \t]*Traceback \(most recent call last\):[ \t]*$")
_EXCEPTION_LINE = re.compile(
    r"(?:\w+\.)*(?:\w*Error|\w*Exception|KeyboardInterrupt|SystemExit)(?::.*)?$",
)
_DATE_PREFIX = re.compile(r"[ \t]*\d{4}-\d\d-\d\d")
_EMPHASIS = re.compile(r"(?<!\w)[*_]{1,3}|[*_]{1,3}(?!\w)|(?m:^[ \t]*#{1,6}[ \t]+)")


def _group_end(
    text: str, start: int, opening: str, closing: str, *, multiline: bool = True,
) -> int | None:
    depth = 1
    escaped = False
    for index in range(start, len(text)):
        char = text[index]
        if not multiline and char == "\n":
            break
        if escaped:
            escaped = False
        elif char == "\\":
            escaped = True
        elif char == opening:
            depth += 1
        elif char == closing:
            depth -= 1
            if not depth:
                return index + 1
    return None


class SpeechArtifactFilter:
    """Keep potentially unfinished written tokens out of the sentence chunker."""

    def __init__(self) -> None:
        self._pending = OriginText.plain("")
        self._at_line_start = True
        self._traceback = False

    def held_floor(self) -> int | None:
        origins = self._pending.origins()
        return origins[0][0] if origins else None

    def feed(self, delta: OriginText, *, final: bool = False) -> OriginText:
        source = self._pending + delta
        text = source.text
        # A partial token could become an address, a fence or a log prefix on the next delta.
        limit = len(text) if final else re.search(r"\S*$", text).start()
        cursor = 0
        parts: list[OriginText] = []
        while cursor < limit:
            if self._traceback:
                line_end = text.find("\n", cursor)
                if line_end < 0 and not final:
                    break
                line_end = line_end if line_end >= 0 else len(text)
                line = text[cursor:line_end]
                exception = bool(_EXCEPTION_LINE.fullmatch(line))
                if line.startswith((" ", "\t")) or exception:
                    self._traceback = not exception
                    cursor = min(line_end + 1, len(text))
                    continue
                self._traceback = False
            match = _OPENERS.search(text, cursor, len(text))
            if not match or match.start() >= limit:
                parts.append(source[cursor:limit])
                cursor = limit
                break
            start, end = match.span()
            parts.append(source[cursor:start])
            cursor = start
            kind = match.lastgroup
            if kind == "log":
                if start == 0 and not self._at_line_start:
                    parts.append(source[start:end])
                else:
                    line_end = text.find("\n", end)
                    if line_end < 0 and not final:
                        break
                    end = line_end if line_end >= 0 else len(text)
                    line = text[start:end]
                    if _TRACEBACK_HEADER.fullmatch(line):
                        self._traceback = True
                        parts.append(source[end:end + 1])
                        cursor = min(end + 1, len(text))
                        continue
                    if (_DATE_PREFIX.match(line) and not _LOG_TIMESTAMP.match(line)) or (
                        line.lstrip().startswith("Traceback")
                    ):
                        parts.append(source[start:end])
            elif kind == "code":
                marker = match.group()
                edge = re.escape(marker[0])
                close = re.compile(rf"(?<!{edge}){re.escape(marker)}(?!{edge})")
                closing = close.search(text, end)
                if closing is None and not final:
                    break
                end = closing.end() if closing else len(text)
                parts.append(OriginText.plain(" "))
            elif kind == "link":
                group_end = _group_end(text, end, "[", "]", multiline=False)
                label_end = group_end - 1 if group_end is not None else -1
                newline = text.find("\n", end)
                if label_end < 0:
                    if newline < 0 and not final:
                        break
                    parts.append(source[start:end])
                elif label_end + 1 == len(text) and not final:
                    break
                elif text[label_end + 1 : label_end + 2] == "(":
                    target_end = _group_end(text, label_end + 2, "(", ")")
                    if target_end is None and not final:
                        break
                    label = source[end:label_end]
                    parts.append(strip_spoken_artifacts(label))
                    end = target_end or len(text)
                else:
                    parts.append(source[start:end])
            else:
                if end == len(text) and not final:
                    break
                if match.group().startswith("<") and text[end:end + 1] == ">":
                    end += 1
                else:
                    end = start + len(text[start:end].rstrip(".!?,;:)>"))
                parts.append(OriginText.plain(" "))
            cursor = end
        if cursor:
            consumed = text[:cursor]
            if "\n" in consumed:
                self._at_line_start = not consumed.rsplit("\n", 1)[-1].strip(" \t\r")
            elif consumed.strip(" \t\r"):
                self._at_line_start = False
        self._pending = source[cursor:]
        return OriginText.join("", parts)

    def flush(self) -> OriginText:
        result = self.feed(OriginText.plain(""), final=True)
        self._at_line_start = True
        self._traceback = False
        return result


def strip_spoken_artifacts(text: OriginText) -> OriginText:
    filtered = SpeechArtifactFilter().feed(text, final=True)
    return (
        filtered.sub(_EMPHASIS, "")
        .sub(r"([.!?;:,])[ \t]+[.,;:](?:[ \t]*[.,;:])*", lambda _match: (1,))
        .sub(r"[ \t]+([,.!?;:])", lambda _match: (1,))
        .sub(r"[ \t]{2,}", " ")
    )
