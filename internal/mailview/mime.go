package mailview

import (
	"bytes"
	"encoding/base64"
	"io"
	"mime"
	"mime/multipart"
	"mime/quotedprintable"
	"net/mail"
	"net/textproto"
	"strings"
	"unicode/utf8"
)

// Part is one leaf of the MIME tree, transfer-decoded (charset untouched).
type Part struct {
	MediaType   string
	Params      map[string]string
	Disposition string // "", "inline", "attachment"
	Filename    string
	CID         string
	Data        []byte
}

func (p Part) IsAttachment() bool { return p.Disposition == "attachment" }

// Text returns the part's text converted to UTF-8.
func (p Part) Text() string { return toUTF8(p.Data, p.Params["charset"]) }

// Message is a parsed email.
type Message struct {
	Header mail.Header
	Parts  []Part
}

var wordDecoder = &mime.WordDecoder{CharsetReader: func(cs string, r io.Reader) (io.Reader, error) {
	b, err := io.ReadAll(r)
	if err != nil {
		return nil, err
	}
	return strings.NewReader(toUTF8(b, cs)), nil
}}

// Parse reads a raw RFC 5322 message.
func Parse(r io.Reader) (*Message, error) {
	m, err := mail.ReadMessage(r)
	if err != nil {
		return nil, err
	}
	msg := &Message{Header: m.Header}
	walk(textproto.MIMEHeader(m.Header), m.Body, &msg.Parts, 0)
	return msg, nil
}

func walk(h textproto.MIMEHeader, body io.Reader, out *[]Part, depth int) {
	ct := h.Get("Content-Type")
	if ct == "" {
		ct = "text/plain; charset=us-ascii"
	}
	mt, params, err := mime.ParseMediaType(ct)
	if err != nil {
		mt, params = "text/plain", map[string]string{}
	}

	if strings.HasPrefix(mt, "multipart/") && params["boundary"] != "" && depth < 20 {
		mr := multipart.NewReader(body, params["boundary"])
		for {
			p, err := mr.NextRawPart() // raw: we decode transfer encodings ourselves
			if err != nil {
				return
			}
			walk(p.Header, p, out, depth+1)
		}
	}

	data, _ := io.ReadAll(transferDecoder(h.Get("Content-Transfer-Encoding"), body))
	disp, dparams, _ := mime.ParseMediaType(h.Get("Content-Disposition"))
	name := dparams["filename"]
	if name == "" {
		name = params["name"]
	}
	if dec, err := wordDecoder.DecodeHeader(name); err == nil {
		name = dec
	}
	*out = append(*out, Part{
		MediaType:   mt,
		Params:      params,
		Disposition: strings.ToLower(disp),
		Filename:    name,
		CID:         strings.Trim(h.Get("Content-ID"), "<> "),
		Data:        data,
	})
}

func transferDecoder(enc string, r io.Reader) io.Reader {
	switch strings.ToLower(strings.TrimSpace(enc)) {
	case "base64":
		return base64.NewDecoder(base64.StdEncoding, r) // ignores \r and \n
	case "quoted-printable":
		return quotedprintable.NewReader(r)
	}
	return r
}

// BodyIndex picks the part to display: HTML if there is one, else plain
// text. -1 if there's neither.
func (m *Message) BodyIndex() int {
	for _, want := range []string{"text/html", "text/plain"} {
		for i, p := range m.Parts {
			if p.MediaType == want && !p.IsAttachment() {
				return i
			}
		}
	}
	return -1
}

// DecodedHeader returns a header with RFC 2047 encoded words decoded.
func (m *Message) DecodedHeader(key string) string {
	v := m.Header.Get(key)
	if d, err := wordDecoder.DecodeHeader(v); err == nil {
		return d
	}
	return v
}

// Addresses parses an address header; falls back to the decoded raw value.
func (m *Message) Addresses(key string) []*mail.Address {
	p := mail.AddressParser{WordDecoder: wordDecoder}
	list, err := p.ParseList(m.Header.Get(key))
	if err != nil {
		return nil
	}
	return list
}

// --- charsets ---------------------------------------------------------------
// Stdlib has no charset tables, so cover what Swedish/European mail actually
// uses. Anything else: kept if it's valid UTF-8, else read as Latin-1.

var cp1252 = [32]rune{
	0x20AC, 0xFFFD, 0x201A, 0x0192, 0x201E, 0x2026, 0x2020, 0x2021,
	0x02C6, 0x2030, 0x0160, 0x2039, 0x0152, 0xFFFD, 0x017D, 0xFFFD,
	0xFFFD, 0x2018, 0x2019, 0x201C, 0x201D, 0x2022, 0x2013, 0x2014,
	0x02DC, 0x2122, 0x0161, 0x203A, 0x0153, 0xFFFD, 0x017E, 0x0178,
}

var latin9 = map[byte]rune{0xA4: '€', 0xA6: 'Š', 0xA8: 'š', 0xB4: 'Ž', 0xB8: 'ž', 0xBC: 'Œ', 0xBD: 'œ', 0xBE: 'Ÿ'}

func toUTF8(b []byte, charset string) string {
	cs := strings.ToLower(strings.Trim(charset, `" `))
	switch cs {
	case "", "utf-8", "utf8", "us-ascii", "ascii":
		if utf8.Valid(b) {
			return string(b)
		}
		if cs == "utf-8" || cs == "utf8" {
			return strings.ToValidUTF8(string(b), "�")
		}
		return latin1(b, nil)
	case "iso-8859-1", "iso8859-1", "latin1", "l1", "iso_8859-1":
		return latin1(b, nil)
	case "windows-1252", "cp1252":
		return latin1(b, func(c byte) (rune, bool) {
			if c >= 0x80 && c < 0xA0 {
				return cp1252[c-0x80], true
			}
			return 0, false
		})
	case "iso-8859-15", "latin9", "latin-9":
		return latin1(b, func(c byte) (rune, bool) { r, ok := latin9[c]; return r, ok })
	}
	if utf8.Valid(b) {
		return string(b)
	}
	return latin1(b, nil)
}

func latin1(b []byte, override func(byte) (rune, bool)) string {
	var buf bytes.Buffer
	buf.Grow(len(b) + len(b)/4)
	for _, c := range b {
		if override != nil {
			if r, ok := override(c); ok {
				buf.WriteRune(r)
				continue
			}
		}
		buf.WriteRune(rune(c))
	}
	return buf.String()
}
