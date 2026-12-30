package main

import (
	"net"

	"tailscale.com/net/netmon"
)

// getifaddrs returns one entry per address. netmon needs one interface
// per name, with AltAddrs set to avoid a second Go netlink lookup.
type mobileInterfaces []netmon.Interface

func (ifs *mobileInterfaces) add(name string, index int, flags net.Flags, ip net.IP, mask net.IPMask) {
	if len(mask) != len(ip) {
		mask = net.CIDRMask(len(ip)*8, len(ip)*8)
	}
	addr := &net.IPNet{IP: ip, Mask: mask}
	for i := range *ifs {
		nic := &(*ifs)[i]
		if nic.Name == name {
			nic.AltAddrs = append(nic.AltAddrs, addr)
			return
		}
	}
	*ifs = append(*ifs, netmon.Interface{
		Interface: &net.Interface{Name: name, Index: index, Flags: flags},
		AltAddrs:  []net.Addr{addr},
	})
}
