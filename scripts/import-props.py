#!/usr/bin/env python3
"""把柴家村、饮马驿站各屋的摆件抄进结构 JSON（野外地点的由 import-sites.py 抄）。

用法：scripts/import-props.py <目录> <props_catalog.json>
目录里按模板名放 anchors.json，只读里头的 props：house1.anchors.json … house6.anchors.json、station.anchors.json，
驿站写整座模板的坐标。没有文件的屋不动。
旁边有同名 nbt 的（腾空了摆件那几格的）模板一起换；驿站八座单屋的放在 yinma_post/ 下。
"""
import json, pathlib, shutil, sys

from nbt import blocks_of, read
from props import accept, catalog

ROOT = pathlib.Path(__file__).resolve().parent.parent
DATA = ROOT / 'src/main/resources/data/meridian_wild_houses'


def main(source, known):
    problems, templates, written = [], [], {}
    for file in ('chaijia_village', 'yinma_post'):
        path = DATA / f'worldgen/structure/{file}.json'
        structure = json.loads(path.read_text())
        # 荒村一屋一份模板，驿站整座一份。
        for holder in [structure] if 'template' in structure else structure['houses']:
            name = holder['template'].split('/')[-1]
            given = source / f'{name}.anchors.json'
            if not given.exists():
                continue
            old = DATA / f"structure/{holder['template'].split(':')[1]}.nbt"
            new = source / f'{name}.nbt'
            template = read(new if new.exists() else old)
            if new.exists():
                assert template['size'] == read(old)['size'], f'{name} 的尺寸变了'
                templates.append((new, old))
            doors = [holder['entrance']] if 'entrance' in holder else [house['entrance'] for house in structure['houses']]
            holder['props'], wrong = accept(name, json.loads(given.read_text())['props'], template['size'], blocks_of(template), {'door': doors}, known)
            problems += wrong
            print(name, len(holder['props']), '件')
        written[path] = json.dumps(structure, ensure_ascii=False, indent=2) + '\n'
    if problems:
        sys.exit('\n'.join(problems))
    templates += [(new, DATA / 'structure/yinma_post' / new.name) for new in sorted((source / 'yinma_post').glob('*.nbt'))]
    for path, text in written.items():
        path.write_text(text)
    for new, old in templates:
        shutil.copyfile(new, old)
    print(len(templates), '份模板')


main(pathlib.Path(sys.argv[1]), catalog(sys.argv[2]))
