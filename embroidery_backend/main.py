"""Einstiegspunkt: startet das Web-Dashboard.

    python main.py [--host 0.0.0.0] [--port 8420] [--reload]

Dashboard danach im Browser oeffnen: http://127.0.0.1:8420
"""
import argparse

import uvicorn


def main() -> None:
    ap = argparse.ArgumentParser(description="Stickmaschinen-Backend")
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=8420)
    ap.add_argument("--reload", action="store_true")
    args = ap.parse_args()
    uvicorn.run("stitchhost.server:app", host=args.host, port=args.port, reload=args.reload)


if __name__ == "__main__":
    main()
