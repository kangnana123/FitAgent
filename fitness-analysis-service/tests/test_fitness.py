"""Run inside the fitagent conda environment with unittest."""
import os
from types import SimpleNamespace
from unittest import TestCase
from unittest.mock import patch

import numpy as np
from fastapi.testclient import TestClient

from app.algorithm import library, reps
from app.main import app
from app.service.video import measure


class FitnessTest(TestCase):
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
