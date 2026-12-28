#!/usr/bin/env python3
"""把建筑工具导出的模板和旁挂的功能点抄进仓：模板 nbt 原样复制，尺寸、朝向、功能点、摆件写进结构 JSON。

用法：import-buildings.py <buildings.json> <props_catalog.json>
清单一行一座：{"building": 建筑类, "name": 模板名, "nbt": 路径, "anchors": 路径, "weight": 1}，相对路径从清单所在目录算。
牌子上的字写在旁边的 signs.json：模板名 → 「x,y,z」→ 从上往下几行，每一处都得是模板里的告示牌。
建筑类的 place、min、max、weight 写在清单的 "kinds" 里。整份 worldgen/structure/<名>.json 由本脚本重写：清单里写了
"structure" 的，名字取它的 "name"、模板放它的 "folder"、其余参数取它的 "data"；没写的是镇（town）。
"""
import gzip, io, json, pathlib, shutil, struct, sys

from props import accept, catalog

ROOT = pathlib.Path(__file__).resolve().parent.parent / "src/main/resources/data/meridian_town"
NAMES = {"door", "counter", "work", "bed", "seat", "walk", "stall", "board", "guard", "stage", "altar", "plaque"}


def read_nbt(path):
    f = io.BytesIO(gzip.open(path).read())
    u = lambda s, n: struct.unpack(">" + s, f.read(n))[0]

    def text():
        return f.read(u("H", 2)).decode("utf8", "replace")

    def value(t):
        if t == 1: return u("b", 1)
        if t == 2: return u("h", 2)
        if t == 3: return u("i", 4)
        if t == 4: return u("q", 8)
        if t == 5: return u("f", 4)
        if t == 6: return u("d", 8)
        if t == 7: return f.read(u("i", 4))
        if t == 8: return text()
        if t == 9:
            e, n = u("b", 1), u("i", 4)
            return [value(e) for _ in range(n)]
        if t == 10:
            out = {}
            while (k := u("b", 1)) != 0:
                name = text()
                out[name] = value(k)
            return out
        if t in (11, 12):
            n = u("i", 4)
            return [u("i", 4) if t == 11 else u("q", 8) for _ in range(n)]
        raise ValueError(t)

    u("b", 1); text()
    return value(10)


TOWN = {"name": "town", "folder": "town", "data": {
    "type": "meridian_town:town", "biomes": "#minecraft:is_overworld", "step": "top_layer_modification",
    "spawn_overrides": {"monster": {"bounding_box": "full", "spawns": []}}, "terrain_adaptation": "none"}}


def shore(side):
    """临水的：水面在模板底层，水那片和要接到水底的桩。"""
    if side.get("embed") != "shore":
        return {}
    water = side["water"]
    level, (x0, z0), (x1, z1) = water["y"], water["from"], water["to"]
    return {"water": {"from": [x0, level, z0], "to": [x1, level, z1], "piles": water["piles"], "bank": water["land_above"]}}


def main():
    manifest = pathlib.Path(sys.argv[1]).resolve()
    listing = json.loads(manifest.read_text())
    problems, models = [], {kind["id"]: [] for kind in listing["kinds"]}
    target = listing.get("structure", TOWN)
    out = ROOT / "structure" / target["folder"]
    words = json.loads((pathlib.Path(__file__).resolve().parent / "signs.json").read_text())
    out.mkdir(parents=True, exist_ok=True)
    kept = set()
    known = catalog(sys.argv[2])
    for row in listing["models"]:
        name, source = row["name"], manifest.parent / row["nbt"]
        side = json.loads((manifest.parent / row["anchors"]).read_text())
        nbt = read_nbt(source)
        blocks = {tuple(b["pos"]): nbt["palette"][b["state"]]["Name"] for b in nbt["blocks"]}
        if side.get("format") != 1 or side["size"] != list(nbt["size"]):
            problems.append(f"{name}：format 或 size 对不上，anchors {side.get('size')}，nbt {nbt['size']}")
        if any("structure_block" in b or "structure_void" in b for b in blocks.values()):
            problems.append(f"{name}：nbt 里留着结构方块")
        for key, spots in side["anchors"].items():
            if key not in NAMES:
                problems.append(f"{name}：不认识的功能点 {key}")
            for spot in spots:
                if not all(0 <= c < s for c, s in zip(spot, nbt["size"])):
                    problems.append(f"{name}：{key} {spot} 在模板外")
        signs = [{"at": [int(c) for c in spot.split(",")], "lines": lines} for spot, lines in words.get(name, {}).items()]
        written = {tuple(sign["at"]) for sign in signs}
        if written != {pos for pos, block in blocks.items() if block.endswith("_sign")}:
            problems.append(f"{name}：signs.json 和模板里的告示牌对不上")
        props, wrong = accept(name, side.get("props", []), nbt["size"], blocks, side["anchors"], known)
        problems += wrong
        shutil.copyfile(source, out / f"{name}.nbt")
        kept.add(f"{name}.nbt")
        models[row["building"]].append({"template": f"meridian_town:{target['folder']}/{name}", "size": list(nbt["size"]), "front": side["front"],
                                        "weight": row.get("weight", 1), "anchors": side["anchors"], **({"signs": signs} if signs else {}),
                                        **({"props": props} if props else {}), **shore(side)})
    for old in out.glob("*.nbt"):
        if old.name not in kept:
            problems.append(f"{old.name} 不在清单里，要去掉就自己删")
    if problems:
        sys.exit("\n".join(problems))
    buildings = [{**kind, "models": models[kind["id"]]} for kind in listing["kinds"] if models[kind["id"]]]
    structure = {**target["data"], "buildings": buildings}
    (ROOT / f"worldgen/structure/{target['name']}.json").write_text(json.dumps(structure, ensure_ascii=False, indent=2) + "\n")
    print(f"{len(kept)} 份模板，{len(buildings)} 类建筑")


main()
