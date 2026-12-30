package main

/*
#include <ifaddrs.h>
#include <net/if.h>
#include <netinet/in.h>

static const void *ip_bytes(const struct sockaddr *sa) {
    if (sa == NULL) return NULL;
    switch (sa->sa_family) {
        case AF_INET:  return &((const struct sockaddr_in *)sa)->sin_addr;
        case AF_INET6: return &((const struct sockaddr_in6 *)sa)->sin6_addr;
        default: return NULL;
    }
}
*/
import "C"

import (
	"net"
	"os"

	"tailscale.com/net/netmon"
)

// Android apps cannot enumerate links with Go's RTM_GETLINK. Tailscale's
// androidbin fallback is also excluded in Android+cgo builds. Bionic's
// getifaddrs provides the app-visible IPs without adding permissions.
func init() {
	netmon.RegisterInterfaceGetter(androidInterfaces)
}

func androidInterfaces() ([]netmon.Interface, error) {
	var head *C.struct_ifaddrs
	if rc, err := C.getifaddrs(&head); rc != 0 {
		return nil, os.NewSyscallError("getifaddrs", err)
	}
	defer C.freeifaddrs(head)

	var ifs mobileInterfaces
	for a := head; a != nil; a = a.ifa_next {
		data := C.ip_bytes(a.ifa_addr)
		if data == nil || a.ifa_name == nil {
			continue
		}
		size := C.int(net.IPv4len)
		if a.ifa_addr.sa_family == C.AF_INET6 {
			size = net.IPv6len
		}
		var mask net.IPMask
		if a.ifa_netmask != nil && a.ifa_netmask.sa_family == a.ifa_addr.sa_family {
			mask = C.GoBytes(C.ip_bytes(a.ifa_netmask), size)
		}
		flags := net.Flags(0)
		if a.ifa_flags&C.IFF_UP != 0 {
			flags |= net.FlagUp
		}
		if a.ifa_flags&C.IFF_RUNNING != 0 {
			flags |= net.FlagRunning
		}
		if a.ifa_flags&C.IFF_LOOPBACK != 0 {
			flags |= net.FlagLoopback
		}
		if a.ifa_flags&C.IFF_POINTOPOINT != 0 {
			flags |= net.FlagPointToPoint
		}
		if a.ifa_flags&C.IFF_BROADCAST != 0 {
			flags |= net.FlagBroadcast
		}
		if a.ifa_flags&C.IFF_MULTICAST != 0 {
			flags |= net.FlagMulticast
		}
		ifs.add(C.GoString(a.ifa_name), int(C.if_nametoindex(a.ifa_name)), flags, C.GoBytes(data, size), mask)
	}
	return ifs, nil
}
