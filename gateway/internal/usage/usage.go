// Package usage reports how much of the Claude / Codex subscription limits
// is left.
//
// Neither agent exposes this on its own CLI, and reading their credentials
// here would duplicate two OAuth flows. Claude's limits come from Claude Code
// itself, through the Agent SDK sidecar (CodexBar's Claude probe drives the
// `claude` TUI whenever it has no browser cookie, which takes half a minute).
// For Codex the gateway shells out to CodexBar
// (`brew install --cask codexbar`), which already speaks to its dashboard.
// Codex's separate Luna Reserve window is read through the existing Codex
// app-server connection when the account reports it. OpenCode Go is read
// through CodexBar's API source with the key DSH already uses, only while that
// key is configured. A fetch takes several
// seconds, so the result is polled in the background and served from cache;
// Android can force a fresh read.
package usage

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"math"
	"os"
	"os/exec"
	"slices"
	"strings"
	"sync"
	"time"

	"github.com/tohutohu/herdr-android-client/gateway/internal/model"
)

const (
	// DefaultCommand is the CodexBar CLI, linked into PATH by its cask.
	DefaultCommand = "codexbar"
	// Disabled turns usage reporting off from the config file.
	Disabled = "off"

	DefaultInterval = 5 * time.Minute
	fetchTimeout    = 60 * time.Second
)

// DefaultArgs asks CodexBar for Claude and Codex as JSON on stdout.
var DefaultArgs = []string{"usage", "--provider", "both", "--format", "json"}

// openCodeGoArgs reads OpenCode Go with an API key rather than browser
// cookies, so it works with the key the Gateway stores for DSH.
var openCodeGoArgs = []string{"usage", "--provider", "opencodego", "--source", "api", "--format", "json"}

// codexOnlyArgs is used when Claude is read from Claude Code instead.
var codexOnlyArgs = []string{"usage", "--provider", "codex", "--format", "json"}

// ClaudeProvider is the id of the Claude subscription.
const ClaudeProvider = "claude"

// ClaudeReader reads the Claude plan limits without CodexBar. A nil provider
// means plan limits do not apply to the account (an API key, for example).
type ClaudeReader interface {
	ReadClaudeUsage(context.Context) (*model.UsageProvider, error)
}

// OpenCodeGoProvider is CodexBar's id for the OpenCode Go subscription.
const OpenCodeGoProvider = "opencodego"

// ReserveWindowReader reads Codex's model-specific reserve quota. It is kept
// as a small interface so normal CodexBar usage remains testable without
// starting an app-server process.
type ReserveWindowReader interface {
	ReadReserveWindow(context.Context) (*model.UsageWindow, error)
}

type Service struct {
	cmd      string
	args     []string
	interval time.Duration
	timeout  time.Duration
	reserve  ReserveWindowReader
	claude   ClaudeReader
	// openCodeGoKey returns the current OpenCode Go API key, or "".
	openCodeGoKey func() string

	mu       sync.Mutex
	snap     model.Usage
	inflight chan struct{} // non-nil while a fetch runs; closed when it ends
}

// New returns nil when usage reporting is turned off.
func New(command string, interval time.Duration, reserve ...ReserveWindowReader) *Service {
	if command == "" {
		command = DefaultCommand
	}
	if command == Disabled || command == "none" {
		return nil
	}
	if interval <= 0 {
		interval = DefaultInterval
	}
	var reader ReserveWindowReader
	if len(reserve) > 0 {
		reader = reserve[0]
	}
	return &Service{
		cmd:      command,
		args:     DefaultArgs,
		interval: interval,
		timeout:  fetchTimeout,
		reserve:  reader,
	}
}

// WithOpenCodeGoKey also reports OpenCode Go whenever key returns a non-empty
// API key. It is read on every refresh, so a key added later is picked up.
func (s *Service) WithOpenCodeGoKey(key func() string) *Service {
	if s != nil {
		s.openCodeGoKey = key
	}
	return s
}

// WithClaude reads Claude's limits from reader and asks CodexBar for Codex only.
func (s *Service) WithClaude(reader ClaudeReader) *Service {
	if s != nil && reader != nil {
		s.claude = reader
		s.args = codexOnlyArgs
	}
	return s
}

// Snapshot returns the cached reading without touching the network.
func (s *Service) Snapshot() model.Usage {
	if s == nil {
		return model.Usage{Providers: []model.UsageProvider{}, Error: "usage reporting is disabled"}
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	out := s.snap
	out.Providers = append([]model.UsageProvider{}, s.snap.Providers...)
	return out
}

// Refresh reads the limits again. Callers that arrive while a read is running
// wait for it instead of starting a second one. A failed read keeps the
// previous providers and reports the error alongside them.
func (s *Service) Refresh(ctx context.Context) model.Usage {
	if s == nil {
		return s.Snapshot()
	}
	s.mu.Lock()
	if done := s.inflight; done != nil {
		s.mu.Unlock()
		select {
		case <-done:
		case <-ctx.Done():
		}
		return s.Snapshot()
	}
	done := make(chan struct{})
	s.inflight = done
	s.mu.Unlock()

	// Keep fetching even if the requesting client hangs up: the result is
	// cached for everyone.
	providers, err := s.fetch(context.WithoutCancel(ctx))

	s.mu.Lock()
	if err != nil {
		s.snap.Error = err.Error()
	} else {
		now := time.Now().UTC()
		s.snap = model.Usage{Providers: providers, FetchedAt: &now}
	}
	s.inflight = nil
	s.mu.Unlock()
	close(done)

	if err != nil {
		slog.Warn("usage refresh failed", "operation", "usage", "command", s.cmd, "error", err)
	}
	return s.Snapshot()
}

// Run refreshes in the background until ctx is done.
func (s *Service) Run(ctx context.Context) {
	if s == nil {
		return
	}
	for {
		s.Refresh(ctx)
		select {
		case <-ctx.Done():
			return
		case <-time.After(s.interval):
		}
	}
}

func (s *Service) fetch(ctx context.Context) ([]model.UsageProvider, error) {
	ctx, cancel := context.WithTimeout(ctx, s.timeout)
	defer cancel()
	// Claude, CodexBar and OpenCode Go are independent reads, so they run
	// side by side and a refresh takes as long as the slowest one.
	var claude, openCodeGo []model.UsageProvider
	var wg sync.WaitGroup
	wg.Add(2)
	go func() {
		defer wg.Done()
		claude = s.readClaude(ctx)
	}()
	go func() {
		defer wg.Done()
		openCodeGo = s.readOpenCodeGo(ctx)
	}()
	providers, err := s.run(ctx, s.args, nil)
	if err == nil {
		providers = s.addReserve(ctx, providers)
	}
	wg.Wait()
	if s.claude != nil {
		// Claude no longer depends on CodexBar, so its failure is Codex's alone.
		if err != nil {
			providers = []model.UsageProvider{{
				Provider: "codex", DisplayName: displayName("codex"), Windows: []model.UsageWindow{}, Error: err.Error(),
			}}
		}
		providers = append(claude, slices.DeleteFunc(providers, func(p model.UsageProvider) bool {
			return p.Provider == ClaudeProvider
		})...)
	} else if err != nil {
		return nil, err
	}
	if hasProvider(providers, OpenCodeGoProvider) {
		return providers, nil
	}
	return append(providers, openCodeGo...), nil
}

// readClaude returns Claude's entry: none without a reader or when plan
// limits do not apply, and an entry carrying the error when the read fails.
func (s *Service) readClaude(ctx context.Context) []model.UsageProvider {
	if s.claude == nil {
		return nil
	}
	p, err := s.claude.ReadClaudeUsage(ctx)
	if err != nil {
		slog.Debug("Claude usage refresh failed", "operation", "usage.claude", "error", err)
		return []model.UsageProvider{{
			Provider: ClaudeProvider, DisplayName: displayName(ClaudeProvider), Windows: []model.UsageWindow{}, Error: err.Error(),
		}}
	}
	if p == nil {
		return nil
	}
	return []model.UsageProvider{*p}
}

// run executes CodexBar with args and env added to the Gateway's environment.
func (s *Service) run(ctx context.Context, args, env []string) ([]model.UsageProvider, error) {
	cmd := exec.CommandContext(ctx, s.cmd, args...)
	if len(env) > 0 {
		cmd.Env = append(os.Environ(), env...)
	}
	var stdout, stderr bytes.Buffer
	cmd.Stdout, cmd.Stderr = &stdout, &stderr
	runErr := cmd.Run()
	providers, parseErr := parse(stdout.Bytes())
	if runErr != nil {
		err := runErr
		if errors.Is(err, exec.ErrNotFound) {
			return nil, fmt.Errorf("%s not found; install it with `brew install --cask codexbar`", s.cmd)
		}
		// CodexBar exits nonzero when any provider fails, but still writes
		// successful readings and provider-specific errors as JSON.
		var exitErr *exec.ExitError
		if errors.As(err, &exitErr) && ctx.Err() == nil && parseErr == nil && len(providers) > 0 {
			return providers, nil
		}
		if msg := firstLine(stderr.String()); msg != "" {
			return nil, fmt.Errorf("%s: %w: %s", s.cmd, err, msg)
		}
		return nil, fmt.Errorf("%s: %w", s.cmd, err)
	}
	if parseErr != nil {
		return nil, parseErr
	}
	return providers, nil
}

// readOpenCodeGo returns the OpenCode Go reading, or nothing without a key.
// Its failure is shown on that provider alone so it never hides the Claude
// and Codex limits.
func (s *Service) readOpenCodeGo(ctx context.Context) []model.UsageProvider {
	if s.openCodeGoKey == nil {
		return nil
	}
	key := strings.TrimSpace(s.openCodeGoKey())
	if key == "" {
		return nil
	}
	got, err := s.run(ctx, openCodeGoArgs, []string{"OPENCODE_API_KEY=" + key})
	if err != nil {
		slog.Debug("OpenCode Go usage refresh failed", "operation", "usage.opencodego", "error", err)
		got = []model.UsageProvider{{
			Provider:    OpenCodeGoProvider,
			DisplayName: displayName(OpenCodeGoProvider),
			Windows:     []model.UsageWindow{},
			Error:       strings.ReplaceAll(err.Error(), key, "…"),
		}}
	}
	var out []model.UsageProvider
	for _, p := range got {
		if p.Provider == OpenCodeGoProvider {
			p.Error = strings.ReplaceAll(p.Error, key, "…")
			out = append(out, p)
		}
	}
	return out
}

func (s *Service) addReserve(ctx context.Context, providers []model.UsageProvider) []model.UsageProvider {
	if s.reserve == nil || !hasProvider(providers, "codex") || hasReserveWindow(providers) {
		return providers
	}
	reserve, err := s.reserve.ReadReserveWindow(ctx)
	if err != nil {
		// CodexBar is still the source for the normal limits. Reserve is an
		// additive window, so an app-server error should not hide those values.
		slog.Debug("reserve limit refresh failed", "operation", "usage.reserve", "error", err)
		return providers
	}
	if reserve != nil {
		appendReserveWindow(providers, *reserve)
	}
	return providers
}

func hasProvider(providers []model.UsageProvider, name string) bool {
	for _, p := range providers {
		if p.Provider == name {
			return true
		}
	}
	return false
}

func hasReserveWindow(providers []model.UsageProvider) bool {
	for _, p := range providers {
		if p.Provider != "codex" {
			continue
		}
		for _, w := range p.Windows {
			if w.Key == "gpt-reserve" || strings.EqualFold(w.Key, "codex-gpt-reserve") ||
				strings.EqualFold(w.Scope, "gpt-reserve") || strings.EqualFold(w.Label, "gpt-reserve") {
				return true
			}
		}
	}
	return false
}

func appendReserveWindow(providers []model.UsageProvider, reserve model.UsageWindow) {
	for i := range providers {
		if providers[i].Provider != "codex" {
			continue
		}
		providers[i].Windows = append(providers[i].Windows, reserve)
		if providers[i].Error == "no limits reported" {
			providers[i].Error = ""
		}
		return
	}
}

func firstLine(s string) string {
	s = strings.TrimSpace(s)
	if i := strings.IndexByte(s, '\n'); i >= 0 {
		s = s[:i]
	}
	if len(s) > 200 {
		s = s[:200]
	}
	return s
}

// --- CodexBar JSON ---

type cbEntry struct {
	Provider string   `json:"provider"`
	Error    cbError  `json:"error"`
	Usage    *cbUsage `json:"usage"`
}

// Older reporters used a string; current CodexBar reports a structured error.
type cbError string

func (e *cbError) UnmarshalJSON(b []byte) error {
	var message string
	if err := json.Unmarshal(b, &message); err == nil {
		*e = cbError(message)
		return nil
	}
	var detail struct {
		Message string `json:"message"`
	}
	if err := json.Unmarshal(b, &detail); err != nil {
		return err
	}
	*e = cbError(detail.Message)
	return nil
}

type cbUsage struct {
	AccountEmail string `json:"accountEmail"`
	LoginMethod  string `json:"loginMethod"`
	Identity     struct {
		AccountEmail string `json:"accountEmail"`
		LoginMethod  string `json:"loginMethod"`
	} `json:"identity"`
	Primary          *cbWindow `json:"primary"`
	Secondary        *cbWindow `json:"secondary"`
	Tertiary         *cbWindow `json:"tertiary"`
	ExtraRateWindows []struct {
		ID     string    `json:"id"`
		Title  string    `json:"title"`
		Window *cbWindow `json:"window"`
	} `json:"extraRateWindows"`
	UpdatedAt string `json:"updatedAt"`
}

type cbWindow struct {
	UsedPercent   float64 `json:"usedPercent"`
	WindowMinutes int     `json:"windowMinutes"`
	ResetsAt      string  `json:"resetsAt"`
}

var displayNames = map[string]string{"claude": "Claude", "codex": "Codex", OpenCodeGoProvider: "OpenCode Go"}

// providerOrder keeps the list stable; the reporter's own order is not.
var providerOrder = []string{"claude", "codex", OpenCodeGoProvider}

func parse(b []byte) ([]model.UsageProvider, error) {
	var entries []cbEntry
	if err := json.Unmarshal(b, &entries); err != nil {
		return nil, fmt.Errorf("parse usage output: %w", err)
	}
	out := make([]model.UsageProvider, 0, len(entries))
	for _, e := range entries {
		if e.Provider == "" {
			continue
		}
		p := model.UsageProvider{
			Provider:    e.Provider,
			DisplayName: displayName(e.Provider),
			Windows:     []model.UsageWindow{},
			Error:       string(e.Error),
		}
		if e.Usage == nil {
			if p.Error == "" {
				p.Error = "no usage data"
			}
			out = append(out, p)
			continue
		}
		u := e.Usage
		p.Plan = firstNonEmpty(u.LoginMethod, u.Identity.LoginMethod)
		p.Account = firstNonEmpty(u.AccountEmail, u.Identity.AccountEmail)
		p.UpdatedAt = parseTime(u.UpdatedAt)
		for _, named := range []struct {
			key string
			w   *cbWindow
		}{{"primary", u.Primary}, {"secondary", u.Secondary}, {"tertiary", u.Tertiary}} {
			if win, ok := convert(named.key, "", named.w); ok {
				p.Windows = append(p.Windows, win)
			}
		}
		for _, x := range u.ExtraRateWindows {
			if win, ok := convert(x.ID, x.Title, x.Window); ok {
				p.Windows = append(p.Windows, win)
			}
		}
		if len(p.Windows) == 0 && p.Error == "" {
			p.Error = "no limits reported"
		}
		out = append(out, p)
	}
	slices.SortStableFunc(out, func(a, b model.UsageProvider) int {
		ra, rb := rank(a.Provider), rank(b.Provider)
		if ra != rb {
			return ra - rb
		}
		return strings.Compare(a.Provider, b.Provider)
	})
	return out, nil
}

func rank(provider string) int {
	if i := slices.Index(providerOrder, provider); i >= 0 {
		return i
	}
	return len(providerOrder)
}

func convert(key, scope string, w *cbWindow) (model.UsageWindow, bool) {
	if w == nil {
		return model.UsageWindow{}, false
	}
	label := windowLabel(w.WindowMinutes)
	if label == "" {
		label = key
	}
	return model.UsageWindow{
		Key:           key,
		Label:         label,
		Scope:         scope,
		UsedPercent:   clampPercent(w.UsedPercent),
		WindowMinutes: w.WindowMinutes,
		ResetsAt:      parseTime(w.ResetsAt),
	}, true
}

// windowLabel turns a window length into "5h" / "7d".
func windowLabel(minutes int) string {
	switch {
	case minutes <= 0:
		return ""
	case minutes%(60*24) == 0:
		return fmt.Sprintf("%dd", minutes/(60*24))
	case minutes%60 == 0:
		return fmt.Sprintf("%dh", minutes/60)
	default:
		return fmt.Sprintf("%dm", minutes)
	}
}

func clampPercent(v float64) int {
	n := int(math.Round(v))
	if n < 0 {
		return 0
	}
	if n > 100 {
		return 100
	}
	return n
}

func parseTime(s string) *time.Time {
	if s == "" {
		return nil
	}
	t, err := time.Parse(time.RFC3339, s)
	if err != nil {
		return nil
	}
	t = t.UTC()
	return &t
}

func displayName(provider string) string {
	if n, ok := displayNames[provider]; ok {
		return n
	}
	return provider
}

func firstNonEmpty(vs ...string) string {
	for _, v := range vs {
		if v != "" {
			return v
		}
	}
	return ""
}
