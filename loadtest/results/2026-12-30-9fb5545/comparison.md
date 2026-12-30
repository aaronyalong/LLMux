**Before**: `loadtest/results/2026-12-29-c3b891e/` (commit c3b891e, sources unchanged since that commit, measured 2026-12-29, 3 runs). **After**: `loadtest/results/2026-12-30-9fb5545/` (commit 9fb5545, sources unchanged since that commit, measured 2026-12-30, 3 runs). Both were measured on the same machine with the same kernel, Docker, Java, container limits and images. A cell shows the median of the runs, with the lowest and highest run in brackets.

**Through the gateway.** The fake provider answers at once.

| Callers | Requests/s before | Requests/s after | p50 ms before | p50 ms after | p99 ms before | p99 ms after |
|---|---|---|---|---|---|---|
| 1 | 202 (202 to 203) | 283 (280 to 288) | 4.68 (4.67 to 4.68) | 3.24 (3.19 to 3.29) | 7.09 (6.93 to 7.24) | 5.60 (5.47 to 5.66) |
| 4 | 345 (341 to 346) | 1,016 (999 to 1,035) | 8.24 (8.16 to 8.25) | 3.03 (2.99 to 3.06) | 46.25 (45.33 to 46.41) | 19.49 (17.30 to 19.89) |
| 16 | 312 (311 to 312) | 887 (877 to 901) | 80.33 (80.11 to 80.87) | 8.28 (8.21 to 8.36) | 98.17 (97.74 to 98.19) | 74.10 (73.45 to 74.76) |
| 64 | 285 (283 to 289) | 850 (845 to 875) | 204.06 (203.62 to 204.98) | 83.20 (81.77 to 83.62) | 483.96 (475.17 to 490.79) | 166.60 (161.23 to 167.90) |

**The same steps from the containers' side.** CPUs used of the 2 each container has, in the middle half of the measured time. The last two columns are the p50 of the second half of the measured time divided by the p50 of the first half: 1.0 means that requests did not get slower while the project's usage log grew.

| Callers | Gateway CPUs before | Gateway CPUs after | Database CPUs before | Database CPUs after | Second half / first half before | Second half / first half after |
|---|---|---|---|---|---|---|
| 1 | 0.64 (0.63 to 0.64) | 0.90 (0.88 to 0.92) | 0.46 (0.46 to 0.46) | 0.21 (0.21 to 0.21) | 1.1 (1.1 to 1.1) | 0.8 (0.8 to 0.8) |
| 4 | 0.66 (0.66 to 0.67) | 2.00 (2.00 to 2.00) | 2.00 (2.00 to 2.00) | 0.80 (0.80 to 0.80) | 1.3 (1.2 to 1.3) | 1.0 (1.0 to 1.0) |
| 16 | 0.64 (0.63 to 0.64) | 2.00 (2.00 to 2.00) | 2.00 (2.00 to 2.00) | 1.03 (1.03 to 1.03) | 5.7 (5.7 to 5.9) | 1.0 (1.0 to 1.0) |
| 64 | 0.61 (0.60 to 0.62) | 2.00 (2.00 to 2.00) | 2.00 (2.00 to 2.00) | 0.98 (0.98 to 0.99) | 1.4 (1.4 to 1.4) | 1.0 (1.0 to 1.0) |

**Control: straight to the fake provider.** These requests do not pass through the gateway, so a difference here comes from the machine or the moment, not from the gateway.

| Callers | Requests/s before | Requests/s after | p50 ms before | p50 ms after |
|---|---|---|---|---|
| 1 | 6,421 (6,415 to 6,459) | 5,765 (5,725 to 5,854) | 0.08 (0.08 to 0.08) | 0.09 (0.09 to 0.09) |
| 4 | 19,637 (19,540 to 19,756) | 17,669 (17,599 to 18,040) | 0.12 (0.11 to 0.12) | 0.13 (0.12 to 0.13) |
| 16 | 28,279 (28,261 to 28,603) | 24,626 (24,311 to 24,636) | 0.39 (0.39 to 0.39) | 0.45 (0.45 to 0.46) |
| 64 | 26,784 (25,531 to 27,029) | 22,704 (22,499 to 22,997) | 1.68 (1.65 to 1.76) | 1.96 (1.93 to 1.97) |

**Calls in flight.** The fake provider takes 2 seconds to answer and all callers wait at the same time. "Gateway memory" is what the kernel counted for the gateway's container in the middle of the measured time. The counts are shown for every run.

| Callers | Answered/s before | Answered/s after | p50 ms before | p50 ms after | Most calls at the provider at once before | Most calls at the provider at once after | Gateway memory, MiB before | Gateway memory, MiB after |
|---|---|---|---|---|---|---|---|---|
| 300 | 102 (102 to 102) | 102 (102 to 102) | 2,345 (2,325 to 2,347) | 2,413 (2,316 to 2,541) | 200, 200, 200 | 200, 200, 200 | not recorded | not recorded |
