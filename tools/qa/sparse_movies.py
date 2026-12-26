"""Build a pair of sparse, silent, seekable MP4 fixtures. Never pass existing media as input."""

import argparse
import ctypes
import os
from pathlib import Path
import struct
import subprocess
import tempfile


GIB = 1 << 30
START = (65536, 4 * GIB + 262144, 5 * GIB)
LENGTH = 5 * GIB + 16 * 1024 * 1024
MARKS = (16 * 1024 * 1024, 2 * GIB, 4 * GIB, 4 * GIB + 16 * 1024 * 1024, LENGTH - 64)
U32 = struct.Struct(">I")


def children(data):
    pos = 0
    while pos < len(data):
        size = U32.unpack_from(data, pos)[0]
        if size < 8 or pos + size > len(data):
            raise ValueError("Unexpected FFmpeg box layout")
        yield data[pos + 4:pos + 8], data[pos + 8:pos + size]
        pos += size


def box(tag, body):
    return U32.pack(len(body) + 8) + tag + body


def three_chunks(moov, payload):
    """Expand FFmpeg's single-track sample table to three equal groups of frames."""
    cut = []

    def transform(tag, data):
        if tag in (b"moov", b"trak", b"mdia", b"minf", b"stbl"):
            data = b"".join(transform(*piece) for piece in children(data))
        elif tag == b"stsz":
            sample_size, count = struct.unpack_from(">II", data, 4)
            if sample_size or count != 90 * 24:
                raise ValueError("Expected a variable-size 90s video at 24 fps")
            sizes = struct.unpack_from(f">{count}I", data, 12)
            cut.extend(sum(sizes[:count * i // 3]) for i in range(4))
        elif tag == b"stsc":
            data = struct.pack(">5I", 0, 1, 1, 30 * 24, 1)
        elif tag == b"stco":
            tag = b"co64"
            data = struct.pack(">II3Q", 0, 3, *START)
        return box(tag, data)

    result = transform(b"moov", moov)
    if len(cut) != 4 or cut[-1] != len(payload) or result.count(b"co64") != 1:
        raise ValueError("Unexpected sample table")
    return result, [payload[a:b] for a, b in zip(cut, cut[1:])]


def sparse(stream):
    if os.name == "nt":
        import msvcrt
        handle = ctypes.c_void_p(msvcrt.get_osfhandle(stream.fileno()))
        count = ctypes.c_uint32()
        if not ctypes.windll.kernel32.DeviceIoControl(
                handle, 0x900C4, None, 0, None, 0, ctypes.byref(count), None):
            raise OSError("FSCTL_SET_SPARSE failed")
    def resize(length):
        if os.name == "nt":
            kernel = ctypes.windll.kernel32
            if (not kernel.SetFilePointerEx(handle, ctypes.c_longlong(length), None, 0)
                    or not kernel.SetEndOfFile(handle)):
                raise OSError("Unable to set sparse length")
            stream.seek(0)
        else:
            stream.truncate(length)

    resize(8 * 1024 * 1024)
    if physical_size(stream.name) >= 1024 * 1024:
        raise OSError("Use a local filesystem supporting sparse files")
    resize(LENGTH)


def physical_size(path):
    if os.name == "nt":
        import msvcrt
        with open(path, "rb") as source:
            handle = ctypes.c_void_p(msvcrt.get_osfhandle(source.fileno()))
            extent = (ctypes.c_longlong * 2)(0, os.stat(path).st_size)
            ranges = (ctypes.c_longlong * 128)()
            count = ctypes.c_uint32()
            if ctypes.windll.kernel32.DeviceIoControl(
                    handle, 0x940CF, ctypes.byref(extent), 16, ctypes.byref(ranges),
                    ctypes.sizeof(ranges), ctypes.byref(count), None):
                return sum(ranges[1:count.value // 8:2])
            raise OSError("Unable to query sparse ranges")
    return os.stat(path).st_blocks * 512


def marker(identity, index):
    return bytes([identity, index]) * 32


def generate(folder, identity):
    folder.mkdir()
    with tempfile.TemporaryDirectory(dir=folder) as tmp:
        movie = Path(tmp) / "generated.mp4"
        subprocess.run(["ffmpeg", "-nostdin", "-v", "error", "-f", "lavfi", "-i",
                        "testsrc2=s=320x180:r=24:d=90", "-an", "-vf", f"hue=h={identity * 90}",
                        "-c:v", "libx264", "-threads", "2", "-preset", "ultrafast", "-g", "24",
                        "-bf", "0", "-pix_fmt", "yuv420p", "-crf", "29", str(movie)], check=True)
        parts = dict(children(movie.read_bytes()))
    moov, chunks = three_chunks(parts[b"moov"], parts[b"mdat"])
    header = box(b"ftyp", parts[b"ftyp"]) + moov
    padding = START[0] - len(header) - 16
    if padding < 8 or max(map(len, chunks)) >= 15 * 1024 * 1024:
        raise ValueError("Fixture does not fit predefined markers")
    path = folder / "Duo.mp4"
    with path.open("xb", buffering=0) as out:
        sparse(out)
        out.write(header)
        out.write(box(b"free", bytes(padding - 8)))
        out.write(struct.pack(">I4sQ", 1, b"mdat", LENGTH - START[0] + 16))
        for at, chunk in zip(START, chunks):
            out.seek(at)
            out.write(chunk)
        for i, at in enumerate(MARKS):
            out.seek(at)
            out.write(marker(identity, i))
    with path.open("rb") as source:
        for i, at in enumerate(MARKS):
            source.seek(at)
            if source.read(64) != marker(identity, i):
                raise OSError("Unexpected data")
    print(folder.name, "logical", path.stat().st_size, "allocated", physical_size(path))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path, help="New directory on local sparse storage")
    target = parser.parse_args().directory
    target.mkdir()
    for i, name in enumerate(("A", "B"), 1):
        generate(target / name, i)


if __name__ == "__main__":
    main()
