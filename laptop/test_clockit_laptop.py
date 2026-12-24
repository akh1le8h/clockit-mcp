"""python3 -m unittest discover -s laptop"""

import contextlib
import http.server
import io
import json
import os
import plistlib
import shutil
import socket
import socketserver
import stat
import struct
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
import clockit_laptop as laptop  # noqa: E402

KEY = "ckd_d_test_not-a-real-key"
T0 = 1_797_000_000.0
POSIX = os.name == "posix"


class FakeServer:
    """A real HTTP server on localhost. `answers` is a list of (status, headers, body)."""

    def __init__(self):
        self.requests = []
        self.answers = []
        fake = self

        class Handler(http.server.BaseHTTPRequestHandler):
            def answer(self):
                body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
                fake.requests.append((self.command, self.path, dict(self.headers), body))
                status, headers, text = fake.answers.pop(0) if fake.answers else (200, {}, "{}")
                self.send_response(status)
                for name, value in headers.items():
                    self.send_header(name, value)
                self.end_headers()
                self.wfile.write(text.encode())

            do_GET = do_POST = answer

            def log_message(self, *args):
                pass

        class Http(http.server.ThreadingHTTPServer):
            def server_bind(self):  # without looking up the host name, which can be slow
                socketserver.TCPServer.server_bind(self)
                self.server_name, self.server_port = self.server_address[:2]

        self._http = Http(("127.0.0.1", 0), Handler)
        self.origin = "http://127.0.0.1:%d" % self._http.server_port
        threading.Thread(target=self._http.serve_forever, kwargs={"poll_interval": 0.01}, daemon=True).start()

    @property
    def beats(self):
        return [json.loads(body) for _, _, _, body in self.requests]

    def close(self):
        self._http.shutdown()
        self._http.server_close()


class WithServer(unittest.TestCase):
    def setUp(self):
        self.fake = FakeServer()
        self.addCleanup(self.fake.close)
        self.server = laptop.Server(self.fake.origin, KEY)


class Addresses(unittest.TestCase):
    def test_accepts(self):
        for given, origin in [
            ("https://clockit.example.workers.dev", "https://clockit.example.workers.dev"),
            (" https://clock.example.org:8443/ ", "https://clock.example.org:8443"),
            ("http://localhost:8787", "http://localhost:8787"),
            ("http://127.0.0.1:8787/", "http://127.0.0.1:8787"),
            ("http://[::1]:8787", "http://[::1]:8787"),
        ]:
            self.assertEqual(laptop.check_server(given), origin)

    def test_refuses(self):
        for given in [
            "http://clockit.example.org",
            "http://localhost.example.org",
            "ftp://localhost",
            "clockit.example.org",
            "https://",
            "https://user@example.org",
            "https://example.org/setup",
            "https://example.org?x=1",
            "https://example.org:port",
        ]:
            with self.subTest(given), self.assertRaises(laptop.Problem):
                laptop.check_server(given)

    def test_keys(self):
        self.assertEqual(laptop.check_key(" %s\n" % KEY), KEY)
        for key in ("", "cka_abcdefghijk", "ckd_", "ckd_abcdefgh\r\nX-Evil: 1", "ckd_abc defgh"):
            with self.subTest(key), self.assertRaises(laptop.Problem):
                laptop.check_key(key)


class Sending(WithServer):
    def test_request(self):
        self.server.send({"at": 1, "idle_s": 2})
        (method, path, headers, body), = self.fake.requests
        self.assertEqual((method, path), ("POST", "/api/activity"))
        self.assertEqual(headers["Authorization"], "Bearer " + KEY)
        self.assertEqual(headers["Content-Type"], "application/json")
        self.assertEqual(json.loads(body), {"at": 1, "idle_s": 2})
        self.assertNotIn(KEY, path)

    def test_removed_key(self):
        self.fake.answers = [(401, {}, "{}")]
        with self.assertRaises(laptop.KeyRemoved):
            self.server.send({})

    def test_error_text_and_retry_after(self):
        self.fake.answers = [(429, {"Retry-After": "900"}, '{"error":"locked","message":"Too many tries\\u0007"}')]
        with self.assertRaises(laptop.SendError) as caught:
            self.server.send({})
        self.assertEqual(str(caught.exception), "The server answered 429: Too many tries")
        self.assertEqual(caught.exception.retry_after, 900)

    def test_strange_answers(self):
        self.fake.answers = [(500, {"Retry-After": "Wed, 21 Oct 2026 07:28:00 GMT"}, "<html>"), (502, {}, '["x"]')]
        for status in (500, 502):
            with self.assertRaises(laptop.SendError) as caught:
                self.server.send({})
            self.assertEqual(str(caught.exception), "The server answered %d" % status)
            self.assertEqual(caught.exception.retry_after, 0)

    def test_the_key_does_not_follow_redirects(self):
        other = FakeServer()
        self.addCleanup(other.close)
        for status in (301, 302, 303, 307, 308):
            self.fake.answers = [(status, {"Location": other.origin + "/api/activity"}, "")]
            with self.assertRaises(laptop.SendError):
                self.server.send({})
        self.assertEqual(other.requests, [])

    def test_no_server(self):
        self.fake.close()
        with self.assertRaises(laptop.SendError):
            self.server.send({})
        self.fake = FakeServer()  # for the cleanup


class Beats(unittest.TestCase):
    def setUp(self):
        self.sent = []
        self.error = None
        self.heart = laptop.Heart(self.send)
        self.now = T0

    def send(self, body):
        if self.error:
            raise self.error
        self.sent.append(body)

    def look(self, idle, after=60):
        self.now += after
        try:
            return self.heart.look(self.now, idle)
        except laptop.SendError:
            return "error"

    def covered(self):
        """What the server counts for each beat, in seconds since T0."""
        return [
            (round(beat.get("since", used) / 1000 - T0), round(used / 1000 - T0))
            for beat in self.sent
            for used in [beat["at"] - beat["idle_s"] * 1000]
        ]

    @staticmethod
    def ms(seconds):
        return int(seconds * 1000)

    def test_in_use(self):
        self.assertEqual(self.look(12.7), "sent")
        first = self.now
        self.assertEqual(self.sent, [{"at": self.ms(first), "idle_s": 12}])
        self.assertEqual(self.look(0), "sent")
        self.assertEqual(self.sent[1], {"at": self.ms(self.now), "idle_s": 0, "since": self.ms(first - 12.7)})

    def test_only_idle_under_a_minute_counts(self):
        self.assertEqual(self.look(59.9), "sent")
        self.assertEqual(self.look(60), "idle")
        self.assertEqual(self.look(None), "idle")
        self.assertEqual(len(self.sent), 1)

    def test_a_break_is_not_filled_in(self):
        self.look(0)
        self.look(70)
        self.look(130)
        self.look(5)
        self.assertNotIn("since", self.sent[-1])

    def test_failed_beats_are_filled_in(self):
        self.look(0)
        good = self.now
        self.error = laptop.SendError("no")
        self.assertEqual(self.look(0), "error")
        self.error = None
        self.assertEqual(self.look(0), "sent")
        self.assertEqual(self.sent[-1]["since"], self.ms(good))

    def test_failures_after_a_break_start_at_the_first_of_them(self):
        self.look(0)
        self.look(90)
        self.error = laptop.SendError("no")
        self.look(10)
        first = self.now - 10
        self.error = None
        self.look(0)
        self.assertEqual(self.sent[-1]["since"], self.ms(first))

    def test_backs_off_and_loses_nothing(self):
        self.error = laptop.SendError("no")
        results = [self.look(0) for _ in range(24)]
        tries = [i for i, result in enumerate(results) if result == "error"]
        self.assertEqual(tries, [0, 1, 3, 7, 15, 23])
        self.assertEqual(set(results), {"error", "held"})
        self.error = None
        while self.look(0) == "held":
            pass
        self.assertEqual(self.covered(), [(60, round(self.now - T0))])
        self.assertEqual(self.look(0), "sent")  # and back to normal

    def test_at_most_twelve_hours(self):
        self.error = laptop.SendError("no")
        for _ in range(13 * 60):
            self.look(0)
        self.error = None
        while self.look(0) == "held":
            pass
        self.assertEqual(self.sent[-1]["since"], self.ms(self.now - 12 * 3600))

    def test_offline_then_idle(self):
        self.look(0)  # delivered, at 60
        self.error = laptop.SendError("no")
        self.look(0)
        self.look(10)  # last use, at 170
        self.look(70)
        self.look(None)  # locked
        self.error = None
        while self.look(None) == "held":
            pass
        self.assertEqual(self.covered(), [(60, 60), (60, 170)])
        self.assertEqual(self.sent[-1]["idle_s"], round(self.now - T0 - 170))
        self.assertEqual({self.look(None) for _ in range(60)}, {"idle"})
        self.assertEqual(len(self.sent), 2)
        self.assertEqual(self.look(0), "sent")
        self.assertNotIn("since", self.sent[-1])

    def test_idle_seconds_grow_until_delivered(self):
        tried = []

        def refuse(body):
            tried.append(body)
            raise laptop.SendError("no")

        self.heart = laptop.Heart(refuse)
        self.look(0)
        for minute in range(1, 16):
            self.look(minute * 60)
        self.assertEqual([body["idle_s"] for body in tried], [0, 60, 180, 420, 900])
        self.assertEqual({body["at"] - body["idle_s"] * 1000 for body in tried}, {self.ms(T0 + 60)})

    def test_undelivered_stretches_stay_apart(self):
        self.error = laptop.SendError("no")
        for idle in (0, 0, 60, 120, 180, 240, 0, 0, 60):
            self.look(idle)
        self.error = None
        while self.look(120) == "held":
            pass
        self.assertEqual(self.covered(), [(60, 120), (420, 480)])

    def test_only_what_is_left_is_sent_again(self):
        self.error = laptop.SendError("no")
        for idle in (0, 60, 0, 60):
            self.look(idle)
        self.error = None
        first_only = self.heart._send = mock.Mock(side_effect=[None, laptop.SendError("no")])
        while self.look(120) != "error":
            pass
        self.assertEqual(first_only.call_count, 2)
        self.heart._send = self.send
        self.look(180)
        self.assertEqual(self.covered(), [(180, 180)])

    def test_undelivered_use_survives_sleep(self):
        self.error = laptop.SendError("no")
        self.look(0)
        self.look(0)
        self.look(5)  # last use, at 175, then the lid is closed
        self.assertEqual(self.look(20, after=8 * 3600), "error")  # no network yet
        self.error = None
        self.assertEqual(self.look(80), "sent")
        self.assertEqual(self.covered(), [(60, 175)])
        self.assertEqual(self.look(140), "idle")
        self.assertEqual(len(self.sent), 1)

    def test_undelivered_use_is_forgotten_after_two_days(self):
        self.error = laptop.SendError("no")
        self.look(0)
        self.error = None
        self.assertEqual(self.look(None, after=49 * 3600), "slept")
        self.assertEqual(self.sent, [])

    def test_retry_after(self):
        self.error = laptop.SendError("locked", retry_after=900)
        self.look(0)
        self.error = None
        self.assertEqual([self.look(0) for _ in range(15)], ["held"] * 14 + ["sent"])

    def test_sleep_is_not_use(self):
        self.look(0)
        # Eight hours with the lid closed. This clock didn't run meanwhile, so the
        # laptop still says it was used moments ago
        self.assertEqual(self.look(20, after=8 * 3600), "slept")
        self.assertEqual(self.look(80), "idle")
        self.assertEqual(len(self.sent), 1)
        self.assertEqual(self.look(3), "sent")
        self.assertNotIn("since", self.sent[-1])

    def test_clock_set_back(self):
        self.look(0)
        self.assertEqual(self.look(0, after=-3600), "slept")
        self.assertEqual(self.look(0), "sent")
        self.assertNotIn("since", self.sent[-1])

    def test_clock_set_back_with_undelivered_use(self):
        self.error = laptop.SendError("no")
        self.look(0)
        self.error = None
        self.assertEqual(self.look(0, after=-3600), "sent")
        self.assertEqual(self.sent[-1]["idle_s"], 60)

    def test_removed_key_stops(self):
        self.error = laptop.KeyRemoved("gone")
        with self.assertRaises(laptop.KeyRemoved):
            self.look(0)


class Script:
    """Stands in for a laptop: a list of idle times, or errors to raise."""

    def __init__(self, idles):
        self.idles = list(idles)
        self.source = mock.Mock()
        self.source.name = "test"

    def idle(self):
        value = self.idles.pop(0)
        if isinstance(value, Exception):
            raise value
        return value


class Loop(WithServer):
    def run_loop(self, idles):
        now = [T0]
        log, output = laptop.Log(verbose=False), io.StringIO()
        script = Script(idles)
        with contextlib.redirect_stderr(output):
            try:
                laptop.loop(
                    self.server, script, log, stay=lambda: bool(script.idles),
                    sleep=lambda s: now.__setitem__(0, now[0] + s), clock=lambda: now[0],
                )  # fmt: skip
            finally:
                self.output = output.getvalue()

    def test_sends_while_in_use(self):
        self.run_loop([5, 5, 100, None, laptop.Unavailable("no desktop"), laptop.Unavailable("no desktop"), 5])
        self.assertEqual([beat["at"] for beat in self.fake.beats], [int((T0 + s) * 1000) for s in (0, 60, 360)])
        self.assertEqual(self.output.count("no desktop"), 1)
        self.assertNotIn(KEY, self.output)

    def test_stops_on_401(self):
        self.fake.answers = [(200, {}, "{}"), (401, {}, "{}")]
        with self.assertRaises(laptop.KeyRemoved):
            self.run_loop([5] * 10)
        self.assertEqual(len(self.fake.requests), 2)

    def test_goes_on_after_errors(self):
        self.fake.answers = [(503, {}, "")] * 2
        self.run_loop([0] * 5)
        self.assertEqual(len(self.fake.requests), 4)
        self.assertEqual(self.fake.beats[2]["since"], int(T0 * 1000))
        self.assertEqual(self.output.count("503"), 1)
        self.assertIn("Connected", self.output)


class SlowSending(unittest.TestCase):
    def covered(self, takes, rounds=30):
        """Use without a break. All but the last try fail, after `takes` seconds each."""
        now, sent, turn = [T0], [], [0]

        class Server:
            def send(self, body):
                if turn[0] < rounds:
                    now[0] += takes
                    raise laptop.SendError("Can't reach the server")
                sent.append(body)

        def stay():
            turn[0] += 1
            return turn[0] <= rounds + 10 and not sent

        def sleep(seconds):
            now[0] += seconds

        with contextlib.redirect_stderr(io.StringIO()):
            laptop.loop(Server(), Script([0] * (rounds + 10)), laptop.Log(), stay, sleep, lambda: now[0])
        (beat,) = sent
        return beat.get("since", beat["at"]) / 1000 - T0, now[0] - T0

    def test_a_slow_network_is_not_sleep(self):
        since, end = self.covered(90)
        self.assertEqual(since, 0)
        self.assertGreater(end, 30 * 60)

    def test_sleep_while_sending_is_sleep(self):
        since, _ = self.covered(3 * 3600)
        self.assertGreater(since, 3 * 3600)


class Once(WithServer):
    def test_messages(self):
        self.assertIn("Sent.", laptop.once(self.server, Script([5])))
        self.assertIn("Nothing sent", laptop.once(self.server, Script([500])))
        self.assertIn("locked", laptop.once(self.server, Script([None])))
        self.assertEqual(len(self.fake.requests), 1)
        with self.assertRaisesRegex(laptop.Problem, "no desktop"):
            laptop.once(self.server, Script([laptop.Unavailable("no desktop")]))


class Windows(unittest.TestCase):
    def test_tick_count_wraps(self):
        self.assertEqual(laptop.ticks_between(1000, 13_000), 12_000)
        self.assertEqual(laptop.ticks_between(0xFFFFFFFF - 999, 4000), 5000)
        self.assertEqual(laptop.ticks_between(13_010, 13_000), 0)  # input between the two calls

    def test_lock(self):
        def info(state, flags, level=1):
            return struct.pack("=5I", level, 0, 3, state, flags) + b"\0" * 200

        self.assertFalse(laptop.session_locked(info(0, 1)))
        self.assertTrue(laptop.session_locked(info(0, 0)))
        self.assertTrue(laptop.session_locked(info(4, 1)))  # another user is signed in
        self.assertFalse(laptop.session_locked(info(0, 0xFFFFFFFF)))  # unknown
        self.assertFalse(laptop.session_locked(b""))

    def test_idle(self):
        def last_input(pointer):
            pointer._obj.time = 5000
            return 1

        user32, kernel32, wtsapi32 = mock.Mock(), mock.Mock(), mock.Mock()
        user32.GetLastInputInfo.side_effect = last_input
        kernel32.GetTickCount.return_value = 17_000
        wtsapi32.WTSQuerySessionInformationW.return_value = 0
        dlls = {"user32": user32, "kernel32": kernel32, "wtsapi32": wtsapi32}
        with mock.patch.object(laptop.ctypes, "WinDLL", dlls.get, create=True):
            self.assertEqual(laptop.WindowsIdle().idle(), 12)


class Mac(unittest.TestCase):
    def root(self, **user):
        return plistlib.dumps({"IOConsoleUsers": [dict({"kCGSSessionUserIDKey": 501}, **user)]})

    def test_lock(self):
        self.assertFalse(laptop.mac_locked(self.root(kCGSSessionOnConsoleKey=True), 501))
        self.assertTrue(laptop.mac_locked(self.root(kCGSSessionOnConsoleKey=True, CGSSessionScreenIsLocked=True), 501))
        self.assertTrue(laptop.mac_locked(self.root(kCGSSessionOnConsoleKey=False), 501))
        self.assertTrue(laptop.mac_locked(self.root(kCGSSessionOnConsoleKey=True), 502))
        self.assertFalse(laptop.mac_locked(b"nonsense", 501))

    def test_idle(self):
        answers = [
            self.root(kCGSSessionOnConsoleKey=True),
            b'+-o IOHIDSystem  <class IOHIDSystem>\n    {\n      "HIDIdleTime" = 4500000000\n    }\n',
        ]
        with mock.patch.object(laptop, "run", side_effect=answers), mock.patch.object(
            laptop.os, "getuid", lambda: 501, create=True
        ):
            self.assertEqual(laptop.MacIdle().idle(), 4.5)


def missing(*_, **__):
    raise laptop.Unavailable("missing")


class Linux(unittest.TestCase):
    def test_gnome(self):
        with mock.patch.object(laptop, "run", return_value=b"t 90500\n"):
            self.assertEqual(laptop.MutterIdle().idle(), 90.5)
        with mock.patch.object(laptop, "run", side_effect=[laptop.Unavailable("no busctl"), b"(uint64 1500,)\n"]):
            self.assertEqual(laptop.MutterIdle().idle(), 1.5)

    def test_logind(self):
        def idle(**values):
            session = dict({"Type": "wayland", "IdleHint": "no", "IdleSinceHint": "0"}, **values)
            with mock.patch.object(laptop, "login_session", return_value=session):
                return laptop.LogindIdle().idle()

        ago = str(int((time.time() - 300) * 1e6))
        self.assertAlmostEqual(idle(IdleHint="yes", IdleSinceHint=ago), 300, delta=5)
        self.assertEqual(idle(IdleSinceHint=ago), 0)
        with self.assertRaises(laptop.Unavailable):
            idle()  # never reported
        with self.assertRaises(laptop.Unavailable):
            idle(Type="tty", IdleSinceHint=ago)

    def test_login_session(self):
        answers = [b"Display=2\n", b"Type=x11\nActive=yes\nLockedHint=no\n"]
        with mock.patch.object(laptop, "run", side_effect=answers) as run, mock.patch.object(
            laptop.os, "getuid", lambda: 1000, create=True
        ):
            self.assertEqual(laptop.login_session(), {"Type": "x11", "Active": "yes", "LockedHint": "no"})
        self.assertEqual(run.call_args[0][:3], ("loginctl", "show-session", "2"))

    def pick(self, session=None, **sources):
        """The name of the first source that works, given what each does."""
        names = ("MutterIdle", "WaylandIdle", "X11Idle", "LogindIdle")
        kinds = {}
        for name in names:
            kind = mock.Mock(side_effect=sources.get(name, laptop.Unavailable("no")))
            if name in sources and not isinstance(sources[name], Exception):
                source = mock.Mock()
                source.name = name
                source.idle.return_value = sources[name]
                kind = mock.Mock(return_value=source)
            kinds[name] = kind
        with mock.patch.multiple(laptop, refresh_environment=mock.DEFAULT, **kinds), mock.patch.object(
            laptop, "login_session", return_value=session or {}
        ), mock.patch.dict(os.environ, clear=True):
            source = laptop.LinuxIdle()
            return source.name, source.idle()

    def test_order(self):
        self.assertEqual(self.pick(MutterIdle=1, X11Idle=2), ("MutterIdle", 1))
        self.assertEqual(self.pick(WaylandIdle=1, X11Idle=2), ("WaylandIdle", 1))
        self.assertEqual(self.pick(X11Idle=2, LogindIdle=3), ("X11Idle", 2))
        with self.assertRaises(laptop.Unavailable):
            self.pick()

    def test_x11_is_not_trusted_under_wayland(self):
        without = laptop.NoIdleProtocol("no")
        self.assertEqual(self.pick(WaylandIdle=without, X11Idle=2, LogindIdle=3)[0], "LogindIdle")
        self.assertEqual(self.pick(session={"Type": "wayland"}, X11Idle=2, LogindIdle=3)[0], "LogindIdle")

    def test_locked_or_switched_away(self):
        self.assertIsNone(self.pick(session={"LockedHint": "yes", "Active": "yes"}, X11Idle=2)[1])
        self.assertIsNone(self.pick(session={"LockedHint": "no", "Active": "no"}, X11Idle=2)[1])

    def test_environment_fills_gaps_only(self):
        shown = b"DISPLAY=:1\nWAYLAND_DISPLAY=wayland-0\nXAUTHORITY=$'/tmp/a b'\nSECRET=x\n"
        with mock.patch.object(laptop, "run", return_value=shown), mock.patch.dict(
            os.environ, {"DISPLAY": ":0"}, clear=True
        ):
            laptop.refresh_environment()
            self.assertEqual(dict(os.environ), {"DISPLAY": ":0", "WAYLAND_DISPLAY": "wayland-0"})

    def test_a_broken_source_is_replaced(self):
        first, second = mock.Mock(), mock.Mock()
        first.idle.side_effect = laptop.Unavailable("closed")
        second.idle.return_value = 7
        with mock.patch.object(laptop, "LinuxIdle", side_effect=[first, second]), mock.patch.object(
            laptop, "PLATFORM", "linux"
        ):
            machine = laptop.Laptop()
            with self.assertRaises(laptop.Unavailable):
                machine.idle()
            self.assertEqual(machine.idle(), 7)


@unittest.skipUnless(hasattr(socket, "AF_UNIX") and POSIX, "needs Unix sockets")
class Wayland(unittest.TestCase):
    """Against a small compositor that knows as much of the protocol as we use."""

    def compositor(self, interfaces):
        folder = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, folder)
        listener = socket.socket(socket.AF_UNIX)
        listener.bind(folder + "/wayland-9")
        listener.listen(1)
        self.addCleanup(listener.close)
        self.asked = []
        self.ready = threading.Event()

        def read(connection):
            head = b""
            while len(head) < 8:
                more = connection.recv(8 - len(head))
                if not more:
                    return None
                head += more
            target, word = struct.unpack("=II", head)
            return target, word & 0xFFFF, connection.recv((word >> 16) - 8) if word >> 16 > 8 else b""

        def serve():
            self.connection, _ = listener.accept()
            self.addCleanup(self.connection.close)
            while True:
                request = read(self.connection)
                if request is None:
                    return
                self.asked.append(request)
                target, opcode, data = request
                if (target, opcode) == (1, 1):
                    for number, (interface, version) in enumerate(interfaces, 1):
                        text = interface.encode() + b"\0"
                        text += b"\0" * (-len(text) % 4)
                        head = struct.pack("=II", number, len(interface) + 1)
                        self.event(2, 0, head + text + struct.pack("=I", version))
                elif (target, opcode) == (1, 0):
                    self.event(struct.unpack("=I", data)[0], 0, struct.pack("=I", 0))
                elif target == 5:
                    self.ready.set()

        def quietly():
            with contextlib.suppress(OSError):  # closed at the end of the test
                serve()

        threading.Thread(target=quietly, daemon=True).start()
        patch = mock.patch.dict(os.environ, {"XDG_RUNTIME_DIR": folder, "WAYLAND_DISPLAY": "wayland-9"})
        patch.start()
        self.addCleanup(patch.stop)

    def event(self, sender, opcode, data=b""):
        self.connection.sendall(struct.pack("=II", sender, (8 + len(data)) << 16 | opcode) + data)

    def wait_for(self, condition):
        end = time.monotonic() + 5
        while not condition():
            self.assertLess(time.monotonic(), end, "timed out")
            time.sleep(0.01)

    def source(self):
        source = laptop.WaylandIdle()
        source._known_from = 0  # don't wait for the first quiet period
        self.assertTrue(self.ready.wait(5))
        return source

    def test_idled_and_resumed(self):
        self.compositor([("wl_output", 4), ("wl_seat", 8), ("ext_idle_notifier_v1", 1)])
        source = self.source()
        self.assertEqual(self.asked[-1], (5, 1, struct.pack("=III", 6, 5000, 4)))
        self.assertEqual(source.idle(), 0)
        self.event(4, 0, struct.pack("=I", 3))  # the seat's capabilities, ignored
        self.event(6, 0)
        self.wait_for(source.idle)
        self.assertAlmostEqual(source.idle(), 5, delta=2)
        self.event(6, 1)
        self.wait_for(lambda: source.idle() == 0)
        self.connection.shutdown(socket.SHUT_RDWR)
        self.wait_for(lambda: source._ended)
        with self.assertRaises(laptop.Unavailable):
            source.idle()

    def test_version_2_leaves_out_apps_that_keep_the_screen_on(self):
        self.compositor([("ext_idle_notifier_v1", 3), ("wl_seat", 8)])
        self.source()
        self.assertEqual(self.asked[-1][:2], (5, 2))

    def test_without_the_protocol(self):
        self.compositor([("wl_seat", 8)])
        with self.assertRaises(laptop.NoIdleProtocol):
            laptop.WaylandIdle()

    def test_without_a_compositor(self):
        with mock.patch.dict(os.environ, {"XDG_RUNTIME_DIR": "/nonexistent", "WAYLAND_DISPLAY": "wayland-9"}):
            with self.assertRaises(laptop.Unavailable) as caught:
                laptop.WaylandIdle()
        self.assertNotIsInstance(caught.exception, laptop.NoIdleProtocol)


class Installing(WithServer):
    def setUp(self):
        super().setUp()
        folder = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, folder)
        self.home = Path(folder)
        environment = {
            "HOME": folder,
            "USERPROFILE": folder,
            "XDG_CONFIG_HOME": folder + "/config",
            "LOCALAPPDATA": folder + "/local",
            "APPDATA": folder + "/roaming",
        }
        for patch in (
            mock.patch.dict(os.environ, environment),
            mock.patch.object(laptop, "run", return_value=b""),
            mock.patch.object(laptop.subprocess, "Popen"),
            mock.patch.object(laptop, "Laptop", lambda: Script([5])),
        ):
            patch.start()
            self.addCleanup(patch.stop)

    def platform(self, name):
        patch = mock.patch.object(laptop, "PLATFORM", name)
        patch.start()
        self.addCleanup(patch.stop)

    def main(self, *arguments):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = laptop.main(list(arguments))
        self.output = out.getvalue() + err.getvalue()
        self.assertNotIn(KEY, self.output)
        return code

    def install(self):
        self.assertEqual(self.main("--server", self.fake.origin, "--key", KEY, "--install"), 0, self.output)

    def check(self, config, job):
        if POSIX:
            self.assertEqual(stat.S_IMODE(config.stat().st_mode), 0o600)
        stored = json.loads(config.read_text())
        self.assertEqual((stored["server"], stored["key"]), (self.fake.origin, KEY))
        self.assertTrue((config.parent / laptop.SCRIPT).exists())
        text = job.read_text()
        self.assertIn("--background", text)
        self.assertNotIn(KEY, text)
        for call in laptop.run.call_args_list + laptop.subprocess.Popen.call_args_list:
            self.assertNotIn(KEY, repr(call))

    def files(self):
        return [path for path in self.home.rglob("*") if path.is_file()]

    def test_linux(self):
        self.platform("linux")
        self.install()
        self.check(self.home / "config/clockit/laptop.json", self.home / "config/systemd/user/clockit-laptop.service")
        self.assertEqual(laptop.run.call_args[0], ("systemctl", "--user", "restart", "clockit-laptop.service"))
        self.assertEqual(self.main("--uninstall"), 0)
        self.assertEqual(self.files(), [])

    @unittest.skipUnless(POSIX, "needs user ids")
    def test_mac(self):
        self.platform("darwin")
        self.install()
        job = self.home / "Library/LaunchAgents/clockit.laptop.plist"
        self.check(self.home / "Library/Application Support/ClockIt/laptop.json", job)
        plist = plistlib.loads(job.read_bytes())
        self.assertEqual(plist["ProgramArguments"][2], "--background")
        self.assertEqual(laptop.run.call_args[0][:2], ("/bin/launchctl", "bootstrap"))
        self.assertEqual(self.main("--uninstall"), 0)
        self.assertEqual(self.files(), [])

    def test_windows(self):
        self.platform("win32")
        self.install()
        job = self.home / "roaming/Microsoft/Windows/Start Menu/Programs/Startup/clockit-laptop.cmd"
        self.check(self.home / "local/ClockIt/laptop.json", job)
        self.assertEqual(laptop.subprocess.Popen.call_args[0][0][2], "--background")
        self.assertEqual(self.main("--uninstall"), 0)
        self.assertEqual(self.files(), [])

    def test_windows_store_python(self):
        self.platform("win32")
        store = "C:\\Program Files\\WindowsApps\\PythonSoftwareFoundation.Python.3.12\\python.exe"
        with mock.patch.object(laptop.sys, "executable", store):
            self.assertEqual(self.main("--server", self.fake.origin, "--key", KEY, "--install"), 1)
        self.assertIn("python.org", self.output)
        self.assertEqual(self.files(), [])

    def test_removed_key_is_not_installed(self):
        self.platform("linux")
        self.fake.answers = [(401, {}, "{}")]
        self.assertEqual(self.main("--server", self.fake.origin, "--key", KEY, "--install"), 3)
        self.assertIn("/setup", self.output)
        self.assertEqual(self.files(), [])

    def test_installs_while_the_server_is_away(self):
        self.platform("linux")
        self.fake.answers = [(503, {}, "")]
        self.install()
        self.assertIn("Installing anyway", self.output)

    def test_without_systemd(self):
        self.platform("linux")
        laptop.run.side_effect = missing
        self.assertEqual(self.main("--server", self.fake.origin, "--key", KEY, "--install"), 1)
        self.assertIn("autostart", self.output)
        self.assertEqual(self.files(), [])

    def test_stored_key_is_used(self):
        self.platform("linux")
        self.assertEqual(self.main("--once"), 1)
        self.install()
        self.assertEqual(self.main("--once"), 0)
        self.assertEqual(len(self.fake.requests), 2)

    def test_background_stops_when_replaced(self):
        self.platform("win32")
        self.install()
        old = laptop.load_config()

        def loop(server, machine, log, stay):
            self.assertTrue(stay())
            self.install()
            self.assertFalse(stay())
            self.assertNotEqual(laptop.load_config()["job"], old["job"])
            raise laptop.KeyRemoved("The key was removed.")

        with mock.patch.object(laptop, "loop", loop):
            self.assertEqual(laptop.main(["--background"]), 0)
        log = laptop.home_dir() / "laptop.log"
        self.assertIn("The key was removed.", log.read_text())
        self.main("--uninstall")
        self.assertEqual(laptop.main(["--background"]), 0)

    def test_special_characters_in_paths(self):
        unit = laptop.SystemdJob().text(['/home/a b/50% "$x"/python3', "s.py"])
        self.assertIn('ExecStart="/home/a b/50%% \\"$$x\\"/python3" "s.py"\n', unit)
        self.assertIn('"C:\\50%% off\\pythonw.exe"', laptop.WindowsJob().text(["C:\\50% off\\pythonw.exe"]))


class RealMachine(unittest.TestCase):
    """The parts that CI can only try on the system itself."""

    def check(self, source):
        idle = source().idle()
        print("%s says %s" % (source.name, "locked" if idle is None else "%.1f s idle" % idle), file=sys.stderr)
        self.assertTrue(idle is None or 0 <= idle < 50 * 86400, idle)

    @unittest.skipUnless(sys.platform == "win32", "Windows")
    def test_windows(self):
        self.check(laptop.WindowsIdle)

    @unittest.skipUnless(sys.platform == "darwin", "macOS")
    def test_mac(self):
        self.check(laptop.MacIdle)


    def test_job(self):
        """Has the system start a harmless script the way it would start ours."""
        folder = Path(tempfile.mkdtemp(prefix="50% ü "))
        self.addCleanup(shutil.rmtree, folder, True)
        script, marker = folder / "s.py", folder / "marker"
        script.write_text("import sys\nopen(sys.argv[1], 'w').write('ran')\n")
        command = [laptop.python(), str(script), str(marker)]
        kind = {"win32": laptop.WindowsJob, "darwin": laptop.MacJob}.get(sys.platform, laptop.SystemdJob)
        # Another name, so as not to touch one that is really installed
        with mock.patch.object(laptop, "JOB", "clockit-laptop-test"):
            job = type("TestJob", (kind,), {"LABEL": "clockit.laptop.test"})()
        try:
            job.check()
        except laptop.Problem as problem:
            self.skipTest(str(problem))
        if sys.platform == "win32":  # what happens at login
            job.file = folder / "start.cmd"
            job.file.write_bytes(job.text(command).encode())
            subprocess.run(["cmd", "/c", str(job.file)], check=True, timeout=20)
        else:
            self.addCleanup(job.stop)
            job.start(command)
        end = time.monotonic() + 20
        while not marker.exists():
            self.assertLess(time.monotonic(), end, "it never ran")
            time.sleep(0.1)


class CommandLine(unittest.TestCase):
    def test_help_and_mistakes(self):
        script = str(Path(laptop.__file__))

        def run(*arguments):
            return subprocess.run([sys.executable, script, *arguments], capture_output=True, text=True, timeout=20)

        self.assertEqual(run("--help").returncode, 0)
        self.assertNotIn("--background", run("--help").stdout)
        self.assertEqual(run("--server", "https://example.org").returncode, 2)
        done = run("--server", "http://example.org", "--key", KEY)
        self.assertEqual((done.returncode, done.stderr), (1, "The server address must start with https://\n"))


if __name__ == "__main__":
    unittest.main()
