#!/usr/bin/env python3
"""把建筑窗口交的野外地点收进本仓：模板原样拷进来，按 anchors.json 写结构 JSON，再按下面的表写结构集。

用法：scripts/import-sites.py <交付目录> <props_catalog.json> [补过摆件的目录…]（里面是 <名字>/<名字>.nbt 和 <名字>.anchors.json）
补过摆件的目录里有同名的（几个目录都有的取前头那个），模板和 anchors.json 都用它的。不改模板里任何一格。权重、起伏、散布这些可调的数在下面的表里。
"""
import json, pathlib, shutil, sys

from nbt import blocks_of, read
from props import accept, catalog

# 每组一个结构集：散布格、最小间隔（区块）、盐，和各处的 名字：(权重, 允许的起伏)。常见的权重大。
# 起伏：平地类是占地里的高差；崖壁类是山体最多差几格盖不住洞顶（差的由代码盖土）；地下类是上头那片地的高差。
SETS = {
    'wayside': (26, 8, 1223160701, {
        'tea_shed': (10, 5), 'road_pavilion': (10, 5), 'wayside_shrine': (12, 5), 'hunter_hut': (8, 5),
        'hermit_hut': (6, 5), 'herb_garden': (6, 5), 'stele_grove': (5, 5), 'ambush_site': (6, 4),
        'old_battlefield': (3, 6), 'mass_graves': (4, 5), 'ferry': (12, 1),
        'tea_shed_b': (5, 5), 'road_pavilion_b': (5, 5), 'wayside_shrine_b': (6, 5), 'hunter_hut_b': (4, 5),
        'charcoal_kiln': (6, 5), 'woodcutter_hut': (6, 5), 'melon_shed': (6, 4), 'memorial_arch': (3, 3), 'boundary_stone': (6, 4),
        'mountain_gate': (3, 5), 'old_tree_altar': (5, 5), 'escort_camp': (5, 4), 'chess_pine': (4, 5), 'storyteller_tree': (4, 5),
        'bamboo_lodge': (4, 5), 'road_block': (4, 4), 'beggar_nest': (4, 5), 'gamble_tent': (3, 4), 'stone_buddha': (5, 5),
        'hot_spring': (3, 3), 'sweet_well': (6, 4), 'bell_frame': (4, 4), 'peddler_cart': (5, 4), 'toll_gate': (4, 3),
        'roadside_kitchen': (4, 4), 'sword_scar': (3, 5), 'pagoda_grove': (3, 5), 'giant_wheel': (3, 5), 'bee_yard': (4, 4), 'fallow_field': (5, 4),
        'courier_grave': (4, 4), 'salt_well': (4, 4), 'black_inn': (4, 3), 'dry_well': (4, 3),
        # 只在一种地貌里有的，权重给大：别处轮不到它们。
        'tea_snow': (10, 5), 'hut_snow': (10, 5), 'tea_desert': (12, 5), 'pavilion_desert': (12, 5), 'camel_camp': (10, 5),
        'tea_bamboo': (12, 5), 'pavilion_swamp': (12, 4), 'hut_swamp': (12, 4), 'nomad_tent': (5, 4), 'lacquer_hut': (5, 4),
        'fisher_hut': (8, 1), 'watermill': (6, 1), 'fishing_stage': (8, 1), 'lantern_steps': (6, 1),
        'raft_landing': (8, 1), 'reed_hideout': (12, 1), 'duel_terrace': (5, 1), 'lotus_pavilion': (5, 1), 'fodder_yard': (5, 4), 'tree_lookout': (12, 5),
        # 桥最挑地方，抽到了多半放不下，权重给大。
        'hanging_coffins': (12, 0),
        'tea_terrace': (6, 7), 'relay_stable': (5, 5), 'logging_camp': (5, 5), 'crossroad_sign': (6, 5),
        'stone_bridge': (14, 1), 'stone_bridge_long': (14, 1), 'rope_bridge': (10, 1), 'rope_bridge_long': (10, 1), 'broken_bridge': (8, 1),
    }),
    'stronghold': (90, 30, 1223173001, {
        'ruined_temple': (10, 8), 'bandit_fort': (8, 10), 'taoist_abbey': (6, 10), 'charnel_house': (8, 8),
        'beacon_tower': (10, 10), 'old_pass': (6, 10), 'arena_stage': (5, 8), 'plum_piles': (6, 8),
        'sword_furnace': (6, 8), 'ruined_manor': (7, 3), 'smuggler_yard': (12, 6), 'deserted_hamlet': (6, 10),
    }),
    'secret': (160, 60, 1223173002, {
        'cave_abode': (10, 6), 'waterfall_cave': (8, 6), 'frost_cave': (6, 6), 'wreck_cave': (6, 6), 'puppet_hall': (6, 6),
        'cliff_ledge': (8, 0), 'old_tomb': (10, 3), 'sunken_palace': (6, 3), 'sunken_pagoda': (6, 2),
        'buried_river': (6, 3), 'viper_den': (6, 3), 'sutra_cave': (6, 6), 'robber_vault': (6, 3), 'hidden_valley': (4, 3),
        'buddha_grotto': (6, 6), 'wind_cave': (6, 6), 'medicine_cave': (6, 6), 'ice_coffin': (5, 6), 'quarry': (6, 6),
        'quarry_colossus': (3, 6), 'water_jail': (6, 3), 'sand_tomb': (12, 3), 'twin_coffin': (6, 3),
        'spiral_well': (6, 3), 'ritual_pit': (5, 2), 'banyan_roots': (6, 3), 'hollow_tree': (6, 3), 'ghost_market': (4, 3),
        'sword_cliff': (6, 14), 'eagle_nest': (8, 12), 'thunder_peak': (6, 12), 'hermit_cliff': (8, 0), 'broken_plankway': (8, 0), 'root_bridge': (8, 7),
        'stone_ship': (5, 3), 'old_mine': (6, 3), 'water_palace': (5, 3), 'sunken_court': (8, 2),
    }),
}
# 还没放行的：模板和结构都在，能用命令摆出来看，但不进结构集，世界里长不出来。放行了从这里拿掉。
WITHHELD = {'quarry_colossus', 'stone_ship', 'sword_cliff', 'sword_cliff_big', 'buddha_big', 'lacquer_hut',
            # 贴在崖壁上的一类，还没在游戏里走通过。
            'cliff_ledge', 'broken_plankway', 'hermit_cliff', 'hanging_coffins',
            # 选址条件太苛刻，在世界里一直没找到落处，没见过长出来是什么样。
            'broken_bridge', 'quarry'}
# 切成几块拼的大件奇观：名字：(权重, 轮廓边上离地面层最多差几格)。一份 set.json 加 parts/；全都没放行时不写结构集。
GRANDS = {'sword_cliff_big': (10, 10), 'buddha_big': (10, 10)}
WONDER = (300, 140, 1225173003)
# 拼在一起落的：主模板 → 拼上去的模板；怎么拼写在后者 anchors.json 的 link 里。
JOINED = {'ruined_manor': 'escape_tunnel'}
# 只落在这类群系（has_structure 下的标签）；anchors.json 顶层写了 biome 的以它为准，都没写的用 wayside。
BIOMES = {'lacquer_hut': 'forest', 'smuggler_yard': 'sandy', 'sand_tomb': 'desert', 'sunken_court': 'loess',
          'bee_yard': 'blooming', 'melon_shed': 'blooming', 'fallow_field': 'blooming', 'herb_garden': 'blooming',
          'banyan_roots': 'humid', 'logging_camp': 'timber', 'frost_cave': 'snowbound', 'bamboo_lodge': 'humid', 'ice_coffin': 'snowbound'}
# 对四周的挑剔（SiteStructure.Setting）：不结冰、只在雪地、八面有林子、沿边的土石掺成当地的地皮。没列的水边类一律不落在会结冰的水上。
SETTINGS = {'bee_yard': {'climate': 'thawed'}, 'melon_shed': {'climate': 'thawed'}, 'fallow_field': {'climate': 'thawed'}, 'herb_garden': {'climate': 'thawed'},
            'banyan_roots': {'climate': 'thawed'}, 'bamboo_lodge': {'climate': 'thawed'}, 'frost_cave': {'climate': 'frozen'}, 'ice_coffin': {'climate': 'frozen'},
            'logging_camp': {'reach': 32, 'wooded': True}, 'sunken_court': {'mixed': True},
            'lantern_steps': {'climate': 'thawed', 'mixed': True}, 'duel_terrace': {'climate': 'thawed', 'mixed': True}}
# anchors.json 写的是平地，其实背面是一整块石壁，要嵌进山坡：山从哪一排起，前头敞着。
BACKED = {'stone_buddha': 6}
# 桥：没有水的干沟，沟底比桥头低这么多格也架；没列的只跨水。
DRY = {'rope_bridge': 5, 'rope_bridge_long': 5}
# anchors.json 写的是贴崖，其实是整座山头，落在峰顶。
PEAKS = ('eagle_nest', 'thunder_peak')
# anchors.json 写的也是贴崖，其实桥架在两座石峰当中，落在深涧上。
GORGES = ('root_bridge',)
# 贴崖的：崖面从哪一排起；没列的是最后两排。
FACES = {'broken_plankway': 7}
CELL = 4  # 和 SiteHill.CELL 一致
PROBLEMS = []
# 这几处的点标的是碑和香炉本身，不是站人的地方，摆件正摆在上头。
OBJECTS = {'stele_grove': 'stele', 'stone_buddha': 'altar'}

ROOT = pathlib.Path(__file__).resolve().parent.parent / 'src/main/resources/data/meridian_wild_houses'


def pick(source, name):
    """这一处从哪个目录取。"""
    return next((folder for folder in FURNISHED if (folder / name).is_dir()), source)


def write(path, content):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(content, ensure_ascii=False, indent=2) + '\n')


def mound(given, blocks):
    """峰顶的、跨涧的：有方块的格子都垫到地面层，四面从这里往下抹成山坡。"""
    width, _, depth = given['size']
    solid = {(x // CELL, z // CELL) for (x, y, z), block in blocks.items() if y == 0 and block != 'minecraft:air'}
    return {'front': 0, 'roof': [given['ground'] - 1 if (x // CELL, z // CELL) in solid else -1 for z in range(0, depth, CELL) for x in range(0, width, CELL)]}


def hill(given, blocks, name):
    """嵌进山里的：山从哪一排起、门前露天从哪列到哪列、每 CELL×CELL 一格里壳子最高的 y。"""
    width, _, depth = given['size']
    if given['embed'] == 'ledge':
        front, open_x = FACES.get(name, depth - 2), []
    else:
        area = given['open']
        assert area['from'][1] == 0, name
        front, open_x = area['to'][1] + 1, [area['from'][0], area['to'][0]]
    roof = []
    for cell_z in range(0, depth, CELL):
        for cell_x in range(0, width, CELL):
            tops = [y for (x, y, z), block in blocks.items() if x // CELL == cell_x // CELL and z // CELL == cell_z // CELL
                    and z >= front and block != 'minecraft:air']
            top = max(tops, default=-1)
            roof.append(top if top > given.get('ground', 0) else -1)
    return {'front': front, **({'open_x': open_x} if open_x else {}), 'roof': roof}


# 交付里没写、放人要用的点：牢里隔着铁栅看得见外屋的一格。
EXTRA = {'bandit_fort': {'cell': [5, 1, 12]}}
# 正中那格站不了人的，进口另写。
ENTRANCES = {'melon_shed': [1, 1, 0], 'hanging_coffins': [5, 1, 0]}


def furnish(name, given, size, blocks, offset=(0, 0, 0)):
    """这份模板的摆件，换成主模板坐标；有毛病的攒着，最后一起报。"""
    spots = {key: at for key, at in given['anchors'].items() if key not in ('plaque', 'trap', 'lever', 'secret_door', OBJECTS.get(name))}
    kept, wrong = accept(name, given.get('props', []), size, blocks, spots | {'hidden': given.get('hidden', [])}, KNOWN)
    PROBLEMS.extend(wrong)
    return [{**prop, 'pos': [a + b for a, b in zip(prop['pos'], offset)]} for prop in kept]


def join(source, group, main, name, anchors, props):
    """拼上去的模板：拷模板，写偏移和要写的盒子；它的功能点换成主模板坐标并进去，进口另叫 tunnel。"""
    source = pick(source, name)
    given = json.loads((source / name / f'{name}.anchors.json').read_text())
    link = given['link']
    assert link['to'] == main and link['rotate'] == 'same' and min(link['offset'][0], link['offset'][2]) >= 0, name
    moved = lambda pos: [a + b for a, b in zip(pos, link['offset'])]
    anchors += [{'name': 'tunnel' if key == 'entry' else key, 'pos': moved(pos)} for key, spots in given['anchors'].items()
                if key not in ('plaque', 'trap', 'lever', 'secret_door') for pos in spots]
    anchors += [{'name': 'hidden', 'pos': moved(pos)} for pos in given.get('hidden', [])]
    template = read(source / name / f'{name}.nbt')
    props += furnish(name, given, template['size'], blocks_of(template), link['offset'])
    target = ROOT / f'structure/{group}/{name}.nbt'
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(source / name / f'{name}.nbt', target)
    return {'template': f'meridian_wild_houses:{group}/{name}', 'offset': link['offset'],
            'boxes': [{'from': box[:3], 'to': box[3:]} for box in link['write']]}


def bring(source, group, name, slope):
    given_from, source = source, pick(source, name)
    template = read(source / name / f'{name}.nbt')
    given = json.loads((source / name / f'{name}.anchors.json').read_text())
    assert given['size'] == template['size'] and given['front'] == 'north' and not template['entities'], name
    if name in BACKED:
        given |= {'embed': 'cliff', 'open': {'from': [0, 0], 'to': [given['size'][0] - 1, BACKED[name] - 1]}}
    ground = given.get('ground', 0)
    embed = given.get('embed', 'flat')
    # 立在平地上的一座孤山，和平地上的屋子一样落。
    if embed == 'surface':
        embed = 'flat'
    if name in PEAKS:
        embed = 'peak'
    if name in GORGES:
        embed = 'gorge'
    blocks = blocks_of(template)
    assert not any('structure_' in block or block.endswith('jigsaw') for block in blocks.values()), name
    # 匾和机关是别的活用的说明，不是站人的点；hidden 是箱位，另记一个同位的标记。
    anchors = [{'name': key, 'pos': pos} for key, spots in given['anchors'].items() if key not in ('plaque', 'trap', 'lever', 'secret_door')
               for pos in spots]
    anchors += [{'name': 'hidden', 'pos': pos} for pos in given.get('hidden', [])]
    anchors += [{'name': key, 'pos': pos} for key, pos in EXTRA.get(name, {}).items()]
    # 漆寮的三棵漆树：人站在树下的格子；uncut 那棵不割，另起名。树脚下以后立木牌的格子也收。
    anchors += [{'name': 'tree_uncut' if i == given.get('uncut') else 'tree', 'pos': pos} for i, pos in enumerate(given.get('tree', []))]
    anchors += [{'name': key, 'pos': pos} for key in ('yard', 'marker') for pos in given.get(key, [])]
    props = furnish(name, given, given['size'], blocks)
    # 入口在外头的算进口：山里的屋门不算。
    spots = given['anchors'].get('entry') or given['anchors'].get('door') or [[given['size'][0] // 2, ground + 1, 0]]
    # 没有门、要爬上去的，进口是爬上来站的那格。
    entrance = given['climb']['exit'] if 'climb' in given else ENTRANCES.get(name, spots[0])
    water, span = given.get('water'), given.get('span')
    assert (embed == 'shore') == bool(water) and (embed == 'span') == bool(span), name
    assert embed in ('flat', 'shore', 'span', 'peak', 'gorge', 'cliff', 'ledge', 'under'), f'{name} 的 embed 是 {embed}，还不会放'
    structure = {
        'type': 'meridian_wild_houses:site',
        'biomes': '#meridian_wild_houses:has_structure/' + (given.get('biome') or BIOMES.get(name) or ('waterside' if water else 'bridge' if span else 'mountain' if embed in ('ledge', 'peak', 'gorge') else 'wayside')),
        'spawn_overrides': {},
        'step': 'top_layer_modification',
        # 只有平地上的让原版顺着占地垫地形：水边的会把河填平，有地下部分的会垫到最底下去。
        'terrain_adaptation': 'beard_thin' if embed == 'flat' and ground == 0 and name not in JOINED else 'none',
        'settlement': f'meridian_wild_houses:{name}',
        'template': f'meridian_wild_houses:{group}/{name}',
        'embed': embed,
        **({'ground': ground} if ground else {}),
        'entrance': entrance,
        'door': blocks.get(tuple(entrance), '').endswith('_door'),
        'max_slope': slope,
        'anchors': anchors,
        **({'setting': setting} if (setting := SETTINGS.get(name) or ({'climate': 'thawed'} if water else None)) else {}),
    }
    if water:
        structure['water'] = {'from': [water['from'][0], water['y'], water['from'][1]], 'to': [water['to'][0], water['y'], water['to'][1]],
                              'piles': water['piles'], 'bank': water['land_above']}
    if span:
        assert span['axis'] == 'z' and ground == 0 and all(end['y'] == 0 for end in span['ends']), name
        # 悬空那一段和水边的水一样：不垫土，桥墩接到底。
        structure['water'] = {'from': [0, 0, span['from']], 'to': [given['size'][0] - 1, 0, span['to']], 'piles': span['piles']}
        structure['span'] = {'gap': span['gap'], 'water_y': span['water_y'], 'ends_diff': span['ends_diff'],
                             **({'dry': DRY[name]} if name in DRY else {})}
    if embed in ('cliff', 'ledge'):
        structure['hill'] = hill(given, blocks, name)
    if embed in ('peak', 'gorge'):
        structure['hill'] = mound(given, blocks)
    if embed == 'gorge':
        across = [x for x in range(given['size'][0]) if blocks.get((x, 0, given['size'][2] // 2), 'minecraft:air') == 'minecraft:air']
        structure['hill']['open_x'] = [across[0], across[-1]]
    if name in JOINED:
        structure['joined'] = join(given_from, group, name, JOINED[name], anchors, props)
    if props:
        structure['props'] = props
    write(ROOT / f'worldgen/structure/{name}.json', structure)
    target = ROOT / f'structure/{group}/{name}.nbt'
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(source / name / f'{name}.nbt', target)
    print(group, name, embed, template['size'], '门' if structure['door'] else '敞口', len(anchors), '个锚点')


def grand(source, name, slope):
    """大件：各块原样拷进来，轮廓从模板里数（哪些列写了东西），功能点是整座坐标。"""
    given = json.loads((source / name / 'set.json').read_text())
    assert given['front'] == 'north' and given['embed'] == 'flat', name
    width, _, depth = given['size']
    written, parts, blocks = set(), [], {}
    folder = ROOT / f'grand/{name}'
    shutil.rmtree(folder, ignore_errors=True)
    folder.mkdir(parents=True)
    for part in given['parts']:
        file = source / name / 'parts' / part['file']
        template = read(file)
        assert template['size'] == part['size'] and not template['entities'], part['file']
        # 大件的方块实体只认空的：带内容的要另写放法。
        assert all(set(block.get('nbt', {})) <= {'id'} for block in template['blocks']), part['file']
        written |= {(block['pos'][0] + part['offset'][0], block['pos'][2] + part['offset'][2]) for block in template['blocks']}
        # 大件几百万格，写了摆件的才记，空的不记。
        if given.get('props'):
            blocks |= {tuple(a + b for a, b in zip(at, part['offset'])): block for at, block in blocks_of(template).items() if block != 'minecraft:air'}
        short = part['file'].removesuffix('.nbt').removeprefix(name + '_')
        shutil.copyfile(file, folder / f'{short}.nbt')
        parts.append({'file': f'meridian_wild_houses:{name}/{short}', 'offset': part['offset'], 'size': part['size']})
    outline = [f'{sum(1 << (width - 1 - x) for x in range(width) if (x, z) in written):0{width // 4}x}' for z in range(depth)]
    anchors = [{'name': key, 'pos': pos} for key, spots in given['anchors'].items() for pos in spots]
    anchors += [{'name': 'hidden', 'pos': pos} for pos in given.get('hidden', [])]
    props = furnish(name, given, given['size'], blocks)
    write(ROOT / f'worldgen/structure/{name}.json', {
        'type': 'meridian_wild_houses:grand',
        'biomes': '#meridian_wild_houses:has_structure/' + (given.get('biome') or 'wayside'),
        'spawn_overrides': {},
        'step': 'top_layer_modification',
        'terrain_adaptation': 'none',
        'settlement': f'meridian_wild_houses:{name}',
        'ground': given['ground'],
        'entrance': given['anchors']['entry'][0],
        'max_slope': slope,
        'anchors': anchors,
        **({'props': props} if props else {}),
        'site': {'size': given['size'], 'outline': outline, 'parts': parts},
    })
    print('grand', name, given['size'], len(parts), '块', len(written), '列', len(anchors), '个锚点')


def spread(group, spacing, separation, salt, sites):
    write(ROOT / f'worldgen/structure_set/{group}.json', {
        'structures': [{'structure': f'meridian_wild_houses:{name}', 'weight': weight} for name, (weight, _) in sites.items() if name not in WITHHELD],
        'placement': {'type': 'minecraft:random_spread', 'spacing': spacing, 'separation': separation, 'salt': salt},
    })


def main(source):
    for group, (spacing, separation, salt, sites) in SETS.items():
        for name, (_, slope) in sites.items():
            bring(source, group, name, slope)
        spread(group, spacing, separation, salt, sites)
    for name, (_, slope) in GRANDS.items():
        grand(source, name, slope)
    if set(GRANDS) - WITHHELD:
        spread('wonder', *WONDER, GRANDS)
    if PROBLEMS:
        sys.exit('\n'.join(PROBLEMS))


KNOWN = catalog(sys.argv[2])
FURNISHED = [pathlib.Path(folder) for folder in sys.argv[3:]]
main(pathlib.Path(sys.argv[1]))
