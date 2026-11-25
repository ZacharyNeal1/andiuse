import subprocess
import json
import sys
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

def run_adb(cmd):
    full_cmd = ["adb", "-s", DEVICE, "shell", f"run-as com.nealware.andiuse {cmd}"]
    res = subprocess.run(full_cmd, capture_output=True, text=True, encoding="utf-8", errors="replace")
    return res.stdout or ""

target = sys.argv[1] if len(sys.argv) > 1 else None
files = run_adb("ls -t files/andiuse-tasks").strip().split()
if not files:
    print("No task files found")
    sys.exit(0)

if target:
    matched = [f for f in files if target in f]
    latest = matched[0] if matched else files[0]
else:
    latest = files[0]

print(f"Inspecting task file: {latest}")

content = run_adb(f"cat files/andiuse-tasks/{latest}")
try:
    data = json.loads(content)
except Exception as e:
    print(f"Error parsing JSON: {e}")
    print(content[:500])
    sys.exit(1)

print(f"Prompt: {data.get('prompt')}")
print(f"Status: {data.get('status')}")
print(f"Result: {data.get('result')}")
print(f"Planning requests: {data.get('planningRequests')}")
print("--- LOG ENTRIES ---")
for entry in data.get("log", []):
    print(f"[{entry.get('category')}] ({entry.get('elapsedMs')}ms) {entry.get('message')}")

print("--- STEPS ---")
for step in data.get("steps", []):
    action = step.get("action", {})
    print(f"Step {step.get('step')}: {action.get('kind')} - {action.get('message')} (status: {step.get('status')})")
