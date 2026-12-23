package cn.yingying.tv;

import java.io.DataInputStream;
import java.io.IOException;
import org.json.JSONArray;
import org.json.JSONObject;

/** Fetch only small metadata from the same authorized folder as the chosen video.
 * No separate credentials, fallback host, persisted cache, or video download. */
final class MarkerSource {
    private static void alive()throws InterruptedException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedException();
    }
    private static JSONObject[] locate(String access,String dir,String[] paths)throws Exception{
        JSONObject[] found=new JSONObject[paths.length];
        for(int page=1;page<=10;page++){
            alive();
            JSONObject response=Baidu.directoryPage(access,dir,page);
            JSONArray rows=response.getJSONArray("list");
            for(int i=0;i<rows.length();i++){
                JSONObject row=rows.optJSONObject(i);
                if(row==null)continue;
                for(int j=0;j<paths.length;j++)if(paths[j].equals(row.optString("path"))){
                    if(found[j]!=null||row.optInt("islink",0)!=0||row.optInt("is_symlink",0)!=0)throw new IOException();
                    found[j]=row;
                }
            }
            int more=response.optInt("has_more",response.optBoolean("has_more",false)?1:-1);
            if(Boolean.FALSE.equals(response.opt("has_more")))more=0;
            if(more==0||(more<0&&rows.length()<Library.LIMIT))return found;
            if(rows.length()==0)throw new IOException();
        }
        throw new IOException();
    }
    static EpisodeMarkers read(String access,String path)throws Exception{
        if(!Library.valid(path))return null;
        String dir=path.substring(0,path.lastIndexOf('/'));
        if(!Library.valid(dir))return null;
        String folder=dir+"/"+EpisodeMarkers.FOLDER;
        JSONObject[] root=locate(access,dir,new String[]{path,folder});
        if(root[0]==null||root[1]==null||root[0].getInt("isdir")!=0||root[1].getInt("isdir")!=1)return null;
        String key=EpisodeMarkers.key(root[0].getLong("fs_id"),root[0].getLong("size"));
        String[] names=new String[3];
        for(int i=0;i<3;i++)names[i]=folder+"/"+EpisodeMarkers.name(key,i+1);
        JSONObject[] items=locate(access,folder,names);
        if(items[2]!=null&&(items[0]!=null||items[1]!=null))return null;
        EpisodeMarkers combined=null;
        for(int i=0;i<items.length;i++){
            JSONObject row=items[i];if(row==null)continue;
            long size=row.getLong("size");
            if(row.getInt("isdir")!=0||size<50||size>512)return null;
            alive();
            Baidu.FileLink link=Baidu.fileLink(access,names[i],row.getLong("fs_id"),size);
            byte[] raw=new byte[(int)size];
            try(OriginalFile file=OriginalFile.metadata(link.url,size);
                DataInputStream in=new DataInputStream(file.open(0,size-1))){
                in.readFully(raw);if(in.read()!=-1)return null;
            }
            EpisodeMarkers part=EpisodeMarkers.parse(new String(raw,"UTF-8"),key,i+1);
            if(part==null)return null;
            combined=EpisodeMarkers.merge(combined,part);
        }
        return combined;
    }
}
