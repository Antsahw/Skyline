#!/usr/bin/env python3
"""What the Java mods sent or did that went nowhere, worst first.

    tools/java_bridge/dropped.py [game folder] [--all]

Reads the reports the runtimes write (`logs/skyline-dropped-*.txt`: Dropped120, Dropped121, Dropped1710;
UNHEARD there: an event of Forge's that mods listen to and that never came) and the
bridge's own warnings in `logs/latest.log`, where there is one. What is as it should be (EXPECTED:
Horizon does that part itself) is only counted, unless `--all` is given.
"""

import re
import sys
from collections import Counter
from pathlib import Path

OURS = re.compile(r"((?:1\.\d+(?:\.\d+)?|Java) mods: .*)")


def main() -> int:
    arguments = [a for a in sys.argv[1:] if not a.startswith("--")]
    everything = "--all" in sys.argv
    game = Path(arguments[0] if arguments else ".")
    reports = sorted((game / "logs").glob("skyline-dropped-*.txt"))
    if not reports:
        print(f"no report in {game / 'logs'}: start the game with Java mods and play a little")
    for report in reports:
        rows = [line.split("\t") for line in report.read_text(errors="replace").splitlines()[1:]]
        rows = [r for r in rows if len(r) == 5]
        print(f"== {report.stem.removeprefix('skyline-dropped-')}")
        for kind in ("LOST", "FAILED", "UNHEARD", "EXPECTED"):
            these = [r for r in rows if r[0] == kind]
            if not these:
                continue
            if kind == "EXPECTED" and not everything:
                print(f"  {len(these)} kinds left out as they should be (--all shows them)")
                continue
            for _, times, what, why, by in these:
                tail = "" if by == "no mod's code" else f"  [{by}]"
                print(f"  {kind:8} {times:>7}x  {what}: {why}{tail}")
    log = game / "logs" / "latest.log"
    if log.is_file():
        said = Counter()
        for line in log.read_text(errors="replace").splitlines():
            if "WARN" in line or "ERROR" in line:
                if found := OURS.search(line):
                    said[re.sub(r"-?\d+(?:\.\d+)?(?!\.\d* mods)", "#", found.group(1))[:200]] += 1
        if said:
            print("== warnings in latest.log")
        for line, times in said.most_common(40):
            print(f"  {times:>7}x  {line}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
