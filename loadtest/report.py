#!/usr/bin/env python3
"""Turns the result files of a load test into tables.

    python3 report.py results/<date>-<commit>                       writes summary.md there
    python3 report.py results/<date>-<commit> --readme ../README.md also puts it in the README,
                                                                    between the two marker lines

Every number in the tables is read from the files k6 wrote (run-1/, run-2/, ...). Nothing
is typed in by hand. With several runs a cell shows the median of the runs, then the lowest
and the highest run in brackets.
"""
import json
import statistics
import sys
from pathlib import Path

START = "<!-- loadtest-results:start (written by loadtest/report.py; do not edit by hand) -->"
END = "<!-- loadtest-results:end -->"

MEASURED = "{scenario:measure}"


def load(results):
    """One dict per run: the name of a result file -> its content."""
    runs = []
    for folder in sorted(results.glob("run-*"), key=lambda path: int(path.name.split("-")[1])):
        runs.append({path.name[: -len(".json")]: json.loads(path.read_text()) for path in folder.glob("*.json")})
    if not runs:
        sys.exit(f"no run-*/ folders in {results}")
    return runs


def value(run, name, metric, field):
    """One number from one run, or 0 for a counter that was never written."""
    return run[name]["metrics"].get(metric, {}).get("values", {}).get(field, 0)


def per_second(run, name):
    return value(run, name, "http_reqs" + MEASURED, "count") / run[name]["config"]["measuredSeconds"]


def number(n, digits):
    return f"{n:,.{digits}f}"


def cell(numbers, digits=0):
    """The median of the runs, and their range when there is more than one run."""
    middle = number(statistics.median(numbers), digits)
    if len(numbers) == 1:
        return middle
    return f"{middle} ({number(min(numbers), digits)} to {number(max(numbers), digits)})"


def each(numbers):
    """Every run's own value, for results that should be the same each time."""
    return ", ".join(number(n, 0) for n in numbers)


def table(header, rows):
    lines = ["| " + " | ".join(header) + " |", "|" + "|".join("---" for _ in header) + "|"]
    lines += ["| " + " | ".join(row) + " |" for row in rows]
    return "\n".join(lines)


def latency_row(runs, name, label, callers):
    def stat(field):
        return cell([value(run, name, "http_req_duration" + MEASURED, field) for run in runs], 2)

    return [str(callers), label, cell([per_second(run, name) for run in runs]), stat("med"), stat("p(95)"),
            stat("p(99)")]


def build(results):
    runs = load(results)
    environment = dict(
        line.split(": ", 1) for line in (results / "environment.txt").read_text().splitlines() if ": " in line)
    config = runs[0]["gateway-c1"]["config"]
    out = []

    out.append(f"Measured {environment['date (UTC)'][:10]} on {environment['cpu']}, {environment['memory']}, "
               f"with everything on that one machine. {environment['gateway'].capitalize()}. "
               f"The gateway's container had 2 CPUs and 1 GB. {len(runs)} "
               f"{'run' if len(runs) == 1 else 'runs'} from an empty database; each number is from "
               f"{config['measuredSeconds']} seconds of load after {config['warmupSeconds']} seconds of warm-up. "
               + ("A cell shows the median of the runs, with the lowest and highest run in brackets."
                  if len(runs) > 1 else "One run, so there is no range."))

    out.append("**Latency and throughput.** The fake provider answers at once. Each caller sends its next "
               "request as soon as the last one is answered.")
    rows = []
    for callers in (1, 4, 16, 64):
        rows.append(latency_row(runs, f"direct-c{callers}", "straight to the fake provider", callers))
        rows.append(latency_row(runs, f"gateway-c{callers}", "through the gateway", callers))
    out.append(table(["Callers", "Path", "Requests/s", "p50 ms", "p95 ms", "p99 ms"], rows))

    out.append("**What the gateway adds to one request**: the row \"through the gateway\" minus the row "
               "\"straight to the fake provider\", worked out for each run.")
    rows = []
    for callers in (1, 16):
        def added(field):
            return cell([value(run, f"gateway-c{callers}", "http_req_duration" + MEASURED, field)
                         - value(run, f"direct-c{callers}", "http_req_duration" + MEASURED, field) for run in runs], 2)

        rows.append([str(callers), added("med"), added("p(95)"), added("p(99)")])
    out.append(table(["Callers", "p50 ms", "p95 ms", "p99 ms"], rows))

    out.append("**Where throughput stops.** How much of their 2 CPUs each the gateway and the database used in "
               "the middle half of the measured time, from the kernel's accounting for their containers. "
               "\"Paused\" is the share of 100 ms periods in which a container was stopped because it had used "
               "up its 2 CPUs. Each step uses a new project, whose usage log starts empty and "
               "grows with every request; the two p50 columns split the measured time in half.")
    rows = []
    for callers in (1, 4, 16, 64):
        name = f"gateway-c{callers}"
        gateway = [run[name + ".cpu"]["gateway"] for run in runs]
        database = [run[name + ".cpu"]["database"] for run in runs]
        failed = [value(run, name, "checks" + MEASURED, "fails") for run in runs]
        rows.append([str(callers), cell([per_second(run, name) for run in runs]),
                     cell([c["cpuSeconds"] / c["seconds"] for c in gateway], 2),
                     cell([100 * c["pausedPeriods"] / max(1, c["periods"]) for c in gateway]) + " %",
                     cell([c["cpuSeconds"] / c["seconds"] for c in database], 2),
                     cell([100 * c["pausedPeriods"] / max(1, c["periods"]) for c in database]) + " %",
                     cell([value(run, name, "measure_first_half_duration", "med") for run in runs], 2),
                     cell([value(run, name, "measure_second_half_duration", "med") for run in runs], 2),
                     each(failed)])
    out.append(table(["Callers", "Requests/s", "Gateway CPUs", "Gateway paused", "Database CPUs", "Database paused",
                      "p50 ms, first half", "p50 ms, second half", "Failed requests, per run"], rows))

    delay = runs[0]["inflight-gateway"]["config"]["fakeDelayMs"]
    callers = runs[0]["inflight-gateway"]["config"]["callers"]
    out.append(f"**Calls in flight.** The fake provider takes {delay / 1000:g} seconds to answer and {callers} "
               "callers wait at the same time.")
    rows = []
    for name, label in (("inflight-direct", "straight to the fake provider"), ("inflight-gateway", "through the gateway")):
        def stat(field):
            return cell([value(run, name, "http_req_duration" + MEASURED, field) for run in runs])

        rows.append([label, cell([per_second(run, name) for run in runs]), stat("med"), stat("p(95)"),
                     each([value(run, name, "fake_max_in_flight", "value") for run in runs]),
                     each([value(run, name, "checks" + MEASURED, "fails") for run in runs])])
    out.append(table(["Path", "Requests/s", "p50 ms", "p95 ms", "Most calls at the provider at once, per run",
                      "Failed requests, per run"], rows))

    burst = runs[0]["limiter-burst"]["config"]
    steady = runs[0]["limiter-steady"]["config"]
    sent = steady["seconds"] * steady["requestsPerSecond"]
    hammered = [sum(value(run, "limiter-steady", "hammer_" + kind, "count") for kind in ("allowed", "limited", "other"))
                for run in runs]
    refill = steady["refillPerMinute"] / 60 * steady["seconds"]
    out.append("**Rate limiter.** A new project each time, with the default limits: a bucket of "
               f"{burst['bucket']} requests, refilled at {steady['refillPerMinute']} a minute. These are counts, "
               "so every run is shown.")

    def counts(name, metric, field="count"):
        return each([value(run, name, metric, field) for run in runs])

    rows = [
        [f"{burst['requestsAtOnce']} requests at the same moment: answered", str(burst["bucket"]),
         counts("limiter-burst", "burst_allowed")],
        ["refused with 429", str(burst["requestsAtOnce"] - burst["bucket"]), counts("limiter-burst", "burst_limited")],
        ["answered in any other way", "0", counts("limiter-burst", "burst_other")],
        ["requests that reached the provider", str(burst["bucket"]), counts("limiter-burst", "fake_requests", "value")],
        [f"{steady['requestsPerSecond']} requests a second for {steady['seconds']} s: sent",
         f"{sent}, give or take 1", each(hammered)],
        ["answered", f"{burst['bucket'] + refill:g}, give or take 1", counts("limiter-steady", "hammer_allowed")],
        ["refused with 429", "the rest", counts("limiter-steady", "hammer_limited")],
        ["answered in any other way", "0", counts("limiter-steady", "hammer_other")],
        ["429 answers without a Retry-After header", "0", counts("limiter-steady", "hammer_limited_without_retry_after")],
        ["requests k6 could not send on time", "0", counts("limiter-steady", "dropped_iterations")],
        [f"a second project sending every {steady['neighbourEverySeconds']} s meanwhile: answered", "all",
         counts("limiter-steady", "neighbour_allowed")],
        ["that second project: refused", "0", counts("limiter-steady", "neighbour_refused")],
        ["requests that reached the provider, both projects", "the two \"answered\" rows added",
         counts("limiter-steady", "fake_requests", "value")],
    ]
    out.append(table(["Check", "Expected", "Counted, per run"], rows))
    out.append("Time to answer a refused request (429): p50 "
               + cell([value(run, "limiter-steady", "limited_duration", "med") for run in runs], 2) + " ms, p95 "
               + cell([value(run, "limiter-steady", "limited_duration", "p(95)") for run in runs], 2) + " ms.")

    return "\n\n".join(out) + "\n"


def main():
    if len(sys.argv) not in (2, 4) or (len(sys.argv) == 4 and sys.argv[2] != "--readme"):
        sys.exit(__doc__)
    results = Path(sys.argv[1])
    summary = build(results)
    (results / "summary.md").write_text(summary)
    if len(sys.argv) == 4:
        readme = Path(sys.argv[3])
        text = readme.read_text()
        if START not in text or END not in text:
            sys.exit(f"{readme} has no marker lines for the results; summary.md is written, the README is unchanged")
        before, rest = text.split(START, 1)
        after = rest.split(END, 1)[1]
        source = f"Source: the files in `loadtest/{results}/`.\n"
        readme.write_text(before + START + "\n" + summary + "\n" + source + END + after)


if __name__ == "__main__":
    main()
