"""
在 Mac 上用與手機端相同的 Two-Stage 管線抽出 Halpe-26 骨架，供步態引擎重播驗證。

  Stage 1: YOLOX-tiny（HumanArt）— 每 5 幀偵測一次，ROI 內取最大人框，外擴 15%
  Stage 2: RTMPose-s Halpe-26（256x192）
  One Euro Filter 平滑後輸出 CSV：ts_ms, x0,y0,s0, ..., x25,y25,s25

用法：
  .venv/bin/python extract_keypoints.py ../../sample_video/IMG_2532.MOV out/
"""
import argparse
import csv
import math
import time
from pathlib import Path

import cv2
import numpy as np
from rtmlib import YOLOX, RTMPose

DET_URL = "https://download.openmmlab.com/mmpose/v1/projects/rtmposev1/onnx_sdk/yolox_tiny_8xb8-300e_humanart-6f3252f9.zip"
POSE_URL = "https://download.openmmlab.com/mmpose/v1/projects/rtmposev1/onnx_sdk/rtmpose-s_simcc-body7_pt-body7-halpe26_700e-256x192-7f134165_20230605.zip"


class OneEuro:
    """One Euro Filter（Casiez 2012），對整個關鍵點陣列向量化。"""

    def __init__(self, min_cutoff=1.0, beta=0.05, d_cutoff=1.0):
        self.min_cutoff, self.beta, self.d_cutoff = min_cutoff, beta, d_cutoff
        self.t = self.x = self.dx = None

    @staticmethod
    def _alpha(dt, cutoff):
        tau = 1.0 / (2 * math.pi * cutoff)
        return 1.0 / (1.0 + tau / dt)

    def __call__(self, t, x):
        if self.t is None:
            self.t, self.x, self.dx = t, x.copy(), np.zeros_like(x)
            return x
        dt = max(t - self.t, 1e-3)
        a_d = self._alpha(dt, self.d_cutoff)
        dx = a_d * (x - self.x) / dt + (1 - a_d) * self.dx
        a = self._alpha(dt, self.min_cutoff + self.beta * np.abs(dx))
        self.x = a * x + (1 - a) * self.x
        self.t, self.dx = t, dx
        return self.x


def pick_box(boxes, w, h, roi):
    """跑步機中央 ROI 過濾 + 最大面積鎖定，外擴 15%。"""
    x0, x1 = roi[0] * w, roi[1] * w
    best, best_area = None, 0
    for b in boxes:
        cx = (b[0] + b[2]) / 2
        area = (b[2] - b[0]) * (b[3] - b[1])
        if x0 <= cx <= x1 and area > best_area:
            best, best_area = b, area
    if best is None:
        return None
    bw, bh = best[2] - best[0], best[3] - best[1]
    pad_w, pad_h = bw * 0.15 / 2, bh * 0.15 / 2
    return [max(0, best[0] - pad_w), max(0, best[1] - pad_h), min(w, best[2] + pad_w), min(h, best[3] + pad_h)]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("video")
    ap.add_argument("out_dir")
    ap.add_argument("--det-every", type=int, default=5)
    ap.add_argument("--roi", type=float, nargs=2, default=[0.15, 0.85], help="ROI 水平範圍（畫面寬度比例）")
    args = ap.parse_args()

    out = Path(args.out_dir)
    out.mkdir(parents=True, exist_ok=True)
    det = YOLOX(DET_URL, model_input_size=(416, 416))
    pose = RTMPose(POSE_URL, model_input_size=(192, 256))
    euro = OneEuro()

    cap = cv2.VideoCapture(args.video)
    w, h = int(cap.get(cv2.CAP_PROP_FRAME_WIDTH)), int(cap.get(cv2.CAP_PROP_FRAME_HEIGHT))
    header = ["ts_ms"] + [f"{c}{i}" for i in range(26) for c in ("x", "y", "s")]
    f_raw = open(out / "keypoints_raw.csv", "w", newline="")
    f_flt = open(out / "keypoints.csv", "w", newline="")
    f_box = open(out / "boxes.csv", "w", newline="")
    raw_w, flt_w, box_w = csv.writer(f_raw), csv.writer(f_flt), csv.writer(f_box)
    raw_w.writerow(header)
    flt_w.writerow(header)
    box_w.writerow(["ts_ms", "x0", "y0", "x1", "y1"])

    box, n, det_ms, pose_ms, misses = None, 0, [], [], 0
    while True:
        ok, frame = cap.read()
        if not ok:
            break
        h, w = frame.shape[:2]
        ts = cap.get(cv2.CAP_PROP_POS_MSEC)
        if n % args.det_every == 0 or box is None:
            t0 = time.perf_counter()
            res = det(frame)
            boxes = res[0] if isinstance(res, tuple) else res
            det_ms.append((time.perf_counter() - t0) * 1000)
            box = pick_box(boxes, frame.shape[1], frame.shape[0], args.roi) or box
        n += 1
        if box is None:
            misses += 1
            continue
        t0 = time.perf_counter()
        kpts, scores = pose(frame, bboxes=[box])
        pose_ms.append((time.perf_counter() - t0) * 1000)
        k, s = kpts[0], scores[0]
        f = euro(ts / 1000.0, k.astype(np.float64))
        raw_w.writerow([f"{ts:.1f}"] + [f"{v:.2f}" for i in range(26) for v in (k[i, 0], k[i, 1], s[i])])
        flt_w.writerow([f"{ts:.1f}"] + [f"{v:.2f}" for i in range(26) for v in (f[i, 0], f[i, 1], s[i])])
        box_w.writerow([f"{ts:.1f}"] + [f"{v:.1f}" for v in box])

    for f_ in (f_raw, f_flt, f_box):
        f_.close()
    print(f"frames={n} size={w}x{h} no_person={misses}")
    print(f"det  avg {np.mean(det_ms):.1f} ms ({len(det_ms)} runs)")
    print(f"pose avg {np.mean(pose_ms):.1f} ms ({len(pose_ms)} runs)")


if __name__ == "__main__":
    main()
