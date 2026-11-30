"""Work time log: punches stored on the server, hours worked out by code.

The model only records what the user says (clock in, lunch out, lunch in,
clock out, paid holiday) and shows the table this module builds, so the
arithmetic never depends on the model. Rules (defaults, changeable):

- a work day is 8 hours worked; lunch is unpaid
- never clock out before 5:15 PM
- a paid holiday counts as 8 hours
- pay periods are 14 days long, counted from a Monday anchor
"""

from __future__ import annotations

import contextlib
import json
import os
import re
import tempfile
from datetime import date, datetime, timedelta
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

FIELDS = ("clock_in", "lunch_out", "lunch_in", "clock_out")
DEFAULTS = {
    "daily_hours": 8.0,
    "earliest_clock_out": "17:15",
    "default_lunch_minutes": 30,
    "pay_period_start": "2026-11-09",
    "pay_period_days": 14,
}
WEEKDAYS = ["monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"]
MONTHS = ["jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"]


def local_today(home: Optional[Path] = None) -> date:
    """Today where the user is: JARVIS_TIMEZONE, else the saved home location's zone."""
    zone = os.environ.get("JARVIS_TIMEZONE", "").strip()
    if not zone and home is not None:
        try:
            saved = json.loads((home / "upstream" / "location.json").read_text(encoding="utf-8"))
            zone = str((saved.get("info") or {}).get("timezone") or "")
        except (OSError, ValueError, AttributeError):
            zone = ""
    if zone:
        try:
            from zoneinfo import ZoneInfo

            return datetime.now(ZoneInfo(zone)).date()
        except Exception:
            pass
    return datetime.now().date()


def parse_day(text: str, today: date) -> date:
    t = str(text or "").strip().lower().rstrip(".")
    if t in ("", "today", "now"):
        return today
    if t == "yesterday":
        return today - timedelta(days=1)
    if t == "tomorrow":
        return today + timedelta(days=1)
    m = re.fullmatch(r"(\d{4})-(\d{1,2})-(\d{1,2})", t)
    if m:
        return date(int(m.group(1)), int(m.group(2)), int(m.group(3)))
    m = re.fullmatch(r"(\d{1,2})/(\d{1,2})(?:/(\d{2,4}))?", t)
    if m:
        year = int(m.group(3)) if m.group(3) else today.year
        return date(year + 2000 if year < 100 else year, int(m.group(1)), int(m.group(2)))
    # "monday", "last monday", "monday nov 23", "nov 23", "november 23"
    words = re.sub(r"[,]", " ", t).split()
    month_day = None
    for i, w in enumerate(words):
        if w[:3] in MONTHS and i + 1 < len(words) and re.fullmatch(r"\d{1,2}(st|nd|rd|th)?", words[i + 1]):
            month_day = (MONTHS.index(w[:3]) + 1, int(re.sub(r"\D", "", words[i + 1])))
    if month_day:
        return date(today.year, month_day[0], month_day[1])
    for w in words:
        w = next((full for full in WEEKDAYS if len(w) >= 3 and full.startswith(w.rstrip(":"))), w)
        if w in WEEKDAYS:
            # That weekday in the current Monday-to-Sunday week, or the previous
            # week if "last" is said.
            monday = today - timedelta(days=today.weekday())
            day = monday + timedelta(days=WEEKDAYS.index(w))
            if "last" in words:
                day -= timedelta(days=7)
            return day
    raise ValueError("I could not read the date %r; use 2026-11-24, 11/24, Nov 24, a weekday or today" % text)


def parse_time(text: str) -> int:
    """Minutes after midnight. '8:50 AM', '8:50am', '17:21', '5:21 pm', '5 pm'."""
    t = str(text).strip().lower().replace(".", "")
    m = re.fullmatch(r"(\d{1,2})(?::(\d{2}))?\s*(am|pm|a|p)?", t)
    if not m:
        raise ValueError("I could not read the time %r" % text)
    hour, minute, half = int(m.group(1)), int(m.group(2) or 0), m.group(3)
    if hour > 23 or minute > 59:
        raise ValueError("I could not read the time %r" % text)
    if half:
        hour = hour % 12 + (12 if half.startswith("p") else 0)
    elif hour < 7:
        hour += 12  # "5:21" on a timesheet is the afternoon
    return hour * 60 + minute


def fmt_time(minutes: Optional[int]) -> str:
    if minutes is None:
        return "-"
    hour, minute = divmod(int(minutes) % (24 * 60), 60)
    return "%d:%02d %s" % (hour % 12 or 12, minute, "AM" if hour < 12 else "PM")


def fmt_hours(minutes: int) -> str:
    h, m = divmod(int(round(minutes)), 60)
    if m == 0:
        return "%dh" % h
    return "%dh %02dm" % (h, m) if h else "%dm" % m


class TimeLog:
    def __init__(self, path: Path, today: Optional[date] = None) -> None:
        self.path = Path(path)
        self._today = today
        self.days: Dict[str, Dict[str, Any]] = {}
        self.settings: Dict[str, Any] = dict(DEFAULTS)
        self._load()

    def _load(self) -> None:
        """Read the log. A file that exists but cannot be read is an error, never
        an empty log: saving over it would wipe every punch."""
        try:
            raw = self.path.read_text(encoding="utf-8")
        except FileNotFoundError:
            return
        try:
            data = json.loads(raw)
            days = dict(data.get("days") or {})
            settings = dict(DEFAULTS)
            settings.update(data.get("settings") or {})
        except (ValueError, AttributeError, TypeError):
            raise ValueError("the time log file %s is damaged; the last good copy is %s.bak"
                             % (self.path, self.path.name))
        self.days, self.settings = days, settings

    @contextlib.contextmanager
    def _locked(self) -> Any:
        """One writer at a time, across the server and the tool process, and
        always on the latest copy of the log."""
        self.path.parent.mkdir(parents=True, exist_ok=True)
        with open(str(self.path) + ".lock", "a") as handle:
            try:
                import fcntl

                fcntl.flock(handle, fcntl.LOCK_EX)
            except ImportError:  # not on Linux: a single process is fine
                pass
            self._load()
            yield

    def today(self) -> date:
        return self._today or local_today(self.path.parent)

    def _save(self) -> None:
        text = json.dumps({"days": self.days, "settings": self.settings}, indent=2, sort_keys=True)
        fd, tmp = tempfile.mkstemp(dir=str(self.path.parent), prefix=".timelog-", suffix=".tmp")
        try:
            with os.fdopen(fd, "w", encoding="utf-8") as out:
                out.write(text)
                out.flush()
                os.fsync(out.fileno())
            if self.path.exists():
                # Keep the previous good log next to it.
                with contextlib.suppress(OSError):
                    os.replace(str(self.path), str(self.path) + ".bak")
            os.replace(tmp, str(self.path))
        finally:
            with contextlib.suppress(OSError):
                os.unlink(tmp)

    # ------------------------------------------------------------------ write

    def record(self, day: str, holiday: Optional[bool] = None, note: Optional[str] = None, **times: Optional[str]) -> date:
        with self._locked():
            d = parse_day(day, self.today())
            entry = dict(self.days.get(d.isoformat()) or {})
            for field in FIELDS:
                value = times.get(field)
                if value is None or str(value).strip() == "":
                    continue
                if str(value).strip().lower() in ("-", "none", "clear"):
                    entry.pop(field, None)
                else:
                    entry[field] = parse_time(str(value))
            if holiday is not None:
                if holiday:
                    entry = {"holiday": True}
                else:
                    entry.pop("holiday", None)
            if note is not None:
                entry["note"] = str(note)[:120]
            self.days[d.isoformat()] = entry
            self._save()
            return d

    def delete(self, day: str) -> date:
        with self._locked():
            d = parse_day(day, self.today())
            self.days.pop(d.isoformat(), None)
            self._save()
            return d

    def import_text(self, text: str) -> List[Tuple[date, Dict[str, Any]]]:
        """Save every day found in ``text`` in one go (one lock, one save)."""
        with self._locked():
            parsed = parse_days_text(text, self.today())
            for day, fields in parsed:
                entry = dict(self.days.get(day.isoformat()) or {})
                if fields.get("holiday"):
                    entry = {"holiday": True}
                else:
                    entry.pop("holiday", None)
                    for f in FIELDS:
                        if fields.get(f):
                            entry[f] = parse_time(fields[f])
                self.days[day.isoformat()] = entry
            if parsed:
                self._save()
            return parsed

    def configure(self, **values: Any) -> None:
        with self._locked():
            for key, value in values.items():
                if value is None or key not in DEFAULTS:
                    continue
                if key == "pay_period_start":
                    value = parse_day(str(value), self.today()).isoformat()
                elif key == "earliest_clock_out":
                    value = fmt_24(parse_time(str(value)))
                elif key in ("daily_hours",):
                    value = float(value)
                else:
                    value = int(value)
                self.settings[key] = value
            self._save()

        # ------------------------------------------------------------------- read

    def worked(self, entry: Dict[str, Any]) -> Tuple[int, bool]:
        """(minutes worked, finished?) for one day."""
        if entry.get("holiday"):
            return int(float(self.settings["daily_hours"]) * 60), True
        cin, lout, lin, cout = (entry.get(f) for f in FIELDS)
        if cin is None:
            return 0, False
        if cout is not None:
            lunch = (lin - lout) if (lout is not None and lin is not None) else 0
            return max(0, cout - cin - lunch), True
        if lout is not None:
            return max(0, lout - cin), False
        return 0, False

    def suggested_out(self, entry: Dict[str, Any]) -> Optional[int]:
        """When to clock out today for exactly the daily hours, never before the earliest time."""
        if entry.get("holiday") or entry.get("clock_out") is not None or entry.get("clock_in") is None:
            return None
        target = int(float(self.settings["daily_hours"]) * 60)
        earliest = parse_time(self.settings["earliest_clock_out"])
        cin, lout, lin = entry.get("clock_in"), entry.get("lunch_out"), entry.get("lunch_in")
        lunch_default = int(self.settings["default_lunch_minutes"])
        if lout is None:
            out = cin + target + lunch_default
        else:
            morning = lout - cin
            back = lin if lin is not None else lout + lunch_default
            out = back + (target - morning)
        return max(out, earliest)

    def period_bounds(self, d: date) -> Tuple[date, date]:
        anchor = date.fromisoformat(self.settings["pay_period_start"])
        length = int(self.settings["pay_period_days"])
        start = anchor + timedelta(days=((d - anchor).days // length) * length)
        return start, start + timedelta(days=length - 1)

    def _row(self, d: date) -> Tuple[str, int]:
        entry = self.days.get(d.isoformat()) or {}
        label = d.strftime("%a %b ") + str(d.day)
        if entry.get("holiday"):
            minutes, _ = self.worked(entry)
            return "| %s | Paid holiday | - | - | - | %s |" % (label, fmt_hours(minutes)), minutes
        minutes, done = self.worked(entry)
        if not entry:
            worked = "-"
        elif done:
            worked = fmt_hours(minutes)
        else:
            # The suggested clock-out is in its own column and the line under the table.
            worked = "%s so far" % fmt_hours(minutes) if minutes else "in progress"
        clock_out = fmt_time(entry.get("clock_out"))
        if entry.get("clock_out") is None and self.suggested_out(entry) is not None:
            clock_out = "(%s)" % fmt_time(self.suggested_out(entry))
        cells = [label, fmt_time(entry.get("clock_in")), fmt_time(entry.get("lunch_out")),
                 fmt_time(entry.get("lunch_in")), clock_out, worked]
        return "| " + " | ".join(cells) + " |", minutes

    def table(self, day: str = "today", scope: str = "week") -> str:
        today = self.today()
        d = parse_day(day, today)
        p_start, p_end = self.period_bounds(d)
        if scope == "period":
            first, last = p_start, p_end
        else:
            first = d - timedelta(days=d.weekday())
            last = first + timedelta(days=6)
        lines = ["| Day | Clock in | Lunch out | Lunch in | Clock out | Worked |",
                 "| --- | --- | --- | --- | --- | --- |"]
        total = 0
        warnings: List[str] = []
        target = int(float(self.settings["daily_hours"]) * 60)
        earliest = parse_time(self.settings["earliest_clock_out"])
        cur = first
        while cur <= last:
            weekend = cur.weekday() >= 5
            if not weekend or cur.isoformat() in self.days:
                row, minutes = self._row(cur)
                lines.append(row)
                total += minutes
                entry = self.days.get(cur.isoformat()) or {}
                if entry.get("clock_out") is not None and not entry.get("holiday"):
                    if minutes != target:
                        diff = minutes - target
                        warnings.append("%s is %s %s 8 hours" % (cur.strftime("%a %b ") + str(cur.day),
                                        fmt_hours(abs(diff)), "over" if diff > 0 else "short of"))
                    if entry["clock_out"] < earliest:
                        warnings.append("%s clocked out before %s" % (cur.strftime("%a %b ") + str(cur.day), fmt_time(earliest)))
            cur += timedelta(days=1)
        period_total = sum(self.worked(e)[0] for k, e in self.days.items()
                           if p_start <= date.fromisoformat(k) <= p_end)
        def label(x: date) -> str:
            return x.strftime("%b ") + str(x.day)

        def workweek_end(x: date) -> date:
            # Shown as the last Friday: a period ending on a Sunday reads Nov 23 to Dec 4.
            return x - timedelta(days=max(0, x.weekday() - 4))

        end_shown = workweek_end(last) if scope == "period" else first + timedelta(days=4)
        title = ("Pay period %s to %s" if scope == "period" else "Week of %s to %s") % (label(first), label(end_shown))
        out = ["**%s**" % title, "", *lines, "",
               "**%s total:** %s" % ("Period" if scope == "period" else "Week", fmt_hours(total))]
        if scope != "period":
            out.append("**Pay period %s to %s so far:** %s" % (
                label(p_start), label(workweek_end(p_end)), fmt_hours(period_total)))
        today_entry = self.days.get(today.isoformat()) or {}
        leave = self.suggested_out(today_entry)
        if leave is not None and first <= today <= last:
            lunch = "" if today_entry.get("lunch_in") is not None else (
                " (assuming a %d-minute lunch)" % int(self.settings["default_lunch_minutes"]))
            out.append("**Today: clock out at %s** for exactly %s%s." % (
                fmt_time(leave), fmt_hours(int(float(self.settings["daily_hours"]) * 60)), lunch))
        # Rule notes only for the current pay period: finished ones are paid.
        if self.period_bounds(today) == (p_start, p_end):
            for w in warnings:
                out.append("Note: " + w + ".")
        return "\n".join(out)


_T = r"(\d{1,2}(?::\d{2})?\s*(?:am|pm|a\.?m\.?|p\.?m\.?)?)"
_DATE = re.compile(
    r"(\d{4}-\d{1,2}-\d{1,2}|\d{1,2}/\d{1,2}(?:/\d{2,4})?|"
    r"(?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\.?\s+\d{1,2}(?:st|nd|rd|th)?)",
    re.IGNORECASE,
)
_WEEKDAY = re.compile(r"\b(?:last\s+)?(mon|tue|wed|thu|fri|sat|sun)[a-z]*\b", re.IGNORECASE)


def parse_days_text(text: str, today: date) -> List[Tuple[date, Dict[str, Any]]]:
    """Read several days of punches from free text, one day per line, e.g.
    'Tue Nov 10: in 8:50 AM, lunch 1:05-1:35 PM, out 5:16 PM' or
    'Thu Nov 26 paid holiday'. Returns (day, fields) for each line with a date."""
    out: List[Tuple[date, Dict[str, Any]]] = []
    for raw in re.split(r"[\n;]+", text):
        line = raw.strip()
        if not line:
            continue
        found = _DATE.search(line)
        if found:
            token = found.group(1)
        else:
            wd = _WEEKDAY.search(line)
            if not wd:
                continue
            token = wd.group(0)
        try:
            day = parse_day(token, today)
        except ValueError:
            continue
        rest = line[found.end():] if found else line
        low = rest.lower()
        fields: Dict[str, Any] = {}
        if "holiday" in low or "pto" in low.split():
            fields["holiday"] = True
            out.append((day, fields))
            continue
        m = re.search(r"\b(?:clock(?:ed)?\s*in|in)\b\s*(?:at\s*)?" + _T, low)
        if m:
            fields["clock_in"] = m.group(1)
        m = re.search(r"lunch\s*(?:out\s*)?(?:from\s*)?" + _T + r"\s*(?:-|–|to)\s*(?:back\s*|in\s*)?" + _T, low)
        if m:
            fields["lunch_out"], fields["lunch_in"] = m.group(1), m.group(2)
        else:
            m = re.search(r"lunch\s*out\s*(?:at\s*)?" + _T, low)
            if m:
                fields["lunch_out"] = m.group(1)
            m = re.search(r"(?:lunch\s*in|back(?:\s*from\s*lunch)?)\s*(?:at\s*)?" + _T, low)
            if m:
                fields["lunch_in"] = m.group(1)
        m = re.search(r"(?<!lunch )\b(?:clock(?:ed)?\s*out|out)\b\s*(?:at\s*)?" + _T, low)
        if m:
            fields["clock_out"] = m.group(1)
        if fields:
            out.append((day, fields))
    return out


def week_data(log: "TimeLog", day: str = "today") -> Dict[str, Any]:
    """One work week as plain data for the phone app's Work tab."""
    today = log.today()
    d = parse_day(day, today)
    monday = d - timedelta(days=d.weekday())
    p_start, p_end = log.period_bounds(d)
    target = int(float(log.settings["daily_hours"]) * 60)
    earliest = parse_time(log.settings["earliest_clock_out"])

    def label(x: date) -> str:
        return x.strftime("%a %b ") + str(x.day)

    days = []
    week_total = 0
    notes: List[str] = []
    for i in range(7):
        cur = monday + timedelta(days=i)
        entry = log.days.get(cur.isoformat()) or {}
        if i >= 5 and not entry:
            continue  # weekends only when worked
        minutes, done = log.worked(entry)
        week_total += minutes
        suggested = log.suggested_out(entry)
        nxt = None
        if cur == today and not entry.get("holiday"):
            nxt = next((f for f in FIELDS if entry.get(f) is None), None)
        if entry.get("clock_out") is not None and not entry.get("holiday"):
            if minutes != target:
                diff = minutes - target
                notes.append("%s is %s %s 8 hours" % (label(cur), fmt_hours(abs(diff)), "over" if diff > 0 else "short of"))
            if entry["clock_out"] < earliest:
                notes.append("%s clocked out before %s" % (label(cur), fmt_time(earliest)))
        days.append({
            "date": cur.isoformat(),
            "label": label(cur),
            "today": cur == today,
            "holiday": bool(entry.get("holiday")),
            "empty": not entry,
            **{f: (fmt_time(entry[f]) if entry.get(f) is not None else None) for f in FIELDS},
            "worked_minutes": minutes,
            "worked": fmt_hours(minutes) if (done or minutes) else "",
            "done": done,
            "suggested_out": fmt_time(suggested) if suggested is not None else None,
            "next": nxt,
            "note": entry.get("note") or "",
        })
    period_total = sum(log.worked(e)[0] for k, e in log.days.items() if p_start <= date.fromisoformat(k) <= p_end)
    last_friday = p_end - timedelta(days=max(0, p_end.weekday() - 4))
    return {
        "week_start": monday.isoformat(),
        "title": "Week of %s to %s" % (label(monday)[4:], label(monday + timedelta(days=4))[4:]),
        "today": today.isoformat(),
        "days": days,
        "week_total": fmt_hours(week_total),
        "period": "%s to %s" % (label(p_start)[4:], label(last_friday)[4:]),
        "period_total": fmt_hours(period_total),
        "daily_hours": fmt_hours(target),
        "earliest_clock_out": fmt_time(earliest),
        # Rule notes only for the current pay period: finished ones are paid.
        "notes": notes if log.period_bounds(today) == (p_start, p_end) else [],
    }


def fmt_24(minutes: int) -> str:
    return "%02d:%02d" % divmod(minutes, 60)
