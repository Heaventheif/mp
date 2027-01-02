#!/usr/bin/env python3
"""Compares the FFmpeg components of every profile with what Media3 and
Android already provide, before FFmpeg is configured.

FFmpeg is used to fill gaps only. The decisions live in
native/media3_coverage.conf: one line per FFmpeg demuxer and decoder with
the Media3 behaviour (verified by Media3CoverageMatrixTest against generated
media) and the Android platform guarantee (developer.android.com/media/platform/
supported-formats). This script checks that every profile follows the table:

  names        every decoder, parser and demuxer exists in the FFmpeg sources,
               and no component needs an external library the build does not
               provide (dvdvideo needs libdvdnav; configure would stop).
  demuxers     nothing marked media3=reads is built (a duplicate of Media3);
               everything marked media3=none is built by every pack with
               FFmpeg (a gap Media3 leaves open); a takeover demuxer is built
               wherever its codecs' decoders are.
  parsers      every parser is needed: selected by a built decoder or demuxer,
               or read by a raw-stream demuxer that has no configure
               dependency (the table names those).
  decoders     what Android guarantees is left out of pack-lite; everything
               Android does not guarantee is in pack-lite and pack-full.

Usage:
  check_media3_overlap.py --ffmpeg-src <dir> [--root <library root>] [--markdown]
Exit status 1 on any violation. --markdown prints the comparison table.
"""
import argparse, pathlib, re, sys

ROOT = pathlib.Path(__file__).resolve().parent.parent


def read_profiles(root):
    profiles = {}
    for path in sorted((root / "native" / "profiles").glob("*.conf")):
        values = {}
        for line in path.read_text(encoding="utf-8").splitlines():
            line = line.split("#", 1)[0].strip()
            if "=" in line:
                key, value = line.split("=", 1)
                values[key.strip()] = value.replace('"', "").split()
        profiles[path.stem] = values
    return profiles


def read_table(root):
    section, rows = None, {"demuxers": [], "decoders": []}
    for raw in (root / "native" / "media3_coverage.conf").read_text(encoding="utf-8").splitlines():
        line = raw.split("#", 1)[0].strip()
        if not line:
            continue
        if line.startswith("["):
            section = line.strip("[]")
            continue
        if section == "media3":
            key, value = (part.strip() for part in line.split("=", 1))
            rows[key] = value
            continue
        if line.startswith("raw_parser "):
            continue
        if section in rows:
            fields = line.split()
            row = {"name": fields[0]}
            for field in fields[1:]:
                if "=" not in field:
                    continue
                key, value = field.split("=", 1)
                row[key] = value
            row["note"] = line.split("note=", 1)[1].strip().strip('"') if "note=" in line else ""
            rows[section].append(row)
    return rows


def ffmpeg_components(src):
    def names(path, kind):
        text = (src / path).read_text(encoding="utf-8", errors="replace")
        return set(re.findall(r"\bff_(\w+)_" + kind + r"\b", text))
    configure = (src / "configure").read_text(encoding="utf-8", errors="replace")
    select = {}
    deps = {}
    for match in re.finditer(r"^(\w+)_(decoder|demuxer|parser)_(select|deps)=\"([^\"]*)\"", configure, re.M):
        target, kind, what, value = match.groups()
        if what == "select":
            select[f"{target}_{kind}"] = value.split()
        else:
            deps[f"{target}_{kind}"] = value.split()
    return {
        "decoder": names("libavcodec/allcodecs.c", "decoder"),
        "demuxer": names("libavformat/allformats.c", "demuxer"),
        "parser": names("libavcodec/parsers.c", "parser"),
        "select": select,
        "deps": deps,
    }


def enabled(profile, kind):
    return profile.get("FFMPEG_" + kind.upper() + "S", [])


def check(profiles, table, ff):
    problems = []
    demuxer_rows = {row["name"]: row for row in table["demuxers"]}
    decoder_rows = {row["name"]: row for row in table["decoders"]}
    # Raw-stream demuxers that call a parser without a configure dependency.
    raw_parsers = set(re.findall(r"^raw_parser\s+(\w+)\s+(\w+)", (ROOT / "native" / "media3_coverage.conf").read_text(encoding="utf-8"), re.M))

    for name, profile in profiles.items():
        if profile.get("FFMPEG_BUILD", ["0"])[0] != "1":
            continue
        label = f"profile {name}"
        decoders, parsers, demuxers = (enabled(profile, k) for k in ("decoder", "parser", "demuxer"))
        for kind, wanted in (("decoder", decoders), ("demuxer", demuxers), ("parser", parsers)):
            for component in wanted:
                if component not in ff[kind]:
                    problems.append(f"{label}: {kind} '{component}' does not exist in this FFmpeg")
                for dep in ff["deps"].get(f"{component}_{kind}", []):
                    if dep not in ("libdav1d", "swresample"):
                        problems.append(f"{label}: {kind} '{component}' needs the external library {dep}")
        for demuxer in demuxers:
            row = demuxer_rows.get(demuxer)
            if row is None:
                problems.append(f"{label}: demuxer '{demuxer}' is not in native/media3_coverage.conf")
            elif row["media3"] == "reads" and row["decision"] != "keep":
                problems.append(f"{label}: demuxer '{demuxer}' duplicates Media3 ({row.get('note', '')}); decision={row['decision']}")
        for demuxer, row in demuxer_rows.items():
            if name in ("lite", "full") and row["media3"] == "none" and row["decision"] == "keep" and demuxer not in demuxers:
                problems.append(f"{label}: demuxer '{demuxer}' covers a gap Media3 leaves ({row.get('note', '')}) and is missing")
            if row["decision"] == "takeover":
                codecs = row.get("codecs", "").split(",")
                if any(codec in decoders for codec in codecs) and demuxer not in demuxers:
                    problems.append(f"{label}: demuxer '{demuxer}' must be built: {row.get('note', '')}")
        auto = set()
        for component in list(decoders) + list(demuxers):
            auto.update(ff["select"].get(f"{component}_decoder", []) + ff["select"].get(f"{component}_demuxer", []))
        for parser in parsers:
            selected = f"{parser}_parser" in auto or parser in auto
            raw = any(d in demuxers and p == parser for d, p in raw_parsers)
            if not (selected or raw):
                problems.append(f"{label}: parser '{parser}' is used by no built decoder or demuxer")
        for decoder in decoders:
            row = decoder_rows.get(decoder)
            if row is not None and row.get("platform") == "guaranteed" and name == "lite":
                problems.append(f"{label}: decoder '{decoder}' is guaranteed on Android; pack-lite leaves it out")
        for decoder, row in decoder_rows.items():
            if row.get("platform") in ("none", "optional") and decoder not in decoders and name in ("lite", "full"):
                problems.append(f"{label}: decoder '{decoder}' is not guaranteed on Android ({row.get('note', '')}) and is missing")
    return problems


def markdown(profiles, table):
    out = ["| FFmpeg component | Media3 / Android | decision | " + " | ".join(p for p in profiles if profiles[p].get("FFMPEG_BUILD", ["0"])[0] == "1") + " |",
           "|---|---|---|" + "---|" * sum(1 for p in profiles.values() if p.get("FFMPEG_BUILD", ["0"])[0] == "1")]
    for kind, rows in (("demuxer", table["demuxers"]), ("decoder", table["decoders"])):
        for row in rows:
            cells = []
            for name, profile in profiles.items():
                if profile.get("FFMPEG_BUILD", ["0"])[0] != "1":
                    continue
                cells.append("yes" if row["name"] in enabled(profile, kind) else "-")
            basis = row.get("media3", "") if kind == "demuxer" else "Android " + row.get("platform", "")
            out.append(f"| {kind} `{row['name']}` | {basis} | {row.get('decision', '')} | " + " | ".join(cells) + " |")
    return "\n".join(out)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--ffmpeg-src", required=True, type=pathlib.Path)
    parser.add_argument("--root", type=pathlib.Path, default=ROOT)
    parser.add_argument("--markdown", action="store_true")
    args = parser.parse_args()
    profiles = read_profiles(args.root)
    table = read_table(args.root)
    ff = ffmpeg_components(args.ffmpeg_src)
    catalog = next((p for p in (args.root / "gradle" / "libs.versions.toml", args.root.parent / "gradle" / "libs.versions.toml") if p.is_file()), None)
    versions = catalog.read_text(encoding="utf-8") if catalog else ""
    media3 = re.search(r'^(?:androidxMedia3|media3)\s*=\s*"(\d+)\.(\d+)', versions, re.M)
    if media3 and table.get("version") not in (None, f"{media3.group(1)}.{media3.group(2)}"):
        print(f"WARNING: Media3 {media3.group(1)}.{media3.group(2)} is used, the coverage table was verified for {table.get('version')}; "
              "run Media3CoverageMatrixTest again and update native/media3_coverage.conf.", file=sys.stderr)
    problems = check(profiles, table, ff)
    if args.markdown:
        print(markdown(profiles, table))
    if problems:
        print("Media3/FFmpeg overlap violations:", file=sys.stderr)
        for problem in problems:
            print("  - " + problem, file=sys.stderr)
        return 1
    print(f"Media3 overlap OK: {len(table['demuxers'])} demuxers and {len(table['decoders'])} decoders checked against Media3 {table.get('version')} "
          f"for {', '.join(p for p in profiles if profiles[p].get('FFMPEG_BUILD', ['0'])[0] == '1')}.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
