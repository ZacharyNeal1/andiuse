import subprocess
import time
import json
import sys
import os
from pathlib import Path

TMP_DIR = Path(__file__).resolve().parents[1] / "tmp"

sys.stdout.reconfigure(encoding='utf-8')

def ensure_device():
    res = subprocess.run(["adb", "devices"], capture_output=True, text=True)
    if "emulator-5554\tdevice" in res.stdout:
        return "emulator-5554"
    for line in res.stdout.splitlines():
        if "\tdevice" in line and not line.startswith("adb-52121FDAP00102"):
            return line.split("\t")[0].strip()
    return "emulator-5554"

DEVICE = ensure_device()
prompt = sys.argv[1] if len(sys.argv) > 1 else "delete 2 of my earliest inactive alarms"

def run_adb(cmd):
    full_cmd = ["adb", "-s", DEVICE, "shell", f"run-as com.nealware.andiuse {cmd}"]
    res = subprocess.run(full_cmd, capture_output=True, text=True, encoding="utf-8", errors="replace")
    return res.stdout or ""

print(f"=== Starting task: '{prompt}' ===")

# Get existing task files
initial_files = set(run_adb("ls -t files/andiuse-tasks").strip().split())
print(f"Existing tasks on device: {len(initial_files)}")

# Enforce manual brightness 5
subprocess.run(["adb", "-s", DEVICE, "shell", "settings put system screen_brightness_mode 0; settings put system screen_brightness 5"])

# Pass prompt safely via pushed prompt file to avoid shell quote mangling
TMP_DIR.mkdir(parents=True, exist_ok=True)
with open(TMP_DIR / "prompt.txt", "w", encoding="utf-8") as f:
    f.write(prompt)
subprocess.run(["adb", "-s", DEVICE, "push", str(TMP_DIR / "prompt.txt"), "/data/local/tmp/prompt.txt"], capture_output=True)
res = subprocess.run(["adb", "-s", DEVICE, "shell", "/data/local/tmp/run_task.sh"], capture_output=True, text=True, encoding="utf-8", errors="replace")
print("Launch output:", res.stdout.strip(), res.stderr.strip())

# Wait for new task to appear
target_task = None
for _ in range(30):
    time.sleep(1)
    current_files = run_adb("ls -t files/andiuse-tasks").strip().split()
    new_files = [f for f in current_files if f not in initial_files and f.endswith(".json")]
    if new_files:
        target_task = new_files[0]
        break

if not target_task:
    print("Error: No new task file was created within 15 seconds.")
    sys.exit(1)

print(f"Tracking new task: {target_task}")

seen_logs = set()
seen_steps = set()

for i in range(90):
    cmd_inspect = ["python", "inspect_task.py", target_task]
    res_inspect = subprocess.run(cmd_inspect, capture_output=True, text=True, encoding='utf-8', errors='replace')
    out = res_inspect.stdout or ""
    
    # Check lines
    for line in out.splitlines():
        if line.startswith("[") and line not in seen_logs:
            print(line)
            seen_logs.add(line)
        elif line.startswith("Step ") and line not in seen_steps:
            print(f">>> {line}")
            seen_steps.add(line)
        elif line.startswith("Status: "):
            status = line.split("Status: ")[1].strip()
            if status in ["completed", "failed", "stopped"]:
                print(f"\nFINAL STATUS for {target_task}: {status}")
                print("\n--- FULL SUMMARY ---")
                print(out)
                sys.exit(0 if status == "completed" else 1)
                
    time.sleep(2)

print(f"Timed out waiting for task {target_task} completion.")
sys.exit(1)
