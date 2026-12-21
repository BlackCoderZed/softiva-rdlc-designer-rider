"""Build the designer's element menu from the MS-RDL section 5.8 XSD.

Pass the path of the extracted 2016/01 schema as argv[1]. No schema or
network request is needed by the plugin or its build.
https://learn.microsoft.com/openspecs/sql_server_protocols/ms-rdl/52ce3983-2bfc-4e72-9359-42aaf5fe4509
"""
import pathlib
import sys
import xml.etree.ElementTree as ET

schema = ET.parse(sys.argv[1]).getroot()
for node in schema.iter():
    node.tag = node.tag.rsplit("}", 1)[-1]
types = {node.attrib['name']: node for node in schema.findall('complexType')}
types['Report'] = schema.find('element[@name="Report"]/complexType')
lines = []
for name, node in sorted(types.items()):
    entries = []
    for attr in node.findall('attribute'):
        entries.append('@' + attr.attrib['name'])
    for child in node.findall('*/element'):
        key = child.attrib['name']
        if name == 'Report' and key in ['AuthoringMetadata', 'DefaultFontFamily']:
            continue  # extension namespaces
        kind = child.get('type', '')
        entries.append(key + (':' + kind if kind in types else ''))
    if entries:
        lines.append(' '.join([name] + entries))
path = pathlib.Path(__file__).resolve().parents[1] / 'src/main/resources/rdlc-2016-catalog.txt'
path.write_text('\n'.join(lines) + '\n', encoding='utf-8')
