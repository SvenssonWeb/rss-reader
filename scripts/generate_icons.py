#!/usr/bin/env python3
"""Regenerate the checked-in icon assets from assets/icons/rss-reader-icon.svg.

Requires Python 3 and Inkscape on PATH. Not invoked by Gradle or CI.
"""
from pathlib import Path
import struct
import subprocess
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "assets/icons"
RES = ROOT / "app/src/main/res"
SOURCE = ASSETS / "rss-reader-icon.svg"
SVG_NS = "http://www.w3.org/2000/svg"
ANDROID_NS = "http://schemas.android.com/apk/res/android"
AAPT_NS = "http://schemas.android.com/aapt"
ET.register_namespace("aapt", AAPT_NS)
ET.register_namespace("", SVG_NS)
ET.register_namespace("android", ANDROID_NS)


def svg_tag(name):
    return f"{{{SVG_NS}}}{name}"


def by_id(root, id_):
    result = root.find(f".//*[@id='{id_}']")
    if result is None:
        raise ValueError(f"Missing SVG element: {id_}")
    return result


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
    for d in rss_paths(source):
        ET.SubElement(group, "path", android_attr(fillColor="#FFFFFFFF", pathData=d))
    write_xml(vector, path)


def data(element):
    return " ".join(element.attrib["d"].split())


def rss_paths(source):
    dot = by_id(source, "rss-dot")
    cx, cy, r = (float(dot.attrib[key]) for key in ("cx", "cy", "r"))
    circle = f"M{cx-r:g},{cy:g} a{r:g},{r:g} 0 1,0 {2*r:g},0 a{r:g},{r:g} 0 1,0 {-2*r:g},0 Z"
    return data(by_id(source, "outer-wave")), data(by_id(source, "inner-wave")), circle


def gradient(source, path, attr, ref, bounds=None):
    """Translate the master's SVG paint servers into inline Android gradients."""
    paint = by_id(source, ref.removeprefix("url(#").removesuffix(")"))
    node = ET.SubElement(path, f"{{{AAPT_NS}}}attr", name="android:" + attr)
    if paint.get("gradientUnits") == "userSpaceOnUse":
        coords = dict(zip(("startX", "startY", "endX", "endY"),
                          (paint.attrib[k] for k in ("x1", "y1", "x2", "y2"))))
    else:
        x, y, w, h = bounds
        if paint.tag == svg_tag("radialGradient"):
            assert w == h, "Android radial gradients require a circular radius"
            coords = dict(type="radial", centerX=x+w*float(paint.attrib["cx"]),
                          centerY=y+h*float(paint.attrib["cy"]),
                          gradientRadius=w*float(paint.attrib["r"]))
        else:
            # Transform the gradient normal by the inverse transpose of the
            # bounding-box scale so non-square cards keep their SVG colour bands.
            x1, y1, x2, y2 = (float(paint.attrib[k]) for k in ("x1", "y1", "x2", "y2"))
            dx, dy = x2-x1, y2-y1
            factor = (dx**2 + dy**2) / ((dx/w)**2 + (dy/h)**2)
            sx, sy = x + w*x1, y + h*y1
            coords = dict(startX=sx, startY=sy, endX=round(sx+factor*dx/w, 5),
                          endY=round(sy+factor*dy/h, 5))
    grad = ET.SubElement(node, "gradient", android_attr(**coords))
    for stop in paint.findall(svg_tag("stop")):
        alpha = round(255 * float(stop.get("stop-opacity", "1")))
        color = f"#{alpha:02x}" + stop.attrib["stop-color"].lstrip("#")
        ET.SubElement(grad, "item", android_attr(offset=stop.get("offset", "0"), color=color))


def launcher_layers(source):
    attrs = android_attr(width="108dp", height="108dp", viewportWidth=1094, viewportHeight=1094)
    background = ET.Element("vector", attrs)
    for rect in by_id(source, "background"):
        path = ET.SubElement(background, "path", android_attr(pathData="M0 0H1094V1094H0Z"))
        gradient(source, path, "fillColor", rect.attrib["fill"], (0, 0, 1094, 1094))
    write_xml(background, RES / "drawable/ic_launcher_background.xml")

    foreground = ET.Element("vector", attrs)
    safe = ET.SubElement(foreground, "group", android_attr(
        pivotX=547, pivotY=547, scaleX=0.56, scaleY=0.56))
    assert by_id(source, "foreground").get("transform") == "translate(-80 -84)"
    group = ET.SubElement(safe, "group", android_attr(translateX=-80, translateY=-84))
    rear = ET.SubElement(group, "group")
    # Cut the front card out of both rear cards so its fade reveals the
    # independently moving background. Scope the clip to the rear group.
    front = data(by_id(source, "front-card"))
    ET.SubElement(rear, "clip-path", android_attr(
        fillType="evenOdd", pathData="M0 0V1254H1254V0Z " + front))
    # SVG geometric bounds before stroke and translation, in viewBox units.
    for name, bounds in (
        ("back-card", (359, 225.801, 696, 627.199)),
        ("middle-card", (267, 310.124, 701, 641.876)),
        ("front-card", (188, 400.728, 694, 680.272)),
    ):
        card = by_id(source, name)
        parent = rear if "stroke" in card.attrib else group
        path = ET.SubElement(parent, "path", android_attr(pathData=data(card)))
        gradient(source, path, "fillColor", card.attrib["fill"], bounds)
        if "stroke" in card.attrib:
            path.attrib.update(android_attr(strokeWidth=card.attrib["stroke-width"], strokeLineJoin="round"))
            gradient(source, path, "strokeColor", card.attrib["stroke"], bounds)
    symbol = ET.SubElement(group, "path", android_attr(pathData=" ".join(rss_paths(source))))
    gradient(source, symbol, "fillColor", by_id(source, "rss-symbol").attrib["fill"])
    write_xml(foreground, RES / "drawable/ic_launcher_foreground.xml")


def adaptive_xml():
    root = ET.Element("adaptive-icon")
    for layer in ("background", "foreground", "monochrome"):
        ET.SubElement(root, layer, android_attr(drawable=f"@drawable/ic_launcher_{layer}"))
    write_xml(root, RES / "mipmap-anydpi/ic_launcher.xml")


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
    play = ASSETS / "play-store-icon.png"
    render(SOURCE, play, 512)
    assert play.stat().st_size <= 1024 * 1024, "Play icon must not exceed 1 MiB"
    launcher_layers(source)
    rss_vector(source, 108, 108, 49, RES / "drawable/ic_launcher_monochrome.xml")
    rss_vector(source, 24, 24, 20, RES / "drawable/ic_notification.xml")
    adaptive_xml()
    print("Generated all launcher, themed, notification and Play Store icons.")


if __name__ == "__main__":
    main()
