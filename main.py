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
        choices=("web", "telegram", "brain-key"),
        default="web",
        help="interface to launch, or brain-key to let an agent into the brain",
    )
    parser.add_argument(
        "agent",
        nargs="?",
        help="for brain-key: the agent's name, such as hermes",
    )

    args = parser.parse_args()

    if args.interface == "brain-key":
        from core.brain import BrainKeys
        from core.config import PROJECT_ROOT

        if not args.agent:
            parser.error("brain-key needs a name, such as: brain-key hermes")

        try:
            key = BrainKeys(PROJECT_ROOT / settings.brain.keys_path).create(args.agent)
        except ValueError as exc:
            parser.error(str(exc))

        print(f"Key for {args.agent}. It is shown only once:\n\n{key}\n")
        print(f"Address: http://127.0.0.1:{settings.server.port}/mcp")
        print(f"Header:  Authorization: Bearer {key}")
        return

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
