"""herdr.* のドロップインコマンドだけを Muse に公開する、macOS 用の musegadget ランチャー。

    venv/bin/python herdr_gadget.py run                      # Muse に接続して待ち受ける
    venv/bin/python herdr_gadget.py info                     # ペアリング状態
    venv/bin/python herdr_gadget.py send-user-msg "..."      # 稼働中の run 経由で Muse に送る

公式の ``musegadget run`` は system.run / file.* を必ず登録するので、このMacでは使わない。
"""

from __future__ import annotations

import asyncio
import dataclasses
import fcntl
import logging
import os
import re
import signal
import ssl
import sys
from pathlib import Path

from musegadget import __version__, cli, commands, config, error_report, identity, tls
from musegadget.executor import Account, Executor, error
from musegadget.link_client import DeviceDescription, printable
from musegadget.service import Service

log = logging.getLogger("herdr_gadget")

ROOT = Path(__file__).resolve().parent
SYSTEM_CA = Path("/etc/ssl/cert.pem")
ALLOWED_PREFIX = "herdr."
# SDK の CLI に渡してよいもの。run と pair は渡さない。
PASSTHROUGH = ("info", "send-user-msg")


class RestrictedService(Service):
    """herdr.* のドロップインだけを登録し、それ以外の呼び出しは実行せずエラーを返す。"""

    def __post_init__(self) -> None:
        # guide があると device.guide にはセッションが run_command を通さず答えるので、外す。
        self.guide = None
        super().__post_init__()

    def _allowed(self, name: str) -> bool:
        return name.startswith(ALLOWED_PREFIX) and name in self.executor.drop_ins

    def describe(self) -> DeviceDescription:
        device = super().describe()
        return dataclasses.replace(
            device, commands={n: spec for n, spec in device.commands.items() if self._allowed(n)})

    def run_command(self, name: str, params: dict, timeout_ms: int | None = None) -> dict:
        if not self._allowed(name):
            log.warning("blocked %s", printable(name))
            return error(f"blocked: only {ALLOWED_PREFIX}* commands are allowed on this device")
        return super().run_command(name, params, timeout_ms)


def write_ca_bundle(source: Path, target: Path) -> None:
    """``source`` から SDK が拒否するルートCAだけを除いて ``target`` に書く。追加はしない。"""
    pems = re.findall(r"-----BEGIN CERTIFICATE-----.*?-----END CERTIFICATE-----",
                      source.read_text(encoding="utf-8"), re.S)
    kept = [pem for pem in pems if tls.distrusted_name(ssl.PEM_cert_to_DER_cert(pem)) is None]
    if not kept:
        raise ValueError(f"no usable certificates in {source}")
    temporary = target.with_suffix(".tmp")
    temporary.write_text("\n".join(kept) + "\n", encoding="utf-8")
    os.replace(temporary, target)


def environment(root: Path = ROOT) -> dict[str, str]:
    """ランチャーとウォッチャーが共有する環境変数。SDK はコマンドの子プロセスに環境変数を渡さない。"""
    return {
        "SSL_CERT_FILE": str(root / "run/ca.pem"),
        config.STATE_DIR_ENV: str(root / "state"),
        config.COMMANDS_DIR_ENV: str(root / "commands.d"),
        config.SOCKET_ENV: str(root / "run/musegadget.sock"),
    }


def prepare(root: Path = ROOT) -> None:
    """SDK が使う場所とルートCAを ``root`` の中に固定する。起動のたびに CA を作り直し、OS の更新に追従する。"""
    run, state = root / "run", root / "state"
    for directory in (run, state):
        directory.mkdir(mode=0o700, parents=True, exist_ok=True)
        directory.chmod(0o700)
    write_ca_bundle(SYSTEM_CA, run / "ca.pem")
    # 呼び出し元の環境で別の場所・別のサーバーに向かないよう、継承せず上書きする。
    for name in ("SSL_CERT_DIR", "SSL_CERT_URI", config.CUSTOM_SERVER_HOSTS_ENV, config.GADGET_NODE_ID_ENV):
        os.environ.pop(name, None)
    os.environ.update(environment(root))


def build_service() -> RestrictedService:
    drop_ins = []
    for command in commands.load(config.commands_dir()):
        if command.name.startswith(ALLOWED_PREFIX):
            drop_ins.append(command)
        else:
            log.warning("ignoring %s: only %s* commands are allowed", command.name, ALLOWED_PREFIX)
    try:
        sdk_token = config.sdk_token()
    except ValueError as exc:
        log.warning("running without an SDK token: %s", exc)
        sdk_token = None
    return RestrictedService(identity=identity.load_or_create(),
                             executor=Executor(Account.current(), drop_ins), sdk_token=sdk_token)


async def _serve(service: RestrictedService) -> None:
    loop = asyncio.get_running_loop()
    for signum in (signal.SIGTERM, signal.SIGINT):
        loop.add_signal_handler(signum, service.stop)
    server = await service.serve_local(config.socket_path())
    try:
        await service.run()
    finally:
        server.close()


def run() -> int:
    if os.geteuid() == 0:
        print("Don't run this as root.", file=sys.stderr)
        return 1
    # 2つ動くと、トークンの更新とソケットを奪い合う。
    with open(config.state_dir() / "run.lock", "w") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            print("Already running.", file=sys.stderr)
            return 1
        tls.client_context()
        service = build_service()
        log.info("musegadget %s (restricted): serving %s", __version__,
                 ", ".join(sorted(service.describe().commands)) or "no commands")
        with error_report.watch_run(__version__):
            asyncio.run(_serve(service))
    return 0


def main(argv: list[str]) -> int:
    if argv != ["run"] and (not argv or argv[0] not in PASSTHROUGH):
        print(__doc__, file=sys.stderr)
        return 2
    prepare()
    if argv[0] in PASSTHROUGH:
        return cli.main(argv)
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    try:
        return run()
    except tls.TrustStoreError as exc:
        print(exc, file=sys.stderr)
        return cli.EXIT_TRUST_STORE


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
