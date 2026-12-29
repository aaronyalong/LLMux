Measured 2026-12-29 on AMD Ryzen 7 PRO 8840U w/ Radeon 780M Graphics, 16 logical CPUs, 30 GiB, with everything on that one machine. Commit c3b891e, sources unchanged since that commit. The gateway's container had 2 CPUs and 1 GB. 3 runs from an empty database; each number is from 60 seconds of load after 30 seconds of warm-up. A cell shows the median of the runs, with the lowest and highest run in brackets.

**Latency and throughput.** The fake provider answers at once. Each caller sends its next request as soon as the last one is answered.

| Callers | Path | Requests/s | p50 ms | p95 ms | p99 ms |
|---|---|---|---|---|---|
| 1 | straight to the fake provider | 6,421 (6,415 to 6,459) | 0.08 (0.08 to 0.08) | 0.14 (0.14 to 0.14) | 0.18 (0.18 to 0.18) |
| 1 | through the gateway | 202 (202 to 203) | 4.68 (4.67 to 4.68) | 6.02 (5.97 to 6.06) | 7.09 (6.93 to 7.24) |
| 4 | straight to the fake provider | 19,637 (19,540 to 19,756) | 0.12 (0.11 to 0.12) | 0.19 (0.18 to 0.19) | 0.27 (0.27 to 0.28) |
| 4 | through the gateway | 345 (341 to 346) | 8.24 (8.16 to 8.25) | 38.07 (38.06 to 38.22) | 46.25 (45.33 to 46.41) |
| 16 | straight to the fake provider | 28,279 (28,261 to 28,603) | 0.39 (0.39 to 0.39) | 1.13 (1.12 to 1.14) | 1.71 (1.69 to 1.72) |
| 16 | through the gateway | 312 (311 to 312) | 80.33 (80.11 to 80.87) | 94.24 (94.12 to 94.41) | 98.17 (97.74 to 98.19) |
| 64 | straight to the fake provider | 26,784 (25,531 to 27,029) | 1.68 (1.65 to 1.76) | 6.31 (6.28 to 6.63) | 9.31 (9.29 to 9.93) |
| 64 | through the gateway | 285 (283 to 289) | 204.06 (203.62 to 204.98) | 390.00 (387.66 to 392.16) | 483.96 (475.17 to 490.79) |

**What the gateway adds to one request**: the row "through the gateway" minus the row "straight to the fake provider", worked out for each run.

| Callers | p50 ms | p95 ms | p99 ms |
|---|---|---|---|
| 1 | 4.60 (4.59 to 4.60) | 5.88 (5.84 to 5.92) | 6.91 (6.75 to 7.06) |
| 16 | 79.95 (79.72 to 80.48) | 93.10 (92.98 to 93.29) | 96.47 (96.03 to 96.49) |

**Where throughput stops.** How much of their 2 CPUs each the gateway and the database used in the middle half of the measured time, from the kernel's accounting for their containers. "Paused" is the share of 100 ms periods in which a container was stopped because it had used up its 2 CPUs. Each step uses a new project, whose usage log starts empty and grows with every request; the two p50 columns split the measured time in half.

| Callers | Requests/s | Gateway CPUs | Gateway paused | Database CPUs | Database paused | p50 ms, first half | p50 ms, second half | Failed requests, per run |
|---|---|---|---|---|---|---|---|---|
| 1 | 202 (202 to 203) | 0.64 (0.63 to 0.64) | 0 (0 to 0) % | 0.46 (0.46 to 0.46) | 0 (0 to 0) % | 4.53 (4.48 to 4.54) | 4.84 (4.80 to 4.90) | 0, 0, 0 |
| 4 | 345 (341 to 346) | 0.66 (0.66 to 0.67) | 0 (0 to 0) % | 2.00 (2.00 to 2.00) | 100 (100 to 100) % | 7.39 (7.37 to 7.46) | 9.36 (9.21 to 9.37) | 0, 0, 0 |
| 16 | 312 (311 to 312) | 0.64 (0.63 to 0.64) | 0 (0 to 0) % | 2.00 (2.00 to 2.00) | 100 (100 to 100) % | 15.26 (14.89 to 15.28) | 87.07 (86.54 to 87.29) | 0, 0, 0 |
| 64 | 285 (283 to 289) | 0.61 (0.60 to 0.62) | 0 (0 to 0) % | 2.00 (2.00 to 2.00) | 100 (100 to 100) % | 197.66 (197.52 to 198.47) | 283.21 (279.92 to 285.00) | 0, 0, 0 |

**Calls in flight.** The fake provider takes 2 seconds to answer and 300 callers wait at the same time.

| Path | Requests/s | p50 ms | p95 ms | Most calls at the provider at once, per run | Failed requests, per run |
|---|---|---|---|---|---|
| straight to the fake provider | 150 (150 to 150) | 2,000 (2,000 to 2,000) | 2,003 (2,003 to 2,005) | 300, 300, 300 | 0, 0, 0 |
| through the gateway | 102 (102 to 102) | 2,345 (2,325 to 2,347) | 3,955 (3,955 to 4,000) | 200, 200, 200 | 0, 0, 0 |

**Rate limiter.** A new project each time, with the default limits: a bucket of 10 requests, refilled at 30 a minute. These are counts, so every run is shown.

| Check | Expected | Counted, per run |
|---|---|---|
| 50 requests at the same moment: answered | 10 | 10, 10, 10 |
| refused with 429 | 40 | 40, 40, 40 |
| answered in any other way | 0 | 0, 0, 0 |
| requests that reached the provider | 10 | 10, 10, 10 |
| 5 requests a second for 60 s: sent | 300, give or take 1 | 301, 300, 301 |
| answered | 40, give or take 1 | 40, 39, 39 |
| refused with 429 | the rest | 261, 261, 262 |
| answered in any other way | 0 | 0, 0, 0 |
| 429 answers without a Retry-After header | 0 | 0, 0, 0 |
| requests k6 could not send on time | 0 | 0, 0, 0 |
| a second project sending every 3 s meanwhile: answered | all | 20, 20, 20 |
| that second project: refused | 0 | 0, 0, 0 |
| requests that reached the provider, both projects | the two "answered" rows added | 60, 59, 59 |

Time to answer a refused request (429): p50 2.17 (2.00 to 2.37) ms, p95 3.40 (3.00 to 3.62) ms.
