package main

/*
#include <stdlib.h>
*/
import "C"
import (
	"encoding/base64"
	qrcode "github.com/skip2/go-qrcode"
	"net"
	"sync"
	"sync/atomic"
	"time"
	"unsafe"
)

// JNI only holds integer handles, never Go pointers. The Java owner closes
// every accepted socket, including pending reads when its activity pauses.
var next atomic.Int64
var links, streams sync.Map

func link(id C.longlong) *session {
	v, _ := links.Load(id)
	s, _ := v.(*session)
	return s
}

//export StartLink
func StartLink(host *C.char, saved unsafe.Pointer, size C.int) C.longlong {
	var s *session
	if saved != nil {
		if size <= 0 || size > 16384 {
			return 0
		}
		s = restoreSession(unsafe.Slice((*byte)(saved), int(size)))
		if s == nil {
			return 0
		}
	} else {
		s = newSession(region(C.GoString(host)))
	}
	id := C.longlong(next.Add(1))
	links.Store(id, s)
	return id
}

//export SaveLink
func SaveLink(id C.longlong, dst unsafe.Pointer, limit C.int) C.int {
	if s := link(id); s != nil {
		data := s.snapshot()
		defer clear(data)
		if len(data) > 0 && len(data) <= int(limit) {
			copy(unsafe.Slice((*byte)(dst), int(limit)), data)
			return C.int(len(data))
		}
	}
	return 0
}

//export StopLink
func StopLink(id C.longlong) {
	if v, ok := links.LoadAndDelete(id); ok {
		v.(*session).cancel()
	}
}

//export LinkInfo
func LinkInfo(id C.longlong, what C.int) *C.char {
	out := ""
	if s := link(id); s != nil {
		switch what {
		case 0:
			out = s.status()
		case 1:
			out = s.invite()
		case 3:
			out = s.issue(true)
		case 5:
			s.mu.Lock()
			if s.approved {
				out = "pinned"
			}
			s.mu.Unlock()
		case 4:
			s.mu.Lock()
			if s.agent {
				out = "agent"
			} else if s.approved {
				out = fingerprint(s.candidate)
			}
			s.mu.Unlock()
		case 2:
			if code := s.invite(); code != "" {
				if b, e := qrcode.Encode(code, qrcode.Medium, 512); e == nil {
					out = base64.StdEncoding.EncodeToString(b)
				}
			}
		}
	}
	return C.CString(out)
}

//export ConfirmLink
func ConfirmLink(id C.longlong, code *C.char) C.int {
	if s := link(id); s != nil && s.confirm(C.GoString(code)) {
		return 1
	}
	return 0
}

//export AcceptLink
func AcceptLink(id C.longlong) C.longlong {
	if s := link(id); s != nil {
		if c := s.accept(); c != nil {
			n := C.longlong(next.Add(1))
			streams.Store(n, c)
			return n
		}
	}
	return 0
}

//export CloseStream
func CloseStream(id C.longlong) {
	if v, ok := streams.LoadAndDelete(id); ok {
		v.(net.Conn).Close()
	}
}

//export StreamIO
func StreamIO(id C.longlong, ptr unsafe.Pointer, size, write C.int) C.int {
	v, ok := streams.Load(id)
	if !ok {
		return -1
	}
	b := unsafe.Slice((*byte)(ptr), int(size))
	c := v.(net.Conn)
	if write != 0 {
		c.SetWriteDeadline(time.Now().Add(15 * time.Second))
		n, err := c.Write(b)
		if err != nil {
			return -1
		}
		return C.int(n)
	}
	c.SetReadDeadline(time.Now().Add(5 * time.Second))
	n, err := c.Read(b)
	if n == 0 && err != nil {
		return -1
	}
	return C.int(n)
}
