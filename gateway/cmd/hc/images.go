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

type sessionImage struct {
	Path       string    `json:"path"` // relative to the session's folder, or absolute outside it
	Size       int64     `json:"size"`
	Width      int       `json:"width"`
	Height     int       `json:"height"`
	ModifiedAt time.Time `json:"modifiedAt"`
	Mentioned  bool      `json:"mentioned,omitempty"`
	URL        string    `json:"url"`
	// SavedTo is where --save put it.
	SavedTo string `json:"savedTo,omitempty"`
}

func (a *app) cmdImages(args []string) error {
	fs := flag.NewFlagSet("images", flag.ContinueOnError)
	all := fs.Bool("all", false, "also images from before the session")
	limit := fs.Int("limit", 200, "most images to list")
	save := fs.String("save", "", "directory to download the images to")
	max := fs.Int("max", 0, "scale down to this many pixels on the longer side")
	pos, err := parseFlags(fs, args)
	if err != nil {
		return err
	}
	if len(pos) == 0 {
		return usagef("images takes a session ID")
	}
	if *max != 0 && *save == "" {
		return usagef("images: --max goes with --save DIR")
	}
	ctx := context.Background()
	s, err := a.resolve(ctx, pos[0])
	if err != nil {
		return err
	}
	q := url.Values{"limit": {strconv.Itoa(*limit)}}
	if *all {
		q.Set("scope", "all")
	}
	var res struct {
		Root   string         `json:"root"`
		Images []sessionImage `json:"images"`
		More   bool           `json:"more"`
	}
	err = a.client.do(ctx, http.MethodGet, "/v1/sessions/"+url.PathEscape(s.ID)+"/images?"+q.Encode(), nil, &res)
	var ae *apiError
	if errors.As(err, &ae) && ae.status == http.StatusNotFound {
		return errors.New("this Gateway cannot list images: update the Gateway")
	}
	if err != nil {
		return err
	}
	images := []sessionImage{}
	for _, img := range res.Images {
		if matchesImage(img.Path, pos[1:]) {
			images = append(images, img)
		}
	}
	if *save != "" {
		for i := range images {
			if images[i].SavedTo, err = a.saveImage(ctx, images[i], *save, *max); err != nil {
				return fmt.Errorf("%s: %w", images[i].Path, err)
			}
		}
	}
	if a.json {
		return a.printJSON(map[string]any{"root": res.Root, "images": images, "more": res.More})
	}
	if len(images) == 0 {
		fmt.Fprint(a.out, "no images")
		if len(pos) > 1 {
			fmt.Fprintf(a.out, " match %s", strings.Join(pos[1:], " "))
		}
		if !*all {
			fmt.Fprint(a.out, " since this session began (--all: every image in its folder)")
		}
		fmt.Fprintln(a.out)
		return nil
	}
	if *save != "" {
		for _, img := range images {
			fmt.Fprintln(a.out, img.SavedTo)
		}
	} else {
		fmt.Fprintf(a.out, "in %s, newest first:\n", res.Root)
		for _, img := range images {
			mark := ""
			if img.Mentioned {
				mark = "  (named in the conversation)"
			}
			fmt.Fprintf(a.out, "  %4s  %dx%d  %d KB  %s%s\n", age(img.ModifiedAt), img.Width, img.Height, (img.Size+1023)/1024, img.Path, mark)
		}
		fmt.Fprintf(a.out, "to look at them: hc images %s --save DIR [NAME...]\n", pos[0])
	}
	if res.More {
		fmt.Fprintln(a.out, "(there are more: raise --limit)")
	}
	return nil
}

// matchesImage reports whether one of names is the image's path, its file
// name or a folder above it. No names match everything.
func matchesImage(path string, names []string) bool {
	for _, n := range names {
		n = filepath.ToSlash(filepath.Clean(n))
		if n == path || n == filepath.Base(path) || strings.HasPrefix(path, n+"/") {
			return true
		}
	}
	return len(names) == 0
}

func (a *app) saveImage(ctx context.Context, img sessionImage, dir string, max int) (string, error) {
	// Only the Gateway named in the connection gets the token.
	if !strings.HasPrefix(img.URL, "/v1/") {
		return "", fmt.Errorf("unexpected image URL %q", img.URL)
	}
	u := a.client.conn.baseURL + img.URL
	if max > 0 {
		u += "&max=" + strconv.Itoa(max)
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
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
		return "", &apiError{status: res.StatusCode, message: "image not served"}
	}
	// The same folders as in the workspace, and never outside dir.
	rel := filepath.FromSlash(img.Path)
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
