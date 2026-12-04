"""ペアリングなしで、ドロップインと組み込みコマンドを Executor 経由で直接実行する。通信は匿名のTLSハンドシェイクのみ。"""
import base64, json, logging, socket, sys, tempfile, os
from musegadget import commands, config, identity, muse_api, server_hosts, tls
from musegadget.executor import Account, Executor
from musegadget.service import Service
logging.basicConfig(level=logging.INFO, format="%(levelname)s %(name)s: %(message)s")
def show(k, v): print(f"{k}: {json.dumps(v, ensure_ascii=False)}", flush=True)
ex = Executor(Account.current(), commands.load(config.commands_dir()))
d = Service(identity=identity.load_or_create(), executor=ex).describe()
show("登録されるコマンド名", sorted(d.commands)); show("herdr.ping spec", d.commands.get("herdr.ping"))
show("herdr.ping", ex.run("herdr.ping", {"echo": "こんにちは"}))
show("herdr.ping(型違い)", ex.run("herdr.ping", {"echo": 1}))
show("system.run", ex.run("system.run", {"command": "uname -sm; command -v hc || echo hc-not-in-PATH"}))
show("system.run timeout", ex.run("system.run", {"command": "sleep 30", "timeout_ms": 1000}))
show("device.health", ex.run("device.health", {}))
with tempfile.TemporaryDirectory() as t:
    p = os.path.join(os.path.realpath(t), "a.txt")
    show("file.write", ex.run("file.write", {"path": p, "data_b64": base64.b64encode(b"hi").decode(), "final": True}))
    show("file.read", ex.run("file.read", {"path": p}))
from urllib.parse import urlsplit
for h in (urlsplit(muse_api.API_BASE if "//" in muse_api.API_BASE else "//" + muse_api.API_BASE).hostname, server_hosts.NOISE_HOST):
    host, _, port = h.partition(":")
    try:
        with socket.create_connection((host, int(port or 443)), 10) as s, tls.client_context().wrap_socket(s, server_hostname=host) as w:
            print(f"TLS {h}: OK {w.version()}")
    except Exception as e: print(f"TLS {h}: {type(e).__name__}: {e}")
