from __future__ import annotations

import os
from functools import lru_cache
from pathlib import Path

import numpy as np

from app import SERVICE

WEIGHTS = SERVICE / os.environ["FITAGENT_FITNESS_WEIGHTS_DIR"]
POSE_MODEL = os.environ["FITAGENT_FITNESS_POSE_MODEL"]
MEASURED_VIEWS = ("side", "oblique", "front")
BATCH = 4


def iou(a: np.ndarray, b: np.ndarray) -> float:
    """Compute the intersection over union of two person boxes."""
    x0, y0, x1, y1 = max(a[0], b[0]), max(a[1], b[1]), min(a[2], b[2]), min(a[3], b[3])
    inter = max(0.0, x1 - x0) * max(0.0, y1 - y0)
    area = (a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - inter
    return float(inter / area) if area > 0 else 0.0


def pick(boxes: list[np.ndarray], last: np.ndarray | None, who: np.ndarray | None) -> int | None:
    """Index of the lifter among this frame's boxes: most overlap with the last pick (or the `who` box), else the
    largest box."""
    if not boxes:
        return None
    ref = last if last is not None else who
    if ref is not None:
        ov = [iou(b, ref) for b in boxes]
        if max(ov) > 0.2:
            return int(np.argmax(ov))
    return int(np.argmax([(b[2] - b[0]) * (b[3] - b[1]) for b in boxes]))


@lru_cache(maxsize=1)
def detector():
    """Reuse one pose model across sets."""
    from ultralytics import YOLO
    return YOLO(str(WEIGHTS / POSE_MODEL))


def scan(video: Path, t0: float, t1: float, fps_cap: float, who: list | None = None) -> dict:
    """Track keypoints in a single video time window."""
    import cv2
    model = detector()
    cap = cv2.VideoCapture(str(video))
    native = cap.get(cv2.CAP_PROP_FPS) or 30.0
    step = max(1, int(round(native / fps_cap)))
    cap.set(cv2.CAP_PROP_POS_MSEC, t0 * 1000)
    ts, frames, out = [], [], dict(t=[], kp=[], conf=[], box=[])
    last, whob = None, (np.array(who, float) if who else None)

    def flush():
        """Track the selected subject through this batch."""
        nonlocal last
        if not frames:
            return
        for t, r in zip(ts, model(frames, verbose=False, device=os.environ["FITAGENT_FITNESS_DEVICE"])):
            boxes = [b for b in r.boxes.xyxy.cpu().numpy()] if r.boxes is not None else []
            i = pick(boxes, last, whob)
            if i is None:
                out["t"].append(t); out["kp"].append(np.full((17, 2), np.nan)); out["conf"].append(np.zeros(17))
                out["box"].append(np.full(4, np.nan))
                continue
            last = boxes[i]
            out["t"].append(t); out["kp"].append(r.keypoints.xy.cpu().numpy()[i])
            out["conf"].append(r.keypoints.conf.cpu().numpy()[i]); out["box"].append(boxes[i])
        ts.clear(); frames.clear()

    k = 0
    while True:
        ok, img = cap.read()
        if not ok:
            break
        t = cap.get(cv2.CAP_PROP_POS_MSEC) / 1000
        if t > t1:
            break
        if k % step == 0 and t >= t0 - 1e-3:
            ts.append(round(t, 4)); frames.append(img)
            if len(frames) >= BATCH:
                flush()
        k += 1
    flush()
    cap.release()
    return {k: np.array(v, float) for k, v in out.items()}
