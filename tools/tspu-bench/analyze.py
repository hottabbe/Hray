#!/usr/bin/env python3
"""Compare independent scenario captures, without treating TCP flows as samples."""

import argparse
from collections import Counter, defaultdict
from itertools import groupby
import json
import math

import numpy as np
from scipy.stats import ks_2samp, rankdata, wasserstein_distance
from sklearn.ensemble import RandomForestClassifier
from sklearn.metrics import roc_auc_score, roc_curve
from sklearn.model_selection import StratifiedGroupKFold


def entropy(values):
    return -sum((count / len(values)) * math.log2(count / len(values))
                for count in Counter(values).values())


def stats(features, name, values, percentiles):
    values = np.asarray(values, dtype=float)
    features[f"{name}.count"] = len(values)
    features[f"{name}.sum"] = float(values.sum())
    for metric, value in zip(
        ("min", "mean", "max", "std", *(f"p{p}" for p in percentiles)),
        (values.min(), values.mean(), values.max(), values.std(), *np.percentile(values, percentiles))
        if len(values) else [0] * (4 + len(percentiles)),
    ):
        features[f"{name}.{metric}"] = float(value)


def describe(flows, skip_records=0):
    ordered = sorted(((t + flow["start"] * 1000, direction, length)
                      for flow in flows for t, direction, _, length in flow["records"]),
                     key=lambda record: record[0])[skip_records:]
    features = {"flow.count": len(flows), "flow.duration.ms": max(
        (f["packets"][-1][0] for f in flows if f["packets"]), default=0)}
    for i in range(20):
        exists = i < len(ordered)
        t, direction, length = ordered[i] if exists else (0, "up", 0)
        features[f"start.len.{i:02}"] = length if direction == "up" else -length
        features[f"start.iat.{i:02}"] = t - ordered[i - 1][0] if exists and i else 0
    distributions = {"packet.iat.ms": []}
    for flow in flows:
        distributions["packet.iat.ms"].extend(
            right[0] - left[0] for left, right in zip(flow["packets"], flow["packets"][1:]))
    stats(features, "packet.iat.ms", distributions["packet.iat.ms"], (10, 50, 90))
    payload_packets = [[p for p in flow["packets"] if p[2]] for flow in flows]
    for direction in ("up", "down"):
        lengths = [record[2] for record in ordered if record[1] == direction]
        bursts = [
            sum(packet[2] for packet in group)
            for packets in payload_packets
            for side, group in groupby(packets, key=lambda packet: packet[1])
            if side == direction
        ]
        distributions.update({f"{direction}.tls.length": lengths, f"{direction}.burst.bytes": bursts})
        stats(features, f"{direction}.tls.length", lengths, (10, 25, 50, 75, 90))
        stats(features, f"{direction}.burst.bytes", bursts, (50, 90))
        features[f"{direction}.tls.entropy"] = entropy(lengths)
        features[f"{direction}.packets"] = sum(
            p[1] == direction for flow in flows for p in flow["packets"])
        for label, low, high in (("small", 0, 127), ("medium", 128, 1500), ("large", 15001, math.inf)):
            features[f"{direction}.tls.{label}"] = sum(low <= size <= high for size in lengths) / max(1, len(lengths))
    for metric in ("count", "sum"):
        features[f"ratio.tls.{metric}"] = features[f"up.tls.length.{metric}"] / max(1, features[f"down.tls.length.{metric}"])
    return features, distributions


def auc_columns(y, scores):
    positives = int(y.sum())
    return (rankdata(scores, axis=0)[y == 1].sum(axis=0) -
            positives * (positives + 1) / 2) / (positives * (len(y) - positives))


def importance(model, x, y, baseline, rng):
    features, repetitions = x.shape[1], 3
    permutations = np.broadcast_to(x, (features, repetitions, *x.shape)).copy()
    for column in range(features):
        for sample in permutations[column]:
            sample[:, column] = rng.permutation(x[:, column])
    predictions = model.predict_proba(permutations.reshape(-1, features))[:, 1]
    aucs = auc_columns(y, predictions.reshape(features * repetitions, len(y)).T)
    return baseline - aucs.reshape(features, repetitions).mean(axis=1)


def evaluate(reference, candidate, *, full_rankings=False):
    frames = reference + candidate
    y = np.array([0] * len(reference) + [1] * len(candidate))
    sessions = [r[0] for r in frames]
    vectors = [r[1] for r in frames]
    names = sorted(vectors[0])
    x = np.array([[v[name] for name in names] for v in vectors])
    if min(len({r[0] for r in side}) for side in (reference, candidate)) < 5:
        return {"roc_auc": None, "reason": "fewer than five independent groups per class"}
    predictions = np.empty(len(y))
    importances = []
    single_feature_scores = []
    rng = np.random.default_rng(21)
    folds = StratifiedGroupKFold(n_splits=5, shuffle=True, random_state=21)
    for train, test in folds.split(x, y, sessions):
        if len(set(y[train])) != 2 or len(set(y[test])) != 2:
            return {"roc_auc": None, "reason": "degenerate grouped fold"}
        model = RandomForestClassifier(n_estimators=128, min_samples_leaf=2, random_state=21, n_jobs=1)
        model.fit(x[train], y[train])
        predictions[test] = model.predict_proba(x[test])[:, 1]
        importances.append(importance(model, x[test], y[test], roc_auc_score(y[test], predictions[test]), rng))
        # Choose orientation on train, then evaluate the scalar feature on held-out examples.
        directions = np.where(auc_columns(y[train], x[train]) >= .5, 1, -1)
        single_feature_scores.append(auc_columns(y[test], x[test] * directions))
    fpr, tpr, _ = roc_curve(y, predictions, drop_intermediate=False)
    result = {"roc_auc": float(roc_auc_score(y, predictions)), "negative_sessions": len(reference),
              "one_false_positive_fpr": 1 / len(reference)}
    for rate in (0.01, 0.001):
        # Do not report the zero-FP point as a measured rate below empirical resolution.
        result[f"tpr_at_fpr_{rate}"] = float(tpr[fpr <= rate].max()) if len(reference) >= 1 / rate else None
    permuted = sorted(zip(names, np.mean(importances, axis=0).tolist()),
                      key=lambda pair: pair[1], reverse=True)
    scalar = sorted(zip(names, np.mean(single_feature_scores, axis=0).tolist()),
                    key=lambda pair: pair[1], reverse=True)
    result["top_10"] = permuted[:10]
    result["top_10_scalar_auc"] = scalar[:10]
    if full_rankings:
        result["all_importances"] = permuted
        result["all_scalar_auc"] = scalar
    return result


def compare(reference, candidate):
    result = {"n_reference": len(reference), "n_candidate": len(candidate), "distances": {}}
    for key in reference[0][2]:
        a = [value for row in reference for value in row[2][key]]
        b = [value for row in candidate for value in row[2][key]]
        if a and b:
            result["distances"][key] = {"ks": float(ks_2samp(a, b).statistic),
                                        "wasserstein": float(wasserstein_distance(a, b))}
    result["median_entropy"] = {
        f"{label}_{direction}": float(np.median([r[1][f"{direction}.tls.entropy"] for r in side]))
        for label, side in (("reference", reference), ("candidate", candidate)) for direction in ("up", "down")
    }
    return result | evaluate(reference, candidate)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("captures", nargs="+", help="JSONL records from capture.py")
    args = parser.parse_args()
    datasets = defaultdict(lambda: defaultdict(list))
    seen = set()
    for path in args.captures:
        with open(path) as source:
            for line in source:
                row = json.loads(line)
                scope = (row["profile"], row["workload"])
                key = (*scope, row["lane"], row["session"])
                if key in seen:
                    raise ValueError(f"duplicate capture {key}")
                seen.add(key)
                data = describe(row["flows"])
                datasets[scope][row["lane"]].append((row["session"], *data))
    pairs = (("https13", "reality"), ("https12", "chimera-a1"), ("https13", "chimera-a1"),
             ("https12", "chimera-a2"), ("https12-same", "chimera-a1"),
             ("https12-same", "xhttp"), ("https12-same", "chimera12"),
             ("https13-same", "chimera13"), ("https12", "chimera12"),
             ("https13", "chimera13"), ("xhttp", "chimera12"))
    for (profile, workload), dataset in sorted(datasets.items()):
        for reference, candidate in pairs:
            if reference in dataset and candidate in dataset:
                result = compare(dataset[reference], dataset[candidate])
                print(json.dumps(dict(profile=profile, workload=workload, reference=reference, candidate=candidate, **result)))


if __name__ == "__main__":
    main()
