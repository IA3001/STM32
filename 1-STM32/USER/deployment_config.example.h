#ifndef DEPLOYMENT_CONFIG_H
#define DEPLOYMENT_CONFIG_H

/* Copy to deployment_config.local.h and fill in this board's values. */
#define DEPLOY_WIFI_SSID        ""
#define DEPLOY_WIFI_PASSWORD    ""

/* Device-side TCP MQTT endpoint. Use a DNS name or IPv4 without a scheme. */
#define DEPLOY_MQTT_HOST        ""
#define DEPLOY_MQTT_PORT        1883

/* Use the complete IoTDA device ID and its matching MQTT credentials. */
#define DEPLOY_IOTDA_DEVICE_ID  ""
#define DEPLOY_MQTT_CLIENT_ID   ""
#define DEPLOY_MQTT_PASSWORD    ""

#endif
