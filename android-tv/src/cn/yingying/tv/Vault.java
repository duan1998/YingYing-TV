package cn.yingying.tv;

import android.annotation.TargetApi;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.io.IOException;
import java.security.KeyStore;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** One encrypted record, scoped to this app's private user profile. No plaintext fallback. */
final class Vault {
    private static final String ALIAS="cn.yingying.tv.device.v1";
    private static final String RECORD="grant.v1";
    private final SharedPreferences prefs;
    volatile AuthSession session;
    volatile boolean supported=Build.VERSION.SDK_INT>=23;
    volatile boolean remembered;
    volatile boolean locked;

    Vault(Context context){
        prefs=context.getApplicationContext().getSharedPreferences("player_private",Context.MODE_PRIVATE);
    }
    synchronized void restore(){
        if(!prefs.contains(RECORD))return;
        locked=true;
        if(!supported)return;
        try{
            String record=prefs.getString(RECORD,null);
            if(record==null||record.length()>96000)throw new IOException();
            session=Secure.open(record);
            remembered=true;
            locked=false;
        }catch(Exception notReadable){
            // A transient Keystore failure must not overwrite an existing record.
            supported=false;
        }
    }
    synchronized boolean clear(){
        session=null;
        remembered=false;
        boolean erased=false;
        try{erased=prefs.edit().remove(RECORD).commit();}catch(Exception ignored){}
        if(Build.VERSION.SDK_INT>=23){
            try{Secure.erase();erased=true;}catch(Exception ignored){}
        }
        locked=!erased;
        supported=erased&&Build.VERSION.SDK_INT>=23;
        return erased;
    }
    synchronized void set(AuthSession next,boolean persist)throws IOException{
        if(locked)throw new IOException();
        if(persist&&supported){
            try{
                String record=Secure.seal(next);
                if(!prefs.edit().putString(RECORD,record).commit())throw new IOException();
                session=next;remembered=true;return;
            }catch(Exception unavailable){
                // Don't permit an old refresh token to be replayed after a partial write.
                if(!clear())throw new IOException();
                supported=false;
            }
        }else if(remembered && !clear())throw new IOException();
        remembered=false;session=next;
    }

    /** Keep references to API 23 Keystore classes out of pre-M code paths. */
    @TargetApi(23)
    private static final class Secure{
        private static KeyStore store()throws Exception{
            KeyStore s=KeyStore.getInstance("AndroidKeyStore");s.load(null);return s;
        }
        private static SecretKey key(boolean create)throws Exception{
            KeyStore s=store();
            if(s.containsAlias(ALIAS))return (SecretKey)s.getKey(ALIAS,null);
            if(!create)throw new IOException();
            KeyGenerator generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setRandomizedEncryptionRequired(true).build());
            return generator.generateKey();
        }
        static void erase()throws Exception{
            KeyStore s=store();if(s.containsAlias(ALIAS))s.deleteEntry(ALIAS);
        }
        static String seal(AuthSession value)throws Exception{
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE,key(true));
            cipher.updateAAD(ALIAS.getBytes("UTF-8"));
            byte[] iv=cipher.getIV();
            if(iv==null||iv.length!=12)throw new IOException();
            byte[] raw=value.encode();
            try{
                byte[] encrypted=cipher.doFinal(raw);
                return Base64.encodeToString(iv,Base64.NO_WRAP)+"."+Base64.encodeToString(encrypted,Base64.NO_WRAP);
            }finally{Arrays.fill(raw,(byte)0);}
        }
        static AuthSession open(String record)throws Exception{
            String[] fields=record.split("\\.",-1);if(fields.length!=2)throw new IOException();
            byte[] iv=Base64.decode(fields[0],Base64.NO_WRAP);
            byte[] data=Base64.decode(fields[1],Base64.NO_WRAP);
            if(iv.length!=12||data.length<16)throw new IOException();
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,key(false),new GCMParameterSpec(128,iv));
            cipher.updateAAD(ALIAS.getBytes("UTF-8"));
            byte[] raw=cipher.doFinal(data);
            try{return AuthSession.decode(raw);}finally{Arrays.fill(raw,(byte)0);}
        }
    }
}
