#!/usr/bin/env python3
"""Build the Japanese handwriting data from KanjiVG and KANJIDIC2.

    python3 tools/build_ja_kanji.py <kanjivg kanji dir> <kanjidic2-en json>

Inputs: the ``kanji/`` directory of a KanjiVG release (https://github.com/KanjiVG/kanjivg,
CC BY-SA 3.0), KANJIDIC2 as JSON from jmdict-simplified (EDRDG, CC BY-SA 4.0), and the app's own
``ja/dict.tsv`` / ``ja/jlpt.tsv`` / ``hanzi/radicals.tsv``. Outputs in app/src/main/assets/ja/:

* ``kanji-strokes.zip``: ``characters/<HEX>.json`` in the format of hanzi/hanzi-strokes.zip
  (Make Me a Hanzi space: 1024 wide, y up, top at 900). KanjiVG has centre lines only, so the
  outlines are the centre lines widened with round caps.
* ``kanji-components.tsv``: the format of hanzi/components.tsv, from KanjiVG's element groups.
* ``kanji.tsv``: readings, meanings, grade, JLPT, stroke count and example words of each sign.
* ``radicals.tsv``: hanzi/radicals.tsv with Japanese radical names and the forms KanjiVG uses.

Requires ``shapely`` and ``svg.path``. Never edit the outputs by hand.
"""

from __future__ import annotations

import json
import re
import sys
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

from shapely.geometry import LineString, MultiPolygon, Polygon
from shapely.geometry.polygon import orient
from svg.path import parse_path

ROOT = Path(__file__).resolve().parent.parent
ASSETS = ROOT / "app/src/main/assets"
OUT = ASSETS / "ja"
KVG = "{http://kanjivg.tagaini.net}"
KVG_NEW = "{https://kanjivg.tagaini.net/}"
SIZE = 109.0
HALF_WIDTH = 3.3
FIXED_ZIP_DATE = (2026, 1, 1, 0, 0, 0)

KANA = [chr(c) for c in range(0x3041, 0x3097)] + [chr(c) for c in range(0x30A1, 0x30FB)] + ["ー", "々", "ゝ", "ゞ", "ヽ", "ヾ"]

# Japanese names of the radicals that have one in common use, by Kangxi number and form.
JAPANESE_RADICAL_NAMES = {
    (1, "一"): "いち", (2, "丨"): "ぼう", (3, "丶"): "てん", (4, "丿"): "の", (5, "乙"): "おつ", (6, "亅"): "はねぼう",
    (7, "二"): "に", (8, "亠"): "なべぶた", (9, "人"): "ひと", (9, "亻"): "にんべん", (10, "儿"): "ひとあし",
    (11, "入"): "いる", (12, "八"): "はち", (13, "冂"): "けいがまえ", (14, "冖"): "わかんむり", (15, "冫"): "にすい",
    (16, "几"): "つくえ", (17, "凵"): "うけばこ", (18, "刀"): "かたな", (18, "刂"): "りっとう", (19, "力"): "ちから",
    (20, "勹"): "つつみがまえ", (21, "匕"): "さじ", (22, "匚"): "はこがまえ", (23, "匸"): "かくしがまえ", (24, "十"): "じゅう",
    (25, "卜"): "ぼく", (26, "卩"): "ふしづくり", (27, "厂"): "がんだれ", (28, "厶"): "む", (29, "又"): "また",
    (30, "口"): "くち", (30, "口-left"): "くちへん", (31, "囗"): "くにがまえ", (32, "土"): "つち", (33, "士"): "さむらい",
    (34, "夂"): "ふゆがしら", (35, "夊"): "すいにょう", (36, "夕"): "ゆうべ", (37, "大"): "だい", (38, "女"): "おんな",
    (39, "子"): "こ", (40, "宀"): "うかんむり", (41, "寸"): "すん", (42, "小"): "しょう", (42, "⺌"): "つかんむり",
    (43, "尢"): "だいのまげあし", (44, "尸"): "しかばね", (45, "屮"): "てつ", (46, "山"): "やま", (47, "川"): "かわ",
    (47, "巛"): "まがりがわ", (48, "工"): "たくみ", (49, "己"): "おのれ", (50, "巾"): "はば", (51, "干"): "かん",
    (52, "幺"): "いとがしら", (53, "广"): "まだれ", (54, "廴"): "えんにょう", (55, "廾"): "にじゅうあし", (56, "弋"): "しきがまえ",
    (57, "弓"): "ゆみ", (58, "彐"): "けいがしら", (59, "彡"): "さんづくり", (60, "彳"): "ぎょうにんべん", (61, "心"): "こころ",
    (61, "忄"): "りっしんべん", (61, "⺗"): "したごころ", (62, "戈"): "ほこづくり", (63, "戸"): "とだれ", (64, "手"): "て",
    (64, "扌"): "てへん", (65, "支"): "しにょう", (66, "攵"): "ぼくづくり", (66, "攴"): "ぼくづくり", (67, "文"): "ぶん",
    (68, "斗"): "とます", (69, "斤"): "おのづくり", (70, "方"): "ほうへん", (71, "无"): "なし", (72, "日"): "ひへん",
    (73, "曰"): "ひらび", (74, "月"): "つきへん", (75, "木"): "きへん", (76, "欠"): "あくび", (77, "止"): "とめる",
    (78, "歹"): "がつへん", (79, "殳"): "るまた", (80, "毋"): "なかれ", (81, "比"): "くらべる", (82, "毛"): "け",
    (83, "氏"): "うじ", (84, "气"): "きがまえ", (85, "水"): "みず", (85, "氵"): "さんずい", (85, "氺"): "したみず",
    (86, "火"): "ひへん", (86, "灬"): "れっか", (87, "爪"): "つめ", (87, "爫"): "つめかんむり", (88, "父"): "ちち",
    (89, "爻"): "こう", (90, "爿"): "しょうへん", (91, "片"): "かたへん", (92, "牙"): "きば", (93, "牛"): "うしへん",
    (94, "犬"): "いぬ", (94, "犭"): "けものへん", (95, "玄"): "げん", (96, "玉"): "たま", (96, "王"): "おうへん",
    (97, "瓜"): "うり", (98, "瓦"): "かわら", (99, "甘"): "かん", (100, "生"): "うまれる", (101, "用"): "もちいる",
    (102, "田"): "たへん", (103, "疋"): "ひき", (104, "疒"): "やまいだれ", (105, "癶"): "はつがしら", (106, "白"): "しろ",
    (107, "皮"): "けがわ", (108, "皿"): "さら", (109, "目"): "めへん", (110, "矛"): "ほこ", (111, "矢"): "やへん",
    (112, "石"): "いしへん", (113, "示"): "しめす", (113, "礻"): "しめすへん", (114, "禸"): "ぐうのあし", (115, "禾"): "のぎへん",
    (116, "穴"): "あなかんむり", (117, "立"): "たつ", (118, "竹"): "たけかんむり", (118, "⺮"): "たけかんむり", (119, "米"): "こめへん",
    (120, "糸"): "いとへん", (121, "缶"): "ほとぎ", (122, "网"): "あみがしら", (122, "罒"): "あみがしら", (123, "羊"): "ひつじ",
    (124, "羽"): "はね", (125, "老"): "おいかんむり", (126, "而"): "しこうして", (127, "耒"): "らいすき", (128, "耳"): "みみへん",
    (129, "聿"): "ふでづくり", (130, "肉"): "にく", (130, "⺼"): "にくづき", (131, "臣"): "しん", (132, "自"): "みずから",
    (133, "至"): "いたる", (134, "臼"): "うす", (135, "舌"): "した", (136, "舛"): "まいあし", (137, "舟"): "ふねへん",
    (138, "艮"): "こんづくり", (139, "色"): "いろ", (140, "艸"): "くさ", (140, "艹"): "くさかんむり", (141, "虍"): "とらかんむり",
    (142, "虫"): "むしへん", (143, "血"): "ち", (144, "行"): "ぎょうがまえ", (145, "衣"): "ころも", (145, "衤"): "ころもへん",
    (146, "襾"): "おおいかんむり", (146, "西"): "にし", (147, "見"): "みる", (148, "角"): "つのへん", (149, "言"): "ごんべん", (149, "訁"): "ごんべん", (120, "糹"): "いとへん", (167, "釒"): "かねへん", (130, "⺼"): "にくづき",
    (150, "谷"): "たに", (151, "豆"): "まめ", (152, "豕"): "いのこ", (153, "豸"): "むじなへん", (154, "貝"): "かいへん",
    (155, "赤"): "あか", (156, "走"): "そうにょう", (157, "足"): "あしへん", (158, "身"): "みへん", (159, "車"): "くるまへん",
    (160, "辛"): "からい", (161, "辰"): "しんのたつ", (162, "辵"): "しんにょう", (162, "辶"): "しんにょう", (162, "⻌"): "しんにょう", (162, "⻍"): "しんにょう", (163, "邑"): "むら",
    (163, "阝-right"): "おおざと", (164, "酉"): "とりへん", (165, "釆"): "のごめ", (166, "里"): "さとへん", (167, "金"): "かねへん",
    (168, "長"): "ながい", (169, "門"): "もんがまえ", (170, "阜"): "おか", (170, "阝-left"): "こざとへん", (171, "隶"): "れいづくり",
    (172, "隹"): "ふるとり", (173, "雨"): "あめかんむり", (174, "青"): "あお", (175, "非"): "あらず", (176, "面"): "めん",
    (177, "革"): "かわへん", (178, "韋"): "なめしがわ", (179, "韭"): "にら", (180, "音"): "おと", (181, "頁"): "おおがい",
    (182, "風"): "かぜ", (183, "飛"): "とぶ", (184, "食"): "しょく", (184, "飠"): "しょくへん", (185, "首"): "くび",
    (186, "香"): "かおり", (187, "馬"): "うまへん", (188, "骨"): "ほねへん", (189, "高"): "たかい", (190, "髟"): "かみがしら",
    (191, "鬥"): "とうがまえ", (192, "鬯"): "ちょう", (193, "鬲"): "かなえ", (194, "鬼"): "きにょう", (195, "魚"): "うおへん",
    (196, "鳥"): "とり", (197, "鹵"): "しお", (198, "鹿"): "しか", (199, "麦"): "むぎ", (199, "麥"): "むぎ", (200, "麻"): "あさかんむり",
    (201, "黄"): "き", (202, "黍"): "きび", (203, "黒"): "くろ", (203, "黑"): "くろ", (204, "黹"): "ふつ", (205, "黽"): "べん",
    (206, "鼎"): "かなえ", (207, "鼓"): "つづみ", (208, "鼠"): "ねずみ", (209, "鼻"): "はな", (210, "齊"): "せい",
    (211, "歯"): "は", (211, "齒"): "は", (212, "龍"): "りゅう", (213, "亀"): "かめ", (213, "龜"): "かめ", (214, "龠"): "やく",
}
# Japanese forms of radicals that the Chinese table writes differently or not at all.
EXTRA_FORMS = {"⻌": 162, "⻍": 162, "訁": 149, "糹": 120, "釒": 167, "⺼": 130, "龶": 96, "罒": 122, "⺮": 118, "⺌": 42, "⺗": 61, "爫": 87,
               "麦": 199, "黒": 203, "歯": 211, "亀": 213, "王": 96, "攵": 66, "戸": 63, "飠": 184, "阝": 170, "西": 146}


def attr(node, name):
    return node.get(KVG + name) or node.get(KVG_NEW + name)


def point(x, y):
    return (x / SIZE * 1024, 900 - y / SIZE * 1024)


def flatten(d: str):
    path = parse_path(d)
    points = []
    for seg in path:
        if type(seg).__name__ == "Move":
            if not points:
                points.append(seg.end)
            continue
        chord = abs(seg.end - seg.start)
        steps = 1 if type(seg).__name__ == "Line" else max(4, min(24, int(chord / 1.5)))
        points.extend(seg.point(i / steps) for i in range(1, steps + 1))
    return [(p.real, p.imag) for p in points]


def rdp(points, eps):
    if len(points) < 3:
        return points
    (x1, y1), (x2, y2) = points[0], points[-1]
    dx, dy = x2 - x1, y2 - y1
    norm = (dx * dx + dy * dy) ** 0.5 or 1e-9
    far, index = -1.0, 0
    for i, (x, y) in enumerate(points[1:-1], 1):
        dist = abs(dy * (x - x1) - dx * (y - y1)) / norm if (dx or dy) else ((x - x1) ** 2 + (y - y1) ** 2) ** 0.5
        if dist > far:
            far, index = dist, i
    if far <= eps:
        return [points[0], points[-1]]
    return rdp(points[: index + 1], eps)[:-1] + rdp(points[index:], eps)


def outline(points):
    line = LineString(points) if len(points) > 1 and LineString(points).length > 0.1 else None
    shape = (line or LineString([points[0], (points[0][0] + 0.01, points[0][1])])).buffer(HALF_WIDTH, quad_segs=4)
    shape = shape.simplify(0.15)
    if isinstance(shape, MultiPolygon):
        shape = max(shape.geoms, key=lambda g: g.area)
    # A looping stroke (あ, の, ゆ) leaves a hole; it is drawn the other way round so non-zero filling keeps it open.
    shape = orient(shape, sign=1.0)

    def ring_path(ring):
        coords = [tuple(round(v) for v in point(x, y)) for x, y in list(ring.coords)[:-1]]
        dedup = [c for i, c in enumerate(coords) if i == 0 or c != coords[i - 1]]
        return "M " + " L ".join(f"{x} {y}" for x, y in dedup) + " Z"

    holes = [ring for ring in shape.interiors if Polygon(ring).area > 4]
    return " ".join(ring_path(ring) for ring in [shape.exterior] + holes)


def stroke_paths(root):
    paths = [p for p in root.iter("{http://www.w3.org/2000/svg}path")]

    def number(p):
        m = re.search(r"-s(\d+)", p.get("id", ""))
        return int(m.group(1)) if m else 0

    return sorted(paths, key=number)


def stroke_data(sign, svg_root):
    group = next(g for g in svg_root.iter("{http://www.w3.org/2000/svg}g") if g.get("id", "").startswith("kvg:StrokePaths"))
    strokes, medians = [], []
    for p in stroke_paths(group):
        pts = flatten(p.get("d"))
        simple = rdp(pts, 0.8)
        medians.append([[round(v) for v in point(x, y)] for x, y in simple])
        strokes.append(outline(pts))
    return {"character": sign, "strokes": strokes, "medians": medians}


IDS_BY_POSITIONS = {("left", "right"): "⿰", ("top", "bottom"): "⿱"}
OPEN_BELOW = set("門冂几風凡同鬥")
OPEN_ABOVE = set("凵")
OPEN_RIGHT = set("匚匸")

# Unnamed groups checked against the element groups in KanjiVG r20260714.
# Keep their source stroke numbers, and require the expected size before naming a group.
CHECKED_GROUPS = {
    "漢": {"right": ("𦰩", 10)},
    "難": {"left": ("⿳艹口夫", 10)},
    "愛": {"bottom": ("⿳冖心夂", 9)},
    "夢": {"top": ("⿳艹罒冖", 10)},
    "親": {"left": ("⿱立木", 9)},
    "新": {"left": ("⿱立木", 9)},
    "夏": {"top": ("⿱一自", 7)},
}


def components(sign, svg_root, radical_forms):
    paths = {}
    root = next((g for g in svg_root.iter("{http://www.w3.org/2000/svg}g") if g.get("id") == "kvg:" + f"{ord(sign):05x}"), None)
    if root is None:
        return None
    order = stroke_paths(root)
    for i, p in enumerate(order):
        paths[p] = i
    node = root
    # A wrapper group around the whole sign.
    while True:
        kids = list(node)
        if len(kids) == 1 and kids[0].tag.endswith("g") and not attr(kids[0], "position"):
            node = kids[0]
        else:
            break
    units = []  # [elements, position, phon, radical, strokes]
    for child in node:
        child_strokes = [paths[p] for p in (child.iter("{http://www.w3.org/2000/svg}path") if child.tag.endswith("g") else [child]) if p in paths]
        if child.tag.endswith("path"):
            units.append({"element": None, "position": None, "phon": False, "radical": False, "strokes": child_strokes, "part": None})
            continue
        element, part = attr(child, "element"), attr(child, "part")
        position = attr(child, "position")
        checked = CHECKED_GROUPS.get(sign, {}).get(position)
        if not element and checked and len(child_strokes) == checked[1]:
            element = checked[0]
        unit = {"element": element, "position": position, "phon": attr(child, "phon") is not None,
                "radical": attr(child, "radical") in ("general", "tradit", "nelson"), "strokes": child_strokes, "part": part}
        same = next((u for u in units if part and u["part"] and u["element"] == element), None)
        if same:
            same["strokes"] += child_strokes
            same["phon"] |= unit["phon"]
            same["radical"] |= unit["radical"]
        else:
            units.append(unit)
    ids = "？"
    positions = [u["position"] for u in units]
    if len(units) >= 2 and all(u["element"] for u in units):
        ordered = units
        key = tuple(positions)
        if key in IDS_BY_POSITIONS:
            ids = IDS_BY_POSITIONS[key]
        elif len(units) == 3 and set(positions) <= {"left", "right", None} and positions[0] == "left" and positions[-1] == "right":
            ids = "⿲"
        elif len(units) == 3 and set(positions) <= {"top", "bottom", None} and positions[0] == "top" and positions[-1] == "bottom":
            ids = "⿳"
        elif len(units) == 2:
            # "kamaec", "tarec", "nyoc" name the enclosed part.
            enclosing = next((u for u in units if (u["position"] or "").startswith(("kamae", "tare", "nyo"))
                              and not u["position"].endswith("c")), None)
            if enclosing:
                inner = next(u for u in units if u is not enclosing)
                ordered = [enclosing, inner]
                pos, el = enclosing["position"], enclosing["element"]
                if pos.startswith("tare"):
                    ids = "⿸"
                elif pos.startswith("nyo"):
                    ids = "⿺"
                elif el == "行":
                    ids = "⿻"
                elif el in OPEN_BELOW:
                    ids = "⿵"
                elif el in OPEN_ABOVE:
                    ids = "⿶"
                elif el in OPEN_RIGHT:
                    ids = "⿷"
                elif el == "囗" or not enclosing["part"]:
                    ids = "⿴"
                else:
                    ids = "⿻"
        if ids != "？":
            units = ordered
            ids += "".join(u["element"] for u in units)
    stroke_map = ["-"] * len(order)
    if ids != "？":
        for index, unit in enumerate(units):
            for s in unit["strokes"]:
                stroke_map[s] = str(index)
    radical = ""
    for kind in ("general", "tradit", "nelson"):
        group = next((g for g in root.iter("{http://www.w3.org/2000/svg}g") if attr(g, "radical") == kind and attr(g, "element")), None)
        if group is not None:
            radical = attr(group, "element")
            break
    roles = ""
    if ids != "？" and len(units) == 2:
        phon = [u for u in units if u["phon"]]
        rad = [u for u in units if u["radical"] and not u["phon"]]
        if len(phon) == 1 and len(rad) == 1:
            roles = f"{rad[0]['element']}|{phon[0]['element']}"
    return ids, radical, stroke_map, roles


def radical_numbers():
    rows = []
    for line in (ASSETS / "hanzi/radicals.tsv").read_text(encoding="utf-8").splitlines():
        if line.startswith("#") or not line.strip():
            continue
        form, number, name = line.split("\t")[:3]
        rows.append((form, int(number), name))
    return rows


def main():
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    kvg_dir, kanjidic_path = Path(sys.argv[1]), Path(sys.argv[2])
    kanjidic = {c["literal"]: c for c in json.loads(kanjidic_path.read_text(encoding="utf-8"))["characters"]}
    signs = [k for k, c in kanjidic.items() if (c["misc"].get("grade") or 99) <= 10 or c["misc"].get("jlptLevel")]
    jlpt_words = {}
    for line in (ASSETS / "ja/jlpt.tsv").read_text(encoding="utf-8").splitlines():
        word, level = line.split("\t")
        jlpt_words[word] = int(level)
    signs += [ch for word in jlpt_words for ch in word if ch in kanjidic]
    signs = sorted(set(signs)) + KANA
    def has_svg(s):
        return len(s) == 1 and (kvg_dir / f"{ord(s):05x}.svg").is_file()

    signs = [s for s in dict.fromkeys(signs) if has_svg(s)]
    radicals = radical_numbers()
    first_form = {}
    for form, number, _ in radicals:
        first_form.setdefault(number, form)
    # Components and radical forms get their own glyphs, so they can be written alone (氵, 龶, 糹).
    parsed = {}
    for sign in signs:
        if sign in kanjidic:
            parsed[sign] = components(sign, ET.parse(kvg_dir / f"{ord(sign):05x}.svg").getroot(), first_form)
    extra = {form for form, _, _ in radicals} | set(EXTRA_FORMS)
    extra |= {ch for result in parsed.values() if result and result[0] != "？" for ch in result[0][1:]}
    extra |= {result[1] for result in parsed.values() if result and result[1]}
    added = sorted(ch for ch in extra if ch not in parsed and ch not in signs and has_svg(ch))
    kana_index = signs.index(KANA[0]) if KANA[0] in signs else len(signs)
    signs = signs[:kana_index] + added + signs[kana_index:]
    for sign in added:
        parsed[sign] = components(sign, ET.parse(kvg_dir / f"{ord(sign):05x}.svg").getroot(), first_form)
    print(f"{len(signs)} signs with KanjiVG data, {len(added)} of them components", file=sys.stderr)

    OUT.mkdir(parents=True, exist_ok=True)
    rows, mismatched = [], []
    with zipfile.ZipFile(OUT / "kanji-strokes.zip", "w", zipfile.ZIP_DEFLATED, compresslevel=9) as archive:
        for sign in signs:
            svg_root = ET.parse(kvg_dir / f"{ord(sign):05x}.svg").getroot()
            data = stroke_data(sign, svg_root)
            info = zipfile.ZipInfo(f"characters/{ord(sign):X}.json", FIXED_ZIP_DATE)
            info.compress_type = zipfile.ZIP_DEFLATED
            archive.writestr(info, json.dumps(data, ensure_ascii=False, separators=(",", ":")))
            counts = (kanjidic.get(sign) or {}).get("misc", {}).get("strokeCounts") or []
            if counts and len(data["strokes"]) not in counts:
                mismatched.append(sign)
            if parsed.get(sign):
                if True:
                    ids, radical, stroke_map, roles = parsed[sign]
                    if not radical and sign in kanjidic:
                        number = next((r["value"] for r in kanjidic[sign]["radicals"] if r["type"] == "classical"), None)
                        radical = first_form.get(number, "")
                    rows.append(f"{sign}\t{ids}\t{radical}\t{','.join(stroke_map)}\t{roles}")
    print(f"stroke count differs from KANJIDIC2: {''.join(mismatched)}", file=sys.stderr)
    (OUT / "kanji-components.tsv").write_text(
        "# character\tIDS\tradical\tstroke component paths\tsemantic|phonetic (KanjiVG elements, tools/build_ja_kanji.py)\n"
        + "\n".join(rows) + "\n", encoding="utf-8")

    # Dictionary: Russian meaning of the sign as a word, example words.
    single, examples = {}, {s: [] for s in signs if s in kanjidic}
    with (ASSETS / "ja/dict.tsv").open(encoding="utf-8") as dictionary:
        for line in dictionary:
            key, *entries = line.rstrip("\n").split("\t")
            for e in entries:
                f = e.split("|")
                if len(f) < 6 or f[0] != key:
                    continue
                word, reading, common, russian = f[0], f[1], f[3] == "1", [g for g in f[4].split("¦") if g]
                level = int(f[6]) if len(f) > 6 and f[6].isdigit() else 0
                if len(word) == 1 and word in examples and russian:
                    rank = (not common, level == 0)
                    if word not in single or rank < single[word][0]:
                        single[word] = (rank, russian[0])
                if 1 < len(word) <= 4 and russian and (common or level):
                    for ch in set(word):
                        if ch in examples:
                            examples[ch].append(((level or 9), not common, len(word), word, reading, russian[0]))

    def clean(text):
        return re.sub(r"[\t|;]", " ", text).strip()

    def short(text):
        # dict.tsv glosses are senses joined by "; ", with grammar notes in brackets: the first plain sense.
        for piece in re.split(r";\s*|\s{2,}", text):
            piece = re.sub(r"^\([^)]*\)\s*", "", piece.strip())
            piece = re.sub(r"\s*\[[^]]*\]", "", piece).strip(" ,;")
            if piece and not piece.startswith(("(", "～", "а)")):
                return clean(piece)[:60]
        return ""

    out = ["# sign\ton\tkun\tRussian\tEnglish (¦)\tgrade\tJLPT (old 4..1)\tstrokes\tfrequency\texamples word|reading|Russian;…"]
    for sign in signs:
        c = kanjidic.get(sign)
        if not c:
            continue
        groups = (c.get("readingMeaning") or {}).get("groups") or []
        readings = [r for g in groups for r in g["readings"]]
        on = "、".join(r["value"] for r in readings if r["type"] == "ja_on")
        kun = "、".join(r["value"].replace(".", "(", 1) + (")" if "." in r["value"] else "") for r in readings if r["type"] == "ja_kun")
        english = "¦".join(clean(m["value"]) for g in groups for m in g["meanings"] if m["lang"] == "en")
        misc = c["misc"]
        picked, seen = [], set()
        for item in sorted(examples.get(sign, [])):
            if item[3] in seen:
                continue
            seen.add(item[3])
            meaning = short(item[5])
            if not meaning:
                continue
            picked.append(f"{item[3]}|{item[4]}|{meaning}")
            if len(picked) == 8:
                break
        out.append("\t".join([sign, on, kun, short(single.get(sign, (None, ""))[1]), english, str(misc.get("grade") or ""),
                              str(misc.get("jlptLevel") or ""), str((misc.get("strokeCounts") or [""])[0]),
                              str(misc.get("frequency") or ""), ";".join(picked)]))
    (OUT / "kanji.tsv").write_text("\n".join(out) + "\n", encoding="utf-8")
    # Meanings and hints written for learners (data/ja/kanji_ru.tsv, ja/hints.tsv).
    import ja_kanji_ru
    ja_kanji_ru.apply()

    seen_forms = {form for form, _, _ in radicals}
    lines = ["# form\tKangxi radical number\tJapanese name — Russian name (tools/build_ja_kanji.py from hanzi/radicals.tsv)"]
    by_number = {}
    for form, number, name in radicals:
        by_number.setdefault(number, name)
        jp = JAPANESE_RADICAL_NAMES.get((number, form))
        lines.append(f"{form}\t{number}\t{jp + ' — ' + name if jp else name}")
    for form, number in EXTRA_FORMS.items():
        if form not in seen_forms:
            jp = JAPANESE_RADICAL_NAMES.get((number, form))
            name = by_number.get(number, "")
            lines.append(f"{form}\t{number}\t{jp + ' — ' + name if jp else name}")
    (OUT / "radicals.tsv").write_text("\n".join(lines) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
