package api

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"mime"
	"net/http"
	"net/url"
	"path/filepath"
	"strconv"
	"time"

	"github.com/tohutohu/herdr-android-client/gateway/internal/files"
	"github.com/tohutohu/herdr-android-client/gateway/internal/model"
	"github.com/tohutohu/herdr-android-client/gateway/internal/providers"
)

const (
	// The longer side a client may ask a scaled copy for.
	minImageSide = 16
	maxImageSide = 4096
	// thumbnailSide is what thumbnailUrl asks for.
	thumbnailSide = 480
)

// scaling bounds how many pictures are decoded at once: each takes its
// uncompressed size in memory.
var scaling = make(chan struct{}, 2)

// imageRoots are the folders a session worked in. Unlike roots it leaves out
// what sessions share (uploads, saved plans).
func imageRoots(ctx context.Context, sess model.Session, p providers.Provider, nativeID string) []string {
	if sess.Cwd == "" {
		return nil
	}
	roots := []string{sess.Cwd}
	if fr, ok := p.(providers.SessionFileRooter); ok {
		roots = append(roots, fr.SessionFileRoots(ctx, nativeID)...)
	}
	return roots
}

// imageURL names the picture as it is now: v changes when the file does, so
// a client that caches by URL shows a replaced screenshot.
func imageURL(id, path string, modified time.Time) string {
	return "/v1/sessions/" + url.PathEscape(id) + "/images/content?path=" + url.QueryEscape(path) +
		"&v=" + strconv.FormatInt(modified.UnixMilli(), 36)
}

// imageContent serves one picture, or with max a copy scaled down to that
// many pixels on its longer side.
func (s *Server) imageContent(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	q := r.URL.Query()
	p := q.Get("path")
	if p == "" {
		s.fail(w, r, id, "image_content", badRequest("path is required"))
		return
	}
	max := 0
	if raw := q.Get("max"); raw != "" {
		n, err := strconv.Atoi(raw)
		if err != nil || n < minImageSide || n > maxImageSide {
			s.fail(w, r, id, "image_content", badRequest(fmt.Sprintf("max must be from %d to %d", minImageSide, maxImageSide)))
			return
		}
		max = n
	}
	sess, res, err := s.Sessions.Get(r.Context(), id)
	if err != nil {
		s.fail(w, r, id, "image_content", err)
		return
	}
	f, st, ctype, err := files.OpenImage(imageRoots(r.Context(), sess, res.Provider, res.NativeID), p)
	if err != nil {
		if !errors.Is(err, files.ErrNotImage) {
			s.fileError(id, p, err)
		}
		s.fail(w, r, id, "image_content", err)
		return
	}
	defer f.Close()
	etag := fmt.Sprintf(`"%x-%x-%d"`, st.ModTime().UnixNano(), st.Size(), max)
	h := w.Header()
	h.Set("ETag", etag)
	h.Set("Cache-Control", "private, no-cache")
	h.Set("X-Content-Type-Options", "nosniff")
	if max > 0 && etagMatches(r.Header.Get("If-None-Match"), etag) {
		w.WriteHeader(http.StatusNotModified)
		return
	}
	if max > 0 {
		select {
		case scaling <- struct{}{}:
		case <-r.Context().Done():
			return
		}
		data, scaledType, err := files.ScaleImage(f, max)
		<-scaling
		if err != nil {
			h.Del("ETag")
			s.fail(w, r, id, "image_content", err)
			return
		}
		if data != nil {
			h.Set("Content-Type", scaledType)
			http.ServeContent(w, r, "", st.ModTime(), bytes.NewReader(data))
			return
		}
	}
	h.Set("Content-Type", ctype)
	h.Set("Content-Disposition", mime.FormatMediaType("inline", map[string]string{"filename": filepath.Base(f.Name())}))
	// ServeContent seeks to the start and handles Range and If-None-Match.
	http.ServeContent(w, r, "", st.ModTime(), f)
}

// withImageURLs gives file references to a PNG or JPEG that exists the URL of
// the picture, so a client can show it in place. The messages may be shared
// with a provider's cache and are copied where they change.
func (s *Server) withImageURLs(ctx context.Context, sess model.Session, msgs []model.Message) []model.Message {
	var roots []string
	copied := false
	for i, m := range msgs {
		blocksCopied := false
		for j, b := range m.Blocks {
			if b.Type != model.BlockFile || !files.IsImagePath(b.Path) {
				continue
			}
			if roots == nil {
				res, err := s.Sessions.Resolve(ctx, sess.ID)
				if err != nil {
					return msgs
				}
				if roots = imageRoots(ctx, sess, res.Provider, res.NativeID); roots == nil {
					return msgs
				}
			}
			f, st, _, err := files.OpenImage(roots, b.Path)
			if err != nil {
				continue
			}
			f.Close()
			if !copied {
				msgs, copied = append([]model.Message(nil), msgs...), true
			}
			if !blocksCopied {
				msgs[i].Blocks, blocksCopied = append([]model.Block(nil), m.Blocks...), true
			}
			msgs[i].Blocks[j].URL = imageURL(sess.ID, b.Path, st.ModTime())
		}
	}
	return msgs
}
