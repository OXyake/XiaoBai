# PcmVad WAV fixtures

Seven pinned, real PCM16LE / mono / 16 kHz WAV files produced by Edge TTS
(`zh-CN-YunxiNeural`). These are synthetic speech, not microphone recordings.
They are copied byte-for-byte from the existing host archive at
`releases/voice-weather-final/asr-fixtures/`; `manifest.json` records the phrase,
original relative path and SHA-256 for every file. Tests verify the digests.
No speech synthesis service, device or audio playback is invoked during tests.

The original generation recipe was `edge_tts.Communicate(text,
'zh-CN-YunxiNeural').save(mp3)` followed by
`ffmpeg -i input.mp3 -ar 16000 -ac 1 -acodec pcm_s16le output.wav`.
The pinned bytes are the reproducible regression inputs; freshly generated TTS
may differ. The historical generator is provenance, not a test dependency.

Run from the repository root:

```sh
python3 -m unittest discover -s offline-core/tests -p test_pcm_vad_wav.py -v
```

`test_pcm_vad_wav.py` also writes deterministic WAVs for silence, DC offsets,
seeded noise, clicks, tone bursts, media thresholds, warmup, reset and segment
length checks. `PcmVadWavHarness.java` decodes actual WAV bytes, calls the
production `PcmVad.accept()` with the supplied frame sizes, and writes actual
returned samples as WAV. It never substitutes an implementation or ASR result.
Its reflection read of `voiced` is diagnostic only and never sets expectations.

The three short-command assertions check one output segment, exact DC-corrected
PCM and >90% of input energy retained, not merely a nonempty return value. The
seven-file corpus check asserts at least one segment, not whole-phrase ASR or a
single segment for longer phrases. Variable-read checks assert output, not
bit-identical segmentation across chunk boundaries.
