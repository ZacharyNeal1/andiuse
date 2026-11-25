from pathlib import Path

_logcat = Path(__file__).resolve().parents[1] / 'artifacts' / 'logcat_recent.txt'
for enc in ['utf-16', 'utf-8', 'cp1252']:
    try:
        with open(_logcat, 'r', encoding=enc) as f:
            lines = f.readlines()
        if len(lines) > 10:
            print(f"Read with {enc}: {len(lines)} lines")
            break
    except Exception:
        continue

for idx, line in enumerate(lines):
    line_lower = line.lower()
    if 'andiuse' in line_lower or 'nealware' in line_lower:
        print(f"ANDIUSE [{idx}]: {line.strip()}")
    elif 'fatal' in line_lower or 'exception' in line_lower:
        if 'andiuse' in line_lower or 'nealware' in line_lower:
            print(f"CRASH [{idx}]: {line.strip()}")
