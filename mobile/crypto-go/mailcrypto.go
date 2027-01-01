// Package mailcrypto is the mobile app's only OpenPGP code: a small wrapper around Proton's GopenPGP
// that reads and writes exactly the formats in services/mail/src/crypto/README.md.
//
// The exported API sticks to types gomobile can bind (strings, bytes, ints and pointers to structs).
package mailcrypto

import (
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"strings"

	"github.com/ProtonMail/go-crypto/openpgp/armor"
	"github.com/ProtonMail/go-crypto/openpgp/packet"
	"github.com/ProtonMail/go-crypto/openpgp/s2k"
	"github.com/ProtonMail/gopenpgp/v3/constants"
	"github.com/ProtonMail/gopenpgp/v3/crypto"
	"github.com/ProtonMail/gopenpgp/v3/profile"
)

// Signature statuses, the same words the web app uses.
const (
	StatusVerified   = "verified"
	StatusInvalid    = "invalid"
	StatusUnverified = "unverified"
	StatusUnsigned   = "unsigned"
)

// Decompressed messages above this are refused, so a small message can't fill the phone's memory.
const maxMessageSize = 64 << 20

// Production Argon2 cost: RFC 9106's second recommended option, the same as the web app.
const (
	lockPasses      = 3
	lockParallelism = 4
	lockMemoryKiB   = 64 * 1024
)

var (
	errWrongPassphrase = errors.New("mailcrypto: wrong passphrase")
	errDecrypt         = errors.New("mailcrypto: could not decrypt")
)

// IsWrongPassphrase tells a mistyped password from every other failure, by message, because gomobile
// only carries the text of an error across to Kotlin and Swift.
func IsWrongPassphrase(message string) bool {
	return strings.Contains(message, errWrongPassphrase.Error())
}

func pgp() *crypto.PGPHandle {
	p := profile.Default()
	p.CipherKeyEncryption = packet.CipherAES256
	p.AeadKeyEncryption = &packet.AEADConfig{DefaultMode: packet.AEADModeGCM}
	p.S2kKeyEncryption = &s2k.Config{
		S2KMode: s2k.Argon2S2K,
		Argon2Config: &s2k.Argon2Config{
			NumberOfPasses:      lockPasses,
			DegreeOfParallelism: lockParallelism,
			Memory:              lockMemoryKiB,
		},
	}
	return crypto.PGPWithProfile(p)
}

// NormalizeAddress matches normalizeAddress in the web app.
func NormalizeAddress(address string) string {
	return strings.ToLower(strings.TrimSpace(address))
}

// DerivePassphrase turns the account password into the private key's passphrase.
func DerivePassphrase(password, address string) string {
	sum := sha256.Sum256([]byte("mactidar-mail/key-passphrase/v1\x00" + NormalizeAddress(address) + "\x00" + password))
	return hex.EncodeToString(sum[:])
}

// PrivateKey is an unlocked mailbox or recovery key. Memory only.
type PrivateKey struct{ key *crypto.Key }

// PublicKey is a key that can be shared.
type PublicKey struct{ key *crypto.Key }

// GenerateKey makes a v4 Ed25519 key with an X25519 subkey, in the legacy encoding the web app uses.
func GenerateKey(name, address string) (*PrivateKey, error) {
	key, err := pgp().KeyGeneration().AddUserId(name, NormalizeAddress(address)).New().GenerateKey()
	if err != nil {
		return nil, err
	}
	return &PrivateKey{key}, nil
}

// UnlockKey opens an armored, locked private key.
func UnlockKey(armored, passphrase string) (*PrivateKey, error) {
	locked, err := crypto.NewKeyFromArmored(armored)
	if err != nil || !locked.IsPrivate() {
		return nil, errKeyFormat
	}
	raw, err := locked.Serialize()
	if err != nil {
		return nil, errKeyFormat
	}
	if err := checkLockedKey(raw); err != nil {
		return nil, err
	}
	key, err := locked.Unlock([]byte(passphrase))
	if err != nil {
		return nil, errWrongPassphrase
	}
	return &PrivateKey{key}, nil
}

// ImportKey reads the binary form of an unlocked key (from a recovery copy or the device vault).
func ImportKey(data []byte) (*PrivateKey, error) {
	key, err := crypto.NewKey(data)
	if err != nil || !key.IsPrivate() {
		return nil, errKeyFormat
	}
	if open, err := key.IsUnlocked(); err != nil || !open {
		return nil, errKeyFormat
	}
	return &PrivateKey{key}, nil
}

// Export is the binary form of the unlocked key. Treat it as a secret.
func (k *PrivateKey) Export() ([]byte, error) { return k.key.Serialize() }

// Lock returns the armored key locked under a passphrase.
func (k *PrivateKey) Lock(passphrase string) (string, error) {
	if passphrase == "" {
		return "", errors.New("mailcrypto: a passphrase is required")
	}
	locked, err := pgp().LockKey(k.key, []byte(passphrase))
	if err != nil {
		return "", err
	}
	return locked.Armor()
}

// Fingerprint is lowercase hex, as stored in the key state.
func (k *PrivateKey) Fingerprint() string { return k.key.GetFingerprint() }

// Public returns the shareable half.
func (k *PrivateKey) Public() (*PublicKey, error) {
	key, err := k.key.ToPublic()
	if err != nil {
		return nil, err
	}
	return &PublicKey{key}, nil
}

// Clear wipes the secret numbers from memory. The key can't be used afterwards.
func (k *PrivateKey) Clear() { k.key.ClearPrivateParams() }

// ReadPublicKey parses an armored public key and refuses private ones.
func ReadPublicKey(armored string) (*PublicKey, error) {
	key, err := crypto.NewKeyFromArmored(armored)
	if err != nil || key.IsPrivate() {
		return nil, errKeyFormat
	}
	return &PublicKey{key}, nil
}

// Fingerprint is lowercase hex.
func (k *PublicKey) Fingerprint() string { return k.key.GetFingerprint() }

// Armor returns the key as text.
func (k *PublicKey) Armor() (string, error) { return k.key.Armor() }

// PublicKeys is a list, since gomobile can't bind slices of structs.
type PublicKeys struct{ keys []*crypto.Key }

// NewPublicKeys returns an empty list.
func NewPublicKeys() *PublicKeys { return &PublicKeys{} }

// Add appends a key.
func (l *PublicKeys) Add(k *PublicKey) { l.keys = append(l.keys, k.key) }

// PrivateKeys is a list of unlocked keys.
type PrivateKeys struct{ keys []*crypto.Key }

// NewPrivateKeys returns an empty list.
func NewPrivateKeys() *PrivateKeys { return &PrivateKeys{} }

// Add appends a key.
func (l *PrivateKeys) Add(k *PrivateKey) { l.keys = append(l.keys, k.key) }

func ring(keys []*crypto.Key) (*crypto.KeyRing, error) {
	r, err := crypto.NewKeyRing(nil)
	if err != nil {
		return nil, err
	}
	for _, k := range keys {
		if err := r.AddKey(k); err != nil {
			return nil, err
		}
	}
	return r, nil
}

// Encrypt encrypts to every recipient and, when signer isn't nil, signs inside the message.
func Encrypt(data []byte, recipients *PublicKeys, signer *PrivateKey) ([]byte, error) {
	if recipients == nil || len(recipients.keys) == 0 {
		return nil, errors.New("mailcrypto: at least one recipient key is required")
	}
	to, err := ring(recipients.keys)
	if err != nil {
		return nil, err
	}
	b := pgp().Encryption().Recipients(to)
	if signer != nil {
		b = b.SigningKey(signer.key)
	}
	h, err := b.New()
	if err != nil {
		return nil, err
	}
	msg, err := h.Encrypt(data)
	if err != nil {
		return nil, err
	}
	return msg.Bytes(), nil
}

// EncryptArmored is Encrypt with text output, for headers, drafts and settings.
func EncryptArmored(data []byte, recipients *PublicKeys, signer *PrivateKey) (string, error) {
	raw, err := Encrypt(data, recipients, signer)
	if err != nil {
		return "", err
	}
	return crypto.NewPGPMessage(raw).Armor()
}

// Decrypted is a decrypted message and what its signature says.
type Decrypted struct {
	Data   []byte
	Status string
}

// Decrypt opens a binary message with any of keys. senders may be nil.
func Decrypt(message []byte, keys *PrivateKeys, senders *PublicKeys) (*Decrypted, error) {
	if keys == nil || len(keys.keys) == 0 {
		return nil, errDecrypt
	}
	mine, err := ring(keys.keys)
	if err != nil {
		return nil, errDecrypt
	}
	b := pgp().Decryption().DecryptionKeys(mine).MaxDecompressedMessageSize(maxMessageSize).DisableIntendedRecipients()
	haveSenders := senders != nil && len(senders.keys) > 0
	if haveSenders {
		from, err := ring(senders.keys)
		if err != nil {
			return nil, errDecrypt
		}
		b = b.VerificationKeys(from)
	}
	h, err := b.New()
	if err != nil {
		return nil, errDecrypt
	}
	res, err := h.Decrypt(message, crypto.Bytes)
	if err != nil {
		return nil, errDecrypt
	}
	return &Decrypted{Data: res.Bytes(), Status: status(&res.VerifyResult, haveSenders)}, nil
}

// DecryptArmored is Decrypt for text input.
func DecryptArmored(message string, keys *PrivateKeys, senders *PublicKeys) (*Decrypted, error) {
	block, err := armor.Decode(strings.NewReader(message))
	if err != nil || block.Type != constants.PGPMessageHeader {
		return nil, errDecrypt
	}
	msg, err := crypto.NewPGPMessageFromArmored(message)
	if err != nil {
		return nil, errDecrypt
	}
	return Decrypt(msg.Bytes(), keys, senders)
}

func status(r *crypto.VerifyResult, haveSenders bool) string {
	if len(r.Signatures) == 0 {
		return StatusUnsigned
	}
	if !haveSenders {
		return StatusUnverified
	}
	if r.SignatureError() == nil {
		return StatusVerified
	}
	return StatusInvalid
}
