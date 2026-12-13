"""Run the live contract tests against a disposable gateway and Open Design.

From the checkout root:

    uv run python gateway/scripts/e2e.py --base-url http://127.0.0.1:18810 \
        --data-dir /fast/scratch/opdapk/e2e/gw-e2e/gw --od-url http://127.0.0.1:17600

Add ``--paid`` for real AMR generation (money) and ``--od-media`` for an OD
media submission. The harness creates projects, jobs and assets in the gateway
it is pointed at: never aim it at a production library, and never execute an
upload (every upload test stays a dry run).
"""

from __future__ import annotations

import os
import sys
from pathlib import Path


def main(argv: list[str]) -> int:
    gateway = Path(__file__).resolve().parents[1]
    if not os.environ.get("VIRTUAL_ENV"):
        # Running from the Android checkout does not select gateway/pyproject.toml.
        os.execvp("uv", ["uv", "run", "--project", str(gateway), "python", *sys.argv])
    import pytest

    sys.path.insert(0, str(gateway))
    args = [str(gateway / "e2e"), "-v", "-ra", "--tb=short", *argv]
    return int(pytest.main(args))


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
