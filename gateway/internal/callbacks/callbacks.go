// Package callbacks tells a session when another one stops: an agent that
// starts or instructs a session with "hc … --notify" gets a message with
// that session's id and state once its turn ends, instead of polling it.
//
// A callback is registered per watched session (the target) and names the
// session to tell (the caller). The Gateway keeps callbacks in its state dir,
// so they outlive the hc process and a Gateway restart.
package callbacks

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/tohutohu/herdr-android-client/gateway/internal/model"
)

// Events says which stops are reported.
const (
	// EventsStopped reports a finished or failed turn and a question or
	// approval the target waits on.
	EventsStopped = "stopped"
	// EventsDone reports only a finished or failed turn.
	EventsDone = "done"
)

// MaxAge is how long a callback waits for its target before it is dropped.
const MaxAge = 7 * 24 * time.Hour

// SettleDelay is how long a target must stay stopped with nothing in the
// background before the follow-up message says its background work ended:
// Claude Code starts a new turn when a background task ends, a moment later.
const SettleDelay = 5 * time.Second

var ErrInvalid = errors.New("invalid callback")

// Callback tells To when Target stops.
type Callback struct {
	Target string `json:"target"`
	To     string `json:"to"`
	Events string `json:"events"`
	// Baseline is the target's completion revision when the callback was
	// registered: a stop with this revision is an earlier turn's.
	Baseline  string    `json:"baseline,omitempty"`
	CreatedAt time.Time `json:"createdAt"`
	// Background is set once a finished turn was reported while work still
	// ran behind it; the callback then waits for that work to end.
	Background bool `json:"background,omitempty"`
}

// ValidEvents reports whether e names a kind of report ("" is the default).
func ValidEvents(e string) bool { return e == "" || e == EventsStopped || e == EventsDone }

// Deliver sends text to the session to as a new message. It returns
// ErrUndeliverable when the session can no longer receive one (archived,
// gone); other errors are retried.
type Deliver func(ctx context.Context, to, text string) error

var ErrUndeliverable = errors.New("the session cannot receive messages")

type Store struct {
	path string
	now  func() time.Time
	// Deliver is set before Run.
	Deliver Deliver
	// Retry is the wait before each further delivery attempt.
	Retry []time.Duration

	mu    sync.Mutex
	items map[string]Callback // by target
	// settledAt is when a target waiting on its background work was first
	// seen settled; in memory only.
	settledAt map[string]time.Time
	queue     chan delivery
}

type delivery struct {
	to, text, target string
}

type file struct {
	Callbacks []Callback `json:"callbacks"`
}

// Open loads the store; a missing file is an empty store.
func Open(path string) (*Store, error) {
	s := &Store{path: path, now: time.Now, items: map[string]Callback{}, settledAt: map[string]time.Time{},
		queue: make(chan delivery, 256), Retry: []time.Duration{10 * time.Second, time.Minute, 5 * time.Minute}}
	b, err := os.ReadFile(path)
	if errors.Is(err, os.ErrNotExist) {
		return s, nil
	}
	if err != nil {
		return nil, err
	}
	var f file
	if err := json.Unmarshal(b, &f); err != nil {
		return nil, err
	}
	for _, c := range f.Callbacks {
		s.items[c.Target] = c
	}
	return s, nil
}

// Set registers c, replacing the target's earlier callback.
func (s *Store) Set(c Callback) (Callback, error) {
	if c.Target == "" || c.To == "" || !ValidEvents(c.Events) {
		return Callback{}, ErrInvalid
	}
	if c.Target == c.To {
		return Callback{}, errors.Join(ErrInvalid, errors.New("a session cannot be told about itself"))
	}
	if c.Events == "" {
		c.Events = EventsStopped
	}
	c.CreatedAt = s.now()
	c.Background = false
	s.mu.Lock()
	defer s.mu.Unlock()
	s.items[c.Target] = c
	delete(s.settledAt, c.Target)
	return c, s.saveLocked()
}

// Restore puts back a callback Delete returned, unchanged, unless another
// was registered for the target meanwhile.
func (s *Store) Restore(c Callback) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if _, taken := s.items[c.Target]; taken {
		return
	}
	s.items[c.Target] = c
	s.saveOrWarnLocked()
}

// Get returns the target's callback.
func (s *Store) Get(target string) (Callback, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	c, ok := s.items[target]
	return c, ok
}

// Delete drops the target's callback; it reports whether there was one.
func (s *Store) Delete(target string) (Callback, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	c, ok := s.items[target]
	if !ok {
		return Callback{}, false
	}
	delete(s.items, target)
	delete(s.settledAt, target)
	if err := s.saveLocked(); err != nil {
		slog.Warn("could not save callbacks", "operation", "callback.delete", "error", err)
	}
	return c, true
}

// Run delivers messages in order, one at a time, until ctx ends.
func (s *Store) Run(ctx context.Context) {
	for {
		select {
		case <-ctx.Done():
			return
		case d := <-s.queue:
			s.deliver(ctx, d)
		}
	}
}

func (s *Store) deliver(ctx context.Context, d delivery) {
	for attempt := 0; ; attempt++ {
		sendCtx, cancel := context.WithTimeout(ctx, 2*time.Minute)
		err := s.Deliver(sendCtx, d.to, d.text)
		cancel()
		switch {
		case err == nil:
			slog.Info("callback delivered", "operation", "callback.deliver", "session_id", d.target, "to", d.to)
			return
		case errors.Is(err, ErrUndeliverable), attempt >= len(s.Retry), ctx.Err() != nil:
			slog.Warn("callback not delivered", "operation", "callback.deliver", "session_id", d.target, "to", d.to, "attempts", attempt+1, "error", err)
			return
		}
		slog.Info("callback delivery failed; retrying", "operation", "callback.deliver", "session_id", d.target, "to", d.to, "error", err)
		select {
		case <-ctx.Done():
			return
		case <-time.After(s.Retry[attempt]):
		}
	}
}

func (s *Store) enqueue(c Callback, text string) {
	select {
	case s.queue <- delivery{to: c.To, text: text, target: c.Target}:
	default:
		slog.Warn("callback dropped: delivery queue full", "operation", "callback.deliver", "session_id", c.Target, "to", c.To)
	}
}

// Observe looks at one live session on every evaluation of the
// notifications watcher. A finished or failed turn newer than the baseline
// is reported here, so a stop that happened while the Gateway was down is
// reported too.
func (s *Store) Observe(_ context.Context, sess model.Session) {
	s.mu.Lock()
	defer s.mu.Unlock()
	c, ok := s.items[sess.ID]
	if !ok {
		return
	}
	now := s.now()
	if now.Sub(c.CreatedAt) > MaxAge {
		slog.Info("callback expired", "operation", "callback.expire", "session_id", c.Target, "to", c.To)
		s.dropLocked(c.Target)
		return
	}
	stopped := sess.Status == model.StatusCompleted || sess.Status == model.StatusIdle || sess.Status == model.StatusFailed
	if c.Background {
		if !stopped || len(sess.Background) > 0 {
			delete(s.settledAt, c.Target)
			return
		}
		first, seen := s.settledAt[c.Target]
		if !seen {
			s.settledAt[c.Target] = now
			return
		}
		if now.Sub(first) < SettleDelay {
			return
		}
		s.enqueue(c, Message(sess, kindOf(sess.Status), true))
		s.dropLocked(c.Target)
		return
	}
	if !stopped || sess.CompletionRevision == "" || sess.CompletionRevision == c.Baseline {
		return
	}
	kind := kindOf(sess.Status)
	s.enqueue(c, Message(sess, kind, false))
	if kind == model.StatusCompleted && len(sess.Background) > 0 {
		c.Background, c.Baseline = true, sess.CompletionRevision
		s.items[c.Target] = c
		s.saveOrWarnLocked()
		return
	}
	s.dropLocked(c.Target)
}

// Transition is called by the notifications watcher when a live session
// starts waiting for a question or an approval. The callback stays: the
// turn goes on once it is answered, and its end is reported too.
func (s *Store) Transition(_ context.Context, sess model.Session, kind model.Status) {
	if kind != model.StatusWaitingInput && kind != model.StatusWaitingApproval {
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	c, ok := s.items[sess.ID]
	if !ok || c.Events == EventsDone {
		return
	}
	s.enqueue(c, Message(sess, kind, false))
}

func kindOf(st model.Status) model.Status {
	if st == model.StatusFailed {
		return model.StatusFailed
	}
	return model.StatusCompleted
}

func (s *Store) dropLocked(target string) {
	delete(s.items, target)
	delete(s.settledAt, target)
	s.saveOrWarnLocked()
}

func (s *Store) saveOrWarnLocked() {
	if err := s.saveLocked(); err != nil {
		slog.Warn("could not save callbacks", "operation", "callback.save", "error", err)
	}
}

func (s *Store) saveLocked() error {
	list := make([]Callback, 0, len(s.items))
	for _, c := range s.items {
		list = append(list, c)
	}
	sort.Slice(list, func(i, j int) bool { return list[i].Target < list[j].Target })
	b, err := json.MarshalIndent(file{Callbacks: list}, "", "  ")
	if err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(s.path), 0o700); err != nil {
		return err
	}
	tmp := s.path + ".tmp"
	if err := os.WriteFile(tmp, b, 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, s.path)
}

var labels = map[model.Status]string{
	model.StatusCompleted:       "完了",
	model.StatusFailed:          "失敗",
	model.StatusWaitingInput:    "質問待ち",
	model.StatusWaitingApproval: "承認待ち",
}

// Message is what the caller receives: the session's id and state, without
// the agent's report (hc read ID shows it).
func Message(sess model.Session, kind model.Status, settled bool) string {
	label := labels[kind]
	if settled {
		label = "裏の作業も終了"
	}
	head := "[hc] " + label + ": " + sess.ID
	if sess.Title != "" {
		head += "「" + clip(sess.Title, 60) + "」"
	}
	if sess.Project != "" {
		head += "(" + sess.Project + ")"
	}
	head += " 状態: " + string(sess.Status)
	lines := []string{head}
	short := nativeShort(sess.ID)
	switch {
	case kind == model.StatusWaitingInput:
		lines = append(lines, "質問と回答のコマンド: hc show "+short)
	case kind == model.StatusWaitingApproval:
		lines = append(lines, "承認の内容と回答のコマンド: hc show "+short)
	case kind == model.StatusFailed && sess.Error != "":
		lines = append(lines, "エラー: "+clip(sess.Error, 200))
	}
	if !settled && kind == model.StatusCompleted && len(sess.Background) > 0 {
		var items []string
		for i, b := range sess.Background {
			if i == 3 {
				break
			}
			item := b.Kind
			if b.Description != "" {
				item += ": " + clip(b.Description, 40)
			}
			items = append(items, item)
		}
		lines = append(lines, fmt.Sprintf("裏で%d件実行中（%s）。終わったらもう一度知らせます", len(sess.Background), strings.Join(items, ", ")))
	}
	return strings.Join(lines, "\n")
}

func nativeShort(id string) string {
	_, native, ok := strings.Cut(id, ":")
	if !ok {
		native = id
	}
	if len(native) > 8 {
		native = native[:8]
	}
	return native
}

func clip(s string, n int) string {
	s = strings.Join(strings.Fields(s), " ")
	r := []rune(s)
	if len(r) <= n {
		return s
	}
	return string(r[:n]) + "…"
}
