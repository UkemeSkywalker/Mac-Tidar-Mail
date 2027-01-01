package mailcrypto

import (
	"encoding/base64"
	"encoding/json"
	"flag"
	"os"
	"strings"
	"testing"
	"time"

	"github.com/ProtonMail/gopenpgp/v3/crypto"
)

var update = flag.Bool("update", false, "rewrite ../testdata/mobile-vectors.json, which the web tests open")

type storedKey struct{ Fingerprint, PublicKey, PrivateKey, Status string }
type keyState struct {
	PrimaryFingerprint string
	Keys               []storedKey
	Recovery           struct {
		Fingerprint, PublicKey, PrivateKey string
		Copies                             map[string]string
	}
}
type person struct {
	Address, Password, DisplayName, Passphrase, RecoveryCode string
	State                                                   keyState
}
type vectors struct {
	Alice, Bob person
	Signed     struct {
		Header, Body, Attachment, AttachmentText string
		Expected                                 struct{ Header, Body map[string]any }
	}
	Inbound  struct{ Header, Body string }
	Settings struct{ Blob string }
	Reset    struct {
		NewPassword string
		State       keyState
	}
}

func load(t testing.TB) vectors {
	t.Helper()
	raw, err := os.ReadFile("../testdata/web-vectors.json")
	if err != nil {
		t.Fatal(err)
	}
	var v vectors
	if err := json.Unmarshal(raw, &v); err != nil {
		t.Fatal(err)
	}
	return v
}

func must[T any](v T, err error) func(testing.TB) T {
	return func(t testing.TB) T {
		t.Helper()
		if err != nil {
			t.Fatal(err)
		}
		return v
	}
}

func unlock(t testing.TB, p person) *PrivateKey {
	t.Helper()
	k := must(UnlockKey(p.State.Keys[0].PrivateKey, DerivePassphrase(p.Password, p.Address)))(t)
	if k.Fingerprint() != p.State.PrimaryFingerprint {
		t.Fatalf("fingerprint %s, want %s", k.Fingerprint(), p.State.PrimaryFingerprint)
	}
	return k
}

func mine(ks ...*PrivateKey) *PrivateKeys {
	l := NewPrivateKeys()
	for _, k := range ks {
		l.Add(k)
	}
	return l
}

func from(t testing.TB, armored ...string) *PublicKeys {
	l := NewPublicKeys()
	for _, a := range armored {
		l.Add(must(ReadPublicKey(a))(t))
	}
	return l
}

func unb64(t testing.TB, s string) []byte { return must(base64.StdEncoding.DecodeString(s))(t) }

func TestOpensWhatTheWebAppMakes(t *testing.T) {
	v := load(t)
	if got := DerivePassphrase(v.Alice.Password, " Alice@Example.TEST "); got != v.Alice.Passphrase {
		t.Fatalf("passphrase %s, want %s", got, v.Alice.Passphrase)
	}
	alice := unlock(t, v.Alice)
	bobPublic := from(t, v.Bob.State.Keys[0].PublicKey)

	header := must(DecryptArmored(v.Signed.Header, mine(alice), bobPublic))(t)
	var h map[string]any
	if err := json.Unmarshal(header.Data, &h); err != nil || h["subject"] != v.Signed.Expected.Header["subject"] {
		t.Fatalf("header %s (%v)", header.Data, err)
	}
	body := must(Decrypt(unb64(t, v.Signed.Body), mine(alice), bobPublic))(t)
	attachment := must(Decrypt(unb64(t, v.Signed.Attachment), mine(alice), bobPublic))(t)
	if string(attachment.Data) != v.Signed.AttachmentText || !strings.Contains(string(body.Data), "Here is the plan.") {
		t.Fatal("wrong content")
	}
	for name, d := range map[string]*Decrypted{"header": header, "body": body, "attachment": attachment} {
		if d.Status != StatusVerified {
			t.Errorf("%s is %s, want verified", name, d.Status)
		}
	}
	inbound := must(DecryptArmored(v.Inbound.Header, mine(alice), bobPublic))(t)
	if inbound.Status != StatusUnsigned || !strings.Contains(string(inbound.Data), "Hello from outside") {
		t.Errorf("inbound %s %s", inbound.Status, inbound.Data)
	}
	settings := must(DecryptArmored(v.Settings.Blob, mine(alice), from(t, v.Alice.State.Keys[0].PublicKey)))(t)
	if settings.Status != StatusVerified || !strings.Contains(string(settings.Data), "Travel") {
		t.Errorf("settings %s %s", settings.Status, settings.Data)
	}
}

func TestSignatureStatuses(t *testing.T) {
	v := load(t)
	alice := unlock(t, v.Alice)
	if d := must(DecryptArmored(v.Signed.Header, mine(alice), nil))(t); d.Status != StatusUnverified {
		t.Errorf("no sender keys: %s, want unverified", d.Status)
	}
	wrong := from(t, v.Alice.State.Keys[0].PublicKey)
	if d := must(DecryptArmored(v.Signed.Header, mine(alice), wrong))(t); d.Status != StatusInvalid {
		t.Errorf("someone else's key: %s, want invalid", d.Status)
	}
}

func TestRecoversMailAfterAReset(t *testing.T) {
	v := load(t)
	reset := v.Reset.State
	fresh := must(UnlockKey(reset.Keys[0].PrivateKey, DerivePassphrase(v.Reset.NewPassword, v.Alice.Address)))(t)
	if _, err := DecryptArmored(v.Signed.Header, mine(fresh), nil); err == nil {
		t.Fatal("the new key opened mail from before the reset")
	}
	recovery := must(UnlockKey(reset.Recovery.PrivateKey, v.Alice.RecoveryCode))(t)
	old := reset.Keys[1].Fingerprint
	copied := must(DecryptArmored(reset.Recovery.Copies[old], mine(recovery), nil))(t)
	restored := must(ImportKey(copied.Data))(t)
	if restored.Fingerprint() != old {
		t.Fatalf("restored %s, want %s", restored.Fingerprint(), old)
	}
	must(DecryptArmored(v.Signed.Header, mine(fresh, restored), nil))(t)
}

func TestRefusals(t *testing.T) {
	v := load(t)
	stored := v.Alice.State.Keys[0]
	if _, err := UnlockKey(stored.PrivateKey, "nope"); err == nil || !IsWrongPassphrase(err.Error()) {
		t.Errorf("wrong passphrase gave %v", err)
	}
	if _, err := ReadPublicKey(stored.PrivateKey); err == nil {
		t.Error("a private key was accepted as public")
	}
	if _, err := UnlockKey(stored.PublicKey, "x"); err == nil {
		t.Error("a public key was accepted as private")
	}
	bob := unlock(t, v.Bob)
	if _, err := DecryptArmored(v.Inbound.Header, mine(bob), nil); err == nil {
		t.Error("Bob opened Alice's mail")
	}
	tampered := unb64(t, v.Signed.Body)
	tampered[len(tampered)-30] ^= 1
	if _, err := Decrypt(tampered, mine(unlock(t, v.Alice)), nil); err == nil {
		t.Error("a tampered message opened")
	}
}

// A server that swaps in an enormous Argon2 cost must be refused before any memory is used.
func TestRefusesExpensiveKeys(t *testing.T) {
	v := load(t)
	locked := must(crypto.NewKeyFromArmored(v.Alice.State.Keys[0].PrivateKey))(t)
	raw := must(locked.Serialize())(t)
	if err := checkLockedKey(raw); err != nil {
		t.Fatal(err)
	}
	marker := []byte{3, 4, 16} // passes, lanes, memory exponent
	changed := 0
	for i := 0; i+3 <= len(raw); i++ {
		if string(raw[i:i+3]) != string(marker) {
			continue
		}
		bad := append([]byte{}, raw...)
		bad[i+2] = 21
		if checkLockedKey(bad) != nil {
			changed++
		}
	}
	if changed != 2 {
		t.Errorf("refused %d raised costs, want 2 (key and subkey)", changed)
	}
	if err := checkLockedKey(raw[:60]); err == nil {
		t.Error("a truncated key passed")
	}
	k := must(crypto.NewKeyFromArmored(v.Alice.State.Keys[0].PublicKey))(t)
	if err := checkLockedKey(must(k.Serialize())(t)); err == nil {
		t.Error("a public key passed")
	}
}

func TestUnlockTime(t *testing.T) {
	v := load(t)
	start := time.Now()
	unlock(t, v.Alice)
	t.Logf("unlock took %s", time.Since(start))
}

// Writes keys and mail for services/mail/test/crypto/mobile-vectors.test.ts to open.
func TestWriteVectorsForTheWebApp(t *testing.T) {
	v := load(t)
	const address, password = "carol@example.test", "Synthetic-Pass-4!"
	carol := must(GenerateKey("Carol Ünïcode", address))(t)
	locked := must(carol.Lock(DerivePassphrase(password, address)))(t)
	reopened := must(UnlockKey(locked, DerivePassphrase(password, address)))(t)
	if reopened.Fingerprint() != carol.Fingerprint() {
		t.Fatal("lock and unlock changed the key")
	}
	public := must(carol.Public())(t)
	to := from(t, v.Alice.State.Keys[0].PublicKey)
	to.Add(public)
	header := []byte(`{"v":1,"subject":"From a phone 🌿","preview":"Hi","fromName":"Carol","attachments":[]}`)
	body := []byte(`{"v":1,"text":"Hi Alice"}`)
	out := map[string]any{
		"note":        "Synthetic test data made by `go test -run Write -update` in mobile/crypto-go. No real account, key or mail.",
		"address":     address,
		"password":    password,
		"fingerprint": carol.Fingerprint(),
		"publicKey":   must(public.Armor())(t),
		"privateKey":  locked,
		"header":      must(EncryptArmored(header, to, carol))(t),
		"body":        base64.StdEncoding.EncodeToString(must(Encrypt(body, to, carol))(t)),
		"unsigned":    must(EncryptArmored(header, to, nil))(t),
	}
	if d := must(DecryptArmored(out["header"].(string), mine(unlock(t, v.Alice)), NewPublicKeysOf(public)))(t); d.Status != StatusVerified {
		t.Errorf("own message is %s", d.Status)
	}
	if !*update {
		return
	}
	raw := must(json.MarshalIndent(out, "", " "))(t)
	if err := os.WriteFile("../testdata/mobile-vectors.json", append(raw, '\n'), 0o644); err != nil {
		t.Fatal(err)
	}
}

func NewPublicKeysOf(k *PublicKey) *PublicKeys {
	l := NewPublicKeys()
	l.Add(k)
	return l
}
