import os
import sys
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[1]
sys.path[:0] = [str(ROOT), str(ROOT / "muse-gadget-sdk/linux/tests")]  # SDK の FakeVm を使う


@pytest.fixture(autouse=True)
def isolated_env():
    """prepare() が書き換える環境変数を元に戻し、実際のトークンを持ち込まない。"""
    saved = dict(os.environ)
    os.environ.pop("MUSEGADGET_SDK_TOKEN", None)
    yield
    os.environ.clear()
    os.environ.update(saved)
