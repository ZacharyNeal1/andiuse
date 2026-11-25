import subprocess

from pathlib import Path
_tmp_dir = Path(__file__).resolve().parents[1] / "tmp"
_tmp_dir.mkdir(parents=True, exist_ok=True)
_consent_xml = _tmp_dir / "consent.xml"

xml = """<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <int name="version" value="3" />
    <string name="scope">cloud-openai:https://andiuse-beta.customerreplytemplates.workers.dev:adb</string>
    <string name="acceptedAt">2026-10-13T16:00:00Z</string>
</map>
"""

with open(_consent_xml, "w") as f:
    f.write(xml)

subprocess.run(f"adb -s emulator-5554 push {_consent_xml} /data/local/tmp/consent.xml", shell=True)
subprocess.run("adb -s emulator-5554 shell run-as com.nealware.andiuse cp /data/local/tmp/consent.xml shared_prefs/accessibility_consent.xml", shell=True)
res = subprocess.run("adb -s emulator-5554 shell run-as com.nealware.andiuse cat shared_prefs/accessibility_consent.xml", shell=True, capture_output=True, text=True)
print("Result:")
print(res.stdout)
