// The few calls of Apple's CommonCrypto that ZIP, PDFs and the PINs need, for the checks on machines without it; OpenSSL does the work.
#include <stddef.h>
#include <stdint.h>
typedef int32_t CCCryptorStatus;
typedef uint32_t CCOperation, CCAlgorithm, CCOptions, CCPBKDFAlgorithm, CCPseudoRandomAlgorithm, CCHmacAlgorithm;
enum { kCCSuccess = 0 };
enum { kCCEncrypt = 0, kCCDecrypt };
enum { kCCAlgorithmAES = 0 };
enum { kCCOptionPKCS7Padding = 1, kCCOptionECBMode = 2 };
enum { kCCPBKDF2 = 2 };
enum { kCCPRFHmacAlgSHA1 = 1, kCCPRFHmacAlgSHA256 = 3 };
enum { kCCHmacAlgSHA1 = 0 };
#define CC_SHA1_DIGEST_LENGTH 20
typedef struct { uint32_t ctx[96]; } CCHmacContext;
CCCryptorStatus CCCrypt(CCOperation op, CCAlgorithm alg, CCOptions options, const void *key, size_t keyLength, const void *iv,
                        const void *dataIn, size_t dataInLength, void *dataOut, size_t dataOutAvailable, size_t *dataOutMoved);
int CCKeyDerivationPBKDF(CCPBKDFAlgorithm algorithm, const char *password, size_t passwordLen, const uint8_t *salt, size_t saltLen,
                         CCPseudoRandomAlgorithm prf, unsigned rounds, uint8_t *derivedKey, size_t derivedKeyLen);
void CCHmacInit(CCHmacContext *ctx, CCHmacAlgorithm algorithm, const void *key, size_t keyLength);
void CCHmacUpdate(CCHmacContext *ctx, const void *data, size_t dataLength);
void CCHmacFinal(CCHmacContext *ctx, void *macOut);
// For CryptoKit's hashes (PdfChecks/Hashes.swift): 5 for MD5, 256, 384 or 512 for SHA-2. Gives the length.
unsigned standInHash(int kind, const void *data, size_t length, uint8_t *out);
