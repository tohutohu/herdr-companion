package files

import (
	"bytes"
	"encoding/binary"
	"errors"
	"image"
	"image/jpeg"
	"image/png"
	"io"
	"os"
	"path/filepath"
	"strings"

	"golang.org/x/image/draw"
)

// ErrNotImage is returned for files that are not a PNG or JPEG picture,
// whatever their name says.
var ErrNotImage = errors.New("not a PNG or JPEG image")

// maxImagePixels bounds the memory a scaled copy takes to decode; larger
// pictures are served only as they are.
const maxImagePixels = 64_000_000

// IsImagePath reports whether p is named like a picture this package serves.
func IsImagePath(p string) bool {
	switch strings.ToLower(filepath.Ext(p)) {
	case ".png", ".jpg", ".jpeg":
		return true
	}
	return false
}

// OpenImage opens a PNG or JPEG inside roots, told by its content: a file
// only named like a picture is refused with ErrNotImage.
func OpenImage(roots []string, p string) (f *os.File, st os.FileInfo, contentType string, err error) {
	real, err := Resolve(roots, p)
	if err != nil {
		return nil, nil, "", err
	}
	// Checked before opening, which would block on a named pipe.
	if st, err = os.Stat(real); err != nil {
		return nil, nil, "", err
	}
	if !st.Mode().IsRegular() {
		return nil, nil, "", ErrNotFound
	}
	if !IsImagePath(real) {
		return nil, nil, "", ErrNotImage
	}
	if f, err = os.Open(real); err != nil {
		return nil, nil, "", err
	}
	head := make([]byte, 8)
	n, _ := io.ReadFull(f, head)
	switch head = head[:n]; {
	case bytes.Equal(head, []byte("\x89PNG\r\n\x1a\n")):
		contentType = "image/png"
	case bytes.HasPrefix(head, []byte("\xff\xd8\xff")):
		contentType = "image/jpeg"
	default:
		f.Close()
		return nil, nil, "", ErrNotImage
	}
	if _, err = f.Seek(0, io.SeekStart); err != nil {
		f.Close()
		return nil, nil, "", err
	}
	return f, st, contentType, nil
}

// ScaleImage returns a copy of the picture in f whose longer side is max
// pixels: a JPEG, or a PNG when the picture has transparency. It returns no
// data when the picture is not larger than that and can be served as it is.
func ScaleImage(f io.ReadSeeker, max int) (data []byte, contentType string, err error) {
	if _, err := f.Seek(0, io.SeekStart); err != nil {
		return nil, "", err
	}
	cfg, format, err := image.DecodeConfig(f)
	if err != nil {
		return nil, "", ErrNotImage
	}
	longer := cfg.Width
	if cfg.Height > longer {
		longer = cfg.Height
	}
	if longer <= max {
		return nil, "", nil
	}
	if int64(cfg.Width)*int64(cfg.Height) > maxImagePixels {
		return nil, "", ErrTooLarge
	}
	turn := 1
	if format == "jpeg" {
		turn = orientation(f)
	}
	if _, err := f.Seek(0, io.SeekStart); err != nil {
		return nil, "", err
	}
	src, _, err := image.Decode(f)
	if err != nil {
		return nil, "", ErrNotImage
	}
	side := func(n int) int {
		if n = (n*max + longer/2) / longer; n < 1 {
			return 1
		}
		return n
	}
	dst := image.NewRGBA(image.Rect(0, 0, side(cfg.Width), side(cfg.Height)))
	draw.BiLinear.Scale(dst, dst.Bounds(), src, src.Bounds(), draw.Src, nil)
	dst = oriented(dst, turn)
	var buf bytes.Buffer
	if dst.Opaque() {
		err = jpeg.Encode(&buf, dst, &jpeg.Options{Quality: 85})
		return buf.Bytes(), "image/jpeg", err
	}
	err = png.Encode(&buf, dst)
	return buf.Bytes(), "image/png", err
}

// orientation reads the EXIF orientation (1 to 8) of a JPEG, which the
// decoder ignores and a scaled copy does not carry; 1, upright, without one.
func orientation(f io.ReadSeeker) int {
	if _, err := f.Seek(2, io.SeekStart); err != nil {
		return 1
	}
	var head [4]byte
	for {
		if _, err := io.ReadFull(f, head[:]); err != nil || head[0] != 0xff || head[1] == 0xda {
			return 1
		}
		size := int(binary.BigEndian.Uint16(head[2:])) - 2
		if size < 0 {
			return 1
		}
		if head[1] != 0xe1 {
			if _, err := f.Seek(int64(size), io.SeekCurrent); err != nil {
				return 1
			}
			continue
		}
		seg := make([]byte, size)
		if _, err := io.ReadFull(f, seg); err != nil {
			return 1
		}
		if tiff, ok := bytes.CutPrefix(seg, []byte("Exif\x00\x00")); ok {
			return tiffOrientation(tiff)
		}
	}
}

func tiffOrientation(b []byte) int {
	if len(b) < 8 {
		return 1
	}
	var order binary.ByteOrder = binary.BigEndian
	if b[0] == 'I' {
		order = binary.LittleEndian
	}
	at := int64(order.Uint32(b[4:]))
	if at+2 > int64(len(b)) {
		return 1
	}
	n := int64(order.Uint16(b[at:]))
	for i := int64(0); i < n; i++ {
		e := at + 2 + i*12
		if e+12 > int64(len(b)) {
			return 1
		}
		if order.Uint16(b[e:]) == 0x0112 {
			if v := int(order.Uint16(b[e+8:])); v >= 1 && v <= 8 {
				return v
			}
			return 1
		}
	}
	return 1
}

// oriented turns a picture stored with an EXIF orientation upright.
func oriented(src *image.RGBA, turn int) *image.RGBA {
	if turn <= 1 {
		return src
	}
	w, h := src.Rect.Dx(), src.Rect.Dy()
	dw, dh := w, h
	if turn >= 5 {
		dw, dh = h, w
	}
	dst := image.NewRGBA(image.Rect(0, 0, dw, dh))
	for y := 0; y < dh; y++ {
		for x := 0; x < dw; x++ {
			var sx, sy int
			switch turn {
			case 2:
				sx, sy = w-1-x, y
			case 3:
				sx, sy = w-1-x, h-1-y
			case 4:
				sx, sy = x, h-1-y
			case 5:
				sx, sy = y, x
			case 6:
				sx, sy = y, h-1-x
			case 7:
				sx, sy = w-1-y, h-1-x
			case 8:
				sx, sy = w-1-y, x
			}
			copy(dst.Pix[dst.PixOffset(x, y):][:4], src.Pix[src.PixOffset(sx, sy):][:4])
		}
	}
	return dst
}
