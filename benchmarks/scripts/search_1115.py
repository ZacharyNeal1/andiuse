from pathlib import Path

with open(Path(__file__).resolve().parents[1] / 'artifacts' / 'logcat_since_1115.txt', 'r', encoding='utf-16', errors='ignore') as f:
    lines = f.readlines()

print("Lines mentioning andiuse:")
for idx, line in enumerate(lines):
    if 'andiuse' in line.lower():
        print(f"[{idx}] {line.strip()}")
