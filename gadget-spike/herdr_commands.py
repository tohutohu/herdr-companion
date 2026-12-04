"""herdr.* コマンドの本体と、セッションの停止を Muse に知らせるウォッチャー。

    herdr_commands.py list|show|read|answer|start|send   標準入力のJSONを受け取り、JSONを返す(commands.d から呼ばれる)
    herdr_commands.py watch SESSION TOKEN                start / send が裏で起動するウォッチャー
"""

from __future__ import annotations

import contextlib
import fcntl
import json
import logging
import os
import re
import subprocess
import sys
import time
import uuid
from pathlib import Path

import herdr_gadget

ROOT = herdr_gadget.ROOT
HOME = Path.home()
HC = HOME / ".local/bin/hc"
WORKSPACE = HOME / "workspace"
WATCH_DIR = ROOT / "run/watch"
LOG_FILE = ROOT / "logs/watcher.log"

MAX_PROMPT_CHARS = 20_000
MAX_ANSWER_CHARS = 2_000
# SDK は結果をJSON文字列にした大きさで切るので、それより小さく収める。
MAX_RESULT_BYTES = 80 * 1024
HC_TIMEOUT_S = 185  # hc の HTTP タイムアウト(3分)より少し長く

STATUSES = ("running", "waiting_input", "waiting_approval", "completed", "idle", "failed", "offline")
LABELS = {"waiting_input": "質問待ち", "waiting_approval": "承認待ち", "completed": "完了", "idle": "完了",
          "failed": "失敗", "offline": "失敗"}
FINISHED = ("completed", "idle", "failed", "offline")
# notify_events → (hc until --for, 通知する状態)
EVENTS = {"stopped": ("stopped", tuple(LABELS)), "done_only": ("done,failed,offline", FINISHED)}

UNTIL_TIMEOUT_S = 120
TURN_START_S = 30      # 送った指示のターンが始まるのを待つ上限
CONFIRM_S = 5          # 終わったように見えてから、次のターンが始まらないことを確かめる間隔
RETRY_S = 15
MISSING_LIMIT = 20     # セッションが見つからない状態がこの回数続いたら、失敗として知らせる
WATCH_LIMIT_S = 7 * 24 * 3600
DELIVERY_LIMIT_S = 24 * 3600

SESSION_RE = re.compile(r"[A-Za-z0-9][A-Za-z0-9:_.-]{0,199}")
OPTION_RE = re.compile(r"[A-Za-z0-9][A-Za-z0-9:_./\[\]-]{0,99}")
CHAT_RE = re.compile(r"[A-Za-z0-9-]{1,64}")

log = logging.getLogger("herdr_watcher")


class CommandError(Exception):
    """Muse にそのまま返す、1行のエラー。"""


# --- hc ---------------------------------------------------------------------

def hc(*args: str, stdin: str = "", cursor: str = "rocky", timeout: float = HC_TIMEOUT_S):
    """hc を実行する。カーソルはこのガジェット専用にし、ユーザーやエージェントの既読を動かさない。"""
    env = {"HOME": str(HOME), "PATH": "/usr/bin:/bin:/usr/sbin:/sbin", "LANG": "en_US.UTF-8", "HC_CURSOR": cursor}
    try:
        return subprocess.run([str(HC), *args], input=stdin, env=env, cwd=HOME, text=True, encoding="utf-8",
                              errors="replace", capture_output=True, timeout=timeout)
    except subprocess.TimeoutExpired:
        raise CommandError(f"hc {args[0]} timed out; it may still have taken effect, check herdr.list") from None
    except OSError as exc:
        raise CommandError(f"could not run hc: {exc.strerror}") from None


def hc_text(*args: str, **options) -> str:
    result = hc(*args, **options)
    if result.returncode != 0:
        raise CommandError(one_line(result.stderr or result.stdout) or f"hc {args[0]} failed")
    return result.stdout


def hc_json(*args: str, **options) -> dict:
    output = hc_text(args[0], "--json", *args[1:], **options)
    try:
        value = json.loads(output)
    except ValueError:
        value = None
    if not isinstance(value, dict):
        raise CommandError(f"hc {args[0]} returned unexpected output")
    return value


# --- 入力と出力 -------------------------------------------------------------

def one_line(text: str) -> str:
    return " ".join("".join(ch if ch.isprintable() else " " for ch in text).split())


def clip(text: str, limit: int) -> str:
    return text if len(text) <= limit else text[:limit - 1] + "…"


def matched(params: dict, name: str, pattern: re.Pattern) -> str:
    if not pattern.fullmatch(params[name]):
        raise CommandError(f"{name} is not valid")
    return params[name]


def text_param(params: dict, name: str, limit: int) -> str:
    text = params[name]
    if not text.strip():
        raise CommandError(f"{name} is empty")
    if len(text) > limit:
        raise CommandError(f"{name} is {len(text)} characters; the limit is {limit}")
    return text


def one_of(params: dict, name: str, values, default: str) -> str:
    value = params.get(name, default)
    if value not in values:
        raise CommandError(f"{name} must be one of: {', '.join(values)}")
    return value


def allowed_cwd(value: str) -> str:
    """シンボリックリンクと .. を解決したうえで、~/workspace の下のフォルダだけを通す。"""
    if not os.path.isabs(value):
        raise CommandError("cwd must be an absolute path")
    try:
        path = Path(value).resolve(strict=True)
    except (OSError, ValueError):
        raise CommandError("cwd does not exist") from None
    if WORKSPACE.resolve() not in path.parents:
        raise CommandError(f"cwd must be a folder under {WORKSPACE}")
    if not path.is_dir():
        raise CommandError("cwd is not a folder")
    return str(path)


def result_size(value: dict) -> int:
    return len(json.dumps(json.dumps(value, ensure_ascii=False)))


def fit(value: dict) -> dict:
    """結果が大きすぎるとき、長い文字列から順に短くする。"""
    def shorten(item, limit):
        if isinstance(item, str):
            return clip(item, limit)
        if isinstance(item, list):
            return [shorten(entry, limit) for entry in item]
        if isinstance(item, dict):
            return {key: shorten(entry, limit) for key, entry in item.items()}
        return item

    for limit in (8000, 4000, 2000, 1000, 400, 150):
        if result_size(value) <= MAX_RESULT_BYTES:
            return value
        value = {**shorten(value, limit), "truncated": True}
    if result_size(value) > MAX_RESULT_BYTES:
        raise CommandError("the result is too large")
    return value


def summary(session: dict) -> dict:
    keys = ("id", "short", "provider", "project", "title", "cwd", "status", "updatedAt", "model", "effort", "mode")
    return {key: session[key] for key in keys if key in session}


# --- 即時系 -----------------------------------------------------------------

def cmd_list(params: dict) -> dict:
    status = one_of(params, "status", STATUSES, "") if "status" in params else None
    sessions = hc_json("ls", *(["--all"] if status == "offline" else []))["sessions"]
    rows = [summary(s) for s in sessions if status in (None, s.get("status"))]
    return {"count": len(rows), "sessions": rows}


def cmd_show(params: dict) -> dict:
    shown = hc_json("show", "--", matched(params, "session", SESSION_RE))
    report = shown.get("lastReport") or {}
    texts = [b["text"] for b in report.get("blocks", []) if b.get("type") == "text" and b.get("text")]
    return {"session": summary(shown["session"]), "pending": shown.get("pending") or [],
            "last_report": "\n\n".join(texts)}


def cmd_read(params: dict) -> dict:
    # --json は初回に全文を返すので、件数と長さを絞るテキスト出力を使う。
    text = hc_text("read", "--", matched(params, "session", SESSION_RE))
    result = {"text": text}
    while result_size(result) > MAX_RESULT_BYTES:  # 新しい側を残す
        result = {"text": result["text"][len(result["text"]) // 5 + 1:], "truncated": True}
    return result


def cmd_answer(params: dict) -> dict:
    session = matched(params, "session", SESSION_RE)
    answer = text_param(params, "answer", MAX_ANSWER_CHARS)
    lines = [line.strip() for line in answer.splitlines() if line.strip()]
    # 質問が複数あるときは、1行に1つの「q1=2」を別々の引数で渡す。
    args = lines if len(lines) > 1 and all(re.match(r"[^\s=]+=", line) for line in lines) else [answer]
    return {"session": session, "answered": True, "response": hc_json("answer", "--", session, *args).get("response")}


# --- 開始系 -----------------------------------------------------------------

def notify_target(params: dict) -> tuple[str | None, str]:
    """(通知先のチャットID。通知しないなら None, notify_events)。指示を送る前に確かめる。"""
    notify = one_of(params, "notify", ("none", "origin", "new_chat"), "origin")
    events = one_of(params, "notify_events", tuple(EVENTS), "stopped")
    if notify == "origin":
        if "notify_chat_id" not in params:
            raise CommandError('notify "origin" needs notify_chat_id; pass it, or set notify to "new_chat" or "none". '
                               "Nothing was sent")
        return matched(params, "notify_chat_id", CHAT_RE), events
    if "notify_chat_id" in params:
        raise CommandError('notify_chat_id is only for notify "origin". Nothing was sent')
    return (str(uuid.uuid4()) if notify == "new_chat" else None), events


def with_watcher(result: dict, session: str, chat: str | None, events: str) -> dict:
    if chat is None:
        return {**result, "notify": "none"}
    try:
        start_watcher(session, chat, events)
    except OSError as exc:
        # 指示はもう届いている。エラーにすると Muse が同じ指示を送り直してしまう。
        return {**result, "notify": "failed", "warning": f"no notification will come: {exc.strerror}"}
    return {**result, "notify_chat_id": chat, "notify_events": events}


def cmd_start(params: dict) -> dict:
    cwd = allowed_cwd(params["cwd"])
    prompt = text_param(params, "prompt", MAX_PROMPT_CHARS)
    chat, events = notify_target(params)
    options = ["--cwd", cwd]
    if "provider" in params:
        options += ["--provider", one_of(params, "provider", ("claude", "codex", "dsh"), "claude")]
    for name in ("model", "effort", "mode"):
        if name in params:
            options += [f"--{name}", matched(params, name, OPTION_RE)]
    if params.get("worktree"):
        options.append("--worktree")
    started = hc_json("start", *options, "--", "-", stdin=prompt)
    session = started.get("sessionId")
    if not session:
        raise CommandError(one_line(started.get("warning") or "") or "hc start returned no session id; check herdr.list")
    result = {"session": session, "started": True}
    if started.get("warning"):
        result["warning"] = started["warning"]
    return with_watcher(result, session, chat, events)


def cmd_send(params: dict) -> dict:
    ref = matched(params, "session", SESSION_RE)
    prompt = text_param(params, "prompt", MAX_PROMPT_CHARS)
    chat, events = notify_target(params)
    session = hc_json("send", "--", ref, "-", stdin=prompt).get("session") or ref
    return with_watcher({"session": session, "sent": True}, session, chat, events)


# --- 登録簿: セッションごとに1件。最後の登録だけが有効 ----------------------

def record_path(session: str) -> Path:
    if not SESSION_RE.fullmatch(session):
        raise ValueError("invalid session id")
    return WATCH_DIR / f"{session}.json"


@contextlib.contextmanager
def registry():
    WATCH_DIR.mkdir(mode=0o700, parents=True, exist_ok=True)
    with open(WATCH_DIR / ".lock", "w") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        yield


def load_record(session: str, token: str) -> dict | None:
    """この token の登録。新しい登録に置き換わったか、通知済みなら None。"""
    try:
        record = json.loads(record_path(session).read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None
    return record if record.get("token") == token else None


def claim(session: str, token: str) -> dict | None:
    """通知する権利を1回だけ取る。登録を消すので、ほかのウォッチャーは通知できない。"""
    with registry():
        record = load_record(session, token)
        if record is not None:
            record_path(session).unlink()
        return record


def start_watcher(session: str, chat: str, events: str) -> None:
    token = uuid.uuid4().hex
    with registry():
        path = record_path(session)
        temporary = path.with_suffix(".tmp")
        temporary.write_text(json.dumps({"token": token, "chat": chat, "events": events}), encoding="utf-8")
        os.replace(temporary, path)
    try:
        LOG_FILE.parent.mkdir(parents=True, exist_ok=True)
        with open(LOG_FILE, "a") as output:
            # 別セッションにし、パイプも引き継がない。コマンドやランチャーが終わっても動き続ける。
            subprocess.Popen([sys.executable, str(Path(__file__).resolve()), "watch", session, token],
                             stdin=subprocess.DEVNULL, stdout=output, stderr=output, cwd=ROOT,
                             env={**os.environ, **herdr_gadget.environment(ROOT)}, start_new_session=True)
    except OSError:
        claim(session, token)
        raise


# --- ウォッチャー -----------------------------------------------------------

def until(session: str, states: str, timeout_s: int) -> dict | None:
    """hc until の1行。時間切れなら None。"""
    result = hc("until", "--json", "--for", states, "--timeout", f"{timeout_s}s", "--", session,
                cursor="rocky-watcher", timeout=timeout_s + 60)
    if result.returncode == 3:
        return None
    if result.returncode != 0:
        raise CommandError(one_line(result.stderr) or "hc until failed")
    try:
        return json.loads(result.stdout)["sessions"][0]
    except (ValueError, KeyError, IndexError):
        raise CommandError("hc until returned unexpected output") from None


def wait_for_stop(session: str, token: str, events: str) -> dict | None:
    """通知すべき状態になったセッション(short つき)。登録が無効になったら None。"""
    states, wanted = EVENTS[events]
    deadline = time.time() + WATCH_LIMIT_S
    missing, turn_seen = 0, False
    while load_record(session, token) is not None:
        if time.time() > deadline:
            log.warning("%s: giving up after %d days", session, WATCH_LIMIT_S // 86400)
            claim(session, token)
            return None
        try:
            if not turn_seen:
                # 送った直後は、前のターンの「完了」や「失敗」がまだ見えていることがある。
                until(session, "running,needs-you", TURN_START_S)
                turn_seen = True
            row = until(session, states, UNTIL_TIMEOUT_S)
            missing = 0
            if row is None:
                continue
            if row.get("gone"):
                return {**row["session"], "short": row["short"], "status": "offline"}
            if row["session"]["status"] in FINISHED:
                # 順番待ちの指示があれば、すぐ次のターンが始まる。
                time.sleep(CONFIRM_S)
            shown = hc_json("show", "--", session)["session"]
            if shown["status"] in wanted:
                return {**shown, "short": row["short"]}
        except CommandError as exc:
            log.warning("%s: %s", session, exc)
            missing = missing + 1 if "no session matches" in str(exc) else 0
            if missing >= MISSING_LIMIT:
                return {"status": "offline"}
            time.sleep(RETRY_S)
    log.info("%s: replaced by a newer watcher", session)
    return None


def notification(session: str, state: dict) -> str:
    short = state.get("short") or session.split(":")[-1][:8]
    title = clip(one_line(state.get("title") or "無題"), 60)
    project = clip(one_line(state.get("project") or "不明"), 60)
    return (f"[Herdr] {LABELS[state['status']]} / プロジェクト: {project} / "
            f"セッション: {short}「{title}」 / 状態: {state['status']}")


# 送信前に断られたと分かるものだけ。それ以外は届いた可能性があるので、二重通知を避けて送り直さない。
NOT_SENT = ("not connected to the Muse", "session is not connected", "[Errno 2]", "[Errno 61]")


def deliver(message: str, chat: str) -> bool:
    deadline = time.time() + DELIVERY_LIMIT_S
    waiting = False
    while True:
        try:
            result = subprocess.run(
                [sys.executable, "-c", "import sys; from musegadget.cli import main; sys.exit(main(sys.argv[1:]))",
                 "send-user-msg", "--session-id", chat, "--", message],
                env={**os.environ, **herdr_gadget.environment(ROOT)},
                capture_output=True, text=True, timeout=120)
        except subprocess.TimeoutExpired:
            log.error("sending timed out; it may have been delivered, so not sending again")
            return False
        if result.returncode == 0:
            return True
        reason = one_line(result.stderr)
        if not any(text in reason for text in NOT_SENT) or time.time() > deadline:
            log.error("not sending again: %s", reason)
            return False
        if not waiting:
            log.warning("waiting for the launcher: %s", reason)
            waiting = True
        time.sleep(RETRY_S)


def watch(session: str, token: str) -> int:
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(process)d %(levelname)s %(message)s")
    record = load_record(session, token)
    if record is None:
        return 0
    log.info("%s: watching for %s, chat %s", session, record["events"], record["chat"])
    state = wait_for_stop(session, token, record["events"])
    if state is None or claim(session, token) is None:
        return 0
    if deliver(notification(session, state), record["chat"]):
        log.info("%s: notified chat %s of %s", session, record["chat"], state["status"])
        return 0
    return 1


COMMANDS = {"list": cmd_list, "show": cmd_show, "read": cmd_read, "answer": cmd_answer,
            "start": cmd_start, "send": cmd_send}


def main(argv: list[str]) -> int:
    if len(argv) == 3 and argv[0] == "watch":
        return watch(argv[1], argv[2])
    if len(argv) != 1 or argv[0] not in COMMANDS:
        print(__doc__, file=sys.stderr)
        return 2
    try:
        print(json.dumps(fit(COMMANDS[argv[0]](json.loads(sys.stdin.read() or "{}"))), ensure_ascii=False))
        return 0
    except CommandError as exc:
        print(clip(str(exc), 480), file=sys.stderr)  # SDK は標準エラーの最後の行だけを返す
        return 1


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
