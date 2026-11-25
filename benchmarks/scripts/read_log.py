import subprocess
import json
import sys

res = subprocess.run(
    ["adb", "-s", "52121FDAP00102", "shell", f"run-as com.nealware.andiuse cat files/andiuse-tasks/{sys.argv[1]}.json"],
    capture_output=True, text=True, encoding="utf-8", errors="replace"
)
d = json.loads(res.stdout)
print("Status:", d.get("status"))
print("Result:", d.get("result"))
print("Log entries (last 25):")
for x in d.get("log", [])[-25:]:
    print(f"[{x.get('category')}] ({x.get('elapsedMs')}ms) {x.get('message')}")
