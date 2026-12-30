**Before**: `loadtest/results/2026-12-30-92a3e6d/` (commit 92a3e6d, sources unchanged since that commit, measured 2026-12-30, 3 runs). **After**: `loadtest/results/2026-12-30-4689f84/` (commit 4689f84, sources unchanged since that commit, measured 2026-12-30, 3 runs). The two differ in more than the gateway: limits (gateway 2 CPUs and 1 GB; postgres 2 CPUs; redis 1 CPU; fake provider 4 CPUs; k6 4 CPUs before, gateway 2 CPUs, 1 GB and no swap; postgres 2 CPUs; redis 1 CPU; fake provider 4 CPUs; k6 4 CPUs after). A cell shows the median of the runs, with the lowest and highest run in brackets.

**Through the gateway.** The fake provider answers at once.

| Callers | Requests/s before | Requests/s after | p50 ms before | p50 ms after | p99 ms before | p99 ms after |
|---|---|---|---|---|---|---|
| 1 | 411 (405 to 415) | 301 (280 to 317) | 2.19 (2.15 to 2.23) | 3.15 (2.87 to 3.31) | 4.10 (4.05 to 4.37) | 5.59 (5.51 to 5.84) |
| 4 | 1,261 (1,254 to 1,264) | 1,218 (1,181 to 1,665) | 2.27 (2.26 to 2.27) | 2.34 (1.69 to 2.46) | 22.79 (22.32 to 22.98) | 21.25 (20.64 to 22.38) |
| 16 | 1,135 (1,126 to 1,142) | 1,155 (1,093 to 1,388) | 8.00 (7.98 to 8.01) | 7.99 (6.87 to 8.41) | 59.72 (58.87 to 60.19) | 59.09 (52.87 to 61.82) |
| 64 | 1,136 (1,128 to 1,139) | 1,103 (1,094 to 1,397) | 59.71 (59.50 to 60.17) | 60.18 (42.33 to 61.63) | 110.44 (109.98 to 112.13) | 119.75 (99.51 to 129.47) |

**The same steps from the containers' side.** CPUs used of the 2 each container has, in the middle half of the measured time. The last two columns are the p50 of the second half of the measured time divided by the p50 of the first half: 1.0 means that requests did not get slower while the project's usage log grew.

| Callers | Gateway CPUs before | Gateway CPUs after | Database CPUs before | Database CPUs after | Second half / first half before | Second half / first half after |
|---|---|---|---|---|---|---|
| 1 | 0.91 (0.86 to 0.93) | 0.93 (0.93 to 0.95) | 0.21 (0.21 to 0.21) | 0.20 (0.20 to 0.21) | 0.8 (0.8 to 0.8) | 0.8 (0.8 to 1.0) |
| 4 | 1.97 (1.97 to 1.97) | 2.00 (1.96 to 2.00) | 0.72 (0.72 to 0.73) | 0.72 (0.71 to 0.73) | 1.0 (1.0 to 1.0) | 0.9 (0.8 to 1.0) |
| 16 | 2.00 (2.00 to 2.00) | 1.98 (1.97 to 2.00) | 1.02 (1.02 to 1.03) | 1.00 (0.99 to 1.02) | 1.0 (1.0 to 1.0) | 1.0 (0.9 to 1.0) |
| 64 | 2.00 (2.00 to 2.00) | 2.00 (1.98 to 2.00) | 1.02 (1.01 to 1.02) | 1.00 (0.99 to 1.01) | 1.0 (1.0 to 1.0) | 1.0 (0.9 to 1.0) |

**Control: straight to the fake provider.** These requests do not pass through the gateway, so a difference here comes from the machine or the moment, not from the gateway.

| Callers | Requests/s before | Requests/s after | p50 ms before | p50 ms after |
|---|---|---|---|---|
| 1 | 7,141 (7,071 to 7,304) | 5,904 (5,475 to 6,212) | 0.07 (0.07 to 0.07) | 0.10 (0.08 to 0.11) |
| 4 | 22,842 (22,555 to 23,475) | 28,173 (20,497 to 31,028) | 0.10 (0.10 to 0.10) | 0.08 (0.07 to 0.11) |
| 16 | 33,629 (33,602 to 33,944) | 36,478 (31,074 to 51,187) | 0.32 (0.32 to 0.33) | 0.29 (0.21 to 0.35) |
| 64 | 32,122 (31,517 to 32,609) | 29,806 (27,945 to 47,763) | 1.40 (1.37 to 1.43) | 1.48 (0.94 to 1.59) |

**Calls in flight.** The fake provider takes 2 seconds to answer and all callers wait at the same time. "Gateway memory" is what the kernel counted for the gateway's container in the middle of the measured time. The counts are shown for every run. Where a cell says "callers wait", there were more callers than the gateway took calls at once. A caller that is refused with `503` because the gateway is full waits as long as `Retry-After` says plus a random part of a second, then sends again. "Answered/s" and the p50 count only the calls that were answered there.

| Callers | Answered/s before | Answered/s after | p50 ms before | p50 ms after | Most calls at the provider at once before | Most calls at the provider at once after | Gateway memory, MiB before | Gateway memory, MiB after |
|---|---|---|---|---|---|---|---|---|
| 300 | 150 (150 to 150) | 150 (150 to 150) | 2,017 (2,016 to 2,025) | 2,018 (2,015 to 2,020) | 300, 300, 300 | 300, 300, 300 | 579 (571 to 581) | 571 (568 to 584) |
| 2,000 | 816 (812 to 820) | 249 (238 to 250), callers wait | 2,446 (2,429 to 2,465) | 2,012 (2,007 to 2,052) | 2,000, 2,000, 2,000 | 500, 500, 500 | 1,021 (1,018 to 1,021) | 844 (829 to 947) |

**Refusals after**, in the step with 2,000 callers: 985 (861 to 988) calls a second were refused with `503`. A refusal took p50 0.92 (0.87 to 1.32) ms, p95 87.18 (38.74 to 567.63) ms. Refusals without a `Retry-After` header, per run: 0, 0, 0. Calls answered in any other way, per run: 0, 0, 0.

**The memory of the gateway's container over a whole run**, as the kernel had counted it by the end of each run.

| Reading | Before | After |
|---|---|---|
| what it could use besides its 1 GB | not recorded | no swap |
| the most memory it had in use at any moment, MiB, per run | not recorded | 898, 848, 964 |
| times its memory reached the limit, per run | not recorded | 0, 0, 0 |
| the most swap it had in use at any moment, MiB, per run | not recorded | 0, 0, 0 |
| times the kernel killed the gateway for going over the limit, per run | 0, 0, 0 | 0, 0, 0 |
