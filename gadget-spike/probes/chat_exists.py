"""chat_exists.py CHAT_ID: 稼働中のランチャー経由でサイドチャットを購読し、存在と最近のイベントを表示する。"""
import json, socket, sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import herdr_gadget
with socket.socket(socket.AF_UNIX) as s:
    s.settimeout(8); s.connect(herdr_gadget.environment()["MUSEGADGET_SOCKET"])
    s.sendall(json.dumps({"op": "subscribe_chat", "session_id": sys.argv[1]}).encode() + b"\n")
    lines = s.makefile("rb")
    try:
        while line := lines.readline():
            print(json.dumps(json.loads(line), ensure_ascii=False)[:600])
    except TimeoutError:
        pass
