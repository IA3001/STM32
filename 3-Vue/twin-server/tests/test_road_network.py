import math

from twin_server.road_network import (
    ROAD_NODES,
    RoutePose,
    START_POSE,
    plan_route,
    route_command,
    step_route,
)


def test_route_uses_the_mine_road_graph_and_reaches_load_zone():
    route = plan_route(START_POSE, "LOAD_ZONE")
    assert route.points[-1] == ROAD_NODES["LOAD_ZONE"]
    assert ROAD_NODES["WEST_SOUTH"] in route.points
    assert route.total_distance > 30


def test_route_turns_in_place_before_a_right_angle_segment():
    route = plan_route(START_POSE, "LOAD_ZONE")
    _, _, _, command = step_route(START_POSE, route, 1, 0.1)
    assert command[0] == 0
    assert abs(command[1]) == 45

    turning = START_POSE
    index = 1
    for _ in range(10):
        turning, index, _, _ = step_route(turning, route, index, 0.5)
        if index >= 2:
            break
    # Reaching a corner keeps the incoming heading. The next command performs
    # the 90-degree alignment in place instead of teleporting orientation.
    assert math.isclose(turning.heading, math.pi / 2, abs_tol=0.3)
    throttle, steer, turning_in_place = route_command(turning, route.points[index])
    assert throttle == 0
    assert abs(steer) == 45
    assert turning_in_place


def test_map_route_can_visit_tunnel_ramp_and_dump_in_sequence():
    load = plan_route(START_POSE, "LOAD_ZONE")
    dark = plan_route(RoutePose(load.points[-1].x, load.points[-1].z, 0), "DARK_ZONE")
    ramp = plan_route(RoutePose(dark.points[-1].x, dark.points[-1].z, 0), "RAMP_ZONE")
    dump = plan_route(RoutePose(ramp.points[-1].x, ramp.points[-1].z, 0), "DUMP_ZONE")

    assert load.points[-1] == ROAD_NODES["LOAD_ZONE"]
    assert dark.points[-1] == ROAD_NODES["DARK_ZONE"]
    assert ramp.points[-1] == ROAD_NODES["RAMP_ZONE"]
    assert dump.points[-1] == ROAD_NODES["DUMP_ZONE"]
    assert ROAD_NODES["EAST_SOUTH"] in dark.points
    assert ROAD_NODES["DARK_ZONE"] in ramp.points
    assert ROAD_NODES["WEST_SOUTH"] in dump.points
