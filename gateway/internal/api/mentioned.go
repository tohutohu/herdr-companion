package api

import (
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"time"

	"github.com/tohutohu/herdr-android-client/gateway/internal/files"
	"github.com/tohutohu/herdr-android-client/gateway/internal/model"
)

// mentionedFile is a file the conversation shows a chip for.
type mentionedFile struct {
	Path string `json:"path"` // as in the file block: relative to the cwd, or absolute outside it
	Name string `json:"name"`
	Size int64  `json:"size"`
	// ContentType is empty for a file that is Missing.
	ContentType string     `json:"contentType,omitempty"`
	ModifiedAt  *time.Time `json:"modifiedAt,omitempty"`
	// Source is "reply" when the agent named the file in what it said, "tool"
	// when only its tool calls did.
	Source string `json:"source"`
	// MessageID and MentionedAt are of the latest mention from Source.
	MessageID   string    `json:"messageId"`
	MentionedAt time.Time `json:"mentionedAt"`
	// Missing: the file was there when it was mentioned and is not any more.
	Missing     bool   `json:"missing,omitempty"`
	DownloadURL string `json:"downloadUrl,omitempty"`
	// ThumbnailURL is a scaled copy of a PNG or JPEG.
	ThumbnailURL string `json:"thumbnailUrl,omitempty"`
}

const (
	sourceReply = "reply"
	sourceTool  = "tool"
)

// mentionedFiles lists the files the conversation mentions, each once and the
// latest mention first: those the agent named in its replies and, with
// tools=1, those its tool calls touched.
func (s *Server) mentionedFiles(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	tools := r.URL.Query().Get("tools") == "1"
	_, msgs, err := s.Sessions.Conversation(r.Context(), id)
	if err != nil {
		s.fail(w, r, id, "mentioned_files", err)
		return
	}
	out := mentions(msgs, tools)
	if len(out) > 0 {
		sess, res, err := s.Sessions.Get(r.Context(), id)
		if err != nil {
			s.fail(w, r, id, "mentioned_files", err)
			return
		}
		roots, err := s.roots(r.Context(), id)
		if err != nil {
			s.fail(w, r, id, "mentioned_files", err)
			return
		}
		pictures := imageRoots(r.Context(), sess, res.Provider, res.NativeID)
		for i := range out {
			describe(&out[i], id, roots, pictures)
		}
	}
	writeJSONWithETag(w, r, map[string]any{"files": out})
}

// mentions collects the file blocks of a conversation, one per path.
func mentions(msgs []model.Message, tools bool) []mentionedFile {
	at := map[string]int{}
	out := []mentionedFile{}
	for _, m := range msgs {
		activity := false
		for _, b := range m.Blocks {
			if b.Type != model.BlockFile {
				activity = model.IsActivity(m.Role, b)
				continue
			}
			if b.Path == "" || (activity && !tools) {
				continue
			}
			f := mentionedFile{Path: filepath.Clean(b.Path), Name: filepath.Base(b.Path), Size: b.Size, Source: sourceReply, MessageID: m.ID, MentionedAt: m.Timestamp}
			if activity {
				f.Source = sourceTool
			}
			i, ok := at[f.Path]
			switch {
			case !ok:
				at[f.Path] = len(out)
				out = append(out, f)
			case out[i].Source == sourceReply && f.Source == sourceTool:
				// What the agent said about it counts, not that it opened it again.
			default:
				out[i] = f
			}
		}
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].MentionedAt.After(out[j].MentionedAt) })
	return out
}

// describe fills in what f is now. roots are where the session may read
// files, pictures where its thumbnails are served from.
func describe(f *mentionedFile, id string, roots, pictures []string) {
	info, err := files.Stat(roots, f.Path)
	if err != nil {
		f.Missing = true
		return
	}
	f.Size, f.ContentType = info.Size, info.ContentType
	if real, err := files.Resolve(roots, f.Path); err == nil {
		if st, err := os.Stat(real); err == nil {
			mod := st.ModTime()
			f.ModifiedAt = &mod
		}
	}
	f.DownloadURL = "/v1/sessions/" + url.PathEscape(id) + "/files/content?path=" + url.QueryEscape(f.Path) + "&download=1"
	if files.IsImagePath(f.Path) {
		if img, st, _, err := files.OpenImage(pictures, f.Path); err == nil {
			img.Close()
			f.ThumbnailURL = imageURL(id, f.Path, st.ModTime()) + "&max=" + strconv.Itoa(thumbnailSide)
		}
	}
}
