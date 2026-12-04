package usage

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"testing"
	"time"

	"github.com/tohutohu/herdr-android-client/gateway/internal/model"
)

const sample = `[
  {
    "provider": "codex",
    "source": "oauth",
    "usage": {
      "accountEmail": "user@example.com",
      "loginMethod": "prolite",
      "primary": null,
      "secondary": {"resetsAt": "2026-09-19T22:00:14Z", "usedPercent": 53, "windowMinutes": 10080},
      "tertiary": null,
      "updatedAt": "2026-09-17T22:01:17Z"
    }
  },
  {
    "provider": "claude",
    "usage": {
      "identity": {"providerID": "claude"},
      "primary": {"resetsAt": "2026-09-18T02:30:00Z", "usedPercent": 16.4, "windowMinutes": 300},
      "secondary": {"resetsAt": "2026-09-19T01:00:00Z", "usedPercent": 11, "windowMinutes": 10080},
      "extraRateWindows": [
        {"id": "claude-weekly-scoped-fable", "title": "Fable only",
         "window": {"resetsAt": "2026-09-19T01:00:00Z", "usedPercent": 8, "windowMinutes": 10080}}
      ],
      "updatedAt": "2026-09-17T22:01:25Z"
    }
  }
]`

// fakeCommand writes a script that prints stdout and exits with code.
func fakeCommand(t *testing.T, stdout, stderr string, code int) string {
	t.Helper()
	if runtime.GOOS == "windows" {
		t.Skip("シェルスクリプトを使うためUnixのみ")
	}
	path := filepath.Join(t.TempDir(), "fake-codexbar")
	script := "#!/bin/sh\ncat <<'OUT'\n" + stdout + "\nOUT\n" +
		"cat >&2 <<'ERR'\n" + stderr + "\nERR\nexit " + strconv.Itoa(code) + "\n"
	if err := os.WriteFile(path, []byte(script), 0o700); err != nil {
		t.Fatal(err)
	}
	return path
}

type fakeReserveReader struct {
	window *model.UsageWindow
	err    error
}

func (r fakeReserveReader) ReadReserveWindow(context.Context) (*model.UsageWindow, error) {
	return r.window, r.err
}

func Testレート制限の出力をウィンドウに変換する(t *testing.T) {
	providers, err := parse([]byte(sample))
	if err != nil {
		t.Fatal(err)
	}
	if len(providers) != 2 {
		t.Fatalf("providers = %d", len(providers))
	}
	// The reporter lists Codex first; the gateway pins Claude to the front.
	claude, codex := providers[0], providers[1]
	if claude.Provider != "claude" || claude.DisplayName != "Claude" {
		t.Errorf("claude = %+v", claude)
	}
	if codex.Provider != "codex" || codex.DisplayName != "Codex" {
		t.Errorf("codex = %+v", codex)
	}
	if codex.Plan != "prolite" || codex.Account != "user@example.com" {
		t.Errorf("plan/account = %q %q", codex.Plan, codex.Account)
	}
	if len(codex.Windows) != 1 {
		t.Fatalf("codex windows = %+v", codex.Windows)
	}
	if w := codex.Windows[0]; w.Key != "secondary" || w.Label != "7d" || w.UsedPercent != 53 {
		t.Errorf("codex window = %+v", w)
	}
	if codex.Windows[0].ResetsAt == nil || !codex.Windows[0].ResetsAt.Equal(time.Date(2026, 9, 19, 22, 0, 14, 0, time.UTC)) {
		t.Errorf("resetsAt = %v", codex.Windows[0].ResetsAt)
	}

	if len(claude.Windows) != 3 {
		t.Fatalf("claude windows = %+v", claude.Windows)
	}
	if w := claude.Windows[0]; w.Label != "5h" || w.UsedPercent != 16 {
		t.Errorf("5時間ウィンドウ = %+v", w)
	}
	if w := claude.Windows[2]; w.Scope != "Fable only" || w.Label != "7d" || w.UsedPercent != 8 {
		t.Errorf("モデル別ウィンドウ = %+v", w)
	}
}

func TestReserveのウィンドウをCodexに追加する(t *testing.T) {
	reader := fakeReserveReader{window: &model.UsageWindow{
		Key:           "gpt-reserve",
		Label:         "7d",
		Scope:         "gpt-reserve",
		UsedPercent:   6,
		WindowMinutes: 10080,
	}}
	svc := New(fakeCommand(t, sample, "", 0), time.Hour, reader)
	snap := svc.Refresh(context.Background())
	if snap.Error != "" {
		t.Fatalf("refresh = %+v", snap)
	}
	var codex model.UsageProvider
	for _, provider := range snap.Providers {
		if provider.Provider == "codex" {
			codex = provider
			break
		}
	}
	if len(codex.Windows) != 2 {
		t.Fatalf("codex windows = %+v", codex.Windows)
	}
	if got := codex.Windows[1]; got.Key != "gpt-reserve" || got.Scope != "gpt-reserve" || got.UsedPercent != 6 {
		t.Errorf("reserve window = %+v", got)
	}
}

func Testウィンドウ長のラベルは時間と日で表す(t *testing.T) {
	cases := map[int]string{300: "5h", 10080: "7d", 60: "1h", 90: "90m", 0: ""}
	for minutes, want := range cases {
		if got := windowLabel(minutes); got != want {
			t.Errorf("windowLabel(%d) = %q, want %q", minutes, got, want)
		}
	}
}

func Test取得したスナップショットがキャッシュされる(t *testing.T) {
	svc := New(fakeCommand(t, sample, "", 0), time.Hour)
	if got := svc.Snapshot(); len(got.Providers) != 0 {
		t.Fatalf("初期スナップショット = %+v", got)
	}
	snap := svc.Refresh(context.Background())
	if snap.Error != "" || len(snap.Providers) != 2 || snap.FetchedAt == nil {
		t.Fatalf("refresh = %+v", snap)
	}
	if cached := svc.Snapshot(); len(cached.Providers) != 2 {
		t.Errorf("キャッシュ = %+v", cached)
	}
}

func Test取得に失敗しても前回の値を保持する(t *testing.T) {
	svc := New(fakeCommand(t, sample, "", 0), time.Hour)
	svc.Refresh(context.Background())
	fetchedAt := svc.Snapshot().FetchedAt

	svc.cmd = fakeCommand(t, "", "codexbar: not logged in", 1)
	snap := svc.Refresh(context.Background())
	if snap.Error == "" {
		t.Fatal("エラーが設定されていない")
	}
	if len(snap.Providers) != 2 {
		t.Errorf("前回のプロバイダーが失われた: %+v", snap.Providers)
	}
	if snap.FetchedAt == nil || !snap.FetchedAt.Equal(*fetchedAt) {
		t.Errorf("fetchedAt = %v, want %v", snap.FetchedAt, fetchedAt)
	}
}

func Test一部のプロバイダーが失敗しても成功した使用量とエラーを取得する(t *testing.T) {
	const partial = `[
	  {"provider":"codex","usage":{"secondary":{"usedPercent":34,"windowMinutes":10080}}},
	  {"provider":"claude","error":{"code":1,"kind":"provider","message":"No Claude session key found in browser cookies."}}
	]`
	reader := fakeReserveReader{window: &model.UsageWindow{Key: "gpt-reserve", UsedPercent: 6}}
	svc := New(fakeCommand(t, partial, "", 1), time.Hour, reader)
	snap := svc.Refresh(context.Background())
	if snap.Error != "" || snap.FetchedAt == nil || len(snap.Providers) != 2 {
		t.Fatalf("refresh = %+v", snap)
	}
	claude, codex := snap.Providers[0], snap.Providers[1]
	if claude.Error != "No Claude session key found in browser cookies." || len(claude.Windows) != 0 {
		t.Errorf("claude = %+v", claude)
	}
	if codex.Error != "" || len(codex.Windows) != 2 || codex.Windows[0].UsedPercent != 34 || codex.Windows[1].Key != "gpt-reserve" {
		t.Errorf("codex = %+v", codex)
	}
}

func Testすべてのプロバイダーが失敗しても個別の理由を表示する(t *testing.T) {
	const failed = `[
	  {"provider":"codex","error":"not logged in"},
	  {"provider":"claude","error":{"message":"token expired","code":3,"kind":"provider"}}
	]`
	svc := New(fakeCommand(t, failed, "", 3), time.Hour)
	snap := svc.Refresh(context.Background())
	if snap.Error != "" || len(snap.Providers) != 2 {
		t.Fatalf("refresh = %+v", snap)
	}
	if snap.Providers[0].Error != "token expired" || snap.Providers[1].Error != "not logged in" {
		t.Errorf("providers = %+v", snap.Providers)
	}
}

func Test失敗したコマンドの不正な出力は成功として扱わない(t *testing.T) {
	for _, output := range []string{"not json", "[]", "null", `[{"provider":"claude","error":42}]`} {
		t.Run(output, func(t *testing.T) {
			svc := New(fakeCommand(t, output, "reporter failed", 1), time.Hour)
			snap := svc.Refresh(context.Background())
			if !strings.Contains(snap.Error, "reporter failed") || len(snap.Providers) != 0 {
				t.Fatalf("refresh = %+v", snap)
			}
		})
	}
}

func Test使用状況の取得を無効にできる(t *testing.T) {
	if svc := New(Disabled, time.Hour); svc != nil {
		t.Fatal("off で無効にならない")
	}
	var svc *Service
	if snap := svc.Snapshot(); snap.Error == "" || len(snap.Providers) != 0 {
		t.Errorf("無効時のスナップショット = %+v", snap)
	}
}

// fakeOpenCodeGoCommand answers the normal read with sample and the OpenCode
// Go read with goOut, recording the key it was given in keyFile.
func fakeOpenCodeGoCommand(t *testing.T, goOut string, goCode int) (cmd, keyFile string) {
	t.Helper()
	if runtime.GOOS == "windows" {
		t.Skip("シェルスクリプトを使うためUnixのみ")
	}
	dir := t.TempDir()
	keyFile = filepath.Join(dir, "key")
	cmd = filepath.Join(dir, "fake-codexbar")
	script := "#!/bin/sh\ncase \"$*\" in\n*opencodego*)\n" +
		"printf '%s' \"$OPENCODE_API_KEY\" > '" + keyFile + "'\ncat <<'OUT'\n" + goOut + "\nOUT\nexit " + strconv.Itoa(goCode) + ";;\n" +
		"*)\ncat <<'OUT'\n" + sample + "\nOUT\n;;\nesac\n"
	if err := os.WriteFile(cmd, []byte(script), 0o700); err != nil {
		t.Fatal(err)
	}
	return cmd, keyFile
}

func TestOpenCodeGoのキーがあれば使用量を追加する(t *testing.T) {
	const goOut = `[{"provider":"opencodego","source":"api","usage":{
	  "primary":{"resetsAt":"2026-11-07T20:46:45Z","usedPercent":12,"windowMinutes":300},
	  "secondary":{"resetsAt":"2026-11-08T23:59:59Z","usedPercent":3,"windowMinutes":10080},
	  "tertiary":{"resetsAt":"2026-12-07T13:17:40Z","usedPercent":1,"windowMinutes":43200}}}]`
	cmd, keyFile := fakeOpenCodeGoCommand(t, goOut, 0)
	svc := New(cmd, time.Hour).WithOpenCodeGoKey(func() string { return " go-key\n" })
	snap := svc.Refresh(context.Background())
	if snap.Error != "" || len(snap.Providers) != 3 {
		t.Fatalf("refresh = %+v", snap)
	}
	got := snap.Providers[2]
	if got.Provider != "opencodego" || got.DisplayName != "OpenCode Go" || got.Error != "" {
		t.Fatalf("opencodego = %+v", got)
	}
	var labels []string
	for _, w := range got.Windows {
		labels = append(labels, w.Label+":"+strconv.Itoa(w.UsedPercent))
	}
	if strings.Join(labels, ",") != "5h:12,7d:3,30d:1" {
		t.Errorf("windows = %v", labels)
	}
	if key, _ := os.ReadFile(keyFile); string(key) != "go-key" {
		t.Errorf("渡したキー = %q", key)
	}
}

func TestOpenCodeGoのキーがなければ取得しない(t *testing.T) {
	cmd, keyFile := fakeOpenCodeGoCommand(t, "[]", 0)
	svc := New(cmd, time.Hour).WithOpenCodeGoKey(func() string { return "" })
	snap := svc.Refresh(context.Background())
	if snap.Error != "" || len(snap.Providers) != 2 {
		t.Fatalf("refresh = %+v", snap)
	}
	if _, err := os.Stat(keyFile); !os.IsNotExist(err) {
		t.Error("キーがないのにOpenCode Goを取得した")
	}
}

func TestOpenCodeGoの取得に失敗してもほかの使用量は表示しキーを隠す(t *testing.T) {
	cmd, _ := fakeOpenCodeGoCommand(t, `[{"provider":"opencodego","error":{"message":"rejected key secret-go"}}]`, 1)
	svc := New(cmd, time.Hour).WithOpenCodeGoKey(func() string { return "secret-go" })
	snap := svc.Refresh(context.Background())
	if snap.Error != "" || len(snap.Providers) != 3 {
		t.Fatalf("refresh = %+v", snap)
	}
	if snap.Providers[0].Error != "" || snap.Providers[1].Error != "" {
		t.Errorf("Claude/Codex = %+v", snap.Providers[:2])
	}
	if got := snap.Providers[2]; got.Error != "rejected key …" || len(got.Windows) != 0 {
		t.Errorf("opencodego = %+v", got)
	}

	cmd, _ = fakeOpenCodeGoCommand(t, "not json", 2)
	svc.cmd = cmd
	snap = svc.Refresh(context.Background())
	if snap.Error != "" || len(snap.Providers) != 3 || snap.Providers[2].Error == "" || snap.Providers[2].DisplayName != "OpenCode Go" {
		t.Fatalf("壊れた出力のrefresh = %+v", snap)
	}
}

type fakeClaudeReader struct {
	provider *model.UsageProvider
	err      error
}

func (r fakeClaudeReader) ReadClaudeUsage(context.Context) (*model.UsageProvider, error) {
	return r.provider, r.err
}

// argsCommand prints its arguments to a file and then stdout.
func argsCommand(t *testing.T, stdout string, code int) (cmd, argsFile string) {
	t.Helper()
	dir := t.TempDir()
	argsFile = filepath.Join(dir, "args")
	cmd = filepath.Join(dir, "fake-codexbar")
	script := "#!/bin/sh\necho \"$@\" > '" + argsFile + "'\ncat <<'OUT'\n" + stdout + "\nOUT\nexit " + strconv.Itoa(code) + "\n"
	if err := os.WriteFile(cmd, []byte(script), 0o700); err != nil {
		t.Fatal(err)
	}
	return cmd, argsFile
}

func TestClaudeの読み取りがあればCodexBarにはCodexだけを聞く(t *testing.T) {
	cmd, argsFile := argsCommand(t, sample, 0)
	reader := fakeClaudeReader{provider: &model.UsageProvider{
		Provider: "claude", DisplayName: "Claude", Plan: "max",
		Windows: []model.UsageWindow{{Key: "primary", Label: "5h", UsedPercent: 67}},
	}}
	snap := New(cmd, time.Hour).WithClaude(reader).Refresh(context.Background())
	if snap.Error != "" || len(snap.Providers) != 2 {
		t.Fatalf("snapshot = %+v", snap)
	}
	// CodexBar's own Claude entry is dropped in favour of the reader's.
	if c := snap.Providers[0]; c.Provider != "claude" || c.Plan != "max" || len(c.Windows) != 1 || c.Windows[0].UsedPercent != 67 {
		t.Errorf("claude = %+v", c)
	}
	if snap.Providers[1].Provider != "codex" {
		t.Errorf("codex = %+v", snap.Providers[1])
	}
	args, _ := os.ReadFile(argsFile)
	if got := strings.TrimSpace(string(args)); got != "usage --provider codex --format json" {
		t.Errorf("args = %q", got)
	}
}

func TestCodexBarが失敗してもClaudeの使用量は表示する(t *testing.T) {
	cmd, _ := argsCommand(t, "broken", 1)
	reader := fakeClaudeReader{provider: &model.UsageProvider{Provider: "claude", Windows: []model.UsageWindow{{Key: "primary"}}}}
	snap := New(cmd, time.Hour).WithClaude(reader).Refresh(context.Background())
	if snap.Error != "" || len(snap.Providers) != 2 {
		t.Fatalf("snapshot = %+v", snap)
	}
	if c := snap.Providers[0]; c.Provider != "claude" || c.Error != "" {
		t.Errorf("claude = %+v", c)
	}
	if c := snap.Providers[1]; c.Provider != "codex" || c.Error == "" {
		t.Errorf("codex = %+v", c)
	}
}

func TestClaudeの読み取りに失敗したら理由をClaudeに表示する(t *testing.T) {
	cmd, _ := argsCommand(t, sample, 0)
	snap := New(cmd, time.Hour).WithClaude(fakeClaudeReader{err: errors.New("not logged in")}).Refresh(context.Background())
	if snap.Error != "" || len(snap.Providers) != 2 {
		t.Fatalf("snapshot = %+v", snap)
	}
	if c := snap.Providers[0]; c.Provider != "claude" || c.Error != "not logged in" || len(c.Windows) != 0 {
		t.Errorf("claude = %+v", c)
	}
}

func Testプランの制限がないClaudeは一覧に出さない(t *testing.T) {
	cmd, _ := argsCommand(t, sample, 0)
	snap := New(cmd, time.Hour).WithClaude(fakeClaudeReader{}).Refresh(context.Background())
	if len(snap.Providers) != 1 || snap.Providers[0].Provider != "codex" {
		t.Fatalf("snapshot = %+v", snap)
	}
}
