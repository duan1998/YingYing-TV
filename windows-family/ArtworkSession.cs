using System;
using System.Threading;
using System.Threading.Tasks;

// Artwork is optional. A valid snapshot can fetch public metadata for a listed
// file without holding the login renewal gate over an unrelated HTTP round trip.
// An expired login still uses the one existing refresh and persistence path.
internal sealed partial class LoginSession {
    internal Task<string> ReadArtwork(Probe api,Func<string,Task<string>> operation,CancellationToken ct){
        ct.ThrowIfCancellationRequested();
        var snapshot=Volatile.Read(ref state);
        if(String.IsNullOrEmpty(snapshot.Access)||(snapshot.ExpiresUtc>0&&snapshot.ExpiresUtc<=DateTime.UtcNow.Ticks))
            return Read(api,operation,ct);
        return operation(snapshot.Access);
    }
}
