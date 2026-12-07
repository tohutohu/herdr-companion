"""herdr.* コマンドの本体と、セッションの停止を Muse に知らせるウォッチャー。

    herdr_commands.py NAME                  herdr.NAME の本体。標準入力のJSONを受け取り、JSONを返す(commands.d から呼ばれる)
    herdr_commands.py watch SESSION TOKEN   start / send / answer が裏で起動するウォッチャー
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
MAX_QUERY_CHARS = 500
# SDK は結果をJSON文字列にした大きさで切るので、それより小さく収める。
MAX_RESULT_BYTES = 80 * 1024
HC_TIMEOUT_S = 185  # hc の HTTP タイムアウト(3分)より少し長く

STATUSES = ("running", "waiting_input", "waiting_approval", "completed", "idle", "failed", "offline")
LABELS = {"waiting_input": "質問待ち", "waiting_approval": "承認待ち", "completed": "完了", "idle": "完了",
          "failed": "失敗", "offline": "失敗"}
FINISHED = ("completed", "idle", "failed", "offline")
# notify_events → (hc until --for, 通知する状態)
EVENTS = {"stopped": ("stopped", tuple(LABELS)), "done_only": ("done,failed,offline", FINISHED)}

# Muse が herdr.start で指定できる mode。権限確認を完全に省くものは入れない(分類の理由は REPORT.md の Phase 4)。
# 許可するものを並べるので、Gateway に増えた mode は、ここに足すまで使えない。
MODES = {
    "claude": ("manual", "plan", "acceptEdits", "auto", "dontAsk"),  # 禁止: bypassPermissions
    "codex": ("default", "plan"),
    "dsh": ("read-only", "workspace-write"),                         # 禁止: danger-full-access
}

UNTIL_TIMEOUT_S = 120
TURN_START_S = 30      # 送った指示のターンが始まるのを待つ上限
CONFIRM_S = 5          # 終わったように見えてから、次のターンが始まらないことを確かめる間隔
RETRY_S = 15
STALE_POLL_S = 1
STALE_LIMIT_S = 60     # 回答済みの質問が「質問待ち」に見え続けても、これを過ぎたら知らせる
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
    keys = ("id", "short", "provider", "project", "title", "cwd", "status", "archived", "updatedAt", "model", "effort",
            "mode", "pendingModel", "pendingEffort", "settingsApply")
    row = {key: session[key] for key in keys if key in session}
    if session.get("background"):
        # status とは別に、裏で動かし続けている作業(サブエージェントやコマンド)。終わると次のターンが自動で始まる。
        row["background"] = [{"kind": task.get("kind", "other"), "description": background_text(task, 200),
                              **({"startedAt": task["startedAt"]} if task.get("startedAt") else {})}
                             for task in session["background"]]
    return row


def background_text(task: dict, limit: int) -> str:
    return clip(one_line(task.get("description") or ""), limit)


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
    matched(params, "session", SESSION_RE)
    answer = text_param(params, "answer", MAX_ANSWER_CHARS)
    explicit = explicit_target(params)
    session = full_id(params)
    target = explicit or inherited_target(params, session)
    lines = [line.strip() for line in answer.splitlines() if line.strip()]
    # 質問が複数あるときは、1行に1つの「q1=2」を別々の引数で渡す。
    args = lines if len(lines) > 1 and all(re.match(r"[^\s=]+=", line) for line in lines) else [answer]
    response = hc_json("answer", "--", session, *args).get("response") or {}
    result = {"session": session, "answered": True, "response": response}
    chat, events = target
    if chat is None:
        if explicit:
            forget(session)  # notify "none" は、前の通知先も取り消す
        return {**result, "notify": "none"}
    return with_watcher(result, session, chat, events, answered=response.get("interactionId"))


def explicit_target(params: dict) -> tuple[str | None, str] | None:
    """answer で通知先が指定されていればそれ。なければ None(前の登録を引き継ぐ)。"""
    return notify_target(params) if "notify" in params or "notify_chat_id" in params else None


def inherited_target(params: dict, session: str) -> tuple[str | None, str]:
    """このセッションの前の通知先。notify_events だけ変えることもできる。登録がなければ通知しない。"""
    with registry():
        record = read_record(session)
    if record is None:
        if "notify_events" in params:
            raise CommandError("this session has no notification to continue; pass notify_chat_id, or set notify to "
                               '"new_chat". Nothing was answered')
        return None, "stopped"
    return record["chat"], one_of(params, "notify_events", tuple(EVENTS), record["events"])


def full_id(params: dict) -> str:
    """前方一致で指定されたセッションの完全なID。登録簿はこれで引く。"""
    return hc_json("show", "--", matched(params, "session", SESSION_RE))["session"]["id"]


def cmd_usage(params: dict) -> dict:
    return hc_json("usage")


def cmd_search(params: dict) -> dict:
    query = text_param(params, "query", MAX_QUERY_CHARS)
    # 空白で区切った語をすべて含むもの。"..." の中は1つの語句として扱う。
    words = [phrase or word for phrase, word in re.findall(r'"([^"]+)"|([^\s"]+)', query)]
    if not any(word.strip() for word in words):
        raise CommandError("query has no words")
    found = hc_json("search", "--", *words)
    rows = [{**summary(s), **({"match": s["match"]} if s.get("match") else {})} for s in found["sessions"]]
    return {"count": len(rows), "more": found.get("more", 0), "indexing": found.get("indexing", False),
            "sessions": rows}


def cmd_export(params: dict) -> dict:
    session = hc_json("show", "--", matched(params, "session", SESSION_RE))["session"]
    written = hc_json("export", "--", session["id"])
    return {"path": written["path"], "messages": written["messages"], "bytes": written["bytes"],
            "session": summary(session)}


# --- セッションの操作 -------------------------------------------------------

def cmd_archive(params: dict) -> dict:
    session = full_id(params)
    # 監視を先に取り消す。残すと、頼まれて止めたことを「失敗」と知らせてしまう。
    with registry():
        record = read_record(session)
        record_path(session).unlink(missing_ok=True)
    try:
        archived = hc_json("archive", "--", session).get("sessions") or [{}]
    except CommandError:
        if record and "token" in record:
            start_watcher(session, record["chat"], record["events"], record.get("answered"))
        elif record:
            with registry():
                write_record(session, record)
        raise
    result = {"session": session, "archived": True}
    if archived[0].get("warning"):
        result["warning"] = archived[0]["warning"]
    return result


def cmd_resume(params: dict) -> dict:
    session = full_id(params)
    resumed = hc_json("resume", "--", session)
    if resumed.get("trustRequired"):
        raise CommandError("not resumed: the agent was never trusted in this folder")
    result = {"session": resumed.get("sessionId") or session, "resumed": True}
    if resumed.get("warning"):
        result["warning"] = resumed["warning"]
    return result


def cmd_interrupt(params: dict) -> dict:
    session = full_id(params)
    hc_json("interrupt", "--", session)
    return {"session": session, "interrupted": True}


def cmd_model(params: dict) -> dict:
    ref = matched(params, "session", SESSION_RE)
    return {"session": summary(hc_json("model", "--", ref, matched(params, "model", OPTION_RE)))}


def cmd_effort(params: dict) -> dict:
    ref = matched(params, "session", SESSION_RE)
    return {"session": summary(hc_json("effort", "--", ref, matched(params, "effort", OPTION_RE)))}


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


def with_watcher(result: dict, session: str, chat: str | None, events: str, answered: str | None = None) -> dict:
    if chat is None:
        return {**result, "notify": "none"}
    try:
        start_watcher(session, chat, events, answered)
    except OSError as exc:
        # 指示はもう届いている。エラーにすると Muse が同じ指示を送り直してしまう。
        return {**result, "notify": "failed", "warning": f"no notification will come: {exc.strerror}"}
    return {**result, "notify_chat_id": chat, "notify_events": events}


def allowed_mode(provider: str, mode: str) -> str:
    if mode not in MODES[provider]:
        raise CommandError(f"mode {clip(one_line(mode), 40)!r} is not allowed from Muse for {provider}; "
                           f"use one of: {', '.join(MODES[provider])}. Nothing was started")
    return mode


def cmd_start(params: dict) -> dict:
    cwd = allowed_cwd(params["cwd"])
    prompt = text_param(params, "prompt", MAX_PROMPT_CHARS)
    chat, events = notify_target(params)
    options = ["--cwd", cwd]
    provider = one_of(params, "provider", tuple(MODES), "claude")
    options += ["--provider", provider]
    if "mode" in params:
        options += ["--mode", allowed_mode(provider, params["mode"])]
    for name in ("model", "effort"):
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


def read_record(session: str) -> dict | None:
    try:
        return json.loads(record_path(session).read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None


def write_record(session: str, record: dict) -> None:
    path = record_path(session)
    temporary = path.with_suffix(".tmp")
    temporary.write_text(json.dumps(record), encoding="utf-8")
    os.replace(temporary, path)


def load_record(session: str, token: str) -> dict | None:
    """この token の登録。新しい登録に置き換わったか、通知済みなら None。"""
    record = read_record(session)
    return record if record and record.get("token") == token else None


def claim(session: str, token: str, keep: bool = False) -> dict | None:
    """通知する権利を1回だけ取る。token が消えるので、ほかのウォッチャーは通知できない。

    keep なら通知先だけを残し、herdr.answer の後の監視に引き継げるようにする。
    """
    with registry():
        record = load_record(session, token)
        if record is not None:
            if keep:
                write_record(session, {"chat": record["chat"], "events": record["events"]})
            else:
                record_path(session).unlink()
        return record


def hold(session: str, token: str) -> dict | None:
    """通知してよいかを確かめるだけで、登録は残す。"""
    with registry():
        return load_record(session, token)


def forget(session: str) -> None:
    with registry():
        record_path(session).unlink(missing_ok=True)


def start_watcher(session: str, chat: str, events: str, answered: str | None = None) -> None:
    token = uuid.uuid4().hex
    with registry():
        write_record(session, {"token": token, "chat": chat, "events": events, "answered": answered})
    try:
        LOG_FILE.parent.mkdir(parents=True, exist_ok=True)
        with open(LOG_FILE, "a") as output:
            # 別セッションにし、パイプも引き継がない。コマンドやランチャーが終わっても動き続ける。
            subprocess.Popen([sys.executable, str(Path(__file__).resolve()), "watch", session, token],
                             stdin=subprocess.DEVNULL, stdout=output, stderr=output, cwd=ROOT,
                             env={**os.environ, **herdr_gadget.environment(ROOT)}, start_new_session=True)
    except OSError:
        claim(session, token, keep=True)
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


def wait_for_stop(session: str, token: str, events: str, answered: str | None = None,
                  behind: bool = False) -> dict | None:
    """通知すべき状態になったセッション(short つき)。登録が無効になったら None。

    behind は、完了を知らせたときに裏の作業が残っていたこと。それが終わるまで待ってから、もう一度見る。
    """
    states, wanted = EVENTS[events]
    started = time.time()
    deadline = started + WATCH_LIMIT_S
    # 回答はターンの途中なので、始まりを待たない。古い質問待ちは answered で見分ける。
    missing, turn_seen = 0, answered is not None or behind
    while load_record(session, token) is not None:
        if time.time() > deadline:
            log.warning("%s: giving up after %d days", session, WATCH_LIMIT_S // 86400)
            claim(session, token)
            return None
        try:
            if behind:
                # 裏の作業が終わると次のターンが自動で始まる。hc の settled は、そのターンの終わりまで待つ。
                if until(session, "settled", UNTIL_TIMEOUT_S) is None:
                    continue
                behind = False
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
            reply = hc_json("show", "--", session)
            shown = reply["session"]
            if (answered and shown["status"] not in FINISHED and time.time() - started < STALE_LIMIT_S
                    and all(ia.get("id") == answered for ia in reply.get("pending") or [])):
                # 回答した質問がまだ残って見えているだけ。同じ質問をもう一度知らせない。
                time.sleep(STALE_POLL_S)
                continue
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


def running_behind(state: dict) -> list:
    """止まったセッションが裏で動かし続けている作業。プロセスが無ければ、作業も残っていない。"""
    return (state.get("background") or []) if state["status"] in FINISHED and state["status"] != "offline" else []


def notification(session: str, state: dict, after_background: bool = False) -> str:
    short = state.get("short") or session.split(":")[-1][:8]
    title = clip(one_line(state.get("title") or "無題"), 60)
    project = clip(one_line(state.get("project") or "不明"), 60)
    text = (f"[Herdr] {LABELS[state['status']]} / プロジェクト: {project} / "
            f"セッション: {short}「{title}」 / 状態: {state['status']}")
    tasks = running_behind(state)
    if tasks:
        names = [f"{task.get('kind', 'other')}: {background_text(task, 40) or '説明なし'}" for task in tasks[:3]]
        more = f" ほか{len(tasks) - 3}件" if len(tasks) > 3 else ""
        return f"{text} / 裏で{len(tasks)}件実行中({', '.join(names)}{more})。終わったらもう一度知らせます"
    return text + (" / 裏の作業も終了" if after_background else "")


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
    answered, behind = record.get("answered"), False
    while True:
        state = wait_for_stop(session, token, record["events"], answered, behind)
        if state is None:
            return 0
        message = notification(session, state, after_background=behind)
        behind = bool(running_behind(state))
        # 裏の作業が残っていれば登録を持ち続け、それが終わった後にもう一度知らせる。
        if (hold(session, token) if behind else claim(session, token, keep=state["status"] not in FINISHED)) is None:
            return 0
        if not deliver(message, record["chat"]):
            if behind:
                claim(session, token)
            return 1
        log.info("%s: notified chat %s of %s%s", session, record["chat"], state["status"],
                 f", {len(running_behind(state))} in background" if behind else "")
        if not behind:
            return 0
        answered = None


COMMANDS = {"list": cmd_list, "show": cmd_show, "read": cmd_read, "answer": cmd_answer,
            "start": cmd_start, "send": cmd_send, "usage": cmd_usage, "search": cmd_search, "export": cmd_export,
            "archive": cmd_archive, "resume": cmd_resume, "interrupt": cmd_interrupt, "model": cmd_model,
            "effort": cmd_effort}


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
