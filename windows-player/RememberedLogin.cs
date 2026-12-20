using System;
using System.IO;
using System.Security.Cryptography;
using System.Text;
using System.Threading;

internal sealed class RememberedLogin
{
    public string Client, Secret, Access, Refresh;
    public long ExpiresUtc; // UTC DateTime.Ticks; zero when unknown.
}

// One LoginStore per session. A successful Load/Save/Forget establishes the
// snapshot required for the next Save. Do not retry a conflict with stale data.
internal sealed class LoginStore
{
    const int MaxBytes = 1024 * 1024;
    static readonly Encoding Utf8 = new UTF8Encoding(false,true);
    static readonly byte[] Context = Utf8.GetBytes("YYTV-Check/login/v1");
    readonly string path;
    readonly object sync = new object();
    Guid? observedEpoch;
    byte[] observedCipher;
    bool unreadable;

    internal static string DefaultPath
    {
        get {
            string root = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
            if (String.IsNullOrEmpty(root)) throw new IOException("无法定位当前用户的本地应用目录。");
            return Path.Combine(root,"YingYingTV-Community","Login","login.bin");
        }
    }
    internal LoginStore() : this(DefaultPath) {}
    private LoginStore(string file) { path = file; }

    // FileShare.None also serializes processes in different Windows sessions.
    FileStream Acquire()
    {
        Directory.CreateDirectory(Path.GetDirectoryName(path));
        for (int i=0; ; i++) {
            try {
                return new FileStream(Path.ChangeExtension(path,"lock"),FileMode.OpenOrCreate,
                                      FileAccess.ReadWrite,FileShare.None);
            } catch (IOException e) {
                int code = e.HResult & 0xffff;
                if ((code!=32 && code!=33) || i>=40) throw;
                Thread.Sleep(25);
            }
        }
    }

    // A fresh epoch on Forget invalidates even a stale "no login" snapshot.
    // The lock file holds only this random identifier, never account data.
    static Guid NewEpoch(FileStream guard)
    {
        Guid epoch=Guid.NewGuid();
        byte[] bytes=epoch.ToByteArray();
        guard.Position=0;
        guard.Write(bytes,0,bytes.Length);
        guard.SetLength(bytes.Length);
        guard.Flush(true);
        return epoch;
    }
    static Guid Epoch(FileStream guard)
    {
        if (guard.Length!=16) return NewEpoch(guard);
        byte[] bytes=new byte[16];
        if (guard.Read(bytes,0,16)!=16) throw new EndOfStreamException();
        return new Guid(bytes);
    }
    byte[] ReadCipher()
    {
        try {
            using (FileStream f = new FileStream(path,FileMode.Open,FileAccess.Read,FileShare.Read)) {
                if (f.Length<=0 || f.Length>MaxBytes) throw new InvalidDataException("保存的登录信息大小异常。");
                byte[] bytes=new byte[(int)f.Length];
                for (int n=0; n<bytes.Length;) {
                    int count=f.Read(bytes,n,bytes.Length-n);
                    if (count==0) throw new EndOfStreamException();
                    n+=count;
                }
                return bytes;
            }
        } catch (FileNotFoundException) { return null; }
    }

    static void Validate(RememberedLogin s)
    {
        if (s==null || String.IsNullOrWhiteSpace(s.Client) || String.IsNullOrWhiteSpace(s.Secret) ||
            s.ExpiresUtc<0 || s.ExpiresUtc>DateTime.MaxValue.Ticks)
            throw new InvalidDataException("登录信息不完整。");
    }
    static byte[] Seal(RememberedLogin s)
    {
        Validate(s);
        using (var data=new MemoryStream()) {
            try {
                using (var writer=new BinaryWriter(data,Utf8,true)) {
                    writer.Write(1);
                    writer.Write(s.Client);
                    writer.Write(s.Secret);
                    writer.Write(s.Access ?? "");
                    writer.Write(s.Refresh ?? "");
                    writer.Write(s.ExpiresUtc);
                }
                if (data.Length>MaxBytes) throw new InvalidDataException("登录信息过长。");
                byte[] plain=data.ToArray();
                try {
                    byte[] cipher=ProtectedData.Protect(plain,Context,DataProtectionScope.CurrentUser);
                    if (cipher.Length>MaxBytes) throw new InvalidDataException("加密登录信息过长。");
                    return cipher;
                } finally { Array.Clear(plain,0,plain.Length); }
            } finally { Array.Clear(data.GetBuffer(),0,data.Capacity); }
        }
    }
    static RememberedLogin Unseal(byte[] cipher)
    {
        byte[] plain=ProtectedData.Unprotect(cipher,Context,DataProtectionScope.CurrentUser);
        try {
            using (var data=new MemoryStream(plain,false))
            using (var reader=new BinaryReader(data,Utf8)) {
                if (reader.ReadInt32()!=1) throw new InvalidDataException("登录信息版本不受支持。");
                var result=new RememberedLogin {
                    Client=reader.ReadString(), Secret=reader.ReadString(),
                    Access=reader.ReadString(), Refresh=reader.ReadString(),
                    ExpiresUtc=reader.ReadInt64()
                };
                if (data.Position!=data.Length) throw new InvalidDataException("登录信息格式异常。");
                Validate(result);
                return result;
            }
        } finally { Array.Clear(plain,0,plain.Length); }
    }

    internal RememberedLogin Load()
    {
        lock(sync)
        using (var guard=Acquire()) {
            unreadable=true;
            Guid epoch=Epoch(guard);
            var current=ReadCipher();
            RememberedLogin result=current==null ? null : Unseal(current);
            observedEpoch=epoch;
            observedCipher=current;
            unreadable=false;
            return result;
        }
    }
    bool SameSnapshot(Guid epoch,byte[] current)
    {
        if (unreadable || (observedEpoch.HasValue && observedEpoch.Value!=epoch)) return false;
        if (observedCipher==null || current==null) return observedCipher==current;
        if (observedCipher.Length!=current.Length) return false;
        for (int i=0; i<current.Length; i++) if (current[i]!=observedCipher[i]) return false;
        return true;
    }
    internal void Save(RememberedLogin state)
    {
        byte[] cipher=Seal(state);
        lock(sync)
        using (var guard=Acquire()) {
            Guid epoch=Epoch(guard);
            byte[] current=ReadCipher();
            if (!SameSnapshot(epoch,current))
                throw new InvalidOperationException("登录记录已更改或无法读取，已停止写入。请重新读取本机登录状态。");
            string tmp=path+"."+Guid.NewGuid().ToString("N")+".tmp";
            bool created=false;
            try {
                using (var f=new FileStream(tmp,FileMode.CreateNew,FileAccess.Write,FileShare.None)) {
                    created=true;
                    f.Write(cipher,0,cipher.Length);
                    f.Flush(true);
                }
                if (current==null) File.Move(tmp,path);
                else File.Replace(tmp,path,null);
                created=false;
                observedEpoch=epoch;
                observedCipher=cipher;
            } finally { if (created) File.Delete(tmp); }
        }
    }
    internal void Forget()
    {
        lock(sync)
        using (var guard=Acquire()) {
            // Forget is an explicit user action. It can remove unreadable data.
            Guid epoch=NewEpoch(guard);
            File.Delete(path);
            observedCipher=null;
            observedEpoch=epoch;
            unreadable=false;
        }
    }

    static void ExpectConflict(LoginStore store, RememberedLogin stale)
    {
        try { store.Save(stale); }
        catch (InvalidOperationException) { return; }
        throw new Exception("旧实例覆盖了更新后的登录记录。");
    }
    internal static void Test()
    {
        string dir=Path.Combine(Path.GetTempPath(),"YYTV-login-test-"+Guid.NewGuid().ToString("N"));
        string file=Path.Combine(dir,"login.bin");
        var a=new LoginStore(file);
        var b=new LoginStore(file);
        var c=new LoginStore(file);
        var fake=new RememberedLogin {
            Client="test-client-数据", Secret=Guid.NewGuid().ToString("N"),
            Access=Guid.NewGuid().ToString("N"), Refresh=Guid.NewGuid().ToString("N"),
            ExpiresUtc=DateTime.UtcNow.AddHours(1).Ticks
        };
        Directory.CreateDirectory(dir);
        try {
            if (a.Load()!=null || c.Load()!=null) throw new Exception("隔离目录未初始化为空。");
            a.Save(fake);
            var read=b.Load();
            if (read.Client!=fake.Client || read.Secret!=fake.Secret || read.Access!=fake.Access ||
                read.Refresh!=fake.Refresh || read.ExpiresUtc!=fake.ExpiresUtc)
                throw new Exception("登录保存和读取不一致。");
            string stored=Encoding.ASCII.GetString(File.ReadAllBytes(file));
            if (stored.Contains(fake.Secret) || stored.Contains(fake.Access) || stored.Contains(fake.Refresh))
                throw new Exception("检测到明文登录数据。");
            b.Save(new RememberedLogin { Client=fake.Client, Secret=fake.Secret, Refresh="" });
            ExpectConflict(a,fake);
            read=a.Load();
            if (!String.IsNullOrEmpty(read.Access) || !String.IsNullOrEmpty(read.Refresh) || read.ExpiresUtc!=0)
                throw new Exception("未清除旧的令牌。");
            a.Save(fake);
            b.Forget();
            ExpectConflict(a,fake);
            ExpectConflict(c,fake);
            if (b.Load()!=null || File.Exists(file)) throw new Exception("清除登录失败。");
            b.Save(fake);
            File.WriteAllBytes(file,new byte[]{1,2,3});
            bool refused=false;
            try { b.Load(); }
            catch (CryptographicException) { refused=true; }
            catch (InvalidDataException) { refused=true; }
            if (!refused) throw new Exception("已损坏的登录记录未被拒绝。");
            ExpectConflict(b,fake);
            b.Forget();
            if (a.Load()!=null) throw new Exception("无法清除损坏的记录。");
        } finally {
            File.Delete(file);
            File.Delete(Path.ChangeExtension(file,"lock"));
            Directory.Delete(dir,false);
        }
    }
}
