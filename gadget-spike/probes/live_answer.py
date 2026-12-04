"""実地テスト: mode の拒否と、質問待ち通知 → herdr.answer → 完了通知 の流れ。実セッションを1つ使う。

live_start.py と同じく、稼働中のランチャーとは別プロセスで Service.run_command を呼ぶ。通知は稼働中のランチャーを通る。
"""
import json, logging, sys, time
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import herdr_gadget
logging.basicConfig(level=logging.WARNING)
herdr_gadget.os.environ.update(herdr_gadget.environment())
service = herdr_gadget.build_service()
CWD = str(herdr_gadget.ROOT.parent)
def call(name, **params):
    result = service.run_command(name, params)
    print(time.strftime("%H:%M:%S"), f"$ {name} {json.dumps(params, ensure_ascii=False)}\n  {json.dumps(result, ensure_ascii=False)[:1200]}", flush=True)
    return result
for provider, mode in (("claude", "bypassPermissions"), ("dsh", "danger-full-access")):
    assert not call("herdr.start", cwd=CWD, prompt="x", notify="none", provider=provider, mode=mode)["ok"]
started = call("herdr.start", cwd=CWD, model="haiku", mode="auto", notify="new_chat", prompt=(
    "通知の接続テストです。まず AskUserQuestion ツールで「好きな色は?」を選択肢「赤」「青」で1回だけ質問してください。"
    "回答を受け取ったら、ほかのツールは使わず「選ばれた色: 」に続けて色だけを答えて終わってください。"))["payload"]
session = started["session"]
record = herdr_gadget.ROOT / "run/watch" / f"{session}.json"
def wait(condition, what):
    deadline = time.time() + 180
    while not condition():
        assert time.time() < deadline, what
        time.sleep(0.3)
wait(lambda: not record.exists() or "token" not in json.loads(record.read_text()), "質問待ちの通知")
print(time.strftime("%H:%M:%S"), "登録簿:", record.read_text() if record.exists() else "(なし)")
answered = call("herdr.answer", session=session.split(":")[1][:8], answer="青")
wait(lambda: not record.exists(), "完了の通知")
time.sleep(6)
call("herdr.show", session=session)
print(*[l for l in (herdr_gadget.ROOT / "logs/watcher.log").read_text().splitlines() if session in l], sep="\n")
