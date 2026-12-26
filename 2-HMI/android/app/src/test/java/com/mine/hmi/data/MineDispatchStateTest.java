package com.mine.hmi.data;

import static org.junit.Assert.*;
import org.junit.Test;

public class MineDispatchStateTest {
    private static String state(String firstLane) {
        return """
                {
                  "source": "android_camera",
                  "cars": [
                    {"vehicle_id": "TRUCK-01", "task_id": "H-002"},
                    {"vehicle_id": "SIM-02", "task_id": "H-001"}
                  ],
                  "tasks": {
                    "H-001": {"task_id": "H-001", "vehicle_id": "SIM-02", "phase": "WAIT_DRIVER",
                              "check_id": "run-H-001", "departure_area_clear": %s,
                              "last_sample": 4, "ppe_result": "SUSPECTED_NO_HELMET"},
                    "H-002": {"task_id": "H-002", "vehicle_id": "TRUCK-01", "phase": "HAULING",
                              "check_id": "run-H-002", "departure_area_clear": true,
                              "last_sample": 8, "ppe_result": "WORN"}
                  },
                  "closed": ["MAIN"]
                }
                """.formatted(firstLane);
    }

    @Test
    public void selectsTheConfiguredVehicleAndItsActiveCheck() throws Exception {
        MineDispatchState s = MineDispatchState.parse(state("true"), "SIM-02");
        assertTrue(s.vehicleFound);
        assertEquals("SIM-02", s.vehicleId);
        assertEquals("H-001", s.taskId);
        assertEquals("run-H-001", s.checkId);
        assertEquals("待确认发车", s.phaseLabel());
        assertEquals(1, s.closedRoadCount);
        assertEquals(4, s.lastSample);
        assertEquals("SUSPECTED_NO_HELMET", s.helmetVerdict);
        assertEquals("android_camera", s.helmetSource);
        assertTrue(s.canConfirmDeparture());
    }

    @Test
    public void requiresAnExplicitlyClearedLaneForDeparture() throws Exception {
        assertFalse(MineDispatchState.parse(state("null"), "SIM-02").canConfirmDeparture());
        assertFalse(MineDispatchState.parse(state("false"), "SIM-02").canConfirmDeparture());
        MineDispatchState hauling = MineDispatchState.parse(state("true"), "TRUCK-01");
        assertFalse(hauling.canConfirmDeparture());
        assertTrue(hauling.helmetVerdict.isEmpty());
    }

    @Test
    public void unknownVehicleDoesNotFallBackToAnotherTruck() throws Exception {
        MineDispatchState missing = MineDispatchState.parse(state("true"), "TRUCK-03");
        assertFalse(missing.vehicleFound);
        assertFalse(missing.isWaitingForDriver());
        assertTrue(missing.taskId.isEmpty());
    }
}
