package projects

import (
	"encoding/json"
	"errors"
	"fmt"
	"maps"
	"os"
	"path/filepath"
	"sync"

	"github.com/tohutohu/herdr-android-client/gateway/internal/favorites"
	"github.com/tohutohu/herdr-android-client/gateway/internal/model"
)

// ErrInvalidLevel: not a notification level.
var ErrInvalidLevel = errors.New("invalid notification level")

// SessionLevels keeps the notification level the user set on single
// sessions. A session with one ignores its project's level, so one session
// of a silenced project can still push (docs/api.md#プロジェクト).
type SessionLevels struct {
	path string

	mu     sync.Mutex
	levels map[string]string // gateway session id -> level
}

type sessionLevelsFile struct {
	Sessions map[string]string `json:"sessions"`
}

// OpenSessionLevels loads the store; a missing file is an empty store.
func OpenSessionLevels(path string) (*SessionLevels, error) {
	s := &SessionLevels{path: path, levels: map[string]string{}}
	b, err := os.ReadFile(path)
	if errors.Is(err, os.ErrNotExist) {
		return s, nil
	}
	if err != nil {
		return nil, err
	}
	var f sessionLevelsFile
	if err := json.Unmarshal(b, &f); err != nil {
		return nil, err
	}
	for id, level := range f.Sessions {
		if favorites.ValidNotify(level) {
			s.levels[id] = level
		}
	}
	return s, nil
}

// Get returns the session's own level; "" when it follows its project.
func (s *SessionLevels) Get(id string) string {
	if s == nil {
		return ""
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.levels[id]
}

// Set gives the session its own level; "" returns it to its project's.
func (s *SessionLevels) Set(id, level string) error {
	if level != "" && !favorites.ValidNotify(level) {
		return errors.Join(ErrInvalidLevel, fmt.Errorf("notify must be %s, %s, %s or empty (the project's level)",
			favorites.NotifyAll, favorites.NotifyAttention, favorites.NotifyOff))
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.levels[id] == level {
		return nil
	}
	next := maps.Clone(s.levels)
	if level == "" {
		delete(next, id)
	} else {
		next[id] = level
	}
	b, err := json.MarshalIndent(sessionLevelsFile{Sessions: next}, "", "  ")
	if err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(s.path), 0o700); err != nil {
		return err
	}
	tmp := s.path + ".tmp"
	if err := os.WriteFile(tmp, b, 0o600); err != nil {
		return err
	}
	if err := os.Rename(tmp, s.path); err != nil {
		return err
	}
	s.levels = next
	return nil
}

// Level is the notification level in effect for the session: its own when
// the user set one, else its project's ("" is all).
func Level(s model.Session) string {
	if s.Notify != "" {
		return s.Notify
	}
	return s.ProjectNotify
}
