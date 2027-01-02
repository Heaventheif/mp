// The size a decoded picture is scaled to. Pure integer arithmetic in its own file, so that it
// can be proved for every input of its domain with Z3 (verify/picture_size_z3.py); the function
// refuses inputs outside that domain (see the limits in picture_size.c).
#pragma once

#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// Computes the size of a picture `width` x `height` pixels whose pixels are `sarNum` / `sarDen`
// times as wide as they are tall, scaled down to fit within `maxWidth` x `maxHeight` pixels:
// the largest such size that is not larger than the picture itself (a picture is never scaled
// up), with both edges even (many pixel formats and bitmap sizes want even dimensions).
//
// Writes the size to `outWidth` and `outHeight` and returns true, or returns false when no
// such size of at least 2 x 2 pixels exists (a maximum edge below 2, or a picture so much wider
// or taller than the box that one of its scaled edges would be shorter than 2 pixels), and also
// when an argument is outside the domain above.
bool ffmedia3_scaled_picture_size(int width, int height, int sarNum, int sarDen, int maxWidth, int maxHeight,
                                  int* outWidth, int* outHeight);

#ifdef __cplusplus
}
#endif
