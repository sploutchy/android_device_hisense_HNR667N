#!/usr/bin/env python3
"""Turn a compiled overlay APK back into overlay source (res/values/*.xml, res/xml/*.xml).

Usage: overlay-to-source.py <aapt2> <overlay.apk> <out res dir> [--skip name,name...]

Only default-configuration values are kept (pseudo-locale test strings like en-rXA are dropped).
Handles bool, integer, string, dimen, color, array (string/integer arrays) and xml files.
"""
import os, re, subprocess, sys
from xml.sax.saxutils import escape, quoteattr

def run(*args):
    return subprocess.run(args, check=True, capture_output=True, text=True).stdout

def parse_values(dump):
    """Yield (type, name, value) for default-config entries of `aapt2 dump resources`."""
    lines = dump.splitlines()
    i = 0
    while i < len(lines):
        m = re.match(r"\s+resource 0x[0-9a-f]+ ([a-z-]+)/(\S+)", lines[i])
        if not m:
            i += 1
            continue
        rtype, name = m.groups()
        i += 1
        while i < len(lines) and not re.match(r"\s+(resource|type) ", lines[i]):
            v = re.match(r"\s+\(\)\s*(.*)$", lines[i])
            if v:
                val = v.group(1)
                if val.startswith("(array)"):
                    items, j = [], i + 1
                    buf = ""
                    while j < len(lines) and (lines[j].strip().startswith(("[", '"'))
                                              or (buf and not buf.rstrip().endswith("]"))):
                        buf += lines[j].strip()
                        j += 1
                        if buf.endswith("]"):
                            break
                    yield rtype, name, ("array", buf)
                    i = j
                    break
                # multi-line string: continue until the closing quote
                while val.startswith('"') and (len(val) == 1 or not val.endswith('"')) \
                        and i + 1 < len(lines):
                    i += 1
                    val += "\n" + lines[i].strip()
                yield rtype, name, val
            i += 1

def array_items(buf):
    inner = buf.strip()[1:-1]
    # leading whitespace must not be part of an item: ', "a,b"' would otherwise match ' "a' via [^,]+
    return [x for x in re.findall(r'\s*("(?:[^"\\]|\\.)*"|[^,\s][^,]*)', inner) if x.strip()]

def res_escape(x):
    """String resource escaping: backslash, quotes (aapt2 treats \\ ' " specially)."""
    return escape(x.replace("\\", "\\\\").replace("'", "\\'").replace('"', '\\"').replace("\n", "\\n"))

def write_values(entries, out, skip):
    parts = ['<?xml version="1.0" encoding="utf-8"?>',
             "<!-- Generated from the stock overlay by tools/overlay-to-source.py; values unchanged. -->",
             "<resources>"]
    for rtype, name, val in entries:
        if name in skip or rtype == "xml":
            continue
        if isinstance(val, tuple):
            items = array_items(val[1])
            strings = all(x.startswith('"') for x in items)
            tag = "string-array" if strings or not items else "integer-array"
            parts.append(f'    <{tag} name="{name}" translatable="false">' if tag == "string-array"
                         else f'    <{tag} name="{name}">')
            for x in items:
                x = x[1:-1] if x.startswith('"') else x
                parts.append(f"        <item>{res_escape(x)}</item>")
            parts.append(f"    </{tag}>")
        elif rtype == "string":
            s = val[1:-1] if val.startswith('"') else val
            parts.append(f'    <string name="{name}" translatable="false">{res_escape(s)}</string>')
        elif rtype == "dimen":
            parts.append(f'    <dimen name="{name}">{val.replace(".000000", "")}</dimen>')
        else:
            parts.append(f'    <{rtype} name="{name}">{val}</{rtype}>')
    parts.append("</resources>")
    os.makedirs(os.path.join(out, "values"), exist_ok=True)
    with open(os.path.join(out, "values", "config.xml"), "w") as f:
        f.write("\n".join(parts) + "\n")

def xmltree_to_xml(tree):
    out, stack = ['<?xml version="1.0" encoding="utf-8"?>'], []
    pending = None  # (indent, tag, attrs)
    def flush(close=False):
        nonlocal pending
        if pending:
            ind, tag, attrs = pending
            a = "".join(f" {k}={quoteattr(v)}" for k, v in attrs)
            out.append(f"{'    ' * ind}<{tag}{a}{'/' if close else ''}>")
            if not close:
                stack.append((ind, tag))
            pending = None
    for line in tree.splitlines():
        if not line.strip():
            continue
        depth = (len(line) - len(line.lstrip())) // 4
        s = line.strip()
        if s.startswith("N:"):
            continue
        if s.startswith("E:"):
            # close finished elements
            if pending and depth <= pending[0]:
                flush(close=True)
            flush()
            while stack and stack[-1][0] >= depth:
                ind, tag = stack.pop()
                out.append(f"{'    ' * ind}</{tag}>")
            tag = s[2:].split(" (line")[0].strip()
            pending = (depth, tag, [])
        elif s.startswith("A:") and pending:
            m = re.match(r'A: (?:[^:]*:)?([\w.-]+)(?:\([^)]*\))?=(.*?)(?: \(Raw: "(.*)"\))?$', s)
            if m:
                k, v, raw = m.groups()
                if raw is not None:
                    v = raw
                elif v.startswith('"') and v.endswith('"'):
                    v = v[1:-1]
                pending[2].append((k, v))
        elif s.startswith("T:"):
            flush()
            t = s[2:].strip()
            t = t[1:-1] if t.startswith("'") or t.startswith('"') else t
            out.append(f"{'    ' * depth}{escape(t)}")
    if pending:
        flush(close=True)
    while stack:
        ind, tag = stack.pop()
        out.append(f"{'    ' * ind}</{tag}>")
    text = "\n".join(out) + "\n"
    # text-only elements inline (<string name="x">value</string>): parsers keep whitespace
    return re.sub(r">\n\s+([^<\n]+)\n\s+</", r">\1</", text)

def main():
    aapt2, apk, out = sys.argv[1:4]
    skip = set()
    if "--skip" in sys.argv:
        skip = set(sys.argv[sys.argv.index("--skip") + 1].split(","))
    dump = run(aapt2, "dump", "resources", apk)
    entries = list(parse_values(dump))
    if any(t != "xml" for t, _, _ in entries):
        write_values(entries, out, skip)
    for rtype, name, val in entries:
        if rtype == "xml":
            path = re.search(r"\(file\) (\S+)", val).group(1)
            tree = run(aapt2, "dump", "xmltree", "--file", path, apk)
            os.makedirs(os.path.join(out, "xml"), exist_ok=True)
            with open(os.path.join(out, "xml", os.path.basename(path)), "w") as f:
                f.write(xmltree_to_xml(tree))
    print(f"{apk}: {len(entries)} resources -> {out}")

if __name__ == "__main__":
    main()
