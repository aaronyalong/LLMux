Measured 2026-12-30 on AMD Ryzen 7 PRO 8840U w/ Radeon 780M Graphics, 16 logical CPUs, 30 GiB, with everything on that one machine. Commit 92a3e6d, sources unchanged since that commit. The gateway's container had 2 CPUs and 1 GB. 3 runs from an empty database; each number is from 60 seconds of load after 30 seconds of warm-up. A cell shows the median of the runs, with the lowest and highest run in brackets.

**Latency and throughput.** The fake provider answers at once. Each caller sends its next request as soon as the last one is answered.

| Callers | Path | Requests/s | p50 ms | p95 ms | p99 ms |
|---|---|---|---|---|---|
| 1 | straight to the fake provider | 7,141 (7,071 to 7,304) | 0.07 (0.07 to 0.07) | 0.12 (0.12 to 0.12) | 0.16 (0.16 to 0.17) |
| 1 | through the gateway | 411 (405 to 415) | 2.19 (2.15 to 2.23) | 3.34 (3.33 to 3.35) | 4.10 (4.05 to 4.37) |
| 4 | straight to the fake provider | 22,842 (22,555 to 23,475) | 0.10 (0.10 to 0.10) | 0.16 (0.15 to 0.16) | 0.22 (0.21 to 0.23) |
| 4 | through the gateway | 1,261 (1,254 to 1,264) | 2.27 (2.26 to 2.27) | 4.71 (4.71 to 4.75) | 22.79 (22.32 to 22.98) |
| 16 | straight to the fake provider | 33,629 (33,602 to 33,944) | 0.32 (0.32 to 0.33) | 0.96 (0.95 to 0.96) | 1.42 (1.41 to 1.44) |
| 16 | through the gateway | 1,135 (1,126 to 1,142) | 8.00 (7.98 to 8.01) | 48.07 (47.96 to 48.48) | 59.72 (58.87 to 60.19) |
| 64 | straight to the fake provider | 32,122 (31,517 to 32,609) | 1.40 (1.37 to 1.43) | 5.24 (5.17 to 5.34) | 7.99 (7.91 to 8.02) |
| 64 | through the gateway | 1,136 (1,128 to 1,139) | 59.71 (59.50 to 60.17) | 94.52 (94.37 to 95.44) | 110.44 (109.98 to 112.13) |

**What the gateway adds to one request**: the row "through the gateway" minus the row "straight to the fake provider", worked out for each run.

| Callers | p50 ms | p95 ms | p99 ms |
|---|---|---|---|
| 1 | 2.11 (2.08 to 2.16) | 3.23 (3.21 to 3.23) | 3.93 (3.89 to 4.21) |
| 16 | 7.68 (7.65 to 7.69) | 47.11 (47.01 to 47.52) | 58.29 (57.45 to 58.75) |

**Where throughput stops.** How much of their 2 CPUs each the gateway and the database used in the middle half of the measured time, from the kernel's accounting for their containers. "Paused" is the share of 100 ms periods in which a container was stopped because it had used up its 2 CPUs. Each step uses a new project, whose usage log starts empty and grows with every request; the two p50 columns split the measured time in half.

| Callers | Requests/s | Gateway CPUs | Gateway paused | Database CPUs | Database paused | p50 ms, first half | p50 ms, second half | Failed requests, per run |
|---|---|---|---|---|---|---|---|---|
| 1 | 411 (405 to 415) | 0.91 (0.86 to 0.93) | 0 (0 to 1) % | 0.21 (0.21 to 0.21) | 0 (0 to 0) % | 2.44 (2.38 to 2.45) | 2.01 (2.00 to 2.07) | 0, 0, 0 |
| 4 | 1,261 (1,254 to 1,264) | 1.97 (1.97 to 1.97) | 96 (95 to 96) % | 0.72 (0.72 to 0.73) | 0 (0 to 0) % | 2.27 (2.26 to 2.28) | 2.26 (2.25 to 2.28) | 0, 0, 0 |
| 16 | 1,135 (1,126 to 1,142) | 2.00 (2.00 to 2.00) | 100 (100 to 100) % | 1.02 (1.02 to 1.03) | 0 (0 to 0) % | 8.07 (8.06 to 8.17) | 7.90 (7.87 to 7.94) | 0, 0, 0 |
| 64 | 1,136 (1,128 to 1,139) | 2.00 (2.00 to 2.00) | 100 (100 to 100) % | 1.02 (1.01 to 1.02) | 0 (0 to 0) % | 59.12 (59.03 to 59.24) | 60.32 (59.97 to 61.12) | 0, 0, 0 |

**Calls in flight.** The fake provider takes 2 seconds to answer and all callers wait at the same time. "Paused" is as in the table above. "Gateway memory" is what the kernel counted for the gateway's container in the middle of the measured time. It includes memory the JVM took earlier in the run and has kept.

| Callers | Path | Requests/s | p50 ms | p95 ms | Most calls at the provider at once, per run | Gateway CPUs | Gateway paused | Gateway memory, MiB | Failed requests, per run |
|---|---|---|---|---|---|---|---|---|---|
| 300 | straight to the fake provider | 150 (150 to 150) | 2,000 (2,000 to 2,000) | 2,004 (2,004 to 2,004) | 300, 300, 300 | - | - | - | 0, 0, 0 |
| 300 | through the gateway | 150 (150 to 150) | 2,017 (2,016 to 2,025) | 2,131 (2,123 to 2,157) | 300, 300, 300 | 0.28 (0.28 to 0.28) | 0 (0 to 1) % | 579 (571 to 581) | 0, 0, 0 |
| 2,000 | straight to the fake provider | 1,000 (1,000 to 1,000) | 2,000 (2,000 to 2,000) | 2,014 (2,007 to 2,017) | 2,000, 2,000, 2,000 | - | - | - | 0, 2, 11 |
| 2,000 | through the gateway | 816 (812 to 820) | 2,446 (2,429 to 2,465) | 3,164 (3,065 to 3,315) | 2,000, 2,000, 2,000 | 1.62 (1.55 to 1.63) | 52 (49 to 53) % | 1,021 (1,018 to 1,021) | 0, 0, 0 |

The gateway's container may use 1,024 MiB. Times the kernel had killed the gateway for going over that by the end of each run: 0, 0, 0.

**Rate limiter.** A new project each time, with the default limits: a bucket of 10 requests, refilled at 30 a minute. These are counts, so every run is shown.

| Check | Expected | Counted, per run |
|---|---|---|
| 50 requests at the same moment: answered | 10 | 10, 10, 10 |
| refused with 429 | 40 | 40, 40, 40 |
| answered in any other way | 0 | 0, 0, 0 |
| requests that reached the provider | 10 | 10, 10, 10 |
| 5 requests a second for 60 s: sent | 300, give or take 1 | 300, 301, 301 |
| answered | 40, give or take 1 | 39, 40, 40 |
| refused with 429 | the rest | 261, 261, 261 |
| answered in any other way | 0 | 0, 0, 0 |
| 429 answers without a Retry-After header | 0 | 0, 0, 0 |
| requests k6 could not send on time | 0 | 0, 0, 0 |
| a second project sending every 3 s meanwhile: answered | all | 21, 20, 20 |
| that second project: refused | 0 | 0, 0, 0 |
| requests that reached the provider, both projects | the two "answered" rows added | 60, 60, 60 |

Time to answer a refused request (429): p50 2.76 (2.72 to 2.98) ms, p95 3.93 (3.85 to 3.97) ms.
