package io.github.muzsielod.redmipixelshift;

import java.io.IOException;
import java.util.Arrays;

/**
 * Bounded decoder for a single interleaved SOF3 lossless-JPEG scan.
 *
 * Supports equal 1x1 component sampling, Huffman DC difference tables,
 * predictor selections 1..7, point transforms, byte stuffing and restart
 * intervals. It deliberately returns component-interleaved samples and does
 * not guess how a DNG CFA layout maps those components onto its raster.
 */
final class DngLosslessJpegDecoder {
    private static final int MAX_PIXELS = 20_000_000;
    // Bound the short[] output to 32 MiB, keeping full-resolution mobile DNG analysis predictable.
    private static final int MAX_DECODED_SAMPLES = 16_000_000;
    private DngLosslessJpegDecoder() {}

    static Decoded decode(byte[] data, long offset, long byteCount) throws IOException {
        if (data == null || offset < 0 || byteCount < 4 || offset + byteCount < offset
                || offset + byteCount > data.length) throw new IOException("Invalid JPEG strip bounds.");
        int start=(int)offset, end=(int)(offset+byteCount), p=start;
        if (u8(data,p++)!=0xff || u8(data,p++)!=0xd8) throw new IOException("Missing JPEG SOI.");
        Frame frame=null; Scan scan=null; Huffman[] tables=new Huffman[4]; int restartInterval=0;
        while(p<end) {
            if(u8(data,p++)!=0xff) throw new IOException("Invalid JPEG marker alignment.");
            while(p<end && u8(data,p)==0xff) p++;
            if(p>=end) throw new IOException("Truncated JPEG marker.");
            int marker=u8(data,p++);
            if(marker==0xd9) break;
            if(marker==0xda) {
                int len=readU16(data,p,end); if(len<2 || p+len>end) throw new IOException("Invalid SOS length.");
                scan=parseScan(data,p+2,p+len); p+=len; break;
            }
            if(marker==0xd8 || marker==0x01 || (marker>=0xd0 && marker<=0xd7))
                throw new IOException("Unexpected standalone JPEG marker.");
            int len=readU16(data,p,end); if(len<2 || (long)p+len>end) throw new IOException("Invalid JPEG segment length.");
            int a=p+2, b=p+len;
            if(marker==0xc3) frame=parseFrame(data,a,b);
            else if(marker==0xc4) parseDht(data,a,b,tables);
            else if(marker==0xdd) { if(len!=4) throw new IOException("Invalid DRI."); restartInterval=readU16(data,a,end); }
            p+=len;
        }
        if(frame==null || scan==null) throw new IOException("SOF3 frame or SOS scan missing.");
        if(frame.width<=0 || frame.height<=0 || (long)frame.width*frame.height>MAX_PIXELS)
            throw new IOException("Unsupported or excessive SOF3 dimensions.");
        for(int i=0;i<scan.components;i++) {
            int id=scan.frameIndex[i], resolved=-1;
            for(int j=0;j<frame.components;j++) if(frame.ids[j]==id) resolved=j;
            if(resolved<0) throw new IOException("SOS references unknown frame component ID " + id + ".");
            for(int j=0;j<i;j++) if(scan.frameIndex[j]==resolved)
                throw new IOException("Duplicate component in SOS scan.");
            scan.frameIndex[i]=resolved;
        }
        if(scan.components!=frame.components) throw new IOException("Only a single interleaved scan containing every frame component is supported.");
        if(frame.components<1 || frame.components>4) throw new IOException("Unsupported component count.");
        for(int i=0;i<frame.components;i++) {
            if(frame.h[i]!=1 || frame.v[i]!=1) throw new IOException("Non-1x1 component sampling is not supported.");
            if(scan.frameIndex[i]<0) throw new IOException("SOS references an unknown component.");
            int table=scan.dc[i]; if(table<0 || table>=tables.length || tables[table]==null)
                throw new IOException("Missing DC Huffman table " + table + ".");
        }
        long sampleCount=(long)frame.width*frame.height*frame.components;
        if(sampleCount>MAX_DECODED_SAMPLES) throw new IOException("Decoded sample buffer exceeds the 32 MiB safety limit.");
        short[] output=new short[(int)sampleCount];
        int precision=frame.precision, effective=precision-scan.pointTransform;
        if(effective<2 || effective>16) throw new IOException("Invalid point transform.");
        int initial=1<<(effective-1), mask=(1<<effective)-1;
        BitReader bits=new BitReader(data,p,end);
        int[] previous=new int[frame.components], current=new int[frame.components];
        int[] previousLeft=new int[frame.components];
        Arrays.fill(previous,initial); Arrays.fill(current,initial); Arrays.fill(previousLeft,initial);
        int restartNumber=0, mcu=0; boolean restartFirst=false;
        for(int y=0;y<frame.height;y++) {
            for(int x=0;x<frame.width;x++) {
                if(restartInterval>0 && mcu>0 && mcu%restartInterval==0) {
                    bits.consumeRestart(0xd0+(restartNumber++&7));
                    Arrays.fill(previous,initial);
                    Arrays.fill(current,initial);
                    Arrays.fill(previousLeft,initial);
                    restartFirst=true;
                }
                for(int s=0;s<scan.components;s++) {
                    int c=scan.frameIndex[s];
                    int category=tables[scan.dc[s]].decode(bits);
                    if(category>effective) throw new IOException("Difference category exceeds sample precision.");
                    int diff=category==0?0:receiveExtend(bits,category);
                    int predictor;
                    if(restartFirst) predictor=initial;
                    else if(x==0 && y==0) predictor=initial;
                    else if(y==0) predictor=current[c];
                    else if(x==0) predictor=previous[c];
                    else {
                        // JPEG lossless predictors: 1=Ra, 2=Rb, 3=Rc,
                        // 4=Ra+Rb-Rc, 5=Ra+((Rb-Rc)>>1),
                        // 6=Rb+((Ra-Rc)>>1), 7=(Ra+Rb)/2.
                        predictor=predict(scan.predictor,current[c],previous[c],previousLeft[c]);
                    }
                    int reconstructed=(predictor+diff)&mask;
                    current[c]=reconstructed;
                    output[((y*frame.width+x)*frame.components)+c]=(short)(reconstructed<<scan.pointTransform);
                    previousLeft[c]=previous[c];
                }
                restartFirst=false;
                mcu++;
            }
            int[] swap=previous; previous=current; current=swap;
        }
        return new Decoded(frame.width,frame.height,frame.components,precision,scan.pointTransform,output);
    }

    private static int predict(int selection,int ra,int rb,int rc) throws IOException {
        switch(selection) {
            case 1:return ra; case 2:return rb; case 3:return rc;
            case 4:return ra+rb-rc; case 5:return ra+((rb-rc)>>1);
            case 6:return rb+((ra-rc)>>1); case 7:return (ra+rb)>>1;
            default:throw new IOException("Invalid lossless predictor.");
        }
    }
    private static int receiveExtend(BitReader b,int n) throws IOException {
        int v=b.readBits(n); return v<(1<<(n-1))?v-((1<<n)-1):v;
    }
    private static Frame parseFrame(byte[] d,int a,int b) throws IOException {
        if(b-a<6) throw new IOException("Truncated SOF3.");
        Frame f=new Frame(); f.precision=u8(d,a); f.height=readU16(d,a+1,b); f.width=readU16(d,a+3,b); f.components=u8(d,a+5);
        if(f.precision<2||f.precision>16||f.components<1||b-a!=6+3*f.components) throw new IOException("Invalid SOF3 header.");
        f.ids=new int[f.components]; f.h=new int[f.components]; f.v=new int[f.components];
        for(int i=0,q=a+6;i<f.components;i++,q+=3) { f.ids[i]=u8(d,q); f.h[i]=u8(d,q+1)>>>4; f.v[i]=u8(d,q+1)&15; }
        return f;
    }
    private static Scan parseScan(byte[] d,int a,int b) throws IOException {
        if(b-a<4) throw new IOException("Truncated SOS.");
        Scan s=new Scan(); int n=u8(d,a); if(n<1||b-a!=1+2*n+3) throw new IOException("Invalid SOS header.");
        s.components=n; s.frameIndex=new int[n]; s.dc=new int[n]; int q=a+1;
        for(int i=0;i<n;i++,q+=2) { int id=u8(d,q), selector=u8(d,q+1); s.dc[i]=selector>>>4; if((selector&15)!=0) throw new IOException("Lossless JPEG SOS AC selector must be zero."); s.frameIndex[i]=id; }
        s.predictor=u8(d,q++); int se=u8(d,q++), approx=u8(d,q);
        if(se!=0||(approx>>>4)!=0||s.predictor<1||s.predictor>7) throw new IOException("Unsupported lossless scan parameters.");
        s.pointTransform=approx&15;
        // The frame component IDs are resolved by the caller after frame parsing.
        return s;
    }
    private static void parseDht(byte[] d,int a,int b,Huffman[] tables) throws IOException {
        int p=a;
        while(p<b) {
            if(p+17>b) throw new IOException("Truncated DHT.");
            int info=u8(d,p++), cls=info>>>4, id=info&15; if(cls!=0||id>=tables.length) throw new IOException("Unsupported Huffman table class or ID.");
            int[] counts=new int[16]; int total=0; for(int i=0;i<16;i++){counts[i]=u8(d,p++);total+=counts[i];}
            if(total<1||p+total>b) throw new IOException("Invalid DHT symbol count.");
            int[] values=new int[total]; for(int i=0;i<total;i++) values[i]=u8(d,p++);
            tables[id]=new Huffman(counts,values);
        }
    }
    private static int readU16(byte[] d,int p,int end) throws IOException { if(p<0||p+2>end) throw new IOException("Truncated JPEG field."); return (u8(d,p)<<8)|u8(d,p+1); }
    private static int u8(byte[] d,int p) throws IOException { if(p<0||p>=d.length) throw new IOException("JPEG offset outside input."); return d[p]&255; }

    static final class Decoded {
        final int width,height,components,precision,pointTransform; final short[] samples;
        Decoded(int w,int h,int c,int p,int pt,short[] s){width=w;height=h;components=c;precision=p;pointTransform=pt;samples=s;}
        int unsignedSample(int x,int y,int component){return samples[(y*width+x)*components+component]&0xffff;}
    }
    private static final class Frame { int width,height,precision,components; int[] ids,h,v; }
    private static final class Scan { int components,predictor,pointTransform; int[] frameIndex,dc; }
    private static final class Huffman {
        final int[] min=new int[17],max=new int[17],valueOffset=new int[17],symbols;
        Huffman(int[] counts,int[] symbols){this.symbols=symbols;int code=0,k=0;for(int len=1;len<=16;len++){if(counts[len-1]>0){min[len]=code;max[len]=code+counts[len-1]-1;valueOffset[len]=k-code;k+=counts[len-1];code+=counts[len-1];}else{min[len]=1;max[len]=0;}code<<=1;}}
        int decode(BitReader b)throws IOException{int code=0;for(int len=1;len<=16;len++){code=(code<<1)|b.readBit();if(max[len]>=min[len]&&code>=min[len]&&code<=max[len]){int i=valueOffset[len]+code;if(i<0||i>=symbols.length)throw new IOException("Invalid Huffman code.");return symbols[i];}}throw new IOException("Invalid Huffman code.");}
    }
    private static final class BitReader {
        final byte[] data; final int end; int p,buffer,bits;
        BitReader(byte[] d,int p,int end){data=d;this.p=p;this.end=end;}
        int readBit()throws IOException{if(bits==0)fill();bits--;return(buffer>>>bits)&1;}
        int readBits(int n)throws IOException{int v=0;for(int i=0;i<n;i++)v=(v<<1)|readBit();return v;}
        void fill()throws IOException{if(p>=end)throw new IOException("Unexpected end of JPEG entropy data.");int v=data[p++]&255;if(v==255){if(p>=end)throw new IOException("Truncated entropy marker.");int next=data[p++]&255;if(next==0)v=255;else throw new IOException("Unexpected marker in entropy data: FF"+Integer.toHexString(next));}buffer=v;bits=8;}
        void consumeRestart(int expected)throws IOException{bits=0;if(p>=end|| (data[p++]&255)!=255)throw new IOException("Missing restart marker.");while(p<end&&(data[p]&255)==255)p++;if(p>=end||(data[p++]&255)!=expected)throw new IOException("Unexpected restart marker.");}
    }
}