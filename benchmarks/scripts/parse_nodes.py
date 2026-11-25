import xml.etree.ElementTree as ET

from pathlib import Path

tree = ET.parse(Path(__file__).resolve().parents[1] / 'artifacts' / 'roblox_dump.xml')
root = tree.getroot()

def walk(el):
    text = el.attrib.get('text', '')
    desc = el.attrib.get('content-desc', '')
    res = el.attrib.get('resource-id', '')
    cls = el.attrib.get('class', '').split('.')[-1]
    clickable = el.attrib.get('clickable') == 'true'
    enabled = el.attrib.get('enabled') == 'true'
    bounds = el.attrib.get('bounds', '')
    
    if text or desc or res or clickable:
        print(f"NODE: cls={cls}, text='{text}', desc='{desc}', res='{res}', clickable={clickable}, enabled={enabled}, bounds={bounds}")
    for c in el:
        walk(c)

walk(root)
