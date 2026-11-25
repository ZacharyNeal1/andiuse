import xml.etree.ElementTree as ET
import sys

sys.stdout.reconfigure(encoding='utf-8')
from pathlib import Path

_artifact_dir = Path(__file__).resolve().parents[1] / 'artifacts'
fname = sys.argv[1] if len(sys.argv) > 1 else str(_artifact_dir / 'picker_dump.xml')
root = ET.parse(fname)
for n in root.iter():
    t = n.attrib.get('text', '')
    d = n.attrib.get('content-desc', '')
    r = n.attrib.get('resource-id', '')
    c = n.attrib.get('class', '')
    cl = n.attrib.get('clickable', '')
    b = n.attrib.get('bounds', '')
    if t or d or cl == 'true':
        print(f"[{cl}] {r} | text='{t}' | desc='{d}' | class={c} | bounds={b}")
