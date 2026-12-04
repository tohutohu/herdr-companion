"""run_for.py SECONDS CMD...: 指定秒数後に SIGTERM を送り、出力と終了コードを表示する。"""
import subprocess, sys
p = subprocess.Popen(sys.argv[2:], stdout=sys.stdout, stderr=subprocess.STDOUT)
try:
    print(f"exit={p.wait(float(sys.argv[1]))}", flush=True)
except subprocess.TimeoutExpired:
    p.terminate()
    print(f"(running after {sys.argv[1]}s -> SIGTERM) exit={p.wait(15)}", flush=True)
