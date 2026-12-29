package com.artkashin.aiwalkingguide.m02s;

import java.net.Inet4Address;
import java.net.InetAddress;

/** One IPv4 camera on this Wi-Fi Direct interface. Never probe guessed hosts. */
final class CameraAddress {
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
