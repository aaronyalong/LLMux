Measured 2026-12-30 on AMD Ryzen 7 PRO 8840U w/ Radeon 780M Graphics, 16 logical CPUs, 30 GiB, with everything on that one machine. Commit 9fb5545, sources unchanged since that commit. The gateway's container had 2 CPUs and 1 GB. 3 runs from an empty database; each number is from 60 seconds of load after 30 seconds of warm-up. A cell shows the median of the runs, with the lowest and highest run in brackets.

**Latency and throughput.** The fake provider answers at once. Each caller sends its next request as soon as the last one is answered.

| Callers | Path | Requests/s | p50 ms | p95 ms | p99 ms |
|---|---|---|---|---|---|
| 1 | straight to the fake provider | 5,765 (5,725 to 5,854) | 0.09 (0.09 to 0.09) | 0.15 (0.15 to 0.16) | 0.20 (0.20 to 0.20) |
| 1 | through the gateway | 283 (280 to 288) | 3.24 (3.19 to 3.29) | 4.78 (4.69 to 4.81) | 5.60 (5.47 to 5.66) |
| 4 | straight to the fake provider | 17,669 (17,599 to 18,040) | 0.13 (0.12 to 0.13) | 0.21 (0.20 to 0.21) | 0.31 (0.30 to 0.31) |
| 4 | through the gateway | 1,016 (999 to 1,035) | 3.03 (2.99 to 3.06) | 6.15 (6.09 to 6.21) | 19.49 (17.30 to 19.89) |
| 16 | straight to the fake provider | 24,626 (24,311 to 24,636) | 0.45 (0.45 to 0.46) | 1.32 (1.32 to 1.33) | 2.02 (2.01 to 2.04) |
| 16 | through the gateway | 887 (877 to 901) | 8.28 (8.21 to 8.36) | 63.21 (62.66 to 63.74) | 74.10 (73.45 to 74.76) |
| 64 | straight to the fake provider | 22,704 (22,499 to 22,997) | 1.96 (1.93 to 1.97) | 7.50 (7.43 to 7.62) | 11.16 (11.10 to 11.40) |
| 64 | through the gateway | 850 (845 to 875) | 83.20 (81.77 to 83.62) | 110.84 (108.10 to 111.65) | 166.60 (161.23 to 167.90) |

**What the gateway adds to one request**: the row "through the gateway" minus the row "straight to the fake provider", worked out for each run.

| Callers | p50 ms | p95 ms | p99 ms |
|---|---|---|---|
| 1 | 3.15 (3.10 to 3.20) | 4.63 (4.54 to 4.65) | 5.40 (5.27 to 5.46) |
| 16 | 7.82 (7.76 to 7.91) | 61.88 (61.34 to 62.42) | 72.08 (71.42 to 72.75) |

**Where throughput stops.** How much of their 2 CPUs each the gateway and the database used in the middle half of the measured time, from the kernel's accounting for their containers. "Paused" is the share of 100 ms periods in which a container was stopped because it had used up its 2 CPUs. Each step uses a new project, whose usage log starts empty and grows with every request; the two p50 columns split the measured time in half.

| Callers | Requests/s | Gateway CPUs | Gateway paused | Database CPUs | Database paused | p50 ms, first half | p50 ms, second half | Failed requests, per run |
|---|---|---|---|---|---|---|---|---|
| 1 | 283 (280 to 288) | 0.90 (0.88 to 0.92) | 0 (0 to 0) % | 0.21 (0.21 to 0.21) | 0 (0 to 0) % | 3.64 (3.54 to 3.68) | 2.95 (2.92 to 3.02) | 0, 0, 0 |
| 4 | 1,016 (999 to 1,035) | 2.00 (2.00 to 2.00) | 100 (100 to 100) % | 0.80 (0.80 to 0.80) | 0 (0 to 0) % | 3.04 (3.01 to 3.07) | 3.02 (2.97 to 3.04) | 0, 0, 0 |
| 16 | 887 (877 to 901) | 2.00 (2.00 to 2.00) | 100 (100 to 100) % | 1.03 (1.03 to 1.03) | 0 (0 to 0) % | 8.22 (8.19 to 8.42) | 8.29 (8.22 to 8.33) | 0, 0, 0 |
| 64 | 850 (845 to 875) | 2.00 (2.00 to 2.00) | 100 (99 to 100) % | 0.98 (0.98 to 0.99) | 0 (0 to 0) % | 83.47 (81.77 to 83.68) | 82.92 (81.77 to 83.53) | 0, 0, 0 |

**Calls in flight.** The fake provider takes 2 seconds to answer and 300 callers wait at the same time.

| Path | Requests/s | p50 ms | p95 ms | Most calls at the provider at once, per run | Failed requests, per run |
|---|---|---|---|---|---|
| straight to the fake provider | 150 (150 to 150) | 2,000 (2,000 to 2,000) | 2,003 (2,003 to 2,004) | 300, 300, 300 | 0, 0, 0 |
| through the gateway | 102 (102 to 102) | 2,413 (2,316 to 2,541) | 3,968 (3,962 to 3,999) | 200, 200, 200 | 0, 0, 0 |

**Rate limiter.** A new project each time, with the default limits: a bucket of 10 requests, refilled at 30 a minute. These are counts, so every run is shown.

| Check | Expected | Counted, per run |
|---|---|---|
| 50 requests at the same moment: answered | 10 | 10, 10, 10 |
| refused with 429 | 40 | 40, 40, 40 |
| answered in any other way | 0 | 0, 0, 0 |
| requests that reached the provider | 10 | 10, 10, 10 |
| 5 requests a second for 60 s: sent | 300, give or take 1 | 301, 301, 300 |
| answered | 40, give or take 1 | 40, 40, 39 |
| refused with 429 | the rest | 261, 261, 261 |
| answered in any other way | 0 | 0, 0, 0 |
| 429 answers without a Retry-After header | 0 | 0, 0, 0 |
| requests k6 could not send on time | 0 | 0, 0, 0 |
| a second project sending every 3 s meanwhile: answered | all | 21, 21, 20 |
| that second project: refused | 0 | 0, 0, 0 |
| requests that reached the provider, both projects | the two "answered" rows added | 61, 61, 59 |

Time to answer a refused request (429): p50 2.13 (2.09 to 2.38) ms, p95 2.67 (2.66 to 3.72) ms.
