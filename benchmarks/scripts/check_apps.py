import json
import subprocess

def run_adb(cmd):
    full_cmd = ["adb", "-s", "52121FDAP00102", "shell", f"run-as com.nealware.andiuse {cmd}"]
    res = subprocess.run(full_cmd, capture_output=True, text=True, encoding="utf-8", errors="replace")
    return res.stdout or ""

content = run_adb("cat files/andiuse-tasks/5d84e2ee-b32b-422e-a2fc-fd658cb0c471.json")
data = json.loads(content)
print("Step 0 keys:", data["steps"][0].keys())
