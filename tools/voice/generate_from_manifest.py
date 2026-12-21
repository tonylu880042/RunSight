#!/usr/bin/env python3
"""Generate RunSight coaching voice packs from coach_voice_manifest_v1.json.

Strictly speaks each clip's `spoken_text` verbatim using Gemini 3.8 Flash TTS (Fenrir),
encodes to AAC-LC M4A (24 kHz, mono, 96 kbps), runs ffprobe/volumedetect QA checks,
writes `qa.csv`, and packages `voice/` + `qa.csv` into a fresh ZIP archive.

Never overwrites `runsight-console/app/src/main/assets/`.

Usage:
    GEMINI_API_KEY=... python3 tools/voice/generate_from_manifest.py --locale en-US --group all
    python3 tools/voice/generate_from_manifest.py --locale en-US --group all --dry-run
"""

from __future__ import annotations

import argparse
import base64
import csv
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
import zipfile
from pathlib import Path

API_URL = "https://generativelanguage.googleapis.com/v1beta/interactions"
DEFAULT_MODEL = "gemini-3.8-flash-tts"
DEFAULT_VOICE = "Fenrir"

# Delivery style prompts tuned per RunSight Coaching Voice Specification V1.0.
DELIVERY_STYLES: dict[tuple[str, str], str] = {
    ("en-US", "calm, reassuring"): (
        "Natural US English running coach on a gym treadmill. Calm, clear, and reassuring, "
        "easy to hear over treadmill noise. Speak slightly unhurried in short phrases with a "
        "brief natural pause at punctuation. Do not shout, scold, or sound like an alarm. "
        "Speak only the exact text with no intros or extra words."
    ),
    ("en-US", "gentle, conditional"): (
        "Natural US English running coach on a gym treadmill. Gentle, supportive, and conditional, "
        "easy to hear over treadmill noise. Keep 'If you feel comfortable' clearly audible and "
        "unhurried, with a brief natural pause at punctuation. Never scold or demand letting go. "
        "Speak only the exact text with no intros or extra words."
    ),
    ("en-US", "warm, understated"): (
        "Natural US English running coach on a gym treadmill. Warm, understated, genuine praise, "
        "clear over treadmill noise. Brief natural pause at punctuation. Do not shout or overact. "
        "Speak only the exact text with no intros or extra words."
    ),
    ("en-US", "clear, upbeat, supportive"): (
        "Natural US English running coach on a gym treadmill. Clear, crisp, upbeat, and supportive, "
        "easy to hear over gym and treadmill noise. Speak in short phrases with a brief natural "
        "pause at punctuation. Do not shout, scold, or sound like an alarm. "
        "Speak only the exact text with no intros or extra words."
    ),
    ("zh-TW", "calm, reassuring"): (
        "自然台灣國語跑步教練，在健身房跑步機旁也能清楚聽見。語氣沉穩、溫和、令人安心，"
        "放慢半拍，標點處自然短停，不要責備或像警報。只唸出指定台詞，不加多餘字詞。"
    ),
    ("zh-TW", "gentle, conditional"): (
        "自然台灣國語跑步教練，在健身房跑步機旁也能清楚聽見。語氣溫和且帶有條件式建議，"
        "「如果覺得舒適」清楚從容，標點處自然短停，不責備也不要求立刻放手。只唸出指定台詞。"
    ),
    ("zh-TW", "warm, understated"): (
        "自然台灣國語跑步教練，語氣溫暖、真誠且克制的鼓勵，吐字清楚，標點處自然短停，"
        "不大喊大叫。只唸出指定台詞，不加多餘字詞。"
    ),
    ("zh-TW", "clear, upbeat, supportive"): (
        "自然台灣國語跑步教練，語氣有活力、清楚俐落、具支持感，在健身房跑步機旁也能清楚聽見。"
        "短句清晰、標點處自然短停，不大喊或像警報。只唸出指定台詞，不加多餘字詞。"
    ),
}


def style_for(locale: str, delivery: str) -> str:
    key = (locale, delivery)
    if key in DELIVERY_STYLES:
        return DELIVERY_STYLES[key]
    return (
        f"Natural {locale} running coach over treadmill noise. {delivery}. "
        "Clear, supportive, short phrases with brief natural pauses at punctuation. "
        "Speak only the exact text."
    )


def synthesize_wav(
    api_key: str,
    model: str,
    voice: str,
    spoken_text: str,
    style: str,
    max_retries: int = 3,
) -> bytes:
    payload = {
        "model": model,
        "input": [
            {
                "type": "user_input",
                "content": [
                    {
                        "type": "text",
                        "text": spoken_text,
                        "annotations": [
                            {
                                "type": "speech_metadata",
                                "style": style,
                            }
                        ],
                    }
                ],
            }
        ],
        "response_format": {"type": "audio"},
        "generation_config": {
            "speech_config": [{"voice": voice}],
        },
    }
    body = json.dumps(payload).encode("utf-8")

    last_err: Exception | None = None
    for attempt in range(1, max_retries + 1):
        req = urllib.request.Request(
            API_URL,
            data=body,
            headers={
                "x-goog-api-key": api_key,
                "Content-Type": "application/json",
            },
            method="POST",
        )
        try:
            with urllib.request.urlopen(req, timeout=90) as resp:
                data = json.loads(resp.read().decode("utf-8"))
        except urllib.error.HTTPError as e:
            err_body = e.read().decode("utf-8", errors="replace")
            last_err = RuntimeError(f"HTTP {e.code}: {err_body}")
            if e.code in (429, 500, 502, 503, 504) and attempt < max_retries:
                wait = 2**attempt
                print(f"    retrying in {wait}s ({e.code})...", file=sys.stderr)
                time.sleep(wait)
                continue
            raise last_err from e
        except urllib.error.URLError as e:
            last_err = e
            if attempt < max_retries:
                wait = 2**attempt
                print(f"    network error, retrying in {wait}s...", file=sys.stderr)
                time.sleep(wait)
                continue
            raise

        audio_b64 = None
        for step in data.get("steps", []):
            if step.get("type") != "model_output":
                continue
            for item in step.get("content", []):
                if item.get("type") == "audio" and item.get("data"):
                    audio_b64 = item["data"]

        if not audio_b64:
            raise RuntimeError(f"No audio block in response: {json.dumps(data)[:400]}")
        return base64.b64decode(audio_b64)

    raise RuntimeError(f"Failed after {max_retries} attempts: {last_err}")


def encode_aac_lc_m4a(
    wav_bytes: bytes,
    out_path: Path,
    ffmpeg: str,
    sample_rate_hz: int,
    channels: int,
    target_bitrate_bps: int,
) -> None:
    out_path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(suffix=".wav", delete=False) as tmp:
        tmp.write(wav_bytes)
        tmp_path = Path(tmp.name)
    try:
        cmd = [
            ffmpeg,
            "-y",
            "-loglevel",
            "error",
            "-i",
            str(tmp_path),
            "-c:a",
            "aac",
            "-profile:a",
            "aac_low",
            "-b:a",
            str(target_bitrate_bps),
            "-ar",
            str(sample_rate_hz),
            "-ac",
            str(channels),
            "-movflags",
            "+faststart",
            str(out_path),
        ]
        subprocess.run(cmd, check=True)
    finally:
        tmp_path.unlink(missing_ok=True)


def inspect_audio(path: Path, ffprobe: str, ffmpeg: str) -> dict[str, str]:
    probe = subprocess.run(
        [
            ffprobe,
            "-v",
            "error",
            "-show_entries",
            "format=duration,bit_rate:stream=codec_name,profile,sample_rate,channels",
            "-of",
            "json",
            str(path),
        ],
        check=True,
        capture_output=True,
        text=True,
    )
    info = json.loads(probe.stdout)
    streams = info.get("streams", [])
    if len(streams) != 1:
        raise RuntimeError(f"Expected 1 audio stream in {path}, found {len(streams)}")
    st = streams[0]
    fmt = info.get("format", {})

    vol = subprocess.run(
        [
            ffmpeg,
            "-i",
            str(path),
            "-af",
            "volumedetect",
            "-f",
            "null",
            "-",
        ],
        check=True,
        capture_output=True,
        text=True,
    )
    max_vol_m = re.search(r"max_volume:\s*([-\d.]+)\s*dB", vol.stderr)
    mean_vol_m = re.search(r"mean_volume:\s*([-\d.]+)\s*dB", vol.stderr)
    max_db = float(max_vol_m.group(1)) if max_vol_m else None
    mean_db = float(mean_vol_m.group(1)) if mean_vol_m else None

    codec_label = "AAC-LC" if (st.get("codec_name") == "aac" and st.get("profile") == "LC") else f"{st.get('codec_name')}/{st.get('profile')}"
    notes_parts = []
    if mean_db is not None and max_db is not None:
        notes_parts.append(f"mean={mean_db:.1f}dB peak={max_db:.1f}dB")
        if max_db >= -0.1:
            notes_parts.append("WARN:near_clip")
    bitrate = fmt.get("bit_rate")
    if bitrate:
        notes_parts.append(f"bitrate={int(bitrate)//1000}kbps")

    return {
        "duration_s": f"{float(fmt['duration']):.2f}",
        "codec": codec_label,
        "sample_rate_hz": str(st["sample_rate"]),
        "channels": str(st["channels"]),
        "notes": "; ".join(notes_parts),
    }


def main() -> int:
    repo_root = Path(__file__).resolve().parents[2]
    default_manifest = repo_root / "docs/coach_voice_manifest_v1.json"
    default_out = repo_root / "dist/voice-pack-en-US-fenrir-v1.0"
    default_zip = repo_root / "dist/RunSight-Voice-en-US-Fenrir-v1.0.zip"

    parser = argparse.ArgumentParser(description="Generate RunSight voice pack from V1.0 JSON manifest.")
    parser.add_argument("--manifest", type=Path, default=default_manifest)
    parser.add_argument("--locale", choices=["all", "en-US", "zh-TW"], default="en-US")
    parser.add_argument("--group", choices=["all", "rail", "core", "train"], default="all")
    parser.add_argument("--only", nargs="+", metavar="CLIP_ID", help="Generate/regenerate only specific clip IDs")
    parser.add_argument("--model", default=DEFAULT_MODEL)
    parser.add_argument("--voice", default=DEFAULT_VOICE)
    parser.add_argument("--out-dir", type=Path, default=default_out)
    parser.add_argument("--zip-out", type=Path, default=default_zip)
    parser.add_argument("--force", action="store_true", help="Overwrite existing clips inside out-dir")
    parser.add_argument("--dry-run", action="store_true", help="Print selected clips and exit without calling API")
    args = parser.parse_args()

    manifest = json.loads(args.manifest.read_text(encoding="utf-8"))
    fmt_cfg = manifest["format"]
    sample_rate_hz = int(fmt_cfg["sample_rate_hz"])
    channels = int(fmt_cfg["channels"])
    target_bitrate_bps = int(fmt_cfg["target_bitrate_bps"])

    selected = []
    for clip in manifest["clips"]:
        if args.locale != "all" and clip["locale"] != args.locale:
            continue
        if args.group != "all" and clip["group"] != args.group:
            continue
        if args.only and clip["id"] not in args.only:
            continue
        selected.append(clip)

    if not selected:
        print("Error: no clips matched filters.", file=sys.stderr)
        return 2

    if args.dry_run:
        print(f"Manifest: {args.manifest} (v{manifest['version']})")
        print(f"Selected: {len(selected)} clip(s) | locale={args.locale} | group={args.group}")
        print(f"Output dir: {args.out_dir}")
        print(f"ZIP output: {args.zip_out}\n")
        for i, c in enumerate(selected, 1):
            print(f"{i:2d}. [{c['group']:4s}] {c['path']} ({c['delivery']})")
            print(f"    spoken_text: {c['spoken_text']}")
        return 0

    # Guardrail: never overwrite app assets directly
    resolved_out = args.out_dir.resolve()
    app_assets = (repo_root / "runsight-console/app/src/main/assets").resolve()
    if resolved_out == app_assets or app_assets in resolved_out.parents:
        print(f"Refusing to write directly into app assets: {resolved_out}", file=sys.stderr)
        return 2

    api_key = (os.environ.get("GEMINI_API_KEY") or os.environ.get("GOOGLE_API_KEY") or "").strip().strip("\"'“”‘’")
    if not api_key:
        print("Error: set GEMINI_API_KEY environment variable first.", file=sys.stderr)
        return 1
    ffmpeg = shutil.which("ffmpeg")
    ffprobe = shutil.which("ffprobe")
    if not ffmpeg or not ffprobe:
        print("Error: ffmpeg and ffprobe must be installed in PATH.", file=sys.stderr)
        return 1

    args.out_dir.mkdir(parents=True, exist_ok=True)
    qa_rows: list[dict[str, str]] = []

    for i, clip in enumerate(selected, 1):
        rel_path = Path(clip["path"])
        out_path = args.out_dir / rel_path
        style = style_for(clip["locale"], clip["delivery"])
        if out_path.exists() and not args.force:
            print(f"[{i:2d}/{len(selected)}] skip {clip['path']} (exists)")
        else:
            print(f"[{i:2d}/{len(selected)}] gen  {clip['path']} ({args.model} / {args.voice} / {clip['delivery']})")
            wav = synthesize_wav(api_key, args.model, args.voice, clip["spoken_text"], style)
            encode_aac_lc_m4a(wav, out_path, ffmpeg, sample_rate_hz, channels, target_bitrate_bps)

        meta = inspect_audio(out_path, ffprobe, ffmpeg)
        qa_rows.append(
            {
                "path": clip["path"],
                "locale": clip["locale"],
                "voice": args.voice,
                "model": args.model,
                "duration_s": meta["duration_s"],
                "codec": meta["codec"],
                "sample_rate_hz": meta["sample_rate_hz"],
                "channels": meta["channels"],
                "listen_check": "pending",
                "notes": f"delivery={clip['delivery']}; {meta['notes']}",
            }
        )

    qa_path = args.out_dir / "qa.csv"
    fieldnames = [
        "path",
        "locale",
        "voice",
        "model",
        "duration_s",
        "codec",
        "sample_rate_hz",
        "channels",
        "listen_check",
        "notes",
    ]
    with qa_path.open("w", encoding="utf-8", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=fieldnames)
        writer.writeheader()
        writer.writerows(qa_rows)

    args.zip_out.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(args.zip_out, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        zf.write(qa_path, arcname="qa.csv")
        for clip in selected:
            rel_path = clip["path"]
            zf.write(args.out_dir / rel_path, arcname=rel_path)

    print(f"\nQA report: {qa_path}")
    print(f"ZIP archive: {args.zip_out} ({args.zip_out.stat().st_size / 1024:.1f} KB, {len(selected)} clips + qa.csv)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
