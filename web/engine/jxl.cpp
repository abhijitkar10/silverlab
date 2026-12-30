#include "SilverJxl/SilverJxl.h"
#include "../../src/main/cpp/jxl.h"

uint16_t* unpackJxl(const uint8_t* file, size_t size, uint32_t wide, uint32_t tall, uint32_t n) { return decode(file, size, wide, tall, n); }
