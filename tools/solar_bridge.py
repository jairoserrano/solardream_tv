"""Optional read-only Hoymiles recorder. Python 3.10+, no third-party dependencies."""
import argparse
import hmac
import ipaddress
import json
import os
import socket
import sqlite3
import struct
import threading
import time
from contextlib import closing
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

SENSORS = {"sensor.pv_power": "pv", "sensor.grid_power": "net"}


def crc(data):
    result = 65535
    for byte in data:
        result ^= byte
        for _ in range(8):
            result = (result >> 1) ^ (0xA001 if result & 1 else 0)
    return result


def varint(num):
    out = bytearray()
    while num >= 128:
        out.append((num & 127) | 128)
        num >>= 7
    return bytes(out + bytes([num]))


def request(page, now):
    stamp = datetime.fromtimestamp(now).strftime("%Y-%m-%d %H:%M:%S").encode()
    body = b"\x0a\x13" + stamp + b"\x10" + varint(page) + b"\x20" + varint(28800) + b"\x28" + varint(now)
    return struct.pack(">4sHHH", b"HM\xa3\x11", page+1, crc(body), len(body)+10) + body


def fields(data):
    pos = 0

    def integer():
        nonlocal pos
        value = 0
        for shift in range(0, 70, 7):
            if pos >= len(data):
                break
            byte = data[pos]
            pos += 1
            value |= (byte & 127) << shift
            if byte < 128:
                return value
        raise ValueError("varint")

    while pos < len(data):
        tag = integer()
        wire = tag & 7
        if wire == 0:
            value = integer()
        elif wire in (1, 2, 5):
            size = integer() if wire == 2 else (8 if wire == 1 else 4)
            if pos + size > len(data):
                raise ValueError("size")
            value = data[pos:pos+size]
            pos += size
        else:
            raise ValueError("wire")
        yield tag >> 3, value


def decode(frame):
    if len(frame) < 10 or frame[:2] != b"HM" or struct.unpack(">HH", frame[6:10]) != (crc(frame[10:]), len(frame)):
        raise ValueError("frame")
    values = {}
    for field, value in fields(frame[10:]):
        values.setdefault(field, value)
    net = None
    if 6 in values:
        raw = dict(fields(values[6])).get(3, 0)
        net = ((raw + 2**31) % 2**32 - 2**31) * 10
    return values.get(3, 1), values.get(2, 0), round(values.get(12, 0) / 10), net


def read_dtu(host):
    pages = []
    for i in range(16):
        if i:
            time.sleep(2)
        with socket.create_connection((host, 10081), timeout=5) as conn:
            conn.sendall(request(i, int(time.time())))
            with conn.makefile("rb") as source:
                head = source.read(10)
                if len(head) != 10 or not 10 <= int.from_bytes(head[8:], "big") <= 32768:
                    raise ValueError("length")
                pages.append(decode(head + source.read(int.from_bytes(head[8:], "big") - 10)))
        if i + 1 >= pages[0][0]:
            return max(p[1] for p in pages), max(p[2] for p in pages), next((p[3] for p in pages if p[3] is not None), None)
    raise ValueError("pages")


def connect(path):
    db = sqlite3.connect(path)
    db.row_factory = sqlite3.Row
    return db


def record(db, host):
    last = None
    since = time.monotonic()
    while True:
        try:
            stamp, pv, net = read_dtu(host)
            if stamp != last:
                last, since = stamp, time.monotonic()
            if stamp > 0 and time.monotonic() - since < 180:
                now = int(time.time())
                with closing(connect(db)) as conn, conn:
                    conn.execute("INSERT OR REPLACE INTO samples VALUES (?,?,?)", (now, pv, net))
                    conn.execute("DELETE FROM samples WHERE ts < ?", (now - 31*86400,))
        except (OSError, ValueError, TypeError, OverflowError, sqlite3.Error) as exc:
            print("Sample skipped:", type(exc).__name__, flush=True)
        time.sleep(10)


def state(row, entity):
    return {"entity_id": entity, "state": str(row[SENSORS[entity]]),
            "attributes": {"unit_of_measurement": "W"},
            "last_updated": datetime.fromtimestamp(row["ts"], timezone.utc).isoformat()}


def epoch(value):
    return datetime.fromisoformat(value.replace("Z", "+00:00")).timestamp()


def query(conn, url):
    route = urlsplit(url)
    if route.path == "/live":
        rows = conn.execute("SELECT * FROM samples WHERE ts >= ? ORDER BY ts DESC LIMIT 8640",
                            (time.time()-86400,)).fetchall()
        return {"latest": dict(rows[0]) if rows else None,
                "series": [[r["ts"], r["pv"]] for r in reversed(rows)]}
    if route.path.startswith("/api/states/"):
        entity = route.path.removeprefix("/api/states/")
        row = conn.execute("SELECT * FROM samples ORDER BY ts DESC LIMIT 1").fetchone()
        if entity in SENSORS and row and row[SENSORS[entity]] is not None:
            return state(row, entity)
    if route.path.startswith("/api/history/period/"):
        params = parse_qs(route.query)
        ids = set(params["filter_entity_id"][0].split(","))
        start = epoch(route.path.removeprefix("/api/history/period/"))
        end = epoch(params["end_time"][0])
        if not ids <= SENSORS.keys() or not 0 < end - start <= 7200:
            raise ValueError("period")
        rows = conn.execute("SELECT * FROM samples WHERE ts >= ? AND ts < ? ORDER BY ts", (start, end)).fetchall()
        return [[state(row, entity) for row in rows if row[SENSORS[entity]] is not None] for entity in ids]
    return None


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        if self.path == "/":
            return self.reply(200, Path(__file__).with_name("monitor.html").read_bytes(), "text/html; charset=utf-8")
        if not hmac.compare_digest(self.headers.get("Authorization", "").encode(), self.server.auth):
            return self.reply(401, b"{}")
        try:
            with closing(connect(self.server.db)) as conn:
                value = query(conn, self.path)
            self.reply(404 if value is None else 200, json.dumps(value).encode())
        except (KeyError, IndexError, ValueError, OverflowError):
            self.reply(400, b"{}")

    def reply(self, status, body, mime="application/json"):
        self.send_response(status)
        self.send_header("Content-Type", mime)
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Frame-Options", "DENY")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("host", type=ipaddress.IPv4Address)
    parser.add_argument("--db", type=Path, required=True)
    args = parser.parse_args()
    if not any(args.host in ipaddress.ip_network(x) for x in ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")):
        parser.error("Private IPv4 required")
    token = os.environ.get("SOLARDREAM_TOKEN", "")
    if len(token) < 32 or not token.isascii() or any(c.isspace() for c in token):
        parser.error("Set SOLARDREAM_TOKEN to a random ASCII token (32+ characters, no spaces)")
    with closing(connect(args.db)) as conn:
        conn.execute("CREATE TABLE IF NOT EXISTS samples(ts INTEGER PRIMARY KEY, pv INTEGER NOT NULL, net INTEGER)")
    with ThreadingHTTPServer(("127.0.0.1", 8765), Handler) as server:
        server.auth = ("Bearer " + token).encode()
        server.db = args.db
        threading.Thread(target=record, args=(args.db, str(args.host)), daemon=True).start()
        server.serve_forever()


if __name__ == "__main__":
    main()
