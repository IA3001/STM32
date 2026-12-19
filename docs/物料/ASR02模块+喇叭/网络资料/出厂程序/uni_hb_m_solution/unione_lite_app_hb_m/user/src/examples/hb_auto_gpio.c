#include "user_config.h"
#include "user_event.h"
#include "user_gpio.h"
#include "user_player.h"
#include "user_pwm.h"
#include "user_timer.h"
#include "user_uart.h"

#define TAG "auto_gpio"

#define UART_SEND_MAX      16

typedef struct {
  char  data[UART_SEND_MAX];
  int   len;
}uart_data_t;

const uart_data_t g_uart_buf[] = {
};

static void _custom_setting_cb(USER_EVENT_TYPE event,
                               user_event_context_t *context) {
  event_custom_setting_t *setting = NULL;
  if (context) {
    setting = &context->custom_setting;
    LOGT(TAG, "user command: %s", setting->cmd);
    if (0 == uni_strcmp(setting->cmd, "ketingon")) {
      user_gpio_set_value(GPIO_NUM_A25, 1);
    } else if (0 == uni_strcmp(setting->cmd, "ketingoff")) {
      user_gpio_set_value(GPIO_NUM_A25, 0);
    } else if (0 == uni_strcmp(setting->cmd, "cantingon")) {
      user_gpio_set_value(GPIO_NUM_A26, 1);
    } else if (0 == uni_strcmp(setting->cmd, "cantingoff")) {
      user_gpio_set_value(GPIO_NUM_A26, 0);
    } else if (0 == uni_strcmp(setting->cmd, "chufangon")) {
      user_gpio_set_value(GPIO_NUM_A27, 1);
    } else if (0 == uni_strcmp(setting->cmd, "chufangoff")) {
      user_gpio_set_value(GPIO_NUM_A27, 0);
    } else if (0 == uni_strcmp(setting->cmd, "dengdaion")) {
      user_gpio_set_value(GPIO_NUM_B3, 1);
    } else if (0 == uni_strcmp(setting->cmd, "dengdaioff")) {
      user_gpio_set_value(GPIO_NUM_B3, 0);
    } else if (0 == uni_strcmp(setting->cmd, "beijingon")) {
      user_gpio_set_value(GPIO_NUM_B7, 1);
    } else if (0 == uni_strcmp(setting->cmd, "beijingoff")) {
      user_gpio_set_value(GPIO_NUM_B7, 0);
    } else if (0 == uni_strcmp(setting->cmd, "fenweion")) {
      user_gpio_set_value(GPIO_NUM_B6, 1);
    } else if (0 == uni_strcmp(setting->cmd, "fenweioff")) {
      user_gpio_set_value(GPIO_NUM_B6, 0);
    } else if (0 == uni_strcmp(setting->cmd, "yangtaion")) {
      user_gpio_set_value(GPIO_NUM_B2, 1);
    } else if (0 == uni_strcmp(setting->cmd, "yangtaioff")) {
      user_gpio_set_value(GPIO_NUM_B2, 0);
    } else if (0 == uni_strcmp(setting->cmd, "fengshanon")) {
      user_gpio_set_value(GPIO_NUM_B1, 1);
    } else if (0 == uni_strcmp(setting->cmd, "fengshanoff")) {
      user_gpio_set_value(GPIO_NUM_B1, 0);
    } else if (0 == uni_strcmp(setting->cmd, "quanbuon")) {
      user_gpio_set_value(GPIO_NUM_A25, 1);
      user_gpio_set_value(GPIO_NUM_A26, 1);
      user_gpio_set_value(GPIO_NUM_A27, 1);
      user_gpio_set_value(GPIO_NUM_B3, 1);
      user_gpio_set_value(GPIO_NUM_B7, 1);
      user_gpio_set_value(GPIO_NUM_B6, 1);
      user_gpio_set_value(GPIO_NUM_B2, 1);
      user_gpio_set_value(GPIO_NUM_B1, 1);
    } else if (0 == uni_strcmp(setting->cmd, "quanbuoff")) {
      user_gpio_set_value(GPIO_NUM_A25, 0);
      user_gpio_set_value(GPIO_NUM_A26, 0);
      user_gpio_set_value(GPIO_NUM_A27, 0);
      user_gpio_set_value(GPIO_NUM_B3, 0);
      user_gpio_set_value(GPIO_NUM_B7, 0);
      user_gpio_set_value(GPIO_NUM_B6, 0);
      user_gpio_set_value(GPIO_NUM_B2, 0);
      user_gpio_set_value(GPIO_NUM_B1, 0);
    } else {
      LOGT(TAG, "Unconcerned command: %s", setting->cmd);
    }
    user_player_reply_list_random(setting->reply_files);
  }
}

static void _register_event_callback(void) {
  user_event_subscribe_event(USER_CUSTOM_SETTING, _custom_setting_cb);
}

int hb_auto_gpio(void) {
  user_gpio_init();
  user_gpio_set_mode(GPIO_NUM_B0, GPIO_MODE_OUT);
  user_gpio_set_value(GPIO_NUM_B0, 0);
  user_gpio_set_mode(GPIO_NUM_B1, GPIO_MODE_OUT);
  user_gpio_set_value(GPIO_NUM_B1, 0);
  user_gpio_set_mode(GPIO_NUM_A25, GPIO_MODE_OUT);
  user_gpio_set_value(GPIO_NUM_A25, 0);
  user_gpio_set_mode(GPIO_NUM_A26, GPIO_MODE_OUT);
  user_gpio_set_value(GPIO_NUM_A26, 0);
  user_gpio_set_mode(GPIO_NUM_A27, GPIO_MODE_OUT);
  user_gpio_set_value(GPIO_NUM_A27, 0);
  user_gpio_set_mode(GPIO_NUM_A28, GPIO_MODE_OUT);
  user_gpio_set_value(GPIO_NUM_A28, 0);
  user_gpio_set_mode(GPIO_NUM_B6, GPIO_MODE_OUT);
  user_gpio_set_value(GPIO_NUM_B6, 0);
  user_gpio_set_mode(GPIO_NUM_B7, GPIO_MODE_OUT);
  user_gpio_set_value(GPIO_NUM_B7, 0);
  user_gpio_set_mode(GPIO_NUM_B2, GPIO_MODE_OUT);
  user_gpio_set_value(GPIO_NUM_B2, 0);
  user_gpio_set_mode(GPIO_NUM_B3, GPIO_MODE_OUT);
  user_gpio_set_value(GPIO_NUM_B3, 0);
  _register_event_callback();
  return 0;
}

