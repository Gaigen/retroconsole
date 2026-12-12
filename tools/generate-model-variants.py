
from pathlib import Path
import base64
import io
import itertools
import json

from PIL import Image, ImageOps

# The project files are self-contained Blockbench Java models.
CATALOG = (
    ("console-disc", "disc_top", "graphite", ("cool_side", "lid", "lid_top")),
    ("console-disc-window", "disc_window", "graphite", ("body_dark", "lid_green", "vents")),
    ("console-disc-drawer", "disc_drawer", "cream", ("case_fog", "side_cooled", "roof")),
    ("console-cart-recess", "cart_recess", "graphite", ("charcoal", "char_vents", "lid", "shoulder")),
    ("console-cart-front", "cart_front", "cream", ("cream", "cream_vents", "cream_roof")),
    ("console-cart-rails", "cart_rails", "graphite", ("graphite", "sage", "green_vents")),
)
PADS = (
    ("pad-study-brick", "two_button", "cream", ("plastic_sand", "plastic_shadow")),
    ("pad-study-step", "stepped", "cream", ("plastic_sand", "plastic_light", "plastic_shadow")),
    ("pad-study-grip", "short_grip", "graphite", ("graphite", "graphite_light")),
)
TONES = {"cream": (186, 174, 151), "graphite": (69, 75, 76), "lavender": (157, 137, 181)}
POWER = ("off", "standby", "running", "loading")
ROTATIONS = {"north": 0, "south": 180, "east": 90, "west": 270}
ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "common/src/main/resources/assets/retroconsole"
SOURCES = ROOT / "docs/model-variants"
JAVA = ROOT / "common/src/main/java/com/retroconsole/block"

def read_json(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))

def write_json(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

def texture_png(source):
    return Image.open(io.BytesIO(base64.b64decode(source.split(",", 1)[1]))).convert("RGBA")

def pack_textures(textures, main, body, original_tone, tone):
    # A full 16-pixel source tile sits inside a 32-pixel padded cell to keep
    # lower mip levels of one material from sampling the next material.
    size = 128 if len(textures) <= 16 else 256
    atlas = Image.new("RGBA", (size, size))
    baseline = sum(main.convert("L").getdata()) / (16 * 16)
    for index, (name, image) in enumerate(textures):
        if name in body and tone != original_tone:
            rgb = TONES[tone]
            mono = image.convert("L")
            channels = [mono.point(lambda v: max(0, min(255, v - baseline + c))) for c in rgb]
            image = Image.merge("RGBA", (*channels, image.getchannel("A")))
        if name == "smoke":
            # The solid block layer uses an opaque pixel-glass tile.
            image = ImageOps.colorize(image.convert("L"), "#22272a", "#bfc5af").convert("RGBA")
        x, y = 32 * (index % (size // 32)), 32 * (index // (size // 32))
        atlas.paste(image.resize((32, 32), Image.Resampling.NEAREST), (x, y))
        # Extend the edge pixels into the gutters without scaling the source tile.
        for edge, target in [
            ((0, 0, 16, 1), (x+8, y, x+24, y+8)),
            ((0, 15, 16, 16), (x+8, y+24, x+24, y+32)),
            ((0, 0, 1, 16), (x, y+8, x+8, y+24)),
            ((15, 0, 16, 16), (x+24, y+8, x+32, y+24)),
        ]:
            left, top, right, bottom = target
            atlas.paste(image.crop(edge).resize((right-left, bottom-top)), (left, top))
        atlas.paste(image, (x+8, y+8))
    return atlas

def element(cube, textures, atlas_size, is_pad):
    face_data = {}
    for direction, face in cube["faces"].items():
        index = face["texture"]
        name = textures[index][0]
        if name == "amber" and not is_pad:
            face_data[direction] = {"texture": "#power", "uv": face["uv"]}
            continue
        x = 32 * (index % (atlas_size // 32)) + 8
        y = 32 * (index // (atlas_size // 32)) + 8
        face_data[direction] = {
            "texture": "#atlas",
            "uv": [round((v + (y if i % 2 else x)) * 16 / atlas_size, 6)
                   for i, v in enumerate(face["uv"])],
        }
    # The pad sources rest on a table. Centre them about the item pivot.
    y_offset = 7.25 if is_pad else 0
    return {
        "name": cube["name"], "from": [cube["from"][0], cube["from"][1] + y_offset, cube["from"][2]],
        "to": [cube["to"][0], cube["to"][1] + y_offset, cube["to"][2]], "faces": face_data,
    }

def loading_parts(style, model, geometry):
    groups = {child: group["name"] for group in model["outliner"] if isinstance(group, dict)
              for child in group["children"]}
    housing, mechanism, media = [], [], []
    for cube, part in zip(model["elements"], geometry):
        group = groups.get(cube["uuid"])
        name = cube["name"]
        if group == "Картридж" or name.startswith(("Drive/Disc ", "Drawer/Disc ")):
            media.append(part)
        elif group in ("Крышка", "Дверца", "Лоток") or (
                style == "disc_top" and name.startswith("Disc lid ")):
            mechanism.append(part)
        else:
            housing.append(part)
        if style == "disc_top" and name.startswith("Lid well "):
            media.append(top_disc_strip(part))
    return housing, mechanism, media

def top_disc_strip(well):
    # The disc copies the shape of the recessed well with a rim left visible.
    x0, _, z0 = well["from"]
    x1, _, z1 = well["to"]
    cx, cz, scale = 8, 8.7, 0.78
    low = [cx + (x0 - cx)*scale, 4.75, cz + (z0 - cz)*scale]
    high = [cx + (x1 - cx)*scale, 4.90, cz + (z1 - cz)*scale]
    return {"name": "Disc", "from": low, "to": high, "faces": {
        side: {"texture": "#disc", "uv": [low[0], low[2], high[0], high[2]]}
        for side in well["faces"]}}

def generate_model(entry, is_pad):
    source, style, original_tone, body = entry
    model = read_json(SOURCES / (source + ".bbmodel"))
    textures = [(Path(t["name"]).stem, texture_png(t["source"])) for t in model["textures"]]
    if not all(im.size == (16, 16) for _, im in textures):
        raise ValueError(f"{source} has a texture other than 16×16")
    by_name = dict(textures)
    prefix = f"item/gamepad/{style}" if is_pad else f"block/console/{style}"
    geometry = [element(cube, textures, 128 if len(textures) <= 16 else 256, is_pad)
                for cube in model["elements"]]
    cartridge = {child for group in model["outliner"] if isinstance(group, dict)
                 and group["name"] == "Картридж" for child in group["children"]}
    unloaded = [part for cube, part in zip(model["elements"], geometry) if cube["uuid"] not in cartridge]
    texture_dir = ASSETS / "textures" / prefix
    texture_dir.mkdir(parents=True, exist_ok=True)
    for tone in TONES:
        atlas = pack_textures(textures, by_name[body[0]], body, original_tone, tone)
        atlas.save(texture_dir / (tone + ".png"), optimize=True)

    geom_parent = "retroconsole:item/gamepad/held_catalog" if is_pad else "minecraft:block/block"
    default_particle = "retroconsole:block/chassis_particle"
    geom_textures = {"particle": default_particle}
    model_dir = ASSETS / "models" / prefix
    if is_pad:
        write_json(model_dir / "geometry.json", {"parent": geom_parent, "textures": geom_textures,
                                                "elements": geometry})
        for tone in TONES:
            write_json(model_dir / (tone + ".json"),
                       {"parent": f"retroconsole:{prefix}/geometry",
                        "textures": {"atlas": f"retroconsole:{prefix}/{tone}"}})
        return None

    write_json(model_dir / "geometry.json", {"parent": geom_parent, "textures": geom_textures,
                                            "elements": unloaded})
    if cartridge:
        write_json(model_dir / "loaded.json", {"parent": f"retroconsole:{prefix}/geometry",
                                              "elements": geometry})
    housing, mechanism, media = loading_parts(style, model, geometry)
    write_json(model_dir / "inserting.json", {"parent": f"retroconsole:{prefix}/geometry",
                                             "elements": housing})
    for part, elements in (("mechanism", mechanism), ("media", media)):
        if not elements:
            continue
        write_json(model_dir / "motion" / (part + ".json"),
                   {"parent": geom_parent, "textures": geom_textures, "elements": elements})
        for tone in TONES:
            materials = {"atlas": f"retroconsole:{prefix}/{tone}",
                         "power": "retroconsole:block/console/led_loading"}
            if style == "disc_top":
                materials["disc"] = "retroconsole:block/console/media_disc"
            write_json(model_dir / "motion" / f"{part}_{tone}.json",
                       {"parent": f"retroconsole:{prefix}/motion/{part}", "textures": materials})
    for tone, power in itertools.product(TONES, POWER):
        stem = power if tone == "cream" else f"{power}_{tone}"
        parent = "inserting" if power == "loading" else (
            "loaded" if cartridge and power in ("standby", "running") else "geometry"
        )
        write_json(model_dir / (stem + ".json"), {
            "parent": f"retroconsole:{prefix}/{parent}",
            "textures": {"atlas": f"retroconsole:{prefix}/{tone}",
                         "power": f"retroconsole:block/console/led_{power}"},
        })
    return unloaded, geometry

def format_shapes(shapes):
    groups = []
    cases = []
    for _, style, _, _ in CATALOG:
        unloaded, loaded = shapes[style]
        name = style.upper()
        for state, elements in ([("OFF", unloaded), ("RUNNING", loaded)] if unloaded != loaded
                                else [("OFF", unloaded)]):
            boxes = ["            {" + ", ".join(f"{n:g}" for n in e["from"] + e["to"]) + "},"
                     for e in elements]
            groups.append(f"    private static final double[][] {name}_{state} = {{\n" +
                          "\n".join(boxes) + "\n    };")
        expression = f"{name}_OFF" if unloaded == loaded else f"seated ? {name}_RUNNING : {name}_OFF"
        cases.append(f"            case {name} -> {expression};")
    return """package com.retroconsole.block;

/** Collision and selection geometry generated by tools/generate-model-variants.py. */
final class CatalogConsoleShapes {

""" + "\n\n".join(groups) + """

    private CatalogConsoleShapes() {}

    static double[][] boxes(ConsoleStyle style, ConsoleState state) {
        boolean seated = state == ConsoleState.RUNNING || state == ConsoleState.STANDBY;
        return switch (style) {
""" + "\n".join(cases) + """
            default -> throw new IllegalArgumentException("Unknown catalog chassis: " + style);
        };
    }
}
"""

def generate_cabinet():
    source = read_json(SOURCES / "crt-cabinet.bbmodel")
    texture = source["textures"][0]["source"].split(",", 1)[1]
    path = ASSETS / "textures/block/crt_finish.png"
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(base64.b64decode(texture))
    parts = []
    for cube in source["elements"]:
        parts.append({"name": cube["name"], "from": cube["from"], "to": cube["to"],
                      "faces": {side: dict(face, texture="#atlas") for side, face in cube["faces"].items()}})
    write_json(ASSETS / "models/block/screen/cabinet_1x1.json", {
        "parent": "retroconsole:item/screen/held",
        "textures": {"atlas": "retroconsole:block/crt_finish", "particle": "retroconsole:block/chassis_particle"},
        "elements": parts,
    })

def generate():
    generate_cabinet()
    shapes = {entry[1]: generate_model(entry, False) for entry in CATALOG}
    for entry in PADS:
        generate_model(entry, True)
    (JAVA / "CatalogConsoleShapes.java").write_text(format_shapes(shapes), encoding="utf-8")
    blockstate_path = ASSETS / "blockstates/retro_console.json"
    blockstate = read_json(blockstate_path)
    legacy = {key: model for key, model in blockstate["variants"].items()
              if ",state=standby," in key and not any(f",style={style}," in key for _, style, _, _ in CATALOG)}
    for key, model in legacy.items():
        blockstate["variants"][key.replace(",state=standby,", ",state=loading,")] = model
    for (_, style, _, _), (facing, angle), power, tone in itertools.product(
            CATALOG, ROTATIONS.items(), POWER, TONES):
        stem = power if tone == "cream" else f"{power}_{tone}"
        variant = {"model": f"retroconsole:block/console/{style}/{stem}"}
        if angle:
            variant["y"] = angle
        blockstate["variants"][f"facing={facing},style={style},state={power},tone={tone}"] = variant
    write_json(blockstate_path, blockstate)
    item_path = ASSETS / "models/item/gamepad.json"
    item = read_json(item_path)
    item["overrides"] = [look for look in item["overrides"] if look["predicate"]["custom_model_data"] < 9]
    for index, ((_, design, _, _), tone) in enumerate(itertools.product(PADS, TONES), 9):
        item["overrides"].append({"predicate": {"custom_model_data": index},
                                  "model": f"retroconsole:item/gamepad/{design}/{tone}"})
    write_json(item_path, item)

    tray = read_json(SOURCES / "console-disc-drawer.bbmodel")
    disc = next(texture for texture in tray["textures"] if texture["name"] == "disc_face.png")
    texture_png(disc["source"]).save(ASSETS / "textures/block/console/media_disc.png")
    for power, colour in zip(POWER, ((66, 50, 39), (145, 96, 42), (245, 173, 71), (190, 112, 47))):
        image = Image.new("RGB", (16, 16), colour)
        image.save(ASSETS / f"textures/block/console/led_{power}.png")

if __name__ == "__main__":
    generate()
