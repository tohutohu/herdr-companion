"""hc の代役。呼び出しを calls.jsonl に残し、scenario.json の「コマンド名 → 応答の列」を順に返す(最後の応答は繰り返す)。"""
import fcntl
import json
import os
import sys
import time
from pathlib import Path

home = Path(os.environ["HOME"])
name = sys.argv[1]
stdin = sys.stdin.read()
with open(home / "hc.lock", "w") as lock:
    fcntl.flock(lock, fcntl.LOCK_EX)
    with open(home / "calls.jsonl", "a") as calls:
        calls.write(json.dumps({"argv": sys.argv[1:], "stdin": stdin, "cursor": os.environ.get("HC_CURSOR"),
                                "env": sorted(os.environ)}) + "\n")
    scenario = json.loads((home / "scenario.json").read_text())
    replies = scenario[name]
    reply = replies.pop(0) if len(replies) > 1 else replies[0]
    (home / "scenario.json").write_text(json.dumps(scenario))
time.sleep(reply.get("sleep", 0))
print(reply["out"] if isinstance(reply.get("out"), str) else json.dumps(reply.get("out", {})))
print(reply.get("err", ""), file=sys.stderr)
sys.exit(reply.get("exit", 0))
