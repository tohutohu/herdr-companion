package api

import (
	"encoding/json"
	"net/http"
	"net/url"
	"path/filepath"
	"strings"
	"testing"

	"github.com/tohutohu/herdr-android-client/gateway/internal/favorites"
	"github.com/tohutohu/herdr-android-client/gateway/internal/projects"
)

func Testプロジェクトの通知を変えるとセッションに所属と段階が付く(t *testing.T) {
	store, err := favorites.Open(filepath.Join(t.TempDir(), "favorites.json"))
	if err != nil {
		t.Fatal(err)
	}
	ts, fp, _, tok := newTestServer(t, func(s *Server) {
		s.Favorites = store
		s.Projects = &projects.Resolver{Store: store}
		s.Sessions.Annotate = s.Projects.Annotate
	})
	if _, err := store.Add(fp.root, nil); err != nil {
		t.Fatal(err)
	}

	resp, body := do(t, ts, tok, "PATCH", "/v1/projects", []byte(`{"path":`+jsonString(fp.root)+`,"name":"Bot","notify":"off"}`), "application/json")
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("patch %d %s", resp.StatusCode, body)
	}
	resp, body = do(t, ts, tok, "GET", "/v1/projects", nil, "")
	var list struct{ Projects []favorites.Project }
	json.Unmarshal(body, &list)
	if resp.StatusCode != 200 || len(list.Projects) != 1 || list.Projects[0] != (favorites.Project{Path: fp.root, Name: "Bot", Notify: "off"}) {
		t.Fatalf("list %d %s", resp.StatusCode, body)
	}

	_, body = do(t, ts, tok, "GET", "/v1/sessions/fake:s1", nil, "")
	var sess struct{ ProjectPath, ProjectNotify string }
	json.Unmarshal(body, &sess)
	if sess.ProjectPath != fp.root || sess.ProjectNotify != "off" {
		t.Fatalf("session = %s", body)
	}

	for _, c := range []struct {
		body string
		want int
	}{
		{`{"path":"/not/registered","notify":"off"}`, http.StatusNotFound},
		{`{"path":` + jsonString(fp.root) + `,"notify":"loud"}`, http.StatusBadRequest},
		{`{"notify":"off"}`, http.StatusBadRequest},
	} {
		if resp, body := do(t, ts, tok, "PATCH", "/v1/projects", []byte(c.body), "application/json"); resp.StatusCode != c.want {
			t.Errorf("%s: %d %s", c.body, resp.StatusCode, body)
		}
	}
	_, body = do(t, ts, tok, "GET", "/v1/capabilities", nil, "")
	if !json.Valid(body) || !strings.Contains(string(body), `"projects":true`) {
		t.Fatalf("capabilities = %s", body)
	}
}

func Test通知を切ったプロジェクトのセッションに個別の段階を付けられる(t *testing.T) {
	store, err := favorites.Open(filepath.Join(t.TempDir(), "favorites.json"))
	if err != nil {
		t.Fatal(err)
	}
	levels, err := projects.OpenSessionLevels(filepath.Join(t.TempDir(), "session-notify.json"))
	if err != nil {
		t.Fatal(err)
	}
	ts, fp, _, tok := newTestServer(t, func(s *Server) {
		s.Favorites = store
		s.Projects = &projects.Resolver{Store: store, Sessions: levels}
		s.Sessions.Annotate = s.Projects.Annotate
	})
	if _, err := store.Add(fp.root, nil); err != nil {
		t.Fatal(err)
	}
	off := "off"
	if _, err := store.Update(fp.root, nil, &off); err != nil {
		t.Fatal(err)
	}

	var sess struct{ ProjectNotify, Notify string }
	resp, body := do(t, ts, tok, "POST", "/v1/sessions/fake:s1/notify", []byte(`{"notify":"all"}`), "application/json")
	json.Unmarshal(body, &sess)
	if resp.StatusCode != http.StatusOK || sess.ProjectNotify != "off" || sess.Notify != "all" {
		t.Fatalf("set %d %s", resp.StatusCode, body)
	}
	_, body = do(t, ts, tok, "GET", "/v1/sessions", nil, "")
	if !strings.Contains(string(body), `"notify":"all"`) {
		t.Fatalf("list = %s", body)
	}

	sess.Notify = ""
	resp, body = do(t, ts, tok, "POST", "/v1/sessions/fake:s1/notify", []byte(`{"notify":""}`), "application/json")
	json.Unmarshal(body, &sess)
	if resp.StatusCode != http.StatusOK || sess.Notify != "" || strings.Contains(string(body), `"notify"`) {
		t.Fatalf("clear %d %s", resp.StatusCode, body)
	}

	for _, c := range []struct {
		path, body string
		want       int
	}{
		{"/v1/sessions/fake:s1/notify", `{"notify":"loud"}`, http.StatusBadRequest},
		{"/v1/sessions/fake:missing/notify", `{"notify":"all"}`, http.StatusNotFound},
	} {
		if resp, body := do(t, ts, tok, "POST", c.path, []byte(c.body), "application/json"); resp.StatusCode != c.want {
			t.Errorf("%s %s: %d %s", c.path, c.body, resp.StatusCode, body)
		}
	}
	if levels.Get("fake:missing") != "" {
		t.Error("a level was kept for an unknown session")
	}
	_, body = do(t, ts, tok, "GET", "/v1/capabilities", nil, "")
	if !strings.Contains(string(body), `"sessionNotify":true`) {
		t.Fatalf("capabilities = %s", body)
	}
}

func Testアーカイブ一覧をプロジェクトで絞れる(t *testing.T) {
	store, err := favorites.Open(filepath.Join(t.TempDir(), "favorites.json"))
	if err != nil {
		t.Fatal(err)
	}
	ts, fp, _, tok := newTestServer(t, func(s *Server) {
		s.Favorites = store
		s.Projects = &projects.Resolver{Store: store}
		s.Sessions.Annotate = s.Projects.Annotate
	})
	do(t, ts, tok, "POST", "/v1/sessions/archive", []byte(`{"ids":["fake:s1","fake:old"]}`), "application/json")

	page := func(query string) (string, int) {
		t.Helper()
		resp, body := do(t, ts, tok, "GET", "/v1/sessions?archived=true"+query, nil, "")
		if resp.StatusCode != http.StatusOK {
			t.Fatalf("status %d: %s", resp.StatusCode, body)
		}
		var got struct{ NextOffset int }
		json.Unmarshal(body, &got)
		return strings.Join(sessionIDs(t, body), ","), got.NextOffset
	}
	in := "&project=" + url.QueryEscape(fp.root)

	// どのプロジェクトにも登録していない間は「その他」に入る
	if ids, next := page("&project=&limit=30"); ids != "fake:old,fake:s1" || next != 0 {
		t.Errorf("no project = %q, next %d", ids, next)
	}
	if ids, next := page(in + "&limit=30"); ids != "" || next != 0 {
		t.Errorf("unregistered project = %q, next %d", ids, next)
	}

	if _, err := store.Add(fp.root, nil); err != nil {
		t.Fatal(err)
	}
	if ids, next := page(in + "&limit=1"); ids != "fake:old" || next != 1 {
		t.Errorf("first page = %q, next %d", ids, next)
	}
	if ids, next := page(in + "&offset=1&limit=1"); ids != "fake:s1" || next != 0 {
		t.Errorf("second page = %q, next %d", ids, next)
	}
	if ids, next := page(in); ids != "fake:old,fake:s1" || next != 0 {
		t.Errorf("all = %q, next %d", ids, next)
	}
	if ids, next := page("&project=&limit=30"); ids != "" || next != 0 {
		t.Errorf("no project after registering = %q, next %d", ids, next)
	}
	// 絞らなければこれまでどおり
	if ids, _ := page("&limit=30"); ids != "fake:old,fake:s1" {
		t.Errorf("unfiltered = %q", ids)
	}
}
