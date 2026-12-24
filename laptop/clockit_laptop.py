#!/usr/bin/env python3
"""Tells your ClockIt server when this laptop is in use.

    python3 clockit_laptop.py --server https://… --key ckd_…

About once a minute, while you are using the laptop, it sends the time and how
many seconds ago you last touched the keyboard, mouse or trackpad. While the
laptop is idle, locked or asleep it sends nothing, except to deliver the times
of earlier use that it couldn't send before. It never reads or sends window
titles, keys, or anything else about what you do.

Needs Python 3.9 or later and nothing else. "Laptop activity" in
docs/PROTOCOL.md describes the messages.
"""

from __future__ import annotations

import argparse
import ctypes
import json
import os
import plistlib
import re
import secrets
import shutil
import socket
import ssl
import struct
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

VERSION = "0.1.0"
PLATFORM = sys.platform

BEAT = 60  # seconds between looks, and how recent the last input must be
SLEPT = 60  # a look this much later than planned means the laptop was asleep
LONG_LOOK = 5 * 60  # sending can take this long. More means the laptop was asleep meanwhile
LONGEST = 12 * 60 * 60  # the server counts at most this much of one stretch
KEPT = 48 * 60 * 60  # and forgets what is older than this
MOST = 100  # undelivered stretches to remember
MAX_DELAY = 8 * 60  # longest wait after errors
MAX_RETRY_AFTER = 60 * 60
HTTP_TIMEOUT = 15

LOCAL_HOSTS = ("localhost", "127.0.0.1", "::1")
JOB = "clockit-laptop"
SCRIPT = "clockit_laptop.py"


class Problem(Exception):
    """Something to tell the owner. The text is shown as it is."""


class KeyRemoved(Problem):
    """The server answered 401."""


class Unavailable(Exception):
    """This way of measuring idle time doesn't work here, or not right now."""


# --- Talking to the server ---------------------------------------------------


class SendError(Exception):
    def __init__(self, text, retry_after=0):
        super().__init__(text)
        self.retry_after = retry_after


def check_server(url):
    """The server's origin, or a Problem. The key must never travel in the clear."""
    try:
        parts = urllib.parse.urlsplit(url.strip())
        host, port = parts.hostname, parts.port
    except ValueError:
        raise Problem("That server address isn't valid.") from None
    if not host or parts.username is not None or parts.query or parts.fragment or parts.path not in ("", "/"):
        raise Problem("The server address should look like https://clockit.example.workers.dev")
    if parts.scheme != "https" and not (parts.scheme == "http" and host in LOCAL_HOSTS):
        raise Problem("The server address must start with https://")
    if ":" in host:
        host = "[%s]" % host
    return "%s://%s%s" % (parts.scheme, host, ":%d" % port if port else "")


def check_key(key):
    key = key.strip()
    if not re.fullmatch(r"ckd_[A-Za-z0-9_-]{8,200}", key):
        raise Problem('That isn\'t a laptop key. It starts with "ckd_". Make one on your server\'s /setup page.')
    return key


class NoRedirect(urllib.request.HTTPRedirectHandler):
    """urllib would send the key along to wherever a redirect points."""

    def redirect_request(self, *args, **kwargs):
        return None


class Server:
    def __init__(self, origin, key):
        self.url = origin + "/api/activity"
        self._key = key
        handlers = [NoRedirect()]
        if origin.startswith("http://"):
            handlers.append(urllib.request.ProxyHandler({}))
        self._opener = urllib.request.build_opener(*handlers)

    def send(self, body):
        request = urllib.request.Request(
            self.url,
            data=json.dumps(body).encode(),
            method="POST",
            headers={
                "Authorization": "Bearer " + self._key,
                "Content-Type": "application/json",
                "User-Agent": "clockit-laptop/" + VERSION,
            },
        )
        try:
            with self._opener.open(request, timeout=HTTP_TIMEOUT):
                return
        except urllib.error.HTTPError as error:
            with error:
                if error.code == 401:
                    raise KeyRemoved(
                        "The server no longer accepts this laptop's key. It was probably removed. "
                        "Make a new one on your server's /setup page."
                    ) from None
                raise SendError(describe(error), retry_after(error.headers)) from None
        except urllib.error.URLError as error:
            if isinstance(error.reason, ssl.SSLCertVerificationError):
                raise SendError(
                    "The server's certificate couldn't be checked. On a Mac with Python from python.org, "
                    'run "Install Certificates.command" in its folder.'
                ) from None
            raise SendError("Can't reach the server: %s" % error.reason) from None
        except Exception as error:  # timeouts, broken answers
            raise SendError("Can't reach the server: %s" % (error or type(error).__name__)) from None


def describe(error):
    if 300 <= error.code < 400:
        return "The server address redirects somewhere else. Use the address it ends up at."
    try:
        message = json.loads(error.read(4000))["message"]
        message = "".join(c for c in message if c.isprintable())[:200]
    except Exception:
        message = ""
    return "The server answered %d%s" % (error.code, ": " + message if message else "")


def retry_after(headers):
    value = (headers.get("Retry-After") or "").strip()
    return min(int(value), MAX_RETRY_AFTER) if re.fullmatch(r"[0-9]{1,9}", value) else 0


# --- When to send ------------------------------------------------------------


class Heart:
    """Decides, once a minute, whether there is something to send."""

    def __init__(self, send):
        self._send = send
        self._last_look = None
        self._in_use = False  # at the last look
        self._delivered = None  # up to here, while use goes on
        self._undelivered = []  # [from, to] in epoch seconds. While in use, the last one is still growing
        self._delay = 0
        self._next_try = 0.0

    def look(self, now, idle):
        """`now` in epoch seconds, `idle` in seconds, or None when locked or unknown.

        Returns "sent", "idle", "slept" or "held" (something to send, but backing off).
        Raises SendError or KeyRemoved.
        """
        elapsed = BEAT if self._last_look is None else now - self._last_look
        self._last_look = now
        slept = not -5 <= elapsed <= BEAT + SLEPT
        if slept:
            # Asleep, or the clock was changed. Some systems don't count sleep as
            # idle time, so `idle` may be about yesterday. By the next look, only
            # input from now on can be under a minute old.
            idle = None
            self._delay, self._next_try = 0, 0.0
            if elapsed < 0:  # keep the stretches as long ago as they were
                self._undelivered = [[a + elapsed - BEAT, b + elapsed - BEAT] for a, b in self._undelivered]
        self._note(now, idle)
        if not self._undelivered:
            return "slept" if slept else "idle"
        if now < self._next_try:
            return "held"
        while self._undelivered:
            self._deliver(now, *self._undelivered[0])
            self._delivered = self._undelivered.pop(0)[1]
        return "sent"

    def took(self, seconds):
        """How long the last look took. Without a network, looking up the server's address
        alone can take over a minute, and that isn't sleep. Hours are: the lid was closed."""
        if 0 < seconds < LONG_LOOK:
            self._last_look += seconds

    def _note(self, now, idle):
        if idle is not None and idle < BEAT:
            last_use = now - max(0.0, idle)
            if self._in_use and self._undelivered:
                self._undelivered[-1][1] = last_use
            else:
                self._undelivered.append([self._delivered if self._in_use else last_use, last_use])
            self._in_use = True
        else:
            self._in_use = False
        self._undelivered = [use for use in self._undelivered if use[1] > now - KEPT][-MOST:]

    def _deliver(self, now, start, end):
        body = {"at": int(now * 1000), "idle_s": int(now - end)}
        if start < end:
            body["since"] = int(max(start, end - LONGEST) * 1000)
        try:
            self._send(body)
        except SendError as error:
            self._delay = min(max(BEAT, self._delay * 2), MAX_DELAY)
            self._next_try = now + max(self._delay, error.retry_after)
            raise
        self._delay, self._next_try = 0, 0.0


# --- Idle time ---------------------------------------------------------------
#
# Every source has a name and idle(), which returns the seconds since the last
# input, or None when the screen is locked or someone else is using the laptop.


def run(*command, timeout=5):
    try:
        done = subprocess.run(
            command,
            stdin=subprocess.DEVNULL,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            timeout=timeout,
            env=dict(os.environ, LC_ALL="C"),
        )
    except (OSError, subprocess.SubprocessError) as error:
        raise Unavailable("%s: %s" % (command[0], error)) from None
    if done.returncode:
        detail = done.stderr.decode(errors="replace").strip()
        raise Unavailable("%s failed: %s" % (command[0], detail or done.returncode))
    return done.stdout


# Windows


class WindowsIdle:
    name = "Windows"

    def __init__(self):
        self._user32 = ctypes.WinDLL("user32")
        self._kernel32 = ctypes.WinDLL("kernel32")
        self._wtsapi32 = ctypes.WinDLL("wtsapi32")

    def idle(self):
        class LastInput(ctypes.Structure):
            _fields_ = [("size", ctypes.c_uint32), ("time", ctypes.c_uint32)]

        if self._locked():
            return None
        info = LastInput(ctypes.sizeof(LastInput), 0)
        if not self._user32.GetLastInputInfo(ctypes.byref(info)):
            raise Unavailable("GetLastInputInfo failed")
        return ticks_between(info.time, self._kernel32.GetTickCount()) / 1000

    def _locked(self):
        buffer, size = ctypes.c_void_p(), ctypes.c_uint32()
        query = self._wtsapi32.WTSQuerySessionInformationW
        query.argtypes = [
            ctypes.c_void_p,
            ctypes.c_uint32,
            ctypes.c_int,
            ctypes.POINTER(ctypes.c_void_p),
            ctypes.POINTER(ctypes.c_uint32),
        ]
        current_session, session_info_ex = 0xFFFFFFFF, 25
        if not query(None, current_session, session_info_ex, ctypes.byref(buffer), ctypes.byref(size)):
            return False
        try:
            return session_locked(ctypes.string_at(buffer, size.value))
        finally:
            self._wtsapi32.WTSFreeMemory(buffer)


def ticks_between(then, now):
    """GetTickCount is 32 bits and starts again every 49.7 days."""
    passed = (now - then) & 0xFFFFFFFF
    return 0 if passed > 0xFFFFFFFF - 60_000 else passed


def session_locked(info):
    """From a WTSINFOEXW: level, padding, session id, state, flags."""
    if len(info) < 20:
        return False
    level, _, _, state, flags = struct.unpack_from("=5I", info)
    if level != 1:
        return False
    active, locked = 0, 0
    return state != active or flags == locked


# macOS


class MacIdle:
    name = "macOS"

    def idle(self):
        if mac_locked(run("/usr/sbin/ioreg", "-a", "-n", "Root", "-d", "1"), os.getuid()):
            return None
        out = run("/usr/sbin/ioreg", "-r", "-c", "IOHIDSystem", "-d", "1", "-w", "0").decode(errors="replace")
        found = re.search(r'"HIDIdleTime"\s*=\s*(\d+)', out)
        if not found:
            raise Unavailable("ioreg shows no idle time")
        return int(found.group(1)) / 1e9


def mac_locked(plist, uid):
    try:
        root = plistlib.loads(plist)
        if isinstance(root, list):
            root = root[0]
        users = root["IOConsoleUsers"]
    except Exception:
        return False  # can't tell. The idle time still can
    for user in users:
        if user.get("kCGSSessionUserIDKey") == uid and user.get("kCGSSessionOnConsoleKey"):
            return bool(user.get("CGSSessionScreenIsLocked"))
    return True  # someone else, or the login window


# Linux


class MutterIdle:
    name = "GNOME"

    def idle(self):
        bus, path = "org.gnome.Mutter.IdleMonitor", "/org/gnome/Mutter/IdleMonitor/Core"
        try:
            out = run("busctl", "--user", "--timeout=3", "call", bus, path, bus, "GetIdletime")
        except Unavailable:
            out = run(
                "gdbus", "call", "--session", "--timeout", "3",
                "--dest", bus, "--object-path", path, "--method", bus + ".GetIdletime",
            )  # fmt: skip
        found = re.search(rb"\b(?:t|uint64) (\d+)", out)
        if not found:
            raise Unavailable("GNOME gave no idle time")
        return int(found.group(1)) / 1000


class NoIdleProtocol(Unavailable):
    """There is a Wayland compositor, but it can't tell us about idle time."""


class WaylandIdle:
    """Speaks just enough Wayland to use ext_idle_notifier_v1.

    The compositor says "idled" after 5 seconds without input and "resumed" at the
    next input. Version 2 can leave out the apps that keep the screen on, such as
    a video player. With version 1, those count as use.
    """

    name = "Wayland"
    QUIET = 5

    def __init__(self):
        self._path = os.path.join(os.environ.get("XDG_RUNTIME_DIR", ""), os.environ.get("WAYLAND_DISPLAY", ""))
        if not os.environ.get("WAYLAND_DISPLAY"):
            raise Unavailable("no Wayland")
        self._socket = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        self._buffer = b""
        self._ended = False
        self._idle_from = None  # epoch seconds, None while in use
        try:
            self._socket.settimeout(5)
            try:
                self._socket.connect(self._path)
            except OSError as error:
                raise Unavailable("can't reach Wayland: %s" % error) from None
            try:
                self._ask()
            except OSError as error:
                raise NoIdleProtocol("Wayland didn't answer: %s" % error) from None
            self._socket.settimeout(None)
        except BaseException:
            self._socket.close()
            raise
        self._known_from = time.monotonic() + self.QUIET + 1
        threading.Thread(target=self._listen, daemon=True).start()

    def idle(self):
        # In use or idle isn't known until the first quiet period could have passed
        time.sleep(max(0.0, self._known_from - time.monotonic()))
        if self._ended:
            raise Unavailable("Wayland closed the connection")
        idle_from = self._idle_from
        return 0.0 if idle_from is None else max(0.0, time.time() - idle_from)

    def _ask(self):
        display, registry, callback, seat, notifier, self._notification = 1, 2, 3, 4, 5, 6
        self._request(display, 1, struct.pack("=I", registry))  # get_registry
        self._request(display, 0, struct.pack("=I", callback))  # sync
        found = {}
        while True:
            sender, event, data = self._read()
            if (sender, event) == (registry, 0):  # global
                name, length = struct.unpack_from("=II", data)
                interface = data[8 : 8 + length - 1].decode()
                version = struct.unpack_from("=I", data, 8 + (length + 3) // 4 * 4)[0]
                found.setdefault(interface, (name, version))
            elif sender == callback:
                break
        if "ext_idle_notifier_v1" not in found or "wl_seat" not in found:
            raise NoIdleProtocol("this Wayland desktop has no idle notifications")
        name, version = found["ext_idle_notifier_v1"]
        version = min(version, 2)
        self._bind(registry, found["wl_seat"][0], "wl_seat", 1, seat)
        self._bind(registry, name, "ext_idle_notifier_v1", version, notifier)
        # get_input_idle_notification since version 2, else get_idle_notification
        request = 2 if version >= 2 else 1
        self._request(notifier, request, struct.pack("=III", self._notification, self.QUIET * 1000, seat))

    def _bind(self, registry, name, interface, version, new_id):
        text = interface.encode() + b"\0"
        padded = text + b"\0" * (-len(text) % 4)
        self._request(registry, 0, struct.pack("=II", name, len(text)) + padded + struct.pack("=II", version, new_id))

    def _request(self, target, opcode, data):
        self._socket.sendall(struct.pack("=II", target, (8 + len(data)) << 16 | opcode) + data)

    def _read(self):
        sender, word = struct.unpack("=II", self._take(8))
        data = self._take(max(0, (word >> 16) - 8))
        if (sender, word & 0xFFFF) == (1, 0):
            raise OSError("protocol error")
        return sender, word & 0xFFFF, data

    def _take(self, count):
        while len(self._buffer) < count:
            more = self._socket.recv(4096)
            if not more:
                raise OSError("connection closed")
            self._buffer += more
        taken, self._buffer = self._buffer[:count], self._buffer[count:]
        return taken

    def _listen(self):
        try:
            while True:
                sender, event, _ = self._read()
                if sender == self._notification:
                    self._idle_from = time.time() - self.QUIET if event == 0 else None
        except (OSError, struct.error):
            self._ended = True
            self._socket.close()


class X11Idle:
    name = "X11"

    class Info(ctypes.Structure):
        _fields_ = [
            ("window", ctypes.c_ulong),
            ("state", ctypes.c_int),
            ("kind", ctypes.c_int),
            ("til_or_since", ctypes.c_ulong),
            ("idle", ctypes.c_ulong),
            ("event_mask", ctypes.c_ulong),
        ]

    def __init__(self):
        if not os.environ.get("DISPLAY"):
            raise Unavailable("no X11")
        try:
            x11, self._xss = ctypes.CDLL("libX11.so.6"), ctypes.CDLL("libXss.so.1")
        except OSError as error:
            raise Unavailable(str(error)) from None
        x11.XOpenDisplay.restype = ctypes.c_void_p
        x11.XOpenDisplay.argtypes = [ctypes.c_char_p]
        x11.XDefaultRootWindow.restype = ctypes.c_ulong
        x11.XDefaultRootWindow.argtypes = [ctypes.c_void_p]
        x11.XCloseDisplay.argtypes = [ctypes.c_void_p]
        self._xss.XScreenSaverQueryExtension.argtypes = [ctypes.c_void_p] + [ctypes.POINTER(ctypes.c_int)] * 2
        self._xss.XScreenSaverQueryInfo.argtypes = [ctypes.c_void_p, ctypes.c_ulong, ctypes.POINTER(self.Info)]
        self._display = x11.XOpenDisplay(None)
        if not self._display:
            raise Unavailable("can't open the X11 display")
        event, error = ctypes.c_int(), ctypes.c_int()
        if not self._xss.XScreenSaverQueryExtension(self._display, ctypes.byref(event), ctypes.byref(error)):
            x11.XCloseDisplay(self._display)
            raise Unavailable("this X11 server doesn't report idle time")
        self._root = x11.XDefaultRootWindow(self._display)

    def idle(self):
        info = self.Info()
        if not self._xss.XScreenSaverQueryInfo(self._display, self._root, ctypes.byref(info)):
            raise Unavailable("XScreenSaverQueryInfo failed")
        return info.idle / 1000


def login_session():
    """What logind knows about the owner's graphical session, {} without logind."""
    try:
        session = run("loginctl", "show-user", str(os.getuid()), "--property=Display").decode().strip()
        session = session.partition("=")[2] or os.environ.get("XDG_SESSION_ID", "")
        if not session:
            return {}
        names = ("Type", "Active", "LockedHint", "IdleHint", "IdleSinceHint")
        out = run("loginctl", "show-session", session, *("--property=" + n for n in names)).decode()
    except Unavailable:
        return {}
    return dict(line.split("=", 1) for line in out.splitlines() if "=" in line)


class LogindIdle:
    """The desktop tells logind when it goes idle, usually after a few minutes."""

    name = "logind"

    def idle(self):
        session = login_session()
        since = session.get("IdleSinceHint", "0")
        since = int(since) / 1e6 if since.isdigit() else 0
        # Never set means that the desktop may not report it at all. Taking that for
        # "in use" would count every night the laptop is left on.
        if session.get("Type") not in ("x11", "wayland") or not since:
            raise Unavailable("the desktop hasn't reported going idle yet")
        return max(float(BEAT), time.time() - since) if session.get("IdleHint") == "yes" else 0.0


class LinuxIdle:
    def __init__(self):
        refresh_environment()
        self._source = self._pick()
        self.name = self._source.name

    def idle(self):
        session = login_session()
        if session.get("LockedHint") == "yes" or session.get("Active") == "no":
            return None
        return self._source.idle()

    @staticmethod
    def _pick():
        reasons = []
        wayland = (login_session().get("Type") or os.environ.get("XDG_SESSION_TYPE")) == "wayland"
        for kind in (MutterIdle, WaylandIdle, X11Idle, LogindIdle):
            if kind is X11Idle and wayland:
                continue  # XWayland only sees input to X11 windows
            try:
                source = kind()
                source.idle()
                return source
            except NoIdleProtocol as error:
                wayland = True
                reasons.append(str(error))
            except Unavailable as error:
                reasons.append(str(error))
        raise Unavailable("; ".join(reasons))


def refresh_environment():
    """A systemd user service can start before the desktop has set these."""
    try:
        out = run("systemctl", "--user", "show-environment").decode(errors="replace")
    except Unavailable:
        return
    for name in ("DISPLAY", "WAYLAND_DISPLAY", "XAUTHORITY", "XDG_SESSION_TYPE"):
        found = re.search(r"^%s=([\w./:@+-]+)$" % name, out, re.M)
        if found:
            os.environ.setdefault(name, found.group(1))


class Laptop:
    """Picks a source and picks again when it stops working."""

    def __init__(self):
        self.source = None

    def idle(self):
        if self.source is None:
            kinds = {"win32": WindowsIdle, "darwin": MacIdle}
            self.source = kinds.get(PLATFORM, LinuxIdle)()
        try:
            return self.source.idle()
        except Unavailable:
            self.source = None
            raise


# --- Running -----------------------------------------------------------------


class Log:
    """To stderr, or to a file for the installed job where nothing else keeps it."""

    def __init__(self, verbose=False, path=None):
        self.verbose = verbose
        self._path = path
        self._last = None
        if path:
            path.write_text("", encoding="utf-8")

    def say(self, text):
        line = time.strftime("%Y-%m-%d %H:%M:%S ") + text
        if self._path:
            with self._path.open("a", encoding="utf-8") as file:
                file.write(line + "\n")
        elif sys.stderr:
            print(line, file=sys.stderr, flush=True)

    def change(self, text):
        """Say it once, not every minute."""
        if text != self._last or self.verbose:
            self.say(text)
        self._last = text

    def detail(self, text):
        if self.verbose:
            self.say(text)


def loop(server, laptop, log, stay=lambda: True, sleep=time.sleep, clock=time.time):
    heart = Heart(server.send)
    while stay():
        try:
            idle = laptop.idle()
        except Unavailable as error:
            idle = None
            log.change("Can't tell whether the laptop is in use (%s). Trying again every minute." % error)
        started = clock()
        try:
            result = heart.look(started, idle)
            if result == "sent":
                log.change("Connected.")
            log.detail("%s (last input %s)" % (result, "unknown or locked" if idle is None else "%d s ago" % idle))
        except SendError as error:
            log.change("%s. Trying again later." % str(error).rstrip("."))
        heart.took(clock() - started)
        sleep(BEAT)


def once(server, laptop):
    """One look and at most one beat. Returns what happened."""
    try:
        idle = laptop.idle()
    except Unavailable as error:
        raise Problem("Can't tell whether the laptop is in use: %s." % error) from None
    if idle is None:
        return "The laptop is locked. Nothing sent."
    seen = "Last input %d s ago (%s)." % (idle, laptop.source.name)
    try:
        sent = Heart(server.send).look(time.time(), idle) == "sent"
    except SendError as error:
        raise Problem("%s %s" % (seen, error)) from None
    return seen + (" Sent." if sent else " That's idle. Nothing sent.")


# --- Starting at login -------------------------------------------------------


def home_dir():
    """Holds the key, a copy of this script and, where needed, a log."""
    if PLATFORM == "win32":
        base = os.environ.get("LOCALAPPDATA")
        return (Path(base) if base else Path.home() / "AppData" / "Local") / "ClockIt"
    if PLATFORM == "darwin":
        return Path.home() / "Library" / "Application Support" / "ClockIt"
    base = os.environ.get("XDG_CONFIG_HOME", "")
    return (Path(base) if os.path.isabs(base) else Path.home() / ".config") / "clockit"


def save_private(path, text):
    """Written to a new file only the owner can read, then moved into place."""
    handle, temporary = tempfile.mkstemp(dir=str(path.parent), prefix=".new-")  # 0600
    try:
        with os.fdopen(handle, "w", encoding="utf-8") as file:
            file.write(text)
        os.replace(temporary, str(path))
    except BaseException:
        os.unlink(temporary)
        raise


def load_config():
    try:
        config = json.loads((home_dir() / "laptop.json").read_text(encoding="utf-8"))
        return {name: str(config[name]) for name in ("server", "key", "job")}
    except (OSError, ValueError, KeyError, TypeError):
        return None


def python():
    """The interpreter for the installed job, outside any virtual environment."""
    path = sys.executable
    if sys.prefix != sys.base_prefix:
        path = getattr(sys, "_base_executable", None) or path
    if PLATFORM == "win32":
        windowless = Path(path).with_name("pythonw.exe")
        if windowless.exists():
            path = str(windowless)
    if not path:
        raise Problem("Can't find the Python program that is running this.")
    return path


def install(origin, key):
    job = {"win32": WindowsJob, "darwin": MacJob}.get(PLATFORM, SystemdJob)()
    job.check()
    home = home_dir()
    home.mkdir(mode=0o700, parents=True, exist_ok=True)
    script = home / SCRIPT
    source = Path(__file__).resolve()
    if source != script.resolve():
        shutil.copyfile(str(source), str(script))
    # A running copy stops when it sees another job id
    config = {"server": origin, "key": key, "job": secrets.token_hex(8)}
    save_private(home / "laptop.json", json.dumps(config, indent=2) + "\n")
    job.start([python(), str(script), "--background"])


def uninstall():
    job = {"win32": WindowsJob, "darwin": MacJob}.get(PLATFORM, SystemdJob)()
    job.stop()
    home = home_dir()
    for name in ("laptop.json", SCRIPT, "laptop.log"):
        try:
            (home / name).unlink()
        except OSError:
            pass
    try:
        home.rmdir()
    except OSError:
        pass
    if (home / "laptop.json").exists():
        raise Problem("Couldn't delete %s. It holds the key, so delete it yourself." % (home / "laptop.json"))


def tool(*command):
    try:
        run(*command, timeout=30)
    except Unavailable as error:
        raise Problem("%s" % error) from None


def try_tool(*command):
    try:
        run(*command, timeout=30)
    except Unavailable:
        pass


class SystemdJob:
    def __init__(self):
        base = os.environ.get("XDG_CONFIG_HOME", "")
        base = Path(base) if os.path.isabs(base) else Path.home() / ".config"
        self.unit = base / "systemd" / "user" / (JOB + ".service")

    def check(self):
        try:
            run("systemctl", "--user", "show-environment")
        except Unavailable as error:
            raise Problem(
                "Installing needs systemd (%s). Without it, add the command to your desktop's autostart." % error
            ) from None

    def text(self, command):
        def quote(word):
            word = word.replace("\\", "\\\\").replace('"', '\\"').replace("%", "%%").replace("$", "$$")
            return '"%s"' % word

        return (
            "[Unit]\n"
            "Description=Tells ClockIt when this laptop is in use\n\n"
            "[Service]\n"
            "ExecStart=%s\n"
            "Restart=on-failure\n"
            "RestartSec=30\n\n"
            "[Install]\n"
            "WantedBy=default.target\n"
        ) % " ".join(quote(word) for word in command)

    def start(self, command):
        self.unit.parent.mkdir(parents=True, exist_ok=True)
        self.unit.write_text(self.text(command), encoding="utf-8")
        tool("systemctl", "--user", "daemon-reload")
        tool("systemctl", "--user", "enable", self.unit.name)
        tool("systemctl", "--user", "restart", self.unit.name)

    def stop(self):
        try_tool("systemctl", "--user", "disable", "--now", self.unit.name)
        if self.unit.exists():
            self.unit.unlink()
        try_tool("systemctl", "--user", "daemon-reload")


class MacJob:
    LABEL = "clockit.laptop"

    def __init__(self):
        self.plist = Path.home() / "Library" / "LaunchAgents" / (self.LABEL + ".plist")

    def check(self):
        pass

    def text(self, command):
        return plistlib.dumps(
            {
                "Label": self.LABEL,
                "ProgramArguments": command,
                "RunAtLoad": True,
                "KeepAlive": {"SuccessfulExit": False},
                "ThrottleInterval": 60,
                "ProcessType": "Background",
            }
        )

    def start(self, command):
        self.plist.parent.mkdir(parents=True, exist_ok=True)
        self._unload()
        self.plist.write_bytes(self.text(command))
        for _ in range(5):  # unloading the old one takes a moment
            try:
                run("/bin/launchctl", "bootstrap", "gui/%d" % os.getuid(), str(self.plist), timeout=30)
                return
            except Unavailable as error:
                problem = error
                time.sleep(1)
        raise Problem("%s" % problem)

    def stop(self):
        self._unload()
        if self.plist.exists():
            self.plist.unlink()

    def _unload(self):
        try_tool("/bin/launchctl", "bootout", "gui/%d/%s" % (os.getuid(), self.LABEL))


class WindowsJob:
    """A small command file in the Startup folder. Scheduled tasks at login need an admin."""

    def __init__(self):
        base = os.environ.get("APPDATA")
        base = Path(base) if base else Path.home() / "AppData" / "Roaming"
        self.file = base / "Microsoft" / "Windows" / "Start Menu" / "Programs" / "Startup" / (JOB + ".cmd")

    def check(self):
        # Windows quietly redirects what this Python writes to AppData, so
        # nothing would start at login
        if "\\windowsapps\\" in (sys.executable + "\n" + sys.base_prefix + "\\").lower():
            raise Problem("Python from the Microsoft Store can't set this up. Use the one from python.org.")

    def text(self, command):
        words = " ".join('"%s"' % word.replace("%", "%%") for word in command)
        return '@chcp 65001 >nul\r\n@start "" %s\r\n' % words

    def start(self, command):
        self.file.parent.mkdir(parents=True, exist_ok=True)
        self.file.write_bytes(self.text(command).encode("utf-8"))
        detached, new_group = 0x00000008, 0x00000200
        subprocess.Popen(command, creationflags=detached | new_group, close_fds=True, cwd=str(home_dir()))

    def stop(self):
        # The running copy ends by itself once the key file is gone
        if self.file.exists():
            self.file.unlink()


# --- Command line ------------------------------------------------------------


def background():
    """What the installed job runs."""
    config = load_config()
    if config is None:
        return 0
    log = Log(path=None if PLATFORM.startswith("linux") else home_dir() / "laptop.log")

    def stay():
        current = load_config()
        return current is not None and current["job"] == config["job"]

    try:
        loop(Server(check_server(config["server"]), check_key(config["key"])), Laptop(), log, stay)
    except Problem as problem:
        log.say(str(problem))
    return 0  # stopped on purpose, so systemd and launchd leave it alone


def parse(argv):
    parser = argparse.ArgumentParser(
        prog=SCRIPT,
        description="Tells your ClockIt server when this laptop is in use, so that sleep alarms and breaks count it. "
        "Nothing about what you do is read or sent.",
    )
    parser.add_argument("--server", metavar="URL", help="your server's address, https://…")
    parser.add_argument("--key", help="this laptop's key, from the server's /setup page")
    parser.add_argument("--install", action="store_true", help="start at login from now on, and start now")
    parser.add_argument("--uninstall", action="store_true", help="undo --install and delete the stored key")
    parser.add_argument("--once", action="store_true", help="look once, send at most one message, and stop")
    parser.add_argument("--verbose", action="store_true", help="say what happens every minute")
    parser.add_argument("--version", action="version", version=VERSION)
    parser.add_argument("--background", action="store_true", help=argparse.SUPPRESS)
    options = parser.parse_args(argv)
    if options.install + options.uninstall + options.once > 1:
        parser.error("use one of --install, --uninstall and --once")
    if bool(options.server) != bool(options.key):
        parser.error("--server and --key go together")
    return options


def main(argv=None):
    options = parse(argv)
    if options.background:
        return background()
    try:
        if options.uninstall:
            uninstall()
            print("Removed. A running copy stops within a minute. You can also remove the laptop on /setup.")
            return 0
        stored = None if options.server else load_config()
        if not options.server and not stored:
            raise Problem("Tell me the server and the key: --server https://… --key ckd_…")
        origin = check_server(stored["server"] if stored else options.server)
        key = check_key(stored["key"] if stored else options.key)
        server = Server(origin, key)
        if options.once:
            print(once(server, Laptop()))
        elif options.install:
            try:
                print(once(server, Laptop()))
            except KeyRemoved:
                raise
            except Problem as problem:
                print("%s Installing anyway, it keeps trying." % problem)
            install(origin, key)
            where = home_dir() / "laptop.json"
            print("Installed. It is running and starts when you log in. The key is in %s" % where)
        else:
            log = Log(options.verbose)
            log.say("Running. Press Ctrl+C to stop.")
            loop(server, Laptop(), log)
        return 0
    except KeyRemoved as problem:
        print(problem, file=sys.stderr)
        return 3
    except Problem as problem:
        print(problem, file=sys.stderr)
        return 1
    except OSError as error:
        print("That didn't work: %s" % error, file=sys.stderr)
        return 1
    except KeyboardInterrupt:
        return 0


if __name__ == "__main__":
    sys.exit(main())
