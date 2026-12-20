#!/usr/bin/env python3
"""Look inside the built plugin JAR and fail when something is wrong with it (stdlib only).

Used by the GitHub Actions job "build" right after `mvn package`:

    python3 scripts/ci/inspect_jar.py umcp-paper/target/UniversalMinecraftMCP.jar \
        --config umcp-paper/src/main/resources/config.yml

What it checks (every line is printed as [PASS] or [FAIL]; the exit code is 1 when anything fails):
  * the file is a valid ZIP and has no corrupt entry
  * plugin.yml, config.yml, the plugin main class and the core class are inside
  * nothing that belongs to the server is bundled (org.bukkit, io.papermc, ... - the server provides them) and no
    test helper or JUnit class leaked in
  * every .class file can be loaded by Java 21 (class file version <= 65)
  * plugin.yml: Maven filled in the version, `main` names a class that is really in the JAR
  * config.yml in the JAR is byte-for-byte the one in the source tree

It does NOT run the plugin. Whether Paper can load it is what the real-server test (e2e_paper_server.py) is for.
"""
from __future__ import annotations

import argparse
import hashlib
import re
import struct
import sys
import zipfile
from collections import Counter
from pathlib import Path

REQUIRED = [
    "META-INF/MANIFEST.MF",
    "plugin.yml",
    "config.yml",
    "vn/uiacat/umcp/paper/UmcpPlugin.class",
    "vn/uiacat/umcp/core/UmcpCore.class",
]

# The server supplies these at run time. Bundling them would shadow the real ones and can break the plugin.
SERVER_PREFIXES = (
    "org/bukkit/", "org/spigotmc/", "io/papermc/", "com/destroystokyo/", "net/md_5/", "net/kyori/",
    "com/mojang/", "net/minecraft/",
)
# Test libraries and test helpers must never ship.
TEST_PREFIXES = ("org/junit/", "junit/", "org/hamcrest/")
TEST_CLASSES = (
    "vn/uiacat/umcp/core/TestSupport",
    "vn/uiacat/umcp/core/ChatTestSupport",
    "vn/uiacat/umcp/core/HarnessMain",
    "vn/uiacat/umcp/paper/MiniYaml",
)


class Report:
    def __init__(self) -> None:
        self.rows: list[tuple[bool, str]] = []

    def check(self, ok: bool, text: str) -> bool:
        self.rows.append((ok, text))
        print(f"[{'PASS' if ok else 'FAIL'}] {text}")
        return ok

    @property
    def failed(self) -> int:
        return sum(1 for ok, _ in self.rows if not ok)


def class_name_matches(entry: str, base: str) -> bool:
    return entry == base + ".class" or entry.startswith(base + "$")


def yaml_scalar(text: str, key: str) -> str | None:
    """Value of a top-level `key: value` line of a simple YAML file (quotes and trailing comments removed)."""
    m = re.search(r"^" + re.escape(key) + r":[ \t]*(.*?)[ \t]*$", text, re.MULTILINE)
    if not m:
        return None
    value = m.group(1)
    if value and value[0] in "'\"":
        q = value[0]
        end = value.find(q, 1)
        return value[1:end] if end > 0 else value[1:]
    return re.sub(r"[ \t]+#.*$", "", value).strip()


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("jar", type=Path)
    ap.add_argument("--config", type=Path, help="the config.yml of the source tree; the JAR must contain the same bytes")
    ap.add_argument("--max-class-major", type=int, default=65, help="highest class file version allowed (65 = Java 21)")
    ap.add_argument("--summary-file", type=Path, help="append a Markdown summary here (GITHUB_STEP_SUMMARY)")
    args = ap.parse_args()

    rep = Report()
    if not args.jar.is_file():
        print(f"[FAIL] {args.jar} does not exist")
        return 1
    data = args.jar.read_bytes()
    sha = hashlib.sha256(data).hexdigest()
    print(f"file   : {args.jar}")
    print(f"size   : {len(data)} bytes")
    print(f"sha256 : {sha}")

    try:
        zf = zipfile.ZipFile(args.jar)
    except zipfile.BadZipFile as exc:
        rep.check(False, f"the file is a valid ZIP ({exc})")
        return 1
    with zf:
        bad = zf.testzip()
        rep.check(bad is None, "the ZIP is valid and every entry passes its CRC" + (f" (corrupt: {bad})" if bad else ""))
        names = [i.filename for i in zf.infolist()]
        files = [n for n in names if not n.endswith("/")]
        classes = [n for n in files if n.endswith(".class")]
        print(f"entries: {len(files)} files, {len(classes)} classes")

        for req in REQUIRED:
            rep.check(req in names, f"contains {req}")

        leaked = sorted({n for n in files if n.startswith(SERVER_PREFIXES)})
        rep.check(not leaked, "bundles no server classes (org.bukkit, io.papermc, ...)"
                  + (f": {len(leaked)} found, e.g. {leaked[:3]}" if leaked else ""))
        tests = sorted({n for n in files if n.startswith(TEST_PREFIXES)
                        or any(class_name_matches(n, base) for base in TEST_CLASSES)})
        rep.check(not tests, "bundles no test library or test helper"
                  + (f": {len(tests)} found, e.g. {tests[:3]}" if tests else ""))
        foreign = sorted({"/".join(n.split("/")[:3]) for n in classes if not n.startswith("vn/uiacat/umcp/")})
        rep.check(not foreign, "every class is ours (vn.uiacat.umcp)" + (f": other packages {foreign[:5]}" if foreign else ""))

        majors: Counter[int] = Counter()
        not_class: list[str] = []
        for n in classes:
            head = zf.read(n)[:8]
            if len(head) < 8 or struct.unpack(">I", head[:4])[0] != 0xCAFEBABE:
                not_class.append(n)
                continue
            majors[struct.unpack(">H", head[6:8])[0]] += 1
        rep.check(not not_class, "every .class file starts with the class-file magic number"
                  + (f": {not_class[:3]}" if not_class else ""))
        too_new = {m: c for m, c in majors.items() if m > args.max_class_major}
        rep.check(bool(majors) and not too_new,
                  f"class file versions {dict(sorted(majors.items()))} are all <= {args.max_class_major} "
                  f"(Java {args.max_class_major - 44})")

        plugin_yml = zf.read("plugin.yml").decode("utf-8") if "plugin.yml" in names else ""
        name = yaml_scalar(plugin_yml, "name")
        version = yaml_scalar(plugin_yml, "version")
        main_class = yaml_scalar(plugin_yml, "main")
        api = yaml_scalar(plugin_yml, "api-version")
        rep.check(name == "UniversalMinecraftMCP", f"plugin.yml name is UniversalMinecraftMCP (found {name!r})")
        rep.check(bool(version) and "${" not in version, f"plugin.yml version was filled in by Maven (found {version!r})")
        rep.check(bool(api), f"plugin.yml has api-version (found {api!r})")
        main_entry = (main_class or "").replace(".", "/") + ".class"
        rep.check(bool(main_class) and main_entry in names,
                  f"plugin.yml main {main_class!r} is a class inside the JAR")

        if args.config is not None:
            if args.config.is_file() and "config.yml" in names:
                rep.check(zf.read("config.yml") == args.config.read_bytes(),
                          f"config.yml in the JAR is identical to {args.config}")
            else:
                rep.check(False, f"config.yml could be compared with {args.config}")

        manifest = zf.read("META-INF/MANIFEST.MF").decode("utf-8", "replace") if "META-INF/MANIFEST.MF" in names else ""
        print("\n---- META-INF/MANIFEST.MF ----")
        print(manifest.strip())
        print("\n---- plugin.yml (as shipped) ----")
        print(plugin_yml.rstrip())
        print("\n---- classes per package ----")
        per_pkg = Counter("/".join(n.split("/")[:-1]) for n in classes)
        for pkg, count in sorted(per_pkg.items()):
            print(f"{count:4d}  {pkg.replace('/', '.')}")
        others = sorted(n for n in files if not n.endswith(".class"))
        print("\n---- non-class files ----")
        for n in others:
            print("  " + n)

    print(f"\n{len(rep.rows) - rep.failed} checks passed, {rep.failed} failed")
    if args.summary_file:
        lines = ["### Plugin JAR", "", f"`{args.jar.name}` - {len(data)} bytes - sha256 `{sha}`", "",
                 "| Check | Result |", "|---|---|"]
        lines += [f"| {text.replace('|', '/')} | {'PASS' if ok else '**FAIL**'} |" for ok, text in rep.rows]
        lines += ["", "_This only looks inside the file. Whether Paper can load and run it is tested separately._", ""]
        try:
            with open(args.summary_file, "a", encoding="utf-8") as fh:
                fh.write("\n".join(lines))
        except OSError as exc:
            print(f"(could not write the summary file: {exc})")
    return 1 if rep.failed else 0


if __name__ == "__main__":
    sys.exit(main())
