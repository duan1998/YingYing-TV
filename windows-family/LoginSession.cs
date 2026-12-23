using System;
using System.Threading;
using System.Threading.Tasks;

// All file lookups and playlist reloads for one login pass through the same gate.
internal sealed partial class LoginSession
{
    readonly SemaphoreSlim gate=new SemaphoreSlim(1,1);
    readonly Func<RememberedLogin,bool> persist;
    RememberedLogin state;
    internal LoginSession(RememberedLogin initial,Func<RememberedLogin,bool> save)
    {
        state=initial;
        persist=save;
    }
    internal string Client {get{return state.Client;}}
    internal string Secret {get{return state.Secret;}}
    internal bool HasAccess {get{return !String.IsNullOrWhiteSpace(state.Access);}}
    internal bool HasRefresh {get{return !String.IsNullOrWhiteSpace(state.Refresh);}}
    internal bool Expired {get{return state.ExpiresUtc>0 && state.ExpiresUtc<=DateTime.UtcNow.Ticks;}}
    internal bool CanPlay {get{return (HasAccess&&!Expired)||HasRefresh;}}
    internal void Accept(RememberedLogin received)
    {
        state=received;
        persist(state);
    }
    RememberedLogin Keys()
    {
        return new RememberedLogin {Client=Client,Secret=Secret};
    }
    async Task Refresh(Probe api,CancellationToken ct)
    {
        ct.ThrowIfCancellationRequested();
        if(!HasRefresh){
            Accept(Keys());
            throw new CheckError("百度需要重新确认授权。应用信息已保留，只需扫码。");
        }
        var old=state;
        // Consume the single-use grant on disk first. A stale second process
        // cannot submit it again, even if the first response is lost.
        var keys=Keys();
        if(!persist(keys))
            throw new CheckError("本机授权记录无法安全更新。请关闭重复窗口后重开应用，暂不用扫码。");
        state=keys;
        try{
            var next=await api.Renew(old);
            ct.ThrowIfCancellationRequested();
            Accept(next);
        }catch(OperationCanceledException){
            ct.ThrowIfCancellationRequested();
            throw new CheckError("授权续期超时。请在网络恢复后扫码，无需重填应用信息。");
        }catch(Exception){
            throw new CheckError("百度未完成授权续期。请在网络正常时重新扫码，无需重填应用信息。");
        }
    }
    internal async Task<string> Read(Probe api,Func<string,Task<string>> operation,CancellationToken ct)
    {
        await gate.WaitAsync(ct);
        try{
            bool renewed=Expired||!HasAccess;
            if(renewed)await Refresh(api,ct);
            for(;;){
                ct.ThrowIfCancellationRequested();
                try{return await operation(state.Access);}
                catch(CheckError e){
                    ct.ThrowIfCancellationRequested();
                    if(e.Code!=20016 && e.Code!=20017 && e.Code!=-6 && e.Code!=31045 && e.Code!=110)throw;
                    if((e.Code!=20016 && e.Code!=110) || renewed){
                        Accept(Keys());
                        throw new CheckError("百度未接受当前授权（"+e.Code+"）。请扫码确认网盘权限，无需重填应用信息。");
                    }
                }
                await Refresh(api,ct);
                renewed=true;
            }
        }finally{gate.Release();}
    }
}
