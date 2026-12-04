"""ヘルパーを起動して ready を受け取り、stop で終える。start を送らないので Bluetooth は使わない。"""
import subprocess, sys
p = subprocess.run([sys.argv[1]], input=b'{"event":"stop"}\n', capture_output=True, timeout=20)
print(p.stdout.decode().strip()); print("exit", p.returncode)
