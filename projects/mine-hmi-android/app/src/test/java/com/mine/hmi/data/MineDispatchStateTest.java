package com.mine.hmi.data;
import static org.junit.Assert.*;
import org.junit.Test;
public class MineDispatchStateTest {
    @Test
    public void picksPreferredVehicleAndBlocksDepartureWhenLaneOccupied() throws Exception {
        String json = "{\"revision\":12,\"closedRoadIds\":[\"fork-main\"],"
                + "\"lane\":{\"occupied\":true,\"kind\":\"pedestrian\"},"
                + "\"helmet\":{\"verdict\":\"SUSPECTED_NO_HELMET\",\"source\":\"test_fixture\"},"
                + "\"vehicles\":[{\"id\":\"TRUCK-01\",\"kind\":\"physical\",\"phase\":\"IDLE\"},"
                + "{\"id\":\"SIM-02\",\"kind\":\"simulated\",\"phase\":\"WAIT_DRIVER\",\"reason\":\"等司机\"}]}";
        MineDispatchState s = MineDispatchState.parse(json, "SIM-02");
        assertEquals("SIM-02", s.selectedVehicleId);
        assertEquals("待确认发车", s.phaseLabel());
        assertEquals(1, s.closedRoadCount);
        assertFalse(s.canConfirmDeparture());
    }
    @Test
    public void allowsDepartureOnlyWhenWaitingAndLaneClear() throws Exception {
        String json = "{\"lane\":{\"occupied\":false},"
                + "\"vehicles\":[{\"id\":\"TRUCK-01\",\"kind\":\"physical\",\"phase\":\"WAIT_DRIVER\",\"reason\":\"通道清空\"}]}";
        MineDispatchState s = MineDispatchState.parse(json, "TRUCK-01");
        assertTrue(s.canConfirmDeparture());
        assertEquals("TRUCK-01", s.selectedVehicleId);
    }
}
