package api

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"log/slog"
	"net/http"

	"github.com/tohutohu/herdr-android-client/gateway/internal/callbacks"
	"github.com/tohutohu/herdr-android-client/gateway/internal/model"
)

// callbackRequest names the session to tell when the target stops
// (docs/api.md#停止の通知).
type callbackRequest struct {
	SessionID string `json:"sessionId"`
	Events    string `json:"events,omitempty"`
}

func (s *Server) callbackRoutes(api *http.ServeMux) {
	if s.Callbacks == nil {
		return
	}
	api.HandleFunc("PUT /v1/sessions/{id}/callback", s.putCallback)
	api.HandleFunc("DELETE /v1/sessions/{id}/callback", s.deleteCallback)
}

// checkCallback refuses a callback before anything is sent: its caller must
// be a session this Gateway runs, so it can be told.
func (s *Server) checkCallback(ctx context.Context, target string, req callbackRequest) error {
	if req.SessionID == "" {
		return badRequest("sessionId is required")
	}
	if !callbacks.ValidEvents(req.Events) {
		return badRequest(`events must be "stopped" or "done"`)
	}
	if req.SessionID == target {
		return badRequest("a session cannot be told about itself")
	}
	res, err := s.Sessions.Resolve(ctx, req.SessionID)
	if err != nil || res.Live == nil {
		return badRequest(req.SessionID + " is not a session this Gateway runs, so it cannot be told")
	}
	return nil
}

func (s *Server) putCallback(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	var req callbackRequest
	if err := json.NewDecoder(io.LimitReader(r.Body, 1<<16)).Decode(&req); err != nil {
		s.fail(w, r, id, "put_callback", badRequest("invalid json"))
		return
	}
	if err := s.checkCallback(r.Context(), id, req); err != nil {
		s.fail(w, r, id, "put_callback", err)
		return
	}
	sess, res, err := s.Sessions.Get(r.Context(), id)
	if err != nil {
		s.fail(w, r, id, "put_callback", err)
		return
	}
	if res.Live == nil || sess.Archived {
		s.fail(w, r, id, "put_callback", badRequest(id+" is not running in this Gateway"))
		return
	}
	c, err := s.Callbacks.Set(callbacks.Callback{Target: id, To: req.SessionID, Events: req.Events, Baseline: sess.CompletionRevision})
	if err != nil {
		s.fail(w, r, id, "put_callback", err)
		return
	}
	writeJSON(w, http.StatusOK, callbackJSON(c))
}

func (s *Server) deleteCallback(w http.ResponseWriter, r *http.Request) {
	_, ok := s.Callbacks.Delete(r.PathValue("id"))
	writeJSON(w, http.StatusOK, map[string]bool{"removed": ok})
}

func callbackJSON(c callbacks.Callback) map[string]string {
	return map[string]string{"target": c.Target, "sessionId": c.To, "events": c.Events}
}

// registerStartCallback runs right after a start: the new session has no
// finished turn yet, so its first stop is reported.
func (s *Server) registerStartCallback(id string, req *callbackRequest) (map[string]string, error) {
	c, err := s.Callbacks.Set(callbacks.Callback{Target: id, To: req.SessionID, Events: req.Events})
	if err != nil {
		return nil, err
	}
	return callbackJSON(c), nil
}

// forgetCallback drops the callback of a session someone stopped on purpose
// (archive, interrupt): its caller is not told.
func (s *Server) forgetCallback(id string) (callbacks.Callback, bool) {
	if s.Callbacks == nil {
		return callbacks.Callback{}, false
	}
	c, ok := s.Callbacks.Delete(id)
	if ok {
		slog.Info("callback removed", "operation", "callback.forget", "session_id", id, "to", c.To)
	}
	return c, ok
}

// DeliverCallback sends a callback's message to its caller, resuming the
// caller first when it has stopped. An archived or unknown caller cannot be
// told.
func (s *Server) DeliverCallback(ctx context.Context, to, text string) error {
	if s.Archive != nil && s.Archive.Has(to) {
		return callbacks.ErrUndeliverable
	}
	sess, res, err := s.Sessions.Get(ctx, to)
	if err != nil {
		return errors.Join(callbacks.ErrUndeliverable, err)
	}
	if res.Live == nil {
		if _, err := s.Launcher.Resume(ctx, res.Provider.Name(), res.NativeID, sess.Cwd); err != nil {
			return err
		}
		if res, err = s.Sessions.Resolve(ctx, to); err != nil {
			return err
		}
	}
	return s.Sessions.Send(ctx, res, model.Input{Text: text})
}
