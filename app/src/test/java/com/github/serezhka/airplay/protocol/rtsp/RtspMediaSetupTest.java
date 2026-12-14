package com.github.serezhka.airplay.protocol.rtsp;

import com.dd.plist.BinaryPropertyListWriter;
import com.dd.plist.NSDictionary;
import org.junit.Test;

import java.io.ByteArrayInputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class RtspMediaSetupTest {
    @Test
    public void readsOptionalSenderIdentityFromInitialSetup() throws Exception {
        var setup = new RtspMediaSetup();
        var request = new NSDictionary();
        request.put("ekey", new byte[16]);
        request.put("eiv", new byte[16]);
        request.put("deviceID", "AA:BB:CC:DD:EE:FF");
        request.put("name", "My iPad");

        setup.setup(new ByteArrayInputStream(BinaryPropertyListWriter.writeToArray(request)));
        assertEquals("AA:BB:CC:DD:EE:FF", setup.getSenderId());
        assertEquals("My iPad", setup.getSenderName());

        request.remove("deviceID");
        request.remove("name");
        setup.setup(new ByteArrayInputStream(BinaryPropertyListWriter.writeToArray(request)));
        assertNull(setup.getSenderId());
        assertNull(setup.getSenderName());
    }
}
