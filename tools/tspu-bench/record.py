"""Write a classic Ethernet pcap from loopback IPv4 TCP in a private namespace."""

from contextlib import contextmanager
import ctypes
import socket
import struct
import threading


def filter_port(capture, port):
    class Instruction(ctypes.Structure):
        _fields_ = [("code", ctypes.c_ushort), ("yes", ctypes.c_ubyte),
                    ("no", ctypes.c_ubyte), ("value", ctypes.c_uint)]

    class Program(ctypes.Structure):
        _fields_ = [("length", ctypes.c_ushort), ("instructions", ctypes.POINTER(Instruction))]

    # Ethernet IPv4, TCP, first fragment, then source or destination port.
    commands = [
        (0x28, 0, 0, 12), (0x15, 0, 9, 0x0800),
        (0x30, 0, 0, 23), (0x15, 0, 7, 6),
        (0x28, 0, 0, 20), (0x45, 5, 0, 0x1fff),
        (0xb1, 0, 0, 14), (0x48, 0, 0, 14),
        (0x15, 3, 0, port), (0x48, 0, 0, 16),
        (0x15, 1, 0, port), (0x06, 0, 0, 0), (0x06, 0, 0, 65535),
    ]
    instructions = (Instruction * len(commands))(*(Instruction(*command) for command in commands))
    capture.setsockopt(socket.SOL_SOCKET, 26, bytes(Program(len(commands), instructions)))  # SO_ATTACH_FILTER


@contextmanager
def capture_tcp(path, port):
    with socket.socket(socket.AF_PACKET, socket.SOCK_RAW, socket.htons(3)) as capture, path.open("wb") as out:
        filter_port(capture, port)
        capture.setsockopt(263, 23, 1)  # PACKET_IGNORE_OUTGOING
        capture.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 8 << 20)
        capture.setsockopt(socket.SOL_SOCKET, 35, 1)  # Linux SO_TIMESTAMPNS_OLD
        capture.settimeout(.1)
        capture.bind(("lo", 0))
        out.write(struct.pack("<IHHIIII", 0xa1b23c4d, 2, 4, 0, 0, 65535, 1))
        done = threading.Event()
        errors = []

        def pump():
            try:
                while True:
                    try:
                        data, control, _, address = capture.recvmsg(65535, socket.CMSG_SPACE(16))
                    except TimeoutError:
                        if done.is_set():
                            break
                        continue
                    if address[2] == socket.PACKET_OUTGOING or len(data) < 54:
                        continue
                    if data[12:14] != b"\x08\x00" or data[23] != socket.IPPROTO_TCP:
                        continue
                    start = 14 + (data[14] & 15) * 4
                    if port not in struct.unpack_from("!HH", data, start):
                        continue
                    seconds, nanos = struct.unpack("@ll", next(
                        value for level, kind, value in control if level == socket.SOL_SOCKET and kind == 35))
                    out.write(struct.pack("<IIII", seconds, nanos, len(data), len(data)))
                    out.write(data)
            except Exception as exc:
                errors.append(exc)

        worker = threading.Thread(target=pump)
        worker.start()
        try:
            yield
        finally:
            done.set()
            worker.join()
        if errors:
            raise RuntimeError("packet capture failed") from errors[0]
        _, dropped = struct.unpack("II", capture.getsockopt(263, 6, 8))  # SOL_PACKET, PACKET_STATISTICS
        if dropped:
            raise RuntimeError(f"capture lost {dropped} packets")
