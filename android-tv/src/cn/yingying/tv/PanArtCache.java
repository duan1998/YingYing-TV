package cn.yingying.tv;

import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.*;

/** Single writer on the artwork worker. The file name also acts as the durable index.
 * No paths, access tokens or download URLs are written to this cache. */
final class PanArtCache {
    private static final String PREFIX="yyart_pan_";
    private static final Pattern FILE=Pattern.compile("yyart_pan_([0-9a-f]{64})_([pbl])_[0-9a-f]{64}\\.(jpg|png)");
    private final File dir;
    private final Map<String,String[]> index=new HashMap<>();
    int downloaded,reused,errors;
    int logoDownloads,logoReuse,logoErrors;
    interface Validator {boolean valid(byte[] data);}

    PanArtCache(File dir){
        this.dir=dir;
        File[] files=dir.listFiles();
        if(files==null)return;
        for(File f:files){
            String name=f.getName();
            if(!name.startsWith(PREFIX))continue;
            Matcher m=FILE.matcher(name);
            if(!m.matches()){
                if(name.endsWith(".part"))f.delete();
                continue;
            }
            int slot="pbl".indexOf(m.group(2));
            if((slot==2)!=name.endsWith(".png"))continue;
            String[] pair=pair(m.group(1));
            if(!pair[slot].isEmpty()){
                File older=file(pair[slot]);
                if(older.lastModified()>f.lastModified()){f.delete();continue;}
                older.delete();
            }
            pair[slot]=name.substring("yyart_".length());
        }
    }
    private static String key(String path){
        try{
            byte[] hash=MessageDigest.getInstance("SHA-256").digest(path.getBytes("UTF-8"));
            StringBuilder out=new StringBuilder(64);
            for(byte b:hash)out.append(Character.forDigit((b&255)>>>4,16)).append(Character.forDigit(b&15,16));
            return out.toString();
        }catch(Exception impossible){throw new AssertionError(impossible);}
    }
    private File file(String name){return new File(dir,"yyart_"+name);}
    private String[] pair(String key){
        String[] names=index.get(key);
        if(names==null){names=new String[]{"","",""};index.put(key,names);}
        return names;
    }
    String[] get(String path){
        return Arrays.copyOf(all(path),2);
    }
    String[] all(String path){
        String[] names=pair(key(path));
        for(int i=0;i<names.length;i++)if(!names[i].isEmpty()&&!file(names[i]).isFile())names[i]="";
        return names.clone();
    }
    void clear(){
        File[] files=dir.listFiles();
        if(files!=null)for(File f:files)if(f.getName().startsWith(PREFIX))f.delete();
        index.clear();
    }
    private static void check()throws InterruptedException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedException();
    }
    private void save(String name,PanImages.Item item,String access,Validator validator)throws IOException,InterruptedException{
        byte[] bytes=item.bytes(access);
        check();
        if(bytes==null||bytes.length!=item.size||!validator.valid(bytes))throw new IOException();
        File temp=File.createTempFile(PREFIX,".part",dir);
        try{
            try(FileOutputStream out=new FileOutputStream(temp)){out.write(bytes);}
            check();
            if(!temp.renameTo(file(name)))throw new IOException();
        }finally{temp.delete();}
    }
    // Only a successful, complete directory listing can remove a sidecar.
    // A bad replacement must not evict a known good image, or block the other role.
    boolean update(String path,List<PanImages.Item> items,String access)throws InterruptedException{
        String k=key(path);
        PanImages.Item[] slots=new PanImages.Item[2];
        for(PanImages.Item item:items)slots[item.wide?1:0]=item;
        boolean changed=updateSlot(k,0,slots[0],access,data->PanArt.valid(data,false));
        changed|=updateSlot(k,1,slots[1],access,data->PanArt.valid(data,true));
        return changed;
    }
    boolean updateLogo(String path,PanImages.Item item,String access,Validator validator)throws InterruptedException{
        return updateSlot(key(path),2,item,access,validator);
    }
    private boolean updateSlot(String k,int i,PanImages.Item item,String access,Validator validator)throws InterruptedException{
        check();
        String[] names=pair(k);
        String old=names[i],next="";
        boolean logo=i==2;
        if(item!=null){
            try{
                if(!item.revision.matches("[0-9a-f]{64}"))throw new IOException();
                next="pan_"+k+"_"+"pbl".charAt(i)+"_"+item.revision+(logo?".png":".jpg");
                File dest=file(next);
                if(next.equals(old)&&dest.isFile()&&dest.length()==item.size){
                    if(logo)logoReuse++;else reused++;
                    return false;
                }
                save(next,item,access,validator);
                if(logo)logoDownloads++;else downloaded++;
            }catch(IOException|RuntimeException bad){
                check();
                if(logo)logoErrors++;else errors++;
                return false;
            }
        }else if(old.isEmpty())return false;
        if(!old.isEmpty()&&!old.equals(next))file(old).delete();
        names[i]=next;
        return true;
    }
}
