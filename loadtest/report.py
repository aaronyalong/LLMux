#!/usr/bin/env python3
"""Turns the result files of a load test into tables.

    python3 report.py results/<date>-<commit>                       writes summary.md there
    python3 report.py results/<date>-<commit> --readme ../README.md also puts it in the README,
                                                                    between the two marker lines
    python3 report.py results/<later> --before results/<earlier>    writes comparison.md there
                                                                    instead: the two side by
                                                                    side. With --readme it
                                                                    goes in the README too,
                                                                    between two marker lines
                                                                    that name the two folders

Every number in the tables is read from the files k6 wrote (run-1/, run-2/, ...). Nothing
is typed in by hand. With several runs a cell shows the median of the runs, then the lowest
and the highest run in brackets.
"""
import argparse
import json
import statistics
import sys
from pathlib import Path

START = "<!-- loadtest-results:start (written by loadtest/report.py; do not edit by hand) -->"
END = "<!-- loadtest-results:end -->"


def comparison_markers(earlier, later):
    """The two README lines a comparison goes between. They name its folders, so the
    README can hold several comparisons and each is rewritten only by its own pair."""
    pair = f"{earlier.name} to {later.name}"
    return (f"<!-- loadtest-comparison:start {pair} (written by loadtest/report.py; do not edit by hand) -->",
            f"<!-- loadtest-comparison:end {pair} -->")

MEASURED = "{scenario:measure}"


def load(results):
    """One dict per run: the name of a result file -> its content."""
    runs = []
    for folder in sorted(results.glob("run-*"), key=lambda path: int(path.name.split("-")[1])):
        runs.append({path.name[: -len(".json")]: json.loads(path.read_text()) for path in folder.glob("*.json")})
    if not runs:
        sys.exit(f"no run-*/ folders in {results}")
    return runs


def environment_of(results):
    """The lines of environment.txt as a dict. Every image gets a key of its own."""
    environment = {}
    for line in (results / "environment.txt").read_text().splitlines():
        if ": " in line:
            key, text = line.split(": ", 1)
            if key == "image":
                name, text = text.split(" ", 1)
                key = f"image {name}"
            environment[key] = text
    return environment


def value(run, name, metric, field):
    """One number from one run, or 0 for a counter that was never written."""
    return run[name]["metrics"].get(metric, {}).get("values", {}).get(field, 0)


def gateway_memory(run, name):
    """What run.sh recorded of the gateway's memory during a step, or None for results
    from before it recorded that."""
    return run.get(name + ".cpu", {}).get("gatewayMemory")


def memory_so_far(run, name):
    """What the kernel had counted for the gateway's container by the end of a step, or
    None for results from before run.sh recorded that."""
    return run.get(name + ".memory")


# The steps that measure calls in flight: the ending of their names, for results that have them.
def in_flight_steps(runs):
    return [ending for ending in ("", "-c2000") if all("inflight-gateway" + ending in run for run in runs)]


def per_second(run, name):
    return value(run, name, "http_reqs" + MEASURED, "count") / run[name]["config"]["measuredSeconds"]


def waits_when_full(run, name):
    """Whether the callers of a step wait and send again when the gateway refuses them
    for being full. Such a step has counts of its own, because k6's own mix the answers
    with the refusals."""
    return run[name]["config"].get("whenFull") == "wait"


def answered_per_second(run, name):
    """Calls that came back with the fake provider's answer, per measured second."""
    answered = (value(run, name, "full_answered", "count") if waits_when_full(run, name)
                else value(run, name, "checks" + MEASURED, "passes"))
    return answered / run[name]["config"]["measuredSeconds"]


def refused_per_second(run, name):
    return value(run, name, "full_refused", "count") / run[name]["config"]["measuredSeconds"]


def answer_time(run, name, field):
    """How long an answered call took. Refusals are left out where they are expected."""
    metric = "full_answered_duration" if waits_when_full(run, name) else "http_req_duration" + MEASURED
    return value(run, name, metric, field)


def swap_allowed(so_far):
    limit = so_far["swapLimitBytes"]
    if limit == 0:
        return "no swap"
    return "swap without a limit" if limit is None else f"{number(limit / 2**20, 0)} MiB of swap"


WAITING = ("A caller that is refused with `503` because the gateway is full waits as long as `Retry-After` says "
           "plus a random part of a second, then sends again.")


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
    environment = environment_of(results)
    config = runs[0]["gateway-c1"]["config"]
    out = []

    def counts(name, metric, field="count"):
        return each([value(run, name, metric, field) for run in runs])

    # The counters only grow, so the last step's reading is the reading of the whole run.
    whole_run = [memory_so_far(run, "inflight-gateway" + (in_flight_steps(runs) or [""])[-1]) for run in runs]
    no_swap = all(whole_run) and all(m["swapLimitBytes"] == 0 for m in whole_run)

    out.append(f"Measured {environment['date (UTC)'][:10]} on {environment['cpu']}, {environment['memory']}, "
               f"with everything on that one machine. {environment['gateway'].capitalize()}. "
               f"The gateway's container had {'2 CPUs, 1 GB and no swap' if no_swap else '2 CPUs and 1 GB'}. {len(runs)} "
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
    full_steps = [name for name in ("inflight-gateway" + ending for ending in in_flight_steps(runs))
                  if all(waits_when_full(run, name) for run in runs)]
    out.append(f"**Calls in flight.** The fake provider takes {delay / 1000:g} seconds to answer and all callers "
               "wait at the same time. \"Paused\" is as in the table above. \"Gateway memory\" is what the kernel counted for the gateway's container "
               "in the middle of the measured time. It includes memory the JVM took earlier in the run and has "
               "kept."
               + (" In a row that says \"callers wait when it is full\" there are more callers than the gateway "
                  f"takes calls at once. {WAITING} \"Answered/s\" and the two times count only the calls that "
                  "were answered." if full_steps else ""))
    rows = []
    memory_limit = None
    for ending in in_flight_steps(runs):
        for target, label in (("direct", "straight to the fake provider"), ("gateway", "through the gateway")):
            name = f"inflight-{target}{ending}"

            def stat(field):
                return cell([answer_time(run, name, field) for run in runs])

            cpus, paused, memory, refused = "-", "-", "-", "-"
            if target == "gateway":
                used = [run[name + ".cpu"]["gateway"] for run in runs]
                cpus = cell([c["cpuSeconds"] / c["seconds"] for c in used], 2)
                paused = cell([100 * c["pausedPeriods"] / max(1, c["periods"]) for c in used]) + " %"
                recorded = [gateway_memory(run, name) for run in runs]
                if all(recorded):
                    memory = cell([m["bytes"] / 2**20 for m in recorded])
                    memory_limit = recorded[0]["limitBytes"] / 2**20
                else:
                    memory = "not recorded"
            if name in full_steps:
                label += ", callers wait when it is full"
                refused = cell([refused_per_second(run, name) for run in runs])
            rows.append([number(runs[0][name]["config"]["callers"], 0), label,
                         cell([answered_per_second(run, name) for run in runs]), stat("med"), stat("p(95)"), refused,
                         each([value(run, name, "fake_max_in_flight", "value") for run in runs]), cpus, paused,
                         memory,
                         each([value(run, name, "checks" + MEASURED, "fails") for run in runs])])
    out.append(table(["Callers", "Path", "Answered/s", "p50 ms", "p95 ms", "Refused with 503, per second",
                      "Most calls at the provider at once, per run", "Gateway CPUs", "Gateway paused",
                      "Gateway memory, MiB",
                      "Failed requests, per run"], rows))
    if memory_limit and all(whole_run):
        out.append(f"The gateway's container may use {number(memory_limit, 0)} MiB of memory and "
                   f"{swap_allowed(whole_run[0])}. What the kernel had counted for it by the end of each run, over "
                   "all the steps:")
        out.append(table(["Reading", "Per run"], [
            ["the most memory it had in use at any moment, MiB", each([m["peakBytes"] / 2**20 for m in whole_run])],
            ["times its memory reached the limit", each([m["timesAtLimit"] for m in whole_run])],
            ["the most swap it had in use at any moment, MiB", each([m["swapPeakBytes"] / 2**20 for m in whole_run])],
            ["times the kernel killed the gateway for going over the limit",
             each([m["killedForMemory"] for m in whole_run])],
        ]))
    elif memory_limit:
        last = "inflight-gateway" + in_flight_steps(runs)[-1]
        out.append(f"The gateway's container may use {number(memory_limit, 0)} MiB. Times the kernel had killed "
                   "the gateway for going over that by the end of each run: "
                   + each([gateway_memory(run, last)["killedForMemory"] for run in runs]) + ".")

    for name in full_steps:
        step = runs[0][name]["config"]
        at_most = step["cap"] * step["measuredSeconds"] * 1000 / step["fakeDelayMs"]
        out.append(f"**When the gateway is full.** The step with {number(step['callers'], 0)} callers through the "
                   f"gateway, which takes {number(step['cap'], 0)} calls at once. The counts are of the "
                   f"{step['measuredSeconds']} measured seconds, except the provider's, which is of the whole "
                   "step. These are counts, so every run is shown.")
        out.append(table(["Check", "Expected", "Counted, per run"], [
            ["calls answered", f"{number(at_most, 0)} at most: {number(step['cap'], 0)} every "
                               f"{step['fakeDelayMs'] / 1000:g} seconds", counts(name, "full_answered")],
            ["calls refused with 503 and the code `at_capacity`", "the rest", counts(name, "full_refused")],
            ["refusals without a Retry-After header", "0", counts(name, "full_refused_without_retry_after")],
            ["answered in any other way", "0", counts(name, "full_other")],
            ["most calls at the provider at once", number(step["cap"], 0), counts(name, "fake_max_in_flight", "value")],
        ]))
        out.append("Time to answer a refused call (503): p50 "
                   + cell([value(run, name, "full_refused_duration", "med") for run in runs], 2) + " ms, p95 "
                   + cell([value(run, name, "full_refused_duration", "p(95)") for run in runs], 2) + " ms.")

    burst = runs[0]["limiter-burst"]["config"]
    steady = runs[0]["limiter-steady"]["config"]
    sent = steady["seconds"] * steady["requestsPerSecond"]
    hammered = [sum(value(run, "limiter-steady", "hammer_" + kind, "count") for kind in ("allowed", "limited", "other"))
                for run in runs]
    refill = steady["refillPerMinute"] / 60 * steady["seconds"]
    out.append("**Rate limiter.** A new project each time, with the default limits: a bucket of "
               f"{burst['bucket']} requests, refilled at {steady['refillPerMinute']} a minute. These are counts, "
               "so every run is shown.")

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


def compare(earlier, later):
    """The steps through the gateway of two load tests, side by side."""
    before, after = load(earlier), load(later)
    before_environment, after_environment = environment_of(earlier), environment_of(later)
    out = []

    def described(results, environment, runs):
        return (f"`loadtest/{results}/` ({environment['gateway']}, measured {environment['date (UTC)'][:10]}, "
                f"{len(runs)} {'run' if len(runs) == 1 else 'runs'})")

    # What could make two load tests differ apart from the gateway's own code.
    same_setup = ("cpu", "memory", "kernel", "docker", "gateway jvm", "limits")
    keys = [key for key in before_environment if key in same_setup or key.startswith("image ")]
    keys += [key for key in after_environment if key.startswith("image ") and key not in keys]
    different = [f"{key} ({before_environment.get(key, 'not recorded')} before, "
                 f"{after_environment.get(key, 'not recorded')} after)"
                 for key in keys if before_environment.get(key) != after_environment.get(key)]
    timing = ("warmupSeconds", "measuredSeconds")
    if any(before[0]["gateway-c1"]["config"][key] != after[0]["gateway-c1"]["config"][key] for key in timing):
        different.append("the seconds of warm-up or of measurement")
    out.append(f"**Before**: {described(earlier, before_environment, before)}. "
               f"**After**: {described(later, after_environment, after)}. "
               + ("Both were measured on the same machine with the same kernel, Docker, Java, container limits "
                  "and images." if not different else "The two differ in more than the gateway: "
                  + "; ".join(different) + ".")
               + " A cell shows the median of the runs, with the lowest and highest run in brackets.")

    callers_steps = (1, 4, 16, 64)

    def both(numbers, digits=0, unit=""):
        """Two cells, before and after. The argument works out one number from one run."""
        return [cell([numbers(run) for run in runs], digits) + unit for runs in (before, after)]

    def duration(name, field):
        return lambda run: value(run, name, "http_req_duration" + MEASURED, field)

    out.append("**Through the gateway.** The fake provider answers at once.")
    rows = []
    for callers in callers_steps:
        name = f"gateway-c{callers}"
        rows.append([str(callers)] + both(lambda run: per_second(run, name))
                    + both(duration(name, "med"), 2) + both(duration(name, "p(99)"), 2))
    out.append(table(["Callers", "Requests/s before", "Requests/s after", "p50 ms before", "p50 ms after",
                      "p99 ms before", "p99 ms after"], rows))

    out.append("**The same steps from the containers' side.** CPUs used of the 2 each container has, in the "
               "middle half of the measured time. The last two columns are the p50 of the second half of the "
               "measured time divided by the p50 of the first half: 1.0 means that requests did not get slower "
               "while the project's usage log grew.")
    rows = []
    for callers in callers_steps:
        name = f"gateway-c{callers}"

        def cpus(container):
            return lambda run: run[name + ".cpu"][container]["cpuSeconds"] / run[name + ".cpu"][container]["seconds"]

        def slowdown(run):
            return (value(run, name, "measure_second_half_duration", "med")
                    / value(run, name, "measure_first_half_duration", "med"))

        rows.append([str(callers)] + both(cpus("gateway"), 2) + both(cpus("database"), 2) + both(slowdown, 1))
    out.append(table(["Callers", "Gateway CPUs before", "Gateway CPUs after", "Database CPUs before",
                      "Database CPUs after", "Second half / first half before", "Second half / first half after"],
                     rows))

    out.append("**Control: straight to the fake provider.** These requests do not pass through the gateway, so "
               "a difference here comes from the machine or the moment, not from the gateway.")
    rows = []
    for callers in callers_steps:
        name = f"direct-c{callers}"
        rows.append([str(callers)] + both(lambda run: per_second(run, name)) + both(duration(name, "med"), 2))
    out.append(table(["Callers", "Requests/s before", "Requests/s after", "p50 ms before", "p50 ms after"], rows))

    def full_steps(runs):
        return [name for name in ("inflight-gateway" + ending for ending in in_flight_steps(runs))
                if all(waits_when_full(run, name) for run in runs)]

    sides = (("before", before), ("after", after))
    out.append("**Calls in flight.** The fake provider takes 2 seconds to answer and all callers wait at the same "
               "time. \"Gateway memory\" is what the kernel counted for the gateway's container in the middle of "
               "the measured time. The counts are shown for every run."
               + (" Where a cell says \"callers wait\", there were more callers than the gateway took calls at "
                  f"once. {WAITING} \"Answered/s\" and the p50 count only the calls that were answered there."
                  if any(full_steps(runs) for _, runs in sides) else ""))
    rows = []
    for ending in ("", "-c2000"):
        name = "inflight-gateway" + ending
        measured = [runs for runs in (before, after) if all(name in run for run in runs)]
        if not measured:
            continue

        def either(numbers):
            """Two cells, before and after, for a step that one of the two may not have."""
            return [numbers(runs) if runs in measured else "not measured" for runs in (before, after)]

        def answered(runs):
            return (cell([answered_per_second(run, name) for run in runs])
                    + (", callers wait" if name in full_steps(runs) else ""))

        def memory(runs):
            recorded = [gateway_memory(run, name) for run in runs]
            return cell([m["bytes"] / 2**20 for m in recorded]) if all(recorded) else "not recorded"

        rows.append([number(measured[0][0][name]["config"]["callers"], 0)]
                    + either(answered)
                    + either(lambda runs: cell([answer_time(run, name, "med") for run in runs]))
                    + either(lambda runs: each([value(run, name, "fake_max_in_flight", "value") for run in runs]))
                    + either(memory))
    out.append(table(["Callers", "Answered/s before", "Answered/s after", "p50 ms before", "p50 ms after",
                      "Most calls at the provider at once before", "Most calls at the provider at once after",
                      "Gateway memory, MiB before", "Gateway memory, MiB after"],
                     rows))

    for side, runs in sides:
        for name in full_steps(runs):
            step = runs[0][name]["config"]
            out.append(f"**Refusals {side}**, in the step with {number(step['callers'], 0)} callers: "
                       + cell([refused_per_second(run, name) for run in runs])
                       + " calls a second were refused with `503`. A refusal took p50 "
                       + cell([value(run, name, "full_refused_duration", "med") for run in runs], 2) + " ms, p95 "
                       + cell([value(run, name, "full_refused_duration", "p(95)") for run in runs], 2) + " ms. "
                       "Refusals without a `Retry-After` header, per run: "
                       + each([value(run, name, "full_refused_without_retry_after", "count") for run in runs])
                       + ". Calls answered in any other way, per run: "
                       + each([value(run, name, "full_other", "count") for run in runs]) + ".")

    # The whole run's memory, where it was recorded: the counters only grow, so the last
    # step's reading covers every step before it.
    def whole_run(runs):
        steps = in_flight_steps(runs)
        readings = [memory_so_far(run, "inflight-gateway" + steps[-1]) for run in runs] if steps else [None]
        return readings if all(readings) else None

    def killed(runs):
        """From the last step's reading in the middle, which older results have too."""
        steps = in_flight_steps(runs)
        recorded = [gateway_memory(run, "inflight-gateway" + steps[-1]) for run in runs] if steps else [None]
        return each([m["killedForMemory"] for m in recorded]) if all(recorded) else "not recorded"

    if any(whole_run(runs) for _, runs in sides):
        def reading(text):
            return [text(whole_run(runs)) if whole_run(runs) else "not recorded" for _, runs in sides]

        out.append("**The memory of the gateway's container over a whole run**, as the kernel had counted it by "
                   "the end of each run.")
        out.append(table(["Reading", "Before", "After"], [
            ["what it could use besides its 1 GB"] + reading(lambda readings: swap_allowed(readings[0])),
            ["the most memory it had in use at any moment, MiB, per run"]
            + reading(lambda readings: each([m["peakBytes"] / 2**20 for m in readings])),
            ["times its memory reached the limit, per run"]
            + reading(lambda readings: each([m["timesAtLimit"] for m in readings])),
            ["the most swap it had in use at any moment, MiB, per run"]
            + reading(lambda readings: each([m["swapPeakBytes"] / 2**20 for m in readings])),
            ["times the kernel killed the gateway for going over the limit, per run"] + [killed(runs) for _, runs in sides],
        ]))

    return "\n\n".join(out) + "\n"


def put_in_readme(readme, start, end, text, what):
    """Replaces what is between two marker lines of the README."""
    content = readme.read_text()
    if start not in content or end not in content:
        sys.exit(f"{readme} has no marker lines for the {what}. Put these two lines where it should go:\n"
                 f"{start}\n{end}")
    before, rest = content.split(start, 1)
    after = rest.split(end, 1)[1]
    readme.write_text(before + start + "\n" + text + end + after)


def main():
    parser = argparse.ArgumentParser(description="Turns the result files of a load test into tables.")
    parser.add_argument("results", type=Path, help="a results folder, as run.sh wrote it")
    parser.add_argument("--before", type=Path, help="an earlier results folder to compare with")
    parser.add_argument("--readme", type=Path, help="the README to put the tables in")
    arguments = parser.parse_args()

    results = arguments.results
    if arguments.before:
        # Only the comparison: the summary and the README's results stay as they are.
        comparison = compare(arguments.before, results)
        (results / "comparison.md").write_text(comparison)
        if arguments.readme:
            start, end = comparison_markers(arguments.before, results)
            put_in_readme(arguments.readme, start, end, comparison, "comparison")
        return
    summary = build(results)
    (results / "summary.md").write_text(summary)
    if arguments.readme:
        source = f"Source: the files in `loadtest/{results}/`.\n"
        put_in_readme(arguments.readme, START, END, summary + "\n" + source, "results")


if __name__ == "__main__":
    main()
