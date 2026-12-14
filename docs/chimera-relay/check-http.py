#!/usr/bin/env python3
"""Verify the public HTTPS response on a relay you operate."""

import argparse
import hashlib
import json
import statistics
import subprocess
import tempfile
from pathlib import Path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("site", help="HTTPS origin, without a trailing slash")
    parser.add_argument("--ca", help="PEM for a private test CA")
    parser.add_argument("--rounds", default=21, type=int)
    args = parser.parse_args()

    requests = {
        "unknown": ["GET", "/nonexistent-probe-test"],
        "bare": ["GET", "/api/stream"],
        "bare-post": ["POST", "/api/stream"],
        "relay-get": ["GET", "/api/stream/"],
        "relay-post": ["POST", "/api/stream/"],
    }

    with tempfile.TemporaryDirectory() as folder:
        headers = Path(folder) / "headers"
        body = Path(folder) / "body"

        def request(method, path):
            cmd = ["curl", "--silent", "--show-error", "--http2", "--tlsv1.2", "--tls-max", "1.2",
                   "--noproxy", "*", "--max-time", "5", "--request", method,
                   "--dump-header", str(headers), "--output", str(body),
                   "--write-out", "%{http_version} %{http_code} %{time_starttransfer}"]
            if args.ca:
                cmd.extend(["--cacert", args.ca])
            if method == "POST":
                # Invalid VLESS UUID with no outer credentials or XHTTP headers.
                cmd.extend(["--data-binary", "@-"])
            result = subprocess.run([*cmd, args.site + path], input=b"\0" * 17, capture_output=True, check=True)
            version, status, ttfb = result.stdout.decode().split()
            assert version == "2", version
            lines = headers.read_bytes().splitlines()
            date = next(line for line in lines if line.lower().startswith(b"date:"))
            stable = sorted(line for line in lines[1:] if line and line != date)
            return int(status), stable, body.read_bytes(), date, float(ttfb) * 1000

        assert request("GET", "/")[0] == 200
        times = {key: [] for key in requests}
        same_date = 0
        for index in range(args.rounds):
            order = list(requests)
            order = order[index % len(order):] + order[:index % len(order)]
            samples = {key: request(*requests[key]) for key in order}
            status, expected_headers, expected_body, expected_date, _ = samples["unknown"]
            assert status == 404
            for key, (status, received_headers, received_body, date, ttfb) in samples.items():
                assert (status, received_headers, received_body) == (404, expected_headers, expected_body), key
                if key != "unknown" and date == expected_date:
                    same_date += 1
                times[key].append(ttfb)
        assert same_date > 0, "could not compare Date within the same second"
        print(json.dumps({"rounds": args.rounds, "same_date_comparisons": same_date,
                          "sha256": hashlib.sha256(expected_body).hexdigest(),
                          "ttfb_ms_median": {key: statistics.median(values) for key, values in times.items()}},
                         indent=2))


if __name__ == "__main__":
    main()
