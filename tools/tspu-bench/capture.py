#!/usr/bin/env python3
"""Extract passive TCP/TLS metadata from a capture restricted to the lab port."""

import argparse
import csv
import hashlib
import json
import math
import subprocess
from collections import Counter
from functools import cache



FIELDS = """
frame.time_epoch ip.src ip.dst tcp.stream tcp.srcport tcp.dstport tcp.len tcp.seq tcp.payload tcp.flags.syn
tcp.flags.fin tcp.flags.reset tcp.options.mss_val tcp.options.wscale.shift
tcp.option_kind
tls.handshake.type tls.handshake.version tls.handshake.extensions.supported_version
tls.handshake.ciphersuite tls.handshake.sig_hash_alg tls.handshake.extensions_key_share_group
tls.handshake.extensions_key_share_selected_group
tls.handshake.extensions_key_share_key_exchange_length tls.handshake.extensions_alpn_str
tls.handshake.extension.type tls.handshake.extensions_server_name
tls.handshake.session_id_length tls.handshake.session_id tls.handshake.ja3 tls.handshake.ja4
tls.handshake.ja3s tls.handshake.ja4s tls.handshake.certificate_length
x509ce.dNSName
""".split()


@cache
def available_fields(tshark):
    registry = subprocess.check_output([tshark, "-G", "fields"], text=True)
    return {line.split("\t")[2] for line in registry.splitlines() if line.startswith("F\t")}


def reassemble(segments):
    """Keep sequence space distinct from capture order; do not count retransmitted data twice."""
    cursor, consumed = 1, 0
    latest = 0.0
    pending = bytearray()
    records = []
    for sequence, elapsed, payload in sorted(segments):
        if sequence > cursor:
            raise ValueError(f"gap in TCP capture at relative sequence {cursor}")
        if sequence + len(payload) <= cursor:
            continue
        pending.extend(payload[cursor - sequence:])
        cursor = sequence + len(payload)
        latest = max(latest, elapsed)
        while len(pending) >= 5:
            kind, version = pending[:2]
            size = int.from_bytes(pending[3:5], "big")
            if kind not in range(20, 25) or version != 3 or size > 18432:
                raise ValueError(f"invalid TLS record at stream offset {consumed}")
            if len(pending) < size + 5:
                break
            records.append([latest, kind, size])
            del pending[:size + 5]
            consumed += size + 5
    return records, len(pending)


def describe_prefix(records):
    bytes_on_wire = 0
    small_uplink = {"16k": 0, "64k": 0, "total": 0}
    for _, direction, _, length in records:
        if direction == "up" and length < 128:
            small_uplink["total"] += 1
            small_uplink["16k"] += bytes_on_wire < 16384
            small_uplink["64k"] += bytes_on_wire < 65536
        bytes_on_wire += length + 5
    switches = {direction: i for i, (_, direction, kind, _) in enumerate(records) if kind == 20}
    ladder = None
    if switches.keys() == {"up", "down"}:
        data = [(direction, length) for _, direction, kind, length in records[max(switches.values()) + 1:]
                if kind not in (20, 21, 22)][:8]
        # A size-pattern hit is descriptive only; it does not identify plaintext.
        ladder = any(
            (a, b, c) == ("up", "down", "up") and 500 <= x <= 1800 and
            1500 <= y <= 4500 and 80 <= z <= 300
            for (a, x), (b, y), (c, z) in zip(data, data[1:], data[2:])
        )
    return {"small_uplink": small_uplink, "early_size_pattern": ladder}


def server_fingerprint(hello):
    """JA4S for a clear TCP ServerHello; TLS 1.3 encrypted ALPN stays unknown."""
    if hello.get("tls.handshake.type", "").split(",")[0] != "2":
        return None
    version = hello.get("tls.handshake.extensions.supported_version", hello.get("tls.handshake.version"))
    cipher = hello.get("tls.handshake.ciphersuite")
    if version not in ("0x0303", "0x0304") or not cipher or "," in cipher:
        return None
    extensions = [int(value) for value in filter(None, hello.get("tls.handshake.extension.type", "").split(","))]
    extensions = [value for value in extensions if not (value >> 8 == value & 255 and value & 15 == 10)]
    alpn = hello.get("tls.handshake.extensions_alpn_str", "")
    protocol = alpn[0] + alpn[-1] if alpn else "00"
    digest = hashlib.sha256(",".join(f"{value:04x}" for value in extensions).encode()).hexdigest()[:12]
    return f"t{12 if version == '0x0303' else 13}{len(extensions):02d}{protocol}_{int(cipher, 16):04x}_{digest}"


def idle_periods(packets):
    """Score TCP-payload activity in 1 s bins; a peak does not identify a protocol."""
    bins = [0] * 55
    for elapsed, _, length, _, _ in packets:
        second = int(elapsed / 1000)
        if length and 5 <= second < 60:
            bins[second - 5] += 1
    mean = sum(bins) / len(bins)
    centered = [value - mean for value in bins]
    energy = sum(value * value for value in centered)
    if not energy:
        return []
    return sorted(
        ({"lag_s": lag, "score": round(sum(a * b for a, b in zip(centered, centered[lag:])) / energy, 3)}
         for lag in range(2, 28)),
        key=lambda item: item["score"], reverse=True,
    )[:3]


def extract(path, port, tshark):
    available = available_fields(tshark)
    fields = [field for field in FIELDS if field in available]
    flows = {}
    with subprocess.Popen(
        [tshark, "-2", "-n", "-r", path, "-o", "tcp.reassemble_out_of_order:TRUE",
         "-o", "tls.keylog_file:",
         "-d", f"tcp.port=={port},tls",
         "-Y", f"tcp.port == {port}", "-T", "fields", "-E", "separator=\t",
         *[option for field in fields for option in ("-e", field)]],
        stdout=subprocess.PIPE, text=True,
    ) as process:
        for values in csv.reader(process.stdout, delimiter="\t", quoting=csv.QUOTE_NONE):
            row = dict(zip(fields, values))
            if not row.get("tcp.stream"):
                continue
            timestamp = float(row["frame.time_epoch"])
            direction = "up" if int(row["tcp.dstport"]) == port else "down"
            flow = flows.setdefault(row["tcp.stream"], {
                "start": timestamp, "packets": [], "records": [], "handshakes": [], "syn": [],
                "segments": {"up": [], "down": []},
                "tuple": [row["ip.src"], int(row["tcp.srcport"]), row["ip.dst"], int(row["tcp.dstport"])],
            })
            elapsed = round((timestamp - flow["start"]) * 1000, 3)
            flags = [row.get(f"tcp.flags.{flag}") == "1" for flag in ("fin", "reset")]
            flow["packets"].append([elapsed, direction, int(row["tcp.len"]), *flags])
            if row.get("tcp.payload"):
                flow["segments"][direction].append(
                    (int(row["tcp.seq"]), elapsed, bytes.fromhex(row["tcp.payload"].replace(":", ""))))
            if row.get("tcp.flags.syn") == "1":
                flow["syn"].append({key: value for key, value in row.items()
                                    if key.startswith("tcp.options.") and value} | {
                    "direction": direction, "fast_open": "34" in row.get("tcp.option_kind", "").split(","),
                })
            if row.get("tls.handshake.type"):
                hello = {key: value for key, value in row.items()
                         if (key.startswith("tls.handshake.") or key == "x509ce.dNSName") and value}
                session_ids = hello.pop("tls.handshake.session_id", "")
                for session_id in filter(None, session_ids.split(",")):
                    data = bytes.fromhex(session_id.replace(":", ""))
                    counts = Counter(data)
                    hello.setdefault("session_id_stats", []).append({
                        "length": len(data), "distinct_bytes": len(counts),
                        "entropy": -sum((n / len(data)) * math.log2(n / len(data)) for n in counts.values()),
                    })
                if fingerprint := server_fingerprint(hello):
                    hello.setdefault("tls.handshake.ja4s", fingerprint)
                flow["handshakes"].append(hello | {"direction": direction, "ms": elapsed})
        if process.wait():
            raise RuntimeError("tshark could not read the capture")
    for flow in flows.values():
        flow["tail_bytes"] = {}
        for direction, segments in flow.pop("segments").items():
            records, tail = reassemble(segments)
            flow["tail_bytes"][direction] = tail
            flow["records"].extend([elapsed, direction, kind, size] for elapsed, kind, size in records)
        flow["records"].sort(key=lambda record: record[0])
        first = flow["records"][:25]
        flow["first_25"] = [
            [direction, kind, size, round(elapsed - (first[i - 1][0] if i else 0), 3)]
            for i, (elapsed, direction, kind, size) in enumerate(first)
        ]
        flow["prefix"] = describe_prefix(flow["records"])
        payload_times = [packet[0] for packet in flow["packets"] if packet[2]]
        flow["counts"] = {
            "fin_packets": sum(packet[3] for packet in flow["packets"]),
            "rst_packets": sum(packet[4] for packet in flow["packets"]),
            "max_payload_gap_ms": max((b - a for a, b in zip(payload_times, payload_times[1:])), default=0),
        }
        if flow["packets"][-1][0] >= 60000:
            flow["idle_autocorrelation"] = idle_periods(flow["packets"])
        flow["thresholds"] = {}
        for threshold in (16384, 65536):
            incoming_bytes = 0
            for index, (elapsed, direction, _, size) in enumerate(flow["records"], 1):
                if direction == "down":
                    incoming_bytes += size + 5
                if incoming_bytes >= threshold:
                    flow["thresholds"][str(threshold)] = {"record": index, "ms": elapsed}
                    break
    if not flows or not any(flow["records"] for flow in flows.values()):
        raise ValueError("no TLS records on the selected TCP port")
    return {"flows": list(flows.values()), "unavailable_fields": sorted(set(FIELDS) - available)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pcap")
    parser.add_argument("--port", type=int, required=True)
    parser.add_argument("--tshark", default="tshark")
    parser.add_argument("--profile", required=True)
    parser.add_argument("--workload", required=True)
    parser.add_argument("--lane", required=True)
    parser.add_argument("--session", required=True)
    args = parser.parse_args()
    result = extract(args.pcap, args.port, args.tshark)
    result.update(profile=args.profile, workload=args.workload, lane=args.lane, session=args.session)
    print(json.dumps(result, separators=(",", ":"), allow_nan=False))


if __name__ == "__main__":
    main()
