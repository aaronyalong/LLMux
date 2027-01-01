**Before**: `loadtest/results/2026-12-30-4689f84/` (commit 4689f84, sources unchanged since that commit, measured 2026-12-30, 3 runs). **After**: `loadtest/results/2026-12-31-838faf9/` (commit 838faf9, sources unchanged since that commit, measured 2026-12-31, 3 runs). Both were measured on the same machine with the same kernel, Docker, Java, container limits and images. A cell shows the median of the runs, with the lowest and highest run in brackets.

**Through the gateway.** The fake provider answers at once.

| Callers | Requests/s before | Requests/s after | p50 ms before | p50 ms after | p99 ms before | p99 ms after |
|---|---|---|---|---|---|---|
| 1 | 301 (280 to 317) | 315 (187 to 327) | 3.15 (2.87 to 3.31) | 2.99 (2.91 to 4.71) | 5.59 (5.51 to 5.84) | 6.17 (6.07 to 10.64) |
| 4 | 1,218 (1,181 to 1,665) | 1,239 (942 to 1,418) | 2.34 (1.69 to 2.46) | 1.93 (1.69 to 2.80) | 21.25 (20.64 to 22.38) | 22.81 (18.40 to 29.73) |
| 16 | 1,155 (1,093 to 1,388) | 1,236 (887 to 1,472) | 7.99 (6.87 to 8.41) | 7.48 (6.59 to 9.65) | 59.09 (52.87 to 61.82) | 61.21 (51.67 to 69.67) |
| 64 | 1,103 (1,094 to 1,397) | 1,335 (1,261 to 1,474) | 60.18 (42.33 to 61.63) | 43.54 (39.03 to 46.56) | 119.75 (99.51 to 129.47) | 110.04 (100.52 to 122.27) |

**The same steps from the containers' side.** CPUs used of the 2 each container has, in the middle half of the measured time. The last two columns are the p50 of the second half of the measured time divided by the p50 of the first half: 1.0 means that requests did not get slower while the project's usage log grew.

| Callers | Gateway CPUs before | Gateway CPUs after | Database CPUs before | Database CPUs after | Second half / first half before | Second half / first half after |
|---|---|---|---|---|---|---|
| 1 | 0.93 (0.93 to 0.95) | 0.97 (0.94 to 1.28) | 0.20 (0.20 to 0.21) | 0.21 (0.21 to 0.22) | 0.8 (0.8 to 1.0) | 1.0 (0.7 to 1.1) |
| 4 | 2.00 (1.96 to 2.00) | 1.96 (1.92 to 2.00) | 0.72 (0.71 to 0.73) | 0.71 (0.69 to 0.72) | 0.9 (0.8 to 1.0) | 1.0 (0.9 to 1.0) |
| 16 | 1.98 (1.97 to 2.00) | 2.00 (2.00 to 2.00) | 1.00 (0.99 to 1.02) | 1.01 (1.00 to 1.02) | 1.0 (0.9 to 1.0) | 1.0 (1.0 to 1.0) |
| 64 | 2.00 (1.98 to 2.00) | 1.98 (1.98 to 2.00) | 1.00 (0.99 to 1.01) | 0.98 (0.90 to 0.99) | 1.0 (0.9 to 1.0) | 1.0 (0.9 to 1.1) |

**Control: straight to the fake provider.** These requests do not pass through the gateway, so a difference here comes from the machine or the moment, not from the gateway.

| Callers | Requests/s before | Requests/s after | p50 ms before | p50 ms after |
|---|---|---|---|---|
| 1 | 5,904 (5,475 to 6,212) | 5,614 (3,193 to 5,819) | 0.10 (0.08 to 0.11) | 0.10 (0.10 to 0.11) |
| 4 | 28,173 (20,497 to 31,028) | 32,666 (17,598 to 32,837) | 0.08 (0.07 to 0.11) | 0.07 (0.07 to 0.11) |
| 16 | 36,478 (31,074 to 51,187) | 44,819 (40,636 to 51,038) | 0.29 (0.21 to 0.35) | 0.21 (0.21 to 0.25) |
| 64 | 29,806 (27,945 to 47,763) | 46,777 (40,380 to 47,587) | 1.48 (0.94 to 1.59) | 0.97 (0.94 to 1.07) |

**Calls in flight.** The fake provider takes 2 seconds to answer and all callers wait at the same time. "Gateway memory" is what the kernel counted for the gateway's container in the middle of the measured time. The counts are shown for every run. Where a cell says "callers wait", there were more callers than the gateway took calls at once. A caller that is refused with `503` because the gateway is full waits as long as `Retry-After` says plus a random part of a second, then sends again. "Answered/s" and the p50 count only the calls that were answered there.

| Callers | Answered/s before | Answered/s after | p50 ms before | p50 ms after | Most calls at the provider at once before | Most calls at the provider at once after | Gateway memory, MiB before | Gateway memory, MiB after |
|---|---|---|---|---|---|---|---|---|
| 300 | 150 (150 to 150) | 150 (150 to 150) | 2,018 (2,015 to 2,020) | 2,018 (2,015 to 2,032) | 300, 300, 300 | 300, 300, 300 | 571 (568 to 584) | 567 (565 to 580) |
| 2,000 | 249 (238 to 250), callers wait | 250 (245 to 250), callers wait | 2,012 (2,007 to 2,052) | 2,017 (2,010 to 2,023) | 500, 500, 500 | 500, 500, 500 | 844 (829 to 947) | 839 (839 to 843) |

**Refusals before**, in the step with 2,000 callers: 985 (861 to 988) calls a second were refused with `503`. A refusal took p50 0.92 (0.87 to 1.32) ms, p95 87.18 (38.74 to 567.63) ms. Refusals without a `Retry-After` header, per run: 0, 0, 0. Calls answered in any other way, per run: 0, 0, 0.

**Refusals after**, in the step with 2,000 callers: 984 (983 to 999) calls a second were refused with `503`. A refusal took p50 0.86 (0.58 to 0.90) ms, p95 44.98 (22.94 to 85.91) ms. Refusals without a `Retry-After` header, per run: 0, 0, 0. Calls answered in any other way, per run: 0, 0, 0.

**The memory of the gateway's container over a whole run**, as the kernel had counted it by the end of each run.

| Reading | Before | After |
|---|---|---|
| what it could use besides its 1 GB | no swap | no swap |
| the most memory it had in use at any moment, MiB, per run | 898, 848, 964 | 840, 844, 840 |
| times its memory reached the limit, per run | 0, 0, 0 | 0, 0, 0 |
| the most swap it had in use at any moment, MiB, per run | 0, 0, 0 | 0, 0, 0 |
| times the kernel killed the gateway for going over the limit, per run | 0, 0, 0 | 0, 0, 0 |
