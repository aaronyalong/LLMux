#!/usr/bin/env bash
# Runs the whole load test and writes the results.
#
#   ./run.sh           three full runs, about 70 minutes; results in results/<date>-<commit>/,
#                      and the table in ../README.md is rewritten from them
#   ./run.sh --quick   one short run to check that everything works; results in .out/quick/,
#                      which git ignores. Its numbers mean nothing.
#
# Needs Docker with the compose plugin, and python3 for the report. Nothing here can
# reach a real provider: see compose.yaml.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")"

RUNS=3          # each run starts from an empty database and an empty Redis
WARMUP_S=30     # load that is thrown away before each measurement
MEASURE_S=60    # load that is measured
LIMITER_S=60    # how long the steady rate-limit scenario sends
QUICK=0
case "${1:-}" in
	"") ;;
	--quick) QUICK=1; RUNS=1; WARMUP_S=3; MEASURE_S=6; LIMITER_S=20 ;;
	*) sed -n '2,10p' "$0"; exit 2 ;;
esac

command -v docker >/dev/null || { echo "docker is not installed" >&2; exit 1; }
command -v python3 >/dev/null || { echo "python3 is not installed" >&2; exit 1; }

commit=$(git rev-parse --short HEAD)
if [ "$QUICK" = 1 ]; then
	out=.out/quick
	rm -rf "$out"
else
	out=results/$(date -u +%Y-%m-%d)-$commit
	if [ -e "$out" ]; then
		echo "$out already exists. Move it away or delete it first; results are never overwritten." >&2
		exit 1
	fi
fi
logs=.out/logs
mkdir -p "$out" "$logs"

# Throwaway secrets for a stack that lives as long as this script. Never printed.
random_hex() { head -c 24 /dev/urandom | od -An -tx1 | tr -d ' \n'; }
LOADTEST_DB_PASSWORD=$(random_hex)
LOADTEST_ADMIN_TOKEN=$(random_hex)
LOADTEST_UID=$(id -u)
LOADTEST_GID=$(id -g)
LOADTEST_OUT=$PWD/$out
export LOADTEST_DB_PASSWORD LOADTEST_ADMIN_TOKEN LOADTEST_UID LOADTEST_GID LOADTEST_OUT

stop_stack() { docker compose --profile k6 down --volumes --remove-orphans >>"$logs/compose.log" 2>&1 || true; }
trap stop_stack EXIT

# What a container has used of its CPU limit so far, from the kernel's accounting for it:
# CPU time in microseconds, 100 ms periods, periods in which it was paused because it had
# used up its share, and the time of this reading.
cpu_stat() {
	docker compose exec -T "$1" sh -c \
		'awk "/^usage_usec|^nr_periods|^nr_throttled/ { printf \"%s \", \$2 }" /sys/fs/cgroup/cpu.stat; date +%s.%N'
}

# The gateway's memory as the kernel counts it for the container: bytes in use now, the
# limit, and how often the kernel has killed a process in it for going over the limit.
gateway_memory() {
	docker compose exec -T gateway sh -c \
		'cat /sys/fs/cgroup/memory.current /sys/fs/cgroup/memory.max; awk "/^oom_kill / { print \$2 }" /sys/fs/cgroup/memory.events' \
		| tr '\n' ' '
}

# Records what the gateway and the database use of their CPU limits in the middle half of
# the measured time of a step that is starting now, and the gateway's memory at the end of
# that half. Argument: the name of the result file.
# The 7 seconds are 2 for k6 to start and the 5 between warm-up and measurement.
cpu_in_the_middle() {
	sleep "$((7 + WARMUP_S + MEASURE_S / 4))"
	local gateway_before database_before gateway_after database_after memory
	gateway_before=$(cpu_stat gateway); database_before=$(cpu_stat postgres)
	sleep "$((MEASURE_S / 2))"
	gateway_after=$(cpu_stat gateway); database_after=$(cpu_stat postgres)
	memory=$(gateway_memory)
	python3 - "$gateway_before" "$gateway_after" "$database_before" "$database_after" "$memory" >"$LOADTEST_OUT/$1.cpu.json" <<-'PY'
		import json, sys

		def used(before, after):
		    before, after = ([float(n) for n in text.split()] for text in (before, after))
		    return {
		        "seconds": round(after[3] - before[3], 2),
		        "cpuSeconds": round((after[0] - before[0]) / 1e6, 2),
		        "periods": int(after[1] - before[1]),
		        "pausedPeriods": int(after[2] - before[2]),
		    }

		in_use, limit, kills = (int(n) for n in sys.argv[5].split())
		print(json.dumps({
		    "gateway": used(*sys.argv[1:3]),
		    "database": used(*sys.argv[3:5]),
		    "gatewayMemory": {"bytes": in_use, "limitBytes": limit, "killedForMemory": kills},
		}))
	PY
}

# Runs one k6 script in the load test's network. Arguments: the script, the name of the
# result file, then NAME=value settings for the script.
k6_step() {
	local script=$1 name=$2; shift 2
	local settings=(-e "NAME=$name")
	local setting
	for setting in "$@"; do settings+=(-e "$setting"); done
	if ! docker compose run --rm "${settings[@]}" k6 run --quiet "/scripts/$script" >"$logs/$name.log" 2>&1; then
		echo "    $name FAILED; see loadtest/$logs/$name.log" >&2
		exit 1
	fi
	echo "    $name"
}

steady() { # name, target, callers, fake delay in ms
	cpu_in_the_middle "$1" &
	local sampler=$!
	k6_step steady.js "$1" "TARGET=$2" "VUS=$3" "DELAY_MS=$4" "WARMUP_S=$WARMUP_S" "MEASURE_S=$MEASURE_S"
	wait "$sampler" || { echo "    could not read the CPU use during $1" >&2; exit 1; }
}

image_id() { docker image inspect --format '{{.Id}}' "$1" 2>/dev/null | cut -c8-19; }

for run in $(seq 1 "$RUNS"); do
	echo "Run $run of $RUNS"
	LOADTEST_OUT=$PWD/$out/run-$run
	mkdir -p "$LOADTEST_OUT"

	# An empty database and Redis, and a gateway built from the files as they are now.
	stop_stack
	docker compose up --detach --build --wait >>"$logs/compose.log" 2>&1 \
		|| { echo "the stack did not start; see loadtest/$logs/compose.log" >&2; exit 1; }

	# The network has no way out. Check it, with an address that is safe to try.
	if docker compose exec -T gateway curl --silent --max-time 5 --output /dev/null http://example.com; then
		echo "The gateway's container can reach the internet. Stopping: this test must not be able to." >&2
		exit 1
	fi

	# Latency and throughput: the fake provider answers at once.
	for callers in 1 4 16 64; do steady "direct-c$callers" direct "$callers" 0; done
	for callers in 1 4 16 64; do steady "gateway-c$callers" gateway "$callers" 0; done
	# Calls in flight: the fake provider takes 2 seconds, 300 callers wait at the same time.
	steady inflight-direct direct 300 2000
	steady inflight-gateway gateway 300 2000
	# The rate limiter.
	k6_step limiter-burst.js limiter-burst REQUESTS=50
	k6_step limiter-steady.js limiter-steady "DURATION_S=$LIMITER_S" RATE=5
	# Calls in flight again, with 2,000 callers. Last, so that the steps above run under
	# the same conditions as in the results from before this step existed.
	steady inflight-direct-c2000 direct 2000 2000
	steady inflight-gateway-c2000 gateway 2000 2000

	if [ "$run" = 1 ]; then
		{
			echo "date (UTC): $(date -u +%Y-%m-%dT%H:%MZ)"
			if [ -z "$(git status --porcelain -- ../src ../pom.xml ../Dockerfile)" ]; then
				echo "gateway: commit $commit, sources unchanged since that commit"
			else
				echo "gateway: commit $commit WITH UNCOMMITTED CHANGES to src, pom.xml or Dockerfile"
			fi
			echo "runs: $RUNS, each with ${WARMUP_S} s warm-up and ${MEASURE_S} s measured per step"
			echo "cpu: $(awk -F': ' '/^model name/ { print $2; exit }' /proc/cpuinfo), $(nproc) logical CPUs"
			echo "memory: $(awk '/^MemTotal/ { printf "%.0f GiB", $2 / 1048576 }' /proc/meminfo)"
			echo "kernel: $(uname -sr)"
			echo "docker: $(docker version --format '{{.Server.Version}}'), compose $(docker compose version --short)"
			echo "gateway jvm: $(docker compose exec -T gateway java -version 2>&1 | grep -m1 'Runtime Environment')"
			echo "limits: gateway 2 CPUs and 1 GB; postgres 2 CPUs; redis 1 CPU; fake provider 4 CPUs; k6 4 CPUs"
			for image in postgres:18 redis:8 grafana/k6:2.4.0 eclipse-temurin:21-jdk eclipse-temurin:21-jre; do
				echo "image: $image $(image_id "$image")"
			done
		} >"$out/environment.txt"
	fi
	stop_stack
done

if [ "$QUICK" = 1 ]; then
	python3 report.py "$out"
	echo "Quick check finished. Its numbers mean nothing; see loadtest/$out/summary.md for the shape."
else
	python3 report.py "$out" --readme ../README.md
	echo "Finished. Results are in loadtest/$out and the table in README.md is rewritten."
fi
