"""Start the local FastAPI application using the project configuration."""
import os
from urllib.parse import urlsplit
import uvicorn
from app.main import app


def main():
    """Listen on the local address also used by the Java client."""
    address = urlsplit(os.environ["FITAGENT_FITNESS_API_URL"])
    if address.hostname not in {"localhost", "127.0.0.1"} or not address.port:
        raise ValueError("FITAGENT_FITNESS_API_URL 需要指定本机地址与端口")
    uvicorn.run(app, host=address.hostname, port=address.port)


if __name__ == "__main__":
    main()
