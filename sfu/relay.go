// Package main builds a small Android shared library. No HTTP, capture, decoder,
// encoder, signalling service or upstream credentials live in this package.
package main

import (
	"net"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/pion/ice/v4"
	"github.com/pion/rtcp"
	"github.com/pion/rtp"
	"github.com/pion/sdp/v3"
	"github.com/pion/transport/v5/stdnet"
	"github.com/pion/webrtc/v4"
)

func main() {}

type stream struct {
	track           *webrtc.TrackLocalStaticRTP
	seq             uint16
	last, timestamp uint32
	at              time.Time
	reset           bool
}
type relay struct {
	mu     sync.Mutex
	ip     net.IP
	peers  map[*listener]bool
	closed bool
	epoch  int
	mixed  bool
	audio  [2]stream
}

func newRelay(ip net.IP) *relay {
	r := &relay{ip: ip, peers: make(map[*listener]bool)}
	for i, id := range []string{"guide", "host"} {
		t, err := webrtc.NewTrackLocalStaticRTP(webrtc.RTPCodecCapability{
			MimeType: webrtc.MimeTypeOpus, ClockRate: 48000, Channels: 2,
			SDPFmtpLine: "minptime=10;useinbandfec=1",
		}, id, id)
		if err != nil {
			return nil
		}
		r.audio[i].track = t
	}
	return r
}

func (r *relay) selectSource(epoch int, mixed bool) {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.epoch, r.mixed = epoch, mixed
	for i := range r.audio {
		r.audio[i].reset = true
	}
}

// Live changes SSRC and RTP clocks on reconnection. Our two independent
// timelines survive replacement, including wrap, silence and private pauses.
func (r *relay) push(epoch, kind int, ts uint32, body []byte, now time.Time) bool {
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.closed || epoch <= 0 || epoch != r.epoch || (kind != 0 && !(kind == 1 && r.mixed)) || len(body) == 0 || len(body) > 1275 {
		return false
	}
	a := &r.audio[kind]
	gap := now.Sub(a.at)
	delta := ts - a.last
	if !a.reset && int32(delta) <= 0 {
		return false
	}
	marker := a.reset || gap > 500*time.Millisecond
	if marker {
		delta = uint32(max(960, gap.Microseconds()*48/1000))
		if a.at.IsZero() {
			delta = 960
		}
	}
	a.seq++
	a.timestamp += delta
	a.last, a.at, a.reset = ts, now, false
	packet := &rtp.Packet{Header: rtp.Header{Version: 2, Marker: marker, SequenceNumber: a.seq, Timestamp: a.timestamp}, Payload: body}
	return a.track.WriteRTP(packet) == nil
}

type listener struct {
	pc           *webrtc.PeerConnection
	mux          ice.UDPMux
	loss, jitter atomic.Uint32
}

func (r *relay) remove(p *listener) {
	r.mu.Lock()
	_, exists := r.peers[p]
	delete(r.peers, p)
	r.mu.Unlock()
	if exists {
		go func() { _ = p.pc.Close(); _ = p.mux.Close() }()
	}
}
func (r *relay) close() {
	r.mu.Lock()
	r.closed = true
	peers := r.peers
	r.peers = make(map[*listener]bool)
	r.mu.Unlock()
	for p := range peers {
		go func() { _ = p.pc.Close(); _ = p.mux.Close() }()
	}
}
func (r *relay) stats() (int, int, int) {
	r.mu.Lock()
	defer r.mu.Unlock()
	var n, loss, jitter int
	for p, online := range r.peers {
		if online {
			n++
			loss = max(loss, int(p.loss.Load())*1000/256)
			jitter = max(jitter, int(p.jitter.Load())/48)
		}
	}
	return n, loss, jitter
}
func (p *listener) feedback(sender *webrtc.RTPSender) {
	for {
		packets, _, err := sender.ReadRTCP()
		if err != nil {
			return
		}
		for _, pkt := range packets {
			if rr, ok := pkt.(*rtcp.ReceiverReport); ok {
				for _, report := range rr.Reports {
					p.loss.Store(uint32(report.FractionLost))
					p.jitter.Store(report.Jitter)
				}
			}
		}
	}
}

// No candidate supplied by a browser is dialled, including mDNS names.
// The browser initiates ICE towards the one tether IP in our answer.
func receiveOnly(raw string) string {
	if len(raw) > 16384 {
		return ""
	}
	var d sdp.SessionDescription
	if d.UnmarshalString(raw) != nil || len(d.MediaDescriptions) != 2 {
		return ""
	}
	if _, ok := d.Attribute("ice-lite"); ok {
		return ""
	}
	for _, m := range d.MediaDescriptions {
		if m.MediaName.Media != "audio" || m.MediaName.Port.Value == 0 {
			return ""
		}
		recv, opus := false, false
		for _, a := range m.Attributes {
			switch a.Key {
			case "sendrecv", "sendonly", "inactive", "sctp-port":
				return ""
			case "recvonly":
				recv = true
			case "rtpmap":
				opus = opus || strings.HasSuffix(strings.ToLower(a.Value), " opus/48000/2")
			}
		}
		if !recv || !opus {
			return ""
		}
	}
	var b strings.Builder
	for _, line := range strings.Split(raw, "\n") {
		line = strings.TrimSpace(line)
		if line != "" && !strings.HasPrefix(line, "a=candidate:") && line != "a=end-of-candidates" {
			b.WriteString(line + "\r\n")
		}
	}
	return b.String()
}

func (r *relay) answer(peer net.IP, raw string) (result string) {
	offer := receiveOnly(raw)
	if offer == "" || peer.To4() == nil {
		return ""
	}
	// Restrict both ICE and UDP to the verified downstream. Empty stdnet
	// prevents enumeration of other Android interfaces.
	sock, err := net.ListenUDP("udp4", &net.UDPAddr{IP: r.ip})
	if err != nil {
		return ""
	}
	network := &stdnet.Net{}
	mux := ice.NewUDPMuxDefault(ice.UDPMuxParams{UDPConn: sock, Net: network})
	var settings webrtc.SettingEngine
	settings.SetNet(network)
	settings.SetICEUDPMux(mux)
	settings.SetICEMulticastDNSMode(ice.MulticastDNSModeDisabled)
	settings.SetIncludeLoopbackCandidate(r.ip.IsLoopback())
	settings.SetIPFilter(r.ip.Equal)
	settings.SetRemoteIPFilter(peer.Equal)
	settings.SetNetworkTypes([]webrtc.NetworkType{webrtc.NetworkTypeUDP4})
	settings.SetICETimeouts(4*time.Second, 6*time.Second, time.Second)
	media := &webrtc.MediaEngine{}
	if media.RegisterCodec(webrtc.RTPCodecParameters{RTPCodecCapability: r.audio[0].track.Codec(), PayloadType: 111}, webrtc.RTPCodecTypeAudio) != nil {
		_ = mux.Close()
		return ""
	}
	api := webrtc.NewAPI(webrtc.WithSettingEngine(settings), webrtc.WithMediaEngine(media))
	pc, err := api.NewPeerConnection(webrtc.Configuration{})
	if err != nil {
		_ = mux.Close()
		return ""
	}
	p := &listener{pc: pc, mux: mux}
	r.mu.Lock()
	if r.closed || len(r.peers) >= 10 {
		r.mu.Unlock()
		_ = pc.Close()
		_ = mux.Close()
		return ""
	}
	r.peers[p] = false
	r.mu.Unlock()
	defer func() {
		if result == "" {
			r.remove(p)
		}
	}()
	pc.OnConnectionStateChange(func(state webrtc.PeerConnectionState) {
		switch state {
		case webrtc.PeerConnectionStateConnected:
			r.mu.Lock()
			if _, ok := r.peers[p]; ok {
				r.peers[p] = true
			}
			r.mu.Unlock()
		case webrtc.PeerConnectionStateFailed, webrtc.PeerConnectionStateClosed:
			r.remove(p)
		}
	})
	for i := range r.audio {
		sender, e := pc.AddTrack(r.audio[i].track)
		if e != nil {
			return ""
		}
		go p.feedback(sender)
	}
	if pc.SetRemoteDescription(webrtc.SessionDescription{Type: webrtc.SDPTypeOffer, SDP: offer}) != nil {
		return ""
	}
	answer, e := pc.CreateAnswer(nil)
	if e != nil {
		return ""
	}
	ready := webrtc.GatheringCompletePromise(pc)
	if pc.SetLocalDescription(answer) != nil {
		return ""
	}
	select {
	case <-ready:
	case <-time.After(2 * time.Second):
		return ""
	}
	local := pc.LocalDescription()
	if local == nil || !strings.Contains(local.SDP, "a=candidate:") || strings.Count(local.SDP, "a=sendonly") != 2 {
		return ""
	}
	time.AfterFunc(12*time.Second, func() {
		r.mu.Lock()
		active := r.peers[p]
		r.mu.Unlock()
		if !active {
			r.remove(p)
		}
	})
	return local.SDP
}
