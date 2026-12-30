cmake_minimum_required(VERSION 3.20)
project(smartmine_core_tests LANGUAGES CXX)

# 宿主机测试入口。根目录的 CMakeLists.txt 只接受 arm-none-eabi-gcc，所以这里单独配置：
# 被测对象是与固件共用的 1-STM32/core 源码，用电脑上的 g++ 编译后交给 CTest 运行。
# 一条命令跑全量：在 1-STM32/ 运行 .\test.ps1。手动等价于
#   cmake -S tests -B build-host -G "MinGW Makefiles"
#   cmake --build build-host
#   ctest --test-dir build-host --output-on-failure

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
if(NOT CMAKE_BUILD_TYPE)
    set(CMAKE_BUILD_TYPE Debug CACHE STRING "Build type" FORCE)
endif()

set(core_dir "${CMAKE_CURRENT_SOURCE_DIR}/../core")
set(core_options "")
if(CMAKE_CXX_COMPILER_ID MATCHES "GNU|Clang")
    # 与固件相同的约束（无异常、无 RTTI），并把警告视为错误。
    list(APPEND core_options -Wall -Wextra -Wpedantic -Werror -fno-exceptions -fno-rtti)
endif()

# 纯核心：编译条件对齐固件（C++17、无异常、无 RTTI）。
add_library(smartmine_core STATIC
    ${core_dir}/can_protocol.cpp
    ${core_dir}/commands.cpp
    ${core_dir}/drive_control.cpp
    ${core_dir}/json.cpp
    ${core_dir}/truck_core.cpp
    ${core_dir}/voice_feedback.cpp
)
target_include_directories(smartmine_core PUBLIC "${CMAKE_CURRENT_SOURCE_DIR}/..")
target_compile_options(smartmine_core PRIVATE ${core_options})

# 测试框架入口与假端口。
add_library(smartmine_test_main STATIC support/test_main.cpp)
target_include_directories(smartmine_test_main PUBLIC "${CMAKE_CURRENT_SOURCE_DIR}/support")
target_link_libraries(smartmine_test_main PUBLIC smartmine_core)

# 外设同步用的纯逻辑（不含 HAL），与固件共用一份源码。
add_library(smartmine_device_logic STATIC
    ${CMAKE_CURRENT_SOURCE_DIR}/../src/device_logic.cpp
)
target_include_directories(smartmine_device_logic PUBLIC "${CMAKE_CURRENT_SOURCE_DIR}/.." "${CMAKE_CURRENT_SOURCE_DIR}/../src")
target_compile_options(smartmine_device_logic PRIVATE ${core_options})

# 每个领域一个可执行文件，对应一条 CTest 用例。
foreach(area IN ITEMS safety_lock edge_rules mqtt_commands drive_control property_report can_frames device_sync voice_feedback)
    add_executable(test_${area} test_${area}.cpp)
    target_link_libraries(test_${area} PRIVATE smartmine_test_main smartmine_device_logic)
    add_test(NAME ${area} COMMAND test_${area})
endforeach()

add_executable(test_motor_drive test_motor_drive.cpp ../src/motor_drive.cpp)
target_link_libraries(test_motor_drive PRIVATE smartmine_test_main smartmine_device_logic)
target_compile_options(test_motor_drive PRIVATE ${core_options})
add_test(NAME motor_drive COMMAND test_motor_drive)

add_executable(test_light_sensor test_light_sensor.cpp ../src/light_sensor.cpp)
target_link_libraries(test_light_sensor PRIVATE smartmine_test_main smartmine_device_logic)
target_compile_options(test_light_sensor PRIVATE ${core_options})
add_test(NAME light_sensor COMMAND test_light_sensor)

add_executable(test_dht11_sensor test_dht11_sensor.cpp ../src/dht11_sensor.cpp)
target_link_libraries(test_dht11_sensor PRIVATE smartmine_test_main smartmine_device_logic)
target_compile_options(test_dht11_sensor PRIVATE ${core_options})
add_test(NAME dht11_sensor COMMAND test_dht11_sensor)

enable_testing()

# 用已取得的固件 Paho 源跑真实报文及异步串口测试。宿主机配置不会联网。
set(SMARTMINE_TEST_PAHO_SOURCE_DIR "" CACHE PATH "Local pinned Paho checkout for the firmware MQTT test")
if(SMARTMINE_TEST_PAHO_SOURCE_DIR)
    enable_language(C)
    set(mqtt "${SMARTMINE_TEST_PAHO_SOURCE_DIR}/MQTTPacket/src")
    add_library(smartmine_test_paho STATIC
        "${mqtt}/MQTTConnectClient.c"
        "${mqtt}/MQTTDeserializePublish.c"
        "${mqtt}/MQTTPacket.c"
        "${mqtt}/MQTTSerializePublish.c"
        "${mqtt}/MQTTSubscribeClient.c"
    )
    target_include_directories(smartmine_test_paho PUBLIC "${mqtt}")
    add_executable(test_iotda_link test_iotda_link.cpp ../src/iotda_link.cpp)
    target_compile_definitions(test_iotda_link PRIVATE MINING_TRUCK_DEPLOYMENT_CONFIG="deployment_config.fixture.h")
    target_compile_options(test_iotda_link PRIVATE ${core_options})
    target_link_libraries(test_iotda_link PRIVATE smartmine_test_main smartmine_device_logic smartmine_test_paho)
    add_test(NAME iotda_link COMMAND test_iotda_link)
endif()
