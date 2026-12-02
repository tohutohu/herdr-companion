package files

import (
	"bytes"
	"context"
	"encoding/binary"
	"errors"
	"hash/crc32"
	"image"
	"image/color"
	"image/jpeg"
	"image/png"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func writeImage(t *testing.T, path string, w, h int, at time.Time) {
	t.Helper()
	img := image.NewRGBA(image.Rect(0, 0, w, h))
	for i := range img.Pix {
		img.Pix[i] = 0xff
	}
	var buf bytes.Buffer
	if strings.HasSuffix(path, ".png") {
		png.Encode(&buf, img)
	} else {
		jpeg.Encode(&buf, img, nil)
	}
	os.MkdirAll(filepath.Dir(path), 0o755)
	if err := os.WriteFile(path, buf.Bytes(), 0o644); err != nil {
		t.Fatal(err)
	}
	if !at.IsZero() {
		os.Chtimes(path, at, at)
	}
}

func paths(images []Image) string {
	var out []string
	for _, i := range images {
		out = append(out, i.Path)
	}
	return strings.Join(out, ",")
}

func Test画像を新しい順に探し依存物や隠しフォルダやリンク先は含めない(t *testing.T) {
	root, outside := setup(t)
	os.Remove(filepath.Join(root, "logo.png")) // not decodable
	base := time.Now().Add(-time.Hour)
	writeImage(t, filepath.Join(root, "docs/screenshots/a.png"), 30, 60, base.Add(1*time.Minute))
	writeImage(t, filepath.Join(root, "docs/screenshots/b.JPG"), 40, 20, base.Add(2*time.Minute))
	writeImage(t, filepath.Join(root, ".playwright-mcp/c.jpeg"), 10, 10, base.Add(3*time.Minute))
	writeImage(t, filepath.Join(root, "old.png"), 10, 10, base.Add(-time.Minute))
	for _, skipped := range []string{"node_modules/x/a.png", ".git/a.png", ".venv/a.png", ".ssh/a.png", "app/build/intermediates/a.png"} {
		writeImage(t, filepath.Join(root, skipped), 10, 10, time.Time{})
	}
	writeImage(t, filepath.Join(outside, "secret.png"), 10, 10, time.Time{}) // link-out
	os.Symlink(filepath.Join(outside, "secret.png"), filepath.Join(root, "linked.png"))
	os.WriteFile(filepath.Join(root, "fake.png"), []byte("<html>"), 0o644)
	os.WriteFile(filepath.Join(root, "note.txt"), []byte("x"), 0o644)

	images, more, err := FindImages(context.Background(), []string{root, filepath.Join(root, "docs")}, base, 10)
	if err != nil || more {
		t.Fatalf("more=%v err=%v", more, err)
	}
	if got := paths(images); got != ".playwright-mcp/c.jpeg,docs/screenshots/b.JPG,docs/screenshots/a.png" {
		t.Errorf("images = %s", got)
	}
	if a := images[2]; a.Width != 30 || a.Height != 60 || a.ContentType != "image/png" || a.Size == 0 {
		t.Errorf("a.png = %+v", a)
	}
	images, more, _ = FindImages(context.Background(), []string{root}, time.Time{}, 2)
	if len(images) != 2 || !more {
		t.Errorf("limit: %s more=%v", paths(images), more)
	}
}

func Test画像として開けるのは作業フォルダ内の本物のPNGとJPEGだけ(t *testing.T) {
	root, outside := setup(t)
	writeImage(t, filepath.Join(root, "ok.png"), 10, 10, time.Time{})
	writeImage(t, filepath.Join(outside, "secret.png"), 10, 10, time.Time{})
	writeImage(t, filepath.Join(root, ".ssh/key.png"), 10, 10, time.Time{})
	os.WriteFile(filepath.Join(root, "fake.png"), []byte("secret text"), 0o644)
	os.Symlink(filepath.Join(root, "src", "main.go"), filepath.Join(root, "code.png"))
	os.Mkdir(filepath.Join(root, "dir.png"), 0o755)
	cases := map[string]error{
		"ok.png":                             nil,
		"fake.png":                           ErrNotImage,
		"code.png":                           ErrNotImage,
		"src/main.go":                        ErrNotImage,
		"dir.png":                            ErrNotFound,
		"missing.png":                        ErrNotFound,
		".ssh/key.png":                       ErrForbidden,
		"../other-project/secret.png":        ErrForbidden,
		"link-out/secret.png":                ErrForbidden,
		filepath.Join(outside, "secret.png"): ErrForbidden,
		"ok.png\x00.png":                     ErrForbidden,
	}
	for p, want := range cases {
		f, _, _, err := OpenImage([]string{root}, p)
		if !errors.Is(err, want) {
			t.Errorf("%q: err = %v, want %v", p, err, want)
		}
		if f != nil {
			f.Close()
		}
	}
}

func Test縮小版は長辺を合わせ透過がなければJPEGになる(t *testing.T) {
	encode := func(img image.Image) *bytes.Reader {
		var buf bytes.Buffer
		png.Encode(&buf, img)
		return bytes.NewReader(buf.Bytes())
	}
	opaque := image.NewRGBA(image.Rect(0, 0, 100, 300))
	for i := range opaque.Pix {
		opaque.Pix[i] = 0xff
	}
	data, ctype, err := ScaleImage(encode(opaque), 60)
	if err != nil || ctype != "image/jpeg" {
		t.Fatalf("opaque: %q %v", ctype, err)
	}
	if cfg, _, _ := image.DecodeConfig(bytes.NewReader(data)); cfg.Width != 20 || cfg.Height != 60 {
		t.Errorf("size = %dx%d", cfg.Width, cfg.Height)
	}
	if _, ctype, err = ScaleImage(encode(image.NewRGBA(image.Rect(0, 0, 100, 300))), 60); err != nil || ctype != "image/png" {
		t.Errorf("transparent: %q %v", ctype, err)
	}
	if data, _, err = ScaleImage(encode(opaque), 300); data != nil || err != nil {
		t.Errorf("small enough: %d bytes %v", len(data), err)
	}
	if _, _, err = ScaleImage(bytes.NewReader([]byte("\x89PNG\r\n\x1a\nbroken")), 60); !errors.Is(err, ErrNotImage) {
		t.Errorf("broken: %v", err)
	}
}

func Test画素数が多すぎる画像は展開せずに断る(t *testing.T) {
	// A header that claims 60000x60000 pixels, without the data.
	var buf bytes.Buffer
	png.Encode(&buf, image.NewRGBA(image.Rect(0, 0, 1, 1)))
	b := buf.Bytes()
	binary.BigEndian.PutUint32(b[16:], 60000)
	binary.BigEndian.PutUint32(b[20:], 60000)
	binary.BigEndian.PutUint32(b[29:], crc32.ChecksumIEEE(b[12:29]))
	if _, _, err := ScaleImage(bytes.NewReader(b), 100); !errors.Is(err, ErrTooLarge) {
		t.Errorf("err = %v", err)
	}
}

func Test撮影時の向きを持つJPEGは縮小版でも正しい向きになる(t *testing.T) {
	// Stored lying down, red on the left; orientation 6 shows it upright with
	// the red at the top.
	img := image.NewRGBA(image.Rect(0, 0, 200, 100))
	for y := 0; y < 100; y++ {
		for x := 0; x < 200; x++ {
			c := color.RGBA{0, 0, 255, 255}
			if x < 100 {
				c = color.RGBA{255, 0, 0, 255}
			}
			img.SetRGBA(x, y, c)
		}
	}
	var buf bytes.Buffer
	jpeg.Encode(&buf, img, nil)
	exif := []byte("Exif\x00\x00MM\x00*\x00\x00\x00\x08\x00\x01\x01\x12\x00\x03\x00\x00\x00\x01\x00\x06\x00\x00\x00\x00\x00\x00")
	b := append([]byte{0xff, 0xd8, 0xff, 0xe1, 0, byte(len(exif) + 2)}, exif...)
	b = append(b, buf.Bytes()[2:]...)
	data, _, err := ScaleImage(bytes.NewReader(b), 40)
	if err != nil {
		t.Fatal(err)
	}
	got, _, err := image.Decode(bytes.NewReader(data))
	if err != nil || got.Bounds().Dx() != 20 || got.Bounds().Dy() != 40 {
		t.Fatalf("bounds = %v %v", got.Bounds(), err)
	}
	if r, _, blue, _ := got.At(10, 5).RGBA(); r < 0xc000 || blue > 0x4000 {
		t.Errorf("top is not red: r=%x b=%x", r, blue)
	}
	root := t.TempDir()
	os.WriteFile(filepath.Join(root, "p.jpg"), b, 0o644)
	if info, err := StatImage([]string{root}, "p.jpg"); err != nil || info.Width != 100 || info.Height != 200 {
		t.Errorf("stat = %+v %v", info, err)
	}
}
