**Before**: `loadtest/results/2026-12-30-9fb5545/` (commit 9fb5545, sources unchanged since that commit, measured 2026-12-30, 3 runs). **After**: `loadtest/results/2026-12-30-92a3e6d/` (commit 92a3e6d, sources unchanged since that commit, measured 2026-12-30, 3 runs). Both were measured on the same machine with the same kernel, Docker, Java, container limits and images. A cell shows the median of the runs, with the lowest and highest run in brackets.

**Through the gateway.** The fake provider answers at once.

| Callers | Requests/s before | Requests/s after | p50 ms before | p50 ms after | p99 ms before | p99 ms after |
|---|---|---|---|---|---|---|
| 1 | 283 (280 to 288) | 411 (405 to 415) | 3.24 (3.19 to 3.29) | 2.19 (2.15 to 2.23) | 5.60 (5.47 to 5.66) | 4.10 (4.05 to 4.37) |
| 4 | 1,016 (999 to 1,035) | 1,261 (1,254 to 1,264) | 3.03 (2.99 to 3.06) | 2.27 (2.26 to 2.27) | 19.49 (17.30 to 19.89) | 22.79 (22.32 to 22.98) |
| 16 | 887 (877 to 901) | 1,135 (1,126 to 1,142) | 8.28 (8.21 to 8.36) | 8.00 (7.98 to 8.01) | 74.10 (73.45 to 74.76) | 59.72 (58.87 to 60.19) |
| 64 | 850 (845 to 875) | 1,136 (1,128 to 1,139) | 83.20 (81.77 to 83.62) | 59.71 (59.50 to 60.17) | 166.60 (161.23 to 167.90) | 110.44 (109.98 to 112.13) |

**The same steps from the containers' side.** CPUs used of the 2 each container has, in the middle half of the measured time. The last two columns are the p50 of the second half of the measured time divided by the p50 of the first half: 1.0 means that requests did not get slower while the project's usage log grew.

| Callers | Gateway CPUs before | Gateway CPUs after | Database CPUs before | Database CPUs after | Second half / first half before | Second half / first half after |
|---|---|---|---|---|---|---|
| 1 | 0.90 (0.88 to 0.92) | 0.91 (0.86 to 0.93) | 0.21 (0.21 to 0.21) | 0.21 (0.21 to 0.21) | 0.8 (0.8 to 0.8) | 0.8 (0.8 to 0.8) |
| 4 | 2.00 (2.00 to 2.00) | 1.97 (1.97 to 1.97) | 0.80 (0.80 to 0.80) | 0.72 (0.72 to 0.73) | 1.0 (1.0 to 1.0) | 1.0 (1.0 to 1.0) |
| 16 | 2.00 (2.00 to 2.00) | 2.00 (2.00 to 2.00) | 1.03 (1.03 to 1.03) | 1.02 (1.02 to 1.03) | 1.0 (1.0 to 1.0) | 1.0 (1.0 to 1.0) |
| 64 | 2.00 (2.00 to 2.00) | 2.00 (2.00 to 2.00) | 0.98 (0.98 to 0.99) | 1.02 (1.01 to 1.02) | 1.0 (1.0 to 1.0) | 1.0 (1.0 to 1.0) |

**Control: straight to the fake provider.** These requests do not pass through the gateway, so a difference here comes from the machine or the moment, not from the gateway.

| Callers | Requests/s before | Requests/s after | p50 ms before | p50 ms after |
|---|---|---|---|---|
| 1 | 5,765 (5,725 to 5,854) | 7,141 (7,071 to 7,304) | 0.09 (0.09 to 0.09) | 0.07 (0.07 to 0.07) |
| 4 | 17,669 (17,599 to 18,040) | 22,842 (22,555 to 23,475) | 0.13 (0.12 to 0.13) | 0.10 (0.10 to 0.10) |
| 16 | 24,626 (24,311 to 24,636) | 33,629 (33,602 to 33,944) | 0.45 (0.45 to 0.46) | 0.32 (0.32 to 0.33) |
| 64 | 22,704 (22,499 to 22,997) | 32,122 (31,517 to 32,609) | 1.96 (1.93 to 1.97) | 1.40 (1.37 to 1.43) |

**Calls in flight.** The fake provider takes 2 seconds to answer and all callers wait at the same time. "Gateway memory" is what the kernel counted for the gateway's container in the middle of the measured time. The counts are shown for every run.

| Callers | Answered/s before | Answered/s after | p50 ms before | p50 ms after | Most calls at the provider at once before | Most calls at the provider at once after | Gateway memory, MiB before | Gateway memory, MiB after |
|---|---|---|---|---|---|---|---|---|
| 300 | 102 (102 to 102) | 150 (150 to 150) | 2,413 (2,316 to 2,541) | 2,017 (2,016 to 2,025) | 200, 200, 200 | 300, 300, 300 | not recorded | 579 (571 to 581) |
| 2,000 | not measured | 816 (812 to 820) | not measured | 2,446 (2,429 to 2,465) | not measured | 2,000, 2,000, 2,000 | not measured | 1,021 (1,018 to 1,021) |
