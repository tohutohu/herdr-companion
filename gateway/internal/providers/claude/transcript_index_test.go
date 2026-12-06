package claude

import (
	"os"
	"path/filepath"
	"testing"
	"time"
)

func writeTranscriptFile(t *testing.T, path string, mod time.Time) {
	t.Helper()
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, []byte("{}\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.Chtimes(path, mod, mod); err != nil {
		t.Fatal(err)
	}
}

func Test索引は後から作られたtranscriptと消えたtranscriptを反映する(t *testing.T) {
	dir := t.TempDir()
	p := New(dir, nil)
	projects := filepath.Join(dir, "projects")
	now := time.Now()
	first := filepath.Join(projects, "-a", "aaaaaaaa-1.jsonl")
	writeTranscriptFile(t, first, now)

	if got, err := p.transcriptPath("aaaaaaaa-1"); err != nil || got != first {
		t.Fatalf("transcriptPath = %q, %v", got, err)
	}
	if _, err := p.transcriptPath("bbbbbbbb-2"); err == nil {
		t.Fatal("まだない transcript が見つかった")
	}

	// A new project directory and a new file in an existing one.
	second := filepath.Join(projects, "-b", "bbbbbbbb-2.jsonl")
	writeTranscriptFile(t, second, now)
	third := filepath.Join(projects, "-a", "cccccccc-3.jsonl")
	writeTranscriptFile(t, third, now)
	if got, err := p.transcriptPath("bbbbbbbb-2"); err != nil || got != second {
		t.Fatalf("新しいプロジェクトの transcriptPath = %q, %v", got, err)
	}
	if got, err := p.transcriptPath("cccccccc-3"); err != nil || got != third {
		t.Fatalf("既存プロジェクトに増えた transcriptPath = %q, %v", got, err)
	}

	if err := os.Remove(first); err != nil {
		t.Fatal(err)
	}
	if _, err := p.transcriptPath("aaaaaaaa-1"); err == nil {
		t.Fatal("消えた transcript が見つかった")
	}
}

func Test同じidが複数のプロジェクトにあれば新しい方を返す(t *testing.T) {
	dir := t.TempDir()
	p := New(dir, nil)
	now := time.Now()
	old := filepath.Join(dir, "projects", "-old", "dddddddd-4.jsonl")
	newer := filepath.Join(dir, "projects", "-new", "dddddddd-4.jsonl")
	writeTranscriptFile(t, old, now.Add(-time.Hour))
	writeTranscriptFile(t, newer, now)
	if got, err := p.transcriptPath("dddddddd-4"); err != nil || got != newer {
		t.Fatalf("transcriptPath = %q, %v", got, err)
	}
}

func Test一覧用の更新時刻は短い間だけ使い回す(t *testing.T) {
	dir := t.TempDir()
	p := New(dir, nil)
	projects := filepath.Join(dir, "projects")
	writeTranscriptFile(t, filepath.Join(projects, "-a", "eeeeeeee-5.jsonl"), time.Now())
	if got := len(p.index.all(projects)); got != 1 {
		t.Fatalf("all = %d 件", got)
	}
	writeTranscriptFile(t, filepath.Join(projects, "-a", "ffffffff-6.jsonl"), time.Now())
	if got := len(p.index.all(projects)); got != 1 {
		t.Fatalf("TTL 内なのに読み直した: %d 件", got)
	}
	p.index.statAt = time.Now().Add(-2 * recentStatTTL)
	if got := len(p.index.all(projects)); got != 2 {
		t.Fatalf("TTL 後に新しい transcript が入らない: %d 件", got)
	}
}
