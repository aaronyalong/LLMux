Measured 2026-12-30 on AMD Ryzen 7 PRO 8840U w/ Radeon 780M Graphics, 16 logical CPUs, 30 GiB, with everything on that one machine. Commit 4689f84, sources unchanged since that commit. The gateway's container had 2 CPUs, 1 GB and no swap. 3 runs from an empty database; each number is from 60 seconds of load after 30 seconds of warm-up. A cell shows the median of the runs, with the lowest and highest run in brackets.

**Latency and throughput.** The fake provider answers at once. Each caller sends its next request as soon as the last one is answered.

| Callers | Path | Requests/s | p50 ms | p95 ms | p99 ms |
|---|---|---|---|---|---|
| 1 | straight to the fake provider | 5,904 (5,475 to 6,212) | 0.10 (0.08 to 0.11) | 0.18 (0.18 to 0.18) | 0.24 (0.23 to 0.24) |
| 1 | through the gateway | 301 (280 to 317) | 3.15 (2.87 to 3.31) | 4.57 (4.57 to 5.02) | 5.59 (5.51 to 5.84) |
| 4 | straight to the fake provider | 28,173 (20,497 to 31,028) | 0.08 (0.07 to 0.11) | 0.14 (0.13 to 0.19) | 0.19 (0.18 to 0.31) |
| 4 | through the gateway | 1,218 (1,181 to 1,665) | 2.34 (1.69 to 2.46) | 4.98 (3.53 to 5.34) | 21.25 (20.64 to 22.38) |
| 16 | straight to the fake provider | 36,478 (31,074 to 51,187) | 0.29 (0.21 to 0.35) | 0.89 (0.62 to 1.03) | 1.43 (0.95 to 1.54) |
| 16 | through the gateway | 1,155 (1,093 to 1,388) | 7.99 (6.87 to 8.41) | 46.67 (39.62 to 48.04) | 59.09 (52.87 to 61.82) |
| 64 | straight to the fake provider | 29,806 (27,945 to 47,763) | 1.48 (0.94 to 1.59) | 5.77 (3.49 to 6.09) | 8.72 (5.45 to 9.15) |
| 64 | through the gateway | 1,103 (1,094 to 1,397) | 60.18 (42.33 to 61.63) | 97.77 (81.92 to 97.98) | 119.75 (99.51 to 129.47) |

**What the gateway adds to one request**: the row "through the gateway" minus the row "straight to the fake provider", worked out for each run.

| Callers | p50 ms | p95 ms | p99 ms |
|---|---|---|---|
| 1 | 3.04 (2.78 to 3.21) | 4.40 (4.39 to 4.85) | 5.35 (5.28 to 5.61) |
| 16 | 7.69 (6.65 to 8.06) | 45.78 (39.00 to 47.00) | 57.67 (51.92 to 60.28) |

**Where throughput stops.** How much of their 2 CPUs each the gateway and the database used in the middle half of the measured time, from the kernel's accounting for their containers. "Paused" is the share of 100 ms periods in which a container was stopped because it had used up its 2 CPUs. Each step uses a new project, whose usage log starts empty and grows with every request; the two p50 columns split the measured time in half.

| Callers | Requests/s | Gateway CPUs | Gateway paused | Database CPUs | Database paused | p50 ms, first half | p50 ms, second half | Failed requests, per run |
|---|---|---|---|---|---|---|---|---|
| 1 | 301 (280 to 317) | 0.93 (0.93 to 0.95) | 0 (0 to 1) % | 0.20 (0.20 to 0.21) | 0 (0 to 0) % | 3.13 (3.09 to 3.74) | 2.97 (2.61 to 3.17) | 0, 0, 0 |
| 4 | 1,218 (1,181 to 1,665) | 2.00 (1.96 to 2.00) | 100 (95 to 100) % | 0.72 (0.71 to 0.73) | 0 (0 to 0) % | 2.41 (1.69 to 2.78) | 2.10 (1.69 to 2.27) | 0, 0, 0 |
| 16 | 1,155 (1,093 to 1,388) | 1.98 (1.97 to 2.00) | 96 (96 to 100) % | 1.00 (0.99 to 1.02) | 0 (0 to 0) % | 8.01 (6.86 to 8.80) | 7.97 (6.87 to 8.06) | 0, 0, 0 |
| 64 | 1,103 (1,094 to 1,397) | 2.00 (1.98 to 2.00) | 100 (96 to 100) % | 1.00 (0.99 to 1.01) | 0 (0 to 1) % | 59.32 (43.44 to 61.85) | 61.06 (41.17 to 61.46) | 0, 0, 0 |

**Calls in flight.** The fake provider takes 2 seconds to answer and all callers wait at the same time. "Paused" is as in the table above. "Gateway memory" is what the kernel counted for the gateway's container in the middle of the measured time. It includes memory the JVM took earlier in the run and has kept. In a row that says "callers wait when it is full" there are more callers than the gateway takes calls at once. A caller that is refused with `503` because the gateway is full waits as long as `Retry-After` says plus a random part of a second, then sends again. "Answered/s" and the two times count only the calls that were answered.

| Callers | Path | Answered/s | p50 ms | p95 ms | Refused with 503, per second | Most calls at the provider at once, per run | Gateway CPUs | Gateway paused | Gateway memory, MiB | Failed requests, per run |
|---|---|---|---|---|---|---|---|---|---|---|
| 300 | straight to the fake provider | 150 (150 to 150) | 2,000 (2,000 to 2,001) | 2,005 (2,005 to 2,006) | - | 300, 300, 300 | - | - | - | 0, 0, 0 |
| 300 | through the gateway | 150 (150 to 150) | 2,018 (2,015 to 2,020) | 2,170 (2,153 to 2,218) | - | 300, 300, 300 | 0.46 (0.41 to 0.47) | 4 (2 to 6) % | 571 (568 to 584) | 0, 0, 0 |
| 2,000 | straight to the fake provider | 1,000 (1,000 to 1,000) | 2,000 (2,000 to 2,000) | 2,021 (2,018 to 2,028) | - | 2,000, 2,001, 2,000 | - | - | - | 7, 3, 4 |
| 2,000 | through the gateway, callers wait when it is full | 249 (238 to 250) | 2,012 (2,007 to 2,052) | 2,351 (2,147 to 3,309) | 985 (861 to 988) | 500, 500, 500 | 1.21 (0.99 to 1.24) | 11 (4 to 20) % | 844 (829 to 947) | 0, 0, 0 |

The gateway's container may use 1,024 MiB of memory and no swap. What the kernel had counted for it by the end of each run, over all the steps:

| Reading | Per run |
|---|---|
| the most memory it had in use at any moment, MiB | 898, 848, 964 |
| times its memory reached the limit | 0, 0, 0 |
| the most swap it had in use at any moment, MiB | 0, 0, 0 |
| times the kernel killed the gateway for going over the limit | 0, 0, 0 |

**When the gateway is full.** The step with 2,000 callers through the gateway, which takes 500 calls at once. The counts are of the 60 measured seconds, except the provider's, which is of the whole step. These are counts, so every run is shown.

| Check | Expected | Counted, per run |
|---|---|---|
| calls answered | 15,000 at most: 500 every 2 seconds | 15,000, 14,918, 14,259 |
| calls refused with 503 and the code `at_capacity` | the rest | 59,105, 59,308, 51,647 |
| refusals without a Retry-After header | 0 | 0, 0, 0 |
| answered in any other way | 0 | 0, 0, 0 |
| most calls at the provider at once | 500 | 500, 500, 500 |

Time to answer a refused call (503): p50 0.92 (0.87 to 1.32) ms, p95 87.18 (38.74 to 567.63) ms.

**Rate limiter.** A new project each time, with the default limits: a bucket of 10 requests, refilled at 30 a minute. These are counts, so every run is shown.

| Check | Expected | Counted, per run |
|---|---|---|
| 50 requests at the same moment: answered | 10 | 10, 10, 10 |
| refused with 429 | 40 | 40, 40, 40 |
| answered in any other way | 0 | 0, 0, 0 |
| requests that reached the provider | 10 | 10, 10, 10 |
| 5 requests a second for 60 s: sent | 300, give or take 1 | 301, 300, 301 |
| answered | 40, give or take 1 | 40, 39, 40 |
| refused with 429 | the rest | 261, 261, 261 |
| answered in any other way | 0 | 0, 0, 0 |
| 429 answers without a Retry-After header | 0 | 0, 0, 0 |
| requests k6 could not send on time | 0 | 0, 0, 0 |
| a second project sending every 3 s meanwhile: answered | all | 21, 20, 21 |
| that second project: refused | 0 | 0, 0, 0 |
| requests that reached the provider, both projects | the two "answered" rows added | 61, 59, 61 |

Time to answer a refused request (429): p50 3.38 (3.07 to 3.86) ms, p95 4.59 (4.04 to 4.72) ms.
