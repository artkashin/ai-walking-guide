package main

import (
	"bytes"
	"fmt"
	"net"
	"strings"
	"testing"
	"time"

	"github.com/pion/webrtc/v4"
)

func TestGroup(t *testing.T) {
	for _, n := range []int{1, 5, 10} {
		t.Run(fmt.Sprint(n), func(t *testing.T) { group(t, n) })
	}
}
func group(t *testing.T, n int) {
	ip := net.ParseIP("127.0.0.1")
	r := newRelay(ip)
	defer r.close()
	var se webrtc.SettingEngine
	se.SetIncludeLoopbackCandidate(true)
	se.SetIPFilter(ip.Equal)
	se.SetNetworkTypes([]webrtc.NetworkType{webrtc.NetworkTypeUDP4})
	api := webrtc.NewAPI(webrtc.WithSettingEngine(se))
	type received struct {
		peer int
		id   string
		seq  uint16
		ts   uint32
		data []byte
	}
	ch := make(chan received, 100)
	start := time.Now()
	for i := range n {
		pc, err := api.NewPeerConnection(webrtc.Configuration{})
		if err != nil {
			t.Fatal(err)
		}
		defer pc.Close()
		pc.OnTrack(func(track *webrtc.TrackRemote, _ *webrtc.RTPReceiver) {
			for {
				packet, _, err := track.ReadRTP()
				if err != nil {
					return
				}
				ch <- received{i, track.ID(), packet.SequenceNumber, packet.Timestamp, packet.Payload}
			}
		})
		for range 2 {
			_, err = pc.AddTransceiverFromKind(webrtc.RTPCodecTypeAudio, webrtc.RTPTransceiverInit{Direction: webrtc.RTPTransceiverDirectionRecvonly})
			if err != nil {
				t.Fatal(err)
			}
		}
		offer, err := pc.CreateOffer(nil)
		if err != nil {
			t.Fatal(err)
		}
		if err = pc.SetLocalDescription(offer); err != nil {
			t.Fatal(err)
		}
		if receiveOnly(strings.Replace(offer.SDP, "recvonly", "sendrecv", 1)) != "" || receiveOnly(strings.Replace(offer.SDP, "m=audio", "m=video", 1)) != "" {
			t.Fatal("unsafe SDP accepted")
		}
		raw := offer.SDP + "a=candidate:0 1 udp 100 8.8.8.8 53 typ host\r\n"
		if strings.Contains(receiveOnly(raw), "8.8.8.8") {
			t.Fatal("remote candidate retained")
		}
		answer := r.answer(ip, raw)
		if answer == "" {
			t.Fatal("no answer")
		}
		if err = pc.SetRemoteDescription(webrtc.SessionDescription{Type: webrtc.SDPTypeAnswer, SDP: answer}); err != nil {
			t.Fatal(err)
		}
		if i == 9 && r.answer(ip, raw) != "" {
			t.Fatal("11th peer")
		}
	}
	for {
		count, _, _ := r.stats()
		if count == n {
			break
		}
		if time.Since(start) > 10*time.Second {
			t.Fatal("timeout", count)
		}
		time.Sleep(10 * time.Millisecond)
	}
	t.Log("negotiation", time.Since(start))
	body := []byte{0xf8, 0xff, 0xfe}
	test := func(track string, kind, epoch int, ts uint32, seq uint16) {
		t.Helper()
		if !r.push(epoch, kind, ts, body, time.Now()) {
			t.Fatal("frame rejected")
		}
		seen := map[int]bool{}
		for range n {
			select {
			case p := <-ch:
				if seen[p.peer] || p.id != track || p.seq != seq || !bytes.Equal(p.data, body) || p.ts < 960*uint32(seq) {
					t.Fatalf("invalid %+v", p)
				}
				seen[p.peer] = true
			case <-time.After(3 * time.Second):
				t.Fatal("missing", len(seen), track)
			}
		}
	}
	r.selectSource(1, false)
	test("guide", 0, 1, 345600, 1)
	if r.push(1, 1, 0, body, time.Now()) || r.push(1, 0, 345600, body, time.Now()) {
		t.Fatal("mic or duplicate")
	}
	r.selectSource(0, false)
	if r.push(1, 0, 346560, body, time.Now()) || r.push(0, 0, 0, body, time.Now()) {
		t.Fatal("private")
	}
	time.Sleep(50 * time.Millisecond)
	r.selectSource(3, true)
	test("guide", 0, 3, 100, 2)
	test("host", 1, 3, 500, 1)
	r.selectSource(4, false)
	if r.push(3, 1, 1460, body, time.Now()) || r.push(4, 1, 1460, body, time.Now()) {
		t.Fatal("stale mic")
	}
	test("guide", 0, 4, 1060, 3)
}
