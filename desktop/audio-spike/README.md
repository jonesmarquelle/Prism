# Audio playback spike (Prism Desktop)

How should a Kotlin/JVM desktop app play YouTube's audio streams (itag 251/250/249 Opus in WebM, itag 140 AAC in
MP4/DASH)? This folder is a standalone Gradle build that plays them with several candidates, over HTTP with bounded
Range requests, and measures each one. Nothing here is part of the app build.

## What's in here

| File | What it is |
|---|---|
| `src/main/kotlin/spike/Net.kt` | `RangeServer` (local HTTP server honoring Range; `--strict` answers 403 to any GET without a bounded range or over 10 MB, like googlevideo is feared to) and `RangedSource` (random-access reader that only ever asks for bounded ranges: 256 KB first, then 2 MB chunks) |
| `src/main/kotlin/spike/Audio.kt` | `Engine` interface (decoded float PCM out, so EQ/crossfade are ours to do) and `PcmOut` (javax.sound `SourceDataLine`, software volume, position, pause, flush; plus the chirp check below) |
| `src/main/kotlin/spike/WebmOpus.kt` | Candidate A, Opus: own WebM/Matroska demuxer (SeekHead, Cues anywhere, all lacing kinds, cluster hopping when there are no Cues) + Concentus |
| `src/main/kotlin/spike/Mp4Aac.kt` | Candidate A, AAC: own MP4 demuxer (plain moov-at-start/end via stbl; fragmented moof/trun; sidx for seeking) + JAAD |
| `src/main/kotlin/spike/Ffmpeg.kt` | Candidate B: FFmpeg via bytedeco JavaCPP, reading through our `RangedSource` with a custom AVIOContext (`ffmpeg`), or FFmpeg's own http (`ffmpeg-url`) |
| `src/main/kotlin/spike/Lava.kt` | Candidate C: lavaplayer 2.2.7 (comparison only) |
| `src/main/kotlin/spike/Main.kt` | `play` scenario, `decode` speed test, `tone` baseline (no decoder) |
| `src/main/kotlin/spike/Bench.kt` | Runs every engine x file in its own JVM against the strict server and writes `results/` |

## Test media

All test files are one 180 s stereo chirp whose frequency is `200 + 5*t` Hz. Measuring the frequency of the decoded
samples (zero crossings, 250 ms windows) gives back the content time, so the spike proves that the right audio comes
out at the right time, after every seek, without anyone listening. `chirpMaxErrS` is the largest gap between the time
the engine claims and the time the audio itself says.

```sh
cd media
F="aevalsrc='0.5*sin(2*PI*(200*t+2.5*t*t))|0.5*sin(2*PI*(200*t+2.5*t*t))':s=48000:d=180"
ffmpeg -f lavfi -i "$F" -c:a libopus -b:a 160k chirp.webm
ffmpeg -f lavfi -i "$F" -ar 44100 -c:a aac -b:a 128k chirp_plain.m4a                       # moov at the end
ffmpeg -f lavfi -i "$F" -ar 44100 -c:a aac -b:a 128k -movflags +faststart chirp_faststart.m4a
ffmpeg -f lavfi -i "$F" -ar 44100 -c:a aac -b:a 128k -movflags frag_keyframe+empty_moov+default_base_moof chirp_frag.m4a
ffmpeg -f lavfi -i "$F" -ar 44100 -c:a aac -b:a 128k -f mp4 -movflags dash+global_sidx -frag_duration 10000000 chirp_dash.m4a  # like itag 140
```

`media/` and `REAL_URLS.txt` are gitignored. Real googlevideo URLs go one per line in `REAL_URLS.txt`; the bench plays
them too (they expire after a few hours and are tied to the PC's IP).

## How to run

JDK 17; use the repo's wrapper. Never run `gradlew --stop` (it kills other sessions' builds).

```sh
cd desktop/audio-spike
../../gradlew.bat -p . installDist
set JAVA_HOME=C:\Users\xsnow\AppData\Local\Programs\jdk-17
build\install\prism-audio-spike\bin\prism-audio-spike.bat bench tone jvm ffmpeg ffmpeg-url   # play scenario, strict server
build\install\prism-audio-spike\bin\prism-audio-spike.bat bench lava ffmpeg-url --lenient    # players that need plain GETs
build\install\prism-audio-spike\bin\prism-audio-spike.bat bench jvm ffmpeg lava --decode      # decode speed only
build\install\prism-audio-spike\bin\prism-audio-spike.bat serve media --strict                # just the server
build\install\prism-audio-spike\bin\prism-audio-spike.bat play jvm http://127.0.0.1:PORT/chirp.webm
../../gradlew.bat -p . libs    # copies the runtime jars to build/libs-all to measure sizes
```

A googlevideo URL contains `&`, which the `.bat` launcher breaks on; run Java directly for one-off real URLs:
`java -Xmx256m -XX:+UseSerialGC -cp "build/install/prism-audio-spike/lib/*" spike.MainKt play jvm "<url>"`
(the `bench` command already does this for every line of `REAL_URLS.txt`).

The play scenario: open and play from 0 (time to first audio, not counting the one-off device open), steady play to
8 s (CPU from 2 s to 8 s), pause 1 s (the position must hold), seek to 120 s (seek latency, where it landed), play 5 s,
seek to 175 s and play to the end (end-of-track). The player's own volume is 0.0 in software, so only silence reaches
the default output device; no line, mixer, port or system volume control is touched. `play ... --null` uses no device
at all (paced by the clock).

Results land in `results/` (`bench.md`, one log per run); the runs for the report are in `results-strict/`,
`results-decode/`, `results-play-strict.txt` and `results-play-lenient.txt`.

## Results (6 Dec 2026, this PC, localhost strict server unless noted)

| | jvm (own demux + Concentus/JAAD) | ffmpeg (bytedeco, own ranged IO) | lavaplayer 2.2.7 |
|---|---|---|---|
| WebM Opus | plays, seeks; content error 2 ms | plays, seeks; 5 ms | plays (lenient server only) |
| M4A plain / faststart / frag / DASH+sidx | all play and seek; 2 ms (frag files: 23 ms, the file has no edit list, both engines agree) | all play and seek | plain/faststart/DASH yes, frag without sidx failed |
| Real itag 251 URL | full 369.6 s, TTFA 1.2 s, seek 1.1-4.0 s | full, TTFA 1.1 s (+0.65 s one-off DLL load), seek 1.3-3.5 s | TTFA 11.7 s, seek 56.7 s |
| Time to first audio, localhost (excl. device open) | 0.6-0.85 s (mostly JVM HttpClient warm-up) | 0.58-0.61 s + 0.7-0.8 s one-off native load (first ever run: +6 s DLL unpack) | 0.6 s |
| CPU while playing (one core, 2-8 s) | Opus 10-14 %, AAC 2-7 % (incl. JIT warm-up); decode-only Opus 2.0 s, AAC 0.9 s CPU per audio minute | 1.6-5.7 %; decode-only 0.9-1.2 s per audio minute | 1-2 % |
| RSS peak (baseline JVM + line, no decoder: 64 MB) | 99-182 MB | 161-193 MB | 103-157 MB |
| FFmpeg's own http (`ffmpeg-url`) | | 403 on the strict server (open-ended Range); flaky on the lenient one | |

Raw rows: `results-play-strict.txt`, `results-play-lenient.txt`, `results-decode/decode.md`, `results-strict-2/rerun.txt`.

## Known gaps (spike, not product code)

- `RangedSource` fetches synchronously in the decode thread; the app needs read-ahead on its own thread, and a small
  first range after a seek (it asks 2 MB now, which is why real-URL seeks took 1-4 s).
- Fragmented MP4 without sidx or mehd reports duration 0 in the JVM demuxer (YouTube's itag 140 has sidx).
- AAC end padding (elst segment duration) isn't trimmed yet; Opus end trimming (the last page's granule) neither.
  Both matter for exact gapless.
- The JVM demuxers handle what YouTube and FFmpeg write; they are not general-purpose (one audio track, no
  encryption, no edit lists beyond the first entry).
- Output is one `SourceDataLine` per track at the track's own rate; the app wants one line at the device rate with
  a resampler (44.1 kHz AAC to 48 kHz), which is also where crossfade mixes.
