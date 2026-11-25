# benchmarks — device test rig

Drives the installed Andiuse app (`com.nealware.andiuse`) over adb on device `52121FDAP00102` (device id set in `scripts/run_production_benchmarks.py`). Full details: `README.md`.

## Commands (paths are script-relative; run from any cwd)

- Full 3-benchmark suite: `python scripts/run_production_benchmarks.py` → `reports/BENCHMARK_RESULTS.md`, traces into `traces/`
- Single ad-hoc task: `python scripts/run_test.py "<prompt>"`
- Emulator seeding: `python scripts/setup_test_env.py` · consent pre-accept: `python scripts/seed_consent.py`

## Models used for benchmark work

- GLM-5.3 Max → `opencode/glm-5.3`, variant `max`
- DeepSeek V4.1 Flash Max → `opencode/deepseek-v4.1-flash`, variant `max`

## Conventions

- `scripts/` = drivers + one-offs · `artifacts/` = device evidence (XML dumps, screenshots, logcats) — **read-only**
- `traces/`, `reports/`, `tmp/` = generated outputs — regenerate freely; keep `tmp/` out of git
- `.env` = harness secrets — never print or commit

## Hard rules

- Never run UIAutomator dump scripts (`dump_nodes.py`, `inspect_*.py`, …) while the app's Ghost accessibility reader is enabled — fall back to screenshots.
- Never uninstall or clear phone storage; install app updates as signed updates only.
