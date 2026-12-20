#!/usr/bin/env python3
"""Reproduce the five outer transports inside a dedicated Linux net namespace."""

import argparse
from contextlib import ExitStack
import json
import os
from pathlib import Path
import random
import re
import signal
import socket
from string import Template
import subprocess
import sys
import tempfile
import time
import uuid

from capture import extract
from record import capture_tcp


HERE = Path(__file__).resolve().parent
PORT = 18443
ORIGIN = 18444
EDGE = 18445
RELAY = 18446
SOCKS = 18447
SITE = 18080
LANES = ("https12", "https13", "reality", "chimera-a1", "chimera-a2")
COMPARE_LANES = ("https12-same", "https13-same", "xhttp", "chimera12", "chimera13")


def stop(process, sig=signal.SIGTERM):
    if process.poll() is None:
        process.send_signal(sig)
        try:
            process.wait(timeout=5)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()


def start(stack, folder, name, args, port):
    log = stack.enter_context((folder / f"{name}.log").open("w+"))
    process = subprocess.Popen(args, stdout=log, stderr=log)
    stack.callback(stop, process)
    for _ in range(100):
        if process.poll() is not None:
            break
        try:
            with socket.create_connection(("127.0.0.1", port), timeout=.1):
                return
        except OSError:
            time.sleep(.025)
    log.seek(0)
    raise RuntimeError(f"{name} did not start:\n{log.read()}")


def inbound(port, identity, stream, flow=""):
    return dict(listen="127.0.0.1", port=port, protocol="vless",
                settings=dict(decryption="none", clients=[dict(id=identity, flow=flow)]), streamSettings=stream)


def outbound(port, identity, stream, flow="", tag="proxy"):
    return dict(tag=tag, protocol="vless", streamSettings=stream, settings=dict(vnext=[
        dict(address="127.0.0.1", port=port, users=[dict(id=identity, flow=flow, encryption="none")])]))


def backend_window_updates(pcap, tshark):
    rows = subprocess.check_output(
        [tshark, "-2", "-n", "-r", pcap, "-d", f"tcp.port=={RELAY},http2",
         "-Y", f"tcp.srcport == {RELAY} && http2.type == 8", "-T", "fields",
         "-e", "http2.type", "-e", "http2.streamid"], text=True)
    streams = []
    for row in rows.splitlines():
        kinds, identifiers = row.split("\t")
        streams.extend(int(identifier) for kind, identifier in
                       zip(kinds.split(","), identifiers.split(","), strict=True) if kind == "8")
    return streams


def nginx_config(args, lane, identity, folder):
    def site(port, protocols):
        return f"""
        server {{
            listen 127.0.0.1:{port} ssl;
            server_name localhost;
            http2 on;
            ssl_protocols {protocols};
            ssl_certificate {args.cert};
            ssl_certificate_key {args.key};
            ssl_buffer_size 16k;
            client_max_body_size 3m;
            location / {{ proxy_pass http://127.0.0.1:{SITE}; }}
        }}
        """

    content = site(ORIGIN, "TLSv1.2 TLSv1.3")
    if lane in ("https12", "https13"):
        content += site(PORT, "TLSv1.2" if lane == "https12" else "TLSv1.3")
    if lane.startswith("chimera") or lane in ("https12-same", "https13-same", "xhttp"):
        template = (HERE.parents[1] / "docs/chimera-relay/nginx.conf.template").read_text()
        config = Template(template).safe_substitute(
            CHIMERA_LISTEN=f"127.0.0.1:{PORT}", CHIMERA_HOST="localhost",
            CHIMERA_CERT=args.cert, CHIMERA_KEY=args.key, CHIMERA_HTTP_TOKEN=identity,
            CHIMERA_BACKEND_PORT=RELAY, CHIMERA_WEB_ROOT=folder,
        )
        config = config.replace("        location / {\n            try_files $uri $uri/ =404;\n        }",
                                f"        location / {{ client_max_body_size 3m; proxy_intercept_errors on; "
                                f"proxy_pass http://127.0.0.1:{SITE}; }}")
        if lane in ("https13-same", "chimera13"):
            config, count = re.subn(r"ssl_protocols TLSv1\.2;", "ssl_protocols TLSv1.3;", config)
            if count != 1:
                raise ValueError("expected exactly one ssl_protocols directive in relay template")
        for directive in ("http2_body_preread_size", "client_body_buffer_size"):
            replacement = rf"\g<1> {args.relay_body_buffer_kib}k;"
            if directive == "client_body_buffer_size" and args.nginx_batch_window_update:
                replacement += "\n            http2_batch_window_update on;"
            config, count = re.subn(rf"({directive}) \d+[km];", replacement, config)
            if count != 1:
                raise ValueError(f"expected exactly one {directive} in the relay template")
        return config.replace("http {", "http {" + content, 1)
    return "events {}\nhttp {\nserver_tokens off;\n" + content + "\n}\n"


def run(args, lane, trial, folder):
    identity, edge_identity = str(uuid.uuid4()), str(uuid.uuid4())
    with ExitStack() as stack:
        def xray(name, port, inbounds, outbounds):
            path = folder / f"{name}.json"
            path.write_text(json.dumps(dict(inbounds=inbounds, outbounds=outbounds)))
            start(stack, folder, name, [args.xray, "run", "-c", str(path)], port)

        config = folder / "nginx.conf"
        log_level = " debug" if args.nginx_flow_audit else ""
        config.write_text(f"user root root;\npid {folder}/nginx.pid;\nerror_log stderr{log_level};\n" +
                          nginx_config(args, lane, identity, folder))
        (folder / "logs").mkdir()
        start(stack, folder, "site", [args.site, "-listen", f"127.0.0.1:{SITE}"], SITE)
        start(stack, folder, "nginx", [args.nginx, "-p", str(folder), "-c", str(config),
                                       "-g", "daemon off; master_process off;"], ORIGIN)
        proxy = []
        if lane in ("xhttp", "chimera12", "chimera13"):
            if lane == "xhttp":
                backend = dict(network="xhttp", security="none", xhttpSettings=dict(
                    path="/api/stream/", mode="stream-one", host="localhost"))
                front = dict(network="xhttp", security="tls", tlsSettings=dict(
                    serverName="localhost", minVersion="1.2", maxVersion="1.2", alpn=["h2"], fingerprint="yandex",
                    certificates=[dict(usage="verify", certificateFile=args.cert)]),
                    xhttpSettings=dict(path="/api/stream/", mode="stream-one", host="localhost",
                                       headers={"Authorization": f"Bearer {identity}"},
                                       xmux=dict(maxConcurrency="8-16", hKeepAlivePeriod=-1)),
                    sockopt=dict(tcpUserTimeout=8000))
            else:
                backend = dict(network="chimera", security="none", chimeraSettings=dict(
                    host="localhost", path="/api/stream/"))
                max_version = "1.3" if lane == "chimera13" else "1.2"
                front = dict(network="chimera", security="tls", tlsSettings=dict(
                    serverName="localhost", minVersion="1.2", maxVersion=max_version, alpn=["h2"],
                    fingerprint="yandex", enableSessionResumption=True,
                    certificates=[dict(usage="verify", certificateFile=args.cert)]),
                    chimeraSettings=dict(host="localhost", path="/api/stream/", token=identity),
                    sockopt=dict(tcpUserTimeout=8000))
            relay = outbound(PORT, identity, front, tag="proxy")
            relay_routes = [dict(protocol="freedom", settings=dict(finalRules=[
                dict(action="allow", network="tcp", ip=["127.0.0.1"], port=str(ORIGIN)), dict(action="block")]))]
            xray("relay", RELAY, [inbound(RELAY, identity, backend)], relay_routes)
            xray("client", SOCKS, [dict(protocol="socks", listen="127.0.0.1", port=SOCKS)], [relay])
            proxy = ["--socks", f"socks5://127.0.0.1:{SOCKS}"]
        if lane in ("reality", "chimera-a1", "chimera-a2"):
            keys = re.findall(r":\s*(\S+)", subprocess.check_output([args.xray, "x25519"], text=True))
            private, public = keys[:2]
            short = "0123456789abcdef"
            vision = "" if lane == "chimera-a2" else "xtls-rprx-vision"
            edge_port = PORT if lane == "reality" else EDGE
            edge_server = dict(network="tcp", security="reality", realitySettings=dict(
                target=f"127.0.0.1:{ORIGIN}", serverNames=["localhost"], privateKey=private, shortIds=[short]))
            edge_client = dict(network="tcp", security="reality", realitySettings=dict(
                serverName="localhost", fingerprint="yandex", password=public, shortId=short))
            edge_routes = [dict(protocol="freedom", settings=dict(finalRules=[
                dict(action="allow", network="tcp", ip=["127.0.0.1"], port=str(ORIGIN)), dict(action="block")]))]
            xray("edge", edge_port, [inbound(edge_port, edge_identity, edge_server, vision)], edge_routes)
            edge = outbound(edge_port, edge_identity, edge_client, vision)
            routes = [edge]
            if lane.startswith("chimera"):
                shared = dict(path="/api/stream/", mode="stream-one", host="localhost")
                if args.relay_padding is not None:
                    shared["xPaddingBytes"] = args.relay_padding
                backend_settings = dict(shared)
                if args.backend_receive_window:
                    backend_settings["h2Params"] = dict(MaxReceiveBufferPerConnection=15 << 20,
                                                        MaxReceiveBufferPerStream=6 << 20)
                backend = dict(network="xhttp", security="none", xhttpSettings=backend_settings)
                front = dict(network="xhttp", security="tls", tlsSettings=dict(
                    serverName="localhost", minVersion="1.2", maxVersion="1.2", alpn=["h2"], fingerprint="yandex",
                    certificates=[dict(usage="verify", certificateFile=args.cert)]),
                    xhttpSettings=dict(shared, headers={"Authorization": f"Bearer {identity}"},
                                       xmux=dict(maxConcurrency="8-16", hKeepAlivePeriod=-1)),
                    sockopt=dict(tcpUserTimeout=8000))
                relay = outbound(PORT, identity, front, tag="relay")
                if lane == "chimera-a1":
                    relay_routes, routes = [edge], [relay]
                else:
                    edge_client["sockopt"] = dict(dialerProxy="relay")
                    relay_routes = [dict(protocol="freedom", settings=dict(finalRules=[
                        dict(action="allow", network="tcp", ip=["127.0.0.1"], port=str(EDGE)), dict(action="block")]))]
                    routes = [edge, relay]
                xray("relay", RELAY, [inbound(RELAY, identity, backend)], relay_routes)
            xray("client", SOCKS, [dict(protocol="socks", listen="127.0.0.1", port=SOCKS)], routes)
            proxy = ["--socks", f"socks5://127.0.0.1:{SOCKS}"]
        if lane in ("https12-same", "https13-same"):
            same_cmd = [args.same_stack, "-ca", args.cert]
            if lane == "https13-same":
                same_cmd.append("-tls13")
            start(stack, folder, "same-stack", same_cmd, SOCKS)
        if args.check_http:
            raw = subprocess.check_output([sys.executable, HERE / "check-endpoint.py", "--ca", args.cert], text=True)
            return {"lane": lane, "session": f"{trial:04}", "profile": args.profile,
                    "checks": [json.loads(line) for line in raw.splitlines()]}
        pcap = folder / "session.pcap"
        backend_pcap = folder / "backend.pcap"
        with ExitStack() as captures:
            captures.enter_context(capture_tcp(pcap, PORT))
            if args.nginx_flow_audit:
                captures.enter_context(capture_tcp(backend_pcap, RELAY))
            origin_port = PORT if not proxy else ORIGIN
            origin = f"https://localhost:{origin_port}"
            if lane in ("https12-same", "https13-same"):
                origin = f"http://127.0.0.1:{SOCKS}"
                proxy = ["--h2c"]
            cmd = [sys.executable, HERE / "workload.py", args.workload, "--origin",
                   origin, "--ca", args.cert, "--seed", str(trial), *proxy]
            workload = json.loads(subprocess.check_output(cmd, text=True))
    capture = extract(str(pcap), PORT, args.tshark)
    if args.nginx_flow_audit:
        # Match accepted sockets to the observed outer TCP flows. The same
        # Nginx process also handles the origin, which must not enter this count.
        client_ports = {flow["tuple"][1] for flow in capture["flows"] if flow["tuple"][3] == PORT}
        log = (folder / "nginx.log").read_text()
        connections = {identifier for identifier, port in re.findall(
            r"\*(\d+) accept: 127\.0\.0\.1:(\d+) fd:", log) if int(port) in client_ports}
        if not connections:
            raise RuntimeError("no outer connections in the Nginx debug log; use a --with-debug build")
        updates = [[int(stream), int(credit)] for identifier, stream, credit in re.findall(
            r"\*(\d+) http2 send WINDOW_UPDATE frame sid:(\d+), window:(\d+)", log) if identifier in connections]
        request_streams = {(identifier, int(stream)) for identifier, stream in re.findall(
            r"\*(\d+) http2 HEADERS frame sid:(\d+)", log) if identifier in connections}
        capture["nginx_flow_audit"] = {"body_buffer_kib": args.relay_body_buffer_kib,
                                       "batch_window_update": args.nginx_batch_window_update,
                                       "large_backend_window": args.backend_receive_window,
                                       "padding": args.relay_padding,
                                       "request_streams": len(request_streams),
                                       "window_updates": updates,
                                       "backend_update_streams": backend_window_updates(backend_pcap, args.tshark)}
    return capture | {
        "lane": lane, "session": f"{trial:04}", "profile": args.profile,
        "workload": args.workload, "result": workload,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ("xray", "nginx", "site", "cert", "key"):
        parser.add_argument(f"--{arg}", required=True, type=lambda s: str(Path(s).resolve()))
    parser.add_argument("--tshark", default="tshark")
    parser.add_argument("--profile", required=True, choices=("clean", "lte"))
    parser.add_argument("--workload", required=True, choices=("W1", "W2-2m", "W2-10m", "W3", "W4", "W5"))
    parser.add_argument("--rounds", default=20, type=int)
    parser.add_argument("--start-trial", default=0, type=int, help="first session number for a separate batch")
    parser.add_argument("--lanes", choices=(*LANES, *COMPARE_LANES), nargs="+", default=LANES)
    parser.add_argument("--same-stack", type=lambda s: str(Path(s).resolve()),
                        help="local HTTPS same-stack control bridge")
    parser.add_argument("--check-http", action="store_true", help="run separate fresh HTTPS conformance checks")
    parser.add_argument("--nginx-flow-audit", action="store_true",
                        help="count outer HTTP/2 credit updates from a local --with-debug Nginx")
    parser.add_argument("--nginx-batch-window-update", action="store_true",
                        help="enable batched HTTP/2 stream credit on the relay (requires patched Nginx)")
    parser.add_argument("--relay-body-buffer-kib", type=int, choices=(256, 512, 1024), default=1024)
    parser.add_argument("--backend-receive-window", action="store_true",
                        help="use 15 MiB connection and 6 MiB stream receive windows on the lab Xray inbound")
    parser.add_argument("--relay-padding", choices=("16-64",),
                        help="override XHTTP padding on both ends of the loopback relay")
    args = parser.parse_args()
    if any(lane.endswith("-same") for lane in args.lanes) and not args.same_stack:
        parser.error("--lanes *-same requires --same-stack")
    if args.nginx_flow_audit and (args.check_http or any(not lane.startswith("chimera") for lane in args.lanes)):
        parser.error("--nginx-flow-audit requires only Chimera workload lanes")
    os.environ["HRAY_LAB_COALESCE"] = "1"
    subprocess.run(["bash", HERE / "netem.sh", args.profile, str(PORT)], check=True)
    for trial in range(args.start_trial, args.start_trial + args.rounds):
        lanes = list(args.lanes)
        random.Random(trial).shuffle(lanes)
        for lane in lanes:
            with tempfile.TemporaryDirectory(prefix="tspu-session-") as tmp:
                print(json.dumps(run(args, lane, trial, Path(tmp)), separators=(",", ":"), allow_nan=False), flush=True)


if __name__ == "__main__":
    main()
