"""制限ランチャーの検証。偽の Muse から、SDK の本物の Noise セッション経由でコマンドを呼ぶ。"""
import asyncio
import base64
import json
import os
import stat
import sys

import pytest
from test_link_client import FakeVm, Pipe

import herdr_gadget
from musegadget import tls
from musegadget.executor import Executor, Account
from musegadget.link_client import LinkSession
from musegadget.service import Service
from musegadget import commands, config, identity


@pytest.fixture
def root(tmp_path):
    """herdr.ping と、許可されない名前のドロップインを置いた作業ディレクトリ。"""
    directory = tmp_path / "commands.d"
    directory.mkdir()
    script = tmp_path / "ping.py"
    script.write_text("import json,sys; print(json.dumps({'pong': json.load(sys.stdin).get('echo')}))")
    (directory / "herdr.ping.json").write_text(json.dumps({
        "description": "ping", "exec": [sys.executable, str(script)],
        "optional": {"echo": {"type": "string", "description": "text"}}}))
    (directory / "other.touch.json").write_text(json.dumps({
        "description": "touch", "exec": ["/usr/bin/touch", str(tmp_path / "marker")]}))
    herdr_gadget.prepare(tmp_path)
    return tmp_path


def invoke_over_session(service, calls):
    """service を偽の Muse につなぎ、(登録内容, 各呼び出しの結果) を返す。"""
    async def scenario():
        to_device, to_vm = asyncio.Queue(), asyncio.Queue()

        async def connect(url, headers):
            return Pipe(to_device, to_vm)

        session = LinkSession(noise_host="vm.example", vm_id="vm", vm_auth_token="synthetic",
                              device=service.describe(), run_command=service.run_command, connect=connect)
        vm, stop = FakeVm(Pipe(to_vm, to_device)), asyncio.Event()
        task = asyncio.create_task(session.run(stop))
        try:
            await vm.handshake()
            await vm.accept_control_stream()
            register = await vm.next_message()
            await vm.send_message({"type": "res", "id": register["id"], "ok": True})
            results = []
            for number, (name, params) in enumerate(calls):
                await vm.send_message({"method": "link.invoke", "id": f"i{number}",
                                       "command": name, "params": params})
                results.append(await vm.next_message())
            return register["params"], results
        finally:
            stop.set()
            await asyncio.wait_for(task, 5)

    return asyncio.run(asyncio.wait_for(scenario(), 30))


def forbidden_calls(root):
    marker = str(root / "marker")
    return [
        ("system.run", {"command": f"touch {marker}"}),
        ("file.write", {"path": marker, "data_b64": base64.b64encode(b"x").decode(), "final": True}),
        ("file.read", {"path": str(root / "secret")}),
        ("device.health", {}),
        ("device.guide", {}),
        ("other.touch", {}),
        ("herdr.unknown", {}),
        ("herdr.ping ", {}),
        ("HERDR.PING", {}),
        ("", {}),
    ]


def test_許可したherdr_pingはMuseからの呼び出しで実行される(root):
    _, [result] = invoke_over_session(herdr_gadget.build_service(), [("herdr.ping", {"echo": "こんにちは"})])
    assert result["ok"] is True
    assert result["payload"] == {"pong": "こんにちは"}


def test_Museにはherdrのコマンドだけが登録される(root):
    registered, _ = invoke_over_session(herdr_gadget.build_service(), [])
    assert list(registered["commands_v2"]) == ["herdr.ping"]


def test_禁止コマンドはエラーを返し実行されない(root, monkeypatch):
    (root / "secret").write_text("TOP-SECRET")
    reached = []
    monkeypatch.setattr(Executor, "run", lambda self, name, *rest: reached.append(name))
    calls = forbidden_calls(root)
    _, results = invoke_over_session(herdr_gadget.build_service(), calls)
    assert len(results) == len(calls)
    for (name, _), result in zip(calls, results):
        assert result["ok"] is False and result["error"].startswith("blocked:"), name
        assert "payload" not in result
    assert reached == []
    assert not (root / "marker").exists()


def test_対照_制限しないServiceでは同じsystem_runが実行される(root):
    """上の検証が、そもそも実行できない呼び出しを見ているだけではないことを確かめる。"""
    service = Service(identity=identity.load_or_create(),
                      executor=Executor(Account.current(), commands.load(config.commands_dir())))
    registered, [result] = invoke_over_session(service, forbidden_calls(root)[:1])
    assert "system.run" in registered["commands_v2"]
    assert result["ok"] is True
    assert (root / "marker").exists()


def test_継承した環境変数では保存先やサーバーを変えられない(root, monkeypatch):
    monkeypatch.setenv("MUSEGADGET_COMMANDS_DIR", "/somewhere/else")
    monkeypatch.setenv("MUSEGADGET_STATE_DIR", "/somewhere/else")
    monkeypatch.setenv("MUSEGADGET_CUSTOM_SERVER_HOSTS", "1")
    monkeypatch.setenv("SSL_CERT_DIR", "/somewhere/else")
    herdr_gadget.prepare(root)
    assert config.commands_dir() == root / "commands.d"
    assert config.state_dir() == root / "state"
    assert config.socket_path() == root / "run/musegadget.sock"
    assert not config.custom_server_hosts()
    assert "SSL_CERT_DIR" not in os.environ
    assert stat.S_IMODE((root / "state").stat().st_mode) == 0o700


def test_CAバンドルはSDKの検査を通り元のストアの部分集合になる(root):
    import ssl
    def certs(path):
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        context.load_verify_locations(cafile=path)
        return set(context.get_ca_certs(binary_form=True))
    kept, system = certs(root / "run/ca.pem"), certs(herdr_gadget.SYSTEM_CA)
    assert kept < system
    assert all(tls.distrusted_name(der) for der in system - kept)
    assert tls.trust_store_problem() is None and tls.trust_store_warning() is None


@pytest.mark.parametrize("argv", [[], ["pair"], ["-v", "run"], ["run", "--run-as", "root"]])
def test_制限のない公式CLIのrunやpairには渡さない(argv, monkeypatch):
    monkeypatch.setattr(herdr_gadget.cli, "main", lambda argv: pytest.fail("公式CLIが呼ばれた"))
    assert herdr_gadget.main(argv) == 2
