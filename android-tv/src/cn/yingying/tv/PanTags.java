package cn.yingying.tv;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.*;
import org.json.*;

/** Optional, untrusted folder labels. Never load a URL or use a title to construct a path. */
final class PanTags {
    private static final Pattern YEAR=Pattern.compile("\\s*[（(]\\s*([0-9]{4})\\s*[）)]\\s*$");
    private static final Pattern TAG=Pattern.compile("[\\u3400-\\u9fffA-Za-z0-9]{1,12}");
    final String revision,title,year,genre;
    private final String[] labels;
    private PanTags(String revision,String title,String year,Set<String> safe){
        this.revision=revision;this.title=title;this.year=year;
        labels=safe.toArray(new String[0]);
        StringBuilder text=new StringBuilder();
        for(String label:labels){
            if(text.length()>0)text.append(" · ");
            text.append(label);
        }
        genre=text.toString();
    }
    String correctedGenre(){return MediaTags.genre(title,year,genre);}

    private static void require(boolean ok)throws IOException{if(!ok)throw new IOException();}
    private static String string(JSONObject j,String key)throws Exception{
        Object value=j.get(key);
        require(value instanceof String);
        return (String)value;
    }
    static PanTags parse(String path,byte[] data,String revision)throws IOException{
        try{
            require(data.length>0&&data.length<=16384&&Library.valid(path));
            String raw=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
            // Limit nesting before handing untrusted data to Android's recursive JSON parser.
            boolean quoted=false;int depth=0;
            for(int i=0;i<raw.length();i++){
                char c=raw.charAt(i);
                if(quoted&&c=='\\'){i++;continue;}
                if(c=='"'){quoted=!quoted;continue;}
                if(quoted)continue;
                if(c=='{'||c=='[')require(++depth<=2);
                if(c=='}'||c==']')require(--depth>=0);
                require(c!='\''&&c!='/'&&c!='#');
            }
            require(!quoted&&depth==0);
            JSONTokener in=new JSONTokener(raw);
            JSONObject obj=(JSONObject)in.nextValue();
            require(in.nextClean()==0&&Integer.valueOf(1).equals(obj.get("schema")));
            String title=string(obj,"title"),year=string(obj,"year"),kind=string(obj,"kind");
            require(!title.isEmpty()&&title.length()<=128&&year.matches("[0-9]{4}"));
            String folder=path.substring(path.lastIndexOf('/')+1);
            Matcher suffix=YEAR.matcher(folder);
            if(suffix.find()){
                require(year.equals(suffix.group(1)));
                folder=folder.substring(0,suffix.start());
            }
            require(title.equals(folder.trim()));
            require(kind.equals("电影")||kind.equals("动漫")||kind.equals("剧集"));
            JSONArray tags=obj.getJSONArray("tags");
            require(tags.length()<=12);
            Set<String> safe=new LinkedHashSet<>();
            safe.add(kind);
            for(int i=0;i<tags.length();i++){
                Object value=tags.get(i);
                require(value instanceof String&&TAG.matcher((String)value).matches());
                String label=(String)value;
                if(label.equals("电影")||label.equals("动漫")||label.equals("剧集"))require(label.equals(kind));
                safe.add(label);
            }
            if(revision==null)revision=string(obj,"revision");
            require(revision.matches("[0-9a-f]{64}"));
            return new PanTags(revision,title,year,safe);
        }catch(Exception bad){throw new IOException("网盘标签格式无效");}
    }
    private byte[] encode()throws Exception{
        JSONArray tags=new JSONArray();
        for(int i=1;i<labels.length;i++)tags.put(labels[i]);
        return new JSONObject().put("schema",1).put("title",title).put("year",year)
            .put("kind",labels[0]).put("tags",tags).put("revision",revision).toString().getBytes("UTF-8");
    }

    /** Single writer on PanArt's worker, private cache per exact folder. */
    static final class Disk {
        private static final String PREFIX="yytags_";
        private final File dir;
        int downloaded,reused,errors;
        private final Map<String,Integer> failures=new LinkedHashMap<>();
        private void failure(String code){
            errors++;
            Integer old=failures.get(code);
            failures.put(code,old==null?1:old+1);
        }
        String diagnostics(){
            StringBuilder summary=new StringBuilder();
            for(Map.Entry<String,Integer> e:failures.entrySet())
                summary.append(" tagFail_").append(e.getKey()).append('=').append(e.getValue());
            return summary.toString();
        }
        Disk(File dir){this.dir=dir;}
        void clear(){
            File[] files=dir.listFiles();
            if(files!=null)for(File f:files)if(f.getName().startsWith(PREFIX))f.delete();
        }
        private File file(String path)throws Exception{
            byte[] hash=MessageDigest.getInstance("SHA-256").digest(path.getBytes("UTF-8"));
            StringBuilder key=new StringBuilder(PREFIX);
            for(byte b:hash)key.append(Character.forDigit((b&255)>>>4,16)).append(Character.forDigit(b&15,16));
            return new File(dir,key.append(".json").toString());
        }
        PanTags get(String path){
            try{
                File f=file(path);
                if(!f.isFile())return null;
                long size=f.length();
                require(size>0&&size<=16384);
                byte[] data=new byte[(int)size];
                try(DataInputStream in=new DataInputStream(new FileInputStream(f))){
                    in.readFully(data);
                    require(in.read()==-1);
                }
                return parse(path,data,null);
            }catch(Exception bad){failure("cache");return null;}
        }
        PanTags update(String path,PanTags before,PanImages.Listing listing,String access)throws InterruptedException{
            String stage="list";
            try{
                require(!listing.invalidMetadata);
                PanImages.Item item=listing.metadata;
                File dest=file(path);
                if(item==null){
                    if(dest.exists()&&!dest.delete())failure("remove");
                    return null;
                }
                if(before!=null&&before.revision.equals(item.revision)&&dest.isFile()){reused++;return before;}
                stage="read";
                byte[] data=item.bytes(access);
                stage="parse";
                PanTags next=parse(path,data,item.revision);
                stage="store";
                if(Thread.currentThread().isInterrupted())throw new InterruptedException();
                File temp=File.createTempFile(PREFIX,".part",dir);
                try{
                    try(FileOutputStream out=new FileOutputStream(temp)){out.write(next.encode());}
                    // Android's rename replaces atomically. Some desktop JVMs reject an existing target.
                    if(!temp.renameTo(dest)){
                        File previous=new File(dir,dest.getName()+".old");
                        require(dest.renameTo(previous));
                        if(!temp.renameTo(dest)){previous.renameTo(dest);throw new IOException();}
                        previous.delete();
                    }
                }finally{temp.delete();}
                downloaded++;
                return next;
            }catch(InterruptedException cancelled){throw cancelled;}
            catch(PanImages.TagReadFailure bad){failure(bad.code);return before;}
            catch(Exception bad){failure(stage);return before;}
        }
    }
}
