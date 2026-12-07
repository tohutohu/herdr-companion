package codex

import (
	"context"
	"fmt"
	"testing"
	"time"
)

func Test最近のスレッドは全ページを読み古いものも返す(t *testing.T) {
	p, srv, _ := newDirectProvider(t)
	old := time.Now().Add(-400 * 24 * time.Hour).Unix()
	// Three pages: the cursor is the index of the next page.
	pages := [][]map[string]any{
		{{"id": "t1", "updatedAt": old + 5}, {"id": "t2", "updatedAt": old + 4}},
		{{"id": "t3", "updatedAt": old + 3}, {"id": "t4", "updatedAt": old + 2}},
		{{"id": "t5", "updatedAt": old + 1}},
	}
	srv.list = func(params map[string]any) any {
		n := 0
		if c, _ := params["cursor"].(string); c != "" {
			fmt.Sscan(c, &n)
		}
		res := map[string]any{"data": pages[n]}
		if n+1 < len(pages) {
			res["nextCursor"] = fmt.Sprint(n + 1)
		}
		return res
	}
	got, err := p.Recent(context.Background(), time.Time{})
	if err != nil {
		t.Fatal(err)
	}
	var ids []string
	for _, s := range got {
		ids = append(ids, s.NativeID)
	}
	if fmt.Sprint(ids) != "[t1 t2 t3 t4 t5]" {
		t.Fatalf("ids = %v", ids)
	}
}

func Test全スレッドの一覧は短時間使い回す(t *testing.T) {
	p, srv, _ := newDirectProvider(t)
	calls := 0
	srv.list = func(map[string]any) any {
		calls++
		return map[string]any{"data": []map[string]any{{"id": "t1", "updatedAt": 1}}}
	}
	for range 3 {
		got, err := p.Recent(context.Background(), time.Time{})
		if err != nil || len(got) != 1 {
			t.Fatalf("got=%v err=%v", got, err)
		}
	}
	if calls != 1 {
		t.Fatalf("thread/list calls = %d, want 1", calls)
	}
}

func Test最近のスレッドは指定時刻より古いページを読まない(t *testing.T) {
	p, srv, _ := newDirectProvider(t)
	now := time.Now().Unix()
	calls := 0
	srv.list = func(map[string]any) any {
		calls++
		return map[string]any{"data": []map[string]any{{"id": "new", "updatedAt": now}, {"id": "old", "updatedAt": now - 7200}}, "nextCursor": "more"}
	}
	got, err := p.Recent(context.Background(), time.Now().Add(-time.Hour))
	if err != nil || len(got) != 1 || got[0].NativeID != "new" || calls != 1 {
		t.Fatalf("got=%v err=%v calls=%d", got, err, calls)
	}
}
