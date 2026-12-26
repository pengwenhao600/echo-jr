"""Change the switch and dates in holiday.json. Used by the GitHub Actions button."""
import json
import os
import re
import sys


def date(value):
    m = re.fullmatch(r"(?:(\d{4})-)?(\d{1,2})-(\d{1,2})", value)
    if not m or not (1 <= int(m[2]) <= 12 and 1 <= int(m[3]) <= 31):
        sys.exit(f"Bad date: {value!r}. Write MM-DD or YYYY-MM-DD.")
    md = f"{int(m[2]):02d}-{int(m[3]):02d}"
    return f"{m[1]}-{md}" if m[1] else md


with open("holiday.json", encoding="utf-8") as f:
    data = json.load(f)

switch = os.environ.get("SWITCH", "auto")
if switch not in ("auto", "on", "off"):
    sys.exit("switch must be auto, on or off")
data["switch"] = switch
for key, env in (("from", "FROM_DATE"), ("to", "TO_DATE")):
    value = os.environ.get(env, "").strip()
    if value:  # empty = keep the old date
        data[key] = date(value)

with open("holiday.json", "w", encoding="utf-8") as f:
    json.dump(data, f, ensure_ascii=False, indent=2)
    f.write("\n")
print(data["switch"], data.get("from"), data.get("to"))
