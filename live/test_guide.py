"""Offline checks for the local bridge. Run python -m unittest discover -s live."""
import http.client
import json
import threading
import unittest
from unittest.mock import Mock

from guide import Server, payload

OFFER = "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\n"


class BrokerTest(unittest.TestCase):
    def setUp(self):
        self.mock = Mock(return_value="v=0\r\n")
        self.srv = Server(0, self.mock)
        self.thread = threading.Thread(target=self.srv.serve_forever, kwargs={"poll_interval": 0.02})
        self.thread.start()

    def tearDown(self):
        self.srv.shutdown()
        self.thread.join()
        self.srv.server_close()

    def send(self, code=None, data=None, origin=None):
        headers = {"Authorization": "Bearer " + (code or self.srv.code), "Content-Type": "application/json"}
        if origin:
            headers["Origin"] = origin
        con = http.client.HTTPConnection(*self.srv.server_address, timeout=2)
        try:
            con.request("POST", "/session", json.dumps(data or {"sdp": OFFER}), headers)
            res = con.getresponse()
            return res.status, json.loads(res.read())
        finally:
            con.close()

    def test_denials_are_free(self):
        self.assertRegex(self.srv.code, r"^[0-9]{16}$")
        self.assertEqual(self.send("invalid")[0], 401)
        self.assertEqual(self.send(origin="https://example.org")[0], 403)
        self.assertEqual(self.send(data={"sdp": "invalid"})[0], 400)
        self.srv.deadline = 0
        self.assertEqual(self.send()[0], 401)
        self.mock.assert_not_called()

    def test_one_offer_and_no_overrides(self):
        self.assertEqual(self.send(data={"sdp": OFFER, "session": {"model": "other"}}),
                         (201, {"sdp": "v=0\r\n"}))
        self.assertEqual(self.send()[0], 401)
        self.mock.assert_called_once_with(OFFER)
        body = payload(OFFER)
        self.assertEqual(body["transport"], {"type": "webrtc", "sdp": OFFER})
        self.assertEqual(body["session"]["model"], "gpt-live-1.2")
        self.assertEqual(body["session"]["delegation"], {"type": "client"})
        self.assertFalse(body["session"]["store"])
        self.assertEqual(body["session"]["input"][0]["content"][0]["type"], "input_text")

    def test_timeout_consumes_ticket(self):
        self.mock.side_effect = TimeoutError()
        self.assertEqual(self.send()[0], 502)
        self.assertEqual(self.send()[0], 401)
        self.mock.assert_called_once()
