package api

import (
	"bytes"
	"encoding/json"
	"image"
	"image/png"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/tohutohu/herdr-android-client/gateway/internal/model"
)

func writePNG(t *testing.T, path string, w, h int, at time.Time) {
	t.Helper()
	img := image.NewRGBA(image.Rect(0, 0, w, h))
	for i := range img.Pix {
		img.Pix[i] = 0xff
	}
	var buf bytes.Buffer
	png.Encode(&buf, img)
	os.MkdirAll(filepath.Dir(path), 0o755)
	if err := os.WriteFile(path, buf.Bytes(), 0o644); err != nil {
		t.Fatal(err)
	}
	os.Chtimes(path, at, at)
}

func Test画像は認証トークンが必要で作業フォルダの外や画像以外は返さない(t *testing.T) {
	ts, fp, _, tok := newTestServer(t)
	outside := t.TempDir()
	writePNG(t, filepath.Join(outside, "secret.png"), 10, 10, time.Now())
	writePNG(t, filepath.Join(fp.root, "ok.png"), 10, 10, time.Now())
	os.Symlink(outside, filepath.Join(fp.root, "link"))
	os.WriteFile(filepath.Join(fp.root, "fake.png"), []byte("text"), 0o644)
	fp.fileRoots = []string{outside} // shared folders are not the session's pictures
	const content = "/v1/sessions/fake:s1/images/content"
	if resp, _ := do(t, ts, "", "GET", content+"?path=ok.png", nil, ""); resp.StatusCode != http.StatusUnauthorized {
		t.Errorf("without token = %d", resp.StatusCode)
	}
	for q, want := range map[string]int{
		"?path=ok.png":            200,
		"?path=ok.png&max=16":     200,
		"":                        400,
		"?path=ok.png&max=0":      400,
		"?path=ok.png&max=999999": 400,
		"?path=missing.png":       404,
		"?path=" + url.QueryEscape(filepath.Join(outside, "secret.png")): 403,
		"?path=link/secret.png": 403,
		"?path=main.go":         415,
		"?path=fake.png":        415,
		"?path=fake.png&max=99": 415,
	} {
		if resp, body := do(t, ts, tok, "GET", content+q, nil, ""); resp.StatusCode != want {
			t.Errorf("%s = %d %s, want %d", q, resp.StatusCode, body, want)
		}
	}
	rel, _ := filepath.Rel(fp.root, filepath.Join(outside, "secret.png"))
	if resp, _ := do(t, ts, tok, "GET", content+"?path="+url.QueryEscape(rel), nil, ""); resp.StatusCode != 403 {
		t.Errorf("%s = %d", rel, resp.StatusCode)
	}
}

func Test変わっていない縮小画像は304で返す(t *testing.T) {
	ts, fp, _, tok := newTestServer(t)
	p := filepath.Join(fp.root, "a.png")
	writePNG(t, p, 100, 100, time.Now().Add(-time.Minute))
	get := func(etag string) *http.Response {
		req, _ := http.NewRequest("GET", ts.URL+"/v1/sessions/fake:s1/images/content?path=a.png&max=50", nil)
		req.Header.Set("Authorization", "Bearer "+tok)
		req.Header.Set("If-None-Match", etag)
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		resp.Body.Close()
		return resp
	}
	etag := get("").Header.Get("ETag")
	if resp := get(etag); etag == "" || resp.StatusCode != http.StatusNotModified {
		t.Errorf("%q: %d", etag, resp.StatusCode)
	}
	writePNG(t, p, 120, 120, time.Now())
	if resp := get(etag); resp.StatusCode != 200 {
		t.Errorf("replaced: %d", resp.StatusCode)
	}
}

func Test返答が挙げた画像ファイルには表示用のURLが付く(t *testing.T) {
	ts, fp, _, tok := newTestServer(t)
	writePNG(t, filepath.Join(fp.root, "shot.png"), 10, 10, time.Now())
	fp.history = []model.Message{{ID: "a", Role: model.RoleAssistant, Blocks: []model.Block{
		model.TextBlock("shot.png を撮りました"),
		{Type: model.BlockFile, Path: "shot.png"}, {Type: model.BlockFile, Path: "main.go"}, {Type: model.BlockFile, Path: "gone.png"},
	}}}
	_, body := do(t, ts, tok, "GET", "/v1/sessions/fake:s1/messages", nil, "")
	var res struct{ Messages []model.Message }
	if err := json.Unmarshal(body, &res); err != nil {
		t.Fatal(err)
	}
	blocks := res.Messages[0].Blocks
	if blocks[1].URL == "" || blocks[2].URL != "" || blocks[3].URL != "" {
		t.Fatalf("blocks = %+v", blocks)
	}
	if resp, _ := do(t, ts, tok, "GET", blocks[1].URL+"&max=480", nil, ""); resp.StatusCode != 200 {
		t.Errorf("url = %d", resp.StatusCode)
	}
	if fp.history[0].Blocks[1].URL != "" {
		t.Error("the provider's messages were changed")
	}
}
