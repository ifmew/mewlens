// The only service on this in-process Tailcat network is the foreground
// activity's existing MCP endpoint. No OS routes, TCP forwarding or VPN.
package main

import (
	"context"
	"crypto/sha256"
	"encoding/json"
	"fmt"
	"net"
	"sync"
	"time"

	"github.com/tailscale/tailcat"
	"tailscale.com/tailcfg"
	"tailscale.com/types/key"
	"tailscale.com/types/logger"
)

// Missing heartbeats for 35 s changes only the UI. A network outage must
// never revoke a grant or allow a second client to take it over.
const reconnectAfter = 35 * time.Second

type session struct {
	server      *tailcat.Server
	ctx         context.Context
	cancel      context.CancelFunc
	ready       chan struct{}
	listener    net.Listener
	mu          sync.Mutex
	candidate   key.NodePublic
	approved    bool
	agent       bool
	legacy      bool
	lastContact time.Time
}

func fingerprint(k key.NodePublic) string {
	raw := k.Raw32()
	sum := sha256.Sum256(raw[:])
	return fmt.Sprintf("%X-%X-%X", sum[:2], sum[2:4], sum[4:6])
}

func region(host string) *tailcfg.DERPRegion {
	if host == "" {
		return nil
	}
	return &tailcfg.DERPRegion{RegionID: 999, RegionCode: "private", RegionName: "Private",
		Nodes: []*tailcfg.DERPNode{{Name: "999a", RegionID: 999, HostName: host}}}
}

func pendingSession() *session {
	ctx, cancel := context.WithCancel(context.Background())
	return &session{ctx: ctx, cancel: cancel, ready: make(chan struct{})}
}

func newSession(reg *tailcfg.DERPRegion) *session {
	s := pendingSession()
	go s.run(reg, key.NewNode(), tailcat.NewPresharedKey())
	return s
}

// Only the Android app's private, Keystore-protected file may supply this
// state. No server identity is ever sent to a client or included in an invite.
type savedGrant struct {
	Version  int
	Identity key.NodePrivate
	Address  string
	Peer     key.NodePublic
	Agent    bool
}

func (s *session) snapshot() []byte {
	select {
	case <-s.ready:
	default:
		return nil
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.ctx.Err() != nil || s.server == nil || !s.agent && !s.approved || s.approved == s.candidate.IsZero() {
		return nil
	}
	data, err := json.Marshal(savedGrant{1, s.server.Key, string(s.server.TailcatAddr()), s.candidate, s.agent})
	if err != nil {
		return nil
	}
	return data
}

func restoreSession(data []byte) *session {
	var g savedGrant
	if len(data) > 16384 || json.Unmarshal(data, &g) != nil || g.Version != 1 || g.Identity.IsZero() || (!g.Agent && g.Peer.IsZero()) {
		return nil
	}
	ci, err := tailcat.ParseAddr(tailcat.Addr(g.Address))
	if err != nil || ci.ServerPublic.NodePublic != g.Identity.Public() || ci.ServerDiscoPublic != tailcat.DiscoPublicForNode(g.Identity) ||
		ci.PresharedKey.IsZero() || len(ci.Region) != 1 || len(ci.Region[0].Nodes) == 0 {
		return nil
	}
	s := pendingSession()
	s.agent, s.legacy = g.Agent, !g.Agent
	s.candidate, s.approved = g.Peer, !g.Peer.IsZero()
	go s.run(ci.Region[0], g.Identity, ci.PresharedKey)
	return s
}

func (s *session) run(reg *tailcfg.DERPRegion, identity key.NodePrivate, psk tailcat.PresharedKey) {
	// The phone can enter the foreground before its network is up. Retry
	// discovery until the user closes MCP. Never rotate a published address.
	for delay := time.Second; s.ctx.Err() == nil; delay = min(15*time.Second, 2*delay) {
		server := &tailcat.Server{Logf: logger.Discard, Region: reg, AllowClient: s.admit, Key: identity, PresharedKey: psk}
		ctx, cancel := context.WithTimeout(s.ctx, 35*time.Second)
		ln, err := server.Listen(ctx, "tcp", ":47843")
		cancel()
		if err == nil {
			s.server, s.listener = server, ln
			break
		}
		server.Close()
		select {
		case <-s.ctx.Done():
		case <-time.After(delay):
		}
	}
	close(s.ready)
	<-s.ctx.Done()
	s.mu.Lock()
	s.candidate = key.NodePublic{}
	s.approved = false
	s.mu.Unlock()
	if s.server != nil {
		s.server.Close()
	}
}

func (s *session) admit(k key.NodePublic) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.ctx.Err() != nil || k.IsZero() {
		return false
	}
	// The invite is a capability only after the user explicitly copies it.
	// An announcement never consumes it. Pin the first authenticated stream.
	if s.agent {
		return s.candidate.IsZero() || s.candidate == k
	}
	if !s.legacy {
		return false
	}
	if s.candidate.IsZero() {
		s.candidate = k
	}
	return s.approved && s.candidate == k
}

func (s *session) confirm(code string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.ctx.Err() != nil || !s.legacy || s.approved || s.candidate.IsZero() || fingerprint(s.candidate) != code {
		return false
	}
	s.lastContact = time.Now()
	s.approved = true
	return true
}

// Only a new authenticated stream from the approved key counts as contact.
func (s *session) allowStream(k key.NodePublic) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.ctx.Err() != nil || k.IsZero() {
		return false
	}
	if s.agent && s.candidate.IsZero() {
		s.candidate, s.approved = k, true
	}
	if !s.approved || k != s.candidate {
		return false
	}
	s.lastContact = time.Now()
	return true
}

func (s *session) reconnectingLocked() bool {
	return s.approved && time.Since(s.lastContact) >= reconnectAfter
}

func (s *session) status() string {
	select {
	case <-s.ready:
	default:
		return "starting"
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.ctx.Err() != nil || s.listener == nil {
		return "closed"
	}
	if s.candidate.IsZero() {
		return "waiting"
	}
	if !s.approved {
		return "check:" + fingerprint(s.candidate)
	}
	if s.reconnectingLocked() {
		return "reconnecting"
	}
	st := s.server.Status()
	if st != nil {
		if p := st.Peer[s.candidate]; p != nil {
			if p.CurAddr != "" {
				return "direct"
			}
			if p.Relay != "" {
				return "relay"
			}
		}
	}
	return "approved"
}

func (s *session) invite() string {
	return s.issue(false)
}

// Never upgrade an address previously shown in the compatibility UI.
func (s *session) issue(agent bool) string {
	if s.status() != "waiting" {
		return ""
	}
	addr := string(s.server.TailcatAddr())
	s.mu.Lock()
	defer s.mu.Unlock()
	if addr == "" || s.ctx.Err() != nil || !s.candidate.IsZero() || (agent && s.legacy) || (!agent && s.agent) {
		return ""
	}
	s.agent, s.legacy = agent, !agent
	return addr
}

func (s *session) accept() net.Conn {
	select {
	case <-s.ready:
	case <-s.ctx.Done():
		return nil
	}
	for s.listener != nil && s.ctx.Err() == nil {
		c, err := s.listener.Accept()
		if err != nil {
			return nil
		}
		k, ok := s.server.PeerKey(c.RemoteAddr())
		if ok && s.allowStream(k) {
			return c
		}
		c.Close()
	}
	return nil
}

func main() {}
