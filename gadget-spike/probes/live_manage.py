"""実地テスト: Phase 5 の8コマンド。操作系は使い捨てのセッション1つで往復させ、最後にアーカイブする。"""
import json, logging, sys, time
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import herdr_gadget
logging.basicConfig(level=logging.WARNING)
herdr_gadget.os.environ.update(herdr_gadget.environment())
service = herdr_gadget.build_service()
def call(name, limit=420, **params):
    result = service.run_command(name, params)
    print(time.strftime("%H:%M:%S"), f"$ {name} {json.dumps(params, ensure_ascii=False)}\n  {json.dumps(result, ensure_ascii=False)[:limit]}", flush=True)
    return result
def good(name, **params):
    result = call(name, **params)
    assert result["ok"], result
    return result["payload"]
def state(ref):
    return service.run_command("herdr.show", {"session": ref})["payload"]["session"]
def wait(check, what, seconds=90):
    deadline = time.time() + seconds
    while not check(state(session)):
        assert time.time() < deadline, f"{what}: {state(session)}"
        time.sleep(1)
    s = state(session)
    print("  →", what, {k: s.get(k) for k in ("status", "archived", "model", "effort", "pendingModel", "pendingEffort")}, flush=True)

def ask(prompt, word, what="返答"):
    """短いターンは実行中を見逃すので、新しい報告が出たことで終わりを知る。"""
    def report():
        return service.run_command("herdr.show", {"session": session})["payload"]["last_report"]
    before = report()
    good("herdr.send", session=short, prompt=prompt, notify="none")
    deadline = time.time() + 90
    while report() == before or state(session)["status"] == "running":
        assert time.time() < deadline, what
        time.sleep(1)
    print("  →", what, json.dumps(report(), ensure_ascii=False)[:300], flush=True)
    assert word in json.dumps(report(), ensure_ascii=False)

assert good("herdr.usage")["providers"]
assert good("herdr.search", query="Muse Gadget")["count"] >= 1
session = good("herdr.start", cwd=str(herdr_gadget.ROOT.parent), model="haiku", mode="auto", notify="none",
               prompt="操作テスト用の使い捨てセッションです。ツールは使わず、架空の町の歴史を6000字以上で書いてください。")["session"]
short = session.split(":")[1][:8]
try:
    wait(lambda s: s["status"] == "running", "実行中")
    time.sleep(4)
    assert state(session)["status"] == "running"
    good("herdr.interrupt", session=short)
    wait(lambda s: s["status"] != "running", "中断された")
    before = state(session)
    for kind, new, back in (("model", "sonnet", "haiku"), ("effort", "low", before.get("effort") or "medium")):
        pending = "pending" + kind.capitalize()
        for value in (new, back):
            good(f"herdr.{kind}", session=short, **{kind: value})
            wait(lambda s: value in (s.get(pending) or s.get(kind) or ""), f"{kind} = {value}")
        assert not call(f"herdr.{kind}", session=short, **{kind: "no-such-value"})["ok"]
    # 変えた設定が次のターンで実際に使われ、戻せることを見る。
    for model, effort, word in (("sonnet", "low", "変更後"), ("haiku", "medium", "再開前")):
        good("herdr.model", session=short, model=model)
        good("herdr.effort", session=short, effort=effort)
        ask(f"ツールは使わず「{word}」とだけ答えてください。", word)
        wait(lambda s: model in (s.get("model") or "") and s.get("effort") == effort, f"{model} / {effort} で答えた")
    written = good("herdr.export", session=short)
    path = Path(written["path"])
    print("  → ファイル:", path.stat().st_size, "bytes、「再開前」を含む:", "再開前" in path.read_text())
    assert path.stat().st_size == written["bytes"]
    good("herdr.archive", session=short)
    wait(lambda s: s.get("archived"), "アーカイブ済み")
    good("herdr.resume", session=short)
    wait(lambda s: not s.get("archived") and s["status"] != "offline", "再開済み")
    ask("直前にあなたが答えた言葉を、ツールを使わずそのまま答えてください。", "再開前", "再開後の返答")
finally:
    call("herdr.archive", session=session)
