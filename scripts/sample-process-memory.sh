#!/usr/bin/env bash
set -euo pipefail

usage() {
    printf 'Usage: %s <pid> <output.csv> [interval-seconds]\n' "$0" >&2
}

if [[ $# -lt 2 || $# -gt 3 ]]; then
    usage
    exit 2
fi

pid=$1
output=$2
interval=${3:-1}

if [[ ! $pid =~ ^[1-9][0-9]*$ ]]; then
    printf 'Invalid PID: %s\n' "$pid" >&2
    exit 2
fi
if [[ ! $interval =~ ^([0-9]+([.][0-9]+)?|[.][0-9]+)$ ]] ||
        ! awk "BEGIN { exit !($interval > 0) }"; then
    printf 'Invalid interval: %s\n' "$interval" >&2
    exit 2
fi
if [[ ! -r "/proc/$pid/status" ]]; then
    printf 'Cannot read /proc/%s/status; verify the process and permissions.\n' "$pid" >&2
    exit 1
fi
if [[ -e $output ]]; then
    printf 'Refusing to overwrite existing file: %s\n' "$output" >&2
    exit 1
fi

mkdir -p "$(dirname -- "$output")"
set -o noclobber
if ! : > "$output"; then
    printf 'Refusing to overwrite existing file: %s\n' "$output" >&2
    exit 1
fi
set +o noclobber
start_ns=$(date +%s%N)
printf 'timestamp,elapsed_seconds,pid,rss_kb,rss_peak_kb,private_kb,swap_kb\n' >> "$output"

while [[ -r "/proc/$pid/status" ]]; do
    now_ns=$(date +%s%N)
    elapsed=$(awk -v start="$start_ns" -v now="$now_ns" 'BEGIN { printf "%.3f", (now-start)/1000000000 }')
    timestamp=$(date '+%Y-%m-%dT%H:%M:%S%:z')
    status_values=$(awk '
        $1 == "State:" { state=$2 }
        $1 == "VmRSS:" { rss=$2 }
        $1 == "VmHWM:" { peak=$2 }
        $1 == "VmSwap:" { swap=$2 }
        END {
            if (state == "Z") exit 2
            if (rss == "" || peak == "" || swap == "") exit 1
            printf "%d %d %d\n", rss, peak, swap
        }
    ' "/proc/$pid/status" 2>/dev/null) || break
    read -r rss peak swap <<< "$status_values"
    if [[ ! $rss =~ ^[0-9]+$ || ! $peak =~ ^[0-9]+$ || ! $swap =~ ^[0-9]+$ ]]; then
        break
    fi
    private=NA
    if [[ -r "/proc/$pid/smaps_rollup" ]]; then
        private_value=$(awk '
            $1 == "Private_Clean:" || $1 == "Private_Dirty:" || $1 == "Private_Hugetlb:" { total += $2 }
            END { if (NR > 0) printf "%d", total; else exit 1 }
        ' "/proc/$pid/smaps_rollup" 2>/dev/null) || private_value=""
        if [[ $private_value =~ ^[0-9]+$ ]]; then
            private=$private_value
        fi
    fi
    printf '%s,%s,%s,%s,%s,%s,%s\n' "$timestamp" "$elapsed" "$pid" "$rss" "$peak" "$private" "$swap" >> "$output"
    sleep "$interval"
done

printf 'Process %s exited; samples saved to %s\n' "$pid" "$output"
