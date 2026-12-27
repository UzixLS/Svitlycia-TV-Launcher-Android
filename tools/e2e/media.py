"""Instrument the disposable Android checkout without replacing its player or UI."""

from pathlib import Path


def prepare(main: Path) -> None:
    root = main.resolve() / "java/org/quiettv/launcher"
    original = (Path(__file__).resolve().parents[2] / "app/src/main").resolve()
    probe = "org.quiettv.launcher.e2e.MediaFixtures"
    edits = {}

    def replace(name, old, new):
        path = (root / f"{name}.kt").resolve()
        if original in path.parents or root not in path.parents:
            raise ValueError("Instrument only a disposable copy.")
        text = edits[path] if path in edits else path.read_text(encoding="utf-8")
        if text.count(old) != 1:
            raise ValueError(f"Update the E2E observation point in {name}")
        edits[path] = text.replace(old, new)

    # Decode both AAC tracks. Disabling the track would make counter checks vacuous.
    replace("player/Playback", "volume = if (muted) 0f else 1f", "volume = 0f")
    replace("player/Playback", "setAudioAttributes(AudioAttributes.DEFAULT, !muted)",
            "setAudioAttributes(AudioAttributes.DEFAULT, false)")
    replace("player/Playback", "setHandleAudioBecomingNoisy(!muted)",
            "setHandleAudioBecomingNoisy(false)")
    replace("player/Playback", "addAnalyticsListener(analytics)",
            f"addAnalyticsListener(analytics)\n                    {probe}.attach(this@Playback, this)")
    replace("player/Playback", "if (!defer) player.seekTo(position)",
            f"{probe}.step(held, defer, step)\n        if (!defer) player.seekTo(position)")
    replace("player/PlayerScreen", "PlaybackInput(session) { latestExit() }",
            f"PlaybackInput(session) {{ latestExit() }}.also {{ {probe}.input = it }}")
    replace("player/PlayerControls", "drawCircle(accent, 6.dp.toPx(), at)",
            f"drawCircle(accent, 6.dp.toPx(), at)\n        {probe}.draw(at.x, size.width, session.duration)")
    error = "internal fun PlaybackError(title: String) {"
    replace("player/PlayerControls", error, f"""{error}
    androidx.compose.runtime.DisposableEffect(Unit) {{
        {probe}.errorVisible = true
        {probe}.errorShown = true
        onDispose {{ {probe}.errorVisible = false }}
    }}""")
    # Exercise a device with only software AVC as a second, explicit decoder scenario.
    replace("player/AviMpeg4Frames", "val selector = vp6Retry.selector(mediaCodecSelector)",
            f"""val selector = vp6Retry.selector(if (!{probe}.softwareOnly) mediaCodecSelector
            else MediaCodecSelector {{ mime, secure, tunnel ->
                mediaCodecSelector.getDecoderInfos(mime, secure, tunnel).filter {{
                    mime != MimeTypes.VIDEO_H264 || (it.softwareOnly && !it.hardwareAccelerated && !it.secure)
                }}
            }})""")
    # Inject exactly one fault on Media3's playback thread. The production selector,
    # error handling, retry budget and subsequent decoder are all left intact.
    codecs = "    override fun getDecoderInfos("
    replace("player/FormatAwareVideoRenderer", codecs, f"""    override fun onQueueInputBuffer(buffer: androidx.media3.decoder.DecoderInputBuffer) {{
        super.onQueueInputBuffer(buffer)
        val info = codecInfo ?: return
        val cause = {probe}.inject(info, codecInputFormat) ?: return
        onCodecError(cause)
        throw createRendererException(createDecoderException(cause, info), codecInputFormat,
            androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED)
    }}

{codecs}""")
    replace("player/PhotoViewer", "if (queue[index] === current) onOpened(current)",
            f"if (queue[index] === current) {{\n"
            f"                        {probe}.photo = Triple(current.id, bitmap.width, bitmap.height)\n"
            "                        onOpened(current)\n                    }")
    hook = "val profile = try { NetworkStore(context).location(id) }"
    replace("network/NetworkFiles", hook,
            f"if (id == {probe}.SHARE) return {probe}.open(context, path, byteLimit)\n    {hook}")
    # Add deterministic latency to actual SMB file reads in the emulator. No local
    # asset or simulated directory may satisfy this case.
    replace("smb/SmbTransport", "val remote = SmbReader(length, link)",
            "var nextOffset = -1L\n            val remote = SmbReader(length, link)")
    replace("smb/SmbTransport", "file.read(buffer, position, offset, allowance?.request(count) ?: count)",
            f"""val size = {probe}.slowRead(position, nextOffset, count)
                file.read(buffer, position, offset, allowance?.request(size) ?: size).also {{
                    nextOffset = position + it
                    if (it > 0) {probe}.wireBytes.addAndGet(it.toLong())
                }}""")
    for path, text in edits.items():
        path.write_text(text, encoding="utf-8")
