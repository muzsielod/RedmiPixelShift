package io.github.muzsielod.redmipixelshift;

import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class JpegSuperResolutionTest {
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
