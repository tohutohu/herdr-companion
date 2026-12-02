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
	"strings"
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

type imagesBody struct {
	Root   string
	Images []struct {
		Path, Name, URL, ThumbnailURL string
		Width, Height                 int
		Mentioned                     bool
	}
	More  bool
	Since *time.Time
}

func getImages(t *testing.T, body []byte) (imagesBody, string) {
	t.Helper()
	var res imagesBody
	if err := json.Unmarshal(body, &res); err != nil {
		t.Fatalf("%v: %s", err, body)
	}
	var names []string
	for _, i := range res.Images {
		names = append(names, i.Path)
	}
	return res, strings.Join(names, ",")
}

func Testセッションの画像一覧は開始後に変わったものと返答が挙げたものを返す(t *testing.T) {
	ts, fp, _, tok := newTestServer(t)
	start := time.Now().Add(-time.Hour)
	writePNG(t, filepath.Join(fp.root, "docs/screenshots/新 画面.png"), 800, 1600, start.Add(time.Minute))
	writePNG(t, filepath.Join(fp.root, "before.png"), 10, 10, start.Add(-time.Minute))
	writePNG(t, filepath.Join(fp.root, "named.png"), 10, 10, start.Add(-2*time.Minute))
	fp.history = []model.Message{
		{ID: "a", Role: model.RoleUser, Timestamp: start, Blocks: []model.Block{model.TextBlock("go")}},
		{ID: "b", Role: model.RoleAssistant, Timestamp: start, Blocks: []model.Block{{Type: model.BlockFile, Path: "named.png"}, {Type: model.BlockFile, Path: "gone.png"}}},
	}
	resp, body := do(t, ts, tok, "GET", "/v1/sessions/fake:s1/images", nil, "")
	res, names := getImages(t, body)
	if resp.StatusCode != 200 || names != "docs/screenshots/新 画面.png,named.png" || res.More || res.Since == nil || res.Root != fp.root {
		t.Fatalf("%d %s", resp.StatusCode, body)
	}
	if res.Images[0].Mentioned || !res.Images[1].Mentioned || res.Images[0].Width != 800 {
		t.Errorf("images = %+v", res.Images)
	}

	resp, data := do(t, ts, tok, "GET", res.Images[0].URL, nil, "")
	if cfg, format, _ := image.DecodeConfig(bytes.NewReader(data)); resp.StatusCode != 200 || format != "png" || cfg.Width != 800 || resp.Header.Get("Content-Type") != "image/png" {
		t.Errorf("original: %d %s %+v", resp.StatusCode, format, cfg)
	}
	resp, data = do(t, ts, tok, "GET", res.Images[0].ThumbnailURL, nil, "")
	if cfg, format, _ := image.DecodeConfig(bytes.NewReader(data)); resp.StatusCode != 200 || format != "jpeg" || cfg.Width != 240 || cfg.Height != 480 || resp.Header.Get("Content-Type") != "image/jpeg" {
		t.Errorf("thumbnail: %d %s %+v", resp.StatusCode, format, cfg)
	}

	_, body = do(t, ts, tok, "GET", "/v1/sessions/fake:s1/images?scope=all", nil, "")
	if _, names = getImages(t, body); names != "docs/screenshots/新 画面.png,before.png,named.png" {
		t.Errorf("all = %s", names)
	}
	_, body = do(t, ts, tok, "GET", "/v1/sessions/fake:s1/images?scope=all&limit=1", nil, "")
	if res, names = getImages(t, body); names != "docs/screenshots/新 画面.png" || !res.More {
		t.Errorf("limit = %s %v", names, res.More)
	}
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
	for _, p := range []string{"/v1/sessions/fake:s1/images", content + "?path=ok.png"} {
		if resp, _ := do(t, ts, "", "GET", p, nil, ""); resp.StatusCode != http.StatusUnauthorized {
			t.Errorf("%s without token = %d", p, resp.StatusCode)
		}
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
	for q, want := range map[string]int{"?scope=other": 400, "?limit=0": 400, "?limit=x": 400} {
		if resp, _ := do(t, ts, tok, "GET", "/v1/sessions/fake:s1/images"+q, nil, ""); resp.StatusCode != want {
			t.Errorf("%s = %d", q, resp.StatusCode)
		}
	}
	if resp, _ := do(t, ts, tok, "GET", "/v1/sessions/fake:nope/images", nil, ""); resp.StatusCode != 404 {
		t.Errorf("unknown session = %d", resp.StatusCode)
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
