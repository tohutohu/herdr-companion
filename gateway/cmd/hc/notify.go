package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"net/http"
	"net/url"
)

// notifyFlag is --notify (report every stop) or --notify=done (only a
// finished or failed turn): the Gateway then tells this session when the
// target stops (docs/cli.md#終わったら知らせる).
type notifyFlag struct{ events string }

func (f *notifyFlag) String() string   { return f.events }
func (f *notifyFlag) IsBoolFlag() bool { return true }
func (f *notifyFlag) Set(v string) error {
	switch v {
	case "true", "stopped":
		f.events = "stopped"
	case "false":
		f.events = ""
	case "done":
		f.events = "done"
	default:
		return fmt.Errorf(`--notify takes no value, or "done"`)
	}
	return nil
}

func addNotifyFlag(fs *flag.FlagSet) *notifyFlag {
	f := &notifyFlag{}
	fs.Var(f, "notify", "when the session stops, send this session a message with its id and state (--notify=done: only a finished or failed turn)")
	return f
}

var errNoCallbacks = errors.New("this Gateway cannot tell a session when another stops (update the Gateway); nothing was sent")

// callbackBody checks that --notify can work before anything is sent: this
// process must run in a session, and the Gateway must support callbacks.
func (a *app) callbackBody(ctx context.Context, f *notifyFlag) (map[string]string, error) {
	if f.events == "" {
		return nil, nil
	}
	if a.selfID == "" {
		return nil, errors.New("--notify needs HC_SESSION_ID (or CLAUDE_CODE_SESSION_ID / CODEX_THREAD_ID): this process does not run in a session to tell; nothing was sent")
	}
	var caps struct {
		Callbacks bool `json:"callbacks"`
	}
	err := a.client.do(ctx, http.MethodGet, "/v1/capabilities", nil, &caps)
	var ae *apiError
	if (errors.As(err, &ae) && ae.status == http.StatusNotFound) || (err == nil && !caps.Callbacks) {
		return nil, errNoCallbacks
	}
	if err != nil {
		return nil, err
	}
	return map[string]string{"sessionId": a.selfID, "events": f.events}, nil
}

// registerCallback asks the Gateway to tell this session when id stops.
// It runs before the message is sent, so that turn's end is reported.
func (a *app) registerCallback(ctx context.Context, id string, f *notifyFlag) (map[string]string, error) {
	body, err := a.callbackBody(ctx, f)
	if body == nil || err != nil {
		return nil, err
	}
	var res map[string]string
	if err := a.client.do(ctx, http.MethodPut, "/v1/sessions/"+url.PathEscape(id)+"/callback", body, &res); err != nil {
		return nil, fmt.Errorf("--notify: %w; nothing was sent", err)
	}
	return res, nil
}

// dropCallback undoes registerCallback when sending failed.
func (a *app) dropCallback(ctx context.Context, id string) {
	_ = a.client.do(ctx, http.MethodDelete, "/v1/sessions/"+url.PathEscape(id)+"/callback", nil, nil)
}

func (a *app) printCallback(cb map[string]string) {
	if cb == nil || a.json {
		return
	}
	what := "stops (finished, failed, or waiting for an answer)"
	if cb["events"] == "done" {
		what = "finishes or fails"
	}
	fmt.Fprintf(a.out, "notify: the Gateway will send %s a message when it %s\n", cb["sessionId"], what)
}
