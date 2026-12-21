"""Check local coach clips against the manifest with ffprobe and a full ffmpeg decode."""
import argparse
import csv
import json
import re
import subprocess
from pathlib import Path
from zipfile import ZipFile, ZIP_STORED

ROOT = Path(__file__).resolve().parents[2]
ASSETS = ROOT / "runsight-console/app/src/main/assets"
MANIFEST = ROOT / "docs/coach_voice_manifest_v1.json"


def verify(path):
    data = subprocess.check_output([
        "ffprobe", "-v", "error", "-show_streams", "-of", "json", str(path)
    ])
    stream, = json.loads(data)["streams"]
    assert (stream["codec_name"], stream["profile"], stream["sample_rate"], stream["channels"]) == (
        "aac", "LC", "24000", 1
    ), path
    report = subprocess.run([
        "ffmpeg", "-nostdin", "-xerror", "-i", str(path), "-af", "volumedetect", "-f", "null", "-"
    ], capture_output=True, text=True, check=True)
    peak = float(re.search(r"max_volume: ([-.0-9]+)", report.stderr)[1])
    assert float(stream["duration"]) > 0 and peak > -60, path
    return stream["duration"], stream["bit_rate"], peak


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--apk", type=Path)
    parser.add_argument("--report", type=Path, required=True)
    args = parser.parse_args()
    clips = json.loads(MANIFEST.read_text())["clips"]
    assert len({c["path"] for c in clips}) == len(clips)
    rows = []
    for clip in clips:
        name = clip["path"]
        path = ASSETS / name
        if not path.exists() and clip["locale"] == "zh-TW" and clip["group"] == "rail":
            rows.append([name, "TTS fallback", "", "", ""])
            continue
        if args.apk:
            with ZipFile(args.apk) as apk:
                entry = apk.getinfo("assets/" + name)
                assert entry.compress_type == ZIP_STORED and apk.read(entry) == path.read_bytes(), name
        rows.append([name, "decoded", *verify(path)])
    with args.report.open("w", newline="") as out:
        writer = csv.writer(out)
        writer.writerow(["path", "result", "duration_s", "bitrate_bps", "peak_dbfs"])
        writer.writerows(rows)
    print(f"{sum(r[1]=='decoded' for r in rows)} decoded, {sum(r[1]!='decoded' for r in rows)} TTS")


if __name__ == "__main__":
    main()
