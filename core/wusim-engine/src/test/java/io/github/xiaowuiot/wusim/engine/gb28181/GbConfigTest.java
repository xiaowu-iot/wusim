package io.github.xiaowuiot.wusim.engine.gb28181;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class GbConfigTest {

    @Test
    void ipcChannelFollowsDeviceSerial() {
        assertEquals("34020000001310000001", GbConfig.channelId("34020000001320000001", 0));
        assertEquals("34020000001310000002", GbConfig.channelId("34020000001320000001", 1));
    }

    @Test
    void nvrChannelsDoNotCollideWithIpc() {
        assertEquals("34020000001310000101", GbConfig.channelId("34020000001180000001", 0));
        assertEquals("34020000001310000104", GbConfig.channelId("34020000001180000001", 3));
        assertNotEquals(GbConfig.channelId("34020000001320000001", 0), GbConfig.channelId("34020000001180000001", 0));
    }
}
