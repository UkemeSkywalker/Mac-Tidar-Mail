package mailcrypto

import (
	"bytes"
	"errors"
	"io"

	"github.com/ProtonMail/go-crypto/openpgp/packet"
)

// Limits on what a locked key may ask of the phone. Keys come from the server, so these are checked
// before any Argon2 work starts. Production uses 3 passes, 4 lanes and 2^16 KiB (64 MiB).
const (
	maxMemoryExponent = 18 // 256 MiB
	maxPasses         = 10
	maxParallelism    = 16
)

const (
	algoECDH        = 18
	algoEdDSALegacy = 22
	usageAEAD       = 253
	s2kArgon2       = 4
)

var errKeyFormat = errors.New("mailcrypto: unsupported key format")

// checkLockedKey accepts only the one format the web app writes: v4, legacy Curve25519, every
// secret packet locked with Argon2 and AEAD, within the limits above.
func checkLockedKey(binaryKey []byte) error {
	reader := packet.NewOpaqueReader(bytes.NewReader(binaryKey))
	secrets := 0
	for {
		p, err := reader.Next()
		if errors.Is(err, io.EOF) {
			break
		}
		if err != nil {
			return errKeyFormat
		}
		if p.Tag != 5 && p.Tag != 7 {
			continue
		}
		if err := checkSecretPacket(p.Contents); err != nil {
			return err
		}
		secrets++
	}
	if secrets == 0 {
		return errKeyFormat
	}
	return nil
}

func checkSecretPacket(b []byte) error {
	c := cursor{b: b}
	version := c.byte()
	c.skip(4) // creation time
	algo := c.byte()
	if version != 4 || (algo != algoECDH && algo != algoEdDSALegacy) {
		return errKeyFormat
	}
	c.skip(int(c.byte())) // curve OID
	bits := int(c.byte())<<8 | int(c.byte())
	c.skip((bits + 7) / 8) // public point
	if algo == algoECDH {
		c.skip(int(c.byte())) // KDF parameters
	}
	usage := c.byte()
	c.skip(2) // cipher, AEAD mode
	s2k := c.byte()
	c.skip(16) // salt
	passes, lanes, memory := c.byte(), c.byte(), c.byte()
	if c.bad || usage != usageAEAD || s2k != s2kArgon2 {
		return errKeyFormat
	}
	if passes == 0 || passes > maxPasses || lanes == 0 || lanes > maxParallelism || memory > maxMemoryExponent {
		return errors.New("mailcrypto: key asks for too much work to unlock")
	}
	return nil
}

type cursor struct {
	b   []byte
	bad bool
}

func (c *cursor) skip(n int) {
	if n > len(c.b) {
		c.bad, c.b = true, nil
		return
	}
	c.b = c.b[n:]
}

func (c *cursor) byte() byte {
	if len(c.b) == 0 {
		c.bad = true
		return 0
	}
	v := c.b[0]
	c.b = c.b[1:]
	return v
}
