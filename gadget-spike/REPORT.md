# Muse Gadget SDK を macOS で動かす検証報告（2026-12-04）

**ペアリングは完了し、ランチャーは zmx で常駐している。操作は「7. ランチャーの起動・停止・再起動」。** Phase 1 の結果に続けて、Phase 2（制限ランチャーと muse-client の準備）と Phase 3（セッション操作・通知・常駐）を載せている。

## Phase 1 の結論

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
AGENTS.md は両方を上書き可能と説明している。→ Phase 2 で作成し、検証した。

## 検証中に起きたこと

最初のインストールは、Mac のディスクが満杯（`No space left on device`）で失敗した。この検証で作った `venv` とビルド用コピーだけを消してやり直した。
Phase 1 の終了時の空きは約 2GB、Phase 2 の開始時は 37GB だった。

---

# Phase 2: 制限ランチャーと muse-client の準備

## Phase 2 の結論

| 項目 | 判定 |
|---|---|
| 制限ランチャー `herdr_gadget.py` | ✅ `herdr.ping` は実行され、`system.run` などの禁止コマンドは実行されずエラーになる |
| muse-client の認証情報と公式 SDK の互換性 | ✅ `pairMacOS` が書いたファイルを、公式 SDK と制限ランチャーが変換なしで使えた |
| macOS ペアリングヘルパーのビルド | ✅ Xcode と Command Line Tools は導入済み。ビルド・署名・起動に成功 |
| 実際のペアリング、Muse への接続 | ⏸ 未実施。SDKトークンとスマホの操作が必要 |

Bluetooth の電波を出すこと、スマホとの通信、本物の Muse API への認証は**一度も行っていない**。上の ✅ は、それらを代役にした結果。

## 5. 制限ランチャー

`herdr_gadget.py` は、公式の `examples/command_guard` と同じく `Service` を継承する。SDK は改変していない。

- **実行の制限**: `run_command()` は、`commands.d` から読み込んだ `herdr.*` だけを通す。それ以外は `Executor` に渡さずエラーを返す。
- **登録の制限**: `describe()` も絞り、Muse には `herdr.*` しか見えない。公式の例は実行だけを止め、登録はそのまま残す。
- **`device.guide`**: SDK は `run_command()` を通さずに答えるので、ガイドを外してこの経路も塞いだ。
- **環境変数**: `SSL_CERT_FILE`・`MUSEGADGET_SOCKET`・`MUSEGADGET_STATE_DIR`・`MUSEGADGET_COMMANDS_DIR` を、継承せず `gadget-spike/` 内に固定する。
  CA バンドルは起動のたびに作り直すので、OS の更新にも追従する。
- **その他**: 二重起動と root での起動を拒否する。公式 CLI に渡すのは `info` と `send-user-msg` だけ。

### 検証: テスト

SDK のテストに入っている偽の Muse（`FakeVm`）とランチャーを、SDK の本物の暗号化セッションでつなぎ、`link.invoke` を送った。

```
$ venv/bin/python -m pytest tests -v -p no:cacheprovider
tests/test_herdr_gadget.py::test_許可したherdr_pingはMuseからの呼び出しで実行される PASSED
tests/test_herdr_gadget.py::test_Museにはherdrのコマンドだけが登録される PASSED
tests/test_herdr_gadget.py::test_禁止コマンドはエラーを返し実行されない PASSED
tests/test_herdr_gadget.py::test_対照_制限しないServiceでは同じsystem_runが実行される PASSED
tests/test_herdr_gadget.py::test_継承した環境変数では保存先やサーバーを変えられない PASSED
tests/test_herdr_gadget.py::test_CAバンドルはSDKの検査を通り元のストアの部分集合になる PASSED
tests/test_herdr_gadget.py::test_制限のない公式CLIのrunやpairには渡さない[argv0〜argv3] PASSED（4 件）
tests/test_muse_client_compat.py::test_pairMacOSの認証情報を公式SDKがそのまま読める PASSED
tests/test_muse_client_compat.py::test_公式SDKの保存形式との差は任意項目だけ PASSED
tests/test_muse_client_compat.py::test_制限ランチャーが認証情報で接続しトークンも更新できる PASSED
============================== 13 passed in 3.34s ==============================
```

禁止コマンドのテストは、`system.run`・`file.write`・`file.read`・`device.health`・`device.guide`・`herdr.` 以外のドロップイン・
未登録の `herdr.unknown`・大文字や空白で似せた名前・空文字を送る。すべて `blocked:` エラーになり、`Executor` に一度も届かず、
ファイルも作られないことを確かめている。対照テストでは、制限のない `Service` に同じ `system.run` を送るとファイルが作られる。

### 検証: 実起動

環境変数を空にして起動した。

```
$ env -i HOME="$HOME" PATH=/usr/bin:/bin venv/bin/python probes/run_for.py 8 venv/bin/python herdr_gadget.py run
INFO musegadget.commands: commands from .../gadget-spike/commands.d: herdr.ping
INFO herdr_gadget: musegadget 0.1.0 (restricted): serving herdr.ping
INFO musegadget.service: accepting messages on .../gadget-spike/run/musegadget.sock
INFO musegadget.service: not paired; run `musegadget pair` to set up
(running after 8s -> SIGTERM) exit=0

$ venv/bin/python herdr_gadget.py run                  # 稼働中にもう1つ起動
Already running.
exit=1
$ venv/bin/python herdr_gadget.py send-user-msg hello  # 稼働中
Not delivered: not connected to the Muse
exit=1
```

ログの「run `musegadget pair`」は SDK の固定文言。この Mac では使わず、下の手順でペアリングする。

### このランチャーで防げないこと

- 制限するのは **Muse が呼べるコマンドの入口**だけ。許可したコマンドは、サンドボックスなしで自分のアカウントの権限で動く。
- 今後 `herdr.start` / `herdr.send` を足すと、Muse はコーディングエージェントに指示できる。**エージェントがシェルを使えるなら、
  間接的に任意の操作ができる。** 対象フォルダ・権限モード・承認方法は、各コマンドの側で絞る必要がある。
- `musegadget run` を直接起動すると制限は効かない。ペアリング後は必ず `herdr_gadget.py run` を使う。

## 6. muse-client

```
$ git clone --depth 1 https://github.com/wong2/muse-client
1043c1687234593d1308245c62afcfe23be37b91 Mon Nov 2 19:18:31 2026 +0800 chore: release muse-client 0.4.0
$ bun install --frozen-lockfile --ignore-scripts
$ bun run typecheck && MUSE_GADGET_SDK=… MUSE_TEST_PYTHON=… bun run test
ℹ tests 59   ℹ pass 59   ℹ fail 0   ℹ skipped 0
```

既定ではスキップされる、公式 Python SDK との相互運用テストも含めて成功した。これは通信の暗号化の検証で、認証情報ファイルは対象外。

### 認証情報の互換性

`tests/test_muse_client_compat.py` は本物の `pairMacOS` を最後まで動かす。差し替えたのは、Bluetooth ヘルパーと Muse API の応答だけ。
スマホ役（`tests/fake_phone.py`）は公式 SDK の鍵導出を使い、合成の認証情報を渡す。できたファイルを公式 SDK のコードで読んだ。

| ファイル | muse-client | 公式 SDK | 結果 |
|---|---|---|---|
| `identity.json` | `{"mac": …}` | `{"mac": …}` | 同じ。既にある `state/identity.json` も引き継ぐ |
| `sdk_token` | 1 行、600 | 同じ形式を読む | 同じ |
| `pairing.json` の `access_token`・`refresh_token`・`token_type`・`api_url_v2`・`noise_host`・`access_token_saved_at`・`sdk_token_hint` | あり | あり | 名前と型が同じ |
| `pairing.json` の `username`・`api_url` | なし | あり | 影響なし。公式 SDK は接続に使わない |
| `pairing.json` の `node_id` | なし | あり | 影響なし。無ければ公式 SDK は `homelink-` + MAC 末尾 6 桁とみなし、muse-client がペアリングで名乗る id と一致する |

制限ランチャーがこのファイルで接続処理まで進み、トークンの更新後に保存し直せることも確認した（API とセッションは代役）。

### コードを読んで気づいた点

- `src/`・`examples/`・`native/` に書かれた接続先は `api.muse.ai` だけ。ほかに SDKトークンの取得ページの案内がある。
- スマホが指定した API サーバーについて、muse-client は HTTPS かどうかしか確かめない。公式 SDK は許可リストで検査する。
  ペアリング中のトークン確認だけがこの差の影響を受け、ランチャー起動後は公式 SDK の検査が効く。
- このペアリング方式は、公式 SDK と同じく近くにいる攻撃者の割り込み（中間者攻撃）を防げない。**人混みを避け、自宅などで行う。**
- SDKトークンは `state/sdk_token` に平文（権限 600）で保存される。トークン更新のときに必要なので残しておく。

### ペアリングヘルパーのビルド

```
$ xcode-select -p
/Applications/Xcode.app/Contents/Developer
$ pkgutil --pkg-info com.apple.pkg.CLTools_Executables
version: 26.6.0.0.1781586589
$ swiftc --version
Apple Swift version 6.3.3 (swiftlang-6.3.3.1.3 clang-2100.1.1.101)

$ HOME=$PWD/run/home muse-client/node_modules/.bin/tsx probes/build_helper.mts
Compiling the macOS Bluetooth helper (requires Xcode Command Line Tools)…
…/Muse Pair.app/Contents/MacOS/MusePair: Mach-O 64-bit executable arm64
Identifier=local.musets.pairing   Signature=adhoc   codesign-ok
$ venv/bin/python probes/helper_ready.py "…/MusePair"
{"event":"ready"}
{"completed":false,"event":"stopped"}
exit 0
```

`HOME` を変えたのは、`~/Library/Caches` に書かないため。本番のペアリングでは、初回に自動でもう一度ビルドされる。
ヘルパーには開始の指示を送っていない。**Bluetooth の許可と、スマホからの発見は未検証。**

## ペアリングの手順（ユーザーが実行）

Mac の前で、**ターミナルアプリ（Terminal.app など）から**実行する。トークンを画面に出さずに入力するのと、Bluetooth の許可に答えるため。
エージェントのセッションからは実行しない。

1. **SDKトークンを取得する。** Mac のブラウザで <https://gadgets.muse.ai/settings/sdk-tokens> を開いて発行し、コピーする（`mgst_` で始まる）。
   **チャット、コマンドの引数、リポジトリには貼らない。** 次の手順のプロンプトにだけ貼る。
2. **Mac の Bluetooth をオンにし、ペアリングを始める。**
   ```bash
   cd ~/workspace/herdr-android-client/gadget-spike/muse-client
   bun run cli pair --credentials "$HOME/workspace/herdr-android-client/gadget-spike/state"
   ```
   - `SDK token (hidden):` と出たら貼り付けて Enter。文字は表示されない。
     この CLI はトークンを環境変数から読まないので、プロンプトを使う。
   - Bluetooth の許可を求められたら許可する。
   - `Advertising MuseGadgetXXXXXX; waiting for the phone.` と出れば準備完了。制限時間は 10 分。
3. **スマホの Muse アプリで操作する。**
   1. **Settings > Devices > Developer mode** をオンにする。
   2. **Settings > Devices > Add Device（右上の ＋）** で、Mac に表示されたものと同じ `MuseGadgetXXXXXX` を選ぶ。
   3. コミュニティ端末の警告を確認して進む。
   4. Wi-Fi の選択では **Use current connection** を選ぶ（パスワード不要）。
4. **Mac に `Paired successfully.` と出たら完了。** 続けて `bun run cli chat` を勧められるが、実行しない。
   ランチャーと同じ認証情報を同時に使うと、トークンの更新がぶつかる。
5. **制限ランチャーで起動する。**
   ```bash
   cd ~/workspace/herdr-android-client/gadget-spike
   venv/bin/python herdr_gadget.py info     # paired: yes を確認
   venv/bin/python herdr_gadget.py run      # serving herdr.ping、続いて registered with the Muse が出れば接続成功
   ```
   Muse には Mac のホスト名が端末名として登録される。終了は Ctrl+C。
6. **動作を確かめる。** Muse に「この Mac の herdr.ping を実行して」と頼む。次に「`uname` を実行して」と頼み、できないことを確かめる。
   別のターミナルで `venv/bin/python herdr_gadget.py send-user-msg "テスト"` を実行し、Muse に届くかを見る。

**うまくいかないとき**
- Android の Muse アプリに端末が出ない: muse-client は名前だけを発信し、公式 SDK が出すサービス UUID を省いている（iOS でだけ確認済みとある）。
  `patches/muse-client-android-advertising.patch` で、名前と UUID を 1.5 秒ごとに交互に発信するようにした。手元の `muse-client/` には適用済み。
  clone し直したら `git -C muse-client apply ../patches/muse-client-android-advertising.patch` を実行する。
  この修正の後、ペアリングに成功した（2026-12-05）。公式 SDK が出す製造者データは、macOS の API では発信できないが、無くても通った。
- `Phone disconnected` や時間切れ: 手順 2 からやり直す。トークンは保存済みなので、再入力は不要。
- トークンを間違えた、または替えたい: `state/sdk_token` を消してから手順 2 へ。ペアリング済みなら、先に下の解除をする。
- `Bluetooth permission denied`: **システム設定 > プライバシーとセキュリティ > Bluetooth** で、ターミナルアプリ（または Muse Pair）を許可する。

**解除するとき**: ランチャーを止め、手順 2 のコマンドの `pair` を `unpair` に変えて実行する。Muse アプリの Settings > Devices からも端末を削除する。

## 実際の接続結果（2026-12-05）

ペアリング後、制限ランチャーを 25 秒だけ起動した。

```
INFO herdr_gadget: musegadget 0.1.0 (restricted): serving herdr.ping
INFO musegadget.link_client: Noise session established
INFO musegadget.link_client: registered with the Muse
$ venv/bin/python herdr_gadget.py send-user-msg "…"
Sent to your Muse.
(running after 25s -> SIGTERM) exit=0
```

Phase 2 の結論で「未実施」とした、ペアリングと Muse への接続・登録は成功。`send-user-msg` も Muse に受け付けられた。

その後、ユーザーが Muse アプリから `herdr.ping` などを試し、「行けた」と報告した（ログは未採取）。

---

# Phase 3: セッション操作・通知・常駐（2026-12-05）

## Phase 3 の結論

| 項目 | 判定 |
|---|---|
| `herdr.list` / `show` / `read` / `answer` / `start` / `send` | ✅ 実装し、本物の Muse に登録済み |
| 通知ウォッチャー | ✅ 実セッションの完了が、新しいサイドチャットに届いた |
| ランチャーの常駐 | ✅ zmx 0.7.0 の配下へ移行済み。起動・停止・再起動は `bin/launcher` |
| テスト | ✅ 41 件成功（うち Phase 3 は 28 件） |

実地テストは仕様どおり 1 回で、`start` + `new_chat` + 完了の組み合わせ。`origin`、`done_only`、質問待ち・承認待ち・失敗の通知、
`send` と `answer` は、偽の `hc` を使うテストでだけ確認した。

## 7. ランチャーの起動・停止・再起動

`gadget-spike/` で実行する。ユーザーのターミナルからでも、エージェントのセッションからでも同じ。

```bash
bin/launcher start      # 起動し、Muse への登録まで待つ
bin/launcher stop
bin/launcher restart    # commands.d や herdr_gadget.py を変えたとき
bin/launcher status     # 稼働状況と、登録中のコマンド
bin/launcher logs       # 直近50行（全体は logs/launcher.log）
bin/launcher attach     # 画面を見る。抜けるのは Ctrl+\ 。Ctrl+C はランチャーを止める
bin/launcher autostart on|off   # ログイン時の自動起動。引数なしで現在の設定を表示
```

- `herdr_commands.py` の変更は、次のコマンド実行から反映される。再起動は不要。
- 異常終了したら 10 秒後に自動で起動し直す（`kill -9` で確認）。二重には起動しない。
- **ログイン時に自動で起動する。** LaunchAgent `com.herdr-mobile.muse-gadget` が `bin/launcher start` を 1 回だけ実行し、その後の常駐と再起動は zmx の中のループが受け持つ。
  出力は `logs/autostart.log`。`bin/launcher stop` で止めても、次のログインでまた起動する。
- zmx のソケットは `~/.local/state/herdr-gadget/zmx` に固定した。既定の `$TMPDIR` は macOS に掃除されるため。
  素の `zmx list` には出ないので、`bin/launcher` を使う。
- ユーザーのターミナルで動いていたランチャーは SIGTERM で正常終了させ、zmx へ移した。

## 8. コマンド

本体は `herdr_commands.py`、登録内容は `commands.d/herdr.*.json`。

| コマンド | 必須 | 任意 | 補足 |
|---|---|---|---|
| `herdr.list` | — | `status` | 最後の発言は返さない |
| `herdr.show` | `session` | — | 状態、待っている質問、最後の報告 |
| `herdr.read` | `session` | — | 新規分だけ。Muse 専用のカーソルなので、ほかの `hc` の既読は動かない |
| `herdr.answer` | `session`, `answer` | — | 質問が複数なら 1 行に 1 つ `q1=2` |
| `herdr.start` | `cwd`, `prompt` | `provider`, `model`, `effort`, `mode`, `worktree`, `notify`, `notify_events`, `notify_chat_id` | |
| `herdr.send` | `session`, `prompt` | `notify`, `notify_events`, `notify_chat_id` | |

- `cwd` は、シンボリックリンクと `..` を解決したうえで `~/workspace` の**下**だけを許す。`~/workspace` 自体は不可。
- `prompt` は 20,000 字、`answer` は 2,000 字まで。
- `notify` の既定は `origin`。`notify_chat_id` がなければ、**指示を送る前に**エラーにする。
- `new_chat` のときは、結果の `notify_chat_id` に新しいチャットの ID を返す。

## 9. ウォッチャー

`start` / `send` が裏で 1 つ起動する。ログは `logs/watcher.log`、登録簿は `run/watch/`。

- **二重通知の防止**: 登録はセッションごとに 1 件で、最後の登録だけが有効。通知の直前に、ロックの中で登録を消した 1 つだけが送る。
  同じセッションに続けて送ると、**最後の通知先にだけ** 1 回知らせる。古いウォッチャーは最長でも約 2 分で終わる。
- **前のターンの完了を拾わない**: 送った直後は最大 30 秒、ターンの開始を待つ。終わったように見えたら 5 秒後にもう一度確かめる。
- **ランチャーが止まっていたら** 最長 24 時間待って届ける。届いたか分からない失敗では、二重通知を避けて送り直さない。
- **環境変数**: SDK はコマンドの子プロセスに環境変数を渡さない。そのため、ランチャーと共通の `herdr_gadget.environment()` から設定する。
- ウォッチャーはランチャーとは別のプロセスセッションで動く。同じ方法で切り離したプロセスが、zmx セッションを消しても残ることを確認した。

## 10. 検証

```
$ venv/bin/python -m pytest tests -v -p no:cacheprovider
============================= 41 passed in 31.25s ==============================
```

Phase 2 と同じく偽の Muse から本物の暗号化セッション経由で呼び、実物の `commands.d` とスクリプトを別プロセスで動かす。
代役は `hc` と、通知を受けるソケットだけ（`tests/test_herdr_commands.py`）。

実地テスト（`probes/live_start.py`、抜粋）:

```
$ herdr.start {"cwd": "/tmp", …}
{"ok": false, "error": "herdr.start exited with 1: cwd must be a folder under /Users/to-hutohu/workspace"}
$ herdr.start {"cwd": "…/herdr-android-client", "prompt": "x"}
{"ok": false, "error": "… notify \"origin\" needs notify_chat_id; … Nothing was sent"}
$ herdr.start {"cwd": "…/herdr-android-client", "model": "haiku", "notify": "new_chat", "prompt": "接続テストです。…"}
{"ok": true, "payload": {"session": "claude:d708c44f-…", "started": true, "notify_chat_id": "f89e4d14-…", "notify_events": "stopped"}}
06:55:06 watching for stopped, chat f89e4d14-…
06:55:19 notified chat f89e4d14-… of completed
```

- 送った通知文（82 文字）:
  `[Herdr] 完了 / プロジェクト: herdr-android-client / セッション: d708c44f「接続テスト」 / 状態: completed`
- ランチャーのログにも `forwarding a 82-character message to the Muse` とある。
- 通知先のチャットは購読でき、存在しない ID は HTTP 404 になる。つまり新しいサイドチャットが作られている。
- 通知の 12 秒後、Muse から `herdr.show` が呼ばれ、成功した。**本物の Muse から新コマンドを呼べることも確認できた。**
- この `herdr.start` は、稼働中のランチャーとは別のプロセスから同じ `Service.run_command` を呼んだもの。通知は稼働中のランチャーを通った。
- アプリの画面での見え方は確認していない。テスト用セッションはアーカイブした。

## 11. 残るリスクと制限

- **`herdr.start` / `send` / `answer` により、Muse はエージェント経由で間接的にシェルを使える。** `cwd` の制限は開始場所だけで、
  エージェントが触れる範囲は制限しない。`mode` は Phase 4 で制限した。
- `send` と `answer` は、`~/workspace` の外のセッションやユーザーが操作中のセッションも対象にできる。`answer` では `approve_session` も通る。
  ランチャーは Herdr のセッションではないので、`hc` の「自分自身への送信の拒否」は実質的に働かない。
- `show` と `read` の内容（コードや作業内容を含みうる）は Muse（Meta のサービス）に渡る。
- 質問待ち・承認待ちで知らせたウォッチャーは、そこで終わる。`herdr.answer` の後の通知は Phase 4 で追加した。
- Mac を再起動すると、動いていたウォッチャーは失われる。監視は最長 7 日。

---

# Phase 4: mode の制限と、回答後の通知（2026-12-05）

## 12. `herdr.start` で指定できる mode

方針（ユーザーの決定）: **権限確認を完全に省くバイパス系だけを禁止し、Auto・plan・通常のモードは許可する。**
Gateway が受け付ける mode は、稼働中の Gateway の `GET /v1/models?provider=…` の `modes` で列挙した。
Gateway 自身も、この一覧にない mode を拒否する（`gateway/internal/api/direct.go` の `validSetting`）。

| provider | mode id | 分類 | 理由 |
|---|---|---|---|
| claude | `manual` | 許可 | 通常のモード。変更のたびに確認する（SDK の `default`） |
| claude | `plan` | 許可 | 調査と計画だけ |
| claude | `acceptEdits` | 許可 | 確認なしになるのはファイル編集。ほかの操作の確認は残る |
| claude | `auto` | 許可 | 分類器が各操作を確かめる。ユーザーが明示的に許可 |
| claude | `dontAsk` | 許可 | 名前と違い、バイパスではない。Agent SDK の定義は「確認を出さず、**事前に許可されていなければ拒否**する」 |
| claude | `bypassPermissions` | **禁止** | Agent SDK の定義は「すべての権限確認を省く」 |
| codex | `default` | 許可 | 通常のモード。ただし下の注意を参照 |
| codex | `plan` | 許可 | 計画だけ |
| dsh | `read-only` | 許可 | 読み取り専用 |
| dsh | `workspace-write` | 許可 | 既定。作業フォルダ内に限って書き込む |
| dsh | `danger-full-access` | **禁止** | Gateway の説明は「サンドボックスも承認の確認もなしで実行する」 |

根拠: `gateway/internal/providers/{claude/claude.go,codex/codex.go,dsh/provider.go}` の一覧と、
`@anthropic-ai/claude-agent-sdk` の `sdk.d.ts` の `PermissionMode`。

- 実装は禁止リストではなく**許可リスト**（`herdr_commands.py` の `MODES`）。Gateway に新しい mode が増えても、足すまでは使えない。
- プランの承認（`herdr.answer`）で切り替わる先は `auto`・`acceptEdits`・`default` だけで、バイパスにはならない。

**注意: mode では防げないもの**
- **Codex は、mode に関係なく権限確認なしで動く。** Gateway は承認方法とサンドボックスを利用者の `~/.codex/config.toml` に任せていて、
  この Mac の設定は `approval_policy = "never"`、`sandbox_mode = "danger-full-access"`。つまり `herdr.start` の `provider: "codex"` は、
  実質的にバイパスと同じになる。今回の決定は mode の制限なので、Codex 自体は止めていない。
- `mode` を省くと、Claude は利用者の設定に従う（今は `auto`）。この設定をバイパスに変えれば、Muse から始めたセッションも同じになる。
- `herdr.send` は、すでにバイパス系で動いているセッション（既存の dsh など）にも送れる。

## 13. `herdr.answer` の後の通知

| `herdr.answer` の指定 | 動作 |
|---|---|
| 通知の指定なし、前の登録あり | 前の通知先と `notify_events` を引き継いで監視を再開する |
| 通知の指定なし、前の登録なし | 回答だけ行い、`"notify": "none"` を返す |
| `notify_events` だけ | 通知先は引き継ぎ、種類だけ変える。前の登録がなければ、回答せずにエラー |
| `notify_chat_id`、または `notify: "new_chat"` | 新しく登録する。前の登録があれば置き換える |
| `notify: "none"` | 前の登録を取り消す |

- 質問待ち・承認待ちを知らせた後も、登録簿（`run/watch/`）に通知先だけを残す。完了か失敗を知らせたら消す。
- 回答の直後は、答えた質問がまだ「質問待ち」に見えることがある。答えた質問の ID を覚えておき、二度は知らせない。
- 続けて別の質問が来たら、また知らせる。何度でも引き継ぐ。
- 通知の指定が誤っていれば回答しない。回答に失敗したら前の登録を残すので、やり直せる。
- **アプリから直接答えた場合は、監視を再開しない。** 再開するのは `herdr.answer` を通したときだけ。

## 14. Phase 4 の検証

テストは 51 件すべて成功した（`venv/bin/python -m pytest tests`）。

実地テスト（`probes/live_answer.py`、抜粋）。使ったのは haiku のセッション 1 つで、通知先は新しいサイドチャット:

```
$ herdr.start {…, "provider": "claude", "mode": "bypassPermissions"}
{"ok": false, "error": "… mode 'bypassPermissions' is not allowed from Muse for claude; use one of: manual, plan, acceptEdits, auto, dontAsk. Nothing was started"}
$ herdr.start {…, "provider": "dsh", "mode": "danger-full-access"}
{"ok": false, "error": "… mode 'danger-full-access' is not allowed from Muse for dsh; use one of: read-only, workspace-write. Nothing was started"}
$ herdr.start {…, "mode": "auto", "notify": "new_chat", "prompt": "…「好きな色は?」を…質問してください。…"}
07:05:40 notified chat c693823e-… of waiting_input      ← 質問待ちの通知
$ herdr.answer {"session": "1c9430ac", "answer": "青"}     ← 通知の指定なし
{"ok": true, "payload": {"answered": true, …, "notify_chat_id": "c693823e-…", "notify_events": "stopped"}}
07:05:54 notified chat c693823e-… of completed          ← 同じチャットに完了の通知
last_report: 選ばれた色: 青
```

ランチャーのログにも、同じ時刻に 2 通（90 文字と 84 文字）を Muse へ転送した記録がある。
`herdr.start` と `herdr.answer` は、Phase 3 と同じく稼働中のランチャーとは別のプロセスから同じ処理を呼んだもの。
1 回目の実地テストでは完了の通知に約 40 秒かかった。回答の後はターンの開始を待たないように直し、2 回目は約 14 秒だった。

# Phase 5: 主要操作の追加

## 15. 追加したコマンド

| コマンド | 必須 | 返すもの |
|---|---|---|
| `herdr.usage` | なし | provider ごとの利用枠の使用率とリセット時刻(`hc usage --json` のまま) |
| `herdr.search` | `query` | 一致したセッション(最大20件、アーカイブ済みも含む)と一致箇所の抜粋、残り件数 |
| `herdr.export` | `session` | Mac 上の Markdown のパス、件数、バイト数、セッションの要約。本文は返さない |
| `herdr.archive` | `session` | アーカイブしたID。worktree を残したなどの警告があれば `warning` |
| `herdr.resume` | `session` | 再開したID |
| `herdr.interrupt` | `session` | 中断したID |
| `herdr.model` | `session`, `model` | 変更後のセッション |
| `herdr.effort` | `session`, `effort` | 変更後のセッション |

- `search` の `query` は空白区切りで、すべての語を含むものを探す。`"login bug"` のように引用符で囲むと1つの語句になる。
- `export` の書き出し先は `~/.local/state/herdr-mobile/hc/exports/`。同じセッションを書き出すと上書きする。
- `model` / `effort` の変更は次のリクエスト(Codex は次のターン)から効く。それまでは `pendingModel` / `pendingEffort` に入る。使えない値は、使える値の一覧つきで拒否される。
- `archive` に確認はない。実行中でも止める。Gateway が作った worktree は、未コミットの変更がなければ消える。

### 通知との関係

- `archive` は先に監視を取り消す。取り消さないと、頼まれて止めたセッションを「失敗」と知らせてしまう。アーカイブに失敗したら監視を戻す。
- `interrupt` は監視を取り消さない。中断もターンの終わりなので、監視中なら「完了」と届く(コードからの推定で、実機では未確認)。
- `resume` は監視を始めない。続けて `herdr.send` を送ると始まる。

### 制限

- `resume` はセッションが持つ mode のまま再開する。Mac やスマホからバイパス系で始めたセッションは、バイパスのまま再開される。mode の制限(12節)が効くのは `herdr.start` だけ。

## 16. Phase 5 の検証

- 偽 Muse ハーネスを含むテスト: 65件成功。15コマンドの登録と必須引数、各コマンドの `hc` 引数、オプションの注入の拒否、アーカイブ時の監視の取り消しと復元を含む。
- 実登録: `bin/launcher restart` の後、15コマンドで `registered with the Muse` になった(2026-12-05 07:13)。
- 実地(`probes/live_manage.py`)。ランチャーと同じ `RestrictedService` を別プロセスで作り、実際の `hc` と Gateway に対して実行した。ロッキーからの呼び出しは含まない。

| 対象 | 結果 |
|---|---|
| `usage` / `search` | 実データで取得。`Muse Gadget` の検索は2件 |
| `export` | 作業中の実セッションと使い捨てセッションで、返したバイト数とファイルの大きさが一致 |
| `interrupt` | 長文を書いている途中のターンが止まった |
| `model` / `effort` | haiku / medium → sonnet / low → haiku / medium。どちらも次のターンで実際に使われた。存在しない値は拒否 |
| `archive` → `resume` | アーカイブ済みになり、再開後は直前の返答を覚えていた。アーカイブの実行から一覧への反映の確認まで約35秒 |

使い捨てのセッション3つはすべてアーカイブした。

## 17. 決定事項(2026-12-05、ユーザー決定)

権限確認なしで動く経路が2つ残ることを承知のうえで、どちらも現状のままとする。実装は変えない。

1. **Codex の起動は許可する。** `~/.codex/config.toml` の設定(`approval_policy = "never"`、`sandbox_mode = "danger-full-access"`)により、`herdr.start` で始めた Codex はどの mode でも権限確認なしで動く。それを承知のうえでの決定。
2. **`herdr.resume` はバイパス系の mode のセッションもそのまま再開する。** ユーザーが始めたセッションの再開であるため。

## 18. 裏で動いている作業(2026-12-07)

Claude Code のセッションは、ターンが終わって `completed` / `idle` になっても、サブエージェントやコマンドを裏で動かし続けていることがある。
それが終わると、Claude Code は自分で次のターンを始める。これまでのブリッジは最初の「完了」を1回知らせて監視をやめていたので、
Muse からは「終わった」ように見え、続きのターンの結果は知らされなかった。

- `herdr.list` / `herdr.show` / `herdr.search` などのセッション情報に `background` を入れる: `[{kind, description, startedAt}]`。
  `kind` は `agent` / `shell` / `other`。無ければ項目ごと省く。`hc --json` の `background` をそのまま使う(`docs/api.md`)。
- 裏の作業を残して完了(または失敗)したら、通知の末尾に `裏でN件実行中(kind: 説明, …)。終わったらもう一度知らせます` を付ける。
  説明は3件まで、それぞれ40文字まで。
- そのウォッチャーは登録を持ったまま `hc until --for settled` で待ち、裏の作業とそれが始めたターンが終わったら、
  末尾に `裏の作業も終了` を付けてもう一度知らせる。途中で質問や承認待ちになれば、それを知らせる(`done_only` なら知らせない)。
- 待っている間に同じセッションへ `herdr.send` / `herdr.answer` が来たら、これまでと同じく新しい登録が優先される。`herdr.archive` で監視は終わる。
- 開発サーバーのように終わらないコマンドがあると2回目の通知は来ない。ウォッチャーは最長7日で諦める。
- Codex の裏の作業と、エージェントが `nohup` や `&` で切り離したコマンドは Gateway が数えないので、ここにも出ない。

検証は偽の `hc` でのテスト3件(一覧と詳細、2回の通知、待っている間の別の指示)。合計68件成功。実セッションでの通知は未確認。

## 次の段階で確かめること

スリープ復帰後の再接続、ログイン時の自動起動、対象セッションの制限。
