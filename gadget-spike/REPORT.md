# Muse Gadget SDK を macOS で動かす検証 — Phase 1 報告（2026-12-04）

## 結論

**`musegadget run` は、SDK を改変せずに macOS で起動し、未ペアリングの待機状態まで進む。** ドロップインコマンドも読み込まれ、実行できる。
ただし既定のままでは起動しない。次の 2 つを環境変数で回避する必要がある。

1. **ルートCA**: macOS の `/etc/ssl/cert.pem` に、SDK が侵害済みとして拒否するルートが残っており、終了コード 78 で止まる。→ `SSL_CERT_FILE`
2. **ソケット**: 既定の `/run/musegadget/` を macOS では作れない。→ `MUSEGADGET_SOCKET`（事前調査には無かった項目）

`musegadget pair` は `dbus` が無く動かない。**ここがペアリングゲートなので停止した。** SDKトークンと認証情報は要求も保存もしていない。
Muse との実際の接続、Muse からのコマンド呼び出し、`send-user-msg` の配達は**未検証**。

| # | 項目 | 判定 |
|---|---|---|
| 1 | クローン | ✅ |
| 2 | テスト一式 | ⚠️ 1603 成功 / 4 失敗 / 36 スキップ。失敗は音声通話の再生期限だけ |
| 3a | パッケージの直接インストール | ✅ |
| 3b | `musegadget run`（未ペアリング） | ⚠️ 既定では exit 78。環境変数 2 つで待機状態まで到達 |
| 3c | `musegadget doctor` | ❌ Linux 以外を一律に拒否する。診断には使えない |
| 3d | `musegadget info` | ✅ |
| 3e | `musegadget pair` | ❌ `dbus` が必要（想定どおり） |
| 4 | ドロップインコマンド | ✅ 読み込み・登録内容への反映・実行まで。Muse 経由の呼び出しは未検証 |
| — | `device.health` | ⚠️ 落ちないが、uptime・メモリ・温度・機種が欠ける |

## 環境

macOS 26.6.2 (25G83) / arm64、Python 3.13.15、cryptography 51.0.1、websockets 17.4、pytest 9.2.0。
`uv` コマンドは未導入のため `venv` + `pip` を使った。sudo は使わず、`install.sh` も直接は実行していない（SDK のテスト `test_install_sh.py` が内部で呼ぶ分は除く）。以下のコマンドは `gadget-spike/` で実行する。
全ログは `logs/`（Git 管理外）。ホスト名と node id は伏せた。

## 1. クローン

```
$ git clone https://github.com/facebookincubator/muse-gadget-sdk
$ git log -1 --format='%H %cd %s'
7e79a38c6d8a0444b112fddb7847396bccc06e96 Thu Dec 3 20:07:15 2026 -0800 Guard WG1200 flashing, backup paths, and Linux install checks (#594)
```

検証後も `git status --short` は空で、SDK のファイルは変更していない。

## 2. テスト一式

```
$ cd muse-gadget-sdk/linux
$ PYTHONPATH=src ../../venv/bin/python -m pytest -q -p no:cacheprovider -rfEsx --durations=5
FAILED tests/test_voice_events.py::test_call_keeps_five_seconds_of_held_pcm_with_transcripts[said-audio_only]
FAILED tests/test_voice_events.py::test_call_keeps_five_seconds_of_held_pcm_with_transcripts[said-observed]
FAILED tests/test_voice_events.py::test_call_keeps_five_seconds_of_held_pcm_with_transcripts[transcript-audio_only]
FAILED tests/test_voice_events.py::test_call_keeps_five_seconds_of_held_pcm_with_transcripts[transcript-observed]
4 failed, 1603 passed, 36 skipped in 170.38s (0:02:50)
```

**失敗 4 件の原因は再生期限の超過。** 5 秒分の音声を実時間で再生し、5 秒 + `SETTLE_SECONDS`（0.2 秒）で打ち切る
（`voice_call.py:748`）。期限に間に合わず、末尾の音声が欠ける。

- 該当テストだけを 3 回再実行しても毎回 4 件とも失敗した（`Right contains 5760 more items` など、欠ける量は変わる）。
- `SETTLE_SECONDS` だけを 1.5 秒に延ばすと 4 件とも成功した:
  ```
  $ PYTHONPATH=src:../../probes ../../venv/bin/python -m pytest -q -p no:cacheprovider -p relax_settle tests/test_voice_events.py -k five_seconds
  4 passed, 94 deselected in 26.87s
  ```
- 40ms の sleep は平均 3.7ms 遅れた。125 回で約 460ms になり、猶予の 200ms を超える。
- 検証中の load average は 70〜105 だった。負荷のせいか、macOS のタイマーの性質かは**切り分けていない**。
- 音声通話は Herdr の用途では使わない。

スキップ 36 件の内訳: Linux・名前空間・root・child-subreaper が必要なもの 33 件、`pylibsrtp` 未導入 3 件。
最古の対応バージョン（Python 3.9 / cryptography 3.3.2、x86_64）の組は実行していない。

## 3. 直接インストールと CLI

```
$ python3.13 -m venv venv
$ venv/bin/pip install "./run/linux-build[test]"     # muse-gadget-sdk/linux のコピー。クローンにビルド生成物を残さないため
Successfully installed cffi-2.1.1 cryptography-51.0.1 ... musegadget-0.1.0 ... websockets-17.4
```

### 既定の状態（`MUSEGADGET_STATE_DIR` と `MUSEGADGET_COMMANDS_DIR` だけ指定）

`probes/run_for.py` は、指定秒数後に SIGTERM を送って終了コードを表示するだけのもの（macOS に `timeout` がないため）。

```
$ export MUSEGADGET_STATE_DIR=$PWD/state MUSEGADGET_COMMANDS_DIR=$PWD/commands.d
$ musegadget doctor
Muse Gadget doctor (version 0.1.0)
[FAIL] Platform: Doctor requires Linux.
  Run sudo musegadget doctor on the Linux gadget itself.
exit=1

$ musegadget info
version:   0.1.0
node id:   homelink-xxxxxx (when paired)
BLE name:  MuseGadgetXXXXXX
SDK token: none
paired:    no
exit=0

$ musegadget run
musegadget won't connect: the system trust store still trusts Comodo AAA Services root, emSign ECC Root CA - G3; update your ca-certificates package, then restart musegadget.
exit=78
```

### 障害 1: ルートCA

`/etc/ssl/cert.pem` は OS の一部で、エラーが勧める `ca-certificates` の更新は macOS ではできない。
SDK の検査は `SSL_CERT_FILE` に従う（`tls.py` の `check_trust_store`）。そこで、システムのバンドルから SDK の拒否リストにある
4 つを**除いた**コピーを使った。検査は有効なままで、信頼範囲は狭くなるだけ。

```
$ venv/bin/python probes/make_ca_bundle.py /etc/ssl/cert.pem run/ca.pem
removed: Comodo AAA Services root
removed: emSign ECC Root CA - C3
removed: emSign Root CA - C1
removed: emSign ECC Root CA - G3
128 -> 124 certificates
```

このバンドルで、接続先 2 つとの TLS ハンドシェイクは成功した（認証情報なし）。

```
$ venv/bin/python probes/exercise.py     # 抜粋
TLS api.muse.ai: OK TLSv1.3
TLS hatch.metaaivm.com: OK TLSv1.3
```

注意: コピーは OS の更新に追従しない。常用するなら作り直しが必要。

### 障害 2: ソケット

```
$ SSL_CERT_FILE=$PWD/run/ca.pem musegadget run
  File ".../musegadget/service.py", line 319, in serve_local
    path.parent.mkdir(mode=0o755, parents=True, exist_ok=True)
OSError: [Errno 30] Read-only file system: '/run'
exit=1
```

### 両方を回避した結果: ペアリング待ちで停止

```
$ export SSL_CERT_FILE=$PWD/run/ca.pem MUSEGADGET_SOCKET=$PWD/run/musegadget.sock
$ musegadget -v run
INFO musegadget: musegadget 0.1.0: commands run as to-hutohu
INFO musegadget.commands: commands from .../gadget-spike/commands.d: herdr.ping
WARNING musegadget.error_report: the previous run ended in unhandled_exception (1 in a row)
DEBUG asyncio: Using selector: KqueueSelector
INFO musegadget.service: accepting messages on .../gadget-spike/run/musegadget.sock
INFO musegadget.service: not paired; run `musegadget pair` to set up
(running after 12s -> SIGTERM) exit=0

$ musegadget send-user-msg hello     # 上のサービスが動いている間に実行
Not delivered: not connected to the Muse
exit=1

$ musegadget pair
  File ".../musegadget/pair.py", line 111, in pair
    from musegadget.ble_server import BleServer
  File ".../musegadget/ble_server.py", line 31, in <module>
    import dbus
ModuleNotFoundError: No module named 'dbus'
exit=1
```

- 未ペアリングでは終了せず、30 秒ごとに `pairing.json` を見直す（`service.py` の `UNPAIRED_POLL_S`）。
- `send-user-msg` はローカルソケット経由でサービスに届き、Muse に未接続という返事が返った。ソケットの往復は macOS で動く。
- WARNING は、直前にソケットで失敗した試行の記録。放置すると初回接続時に Muse へ送られるので、`state/error_report.json` を削除した。

## 4. ドロップインコマンド

`commands.d/herdr.ping.json` が `bin/herdr-ping` を呼ぶ。上の `musegadget run` のログに `commands from ...: herdr.ping` が出ており、
macOS でも読み込まれる。さらに、SDK の `Executor` を直接呼んで実行した（Muse は経由しない）。

```
$ venv/bin/python probes/exercise.py     # 抜粋
登録されるコマンド名: ["device.health", "file.read", "file.write", "herdr.ping", "system.run"]
herdr.ping: {"ok": true, "payload": {"pong": true, "echo": "こんにちは", "system": "Darwin", "path": "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"}}
herdr.ping(型違い): {"ok": false, "error": "echo must be a string"}
system.run: {"ok": true, "payload": {"stdout": "Darwin arm64\nhc-not-in-PATH\n", "stderr": "", "exit_code": 0, ...}}
system.run timeout: {"ok": true, "payload": {"stdout": "", "stderr": "", "exit_code": -9, "timed_out": true, ..., "duration_ms": 1028}}
device.health: {"ok": true, "payload": {"version": "0.1.0", "hostname": "(伏せた)", "load": [71.18, 90.22, 80.57], "disk_gb": {"total": 494.4, "free": 2.2}}}
```

`file.write` / `file.read` も成功した。Herdr コマンドを作るときの注意:

- 子プロセスの `PATH` は固定で、`~/.local/bin` と `/opt/homebrew/bin` を含まない。`hc` は絶対パスで呼ぶ。
- 環境変数も `HOME` / `USER` / `LOGNAME` / `PATH` / `LANG` だけになる。
- コマンドの追加・変更は、サービスの再起動後に反映される（起動時に 1 回だけ読む）。
- 上限は 10 分なので、`herdr.start` は開始だけしてすぐ返し、完了は `send-user-msg` で知らせる形がよい。

## ペアリング前に判断が必要なこと: Muse に渡る権限

ペアリングすると、`herdr.*` だけでなく **`system.run`（任意のシェルコマンド）と `file.read` / `file.write` も必ず登録される。**
`executor.py` の `specs()` は組み込みコマンドを常に残し、無効にする設定は見つからなかった。
この起動方法では**自分のアカウントの権限**で動くため、Muse から SSH 鍵や Gateway の設定も読める。
`herdr.*` だけにしたいなら、`Service` を継承して `describe()` と `run_command()` を絞る小さな起動スクリプトを、ペアリング前に用意する。
AGENTS.md は両方を上書き可能と説明している（この方法は未検証）。

## 残りの手順（ユーザーの操作が必要）

1. **権限を決める**: 上の `system.run` 等を許すか、`herdr.*` だけに絞るか。
2. **SDKトークンを取得する**: gadgets.muse.ai で発行する（`mgst_` で始まる）。**チャットやリポジトリには貼らない。**
   トークンはペアリング時に端末と結び付くので、ペアリングより先に用意する。
3. **ペアリング方法を選ぶ**（どちらも未検証）:
   - **(a) Linux 機でペアリングして移す**: Bluetooth 付きの Linux 機が必要。
     1. Linux 機で `muse-gadget-sdk/linux` に入り、`bash install.sh --from . --sdk-token <トークン>` を実行する。
     2. スマホの Muse アプリで **Settings > Devices > Developer mode** をオンにする。
     3. **Settings > Devices > Add Device（＋）** で、インストーラーが表示した `MuseGadgetXXXXXX` を選ぶ。受付は 10 分間。
        コミュニティ端末の警告を確認して進み、Wi-Fi は表示されたものを選ぶ（パスワード不要）。
     4. Linux 側のサービスを止めて無効にする。トークンは更新のたびに入れ替わるため、2 台で同時に使うと片方が失効するおそれがある。
     5. `/var/lib/musegadget/` の `identity.json`・`pairing.json`・`sdk_token` を、3 つ揃えて Mac の `gadget-spike/state/` に置く
        （ファイルは 600、今ある `identity.json` は上書き）。
   - **(b) 非公式の `wong2/muse-client` の `pairMacOS`**: Linux 機は不要だが Xcode CLT が必要。
     第三者のコードに認証情報を渡すことになるので、先にソースを確認する。
4. **Mac で起動する**（`gadget-spike/` で）:
   ```bash
   export MUSEGADGET_STATE_DIR=$PWD/state MUSEGADGET_COMMANDS_DIR=$PWD/commands.d
   export MUSEGADGET_SOCKET=$PWD/run/musegadget.sock SSL_CERT_FILE=$PWD/run/ca.pem
   venv/bin/musegadget run
   ```
5. **Phase 2 で確かめる**: Muse への接続と登録、Muse からの `herdr.ping`、`send-user-msg` の配達、スリープ復帰後の再接続。

## 検証中に起きたこと

最初のインストールは、Mac のディスクが満杯（`No space left on device`）で失敗した。この検証で作った `venv` とビルド用コピーだけを消してやり直した。
その後の空きは約 2GB で、まだ少ない。
