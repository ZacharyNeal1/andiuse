import xml.etree.ElementTree as ET
import sys

sys.stdout.reconfigure(encoding='utf-8')

from pathlib import Path

tree = ET.parse(Path(__file__).resolve().parents[1] / 'artifacts' / 'messages_dump.xml')
root = tree.getroot()

rec_views = root.findall('.//node[@class="android.support.v7.widget.RecyclerView"]')

generic_descs = {'conversation icon', 'avatar', 'profile picture', 'profile icon', 'image', 'icon'}

for rv in rec_views:
    children = list(rv)
    print(f'RecyclerView has {len(children)} direct children')
    for idx, row in enumerate(children):
        texts = []
        for n in row.iter('node'):
            t = n.attrib.get('text', '').strip()
            d = n.attrib.get('content-desc', '').strip()
            if t:
                texts.append(t)
            elif d and d.lower() not in generic_descs:
                texts.append(d)
        
        dedup = []
        for x in texts:
            if not dedup or dedup[-1] != x:
                dedup.append(x)
        
        label = ' | '.join(dedup)
        print(f'[ID: {idx+10}] Row (clickable): "{label}"')
