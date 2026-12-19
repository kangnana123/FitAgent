"""Private endpoints for the Java worker."""
import os
from secrets import compare_digest
from threading import Lock
from fastapi import APIRouter, HTTPException, Path, Depends, Header
from pydantic import BaseModel, Field
from ..mapper import storage
from ..service import video

router = APIRouter()
lock = Lock()


def authorize(x_fitness_token: str = Header(default="")):
    """Limit private video operations to the Java application."""
    if not x_fitness_token or not compare_digest(x_fitness_token, os.environ["FITAGENT_FITNESS_SERVICE_TOKEN"]):
        raise HTTPException(403, "forbidden")


class Source(BaseModel):
    taskId: int = Field(gt=0)
    objectKey: str = Field(pattern=r"^videos/[a-f0-9-]{36}$")


class Window(Source):
    startSeconds: float = Field(ge=0)
    endSeconds: float = Field(gt=0)
    intervalSeconds: float = Field(gt=0)


class Group(BaseModel):
    id: str
    start: float = Field(ge=0)
    end: float = Field(gt=0)
    exercise: str
    view: str
    repsSeen: int | None = Field(default=None, ge=0)


class Measurement(Source):
    sets: list[Group]


@router.get("/health")
def health():
    """Check API availability."""
    return {"status": "ok"}


@router.post("/api/v1/video/probe", dependencies=[Depends(authorize)])
def probe(req: Source):
    """Load the requested private source and read its metadata."""
    with lock:
        return video.probe(storage.source(req.taskId, req.objectKey))


@router.post("/api/v1/video/frames", dependencies=[Depends(authorize)])
def frames(req: Window):
    """Extract a bounded batch of timestamped sheets."""
    if not 0 < req.endSeconds - req.startSeconds <= req.intervalSeconds * 128 + .001:
        raise HTTPException(422, "invalid frame window")
    with lock:
        return video.frames(storage.source(req.taskId, req.objectKey), req)


@router.post("/api/v1/fitness/measure", dependencies=[Depends(authorize)])
def measure(req: Measurement):
    """Run pose tracking and per-rep measurement in one process."""
    with lock:
        path = storage.source(req.taskId, req.objectKey)
        return {"sets": [video.measure(path, group) for group in req.sets]}


class Prune(BaseModel):
    keep: set[str]


@router.post("/api/v1/tasks/{task}/prune", dependencies=[Depends(authorize)])
def prune(req: Prune, task: int = Path(gt=0)):
    """Release local video and sheets not needed by the saved checkpoint."""
    with lock:
        storage.cleanup(task, req.keep)
    return {"deleted": True}


@router.delete("/api/v1/tasks/{task}", dependencies=[Depends(authorize)])
def cleanup(task: int = Path(gt=0)):
    """Release temporary objects after success or failure."""
    with lock:
        storage.cleanup(task)
    return {"deleted": True}
