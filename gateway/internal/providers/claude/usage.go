package claude

import (
	"context"
	"errors"
	"math"
	"os"
	"strings"
	"time"

	"github.com/tohutohu/herdr-android-client/gateway/internal/model"
	"github.com/tohutohu/herdr-android-client/gateway/internal/providers"
)

// usageTimeout bounds one read: Claude Code starts, asks claude.ai and exits.
const usageTimeout = 45 * time.Second

// sdkUsage is the sidecar's answer: the Agent SDK's structured /usage data.
type sdkUsage struct {
	SubscriptionType string `json:"subscriptionType"`
	Available        bool   `json:"available"`
	RateLimits       *struct {
		FiveHour       *sdkUsageWindow `json:"five_hour"`
		SevenDay       *sdkUsageWindow `json:"seven_day"`
		SevenDayOpus   *sdkUsageWindow `json:"seven_day_opus"`
		SevenDaySonnet *sdkUsageWindow `json:"seven_day_sonnet"`
		ModelScoped    []struct {
			DisplayName string `json:"display_name"`
			sdkUsageWindow
		} `json:"model_scoped"`
	} `json:"rateLimits"`
}

type sdkUsageWindow struct {
	Utilization *float64 `json:"utilization"`
	ResetsAt    string   `json:"resets_at"`
}

// ReadClaudeUsage reads the Claude plan limits the way Claude Code's /usage
// does, through the Agent SDK, with the login Claude Code already has. It
// returns nil when plan limits do not apply (an API key, Bedrock, Vertex).
func (p *Provider) ReadClaudeUsage(ctx context.Context) (*model.UsageProvider, error) {
	sc, err := p.sidecar()
	if err != nil {
		return nil, err
	}
	p.direct.mu.Lock()
	cfg := p.direct.cfg
	p.direct.mu.Unlock()

	cwd := os.TempDir()
	env := providers.ChildEnv(os.Environ(), nil)
	if !cfg.AllowAPIKey {
		env = withoutAPIKeys(env)
	}
	envMap := map[string]string{}
	for _, kv := range env {
		k, v, _ := strings.Cut(kv, "=")
		envMap[k] = v
	}
	cctx, cancel := context.WithTimeout(ctx, usageTimeout)
	defer cancel()
	var out sdkUsage
	if err := sc.call(cctx, "usage", map[string]any{"cwd": cwd, "claudePath": cfg.Claude, "env": envMap}, &out); err != nil {
		return nil, err
	}
	return usageProvider(out, time.Now())
}

func usageProvider(u sdkUsage, now time.Time) (*model.UsageProvider, error) {
	if !u.Available {
		return nil, nil
	}
	if u.RateLimits == nil {
		return nil, errors.New("Claude Code reported no plan limits")
	}
	now = now.UTC()
	out := &model.UsageProvider{
		Provider:    providerName,
		DisplayName: "Claude",
		Plan:        u.SubscriptionType,
		Windows:     []model.UsageWindow{},
		UpdatedAt:   &now,
	}
	const week = 7 * 24 * 60
	add := func(key, label, scope string, minutes int, w *sdkUsageWindow) {
		if w == nil || w.Utilization == nil {
			return
		}
		for _, have := range out.Windows {
			if have.Key == key {
				return
			}
		}
		win := model.UsageWindow{
			Key: key, Label: label, Scope: scope, WindowMinutes: minutes,
			UsedPercent: int(math.Round(min(max(*w.Utilization, 0), 100))),
		}
		if t, err := time.Parse(time.RFC3339, w.ResetsAt); err == nil {
			t = t.UTC()
			win.ResetsAt = &t
		}
		out.Windows = append(out.Windows, win)
	}
	scoped := func(name string, w *sdkUsageWindow) {
		add("claude-weekly-scoped-"+strings.ToLower(strings.ReplaceAll(name, " ", "-")), "7d", name+" only", week, w)
	}
	r := u.RateLimits
	add("primary", "5h", "", 5*60, r.FiveHour)
	add("secondary", "7d", "", week, r.SevenDay)
	for i := range r.ModelScoped {
		scoped(r.ModelScoped[i].DisplayName, &r.ModelScoped[i].sdkUsageWindow)
	}
	scoped("Opus", r.SevenDayOpus)
	scoped("Sonnet", r.SevenDaySonnet)
	if len(out.Windows) == 0 {
		out.Error = "no limits reported"
	}
	return out, nil
}
