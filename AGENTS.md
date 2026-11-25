# Andiuse workspace

`app\` = the Android agent product · `benchmarks\` = the adb device test rig.
Each folder is its own git repo with its own `AGENTS.md` + `README.md`; they load automatically when you work inside that folder. Read the relevant one before working there — don't assume anything beyond this list.

Workspace-wide rules:
- Never commit or push without being asked.
- `benchmarks/.env` and any `.dev.vars` hold secrets — never print or commit them.
- Only modify `app\` when explicitly tasked; treat it as reflecting released behavior.
