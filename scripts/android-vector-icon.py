#!/usr/bin/env python3
"""Turns Android vector drawables into one PNG icon (and the SVG it was drawn from).

usage: android-vector-icon.py OUT.png SIZE LAYER.xml [LAYER.xml ...]

The layers are drawn in the order given (background first), each scaled to the whole icon,
the way an adaptive launcher icon is put together. Handles what launcher icons use: paths
with a fill or stroke colour, groups with scale, rotation and translation about a pivot,
and linear or radial gradient fills. Needs the cairosvg Python package for the PNG; without
it only the SVG is written, next to OUT.png.
"""
import sys
import xml.etree.ElementTree as ET

A = "{http://schemas.android.com/apk/res/android}"
AAPT = "{http://schemas.android.com/aapt}"


def colour(value):
    """#AARRGGBB or #RRGGBB to (css colour, opacity)."""
    value = value.strip()
    if value.startswith("#") and len(value) == 9:
        return "#" + value[3:], int(value[1:3], 16) / 255
    return value, 1.0


def gradient(node, defs, counter):
    g = node.find("gradient")
    gid = "g%d" % counter[0]
    counter[0] += 1
    kind = g.get(A + "type", "linear")
    stops = []
    for item in g.findall("item"):
        c, o = colour(item.get(A + "color"))
        stops.append('<stop offset="%s" stop-color="%s" stop-opacity="%.3f"/>' % (item.get(A + "offset"), c, o))
    if not stops:
        for offset, key in (("0", "startColor"), ("0.5", "centerColor"), ("1", "endColor")):
            if g.get(A + key):
                c, o = colour(g.get(A + key))
                stops.append('<stop offset="%s" stop-color="%s" stop-opacity="%.3f"/>' % (offset, c, o))
    if kind == "radial":
        head = '<radialGradient id="%s" gradientUnits="userSpaceOnUse" cx="%s" cy="%s" r="%s">' % (
            gid, g.get(A + "centerX", "0"), g.get(A + "centerY", "0"), g.get(A + "gradientRadius", "1"))
        tail = "</radialGradient>"
    else:
        head = '<linearGradient id="%s" gradientUnits="userSpaceOnUse" x1="%s" y1="%s" x2="%s" y2="%s">' % (
            gid, g.get(A + "startX", "0"), g.get(A + "startY", "0"), g.get(A + "endX", "0"), g.get(A + "endY", "0"))
        tail = "</linearGradient>"
    defs.append(head + "".join(stops) + tail)
    return "url(#%s)" % gid


def draw(node, defs, counter):
    out = []
    for child in node:
        if child.tag == "group":
            px, py = child.get(A + "pivotX", "0"), child.get(A + "pivotY", "0")
            parts = ["translate(%s %s)" % (child.get(A + "translateX", "0"), child.get(A + "translateY", "0")),
                     "translate(%s %s)" % (px, py),
                     "rotate(%s)" % child.get(A + "rotation", "0"),
                     "scale(%s %s)" % (child.get(A + "scaleX", "1"), child.get(A + "scaleY", "1")),
                     "translate(-%s -%s)" % (px, py)]
            out.append('<g transform="%s">%s</g>' % (" ".join(parts), draw(child, defs, counter)))
        elif child.tag == "path":
            attrs = ['d="%s"' % child.get(A + "pathData", "")]
            fill, stroke = child.get(A + "fillColor"), child.get(A + "strokeColor")
            for attr in child.findall(AAPT + "attr"):
                if attr.get("name") == "android:fillColor":
                    fill = gradient(attr, defs, counter)
                elif attr.get("name") == "android:strokeColor":
                    stroke = gradient(attr, defs, counter)
            if fill and not fill.startswith("url("):
                fill, opacity = colour(fill)
                attrs.append('fill-opacity="%.3f"' % (opacity * float(child.get(A + "fillAlpha", "1"))))
            attrs.append('fill="%s"' % (fill or "none"))
            if stroke:
                if not stroke.startswith("url("):
                    stroke, opacity = colour(stroke)
                    attrs.append('stroke-opacity="%.3f"' % (opacity * float(child.get(A + "strokeAlpha", "1"))))
                attrs.append('stroke="%s" stroke-width="%s"' % (stroke, child.get(A + "strokeWidth", "1")))
                for key, name in (("strokeLineCap", "stroke-linecap"), ("strokeLineJoin", "stroke-linejoin")):
                    if child.get(A + key):
                        attrs.append('%s="%s"' % (name, child.get(A + key)))
            if child.get(A + "fillType") == "evenOdd":
                attrs.append('fill-rule="evenodd"')
            out.append("<path %s/>" % " ".join(attrs))
    return "".join(out)


def main():
    if len(sys.argv) < 4:
        sys.exit(__doc__)
    out, size, layers = sys.argv[1], int(sys.argv[2]), sys.argv[3:]
    defs, counter, body = [], [0], []
    for layer in layers:
        root = ET.parse(layer).getroot()
        w, h = float(root.get(A + "viewportWidth")), float(root.get(A + "viewportHeight"))
        body.append('<g transform="scale(%f %f)">%s</g>' % (size / w, size / h, draw(root, defs, counter)))
    svg = '<svg xmlns="http://www.w3.org/2000/svg" width="%d" height="%d" viewBox="0 0 %d %d"><defs>%s</defs>%s</svg>' % (
        size, size, size, size, "".join(defs), "".join(body))
    svg_path = out.rsplit(".", 1)[0] + ".svg"
    with open(svg_path, "w") as f:
        f.write(svg)
    try:
        import cairosvg
    except ImportError:
        sys.exit("wrote %s; install the cairosvg Python package for the PNG" % svg_path)
    cairosvg.svg2png(bytestring=svg.encode(), write_to=out, output_width=size, output_height=size)
    print("wrote %s and %s" % (out, svg_path))


if __name__ == "__main__":
    main()
