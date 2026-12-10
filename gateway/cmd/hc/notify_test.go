package main

import (
	"net/http"
	"strings"
	"testing"
	"time"

	"github.com/tohutohu/herdr-android-client/gateway/internal/model"
)

func paths(g *fakeGateway) []string {
	var out []string
	for _, p := range g.posted {
		out = append(out, p.Path)
	}
	return out
}

func Test送信のnotifyは送る前に呼び出し元への通知を登録する(t *testing.T) {
	g := directGateway()
	g.callbacks = true
	a, _ := newTestApp(t, g)
	got := a.mustRun(t, "send", "dddd4444", "--notify", "テストを直して")
	want := []string{"PUT /v1/sessions/claude:dddd4444-0000/callback", "/v1/sessions/claude:dddd4444-0000/messages"}
	if strings.Join(paths(g), ",") != strings.Join(want, ",") {
		t.Fatalf("requests = %v, want %v", paths(g), want)
	}
	if body := g.posted[0].Body; body["sessionId"] != "claude:ffff0000-self" || body["events"] != "stopped" {
		t.Fatalf("callback body = %v", body)
	}
	if !strings.Contains(got, "notify: the Gateway will send claude:ffff0000-self a message when it stops") {
		t.Fatalf("output:\n%s", got)
	}
}

func Test起動のnotifyは起動リクエストに呼び出し元を含めdoneも指定できる(t *testing.T) {
	g := directGateway()
	g.callbacks = true
	g.replies = map[string]any{"/v1/sessions": map[string]any{"sessionId": "claude:eeee5555-0000",
		"callback": map[string]string{"target": "claude:eeee5555-0000", "sessionId": "claude:ffff0000-self", "events": "done"}}}
	a, _ := newTestApp(t, g)
	got := a.mustRun(t, "start", "--cwd", "/tmp/x", "--notify=done", "hello")
	cb, _ := g.posted[0].Body["callback"].(map[string]any)
	if cb["sessionId"] != "claude:ffff0000-self" || cb["events"] != "done" {
		t.Fatalf("start body = %v", g.posted[0].Body)
	}
	if !strings.Contains(got, "started claude:eeee5555-0000") || !strings.Contains(got, "when it finishes or fails") {
		t.Fatalf("output:\n%s", got)
	}
}

func Test回答のnotifyは回答の前に通知を登録する(t *testing.T) {
	g := sampleGateway()
	g.callbacks = true
	g.messages["claude:aaaa1111-0000"] = append(g.messages["claude:aaaa1111-0000"], model.Message{
		ID: "q", Role: model.RoleAssistant, Timestamp: t0.Add(10 * time.Minute),
		Blocks: []model.Block{{Type: model.BlockInteraction, Interaction: &model.Interaction{
			ID: "toolu_1", Type: model.InteractionQuestions, State: model.InteractionPending, Supported: true,
			Questions: []model.Question{{ID: "q1", Type: model.QuestionSelect, Question: "DBは？", Options: []model.Option{{Label: "SQLite"}, {Label: "Postgres"}}}},
		}}},
	})
	g.sessions[0].Status = model.StatusWaitingInput
	a, _ := newTestApp(t, g)
	a.mustRun(t, "answer", "aaaa1111", "--notify", "2")
	if got := paths(g); len(got) != 2 || got[0] != "PUT /v1/sessions/claude:aaaa1111-0000/callback" || !strings.HasSuffix(got[1], "/respond") {
		t.Fatalf("requests = %v", got)
	}
}

func Test通知を登録できないときは何も送らない(t *testing.T) {
	both := [][]string{{"send", "dddd4444", "--notify", "hi"}, {"start", "--cwd", "/tmp/x", "--notify", "hi"}}
	cases := map[string]struct {
		setup func(t *testing.T, g *fakeGateway, a *app)
		args  [][]string
	}{
		"古いGateway": {func(*testing.T, *fakeGateway, *app) {}, both},
		"セッションの外": {func(t *testing.T, g *fakeGateway, a *app) {
			g.callbacks, a.selfID = true, ""
			for _, k := range []string{"HC_SESSION_ID", "CLAUDE_CODE_SESSION_ID", "CODEX_THREAD_ID"} {
				t.Setenv(k, "")
			}
		}, both},
		// The start request carries the caller; the Gateway checks it there.
		"Gatewayが登録を拒否": {func(_ *testing.T, g *fakeGateway, _ *app) { g.callbacks, g.callbackFails = true, http.StatusBadRequest }, both[:1]},
	}
	for name, c := range cases {
		t.Run(name, func(t *testing.T) {
			g := directGateway()
			a, out := newTestApp(t, g)
			c.setup(t, g, a)
			for _, args := range c.args {
				out.Reset()
				if code := a.run(args); code != 1 || !strings.Contains(out.String(), "nothing was sent") {
					t.Fatalf("%v: code %d: %s", args, code, out.String())
				}
			}
			for _, p := range g.posted {
				if !strings.HasPrefix(p.Path, "PUT ") {
					t.Fatalf("sent anyway: %v", paths(g))
				}
			}
		})
	}
}

func Test送信に失敗したら登録した通知を取り消す(t *testing.T) {
	g := directGateway()
	g.callbacks = true
	g.postFails = map[string]int{"/v1/sessions/claude:dddd4444-0000/messages": http.StatusConflict}
	a, out := newTestApp(t, g)
	if code := a.run([]string{"send", "dddd4444", "--notify", "hi"}); code != 1 {
		t.Fatalf("code %d: %s", code, out.String())
	}
	want := "PUT /v1/sessions/claude:dddd4444-0000/callback,/v1/sessions/claude:dddd4444-0000/messages,DELETE /v1/sessions/claude:dddd4444-0000/callback"
	if got := strings.Join(paths(g), ","); got != want {
		t.Fatalf("requests = %s", got)
	}
}
