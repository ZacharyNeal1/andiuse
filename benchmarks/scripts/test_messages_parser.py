import xml.etree.ElementTree as ET
import sys

sys.stdout.reconfigure(encoding='utf-8')

from pathlib import Path

tree = ET.parse(Path(__file__).resolve().parents[1] / 'artifacts' / 'messages_dump.xml')
root = tree.getroot()

rows = []
for n in root.iter('node'):
    res = n.get('resource-id', '')
    if 'swipeableContainer' in res:
        texts = []
        child_actions = []
        for child in n.iter('node'):
            t = child.get('text', '').strip()
            cd = child.get('content-desc', '').strip()
            if t and t not in texts:
                texts.append(t)
            elif cd and cd != 'Conversation Icon' and cd not in texts:
                texts.append(cd)
            if child != n and child.get('clickable') == 'true':
                child_actions.append(child.get('resource-id', '').split('/')[-1])
        row_label = ' | '.join(texts)
        rows.append(f'Row (clickable): "{row_label}"')

for r in rows:
    print(r)
