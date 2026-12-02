package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"io"
	"mime"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

type mentionedFile struct {
	Path         string    `json:"path"` // relative to the session's folder, or absolute outside it
	Size         int64     `json:"size"`
	Source       string    `json:"source"` // reply, tool
	MentionedAt  time.Time `json:"mentionedAt"`
	Missing      bool      `json:"missing,omitempty"`
	DownloadURL  string    `json:"downloadUrl,omitempty"`
	ThumbnailURL string    `json:"thumbnailUrl,omitempty"`
	// SavedTo is where --save put it.
	SavedTo string `json:"savedTo,omitempty"`
}

func (a *app) cmdFiles(args []string) error {
	fs := flag.NewFlagSet("files", flag.ContinueOnError)
	tools := fs.Bool("tools", false, "also files only its tool calls touched")
	save := fs.String("save", "", "directory to download the files to")
	max := fs.Int("max", 0, "scale images down to this many pixels on the longer side")
	pos, err := parseFlags(fs, args)
	if err != nil {
		return err
	}
	if len(pos) == 0 {
		return usagef("files takes a session ID")
	}
	if *max != 0 && *save == "" {
		return usagef("files: --max goes with --save DIR")
	}
	ctx := context.Background()
	s, err := a.resolve(ctx, pos[0])
	if err != nil {
		return err
	}
	path := "/v1/sessions/" + url.PathEscape(s.ID) + "/files/mentioned"
	if *tools {
		path += "?tools=1"
	}
	var res struct {
		Files []mentionedFile `json:"files"`
	}
	err = a.client.do(ctx, http.MethodGet, path, nil, &res)
	var ae *apiError
	if errors.As(err, &ae) && ae.status == http.StatusNotFound {
		return errors.New("this Gateway cannot list a session's files: update the Gateway")
	}
	if err != nil {
		return err
	}
	files := []mentionedFile{}
	for _, f := range res.Files {
		if matchesFile(f.Path, pos[1:]) {
			files = append(files, f)
		}
	}
	if *save != "" {
		for i := range files {
			if files[i].Missing {
				continue
			}
			if files[i].SavedTo, err = a.saveFile(ctx, files[i], *save, *max); err != nil {
				return fmt.Errorf("%s: %w", files[i].Path, err)
			}
		}
	}
	if a.json {
		return a.printJSON(map[string]any{"files": files})
	}
	if len(files) == 0 {
		fmt.Fprint(a.out, "no files mentioned")
		if len(pos) > 1 {
			fmt.Fprintf(a.out, " match %s", strings.Join(pos[1:], " "))
		}
		if !*tools {
			fmt.Fprint(a.out, " in this session's replies (--tools: also files its tool calls touched)")
		}
		fmt.Fprintln(a.out)
		return nil
	}
	available := false
	for _, f := range files {
		switch {
		case f.Missing:
			fmt.Fprintf(a.out, "  %4s  (no longer there)  %s\n", age(f.MentionedAt), f.Path)
		case *save != "":
			fmt.Fprintln(a.out, f.SavedTo)
		default:
			available = true
			mark := ""
			if f.Source == "tool" {
				mark = "  (tool call)"
			}
			fmt.Fprintf(a.out, "  %4s  %d KB  %s%s\n", age(f.MentionedAt), (f.Size+1023)/1024, f.Path, mark)
		}
	}
	if available {
		fmt.Fprintf(a.out, "to get them: hc files %s [NAME...] --save DIR\n", pos[0])
	}
	return nil
}

// matchesFile reports whether one of names is the file's path, its name or a
// folder above it. No names match everything.
func matchesFile(path string, names []string) bool {
	for _, n := range names {
		n = filepath.ToSlash(filepath.Clean(n))
		if n == path || n == filepath.Base(path) || strings.HasPrefix(path, n+"/") {
			return true
		}
	}
	return len(names) == 0
}

func (a *app) saveFile(ctx context.Context, file mentionedFile, dir string, max int) (string, error) {
	u := file.DownloadURL
	if base, _, ok := strings.Cut(file.ThumbnailURL, "&max="); ok && max > 0 {
		u = base + "&max=" + strconv.Itoa(max)
	}
	// Only the Gateway named in the connection gets the token.
	if !strings.HasPrefix(u, "/v1/") {
		return "", fmt.Errorf("unexpected URL %q", u)
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, a.client.conn.baseURL+u, nil)
	if err != nil {
		return "", err
	}
	req.Header.Set("Authorization", "Bearer "+a.client.conn.token)
	res, err := a.client.http.Do(req)
	if err != nil {
		return "", err
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		return "", &apiError{status: res.StatusCode, message: "file not served"}
	}
	// The same folders as in the workspace, and never outside dir.
	rel := filepath.FromSlash(file.Path)
	if !filepath.IsLocal(rel) {
		rel = filepath.Base(rel)
	}
	ctype, _, _ := mime.ParseMediaType(res.Header.Get("Content-Type"))
	if ext := filepath.Ext(rel); ctype == "image/jpeg" && strings.EqualFold(ext, ".png") {
		rel = strings.TrimSuffix(rel, ext) + ".jpg" // a scaled copy
	}
	path, err := filepath.Abs(filepath.Join(dir, rel))
	if err != nil {
		return "", err
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return "", err
	}
	f, err := os.Create(path)
	if err != nil {
		return "", err
	}
	if _, err := io.Copy(f, res.Body); err != nil {
		f.Close()
		return "", err
	}
	return path, f.Close()
}
