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
	"sort"
	"strconv"
	"time"

	"github.com/tohutohu/herdr-android-client/gateway/internal/files"
	"github.com/tohutohu/herdr-android-client/gateway/internal/model"
	"github.com/tohutohu/herdr-android-client/gateway/internal/providers"
)

const (
	defaultImageLimit = 200
	maxImageLimit     = 1000
	// The longer side a client may ask a scaled copy for.
	minImageSide = 16
	maxImageSide = 4096
	// thumbnailSide is what thumbnailUrl asks for.
	thumbnailSide = 480
)

// scaling bounds how many pictures are decoded at once: each takes its
// uncompressed size in memory.
var scaling = make(chan struct{}, 2)

type sessionImage struct {
	files.Image
	// Mentioned: the agent named the file in the conversation.
	Mentioned    bool   `json:"mentioned,omitempty"`
	URL          string `json:"url"`
	ThumbnailURL string `json:"thumbnailUrl"`
}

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

// listImages lists the pictures in the session's folders. By default these
// are the ones changed since the session began and the ones its agent named;
// scope=all lists every one.
func (s *Server) listImages(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	q := r.URL.Query()
	scope := q.Get("scope")
	if scope != "" && scope != "session" && scope != "all" {
		s.fail(w, r, id, "list_images", badRequest("scope must be session or all"))
		return
	}
	limit := defaultImageLimit
	if raw := q.Get("limit"); raw != "" {
		n, err := strconv.Atoi(raw)
		if err != nil || n < 1 || n > maxImageLimit {
			s.fail(w, r, id, "list_images", badRequest(fmt.Sprintf("limit must be from 1 to %d", maxImageLimit)))
			return
		}
		limit = n
	}
	res, err := s.Sessions.Resolve(r.Context(), id)
	if err != nil {
		s.fail(w, r, id, "list_images", err)
		return
	}
	sess, msgs, err := s.Sessions.Conversation(r.Context(), id)
	if err != nil {
		s.fail(w, r, id, "list_images", err)
		return
	}
	roots := imageRoots(r.Context(), sess, res.Provider, res.NativeID)
	var since time.Time
	if scope != "all" {
		since = startedAt(msgs)
	}
	found, more, err := files.FindImages(r.Context(), roots, since, limit)
	if err != nil {
		s.fail(w, r, id, "list_images", err)
		return
	}
	// A picture the agent named is listed even where the scan does not look
	// or when it is older than the session.
	at := map[string]int{}
	out := make([]sessionImage, 0, len(found))
	for _, img := range found {
		at[img.Path] = len(out)
		out = append(out, newSessionImage(id, img))
	}
	for _, p := range mentionedImages(msgs) {
		img, err := files.StatImage(roots, p)
		if err != nil {
			continue
		}
		i, ok := at[img.Path]
		if !ok {
			i = len(out)
			at[img.Path] = i
			out = append(out, newSessionImage(id, *img))
		}
		out[i].Mentioned = true
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].ModifiedAt.After(out[j].ModifiedAt) })
	if len(out) > limit {
		out, more = out[:limit], true
	}
	body := map[string]any{"root": sess.Cwd, "images": out, "more": more}
	if !since.IsZero() {
		body["since"] = since
	}
	writeJSONWithETag(w, r, body)
}

// startedAt is when the conversation began; zero when unknown.
func startedAt(msgs []model.Message) time.Time {
	for _, m := range msgs {
		if !m.Timestamp.IsZero() {
			return m.Timestamp
		}
	}
	return time.Time{}
}

func mentionedImages(msgs []model.Message) []string {
	var out []string
	seen := map[string]bool{}
	for _, m := range msgs {
		if m.Role != model.RoleAssistant {
			continue
		}
		for _, b := range m.Blocks {
			if b.Type == model.BlockFile && files.IsImagePath(b.Path) && !seen[b.Path] {
				seen[b.Path] = true
				out = append(out, b.Path)
			}
		}
	}
	return out
}

func newSessionImage(id string, img files.Image) sessionImage {
	u := imageURL(id, img.Path, img.ModifiedAt)
	return sessionImage{Image: img, URL: u, ThumbnailURL: u + "&max=" + strconv.Itoa(thumbnailSide)}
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
