package io.github.muzsielod.redmipixelshift;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.net.Uri;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Experimental 2x multi-frame JPEG reconstruction.
 * Uses full-resolution image registration and sub-pixel sample placement.
 * It is not a substitute for device-side sensor-shift and does not guarantee
 * additional resolved detail when the sequence lacks sampling diversity.
 */
final class JpegSuperResolution {
    private static final int SEARCH_RADIUS = 16;
    private static final int PATCH_HALF = 128;
    private static final double MIN_CORRELATION = 0.25;

    private JpegSuperResolution() {}

    static Result process(List<Uri> uris, ContentResolver resolver) throws IOException {
        if (uris == null || uris.size() < 2 || uris.size() > 8)
            throw new IOException("Select 2–8 JPEG frames.");
        Bitmap reference = decode(resolver, uris.get(0));
        Bitmap output = null;
        byte[] referenceGray = null;
        byte[] counts = null;
        try {
            int width=reference.getWidth(), height=reference.getHeight();
            if (width < 256 || height < 256) throw new IOException("JPEG frames are too small for reliable registration.");
            long outputPixels=(long)width*2L*(long)height*2L;
            long required=outputPixels*5L + (long)width*height*4L + (long)width*height;
            long available=Runtime.getRuntime().maxMemory()-Runtime.getRuntime().totalMemory()+Runtime.getRuntime().freeMemory();
            if (required > available*0.88) {
                throw new IOException("Not enough available app memory for a 2x ("+(width*2)+"×"+(height*2)+") output. Close other apps and retry, or use fewer/lower-resolution source images.");
            }
            referenceGray=toGray(reference);
            int outWidth=width*2, outHeight=height*2;
            try {
                output=Bitmap.createBitmap(outWidth,outHeight,Bitmap.Config.ARGB_8888);
                Canvas canvas=new Canvas(output);
                Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
                canvas.drawBitmap(reference,null,new android.graphics.Rect(0,0,outWidth,outHeight),paint);
                counts=new byte[(int)outputPixels];
            } catch (OutOfMemoryError e) {
                throw new IOException("The phone could not allocate the 50-megapixel output buffer. No output was saved.",e);
            }
            int[] sourceRow=new int[width];
            int[] outputRow=new int[outWidth];
            for(int y=0;y<height;y++) {
                reference.getPixels(sourceRow,0,width,0,y,width,1);
                output.getPixels(outputRow,0,outWidth,0,y*2,outWidth,1);
                for(int x=0;x<width;x++) counts[(y*2)*outWidth+x*2]=1;
            }
            reference.recycle(); reference=null;

            List<String> lines=new ArrayList<>();
            lines.add("JPEG MULTI-FRAME SUPER-RESOLUTION");
            lines.add("Output: "+outWidth+"×"+outHeight+" ("+String.format(java.util.Locale.US,"%.2f",outputPixels/1_000_000.0)+" MP)");
            lines.add("Input: "+uris.size()+" processed JPEG frames.");
            lines.add("Method: full-resolution translation registration, 2× sample-grid reconstruction, unsampled locations initialized from a filtered reference enlargement.");
            int fused=1;
            double minX=Double.POSITIVE_INFINITY,maxX=Double.NEGATIVE_INFINITY;
            double minY=Double.POSITIVE_INFINITY,maxY=Double.NEGATIVE_INFINITY;
            for(int frame=1;frame<uris.size();frame++) {
                Bitmap moving=decode(resolver,uris.get(frame));
                try {
                    if(moving.getWidth()!=width || moving.getHeight()!=height)
                        throw new IOException("All JPEGs must have identical dimensions.");
                    byte[] movingGray=toGray(moving);
                    Estimate estimate=estimate(referenceGray,movingGray,width,height);
                    if(estimate.score<MIN_CORRELATION)
                        throw new IOException("Frame "+(frame+1)+" failed registration (correlation="+
                                String.format(java.util.Locale.US,"%.3f",estimate.score)+"). Select a sharper, more stable sequence.");
                    minX=Math.min(minX,estimate.dx); maxX=Math.max(maxX,estimate.dx);
                    minY=Math.min(minY,estimate.dy); maxY=Math.max(maxY,estimate.dy);
                    addSamples(output,counts,moving,estimate.dx,estimate.dy,sourceRow,outputRow);
                    fused++;
                    lines.add("Frame "+(frame+1)+": offset "+String.format(java.util.Locale.US,"%+.2f, %+.2f",estimate.dx,estimate.dy)+
                            " px; correlation="+String.format(java.util.Locale.US,"%.3f",estimate.score));
                } finally { moving.recycle(); }
            }
            double phaseX=maxX-minX, phaseY=maxY-minY;
            lines.add("Observed translation span: X="+String.format(java.util.Locale.US,"%.2f",phaseX)+
                    " px, Y="+String.format(java.util.Locale.US,"%.2f",phaseY)+" px.");
            lines.add("Frames combined: "+fused+"/"+uris.size()+".");
            lines.add("Important: 2× dimensions do not guarantee 4× resolved detail. Actual gain depends on sub-pixel diversity, lens sharpness, motion and JPEG processing. Translation-only registration cannot correct rotation, parallax, rolling shutter or moving subjects.");
            return new Result(output,lines.toString(),fused);
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            if(output!=null && !output.isRecycled()) output.recycle();
            if(e instanceof IOException) throw (IOException)e;
            throw new IOException("JPEG reconstruction failed: "+e.getMessage(),e);
        } finally {
            if(reference!=null && !reference.isRecycled()) reference.recycle();
        }
    }

    private static Bitmap decode(ContentResolver resolver,Uri uri) throws IOException {
        try(InputStream in=resolver.openInputStream(uri)) {
            if(in==null) throw new IOException("Could not open JPEG: "+uri);
            BitmapFactory.Options options=new BitmapFactory.Options();
            options.inPreferredConfig=Bitmap.Config.ARGB_8888;
            options.inScaled=false;
            Bitmap bitmap=BitmapFactory.decodeStream(in,null,options);
            if(bitmap==null) throw new IOException("Selected file is not a decodable JPEG: "+uri);
            return bitmap;
        }
    }

    private static byte[] toGray(Bitmap bitmap) {
        int w=bitmap.getWidth(),h=bitmap.getHeight();
        byte[] gray=new byte[w*h];
        int[] row=new int[w];
        for(int y=0;y<h;y++) {
            bitmap.getPixels(row,0,w,0,y,w,1);
            int base=y*w;
            for(int x=0;x<w;x++) {
                int p=row[x];
                int r=(p>>>16)&255,g=(p>>>8)&255,b=p&255;
                gray[base+x]=(byte)((77*r+150*g+29*b)>>>8);
            }
        }
        return gray;
    }

    private static Estimate estimate(byte[] a,byte[] b,int width,int height) {
        int cx=width/2,cy=height/2;
        double best=-2; int bestX=0,bestY=0;
        double[][] scores=new double[SEARCH_RADIUS*2+1][SEARCH_RADIUS*2+1];
        for(int dy=-SEARCH_RADIUS;dy<=SEARCH_RADIUS;dy++) {
            for(int dx=-SEARCH_RADIUS;dx<=SEARCH_RADIUS;dx++) {
                double s=correlate(a,b,width,height,cx,cy,dx,dy);
                scores[dy+SEARCH_RADIUS][dx+SEARCH_RADIUS]=s;
                if(s>best){best=s;bestX=dx;bestY=dy;}
            }
        }
        double subX=(Math.abs(bestX)<SEARCH_RADIUS)
                ? parabolic(scores[bestY+SEARCH_RADIUS][bestX+SEARCH_RADIUS-1],best,
                    scores[bestY+SEARCH_RADIUS][bestX+SEARCH_RADIUS+1]) : 0.0;
        double subY=(Math.abs(bestY)<SEARCH_RADIUS)
                ? parabolic(scores[bestY+SEARCH_RADIUS-1][bestX+SEARCH_RADIUS],best,
                    scores[bestY+SEARCH_RADIUS+1][bestX+SEARCH_RADIUS]) : 0.0;
        return new Estimate(bestX+subX,bestY+subY,best);
    }

    private static double correlate(byte[] a,byte[] b,int w,int h,int cx,int cy,int dx,int dy) {
        int left=Math.max(SEARCH_RADIUS+2,cx-PATCH_HALF);
        int right=Math.min(w-SEARCH_RADIUS-2,cx+PATCH_HALF);
        int top=Math.max(SEARCH_RADIUS+2,cy-PATCH_HALF);
        int bottom=Math.min(h-SEARCH_RADIUS-2,cy+PATCH_HALF);
        long n=0; double sa=0,sb=0,saa=0,sbb=0,sab=0;
        for(int y=top;y<bottom;y+=2) {
            int ai=y*w,bi=(y+dy)*w;
            for(int x=left;x<right;x+=2) {
                double av=a[ai+x]&255,bv=b[bi+x+dx]&255;
                sa+=av;sb+=bv;saa+=av*av;sbb+=bv*bv;sab+=av*bv;n++;
            }
        }
        double va=saa-sa*sa/n,vb=sbb-sb*sb/n;
        if(va<=0||vb<=0)return -1;
        return (sab-sa*sb/n)/Math.sqrt(va*vb);
    }

    private static double parabolic(double left,double center,double right) {
        double d=left-2*center+right;
        if(!Double.isFinite(d)||Math.abs(d)<1e-10)return 0;
        return Math.max(-0.5,Math.min(0.5,0.5*(left-right)/d));
    }

    private static void addSamples(Bitmap output,byte[] counts,Bitmap moving,
            double dx,double dy,int[] sourceRow,int[] outputRow) {
        int w=moving.getWidth(),h=moving.getHeight(),ow=output.getWidth(),oh=output.getHeight();
        for(int y=0;y<h;y++) {
            int oy=(int)Math.round(2.0*(y-dy));
            if(oy<0||oy>=oh)continue;
            moving.getPixels(sourceRow,0,w,0,y,w,1);
            output.getPixels(outputRow,0,ow,0,oy,ow,1);
            boolean changed=false;
            for(int x=0;x<w;x++) {
                int ox=(int)Math.round(2.0*(x-dx));
                if(ox<0||ox>=ow)continue;
                int index=oy*ow+ox;
                int count=counts[index]&255;
                int p=sourceRow[x];
                if(count==0) outputRow[ox]=p;
                else if(count<8) outputRow[ox]=average(outputRow[ox],p,count);
                if(count<8) counts[index]=(byte)(count+1);
                changed=true;
            }
            if(changed)output.setPixels(outputRow,0,ow,0,oy,ow,1);
        }
    }

    private static int average(int a,int b,int count) {
        int r=((((a>>>16)&255)*count)+((b>>>16)&255))/(count+1);
        int g=((((a>>>8)&255)*count)+((b>>>8)&255))/(count+1);
        int bl=(((a&255)*count)+(b&255))/(count+1);
        return 0xff000000|(r<<16)|(g<<8)|bl;
    }

    static final class Result {
        final Bitmap bitmap; final String report; final int fusedFrames;
        Result(Bitmap bitmap,String report,int fusedFrames){this.bitmap=bitmap;this.report=report;this.fusedFrames=fusedFrames;}
    }
    private static final class Estimate {
        final double dx,dy,score;
        Estimate(double dx,double dy,double score){this.dx=dx;this.dy=dy;this.score=score;}
    }
}
