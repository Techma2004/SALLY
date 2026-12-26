from __future__ import annotations

from core.tooling import ToolRegistry
from core.science import (
    convert_units,
    scientific_calculate,
    scientific_constant,
)


def create_tool_registry() -> ToolRegistry:
    registry = ToolRegistry()

    registry.register(
        "calculator",
        _calculator,
        description="Safely evaluates basic arithmetic expressions.",
    )

    registry.register(
        "datetime",
        _datetime,
        description="Returns the current local date and time.",
    )

    registry.register(
        "machine_status",
        _machine_status,
        description=(
            "Returns the live machine time, CPU usage, memory, disks, "
            "network traffic, battery, uptime, platform, and architecture."
        ),
    )

    registry.register(
        "science_calculate",
        scientific_calculate,
        description="Performs verified scientific calculations.",
        requires_inference=True,
    )

    registry.register(
        "unit_convert",
        convert_units,
        description="Converts compatible scientific units.",
        requires_inference=True,
    )

    registry.register(
        "scientific_constant",
        scientific_constant,
        description="Returns verified scientific constants.",
        requires_inference=True,
    )

    return registry


def _calculator(expression: str) -> str:
    from .calculator import calculate

    return calculate(expression)


def _datetime() -> str:
    from .datetime_tool import current_datetime

    return current_datetime()


def _machine_status() -> dict:
    from core.native import machine_status

    return machine_status()

