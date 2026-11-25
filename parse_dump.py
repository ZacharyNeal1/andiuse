import xml.etree.ElementTree as ET

tree = ET.parse('dump.xml')
for n in tree.iter('node'):
    t = n.attrib.get('text', '')
    d = n.attrib.get('content-desc', '')
    c = n.attrib.get('class', '')
    clk = n.attrib.get('clickable', '')
    b = n.attrib.get('bounds', '')
    res = n.attrib.get('resource-id', '')
    if t or d:
        print(f'{res} | {c} | clk={clk} | t="{t}" | d="{d}" | {b}')
