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

func imagesGateway(paths ...string) *fakeGateway {
	var list []map[string]any
	for _, p := range paths {
		list = append(list, map[string]any{"path": p, "size": 2048, "width": 1280, "height": 2856, "modifiedAt": time.Now(),
			"url": "/v1/sessions/claude:aaaa1111/images/content?path=" + url.QueryEscape(p) + "&v=1"})
	}
	return &fakeGateway{
		sessions: []model.Session{{ID: "claude:aaaa1111", Provider: "claude", Status: model.StatusCompleted}},
		images:   map[string]any{"root": "/w/app", "images": list},
	}
}

func Testセッションの画像を一覧し名前やフォルダで選んで保存する(t *testing.T) {
	a, _ := newTestApp(t, imagesGateway("docs/screenshots/ホーム.png", "docs/screenshots/b.png", "other/c.png"))
	if out := a.mustRun(t, "images", "aaaa"); !strings.Contains(out, "1280x2856  2 KB  docs/screenshots/ホーム.png") || !strings.Contains(out, "hc images aaaa --save DIR") {
		t.Errorf("list:\n%s", out)
	}
	dir := t.TempDir()
	out := a.mustRun(t, "images", "aaaa", "docs/screenshots", "--save", dir)
	want := filepath.Join(dir, "docs/screenshots/ホーム.png")
	if strings.Count(out, "\n") != 2 || !strings.HasPrefix(out, want+"\n") {
		t.Errorf("saved:\n%s", out)
	}
	if b, err := os.ReadFile(want); err != nil || string(b) != "bytes of docs/screenshots/ホーム.png" {
		t.Errorf("%q %v", b, err)
	}
	if out := a.mustRun(t, "images", "aaaa", "c.png", "--save", dir, "--max", "800"); out != filepath.Join(dir, "other/c.jpg")+"\n" {
		t.Errorf("scaled:\n%s", out)
	}
	if out := a.mustRun(t, "images", "aaaa", "nothing.png"); !strings.Contains(out, "no images match nothing.png") {
		t.Errorf("no match:\n%s", out)
	}
}

func Test保存先のフォルダの外には画像を書かない(t *testing.T) {
	a, _ := newTestApp(t, imagesGateway("../../evil.png", "/abs/else.png"))
	dir := t.TempDir()
	out := a.mustRun(t, "images", "aaaa", "--save", dir)
	if out != filepath.Join(dir, "evil.png")+"\n"+filepath.Join(dir, "else.png")+"\n" {
		t.Errorf("saved:\n%s", out)
	}
}

func Test画像一覧に対応しないGatewayでは更新を促す(t *testing.T) {
	g := imagesGateway()
	g.images = nil
	a, out := newTestApp(t, g)
	if code := a.run([]string{"images", "aaaa"}); code != 1 || !strings.Contains(out.String(), "update the Gateway") {
		t.Errorf("code %d: %s", code, out)
	}
}

func Test返答が挙げた画像には見るためのコマンドを添える(t *testing.T) {
	g := imagesGateway()
	g.messages = map[string][]model.Message{"claude:aaaa1111": {{ID: "m1", Role: model.RoleAssistant, Blocks: []model.Block{
		model.TextBlock("撮りました"), {Type: model.BlockFile, Path: "docs/a.png", URL: "/v1/x"}, {Type: model.BlockFile, Path: "main.go"}}}}}
	a, _ := newTestApp(t, g)
	out := a.mustRun(t, "read", "aaaa")
	if !strings.Contains(out, `hc images aaaa "docs/a.png" --save DIR`) || !strings.Contains(out, "[file main.go]") {
		t.Errorf("read:\n%s", out)
	}
}
