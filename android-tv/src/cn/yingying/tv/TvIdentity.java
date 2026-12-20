package cn.yingying.tv;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.math.BigInteger;
import java.net.Socket;
import java.security.*;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.util.*;
import javax.net.ssl.*;
import javax.security.auth.x500.X500Principal;

/** Only the device-local key is used for the companion listener, never a package signing key. */
final class TvIdentity extends X509ExtendedKeyManager {
    static final String EC="yy.tv.remote.v2.ec", RSA="yy.tv.remote.v2.rsa", LEGACY="yy.tv.remote.v1";
    private final String name;
    private final PrivateKey key;
    final X509Certificate cert;
    TvIdentity(PrivateKey key,X509Certificate cert){
        this.key=key;this.cert=cert;this.name="yy.tv.remote.test";
    }
    TvIdentity(String alias)throws Exception{
        name=alias;
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");store.load(null);
        if(!store.containsAlias(name)){
            if(!EC.equals(name)&&!RSA.equals(name))throw new KeyStoreException();
            boolean ec=EC.equals(name);
            KeyPairGenerator gen=KeyPairGenerator.getInstance(ec?"EC":"RSA","AndroidKeyStore");
            // Android 9 Conscrypt signs an already computed TLS digest via NONEwithECDSA/RSA.
            KeyGenParameterSpec.Builder spec=new KeyGenParameterSpec.Builder(name,KeyProperties.PURPOSE_SIGN|KeyProperties.PURPOSE_VERIFY)
                .setDigests(KeyProperties.DIGEST_NONE,KeyProperties.DIGEST_SHA256,KeyProperties.DIGEST_SHA384,KeyProperties.DIGEST_SHA512)
                .setCertificateSubject(new X500Principal("CN=YYTV Local Companion"))
                .setCertificateSerialNumber(new BigInteger(100,new SecureRandom()).add(BigInteger.ONE))
                .setCertificateNotBefore(new Date(1577836800000L)).setCertificateNotAfter(new Date(4102444800000L));
            if(ec)spec.setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"));
            else spec.setKeySize(2048).setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1,KeyProperties.SIGNATURE_PADDING_RSA_PSS);
            gen.initialize(spec.build());
            gen.generateKeyPair();
        }
        key=(PrivateKey)store.getKey(name,null);cert=(X509Certificate)store.getCertificate(name);
        if(key==null||cert==null)throw new GeneralSecurityException();
        cert.checkValidity();
    }
    public String chooseServerAlias(String t,Principal[] issuers,Socket s){return key.getAlgorithm().equalsIgnoreCase(t)?name:null;}
    public String chooseEngineServerAlias(String t,Principal[] issuers,SSLEngine engine){return chooseServerAlias(t,issuers,null);}
    public String[] getServerAliases(String t,Principal[] issuers){return chooseServerAlias(t,issuers,null)!=null?new String[]{name}:null;}
    public String[] getClientAliases(String t,Principal[] issuers){return null;}
    public String chooseClientAlias(String[] t,Principal[] issuers,Socket s){return null;}
    public PrivateKey getPrivateKey(String alias){return name.equals(alias)?key:null;}
    public X509Certificate[] getCertificateChain(String alias){return name.equals(alias)?new X509Certificate[]{cert}:null;}
}
