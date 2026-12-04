"""実地テスト: 短い実セッションを herdr.start で始め、new_chat への通知が届くまでを確かめる。

稼働中のランチャーとは別プロセスで、同じ Service.run_command を呼ぶ。通知は稼働中のランチャーのソケットを通る。
"""
import json, logging, re, socket, sys, time
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import herdr_gadget
from musegadget import config
logging.basicConfig(level=logging.WARNING)
herdr_gadget.os.environ.update(herdr_gadget.environment())
service = herdr_gadget.build_service()
def call(name, **params):
    result = service.run_command(name, params)
    print(f"$ {name} {json.dumps(params, ensure_ascii=False)}\n{json.dumps(result, ensure_ascii=False)[:900]}", flush=True)
    return result
call("herdr.start", cwd="/tmp", prompt="x", notify="none")
call("herdr.start", cwd=str(herdr_gadget.ROOT.parent), prompt="x")
started = call("herdr.start", cwd=str(herdr_gadget.ROOT.parent), model="haiku", notify="new_chat",
               prompt="接続テストです。ツールは使わず「テスト完了」とだけ返してください。")["payload"]
record = herdr_gadget.ROOT / "run/watch" / f"{started['session']}.json"
deadline = time.time() + 180
while record.exists() and time.time() < deadline:
    time.sleep(1)
time.sleep(8)
print(*[l for l in (herdr_gadget.ROOT / "logs/watcher.log").read_text().splitlines() if started["session"] in l], sep="\n")
call("herdr.read", session=started["session"])
# 新しいサイドチャットを購読し、通知がそこにあることを見る
with socket.socket(socket.AF_UNIX) as s:
    s.settimeout(20); s.connect(str(config.socket_path()))
    s.sendall(json.dumps({"op": "subscribe_chat", "session_id": started["notify_chat_id"]}).encode() + b"\n")
    lines = s.makefile("rb")
    try:
        for _ in range(40):
            line = lines.readline()
            if not line: break
            text = json.dumps(json.loads(line), ensure_ascii=False)
            if "[Herdr]" in text or '"ready"' in text or '"error"' in text:
                print("chat:", text[:700], flush=True)
    except TimeoutError:
        print("(購読は20秒で終了)")
print("session", started["session"])
