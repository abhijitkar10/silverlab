// libjxl for Dng.swift. Hands back wide x tall x n numbers for free(), or nothing if the file isn't a JPEG XL picture of that size.
#pragma once
#include <stddef.h>
#include <stdint.h>
#ifdef __cplusplus
extern "C"
#endif
uint16_t *unpackJxl(const uint8_t *file, size_t size, uint32_t wide, uint32_t tall, uint32_t n);
