"""Run inside the fitagent conda environment with unittest."""
import os
from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
from unittest import TestCase
from unittest.mock import patch

import numpy as np
from fastapi.testclient import TestClient

from app.algorithm import library, reps
from app.main import app
from app.mapper import storage
from app.service.video import measure


class FitnessTest(TestCase):
    @patch("app.mapper.storage.client")
    def test_prune_checkpoint(self, client):
        """Drop the cache and unused sheets while preserving the checkpoint and other tasks."""
        keep = "fitness/tmp/7/a.jpg"
        unused = "fitness/tmp/7/b.jpg"
        client.list_objects.return_value = [SimpleNamespace(object_name=k) for k in (keep, unused)]
        with TemporaryDirectory() as folder, patch.object(storage, "root", Path(folder)):
            for task in ("7", "8"):
                (storage.root / task).mkdir()
                (storage.root / task / "cached").touch()
            api = TestClient(app)
            api.headers["X-Fitness-Token"] = os.environ["FITAGENT_FITNESS_SERVICE_TOKEN"]
            result = api.post("/api/v1/tasks/7/prune", json={"keep": [keep]})
            self.assertEqual(result.status_code, 200)
            self.assertFalse((storage.root / "7").exists())
            self.assertTrue((storage.root / "8" / "cached").exists())
            client.list_objects.assert_called_once_with(storage.bucket, prefix="fitness/tmp/7/", recursive=True)
            client.remove_object.assert_called_once_with(storage.bucket, unused)
            storage.cleanup(7)
            client.remove_object.assert_any_call(storage.bucket, keep)

    def test_validation(self):
        """Reject unscoped object paths before accessing MinIO."""
        client = TestClient(app)
        self.assertEqual(client.get("/health").status_code, 200)
        self.assertEqual(client.post("/api/v1/video/probe", json={}).status_code, 403)
        client.headers["X-Fitness-Token"] = os.environ["FITAGENT_FITNESS_SERVICE_TOKEN"]
        response = client.post("/api/v1/video/probe", json={"taskId": 1, "objectKey": "../private"})
        self.assertEqual(response.status_code, 422)

    def test_count(self):
        """Ignore minor peaks between completed reps."""
        self.assertEqual(reps.turns(np.array([0, 1, 0, .02, 0, 1, 0]), 4, .15), [1, 5])

    def test_view(self):
        """Do not infer unsupported angles from rear views."""
        self.assertIn("back_squat", library.exercises())
        group = SimpleNamespace(id="S1", exercise="back_squat", view="back", repsSeen=3)
        self.assertFalse(measure(None, group)["measured"])

    @patch("app.service.video.pose.scan")
    def test_missing(self, scan):
        """Do not turn occlusion into zero observed repetitions."""
        scan.return_value = dict(t=np.arange(10), conf=np.zeros((10, 17)))
        group = SimpleNamespace(id="S1", exercise="back_squat", view="side", repsSeen=3, start=0, end=3)
        result = measure(None, group)
        self.assertEqual(result["repsSeen"], 3)
        self.assertFalse(result["measured"])
