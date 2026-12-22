#!/usr/bin/env python3
"""Print what a real-Paper test run left behind into the job log, with secrets masked (stdlib only).

Why: the files of a run are also uploaded as an artifact, but an artifact has to be downloaded from the browser. Printing
the important parts into the job log lets anyone read the result on the run page (and lets a tool that can read job logs
but not download artifacts diagnose a failure).

    python3 scripts/ci/show_paper_logs.py --workdir "$RUNNER_TEMP/paper-run" \
        --report "$RUNNER_TEMP/paper-e2e-report.json" --summary-file "$GITHUB_STEP_SUMMARY"

Printed (each in a collapsible ::group::): the failed checks of the report, the tail of logs/latest.log, the plugin's
audit.log, the settings of the plugin's config.yml (comments and blank lines left out), a listing of the plugin folder
(names and sizes only) and any crash report. credentials.json and connection-info.txt are NEVER printed.

Masking: every `umcp_...` token, every `/mcp/<endpoint id>`, every `Bearer ...` value and API-key-looking strings are
replaced before anything is printed. The test itself also fails when a token or endpoint id shows up in the logs.
"""
from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path

MASKS = [
    (re.compile(r"umcp_[A-Za-z0-9_-]{12,}"), "umcp_***"),
    (re.compile(r"(/mcp/)[A-Za-z0-9_-]{12,}"), r"\1***"),
    (re.compile(r"(?i)(bearer\s+)[A-Za-z0-9._~+/=-]{8,}"), r"\1***"),
    (re.compile(r"\b(sk-|AIza)[A-Za-z0-9_-]{10,}"), r"\1***"),
]
NEVER_PRINT = {"credentials.json", "connection-info.txt"}


def mask(text: str) -> str:
    for pattern, repl in MASKS:
        text = pattern.sub(repl, text)
    return text


def group(title: str):
    print(f"::group::{title}")


def end_group() -> None:
    print("::endgroup::")


def read_lines(path: Path) -> list[str] | None:
    try:
        return path.read_text(encoding="utf-8", errors="replace").splitlines()
    except OSError:
        return None


def show_file(title: str, path: Path, max_lines: int, head: int = 250) -> None:
    group(f"{title}  ({path.name})")
    lines = read_lines(path)
    if lines is None:
        print(f"(not found: {path})")
    else:
        if len(lines) > max_lines:
            omitted = len(lines) - max_lines
            lines = lines[:head] + [f"... {omitted} lines omitted ..."] + lines[len(lines) - (max_lines - head):]
        print("\n".join(mask(line) for line in lines))
    end_group()


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--workdir", type=Path, required=True, help="the server folder the test used")
    ap.add_argument("--report", type=Path, help="the JSON report written by e2e_paper_server.py or "
                                                "e2e_paper_ai_chat.py")
    ap.add_argument("--title", default="Real Paper test", help="heading of the Markdown summary")
    ap.add_argument("--summary-file", type=Path, help="append a Markdown summary here (GITHUB_STEP_SUMMARY)")
    ap.add_argument("--max-lines", type=int, default=1500, help="longest part of a log printed in full")
    args = ap.parse_args()

    plugin_dir = args.workdir / "plugins" / "UniversalMinecraftMCP"
    md: list[str] = [f"### {args.title}", ""]

    report = None
    if args.report and args.report.is_file():
        try:
            report = json.loads(args.report.read_text(encoding="utf-8"))
        except (OSError, ValueError) as exc:
            print(f"(the report could not be read: {exc})")
    group("Report: failed checks")
    if report is None:
        print("(no report - the run probably stopped before it could write one)")
        md.append("No report was written: the run stopped before the summary. Read the log of the test step.")
    else:
        meta = report.get("meta", {})
        results = report.get("results", [])
        bad = [r for r in results if not r.get("ok")]
        print(f"meta: {mask(json.dumps(meta, ensure_ascii=False))}")
        print(f"{len(results) - len(bad)} checks passed, {len(bad)} failed")
        for r in bad:
            print(mask(f"FAIL {r.get('spec')}  {r.get('check')}  -- {r.get('detail')}"))
        for x in report.get("skipped", []):
            print(mask(f"SKIP {x.get('spec')}  {x.get('check')}  -- {x.get('reason')}"))
        for key, why in (report.get("not_tested") or {}).items():
            print(mask(f"NOT TESTED {key}  -- {why}"))
        specs = report.get("specs", {})
        md += [f"Paper: `{mask(json.dumps(meta.get('paper', {}), ensure_ascii=False))}`  ", f"Java: `{meta.get('java', '?')}`", "",
               "| Spec | Item | Result | Failed checks |", "|---|---|---|---|"]
        for key in sorted({r["spec"] for r in results} | set(specs)):
            rows = [r for r in results if r["spec"] == key]
            not_tested = report.get("not_tested") or {}
            if not rows and key in not_tested:
                status = "NOT TESTED"
            elif not rows:
                status = "not run"
            else:
                status = "PASS" if all(r["ok"] for r in rows) else "**FAIL**"
            names = "; ".join(mask(r["check"]).replace("|", "/")[:90] for r in rows if not r["ok"])
            title = report.get("extra", {}).get(key) or specs.get(key, "")
            md.append(f"| {key} | {title.replace('|', '/')} | {status} ({sum(r['ok'] for r in rows)}/{len(rows)}) | {names} |")
        md.append("")
        for key, why in (report.get("not_tested") or {}).items():
            md.append(f"- **{key} not tested:** {mask(why)}")
        for x in report.get("skipped", []):
            md.append(f"- skipped {x.get('spec')}: {mask(str(x.get('check')))} ({mask(str(x.get('reason')))})")
        md.append("")
    end_group()

    show_file("Server log", args.workdir / "logs" / "latest.log", args.max_lines)
    show_file("Plugin audit log", plugin_dir / "audit.log", min(args.max_lines, 500), head=100)

    group("Plugin settings now on disk (config.yml without comments)")
    lines = read_lines(plugin_dir / "config.yml")
    if lines is None:
        print("(not found)")
    else:
        print("\n".join(mask(l) for l in lines if l.strip() and not l.lstrip().startswith("#")))
    end_group()

    group("Plugin folder (names and sizes only)")
    if plugin_dir.is_dir():
        for p in sorted(plugin_dir.rglob("*")):
            rel = p.relative_to(plugin_dir).as_posix()
            note = " (content never printed)" if p.name in NEVER_PRINT else ""
            print(f"{p.stat().st_size if p.is_file() else 0:8d}  {rel}{note}")
    else:
        print(f"(not found: {plugin_dir})")
    end_group()

    crashes = sorted((args.workdir / "crash-reports").glob("*.txt")) if (args.workdir / "crash-reports").is_dir() else []
    crashes += sorted(args.workdir.glob("hs_err_pid*.log"))
    if crashes:
        md += ["Crash reports were written: " + ", ".join(f"`{c.name}`" for c in crashes[:5]), ""]
        for c in crashes[:3]:
            show_file("Crash report", c, 120, head=80)

    if args.summary_file:
        try:
            with open(args.summary_file, "a", encoding="utf-8") as fh:
                fh.write("\n".join(md) + "\n")
        except OSError as exc:
            print(f"(could not write the summary file: {exc})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
