# Echo holiday effects

The Echo app reads `holiday.json` from this repository.

## Change the switch or the dates

Open the **Actions** tab → **Holiday switch** → **Run workflow**, then choose:

- `switch`: `auto` (by date), `on` (show now), `off` (never show)
- `from` / `to`: `12-25` (every year) or `2027-12-25` (only once). Leave empty to keep the old date.

You can also edit `holiday.json` directly on GitHub.

## Rules

- The repository must be **public**, and the branch must be `main`.
- A range can cross the new year: `12-24` to `01-02`.
- The app checks when you open it or come back to it. GitHub can take about 5 minutes to update.
  If the phone cannot reach GitHub, the app uses a mirror, which can take many hours.
- Only `"effect": "snow"` works in this app version.
