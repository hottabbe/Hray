#!/usr/bin/env bash
# Every sample gets its own namespace. Set JOBS=1 for timing-sensitive runs.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
output="${1:?new output directory}"
profile="${2:?clean or lte}"
workload="${3:?workload}"
shift 3
mkdir -- "$output"
read -r -a lanes <<< "${LANES:-https12 https13 reality chimera-a1 chimera-a2}"
{
    for ((trial = 0; trial < ${ROUNDS:-20}; trial++)); do
        for lane in "${lanes[@]}"; do
            printf '%s\0%s\0' "$trial" "$lane"
        done
    done
} | xargs -0 -P "${JOBS:-1}" -n2 bash -c '
    set -eu
    runner=$1 output=$2 profile=$3 workload=$4 python=$5
    shift 5
    options=("${@:1:$#-2}")
    trial=${@: -2:1} lane=${@: -1}
    stem="$output/$trial-$lane"
    if PYTHONDONTWRITEBYTECODE=1 unshare -Urn "$python" "$runner" "${options[@]}" \
        --profile "$profile" --workload "$workload" --start-trial "$trial" --rounds 1 \
        --lanes "$lane" > "$stem.tmp" 2> "$stem.log"; then
        mv -- "$stem.tmp" "$stem.jsonl"
    else
        tail -n 16 "$stem.log" >&2
        exit 1
    fi
' _ "$here/run.py" "$output" "$profile" "$workload" "${PYTHON:-python3}" "$@"
