import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.Base64;

/** Local developer build only. A dedicated key, never the APK signing key.
 * The Python launcher sends the phone's nonce and its own connector code via stdin. */
public final class DeveloperHost {
    public static void main(String[] args) throws Exception {
        if(args.length!=1)throw new IllegalArgumentException();
        Path dir=Paths.get(args[0]);
        char[] password=Files.readAllLines(dir.resolve("workstation.pass"),StandardCharsets.US_ASCII).get(0).toCharArray();
        KeyStore keys=KeyStore.getInstance("PKCS12");
        try(InputStream in=Files.newInputStream(dir.resolve("workstation.p12"))){keys.load(in,password);}
        BufferedReader input=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.US_ASCII));
        String nonce=input.readLine(),code=input.readLine();
        if(nonce==null || !nonce.matches("[A-Za-z0-9+/]{43}=") || code==null ||
           !code.matches("[0-9A-F]{4}(-[0-9A-F]{4}){2}"))throw new IllegalArgumentException();
        Signature signer=Signature.getInstance("SHA256withRSA");
        signer.initSign((PrivateKey)keys.getKey("workstation",password));
        signer.update(("FieldLens/Tailcat/timed/v1\n"+nonce+"\n"+code).getBytes(StandardCharsets.US_ASCII));
        System.out.print(Base64.getEncoder().encodeToString(signer.sign()));
    }
}
