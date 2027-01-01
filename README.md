# Sleep Planner

Shift-aware sleep and recovery planner for Android (GrapheneOS, Pixel 9).

The phone app does not do any sleep math. The Hermes host builds the plan from
`shifts.json` and Garmin data using the same engine as `preshift_sleep.py`,
and the app fetches it over the VPN, caches it, and schedules:

- Wake alarm (alarm stream, rings through Do Not Disturb). On a day with a shift it is
  75 min before the shift (adjustable, per day in 5 min steps). Days off, school days included,
  have no alarm until one is set by hand for that day; any time can be picked, up to a week ahead.
  If the alarm is after 11:00 AM, bedtime follows the usual day-off bedtime instead of counting
  back from the alarm. Shift alarms do not need Garmin data.
- Home-screen widget "Shift and sleep": next shift countdown, bed / wake / caffeine, 24 h timeline
- Notifications: caffeine cutoff, bedtime (90 min ahead, re-sent if it moves 30+ min),
  lights off at bedtime, nap before the first night of a run, pre-shift summary
  30 min before each shift, Garmin sync nudge, schedule-coverage warning

The cached plan keeps alarms working with the VPN off.

## Server (Hermes host)

Files in `server/` go in `~/.hermes/scripts/` next to `preshift_sleep.py`.

```
sleep_plan_export.py   builds ~/.hermes/sleep-plan/plan.json
sleep_plan_server.py   serves it on port 8010 with a bearer token
sleep-plan.service     systemd user unit
```

Install:

```
mkdir -p ~/.config/systemd/user
cp ~/.hermes/scripts/sleep-plan.service ~/.config/systemd/user/
systemctl --user daemon-reload
systemctl --user enable --now sleep-plan
sudo loginctl enable-linger $USER
sudo firewall-cmd --permanent --add-port=8010/tcp && sudo firewall-cmd --reload
cat ~/.hermes/sleep-plan/token
```

Hermes can read the current plan from `~/.hermes/sleep-plan/plan.json`, or run
`python3 ~/.hermes/scripts/sleep_plan_export.py --stdout`.

## App

Built by GitHub Actions on every push to `main`. Signed releases appear under
Releases once the `KEYSTORE_B64` and `KEYSTORE_PASSWORD` repository secrets are set.
Install and update with Obtainium using this repo's URL.
