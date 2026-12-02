package api

import (
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/tohutohu/herdr-android-client/gateway/internal/model"
)

func Test会話に出たファイルをファイルごとに1件で新しい順に返す(t *testing.T) {
	ts, fp, _, tok := newTestServer(t)
	writePNG(t, filepath.Join(fp.root, "docs/新 画面.png"), 800, 1600, time.Now())
	os.WriteFile(filepath.Join(fp.root, "app.apk"), []byte("PK\x03\x04binary"), 0o644)
	os.WriteFile(filepath.Join(fp.root, "unmentioned.md"), []byte("x"), 0o644)
	at := func(min int) time.Time { return time.Date(2026, 12, 3, 1, min, 0, 0, time.UTC) }
	file := func(p string) model.Block { return model.Block{Type: model.BlockFile, Path: p, Size: 7} }
	fp.history = []model.Message{
		{ID: "a", Role: model.RoleAssistant, Timestamp: at(1), Blocks: []model.Block{model.TextBlock("作ります"), file("app.apk"), file("docs/新 画面.png")}},
		{ID: "b", Role: model.RoleAssistant, Timestamp: at(2), Blocks: []model.Block{model.TextBlock("Read main.go"), file("main.go")}},
		{ID: "c", Role: model.RoleAssistant, Timestamp: at(3), Blocks: []model.Block{model.TextBlock("app.apk と gone.md です"), file("app.apk"), file("gone.md")}},
		// Opening it again does not make it a tool's file or a newer mention.
		{ID: "d", Role: model.RoleAssistant, Timestamp: at(4), Blocks: []model.Block{model.TextBlock("Read docs/新 画面.png"), file("docs/新 画面.png")}},
	}
	get := func(q string) (files []mentionedFile, names string) {
		resp, body := do(t, ts, tok, "GET", "/v1/sessions/fake:s1/files/mentioned"+q, nil, "")
		var res struct{ Files []mentionedFile }
		if err := json.Unmarshal(body, &res); err != nil || resp.StatusCode != 200 {
			t.Fatalf("%d %v: %s", resp.StatusCode, err, body)
		}
		var list []string
		for _, f := range res.Files {
			list = append(list, f.Path+"@"+f.Source+"@"+f.MessageID)
		}
		return res.Files, strings.Join(list, " ")
	}
	files, names := get("")
	if names != "app.apk@reply@c gone.md@reply@c docs/新 画面.png@reply@a" {
		t.Fatalf("files = %s", names)
	}
	apk, gone, shot := files[0], files[1], files[2]
	if apk.Size != 10 || apk.ThumbnailURL != "" || apk.ModifiedAt == nil || apk.Missing {
		t.Errorf("apk = %+v", apk)
	}
	if !gone.Missing || gone.DownloadURL != "" {
		t.Errorf("gone = %+v", gone)
	}
	resp, body := do(t, ts, tok, "GET", apk.DownloadURL, nil, "")
	if resp.StatusCode != 200 || string(body) != "PK\x03\x04binary" || !strings.HasPrefix(resp.Header.Get("Content-Disposition"), "attachment") {
		t.Errorf("download = %d %q", resp.StatusCode, body)
	}
	if resp, _ := do(t, ts, tok, "GET", shot.ThumbnailURL, nil, ""); resp.StatusCode != 200 || resp.Header.Get("Content-Type") != "image/jpeg" {
		t.Errorf("thumbnail = %d %s", resp.StatusCode, resp.Header.Get("Content-Type"))
	}
	if _, names = get("?tools=1"); names != "app.apk@reply@c gone.md@reply@c main.go@tool@b docs/新 画面.png@reply@a" {
		t.Errorf("with tools = %s", names)
	}
}

func Test会話にファイルが出ていなければ空の一覧を返す(t *testing.T) {
	ts, _, _, tok := newTestServer(t)
	const path = "/v1/sessions/fake:s1/files/mentioned"
	if resp, body := do(t, ts, tok, "GET", path, nil, ""); resp.StatusCode != 200 || strings.TrimSpace(string(body)) != `{"files":[]}` {
		t.Errorf("%d %s", resp.StatusCode, body)
	}
	if resp, _ := do(t, ts, "", "GET", path, nil, ""); resp.StatusCode != http.StatusUnauthorized {
		t.Errorf("without token = %d", resp.StatusCode)
	}
	if resp, _ := do(t, ts, tok, "GET", "/v1/sessions/fake:nope/files/mentioned", nil, ""); resp.StatusCode != 404 {
		t.Errorf("unknown session = %d", resp.StatusCode)
	}
}
