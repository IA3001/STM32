import math

from twin_server.road_network import (
    ROAD_NODES,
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
    assert math.isclose(turning.heading, 0.0, abs_tol=0.2)
    assert route_command(turning, route.points[index])[0] == 30
