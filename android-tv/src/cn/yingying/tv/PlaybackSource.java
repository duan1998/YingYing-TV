package cn.yingying.tv;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.UUID;

/** One source per play attempt. Both players share the same verified file cache. */
final class PlaybackSource implements Closeable {
    private final LocalHls hls;
    private final OriginalFile file;
    private final OriginalStream raw;
    private final String mediaName;

    PlaybackSource(LocalHls source){hls=source;raw=null;file=null;mediaName=null;}
    PlaybackSource(OriginalFile file,String ext)throws IOException{
        checkExtension(ext);
        this.hls=null;this.file=file;
        // Independent of both the original path and the legacy loopback capability.
        mediaName=UUID.randomUUID()+"/video."+ext;
        raw=new OriginalStream(file.size(),ext,file::openBuffered);
    }
    private static void checkExtension(String ext)throws IOException{
        if(ext==null||!ext.matches("mp4|mkv|m4v|mov|webm|avi|ts|mts|m2ts|mpg|mpeg|wmv|vob"))throw new IOException();
    }
    static PlaybackSource original(String access,String path)throws Exception{
        String ext=path.substring(path.lastIndexOf('.')+1).toLowerCase(Locale.US);
        checkExtension(ext);
        Baidu.FileLink link=Baidu.original(access,path);
        OriginalFile file=new OriginalFile(link.url,link.size);
        try{
            return new PlaybackSource(file,ext);
        }catch(Exception e){file.close();throw e;}
    }
    boolean original(){return file!=null;}
    String originalName(){return mediaName;}
    long originalSize(){return file.size();}
    InputStream openOriginal(long first,long last)throws IOException{return file.openBuffered(first,last);}
    int downloadedKiB(){return file==null?0:file.downloadedKiB();}
    int reusedKiB(){return file==null?0:file.reusedKiB();}
    int firstBlockMs(){return file==null?0:file.firstBlockMs();}
    String location(){return original()?raw.location():hls.location();}
    String failure(){return original()?raw.failure:hls.failure;}
    int count(){return original()?0:hls.count();}
    void backup(LocalHls.SegmentSource source){if(hls!=null)hls.backup(source);}
    public void close(){
        if(hls!=null)hls.close();
        if(file!=null)file.close();
        if(raw!=null)raw.close();
    }
}
