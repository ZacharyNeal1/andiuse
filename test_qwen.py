import subprocess
import time

prompt = """<|im_start|>system
You are Andiuse, an autonomous Android assistive agent.
<|im_end|>
<|im_start|>user
Available Tools:
  launch_app(app_name: String)
  tap(node_id: Int)
  type_text(node_id: Int, text: String, submit: Boolean)
  scroll(direction: "UP"|"DOWN")

RULES & INSTRUCTIONS:
1. APP STATE: Check 'Active Package'. If target app is already open, do not launch_app.
2. EXPAND BEFORE ACTION: In list-based apps (alarms, emails), action buttons like Delete are hidden while items are collapsed. You MUST FIRST tap that item's Row ID to open/expand it.
3. Once Delete is visible, tap its ID.
4. Finish when goal is achieved.

USER GOAL:
delete 2 of my earliest inactive alarms

CURRENT PERCEPTION TREE:
Active Package: com.google.android.deskclock
Keyboard: HIDDEN
Interactive Elements:
[ID: 18] List Item (tap to expand/open): "Alarm Not scheduled 1:00 AM Alarm is currently disabled. | Not scheduled | 1:00 AM | 1:00 AM alarm"
[ID: 25] List Item (tap to expand/open): "Alarm Not scheduled 1:05 AM Alarm is currently disabled. | Not scheduled | 1:05 AM | 1:05 AM alarm"
[ID: 32] List Item (tap to expand/open): "Alarm Not scheduled 1:20 AM Alarm is currently disabled. | Not scheduled | 1:20 AM | 1:20 AM alarm"
[ID: 53] Button "Add alarm"

Respond with ONLY the single next action tool call to execute (e.g. tap(ID), scroll("DOWN"), or launch_app("...")):
<|im_end|>
<|im_start|>assistant
"""

cmd = [
    r".\llama-win\llama-cli.exe",
    "-m", r".\models\qwen2.5-coder-3b-instruct-q4_k_m.gguf",
    "-p", prompt,
    "-n", "32",
    "--temp", "0.1",
    "-no-cnv"
]

t0 = time.time()
res = subprocess.run(cmd, capture_output=True, text=True)
elapsed = time.time() - t0

print(f"Elapsed: {elapsed:.2f}s")
print("STDOUT:\n", res.stdout)
if res.stderr:
    # Print timing info from stderr
    for line in res.stderr.splitlines():
        if "eval time" in line or "load time" in line:
            print("INFO:", line)
