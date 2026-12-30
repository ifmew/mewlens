package cn.fieldlens.mobile;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.Base64;

/** Per-request proof of the connector's fingerprint. The phone's nonce is
 * independent of the adb delivery challenge. Never sign a long-task grant. */
final class WorkstationProof {
    private final String nonce;
    private final PublicKey key;
    private boolean consumed;

    WorkstationProof(PublicKey key){
        this.key=key;
        byte[] bytes=new byte[32];
        new SecureRandom().nextBytes(bytes);
        nonce=Base64.getEncoder().encodeToString(bytes);
    }
    String nonce(){return nonce;}

    synchronized String verify(String response) throws GeneralSecurityException {
        if(consumed)return null;
        consumed=true;
        if(response==null || !response.matches("[0-9A-F]{4}(-[0-9A-F]{4}){2} [A-Za-z0-9+/]{512}"))return null;
        String code=response.substring(0,14);
        Signature verifier=Signature.getInstance("SHA256withRSA");
        verifier.initVerify(key);
        verifier.update(("FieldLens/Tailcat/timed/v1\n"+nonce+"\n"+code).getBytes(StandardCharsets.US_ASCII));
        return verifier.verify(Base64.getDecoder().decode(response.substring(15)))?code:null;
    }
}
