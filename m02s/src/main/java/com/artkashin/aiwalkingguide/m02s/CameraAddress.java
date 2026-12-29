package com.artkashin.aiwalkingguide.m02s;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.Objects;

/** One IPv4 camera on this Wi-Fi Direct interface. Never probe guessed hosts. */
final class CameraAddress {
    // A framework event can carry the lease before the interface has IPv4.
    // Never carry it over to a different group or a different client.
    private String network, peer, iface;
    private InetAddress announced;

    static boolean sameClient(String selected, String current, boolean suffixMatch, int clients) {
        if(selected==null || selected.isEmpty() || clients<1) return false;
        return selected.equalsIgnoreCase(current) || (clients==1 && suffixMatch);
    }
    void remember(String network,String iface,String peer,InetAddress address) {
        if(!(address instanceof Inet4Address) || !address.isSiteLocalAddress()
                || network==null || network.isEmpty() || iface==null || iface.isEmpty()
                || peer==null || peer.isEmpty()) return;
        this.network=network;
        this.peer=peer;
        this.iface=iface;
        announced=address;
    }
    InetAddress lookup(String network,String iface,String peer) {
        return Objects.equals(this.network,network) && Objects.equals(this.iface,iface) &&
                this.peer!=null && this.peer.equalsIgnoreCase(peer) ? announced : null;
    }
    static InetAddress choose(InetAddress local,int prefix,InetAddress... candidates) {
        for(InetAddress ip:candidates) if(usable(local,prefix,ip)) return ip;
        return null;
    }

    static boolean usable(InetAddress local, int prefix, InetAddress remote) {
        if(!(local instanceof Inet4Address) || !(remote instanceof Inet4Address)
                || local.equals(remote) || !local.isSiteLocalAddress()
                || !remote.isSiteLocalAddress() || prefix<1 || prefix>30) return false;
        int ip=number(remote), mask=-1 << (32-prefix);
        return (ip & mask)==(number(local) & mask) && (ip & ~mask)!=0 && (ip & ~mask)!=~mask;
    }
    private static int number(InetAddress address) {
        int n=0;
        for(byte b:address.getAddress()) n=(n<<8) | (b&255);
        return n;
    }
}
