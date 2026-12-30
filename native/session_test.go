package main

import (
	"context"
	"io"
	"net"
	"testing"
	"testing/synctest"
	"time"

	"github.com/tailscale/tailcat"
	"tailscale.com/tstest/integration"
	"tailscale.com/types/key"
	"tailscale.com/types/logger"
)

func TestSession(t *testing.T) {
	dm := integration.RunDERPAndSTUN(t, logger.Discard, "127.0.0.1")
	start := func() *session {
		s := newSession(dm.Regions[1])
		t.Cleanup(s.cancel)
		select {
		case <-s.ready:
		case <-time.After(12 * time.Second):
			t.Fatal("startup timeout")
		}
		if s.status() != "waiting" {
			t.Fatal("not waiting")
		}
		return s
	}
	s := start()
	if s.snapshot() != nil || restoreSession([]byte("bad")) != nil {
		t.Fatal("invalid or unissued state accepted")
	}
	code := s.invite()
	info, err := tailcat.ParseAddr(tailcat.Addr(code))
	if err != nil || info.PresharedKey.IsZero() {
		t.Fatal("missing protected invitation")
	}
	client := func() *tailcat.Client {
		c := tailcat.NewClient(tailcat.Addr(code))
		c.Logf = logger.Discard
		t.Cleanup(func() { c.Close() })
		return c
	}
	dial := func(c *tailcat.Client, d time.Duration) (net.Conn, error) {
		ctx, cancel := context.WithTimeout(context.Background(), d)
		defer cancel()
		return c.DialTCPPort(ctx, 47843)
	}
	c := client()
	fp := fingerprint(c.PublicKey())
	result := make(chan net.Conn, 1)
	go func() { conn, _ := dial(c, 20*time.Second); result <- conn }()
	for end := time.Now().Add(12 * time.Second); s.status() == "waiting" && time.Now().Before(end); {
		time.Sleep(20 * time.Millisecond)
	}
	if s.status() != "check:"+fp || s.invite() != "" || s.confirm("wrong") {
		t.Fatal("approval bypass or incorrect fingerprint")
	}
	select {
	case <-result:
		t.Fatal("connected or stopped before approval")
	default:
	}
	if !s.confirm(fp) || s.confirm(fp) || s.admit(key.NewNode().Public()) {
		t.Fatal("approval must be single peer")
	}
	legacyState := s.snapshot()
	go func() {
		if p := s.accept(); p != nil {
			p.Write([]byte("MCP"))
			p.Close()
		}
	}()
	conn := <-result
	if conn == nil {
		t.Fatal("approved client could not dial")
	}
	conn.SetDeadline(time.Now().Add(5 * time.Second))
	b, err := io.ReadAll(conn)
	conn.Close()
	if err != nil || string(b) != "MCP" {
		t.Fatalf("invalid stream: %v", err)
	}
	if conn, err := dial(client(), 2*time.Second); err == nil {
		conn.Close()
		t.Fatal("second peer admitted")
	}
	s.cancel()
	reloaded := restoreSession(legacyState)
	if reloaded == nil || !reloaded.admit(c.PublicKey()) || reloaded.admit(key.NewNode().Public()) || reloaded.agent {
		t.Fatal("legacy grant not preserved")
	}
	reloaded.cancel()
	if s.invite() != "" || s.admit(c.PublicKey()) || s.confirm(fp) {
		t.Fatal("old session usable")
	}
	fresh := start()
	if fresh.invite() == code {
		t.Fatal("reused address")
	}
	if conn, err := dial(client(), time.Second); err == nil {
		conn.Close()
		t.Fatal("old address accepted")
	}
	fresh.cancel()
	if fresh.status() != "closed" || fresh.invite() != "" || fresh.accept() != nil {
		t.Fatal("revoked session usable")
	}
	auto := start()
	if auto.admit(key.NewNode().Public()) || auto.status() != "waiting" {
		t.Fatal("standby must not accept or select a client")
	}
	code = auto.issue(true)
	if code == "" || auto.issue(true) != code || auto.invite() != "" {
		t.Fatal("mixed grants")
	}
	first := client()
	waitingState := auto.snapshot()
	go func() {
		if p := auto.accept(); p != nil {
			p.Write([]byte("agent"))
			p.Close()
		}
	}()
	stream, err := dial(first, 10*time.Second)
	if err != nil {
		t.Fatal("copied invitation failed")
	}
	stream.SetReadDeadline(time.Now().Add(4 * time.Second))
	body, err := io.ReadAll(stream)
	stream.Close()
	if err != nil || string(body) != "agent" || auto.issue(true) != "" || !auto.allowStream(first.PublicKey()) ||
		auto.admit(key.NewNode().Public()) || auto.allowStream(key.NewNode().Public()) {
		t.Fatal("agent grant is not exclusive")
	}
	saved := auto.snapshot()
	auto.cancel()
	resumed := restoreSession(saved)
	if resumed == nil {
		t.Fatal("no saved agent grant")
	}
	defer resumed.cancel()
	<-resumed.ready
	if resumed.status() != "reconnecting" || resumed.issue(true) != "" || resumed.admit(key.NewNode().Public()) ||
		!resumed.allowStream(first.PublicKey()) || !resumed.agent {
		t.Fatal("agent grant changed on reload")
	}
	resumed.cancel()
	waiting := restoreSession(waitingState)
	if waiting == nil {
		t.Fatal("lost pending handoff")
	}
	defer waiting.cancel()
	<-waiting.ready
	if waiting.status() != "waiting" || waiting.issue(true) != code || waiting.issue(false) != "" {
		t.Fatal("lost issued invitation")
	}
	if auto.issue(true) != "" || auto.allowStream(first.PublicKey()) {
		t.Fatal("stale agent grant")
	}
	compat := start()
	if compat.invite() == "" || compat.issue(true) != "" {
		t.Fatal("legacy invite upgraded")
	}
}

// Fast-forward across all former limits for both handoff and QR pairing.
func TestReconnectWithoutExpiry(t *testing.T) {
	for _, agent := range []bool{true, false} {
		synctest.Test(t, func(t *testing.T) {
			s := pendingSession()
			s.agent, s.legacy = agent, !agent
			defer s.cancel()
			k, other := key.NewNode().Public(), key.NewNode().Public()
			time.Sleep(48 * time.Hour)
			if s.admit(k) != agent {
				t.Fatal("unexpected admission before confirmation")
			}
			if !agent && (s.allowStream(k) || !s.confirm(fingerprint(k))) {
				t.Fatal("legacy fingerprint check")
			}
			if !s.allowStream(k) || s.reconnectingLocked() {
				t.Fatal("first stream not admitted")
			}
			for range 4 * 60 * 24 {
				time.Sleep(15 * time.Second)
				if s.reconnectingLocked() || !s.allowStream(k) {
					t.Fatal("active session expired")
				}
			}
			time.Sleep(7 * 24 * time.Hour)
			if !s.reconnectingLocked() || !s.admit(k) || s.admit(other) || s.allowStream(other) || !s.reconnectingLocked() {
				t.Fatal("outage must keep the original grant exclusive")
			}
			if !s.allowStream(k) || s.reconnectingLocked() || s.confirm(fingerprint(k)) {
				t.Fatal("same peer did not resume")
			}
			s.cancel()
			if s.allowStream(k) || s.admit(k) {
				t.Fatal("explicit stop must revoke the grant")
			}
		})
	}
}

func TestStopDuringStartup(t *testing.T) {
	s := newSession(region(""))
	s.cancel()
	select {
	case <-s.ready:
	case <-time.After(4 * time.Second):
		t.Fatal("startup did not stop")
	}
	if s.status() != "closed" || s.accept() != nil || s.issue(true) != "" {
		t.Fatal("a stopped server resumed")
	}
}
