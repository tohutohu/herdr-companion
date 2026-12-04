"""muse-client の pairMacOS が書いた認証情報を、公式SDKと制限ランチャーがそのまま使えること。

Bluetooth・スマホ・Muse API は代役。ネットワークは pairMacOS の到達確認(api.muse.ai:443 へのTCP接続)だけ。
"""
import asyncio
import os
import shlex
import shutil
import stat
import subprocess
import sys
import tempfile
from pathlib import Path

import pytest

import herdr_gadget
from musegadget import config, identity, muse_api
from musegadget.identity import Identity
from musegadget.link_client import Outcome

ROOT = Path(__file__).resolve().parents[1]
TOKEN = "mgst_" + "A" * 43  # 形式だけ正しい合成値


@pytest.fixture
def paired():
    root = Path(tempfile.mkdtemp(prefix="herdr-gadget-test-"))
    try:
        shutil.copytree(ROOT / "commands.d", root / "commands.d")
        herdr_gadget.prepare(root)
        before = identity.load_or_create()  # Phase 1 と同じく、先に公式SDKの identity がある
        helper = root / "helper"
        helper.write_text(f"#!/bin/sh\nexec {shlex.quote(sys.executable)} {shlex.quote(str(ROOT / 'tests/fake_phone.py'))}\n")
        result = subprocess.run(
            [str(ROOT / "muse-client/node_modules/.bin/tsx"), str(ROOT / "tests/pair_with_fakes.mts"),
             str(root / "state"), str(helper)],
            env={**os.environ, "HOME": str(root), "FAKE_SDK_TOKEN": TOKEN},
            capture_output=True, text=True, timeout=60)
        assert result.returncode == 0, result.stdout + result.stderr
        yield root, before
    finally:
        shutil.rmtree(root)


def test_pairMacOSの認証情報を公式SDKがそのまま読める(paired):
    root, before = paired
    saved = config.load_json(config.PAIRING_FILE)
    assert config.pairing_problem(saved) is None
    assert (saved["access_token"], saved["refresh_token"]) == ("synthetic-access", "synthetic-refresh")
    assert saved["token_type"] == "device"
    assert config.sdk_token() == TOKEN
    assert saved["sdk_token_hint"] == config.sdk_token_hint(TOKEN)
    for name in ("pairing.json", "identity.json", "sdk_token"):
        assert stat.S_IMODE((root / "state" / name).stat().st_mode) == 0o600, name
    # 既存の identity を引き継ぎ、node_id が無くてもトークンの発行先(homelink-)に決まる。
    after = identity.load_or_create()
    assert after.mac == before.mac and "node_id" not in saved
    assert after.node_id == Identity(before.mac).legacy_node_id


def test_公式SDKの保存形式との差は任意項目だけ(paired, monkeypatch):
    from musegadget import pair
    from musegadget.ble_setup import Credentials
    ours = config.load_json(config.PAIRING_FILE)
    monkeypatch.setattr(muse_api, "fetch_vms_with_status", lambda *args: ([{"vm_id": "vm"}], 200))
    fields = {f: "x" for f in Credentials.__dataclass_fields__}
    fields.update(api_url="https://hatch-api.meta.ai", api_url_v2="https://api.muse.ai", noise_host="hatch.metaaivm.com")
    pair._verify_and_save(Credentials(**fields), lambda save: save(), TOKEN, "homelink-abcdef")
    official = config.load_json(config.PAIRING_FILE)
    assert set(official) - set(ours) == {"username", "api_url", "node_id"}
    assert set(ours) - set(official) == set()
    assert all(type(ours[key]) is type(official[key]) for key in ours)


def test_制限ランチャーが認証情報で接続しトークンも更新できる(paired, monkeypatch):
    service = herdr_gadget.build_service()
    stale = {**config.load_json(config.PAIRING_FILE), "access_token_saved_at": 0}
    config.save_json(config.PAIRING_FILE, stale)
    refreshed, sessions = [], []

    def refresh(token, node_id, api, sdk_token):
        refreshed.append((token, node_id, api, sdk_token))
        return {"access_token": "rotated-access", "refresh_token": "rotated-refresh"}, 200

    def fetch(token, api):
        assert token == "rotated-access"
        return [{"vm_id": "vm", "vm_name": "", "vm_auth_token": "synthetic", "is_default": True}], 200

    async def serve(session, vm, stop):
        sessions.append(session)
        service.stop()
        return Outcome.STOPPED

    monkeypatch.setattr(muse_api, "refresh_device_token", refresh)
    monkeypatch.setattr(muse_api, "fetch_vms_with_status", fetch)
    monkeypatch.setattr(service, "serve", serve)
    asyncio.run(asyncio.wait_for(service.run(), 10))
    assert refreshed == [("synthetic-refresh", service.identity.node_id, "https://api.muse.ai", TOKEN)]
    assert len(sessions) == 1
    assert config.load_json(config.PAIRING_FILE)["refresh_token"] == "rotated-refresh"
    assert list(service.describe().commands) == ["herdr.ping"]
