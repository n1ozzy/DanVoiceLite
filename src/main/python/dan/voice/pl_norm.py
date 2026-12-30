from __future__ import annotations

import re
from collections.abc import Callable

_UNITS = ("zero", "jeden", "dwa", "trzy", "cztery", "pięć", "sześć", "siedem", "osiem", "dziewięć")
_TEENS = (
    "dziesięć",
    "jedenaście",
    "dwanaście",
    "trzynaście",
    "czternaście",
    "piętnaście",
    "szesnaście",
    "siedemnaście",
    "osiemnaście",
    "dziewiętnaście",
)
_TENS = (
    "",
    "",
    "dwadzieścia",
    "trzydzieści",
    "czterdzieści",
    "pięćdziesiąt",
    "sześćdziesiąt",
    "siedemdziesiąt",
    "osiemdziesiąt",
    "dziewięćdziesiąt",
)
_HUNDREDS = (
    "",
    "sto",
    "dwieście",
    "trzysta",
    "czterysta",
    "pięćset",
    "sześćset",
    "siedemset",
    "osiemset",
    "dziewięćset",
)

_ORD_GEN_UNITS = (
    "",
    "pierwszego",
    "drugiego",
    "trzeciego",
    "czwartego",
    "piątego",
    "szóstego",
    "siódmego",
    "ósmego",
    "dziewiątego",
)
_ORD_GEN_TEENS = (
    "dziesiątego",
    "jedenastego",
    "dwunastego",
    "trzynastego",
    "czternastego",
    "piętnastego",
    "szesnastego",
    "siedemnastego",
    "osiemnastego",
    "dziewiętnastego",
)
_ORD_GEN_TENS = (
    "",
    "",
    "dwudziestego",
    "trzydziestego",
    "czterdziestego",
    "pięćdziesiątego",
    "sześćdziesiątego",
    "siedemdziesiątego",
    "osiemdziesiątego",
    "dziewięćdziesiątego",
)

_HOUR_NOM = (
    "zerowa",
    "pierwsza",
    "druga",
    "trzecia",
    "czwarta",
    "piąta",
    "szósta",
    "siódma",
    "ósma",
    "dziewiąta",
    "dziesiąta",
    "jedenasta",
    "dwunasta",
    "trzynasta",
    "czternasta",
    "piętnasta",
    "szesnasta",
    "siedemnasta",
    "osiemnasta",
    "dziewiętnasta",
    "dwudziesta",
    "dwudziesta pierwsza",
    "dwudziesta druga",
    "dwudziesta trzecia",
)
_HOUR_LOC = (
    "zerowej",
    "pierwszej",
    "drugiej",
    "trzeciej",
    "czwartej",
    "piątej",
    "szóstej",
    "siódmej",
    "ósmej",
    "dziewiątej",
    "dziesiątej",
    "jedenastej",
    "dwunastej",
    "trzynastej",
    "czternastej",
    "piętnastej",
    "szesnastej",
    "siedemnastej",
    "osiemnastej",
    "dziewiętnastej",
    "dwudziestej",
    "dwudziestej pierwszej",
    "dwudziestej drugiej",
    "dwudziestej trzeciej",
)
_LOC_BEFORE = frozenset({"o", "od", "do", "po", "około", "koło", "przy"})
_INSTR_BEFORE = frozenset({"przed", "na", "między", "za", "pod"})

_MONTHS_GEN = (
    "stycznia",
    "lutego",
    "marca",
    "kwietnia",
    "maja",
    "czerwca",
    "lipca",
    "sierpnia",
    "września",
    "października",
    "listopada",
    "grudnia",
)
_MONTHS_RE = "|".join(_MONTHS_GEN)

_CURRENCY = {
    "PLN": (("złoty", "złote", "złotych"), ("grosz", "grosze", "groszy")),
    "EUR": (("euro", "euro", "euro"), ("cent", "centy", "centów")),
    "USD": (("dolar", "dolary", "dolarów"), ("cent", "centy", "centów")),
}
_CURRENCY_ALIASES = {
    "zł": "PLN",
    "zl": "PLN",
    "pln": "PLN",
    "euro": "EUR",
    "eur": "EUR",
    "$": "USD",
    "usd": "USD",
}

_MEASURES: dict[str, tuple[tuple[str, str, str, str], bool]] = {
    "ms": (("milisekunda", "milisekundy", "milisekund", "milisekundy"), True),
    "s": (("sekunda", "sekundy", "sekund", "sekundy"), True),
    "sek": (("sekunda", "sekundy", "sekund", "sekundy"), True),
    "min": (("minuta", "minuty", "minut", "minuty"), True),
    "h": (("godzina", "godziny", "godzin", "godziny"), True),
    "gb": (("gigabajt", "gigabajty", "gigabajtów", "gigabajta"), False),
    "mb": (("megabajt", "megabajty", "megabajtów", "megabajta"), False),
    "kb": (("kilobajt", "kilobajty", "kilobajtów", "kilobajta"), False),
    "k": (("tysiąc", "tysiące", "tysięcy", "tysiąca"), False),
}

def plural_index(n: int) -> int:
    if n == 1:
        return 0
    if n % 10 in (2, 3, 4) and n % 100 not in (12, 13, 14):
        return 1
    return 2

def _below_thousand(n: int) -> list[str]:
    words: list[str] = []
    hundreds, rest = divmod(n, 100)
    if hundreds:
        words.append(_HUNDREDS[hundreds])
    if 10 <= rest < 20:
        words.append(_TEENS[rest - 10])
    else:
        tens, units = divmod(rest, 10)
        if tens:
            words.append(_TENS[tens])
        if units:
            words.append(_UNITS[units])
    return words

def cardinal(n: int) -> str:
    if not 0 <= n <= 999_999:
        raise ValueError(f"poza zakresem: {n}")
    if n == 0:
        return "zero"
    thousands, rest = divmod(n, 1000)
    words: list[str] = []
    if thousands == 1:
        words.append("tysiąc")
    elif thousands:
        words += _below_thousand(thousands)
        words.append(("tysiąc", "tysiące", "tysięcy")[plural_index(thousands)])
    words += _below_thousand(rest)
    return " ".join(words)

def _ordinal_gen(n: int) -> str:
    if 10 <= n < 20:
        return _ORD_GEN_TEENS[n - 10]
    tens, units = divmod(n, 10)
    return " ".join(word for word in (_ORD_GEN_TENS[tens], _ORD_GEN_UNITS[units]) if word)

def _year_gen(year: int) -> str | None:
    if year == 2000:
        return "dwutysięcznego"
    if 2001 <= year <= 2099:
        return f"dwa tysiące {_ordinal_gen(year % 100)}"
    if 1901 <= year <= 1999:
        return f"tysiąc dziewięćset {_ordinal_gen(year % 100)}"
    return None

def _date_words(day: int, month: int, year: int | None = None) -> str | None:
    if not (1 <= day <= 31 and 1 <= month <= 12):
        return None
    words = f"{_ordinal_gen(day)} {_MONTHS_GEN[month - 1]}"
    if year is None:
        return words
    year_words = _year_gen(year)
    return f"{words} {year_words}" if year_words else None

def digit_words(text: str) -> str:
    return " ".join(_UNITS[int(digit)] for digit in text)

def _decimal(whole: str, frac: str) -> str:
    frac_words = digit_words(frac) if frac.startswith("0") else cardinal(int(frac))
    return f"{cardinal(int(whole))} przecinek {frac_words}"

def _feminine(words: str, n: int) -> str:
    if n == 1:
        return "jedna"
    if words == "dwa" or words.endswith(" dwa"):
        return words[:-3] + "dwie"
    return words

def _previous_word(match: re.Match[str]) -> str:
    before = match.string[: match.start()].rstrip()
    found = re.search(r"(\w+)$", before)
    return found.group(1).lower() if found else ""

def _money(match: re.Match[str]) -> str:
    whole, frac = match.group(1), match.group(2) or ""
    main, sub = _CURRENCY[_CURRENCY_ALIASES[match.group(3).lower()]]
    amount = int(whole)
    words = f"{cardinal(amount)} {main[plural_index(amount)]}"
    cents = int(frac.ljust(2, "0")) if frac else 0
    if cents:
        words += f" {cardinal(cents)} {sub[plural_index(cents)]}"
    return words

def _percent(match: re.Match[str]) -> str:
    whole, frac = match.group(1), match.group(2)
    return f"{_decimal(whole, frac) if frac else cardinal(int(whole))} procent"

def _numeric_date(match: re.Match[str]) -> str:
    day, month, year = int(match.group(1)), int(match.group(2)), int(match.group(3))
    return _date_words(day, month, year) or match.group(0)

def _iso_date(match: re.Match[str]) -> str:
    year, month, day = int(match.group(1)), int(match.group(2)), int(match.group(3))
    return _date_words(day, month, year) or match.group(0)

def _time(match: re.Match[str]) -> str:
    hour, minutes = int(match.group(1)), int(match.group(2))
    seconds = int(match.group(3)) if match.group(3) is not None else None
    if not (0 <= hour <= 23 and 0 <= minutes <= 59) or (seconds is not None and seconds > 59):
        return match.group(0)
    previous = _previous_word(match)
    if previous in _LOC_BEFORE:
        hour_words = _HOUR_LOC[hour]
    elif previous in _INSTR_BEFORE:
        hour_words = " ".join(word[:-1] + "ą" for word in _HOUR_NOM[hour].split())
    else:
        hour_words = _HOUR_NOM[hour]
    minute_words = f"zero {_UNITS[minutes]}" if minutes < 10 else cardinal(minutes)
    spoken = hour_words if minutes == 0 and not seconds else f"{hour_words} {minute_words}"
    if seconds:
        unit = ("sekunda", "sekundy", "sekund", "sekund")[plural_index(seconds)]
        words = _feminine(cardinal(seconds), seconds)
        spoken += f" i {words} {unit}"
    return spoken

def _day_month(match: re.Match[str]) -> str:
    day, month_name, year = int(match.group(1)), match.group(2), match.group(3)
    if not 1 <= day <= 31:
        return match.group(0)
    words = f"{_ordinal_gen(day)} {month_name}"
    if year:
        year_words = _year_gen(int(year))
        words += f" {year_words}" if year_words else f" {cardinal(int(year))}"
    return words

def _measure(match: re.Match[str]) -> str:
    whole, frac, unit = match.group(1), match.group(2), match.group(3)
    forms, feminine = _MEASURES[unit.lower()]
    if frac:
        return f"{_decimal(whole, frac)} {forms[3]}"
    amount = int(whole)
    if unit.lower() == "k" and amount == 1:
        return "tysiąc"
    words = cardinal(amount)
    if feminine:
        if amount == 1 and _previous_word(match) in {"za", "przez", "na"}:
            return f"jedną {forms[0][:-1]}ę"
        words = _feminine(words, amount)
    return f"{words} {forms[plural_index(amount)]}"

def dotted_words(text: str) -> str:
    return " kropka ".join(
        digit_words(part) if len(part) > 1 and part.startswith("0") else cardinal(int(part))
        for part in text.split(".")
    )

def _version(match: re.Match[str]) -> str:
    return dotted_words(match.group(0))

def _glued_version(match: re.Match[str]) -> str:
    return " " + dotted_words(match.group(1))

def _plain_decimal(match: re.Match[str]) -> str:
    if match.group(2) == ".":
        return dotted_words(f"{match.group(1)}.{match.group(3)}")
    return _decimal(match.group(1), match.group(3))

_COUNT_FORMS = {
    "jedna": frozenset("sekunda minuta godzina osoba rzecz wersja zmiana próba sztuka".split()),
    "jedną": frozenset("sekundę minutę godzinę osobę wersję zmianę próbę sztukę".split()),
    "dwie": frozenset(
        "sekundy minuty godziny osoby rzeczy wersje zmiany próby sztuki wiadomości odpowiedzi"
        .split()
    ),
}


def _bare(match: re.Match[str]) -> str:
    text = match.group(0)
    if len(text) > 1 and text.startswith("0"):
        return digit_words(text)
    n = int(text)
    words = cardinal(n)
    # Keep the noun as written. Only adjust an unambiguous following count form.
    if n == 1 or (n % 10 == 2 and n % 100 != 12):
        following = re.match(r"[ \t]+(\w+)", match.string[match.end():])
        if following:
            noun = following[1].casefold()
            if n == 1:
                for form in ("jedna", "jedną"):
                    if noun in _COUNT_FORMS[form]:
                        return form
            elif noun in _COUNT_FORMS["dwie"]:
                return _feminine(words, n)
    return words

_NUM = r"(\d{1,6})(?:[.,](\d{1,3}))?"
_RULES: tuple[tuple[re.Pattern[str], Callable[[re.Match[str]], str]], ...] = (
    (
        re.compile(
            r"(?<![\w.,])(\d{1,6})(?:[.,](\d{1,2}))?\s*(zł|zl|PLN|euro|EUR|\$|USD)(?!\w)",
            re.IGNORECASE,
        ),
        _money,
    ),
    (re.compile(rf"(?<![\w.,]){_NUM}\s*%"), _percent),
    (re.compile(r"(?<![\w.])(\d{1,2})\.(\d{1,2})\.(\d{4})(?!\w|\.\d)"), _numeric_date),
    (re.compile(r"(?<![\w-])(\d{4})-(\d{2})-(\d{2})(?![\w-])"), _iso_date),
    (re.compile(r"(?<![\w:])(\d{1,2}):(\d{2})(?::(\d{2}))?(?![\w:])"), _time),
    (
        re.compile(
            rf"(?<![\w.,])(\d{{1,2}})\s+({_MONTHS_RE})(?:\s+(\d{{4}})(?!\w))?", re.IGNORECASE
        ),
        _day_month,
    ),
    (re.compile(rf"(?<![\w.,]){_NUM}\s?(ms|s|sek|min|h|GB|MB|kB|KB|k)(?!\w)"), _measure),
    (re.compile(r"(?<=[^\W\d_])(\d{1,6}(?:\.\d{1,6})+)(?!\w|\.\d)"), _glued_version),
    (re.compile(r"(?<![\w.])\d{1,6}(?:\.\d{1,6}){2,}(?!\w|\.\d)"), _version),
    (re.compile(r"(?<![\w.,:])(\d{1,6})([.,])(\d{1,6})(?!\w|[.,]\d)"), _plain_decimal),
    (re.compile(r"(?<![\w.,:])\d{1,6}(?!\w|[.,:]\d)"), _bare),
)

def _guarded(rule: Callable[[re.Match[str]], str]) -> Callable[[re.Match[str]], str]:
    def apply(match: re.Match[str]) -> str:
        try:
            return rule(match)
        except (ValueError, KeyError, IndexError):
            return match.group(0)

    return apply

def normalize_pl(text: str) -> str:
    out = str(text or "")
    for pattern, rule in _RULES:
        out = pattern.sub(_guarded(rule), out)
    return out
