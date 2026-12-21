#!/usr/bin/env python3
"""Generate pre-recorded RunSight coaching voice clips using Gemini 3.8 Flash TTS (Fenrir).

Usage:
    GEMINI_API_KEY=... python3 tools/voice/generate_coach_voice.py
    GEMINI_API_KEY=... python3 tools/voice/generate_coach_voice.py --locale zh-rTW --only coach_fatigue
    python3 tools/voice/generate_coach_voice.py --dry-run

Outputs compact AAC (.m4a, 24 kHz mono) clips into:
    runsight-console/app/src/main/assets/voice/<locale>/<clip_id>.m4a
"""

from __future__ import annotations

import argparse
import base64
import json
import os
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
from pathlib import Path

API_URL = "https://generativelanguage.googleapis.com/v1beta/interactions"
DEFAULT_MODEL = "gemini-3.8-flash-tts"
DEFAULT_VOICE = "Fenrir"

DEFAULT_STYLES: dict[str, str] = {
    "en": (
        "Energetic, confident, supportive running coach on a treadmill. "
        "Clear, crisp, brisk pacing, easy to hear over gym noise. No filler words."
    ),
    "zh-rTW": (
        "語氣有活力、沉穩自信的台灣中文跑步教練，吐字清晰、節奏俐落、自然口語，"
        "在健身房跑步機旁也能清楚聽見。直接唸出提示文字，不要加多餘語助詞。"
    ),
}

# Keep in sync with runsight-console/app/src/main/kotlin/com/runsight/console/presentation/AdviceText.kt
# and strings.xml (en / zh-rTW).
CLIPS: dict[str, dict[str, str]] = {
    "en": {
        "coach_fatigue": "Form is slipping. Relax your shoulders. Slow down 0.5 kilometers per hour.",
        "coach_pelvic_drop": "Hips are dropping. Engage your glutes. Slow down 0.5 kilometers per hour.",
        "coach_drop_left_support": "Right hip drops on left support. Slow down 0.5 kilometers per hour.",
        "coach_drop_right_support": "Left hip drops on right support. Slow down 0.5 kilometers per hour.",
        "coach_check_side": "Trunk position changed. Check from a side view.",
        "coach_overstride": "Overstriding. Land closer under your hips with soft knees.",
        "coach_cadence_low": "Cadence is low. Shorter, quicker steps.",
        "coach_jog_rhythm": "Ease back into your usual jogging rhythm.",
        "coach_bounce": "Too much bounce. Brace your core. Raise incline 1 percent.",
        "coach_lean_forward": "Leaning too far. Chest up, don't bend at the waist.",
        "coach_lean_back": "Leaning back. Lean slightly forward from the ankles.",
        "coach_belt_back": "Drifting back. Move to the middle of the belt.",
        "coach_belt_forward": "Too far forward. Ease back a little.",
        "coach_asymmetry": "Uneven stride. Keep both feet on the same rhythm.",
        "coach_long_contact_left": "Left foot stays on the belt longer. Keep an even rhythm.",
        "coach_long_contact_right": "Right foot stays on the belt longer. Keep an even rhythm.",
        "coach_long_step_left": "The step to your left foot takes longer. Keep an even rhythm.",
        "coach_long_step_right": "The step to your right foot takes longer. Keep an even rhythm.",
    },
    "zh-rTW": {
        "coach_fatigue": "跑姿開始走樣，放鬆肩膀，建議降速 0.5 公里。",
        "coach_pelvic_drop": "骨盆下沉，收緊臀部，建議降速 0.5 公里。",
        "coach_drop_left_support": "左腳支撐時右髖下沉，建議降速 0.5 公里。",
        "coach_drop_right_support": "右腳支撐時左髖下沉，建議降速 0.5 公里。",
        "coach_check_side": "軀幹姿態有變化，請從正側面確認前傾角度。",
        "coach_overstride": "跨步過大，讓腳落在臀部下方、膝蓋微彎吸震。",
        "coach_cadence_low": "步頻偏低，縮小步幅、加快腳步。",
        "coach_jog_rhythm": "請逐漸回到平常的慢跑節奏。",
        "coach_bounce": "上下彈跳過大，收緊核心，建議坡度加 1%。",
        "coach_lean_forward": "上身前傾過多，挺胸抬頭，不要彎腰。",
        "coach_lean_back": "身體後仰，從腳踝微微前傾。",
        "coach_belt_back": "往後退了，往跑帶中間跑。",
        "coach_belt_forward": "太靠前了，稍微往後一點。",
        "coach_asymmetry": "左右步伐不對稱，注意兩腳節奏一致。",
        "coach_long_contact_left": "左腳觸地時間較長，注意兩腳節奏一致。",
        "coach_long_contact_right": "右腳觸地時間較長，注意兩腳節奏一致。",
        "coach_long_step_left": "跨到左腳的步時較長，注意兩腳節奏一致。",
        "coach_long_step_right": "跨到右腳的步時較長，注意兩腳節奏一致。",
    },
}


def synthesize_wav(
    api_key: str,
    model: str,
    voice: str,
    text: str,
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
                        "text": text,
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


def encode_m4a(wav_bytes: bytes, out_path: Path, ffmpeg: str) -> None:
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
            "-b:a",
            "96k",
            "-ar",
            "24000",
            "-ac",
            "1",
            "-movflags",
            "+faststart",
            str(out_path),
        ]
        subprocess.run(cmd, check=True)
    finally:
        tmp_path.unlink(missing_ok=True)


def main() -> int:
    repo_root = Path(__file__).resolve().parents[2]
    default_out = repo_root / "runsight-console/app/src/main/assets/voice"

    parser = argparse.ArgumentParser(description="Generate RunSight Fenrir coaching voice clips.")
    parser.add_argument("--model", default=DEFAULT_MODEL, help=f"Gemini TTS model (default: {DEFAULT_MODEL})")
    parser.add_argument("--voice", default=DEFAULT_VOICE, help=f"Prebuilt voice name (default: {DEFAULT_VOICE})")
    parser.add_argument("--locale", choices=["all", "en", "zh-rTW"], default="all", help="Which locale(s) to generate")
    parser.add_argument("--only", nargs="+", metavar="CLIP_ID", help="Generate only specific clip IDs")
    parser.add_argument("--style", help="Override speech_metadata.style for all selected clips")
    parser.add_argument("--out-dir", type=Path, default=default_out, help="Output root directory")
    parser.add_argument("--force", action="store_true", help="Overwrite existing .m4a files")
    parser.add_argument("--dry-run", action="store_true", help="List clips without calling the API")
    args = parser.parse_args()

    locales = ["en", "zh-rTW"] if args.locale == "all" else [args.locale]

    if args.only:
        valid_ids = set(CLIPS["en"].keys())
        unknown = [c for c in args.only if c not in valid_ids]
        if unknown:
            print(f"Unknown clip ID(s): {', '.join(unknown)}", file=sys.stderr)
            print(f"Valid IDs: {', '.join(sorted(valid_ids))}", file=sys.stderr)
            return 2

    if not args.dry_run:
        api_key = os.environ.get("GEMINI_API_KEY") or os.environ.get("GOOGLE_API_KEY")
        if not api_key:
            print("Error: set GEMINI_API_KEY environment variable first.", file=sys.stderr)
            return 1
        ffmpeg = shutil.which("ffmpeg")
        if not ffmpeg:
            print("Error: ffmpeg not found in PATH (install via `brew install ffmpeg`).", file=sys.stderr)
            return 1
    else:
        api_key = ""
        ffmpeg = ""

    generated = 0
    skipped = 0
    for locale in locales:
        style = args.style or DEFAULT_STYLES[locale]
        for clip_id, text in CLIPS[locale].items():
            if args.only and clip_id not in args.only:
                continue
            out_path = args.out_dir / locale / f"{clip_id}.m4a"
            if args.dry_run:
                print(f"[{locale}] {clip_id} -> {out_path.relative_to(repo_root)}")
                print(f"    text: {text}")
                continue
            if out_path.exists() and not args.force:
                print(f"[skip] {locale}/{clip_id}.m4a (exists; use --force to regenerate)")
                skipped += 1
                continue
            print(f"[gen ] {locale}/{clip_id}.m4a  ({args.model} / {args.voice})")
            wav = synthesize_wav(api_key, args.model, args.voice, text, style)
            encode_m4a(wav, out_path, ffmpeg)
            size_kb = out_path.stat().st_size / 1024
            print(f"       saved {size_kb:.1f} KB")
            generated += 1

    if not args.dry_run:
        print(f"\nDone. Generated: {generated}, skipped: {skipped}.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
