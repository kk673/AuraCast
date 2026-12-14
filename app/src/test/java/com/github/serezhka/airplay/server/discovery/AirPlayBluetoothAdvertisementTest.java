package com.github.serezhka.airplay.server.discovery;

import org.junit.Test;

import java.net.Inet4Address;
import java.net.InetAddress;

import static org.junit.Assert.assertArrayEquals;

public class AirPlayBluetoothAdvertisementTest {
    @Test public void encodesIpv4AndControlPortInNetworkOrder() throws Exception {
        var address = (Inet4Address) InetAddress.getByAddress(new byte[]{(byte) 192, 0, 2, 9});
        assertArrayEquals(new byte[]{9, 8, 0x13, 0x30, (byte) 192, 0, 2, 9, 0x1B, 0x58},
                AirPlayBluetoothAdvertisement.airPlayTarget(address, 7000, 0x30));
        assertArrayEquals(new byte[]{9, 8, 0x13, 0x31, (byte) 192, 0, 2, 9, 0x1B, 0x58},
                AirPlayBluetoothAdvertisement.airPlayTarget(address, 7000, 0x31));
    }
}
