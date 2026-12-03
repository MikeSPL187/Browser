#!/usr/bin/env python3
"""Generates WorkspaceIcons.kt from Material Symbols Rounded (Apache License 2.0).

Each line of icons.txt maps a workspace icon catalog id (sync/protocol/device-icons-v1.json) to a
Material Symbols name. A line with a third column adds an icon outside the sync catalog, keyed by
that emoji; site capsules and favorite folders can use it, synced workspaces cannot. labels.tsv
holds the English and Russian name of every icon.

The script downloads the 24px rounded SVGs and writes:
- WorkspaceIcons.kt (shared): path data and Compose vectors, so the app never draws emoji;
- WorkspaceIconResources.kt (app): localized names and, for the home screen widget, which cannot
  draw Compose vectors, one vector drawable per catalog icon tinted with the widget colors;
- values/workspace_icon_names.xml and values-ru/workspace_icon_names.xml.

Run it after changing icons.txt or labels.tsv:

    python3 scripts/workspace-icons/generate.py
"""

import json
import re
import urllib.request
from pathlib import Path
from xml.sax.saxutils import escape as xml_escape

ROOT = Path(__file__).resolve().parents[2]
ICONS = Path(__file__).with_name("icons.txt")
CATALOG = ROOT / "sync/protocol/device-icons-v1.json"
OUTPUT = ROOT / "shared/src/commonMain/kotlin/dev/sk2andy/materialbrowser/shared/ui/WorkspaceIcons.kt"
LABELS = Path(__file__).with_name("labels.tsv")
APP_OUTPUT = ROOT / "app/src/main/java/dev/sk2andy/materialbrowser/WorkspaceIconResources.kt"
RES = ROOT / "app/src/main/res"
DRAWABLES = RES / "drawable"
MATERIAL_ICONS_COMMIT = "10ecc14790612ca8fd164e3f4ffe9c16fc50d5b7"
URL = (
    f"https://raw.githubusercontent.com/google/material-design-icons/{MATERIAL_ICONS_COMMIT}/"
    "symbols/web/{name}/materialsymbolsrounded/{name}_24px.svg"
)
SAFE_SVG_PATH = re.compile(r"[A-Za-z0-9.,\- ]+")


def validate_path_data(name: str, path: str) -> str:
    if not SAFE_SVG_PATH.fullmatch(path):
        raise SystemExit(f"{name}: unsafe characters in SVG path data")
    return path


def escape_android_string(value: str) -> str:
    escaped = xml_escape(value)
    escaped = escaped.replace("\\", "\\\\").replace("'", "\\'").replace('"', '\\"')
    if escaped.startswith(("@", "?")):
        escaped = "\\" + escaped
    return escaped


def parse_labels(text: str, required_ids: set[str]) -> dict[str, tuple[str, str]]:
    labels: dict[str, tuple[str, str]] = {}
    for line_no, line in enumerate(text.splitlines(), start=1):
        if not line.strip():
            continue
        row = line.split("\t")
        if len(row) != 3 or not all(part.strip() for part in row):
            raise SystemExit(f"labels.tsv:{line_no}: expected 3 non-empty tab-separated columns")
        labels[row[0]] = (row[1], row[2])
    unlabeled = sorted(required_ids - set(labels))
    if unlabeled:
        raise SystemExit(f"icons without labels: {unlabeled}")
    return labels


def path_data(name: str) -> str:
    svg = urllib.request.urlopen(URL.format(name=name), timeout=30).read().decode("utf-8")
    if 'viewBox="0 -960 960 960"' not in svg:
        raise SystemExit(f"{name}: unexpected viewBox")
    paths = re.findall(r'<path d="([^"]+)"', svg)
    if len(paths) != 1:
        raise SystemExit(f"{name}: expected one path, found {len(paths)}")
    return validate_path_data(name, paths[0])


def main() -> None:
    lines = [line.split() for line in ICONS.read_text(encoding="utf-8").splitlines() if line.strip()]
    catalog = {
        icon["id"]: icon["emoji"]
        for icon in json.loads(CATALOG.read_text(encoding="utf-8"))["icons"]
    }
    missing = sorted(set(catalog) - {line[0] for line in lines})
    if missing:
        raise SystemExit(f"catalog ids without an icon: {missing}")
    for line in lines:
        if len(line) == 3:
            if line[0] in catalog:
                raise SystemExit(f"{line[0]}: catalog icons take their emoji from the catalog")
            catalog[line[0]] = line[2]
        elif line[0] not in catalog:
            raise SystemExit(f"{line[0]}: not in the catalog, add its emoji key as a third column")
    mapping = [(line[0], line[1]) for line in lines]
    widget_mapping = [(line[0], line[1]) for line in lines if len(line) == 2]
    # Validate labels.tsv completely before fetching SVGs or mutating any repository files.
    labels = parse_labels(LABELS.read_text(encoding="utf-8"), {icon_id for icon_id, _ in mapping})
    data = {icon_id: path_data(name) for icon_id, name in mapping}
    paths = "\n".join(
        f'        "{icon_id}" to "{data[icon_id]}", // {name}' for icon_id, name in mapping
    )
    emoji = "\n".join(f'        "{catalog[icon_id]}" to "{icon_id}",' for icon_id, _ in mapping)
    catalog_ids = "\n".join(f'        "{icon_id}",' for icon_id, _ in widget_mapping)
    OUTPUT.write_text(
        TEMPLATE.format(paths=paths, emoji=emoji, catalog_ids=catalog_ids),
        encoding="utf-8",
    )
    for old in DRAWABLES.glob("ic_widget_workspace_*.xml"):
        old.unlink()
    for icon_id, name in widget_mapping:
        drawable = DRAWABLES / f"ic_widget_workspace_{icon_id}.xml"
        drawable.write_text(
            DRAWABLE_TEMPLATE.format(name=name, path=data[icon_id]),
            encoding="utf-8",
        )
    for folder, column in (("values", 0), ("values-ru", 1)):
        names = "\n".join(
            f'    <string name="workspace_icon_{icon_id}">'
            f'{escape_android_string(labels[icon_id][column])}</string>'
            for icon_id, _ in mapping
        )
        (RES / folder / "workspace_icon_names.xml").write_text(
            NAMES_TEMPLATE.format(names=names),
            encoding="utf-8",
        )
    drawables = "\n".join(
        f'        "{icon_id}" -> R.drawable.ic_widget_workspace_{icon_id}'
        for icon_id, _ in widget_mapping
        if icon_id != "star"
    )
    names = "\n".join(
        f'        "{icon_id}" -> R.string.workspace_icon_{icon_id}'
        for icon_id, _ in mapping
        if icon_id != "star"
    )
    APP_OUTPUT.write_text(APP_TEMPLATE.format(drawables=drawables, names=names), encoding="utf-8")
    print(f"wrote {len(mapping)} icons, {len(widget_mapping)} widget drawables")


TEMPLATE = """// Generated by scripts/workspace-icons/generate.py from Material Symbols Rounded
// (https://github.com/google/material-design-icons, Apache License 2.0). Do not edit by hand.

package dev.sk2andy.materialbrowser.shared.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.unit.dp

/**
 * Vector icons for workspaces. Workspaces keep an emoji as their stable icon key (it is stored
 * and synced), but Vola never draws emoji: every key maps to a Material Symbol.
 */
object WorkspaceIcons {{
    const val FALLBACK_ID = "star"

    /** Icon ids in picker order: the sync catalog first, then icons only local data can use. */
    val ids: List<String> get() = PATHS.keys.toList()

    /** Stored emoji keys of every icon, in picker order. */
    val keys: List<String> get() = ids.mapNotNull(::emojiFor)

    /** Stored emoji keys a workspace can use: only the sync catalog, so it can be synced. */
    val workspaceKeys: List<String> get() = CATALOG_IDS.mapNotNull(::emojiFor)

    /** The stored emoji key for a catalog id, used when a workspace picks an icon. */
    fun emojiFor(id: String): String? = EMOJI_TO_ID.entries.firstOrNull {{ it.value == id }}?.key

    /** The catalog id for a stored emoji key; unknown keys get the fallback icon. */
    fun idFor(emoji: String): String = NORMALIZED_TO_ID[normalize(emoji)] ?: FALLBACK_ID

    fun vector(emoji: String): ImageVector = vectorForId(idFor(emoji))

    /**
     * SVG path data of the icon for a stored emoji key, in a 960 by 960 viewport shifted up by
     * 960 (Material Symbols coordinates). Used to draw the icon into bitmaps.
     */
    fun pathData(emoji: String): String = PATHS[idFor(emoji)] ?: PATHS.getValue(FALLBACK_ID)

    fun vectorForId(id: String): ImageVector = (vectors[id] ?: vectors.getValue(FALLBACK_ID)).value

    private val vectors: Map<String, Lazy<ImageVector>> by lazy {{
        PATHS.mapValues {{ (id, path) ->
            lazy {{
                ImageVector.Builder(
                    name = "workspace_$id",
                    defaultWidth = 24.dp,
                    defaultHeight = 24.dp,
                    viewportWidth = 960f,
                    viewportHeight = 960f,
                ).group(translationY = 960f) {{
                    addPath(
                        pathData = addPathNodes(path),
                        fill = SolidColor(Color.Black),
                    )
                }}.build()
            }}
        }}
    }}

    private val PATHS: Map<String, String> = linkedMapOf(
{paths}
    )

    private val CATALOG_IDS: List<String> = listOf(
{catalog_ids}
    )

    private val EMOJI_TO_ID: Map<String, String> = mapOf(
{emoji}
    )

    private val NORMALIZED_TO_ID: Map<String, String> =
        EMOJI_TO_ID.entries.associate {{ (emoji, id) -> normalize(emoji) to id }}

    /** Ignores surrounding spaces and emoji presentation selectors, which keyboards add or drop. */
    private fun normalize(emoji: String): String = emoji.trim().replace("\\uFE0F", "")
}}
"""

DRAWABLE_TEMPLATE = """<?xml version="1.0" encoding="utf-8"?>
<!-- Generated by scripts/workspace-icons/generate.py: Material Symbols Rounded "{name}"
     (Apache License 2.0). Do not edit by hand. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp"
    android:height="24dp"
    android:viewportWidth="960"
    android:viewportHeight="960">
    <group android:translateY="960">
        <path
            android:fillColor="@color/candy_widget_on_surface"
            android:pathData="{path}" />
    </group>
</vector>
"""

NAMES_TEMPLATE = """<?xml version="1.0" encoding="utf-8"?>
<!-- Generated by scripts/workspace-icons/generate.py from labels.tsv. Do not edit by hand. -->
<resources>
{names}
</resources>
"""

APP_TEMPLATE = """// Generated by scripts/workspace-icons/generate.py. Do not edit by hand.

package dev.sk2andy.materialbrowser

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import dev.sk2andy.materialbrowser.shared.ui.WorkspaceIcons

/** Android resources for workspace icons: localized names and home screen widget drawables. */
internal object WorkspaceIconResources {{
    /** A drawable for the home screen widget, which cannot draw Compose vectors. */
    @DrawableRes
    fun widgetDrawableFor(emoji: String): Int = when (WorkspaceIcons.idFor(emoji)) {{
{drawables}
        else -> R.drawable.ic_widget_workspace_star
    }}

    /** The localized icon name, for accessibility and pickers. */
    @StringRes
    fun nameFor(emoji: String): Int = when (WorkspaceIcons.idFor(emoji)) {{
{names}
        else -> R.string.workspace_icon_star
    }}
}}
"""


if __name__ == "__main__":
    main()
