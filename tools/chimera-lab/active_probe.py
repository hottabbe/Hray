#!/usr/bin/env python3
"""Active DPI-style probing for a Chimera HTTPS endpoint.

The script sends ordinary client/TLS/HTTP probes (no valid relay token) and checks
that hidden relay paths are indistinguishable from the cover/fallback response,
that TLS/ALPN behavior looks like the configured HTTPS stack, and that malformed
traffic receives an Nginx-compatible error response.
"""

import argparse
import hashlib
import socket
import ssl
import subprocess
import sys
import tempfile
from pathlib import Path

DATE_HEADER = "date"


def normalize_headers(raw_headers):
    headers = {}
    for line in raw_headers.replace("\r", "").split("\n"):
        if not line or ":" not in line:
            continue
        name, value = line.split(":", 1)
        name = name.strip().lower()
        if name == DATE_HEADER:
            continue
        headers[name] = value.strip()
    return headers


def parse_curl_header_file(path):
    raw = Path(path).read_text(errors="replace")
    blocks = [block for block in raw.replace("\r", "").split("\n\n") if block.strip()]
    if not blocks:
        return "", {}, {}
    lines = blocks[-1].split("\n")
    status = lines[0].strip()
    headers = normalize_headers("\n".join(lines[1:]))
    return status, headers, {}


def curl_request(args, method, path, host_header=None, data=None, http2=True, path_as_is=False):
    url_host = args.host
    url = f"https://{url_host}{'' if args.port == 443 else ':' + str(args.port)}{path}"
    cmd = [
        "curl", "-sS", "--max-time", str(args.timeout), "--connect-to",
        f"{args.host}:{args.port}:{args.connect_ip}:{args.port}",
        "-D", str(args.header_file), "-o", str(args.body_file),
    ]
    if http2:
        cmd.append("--http2")
    else:
        cmd.append("--http1.1")
    if args.ca:
        cmd.extend(["--cacert", args.ca])
    elif args.insecure:
        cmd.append("-k")
    if host_header is not None:
        cmd.extend(["-H", f"Host: {host_header}"])
    if method == "HEAD":
        cmd.append("--head")
    elif method != "GET":
        cmd.extend(["-X", method])
    if data is not None:
        cmd.extend(["--data-binary", data])
    if path_as_is:
        cmd.append("--path-as-is")
    cmd.append(url)
    result = subprocess.run(cmd, capture_output=True, text=True)
    if result.returncode != 0:
        return {"error": result.stderr.strip() or f"curl rc={result.returncode}"}
    status, headers, _ = parse_curl_header_file(args.header_file)
    body = b"" if method == "HEAD" else (Path(args.body_file).read_bytes() if Path(args.body_file).exists() else b"")
    return {
        "status": status,
        "headers": headers,
        "body_len": len(body),
        "body_sha": hashlib.sha256(body).hexdigest()[:16],
    }


def raw_tls_request(args, payload, tls_version=None, alpn=None, sni=None, timeout=None):
    timeout = timeout or args.timeout
    raw = socket.create_connection((args.connect_ip, args.port), timeout=timeout)
    try:
        if tls_version is None:
            tls_version = args.expected_tls
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        ctx.check_hostname = False
        ctx.verify_mode = ssl.CERT_NONE
        if tls_version == "1.2":
            ctx.minimum_version = ssl.TLSVersion.TLSv1_2
            ctx.maximum_version = ssl.TLSVersion.TLSv1_2
        elif tls_version == "1.3":
            ctx.minimum_version = ssl.TLSVersion.TLSv1_3
            ctx.maximum_version = ssl.TLSVersion.TLSv1_3
        if alpn:
            ctx.set_alpn_protocols(alpn)
        s = ctx.wrap_socket(raw, server_hostname=sni if sni is not None else args.sni)
        s.sendall(payload)
        s.settimeout(timeout)
        out = b""
        try:
            while len(out) < 65536:
                chunk = s.recv(65536)
                if not chunk:
                    break
                out += chunk
        except (TimeoutError, ssl.SSLError, OSError):
            pass
        return out
    finally:
        try:
            raw.close()
        except Exception:
            pass


def tls_probe(args, version, alpn, sni, label):
    raw = socket.create_connection((args.connect_ip, args.port), timeout=args.timeout)
    try:
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        ctx.check_hostname = False
        ctx.verify_mode = ssl.CERT_NONE
        if version == "1.2":
            ctx.minimum_version = ssl.TLSVersion.TLSv1_2
            ctx.maximum_version = ssl.TLSVersion.TLSv1_2
        else:
            ctx.minimum_version = ssl.TLSVersion.TLSv1_3
            ctx.maximum_version = ssl.TLSVersion.TLSv1_3
        if alpn:
            ctx.set_alpn_protocols(alpn)
        wrapped = ctx.wrap_socket(raw, server_hostname=sni)
        result = {
            "version": "1.3" if wrapped.version().endswith("1.3") else "1.2",
            "alpn": wrapped.selected_alpn_protocol(),
        }
        wrapped.close()
        return result
    except Exception as exc:
        return {"error": str(exc)}
    finally:
        try:
            raw.close()
        except Exception:
            pass


def check_report(report, name, ok, detail=""):
    report.append({"name": name, "ok": bool(ok), "detail": detail})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", required=True, help="URL/SNI host and default Host header")
    parser.add_argument("--port", default=443, type=int)
    parser.add_argument("--connect-ip", default=None, help="IP to connect to (default: host)")
    parser.add_argument("--sni", default=None, help="TLS SNI (default: host)")
    parser.add_argument("--ca", help="CA certificate file for HTTP CDN verification")
    parser.add_argument("--insecure", action="store_true", help="skip HTTP certificate verification")
    parser.add_argument("--timeout", default=5, type=int)
    parser.add_argument("--expected-tls", choices=("1.2", "1.3"), default="1.2",
                        help="TLS version the endpoint must negotiate")
    parser.add_argument("--expect-redirect", metavar="URL",
                        help="fallback must be a uniform 302 redirect to this URL")
    args = parser.parse_args()
    args.connect_ip = args.connect_ip or args.host
    args.sni = args.sni or args.host

    report = []
    with tempfile.TemporaryDirectory(prefix="active-probe-") as tmp:
        args.header_file = Path(tmp) / "headers"
        args.body_file = Path(tmp) / "body"

        # TLS version, SNI and ALPN probes.
        expected = args.expected_tls
        other = "1.3" if expected == "1.2" else "1.2"
        main = tls_probe(args, expected, ["h2", "http/1.1"], args.sni, "main")
        check_report(report, f"TLS {expected} + ALPN h2", main.get("version") == expected and main.get("alpn") == "h2", str(main))
        other_result = tls_probe(args, other, ["h2", "http/1.1"], args.sni, "other")
        check_report(report, f"TLS {other} rejected", "error" in other_result, str(other_result))
        for offered, want, label in [
            (["http/1.1"], "http/1.1", "ALPN http/1.1 offered"),
            (None, None, "no ALPN offered"),
        ]:
            result = tls_probe(args, expected, offered, args.sni, label)
            check_report(report, label, result.get("alpn") == want and "error" not in result, str(result))
        for sni, label in [(None, "no SNI"), ("unrelated.example", "wrong SNI")]:
            result = tls_probe(args, expected, ["h2", "http/1.1"], sni, label)
            check_report(report, f"handshake with {label}", "error" not in result, str(result))

        # Cover / fallback probes.
        if args.expect_redirect:
            target = args.expect_redirect
            probes = [
                ("GET cover root", "GET", "/", None, None, True),
                ("GET wrong Host", "GET", "/", "unrelated.example", None, True),
                ("GET robots", "GET", "/robots.txt", None, None, True),
                ("GET favicon", "GET", "/favicon.ico", None, None, True),
                ("GET missing file", "GET", "/.git/config", None, None, True),
                ("POST root", "POST", "/", None, "x", True),
                ("PUT root", "PUT", "/", None, None, True),
                ("OPTIONS root", "OPTIONS", "/", None, None, True),
                ("HEAD root", "HEAD", "/", None, None, True),
                ("GET stream path", "GET", "/api/stream", None, None, True),
                ("GET stream slash", "GET", "/api/stream/", None, None, True),
                ("POST stream no token", "POST", "/api/stream/", None, "x", True),
                ("POST stream wrong token", "POST", "/api/stream/", None, "x", True),
                ("GET probe 204", "GET", "/api/stream/probe/204", None, None, True),
                ("POST probe 204", "POST", "/api/stream/probe/204", None, "x", True),
                ("GET probe 64k", "GET", "/api/stream/probe/64k", None, None, True),
                ("GET breaker", "GET", "/api/stream/16kb/?hray16=abc&op=open", None, None, True),
                ("POST breaker", "POST", "/api/stream/16kb/?hray16=abc&op=open", None, "x", True),
            ]
            baseline = None
            for label, method, path, host, data, h2 in probes:
                extra = ["-H", f"Authorization: Bearer wrong"] if "wrong token" in label else []
                result = curl_request(args, method, path, host_header=host, data=data, http2=h2)
                if extra:
                    # curl_request does not accept extra headers; emulate wrong token via separate call.
                    cmd = [
                        "curl", "-sS", "--max-time", str(args.timeout), "--connect-to",
                        f"{args.host}:{args.port}:{args.connect_ip}:{args.port}", "-D", str(args.header_file),
                        "-o", str(args.body_file), "--http2", "-H", "Authorization: Bearer wrong",
                    ]
                    if args.ca:
                        cmd.extend(["--cacert", args.ca])
                    elif args.insecure:
                        cmd.append("-k")
                    cmd.extend(["-X", method, f"https://{args.host}{'' if args.port == 443 else ':' + str(args.port)}{path}"])
                    run = subprocess.run(cmd, capture_output=True, text=True)
                    if run.returncode == 0:
                        status, headers, _ = parse_curl_header_file(args.header_file)
                        body = Path(args.body_file).read_bytes() if Path(args.body_file).exists() else b""
                        result = {"status": status, "headers": headers, "body_len": len(body),
                                  "body_sha": hashlib.sha256(body).hexdigest()[:16]}
                if "error" in result:
                    check_report(report, label, False, result["error"])
                    continue
                ok = (result["status"].startswith("HTTP/2 302") or result["status"].startswith("HTTP/1.1 302")) and \
                     result["headers"].get("location") == target and result["headers"].get("content-type") == "text/html" and \
                     result["headers"].get("server") is not None
                if baseline is None:
                    baseline = (result["headers"], result["body_len"], result["body_sha"])
                elif method != "HEAD":
                    ok = ok and (result["headers"], result["body_len"], result["body_sha"]) == baseline
                else:
                    ok = ok and result["headers"] == baseline[0]
                check_report(report, label, ok,
                             f"{result['status']} loc={result['headers'].get('location')} len={result['body_len']}")
            trace = curl_request(args, "TRACE", "/")
            check_report(report, "TRACE root -> 405 Nginx-style",
                         "error" not in trace and " 405" in trace["status"] and
                         trace["headers"].get("server") is not None and
                         trace["headers"].get("content-type") == "text/html",
                         f"{trace.get('status')}")
        else:
            normal = curl_request(args, "GET", "/")
            wrong_host = curl_request(args, "GET", "/", host_header="unrelated.example")
            check_report(report, "GET / Host mismatch serves same cover",
                         "error" not in normal and "error" not in wrong_host and
                         normal["status"] == wrong_host["status"] and
                         normal["headers"] == wrong_host["headers"] and
                         normal["body_sha"] == wrong_host["body_sha"],
                         f"normal={normal.get('status')} wrong={wrong_host.get('status')}")
            baseline = curl_request(args, "GET", "/unknown-active-probe-path")
            check_report(report, "unknown path is not 200", "error" not in baseline and " 200 " not in baseline["status"] + " ",
                         str(baseline.get("status")))
            probes = [
                ("GET stream path", "GET", "/api/stream", None),
                ("GET stream slash", "GET", "/api/stream/", None),
                ("POST stream no token", "POST", "/api/stream/", "x"),
                ("GET probe 204", "GET", "/api/stream/probe/204", None),
                ("GET probe 64k", "GET", "/api/stream/probe/64k", None),
                ("GET breaker", "GET", "/api/stream/16kb/?hray16=abc&op=open", None),
                ("POST breaker", "POST", "/api/stream/16kb/?hray16=abc&op=open", "x"),
            ]
            for label, method, path, data in probes:
                result = curl_request(args, method, path, data=data)
                same = "error" not in result and "error" not in baseline and \
                    result["status"] == baseline["status"] and result["headers"] == baseline["headers"] and \
                    result["body_sha"] == baseline["body_sha"]
                check_report(report, label + " equals unknown path", same,
                             f"{result.get('status')} vs {baseline.get('status')}")
            methods = []
            for method, path, label in [("POST", "/", "POST cover root"), ("OPTIONS", "/", "OPTIONS cover root"),
                                        ("TRACE", "/", "TRACE root")]:
                result = curl_request(args, method, path)
                methods.append((label, result))
            check_report(report, "POST/OPTIONS on existing root return 405",
                         all("error" not in r and " 405" in r["status"] for label, r in methods[:2]),
                         "; ".join(f"{label}={r.get('status')}" for label, r in methods))
            check_report(report, "TRACE returns 405",
                         all("error" not in r and " 405" in r["status"] for label, r in methods[2:]),
                         "; ".join(f"{label}={r.get('status')}" for label, r in methods[2:]))

        # Path traversal must be rejected before routing, with Nginx-like HTML error.
        traversal = curl_request(args, "GET", "/%2e%2e/%2e%2e/etc/passwd", path_as_is=True)
        check_report(report, "encoded traversal rejected with 400",
                     "error" not in traversal and " 400" in traversal["status"] and
                     traversal["headers"].get("content-type") == "text/html",
                     str(traversal.get("status")))

        # Malformed/missing-Host HTTP/1.1 and HTTP/1.0 probes via raw TLS.
        raw_cases = [
            ("bad request line", b"BAD\r\n\r\n", "400"),
            ("invalid header", b"GET / HTTP/1.1\r\nHost: x\r\nBad Header\r\n\r\n", "400"),
            ("HTTP/1.1 missing Host", b"GET / HTTP/1.1\r\nConnection: close\r\n\r\n", "400"),
            ("HTTP/1.0 without Host", b"GET / HTTP/1.0\r\n\r\n", "302" if args.expect_redirect else "200"),
        ]
        for label, payload, want_code in raw_cases:
            response = raw_tls_request(args, payload, tls_version=args.expected_tls)
            head = response.split(b"\r\n\r\n", 1)[0].lower()
            ok = head.startswith(b"http/1.1 ") and f" {want_code} ".encode() in head.split(b"\r\n", 1)[0] + b" "
            if want_code in ("400",):
                ok = ok and b"server: nginx" in head
            check_report(report, f"raw {label} -> {want_code} Nginx-style", ok,
                         head.split(b"\r\n", 1)[0].decode(errors="replace"))

    failures = [item for item in report if not item["ok"]]
    for item in report:
        print(("PASS" if item["ok"] else "FAIL"), item["name"], ("- " + item["detail"]) if item["detail"] else "")
    print(f"\n{len(report) - len(failures)}/{len(report)} checks passed")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
