# Andiuse — workspace root

Two cooperating projects in one tree:

| Folder | What it is | Docs |
|---|---|---|
| `app/` | **Andiuse** — the Android phone agent (Compose UI, ADB phonebridge, Luna backend worker). Own git repo. | `app/README.md`, `app/AGENTS.md` |
| `benchmarks/` | Device harness that drives/benchmarks the installed app over `adb` (the old `fervent-newton` project). Own git repo. | `benchmarks/README.md` |

## Quick start

```powershell
# Run the 3-benchmark production suite (device: Samsung 52121FDAP00102 over adb)
cd benchmarks
python scripts/run_production_benchmarks.py

# Re-run a single ad-hoc task
python scripts/run_test.py "delete 2 of my earliest inactive alarms"

# App unit/build checks
cd app
./gradlew.bat :app:testDebugUnitTest :phonebridge:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

Agents see [`AGENTS.md`](AGENTS.md) first.
