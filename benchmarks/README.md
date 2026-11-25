# benchmarks

Device harness for benchmarking **Andiuse** on a physical Samsung device over `adb`.
Drives the installed app (`com.nealware.andiuse`) with natural-language prompts,
tails its task traces, and reports latency/turn outcome.

## Layout

```
scripts/    all drivers and one-off inspection utilities
artifacts/  device-side evidence: UI-dump *.xml, screenshots *.png, logcat*.txt   (read-only evidence)
traces/     app-written task traces: benchmark_task_*.json, GUID *.json, failed_task.json
reports/    generated markdown results (BENCHMARK_RESULTS.md)
tmp/        scratch staging (gitignored)
.env        adb/cloud secrets for the harness (gitignored; never commit)
```

Path rule: scripts resolve `artifacts/`, `traces/`, `reports/`, `tmp/` relative to
their own location (`Path(__file__).resolve().parents[1] / ...`), so they run from any cwd.

## Main entrypoints

| Command | Purpose |
|---|---|
| `python scripts/run_production_benchmarks.py` | 3-benchmark suite → `reports/BENCHMARK_RESULTS.md` + traces in `traces/` |
| `python scripts/run_test.py "<prompt>"` | single ad-hoc task on device, live log follow |

## One-off utilities (debug, device/emulator required)

| Script | Purpose |
|---|---|
| `setup_test_env.py` | seeds emulator: contact "Dad", 2 camera photos |
| `seed_consent.py` | pre-accepts app accessibility-consent (emulator) |
| `check_apps.py` | lists installed packages, inspect app task files |
| `inspect_task.py` | reads/polls a task trace from the device |
| `dump_nodes.py`, `parse_nodes.py`, `test_parse.py`, `test_messages_parser.py`, `inspect_picker.py`, `inspect_alarms.py` | parse specific `artifacts/*.xml` UI dumps |
| `search_logcat.py`, `search_1115.py`, `read_log.py` | grep captured logcat in `artifacts/` |
| `scan_ports.py` | quick port scan |

## Setup

Python 3.10+; `pip install -r requirements.txt` (only non-stdlib dep: Pillow, for test-photo generation).
Target device id is `52121FDAP00102` inside `scripts/run_production_benchmarks.py`.
The device must have `run_task.sh` at `/data/local/tmp/` (pushed from `scripts/run_task.sh`).
