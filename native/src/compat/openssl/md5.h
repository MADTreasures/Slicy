/* MD5 message digest with the three calls of OpenSSL's <openssl/md5.h> that the slicing
 * engine uses (checksum of the G-code inside a print file).
 *
 * The app does not ship OpenSSL: this header takes its place on the include path. The context
 * has the same layout as OpenSSL's, so objects compiled against either header can be mixed. */
#ifndef SLICY_COMPAT_OPENSSL_MD5_H
#define SLICY_COMPAT_OPENSSL_MD5_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define MD5_DIGEST_LENGTH 16
#define MD5_CBLOCK 64
#define MD5_LBLOCK (MD5_CBLOCK / 4)
#define MD5_LONG unsigned int

typedef struct MD5state_st
{
    MD5_LONG     A, B, C, D;
    MD5_LONG     Nl, Nh;           /* number of bits processed, low and high word */
    MD5_LONG     data[MD5_LBLOCK]; /* bytes that do not fill a block yet */
    unsigned int num;              /* number of bytes in data */
} MD5_CTX;

int MD5_Init(MD5_CTX *c);
int MD5_Update(MD5_CTX *c, const void *data, size_t len);
int MD5_Final(unsigned char *md, MD5_CTX *c);

#ifdef __cplusplus
}
#endif

#endif
