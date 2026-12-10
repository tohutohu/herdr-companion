package api

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"path/filepath"
	"testing"

	"github.com/tohutohu/herdr-android-client/gateway/internal/callbacks"
)

// newCallbackServer serves fake:s1 (the target) and fake:s2 (a live caller).
func newCallbackServer(t *testing.T) (*Server, *callbacks.Store, func(method, path string, body any) (int, []byte), *directFake) {
	t.Helper()
	store, err := callbacks.Open(filepath.Join(t.TempDir(), "callbacks.json"))
	if err != nil {
		t.Fatal(err)
	}
	var srv *Server
	ts, _, dp, tok := newTestServer(t, func(s *Server) { s.Callbacks = store; srv = s })
	dp.run(t, "s2", dp.root)
	dp.starts = nil
	req := func(method, path string, body any) (int, []byte) {
		var b []byte
		if body != nil {
			b, _ = json.Marshal(body)
		}
		resp, out := do(t, ts, tok, method, path, b, "application/json")
		return resp.StatusCode, out
	}
	return srv, store, req, dp
}

func Test停止の通知を登録すると今のターンを基準に呼び出し元を記録する(t *testing.T) {
	_, store, req, _ := newCallbackServer(t)
	code, body := req("PUT", "/v1/sessions/fake:s1/callback", map[string]string{"sessionId": "fake:s2", "events": "done"})
	if code != http.StatusOK {
		t.Fatalf("status %d: %s", code, body)
	}
	var got map[string]string
	json.Unmarshal(body, &got)
	if got["target"] != "fake:s1" || got["sessionId"] != "fake:s2" || got["events"] != "done" {
		t.Fatalf("response = %v", got)
	}
	c, ok := store.Get("fake:s1")
	if !ok || c.To != "fake:s2" || c.Baseline == "" {
		t.Fatalf("callback = %#v, %v (a finished turn should be the baseline)", c, ok)
	}

	code, body = req("DELETE", "/v1/sessions/fake:s1/callback", nil)
	if code != http.StatusOK || string(body) != "{\"removed\":true}\n" {
		t.Fatalf("delete: %d %s", code, body)
	}
	if _, ok := store.Get("fake:s1"); ok {
		t.Fatal("the callback is still there")
	}
}

func Test停止の通知は稼働していない呼び出し元や自分自身には登録しない(t *testing.T) {
	_, store, req, _ := newCallbackServer(t)
	for name, body := range map[string]map[string]string{
		"offline caller": {"sessionId": "fake:old"},
		"unknown caller": {"sessionId": "nobody:x"},
		"itself":         {"sessionId": "fake:s1"},
		"no caller":      {},
		"bad events":     {"sessionId": "fake:s2", "events": "always"},
	} {
		if code, out := req("PUT", "/v1/sessions/fake:s1/callback", body); code != http.StatusBadRequest {
			t.Errorf("%s: status %d: %s", name, code, out)
		}
	}
	if code, out := req("PUT", "/v1/sessions/fake:old/callback", map[string]string{"sessionId": "fake:s2"}); code != http.StatusBadRequest {
		t.Errorf("offline target: status %d: %s", code, out)
	}
	if _, ok := store.Get("fake:s1"); ok {
		t.Fatal("registered anyway")
	}
	_, caps := req("GET", "/v1/capabilities", nil)
	var c map[string]any
	json.Unmarshal(caps, &c)
	if c["callbacks"] != true {
		t.Fatalf("capabilities = %s", caps)
	}
}

func Test起動と同時に停止の通知を登録し呼び出し元が不正なら起動しない(t *testing.T) {
	_, store, req, dp := newCallbackServer(t)
	code, body := req("POST", "/v1/sessions", map[string]any{"provider": "fake", "cwd": dp.root, "prompt": "hi", "trust": true,
		"callback": map[string]string{"sessionId": "fake:old"}})
	if code != http.StatusBadRequest || len(dp.starts) != 0 {
		t.Fatalf("status %d (%s), starts %v", code, body, dp.starts)
	}

	code, body = req("POST", "/v1/sessions", map[string]any{"provider": "fake", "cwd": dp.root, "prompt": "hi", "trust": true,
		"callback": map[string]string{"sessionId": "fake:s2"}})
	if code != http.StatusCreated {
		t.Fatalf("status %d: %s", code, body)
	}
	var res struct {
		SessionID string            `json:"sessionId"`
		Callback  map[string]string `json:"callback"`
	}
	json.Unmarshal(body, &res)
	if res.Callback["target"] != res.SessionID || res.Callback["sessionId"] != "fake:s2" || res.Callback["events"] != "stopped" {
		t.Fatalf("response = %s", body)
	}
	if c, ok := store.Get(res.SessionID); !ok || c.Baseline != "" {
		t.Fatalf("callback = %#v, %v (a new session reports its first stop)", c, ok)
	}
}

func Test中断とアーカイブでは停止の通知を取り消す(t *testing.T) {
	_, store, req, _ := newCallbackServer(t)
	req("PUT", "/v1/sessions/fake:s1/callback", map[string]string{"sessionId": "fake:s2"})
	if code, body := req("POST", "/v1/sessions/fake:s1/interrupt", nil); code != http.StatusAccepted {
		t.Fatalf("interrupt: %d %s", code, body)
	}
	if _, ok := store.Get("fake:s1"); ok {
		t.Fatal("interrupt kept the callback")
	}

	req("PUT", "/v1/sessions/fake:s1/callback", map[string]string{"sessionId": "fake:s2"})
	if code, body := req("POST", "/v1/sessions/fake:s1/archive", nil); code != http.StatusOK {
		t.Fatalf("archive: %d %s", code, body)
	}
	if _, ok := store.Get("fake:s1"); ok {
		t.Fatal("archive kept the callback")
	}
}

func Test停止の通知は呼び出し元へメッセージとして届きアーカイブ済みには届けない(t *testing.T) {
	srv, _, _, dp := newCallbackServer(t)
	ctx := context.Background()
	if err := srv.DeliverCallback(ctx, "fake:s2", "[hc] 完了: fake:s1"); err != nil {
		t.Fatal(err)
	}
	if n := len(dp.sent); n != 1 || dp.sent[0].Text != "[hc] 完了: fake:s1" {
		t.Fatalf("sent = %+v", dp.sent)
	}

	// A caller that stopped is resumed to get it.
	dp.DirectStop(ctx, "s2")
	if err := srv.DeliverCallback(ctx, "fake:old", "[hc] 完了: fake:s1"); err != nil {
		t.Fatalf("offline caller: %v", err)
	}
	if n := len(dp.sent); n != 2 {
		t.Fatalf("sent = %+v", dp.sent)
	}

	srv.Archive.Add("fake:s2")
	if err := srv.DeliverCallback(ctx, "fake:s2", "x"); !errors.Is(err, callbacks.ErrUndeliverable) {
		t.Fatalf("archived caller: err = %v", err)
	}
}
