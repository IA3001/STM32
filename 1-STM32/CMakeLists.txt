cmake_minimum_required(VERSION 3.20)
project(mining_truck_firmware LANGUAGES C CXX ASM)

option(MINING_TRUCK_CAN_SILENT "Use CAN silent mode for capture/diagnostics" OFF)
option(MINING_TRUCK_BENCH_CAN_ACK "Deprecated compatibility alias; normal mode is now the default" OFF)
if(MINING_TRUCK_BENCH_CAN_ACK)
    message(WARNING "MINING_TRUCK_BENCH_CAN_ACK is deprecated; the default firmware already uses CAN_MODE_NORMAL.")
endif()

if(NOT CMAKE_C_COMPILER MATCHES "arm-none-eabi-gcc(\\.exe)?$")
    message(FATAL_ERROR "Select cmake/arm-none-eabi.cmake as the CMake toolchain file.")
endif()

# 使用 STM32CubeF1 v1.8.7 对应的 CMSIS 头文件和驱动版本。
include(FetchContent)
if(POLICY CMP0135)
    cmake_policy(SET CMP0135 NEW)
endif()
FetchContent_Declare(stm32cube_f1
    URL https://codeload.github.com/STMicroelectronics/STM32CubeF1/zip/d12e75247d5bcedc734f829b394517ab4c2726e3
    TLS_VERIFY TRUE
)
FetchContent_Declare(stm32f1_device
    URL https://codeload.github.com/STMicroelectronics/cmsis-device-f1/zip/c8e9a4a4f16b6d2cb2a2083cbe5161025280fb22
    TLS_VERIFY TRUE
)
FetchContent_Declare(stm32f1_hal
    URL https://codeload.github.com/STMicroelectronics/stm32f1xx-hal-driver/zip/fee494a92b5ad331f92ad21f76c66a5cb83773ee
    TLS_VERIFY TRUE
)
FetchContent_MakeAvailable(stm32cube_f1 stm32f1_device stm32f1_hal)

FetchContent_Declare(paho_packet
    URL https://codeload.github.com/eclipse-paho/paho.mqtt.embedded-c/zip/1e7c3371142985a282bc1089ce4385297eb53640
    TLS_VERIFY TRUE
)
# 仅编译当前固件需要的 Paho 客户端报文源码。
FetchContent_GetProperties(paho_packet)
if(NOT paho_packet_POPULATED)
    FetchContent_Populate(paho_packet)
endif()

set(device_templates "${stm32f1_device_SOURCE_DIR}/Source/Templates")
set(hal "${stm32f1_hal_SOURCE_DIR}")
set(mqtt "${paho_packet_SOURCE_DIR}/MQTTPacket/src")
set(linker_script "${CMAKE_CURRENT_SOURCE_DIR}/cmake/stm32f103zet6.ld")

add_executable(mining_truck
    core/can_protocol.cpp
    core/commands.cpp
    core/json.cpp
    core/truck_core.cpp
    src/ambient_light.cpp
    src/beeper.cpp
    src/can_bus.cpp
    src/device_logic.cpp
    src/dht11_sensor.cpp
    src/fan_pwm.cpp
    src/function_lamps.cpp
    src/iotda_link.cpp
    src/iotda_serial.cpp
    src/light_sensor.cpp
    src/main.cpp
    src/motor_drive.cpp
    src/voice_uart.cpp
    src/runtime.c
    "${mqtt}/MQTTConnectClient.c"
    "${mqtt}/MQTTDeserializePublish.c"
    "${mqtt}/MQTTPacket.c"
    "${mqtt}/MQTTSerializePublish.c"
    "${mqtt}/MQTTSubscribeClient.c"
    "${device_templates}/gcc/startup_stm32f103xe.s"
    "${device_templates}/system_stm32f1xx.c"
    "${hal}/Src/stm32f1xx_hal.c"
    "${hal}/Src/stm32f1xx_hal_adc.c"
    "${hal}/Src/stm32f1xx_hal_adc_ex.c"
    "${hal}/Src/stm32f1xx_hal_can.c"
    "${hal}/Src/stm32f1xx_hal_cortex.c"
    "${hal}/Src/stm32f1xx_hal_dma.c"
    "${hal}/Src/stm32f1xx_hal_gpio.c"
    "${hal}/Src/stm32f1xx_hal_rcc.c"
    "${hal}/Src/stm32f1xx_hal_rcc_ex.c"
    "${hal}/Src/stm32f1xx_hal_tim.c"
    "${hal}/Src/stm32f1xx_hal_uart.c"
)
set_target_properties(mining_truck PROPERTIES
    SUFFIX ".elf"
    C_STANDARD 11
    C_STANDARD_REQUIRED YES
    CXX_STANDARD 17
    CXX_STANDARD_REQUIRED YES
    CXX_EXTENSIONS NO
    LINK_DEPENDS "${linker_script}"
)
target_include_directories(mining_truck PRIVATE
    include
    "${mqtt}"
    "${CMAKE_CURRENT_SOURCE_DIR}"
    "${stm32cube_f1_SOURCE_DIR}/Drivers/CMSIS/Include"
    "${stm32f1_device_SOURCE_DIR}/Include"
    "${hal}/Inc"
)
target_compile_definitions(mining_truck PRIVATE STM32F103xE USE_HAL_DRIVER USER_VECT_TAB_ADDRESS)
target_compile_definitions(mining_truck PRIVATE MINING_TRUCK_CAN_SILENT=$<BOOL:${MINING_TRUCK_CAN_SILENT}>)
if(EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/include/deployment_config.local.h")
    target_compile_definitions(mining_truck PRIVATE MINING_TRUCK_DEPLOYMENT_CONFIG="deployment_config.local.h")
endif()
target_compile_options(mining_truck PRIVATE
    -mcpu=cortex-m3 -mthumb -ffunction-sections -fdata-sections
    $<$<COMPILE_LANGUAGE:CXX>:-fno-exceptions;-fno-rtti>
)
target_link_options(mining_truck PRIVATE
    -mcpu=cortex-m3 -mthumb
    -nostartfiles --specs=nano.specs --specs=nosys.specs
    "-T${linker_script}"
    "LINKER:--gc-sections,--print-memory-usage"
    "LINKER:-Map,mining_truck.map"
)
add_custom_command(TARGET mining_truck POST_BUILD
    COMMAND "${CMAKE_OBJCOPY}" -O ihex "$<TARGET_FILE:mining_truck>" mining_truck.hex
    COMMAND "${ARM_SIZE}" "$<TARGET_FILE:mining_truck>"
    BYPRODUCTS mining_truck.hex mining_truck.map
    VERBATIM
)
