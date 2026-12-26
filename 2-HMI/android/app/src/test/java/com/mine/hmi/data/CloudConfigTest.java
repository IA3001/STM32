package com.mine.hmi.data;

import static org.junit.Assert.assertEquals;
import org.junit.Test;

public class CloudConfigTest {
    @Test
    public void normalizesFullWidthAddressPunctuationFromTabletKeyboard() {
        assertEquals("http://192.168.1.10:8765",
                CloudConfig.normalizeDispatchUrl(" http：／／192。168。1。10：8765／ "));
    }
}
