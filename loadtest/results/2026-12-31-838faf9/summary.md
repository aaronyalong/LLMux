Measured 2026-12-31 on AMD Ryzen 7 PRO 8840U w/ Radeon 780M Graphics, 16 logical CPUs, 30 GiB, with everything on that one machine. Commit 838faf9, sources unchanged since that commit. The gateway's container had 2 CPUs, 1 GB and no swap. 3 runs from an empty database; each number is from 60 seconds of load after 30 seconds of warm-up. A cell shows the median of the runs, with the lowest and highest run in brackets.

**Latency and throughput.** The fake provider answers at once. Each caller sends its next request as soon as the last one is answered.

| Callers | Path | Requests/s | p50 ms | p95 ms | p99 ms |
|---|---|---|---|---|---|
| 1 | straight to the fake provider | 5,614 (3,193 to 5,819) | 0.10 (0.10 to 0.11) | 0.18 (0.17 to 0.92) | 0.23 (0.23 to 1.91) |
| 1 | through the gateway | 315 (187 to 327) | 2.99 (2.91 to 4.71) | 4.50 (4.20 to 8.48) | 6.17 (6.07 to 10.64) |
| 4 | straight to the fake provider | 32,666 (17,598 to 32,837) | 0.07 (0.07 to 0.11) | 0.12 (0.12 to 0.31) | 0.17 (0.17 to 0.76) |
| 4 | through the gateway | 1,239 (942 to 1,418) | 1.93 (1.69 to 2.80) | 4.28 (4.20 to 5.89) | 22.81 (18.40 to 29.73) |
| 16 | straight to the fake provider | 44,819 (40,636 to 51,038) | 0.21 (0.21 to 0.25) | 0.63 (0.62 to 0.81) | 0.99 (0.94 to 1.91) |
| 16 | through the gateway | 1,236 (887 to 1,472) | 7.48 (6.59 to 9.65) | 48.77 (37.05 to 57.57) | 61.21 (51.67 to 69.67) |
| 64 | straight to the fake provider | 46,777 (40,380 to 47,587) | 0.97 (0.94 to 1.07) | 3.53 (3.52 to 4.34) | 5.57 (5.48 to 7.20) |
| 64 | through the gateway | 1,335 (1,261 to 1,474) | 43.54 (39.03 to 46.56) | 87.96 (78.67 to 96.43) | 110.04 (100.52 to 122.27) |

**What the gateway adds to one request**: the row "through the gateway" minus the row "straight to the fake provider", worked out for each run.

| Callers | p50 ms | p95 ms | p99 ms |
|---|---|---|---|
| 1 | 2.89 (2.80 to 4.61) | 4.32 (3.28 to 8.31) | 5.94 (4.16 to 10.41) |
| 16 | 7.27 (6.34 to 9.44) | 48.15 (36.23 to 56.95) | 60.28 (49.76 to 68.68) |

**Where throughput stops.** How much of their 2 CPUs each the gateway and the database used in the middle half of the measured time, from the kernel's accounting for their containers. "Paused" is the share of 100 ms periods in which a container was stopped because it had used up its 2 CPUs. Each step uses a new project, whose usage log starts empty and grows with every request; the two p50 columns split the measured time in half.

| Callers | Requests/s | Gateway CPUs | Gateway paused | Database CPUs | Database paused | p50 ms, first half | p50 ms, second half | Failed requests, per run |
|---|---|---|---|---|---|---|---|---|
| 1 | 315 (187 to 327) | 0.97 (0.94 to 1.28) | 1 (0 to 3) % | 0.21 (0.21 to 0.22) | 0 (0 to 0) % | 2.99 (2.79 to 5.66) | 3.08 (2.87 to 4.09) | 0, 0, 0 |
| 4 | 1,239 (942 to 1,418) | 1.96 (1.92 to 2.00) | 95 (89 to 100) % | 0.71 (0.69 to 0.72) | 0 (0 to 0) % | 1.94 (1.91 to 2.83) | 1.95 (1.68 to 2.77) | 0, 0, 0 |
| 16 | 1,236 (887 to 1,472) | 2.00 (2.00 to 2.00) | 100 (100 to 100) % | 1.01 (1.00 to 1.02) | 0 (0 to 0) % | 7.44 (6.74 to 9.68) | 7.52 (6.45 to 9.61) | 0, 0, 0 |
| 64 | 1,335 (1,261 to 1,474) | 1.98 (1.98 to 2.00) | 96 (96 to 100) % | 0.98 (0.90 to 0.99) | 0 (0 to 0) % | 44.19 (38.23 to 46.64) | 40.87 (39.96 to 49.61) | 0, 0, 0 |

**Calls in flight.** The fake provider takes 2 seconds to answer and all callers wait at the same time. "Paused" is as in the table above. "Gateway memory" is what the kernel counted for the gateway's container in the middle of the measured time. It includes memory the JVM took earlier in the run and has kept. In a row that says "callers wait when it is full" there are more callers than the gateway takes calls at once. A caller that is refused with `503` because the gateway is full waits as long as `Retry-After` says plus a random part of a second, then sends again. "Answered/s" and the two times count only the calls that were answered.

| Callers | Path | Answered/s | p50 ms | p95 ms | Refused with 503, per second | Most calls at the provider at once, per run | Gateway CPUs | Gateway paused | Gateway memory, MiB | Failed requests, per run |
|---|---|---|---|---|---|---|---|---|---|---|
| 300 | straight to the fake provider | 150 (150 to 150) | 2,000 (2,000 to 2,000) | 2,005 (2,004 to 2,006) | - | 300, 300, 300 | - | - | - | 0, 0, 0 |
| 300 | through the gateway | 150 (150 to 150) | 2,018 (2,015 to 2,032) | 2,183 (2,122 to 2,190) | - | 300, 300, 300 | 0.42 (0.26 to 0.46) | 2 (0 to 3) % | 567 (565 to 580) | 0, 0, 0 |
| 2,000 | straight to the fake provider | 1,000 (1,000 to 1,000) | 2,000 (2,000 to 2,000) | 2,024 (2,008 to 2,026) | - | 2,000, 2,000, 2,000 | - | - | - | 6, 0, 0 |
| 2,000 | through the gateway, callers wait when it is full | 250 (245 to 250) | 2,017 (2,010 to 2,023) | 2,272 (2,128 to 2,338) | 984 (983 to 999) | 500, 500, 500 | 0.92 (0.82 to 0.97) | 4 (3 to 10) % | 839 (839 to 843) | 0, 0, 0 |

The gateway's container may use 1,024 MiB of memory and no swap. What the kernel had counted for it by the end of each run, over all the steps:

| Reading | Per run |
|---|---|
| the most memory it had in use at any moment, MiB | 840, 844, 840 |
| times its memory reached the limit | 0, 0, 0 |
| the most swap it had in use at any moment, MiB | 0, 0, 0 |
| times the kernel killed the gateway for going over the limit | 0, 0, 0 |

**When the gateway is full.** The step with 2,000 callers through the gateway, which takes 500 calls at once. The counts are of the 60 measured seconds, except the provider's, which is of the whole step. These are counts, so every run is shown.

| Check | Expected | Counted, per run |
|---|---|---|
| calls answered | 15,000 at most: 500 every 2 seconds | 14,981, 14,684, 15,000 |
| calls refused with 503 and the code `at_capacity` | the rest | 59,050, 58,994, 59,939 |
| refusals without a Retry-After header | 0 | 0, 0, 0 |
| answered in any other way | 0 | 0, 0, 0 |
| most calls at the provider at once | 500 | 500, 500, 500 |

Time to answer a refused call (503): p50 0.86 (0.58 to 0.90) ms, p95 44.98 (22.94 to 85.91) ms.

**Rate limiter.** A new project each time, with the default limits: a bucket of 10 requests, refilled at 30 a minute. These are counts, so every run is shown.

| Check | Expected | Counted, per run |
|---|---|---|
| 50 requests at the same moment: answered | 10 | 10, 10, 10 |
| refused with 429 | 40 | 40, 40, 40 |
| answered in any other way | 0 | 0, 0, 0 |
| requests that reached the provider | 10 | 10, 10, 10 |
| 5 requests a second for 60 s: sent | 300, give or take 1 | 301, 301, 301 |
| answered | 40, give or take 1 | 40, 40, 40 |
| refused with 429 | the rest | 261, 261, 261 |
| answered in any other way | 0 | 0, 0, 0 |
| 429 answers without a Retry-After header | 0 | 0, 0, 0 |
| requests k6 could not send on time | 0 | 0, 0, 0 |
| a second project sending every 3 s meanwhile: answered | all | 20, 21, 20 |
| that second project: refused | 0 | 0, 0, 0 |
| requests that reached the provider, both projects | the two "answered" rows added | 60, 61, 60 |

Time to answer a refused request (429): p50 3.79 (2.71 to 3.83) ms, p95 4.44 (3.47 to 4.63) ms.
