package callbacks

import (
	"context"
	"errors"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/tohutohu/herdr-android-client/gateway/internal/model"
)

type sent struct{ to, text string }

type fakeDeliver struct {
	mu    sync.Mutex
	got   []sent
	fails int
	err   error
}

func (f *fakeDeliver) deliver(_ context.Context, to, text string) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.fails > 0 {
		f.fails--
		return errors.New("busy")
	}
	if f.err != nil {
		return f.err
	}
	f.got = append(f.got, sent{to, text})
	return nil
}

func (f *fakeDeliver) messages() []sent {
	f.mu.Lock()
	defer f.mu.Unlock()
	return append([]sent(nil), f.got...)
}

func newStore(t *testing.T) (*Store, *fakeDeliver, *time.Time) {
	t.Helper()
	s, err := Open(filepath.Join(t.TempDir(), "callbacks.json"))
	if err != nil {
		t.Fatal(err)
	}
	now := time.Date(2026, 12, 10, 12, 0, 0, 0, time.UTC)
	s.now = func() time.Time { return now }
	f := &fakeDeliver{}
	s.Deliver = f.deliver
	s.Retry = []time.Duration{time.Millisecond, time.Millisecond}
	return s, f, &now
}

// drain delivers what is queued, as Run would.
func drain(s *Store) {
	for {
		select {
		case d := <-s.queue:
			s.deliver(context.Background(), d)
		default:
			return
		}
	}
}

func session(status model.Status, rev string) model.Session {
	return model.Session{ID: "claude:target-0123456789", Title: "接続テスト", Project: "app", Status: status, CompletionRevision: rev}
}

func register(t *testing.T, s *Store, events, baseline string) {
	t.Helper()
	if _, err := s.Set(Callback{Target: "claude:target-0123456789", To: "codex:caller", Events: events, Baseline: baseline}); err != nil {
		t.Fatal(err)
	}
}

func TestStoreは登録後に終わったターンを呼び出し元へ一度だけ知らせる(t *testing.T) {
	s, f, _ := newStore(t)
	register(t, s, "", "r1")
	ctx := context.Background()
	s.Observe(ctx, session(model.StatusIdle, "r1")) // the turn before the message
	s.Observe(ctx, session(model.StatusRunning, "r1"))
	s.Observe(ctx, session(model.StatusCompleted, "r2"))
	s.Observe(ctx, session(model.StatusIdle, "r2"))
	drain(s)
	got := f.messages()
	if len(got) != 1 {
		t.Fatalf("messages = %#v, want one", got)
	}
	want := "[hc] 完了: claude:target-0123456789「接続テスト」(app) 状態: completed"
	if got[0].to != "codex:caller" || got[0].text != want {
		t.Fatalf("message = %#v, want %q to codex:caller", got[0], want)
	}
	if _, ok := s.Get("claude:target-0123456789"); ok {
		t.Fatal("the callback should be gone after the report")
	}
}

func TestStoreは起動直後のセッションの最初の停止を知らせ失敗にはエラーを添える(t *testing.T) {
	s, f, _ := newStore(t)
	register(t, s, "", "")
	failed := session(model.StatusFailed, "r1")
	failed.Error = "process exited"
	s.Observe(context.Background(), failed)
	drain(s)
	got := f.messages()
	if len(got) != 1 || !strings.HasPrefix(got[0].text, "[hc] 失敗: ") || !strings.Contains(got[0].text, "\nエラー: process exited") {
		t.Fatalf("messages = %#v", got)
	}
}

func TestStoreは質問待ちを知らせた後も登録を残して完了も知らせる(t *testing.T) {
	s, f, _ := newStore(t)
	register(t, s, "", "r1")
	ctx := context.Background()
	waiting := session(model.StatusWaitingInput, "r1")
	s.Observe(ctx, waiting)
	s.Transition(ctx, waiting, model.StatusWaitingInput)
	s.Observe(ctx, session(model.StatusCompleted, "r2"))
	drain(s)
	got := f.messages()
	if len(got) != 2 {
		t.Fatalf("messages = %#v, want two", got)
	}
	if !strings.HasPrefix(got[0].text, "[hc] 質問待ち: ") || !strings.HasSuffix(got[0].text, "\n質問と回答のコマンド: hc show target-0") {
		t.Fatalf("first = %q", got[0].text)
	}
	if !strings.HasPrefix(got[1].text, "[hc] 完了: ") {
		t.Fatalf("second = %q", got[1].text)
	}
}

func TestStoreはdoneの登録では質問待ちと承認待ちを知らせない(t *testing.T) {
	s, f, _ := newStore(t)
	register(t, s, EventsDone, "r1")
	ctx := context.Background()
	s.Transition(ctx, session(model.StatusWaitingInput, "r1"), model.StatusWaitingInput)
	s.Transition(ctx, session(model.StatusWaitingApproval, "r1"), model.StatusWaitingApproval)
	s.Observe(ctx, session(model.StatusCompleted, "r2"))
	drain(s)
	if got := f.messages(); len(got) != 1 || !strings.HasPrefix(got[0].text, "[hc] 完了: ") {
		t.Fatalf("messages = %#v", got)
	}
}

func TestStoreは裏の作業が残る完了とその作業の終わりを2回知らせる(t *testing.T) {
	s, f, now := newStore(t)
	register(t, s, "", "r1")
	ctx := context.Background()
	busy := session(model.StatusCompleted, "r2")
	busy.Background = []model.BackgroundTask{{Kind: "agent", Description: "テストを実行"}, {Kind: "shell"}}
	s.Observe(ctx, busy)
	drain(s)
	got := f.messages()
	if len(got) != 1 || !strings.HasSuffix(got[0].text, "\n裏で2件実行中（agent: テストを実行, shell）。終わったらもう一度知らせます") {
		t.Fatalf("first = %#v", got)
	}
	// Claude Code starts a turn for the result once the work ends.
	s.Observe(ctx, session(model.StatusRunning, "r2"))
	s.Observe(ctx, session(model.StatusCompleted, "r3"))
	*now = now.Add(SettleDelay - time.Second)
	s.Observe(ctx, session(model.StatusCompleted, "r3"))
	drain(s)
	if len(f.messages()) != 1 {
		t.Fatalf("reported before it settled: %#v", f.messages())
	}
	*now = now.Add(2 * time.Second)
	s.Observe(ctx, session(model.StatusIdle, "r3"))
	drain(s)
	got = f.messages()
	if len(got) != 2 || !strings.HasPrefix(got[1].text, "[hc] 裏の作業も終了: claude:target-0123456789") {
		t.Fatalf("messages = %#v", got)
	}
	if _, ok := s.Get("claude:target-0123456789"); ok {
		t.Fatal("the callback should be gone once the background work ended")
	}
}

func TestStoreは届かなければ再試行し届けられない相手には再試行しない(t *testing.T) {
	s, f, _ := newStore(t)
	f.fails = 2
	register(t, s, "", "")
	s.Observe(context.Background(), session(model.StatusCompleted, "r1"))
	drain(s)
	if got := f.messages(); len(got) != 1 {
		t.Fatalf("messages = %#v, want one after retries", got)
	}

	s, f, _ = newStore(t)
	f.err = ErrUndeliverable
	calls := 0
	inner := s.Deliver
	s.Deliver = func(ctx context.Context, to, text string) error { calls++; return inner(ctx, to, text) }
	register(t, s, "", "")
	s.Observe(context.Background(), session(model.StatusCompleted, "r1"))
	drain(s)
	if calls != 1 {
		t.Fatalf("attempts = %d, want 1", calls)
	}
}

func TestStoreの登録は開き直しても残り7日を過ぎると捨てる(t *testing.T) {
	s, f, now := newStore(t)
	register(t, s, EventsDone, "r1")
	again, err := Open(s.path)
	if err != nil {
		t.Fatal(err)
	}
	c, ok := again.Get("claude:target-0123456789")
	if !ok || c.To != "codex:caller" || c.Events != EventsDone || c.Baseline != "r1" {
		t.Fatalf("reloaded = %#v, %v", c, ok)
	}
	*now = now.Add(MaxAge + time.Minute)
	s.Observe(context.Background(), session(model.StatusCompleted, "r2"))
	drain(s)
	if len(f.messages()) != 0 {
		t.Fatalf("an expired callback reported: %#v", f.messages())
	}
	if _, ok := s.Get("claude:target-0123456789"); ok {
		t.Fatal("the expired callback should be gone")
	}
}

func TestStoreは自分自身と不正なeventsを登録しない(t *testing.T) {
	s, _, _ := newStore(t)
	if _, err := s.Set(Callback{Target: "claude:a", To: "claude:a"}); !errors.Is(err, ErrInvalid) {
		t.Fatalf("self: err = %v", err)
	}
	if _, err := s.Set(Callback{Target: "claude:a", To: "claude:b", Events: "all"}); !errors.Is(err, ErrInvalid) {
		t.Fatalf("events: err = %v", err)
	}
	c, err := s.Set(Callback{Target: "claude:a", To: "claude:b"})
	if err != nil || c.Events != EventsStopped {
		t.Fatalf("default = %#v, %v", c, err)
	}
}

func TestStoreのRestoreは後から登録されたものを上書きしない(t *testing.T) {
	s, _, _ := newStore(t)
	old, _ := s.Set(Callback{Target: "claude:a", To: "claude:b"})
	s.Delete("claude:a")
	s.Set(Callback{Target: "claude:a", To: "claude:c"})
	s.Restore(old)
	if c, _ := s.Get("claude:a"); c.To != "claude:c" {
		t.Fatalf("to = %s, want claude:c", c.To)
	}
}
