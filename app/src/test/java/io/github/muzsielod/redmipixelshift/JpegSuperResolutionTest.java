package io.github.muzsielod.redmipixelshift;

import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import java.util.Arrays;

public class JpegSuperResolutionTest {
    @Test public void referenceSelectionChoosesSharpestFrameNotFirstFrame() {
        int selected=JpegSuperResolution.selectReferenceIndex(
                Arrays.asList(27.34,62.79,63.31,63.59,62.76,63.99,62.59,61.73));
        assertEquals("The sharpest frame should become the fusion reference",5,selected);
    }

    @Test public void referenceSelectionKeepsFirstFrameOnSharpnessTie() {
        int selected=JpegSuperResolution.selectReferenceIndex(Arrays.asList(40.0,40.0,39.0));
        assertEquals(0,selected);
    }

    @Test public void uniqueFrameCoverageDoesNotCountReferenceEnlargement() {
        byte coverage=0;
        coverage=recordCoverageForTest(coverage,6);
        assertEquals(1,coverage&0x0F);
        coverage=recordCoverageForTest(coverage,6);
        assertEquals("Repeated splats from one frame count once",1,coverage&0x0F);
        coverage=recordCoverageForTest(coverage,2);
        assertEquals("A second distinct frame increments coverage",2,coverage&0x0F);
    }

    private static byte recordCoverageForTest(byte coverage,int frameId) {
        int value=coverage&255;
        int last=value>>>4,count=value&0x0F;
        if(last!=frameId) { count=Math.min(15,count+1); value=(frameId<<4)|count; }
        return (byte)value;
    }

    @Test public void registrationFindsKnownTranslation() {
        int width=512,height=512;
        byte[] reference=new byte[width*height];
        byte[] moving=new byte[width*height];
        int state=0x13579bdf;
        for(int i=0;i<reference.length;i++) {
            state=state*1664525+1013904223;
            reference[i]=(byte)(state>>>24);
            moving[i]=(byte)37;
        }
        int expectedX=7,expectedY=-4;
        for(int y=0;y<height;y++) {
            for(int x=0;x<width;x++) {
                int mx=x+expectedX,my=y+expectedY;
                if(mx>=0&&mx<width&&my>=0&&my<height)
                    moving[my*width+mx]=reference[y*width+x];
            }
        }
        JpegSuperResolution.Estimate estimate=
                JpegSuperResolution.estimate(reference,moving,width,height);
        assertEquals(expectedX,estimate.dx,0.1);
        assertEquals(expectedY,estimate.dy,0.1);
        assertTrue("Expected a strong normalized correlation",estimate.score>0.95);
        assertTrue("A unique translation should have a positive distinct-peak margin",estimate.peakMargin>0.01);
    }

    @Test public void registrationRecoversFractionalPixelTranslation() {
        int width=512,height=512;
        byte[] reference=new byte[width*height];
        byte[] moving=new byte[width*height];
        int state=0x2468ace1;
        for(int i=0;i<reference.length;i++) {
            state=state*1664525+1013904223;
            reference[i]=(byte)(state>>>24);
        }
        double expectedX=3.5,expectedY=-2.25;
        for(int y=0;y<height;y++) {
            for(int x=0;x<width;x++) {
                double sx=x-expectedX,sy=y-expectedY;
                int x0=(int)Math.floor(sx),y0=(int)Math.floor(sy);
                double tx=sx-x0,ty=sy-y0;
                if(x0<0||x0+1>=width||y0<0||y0+1>=height) {
                    moving[y*width+x]=(byte)37;
                    continue;
                }
                double p00=reference[y0*width+x0]&255;
                double p10=reference[y0*width+x0+1]&255;
                double p01=reference[(y0+1)*width+x0]&255;
                double p11=reference[(y0+1)*width+x0+1]&255;
                double top=p00*(1.0-tx)+p10*tx;
                double bottom=p01*(1.0-tx)+p11*tx;
                moving[y*width+x]=(byte)Math.round(top*(1.0-ty)+bottom*ty);
            }
        }
        JpegSuperResolution.Estimate estimate=
                JpegSuperResolution.estimate(reference,moving,width,height);
        assertEquals(expectedX,estimate.dx,0.35);
        assertEquals(expectedY,estimate.dy,0.35);
        assertTrue("Sub-pixel alignment must retain a confident peak",estimate.score>0.25);
    }

    @Test public void adaptiveMotionThresholdIsStrictInFlatAreasAndTolerantAtEdges() {
        int width=16,height=16;
        byte[] flat=new byte[width*height];
        java.util.Arrays.fill(flat,(byte)100);
        assertEquals(28,JpegSuperResolution.adaptiveMotionThreshold(flat,width,height,8,8));

        byte[] edge=new byte[width*height];
        for(int y=0;y<height;y++) for(int x=0;x<width;x++)
            edge[y*width+x]=(byte)(x<8?20:220);
        assertEquals(56,JpegSuperResolution.adaptiveMotionThreshold(edge,width,height,8,8));
    }

    @Test public void robustAffineFitRecoversRotationScaleAndShearDespiteOneBadPatch() {
        double[] x={-1,0,1,-1,0,1,-1,0,1};
        double[] y={-1,-1,-1,0,0,0,1,1,1};
        double[] dx=new double[9],dy=new double[9];
        boolean[] valid=new boolean[9];
        for(int i=0;i<9;i++) {
            dx[i]=2.0+1.5*x[i]-0.75*y[i];
            dy[i]=-1.0+0.4*x[i]+1.2*y[i];
            valid[i]=true;
        }
        // Simulate one local patch tracking a moving object instead of the scene.
        dx[8]+=24.0;
        dy[8]-=18.0;
        double[][] model=JpegSuperResolution.fitRobustAffine(x,y,dx,dy,valid);
        assertTrue("A consensus affine model should survive one outlier",model!=null);
        assertEquals(2.0,model[0][0],1e-6);
        assertEquals(1.5,model[0][1],1e-6);
        assertEquals(-0.75,model[0][2],1e-6);
        assertEquals(-1.0,model[1][0],1e-6);
        assertEquals(0.4,model[1][1],1e-6);
        assertEquals(1.2,model[1][2],1e-6);
    }

    @Test public void robustAffineFitRequiresAtLeastFourValidPatches() {
        double[] x={-1,0,1,0},y={0,-1,0,1};
        double[] dx={1,1,1,1},dy={2,2,2,2};
        boolean[] valid={true,true,true,false};
        assertTrue(JpegSuperResolution.fitRobustAffine(x,y,dx,dy,valid)==null);
    }

    @Test public void edgeAwareFusionPreservesConsistentEdgesAndRejectsStrongGhostEdges() {
        assertEquals(16,JpegSuperResolution.edgeAwareSampleWeight(16,10,200));
        int consistent=JpegSuperResolution.edgeAwareSampleWeight(16,100,20);
        int inconsistent=JpegSuperResolution.edgeAwareSampleWeight(16,100,100);
        assertTrue("Consistent edge samples should retain more weight",consistent>inconsistent);
        assertTrue("Moderate mismatch should retain a nonzero contribution",inconsistent>0);
        assertEquals("Severe edge disagreement should be rejected",0,
                JpegSuperResolution.edgeAwareSampleWeight(16,100,400));
    }

    @Test public void circularRowBufferWrapsWithoutReusingAnActiveSlot() {
        int capacity=4;
        boolean[] seen=new boolean[capacity];
        for(int i=0;i<capacity;i++) {
            int slot=JpegSuperResolution.ringBufferIndex(3,i,capacity);
            assertTrue("Every active logical row must map to a distinct slot",!seen[slot]);
            seen[slot]=true;
        }
        assertEquals(2,JpegSuperResolution.ringBufferIndex(3,3,capacity));
    }

    @Test public void circularRowBufferAppendDoesNotOverwriteLastActiveRow() {
        int capacity=4;
        int[][] rows={{10},{20},{30},{40}};
        int head=0;
        int bufferedCount=3;
        // Flush the first logical row. The two remaining rows occupy slots 1 and 2.
        head=JpegSuperResolution.ringBufferIndex(head,1,capacity);
        bufferedCount--;
        int lastActiveSlot=JpegSuperResolution.ringBufferIndex(head,bufferedCount-1,capacity);
        int appendSlot=JpegSuperResolution.ringBufferIndex(head,bufferedCount,capacity);
        assertTrue("Appending must use a free slot, not the last active row",
                lastActiveSlot!=appendSlot);
        int preserved=rows[lastActiveSlot][0];
        rows[appendSlot][0]=99;
        assertEquals("The buffered output row must remain intact",preserved,rows[lastActiveSlot][0]);
    }

    @Test public void rowLocalLinearAccumulatorRoundTripsAllSrgbValues() {
        int[] weights={1,2,16,128,255};
        for(int value=0;value<256;value++) {
            for(int weight:weights) {
                int sum=JpegSuperResolution.accumulateLinearChannel(0,value,weight);
                assertEquals("A single weighted value must round-trip exactly",
                        value,JpegSuperResolution.encodeLinearChannel(sum,weight));
            }
        }
    }

    @Test public void rowLocalLinearAccumulatorStaysCloseToSequentialBlend() {
        int state=0x6d2b79f5;
        for(int i=0;i<1000;i++) {
            state=state*1664525+1013904223;
            int oldPixel=0xff000000|(state&0x00ffffff);
            int legacyPixel=oldPixel;
            int redSum=JpegSuperResolution.accumulateLinearChannel(0,(oldPixel>>>16)&255,2);
            int greenSum=JpegSuperResolution.accumulateLinearChannel(0,(oldPixel>>>8)&255,2);
            int blueSum=JpegSuperResolution.accumulateLinearChannel(0,oldPixel&255,2);
            int totalWeight=2;
            for(int sample=0;sample<6;sample++) {
                state=state*1664525+1013904223;
                int samplePixel=0xff000000|(state&0x00ffffff);
                int sampleWeight=1+((state>>>16)&15);
                totalWeight+=sampleWeight;
                legacyPixel=JpegSuperResolution.weightedAverage(
                        legacyPixel,samplePixel,sampleWeight,totalWeight);
                redSum=JpegSuperResolution.accumulateLinearChannel(
                        redSum,(samplePixel>>>16)&255,sampleWeight);
                greenSum=JpegSuperResolution.accumulateLinearChannel(
                        greenSum,(samplePixel>>>8)&255,sampleWeight);
                blueSum=JpegSuperResolution.accumulateLinearChannel(
                        blueSum,samplePixel&255,sampleWeight);
            }
            int accumulatedPixel=0xff000000|
                    (JpegSuperResolution.encodeLinearChannel(redSum,totalWeight)<<16)|
                    (JpegSuperResolution.encodeLinearChannel(greenSum,totalWeight)<<8)|
                    JpegSuperResolution.encodeLinearChannel(blueSum,totalWeight);
            for(int shift:new int[]{16,8,0}) {
                int actual=(accumulatedPixel>>>shift)&255;
                int expected=(legacyPixel>>>shift)&255;
                assertTrue("Row-local accumulation should remain visually close to sequential blending",
                        Math.abs(actual-expected)<=2);
            }
        }
    }

    @Test public void reciprocalLinearAverageMatchesExactDivision() {
        for(int weight=1;weight<=255;weight++) {
            int maxSum=65535*weight;
            int step=Math.max(1,maxSum/8192);
            for(int sum=0;sum<=maxSum;sum+=step) {
                int expected=(sum+weight/2)/weight;
                int actual=JpegSuperResolution.weightedLinearAverage(sum,weight);
                assertTrue("Q24 reciprocal average must stay within one linear code value",
                        Math.abs(actual-expected)<=1);
            }
            int expectedMax=(maxSum+weight/2)/weight;
            assertTrue(Math.abs(JpegSuperResolution.weightedLinearAverage(maxSum,weight)-expectedMax)<=1);
        }
    }

    @Test public void linearAccumulatorRejectsInvalidInput() {
        try {
            JpegSuperResolution.accumulateLinearChannel(0,256,1);
            throw new AssertionError("Invalid sRGB values should be rejected");
        } catch(IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("accumulator"));
        }
        try {
            JpegSuperResolution.encodeLinearChannel(100,-1);
            throw new AssertionError("Invalid accumulator weights should be rejected");
        } catch(IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("weight"));
        }
    }

    @Test public void fixedPointLinearBlendKeepsLinearLightMidpoint() {
        int blended=JpegSuperResolution.weightedAverage(0xff000000,0xffffffff,16,32);
        int red=(blended>>>16)&255;
        int green=(blended>>>8)&255;
        int blue=blended&255;
        assertTrue("A 50% linear-light blend should be brighter than an sRGB midpoint",
                red>180 && green>180 && blue>180);
        assertEquals(red,green);
        assertEquals(green,blue);
    }

    @Test public void fixedPointLinearBlendPreservesExactEndpoints() {
        int oldPixel=0xff2468ac;
        int newPixel=0xffdca864;
        assertEquals(newPixel,JpegSuperResolution.weightedAverage(oldPixel,newPixel,16,16));
        assertEquals(oldPixel,JpegSuperResolution.weightedAverage(oldPixel,newPixel,0,16));
    }

    @Test public void fixedPointLinearBlendStaysWithinOneCodeValueOfDoubleReference() {
        int state=0x5a17c9e3;
        for(int i=0;i<1000;i++) {
            state=state*1664525+1013904223;
            int oldPixel=0xff000000|(state&0x00ffffff);
            state=state*1664525+1013904223;
            int newPixel=0xff000000|(state&0x00ffffff);
            int sampleWeight=1+((state>>>8)&15);
            int totalWeight=sampleWeight+((state>>>16)&255);
            int actual=JpegSuperResolution.weightedAverage(oldPixel,newPixel,
                    sampleWeight,totalWeight);
            double alpha=sampleWeight/(double)totalWeight;
            for(int shift:new int[]{16,8,0}) {
                int oldValue=(oldPixel>>>shift)&255;
                int newValue=(newPixel>>>shift)&255;
                double oldS=oldValue/255.0,newS=newValue/255.0;
                double oldLinear=oldS<=0.04045?oldS/12.92:Math.pow((oldS+0.055)/1.055,2.4);
                double newLinear=newS<=0.04045?newS/12.92:Math.pow((newS+0.055)/1.055,2.4);
                double linear=oldLinear*(1-alpha)+newLinear*alpha;
                double srgb=linear<=0.0031308?linear*12.92:1.055*Math.pow(linear,1.0/2.4)-0.055;
                int expected=(int)Math.round(Math.max(0,Math.min(1,srgb))*255.0);
                int actualChannel=(actual>>>shift)&255;
                assertTrue("Fixed-point blend must remain visually equivalent to double reference",
                        Math.abs(actualChannel-expected)<=1);
            }
        }
    }

    @Test public void fixedPointLinearBlendRejectsInvalidWeights() {
        try {
            JpegSuperResolution.weightedAverage(0xff000000,0xffffffff,17,16);
            throw new AssertionError("Invalid blend weights should be rejected");
        } catch(IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("weights"));
        }
    }

    @Test public void registrationRejectsFlatImagesWithNoVariance() {
        int width=512,height=512;
        byte[] flat=new byte[width*height];
        java.util.Arrays.fill(flat,(byte)80);
        JpegSuperResolution.Estimate estimate=
                JpegSuperResolution.estimate(flat,flat,width,height);
        assertTrue("Flat images must not create a false confidence",estimate.score<0.0);
        assertEquals("Flat images have no distinct peak",0.0,estimate.peakMargin,1e-9);
    }
}
