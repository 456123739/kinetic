#!/usr/bin/env bash
set -euo pipefail

grep -q '\$1 == "State:"' scripts/sample-process-memory.sh
grep -q 'state == "Z"' scripts/sample-process-memory.sh

root=$(mktemp -d)
cleanup() {
    for pid in ${child_pid:-} ${nested_pid:-} ${overwrite_pid:-} ${race_pid:-} ${race_sampler:-}; do
        if [[ -n $pid ]] && kill -0 "$pid" 2>/dev/null; then
            kill "$pid" 2>/dev/null || true
        fi
        if [[ -n $pid ]]; then
            wait "$pid" 2>/dev/null || true
        fi
    done
    rm -rf "$root"
}
trap cleanup EXIT

sleep 2 &
child_pid=$!
output="$root/samples.csv"
output_existing="$root/existing.csv"
printf 'do not overwrite\n' > "$output_existing"

timeout 10s scripts/sample-process-memory.sh "$child_pid" "$output" 0.05 >/dev/null

awk -F, '
    NR == 1 {
        if ($0 != "timestamp,elapsed_seconds,pid,rss_kb,rss_peak_kb,private_kb,swap_kb") exit 1
        next
    }
    {
        if (NF != 7 || $3 != pid || $4 !~ /^[0-9]+$/ || $5 !~ /^[0-9]+$/ || $7 !~ /^[0-9]+$/) exit 1
        rows++
    }
    END { if (rows < 1) exit 1; print "validated samples=" rows }
' pid="$child_pid" "$output"

python3 scripts/compare-memory-samples.py "$output" "$output" >/dev/null

sleep 2 &
nested_pid=$!
nested_output="$root/new/nested/samples.csv"
timeout 10s scripts/sample-process-memory.sh "$nested_pid" "$nested_output" 0.05 >/dev/null
if [[ ! -s $nested_output ]]; then
    printf 'sampler did not create nested output\n' >&2
    exit 1
fi

output_na="$root/samples-na.csv"
awk -F, 'BEGIN { OFS="," } NR == 1 { print; next } NR == 2 { $6="NA" } { print }' \
    "$output" > "$output_na"
comparison=$(python3 scripts/compare-memory-samples.py "$output" "$output_na")
if [[ $comparison != *"private memory coverage differs"* ||
      $comparison != *"rss_or_working_set_mb"* ]]; then
    printf 'NA coverage comparison did not report expected warning and RSS: %s\n' \
        "$comparison" >&2
    exit 1
fi

sleep 2 &
overwrite_pid=$!
if output_text=$(timeout 10s scripts/sample-process-memory.sh "$overwrite_pid" "$output_existing" 0.05 2>&1); then
    echo "sampler overwrote an existing output" >&2
    exit 1
fi
if [[ $output_text != *"Refusing to overwrite existing file"* ]]; then
    printf 'unexpected overwrite diagnostic: %s\n' "$output_text" >&2
    exit 1
fi
if [[ $(<"$output_existing") != "do not overwrite" ]]; then
    printf 'existing output content changed\n' >&2
    exit 1
fi

sleep 2 &
race_pid=$!
race_output="$root/race.csv"
timeout 10s scripts/sample-process-memory.sh "$race_pid" "$race_output" 0.05 >/dev/null &
race_sampler=$!
for _ in {1..50}; do
    [[ -s $race_output ]] && break
    sleep 0.01
done
if [[ ! -s $race_output ]]; then
    printf 'race sampler did not create output\n' >&2
    exit 1
fi
if race_text=$(timeout 10s scripts/sample-process-memory.sh "$overwrite_pid" "$race_output" 0.05 2>&1); then
    echo "concurrent sampler overwrote an existing output" >&2
    kill "$race_sampler" 2>/dev/null || true
    wait "$race_sampler" 2>/dev/null || true
    exit 1
fi
if [[ $race_text != *"Refusing to overwrite existing file"* ]]; then
    printf 'unexpected concurrent overwrite diagnostic: %s\n' "$race_text" >&2
    kill "$race_sampler" 2>/dev/null || true
    wait "$race_sampler" 2>/dev/null || true
    exit 1
fi
kill "$race_sampler" 2>/dev/null || true
wait "$race_sampler" 2>/dev/null || true
if [[ $(grep -c '^timestamp,elapsed_seconds,pid,rss_kb,rss_peak_kb,private_kb,swap_kb$' "$race_output") -ne 1 ]]; then
    printf 'race output has an invalid header count\n' >&2
    exit 1
fi

printf 'Linux process memory sampler regression passed\n'
