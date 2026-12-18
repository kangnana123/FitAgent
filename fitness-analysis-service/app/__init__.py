"""Load local fitness settings before any endpoint or algorithm is imported."""
import os
from pathlib import Path
from dotenv import dotenv_values

SERVICE = Path(__file__).resolve().parents[1]
ROOT = SERVICE.parent
for key, value in dotenv_values(ROOT / ".env", interpolate=False).items():
    if key.startswith(("FITAGENT_FITNESS_", "FITAGENT_MINIO_")) and value is not None:
        os.environ.setdefault(key, value)
