package cn.fieldlens.mobile;

import java.net.*;

/** Only the local private Wi-Fi subnet is eligible for plain HTTP. */
final class DirectAccess {
    static boolean validPeer(String value){
        String[] octets=value.split("\\.",-1);
        if(octets.length!=4)return false;
        for(String part:octets){
            if(!part.matches("0|[1-9][0-9]{0,2}") || Integer.parseInt(part)>255)return false;
        }
        int first=Integer.parseInt(octets[0]);
        return first>0 && first<224 && first!=127 && !value.startsWith("169.254.");
    }
    static boolean eligible(boolean vpn,boolean wifi,InetAddress local){
        return !vpn && wifi && local instanceof Inet4Address && local.isSiteLocalAddress();
    }
    static boolean allows(InetAddress local,int prefix,InetAddress remote){
        if(!(remote instanceof Inet4Address) || !(local instanceof Inet4Address))return false;
        if(prefix<1 || prefix>32 || !local.isSiteLocalAddress() || !remote.isSiteLocalAddress())return false;
        byte[] a=local.getAddress(), b=remote.getAddress();
        for(int bit=0;bit<prefix;bit++){
            if(((a[bit/8]^b[bit/8]) & (128 >> (bit%8)))!=0)return false;
        }
        return true;
    }
}
