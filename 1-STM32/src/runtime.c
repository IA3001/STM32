/* Newlib 在调用构造和析构函数数组时也会调用这些钩子。
 * 入口是 ST 提供的 Reset_Handler，因此省去工具链的运行时启动文件。
 */
void _init(void)
{
}

void _fini(void)
{
}
