"""Decode frames, construct timestamped sheets and measure movement."""
from io import BytesIO
from uuid import uuid4
import math
import cv2
import numpy as np
from fastapi import HTTPException
from ..algorithm import library, pose, reps
from ..mapper import storage


def probe(path):
    """Read video metadata and reject undecodable streams."""
    cap = cv2.VideoCapture(str(path))
    try:
        fps = cap.get(cv2.CAP_PROP_FPS)
        n = cap.get(cv2.CAP_PROP_FRAME_COUNT)
        if not (0 < fps < 1000 and math.isfinite(n) and n > 0 and cap.read()[0]):
            raise HTTPException(422, "invalid video")
        return dict(duration=n / fps, fps=fps, width=int(cap.get(3)), height=int(cap.get(4)))
    finally:
        cap.release()


def save_sheet(task, sheet, start, end):
    """Store a private JPEG with the source time range."""
    key = f"fitness/tmp/{task}/{uuid4()}.jpg"
    data = cv2.imencode(".jpg", sheet)[1].tobytes()
    storage.client.put_object(storage.bucket, key, BytesIO(data), len(data), content_type="image/jpeg")
    return dict(objectKey=key, startSeconds=start, endSeconds=end)


def frames(path, req):
    """Sample a window in decode order, retaining at most one contact sheet in memory."""
    cap = cv2.VideoCapture(str(path))
    sheets, count = [], 0
    target = req.startSeconds
    try:
        cap.set(cv2.CAP_PROP_POS_MSEC, target * 1000)
        while cap.grab():
            t = cap.get(cv2.CAP_PROP_POS_MSEC) / 1000
            if t >= req.endSeconds:
                break
            if t + .001 < target:
                continue
            ok, frame = cap.retrieve()
            if not ok:
                break
            if count % 16 == 0:
                sheet = np.zeros((4 * 320, 4 * 320, 3), dtype=np.uint8)
                first = t
            h, w = frame.shape[:2]
            scale = min(320 / w, 292 / h)
            img = cv2.resize(frame, (max(1, round(w * scale)), max(1, round(h * scale))))
            y, x = (count % 16 // 4) * 320, (count % 4) * 320
            sheet[y:y+img.shape[0], x:x+img.shape[1]] = img
            cv2.putText(sheet, f"{t:.2f}s", (x+5, y+314), cv2.FONT_HERSHEY_SIMPLEX, .65, (255,255,255), 2)
            count += 1
            last = t
            target += req.intervalSeconds
            if count % 16 == 0:
                sheets.append(save_sheet(req.taskId, sheet, first, last))
        if count % 16:
            sheets.append(save_sheet(req.taskId, sheet, first, last))
        if not count:
            raise HTTPException(422, "no frames")
        return dict(frameCount=count, sheets=sheets)
    finally:
        cap.release()


def measure(path, group):
    """Restrict metrics to supported views and keep both counts."""
    ex = library.exercises().get(group.exercise)
    result = dict(id=group.id, measured=False, repsSeen=group.repsSeen, reps=[], n=0)
    if not ex or group.view not in pose.MEASURED_VIEWS:
        return dict(result, note="动作或拍摄视角不支持量化")
    metrics = library.valid_metrics(ex, "side" if group.view == "oblique" else group.view)
    track = pose.scan(path, group.start, group.end, 30)
    if len(track["t"]) < 5 or np.count_nonzero(track["conf"].max(axis=1) >= reps.KP_MIN) < 5:
        return dict(result, note="有效人体关键点不足")
    data = reps.measure(track["t"], track["kp"], track["conf"], ex["pattern"], metrics, group.repsSeen)
    result.update(data, measured=bool(data["reps"]), metrics=metrics)
    if not result["measured"]:
        result["note"] = "未可靠识别完整动作周期"
    elif group.view == "oblique":
        result["note"] = "斜侧面角度为近似值"
    return result
