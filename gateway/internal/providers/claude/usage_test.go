package claude

import (
	"encoding/json"
	"testing"
	"time"
)

func TestSDKの使用状況をウィンドウに変換する(t *testing.T) {
	var u sdkUsage
	if err := json.Unmarshal([]byte(`{
	  "subscriptionType": "max", "available": true,
	  "rateLimits": {
	    "five_hour": {"utilization": 66.6, "resets_at": "2026-12-04T05:20:00.320557+00:00"},
	    "seven_day": {"utilization": 81, "resets_at": "2026-12-05T01:00:00.320583+00:00"},
	    "seven_day_opus": null,
	    "seven_day_sonnet": {"utilization": null, "resets_at": null},
	    "model_scoped": [{"display_name": "Fable", "utilization": 38, "resets_at": "2026-12-05T01:00:00.320794+00:00"}]
	  }
	}`), &u); err != nil {
		t.Fatal(err)
	}
	p, err := usageProvider(u, time.Now())
	if err != nil || p == nil {
		t.Fatalf("provider = %+v, err = %v", p, err)
	}
	if p.Provider != "claude" || p.Plan != "max" || p.UpdatedAt == nil || len(p.Windows) != 3 {
		t.Fatalf("provider = %+v", p)
	}
	if w := p.Windows[0]; w.Key != "primary" || w.Label != "5h" || w.UsedPercent != 67 || w.WindowMinutes != 300 ||
		w.ResetsAt == nil || w.ResetsAt.Format(time.RFC3339) != "2026-12-04T05:20:00Z" {
		t.Errorf("5時間ウィンドウ = %+v", w)
	}
	if w := p.Windows[1]; w.Key != "secondary" || w.Label != "7d" || w.UsedPercent != 81 {
		t.Errorf("週次ウィンドウ = %+v", w)
	}
	if w := p.Windows[2]; w.Key != "claude-weekly-scoped-fable" || w.Scope != "Fable only" || w.Label != "7d" || w.UsedPercent != 38 {
		t.Errorf("モデル別ウィンドウ = %+v", w)
	}
}

func Testプランの制限がないアカウントは使用状況を出さない(t *testing.T) {
	p, err := usageProvider(sdkUsage{Available: false}, time.Now())
	if p != nil || err != nil {
		t.Fatalf("provider = %+v, err = %v", p, err)
	}
}

func Test同じモデルの枠は重複させない(t *testing.T) {
	var u sdkUsage
	if err := json.Unmarshal([]byte(`{"available": true, "rateLimits": {
	  "seven_day_opus": {"utilization": 10, "resets_at": null},
	  "model_scoped": [{"display_name": "Opus", "utilization": 12, "resets_at": null}]
	}}`), &u); err != nil {
		t.Fatal(err)
	}
	p, err := usageProvider(u, time.Now())
	if err != nil || len(p.Windows) != 1 || p.Windows[0].UsedPercent != 12 || p.Windows[0].ResetsAt != nil {
		t.Fatalf("provider = %+v, err = %v", p, err)
	}
}
