"""Small adapters for DAN's unmodified Python modules and the Android engines."""
from pathlib import Path
from types import SimpleNamespace
import tomllib
import json
from dan.text_origin import OriginText
from dan.voice.chunker import SENTENCE_TERMINATORS
from dan.voice.portable import (plain_rows, is_degenerate_phrase, finish_chunk_pcm, pcm16, level_pcm,
                                CLAUSE_MIN_CHARS, PHRASE_LIMIT, PHRASE_READY,
                                RENDER_CACHE_ENTRIES, RENDER_CACHE_BYTES, SILENT_CHUNK_RETRIES)

from dan.voice.recognition.agreement import Agreement, final_words, words_after_prime, has_alnum, is_latin, norm_word
from dan.voice.render_text import polish_text, strip_markup_for_speech
from dan.voice.omnivoice_quality import pcm16_has_content

dictionary = tomllib.loads((Path(__file__).parent / "config/voice/pronunciations.toml").read_text())


def configure(settings):
    global voice
    voice = SimpleNamespace(tts_engine="omnivoice", **json.loads(settings))


def spoken(text):
    plain = strip_markup_for_speech(text)
    return polish_text(plain, dictionary)[0] if voice.omnivoice_pronunciations else plain


def _bounded_rows(text):
    # DAN groups complete phrases. Bound a single unpunctuated run as well
    # so a pasted paragraph cannot grow the native graph without limit.
    limit = PHRASE_LIMIT
    source = OriginText.tracked(text.replace("\0", " "))
    rows = plain_rows(source, voice)
    # Unlike a live desktop stream, a pasted notice already has its second
    # sentence. Give the worker a full opening phrase to play while it renders
    # the next one. Preserve paragraphs and the original question boundaries.
    if (len(rows) > 1 and len(rows[0]) < PHRASE_READY and "\n" not in text
            and not any(c in row.text for row in rows[:2] for c in "?!")):
        opening = len(rows[0]) + 1 + len(rows[1])
        # Borrow a complete sentence from a longer tail if possible.
        if opening <= 2 * PHRASE_READY and (opening <= PHRASE_READY or len(rows) > 2
                                            or len(rows[0]) < len(rows[1])):
            if len(rows) == 2 and opening > PHRASE_READY:
                rows[1:] = plain_rows(rows[1], voice)
            rows[:2] = [OriginText.join(" ", rows[:2])]
    for row in rows:
        while len(row) > limit:
            cut = row.text.rfind(" ", CLAUSE_MIN_CHARS, limit + 1)
            if cut < 0:
                cut = limit
            yield row[:cut].rstrip()
            row = row[cut:].lstrip()
        yield row


def _spoken_offsets(source, speech):
    # Project expansions such as 15 -> piętnaście back to the original digits.
    if source == speech:
        return []
    import re
    from difflib import SequenceMatcher

    def span(x, y, size):
        return (x + (y - x) * i / size for i in range(1, size + 1))

    plain = re.sub(r"\s+", " ", source)
    positions = [0.]
    for op, a, b, x, y in SequenceMatcher(None, plain, speech, autojunk=False).get_opcodes():
        # Keep suffixes such as s -> sekund on the unit itself.
        if op == "insert" and a and plain[a - 1].isalpha() and speech[x].isalpha():
            while a and plain[a - 1].isalpha():
                a -= 1
            x = positions[a]
            del positions[a + 1:]
        positions.extend(span(x, y, b - a))
    positions[-1] = len(speech)
    if len(plain) == len(source):
        return positions
    # A run of original whitespace consumes just one spoken space.
    expanded = [0.]
    for part, x, y in zip(re.findall(r"\s+|\S", source), positions, positions[1:]):
        expanded.extend(span(x, y, len(part)))
    return expanded


def plan(text):
    # Source positions are Unicode code points, as in the original DAN player.
    rows = []

    def append(row):
        speech = spoken(row.text)
        # A few dozen numbers can expand into thousands of spoken characters.
        # Split the source so each clip keeps its own original text positions.
        if len(speech) > PHRASE_LIMIT:
            cut = row.text.rfind(" ", 1, len(row) // 2 + 1)
            if cut < 0:
                cut = row.text.find(" ")
            if cut > 0:
                append(row[:cut].rstrip())
                append(row[cut:].lstrip())
                return
        spans = row.origins()
        if has_alnum(speech) and spans:
            start = spans[0][0]
            source = text[start:spans[-1][1]]
            rows.append((speech, start, len(source), _spoken_offsets(source, speech)))

    for row in _bounded_rows(text):
        append(row)
    return rows


def finish(pcm, postprocess=True, volume=100):
    samples = finish_chunk_pcm(bytes(pcm), 24000) if postprocess else pcm16(bytes(pcm))
    if not pcm16_has_content(samples, 24000):
        return b""
    return level_pcm(samples, 24000, volume / 100).tobytes()


class Recognition:
    def __init__(self):
        self.agreement = Agreement()
        self.base = 0
        self.through = 0
        self.preview = ""
        self.pace_ms = 60

    def start_sample(self, total, final):
        # A full final pass can still correct the entire utterance.
        if final:
            return 0
        now = total / 16000
        last, self.through = self.through, now
        words = self.agreement.prev
        if now - self.base > 6 and words:
            # Prefer a confirmed sentence boundary or a pause. TDT supplies
            # start times. A token timestamp is not an acoustic word boundary.
            confirmed = min(now - 1, self.agreement.last_end)
            for i in range(len(words) - 1, 0, -1):
                left, right = words[i - 1], words[i]
                if not self.base + 2 < right[1] < confirmed:
                    continue
                if right[1] - left[2] >= .56 or left[0].endswith(SENTENCE_TERMINATORS):
                    self.base = right[1]
                    break
            else:
                if now - self.base > 12:
                    # A slow CPU may have skipped several partials. Revisit
                    # the unfinished end of the last pass, even across a pause.
                    latest = min(now - 3, last - 1)
                    self.base = next((w[1] for w in reversed(words)
                                      if now - 6 <= w[1] <= latest), min(now - 6, latest))
        self.base = max(self.base, now - 15)
        # Decode one extra second of the speaker's own context. Keep the
        # transcript before the boundary when joining the overlapping audio.
        return max(0, min(total, int((self.base - 1) * 16000)))

    @staticmethod
    def _join(previous, words, cut):
        # Like Vozzy, align the end of the released text by word. TDT times
        # disambiguate real repetitions. A late period may share the next
        # word's frame, or the overlap may contain only part of the last word.
        boundary = next((i + 1 for i in range(len(previous) - 1, -1, -1)
                         if previous[i][1] < cut), 0)

        def same(i, j):
            return (0 <= i < len(previous) and 0 <= j < len(words)
                    and norm_word(previous[i][0]) == norm_word(words[j][0]))

        # Either side of the cut may be missing. For repetitions, prefer
        # matching neighbours over the nearest frame.
        matches = []
        for i in range(max(0, boundary - 1), min(len(previous), boundary + 1)):
            for j, (_, start, _) in enumerate(words):
                shift = abs(start - previous[i][1])
                if shift < .4 and same(i, j):
                    neighbours = same(i - 1, j - 1) + same(i + 1, j + 1)
                    matches.append((-neighbours, shift, i, j))
        if not matches:
            return final_words(previous, words, cut)
        _, _, i, j = min(matches)
        return previous[:i] + words[j:]

    def text(self, pieces, starts, start_sample, final):
        if len(pieces) != len(starts):
            raise ValueError("Parakeet timestamp mismatch")
        # Sherpa exposes only starts. A TDT frame on this model is 80 ms.
        tokens = [SimpleNamespace(text=t, start=float(s), end=float(s) + 0.08)
                  for t, s in zip(pieces, starts)]
        base = start_sample / 16000
        words = words_after_prime(tokens, cut=None, base=base, offset=0.0)
        words = [w for w in words if has_alnum(w[0]) and is_latin(w[0])]
        previous = self.agreement.prev
        if not words:
            # A long final window can contain only silence. Keep the last
            # word from the earlier pass even if the preview withheld it.
            if final and base:
                kept = final_words(previous, [], max(base, self.base))
                text = " ".join(w[0] for w in kept)
                if text.startswith(self.preview) and not is_degenerate_phrase(text, voice):
                    return text
            return self.preview
        if not final and previous and words[-1][1] + .24 < previous[-1][1]:
            return self.preview
        # Preserve the agreed prefix during dictation. The newest word
        # may still grow. A full final pass is free to correct everything.
        cut = max(base, self.base) if base else 0
        if not final and previous:
            cut = max(cut, min(self.agreement.last_end, previous[-1][1]))
        if cut:
            words = self._join(previous, words, cut)
        hypothesis = words
        if not final:
            # As on desktop, withhold an unfinished last word. On a pause
            # release it after confirmation, without waiting for another word.
            stable = (previous and norm_word(words[-1][0]) == norm_word(previous[-1][0])
                      and abs(words[-1][1] - previous[-1][1]) < .24)
            if not stable:
                words = words[:-1]
        transcript = " ".join(w[0] for w in words)
        if transcript and is_degenerate_phrase(transcript, voice):
            return "" if final else self.preview
        if not final:
            # A rejected loop must never become part of the agreed prefix.
            self.agreement.update(hypothesis)
            # Withholding a revised ending must not erase the one on screen.
            if self.preview.startswith(transcript):
                return self.preview
            tail = words[-7:]
            if len(tail) > 1:
                elapsed = sum(min(.8, b[1] - a[1]) for a, b in zip(tail, tail[1:]))
                count = sum(len(w[0]) + 1 for w in tail[:-1])
                self.pace_ms = round(max(36, min(105, elapsed * 1000 / count)))
        self.preview = transcript
        return transcript
