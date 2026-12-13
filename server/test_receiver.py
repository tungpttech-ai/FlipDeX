import io
import json
import sqlite3
import tempfile
import unittest
from contextlib import closing
from unittest.mock import patch

import receiver

REPORT = dict(id="20c199a6-eaa3-4a3d-87a2-bb4499fc70aa", kind="CRASH",
              time=1797117100123, version=2, sdk=35, exception="java.lang.IllegalStateException",
              frames=["dev.flipdex.App.start:42"])


class ReceiverTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.enterContext(patch.object(receiver, "DB", folder.name + "/db"))

    def send(self, data=REPORT, **options):
        body = json.dumps(data).encode()
        env = {"PATH_INFO": "/v1/reports", "REQUEST_METHOD": "POST",
               "CONTENT_TYPE": "application/json", "CONTENT_LENGTH": str(len(body)),
               "wsgi.input": io.BytesIO(body)}
        return receiver.receive(env | options)[:3]

    def test_retry_and_expiry(self):
        self.assertEqual(self.send(), "204")
        with closing(sqlite3.connect(receiver.DB)) as db:
            db.execute("INSERT INTO reports VALUES ('expired',0,'{}')")
            db.commit()
            self.assertEqual(self.send(), "204")
            rows = db.execute("SELECT payload FROM reports").fetchall()
            self.assertEqual([json.loads(r[0]) for r in rows], [REPORT])

    def test_invalid(self):
        for data in [None, dict(REPORT, message="private"), dict(REPORT, sdk=True),
                     dict(REPORT, frames=["other.App.run:1"]), dict(REPORT, kind="unknown")]:
            self.assertEqual(self.send(data), "400")
        self.assertEqual(self.send(CONTENT_LENGTH="17000"), "413")
        self.assertEqual(self.send(CONTENT_TYPE="text/plain"), "415")
        self.assertEqual(self.send(REQUEST_METHOD="GET"), "405")
        self.assertEqual(self.send(PATH_INFO="/"), "404")
