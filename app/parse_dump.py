import xml.etree.ElementTree as ET

tree = ET.parse('app/dump2.xml')
for node in tree.iter('node'):
    text = node.attrib.get('text', '')
    desc = node.attrib.get('content-desc', '')
    res = node.attrib.get('resource-id', '')
    clickable = node.attrib.get('clickable') == 'true'
    if (text or desc) and clickable:
        print(f"{res} | text={text!r} | desc={desc!r} | bounds={node.attrib.get('bounds')}")
