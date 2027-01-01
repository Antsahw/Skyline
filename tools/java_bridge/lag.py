#!/usr/bin/env python3
"""What the 1.21.1 and 1.20.1 mods spend a tick on in a running game: which machines, which creatures, and where they are.

    python3 tools/java_bridge/lag.py <game folder> [seconds]

Asks the bridge (Lag121.java, Lag120.java), which times every machine and creature of the mods for that long. Start the game first,
and stand where it lags.
"""
import collections
import pathlib
import sys
import time

# What the bridge calls them, for people.
CALLS = {
    "tickBlockEntities": "machines (their own work and the bridge's)",
    "renderBlockEntities": "drawing moving machines",
    "tickEntities": "mods' creatures",
    "tickEntitiesAndLooks": "mods' creatures and how they look",
    "hud": "mods' HUD, keys and client effects",
    "entitiesTouch": "things on belts and in machines",
    "renderEntitiesBin": "drawing the mods' creatures",
    "renderBlock": "looks of single blocks",
    "event": "events told to the mods",
    "hopperInsert": "hoppers into the mods' machines",
    "serverTick": "scheduled ticks and the mods' server tick",
    "neighbours": "block changes told to the mods",
    "spawnNatural": "natural spawning of their creatures",
}


def bar(share: float) -> str:
    return "#" * round(share * 24)


def main() -> int:
    if len(sys.argv) < 2:
        print(__doc__)
        return 2
    seconds = int(sys.argv[2]) if len(sys.argv) > 2 else 15
    # Each loader's own folder; the one that runs answers.
    folders = [f for v in ("121-neoforge", "121-fabric", "120-forge", "120")
               if (f := pathlib.Path(sys.argv[1]) / f".horizon-cache/java-{v}/game").is_dir()]
    if not folders:
        print(f"No 1.21.1 or 1.20.1 mods have run in {sys.argv[1]} yet.")
        return 1
    for folder in folders:
        (folder / "lag-report").unlink(missing_ok=True)
        (folder / "lag-request").write_text(str(seconds))
    print(f"Measuring for {seconds} seconds. Stay where it lags...")
    end = time.time() + seconds + 15
    while not (report := next((r for f in folders if (r := f / "lag-report").exists()), None)):
        if time.time() > end:
            for folder in folders:
                (folder / "lag-request").unlink(missing_ok=True)
            print("No answer: is the game running, with a world open?")
            return 1
        time.sleep(0.3)
    for folder in folders:
        (folder / "lag-request").unlink(missing_ok=True)
    took = 1.0
    ticks, calls, asks, draws = {}, {}, {}, {}
    kinds = {"machine": collections.defaultdict(lambda: [0.0, 0]), "entity": collections.defaultdict(lambda: [0.0, 0])}
    places = {"machine": [], "entity": []}
    for line in report.read_text().splitlines():
        kind, name, nanos, times = line.split("\t")
        ms = int(nanos) / 1e6
        if kind == "time":
            took = ms
        elif kind == "tick":
            ticks[name] = int(times)
        elif kind == "call":
            calls[name] = ms
        elif kind == "ask":
            asks[name] = (ms, int(times))
        elif kind == "draw":
            draws[name] = (ms, int(times))
        else:
            what, x, y, z = name.rsplit(" ", 3)
            one = kinds[kind][what]
            one[0] += ms
            one[1] += 1
            places[kind].append((ms, what, x, y, z))
    n = max(ticks.values(), default=0)
    if not n:
        print("No tick of the mods in that time.")
        return 1
    per = took / n
    mods = sum(calls.values()) / n
    print(f"\n{min(20.0, 1000 / per):.1f} ticks a second (20 is full speed); one tick takes about {per:.0f} ms, 50 is the limit.")
    print(f"The mods and the bridge: {mods:.1f} ms of each tick.\n")
    print("Where that goes, ms a tick:")
    for name, ms in sorted(calls.items(), key=lambda c: -c[1])[:9]:
        print(f"  {ms / n:6.2f}  {bar(ms / n / max(mods, 1e-9)):24} {CALLS.get(name, name)}")
    for title, of in (("Drawing, by block", draws), ("Questions from the mods to Horizon (part of the above)", asks)):
        if of:
            print(f"\n{title}, ms a tick (times a tick):")
            for name, (ms, times) in sorted(of.items(), key=lambda a: -a[1][0])[:8]:
                print(f"  {ms / n:6.2f}  {name} ({times / n:.1f})")
    for kind, title in (("machine", "Machines"), ("entity", "Creatures")):
        if not kinds[kind]:
            continue
        print(f"\n{title} by type, ms a tick (how many):")
        for what, (ms, many) in sorted(kinds[kind].items(), key=lambda k: -k[1][0])[:12]:
            print(f"  {ms / n:6.2f}  {what} ({many})")
        print(f"\nThe slowest single {title.lower()}:")
        for ms, what, x, y, z in sorted(places[kind], reverse=True)[:8]:
            print(f"  {ms / n:6.2f}  {what} at {x} {y} {z}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
