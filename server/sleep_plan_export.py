#!/usr/bin/env python3
"""sleep_plan_export.py: build plan.json for the Sleep Planner Android app.

Reuses the deterministic engine in preshift_sleep.py (same folder) so the
phone and Hermes work from one set of rules. No LLM, no network beyond the
Garmin pulls that preshift_sleep already does (cached 55 min / BB daily).

Usage:
  sleep_plan_export.py                 write ~/.hermes/sleep-plan/plan.json
  sleep_plan_export.py --stdout        print instead of writing
  sleep_plan_export.py --now 2026-12-22T15:00 --cache-file garmin_cache.json --bb-file bb_profile.json
"""
import argparse
import json
import os
import sys
from datetime import datetime, time, timedelta

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import preshift_sleep as ps  # noqa: E402

TZ = ps.TZ
OUT_DIR = os.path.expanduser("~/.hermes/sleep-plan")
OUT_FILE = os.path.join(OUT_DIR, "plan.json")
DAYS_AHEAD = 7
PRESHIFT_HORIZON_H = 36
SCHEMA = 1
WAKE_LEAD_MIN = 75  # wake this long before a shift; set from the app via --wake-lead
LEAD_OVERRIDES = {}  # {"YYYY-MM-DD": minutes} per wake date, from the app via --lead-overrides
LATE_ALARM_MIN = ps.FLEX_WAKE_CAP_MIN  # a shift alarm after 11:00 no longer sets the bedtime


def lead_for(wake_date):
    return LEAD_OVERRIDES.get(str(wake_date), WAKE_LEAD_MIN)


def wake_for_day(wake_date, shift_dates, cal):
    """Shift day: shift start minus the lead, and nothing earlier.
    The 7:00 school wake applies only on days without a shift."""
    cands = []
    for s in shift_dates.get(str(wake_date), []):
        pt = ps.parse_shift(s)
        if not pt:
            continue
        st = datetime(wake_date.year, wake_date.month, wake_date.day, pt[0], 0, tzinfo=TZ)
        cands.append((st - timedelta(minutes=lead_for(wake_date)), f"shift {ps.fmt_t(st)}"))
    if not cands and ps.school_day(wake_date, cal) and not ps.late_prev_day(wake_date, shift_dates):
        cands.append((datetime.combine(wake_date, time(7, 0), tzinfo=TZ), "school"))
    if cands:
        cands.sort(key=lambda x: x[0])
        return cands[0][0], cands[0][1], True
    return None, "flexible", False


def late_alarm(wake_dt, wake_date):
    """True for evening and night shifts, where the alarm is only a backstop."""
    cap = datetime.combine(wake_date, time(0, 0), tzinfo=TZ) + timedelta(minutes=LATE_ALARM_MIN)
    return wake_dt is not None and wake_dt > cap


def bedtime_anchor(wake_date, shift_dates, cal):
    """What compute_bedtime counts back from. Counting back from a 2:45 PM alarm
    would put bedtime near dawn, so late alarms use the day-off bedtime instead."""
    wake_dt, reason, fixed = wake_for_day(wake_date, shift_dates, cal)
    if late_alarm(wake_dt, wake_date):
        return None, "flexible", False
    return wake_dt, reason, fixed


ps.wake_for_day = bedtime_anchor  # compute_bedtime looks this up at call time


def iso(d):
    return d.isoformat(timespec="minutes") if d else None


def site_of(label):
    parts = (label or "").split()
    return " ".join(parts[:-1]) if len(parts) > 1 else ""


def spans(shift_dates):
    return ps.shift_spans(shift_dates)


def calc_now(t, shift_dates):
    """preshift_sleep.upcoming_sleep treats any active shift ending >= 03:00
    as a night shift, so during a day shift it targets the wrong wake date.
    Step past same-day shifts before asking the engine."""
    for st, en, s in spans(shift_dates):
        if st <= t < en and en.date() == st.date():
            t = en + timedelta(minutes=1)
    return t


def apply_floor(target, shift_dates):
    """Bedtime can never fall inside a shift or within 2h of its end.
    (preshift_sleep only floors against shifts that END before the target,
    so a 4p-2a shift with an early computed target slipped through.)"""
    changed = None
    for st, en, s in spans(shift_dates):
        floor = en + timedelta(minutes=ps.SETTLE_MIN)
        if st <= target < floor:
            target, changed = floor, f"floor: 2h after shift end {ps.fmt_t(en)}"
    return target, changed


def finish(entry, target, wake, fixed, need_h):
    entry["bedtime"] = iso(target)
    entry["caffeine_cutoff"] = iso(target - timedelta(hours=8))
    entry["wake"] = iso(wake)
    entry["wake_kind"] = "fixed" if fixed else "estimated"
    entry["need_h"] = round(need_h, 2) if need_h else None
    latest, under6, expected = None, False, None
    if wake:
        expected = (wake - target).total_seconds() / 3600 - ps.FALL_ASLEEP_MIN / 60
        if fixed:
            latest = wake - timedelta(hours=ps.LATEST_SLEEP_H, minutes=ps.FALL_ASLEEP_MIN)
            if target > latest:
                latest, under6 = None, True
    entry["latest"] = iso(latest)
    entry["under6"] = under6
    entry["expected_h"] = round(expected, 2) if expected is not None else None
    entry["no_sleep_possible"] = bool(expected is not None and expected <= 0)
    return entry


def finish_late(entry, target, alarm, reason, need_h):
    """Evening or night shift: "wake" is the alarm, "sleep_end" is when sleep
    should be done by itself. Sleep length is counted to sleep_end."""
    end = min(target + timedelta(hours=need_h, minutes=ps.FALL_ASLEEP_MIN), alarm)
    finish(entry, target, end, False, need_h)
    entry.update({"wake": iso(alarm), "wake_kind": "fixed", "wake_reason": reason,
                  "sleep_end": iso(end), "under6": entry["expected_h"] < ps.LATEST_SLEEP_H})
    return entry


def normal_sleep(now_d, rows, sync_iso, series, shift_dates, cal, wake_date):
    bt = ps.compute_bedtime(now_d, rows, sync_iso, series, shift_dates, cal)
    if bt["wake_date"] != wake_date:
        return None
    entry = {"wake_date": str(wake_date), "kind": "normal",
             "wake_reason": bt["reason"], "changes": list(bt["changes"])}
    if not bt["target"]:
        entry.update({"bedtime": None, "error": "no sleep-need data"})
        return entry
    target, ch = apply_floor(bt["target"], shift_dates)
    if ch:
        entry["changes"].append(ch)
    alarm, reason, _ = wake_for_day(wake_date, shift_dates, cal)
    if late_alarm(alarm, wake_date):
        return finish_late(entry, target, alarm, reason, bt["need_h"])
    wake = bt["wake_dt"] if bt["fixed"] else bt["wake_est"]
    if not bt["fixed"] and wake and wake < target + timedelta(hours=1):
        cap = datetime.combine(wake_date, time(11, 0), tzinfo=TZ)
        wake = min(target + timedelta(hours=bt["need_h"], minutes=ps.FALL_ASLEEP_MIN), cap)
    return finish(entry, target, wake, bt["fixed"], bt["need_h"])


def post_night_sleep(now, rows, shift_dates, cal, wake_date):
    """Daytime recovery sleep after a shift ending >= 03:00 on wake_date."""
    night = None
    for st, en, s in spans(shift_dates):
        if en.date() == wake_date and st.date() < wake_date and en.hour >= 3:
            night = (st, en, s)
    if not night:
        return None
    st, en, label = night
    debt_h, _ = ps.debt14(rows, now.date())
    need_h, _, _ = ps.needed_next(rows, now.date(), debt_h)
    habit = ps.habit_stats(rows, shift_dates, now.date(), True)
    entry = {"wake_date": str(wake_date), "kind": "post_night",
             "wake_reason": f"after {label}", "changes": []}
    target = en + timedelta(minutes=ps.SETTLE_MIN)
    if habit.get("postnight_onset_min") is not None:
        h = datetime.combine(en.date(), time(0, 0), tzinfo=TZ) + \
            timedelta(minutes=habit["postnight_onset_min"])
        if h > target:
            target = h
            entry["changes"].append(f"post-night habit onset, n={habit['n_postnight']}")
    if not need_h:
        entry.update({"bedtime": iso(target), "error": "no sleep-need data"})
        return entry
    est = target + timedelta(hours=need_h, minutes=ps.FALL_ASLEEP_MIN)
    fixed_wake = None
    for st2, en2, s2 in spans(shift_dates):
        cand = st2 - timedelta(minutes=lead_for(wake_date))
        if st2.date() == wake_date and cand > target and (fixed_wake is None or cand < fixed_wake[0]):
            fixed_wake = (cand, f"shift {ps.fmt_t(st2)}")
    if fixed_wake and fixed_wake[0] <= est:
        entry["wake_reason"] = fixed_wake[1]
        return finish(entry, target, fixed_wake[0], True, need_h)
    if fixed_wake:  # another shift tonight: sleep ends by itself, alarm is the backstop
        return finish_late(entry, target, fixed_wake[0], fixed_wake[1], need_h)
    return finish(entry, target, est, False, need_h)


def roster_spans(roster, d):
    """All roster entries starting on date d: (start, end, label, name)."""
    out = []
    for e in roster.get(str(d)) or []:
        label = e.get("shift") or e.get("full_shift") or ""
        pt = ps.parse_shift(label)
        if not pt:
            continue
        st = datetime(d.year, d.month, d.day, pt[0], 0, tzinfo=TZ)
        en = datetime(d.year, d.month, d.day, pt[1], 0, tzinfo=TZ)
        if en <= st:
            en += timedelta(days=1)
        out.append((st, en, label, str(e.get("name", ""))))
    return out


def coworkers(roster, st, en):
    """Everyone whose shift overlaps mine (same day, plus the previous night's crew)."""
    out = []
    for d in (st.date() - timedelta(days=1), st.date(), st.date() + timedelta(days=1)):
        for s2, e2, label, name in roster_spans(roster, d):
            me = name.startswith(ps.V_PREFIX)
            if me and s2 != st:
                continue  # only this shift of mine, not neighbouring ones
            ov = (min(en, e2) - max(st, s2)).total_seconds() / 60
            if ov > 0:
                out.append({"name": name, "label": label, "site": site_of(label),
                            "start": iso(s2), "end": iso(e2), "overlap_min": int(ov), "self": me})
    out.sort(key=lambda x: x["start"])
    return out


def v_shifts_ahead(now, shift_dates, days):
    out = []
    lo, hi = now - timedelta(hours=24), now + timedelta(days=days)
    try:
        roster = ps.load_shifts_json()
    except Exception:
        roster = {}
    for st, en, s in spans(shift_dates):
        if lo <= st <= hi:
            crosses = en.date() > st.date()
            out.append({"date": str(st.date()), "label": s, "site": site_of(s),
                        "start": iso(st), "end": iso(en), "crosses_midnight": crosses,
                        "night": crosses and ps.hm(en) >= ps.NIGHT_END_MIN,
                        "coworkers": coworkers(roster, st, en)})
    out.sort(key=lambda x: x["start"])
    return out


def naps(now, shift_dates, days):
    out = []
    for st, en, s in spans(shift_dates):
        if not (now - timedelta(hours=8) <= st <= now + timedelta(days=days)):
            continue
        crosses = en.date() > st.date()
        night = crosses and ps.hm(en) >= ps.NIGHT_END_MIN
        if night and not ps.is_night_on(str(st.date() - timedelta(days=1)), shift_dates):
            out.append({"shift_start": iso(st), "label": s,
                        "notify_at": iso(st - timedelta(hours=7)),
                        "window_start": iso(st - timedelta(hours=6)),
                        "window_end": iso(st - timedelta(hours=4))})
    return out


def preshift(now, rows, sync_iso, shift_dates):
    out = []
    for sh in ps.v_shift_list(now):
        if sh.get("bad") or not (now - timedelta(minutes=30) <= sh["start"] <= now + timedelta(hours=PRESHIFT_HORIZON_H)):
            continue
        item = {"shift_start": iso(sh["start"]), "label": sh["str"],
                "notify_at": iso(sh["start"] - timedelta(minutes=30))}
        try:
            item["lines"] = ps.build_message(sh, rows, sync_iso, now)
            habit = ps.habit_stats(rows, shift_dates, sh["date"], sh["night"])
            ew = ps.est_wake_for_staleness(sh, rows.get(sh["date"].isoformat()), habit["wake_min"])
            stale, _ = ps.sync_is_stale(sync_iso, ew)
            if now >= ew.replace(tzinfo=TZ):
                item["sync_stale"] = stale
                item["sync_nudge_at"] = iso(sh["start"] - timedelta(minutes=60))
        except Exception as e:
            item["lines"] = ps.build_failure_message(sh, str(e))
        out.append(item)
    return out


def recovery(now, rows):
    """Last night, 14-day debt, HRV vs Garmin baseline, 14-day series for sparklines."""
    if not rows:
        return None
    end = now.date()
    last = None
    for i in range(0, 3):
        r = rows.get(str(end - timedelta(days=i)))
        if r and r.get("has_sleep"):
            last = r
            break
    debt_h, debt_n = ps.debt14(rows, end)
    need_h, _, _ = ps.needed_next(rows, end, debt_h)
    series = []
    for i in range(13, -1, -1):
        d = str(end - timedelta(days=i))
        r = rows.get(d) or {}
        series.append({"date": d, "sleep_h": r.get("sleep_total_h"),
                       "hrv": r.get("hrv_lastnight"), "score": r.get("score")})
    out = {"debt_h": round(debt_h, 2), "debt_nights": debt_n,
           "need_h": round(need_h, 2) if need_h else None, "series": series}
    if last:
        base = last.get("hrv_baseline") or []
        out.update({
            "last_date": last.get("date"),
            "last_sleep_h": last.get("sleep_total_h"),
            "last_score": last.get("score"),
            "last_score_class": ps.score_class(last.get("score"), rows, end),
            "hrv": last.get("hrv_lastnight"),
            "hrv_status": last.get("hrv_status"),
            "hrv_base_lo": base[0] if len(base) == 2 else None,
            "hrv_base_hi": base[1] if len(base) == 2 else None,
            "rhr": last.get("rhr"),
        })
    return out


def build(now, cache_file=None, bb_file=None):
    plan = {"schema": SCHEMA, "generated": iso(now), "tz": "America/New_York",
            "wake_lead_min": WAKE_LEAD_MIN, "lead_overrides": dict(sorted(LEAD_OVERRIDES.items())),
            "errors": [], "sleeps": [], "naps": [], "preshift": [], "shifts": []}
    try:
        shift_dates = ps.all_v_shift_dates()
    except Exception as e:
        plan["errors"].append(f"shifts.json unreadable: {e}")
        return plan
    cal = ps.load_school_cal()
    try:
        if cache_file:
            with open(cache_file) as f:
                c = json.load(f)
            rows = {r["date"]: r for r in c["days"] if r["date"] <= str(now.date())}
            sync_iso = c.get("sync_iso")
        else:
            rows, sync_iso = ps.get_cached_data(now)
    except Exception as e:
        rows, sync_iso = {}, None
        plan["errors"].append(f"Garmin pull failed: {str(e)[:160]}")
    try:
        if bb_file:
            with open(bb_file) as f:
                series = json.load(f).get("series") or {}
        else:
            series = ps.bb_series(now)
    except Exception:
        series = {}
    plan["garmin_sync"] = sync_iso
    stale = True
    if sync_iso:
        try:
            s = datetime.fromisoformat(str(sync_iso))
            s = s if s.tzinfo else s.replace(tzinfo=TZ)
            stale = (now - s) > timedelta(hours=4)
        except ValueError:
            pass
    plan["garmin_stale"] = stale

    d0, _ = ps.upcoming_sleep(calc_now(now, shift_dates), shift_dates)
    # The engine moves on to tomorrow at noon. Keep today in the plan while its shift
    # alarm is still ahead, or the app would cancel a 2:45 PM alarm at noon.
    today = now.date()
    alarm, _, _ = wake_for_day(today, shift_dates, cal)
    if d0 > today and alarm and alarm > now:
        try:
            if ps.overnight_before(today, shift_dates):
                e = post_night_sleep(now, rows, shift_dates, cal, today)
            else:
                prev = datetime.combine(today - timedelta(days=1), time(16, 0), tzinfo=TZ)
                e = normal_sleep(calc_now(prev, shift_dates), rows, sync_iso, {}, shift_dates, cal, today)
            if e:
                e["provisional"] = False
                plan["sleeps"].append(e)
        except Exception as ex:
            plan["errors"].append(f"{today}: {type(ex).__name__}: {ex}")
    for i in range(DAYS_AHEAD):
        wd = d0 + timedelta(days=i)
        try:
            if ps.overnight_before(wd, shift_dates):
                e = post_night_sleep(now, rows, shift_dates, cal, wd)
            else:
                now_d = now if i == 0 else datetime.combine(wd - timedelta(days=1), time(16, 0), tzinfo=TZ)
                now_d = calc_now(now_d, shift_dates)
                e = normal_sleep(now_d, rows, sync_iso, series if i == 0 else {},
                                 shift_dates, cal, wd)
            if e:
                e["provisional"] = i > 0
                plan["sleeps"].append(e)
        except Exception as ex:
            plan["errors"].append(f"{wd}: {type(ex).__name__}: {ex}")

    plan["shifts"] = v_shifts_ahead(now, shift_dates, DAYS_AHEAD)
    plan["naps"] = naps(now, shift_dates, DAYS_AHEAD)
    plan["preshift"] = preshift(now, rows, sync_iso, shift_dates)
    try:
        plan["recovery"] = recovery(now, rows)
    except Exception as ex:
        plan["errors"].append(f"recovery: {type(ex).__name__}: {ex}")
    try:
        plan["coverage_end"] = max(shift_dates)
    except ValueError:
        plan["coverage_end"] = None
    return plan


def parse_overrides(text):
    out = {}
    for part in (text or "").split(","):
        try:
            d, m = part.split(":")
            datetime.strptime(d, "%Y-%m-%d")
            out[d] = max(15, min(240, int(m)))
        except ValueError:
            continue
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--now")
    ap.add_argument("--stdout", action="store_true")
    ap.add_argument("--cache-file", help="read Garmin rows from this file (testing)")
    ap.add_argument("--bb-file", help="read Body Battery series from this file (testing)")
    ap.add_argument("--wake-lead", type=int, help="minutes to wake before a shift (default 75)")
    ap.add_argument("--lead-overrides", help="per-day leads: 2026-12-23:60,2026-12-24:120")
    a = ap.parse_args()
    global WAKE_LEAD_MIN
    if a.wake_lead:
        WAKE_LEAD_MIN = max(15, min(240, a.wake_lead))
    LEAD_OVERRIDES.update(parse_overrides(a.lead_overrides))
    now = datetime.fromisoformat(a.now).replace(tzinfo=TZ) if a.now else datetime.now(TZ)
    plan = build(now, a.cache_file, a.bb_file)
    text = json.dumps(plan, indent=1)
    if a.stdout:
        print(text)
        return
    os.makedirs(OUT_DIR, exist_ok=True)
    tmp = OUT_FILE + ".tmp"
    with open(tmp, "w") as f:
        f.write(text)
    os.chmod(tmp, 0o600)
    os.replace(tmp, OUT_FILE)


if __name__ == "__main__":
    main()
