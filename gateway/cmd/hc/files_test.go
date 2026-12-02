package main

import (
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/tohutohu/herdr-android-client/gateway/internal/model"
)

func filesGateway(paths ...string) *fakeGateway {
	list := []map[string]any{}
	for _, p := range paths {
		f := map[string]any{"path": p, "size": 2048, "source": "reply", "mentionedAt": time.Now(),
			"downloadUrl": "/v1/sessions/claude:aaaa1111/files/content?path=" + url.QueryEscape(p) + "&download=1"}
		if strings.HasSuffix(p, ".png") {
			f["thumbnailUrl"] = "/v1/sessions/claude:aaaa1111/images/content?path=" + url.QueryEscape(p) + "&v=1&max=480"
		}
		list = append(list, f)
	}
	return &fakeGateway{
		sessions: []model.Session{{ID: "claude:aaaa1111", Provider: "claude", Status: model.StatusCompleted}},
		files:    list,
	}
}

func Test会話に出たファイルを一覧し名前やフォルダで選んで保存する(t *testing.T) {
	g := filesGateway("docs/screenshots/ホーム.png", "docs/報告.md", "other/app.apk")
	g.files = append(g.files, map[string]any{"path": "gone.md", "source": "reply", "missing": true})
	a, _ := newTestApp(t, g)
	if out := a.mustRun(t, "files", "aaaa"); !strings.Contains(out, "2 KB  docs/報告.md") || !strings.Contains(out, "(no longer there)  gone.md") || !strings.Contains(out, "hc files aaaa [NAME...] --save DIR") {
		t.Errorf("list:\n%s", out)
	}
	dir := t.TempDir()
	out := a.mustRun(t, "files", "aaaa", "docs", "--save", dir)
	want := filepath.Join(dir, "docs/報告.md")
	if strings.Count(out, "\n") != 2 || !strings.Contains(out, want+"\n") {
		t.Errorf("saved:\n%s", out)
	}
	if b, err := os.ReadFile(want); err != nil || string(b) != "bytes of docs/報告.md" {
		t.Errorf("%q %v", b, err)
	}
	// Only pictures are scaled.
	if out := a.mustRun(t, "files", "aaaa", "ホーム.png", "app.apk", "--save", dir, "--max", "800"); out != filepath.Join(dir, "docs/screenshots/ホーム.jpg")+"\n"+filepath.Join(dir, "other/app.apk")+"\n" {
		t.Errorf("scaled:\n%s", out)
	}
	if out := a.mustRun(t, "files", "aaaa", "nothing.png"); !strings.Contains(out, "no files mentioned match nothing.png") {
		t.Errorf("no match:\n%s", out)
	}
}

func Test保存先のフォルダの外にはファイルを書かない(t *testing.T) {
	a, _ := newTestApp(t, filesGateway("../../evil.md", "/abs/else.md"))
	dir := t.TempDir()
	out := a.mustRun(t, "files", "aaaa", "--save", dir)
	if out != filepath.Join(dir, "evil.md")+"\n"+filepath.Join(dir, "else.md")+"\n" {
		t.Errorf("saved:\n%s", out)
	}
}

func Testファイル一覧に対応しないGatewayでは更新を促す(t *testing.T) {
	g := filesGateway()
	g.files = nil
	a, out := newTestApp(t, g)
	if code := a.run([]string{"files", "aaaa"}); code != 1 || !strings.Contains(out.String(), "update the Gateway") {
		t.Errorf("code %d: %s", code, out)
	}
}

func Test返答がファイルを挙げたら取り出すコマンドを添える(t *testing.T) {
	g := filesGateway()
	g.messages = map[string][]model.Message{"claude:aaaa1111": {{ID: "m1", Role: model.RoleAssistant, Blocks: []model.Block{
		model.TextBlock("撮りました"), {Type: model.BlockFile, Path: "docs/a.png"}, {Type: model.BlockFile, Path: "main.go"}}}}}
	a, _ := newTestApp(t, g)
	out := a.mustRun(t, "read", "aaaa")
	if !strings.Contains(out, "[file docs/a.png]\n[file main.go]\n(to get files: hc files aaaa [NAME...] --save DIR)") {
		t.Errorf("read:\n%s", out)
	}
}
