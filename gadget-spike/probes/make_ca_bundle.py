"""システムの cert.pem から musegadget.tls.DISTRUSTED_ROOTS だけを除いたバンドルを作る(追加はしない)。"""
import re, ssl, sys
from musegadget import tls
src, dst = sys.argv[1:3]
pems = re.findall(r"-----BEGIN CERTIFICATE-----.*?-----END CERTIFICATE-----", open(src).read(), re.S)
keep = []
for pem in pems:
    name = tls.distrusted_name(ssl.PEM_cert_to_DER_cert(pem))
    print("removed:", name) if name else keep.append(pem)
open(dst, "w").write("\n".join(keep) + "\n")
print(f"{len(pems)} -> {len(keep)} certificates")
