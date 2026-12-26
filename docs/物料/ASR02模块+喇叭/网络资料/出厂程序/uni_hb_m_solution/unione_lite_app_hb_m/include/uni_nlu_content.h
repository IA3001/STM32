#ifndef INC_UNI_NLU_CONTENT_H_
#define INC_UNI_NLU_CONTENT_H_

typedef struct {
  uni_u32 key_word_hash_code; /* 存放识别词汇对应的hashcode */
  uni_u8  nlu_content_str_index; /* 存放nlu映射表中的索引，实现多个识别词汇可对应同一个nlu，暂支持256条，如果不够换u16 */
  char    *hash_collision_orginal_str /* 类似Java String equal，当hash发生碰撞时，赋值为识别词汇，否则设置为NULL */;
} uni_nlu_content_mapping_t;

enum {
  eCMD_wakeup_uni,
  eCMD_exitUni,
  eCMD_ketingon,
  eCMD_ketingoff,
  eCMD_cantingon,
  eCMD_cantingoff,
  eCMD_chufangon,
  eCMD_chufangoff,
  eCMD_dengdaion,
  eCMD_dengdaioff,
  eCMD_beijingon,
  eCMD_beijingoff,
  eCMD_fenweion,
  eCMD_fenweioff,
  eCMD_yangtaion,
  eCMD_yangtaioff,
  eCMD_fengshanon,
  eCMD_fengshanoff,
  eCMD_quanbuon,
  eCMD_quanbuoff,
  eCMD_whoareyou,
  eCMD_yijiayi,
};

const char* const g_nlu_content_str[] = {
[eCMD_wakeup_uni] = "{\"asr\":\"小鹿小鹿\",\"cmd\":\"wakeup_uni\",\"pcm\":\"[103, 104, 105]\"}",
[eCMD_exitUni] = "{\"asr\":\"退下吧\",\"cmd\":\"exitUni\",\"pcm\":\"[107]\"}",
[eCMD_ketingon] = "{\"asr\":\"打开客厅灯\",\"cmd\":\"ketingon\",\"pcm\":\"[109]\"}",
[eCMD_ketingoff] = "{\"asr\":\"关闭客厅灯\",\"cmd\":\"ketingoff\",\"pcm\":\"[110]\"}",
[eCMD_cantingon] = "{\"asr\":\"打开餐厅灯\",\"cmd\":\"cantingon\",\"pcm\":\"[111]\"}",
[eCMD_cantingoff] = "{\"asr\":\"关闭餐厅灯\",\"cmd\":\"cantingoff\",\"pcm\":\"[112]\"}",
[eCMD_chufangon] = "{\"asr\":\"打开厨房灯\",\"cmd\":\"chufangon\",\"pcm\":\"[113]\"}",
[eCMD_chufangoff] = "{\"asr\":\"关闭厨房灯\",\"cmd\":\"chufangoff\",\"pcm\":\"[114]\"}",
[eCMD_dengdaion] = "{\"asr\":\"打开灯带\",\"cmd\":\"dengdaion\",\"pcm\":\"[115]\"}",
[eCMD_dengdaioff] = "{\"asr\":\"关闭灯带\",\"cmd\":\"dengdaioff\",\"pcm\":\"[116]\"}",
[eCMD_beijingon] = "{\"asr\":\"打开背景灯\",\"cmd\":\"beijingon\",\"pcm\":\"[117]\"}",
[eCMD_beijingoff] = "{\"asr\":\"关闭背景灯\",\"cmd\":\"beijingoff\",\"pcm\":\"[118]\"}",
[eCMD_fenweion] = "{\"asr\":\"打开氛围灯\",\"cmd\":\"fenweion\",\"pcm\":\"[119]\"}",
[eCMD_fenweioff] = "{\"asr\":\"关闭氛围灯\",\"cmd\":\"fenweioff\",\"pcm\":\"[120]\"}",
[eCMD_yangtaion] = "{\"asr\":\"打开阳台灯\",\"cmd\":\"yangtaion\",\"pcm\":\"[121]\"}",
[eCMD_yangtaioff] = "{\"asr\":\"关闭阳台灯\",\"cmd\":\"yangtaioff\",\"pcm\":\"[122]\"}",
[eCMD_fengshanon] = "{\"asr\":\"打开风扇\",\"cmd\":\"fengshanon\",\"pcm\":\"[123]\"}",
[eCMD_fengshanoff] = "{\"asr\":\"关闭风扇\",\"cmd\":\"fengshanoff\",\"pcm\":\"[124]\"}",
[eCMD_quanbuon] = "{\"asr\":\"全部打开\",\"cmd\":\"quanbuon\",\"pcm\":\"[125]\"}",
[eCMD_quanbuoff] = "{\"asr\":\"全部关闭\",\"cmd\":\"quanbuoff\",\"pcm\":\"[126]\"}",
[eCMD_whoareyou] = "{\"asr\":\"你是谁\",\"cmd\":\"whoareyou\",\"pcm\":\"[127]\"}",
[eCMD_yijiayi] = "{\"asr\":\"一加一等于几\",\"cmd\":\"yijiayi\",\"pcm\":\"[128]\"}",
};

/*TODO perf sort by hashcode O(logN), now version O(N)*/
const uni_nlu_content_mapping_t g_nlu_content_mapping[] = {
  {3232571222U/*小鹿小鹿*/, eCMD_wakeup_uni, NULL},
  {2835569889U/*你好小鹿*/, eCMD_wakeup_uni, NULL},
  {3216449825U/*小鹿你好*/, eCMD_wakeup_uni, NULL},
  {3202924936U/*小鹿同学*/, eCMD_wakeup_uni, NULL},
  {3849422734U/*退下吧*/, eCMD_exitUni, NULL},
  {862969593U/*打开客厅灯*/, eCMD_ketingon, NULL},
  {2904539238U/*关闭客厅灯*/, eCMD_ketingoff, NULL},
  {3179655093U/*打开餐厅灯*/, eCMD_cantingon, NULL},
  {926257442U/*关闭餐厅灯*/, eCMD_cantingoff, NULL},
  {1982484414U/*打开厨房灯*/, eCMD_chufangon, NULL},
  {4024054059U/*关闭厨房灯*/, eCMD_chufangoff, NULL},
  {3447218327U/*打开灯带*/, eCMD_dengdaion, NULL},
  {2506145354U/*关闭灯带*/, eCMD_dengdaioff, NULL},
  {4093935025U/*打开背景灯*/, eCMD_beijingon, NULL},
  {1840537374U/*关闭背景灯*/, eCMD_beijingoff, NULL},
  {636983279U/*打开氛围灯*/, eCMD_fenweion, NULL},
  {2678552924U/*关闭氛围灯*/, eCMD_fenweioff, NULL},
  {445862554U/*打开阳台灯*/, eCMD_yangtaion, NULL},
  {2487432199U/*关闭阳台灯*/, eCMD_yangtaioff, NULL},
  {3534892713U/*打开风扇*/, eCMD_fengshanon, NULL},
  {2593819740U/*关闭风扇*/, eCMD_fengshanoff, NULL},
  {4006699423U/*全部打开*/, eCMD_quanbuon, NULL},
  {3975332242U/*全部关闭*/, eCMD_quanbuoff, NULL},
  {1598137155U/*你是谁*/, eCMD_whoareyou, NULL},
  {3903860780U/*一加一等于几*/, eCMD_yijiayi, NULL},
};

#endif
