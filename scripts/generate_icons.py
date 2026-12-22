#!/usr/bin/env python3
"""Regenerate the checked-in icon assets from assets/icons/rss-reader-icon.svg.

Requires Python 3 and Inkscape on PATH. Not invoked by Gradle or CI.
"""
from copy import deepcopy
from pathlib import Path
import struct
import subprocess
from tempfile import TemporaryDirectory
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "assets/icons"
RES = ROOT / "app/src/main/res"
SOURCE = ASSETS / "rss-reader-icon.svg"
SVG_NS = "http://www.w3.org/2000/svg"
ANDROID_NS = "http://schemas.android.com/apk/res/android"
DENSITIES = {
    "mdpi": (48, 108),
    "hdpi": (72, 162),
    "xhdpi": (96, 216),
    "xxhdpi": (144, 324),
    "xxxhdpi": (192, 432),
}
ET.register_namespace("", SVG_NS)
ET.register_namespace("android", ANDROID_NS)


def svg_tag(name):
    return f"{{{SVG_NS}}}{name}"


def by_id(root, id_):
    result = root.find(f".//*[@id='{id_}']")
    if result is None:
        raise ValueError(f"Missing SVG element: {id_}")
    return result


def group_only(source, id_):
    root = deepcopy(source)
    for child in list(root):
        if child.tag == svg_tag("g") and child.get("id") != id_:
            root.remove(child)
    return root


def adaptive_foreground(source):
    root = group_only(source, "foreground")
    foreground = by_id(root, "foreground")
    cards = by_id(root, "cards")
    underlay = by_id(root, "front-card-underlay")
    cards.remove(underlay)
    # Punch out the rear cards where the front card occludes them.
    # This preserves the front card's fade while allowing the independently
    # moving adaptive background to show through without a rectangular seam.
    defs = root.find(svg_tag("defs"))
    mask = ET.SubElement(defs, svg_tag("mask"), {
        "id": "rear-card-mask", "maskUnits": "userSpaceOnUse",
        "x": "0", "y": "0", "width": "1254", "height": "1254",
        "style": "mask-type:luminance",
    })
    ET.SubElement(mask, svg_tag("rect"), {
        "width": "1254", "height": "1254", "fill": "white",
    })
    ET.SubElement(mask, svg_tag("path"), {
        "d": by_id(root, "front-card").get("d"), "fill": "black",
    })
    rear = ET.Element(svg_tag("g"), {"mask": "url(#rear-card-mask)"})
    for id_ in ("back-card", "middle-card"):
        card = by_id(root, id_)
        cards.remove(card)
        rear.append(card)
    cards.insert(0, rear)
    # 108-dp canvas: change the composition to keep the visual mark
    # within the centered 66-dp circular safe zone of adaptive icons.
    root.remove(foreground)
    safe = ET.SubElement(root, svg_tag("g"), {
        "transform": "translate(547 547) scale(0.56) translate(-547 -547)",
    })
    safe.append(foreground)
    return root


def legacy_icon(source):
    root = deepcopy(source)
    defs = root.find(svg_tag("defs"))
    clip = ET.SubElement(defs, svg_tag("clipPath"), {"id": "legacy-mask"})
    ET.SubElement(clip, svg_tag("rect"), {
        "width": "1094", "height": "1094", "rx": "250",
    })
    group = ET.SubElement(root, svg_tag("g"), {"clip-path": "url(#legacy-mask)"})
    for id_ in ("background", "foreground"):
        layer = by_id(root, id_)
        root.remove(layer)
        group.append(layer)
    return root


def android_attr(**attrs):
    return {f"{{{ANDROID_NS}}}{key}": str(value) for key, value in attrs.items()}


def write_xml(root, path):
    path.parent.mkdir(parents=True, exist_ok=True)
    ET.indent(root, space="    ")
    ET.ElementTree(root).write(path, encoding="utf-8", xml_declaration=True)
    with path.open("ab") as file:
        file.write(b"\n")


def rss_vector(source, dp, viewport, symbol_width, path):
    # The source glyph is the two waves plus the dot, without the card stack.
    # Center its actual bounds rather than the original asymmetrical composition.
    scale = symbol_width / 551
    group_transform = {
        "scaleX": scale, "scaleY": scale,
        "translateX": viewport / 2 - 471.5 * scale,
        "translateY": viewport / 2 - 753.5 * scale,
    }
    vector = ET.Element("vector", android_attr(width=f"{dp}dp", height=f"{dp}dp",
                                              viewportWidth=viewport, viewportHeight=viewport))
    group = ET.SubElement(vector, "group", android_attr(**{
        key: f"{value:.8f}" for key, value in group_transform.items()
    }))
    for id_ in ("outer-wave", "inner-wave"):
        d = by_id(source, id_).get("d")
        ET.SubElement(group, "path", android_attr(fillColor="#FFFFFFFF", pathData=" ".join(d.split())))
    dot = by_id(source, "rss-dot")
    cx, cy, r = (float(dot.get(attr)) for attr in ("cx", "cy", "r"))
    d = f"M{cx-r:g},{cy:g} a{r:g},{r:g} 0 1,0 {2*r:g},0 a{r:g},{r:g} 0 1,0 {-2*r:g},0 Z"
    ET.SubElement(group, "path", android_attr(fillColor="#FFFFFFFF", pathData=d))
    write_xml(vector, path)


def adaptive_xml(api_level):
    root = ET.Element("adaptive-icon")
    ET.SubElement(root, "background", android_attr(drawable="@mipmap/ic_launcher_background"))
    ET.SubElement(root, "foreground", android_attr(drawable="@mipmap/ic_launcher_foreground"))
    if api_level >= 33:
        ET.SubElement(root, "monochrome", android_attr(drawable="@drawable/ic_launcher_monochrome"))
    write_xml(root, RES / f"mipmap-anydpi-v{api_level}/ic_launcher.xml")


def render(svg, output, size):
    output.parent.mkdir(parents=True, exist_ok=True)
    subprocess.run(["inkscape", str(svg), f"--export-filename={output}",
                    f"--export-width={size}", f"--export-height={size}"], check=True)
    # Validate PNG signature, square dimensions, 8-bit RGBA.
    with output.open("rb") as file:
        header = file.read(26)
    assert header[:8] == b"\x89PNG\r\n\x1a\n" and header[12:16] == b"IHDR", output
    assert struct.unpack(">IIBB", header[16:26]) == (size, size, 8, 6), output


def main():
    source = ET.parse(SOURCE).getroot()
    assert source.get("viewBox") == "0 0 1094 1094", "Review scaling for a changed viewBox"
    with TemporaryDirectory() as tmp:
        tmp = Path(tmp)
        for name, artwork in (
            ("background", group_only(source, "background")),
            ("foreground", adaptive_foreground(source)),
            ("legacy", legacy_icon(source)),
        ):
            write_xml(artwork, tmp / f"{name}.svg")
        for density, (legacy_px, layer_px) in DENSITIES.items():
            dest = RES / f"mipmap-{density}"
            render(tmp / "background.svg", dest / "ic_launcher_background.png", layer_px)
            render(tmp / "foreground.svg", dest / "ic_launcher_foreground.png", layer_px)
            render(tmp / "legacy.svg", dest / "ic_launcher.png", legacy_px)
        play = ASSETS / "play-store-icon.png"
        render(SOURCE, play, 512)
        assert play.stat().st_size <= 1024 * 1024, "Play icon must not exceed 1 MiB"

    rss_vector(source, 108, 108, 49, RES / "drawable/ic_launcher_monochrome.xml")
    rss_vector(source, 24, 24, 20, RES / "drawable/ic_notification.xml")
    adaptive_xml(26)
    adaptive_xml(33)
    print("Generated all launcher, themed, notification and Play Store icons.")


if __name__ == "__main__":
    main()
