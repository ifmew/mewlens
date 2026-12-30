package cn.fieldlens.mobile;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.Base64;

public final class WorkstationProofTest {
    private static final String CODE="1234-ADEF-0042";
    private static String signed(PrivateKey key,String nonce) throws Exception {
        Signature signature=Signature.getInstance("SHA256withRSA");
        signature.initSign(key);
        signature.update(("FieldLens/Tailcat/timed/v1\n"+nonce+"\n"+CODE).getBytes(StandardCharsets.US_ASCII));
        return CODE+" "+Base64.getEncoder().encodeToString(signature.sign());
    }
    public static void main(String[] args) throws Exception {
        KeyPairGenerator g=KeyPairGenerator.getInstance("RSA");
        g.initialize(3072);
        KeyPair host=g.generateKeyPair();
        WorkstationProof valid=new WorkstationProof(host.getPublic());
        String answer=signed(host.getPrivate(),valid.nonce());
        assert CODE.equals(valid.verify(answer));
        assert valid.verify(answer)==null;
        assert new WorkstationProof(host.getPublic()).verify(answer)==null;
        WorkstationProof changed=new WorkstationProof(host.getPublic());
        String ok=signed(host.getPrivate(),changed.nonce());
        assert changed.verify(ok.replace(CODE,"1234-ADEF-0043"))==null;
        assert changed.verify(ok)==null;
        WorkstationProof other=new WorkstationProof(host.getPublic());
        assert other.verify(signed(g.generateKeyPair().getPrivate(),other.nonce()))==null;
        for(String s:new String[]{"",null,CODE,answer+"\n","long "+answer})
            assert new WorkstationProof(host.getPublic()).verify(s)==null;
        System.out.println("Timed workstation grant: fresh proof only. Wrong key, replay, changed code and malformed response rejected.");
    }
}
