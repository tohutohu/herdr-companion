package claude

import (
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

// recentStatTTL is how long RecentExcluding reuses the modification times it
// read. Session lists are polled by every client, and stat'ing thousands of
// transcripts per request kept the gateway busy.
const recentStatTTL = time.Second

// transcriptIndex lists <configDir>/projects/*/*.jsonl without reading every
// project directory on each lookup. A directory is read again only when its
// modification time changes, which happens when a file is created, removed or
// renamed in it (appending to a transcript does not change it).
type transcriptIndex struct {
	mu   sync.Mutex
	dirs map[string]indexedDir
	// byID maps a session id to its transcripts (normally one; the same id can
	// appear under several projects).
	byID map[string][]string

	statMu  sync.Mutex
	statAt  time.Time
	statted []statted
}

type indexedDir struct {
	mod   time.Time
	names []string // *.jsonl file names
}

type statted struct {
	path string
	mod  time.Time
}

// refresh brings the index up to date. The caller holds i.mu.
func (i *transcriptIndex) refresh(projects string) {
	entries, err := os.ReadDir(projects)
	if err != nil {
		i.dirs, i.byID = nil, map[string][]string{}
		return
	}
	next := make(map[string]indexedDir, len(entries))
	changed := i.byID == nil
	for _, e := range entries {
		// Glob followed symlinks to directories too, so stat rather than e.Type().
		dir := filepath.Join(projects, e.Name())
		st, err := os.Stat(dir)
		if err != nil || !st.IsDir() {
			continue
		}
		if old, ok := i.dirs[dir]; ok && old.mod.Equal(st.ModTime()) {
			next[dir] = old
			continue
		}
		changed = true
		files, err := os.ReadDir(dir)
		if err != nil {
			continue
		}
		var names []string
		for _, f := range files {
			if strings.HasSuffix(f.Name(), ".jsonl") {
				names = append(names, f.Name())
			}
		}
		next[dir] = indexedDir{mod: st.ModTime(), names: names}
	}
	if len(next) != len(i.dirs) {
		changed = true
	}
	i.dirs = next
	if !changed {
		return
	}
	byID := map[string][]string{}
	for dir, d := range next {
		for _, n := range d.names {
			id := strings.TrimSuffix(n, ".jsonl")
			byID[id] = append(byID[id], filepath.Join(dir, n))
		}
	}
	i.byID = byID
}

// paths returns the transcripts named <id>.jsonl.
func (i *transcriptIndex) paths(projects, id string) []string {
	i.mu.Lock()
	defer i.mu.Unlock()
	i.refresh(projects)
	return append([]string(nil), i.byID[id]...)
}

// all returns every transcript with its modification time, reusing the
// previous read for recentStatTTL.
func (i *transcriptIndex) all(projects string) []statted {
	i.statMu.Lock()
	defer i.statMu.Unlock()
	if i.statted != nil && time.Since(i.statAt) < recentStatTTL {
		return i.statted
	}
	i.mu.Lock()
	i.refresh(projects)
	var paths []string
	for _, ps := range i.byID {
		paths = append(paths, ps...)
	}
	i.mu.Unlock()
	out := make([]statted, 0, len(paths))
	for _, p := range paths {
		if st, err := os.Stat(p); err == nil {
			out = append(out, statted{p, st.ModTime()})
		}
	}
	i.statted, i.statAt = out, time.Now()
	return out
}
