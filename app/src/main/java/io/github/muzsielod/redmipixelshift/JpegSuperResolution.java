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
    private static final int MOTION_REJECTION_BASE = 28;
    private static final int MOTION_REJECTION_EDGE_ALLOWANCE = 28;
    private static final int[] SRGB_TO_LINEAR_Q16 = new int[256];
    private static final int[] LINEAR_TO_SRGB = new int[65536];
    private static final int[] WEIGHT_TO_RECIPROCAL_Q24 = new int[256];
    private static final boolean NATIVE_AVAILABLE;
    static {
        boolean loaded;
        try { System.loadLibrary("redmipixelshift_native"); loaded=true; }
        catch (UnsatisfiedLinkError unavailable) { loaded=false; }
        NATIVE_AVAILABLE=loaded;
    }
    private static native int nativeAddSamples(Bitmap output, byte[] weights, byte[] coverage,
            Bitmap moving, byte[] referenceGray, byte[] movingGray, double[] dx, double[] dy,
            int frameWeight, int frameId);
    static {
        for(int i=0;i<256;i++) {
            double v=i/255.0;
            SRGB_TO_LINEAR_Q16[i]=(int)Math.round((v<=0.04045?v/12.92:Math.pow((v+0.055)/1.055,2.4))*65535.0);
        }
        for(int i=0;i<65536;i++) {
            double v=i/65535.0;
            double s=v<=0.0031308?v*12.92:1.055*Math.pow(v,1.0/2.4)-0.055;
            LINEAR_TO_SRGB[i]=(int)Math.max(0,Math.min(255,Math.round(s*255.0)));
        }
        // One reciprocal is shared by the R, G and B accumulator averages.
        for(int weight=1;weight<WEIGHT_TO_RECIPROCAL_Q24.length;weight++)
            WEIGHT_TO_RECIPROCAL_Q24[weight]=(int)(((1L<<24)+weight/2)/weight);
    }

    private JpegSuperResolution() {}

    static Result process(List<Uri> uris, ContentResolver resolver) throws IOException {
        if (uris == null || uris.size() < 2 || uris.size() > 8)
            throw new IOException("Select 2–8 JPEG frames.");
        long processingStarted=System.nanoTime();
        Bitmap reference = null;
        Bitmap output = null;
        byte[] referenceGray = null;
        byte[] counts = null;
        byte[] frameCoverage = null;
        try {
            int width=-1, height=-1;
            List<Double> sharpnessByFrame=new ArrayList<>();
            double referenceSharpness=-1.0;
            int referenceIndex=0;
            for(int i=0;i<uris.size();i++) {
                Bitmap candidate=decode(resolver,uris.get(i));
                try {
                    if(width<0) {
                        width=candidate.getWidth();
                        height=candidate.getHeight();
                        if(width<256 || height<256)
                            throw new IOException("JPEG frames are too small for reliable registration.");
                    } else if(candidate.getWidth()!=width || candidate.getHeight()!=height) {
                        throw new IOException("All JPEGs must have identical dimensions.");
                    }
                    double sharpness=laplacianVariance(toGray(candidate),width,height);
                    sharpnessByFrame.add(sharpness);
                } finally {
                    candidate.recycle();
                }
            }
            referenceIndex=selectReferenceIndex(sharpnessByFrame);
            referenceSharpness=sharpnessByFrame.get(referenceIndex);
            reference=decode(resolver,uris.get(referenceIndex));
            referenceGray=toGray(reference);
            long sourcePixels=(long)width*height;
            long outputPixels=(long)width*2L*(long)height*2L;
            // Peak live allocations are approximately:
            // output ARGB_8888 (4 B/pixel) + coverage map (1 B/pixel),
            // one source ARGB_8888 bitmap + its grayscale plane (5 B/source pixel),
            // plus fixed row buffers and allocator headroom.
            // Output ARGB (4 B), fusion weights (1 B), unique-frame coverage (1 B),
            // source ARGB + grayscale (5 B/source pixel).
            long required=outputPixels*6L + sourcePixels*5L + 16L*1024L*1024L;
            Runtime runtime=Runtime.getRuntime();
            long available=runtime.maxMemory()-runtime.totalMemory()+runtime.freeMemory();
            if (required > available*0.82) {
                throw new IOException("The app heap is too small for a 2× ("+(width*2)+"×"+(height*2)+") output. This build requests Android large-heap mode; restart the app and retry. If it still fails, we need a lower-memory tiled output pipeline.");
            }
            int outWidth=width*2, outHeight=height*2;
            try {
                output=Bitmap.createBitmap(outWidth,outHeight,Bitmap.Config.ARGB_8888);
                Canvas canvas=new Canvas(output);
                Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
                canvas.drawBitmap(reference,null,new android.graphics.Rect(0,0,outWidth,outHeight),paint);
                counts=new byte[(int)outputPixels];
                frameCoverage=new byte[(int)outputPixels];
            } catch (OutOfMemoryError e) {
                throw new IOException("The phone could not allocate the 50-megapixel output buffer. No output was saved.",e);
            }
            int[] sourceRow=new int[width];
            int[] outputRow=new int[outWidth];
            // The enlarged reference is a low-weight fallback prior, not a
            // captured high-resolution measurement. Real samples quickly
            // dominate it during weighted splatting.
            java.util.Arrays.fill(counts,(byte)2);
            int referenceFrameId=referenceIndex+1;
            for(int y=0;y<height;y++) {
                reference.getPixels(sourceRow,0,width,0,y,width,1);
                output.getPixels(outputRow,0,outWidth,0,y*2,outWidth,1);
                // 16 fixed-point units represent one full captured sample.
                for(int x=0;x<width;x++) {
                    int index=(y*2)*outWidth+x*2;
                    counts[index]=16;
                    frameCoverage[index]=(byte)((referenceFrameId<<4)|1);
                }
            }
            reference.recycle(); reference=null;

            List<String> lines=new ArrayList<>();
            lines.add("JPEG MULTI-FRAME SUPER-RESOLUTION");
            lines.add("Output: "+outWidth+"×"+outHeight+" ("+String.format(java.util.Locale.US,"%.2f",outputPixels/1_000_000.0)+" MP)");
            lines.add("Input: "+uris.size()+" processed JPEG frames.");
            lines.add("Method: robust affine registration with bounded local residuals; sub-pixel bilinear splatting; edge-aware linear-light fusion with circular output-row buffering.");
            lines.add("Processing engine: "+(NATIVE_AVAILABLE ? "C++/JNI Android NDK" : "Java fallback")+".");
            lines.add("Reference frame: "+(referenceIndex+1)+"/"+uris.size()+" (automatically selected as the sharpest frame by Laplacian variance).");
            StringBuilder sharpnessSummary=new StringBuilder("Frame sharpness scan (Laplacian variance): ");
            for(int i=0;i<sharpnessByFrame.size();i++) {
                if(i>0) sharpnessSummary.append(", ");
                sharpnessSummary.append(i+1).append("=")
                        .append(String.format(java.util.Locale.US,"%.2f",sharpnessByFrame.get(i)));
            }
            lines.add(sharpnessSummary.toString());
            lines.add("Reference sharpness (Laplacian variance): "+String.format(java.util.Locale.US,"%.2f",referenceSharpness));
            lines.add("Frame quality gate: frames below 50% of reference Laplacian variance are skipped to avoid blending visibly softer captures; this is a relative sharpness heuristic, not a standalone focus measurement.");
            int fused=1;
            int[] rejectedSamples={0};
            boolean[] phaseBins=new boolean[4];
            phaseBins[0]=true; // Reference frame defines the zero-offset phase.
            double minX=Double.POSITIVE_INFINITY,maxX=Double.NEGATIVE_INFINITY;
            double minY=Double.POSITIVE_INFINITY,maxY=Double.NEGATIVE_INFINITY;
            for(int frame=0;frame<uris.size();frame++) {
                if(frame==referenceIndex) continue;
                Bitmap moving=decode(resolver,uris.get(frame));
                try {
                    if(moving.getWidth()!=width || moving.getHeight()!=height)
                        throw new IOException("All JPEGs must have identical dimensions.");
                    byte[] movingGray=toGray(moving);
                    double movingSharpness=laplacianVariance(movingGray,width,height);
                    if(movingSharpness < referenceSharpness*0.50) {
                        lines.add("Frame "+(frame+1)+": skipped as significantly softer; sharpness="+
                                String.format(java.util.Locale.US,"%.2f",movingSharpness)+
                                " (reference="+String.format(java.util.Locale.US,"%.2f",referenceSharpness)+").");
                        continue;
                    }
                    long registrationStarted=System.nanoTime();
                    Estimate estimate=estimate(referenceGray,movingGray,width,height);
                    if(estimate.score<MIN_CORRELATION || estimate.peakMargin<0.0015) {
                        lines.add("Frame "+(frame+1)+": skipped because registration confidence was insufficient (correlation="+
                                String.format(java.util.Locale.US,"%.3f",estimate.score)+", distinct-peak margin="+
                                String.format(java.util.Locale.US,"%.4f",estimate.peakMargin)+").");
                        continue;
                    }
                    Warp warp=estimateLocalWarp(referenceGray,movingGray,width,height,estimate);
                    for(int gy=0;gy<3;gy++) for(int gx=0;gx<3;gx++)
                        phaseBins[halfPixelPhase(warp.dy[gy][gx])*2+
                                halfPixelPhase(warp.dx[gy][gx])]=true;
                    long registrationMs=(System.nanoTime()-registrationStarted)/1_000_000L;
                    for(int gy=0;gy<3;gy++) for(int gx=0;gx<3;gx++) {
                        minX=Math.min(minX,warp.dx[gy][gx]); maxX=Math.max(maxX,warp.dx[gy][gx]);
                        minY=Math.min(minY,warp.dy[gy][gx]); maxY=Math.max(maxY,warp.dy[gy][gx]);
                    }
                    int frameWeight=(int)Math.max(6,Math.min(16,Math.round(16.0*Math.sqrt(
                            movingSharpness/Math.max(1.0,referenceSharpness)))));
                    int[] frameRejectedSamples={0};
                    long fusionStarted=System.nanoTime();
                    if (NATIVE_AVAILABLE) {
                        int nativeRejected;
                        try {
                            nativeRejected=nativeAddSamples(output,counts,frameCoverage,moving,
                                    referenceGray,movingGray,flattenWarp(warp.dx),flattenWarp(warp.dy),
                                    frameWeight,frame+1);
                        } catch (UnsatisfiedLinkError linkageFailure) {
                            throw new IOException("Native fusion library could not be invoked.",linkageFailure);
                        }
                        if (nativeRejected < 0)
                            throw new IOException("Native fusion failed safely (status "+nativeRejected+").");
                        rejectedSamples[0]+=nativeRejected;
                        frameRejectedSamples[0]+=nativeRejected;
                    } else {
                        addSamples(output,counts,frameCoverage,moving,referenceGray,movingGray,warp,sourceRow,
                                rejectedSamples,frameRejectedSamples,frameWeight,frame+1);
                    }
                    long fusionMs=(System.nanoTime()-fusionStarted)/1_000_000L;
                    fused++;
                    lines.add("Frame "+(frame+1)+": fusion weight="+frameWeight+"/16; global "+String.format(java.util.Locale.US,"%+.2f, %+.2f",estimate.dx,estimate.dy)+
                            " px; local 3×3 warp; correlation="+String.format(java.util.Locale.US,"%.3f",estimate.score)+
                            "; peak margin="+String.format(java.util.Locale.US,"%.4f",estimate.peakMargin)+
                            "; sharpness="+String.format(java.util.Locale.US,"%.2f",movingSharpness)+
                            "; motion rejects="+frameRejectedSamples[0]+
                            "; registration="+registrationMs+" ms; fusion="+fusionMs+" ms");
                } finally { moving.recycle(); }
            }
            if(fused<2)
                throw new IOException("Only the reference frame passed quality checks. Select a sharper, more consistent burst.");
            double phaseX=maxX-minX, phaseY=maxY-minY;
            lines.add("Observed translation span: X="+String.format(java.util.Locale.US,"%.2f",phaseX)+
                    " px, Y="+String.format(java.util.Locale.US,"%.2f",phaseY)+" px.");
            long sampled=0,multiple=0;
            for(int i=0;i<counts.length;i++) {
                if((counts[i]&255)>2) sampled++;
                if((frameCoverage[i]&0x0F)>1) multiple++;
            }
            lines.add("Frames combined: "+fused+"/"+uris.size()+".");
            int phaseCount=0;
            for(boolean covered:phaseBins) if(covered) phaseCount++;
            lines.add("Half-pixel sampling phase coverage: "+phaseCount+"/4 bins observed (2×2 phase grid).");
            if(phaseCount<3) lines.add("Sampling warning: limited sub-pixel diversity; the 2× output may mainly be an enlarged image rather than resolved extra detail.");
            lines.add("Motion/inconsistency rejection: "+rejectedSamples[0]+" source samples skipped against the reference frame.");
            lines.add("Reconstruction coverage: "+String.format(java.util.Locale.US,"%.1f",100.0*sampled/outputPixels)+
                    "% of output pixels received weighted source samples; "+String.format(java.util.Locale.US,"%.1f",100.0*multiple/outputPixels)+
                    "% received contributions from more than one actual captured frame (reference enlargement is not counted as a frame). Remaining pixels rely on the reference enlargement.");
            long elapsedMs=(System.nanoTime()-processingStarted)/1_000_000L;
            lines.add("Processing time: "+(elapsedMs/1000.0)+" seconds.");
            lines.add("Important: 2× dimensions do not guarantee 4× resolved detail. Actual gain depends on sub-pixel diversity, lens sharpness, motion and JPEG processing. The 3×3 local displacement field can follow modest spatially varying shifts, including some rotational motion, but it is not a full projective or rolling-shutter model; parallax and moving subjects remain challenging.");
            return new Result(output,lines.toString(),fused);
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            if(output!=null && !output.isRecycled()) output.recycle();
            if(e instanceof IOException) throw (IOException)e;
            throw new IOException("JPEG reconstruction failed: "+e.getMessage(),e);
        } finally {
            if(reference!=null && !reference.isRecycled()) reference.recycle();
        }
    }

    private static double[] flattenWarp(double[][] values) {
        return new double[]{values[0][0],values[0][1],values[0][2],
                values[1][0],values[1][1],values[1][2],
                values[2][0],values[2][1],values[2][2]};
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

    static int selectReferenceIndex(List<Double> sharpnessValues) {
        if(sharpnessValues==null || sharpnessValues.isEmpty())
            throw new IllegalArgumentException("At least one sharpness value is required.");
        int bestIndex=0;
        double bestValue=Double.NEGATIVE_INFINITY;
        for(int i=0;i<sharpnessValues.size();i++) {
            Double value=sharpnessValues.get(i);
            if(value!=null && Double.isFinite(value) && value>bestValue) {
                bestValue=value;
                bestIndex=i;
            }
        }
        if(bestValue==Double.NEGATIVE_INFINITY)
            throw new IllegalArgumentException("No finite sharpness values are available.");
        return bestIndex;
    }

    static Estimate estimate(byte[] a,byte[] b,int width,int height) {
        return estimateRegion(a,b,width,height,width/2,height/2,SEARCH_RADIUS,0,0,PATCH_HALF);
    }

    private static Estimate estimateRegion(byte[] a,byte[] b,int width,int height,
            int cx,int cy,int radius,int baseX,int baseY,int halfPatch) {
        double best=-2; int bestX=baseX,bestY=baseY;
        int side=radius*2+1;
        double[][] scores=new double[side][side];
        for(int iy=0;iy<side;iy++) {
            int dy=baseY+iy-radius;
            for(int ix=0;ix<side;ix++) {
                int dx=baseX+ix-radius;
                double s=correlate(a,b,width,height,cx,cy,dx,dy,halfPatch);
                scores[iy][ix]=s;
                if(s>best){best=s;bestX=dx;bestY=dy;}
            }
        }
        int bx=bestX-baseX+radius,by=bestY-baseY+radius;
        double subX=(bx>0&&bx<side-1)
                ? parabolic(scores[by][bx-1],best,scores[by][bx+1]) : 0.0;
        double subY=(by>0&&by<side-1)
                ? parabolic(scores[by-1][bx],best,scores[by+1][bx]) : 0.0;
        double second=-2.0;
        for(int iy=0;iy<side;iy++) for(int ix=0;ix<side;ix++) {
            if(Math.abs(ix-bx)<=1 && Math.abs(iy-by)<=1) continue;
            second=Math.max(second,scores[iy][ix]);
        }
        double margin=second<=-1.5 ? 0.0 : best-second;
        return new Estimate(bestX+subX,bestY+subY,best,margin);
    }

    /**
     * Estimate a robust affine displacement field from nine local correlation
     * patches. An affine field models translation, rotation, scale and shear;
     * a small bounded residual retains modest lens/parallax variation without
     * allowing a single moving object to bend the whole reconstruction.
     */
    private static Warp estimateLocalWarp(byte[] reference,byte[] moving,int width,int height,Estimate global) {
        double[][] dx=new double[3][3],dy=new double[3][3];
        double[] xs=new double[9],ys=new double[9],localDx=new double[9],localDy=new double[9];
        boolean[] valid=new boolean[9];
        int[] centersX={width/4,width/2,width*3/4};
        int[] centersY={height/4,height/2,height*3/4};
        int baseX=(int)Math.round(global.dx),baseY=(int)Math.round(global.dy);
        int n=0;
        for(int gy=0;gy<3;gy++) for(int gx=0;gx<3;gx++) {
            int cx=centersX[gx],cy=centersY[gy];
            Estimate local=estimateRegion(reference,moving,width,height,cx,cy,10,
                    baseX,baseY,96);
            xs[n]=2.0*cx/(width-1.0)-1.0;
            ys[n]=2.0*cy/(height-1.0)-1.0;
            localDx[n]=local.dx; localDy[n]=local.dy;
            valid[n]=local.score>=0.30 && local.peakMargin>=0.0010;
            n++;
        }
        double[][] model=fitRobustAffine(xs,ys,localDx,localDy,valid);
        n=0;
        for(int gy=0;gy<3;gy++) for(int gx=0;gx<3;gx++) {
            double nx=2.0*centersX[gx]/(width-1.0)-1.0;
            double ny=2.0*centersY[gy]/(height-1.0)-1.0;
            if(model==null) {
                dx[gy][gx]=global.dx; dy[gy][gx]=global.dy;
            } else {
                double predictedX=model[0][0]+model[0][1]*nx+model[0][2]*ny;
                double predictedY=model[1][0]+model[1][1]*nx+model[1][2]*ny;
                double residualX=localDx[n]-predictedX;
                double residualY=localDy[n]-predictedY;
                // Keep only small, independently supported local deviations.
                if(valid[n] && Math.hypot(residualX,residualY)<=2.0) {
                    predictedX+=0.25*residualX;
                    predictedY+=0.25*residualY;
                }
                dx[gy][gx]=predictedX; dy[gy][gx]=predictedY;
            }
            n++;
        }
        return new Warp(dx,dy,width,height);
    }

    /**
     * Deterministic three-point consensus fit. Nine patches are small enough
     * that exhaustive triplets are cheap and avoid least-squares being pulled
     * toward one bad patch (for example, a moving subject or occlusion).
     * Returns [axis][constant,x,y], or null when fewer than four patches agree.
     */
    static double[][] fitRobustAffine(double[] x,double[] y,double[] dx,double[] dy,boolean[] valid) {
        int count=x.length;
        if(count<4 || y.length!=count || dx.length!=count || dy.length!=count || valid.length!=count)
            return null;
        int bestCount=0;
        double bestError=Double.POSITIVE_INFINITY;
        boolean[] bestInliers=null;
        for(int a=0;a<count-2;a++) if(valid[a])
            for(int b=a+1;b<count-1;b++) if(valid[b])
                for(int d=b+1;d<count;d++) if(valid[d]) {
                    // Fit the candidate triplet directly; a separate helper avoids
                    // constructing a sparse mask for arbitrary triplet indices.
                    double[] mx=fitAffineTriplet(x,y,dx,a,b,d);
                    double[] my=fitAffineTriplet(x,y,dy,a,b,d);
                    if(mx==null || my==null) continue;
                    boolean[] inliers=new boolean[count];
                    int inlierCount=0;
                    double error=0.0;
                    for(int i=0;i<count;i++) if(valid[i]) {
                        double ex=dx[i]-(mx[0]+mx[1]*x[i]+mx[2]*y[i]);
                        double ey=dy[i]-(my[0]+my[1]*x[i]+my[2]*y[i]);
                        double residual=Math.hypot(ex,ey);
                        if(residual<=2.0) { inliers[i]=true; inlierCount++; error+=residual*residual; }
                    }
                    if(inlierCount>bestCount || (inlierCount==bestCount && error<bestError)) {
                        bestCount=inlierCount; bestError=error; bestInliers=inliers;
                    }
                }
        if(bestCount<4 || bestInliers==null) return null;
        double[] modelX=fitAffineLeastSquares(x,y,dx,bestInliers);
        double[] modelY=fitAffineLeastSquares(x,y,dy,bestInliers);
        if(modelX==null || modelY==null) return null;
        // One refinement pass removes any marginal patches after the consensus fit.
        boolean[] refined=new boolean[count];
        int refinedCount=0;
        for(int i=0;i<count;i++) if(bestInliers[i]) {
            double ex=dx[i]-(modelX[0]+modelX[1]*x[i]+modelX[2]*y[i]);
            double ey=dy[i]-(modelY[0]+modelY[1]*x[i]+modelY[2]*y[i]);
            if(Math.hypot(ex,ey)<=2.0) { refined[i]=true; refinedCount++; }
        }
        if(refinedCount>=4) {
            double[] rx=fitAffineLeastSquares(x,y,dx,refined);
            double[] ry=fitAffineLeastSquares(x,y,dy,refined);
            if(rx!=null && ry!=null) { modelX=rx; modelY=ry; }
        }
        return new double[][]{modelX,modelY};
    }

    private static double[] fitAffineTriplet(double[] x,double[] y,double[] values,int a,int b,int c) {
        double[][] matrix={{1,x[a],y[a],values[a]},{1,x[b],y[b],values[b]},{1,x[c],y[c],values[c]}};
        for(int col=0;col<3;col++) {
            int pivot=col;
            for(int row=col+1;row<3;row++)
                if(Math.abs(matrix[row][col])>Math.abs(matrix[pivot][col])) pivot=row;
            if(Math.abs(matrix[pivot][col])<1e-9) return null;
            double[] swap=matrix[col]; matrix[col]=matrix[pivot]; matrix[pivot]=swap;
            double divisor=matrix[col][col];
            for(int j=col;j<4;j++) matrix[col][j]/=divisor;
            for(int row=0;row<3;row++) if(row!=col) {
                double factor=matrix[row][col];
                for(int j=col;j<4;j++) matrix[row][j]-=factor*matrix[col][j];
            }
        }
        return new double[]{matrix[0][3],matrix[1][3],matrix[2][3]};
    }

    private static double[] fitAffineLeastSquares(double[] x,double[] y,double[] values,boolean[] use) {
        double[][] a=new double[3][4];
        int n=0;
        for(int i=0;i<x.length;i++) if(use[i]) {
            double[] v={1.0,x[i],y[i]};
            for(int row=0;row<3;row++) {
                for(int col=0;col<3;col++) a[row][col]+=v[row]*v[col];
                a[row][3]+=v[row]*values[i];
            }
            n++;
        }
        if(n<4) return null;
        for(int col=0;col<3;col++) {
            int pivot=col;
            for(int row=col+1;row<3;row++)
                if(Math.abs(a[row][col])>Math.abs(a[pivot][col])) pivot=row;
            if(Math.abs(a[pivot][col])<1e-9) return null;
            double[] swap=a[col]; a[col]=a[pivot]; a[pivot]=swap;
            double divisor=a[col][col];
            for(int j=col;j<4;j++) a[col][j]/=divisor;
            for(int row=0;row<3;row++) if(row!=col) {
                double factor=a[row][col];
                for(int j=col;j<4;j++) a[row][j]-=factor*a[col][j];
            }
        }
        return new double[]{a[0][3],a[1][3],a[2][3]};
    }

    private static double correlate(byte[] a,byte[] b,int w,int h,int cx,int cy,int dx,int dy,int halfPatch) {
        int margin=Math.max(Math.abs(dx),Math.abs(dy))+2;
        int left=Math.max(margin,cx-halfPatch);
        int right=Math.min(w-margin,cx+halfPatch);
        int top=Math.max(margin,cy-halfPatch);
        int bottom=Math.min(h-margin,cy+halfPatch);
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

    private static double laplacianVariance(byte[] gray,int width,int height) {
        double sum=0.0,sum2=0.0; long n=0;
        for(int y=2;y<height-2;y+=4) {
            int row=y*width;
            for(int x=2;x<width-2;x+=4) {
                int center=gray[row+x]&255;
                int lap=(gray[row+x-1]&255)+(gray[row+x+1]&255)+
                        (gray[row-width+x]&255)+(gray[row+width+x]&255)-4*center;
                sum+=lap; sum2+=(double)lap*lap; n++;
            }
        }
        if(n==0)return 0.0;
        double mean=sum/n;
        return Math.max(0.0,sum2/n-mean*mean);
    }

    private static double parabolic(double left,double center,double right) {
        double d=left-2*center+right;
        if(!Double.isFinite(d)||Math.abs(d)<1e-10)return 0;
        return Math.max(-0.5,Math.min(0.5,0.5*(left-right)/d));
    }

    /**
     * Forward-splats each registered source sample onto the continuous 2x
     * reconstruction grid. The former nearest-pixel rounding left most
     * high-resolution locations empty and produced a visibly blocky/checkerboard
     * result. Bilinear splatting distributes each measurement by its geometric
     * footprint; accumulation is performed in linear light.
     *
     * The byte weight plane is fixed-point: 16 units represent one full sample.
     * This keeps the 50 MP working set within the existing heap budget.
     */
    private static void addSamples(Bitmap output,byte[] weights,byte[] frameCoverage,Bitmap moving,
            byte[] referenceGray,byte[] movingGray,Warp warp,int[] sourceRow,int[] rejectedSamples,
            int[] frameRejectedSamples,int frameWeight,int frameId) {
        int w=moving.getWidth(),h=moving.getHeight(),ow=output.getWidth(),oh=output.getHeight();
        double minDy=warp.minimumDy(),maxDy=warp.maximumDy();
        int maxRows=(int)Math.ceil(2.0*(maxDy-minDy))+6;
        int rowCapacity=Math.max(6,maxRows);
        // Keep only the active output-row window in linear-light accumulators.
        // This avoids converting the previous sRGB result for every individual splat
        // while keeping the additional memory bounded by the row-buffer capacity.
        int[][] redRows=new int[rowCapacity][ow];
        int[][] greenRows=new int[rowCapacity][ow];
        int[][] blueRows=new int[rowCapacity][ow];
        int[] encodedRow=new int[ow];
        // Circular storage prevents array-slot aliasing when completed rows are flushed.
        int firstBufferedY=-1,bufferedCount=0,head=0;
        for(int y=0;y<h;y++) {
            // Include both rows touched by bilinear splatting, plus a safety row.
            int minOy=Math.max(0,(int)Math.floor(2.0*(y-maxDy))-1);
            int maxOy=Math.min(oh-1,(int)Math.floor(2.0*(y-minDy))+2);
            if(maxOy<minOy)continue;
            if(firstBufferedY<0) firstBufferedY=minOy;

            int rowsBeforeCurrent=Math.max(0,minOy-firstBufferedY);
            int flushCount=Math.min(bufferedCount,rowsBeforeCurrent);
            for(int k=0;k<flushCount;k++) {
                int slot=ringBufferIndex(head,k,rowCapacity);
                flushLinearRow(output,encodedRow,redRows[slot],greenRows[slot],blueRows[slot],
                        weights,firstBufferedY+k,ow);
            }
            head=ringBufferIndex(head,flushCount,rowCapacity);
            firstBufferedY+=flushCount;
            bufferedCount-=flushCount;

            // Skip a gap only when the current displacement envelope has advanced
            // beyond every buffered row. The mapping remains monotonic in source y.
            if(firstBufferedY<minOy) {
                firstBufferedY=minOy;
                bufferedCount=0;
            }
            while(firstBufferedY+bufferedCount<=maxOy) {
                if(bufferedCount>=rowCapacity)
                    throw new IllegalStateException("Local motion field exceeded its row buffer.");
                int slot=ringBufferIndex(head,bufferedCount,rowCapacity);
                loadLinearRow(output,encodedRow,redRows[slot],greenRows[slot],blueRows[slot],
                        weights,firstBufferedY+bufferedCount,ow);
                bufferedCount++;
            }

            moving.getPixels(sourceRow,0,w,0,y,w,1);
            for(int x=0;x<w;x++) {
                double rx=x-warp.dxAt(x,y);
                double ry=y-warp.dyAt(x,y);
                if (rx < 1 || ry < 1 || rx >= w - 2 || ry >= h - 2) continue;
                int referenceLuma=sampleGray(referenceGray,w,h,rx,ry);
                int pixel=sourceRow[x];
                int movingLuma=(77*((pixel>>>16)&255)+150*((pixel>>>8)&255)+29*(pixel&255))>>>8;
                // The burst is exposure-locked. Large luminance disagreement is
                // therefore more likely to be subject motion, occlusion, or a bad
                // local warp than useful high-frequency information.
                int refX=Math.max(1,Math.min(w-2,(int)Math.round(rx)));
                int refY=Math.max(1,Math.min(h-2,(int)Math.round(ry)));
                int refIndex=refY*w+refX;
                int refGx=(referenceGray[refIndex+1]&255)-(referenceGray[refIndex-1]&255);
                int refGy=(referenceGray[refIndex+w]&255)-(referenceGray[refIndex-w]&255);
                int gradientMagnitude=Math.abs(refGx)+Math.abs(refGy);
                int motionThreshold=MOTION_REJECTION_BASE+
                        Math.min(MOTION_REJECTION_EDGE_ALLOWANCE,(gradientMagnitude*3)/8);
                if (Math.abs(movingLuma-referenceLuma)>motionThreshold) {
                    rejectedSamples[0]++;
                    frameRejectedSamples[0]++;
                    continue;
                }
                int sampleFrameWeight=frameWeight;
                // Compare edge gradients only where the reference contains a real
                // edge. Flat regions avoid the extra reads; edge disagreement
                // lowers the sample's influence and severe mismatch is rejected.
                if(gradientMagnitude>=24) {
                    int movingX=Math.max(1,Math.min(w-2,x));
                    int movingY=Math.max(1,Math.min(h-2,y));
                    int movingIndex=movingY*w+movingX;
                    int movingGx=(movingGray[movingIndex+1]&255)-(movingGray[movingIndex-1]&255);
                    int movingGy=(movingGray[movingIndex+w]&255)-(movingGray[movingIndex-w]&255);
                    int gradientMismatch=Math.abs(movingGx-refGx)+Math.abs(movingGy-refGy);
                    sampleFrameWeight=edgeAwareSampleWeight(frameWeight,gradientMagnitude,gradientMismatch);
                    if(sampleFrameWeight==0) {
                        rejectedSamples[0]++;
                        frameRejectedSamples[0]++;
                        continue;
                    }
                }
                // Convert the source sample once, then reuse its linear channels
                // for all four bilinear destinations.
                int sampleLinearR=SRGB_TO_LINEAR_Q16[(pixel>>>16)&255];
                int sampleLinearG=SRGB_TO_LINEAR_Q16[(pixel>>>8)&255];
                int sampleLinearB=SRGB_TO_LINEAR_Q16[pixel&255];
                double fx=2.0*rx, fy=2.0*ry;
                int x0=(int)Math.floor(fx),y0=(int)Math.floor(fy);
                double tx=fx-x0,ty=fy-y0;
                splat(redRows,greenRows,blueRows,weights,frameCoverage,ow,oh,firstBufferedY,head,
                        x0,y0,sampleLinearR,sampleLinearG,sampleLinearB,
                        (1.0-tx)*(1.0-ty),sampleFrameWeight,frameId);
                splat(redRows,greenRows,blueRows,weights,frameCoverage,ow,oh,firstBufferedY,head,
                        x0+1,y0,sampleLinearR,sampleLinearG,sampleLinearB,
                        tx*(1.0-ty),sampleFrameWeight,frameId);
                splat(redRows,greenRows,blueRows,weights,frameCoverage,ow,oh,firstBufferedY,head,
                        x0,y0+1,sampleLinearR,sampleLinearG,sampleLinearB,
                        (1.0-tx)*ty,sampleFrameWeight,frameId);
                splat(redRows,greenRows,blueRows,weights,frameCoverage,ow,oh,firstBufferedY,head,
                        x0+1,y0+1,sampleLinearR,sampleLinearG,sampleLinearB,
                        tx*ty,sampleFrameWeight,frameId);
            }
        }
        for(int k=0;k<bufferedCount;k++) {
            int slot=ringBufferIndex(head,k,rowCapacity);
            flushLinearRow(output,encodedRow,redRows[slot],greenRows[slot],blueRows[slot],
                    weights,firstBufferedY+k,ow);
        }
    }

    private static void loadLinearRow(Bitmap output,int[] encodedRow,int[] redRow,
            int[] greenRow,int[] blueRow,byte[] weights,int rowY,int width) {
        output.getPixels(encodedRow,0,width,0,rowY,width,1);
        int base=rowY*width;
        for(int x=0;x<width;x++) {
            int pixel=encodedRow[x];
            int weight=weights[base+x]&255;
            redRow[x]=SRGB_TO_LINEAR_Q16[(pixel>>>16)&255]*weight;
            greenRow[x]=SRGB_TO_LINEAR_Q16[(pixel>>>8)&255]*weight;
            blueRow[x]=SRGB_TO_LINEAR_Q16[pixel&255]*weight;
        }
    }

    private static void flushLinearRow(Bitmap output,int[] encodedRow,int[] redRow,
            int[] greenRow,int[] blueRow,byte[] weights,int rowY,int width) {
        int base=rowY*width;
        for(int x=0;x<width;x++) {
            int weight=weights[base+x]&255;
            if(weight==0) throw new IllegalStateException("Output pixel lost its fallback weight.");
            int inverseWeightQ24=WEIGHT_TO_RECIPROCAL_Q24[weight];
            int redLinear=(int)(((long)redRow[x]*inverseWeightQ24+(1L<<23))>>>24);
            int greenLinear=(int)(((long)greenRow[x]*inverseWeightQ24+(1L<<23))>>>24);
            int blueLinear=(int)(((long)blueRow[x]*inverseWeightQ24+(1L<<23))>>>24);
            int red=LINEAR_TO_SRGB[Math.min(65535,redLinear)];
            int green=LINEAR_TO_SRGB[Math.min(65535,greenLinear)];
            int blue=LINEAR_TO_SRGB[Math.min(65535,blueLinear)];
            encodedRow[x]=0xff000000|(red<<16)|(green<<8)|blue;
        }
        output.setPixels(encodedRow,0,width,0,rowY,width,1);
    }

    /** Maps a logical buffered-row offset to a physical circular-buffer slot. */
    static int ringBufferIndex(int head,int offset,int capacity) {
        if(capacity<=0 || head<0 || head>=capacity || offset<0)
            throw new IllegalArgumentException("Invalid circular row-buffer index.");
        return (head+offset)%capacity;
    }

    /** Returns zero for a severe edge mismatch, otherwise a bounded confidence weight. */
    static int edgeAwareSampleWeight(int frameWeight,int gradientMagnitude,int gradientMismatch) {
        if(gradientMagnitude<24) return frameWeight;
        int tolerance=32+(gradientMagnitude*3)/4;
        if(gradientMismatch>tolerance*3) return 0;
        double disagreement=Math.min(1.0,gradientMismatch/(double)tolerance);
        return Math.max(3,(int)Math.round(frameWeight*(1.0-0.30*disagreement)));
    }

    static int adaptiveMotionThreshold(byte[] gray,int width,int height,double x,double y) {
        int cx=Math.max(1,Math.min(width-2,(int)Math.round(x)));
        int cy=Math.max(1,Math.min(height-2,(int)Math.round(y)));
        int left=gray[cy*width+cx-1]&255;
        int right=gray[cy*width+cx+1]&255;
        int top=gray[(cy-1)*width+cx]&255;
        int bottom=gray[(cy+1)*width+cx]&255;
        int gradient=Math.abs(right-left)+Math.abs(bottom-top);
        int edgeAllowance=Math.min(MOTION_REJECTION_EDGE_ALLOWANCE,(gradient*3)/8);
        return MOTION_REJECTION_BASE+edgeAllowance;
    }

    private static int halfPixelPhase(double shift) {
        double fraction=shift-Math.floor(shift);
        return ((int)Math.round(fraction*2.0))&1;
    }

    private static int sampleGray(byte[] gray,int width,int height,double x,double y) {
        int x0=(int)Math.floor(x),y0=(int)Math.floor(y);
        int x1=Math.min(width-1,x0+1),y1=Math.min(height-1,y0+1);
        double tx=x-x0,ty=y-y0;
        double top=(gray[y0*width+x0]&255)*(1-tx)+(gray[y0*width+x1]&255)*tx;
        double bottom=(gray[y1*width+x0]&255)*(1-tx)+(gray[y1*width+x1]&255)*tx;
        return (int)Math.round(top*(1-ty)+bottom*ty);
    }

    private static void splat(int[][] redRows,int[][] greenRows,int[][] blueRows,
            byte[] weights,byte[] frameCoverage,int width,int height,int firstOutputY,int rowHead,
            int x,int y,int sampleLinearR,int sampleLinearG,int sampleLinearB,double fraction,
            int frameWeight,int frameId) {
        int rowCapacity=redRows.length;
        if(fraction<=0.0001 || x<0 || x>=width || y<firstOutputY ||
                y>=height || y>=firstOutputY+rowCapacity) return;
        int sampleWeight=(int)Math.round(fraction*frameWeight);
        if(sampleWeight<=0)return;
        int index=y*width+x;
        int coverage=frameCoverage[index]&255;
        int lastFrame=coverage>>>4;
        int frameCount=coverage&0x0F;
        if(lastFrame!=frameId) {
            frameCount=Math.min(15,frameCount+1);
            frameCoverage[index]=(byte)((frameId<<4)|frameCount);
        }
        int rowIndex=rowHead+(y-firstOutputY);
        if(rowIndex>=rowCapacity) rowIndex-=rowCapacity;
        int oldWeight=weights[index]&255;
        // Keep the 8-bit weight plane bounded without changing the accumulated
        // linear-light mean if an unusually compressed warp concentrates samples.
        if(oldWeight+sampleWeight>255) {
            redRows[rowIndex][x]=(redRows[rowIndex][x]+1)>>>1;
            greenRows[rowIndex][x]=(greenRows[rowIndex][x]+1)>>>1;
            blueRows[rowIndex][x]=(blueRows[rowIndex][x]+1)>>>1;
            oldWeight=(oldWeight+1)>>>1;
        }
        redRows[rowIndex][x]+=sampleLinearR*sampleWeight;
        greenRows[rowIndex][x]+=sampleLinearG*sampleWeight;
        blueRows[rowIndex][x]+=sampleLinearB*sampleWeight;
        weights[index]=(byte)(oldWeight+sampleWeight);
    }

    /**
     * Legacy sequential blend retained as a regression reference for tests.
     * Production fusion now accumulates source samples in row-local linear-light
     * sums and performs one sRGB conversion when each output row is flushed.
     */
    static int accumulateLinearChannel(int accumulated,int srgbValue,int sampleWeight) {
        if(accumulated<0 || srgbValue<0 || srgbValue>255 || sampleWeight<0)
            throw new IllegalArgumentException("Invalid linear accumulator input.");
        return accumulated+SRGB_TO_LINEAR_Q16[srgbValue]*sampleWeight;
    }

    static int weightedLinearAverage(int weightedLinearSum,int totalWeight) {
        if(weightedLinearSum<0 || totalWeight<=0 || totalWeight>=WEIGHT_TO_RECIPROCAL_Q24.length)
            throw new IllegalArgumentException("Invalid linear accumulator weight.");
        int inverseWeightQ24=WEIGHT_TO_RECIPROCAL_Q24[totalWeight];
        return (int)(((long)weightedLinearSum*inverseWeightQ24+(1L<<23))>>>24);
    }

    static int encodeLinearChannel(int weightedLinearSum,int totalWeight) {
        int linear=weightedLinearAverage(weightedLinearSum,totalWeight);
        return LINEAR_TO_SRGB[Math.max(0,Math.min(65535,linear))];
    }

    static int weightedAverage(int oldPixel,int sample,int sampleWeight,int totalWeight) {
        if(totalWeight<=0 || sampleWeight<0 || sampleWeight>totalWeight)
            throw new IllegalArgumentException("Invalid linear blend weights.");
        int alphaQ15=(sampleWeight*32768+totalWeight/2)/totalWeight;
        int inverseQ15=32768-alphaQ15;
        int r=weightedChannel((oldPixel>>>16)&255,(sample>>>16)&255,inverseQ15,alphaQ15);
        int g=weightedChannel((oldPixel>>>8)&255,(sample>>>8)&255,inverseQ15,alphaQ15);
        int b=weightedChannel(oldPixel&255,sample&255,inverseQ15,alphaQ15);
        return 0xff000000|(r<<16)|(g<<8)|b;
    }

    private static int weightedChannel(int oldValue,int newValue,int inverseQ15,int alphaQ15) {
        // The weighted sum is bounded by 65535*32768 plus the rounding term,
        // which fits in a signed 32-bit integer.
        int linear=(SRGB_TO_LINEAR_Q16[oldValue]*inverseQ15+
                SRGB_TO_LINEAR_Q16[newValue]*alphaQ15+16384)>>15;
        return LINEAR_TO_SRGB[Math.max(0,Math.min(65535,linear))];
    }

    private static final class Warp {
        final double[][] dx,dy;
        final int width,height;
        Warp(double[][] dx,double[][] dy,int width,int height) {
            this.dx=dx; this.dy=dy; this.width=width; this.height=height;
        }
        double dxAt(double x,double y) { return interpolate(dx,x,y); }
        double dyAt(double x,double y) { return interpolate(dy,x,y); }
        double minimumDy() {
            double value=Double.POSITIVE_INFINITY;
            for(double[] row:dy) for(double v:row) value=Math.min(value,v);
            return value;
        }
        double maximumDy() {
            double value=Double.NEGATIVE_INFINITY;
            for(double[] row:dy) for(double v:row) value=Math.max(value,v);
            return value;
        }
        private double interpolate(double[][] values,double x,double y) {
            double gx=x/(width*0.25)-1.0, gy=y/(height*0.25)-1.0;
            int x0=(int)Math.floor(gx),y0=(int)Math.floor(gy);
            double tx=gx-x0,ty=gy-y0;
            if(x0<0){x0=0;tx=0;} else if(x0>1){x0=1;tx=1;}
            if(y0<0){y0=0;ty=0;} else if(y0>1){y0=1;ty=1;}
            int x1=x0+1,y1=y0+1;
            double top=values[y0][x0]*(1-tx)+values[y0][x1]*tx;
            double bottom=values[y1][x0]*(1-tx)+values[y1][x1]*tx;
            return top*(1-ty)+bottom*ty;
        }
    }

    static final class Result {
        final Bitmap bitmap; final String report; final int fusedFrames;
        Result(Bitmap bitmap,String report,int fusedFrames){this.bitmap=bitmap;this.report=report;this.fusedFrames=fusedFrames;}
    }
    static final class Estimate {
        final double dx,dy,score,peakMargin;
        Estimate(double dx,double dy,double score,double peakMargin){
            this.dx=dx;this.dy=dy;this.score=score;this.peakMargin=peakMargin;
        }
    }
}
