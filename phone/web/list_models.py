"""Makes web/src/models.json from a copy of https://github.com/sst/models.dev

    python3 phone/web/list_models.py path/to/models.dev

The list there is much longer. This keeps services that people know, that take
a plain key and that speak the "chat completions" form. Any other one can be
typed in as "Another service".
"""

import json
import subprocess
import sys
import tomllib
from pathlib import Path

HOME = Path(sys.argv[1])
MOST = 14

# models.dev names no address for these. They come from each service's own docs.
ADDRESSES = {
    "anthropic": "https://api.anthropic.com/v1",
    "cerebras": "https://api.cerebras.ai/v1",
    "cohere": "https://api.cohere.ai/compatibility/v1",
    "deepinfra": "https://api.deepinfra.com/v1/openai",
    "google": "https://generativelanguage.googleapis.com/v1beta/openai",
    "groq": "https://api.groq.com/openai/v1",
    "minimax": "https://api.minimax.io/v1",
    "minimax-cn": "https://api.minimax.cn/v1",
    "mistral": "https://api.mistral.ai/v1",
    "openai": "https://api.openai.com/v1",
    "togetherai": "https://api.together.xyz/v1",
    "xai": "https://api.x.ai/v1",
}
SERVICES = [
    *ADDRESSES, "alibaba", "alibaba-cn", "alibaba-token-plan-cn", "deepseek", "fireworks-ai", "huggingface", "moonshotai",
    "moonshotai-cn", "nebius", "novita-ai", "nvidia", "ollama-cloud", "opencode", "opencode-go", "openrouter", "sambanova",
    "scaleway", "siliconflow", "siliconflow-cn", "stepfun", "stepfun-ai", "tencent-tokenhub", "volcengine",
    "volcengine-coding-plan", "xiaomi", "zai", "zai-coding-plan", "zhipuai", "zhipuai-coding-plan",
]
NAMES = {
    "alibaba": "Alibaba Qwen", "alibaba-cn": "Alibaba Qwen (China)", "alibaba-token-plan-cn": "Alibaba Qwen Token Plan (China)",
    "google": "Google Gemini", "moonshotai": "Moonshot Kimi", "moonshotai-cn": "Moonshot Kimi (China)", "xai": "xAI Grok",
    "zai": "Z.AI GLM", "zai-coding-plan": "Z.AI GLM Coding Plan", "zhipuai": "Zhipu GLM (China)",
    "zhipuai-coding-plan": "Zhipu GLM Coding Plan (China)",
}


def load(path):
    return tomllib.loads(path.read_text())


def model(path, name):
    """A service's model, filled in from the general entry it points at."""
    own = load(path)
    base = load(HOME / "models" / f"{own['base_model']}.toml") if "base_model" in own else {}
    both = base | own
    abilities = base.get("capabilities", {}) | own.get("capabilities", {})
    kinds = both.get("modalities", {})
    usable = (
        "text" in kinds.get("input", ["text"]) and kinds.get("output", ["text"]) == ["text"]
        and abilities.get("tools", {}).get("supported") and both.get("status") != "deprecated"
    )
    return (both.get("release_date", ""), name) if usable else None


services = []
for service in SERVICES:
    folder = HOME / "providers" / service
    about = load(folder / "provider.toml")
    models = [model(path, str(path.relative_to(folder / "models"))[:-5]) for path in (folder / "models").rglob("*.toml")]
    newest = sorted((item for item in models if item), reverse=True)[:MOST]
    address = ADDRESSES.get(service) or about["api"]
    services.append({"name": NAMES.get(service, about["name"]), "address": address.rstrip("/"), "models": [name for _, name in newest]})
# Mika offers this one, and models.dev doesn't list it.
services.append({"name": "Baidu Qianfan (China)", "address": "https://qianfan.baidubce.com/v2", "models": []})
services.sort(key=lambda service: service["name"].lower())

commit = subprocess.check_output(["git", "-C", HOME, "log", "-1", "--format=%h, %cs"], text=True).strip()
out = Path(__file__).parents[2] / "web/src/models.json"
out.write_text(
    json.dumps(
        {"from": f"https://github.com/sst/models.dev ({commit})", "licence": (HOME / "LICENSE").read_text().strip(), "services": services},
        ensure_ascii=False, indent=1,
    ) + "\n"
)
print(len(services), "services,", sum(len(service["models"]) for service in services), "models,", out.stat().st_size, "bytes")
