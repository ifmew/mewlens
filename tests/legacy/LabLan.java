package cn.fieldlens.mobile;

import android.content.res.AssetManager;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.net.*;
import java.nio.ByteBuffer;
import java.security.*;
import java.security.spec.ECGenParameterSpec;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import javax.net.ssl.*;

/** A single incoming peer on the phone's own Wi-Fi network. No discovery or outbound calls. */
final class LabLan implements Closeable {
    private static final int PORT=47261;
    private static final String ALIAS="fieldlens-lab-v3";
    private final ConnectivityManager manager;
    private final AssetManager assets;
    private Network wifi;
    private LinkAddress local;
    private volatile SSLServerSocket listener;
    private volatile SSLSocket peer;
    private volatile boolean stopped;
    private X509Certificate desktop;

    LabLan(ConnectivityManager manager,AssetManager assets){this.manager=manager;this.assets=assets;}

    @SuppressWarnings("deprecation")
    private void chooseWifi() throws IOException {
        // Wi-Fi need not be the default Internet route, e.g. when mobile data is preferred.
        for(Network n:manager.getAllNetworks()){
            NetworkCapabilities cap=manager.getNetworkCapabilities(n);
            LinkProperties info=manager.getLinkProperties(n);
            if(info==null || cap==null || !cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || !cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))continue;
            for(LinkAddress a:info.getLinkAddresses()){
                if(a.getAddress() instanceof Inet4Address && a.getAddress().isSiteLocalAddress()
                        && a.getPrefixLength()>=8 && a.getPrefixLength()<=30){
                    wifi=n;local=a;return;
                }
            }
        }
        throw new IOException("WIFI");
    }
    boolean online(){
        LinkProperties info=manager.getLinkProperties(wifi);
        return !stopped && info!=null && info.getLinkAddresses().contains(local);
    }
    private SSLContext identity() throws GeneralSecurityException,IOException {
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        // Reuse the app-only identity across launches and upgrades.
        if(!store.containsAlias(ALIAS)){
            KeyPairGenerator generator=KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC,"AndroidKeyStore");
            generator.initialize(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_NONE,KeyProperties.DIGEST_SHA256,
                    KeyProperties.DIGEST_SHA384,KeyProperties.DIGEST_SHA512)
                .build());
            generator.generateKeyPair();
        }
        try(InputStream in=assets.open("desktop.cer")){
            desktop=(X509Certificate)CertificateFactory.getInstance("X.509").generateCertificate(in);
        }
        desktop.checkValidity();
        KeyStore trusted=KeyStore.getInstance(KeyStore.getDefaultType());
        trusted.load(null,null);
        trusted.setCertificateEntry("desktop",desktop);
        TrustManagerFactory tm=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tm.init(trusted);
        KeyManagerFactory km=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        km.init(store,null);
        SSLContext context=SSLContext.getInstance("TLS");
        context.init(km.getKeyManagers(),tm.getTrustManagers(),null);
        return context;
    }

    SSLSocket connect(LabProtocol.Device ui) throws IOException {
        chooseWifi();
        SSLContext context;
        try{context=identity();}catch(GeneralSecurityException|IOException e){throw new IOException("TLS",e);}
        if(stopped)throw new IOException("LINK");
        try(SSLServerSocket server=(SSLServerSocket)context.getServerSocketFactory().createServerSocket()){
            listener=server;
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(local.getAddress(),PORT),1);
            server.setEnabledProtocols(new String[]{"TLSv1.3","TLSv1.2"});
            server.setNeedClientAuth(true);
            server.setSoTimeout(650);
            ui.status("等待台式机接入，3 分钟内有效\n手机地址   "+local.getAddress().getHostAddress());
            while(!stopped){
                if(!online())throw new IOException("WIFI");
                try{peer=(SSLSocket)server.accept();break;}
                catch(SocketTimeoutException wait){ /* Recheck Wi-Fi and cancellation. */ }
            }
        }finally{listener=null;}
        if(stopped || peer==null)throw new IOException("LINK");
        InetAddress remote=peer.getInetAddress();
        // The public IpPrefix constructor requires API 33. This app also supports 29–32.
        int mask=-1 << (32-local.getPrefixLength());
        int home=ByteBuffer.wrap(local.getAddress().getAddress()).getInt() & mask;
        if(!(remote instanceof Inet4Address) || !remote.isSiteLocalAddress()
                || (ByteBuffer.wrap(remote.getAddress()).getInt() & mask)!=home)throw new IOException("PEER");
        peer.setSoTimeout(9000);
        peer.setTcpNoDelay(true);
        try{
            peer.startHandshake();
            if(!desktop.equals(peer.getSession().getPeerCertificates()[0]))throw new SSLPeerUnverifiedException("Desktop");
        }catch(SSLException e){
            android.util.Log.w("FieldLens","Desktop certificate or handshake rejected");
            throw new IOException("TLS",e);
        }
        peer.setSoTimeout(120000);
        return peer;
    }

    @Override public void close(){
        stopped=true;
        SSLServerSocket server=listener;
        SSLSocket socket=peer;
        if(server!=null)try{server.close();}catch(IOException ignored){}
        if(socket!=null)try{socket.close();}catch(IOException ignored){}
    }
}
