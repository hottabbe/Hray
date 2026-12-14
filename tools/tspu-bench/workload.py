#!/usr/bin/env python3
"""Use the same HTTP/2 workload directly or through a loopback SOCKS endpoint."""

import argparse
import asyncio
import hashlib
import json
import random
import ssl
import time

import httpx


async def run(args):
    ssl_context = ssl.create_default_context(cafile=args.ca)
    ssl_context.keylog_filename = None
    if args.tls:
        version = getattr(ssl.TLSVersion, f"TLSv1_{args.tls}")
        ssl_context.minimum_version = ssl_context.maximum_version = version
    rng = random.Random(args.seed)
    versions = set()
    async with httpx.AsyncClient(
        base_url=args.origin, proxy=args.socks, verify=ssl_context, trust_env=False,
        http2=True, http1=not args.h2c, timeout=90, limits=httpx.Limits(keepalive_expiry=120),
    ) as client:
        async def request(method, path, status=200, **kwargs):
            response = await client.request(method, path, **kwargs)
            if response.status_code != status or response.http_version != "HTTP/2":
                raise RuntimeError(f"{path}: {response.status_code}, {response.http_version}")
            versions.add(response.http_version)
            return response.content

        started = time.monotonic()
        payload = bytes(range(256)) * 8192
        sha = None
        if args.workload == "W1":
            for path in ("/", "/page2"):
                await request("GET", path)
                assets = ["/asset/00.css", "/asset/01.js", *(f"/asset/{i:02d}.svg" for i in range(2, 18))]
                await asyncio.gather(*(request("GET", asset) for asset in assets))
                if path == "/":
                    await asyncio.sleep(rng.uniform(5, 10))
        elif args.workload in ("W2-2m", "W2-10m"):
            large = args.workload == "W2-10m"
            body = await request("GET", "/10m.bin" if large else "/2m.bin")
            if body != (payload * 5 if large else payload):
                raise RuntimeError("download differs from fixture")
            sha = hashlib.sha256(body).hexdigest()
        elif args.workload == "W3":
            await request("POST", "/upload", status=204, content=payload)
            sha = hashlib.sha256(payload).hexdigest()
        elif args.workload == "W4":
            elapsed = 0.0
            while (elapsed := elapsed + rng.uniform(2, 8)) < 60:
                await asyncio.sleep(max(0, started + elapsed - time.monotonic()))
                message = rng.randbytes(rng.randint(200, 1500))
                if await request("POST", "/api/echo", content=message) != message:
                    raise RuntimeError("echo differs from sent message")
            await asyncio.sleep(max(0, started + 60 - time.monotonic()))
        else:
            await request("GET", "/")
            await asyncio.sleep(60)
    return {"seconds": time.monotonic() - started, "http": sorted(versions), "sha256": sha}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("workload", choices=("W1", "W2-2m", "W2-10m", "W3", "W4", "W5"))
    parser.add_argument("--origin", required=True, help="owned HTTPS fixture URL")
    parser.add_argument("--ca", required=True)
    parser.add_argument("--socks", help="e.g. socks5://127.0.0.1:1080")
    parser.add_argument("--tls", choices=("2", "3"), help="optional inner HTTPS TLS version")
    parser.add_argument("--h2c", action="store_true", help="use HTTP/2 prior knowledge for a local control bridge")
    parser.add_argument("--seed", type=int, default=0)
    print(json.dumps(asyncio.run(run(parser.parse_args()))))


if __name__ == "__main__":
    main()
