import xml.etree.ElementTree as ET
import subprocess
import sys

sys.stdout.reconfigure(encoding='utf-8')

subprocess.run(["adb", "-s", "52121FDAP00102", "shell", "uiautomator dump /data/local/tmp/clock.xml"], check=True)
res = subprocess.run(["adb", "-s", "52121FDAP00102", "shell", "cat /data/local/tmp/clock.xml"], capture_output=True, text=True, encoding="utf-8")
root = ET.fromstring(res.stdout)
for node in root.iter("node"):
    desc = node.attrib.get("content-desc", "")
    res_id = node.attrib.get("resource-id", "")
    checked = node.attrib.get("checked", "")
    if res_id.endswith(":id/alarm_card") or res_id.endswith(":id/onoff") or res_id.endswith(":id/digital_clock"):
        print(f"{res_id} | {desc} | checked={checked}")
