#!/usr/bin/env python3
"""Ordinary HTTPS conformance checks, fixed to the owned loopback fixture."""

import argparse
import hashlib
import json
import re
import subprocess
import tempfile
from pathlib import Path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ca", required=True)
    args = parser.parse_args()
    url = "https://localhost:18443"
    with tempfile.TemporaryDirectory() as temp:
        body = Path(temp) / "body"
        headers = Path(temp) / "headers"
        for label, method, path, auth in (
            ("index", "GET", "/", None),
            ("unknown", "GET", "/nonexistent-fixture-path", None),
            ("relay-get", "GET", "/api/stream/", None),
            ("relay-post", "POST", "/api/stream/", None),
            ("relay-invalid-token", "POST", "/api/stream/", "invalid-local-fixture-token"),
        ):
            body.write_bytes(b"")
            headers.write_bytes(b"")
            command = ["curl", "--noproxy", "*", "--connect-to", "localhost:18443:127.0.0.1:18443",
                       "--http2", "--cacert", args.ca, "--max-time", "8", "-sS", "-X", method,
                       "-o", str(body), "-D", str(headers), "-w", "%{http_code} %{time_starttransfer}"]
            if auth:
                command += ["-H", f"Authorization: Bearer {auth}"]
            result = subprocess.run([*command, url + path], text=True, capture_output=True)
            print(json.dumps({"check": label, "curl": result.returncode, "status_ttfb": result.stdout,
                              "header_lines": headers.read_text().splitlines(),
                              "body_sha256": hashlib.sha256(body.read_bytes()).hexdigest()}))
    for label, options in (
        ("tls13-h2", ["-tls1_3", "-alpn", "h2", "-servername", "localhost"]),
        ("tls12-h2", ["-tls1_2", "-alpn", "h2", "-servername", "localhost"]),
        ("http11", ["-alpn", "http/1.1", "-servername", "localhost"]),
        ("no-sni", ["-alpn", "h2", "-noservername"]),
        ("wrong-sni", ["-alpn", "h2", "-servername", "wrong.invalid"]),
    ):
        try:
            result = subprocess.run(
                ["openssl", "s_client", "-connect", "127.0.0.1:18443", "-CAfile", args.ca,
                 "-verify_hostname", "localhost", "-verify_return_error", *options],
                input="", encoding="utf-8", errors="replace", capture_output=True, timeout=8,
            )
        except subprocess.TimeoutExpired:
            print(json.dumps({"check": label, "timeout": True}))
            continue
        certificate = re.search(r"-----BEGIN CERTIFICATE-----.*?-----END CERTIFICATE-----", result.stdout, re.S)
        digest = None
        if certificate:
            der = subprocess.check_output(["openssl", "x509", "-outform", "DER"], input=certificate[0].encode())
            digest = hashlib.sha256(der).hexdigest()
        details = [line.strip() for line in result.stdout.splitlines()
                   if re.search(r"ALPN|New, TLS|Verify return code", line)]
        print(json.dumps(dict(check=label, exit=result.returncode, certificate_sha256=digest, details=details)))


if __name__ == "__main__":
    main()
