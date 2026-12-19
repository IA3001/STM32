#ifndef INC_UNI_CMD_CODE_H_
#define INC_UNI_CMD_CODE_H_

typedef struct {
  uni_u8      cmd_code; /* cmd code fro send base on SUCP */
  const char  *cmd_str; /* action string on UDP */;
} cmd_code_map_t;

const cmd_code_map_t g_cmd_code_arry[] = {
  {0x0, "wakeup_uni"},
  {0x1, "exitUni"},
  {0x2, "ketingon"},
  {0x3, "ketingoff"},
  {0x4, "cantingon"},
  {0x5, "cantingoff"},
  {0x6, "chufangon"},
  {0x7, "chufangoff"},
  {0x8, "dengdaion"},
  {0x9, "dengdaioff"},
  {0xa, "beijingon"},
  {0xb, "beijingoff"},
  {0xc, "fenweion"},
  {0xd, "fenweioff"},
  {0xe, "yangtaion"},
  {0xf, "yangtaioff"},
  {0x10, "fengshanon"},
  {0x11, "fengshanoff"},
  {0x12, "quanbuon"},
  {0x13, "quanbuoff"},
  {0x14, "whoareyou"},
  {0x15, "yijiayi"},
};

#endif
