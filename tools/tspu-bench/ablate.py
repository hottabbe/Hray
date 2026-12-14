#!/usr/bin/env python3
"""Re-evaluate saved session metadata; never run the network fixture."""

import argparse
from collections import Counter, defaultdict
import json

import numpy as np

from analyze import describe, entropy, evaluate


WORKLOADS = ("W1", "W2-2m", "W3", "W4")
PAIRS = (("https12", "chimera-a1"), ("https13", "reality"), ("https12-same", "chimera-a1"))
LANES = {lane for pair in PAIRS for lane in pair}
BUCKETS = ((0, 127), (128, 4095), (4096, 16000), (16001, 16384), (16385, 65535))


def vectors(samples, subset):
    rows = []
    for session, flows in samples:
        features, _ = describe(flows, skip_records=5 if subset == "C" else 0)
        if subset == "B":
            features = {key: value for key, value in features.items()
                        if "iat" not in key and key != "flow.duration.ms"}
        if subset == "C":
            # A packet can contain both a discarded and a retained TLS record.
            # Drop packet/flow-derived features rather than count that startup again.
            features = {key: value for key, value in features.items()
                        if ".tls." in key or key.startswith("start.len.")}
        rows.append((session, features))
    return rows


def rankings(reference, candidate, limit):
    result = evaluate(reference, candidate, full_rankings=True)
    if result["roc_auc"] is None:
        raise ValueError(result["reason"])
    scalar = dict(result["all_scalar_auc"])
    # In a permutation tie, prefer held-out univariate AUC over lexical order.
    ordered = sorted(result["all_importances"],
                     key=lambda item: (-item[1], -scalar[item[0]], item[0]))[:limit]
    ranked = [
        {"feature": feature, "importance": score, "scalar_auc": scalar[feature],
         "median_https": float(np.median([row[1][feature] for row in reference])),
         "median_candidate": float(np.median([row[1][feature] for row in candidate]))}
        for feature, score in ordered
    ]
    return {"roc_auc": result["roc_auc"], "tpr_at_fpr_0.01": result["tpr_at_fpr_0.01"], "ranked": ranked}


def downlink(samples):
    sessions = [
        [length for flow in flows for _, direction, _, length in flow["records"] if direction == "down"]
        for _, flows in samples
    ]
    pooled = [length for lengths in sessions for length in lengths]
    sizes = Counter(pooled)
    return {
        "records": len(pooled),
        "records_per_session_median": float(np.median(list(map(len, sessions)))),
        "quantiles": np.percentile(pooled, (0, 10, 25, 50, 75, 90, 100)).tolist(),
        "entropy_pooled": entropy(pooled),
        "entropy_per_session_median": float(np.median(list(map(entropy, sessions)))),
        "buckets_pct": [100 * sum(low <= length <= high for length in pooled) / len(pooled)
                        for low, high in BUCKETS],
        "modes": sizes.most_common(5),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("captures", nargs="+", help="saved per-session JSONL files")
    parser.add_argument("--sessions", type=int, default=20, help="required session count per class")
    parser.add_argument("--profiles", nargs="+", choices=("clean", "lte"), default=("clean", "lte"))
    parser.add_argument("--workloads", nargs="+", choices=WORKLOADS, default=WORKLOADS)
    args = parser.parse_args()
    captures = defaultdict(list)
    seen = set()
    for path in args.captures:
        with open(path) as source:
            for line in source:
                row = json.loads(line)
                scope = (row["profile"], row["workload"], row["lane"])
                if scope[1] not in WORKLOADS or scope[2] not in LANES:
                    continue
                session = row["session"]
                key = (*scope, session)
                if key in seen:
                    raise ValueError(f"duplicate capture {key}")
                seen.add(key)
                captures[scope].append((session, row["flows"]))

    report = {"comparisons": [], "downlink": []}
    for profile in args.profiles:
        for workload in args.workloads:
            for https, candidate in PAIRS:
                reference, treatment = captures[profile, workload, https], captures[profile, workload, candidate]
                if (not reference and not treatment) or (https == "https12-same" and not reference):
                    continue
                if len(reference) != args.sessions or {r[0] for r in reference} != {r[0] for r in treatment}:
                    raise ValueError(f"expected {args.sessions} paired sessions: {profile}, {workload}, {https}, {candidate}")
                result = {"profile": profile, "workload": workload, "https": https, "candidate": candidate}
                for subset in ("A", "B", "C"):
                    result[subset] = rankings(vectors(reference, subset), vectors(treatment, subset),
                                              limit=10 if subset == "A" else 5)
                report["comparisons"].append(result)
        for lane in ("https12", "https13", "reality", "chimera-a1", "https12-same"):
            if rows := captures[profile, "W2-2m", lane]:
                report["downlink"].append({"profile": profile, "lane": lane, **downlink(rows)})
    print(json.dumps(report, ensure_ascii=False, allow_nan=False, indent=2))


if __name__ == "__main__":
    main()
