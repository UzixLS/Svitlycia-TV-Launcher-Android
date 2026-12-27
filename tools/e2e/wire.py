"""Read-only, emulator-only SMB2 fixture for the isolated release test."""

from contextlib import contextmanager
import logging
import multiprocessing
import os
from pathlib import Path
import tempfile
import threading


def _serve(work, channel):
    # The server process owns every descriptor. A disconnected SMB client might
    # never send CLOSE, so let this process exit before deleting its input file.
    from impacket import smb3structs as protocol
    from impacket.smbserver import SimpleSMBServer

    logging.disable(logging.CRITICAL)
    server = SimpleSMBServer(listenAddress="127.0.0.1", listenPort=0)
    server.removeShare("IPC$")
    server.addShare("MEDIA", work, readOnly="yes")
    server.setSMB2Support(True)
    listener = server.getServer()
    address, port = listener.server_address
    if address != "127.0.0.1" or not 1024 <= port <= 65535:
        raise RuntimeError("Not a loopback SMB test service")
    counts = {"smb_requests": 0, "smb_offset": 0}

    def read(connection, peer, packet):
        request = protocol.SMB2Read(packet["Data"])
        if os.name == "nt":
            # Windows read-only descriptors in Impacket default to text mode.
            import msvcrt
            opened = listener.getConnectionData(connection)["OpenedFiles"]
            msvcrt.setmode(opened[request["FileID"].getData()]["FileHandle"], os.O_BINARY)
        result = original(connection, peer, packet)
        if result[2] == 0:
            counts["smb_requests"] += 1
            counts["smb_offset"] = max(counts["smb_offset"], request["Offset"])
        return result

    original = listener.hookSmb2Command(protocol.SMB2_READ, read)
    # Only serve the file protocol. Do not start the library's RPC services.
    worker = threading.Thread(target=listener.serve_forever, daemon=True)
    worker.start()
    try:
        channel.send(port)
        if channel.poll(150) and channel.recv() == "done":
            channel.send(counts)
    finally:
        listener.shutdown()
        server.stop()
        worker.join(timeout=5)


@contextmanager
def share(project):
    # Only export a fresh copy of the generated clip. No account, OS share,
    # user-supplied path, LAN listener or SMB authentication log.
    source = project / "app/src/main/assets/seek.mp4"
    if source.resolve() != source or source.stat().st_nlink != 1 or not 1 < source.stat().st_size < 32_000_000:
        raise ValueError("Invalid movie fixture")
    with tempfile.TemporaryDirectory() as work:
        (Path(work) / "movie.mp4").write_bytes(source.read_bytes())
        context = multiprocessing.get_context("spawn")
        channel, child = context.Pipe()
        server = context.Process(target=_serve, args=(work, child), daemon=True)
        server.start()
        child.close()
        try:
            if not channel.poll(20):
                raise TimeoutError("SMB2 test service did not start")
            counts = {}
            yield channel.recv(), counts
            channel.send("done")
            if not channel.poll(5):
                raise TimeoutError("Missing server measurements")
            counts.update(channel.recv())
        finally:
            channel.close()
            server.join(timeout=5)
            if server.is_alive():
                server.terminate()
                server.join(timeout=5)
        if server.exitcode != 0:
            raise RuntimeError("SMB2 test service failed to shut down")
