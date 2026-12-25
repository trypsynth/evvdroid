#!/usr/bin/env python3
"""Writes app/src/main/kotlin/org/evvdroid/EmojiTable.kt.

The names come from CLDR and the list of emoji from emoji-test.txt, both from
Unicode. Nothing here is invented, so the table can be checked against
https://unicode.org/emoji/charts/emoji-list.html rather than taken on trust.

    python3 tools/build-emoji-table.py

Downloads nothing: put emoji-test.txt and the two CLDR annotation files in
build/emoji/ first, or pass their paths as arguments.

    emoji-test.txt             https://unicode.org/Public/emoji/16.0/
    common/annotations/en.xml  https://github.com/unicode-org/cldr
    common/annotationsDerived/en.xml
"""

import html
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "app/src/main/kotlin/org/evvdroid/EmojiTable.kt"

VARIATION_SELECTORS = ("\ufe0e", "\ufe0f")
SKIN_TONES = tuple(chr(c) for c in range(0x1F3FB, 0x1F400))
IGNORED = VARIATION_SELECTORS + SKIN_TONES

# The first tone follows a colon and a second one a comma: "handshake: light skin
# tone, medium-light skin tone". Both go.
TONE_SUFFIX = re.compile(r"[:,]\s*(light|medium-light|medium|medium-dark|dark) skin tone")

# Kotlin compiles a mapOf literal into one method, so the table is written in
# parts of about this many entries. One map of 1912 pairs comes close enough to
# the 64 KB method limit to be worth avoiding; eight of about 240 do not.
CHUNK = 240

HEADER = '''package org.evvdroid

/**
 * What to say for every emoji Unicode 16.0 has, one to a line.
 *
 * Generated from emoji-test.txt 16.0, which says which emoji exist and what
 * they are made of, and from CLDR's English annotations, which say what they
 * are called. tools/build-emoji-table.py writes this file; do not edit it by
 * hand, run that instead.
 *
 * Four things are done to the data on the way in and nothing else:
 *
 * - Variation selectors and skin tone modifiers are dropped from the keys, so
 *   that a toned emoji is spoken as its base one. That is why there are 1912
 *   entries here and 3781 emoji: "thumbs up" rather than "thumbs up, dark skin
 *   tone", and one entry rather than five for the same hand.
 * - A colon in a CLDR name becomes a comma, since a colon is spoken and a comma
 *   is the pause that was meant: "flag, India".
 * - The typographic apostrophe becomes a plain one.
 * - Quotation marks are dropped: "Japanese here button".
 *
 * The names are CLDR's own, so they are the same words Google and Apple use for
 * the same emoji. CLDR is Unicode data under the Unicode licence, which allows
 * this use.
 */
internal object EmojiTable {

\t/**
\t * Every emoji, and what to say for it, gathered from the parts below.
\t *
\t * The entries are in parts rather than in one map because a mapOf literal
\t * becomes one method, and 1912 pairs in a single one is a method close
\t * enough to the size limit to be worth not having. Each part below is about
\t * 240 pairs, and they are joined here once.
\t */
\tval NAMES: Map<String, String> by lazy {
\t\tHashMap<String, String>(2600).apply {
'''


def read_emoji_test(path):
    """Every fully-qualified emoji, in file order, as (emoji, name)."""
    found = []
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line or line.startswith("#"):
            continue
        left, _, right = line.partition("#")
        points, _, status = left.partition(";")
        if status.strip() != "fully-qualified":
            continue
        match = re.match(r"\s*(\S+)\s+E[\d.]+\s+(.*)$", right)
        if match:
            found.append((match.group(1), match.group(2)))
    return found


def read_cldr(paths):
    """CLDR's short name for an emoji, keyed the way the table is keyed."""
    names = {}
    for path in paths:
        text = path.read_text(encoding="utf-8")
        for match in re.finditer(r'<annotation cp="([^"]*)" type="tts">([^<]*)</annotation>', text):
            key = "".join(ch for ch in match.group(1) if ch not in VARIATION_SELECTORS)
            names[key] = html.unescape(match.group(2))
    return names


def spoken_form(name):
    name = TONE_SUFFIX.sub("", name)
    name = name.replace("\u2019", "'").replace("\u201c", "").replace("\u201d", "")
    return name.replace(": ", ", ")


def build(entries, cldr):
    table = {}
    for emoji, name in entries:
        key = "".join(ch for ch in emoji if ch not in IGNORED)
        if not key or key in table:
            continue
        spoken = cldr.get(key) or cldr.get("".join(ch for ch in emoji if ch not in VARIATION_SELECTORS)) or name
        table[key] = spoken_form(spoken)
    return table


def literal(text):
    return text.replace("\\", "\\\\").replace('"', '\\"').replace("$", "\\$")


def render(table):
    keys = sorted(table, key=lambda k: [ord(ch) for ch in k])
    parts = [keys[i:i + CHUNK] for i in range(0, len(keys), CHUNK)]

    out = [HEADER]
    for number in range(1, len(parts) + 1):
        out.append("\t\t\tputAll(PART_%d)\n" % number)
    out.append("\t\t}\n\t}\n")

    for number, part in enumerate(parts, 1):
        out.append("\n\t/** Part %d of %d, in code point order. */\n" % (number, len(parts)))
        out.append("\tprivate val PART_%d: Map<String, String> = mapOf(\n" % number)
        for key in part:
            out.append('\t\t"%s" to "%s",\n' % (key, literal(table[key])))
        out.append("\t)\n")

    out.append("}\n")
    return "".join(out)


def main(argv):
    if len(argv) == 4:
        emoji_test = Path(argv[1])
        cldr = [Path(argv[2]), Path(argv[3])]
    else:
        emoji_test = ROOT / "build/emoji/emoji-test.txt"
        cldr = [ROOT / "build/emoji/annotations-en.xml", ROOT / "build/emoji/annotationsDerived-en.xml"]
    entries = read_emoji_test(emoji_test)
    table = build(entries, read_cldr(cldr))
    OUT.write_text(render(table), encoding="utf-8", newline="\n")
    print("%d emoji in emoji-test, %d entries written to %s" % (len(entries), len(table), OUT))


if __name__ == "__main__":
    main(sys.argv)
