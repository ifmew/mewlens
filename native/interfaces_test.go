package main

import (
	"net"
	"net/netip"
	"slices"
	"testing"

	"tailscale.com/net/netmon"
)

func TestMobileEndpoints(t *testing.T) {
	// An Android snapshot has to supply the addresses too. Interface.Addrs
	// would otherwise go back to netlink on names unknown to Go.
	var ifs mobileInterfaces
	up := net.FlagUp | net.FlagRunning
	wifi := net.IP{192, 168, 7, 42}
	ifs.add("wlan-test", 9, up, wifi, net.CIDRMask(24, 32))
	ifs.add("wlan-test", 9, up, net.ParseIP("2001:db8::29"), net.CIDRMask(64, 128))
	ifs.add("wlan-test", 9, up, net.ParseIP("fe80::1"), net.CIDRMask(64, 128))
	ifs.add("offline", 7, 0, net.IP{10, 1, 1, 2}, net.CIDRMask(16, 32))
	ifs.add("lo", 1, net.FlagUp|net.FlagLoopback, net.IP{127, 0, 0, 1}, net.CIDRMask(8, 32))
	if len(ifs) != 3 || ifs[0].Index != 9 || len(ifs[0].AltAddrs) != 3 {
		t.Fatalf("interfaces not grouped correctly: %+v", ifs)
	}
	if got := ifs[0].AltAddrs[0].String(); got != "192.168.7.42/24" {
		t.Fatalf("lost host address or prefix: %s", got)
	}
	netmon.RegisterInterfaceGetter(func() ([]netmon.Interface, error) { return ifs, nil })
	defer netmon.RegisterInterfaceGetter(nil)
	ips, loop, err := netmon.LocalAddresses()
	want := []netip.Addr{netip.MustParseAddr("192.168.7.42"), netip.MustParseAddr("2001:db8::29")}
	if err != nil || !slices.Equal(ips, want) || !slices.Equal(loop, []netip.Addr{netip.MustParseAddr("127.0.0.1")}) {
		t.Fatalf("candidate discovery = %v (loopback %v), %v", ips, loop, err)
	}
	// A later lookup must reflect a changed link, without keeping a stale IP.
	ifs = nil
	ifs.add("wlan-test", 9, up, net.IP{10, 0, 0, 8}, nil)
	ips, _, err = netmon.LocalAddresses()
	if err != nil || !slices.Equal(ips, []netip.Addr{netip.MustParseAddr("10.0.0.8")}) {
		t.Fatalf("new link = %v, %v", ips, err)
	}
}
