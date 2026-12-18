"""Task-local private object storage."""
import os
import shutil
from urllib.parse import urlsplit
from app import SERVICE
from minio import Minio

bucket = os.environ["FITAGENT_MINIO_BUCKET"]
endpoint = urlsplit(os.environ["FITAGENT_MINIO_ENDPOINT"])
client = Minio(endpoint.netloc, access_key=os.environ["FITAGENT_MINIO_USER"],
               secret_key=os.environ["FITAGENT_MINIO_SECRET"], secure=endpoint.scheme == "https")
root = SERVICE / os.environ["FITAGENT_FITNESS_TEMP_DIR"]


def source(task, key):
    """Download the private video once per task."""
    folder = root / str(task)
    folder.mkdir(parents=True, exist_ok=True)
    path = folder / key.split("/")[1]
    if not path.exists():
        client.fget_object(bucket, key, str(path))
    return path


def cleanup(task):
    """Remove only this task's cached video and sheets."""
    shutil.rmtree(root / str(task), ignore_errors=True)
    for obj in client.list_objects(bucket, prefix=f"fitness/tmp/{task}/", recursive=True):
        client.remove_object(bucket, obj.object_name)
