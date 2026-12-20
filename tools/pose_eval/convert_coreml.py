"""
把驗證過的 RTMPose-s Halpe-26（ONNX）轉成 iOS 用的 CoreML，並以影片截圖比對兩者輸出。

  ONNX →（onnxsim 常數摺疊）→ PyTorch（onnx2torch）→ CoreML（coremltools）
  輸入改成 192x256 BGR 影像（0–255），正規化（rtmlib 的 mean/std）包進模型裡，
  iOS 端只要把裁好的人框畫進 CVPixelBuffer 就能推論。輸出仍是 simcc_x / simcc_y，由 App 解碼。

用法：
  .venv/bin/python convert_coreml.py ../../sample_video/IMG_2532.MOV ../../runsight-mobile/ios/RunSight/RTMPoseHalpe26.mlpackage
"""
import sys
from pathlib import Path

import coremltools as ct
import cv2
import numpy as np
import onnx
import onnx.numpy_helper
import onnxruntime as ort
import onnxsim
import torch
from onnx2torch import convert
from PIL import Image

ONNX = Path.home() / ".cache/rtmlib/hub/checkpoints/rtmpose-s_simcc-body7_pt-body7-halpe26_700e-256x192-7f134165_20230605.onnx"
MEAN = [123.675, 116.28, 103.53]
STD = [58.395, 57.12, 57.375]


class Normalized(torch.nn.Module):
    def __init__(self, net):
        super().__init__()
        self.net = net
        self.register_buffer("mean", torch.tensor(MEAN).view(1, 3, 1, 1))
        self.register_buffer("std", torch.tensor(STD).view(1, 3, 1, 1))

    def forward(self, x):
        return self.net((x - self.mean) / self.std)


def crop(video):
    """實驗時記錄的人框（out/boxes.csv 中段），用 rtmlib 同一套前處理裁成 192x256 BGR。"""
    import csv
    from rtmlib.tools.pose_estimation.pre_processings import bbox_xyxy2cs, top_down_affine
    rows = list(csv.reader(open(Path(__file__).parent / "out/boxes.csv")))[1:]
    ts, *box = map(float, rows[len(rows) // 2])
    cap = cv2.VideoCapture(str(video))
    cap.set(cv2.CAP_PROP_POS_MSEC, ts)
    ok, frame = cap.read()
    assert ok
    center, scale = bbox_xyxy2cs(np.array(box), padding=1.25)
    img, _ = top_down_affine((192, 256), scale, center, frame)
    return np.clip(img, 0, 255).astype(np.uint8)


def decode(sx, sy):
    x, y = sx[0].argmax(-1) / 2.0, sy[0].argmax(-1) / 2.0
    score = (sx[0].max(-1) + sy[0].max(-1)) / 2
    return np.stack([x, y], -1), score


def main():
    video, out = sys.argv[1], sys.argv[2]
    # 固定 batch=1 並常數摺疊：原模型的 Clip 上下限是執行期算出來的，onnx2torch 不支援。
    simplified, ok = onnxsim.simplify(onnx.load(str(ONNX)), overwrite_input_shapes={"input": [1, 3, 256, 192]})
    assert ok
    # 兩個 Clip 只有下限、上限留空，onnx2torch 不接受空輸入：補一個 +inf 常數。
    simplified.graph.initializer.append(onnx.numpy_helper.from_array(np.array(np.inf, dtype=np.float32), "clip_no_max"))
    for n in simplified.graph.node:
        if n.op_type == "Clip" and len(n.input) == 3 and n.input[2] == "":
            n.input[2] = "clip_no_max"
    torch_net = Normalized(convert(simplified)).eval()
    example = torch.zeros(1, 3, 256, 192)
    traced = torch.jit.trace(torch_net, example)

    model = ct.convert(
        traced,
        inputs=[ct.ImageType(name="image", shape=example.shape, color_layout=ct.colorlayout.BGR)],
        outputs=[ct.TensorType(name="simcc_x"), ct.TensorType(name="simcc_y")],
        minimum_deployment_target=ct.target.iOS17,
        # FP16 會讓髖部關鍵點偏 2–3 px（192x256 空間），正好是步態引擎最依賴的點；FP32 與 ONNX 完全一致。
        compute_precision=ct.precision.FLOAT32,
    )
    model.short_description = "RTMPose-s Halpe-26 (body7), 192x256 BGR input, SimCC outputs (split ratio 2)"
    model.save(out)

    bgr = crop(video)
    ref_x, ref_y = ort.InferenceSession(str(ONNX)).run(
        None, {"input": ((bgr - MEAN) / STD).transpose(2, 0, 1)[None].astype(np.float32)})
    # CoreML 的 BGR ImageType 吃 RGB 的 PIL 影像，內部再換成 BGR。
    pred = ct.models.MLModel(out).predict({"image": Image.fromarray(cv2.cvtColor(bgr, cv2.COLOR_BGR2RGB))})
    k_ref, s_ref = decode(ref_x, ref_y)
    k_ml, s_ml = decode(pred["simcc_x"], pred["simcc_y"])
    good = s_ref > 0.3
    err = np.linalg.norm(k_ref - k_ml, axis=-1)[good]
    print(f"keypoints with score>0.3: {good.sum()}/26")
    print(f"position error px (in 192x256): mean {err.mean():.2f}, max {err.max():.2f}")
    print(f"score diff: max {np.abs(s_ref - s_ml).max():.3f}")
    assert err.max() <= 0.5, "CoreML 與 ONNX 輸出差異過大"


if __name__ == "__main__":
    main()
