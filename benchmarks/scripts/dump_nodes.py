import xml.etree.ElementTree as ET
import sys

sys.stdout.reconfigure(encoding='utf-8')

from pathlib import Path

tree = ET.parse(Path(__file__).resolve().parents[1] / 'artifacts' / 'emu_dump.xml')
root = tree.getroot()
for n in root.iter():
    t = n.attrib.get('text', '')
    d = n.attrib.get('content-desc', '')
    r = n.attrib.get('resource-id', '')
    c = n.attrib.get('class', '')
    cl = n.attrib.get('clickable', '')
    b = n.attrib.get('bounds', '')
    if t or d:
        print(f"[{cl}] {r} | text='{t}' | desc='{d}' | bounds={b}")
