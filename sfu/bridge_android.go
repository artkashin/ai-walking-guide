package main

// #include <stdlib.h>
import "C"

import (
	"net"
	"sync"
	"sync/atomic"
	"time"
	"unsafe"
)

// Never expose Go addresses to Java. Late calls are harmless after remove.
var handles sync.Map
var serial atomic.Int64

func lookup(id C.longlong) *relay {
	v, _ := handles.Load(int64(id))
	r, _ := v.(*relay)
	return r
}

//export guideOpen
func guideOpen(address *C.char) C.longlong {
	ip := net.ParseIP(C.GoString(address))
	if ip.To4() == nil || !(ip.IsPrivate() || ip.IsLoopback()) {
		return 0
	}
	r := newRelay(ip)
	if r == nil {
		return 0
	}
	id := serial.Add(1)
	handles.Store(id, r)
	return C.longlong(id)
}

//export guideClose
func guideClose(id C.longlong) {
	if value, ok := handles.LoadAndDelete(int64(id)); ok {
		value.(*relay).close()
	}
}

//export guideOffer
func guideOffer(id C.longlong, peer, sdp *C.char) *C.char {
	if r := lookup(id); r != nil {
		return C.CString(r.answer(net.ParseIP(C.GoString(peer)), C.GoString(sdp)))
	}
	return C.CString("")
}

//export guideSelect
func guideSelect(id C.longlong, epoch, mixed C.int) {
	if r := lookup(id); r != nil {
		r.selectSource(int(epoch), mixed != 0)
	}
}

//export guideFrame
func guideFrame(id C.longlong, epoch, kind C.int, ts C.longlong, body unsafe.Pointer, size C.int) C.int {
	if r := lookup(id); r != nil && size > 0 && size <= 1275 && r.push(int(epoch), int(kind), uint32(ts), C.GoBytes(body, size), time.Now()) {
		return 1
	}
	return 0
}

//export guideStats
func guideStats(id C.longlong) C.longlong {
	if r := lookup(id); r != nil {
		n, loss, jitter := r.stats()
		return C.longlong(n | loss<<8 | jitter<<20)
	}
	return 0
}
