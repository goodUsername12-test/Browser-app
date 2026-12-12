package com.fable.browser.util;

import org.junit.Test;
import static org.junit.Assert.*;

public final class PocoBrowserPolicyTest {
    @Test public void exactHostOnly() {
        assertTrue(HttpAuthority.samePlainHost("https://bloxd.io", "bloxd.io"));
        assertTrue(HttpAuthority.samePlainHost("https://bloxd.io/a.svg?v=4", "bloxd.io"));
        assertTrue(HttpAuthority.samePlainHost("http://bloxd.io?x=1", "bloxd.io"));
        for (String candidate : new String[] {"https://bloxd.io.example.org/a", "https://bloxd.io@other.test/",
                "https://bloxd.io:8443", "http://cdn.bloxd.io/", "https://bloxd.io%2Fhost", "file:///bloxd.io",
                "HTTPS://BLOXD.IO/", "https://bloxd.io\\other.test", "blob:https://bloxd.io/", "about:blank"}) {
            assertFalse(HttpAuthority.samePlainHost(candidate, "bloxd.io"));
        }
        assertFalse(HttpAuthority.samePlainHost("https://bloxd.io", null));
        assertFalse(HttpAuthority.samePlainHost("https://bloxd.io", ""));
    }

    @Test public void displayVotesRespectSavingHeatResolutionAndCap() {
        assertEquals(120, DisplayPacing.requestedHz(true,false,false,120,true,true,0));
        assertEquals(90, DisplayPacing.requestedHz(true,false,false,120,true,true,2));
        assertEquals(60, DisplayPacing.requestedHz(true,false,false,120,true,true,3));
        assertEquals(60, DisplayPacing.requestedHz(true,true,false,120,false,false,0));
        assertEquals(60, DisplayPacing.requestedHz(false,false,false,120,true,true,0));
        assertEquals(60, DisplayPacing.requestedHz(true,false,true,120,true,true,0));
        assertEquals(90, DisplayPacing.requestedHz(true,false,false,90,false,false,0));
        assertEquals(0f, DisplayPacing.consider(0,720,1640,120,1080,2400,120), 0f);
        assertEquals(60f, DisplayPacing.consider(60,720,1640,90,720,1640,120), 0f);
        assertEquals(89.9f, DisplayPacing.consider(60,720,1640,90,720,1640,89.9f), 0f);
        assertEquals(60f, DisplayPacing.consider(60,720,1640,90,720,1640,Float.NaN), 0f);
        assertEquals(17_500_000L, DisplayPacing.lateFrameNs(60));
        assertEquals(8_750_000L, DisplayPacing.lateFrameNs(120));
        assertEquals(17_500_000L, DisplayPacing.lateFrameNs(Float.NaN));
    }
}
