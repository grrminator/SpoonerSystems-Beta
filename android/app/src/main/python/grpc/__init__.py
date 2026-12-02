"""
A small pure-Python stand-in for the parts of `grpcio` that Spooner Systems' service uses.

grpcio has no Android builds, so on Android this module is imported as `grpc` instead.
It speaks gRPC over plain HTTP/2 (no TLS - the game's telemetry is "Insecure" on 127.0.0.1)
using the pure-Python `h2` package.

Covers exactly what dash_server uses:
    grpc.insecure_channel(addr)                    -> Channel
    grpc.channel_ready_future(ch).result(timeout)  -> raises grpc.FutureTimeoutError if not ready
    ch.unary_stream(path, request_serializer=, response_deserializer=)(req)      -> iterator
    ch.unary_unary(path, request_serializer=, response_deserializer=)(req, timeout=) -> response
    ch.close()
    grpc.RpcError (with .code(), .details()), grpc.StatusCode, grpc.FutureTimeoutError

Part of the Android port of Spooner Systems (by CitizenSpooner). Not affiliated with the gRPC project.
"""
import enum
import socket
import struct
import threading
import time

import h2.config
import h2.connection
import h2.events
import h2.settings

__all__ = ["insecure_channel", "channel_ready_future", "RpcError", "FutureTimeoutError", "StatusCode", "Channel"]
__version__ = "0.1-android-shim"


class StatusCode(enum.Enum):
    OK = (0, "ok")
    CANCELLED = (1, "cancelled")
    UNKNOWN = (2, "unknown")
    INVALID_ARGUMENT = (3, "invalid argument")
    DEADLINE_EXCEEDED = (4, "deadline exceeded")
    NOT_FOUND = (5, "not found")
    ALREADY_EXISTS = (6, "already exists")
    PERMISSION_DENIED = (7, "permission denied")
    RESOURCE_EXHAUSTED = (8, "resource exhausted")
    FAILED_PRECONDITION = (9, "failed precondition")
    ABORTED = (10, "aborted")
    OUT_OF_RANGE = (11, "out of range")
    UNIMPLEMENTED = (12, "unimplemented")
    INTERNAL = (13, "internal")
    UNAVAILABLE = (14, "unavailable")
    DATA_LOSS = (15, "data loss")
    UNAUTHENTICATED = (16, "unauthenticated")

    @classmethod
    def of(cls, number):
        for c in cls:
            if c.value[0] == number:
                return c
        return cls.UNKNOWN


class RpcError(Exception):
    """Raised by calls. Like grpcio's _InactiveRpcError: has code() and details()."""

    def __init__(self, code, details=""):
        super().__init__(f"{code}: {details}" if details else str(code))
        self._code = code
        self._details = details

    def code(self):
        return self._code

    def details(self):
        return self._details

    def __repr__(self):
        return f'<RpcError status = {self._code} details = "{self._details}">'


class FutureTimeoutError(Exception):
    pass


def _host_port(addr):
    host, _, port = addr.rpartition(":")
    if not host:
        host, port = addr, "443"
    return host.strip("[]"), int(port)


class _Conn:
    """One TCP connection with one gRPC call on it."""

    def __init__(self, target, timeout):
        self.target = target
        host, port = _host_port(target)
        self.sock = socket.create_connection((host, port), timeout=timeout)
        self.sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        self.h2 = h2.connection.H2Connection(h2.config.H2Configuration(client_side=True, header_encoding="utf-8"))
        self.h2.initiate_connection()
        # Big windows: the telemetry stream pushes many frames a second.
        self.h2.update_settings({h2.settings.SettingCodes.INITIAL_WINDOW_SIZE: 4 * 1024 * 1024})
        self.h2.increment_flow_control_window(16 * 1024 * 1024)
        self._flush()
        self.closed = False

    def _flush(self):
        out = self.h2.data_to_send()
        if out:
            self.sock.sendall(out)

    def read_events(self):
        try:
            data = self.sock.recv(65536)
        except socket.timeout:
            raise RpcError(StatusCode.DEADLINE_EXCEEDED, "deadline exceeded")
        except OSError as e:
            raise RpcError(StatusCode.UNAVAILABLE, str(e))
        if not data:
            raise RpcError(StatusCode.UNAVAILABLE, "connection closed")
        events = self.h2.receive_data(data)
        self._flush()  # PING acks, SETTINGS acks
        return events

    def wait_ready(self):
        """True once the server's SETTINGS arrived (a real HTTP/2 server is on the other end)."""
        while True:
            for ev in self.read_events():
                if isinstance(ev, h2.events.RemoteSettingsChanged):
                    return True
                if isinstance(ev, h2.events.ConnectionTerminated):
                    raise RpcError(StatusCode.UNAVAILABLE, "connection terminated")

    def close(self):
        if self.closed:
            return
        self.closed = True
        try:
            self.h2.close_connection()
            self._flush()
        except Exception:
            pass
        try:
            self.sock.close()
        except Exception:
            pass


class _Stats:
    """Every 10 s, logs whether the service keeps up with the game's telemetry (goes to Logcat: python.stdout)."""

    def __init__(self):
        self.reset(time.monotonic())

    def reset(self, now):
        self.t0, self.n, self.bytes, self.busy, self.worst, self.backlog = now, 0, 0, 0.0, 0.0, 0

    def note(self, spent, size):
        self.n += 1
        self.bytes += size
        self.busy += spent
        self.worst = max(self.worst, spent)
        now = time.monotonic()
        if now - self.t0 >= 10:
            dt = now - self.t0
            print("[grpc-shim] telemetry: %.1f msgs/s, %.1f KB/s, service busy %.0f%% of the time "
                  "(avg %.1f ms, worst %.0f ms per msg), most data waiting %d bytes"
                  % (self.n / dt, self.bytes / dt / 1024, 100 * self.busy / dt,
                     1000 * self.busy / max(1, self.n), 1000 * self.worst, self.backlog), flush=True)
            self.reset(now)


_stats = _Stats()


def _call(target, path, payload, timeout):
    """Starts a call; yields raw response messages (bytes); raises RpcError on a non-OK status."""
    try:
        conn = _Conn(target, timeout if timeout else 10)
    except OSError as e:
        raise RpcError(StatusCode.UNAVAILABLE, f"failed to connect to {target}: {e}")
    try:
        conn.sock.settimeout(timeout)  # None = wait forever (streams)
        sid = conn.h2.get_next_available_stream_id()
        headers = [
            (":method", "POST"),
            (":scheme", "http"),
            (":path", path),
            (":authority", target),
            ("content-type", "application/grpc"),
            ("te", "trailers"),
            ("user-agent", "grpc-python-android-shim/0.1"),
        ]
        if timeout:
            headers.append(("grpc-timeout", f"{max(1, int(timeout * 1000))}m"))
        conn.h2.send_headers(sid, headers)
        conn.h2.send_data(sid, struct.pack(">?I", False, len(payload)) + payload, end_stream=True)
        conn._flush()

        buf = bytearray()
        status, message = None, ""
        while True:
            for ev in conn.read_events():
                if isinstance(ev, (h2.events.ResponseReceived, h2.events.TrailersReceived)):
                    for k, v in ev.headers:
                        if k == "grpc-status":
                            status = int(v)
                        elif k == "grpc-message":
                            message = v
                        elif k == ":status" and v != "200":
                            raise RpcError(StatusCode.UNAVAILABLE, f"HTTP status {v}")
                elif isinstance(ev, h2.events.DataReceived):
                    if ev.stream_id == sid:
                        buf += ev.data
                    conn.h2.acknowledge_received_data(ev.flow_controlled_length, ev.stream_id)
                    conn._flush()
                    while len(buf) >= 5:
                        compressed, length = struct.unpack(">?I", bytes(buf[:5]))
                        if len(buf) < 5 + length:
                            break
                        msg = bytes(buf[5:5 + length])
                        del buf[:5 + length]
                        if compressed:
                            raise RpcError(StatusCode.INTERNAL, "compressed messages are not supported")
                        _stats.backlog = max(_stats.backlog, len(buf))
                        t = time.monotonic()
                        yield msg
                        _stats.note(time.monotonic() - t, len(msg))
                elif isinstance(ev, h2.events.StreamReset) and ev.stream_id == sid:
                    raise RpcError(StatusCode.CANCELLED if ev.error_code == 8 else StatusCode.INTERNAL, f"stream reset ({ev.error_code})")
                elif isinstance(ev, h2.events.ConnectionTerminated):
                    raise RpcError(StatusCode.UNAVAILABLE, f"connection terminated ({ev.error_code})")
                elif isinstance(ev, h2.events.StreamEnded) and ev.stream_id == sid:
                    code = StatusCode.of(status if status is not None else 2)
                    if code is not StatusCode.OK:
                        raise RpcError(code, message)
                    return
    finally:
        conn.close()


class _UnaryStream:
    def __init__(self, ch, path, ser, de):
        self.ch, self.path, self.ser, self.de = ch, path, ser, de

    def __call__(self, request, timeout=None, metadata=None, **_):
        payload = self.ser(request) if self.ser else request
        for raw in _call(self.ch.target, self.path, payload, timeout):
            yield self.de(raw) if self.de else raw


class _UnaryUnary:
    def __init__(self, ch, path, ser, de):
        self.ch, self.path, self.ser, self.de = ch, path, ser, de

    def __call__(self, request, timeout=None, metadata=None, **_):
        payload = self.ser(request) if self.ser else request
        result = None
        for raw in _call(self.ch.target, self.path, payload, timeout or 30):
            result = raw
        if result is None:
            raise RpcError(StatusCode.INTERNAL, "no response message")
        return self.de(result) if self.de else result


class Channel:
    def __init__(self, target):
        self.target = target

    def unary_stream(self, method, request_serializer=None, response_deserializer=None, **_):
        return _UnaryStream(self, method, request_serializer, response_deserializer)

    def unary_unary(self, method, request_serializer=None, response_deserializer=None, **_):
        return _UnaryUnary(self, method, request_serializer, response_deserializer)

    def close(self):
        pass  # each call has its own connection, closed when the call ends

    def __enter__(self):
        return self

    def __exit__(self, *a):
        self.close()


def insecure_channel(target, options=None, compression=None):
    return Channel(target)


class _ReadyFuture:
    def __init__(self, ch):
        self.ch = ch

    def result(self, timeout=None):
        deadline = time.monotonic() + (timeout if timeout is not None else 1e9)
        last = None
        while True:
            left = deadline - time.monotonic()
            if left <= 0:
                raise FutureTimeoutError(str(last) if last else "channel not ready")
            try:
                conn = _Conn(self.ch.target, min(left, 5))
                try:
                    conn.sock.settimeout(max(0.05, min(left, 5)))
                    conn.wait_ready()
                    return None
                finally:
                    conn.close()
            except (OSError, RpcError) as e:
                last = e
                time.sleep(min(0.25, max(0.0, deadline - time.monotonic())))

    def cancel(self):
        return False

    def done(self):
        return False


def channel_ready_future(channel):
    return _ReadyFuture(channel)
