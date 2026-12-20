using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Text.RegularExpressions;
using System.Web.Script.Serialization;

public static class MediaChecks
{
    public static bool HasEpisode(string json, string fullPath)
    {
        if (String.IsNullOrWhiteSpace(json) || String.IsNullOrEmpty(fullPath) ||
            !fullPath.StartsWith("/", StringComparison.Ordinal) || fullPath.EndsWith("/", StringComparison.Ordinal))
            return false;
        Dictionary<string, object> root;
        try
        {
            root = new JavaScriptSerializer().DeserializeObject(json) as Dictionary<string, object>;
        }
        catch (ArgumentException) { return false; }
        catch (InvalidOperationException) { return false; }
        catch (FormatException) { return false; }
        catch (OverflowException) { return false; }
        if (root == null) return false;
        object value;
        if (root.TryGetValue("errno", out value) && Convert.ToString(value, CultureInfo.InvariantCulture) != "0")
            return false;
        int matches = 0;
        foreach (string key in new[] { "info", "list" })
        {
            if (!root.TryGetValue(key, out value)) continue;
            object[] entries = value as object[];
            if (entries == null) continue;
            foreach (object entry in entries)
            {
                var item = entry as Dictionary<string, object>;
                if (item == null || !item.TryGetValue("path", out value) ||
                    !String.Equals(value as string, fullPath, StringComparison.Ordinal)) continue;
                if (item.TryGetValue("isdir", out value) && !Object.Equals(value, false) &&
                    Convert.ToString(value, CultureInfo.InvariantCulture) != "0") continue;
                if (++matches > 1) return false;
            }
        }
        return matches == 1;
    }

    // Keep quoted CODECS or other free text out of the resolution field.
    private static readonly Regex AttributePair = new Regex(
        "\\G([A-Z0-9-]+)=(\"[^\"]*\"|[^,\"]+)(?:,|$)", RegexOptions.CultureInvariant);

    private static bool ReadVariant(string attributes, out string resolution)
    {
        resolution = null;
        bool bandwidth = false;
        if (attributes.EndsWith(",", StringComparison.Ordinal)) return false;
        int offset = 0;
        while (offset < attributes.Length)
        {
            Match pair = AttributePair.Match(attributes, offset);
            if (!pair.Success) return false;
            offset += pair.Length;
            string name = pair.Groups[1].Value, val = pair.Groups[2].Value;
            if (name == "BANDWIDTH")
            {
                ulong rate;
                if (bandwidth || !UInt64.TryParse(val, NumberStyles.None, CultureInfo.InvariantCulture, out rate) ||
                    rate == 0) return false;
                bandwidth = true;
            }
            if (name == "RESOLUTION")
            {
                if (resolution != null || !Regex.IsMatch(val, "^[1-9][0-9]{0,5}x[1-9][0-9]{0,5}$")) return false;
                resolution = val.Replace('x', '×');
            }
        }
        return bandwidth;
    }

    private static bool IsMediaUri(string line)
    {
        if (line.Length == 0 || line[0] == '?' || line == "/" || Regex.IsMatch(line, "[\\s\\p{Cc}<>\"\\\\{}]"))
            return false;
        Uri uri;
        if (line.StartsWith("/", StringComparison.Ordinal) && !line.StartsWith("//", StringComparison.Ordinal))
            return Uri.TryCreate(line, UriKind.Relative, out uri);
        if (line.StartsWith("//", StringComparison.Ordinal)) line = "https:" + line;
        if (!Uri.TryCreate(line, UriKind.RelativeOrAbsolute, out uri)) return false;
        return !uri.IsAbsoluteUri || ((uri.Scheme == Uri.UriSchemeHttp || uri.Scheme == Uri.UriSchemeHttps) &&
                                       uri.Host.Length != 0);
    }

    public static string Playlist(string text)
    {
        if (String.IsNullOrWhiteSpace(text)) return null;
        var resolutions = new List<string>();
        bool pending = false, master = false;
        int count = 0;
        using (var reader = new StringReader(text.TrimStart('\uFEFF')))
        {
            if (reader.ReadLine() != "#EXTM3U") return null;
            string line;
            while ((line = reader.ReadLine()) != null)
            {
                line = line.Trim();
                if (line.Length == 0) continue;
                if (line.StartsWith("#EXT-X-STREAM-INF:", StringComparison.Ordinal))
                {
                    if (pending || (count > 0 && !master)) return null;
                    string size;
                    if (!ReadVariant(line.Substring("#EXT-X-STREAM-INF:".Length), out size)) return null;
                    if (size != null && !resolutions.Contains(size)) resolutions.Add(size);
                    master = pending = true;
                }
                else if (line.StartsWith("#EXTINF:", StringComparison.Ordinal))
                {
                    if (pending || master || !Regex.IsMatch(line, "^#EXTINF:[0-9]+(?:\\.[0-9]+)?,")) return null;
                    pending = true;
                }
                else if (line[0] == '#')
                {
                    if (line == "#EXTM3U" || (pending && line == "#EXT-X-ENDLIST")) return null;
                }
                else
                {
                    if (!pending || !IsMediaUri(line)) return null;
                    pending = false;
                    count++;
                }
            }
        }
        if (pending || count == 0) return null;
        if (!master) return "媒体清单含 " + count + " 个分片，未声明分辨率";
        return resolutions.Count == 0 ? "主清单未声明分辨率" : "主清单声明分辨率 " + String.Join("、", resolutions);
    }

    public static void Test()
    {
        const string path = "/莹莹卫视/测试 (2025)/第一集.mp4";
        const string file = "{\"path\":\"" + path + "\",\"isdir\":0}";
        const string ok = "{\"errno\":0,\"info\":[" + file + "]}";
        if (!HasEpisode(ok, path) || !HasEpisode("{\"list\":[" + file + "]}", path) ||
            HasEpisode(ok, path.Replace("第一", "第二")) || HasEpisode(ok, path.Replace("mp4", "MP4")) ||
            HasEpisode(ok.Replace("dir\":0", "dir\":1"), path) || HasEpisode(ok.Replace("errno\":0", "errno\":-6"), path) ||
            HasEpisode("{\"list\":[" + file + "," + file + "]}", path) || HasEpisode("invalid", path))
            throw new Exception("单集路径校验失败");
        const string master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=4000000,CODECS=\"avc1,mp4a\",RESOLUTION=1920x1080\nmain.m3u8";
        const string media = "#EXTM3U\r\n#EXTINF:4.25,\r\nseg01.ts\r\n#EXTINF:4,\r\nseg02.ts\r\n#EXT-X-ENDLIST";
        if (Playlist(master) != "主清单声明分辨率 1920×1080" || Playlist(media) != "媒体清单含 2 个分片，未声明分辨率" ||
            Playlist("#EXTM3U\n#EXTINF:4,\n") != null || Playlist("#EXTM3U\nmain.m3u8") != null ||
            Playlist("#EXTM3U\n#EXTINF:4,\n<html>") != null || Playlist("{\"errno\":133}") != null ||
            Playlist(master + "\n#EXTINF:4,\nsegment.ts") != null)
            throw new Exception("播放清单校验失败");
    }
}
