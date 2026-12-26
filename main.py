from __future__ import annotations
import argparse
from core.config import settings



def main() -> None:
    parser = argparse.ArgumentParser(
        description="SALLY interface launcher"
    )
    parser.add_argument(
        "interface",
        nargs="?",
        choices=("web", "telegram"),
        default="web",
        help="interface to launch",
    )

    args = parser.parse_args()

    if args.interface == "web":
        import uvicorn

        uvicorn.run(
            "core.gateway.web:app",
            host=settings.server.host,
            port=settings.server.port,
            reload=False,
            # An open page keeps a live connection for tasks. Without a limit,
            # Ctrl+C would wait for that page to be closed.
            timeout_graceful_shutdown=2,
        )
        return

    if args.interface == "telegram":
        from core.gateway.telegram import run_telegram

        run_telegram()


if __name__ == "__main__":
    main()
