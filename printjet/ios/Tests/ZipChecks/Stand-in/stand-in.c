#include <openssl/evp.h>
#include <openssl/hmac.h>
#include <stdlib.h>
#include <string.h>
#include <zlib.h>
#include "CommonCrypto/CommonCrypto.h"
#include "Compression/Compression.h"

CCCryptorStatus CCCrypt(CCOperation op, CCAlgorithm alg, CCOptions options, const void *key, size_t keyLength, const void *iv,
                        const void *in, size_t inLength, void *out, size_t room, size_t *moved) {
    int alone = options == kCCOptionECBMode, fills = options == kCCOptionPKCS7Padding && op == kCCEncrypt;
    if (alg != kCCAlgorithmAES || (options && !alone && !fills) || (!fills && inLength % 16) || room < inLength + (fills ? 16 - inLength % 16 : 0)) return -4300;
    const EVP_CIPHER *c = keyLength == 16 ? alone ? EVP_aes_128_ecb() : EVP_aes_128_cbc() : keyLength == 24 ? alone ? EVP_aes_192_ecb() : EVP_aes_192_cbc()
                        : keyLength == 32 ? alone ? EVP_aes_256_ecb() : EVP_aes_256_cbc() : NULL;
    if (!c) return -4310;
    EVP_CIPHER_CTX *x = EVP_CIPHER_CTX_new();
    int n = 0, end = 0;
    EVP_CipherInit_ex(x, c, NULL, key, alone ? NULL : iv, op == kCCEncrypt);
    EVP_CIPHER_CTX_set_padding(x, fills);
    EVP_CipherUpdate(x, out, &n, in, (int)inLength);
    EVP_CipherFinal_ex(x, (uint8_t *)out + n, &end);
    EVP_CIPHER_CTX_free(x);
    *moved = (size_t)(n + end);
    return kCCSuccess;
}

unsigned standInHash(int kind, const void *data, size_t length, uint8_t *out) {
    unsigned n = 0;
    EVP_Digest(data, length, out, &n, kind == 5 ? EVP_md5() : kind == 256 ? EVP_sha256() : kind == 384 ? EVP_sha384() : EVP_sha512(), NULL);
    return n;
}

int CCKeyDerivationPBKDF(CCPBKDFAlgorithm a, const char *p, size_t pn, const uint8_t *s, size_t sn, CCPseudoRandomAlgorithm prf, unsigned rounds, uint8_t *k, size_t kn) {
    if (a == kCCPBKDF2 && prf == kCCPRFHmacAlgSHA256) return PKCS5_PBKDF2_HMAC(p, (int)pn, s, (int)sn, (int)rounds, EVP_sha256(), (int)kn, k) ? 0 : -4300;
    return a == kCCPBKDF2 && prf == kCCPRFHmacAlgSHA1 && PKCS5_PBKDF2_HMAC_SHA1(p, (int)pn, s, (int)sn, (int)rounds, (int)kn, k) ? 0 : -4300;
}

// The context lives in the caller's memory, as Apple's does; what it points to is freed at the end.
void CCHmacInit(CCHmacContext *c, CCHmacAlgorithm a, const void *key, size_t n) {
    HMAC_CTX *x = HMAC_CTX_new();
    HMAC_Init_ex(x, key, (int)n, EVP_sha1(), NULL);
    memcpy(c, &x, sizeof x);
}
static HMAC_CTX *of(CCHmacContext *c) { HMAC_CTX *x; memcpy(&x, c, sizeof x); return x; }
void CCHmacUpdate(CCHmacContext *c, const void *d, size_t n) { HMAC_Update(of(c), d, n); }
void CCHmacFinal(CCHmacContext *c, void *out) { unsigned n; HMAC_Final(of(c), out, &n); HMAC_CTX_free(of(c)); }

typedef struct { z_stream z; int decode; } State;

compression_status compression_stream_init(compression_stream *s, compression_stream_operation op, compression_algorithm a) {
    State *t = calloc(1, sizeof *t);
    t->decode = op == COMPRESSION_STREAM_DECODE;
    if (a != COMPRESSION_ZLIB || (t->decode ? inflateInit2(&t->z, -15) : deflateInit2(&t->z, 5, Z_DEFLATED, -15, 8, Z_DEFAULT_STRATEGY)) != Z_OK) return COMPRESSION_STATUS_ERROR;
    memset(s, 0, sizeof *s);
    s->state = t;
    return COMPRESSION_STATUS_OK;
}

compression_status compression_stream_process(compression_stream *s, int flags) {
    State *t = s->state;
    t->z.next_in = (Bytef *)s->src_ptr; t->z.avail_in = (uInt)s->src_size;
    t->z.next_out = s->dst_ptr; t->z.avail_out = (uInt)s->dst_size;
    int r = t->decode ? inflate(&t->z, Z_NO_FLUSH) : deflate(&t->z, flags & COMPRESSION_STREAM_FINALIZE ? Z_FINISH : Z_NO_FLUSH);
    s->src_ptr = t->z.next_in; s->src_size = t->z.avail_in;
    s->dst_ptr = t->z.next_out; s->dst_size = t->z.avail_out;
    return r == Z_STREAM_END ? COMPRESSION_STATUS_END : r == Z_OK || r == Z_BUF_ERROR ? COMPRESSION_STATUS_OK : COMPRESSION_STATUS_ERROR;
}

compression_status compression_stream_destroy(compression_stream *s) {
    State *t = s->state;
    if (t->decode) inflateEnd(&t->z); else deflateEnd(&t->z);
    free(t);
    return COMPRESSION_STATUS_OK;
}

size_t compression_decode_buffer(uint8_t *dst, size_t dn, const uint8_t *src, size_t sn, void *scratch, compression_algorithm a) {
    z_stream z = {0};
    if (inflateInit2(&z, -15) != Z_OK) return 0;
    z.next_in = (Bytef *)src; z.avail_in = (uInt)sn; z.next_out = dst; z.avail_out = (uInt)dn;
    int r = inflate(&z, Z_FINISH);
    inflateEnd(&z);
    return r == Z_STREAM_END || r == Z_BUF_ERROR ? dn - z.avail_out : 0;
}
