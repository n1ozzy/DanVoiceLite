"""Prepare synthesis text without rewriting a displayed or queued message."""

from __future__ import annotations

import hashlib
import json
import re
from collections.abc import Mapping
from functools import lru_cache

from dan.brain.speech_artifacts import strip_spoken_artifacts
from dan.text_origin import OriginText
from dan.voice.pl_norm import normalize_pl
from dan.voice.text_spans import protected_spans, rewrite_unprotected

_PL_ENDING = (
    r"(?:owaniu|owania|owanie|owała|owali|owany|owana|owane|ować|ował"
    r"|ami|ach|owi|zie|ów|om|em|ie|u|a|y|e|i|ę|ą)?"
)
_DOTTED_NUMBER = re.compile(r"(?:[a-zA-Z]+)?\d+(?:\.\d+)+")


_BRACKETED = re.compile(r"\[[^\]]+\]")
_BRACED = re.compile(r"\{[^{}\n]*\}")
_PROSE_DASH = re.compile(r"(?<!\S)(?:-{2,}|[–—]+)(?!\S)")


def strip_markup_for_speech(text: str) -> str:
    # Preview and direct requests can bypass the assistant's stream sanitizer.
    text = strip_spoken_artifacts(OriginText.plain(text)).text
    text = _BRACKETED.sub("", text)
    text = _BRACED.sub("", text)
    # Standalone prose dashes are pauses, not words or command-line options.
    text = _PROSE_DASH.sub(
        lambda match: "," if text[:match.start()].strip() and text[match.end():].strip() else " ",
        text,
    )
    text = re.sub(r"\s+,", ",", text)
    text = re.sub(r"([.!?;:,])\s*,", r"\1", text)
    return re.sub(r"\s+", " ", text).strip()


def dictionary_hash(entries: Mapping[str, str]) -> str:
    data = json.dumps(dict(entries), ensure_ascii=False, sort_keys=True, separators=(",", ":"))
    return hashlib.sha256(data.encode()).hexdigest()


@lru_cache(maxsize=32)
def _terms(keys: tuple[str, ...]) -> re.Pattern[str]:
    parts = []
    for key in sorted(keys, key=len, reverse=True):
        ending = _PL_ENDING if len(key) >= 4 and key.isalpha() else ""
        parts.append(rf"{re.escape(key)}(?={ending}(?!\w))")
    return re.compile(r"(?<!\w)(?:" + "|".join(parts) + ")", re.IGNORECASE)


def polish_text(text: str, entries: Mapping[str, str]) -> tuple[str, dict[str, str]]:
    """Return spoken text and just the dictionary entries needed to reproduce it."""
    # The span detector also protects dotted file names. Dates and version numbers
    # are not file names; let the number reader see them, but not paths or URLs.
    spans, _ = protected_spans(text)
    protected = [(a, b) for a, b in spans if not _DOTTED_NUMBER.fullmatch(text[a:b])]
    replacements = {key.lower(): value for key, value in entries.items() if key}
    pattern = _terms(tuple(replacements)) if replacements else None
    used: dict[str, str] = {}

    def pronunciation(match: re.Match[str]) -> str:
        key = match[0].lower()
        if key not in replacements:
            return match[0]
        used[key] = replacements[key]
        return used[key]

    def spoken(part: str) -> str:
        words = normalize_pl(part) if any(c.isdigit() for c in part) else part
        return pattern.sub(pronunciation, words) if pattern else words

    return rewrite_unprotected(text, spoken, protected), used
