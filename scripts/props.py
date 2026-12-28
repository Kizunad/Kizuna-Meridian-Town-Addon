"""anchors.json 里 props 那一段的检查，城镇仓和野外房屋仓各有一份，内容一样。

摆件跨区块时由各区块分头落，落的时候不查有没有东西挡着，所以这里先查清楚：占的格在模板里是空的、
互相不叠、不压站人的点，落地的底下有东西托着，吊着的上头有东西挂。占几格看建筑工具那边的摆件目录 props_catalog.json。
"""
import json, pathlib

# 脚下就是座位、铺位的点，压着摆件正好。
SITTING = {'seat', 'bed'}
AIR = {'minecraft:air', 'minecraft:cave_air'}
# 目录里算落地，其实架着、挂着、搭着，底下本来就空；邻格怎么变它都不掉。
HELD = ('bronze_bell_hung', 'bronze_bell_giant', 'bell_striker', 'well_windlass', 'cloth_bolt_hanging_', 'cloth_awning_')
FIELDS = {'id', 'pos', 'facing', 'chance', 'group', 'pick', 'state'}
TURN = {'north': lambda x, z: (x, z), 'east': lambda x, z: (-z, x), 'south': lambda x, z: (-x, -z), 'west': lambda x, z: (z, -x)}


def catalog(path):
    """摆件目录：全名 → 占哪几格（朝北时离 pos 多远）、怎么放。"""
    return json.loads(pathlib.Path(path).read_text())


def cells(entry, prop):
    turn, (x0, y0, z0) = TURN[prop['facing']], prop['pos']
    return [(x0 + turn(x, z)[0], y0 + y, z0 + turn(x, z)[1]) for x, y, z in entry['cells']]


def accept(name, props, size, blocks, anchors, known):
    """返回 (能抄进仓的, 毛病)。还没做进游戏的不抄，打印出来。blocks：格子 → 方块名；anchors：点名 → 格子列表。"""
    kept, problems, taken = [], [], {}
    standing = {tuple(at): key for key, spots in anchors.items() if key not in SITTING for at in spots}
    for i, prop in enumerate(props):
        at = f"{name} 第 {i + 1} 件 {prop['id']} {prop['pos']}"
        entry = known.get(prop['id'])
        if entry is None or entry['state'] == '离线':
            print(f"没抄：{at}，{'还没进游戏' if entry else '目录里没有'}")
            continue
        if prop['facing'] not in TURN or set(prop) - FIELDS:
            problems.append(f'{at}：朝向或字段不对')
            continue
        if not 0 < prop.get('chance', 1) <= 1 or 'pick' in prop and 'group' not in prop:
            problems.append(f'{at}：chance 或 pick 不对')
        for cell in cells(entry, prop):
            block = blocks.get(cell, 'minecraft:air')
            if not all(0 <= c < s for c, s in zip(cell, size)):
                problems.append(f'{at}：{cell} 出了模板')
            elif block not in AIR and not (entry['mount'] == 'WATER' and block == 'minecraft:water'):
                problems.append(f'{at}：{cell} 模板里是 {block}')
            for other in taken.get(cell, []):
                # 同一组只抽一件的，占同一格没关系。
                if not (prop.get('group') and other.get('group') == prop['group'] and prop.get('pick', 1) == other.get('pick', 1) == 1):
                    problems.append(f"{at}：{cell} 和 {other['id']} 叠了")
            if cell in standing:
                problems.append(f'{at}：{cell} 压着站人的点 {standing[cell]}')
            taken.setdefault(cell, []).append(prop)
        x, y, z = prop['pos']
        rest = {'GROUND': (x, y - 1, z), 'HANG': (x, y + 1, z)}.get(entry['mount'])
        # 模板最底下一层再往下是地。靠着别的摆件的，那件要必放，还得写在前面。
        held = prop['id'].split(':')[1].startswith(HELD)
        if rest and not held and rest[1] >= 0 and blocks.get(rest, 'minecraft:air') in AIR \
                and not any(one is not prop and one.get('chance', 1) == 1 and 'group' not in one for one in taken.get(rest, [])):
            problems.append(f'{at}：{rest} 没有一定在的东西托着或挂着')
        kept.append(prop)
    groups = {}
    for prop in kept:
        if 'group' in prop:
            groups.setdefault(prop['group'], []).append(prop)
    for key, members in groups.items():
        if len({prop.get('pick', 1) for prop in members}) != 1 or not 1 <= members[0].get('pick', 1) <= len(members):
            problems.append(f'{name} 的组 {key}：pick 要写成一样，且不多于 {len(members)} 件')
    return kept, problems
