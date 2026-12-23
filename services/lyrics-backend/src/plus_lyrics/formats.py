"""Server-side lyric format validation and auxiliary pairing checks."""

from __future__ import annotations

from decimal import Decimal
import json
import re
import xml.etree.ElementTree as ET

from plus_lyrics.models import MAX_DURATION_MS, VALID_FORMATS, has_control_chars, parse_strict_json, _no_duplicate_keys_hook

LRC_STAMP_RE = re.compile(r"\[(\d{1,3}):([0-5]\d)(?:\.(\d{1,3}))?\]")
ESLRC_INLINE_RE = re.compile(r"<(\d{1,3}):([0-5]\d)(?:\.(\d{1,3}))?>")
LRC_META_RE = re.compile(r"^\[([A-Za-z][\w-]*):(.*)\]$")
YRC_LINE_RE = re.compile(r"^\[(\d+),(\d+)\]")
YRC_WORD_RE = re.compile(r"\((\d+),(\d+),\d+\)")
TTML_CLOCK_RE = re.compile(r"^(?:(\d{1,2}):)?(\d{1,3}):([0-5]\d)(?:\.(\d{1,3}))?$")
TTML_SEC_RE = re.compile(r"^(\d{1,5})(?:\.(\d{1,3}))?s$")


class FormatValidationError(ValueError):
    """Raised when lyric content fails format or timing validation."""


def _clock_to_ms(minutes: str, seconds: str, frac: str | None) -> int:
    ms = int(minutes) * 60_000 + int(seconds) * 1000
    if frac:
        ms += int(frac.ljust(3, "0")[:3])
    return ms


def _parse_ttml_time_ms(raw: str) -> int:
    val = raw.strip()
    if re.fullmatch(r"[0-9]{1,8}ms", val):
        return int(val[:-2])
    m = TTML_CLOCK_RE.match(val)
    if m:
        if m.group(1) and int(m.group(2)) > 59:
            raise FormatValidationError("Invalid minutes")
        hours = int(m.group(1) or 0)
        return hours * 3_600_000 + _clock_to_ms(m.group(2), m.group(3), m.group(4))
    m2 = TTML_SEC_RE.match(val)
    if m2:
        sec = int(m2.group(1)) * 1000
        frac = int((m2.group(2) or "").ljust(3, "0")[:3])
        return sec + frac
    raise FormatValidationError(f"Invalid TTML timestamp: {val}")


def _validate_lrc(text: str, duration_ms: int, enhanced: bool) -> tuple[str, list[int]]:
    starts: list[int] = []
    rows = {}
    previous = -1
    expanded = 0
    for raw_line in text.splitlines():
        line = raw_line.strip()
        if not line:
            continue
        if LRC_META_RE.match(line) and not LRC_STAMP_RE.match(line):
            continue
        pos = 0
        line_stamps: list[int] = []
        while True:
            m = LRC_STAMP_RE.match(line, pos)
            if not m:
                break
            t_ms = _clock_to_ms(m.group(1), m.group(2), m.group(3))
            if t_ms < 0 or t_ms > duration_ms:
                raise FormatValidationError("LRC timestamp out of duration bounds")
            line_stamps.append(t_ms)
            pos = m.end()
        if not line_stamps:
            raise FormatValidationError("LRC line missing timestamp")
        body = line[pos:].strip()
        if line_stamps[0] <= previous or line_stamps != sorted(line_stamps):
            raise FormatValidationError("Unordered timestamps")
        previous = line_stamps[0]
        expanded += len(body) * len(line_stamps)
        if expanded > 262144 or (len(line_stamps) > 1 and re.search(r"[<\[]\d", body)):
            raise FormatValidationError("Invalid repeated line")
        for at in line_stamps:
            if at in rows or len(rows) >= 4096 or (body and at == duration_ms):
                raise FormatValidationError("Duplicate or invalid timestamp")
            rows[at] = body
    times = sorted(rows)
    precision = "word"
    for start, end in zip(times, times[1:] + [duration_ms]):
        body = rows[start]
        if not body:
            continue
        marker = LRC_STAMP_RE if enhanced and "<" not in body else ESLRC_INLINE_RE
        last, pos, parts = start, 0, []
        for m in marker.finditer(body):
            at = _clock_to_ms(*m.groups())
            part = body[pos:m.start()]
            if not last <= at <= end or re.search(r"[<\[]\d", part):
                raise FormatValidationError("Invalid inline stamp")
            if part.strip():
                if at == last or len(parts) >= 2048:
                    raise FormatValidationError("Invalid fragment")
                parts.append(part)
            pos, last = m.end(), at
        tail = body[pos:].strip()
        if re.search(r"[<\[]\d", tail) or (not parts and not tail) or (tail and last >= end):
            raise FormatValidationError("Invalid line text")
        if tail or (len(parts) == 1 and len(parts[0].split()) > 1):
            precision = "line"
        starts.append(start)
    if not starts:
        raise FormatValidationError("LRC contains no timed lyric lines")
    return precision, starts


def _validate_yrc(text: str, duration_ms: int, starts: list[int]) -> str:
    line_count = 0
    for raw_line in text.splitlines():
        line = raw_line.strip()
        if not line:
            continue
        if line.startswith("{"):
            # Credit JSON line
            try:
                parse_strict_json(line)
            except ValueError as exc:
                raise FormatValidationError("Invalid YRC credit JSON") from exc
            continue
        if LRC_META_RE.match(line):
            continue
        lm = YRC_LINE_RE.match(line)
        if not lm:
            raise FormatValidationError("Invalid YRC line header")
        start = int(lm.group(1))
        dur = int(lm.group(2))
        end = start + dur
        if start < 0 or dur <= 0 or end > duration_ms:
            raise FormatValidationError("YRC line timestamps out of bounds")
        pos = lm.end()
        words = list(YRC_WORD_RE.finditer(line, pos))
        if not words or words[0].start() != pos:
            raise FormatValidationError("YRC line missing word timings")
        if (starts and start <= starts[-1]) or len(words) > 2048:
            raise FormatValidationError("Invalid YRC order or size")
        starts.append(start)
        prev_to = start
        for i, wm in enumerate(words):
            part = line[wm.end():words[i+1].start() if i+1 < len(words) else len(line)]
            if not part or re.search(r"\([-+]?\d+,", part):
                raise FormatValidationError("Missing or malformed YRC word")
            w_start = int(wm.group(1))
            w_dur = int(wm.group(2))
            w_to = w_start + w_dur
            if w_start < prev_to or w_dur <= 0 or w_to > end:
                raise FormatValidationError("YRC word timestamps out of bounds")
            prev_to = w_to
        line_count += 1
    if line_count == 0:
        raise FormatValidationError("YRC contains no timed lines")
    return "word"


def _validate_richsync(text, duration_ms, starts):
    def ticks(raw):
        if type(raw) not in (int, Decimal) or not re.fullmatch(r"[0-9]{1,5}(?:\.[0-9]{1,4})?", str(raw)):
            raise FormatValidationError("Invalid RichSync clock")
        return int(raw * 10000)

    def ms(value):
        return (value + 5) // 10

    try:
        data = json.loads(text, object_pairs_hook=_no_duplicate_keys_hook, parse_float=Decimal)
    except (ValueError, RecursionError) as exc:
        raise FormatValidationError("Malformed RichSync") from exc
    if not isinstance(data, list) or not 1 <= len(data) <= 4096:
        raise FormatValidationError("Invalid RichSync array")
    previous = 0
    precision = "word"
    for line in data:
        if not isinstance(line, dict):
            raise FormatValidationError("Invalid RichSync line")
        start, end = ticks(line.get("ts")), ticks(line.get("te"))
        if start < previous or ms(start) >= ms(end) or end > duration_ms * 10:
            raise FormatValidationError("Invalid RichSync bounds")
        starts.append(ms(start))
        previous = end
        x, fragments = line.get("x"), line.get("l", [])
        if not isinstance(x, str) or not x.strip() or has_control_chars(x) or len(x) > 4096:
            raise FormatValidationError("Invalid RichSync text")
        if not isinstance(fragments, list) or len(fragments) > 1024:
            raise FormatValidationError("Invalid RichSync fragments")
        chunks, last = [], -1
        for fragment in fragments:
            if not isinstance(fragment, dict) or not isinstance(fragment.get("c"), str) or not fragment["c"]:
                raise FormatValidationError("Invalid RichSync fragment")
            at = ms(start + ticks(fragment.get("o")))
            if not last < at < ms(end):
                raise FormatValidationError("Invalid fragment interval")
            chunks.append(fragment["c"])
            last = at
        if chunks and "".join(chunks) != x:
            raise FormatValidationError("Fragment text mismatch")
        if sum(bool(c.strip()) for c in chunks) <= 1:
            precision = "line"
    return precision


def _validate_ttml(text: str, duration_ms: int, starts: list[int], expected_id: str | None) -> str:
    if "<!" in text:
        raise FormatValidationError("XML DOCTYPE/ENTITY declarations are forbidden")
    try:
        root = ET.fromstring(text)
    except (ET.ParseError, LookupError) as exc:
        raise FormatValidationError("Malformed TTML XML") from exc

    def _depth(node: ET.Element, d: int = 0) -> int:
        if d > 32:
            raise FormatValidationError("TTML nesting depth exceeded")
        return max((_depth(child, d + 1) for child in node), default=d)

    _depth(root)
    if root.tag != "{http://www.w3.org/ns/ttml}tt" or len(list(root.iter())) > 20000:
        raise FormatValidationError("Invalid TTML root or size")
    ids = {node.get("value", "") for node in root.iter()
           if node.tag.split("}")[-1] == "meta" and node.get("key", "").lower() in {"spotifyid", "spotify_id"}}
    if any(not re.fullmatch("[a-zA-Z0-9]{22}", value) for value in ids) or (ids and expected_id and expected_id not in ids):
        raise FormatValidationError("TTML recording ID mismatch")
    p_count = 0
    has_word_spans = True
    for elem in root.iter():
        tag = elem.tag.split("}")[-1]
        if tag == "p":
            begin = elem.attrib.get("begin")
            end = elem.attrib.get("end")
            if begin is None or end is None:
                raise FormatValidationError("TTML <p> missing begin/end")
            b_ms = _parse_ttml_time_ms(begin)
            e_ms = _parse_ttml_time_ms(end)
            if b_ms < 0 or e_ms <= b_ms or e_ms > duration_ms or (starts and b_ms < starts[-1]):
                raise FormatValidationError("TTML <p> timing out of bounds")
            p_count += 1
            starts.append(b_ms)
            if not "".join(elem.itertext()).strip():
                raise FormatValidationError("Empty TTML vocal")
            def spans(node, lower, upper):
                nonlocal has_word_spans
                last, timed = lower, False
                for child in node:
                    role = child.get("{http://www.w3.org/ns/ttml#metadata}role")
                    if "begin" in child.attrib or "end" in child.attrib:
                        sb = _parse_ttml_time_ms(child.get("begin", ""))
                        se = _parse_ttml_time_ms(child.get("end", ""))
                        if sb < lower or se <= sb or se > upper or (not role and sb < last):
                            raise FormatValidationError("Invalid TTML interval")
                        if not role:
                            timed, last = True, se
                    else:
                        sb, se = lower, upper
                    if len(child) or role == "x-bg":
                        spans(child, sb, se)
                if node == elem or node.get("{http://www.w3.org/ns/ttml#metadata}role") == "x-bg":
                    if not timed or (node.text or "").strip() or any((s.tail or "").strip() for s in node):
                        has_word_spans = False
            spans(elem, b_ms, e_ms)
    if p_count == 0:
        raise FormatValidationError("TTML contains no <p> lines")
    return "word" if has_word_spans else "line"


def _validate_plain(text: str) -> str:
    lines = [ln.strip() for ln in text.replace("\r\n", "\n").replace("\r", "\n").split("\n") if ln.strip()]
    if not lines or len(lines) > 4096 or "\t" in text:
        raise FormatValidationError("Plain lyrics contain no non-empty lines")
    for ln in lines:
        if len(ln) > 4096 or has_control_chars(ln):
            raise FormatValidationError("Plain lyrics line invalid")
    return "plain"


def validate_lyrics_content(fmt: str, content: str, duration_ms: int, starts=None, expected_id=None) -> str:
    """Validate lyric content for format and return actual timingPrecision ('word'|'line'|'plain')."""
    if isinstance(content, str) and re.search(r"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f-\x9f]", content):
        raise FormatValidationError("Control character")
    if fmt not in VALID_FORMATS:
        raise FormatValidationError(f"Unsupported format: {fmt}")
    if not isinstance(content, str) or not content.strip():
        raise FormatValidationError("Empty lyrics content")
    if duration_ms <= 0 or duration_ms > MAX_DURATION_MS:
        raise FormatValidationError("Invalid duration")

    if starts is None:
        starts = []
    offsets = re.findall(r"(?im)^\s*\[offset:(.*)\]\s*$", content)
    if len(offsets) > 1 or any(not re.fullmatch(r"[+-]?\d{1,5}", v) or abs(int(v)) > 10000 for v in offsets):
        raise FormatValidationError("Invalid offset")
    if fmt in ("lrc", "eslrc"):
        precision, anchors = _validate_lrc(content, duration_ms, fmt == "eslrc")
        starts.extend(anchors)
        return precision
    if fmt == "plain":
        return _validate_plain(content)
    if fmt == "ttml":
        return _validate_ttml(content, duration_ms, starts, expected_id)
    parser = {"yrc": _validate_yrc, "richsync": _validate_richsync}
    result = parser[fmt](content, duration_ms, starts)
    if len(starts) > 4096:
        raise FormatValidationError("Too many lines")
    return result


def validate_auxiliary_lrc(base_format: str, base_content: str, aux_content: str, duration_ms: int) -> bool:
    """Verify auxiliary LRC matches base line count & timestamps (Android attachAuxiliary compatibility)."""
    if base_format == "plain" or "[offset:" in (base_content + aux_content).lower():
        return False
    try:
        anchors = []
        validate_lyrics_content(base_format, base_content, duration_ms, anchors)
        _, other = _validate_lrc(aux_content, duration_ms, False)
        return anchors == other and len(set(anchors)) == len(anchors)
    except (ValueError, RecursionError):
        return False
