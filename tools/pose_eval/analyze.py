"""
把骨架 CSV 與步態引擎重播結果放在一起檢查：
  - timeseries.png：骨盆 Y、雙腳最低點、引擎偵測到的步伐、骨盆傾斜、步頻
  - 終端機摘要：步數、左右交替率、步頻（引擎 vs. 腳踝訊號頻譜的獨立參考值）、振幅、骨盆下沉、落點
  - overlay.mp4（--video）：骨架 + 即時指標疊圖，肉眼核對

用法：
  .venv/bin/python analyze.py out/ out/yaw40 [--video ../../sample_video/IMG_2532.MOV] [--from-s 8]
"""
import argparse
import csv
from pathlib import Path

import cv2
import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np

L_SH, R_SH, L_HIP, R_HIP, L_ANK, R_ANK, L_TOE, R_TOE, L_HEEL, R_HEEL = 5, 6, 11, 12, 15, 16, 20, 21, 24, 25
EDGES = [(5, 6), (5, 7), (7, 9), (6, 8), (8, 10), (5, 11), (6, 12), (11, 12), (11, 13), (13, 15), (12, 14), (14, 16),
         (15, 24), (15, 20), (20, 22), (16, 25), (16, 21), (21, 23), (17, 18), (18, 19), (0, 17)]


def read_csv(path):
    with open(path) as f:
        r = csv.DictReader(f)
        rows = list(r)
    return rows


def col(rows, name, cast=float):
    return np.array([cast(r[name]) if r[name] != "" else np.nan for r in rows])


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("kp_dir")
    ap.add_argument("replay_dir")
    ap.add_argument("--video")
    ap.add_argument("--from-s", type=float, default=0, help="摘要只統計這個秒數之後（排除走路暖身）")
    args = ap.parse_args()

    kp_rows = read_csv(Path(args.kp_dir) / "keypoints.csv")
    ts = col(kp_rows, "ts_ms") / 1000
    K = np.array([[[float(r[f"x{i}"]), float(r[f"y{i}"]), float(r[f"s{i}"])] for i in range(26)] for r in kp_rows])
    pelvis_y = (K[:, L_HIP, 1] + K[:, R_HIP, 1]) / 2
    foot_l = np.maximum(K[:, L_HEEL, 1], K[:, L_TOE, 1])
    foot_r = np.maximum(K[:, R_HEEL, 1], K[:, R_TOE, 1])

    m = read_csv(Path(args.replay_dir) / "metrics.csv")
    mt = col(m, "ts_ms") / 1000
    steps = read_csv(Path(args.replay_dir) / "steps.csv")
    st = col(steps, "ts_ms") / 1000 if steps else np.array([])
    sfoot = [s["foot"] for s in steps]
    soff = col(steps, "lateral_offset_cm") if steps else np.array([])

    # ---- 獨立參考：腳踝 Y 的主頻率 = 跨步頻率（一左一右），× 2 × 60 = spm
    sel = ts >= args.from_s
    dt = np.median(np.diff(ts))
    sig = K[sel, L_ANK, 1] - np.mean(K[sel, L_ANK, 1])
    spec = np.abs(np.fft.rfft(sig * np.hanning(len(sig))))
    freqs = np.fft.rfftfreq(len(sig), dt)
    band = (freqs > 0.6) & (freqs < 2.0)  # 跨步 36–120 次/分
    stride_hz = freqs[band][np.argmax(spec[band])]

    ssel = st >= args.from_s
    feet = [f for f, s in zip(sfoot, ssel) if s]
    same = sum(1 for a, b in zip(feet, feet[1:]) if a == b)
    msel = mt >= args.from_s
    print(f"== 摘要（{args.from_s:.0f}s 之後）==")
    print(f"偵測步數 {len(feet)}，左右未交替 {same} 次（{same / max(1, len(feet) - 1):.0%}）")
    print(f"步頻 引擎中位數 {np.nanmedian(col(m, 'cadence_spm')[msel]):.1f} spm ／ 腳踝頻譜參考 {stride_hz * 120:.1f} spm")
    print(f"垂直振幅 中位數 {np.nanmedian(col(m, 'vo_cm')[msel]):.1f} cm")
    print(f"骨盆下沉 中位數 L {np.nanmedian(col(m, 'drop_l_deg')[msel]):.1f}° R {np.nanmedian(col(m, 'drop_r_deg')[msel]):.1f}°")
    print(f"步時 中位數 L {np.nanmedian(col(m, 'step_time_l_ms')[msel]):.0f} ms R {np.nanmedian(col(m, 'step_time_r_ms')[msel]):.0f} ms")
    for foot in ("LEFT", "RIGHT"):
        o = np.array([x for x, f, s in zip(soff, sfoot, ssel) if s and f == foot])
        if len(o):
            print(f"落點外側 {foot:5s} 中位數 {np.nanmedian(o):5.1f} cm（{np.nanmin(o):.1f} ~ {np.nanmax(o):.1f}）")
    print(f"關鍵點平均信心：髖 {K[sel][:, [L_HIP, R_HIP], 2].mean():.2f}  腳跟 {K[sel][:, [L_HEEL, R_HEEL], 2].mean():.2f}  "
          f"大拇指 {K[sel][:, [L_TOE, R_TOE], 2].mean():.2f}  右腳跟 {K[sel][:, R_HEEL, 2].mean():.2f}")

    # ---- 圖
    fig, ax = plt.subplots(4, 1, figsize=(16, 13), sharex=True)
    ax[0].plot(ts, pelvis_y, color="k", lw=1, label="骨盆 Y（px，向下為正）")
    for t, f in zip(st, sfoot):
        ax[0].axvline(t, color="tab:blue" if f == "LEFT" else "tab:red", alpha=0.5, lw=1)
    ax[0].invert_yaxis()
    ax[0].set_title("Pelvis Y with detected steps (blue = LEFT, red = RIGHT)")
    ax[1].plot(ts, foot_l, color="tab:blue", lw=1, label="left foot lowest y")
    ax[1].plot(ts, foot_r, color="tab:red", lw=1, label="right foot lowest y")
    ax[1].invert_yaxis()
    ax[1].legend(loc="upper right")
    ax[1].set_title("Foot lowest point (y)")
    ax[2].plot(mt, col(m, "tilt_deg"), lw=1, label="tilt (deg, + = right hip lower)")
    ax[2].plot(mt, col(m, "drop_l_deg"), lw=1.5, label="drop max L")
    ax[2].plot(mt, col(m, "drop_r_deg"), lw=1.5, label="drop max R")
    ax[2].legend(loc="upper right")
    ax[2].set_title("Pelvis tilt / drop")
    ax[3].plot(mt, col(m, "cadence_spm"), label="engine cadence (spm)")
    ax[3].axhline(stride_hz * 120, color="gray", ls="--", label="ankle spectrum reference")
    ax[3].plot(mt, col(m, "vo_cm") * 10, label="VO × 10 (cm)")
    ax[3].legend(loc="lower right")
    ax[3].set_xlabel("time (s)")
    for a in ax:
        a.axvspan(0, args.from_s, color="gray", alpha=0.08)
    fig.tight_layout()
    out_png = Path(args.replay_dir) / "timeseries.png"
    fig.savefig(out_png, dpi=90)
    print(f"→ {out_png}")

    if args.video:
        render(args.video, ts, K, mt, m, st, sfoot, Path(args.replay_dir) / "overlay.mp4")


def render(video, ts, K, mt, m, st, sfoot, out_path):
    cap = cv2.VideoCapture(video)
    scale = 0.5
    writer = None
    cad, vo, tilt = col(m, "cadence_spm"), col(m, "vo_cm"), col(m, "tilt_deg")
    for i, t in enumerate(ts):
        ok, frame = cap.read()
        if not ok:
            break
        for a, b in EDGES:
            if K[i, a, 2] > 0.3 and K[i, b, 2] > 0.3:
                cv2.line(frame, tuple(K[i, a, :2].astype(int)), tuple(K[i, b, :2].astype(int)), (255, 200, 0), 4)
        for j in range(26):
            if K[i, j, 2] > 0.3:
                c = (255, 120, 0) if j in (L_HEEL, L_TOE, L_ANK) else (0, 0, 255) if j in (R_HEEL, R_TOE, R_ANK) else (255, 255, 255)
                cv2.circle(frame, tuple(K[i, j, :2].astype(int)), 7, c, -1)
        k = np.searchsorted(mt, t, side="right") - 1
        recent = [(s, f) for s, f in zip(st, sfoot) if 0 <= t - s < 0.25]
        lines = [f"t {t:5.1f}s", f"cadence {cad[k]:.0f} spm" if k >= 0 and not np.isnan(cad[k]) else "cadence --",
                 f"VO {vo[k]:.1f} cm" if k >= 0 and not np.isnan(vo[k]) else "VO --",
                 f"tilt {tilt[k]:+.1f} deg" if k >= 0 and not np.isnan(tilt[k]) else "tilt --"]
        if recent:
            lines.append(f"STEP {recent[-1][1]}")
        for n_, s in enumerate(lines):
            cv2.putText(frame, s, (30, 1300 + n_ * 70), cv2.FONT_HERSHEY_SIMPLEX, 2,
                        (0, 255, 0) if s.startswith("STEP") else (255, 255, 255), 5)
        small = cv2.resize(frame, None, fx=scale, fy=scale)
        if writer is None:
            writer = cv2.VideoWriter(str(out_path), cv2.VideoWriter_fourcc(*"mp4v"), 30, (small.shape[1], small.shape[0]))
        writer.write(small)
    writer.release()
    print(f"→ {out_path}")


if __name__ == "__main__":
    main()
