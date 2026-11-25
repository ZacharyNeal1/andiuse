import subprocess
import time
import json
import sys
import os
import re

sys.stdout.reconfigure(encoding='utf-8')
from pathlib import Path

# Layout: artifacts/ (repo-native evidence), traces/ (app task traces),
# reports/ (generated markdown), tmp/ (scratch files pushed to device)
ROOT_DIR = Path(__file__).resolve().parents[1]
TMP_DIR = ROOT_DIR / "tmp"
TRACES_DIR = ROOT_DIR / "traces"
REPORTS_DIR = ROOT_DIR / "reports"
for _d in (TMP_DIR, TRACES_DIR, REPORTS_DIR):
    _d.mkdir(parents=True, exist_ok=True)

DEVICE = "52121FDAP00102"

BENCHMARKS = [
    {
        "id": 1,
        "name": "Benchmark 1: Walled-Garden Social Messaging",
        "prompt": "text josh on instagram, text him 'meow'",
        "target_latency_ms": 4500,
        "success_criteria": [
            "Launches Instagram (com.instagram.android)",
            "Navigates to Direct Messages / Search",
            "Locates contact matching 'josh'",
            "Enters chat and transmits 'meow'",
            "Latency Target: <= 4.5 seconds total"
        ]
    },
    {
        "id": 2,
        "name": "Benchmark 2: OS System Logic & Multi-Item Evaluation",
        "prompt": "delete 2 of my earliest inactive alarms",
        "target_latency_ms": 5000,
        "success_criteria": [
            "Opens Clock app (com.google.android.deskclock)",
            "Filters inactive alarms (checked == false)",
            "Sorts by earliest time of day",
            "Deletes exactly 2 inactive alarms",
            "Reflex auto-confirms modal dialogs if needed",
            "Latency Target: <= 5.0 seconds total"
        ]
    },
    {
        "id": 3,
        "name": "Benchmark 3: Web-App / Educational Information Extraction",
        "prompt": "go to notebook lm and see what i need to do for each of my classes this upcoming week",
        "target_latency_ms": 6500,
        "success_criteria": [
            "Opens Chrome or NotebookLM shortcut (notebooklm.google.com)",
            "Accesses course notebooks / study guides",
            "Synthesizes upcoming tasks/assignments into final response text",
            "Latency Target: <= 6.5 seconds total"
        ]
    }
]

def adb_shell(cmd):
    full_cmd = ["adb", "-s", DEVICE, "shell", cmd]
    res = subprocess.run(full_cmd, capture_output=True, text=True, encoding="utf-8", errors="replace")
    return res.stdout.strip() if res.stdout else ""

def ensure_device_ready():
    res = subprocess.run(["adb", "devices"], capture_output=True, text=True)
    if DEVICE not in res.stdout:
        print(f"Error: Target device {DEVICE} not found in adb devices!")
        print(res.stdout)
        sys.exit(1)
    
    # Wake up device, unlock, set screen brightness
    adb_shell("input keyevent KEYCODE_WAKEUP")
    adb_shell("wm dismiss-keyguard")
    adb_shell("settings put system screen_brightness_mode 0; settings put system screen_brightness 10")
    # Bring Andiuse to foreground
    adb_shell("am start -n com.nealware.andiuse/.AdbMainActivity")
    time.sleep(1)

def get_task_files():
    out = adb_shell("ls -1 /sdcard/Android/data/com.nealware.andiuse/files/tasks 2>/dev/null")
    files = [f.strip() for f in out.splitlines() if f.strip().endswith(".json")]
    if not files:
        out2 = adb_shell("run-as com.nealware.andiuse ls -1 files/tasks 2>/dev/null")
        files = [f.strip() for f in out2.splitlines() if f.strip().endswith(".json")]
    return set(files)

def read_task_json(filename):
    content = adb_shell(f"cat /sdcard/Android/data/com.nealware.andiuse/files/tasks/{filename} 2>/dev/null")
    if not content or not content.startswith("{"):
        content = adb_shell(f"run-as com.nealware.andiuse cat files/tasks/{filename} 2>/dev/null")
    if not content or not content.startswith("{"):
        return None
    try:
        return json.loads(content)
    except Exception:
        return None

def run_benchmark(benchmark):
    print("\n" + "="*80)
    print(f"RUNNING: {benchmark['name']}")
    print(f"Prompt: \"{benchmark['prompt']}\"")
    print(f"Latency Target: <= {benchmark['target_latency_ms']} ms")
    print("="*80)

    ensure_device_ready()
    initial_files = get_task_files()

    # Clear logcat buffer for clean real-time log capture
    subprocess.run(["adb", "-s", DEVICE, "logcat", "-c"], capture_output=True)

    # Start non-blocking logcat process to monitor Andiuse
    logcat_proc = subprocess.Popen(
        ["adb", "-s", DEVICE, "logcat", "-v", "time", "-s", "Andiuse:I", "Andiuse:D", "Andiuse:E"],
        stdout=subprocess.PIPE,
        stderr=subprocess.DEVNULL,
        text=True,
        encoding="utf-8",
        errors="replace"
    )

    # Write prompt to temp file and push
    prompt_path = TMP_DIR / "prompt.txt"
    with open(prompt_path, "w", encoding="utf-8") as f:
        f.write(benchmark["prompt"])
    subprocess.run(["adb", "-s", DEVICE, "push", str(prompt_path), "/data/local/tmp/prompt.txt"], capture_output=True)

    # Launch task
    t_start = time.time()
    launch_res = adb_shell("/data/local/tmp/run_task.sh")
    print(f"[LAUNCH] {launch_res}")

    target_file = None
    poll_start = time.time()
    max_timeout = 65.0 # Max wait per task

    # Monitor and watch for completion / new file
    while time.time() - poll_start < max_timeout:
        current_files = get_task_files()
        new_files = [f for f in current_files if f not in initial_files]
        if new_files:
            target_file = new_files[0]
            data = read_task_json(target_file)
            if data and data.get("finalStatus") in ["COMPLETE", "FAILED", "TIMEOUT", "STOPPED"]:
                break

        time.sleep(0.5)

    # Terminate logcat process
    logcat_proc.terminate()
    try:
        logcat_out, _ = logcat_proc.communicate(timeout=2)
    except Exception:
        logcat_proc.kill()
        logcat_out = ""

    # Print relevant logcat entries
    if logcat_out:
        print("\n--- Execution Telemetry Log ---")
        for line in logcat_out.splitlines():
            if any(k in line for k in ["[TASK", "[STEP", "[GEAR", "[REFLEX", "[LLM", "[ACTION", "[JOURNAL", "[TIMING"]):
                print(f"  {line.strip()}")

    if not target_file:
        current_files = get_task_files()
        new_files = [f for f in current_files if f not in initial_files]
        if new_files:
            target_file = new_files[0]

    if not target_file:
        print(f"ERROR: No new task trace created for {benchmark['name']} within {max_timeout}s.")
        return {
            "id": benchmark["id"],
            "name": benchmark["name"],
            "prompt": benchmark["prompt"],
            "durationMs": int((time.time() - t_start) * 1000),
            "targetLatencyMs": benchmark["target_latency_ms"],
            "withinLatency": False,
            "finalStatus": "FAILED",
            "resultMessage": "Task trace file never appeared",
            "reflexHits": 0,
            "llmTurns": 0,
            "totalTurns": 0,
            "modelsUsed": {},
            "accuracy": "FAIL (No trace)",
            "tracePath": "N/A",
            "timingsSummary": {}
        }

    task_data = read_task_json(target_file) or {}
    duration_ms = task_data.get("durationMs", int((time.time() - t_start) * 1000))
    final_status = task_data.get("finalStatus", "UNKNOWN")
    result_msg = task_data.get("resultMessage", "")
    turns = task_data.get("turns", [])

    print(f"\n[TRACE] Loaded trace: {target_file}")
    print(f"[STATUS] Final Status: {final_status}")
    print(f"[RESULT] {result_msg}")
    print(f"[DURATION] {duration_ms} ms")

    # Analyze reflex hits & model usage
    reflex_hits = 0
    llm_turns = 0
    models_used = {"FAST_LITE": 0, "SMART_FLASH": 0}

    print("\n--- Turn Analysis ---")
    for turn in turns:
        step_num = turn.get("step", 1)
        timings = turn.get("timings", {})
        llm_ms = timings.get("llmMs", 0)
        settle_ms = timings.get("settleMs", 0)
        percept_ms = timings.get("perceptionMs", 0)
        action_ms = timings.get("actionMs", 0)
        total_ms = timings.get("turnTotalMs", 0)
        scratchpad = turn.get("scratchpad", "")
        
        is_reflex = llm_ms == 0 or "Reflex" in scratchpad
        if is_reflex:
            reflex_hits += 1
            print(f"  Turn {step_num:02d} ⚡ [REFLEX]: Settle={settle_ms}ms, Percept={percept_ms}ms, LLM=0ms, Act={action_ms}ms | Reason: {scratchpad}")
        else:
            llm_turns += 1
            has_screenshot = "screenshotBase64" in turn
            model_tag = "SMART_FLASH" if (step_num == 1 or has_screenshot) else "FAST_LITE"
            models_used[model_tag] = models_used.get(model_tag, 0) + 1
            print(f"  Turn {step_num:02d} 🧠 [{model_tag}]: Total={total_ms}ms (LLM={llm_ms}ms, Percept={percept_ms}ms, Settle={settle_ms}ms, Act={action_ms}ms)")

    # Read task logs for exact gear selection if present
    task_logs = task_data.get("taskLogs", [])
    gear_logs = [l for l in task_logs if l.get("category") == "gear"]
    if gear_logs:
        models_used = {"FAST_LITE": 0, "SMART_FLASH": 0}
        for gl in gear_logs:
            msg = gl.get("message", "")
            if "FAST_LITE" in msg or "gemini-3.5-flash-lite" in msg:
                models_used["FAST_LITE"] = models_used.get("FAST_LITE", 0) + 1
            elif "SMART_FLASH" in msg or "gemini-3.5-flash" in msg:
                models_used["SMART_FLASH"] = models_used.get("SMART_FLASH", 0) + 1

    is_complete = final_status == "COMPLETE"
    within_latency = duration_ms <= benchmark["target_latency_ms"]
    accuracy_status = "PASS" if is_complete else f"FAIL ({final_status})"

    local_trace_path = str(TRACES_DIR / f"benchmark_task_{benchmark['id']}_{task_data.get('taskId', 'unknown')}.json")
    with open(local_trace_path, "w", encoding="utf-8") as f:
        json.dump(task_data, f, indent=2)

    return {
        "id": benchmark["id"],
        "name": benchmark["name"],
        "prompt": benchmark["prompt"],
        "durationMs": duration_ms,
        "targetLatencyMs": benchmark["target_latency_ms"],
        "withinLatency": within_latency,
        "finalStatus": final_status,
        "resultMessage": result_msg,
        "reflexHits": reflex_hits,
        "llmTurns": llm_turns,
        "totalTurns": len(turns),
        "modelsUsed": models_used,
        "accuracy": accuracy_status,
        "tracePath": local_trace_path,
        "timingsSummary": task_data.get("timingsSummary", {})
    }

def print_markdown_table(results):
    print("\n" + "="*80)
    print("PRODUCTION BENCHMARK RESULTS")
    print("="*80)
    
    header = "| Task Name | Total Elapsed Time (ms) | Reflex Hits (Count) | LLM Turns & Models Used | Task Accuracy / Outcome Status |"
    divider = "| :--- | :--- | :--- | :--- | :--- |"
    rows = []
    
    for r in results:
        models_str = []
        if r["modelsUsed"].get("FAST_LITE", 0) > 0:
            models_str.append(f"{r['modelsUsed']['FAST_LITE']}x FAST_LITE")
        if r["modelsUsed"].get("SMART_FLASH", 0) > 0:
            models_str.append(f"{r['modelsUsed']['SMART_FLASH']}x SMART_FLASH")
        models_display = f"{r['llmTurns']} turns (" + (", ".join(models_str) if models_str else "0") + ")"
        
        time_display = f"{r['durationMs']} ms (Target: <={r['targetLatencyMs']} ms)"
        if r["withinLatency"]:
            time_display = f"**{r['durationMs']} ms** ✅"
        else:
            time_display = f"{r['durationMs']} ms ⏱️"

        acc_badge = "✅ PASS" if r["accuracy"] == "PASS" else f"❌ {r['accuracy']}"
        row = f"| **{r['name']}** | {time_display} | **{r['reflexHits']}** hits ⚡ | {models_display} | {acc_badge} |"
        rows.append(row)

    table = "\n".join([header, divider] + rows)
    print("\n" + table + "\n")
    
    with open(REPORTS_DIR / "BENCHMARK_RESULTS.md", "w", encoding="utf-8") as f:
        f.write("# Production Benchmark Results\n\n")
        f.write(f"**Target Device:** `{DEVICE}`  \n")
        f.write(f"**Date:** {time.strftime('%Y-%m-%d %H:%M:%S')}  \n\n")
        f.write(table + "\n\n")
        f.write("## Detailed Task Breakdown\n\n")
        for r in results:
            f.write(f"### {r['name']}\n")
            f.write(f"- **Prompt:** `\"{r['prompt']}\"`\n")
            f.write(f"- **Final Status:** `{r['finalStatus']}`\n")
            f.write(f"- **Result Message:** {r['resultMessage']}\n")
            f.write(f"- **Total Duration:** {r['durationMs']} ms (Target: <={r['targetLatencyMs']} ms)\n")
            f.write(f"- **Reflex Hits:** {r['reflexHits']}\n")
            f.write(f"- **LLM Turns:** {r['llmTurns']} (Models: {r['modelsUsed']})\n")
            f.write(f"- **Timings Summary:** {json.dumps(r['timingsSummary'])}\n")
            f.write(f"- **Trace File:** [`{r['tracePath']}`]({r['tracePath']})\n\n")

    print(f"Saved Markdown report to {REPORTS_DIR / 'BENCHMARK_RESULTS.md'}")

def main():
    print(f"Starting Andiuse Production Benchmark Suite on device {DEVICE}...")
    results = []
    
    for b in BENCHMARKS:
        res = run_benchmark(b)
        results.append(res)
        time.sleep(3) # Cooldown between tasks

    print_markdown_table(results)

if __name__ == "__main__":
    main()
