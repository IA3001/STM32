/* Newlib calls these hooks around the constructor and destructor arrays.
 * ST's Reset_Handler is the entry point, so the toolchain CRT is omitted.
 */
void _init(void)
{
}

void _fini(void)
{
}
