/* Conversion between the two AMR RTP payload layouts of RFC 4867:
 * "octet-aligned" (the only one msamr knows) and "bandwidth-efficient" (the SIP default). */
#ifndef AMR_BE_H
#define AMR_BE_H
#include <stdint.h>
#include <string.h>

#define AMR_MAX_FRAMES 16

/* Speech bits per frame type; -1 means the type is not valid. */
static const int amr_nb_bits[16] = {95, 103, 118, 134, 148, 159, 204, 244, 39, -1, -1, -1, -1, -1, -1, 0};
static const int amr_wb_bits[16] = {132, 177, 253, 285, 317, 365, 397, 461, 477, 40, -1, -1, -1, -1, 0, 0};

static unsigned amr_get(const uint8_t *p, int pos, int n) {
	unsigned v = 0;
	int i;
	for (i = 0; i < n; ++i) v = (v << 1) | ((p[(pos + i) >> 3] >> (7 - ((pos + i) & 7))) & 1);
	return v;
}

static void amr_put(uint8_t *p, int pos, int n, unsigned v) {
	int i;
	for (i = 0; i < n; ++i)
		if ((v >> (n - 1 - i)) & 1) p[(pos + i) >> 3] |= (uint8_t)(0x80 >> ((pos + i) & 7));
}

/* True if the packet is a well formed octet-aligned payload of exactly this length. */
static int amr_is_octet_aligned(const uint8_t *in, int len, const int *bits) {
	int n = 0, i, total;
	if (len < 2 || (in[0] & 0x0f) != 0) return 0;
	do {
		if (1 + n >= len || n >= AMR_MAX_FRAMES) return 0;
		if ((in[1 + n] & 0x03) != 0 || bits[(in[1 + n] >> 3) & 0x0f] < 0) return 0;
		n++;
	} while (in[n] & 0x80);
	total = 1 + n;
	for (i = 0; i < n; ++i) total += (bits[(in[1 + i] >> 3) & 0x0f] + 7) / 8;
	return total == len;
}

/* Returns the octet-aligned length, or -1 if the input is not valid. */
static int amr_be_to_oa(const uint8_t *in, int len, uint8_t *out, int outmax, const int *bits) {
	unsigned toc[AMR_MAX_FRAMES];
	int n = 0, i, b, pos = 4, size = 1, o;
	do {
		if (n >= AMR_MAX_FRAMES || pos + 6 > len * 8) return -1;
		toc[n] = amr_get(in, pos, 6); /* F, FT(4), Q */
		pos += 6;
		if (bits[(toc[n] >> 1) & 0x0f] < 0) return -1;
		n++;
	} while (toc[n - 1] & 0x20);
	for (i = 0; i < n; ++i) size += 1 + (bits[(toc[i] >> 1) & 0x0f] + 7) / 8;
	if (size > outmax) return -1;
	memset(out, 0, (size_t)size);
	out[0] = (uint8_t)(amr_get(in, 0, 4) << 4);
	for (i = 0; i < n; ++i) out[1 + i] = (uint8_t)(toc[i] << 2);
	o = 1 + n;
	for (i = 0; i < n; ++i) {
		int count = bits[(toc[i] >> 1) & 0x0f];
		if (pos + count > len * 8) return -1;
		for (b = 0; b < count; ++b) amr_put(out + o, b, 1, amr_get(in, pos + b, 1));
		pos += count;
		o += (count + 7) / 8;
	}
	if ((pos + 7) / 8 != len || (pos % 8 && amr_get(in, pos, 8 - pos % 8))) return -1;
	return size;
}

/* Input must be octet-aligned as built by the encoder. The result is never longer. */
static int amr_oa_to_be(const uint8_t *in, int len, uint8_t *out, const int *bits) {
	int n = 0, i, b, pos = 4, o;
	if (!amr_is_octet_aligned(in, len, bits)) return -1;
	memset(out, 0, (size_t)len);
	amr_put(out, 0, 4, in[0] >> 4);
	do {
		amr_put(out, pos, 6, in[1 + n] >> 2);
		pos += 6;
		n++;
	} while (in[n] & 0x80);
	o = 1 + n;
	for (i = 0; i < n; ++i) {
		int count = bits[(in[1 + i] >> 3) & 0x0f];
		for (b = 0; b < count; ++b) amr_put(out, pos + b, 1, amr_get(in + o, b, 1));
		pos += count;
		o += (count + 7) / 8;
	}
	return (pos + 7) / 8;
}
#endif
