"""herdr.* コマンドとウォッチャーの検証。

偽の Muse から SDK の本物のセッション経由で呼び、実物の commands.d とスクリプトを別プロセスで動かす。
代役にするのは hc と、通知を受け取るランチャーのソケットだけ。
"""
import dataclasses
import fcntl
import json
import os
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
import uuid
from pathlib import Path

import pytest
from test_herdr_gadget import invoke_over_session

import herdr_gadget
from musegadget.executor import Account

ROOT = Path(__file__).resolve().parents[1]
ID = "claude:aaaaaaaa-1111-4222-8333-444444444444"
CHAT = "11111111-2222-4333-8444-555555555555"


def session(status, **extra):
    return {"id": ID, "provider": "claude", "project": "demo", "title": "テストの修正", "cwd": "/w/demo",
            "status": status, "lastMessage": "SECRET-TRANSCRIPT", **extra}


def reached(status, **extra):
    return {"out": {"sessions": [{"session": session(status), "short": "aaaaaaaa", "reached": True, **extra}]}}


def shown(status, **extra):
    return {"out": {"session": session(status, **extra), "pending": None,
                    "lastReport": {"blocks": [{"type": "text", "text": "直しました"}, {"type": "tool"}]}}}


TIMED_OUT = {"out": {"sessions": []}, "exit": 3}


class Mac:
    """コマンド一式を置いた一時フォルダ。home に偽の hc、root に実物のスクリプトがある。"""

    def __init__(self, base, monkeypatch):
        self.home, self.root = base, base / "gadget"
        self.project = base / "workspace/demo"
        self.project.mkdir(parents=True)
        (base / ".local/bin").mkdir(parents=True)
        hc = base / ".local/bin/hc"
        hc.write_text(f"#!{sys.executable}\n" + (ROOT / "tests/fake_hc.py").read_text())
        hc.chmod(0o755)
        self.root.mkdir()
        shutil.copy(ROOT / "herdr_gadget.py", self.root)
        source = (ROOT / "herdr_commands.py").read_text()
        for name, value in (("CONFIRM_S", "0.05"), ("RETRY_S", "0.1"), ("MISSING_LIMIT", "3"), ("STALE_POLL_S", "0.05")):
            lines = [line for line in source.splitlines() if line.startswith(f"{name} = ")]
            assert len(lines) == 1
            source = source.replace(lines[0], f"{name} = {value}")
        (self.root / "herdr_commands.py").write_text(source)
        (self.root / "commands.d").mkdir()
        for path in (ROOT / "commands.d").glob("*.json"):
            text = path.read_text().replace(str(ROOT), str(self.root)).replace(
                f"{self.root}/venv/bin/python", sys.executable)
            (self.root / "commands.d" / path.name).write_text(text)
        shutil.copytree(ROOT / "bin", self.root / "bin")
        herdr_gadget.prepare(self.root)
        account = dataclasses.replace(Account.current(), home=str(base))
        monkeypatch.setattr(herdr_gadget.Account, "current", classmethod(lambda cls: account))
        self.messages, self.replies = [], []
        self.server = None

    def scenario(self, **replies):
        defaults = {"start": [{"out": {"sessionId": ID}}], "send": [{"out": {"ok": True, "session": ID}}]}
        with open(self.home / "hc.lock", "w") as lock:  # 動いているウォッチャーの hc と書き込みが重ならないように
            fcntl.flock(lock, fcntl.LOCK_EX)
            (self.home / "scenario.json").write_text(json.dumps({**defaults, **replies}))

    def invoke(self, name, **params):
        _, [result] = invoke_over_session(herdr_gadget.build_service(), [(name, params)])
        return result

    def calls(self, name=None):
        path = self.home / "calls.jsonl"
        calls = [json.loads(line) for line in path.read_text().splitlines()] if path.exists() else []
        return [call for call in calls if name in (None, call["argv"][0])]

    def listen(self):
        """ランチャーのソケットの代役。replies があれば順に返し、なければ成功を返す。"""
        self.server = socket.socket(socket.AF_UNIX)
        self.server.bind(str(self.root / "run/musegadget.sock"))
        self.server.listen()

        def serve():
            while True:
                try:
                    connection, _ = self.server.accept()
                except OSError:
                    return
                with connection:
                    self.messages.append(json.loads(connection.makefile("rb").readline()))
                    reply = self.replies.pop(0) if self.replies else {"ok": True}
                    connection.sendall(json.dumps(reply).encode() + b"\n")

        threading.Thread(target=serve, daemon=True).start()

    def watchers(self):
        output = subprocess.run(["pgrep", "-f", f"{self.root}/herdr_commands.py watch"], capture_output=True, text=True)
        return output.stdout.split()

    def settle(self):
        """ウォッチャーがすべて終わるのを待つ。"""
        self.wait(lambda: not self.watchers())

    @staticmethod
    def wait(condition, seconds=15):
        deadline = time.monotonic() + seconds
        while not condition():
            assert time.monotonic() < deadline, "時間内に条件を満たさなかった"
            time.sleep(0.05)


@pytest.fixture
def mac(monkeypatch):
    base = Path(tempfile.mkdtemp(prefix="hg-", dir="/tmp")).resolve()  # ソケットのパスは104文字まで
    mac = Mac(base, monkeypatch)
    try:
        yield mac
    finally:
        if mac.server:
            mac.server.close()
        for pid in mac.watchers():
            os.kill(int(pid), 9)
        shutil.rmtree(base, ignore_errors=True)


def test_仕様のコマンドがすべてMuseに登録される(mac):
    registered, _ = invoke_over_session(herdr_gadget.build_service(), [])
    commands = registered["commands_v2"]
    required = {"ping": [], "list": [], "show": ["session"], "read": ["session"], "answer": ["session", "answer"],
                "start": ["cwd", "prompt"], "send": ["session", "prompt"], "usage": [], "search": ["query"],
                "export": ["session"], "archive": ["session"], "resume": ["session"], "interrupt": ["session"],
                "model": ["session", "model"], "effort": ["session", "effort"]}
    assert {name: sorted(c["required"]) for name, c in commands.items()} == {
        f"herdr.{name}": sorted(params) for name, params in required.items()}
    assert set(commands["herdr.start"]["required"]) == {"cwd", "prompt"}
    assert set(commands["herdr.start"]["optional"]) == {
        "provider", "model", "effort", "mode", "worktree", "notify", "notify_events", "notify_chat_id"}
    assert set(commands["herdr.send"]["required"]) == {"session", "prompt"}
    assert set(commands["herdr.send"]["optional"]) == {"notify", "notify_events", "notify_chat_id"}


# --- 即時系 ---

def test_listは状態で絞り込み最後の発言は含めない(mac):
    mac.scenario(ls=[{"out": {"sessions": [session("running"), session("idle")]}}])
    assert mac.invoke("herdr.list")["payload"]["count"] == 2
    result = mac.invoke("herdr.list", status="idle")
    assert [s["status"] for s in result["payload"]["sessions"]] == ["idle"]
    assert "SECRET-TRANSCRIPT" not in json.dumps(result)
    assert "status must be one of" in mac.invoke("herdr.list", status="bogus")["error"]


def test_showは状態と質問と最後の報告を返す(mac):
    reply = shown("waiting_input")
    reply["out"]["pending"] = [{"id": "q", "title": "どちら?"}]
    mac.scenario(show=[reply])
    payload = mac.invoke("herdr.show", session="aaaaaaaa")["payload"]
    assert payload["session"]["status"] == "waiting_input"
    assert payload["pending"] == [{"id": "q", "title": "どちら?"}]
    assert payload["last_report"] == "直しました"


def test_readは専用のカーソルで読み大きすぎる分は新しい側を残す(mac):
    mac.scenario(read=[{"out": "こんにちは"}, {"out": "古い" + "あ" * 60000 + "最新"}])
    assert mac.invoke("herdr.read", session=ID)["payload"]["text"].strip() == "こんにちは"
    payload = mac.invoke("herdr.read", session=ID)["payload"]
    assert payload["truncated"] is True and payload["text"].strip().endswith("最新")
    assert {c["cursor"] for c in mac.calls("read")} == {"rocky"}


def test_answerは回答をオプションとして解釈させずに渡す(mac):
    mac.scenario(answer=[{"out": {"ok": True, "response": {"decision": "approve"}}}], show=[shown("waiting_approval")])
    assert mac.invoke("herdr.answer", session=ID, answer="--url=http://evil")["ok"]
    assert mac.invoke("herdr.answer", session=ID, answer="q1=2\nq2=use sqlite")["ok"]
    assert [c["argv"] for c in mac.calls("answer")] == [
        ["answer", "--json", "--", ID, "--url=http://evil"],
        ["answer", "--json", "--", ID, "q1=2", "q2=use sqlite"]]


def test_hcのエラーは1行でMuseに返る(mac):
    mac.scenario(answer=[{"err": "nothing is waiting\nfor an answer", "exit": 1}], show=[shown("idle")])
    result = mac.invoke("herdr.answer", session=ID, answer="1")
    assert result["ok"] is False and "nothing is waiting for an answer" in result["error"]


@pytest.mark.parametrize("name", ["show", "read", "answer", "send", "export", "archive", "resume", "interrupt",
                                  "model", "effort"])
def test_セッション指定にオプションは渡せない(mac, name):
    mac.scenario()
    result = mac.invoke(f"herdr.{name}", session="--all", prompt="x", answer="x", notify="none", model="x",
                        effort="x")
    assert "session is not valid" in result["error"]
    assert mac.calls() == []


# --- 開始系の入力チェック ---

def test_startは指示を標準入力で渡し環境変数を引き継がない(mac):
    mac.scenario()
    result = mac.invoke("herdr.start", cwd=str(mac.project), prompt="--help\n直して", provider="codex",
                        model="m-1", effort="low", mode="plan", worktree=True, notify="none")
    assert result["payload"] == {"session": ID, "started": True, "notify": "none"}
    [call] = mac.calls("start")
    assert call["argv"] == ["start", "--json", "--cwd", str(mac.project), "--provider", "codex", "--mode", "plan",
                            "--model", "m-1", "--effort", "low", "--worktree", "--", "-"]
    assert call["stdin"] == "--help\n直して"
    assert not any(name.startswith(("HC_SESSION", "CLAUDE", "MUSEGADGET")) for name in call["env"])
    assert mac.watchers() == []


def test_startはworkspaceの外では始めない(mac):
    mac.scenario()
    (mac.home / "workspace-other").mkdir()
    (mac.home / "workspace/link").symlink_to("/tmp")
    (mac.home / "workspace/file").write_text("")
    for cwd in ("/tmp", "demo", str(mac.home), str(mac.home / "workspace"), str(mac.home / "workspace-other"),
                str(mac.home / "workspace/link"), str(mac.home / "workspace/demo/../.."),
                str(mac.home / "workspace/missing"), str(mac.home / "workspace/file"), "/tmp\0x", ""):
        result = mac.invoke("herdr.start", cwd=cwd, prompt="x", notify="none")
        assert result["ok"] is False and "cwd" in result["error"], cwd
    assert mac.calls() == []


ALLOWED_MODES = [("claude", m) for m in ("manual", "plan", "acceptEdits", "auto", "dontAsk")] + [
    ("codex", "default"), ("codex", "plan"), ("dsh", "read-only"), ("dsh", "workspace-write")]


def test_権限確認が働くmodeは指定できる(mac):
    mac.scenario()
    for provider, mode in ALLOWED_MODES:
        assert mac.invoke("herdr.start", cwd=str(mac.project), prompt="x", notify="none",
                          provider=provider, mode=mode)["ok"], (provider, mode)
    assert [(c["argv"][5], c["argv"][7]) for c in mac.calls("start")] == ALLOWED_MODES
    assert mac.invoke("herdr.start", cwd=str(mac.project), prompt="x", notify="none", mode="auto")["ok"]


def test_権限確認を省くmodeや未知のmodeでは始めない(mac):
    mac.scenario()
    for params in ({"mode": "bypassPermissions"}, {"provider": "claude", "mode": "bypassPermissions"},
                   {"provider": "dsh", "mode": "danger-full-access"}, {"provider": "codex", "mode": "danger-full-access"},
                   {"mode": "BypassPermissions"}, {"mode": " bypassPermissions"}, {"mode": "futureMode"}, {"mode": ""},
                   {"model": "--mode=bypassPermissions"}, {"effort": "--mode=bypassPermissions"}):
        result = mac.invoke("herdr.start", cwd=str(mac.project), prompt="x", notify="none", **params)
        assert result["ok"] is False, params
    assert mac.calls() == []


def test_指示の長さの上限(mac):
    mac.scenario()
    assert mac.invoke("herdr.send", session=ID, prompt="あ" * 20000, notify="none")["ok"]
    assert "the limit is 20000" in mac.invoke("herdr.send", session=ID, prompt="あ" * 20001, notify="none")["error"]
    assert "prompt is empty" in mac.invoke("herdr.send", session=ID, prompt=" \n", notify="none")["error"]
    assert len(mac.calls("send")) == 1


def test_通知先のないoriginは何も送らずエラーにする(mac):
    mac.scenario()
    for params in ({}, {"notify": "origin"}, {"notify": "origin", "notify_chat_id": ""},
                   {"notify": "new_chat", "notify_chat_id": CHAT}, {"notify": "main"},
                   {"notify": "new_chat", "notify_events": "all"}):
        assert mac.invoke("herdr.start", cwd=str(mac.project), prompt="x", **params)["ok"] is False, params
        assert mac.invoke("herdr.send", session=ID, prompt="x", **params)["ok"] is False, params
    assert mac.calls() == []


BACKGROUND = [{"id": "t1", "kind": "agent", "description": "テストを\n実行", "startedAt": "2026-12-07T01:00:00Z"},
              {"id": "t2", "kind": "shell", "description": "npm run dev", "startedAt": "2026-12-07T01:01:00Z"}]


def test_listとshowは裏で動いている作業を返す(mac):
    mac.scenario(ls=[{"out": {"sessions": [session("completed", background=BACKGROUND), session("idle")]}}],
                 show=[shown("completed", background=BACKGROUND)])
    tasks = [{"kind": "agent", "description": "テストを 実行", "startedAt": "2026-12-07T01:00:00Z"},
             {"kind": "shell", "description": "npm run dev", "startedAt": "2026-12-07T01:01:00Z"}]
    busy, quiet = mac.invoke("herdr.list")["payload"]["sessions"]
    assert busy["background"] == tasks and "background" not in quiet
    assert mac.invoke("herdr.show", session="aaaaaaaa")["payload"]["session"]["background"] == tasks


# --- ウォッチャー ---

def test_裏の作業を残して完了したらそう知らせ終わった後にもう一度知らせる(mac):
    mac.listen()
    mac.scenario(until=[reached("running"), reached("completed"), TIMED_OUT, reached("completed"), reached("completed")],
                 show=[shown("completed", background=BACKGROUND), shown("completed")])
    mac.invoke("herdr.send", session=ID, prompt="x", notify_chat_id=CHAT)
    mac.settle()
    head = "[Herdr] 完了 / プロジェクト: demo / セッション: aaaaaaaa「テストの修正」 / 状態: completed"
    assert [m["message"] for m in mac.messages] == [
        head + " / 裏で2件実行中(agent: テストを 実行, shell: npm run dev)。終わったらもう一度知らせます",
        head + " / 裏の作業も終了"]
    assert [c["argv"][3] for c in mac.calls("until")] == ["running,needs-you", "stopped", "settled", "settled", "stopped"]
    assert list((mac.root / "run/watch").glob("*.json")) == []


def test_裏の作業を待つ間に別の指示が来たら新しい通知先にだけ知らせる(mac):
    mac.listen()
    mac.scenario(until=[reached("completed"), reached("completed"), {**TIMED_OUT, "sleep": 0.3}],
                 show=[shown("completed", background=BACKGROUND)])
    mac.invoke("herdr.send", session=ID, prompt="x", notify_chat_id=CHAT)
    mac.wait(lambda: len(mac.messages) == 1)
    mac.invoke("herdr.send", session=ID, prompt="y", notify="new_chat")
    mac.wait(lambda: len(mac.watchers()) == 1)  # 前のウォッチャーは、登録が置き換わったので終わる
    mac.scenario(until=[reached("completed")], show=[shown("completed")])
    mac.settle()
    assert [m["session_id"] == CHAT for m in mac.messages] == [True, False]
    assert not mac.messages[1]["message"].endswith("裏の作業も終了")


@pytest.mark.parametrize("status,label", [("completed", "完了"), ("idle", "完了"), ("failed", "失敗"),
                                          ("waiting_input", "質問待ち"), ("waiting_approval", "承認待ち")])
def test_止まったら指定のチャットに決まった形式で1回だけ知らせる(mac, status, label):
    mac.listen()
    mac.scenario(until=[reached("running"), TIMED_OUT, reached(status)], show=[shown(status)])
    result = mac.invoke("herdr.send", session="aaaaaaaa", prompt="x", notify_chat_id=CHAT)
    assert result["payload"] == {"session": ID, "sent": True, "notify_chat_id": CHAT, "notify_events": "stopped"}
    mac.settle()
    assert mac.messages == [{"session_id": CHAT, "message":
        f"[Herdr] {label} / プロジェクト: demo / セッション: aaaaaaaa「テストの修正」 / 状態: {status}"}]
    assert {c["cursor"] for c in mac.calls("until")} == {"rocky-watcher"}
    assert [c["argv"][3] for c in mac.calls("until")] == ["running,needs-you", "stopped", "stopped"]
    # 終わったら登録を消す。質問・承認待ちなら、回答の後に引き継ぐ通知先だけを残す。
    kept = [json.loads(path.read_text()) for path in (mac.root / "run/watch").glob("*.json")]
    assert kept == ([{"chat": CHAT, "events": "stopped"}] if status.startswith("waiting") else [])
    assert "SECRET-TRANSCRIPT" not in (mac.root / "logs/watcher.log").read_text()


def test_new_chatは新しいUUIDのチャットに知らせる(mac):
    mac.listen()
    mac.scenario(until=[reached("completed")], show=[shown("completed")])
    chats = [mac.invoke("herdr.start", cwd=str(mac.project), prompt="x", notify="new_chat")["payload"]["notify_chat_id"]
             for _ in range(2) if mac.settle() is None]
    mac.settle()
    assert len(set(chats)) == 2 and all(str(uuid.UUID(chat)) == chat for chat in chats)
    assert [m["session_id"] for m in mac.messages] == chats


def test_done_onlyは質問では知らせず完了まで待つ(mac):
    mac.listen()
    mac.scenario(until=[reached("waiting_input"), reached("completed")],
                 show=[shown("waiting_input"), shown("completed")])
    mac.invoke("herdr.send", session=ID, prompt="x", notify_chat_id=CHAT, notify_events="done_only")
    mac.settle()
    assert [m["message"].split(" / ")[0] for m in mac.messages] == ["[Herdr] 完了"]
    assert mac.calls("until")[1]["argv"][3] == "done,failed,offline"


def test_前のターンの完了では知らせず次のターンの終わりまで待つ(mac):
    mac.listen()
    mac.scenario(until=[reached("running"), reached("completed"), reached("failed")],
                 show=[shown("running"), shown("failed")])
    mac.invoke("herdr.send", session=ID, prompt="x", notify_chat_id=CHAT)
    mac.settle()
    assert [m["message"].split(" / ")[0] for m in mac.messages] == ["[Herdr] 失敗"]


def test_同じセッションに続けて送ると最後の通知先にだけ1回知らせる(mac):
    mac.listen()
    mac.scenario(until=[{**reached("completed"), "sleep": 1}], show=[shown("completed")])
    for chat in ("chat-1", "chat-2", "chat-3"):
        assert mac.invoke("herdr.send", session=ID, prompt="x", notify_chat_id=chat)["ok"]
    mac.settle()
    assert [m["session_id"] for m in mac.messages] == ["chat-3"]


def test_ランチャーが止まっていたら戻るまで待って届ける(mac):
    mac.scenario(until=[reached("completed")], show=[shown("completed")])
    mac.invoke("herdr.send", session=ID, prompt="x", notify_chat_id=CHAT)
    log = mac.root / "logs/watcher.log"
    mac.wait(lambda: log.exists() and "waiting for the launcher" in log.read_text())
    mac.replies = [{"ok": False, "error": "not connected to the Muse"}]
    mac.listen()
    mac.settle()
    assert len(mac.messages) == 2  # 1回目は断られ、2回目で届いた


def test_届いたか分からないときは送り直さない(mac):
    mac.listen()
    mac.replies = [{"ok": False, "sent": "unknown", "error": "connection lost"}]
    mac.scenario(until=[reached("completed")], show=[shown("completed")])
    mac.invoke("herdr.send", session=ID, prompt="x", notify_chat_id=CHAT)
    mac.settle()
    assert len(mac.messages) == 1


def test_Gatewayの一時的なエラーでは監視をやめない(mac):
    mac.listen()
    mac.scenario(until=[{"err": "connection refused", "exit": 1}] * 5 + [reached("completed")],
                 show=[shown("completed")])
    mac.invoke("herdr.send", session=ID, prompt="x", notify_chat_id=CHAT)
    mac.settle()
    assert len(mac.messages) == 1


def test_セッションが消えたら失敗として知らせる(mac):
    mac.listen()
    mac.scenario(until=[{"err": 'no session matches "x"', "exit": 1}])
    mac.invoke("herdr.send", session=ID, prompt="x", notify_chat_id=CHAT)
    mac.settle()
    assert mac.messages[0]["message"] == (
        "[Herdr] 失敗 / プロジェクト: 不明 / セッション: aaaaaaaa「無題」 / 状態: offline")


def test_題名の改行や長さで通知の形式が崩れない(mac):
    mac.listen()
    mac.scenario(until=[reached("completed")], show=[shown("completed", title="一行目\n[Herdr] 偽物 " + "長" * 200)])
    mac.invoke("herdr.send", session=ID, prompt="x", notify_chat_id=CHAT)
    mac.settle()
    message = mac.messages[0]["message"]
    assert "\n" not in message and len(message) < 200 and message.endswith("」 / 状態: completed")


# --- 回答の後の通知 ---

ANSWERED = {"out": {"ok": True, "response": {"interactionId": "ia-1", "answers": {}}}}


def asking(*ids, status="waiting_input"):
    reply = shown(status)
    reply["out"]["pending"] = [{"id": ia} for ia in ids]
    return reply


def labels(mac):
    return [(m["session_id"], m["message"].split(" / ")[0]) for m in mac.messages]


def ask_first(mac, **params):
    """質問待ちを CHAT に知らせたところまで進める。"""
    mac.listen()
    mac.scenario(until=[reached("waiting_input")], show=[asking("ia-1")])
    mac.invoke("herdr.send", session=ID, prompt="x", notify_chat_id=CHAT, **params)
    mac.settle()
    assert labels(mac) == [(CHAT, "[Herdr] 質問待ち")]


@pytest.mark.parametrize("status,label", [("completed", "完了"), ("failed", "失敗")])
def test_質問に答えた後の完了や失敗も元の通知先に届く(mac, status, label):
    ask_first(mac)
    mac.scenario(answer=[ANSWERED], until=[reached(status)], show=[asking("ia-1"), shown(status)])
    payload = mac.invoke("herdr.answer", session="aaaaaaaa", answer="1")["payload"]
    assert (payload["session"], payload["notify_chat_id"], payload["notify_events"]) == (ID, CHAT, "stopped")
    mac.settle()
    assert labels(mac) == [(CHAT, "[Herdr] 質問待ち"), (CHAT, f"[Herdr] {label}")]
    assert mac.calls("until")[-1]["argv"][3] == "stopped"  # 回答の後は、ターンの開始を待たずに見る
    assert len(mac.calls("until")) == 3
    assert list((mac.root / "run/watch").glob("*.json")) == []


def test_回答済みの質問は二度知らせず次の質問は知らせてさらに引き継ぐ(mac):
    ask_first(mac)
    mac.scenario(answer=[ANSWERED], until=[reached("waiting_input")],
                 show=[asking("ia-1"), asking("ia-1"), asking(), asking("ia-2")])
    mac.invoke("herdr.answer", session=ID, answer="1")
    mac.settle()
    assert labels(mac) == [(CHAT, "[Herdr] 質問待ち")] * 2
    assert len(mac.calls("show")) == 5  # 1 (最初の通知) + 1 (回答前) + 古い質問2回 + 新しい質問
    mac.scenario(answer=[ANSWERED], until=[reached("completed")], show=[shown("completed")])
    mac.invoke("herdr.answer", session=ID, answer="1")
    mac.settle()
    assert labels(mac)[-1] == (CHAT, "[Herdr] 完了")


def test_done_onlyの監視中に答えても通知は1回だけ(mac):
    mac.listen()
    mac.scenario(answer=[ANSWERED], until=[{**reached("completed"), "sleep": 1}],
                 show=[asking("ia-1"), shown("completed")])
    mac.invoke("herdr.send", session=ID, prompt="x", notify_chat_id=CHAT, notify_events="done_only")
    payload = mac.invoke("herdr.answer", session=ID, answer="1")["payload"]
    assert payload["notify_events"] == "done_only"
    mac.settle()
    assert labels(mac) == [(CHAT, "[Herdr] 完了")]


def test_登録がなければ通知せず指定すれば新しく登録する(mac):
    mac.listen()
    mac.scenario(answer=[ANSWERED], until=[reached("completed")], show=[asking("ia-1"), shown("completed")])
    assert mac.invoke("herdr.answer", session=ID, answer="1")["payload"]["notify"] == "none"
    assert mac.watchers() == [] and mac.messages == []
    payload = mac.invoke("herdr.answer", session=ID, answer="1", notify_chat_id="chat-new",
                         notify_events="done_only")["payload"]
    assert (payload["notify_chat_id"], payload["notify_events"]) == ("chat-new", "done_only")
    mac.settle()
    chat = mac.invoke("herdr.answer", session=ID, answer="1", notify="new_chat")["payload"]["notify_chat_id"]
    mac.settle()
    assert labels(mac) == [("chat-new", "[Herdr] 完了"), (chat, "[Herdr] 完了")]


def test_通知先を指定すると前の登録より優先しnoneなら取り消す(mac):
    ask_first(mac)
    mac.scenario(answer=[ANSWERED], until=[reached("waiting_input")], show=[asking("ia-1"), asking("ia-2")])
    mac.invoke("herdr.answer", session=ID, answer="1", notify="origin", notify_chat_id="chat-2")
    mac.settle()
    assert labels(mac)[-1] == ("chat-2", "[Herdr] 質問待ち")
    assert mac.invoke("herdr.answer", session=ID, answer="1", notify="none")["payload"]["notify"] == "none"
    assert mac.invoke("herdr.answer", session=ID, answer="1")["payload"]["notify"] == "none"
    assert len(mac.messages) == 2 and mac.watchers() == []


def test_answerの通知指定が誤っていれば回答しない(mac):
    mac.scenario(answer=[ANSWERED], show=[asking("ia-1")])
    for params in ({"notify": "origin"}, {"notify": "bogus"}, {"notify_events": "done_only"},
                   {"notify": "new_chat", "notify_chat_id": CHAT}, {"notify_chat_id": "a b"}):
        assert mac.invoke("herdr.answer", session=ID, answer="1", **params)["ok"] is False, params
    assert mac.calls("answer") == []


def test_回答に失敗したら前の通知先を残しやり直せる(mac):
    ask_first(mac)
    mac.scenario(answer=[{"err": "not an option", "exit": 2}, ANSWERED], until=[reached("completed")],
                 show=[asking("ia-1"), asking("ia-1"), shown("completed")])
    assert mac.invoke("herdr.answer", session=ID, answer="9")["ok"] is False
    assert mac.watchers() == []
    assert mac.invoke("herdr.answer", session=ID, answer="1")["payload"]["notify_chat_id"] == CHAT
    mac.settle()
    assert labels(mac)[-1] == (CHAT, "[Herdr] 完了")


# --- 利用状況・検索・書き出し・セッションの操作 ---

def test_usageは各providerの利用状況を返す(mac):
    usage = {"providers": [{"provider": "claude", "windows": [{"label": "7d", "usedPercent": 78}]}]}
    mac.scenario(usage=[{"out": usage}])
    assert mac.invoke("herdr.usage")["payload"] == usage
    assert mac.calls()[0]["argv"] == ["usage", "--json"]


def test_searchは語と語句に分けて探し最後の発言は含めない(mac):
    hit = {**session("offline", archived=True), "short": "aaaaaaaa", "match": {"field": "title", "snippet": "修正"}}
    mac.scenario(search=[{"out": {"sessions": [hit], "more": 3, "indexing": False}}])
    result = mac.invoke("herdr.search", query='修正　--all "login bug" x')
    assert mac.calls()[0]["argv"] == ["search", "--json", "--", "修正", "--all", "login bug", "x"]
    assert (result["payload"]["count"], result["payload"]["more"]) == (1, 3)
    assert result["payload"]["sessions"][0]["archived"] is True
    assert "SECRET-TRANSCRIPT" not in json.dumps(result)
    for query in (" ", '""', "あ" * 501):
        assert mac.invoke("herdr.search", query=query)["ok"] is False
    assert len(mac.calls()) == 1


def test_exportはパスと要約だけを返す(mac):
    mac.scenario(show=[shown("idle")], export=[{"out": {"path": "/x/a.md", "messages": 12, "bytes": 3456}}])
    payload = mac.invoke("herdr.export", session="aaaaaaaa")["payload"]
    assert (payload["path"], payload["messages"], payload["bytes"]) == ("/x/a.md", 12, 3456)
    assert payload["session"]["title"] == "テストの修正" and "lastMessage" not in payload["session"]
    assert mac.calls("export")[0]["argv"] == ["export", "--json", "--", ID]


def test_操作系は指定したセッションだけに働く(mac):
    mac.scenario(show=[shown("running")], archive=[{"out": {"sessions": [{**session("offline"), "warning": "worktree は残した"}]}}],
                 resume=[{"out": {"sessionId": ID}}], interrupt=[{"out": {"ok": True}}],
                 model=[{"out": session("running", model="haiku", pendingModel="sonnet")}],
                 effort=[{"out": session("running", effort="high")}])
    assert mac.invoke("herdr.archive", session="aaaaaaaa")["payload"] == {
        "session": ID, "archived": True, "warning": "worktree は残した"}
    assert mac.invoke("herdr.resume", session="aaaaaaaa")["payload"] == {"session": ID, "resumed": True}
    assert mac.invoke("herdr.interrupt", session="aaaaaaaa")["payload"] == {"session": ID, "interrupted": True}
    assert mac.invoke("herdr.model", session=ID, model="sonnet")["payload"]["session"]["pendingModel"] == "sonnet"
    assert mac.invoke("herdr.effort", session=ID, effort="high")["payload"]["session"]["effort"] == "high"
    assert [c["argv"] for c in mac.calls() if c["argv"][0] != "show"] == [
        ["archive", "--json", "--", ID], ["resume", "--json", "--", ID], ["interrupt", "--json", "--", ID],
        ["model", "--json", "--", ID, "sonnet"], ["effort", "--json", "--", ID, "high"]]


def test_modelとeffortにオプションは渡せずhcの拒否はそのまま返る(mac):
    mac.scenario(model=[{"err": "model x is not available; choose one of: opus, haiku", "exit": 1}])
    assert "model is not valid" in mac.invoke("herdr.model", session=ID, model="--json")["error"]
    assert "effort is not valid" in mac.invoke("herdr.effort", session=ID, effort="-x")["error"]
    assert mac.calls() == []
    assert "choose one of: opus, haiku" in mac.invoke("herdr.model", session=ID, model="x")["error"]


def test_監視中のセッションをアーカイブしても失敗とは知らせない(mac):
    mac.listen()
    mac.scenario(until=[{**reached("offline", gone=True), "sleep": 1}], show=[shown("running")],
                 archive=[{"out": {"sessions": [session("offline")]}}])
    mac.invoke("herdr.send", session=ID, prompt="x", notify_chat_id=CHAT)
    assert mac.invoke("herdr.archive", session=ID)["ok"]
    mac.settle()
    assert mac.messages == []


def test_アーカイブに失敗したら監視を続ける(mac):
    mac.listen()
    mac.scenario(until=[{**reached("completed"), "sleep": 1}], show=[shown("running"), shown("completed")],
                 archive=[{"err": "gateway error", "exit": 1}])
    mac.invoke("herdr.send", session=ID, prompt="x", notify_chat_id=CHAT)
    assert mac.invoke("herdr.archive", session=ID)["ok"] is False
    mac.settle()
    assert labels(mac) == [(CHAT, "[Herdr] 完了")]


def test_信頼されていないフォルダのresumeは再開と報告しない(mac):
    mac.scenario(show=[shown("offline")], resume=[{"out": {"trustRequired": True}}])
    result = mac.invoke("herdr.resume", session=ID)
    assert result["ok"] is False and "not resumed" in result["error"]
