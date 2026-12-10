package notifications

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"hash/fnv"
	"log/slog"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/tohutohu/herdr-android-client/gateway/internal/config"
	"github.com/tohutohu/herdr-android-client/gateway/internal/deadletter"
	"github.com/tohutohu/herdr-android-client/gateway/internal/model"
	"github.com/tohutohu/herdr-android-client/gateway/internal/projects"
)

// Sender delivers one message to one device.
type Sender interface {
	Send(ctx context.Context, deviceToken string, data map[string]string) error
}

// Sessions is the subset of the sessions service the watcher needs.
type Sessions interface {
	LiveSessions(ctx context.Context) ([]model.Session, error)
}

// Conversations reads a session's messages for the report sent with a push.
type Conversations interface {
	Conversation(ctx context.Context, id string) (model.Session, []model.Message, error)
}

// Content is prepared once per notification, before truncation and fan-out.
type Content struct {
	Title, Body string
	Report      *model.Message
}

type PrepareContent func(context.Context, string, Content) Content

// Watcher notices state transitions of live sessions and pushes them.
// Statuses and finished turn revisions are kept in memory per session.
//
// It re-evaluates when the runtime calls Kick, and every Resync, which also
// catches anything missed.
type Watcher struct {
	Sessions Sessions
	// Conversations supplies the last report sent with a push; nil sends none.
	Conversations Conversations
	Sender        Sender // nil disables sending (transitions are still logged)
	Config        *config.Store
	Sink          deadletter.Sink
	Prepare       PrepareContent
	// Observe warms display translations when provider events arrive, even if
	// no client currently has the conversation open.
	Observe func(context.Context, model.Session)
	// Transition hears every transition that deserves a push, whether or not
	// one is sent (no FCM, a quiet project).
	Transition func(context.Context, model.Session, model.Status)

	// Debounce lets providers flush transcripts before we read them.
	Debounce time.Duration
	// Resync re-evaluates everything periodically (covers missed events).
	Resync time.Duration

	mu         sync.Mutex
	last       map[string]observation
	pushQueues []chan pendingPush

	triggerOnce sync.Once
	trigger     chan struct{}
}

func (w *Watcher) triggers() chan struct{} {
	w.triggerOnce.Do(func() { w.trigger = make(chan struct{}, 1) })
	return w.trigger
}

// Kick asks for a re-evaluation soon (after Debounce). It never blocks.
func (w *Watcher) Kick() {
	select {
	case w.triggers() <- struct{}{}:
	default:
	}
}

type observation struct {
	status             model.Status
	completionRevision string
}

type pendingPush struct {
	session model.Session
	kind    model.Status
	content Content
}

func (w *Watcher) Run(ctx context.Context) {
	if w.Debounce == 0 {
		w.Debounce = time.Second
	}
	if w.Resync == 0 {
		w.Resync = 15 * time.Second
	}
	w.mu.Lock()
	w.last = map[string]observation{}
	// Translation can take longer than a status read. Separate delivery from
	// observation, preserving order per session with bounded worker queues.
	w.pushQueues = make([]chan pendingPush, 4)
	for i := range w.pushQueues {
		queue := make(chan pendingPush, 64)
		w.pushQueues[i] = queue
		go func() {
			for {
				select {
				case <-ctx.Done():
					return
				case next := <-queue:
					w.pushContent(ctx, next.session, next.kind, next.content)
				}
			}
		}()
	}
	w.mu.Unlock()
	go w.evaluator(ctx, w.triggers())
	w.Kick()
	<-ctx.Done()
}

func (w *Watcher) evaluator(ctx context.Context, trigger <-chan struct{}) {
	tick := time.NewTicker(w.Resync)
	defer tick.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-trigger:
			select {
			case <-ctx.Done():
				return
			case <-time.After(w.Debounce):
			}
		case <-tick.C:
		}
		w.Evaluate(ctx)
	}
}

// Evaluate compares current statuses with the last seen ones.
func (w *Watcher) Evaluate(ctx context.Context) {
	sessions, err := w.Sessions.LiveSessions(ctx)
	if err != nil {
		slog.Warn("could not evaluate sessions", "operation", "watch.evaluate", "error", err)
		return
	}
	seen := map[string]bool{}
	for _, s := range sessions {
		seen[s.ID] = true
		w.mu.Lock()
		if w.last == nil {
			w.last = map[string]observation{}
		}
		prev, known := w.last[s.ID]
		next := observation{status: s.Status, completionRevision: prev.completionRevision}
		// Seed from the first read, including an old finished turn of a
		// session that is running again. Later running observations must not
		// consume a new completion before the runtime reports its end.
		if s.CompletionRevision != "" && (!known || s.Status == model.StatusCompleted || s.Status == model.StatusIdle || s.Status == model.StatusFailed) {
			next.completionRevision = s.CompletionRevision
		}
		w.last[s.ID] = next
		w.mu.Unlock()
		if w.Observe != nil {
			w.Observe(ctx, s)
		}
		if !known {
			continue // first sighting after (re)start: no push
		}
		var kind model.Status
		var notify bool
		if prev.status != s.Status {
			slog.Info("session status changed", "provider", s.Provider, "session_id", s.ID, "operation", "watch", "from", prev.status, "to", s.Status)
			kind, notify = notificationKind(prev.status, s.Status)
		}
		// A whole turn can happen between reads, or its transcript can flush
		// after the terminal status was observed. Do not consume that new
		// revision without notifying just because the status stayed the same.
		if next.completionRevision != prev.completionRevision && prev.completionRevision != "" {
			switch s.Status {
			case model.StatusCompleted, model.StatusIdle:
				kind, notify = model.StatusCompleted, true
			case model.StatusFailed:
				kind, notify = model.StatusFailed, true
			}
		}
		if notify {
			if (kind == model.StatusCompleted || kind == model.StatusFailed) && s.CompletionRevision != "" && s.CompletionRevision == prev.completionRevision {
				slog.Info("push skipped: completion already observed", "provider", s.Provider, "session_id", s.ID, "operation", "push", "completion_revision", s.CompletionRevision)
				continue
			}
			if w.Transition != nil {
				w.Transition(ctx, s, kind)
			}
			w.dispatchPush(ctx, s, kind)
		}
	}
	w.mu.Lock()
	for id := range w.last {
		if !seen[id] {
			delete(w.last, id)
		}
	}
	w.mu.Unlock()
}

func (w *Watcher) dispatchPush(ctx context.Context, s model.Session, kind model.Status) {
	if w.Sender == nil {
		return
	}
	// The session's project may turn its notifications down, and the
	// session's own level replaces the project's.
	if level := projects.Level(s); !projects.Wants(level, kind != model.StatusCompleted) {
		slog.Info("push skipped: notification level", "provider", s.Provider, "session_id", s.ID, "operation", "push", "status", kind, "notify", level, "session_notify", s.Notify)
		return
	}
	w.mu.Lock()
	queues := w.pushQueues
	w.mu.Unlock()
	if len(queues) == 0 {
		w.push(ctx, s, kind)
		return
	}
	h := fnv.New32a()
	_, _ = h.Write([]byte(s.ID))
	// Capture the event's report now; a newer turn may finish while this
	// notification waits for translation or a preceding notification.
	content := Content{Title: Title(s, kind), Body: Body(s), Report: w.readReport(ctx, s)}
	select {
	case queues[int(h.Sum32())%len(queues)] <- pendingPush{s, kind, content}:
	case <-ctx.Done():
	}
}

// notificationKind decides whether a transition deserves a push. A finished
// turn is idle instead of done once someone looked at it, so running -> idle
// also counts as completion.
func notificationKind(prev, next model.Status) (model.Status, bool) {
	switch next {
	case model.StatusWaitingInput, model.StatusWaitingApproval, model.StatusFailed:
		return next, true
	case model.StatusCompleted:
		return next, prev != model.StatusIdle
	case model.StatusIdle:
		return model.StatusCompleted, prev == model.StatusRunning
	}
	return "", false
}

func Title(s model.Session, kind model.Status) string {
	switch kind {
	case model.StatusWaitingInput:
		return s.ProviderName + " needs input"
	case model.StatusWaitingApproval:
		return s.ProviderName + " needs approval"
	case model.StatusFailed:
		return s.ProviderName + " failed"
	default:
		// A new turn may follow: say so, as the report may not be the last.
		if n := len(s.Background); n > 0 {
			return fmt.Sprintf("%s completed · %d in background", s.ProviderName, n)
		}
		return s.ProviderName + " completed"
	}
}

func Payload(s model.Session, kind model.Status) map[string]string {
	return map[string]string{
		"sessionId":    s.ID,
		"status":       string(kind),
		"title":        Title(s, kind),
		"body":         truncate(Body(s), 300),
		"provider":     s.Provider,
		"providerName": s.ProviderName,
		"project":      s.Project,
		// Lets Android offer a reply field only where a message would arrive.
		"canSend": strconv.FormatBool(s.CanSend),
	}
}

// Body names the session on its first line (which is all a collapsed
// notification shows), then quotes what the agent said last. The title says
// what the session is about; the project only stands in until there is one.
func Body(s model.Session) string {
	head := s.Title
	if head == "" {
		head = s.Project
	}
	if s.LastMessage == "" {
		return head
	}
	return strings.TrimSpace(head + "\n" + s.LastMessage)
}

// KeyReport carries the agent's last report, so the app can show it before
// it reaches the Gateway to fetch the conversation.
const KeyReport = "report"

// maxPayloadBytes keeps a push under FCM's 4096-byte limit on data keys
// and values, with room to spare.
const maxPayloadBytes = 3800

// reportTimeout bounds reading the conversation; a slow read sends the push
// without its report rather than late.
const reportTimeout = 5 * time.Second

// LastReport is the newest assistant message with text, reduced to that text:
// images, files and interactions need the Gateway anyway.
func LastReport(msgs []model.Message) (model.Message, bool) {
	for i := len(msgs) - 1; i >= 0; i-- {
		m := msgs[i]
		if m.Role != model.RoleAssistant || m.Queued || m.Streaming {
			continue
		}
		var parts []string
		for _, b := range m.Blocks {
			if b.Type == model.BlockText && strings.TrimSpace(b.Text) != "" {
				parts = append(parts, strings.TrimSpace(b.Text))
			}
		}
		if len(parts) > 0 {
			return model.Message{ID: m.ID, Role: m.Role, Timestamp: m.Timestamp, Blocks: []model.Block{model.TextBlock(strings.Join(parts, "\n\n"))}}, true
		}
	}
	return model.Message{}, false
}

// AttachReport adds the report as message JSON, cutting its text to what fits
// next to the rest of data. It reports false when not even a start fits.
func AttachReport(data map[string]string, report model.Message) bool {
	budget := maxPayloadBytes - len(KeyReport)
	for k, v := range data {
		budget -= len(k) + len(v)
	}
	full := []rune(report.Blocks[0].Text)
	original := []rune(report.Blocks[0].OriginalText)
	for keep := len(full); keep > 0; {
		text := string(full[:keep])
		if keep < len(full) {
			text = strings.TrimRight(text, " \t\n") + "…"
		}
		report.Blocks = []model.Block{model.TextBlock(text)}
		if len(original) > 0 {
			originalKeep := max(1, len(original)*keep/len(full))
			report.Blocks[0].OriginalText = string(original[:originalKeep])
			if originalKeep < len(original) {
				report.Blocks[0].OriginalText += "…"
			}
		}
		var buf bytes.Buffer
		enc := json.NewEncoder(&buf)
		enc.SetEscapeHTML(false)
		if err := enc.Encode(report); err != nil {
			return false
		}
		encoded := bytes.TrimSpace(buf.Bytes())
		if len(encoded) <= budget {
			data[KeyReport] = string(encoded)
			return true
		}
		// Escapes and multi-byte runes make bytes per rune uneven, so shrink
		// in proportion and always by at least one rune.
		keep = min(keep-1, keep*budget/len(encoded))
	}
	return false
}

func (w *Watcher) readReport(ctx context.Context, s model.Session) *model.Message {
	if w.Conversations == nil {
		return nil
	}
	ctx, cancel := context.WithTimeout(ctx, reportTimeout)
	defer cancel()
	_, msgs, err := w.Conversations.Conversation(ctx, s.ID)
	if err != nil {
		slog.Warn("push sent without report", "provider", s.Provider, "session_id", s.ID, "operation", "push", "error", err)
		return nil
	}
	if report, ok := LastReport(msgs); ok {
		return &report
	}
	return nil
}

func truncate(s string, n int) string {
	r := []rune(s)
	if len(r) <= n {
		return s
	}
	return string(r[:n]) + "…"
}

func (w *Watcher) push(ctx context.Context, s model.Session, kind model.Status) {
	if w.Sender == nil {
		return
	}
	content := Content{Title: Title(s, kind), Body: Body(s), Report: w.readReport(ctx, s)}
	w.pushContent(ctx, s, kind, content)
}

func (w *Watcher) pushContent(ctx context.Context, s model.Session, kind model.Status, content Content) {
	if w.Sender == nil {
		slog.Info("push skipped: FCM not configured", "provider", s.Provider, "session_id", s.ID, "operation", "push")
		return
	}
	if w.Prepare != nil {
		content = w.Prepare(ctx, s.ID, content)
	}
	if ctx.Err() != nil {
		return
	}
	data := Payload(s, kind)
	data["title"], data["body"] = truncate(content.Title, 120), truncate(content.Body, 300)
	data["gatewayId"] = config.GatewayID(w.Config.Get().AuthToken)
	if content.Report != nil {
		AttachReport(data, *content.Report)
	}
	for _, d := range w.Config.Get().Devices {
		err := w.Sender.Send(ctx, d.FCMToken, data)
		switch {
		case err == nil:
			slog.Info("push sent", "provider", s.Provider, "session_id", s.ID, "operation", "push", "device", d.Name, "status", kind)
		case errors.Is(err, ErrTokenInvalid):
			slog.Warn("removing invalid device token", "operation", "push", "device", d.Name, "error", err)
			w.Config.RemoveDeviceToken(d.FCMToken)
		default:
			slog.Error("push failed", "provider", s.Provider, "session_id", s.ID, "operation", "push", "device", d.Name, "error", err)
			w.Sink.Record(s.Provider, s.ID, deadletter.SendError, fmt.Sprintf("fcm: %v", err), data)
		}
	}
}
