package cn.yingying.tv;

import java.io.DataInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/** Private library artwork. Listing never requests a download link or retains a grant. */
final class PanImages {
    private static final int MAX=6*1024*1024;
    private static final String[] EXT={"jpg","jpeg","png","webp"};

    // Only fixed codes travel to diagnostics. Never retain the URL or a grant.
    static final class TagReadFailure extends IOException {
        final String code;
        TagReadFailure(String code){this.code=code;}
    }

    static final class Item {
        final boolean wide;
        final String revision;
        final long size;
        private final long id;
        private final String path;
        private final int rank;

        private Item(JSONObject row,String path,long id,long size,boolean wide,int rank)throws Exception{
            this.path=path;this.id=id;this.size=size;this.wide=wide;this.rank=rank;
            String stamp=path+"\n"+id+"\n"+size+"\n"+row.optString("server_mtime",row.optString("mtime"))
                +"\n"+row.optString("md5");
            byte[] hash=MessageDigest.getInstance("SHA-256").digest(stamp.getBytes("UTF-8"));
            StringBuilder hex=new StringBuilder(64);
            for(byte b:hash)hex.append(Character.forDigit((b&255)>>>4,16)).append(Character.forDigit(b&15,16));
            revision=hex.toString();
        }

        byte[] bytes(String access)throws IOException,InterruptedException{
            if(access==null||access.isEmpty())throw new IOException();
            boolean tags=path.endsWith("/yingying.json");
            boolean linked=false;
            try{
                // Recheck the id, path and size, then use the player's verified HTTPS byte ranges.
                Baidu.FileLink link=Baidu.fileLink(access,path,id,size);
                linked=true;
                try(OriginalFile file=tags?OriginalFile.metadata(link.url,size):new OriginalFile(link.url,size);
                    DataInputStream in=new DataInputStream(file.open(0,size-1))){
                    byte[] data=new byte[(int)size];
                    in.readFully(data);
                    if(in.read()!=-1)throw new IOException();
                    return data;
                }
            }catch(InterruptedException cancelled){throw cancelled;}
            catch(OriginalFile.MetadataFailure error){throw new TagReadFailure(error.category);}
            catch(Exception error){
                if(tags)throw new TagReadFailure(linked?"body":"link");
                throw new IOException("网盘图片读取失败");
            }
        }
    }

    static List<Item> list(String access,String folder)throws IOException,InterruptedException{
        return listing(access,folder).images;
    }

    static final class Listing {
        final List<Item> images=new ArrayList<>(2);
        Item metadata,logo;
        boolean invalidMetadata,invalidLogo;
    }

    static Listing listing(String access,String folder)throws IOException,InterruptedException{
        if(!Library.valid(folder)||access==null||access.isEmpty())throw new IOException();
        Listing result=new Listing();
        Item[] picked=new Item[2];
        String prefix=folder+"/";
        try{
            for(int page=1;page<=50;page++){
                JSONObject response=Baidu.directoryPage(access,folder,page);
                JSONArray rows=response.getJSONArray("list");
                for(int i=0;i<rows.length();i++){
                    JSONObject row=rows.optJSONObject(i);
                    if(row==null)continue;
                    String path=row.optString("path");
                    if(!path.startsWith(prefix)||!Library.valid(path))continue;
                    boolean metadata=path.equals(prefix+"yingying.json");
                    boolean logo=path.equals(prefix+"logo.png");
                    if(metadata){
                        if(result.metadata!=null||result.invalidMetadata){result.invalidMetadata=true;continue;}
                        result.invalidMetadata=true;
                    }else if(logo){
                        if(result.logo!=null||result.invalidLogo){result.invalidLogo=true;continue;}
                        result.invalidLogo=true;
                    }
                    if(row.optInt("isdir",0)!=0||row.optBoolean("isdir",false))continue;
                    String name=path.substring(prefix.length()).toLowerCase(Locale.US);
                    int slot=name.startsWith("poster.")?0:name.startsWith("backdrop.")?1:-1;
                    int rank=0;
                    if(!metadata&&!logo){
                        if(slot<0)continue;
                        String ext=name.substring(name.indexOf('.')+1);
                        while(rank<EXT.length&&!EXT[rank].equals(ext))rank++;
                        if(rank==EXT.length||picked[slot]!=null&&rank>=picked[slot].rank)continue;
                    }
                    long id,size;
                    try{
                        id=Long.parseLong(row.optString("fs_id"));
                        size=Long.parseLong(row.optString("size"));
                    }catch(NumberFormatException bad){continue;}
                    if(id<=0||size<=0||size>(metadata?16384:logo?2*1024*1024:MAX))continue;
                    if(metadata){
                        result.metadata=new Item(row,path,id,size,false,0);
                        result.invalidMetadata=false;
                    }else if(logo){
                        result.logo=new Item(row,path,id,size,false,0);
                        result.invalidLogo=false;
                    }else picked[slot]=new Item(row,path,id,size,slot==1,rank);
                }
                if(result.metadata!=null&&result.logo!=null&&picked[0]!=null&&picked[0].rank==0&&
                        picked[1]!=null&&picked[1].rank==0)break;
                int more=response.optInt("has_more",response.optBoolean("has_more",rows.length()>=Library.LIMIT)?1:0);
                if(more==0)break;
                if(rows.length()==0||page==50)throw new IOException();
            }
        }catch(InterruptedException cancelled){throw cancelled;}
        catch(Exception error){throw new IOException("网盘图片目录读取失败");}
        for(Item item:picked)if(item!=null)result.images.add(item);
        return result;
    }
}
