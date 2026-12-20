package cn.yingying.tv;

import android.content.SharedPreferences;
import android.util.Base64;
import java.io.*;
import java.util.*;
import java.text.SimpleDateFormat;

/** Bookmarks and a bounded return trail share the history store, so sign-out clears both. */
final class PlayMarks {
    static final class Mark {
        final String file,title;
        final int pos;
        final long date;
        Mark(String file,String title,int pos,long date){this.file=file;this.title=title;this.pos=pos;this.date=date;}
        String label(){
            return new SimpleDateFormat("MM/dd HH:mm",Locale.US).format(new Date(date))+"   "+title+
                String.format(Locale.US,"   %02d:%02d",pos/60000,pos/1000%60);
        }
        int locate(List<Library.Episode> eps){
            for(int i=0;eps!=null&&i<eps.size();i++)if(eps.get(i).hasPath(file))return i;
            return -1;
        }
    }
    final SharedPreferences store;
    final String key;
    PlayMarks(SharedPreferences store,String path){this.store=store;key=path;}
    private String key(boolean manual){return (manual?"bookmark:":"trail:")+key;}
    List<Mark> read(boolean manual){
        List<Mark> rows=new ArrayList<Mark>();
        if(key==null)return rows;
        try{
            String s=store.getString(key(manual),"");
            if(s.length()==0||s.length()>512*1024)return rows;
            DataInputStream in=new DataInputStream(new ByteArrayInputStream(Base64.decode(s,Base64.NO_WRAP)));
            int count=in.readUnsignedByte();
            if(count>32)return rows;
            for(int i=0;i<count;i++){
                Mark m=new Mark(in.readUTF(),in.readUTF(),in.readInt(),in.readLong());
                if(m.pos>=0&&m.date>0)rows.add(m);
            }
        }catch(Exception ignored){rows.clear();}
        return rows;
    }
    void save(boolean manual,Library.Episode item,int pos){
        if(key==null||item==null||pos<0)return;
        List<Mark> rows=read(manual);
        for(Iterator<Mark> it=rows.iterator();it.hasNext();){
            Mark m=it.next();
            if(item.hasPath(m.file)&&Math.abs(m.pos-pos)<(manual?3000:45000))it.remove();
        }
        rows.add(0,new Mark(item.path,item.title,pos,System.currentTimeMillis()));
        while(rows.size()>(manual?20:32))rows.remove(rows.size()-1);
        write(manual,rows);
    }
    void remove(boolean manual,Mark mark){
        List<Mark> rows=read(manual);
        for(Iterator<Mark> it=rows.iterator();it.hasNext();){
            Mark m=it.next();
            if(m.pos==mark.pos&&m.date==mark.date&&m.file.equals(mark.file))it.remove();
        }
        write(manual,rows);
    }
    private void write(boolean manual,List<Mark> rows){
        if(key==null)return;
        try{
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            DataOutputStream out=new DataOutputStream(bytes);
            out.writeByte(rows.size());
            for(Mark m:rows){out.writeUTF(m.file);out.writeUTF(m.title);out.writeInt(m.pos);out.writeLong(m.date);}
            out.flush();
            if(bytes.size()<=384*1024)store.edit().putString(key(manual),Base64.encodeToString(bytes.toByteArray(),Base64.NO_WRAP)).apply();
        }catch(IOException ignored){}
    }
}
