import json
import sqlite3
import threading
import unittest
from http.client import HTTPConnection
from pathlib import Path
from tempfile import TemporaryDirectory
from http.server import ThreadingHTTPServer
import solar_bridge as bridge


class BridgeTest(unittest.TestCase):
    def test_golden_frames(self):
        fixtures = Path(__file__).resolve().parents[1] / "app/src/test/resources/fixtures"
        frame = (fixtures / "golden_single.bin").read_bytes()
        self.assertEqual(bridge.decode(frame)[2:], (2410, -1430))
        self.assertIsNone(bridge.decode((fixtures / "golden_page0_of2.bin").read_bytes())[3])
        with self.assertRaises(ValueError):
            bridge.decode(frame[:-1])
        self.assertEqual(dict(bridge.fields(bridge.request(2, 1792463400)[10:]))[2], 2)

    def test_local_api(self):
        with TemporaryDirectory() as tmp, ThreadingHTTPServer(("127.0.0.1", 0), bridge.Handler) as server:
            server.auth = b"Bearer test"
            server.db = Path(tmp) / "log.db"
            db = sqlite3.connect(server.db)
            db.execute("CREATE TABLE samples(ts INTEGER PRIMARY KEY, pv INTEGER, net INTEGER)")
            db.executemany("INSERT INTO samples VALUES (?,?,?)", [(10,1100,None),(20,1500,-450)])
            db.commit()
            db.close()
            threading.Thread(target=server.serve_forever, daemon=True).start()
            try:
                def get(path, auth="Bearer test"):
                    client = HTTPConnection(*server.server_address, timeout=3)
                    client.request("GET", path, headers={"Authorization": auth})
                    response = client.getresponse()
                    body = json.loads(response.read())
                    client.close()
                    return response.status, body
                self.assertEqual(get("/live", "wrong")[0], 401)
                self.assertEqual(get("/api/states/sensor.grid_power")[1]["state"], "-450")
                path = "/api/history/period/1970-01-01T00:00:00Z?filter_entity_id=sensor.pv_power&end_time=1970-01-01T00:00:20Z"
                self.assertEqual(get(path)[1][0][0]["state"], "1100")
                self.assertEqual(len(get(path)[1][0]), 1)
                self.assertEqual(get("/api/states/sensor.unknown")[0], 404)
            finally:
                server.shutdown()
