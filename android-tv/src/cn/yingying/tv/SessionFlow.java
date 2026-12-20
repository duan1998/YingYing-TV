package cn.yingying.tv;

import java.io.IOException;
import java.net.UnknownHostException;

/** Run on the application's single authorization worker. Reserve a single-use
 * refresh before transmission. Keep usable access through a failed early renewal. */
final class SessionFlow {
    static final class Expired extends Exception {}
    static final class ScanRequired extends Exception {}
    /** The transport failed before handing the request body to the connection. */
    static final class NotSent extends IOException {}
    interface Service<T>{
        AuthSession renew(AuthSession session)throws Exception;
        void save(AuthSession session)throws Exception;
        T play(AuthSession session)throws Exception;
    }
    private static <T> AuthSession rotate(AuthSession old,Service<T> api,boolean accessUsable)throws Exception{
        if(Thread.currentThread().isInterrupted())throw new InterruptedException();
        AuthSession reserved=accessUsable?old.accessOnly():old.keysOnly();
        api.save(reserved);
        if(!old.canRenew())throw new ScanRequired();
        AuthSession fresh;
        try{
            fresh=api.renew(old);
        }catch(NotSent|UnknownHostException e){
            // No bytes sent, so a later user retry can still use this grant.
            api.save(old);
            if(Thread.currentThread().isInterrupted())throw new InterruptedException();
            throw e;
        }catch(InterruptedException e){
            throw e;
        }catch(ScanRequired e){
            if(accessUsable)api.save(old.keysOnly());
            throw e;
        }catch(Exception uncertain){
            // An ambiguous response must never re-enable the spent token.
            if(accessUsable)return reserved;
            throw new ScanRequired();
        }
        if(fresh==null||!fresh.signedIn()||!old.key.equals(fresh.key)||!old.secret.equals(fresh.secret)){
            if(accessUsable)api.save(old.keysOnly());
            throw new ScanRequired();
        }
        if(old.refresh.equals(fresh.refresh))fresh=fresh.accessOnly();
        api.save(fresh);
        return fresh;
    }
    static <T> T run(AuthSession s,long nowMs,Service<T> api)throws Exception{
        if(s==null||!s.signedIn())throw new ScanRequired();
        boolean rotated=false;
        if(s.due(nowMs)&&(s.canRenew()||nowMs>=s.expiresAt)){
            s=rotate(s,api,nowMs<s.expiresAt);rotated=true;
        }
        while(true){
            if(Thread.currentThread().isInterrupted())throw new InterruptedException();
            try{return api.play(s);}
            catch(ScanRequired e){api.save(s.keysOnly());throw e;}
            catch(Expired e){
                if(rotated){api.save(s.keysOnly());throw new ScanRequired();}
                s=rotate(s,api,false);rotated=true;
            }
        }
    }
}
