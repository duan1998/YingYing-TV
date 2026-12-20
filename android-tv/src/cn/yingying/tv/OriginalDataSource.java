package cn.yingying.tv;

import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.common.PlaybackException;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSourceException;
import androidx.media3.datasource.DataSpec;
import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;

/** A progressive reader bound to exactly one original. No URI is resolved or followed. */
final class OriginalDataSource extends BaseDataSource {
    private final PlaybackSource source;
    private final Uri media;
    private InputStream input;
    private long remaining;

    static Uri uri(PlaybackSource source){
        if(source==null||!source.original())throw new IllegalArgumentException();
        return Uri.parse("yy-original:///"+source.originalName());
    }
    static DataSource.Factory factory(PlaybackSource source){
        final Uri media=uri(source);
        return ()->new OriginalDataSource(source,media);
    }
    private OriginalDataSource(PlaybackSource source,Uri media){
        super(false);
        this.source=source;
        this.media=media;
    }

    @Override public synchronized Uri getUri(){return input==null?null:media;}

    @Override public synchronized long open(DataSpec request)throws IOException{
        if(input!=null)throw new IOException("原文件已打开");
        if(!media.equals(request.uri)||request.httpMethod!=DataSpec.HTTP_METHOD_GET||request.httpBody!=null)
            throw new IOException("原文件请求无效");
        transferInitializing(request);
        long first=request.position,size=source.originalSize();
        if(first<0||first>size)
            throw new DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE);
        // Media3 reports an explicit requested length even if EOF comes sooner.
        // Clamp the actual inclusive read interval before adding any offsets.
        long length=request.length==C.LENGTH_UNSET?size-first:Math.min(size-first,request.length);
        input=length==0?new ByteArrayInputStream(new byte[0]):source.openOriginal(first,first+length-1);
        remaining=length;
        try{
            transferStarted(request);
            return request.length==C.LENGTH_UNSET?length:request.length;
        }catch(RuntimeException failed){
            close();
            throw failed;
        }
    }

    @Override public int read(byte[] dest,int offset,int length)throws IOException{
        if(offset<0||length<0||offset>dest.length-length)throw new IndexOutOfBoundsException();
        if(length==0)return 0;
        final InputStream current;
        final int wanted;
        synchronized(this){
            current=input;
            if(current==null)throw new IOException("原文件未打开");
            if(remaining==0)return C.RESULT_END_OF_INPUT;
            wanted=(int)Math.min(remaining,length);
        }
        try{
            // Let close() cancel a blocked read. An old read must never close
            // a new range or debit its byte count after a seek.
            int count=current.read(dest,offset,wanted);
            if(count<=0)throw new EOFException();
            synchronized(this){
                if(current!=input)throw new InterruptedIOException();
                remaining-=count;
                bytesTransferred(count);
                return count;
            }
        }catch(IOException|RuntimeException failure){
            synchronized(this){
                if(current==input)close();
            }
            throw failure;
        }
    }

    @Override public synchronized void close()throws IOException{
        InputStream current=input;
        if(current==null)return;
        input=null;
        remaining=0;
        try{current.close();}
        finally{transferEnded();}
    }
}
