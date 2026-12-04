"""Muse Pair.app(BLEヘルパー)の代役。BLEの先にいるスマホ役を、公式SDKの鍵導出と分割で演じる。

pairMacOS と標準入出力のJSONで話す。認証情報はすべて合成値。
"""
import base64
import hashlib
import json
import os
import sys

from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.serialization import Encoding, PublicFormat
from musegadget import pairing
from musegadget.ble_framing import ChunkAssembler, encode_chunks

assembler = ChunkAssembler()


def emit(**event):
    print(json.dumps(event), flush=True)


def read():
    line = sys.stdin.readline()
    if not line:
        raise SystemExit("pairMacOS closed the pipe")
    return json.loads(line)


def write(message):
    for packet in encode_chunks(json.dumps(message).encode(), 163):
        emit(event="write", data=base64.b64encode(packet).decode())


def receive():
    while True:
        event = read()
        for packet in event.get("packets", ()):
            if (raw := assembler.feed(base64.b64decode(packet))) is not None:
                return json.loads(raw)


emit(event="ready")
assert read()["event"] == "start"
emit(event="advertising")
emit(event="subscribed")

write({"action": "get_device_info"})
info = receive()
key, nonce = ec.generate_private_key(ec.SECP256R1()), os.urandom(16)
mobile_pub = pairing.b64url_encode(key.public_key().public_bytes(Encoding.X962, PublicFormat.UncompressedPoint))
write({"action": "pairing_client_hello", "version": 5, "pairing_auth": "none", "pairing_policy": "confirm_app",
       "mobile_pub": mobile_pub, "mobile_nonce": pairing.b64url_encode(nonce)})
ready = receive()
transcript = pairing.build_transcript(
    community=True, auth_epoch=0, policy=pairing.POLICY_APP, device_id=info["device_id"], node_id=info["node_id"],
    mac=info["mac"], firmware_version=ready["firmware_version"], mobile_pub=mobile_pub,
    device_pub=ready["device_pub"], mobile_nonce=pairing.b64url_encode(nonce), device_nonce=ready["device_nonce"])
digest = hashlib.sha256(transcript.encode()).digest()
assert ready["transcript_hash"] == pairing.b64url_encode(digest)
peer = ec.EllipticCurvePublicKey.from_encoded_point(ec.SECP256R1(), pairing.b64url_decode(ready["device_pub"]))
tx, rx, session = pairing.derive_session_keys(
    key.exchange(ec.ECDH(), peer), nonce, pairing.b64url_decode(ready["device_nonce"]), digest)
session = pairing.b64url_encode(session)
assert ready["session_id"] == session
sent = received = 0


def seal(command):
    global sent
    data = AESGCM(tx).encrypt(pairing.record_nonce(0, sent), json.dumps(command).encode(),
                              pairing.record_aad(session, 0, sent))
    write({"action": "pairing_encrypted", "session_id": session, "counter": str(sent),
           "ciphertext": pairing.b64url_encode(data[:-16]), "tag": pairing.b64url_encode(data[-16:])})
    sent += 1


def unseal():
    global received
    message = receive()
    data = pairing.b64url_decode(message["ciphertext"], 16384) + pairing.b64url_decode(message["tag"])
    plain = AESGCM(rx).decrypt(pairing.record_nonce(1, received), data, pairing.record_aad(session, 1, received))
    received += 1
    return json.loads(plain)


seal({"action": "pairing_client_finished"})
confirmed = unseal()
assert confirmed["status"] == "pairing_confirmed" and confirmed["sdk_token"] == os.environ["FAKE_SDK_TOKEN"]
seal({"action": "wifi_scan"})
network = unseal()["networks"][0]["ssid"]
seal({"action": "provision_v2", "ssid": network, "password": "", "token_type": "device",
      "access_token": "synthetic-access", "refresh_token": "synthetic-refresh", "username": "synthetic-user",
      "api_url": "https://hatch-api.meta.ai", "api_url_v2": "https://api.muse.ai", "noise_host": "hatch.metaaivm.com"})
assert [unseal()["status"] for _ in range(3)] == ["wifi_connecting", "wifi_connected", "auth_ok"]
while read()["event"] != "complete":
    pass
emit(event="stopped", completed=True)
